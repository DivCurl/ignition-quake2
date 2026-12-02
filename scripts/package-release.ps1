# package-release.ps1
# Gather a release's downloads into release\vX.Y.Z\ (gitignored): the signed modules (8.3 and 2027),
# a setup zip for gateway admins (the install guide and the game-data import scripts), a source zip
# (this repository and the upstream Quake II code at its pinned versions, which GPL v2 asks to
# accompany the modules), SHA256SUMS.txt and draft release notes. With -Publish, create a draft
# GitHub release from them, for you to review and publish on GitHub.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as package-release.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\package-release.ps1 [options]
#
# Options:
#   -Publish           create the draft GitHub release vX.Y.Z (needs the GitHub CLI, gh, signed in,
#                      and the tag pushed)
#   -Repo OWNER/NAME   the GitHub repository (default: the origin remote's)
#   -Prerelease        mark the release a pre-release (default: versions below 1.0.0 are)
#
# The version is module.xml's. Before a release: bump the version, build and package every target,
# sign, run the version test, commit, and tag vX.Y.Z (docs/building.md, Releases). Without
# -Publish, what would stop a release (uncommitted changes, no vX.Y.Z tag at HEAD, unsigned
# modules) is only a warning, and unsigned modules stand in, so the files can be tried;
# -Publish refuses them. Needs git; Windows' own tar.exe makes the zips.

param(
    [switch]$Publish,
    [string]$Repo,
    [switch]$Prerelease
)

$ErrorActionPreference = 'Stop'
trap { Write-Host -ForegroundColor Red "ERROR: $_"; exit 1 }

# --- This port's settings (another port changes these) ---
$Product      = 'ignition-quake2'
$Title        = 'Ignition Quake II'
$ModulePrefix = 'quake2-perspective'
$Targets      = [ordered]@{ '' = 'Ignition 8.3.0 or later'; '-ign2027' = 'Ignition 2027.x' }
$SetupFiles   = @('LICENSE', 'CREDITS.md', 'scripts/import-game-data.ps1', 'scripts/import-game-data.sh')
$InstallGuide = 'docs/install.md'
$Summary      = "Quake II in Ignition: Yamagi Quake II's server runs in the gateway's JVM, and each player's browser runs Quake II's own client on WebGL 2. Bring your own Quake II game data."

$root = Split-Path $PSScriptRoot -Parent

# The upstream source trees and toolchain versions, as scripts/get-toolchain.sh pins them
function Get-Upstream {
    $t = Get-Content (Join-Path $root 'scripts\get-toolchain.sh') -Raw
    $list = @()
    if ($t -match '(?m)^YQ2_REPO=(\S+)' ) { $r = $Matches[1] }
    if ($t -match '(?m)^YQ2_TAG=(\S+)'  ) { $g = $Matches[1] }
    if ($t -match '(?m)^YQ2_COMMIT=(\S+)') { $list += [pscustomobject]@{ Dir = 'yquake2-src'; Repo = $r; Tag = $g; Commit = $Matches[1] } }
    foreach ($m in [regex]::Matches($t, '"(\w+) (https://\S+) (\S+) ([0-9a-f]{40})"')) {
        $list += [pscustomobject]@{ Dir = "$($m.Groups[1].Value)-src"; Repo = $m.Groups[2].Value; Tag = $m.Groups[3].Value; Commit = $m.Groups[4].Value }
    }
    if ($list.Count -eq 0) { throw 'no pinned sources found in scripts/get-toolchain.sh' }
    $tools = @()
    if ($t -match '(?m)^WASI_SDK_VERSION=(\S+)')   { $tools += "wasi-sdk $($Matches[1]) (the engine's compiler and wasi-libc)" }
    if ($t -match '(?m)^EMSCRIPTEN_VERSION=(\S+)') { $tools += "Emscripten $($Matches[1]) (the browser client's compiler, its C library and SDL)" }
    return @{ Trees = $list; Tools = $tools }
}

function Invoke-Git {
    $ErrorActionPreference = 'Continue'
    $out = & git -C $root @args 2>$null
    $ErrorActionPreference = 'Stop'
    return $out
}

# A zip of $Dir (as its top folder) with Windows' tar.exe (bsdtar): forward slashes inside, unlike
# Windows PowerShell 5.1's Compress-Archive
$bsdtar = Join-Path $env:SystemRoot 'System32\tar.exe'
function New-Zip([string]$Zip, [string]$Dir) {
    if (Test-Path $Zip) { Remove-Item $Zip -Force }
    & $bsdtar -a -c -f $Zip -C (Split-Path $Dir -Parent) (Split-Path $Dir -Leaf)
    if ($LASTEXITCODE -ne 0) { throw "tar could not write $Zip" }
}

if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'git not found on the PATH' }
if (-not (Test-Path $bsdtar)) { throw "$bsdtar not found (Windows 10 1803 or later has it)" }

[xml]$xml = Get-Content (Join-Path $root 'ignition-module\module.xml')
$full = $xml.modules.module.version                  # X.Y.Z.BUILD
$ver = ($full -split '\.')[0..2] -join '.'           # X.Y.Z
$tag = "v$ver"
$isPre = $Prerelease.IsPresent -or $ver.StartsWith('0.')
$out = Join-Path $root "release\$tag"

Write-Host ''
Write-Host "=== $Title $ver ($tag, module $full)$(if ($isPre) { ', pre-release' }) ==="

# --- What would stop a release ---
$problems = @()
if (Invoke-Git status --porcelain) { $problems += 'uncommitted changes (git status)' }
$head = Invoke-Git rev-parse HEAD
$tagCommit = Invoke-Git rev-parse -q --verify "refs/tags/$tag^{commit}"
if (-not $tagCommit) { $problems += "no tag $tag (git tag $tag)" }
elseif ($tagCommit -ne $head) { $problems += "tag $tag is not at HEAD" }

$build = Join-Path $root 'ignition-module\build'
$modules = @()
foreach ($suffix in $Targets.Keys) {
    $signed = Join-Path $build "$ModulePrefix-v$full$suffix-signed.modl"
    $plain  = Join-Path $build "$ModulePrefix-v$full$suffix.modl"
    if (Test-Path $signed) { $modules += [pscustomobject]@{ File = $signed; For = $Targets[$suffix]; Signed = $true } }
    elseif (Test-Path $plain) {
        $problems += "$(Split-Path $plain -Leaf) is not signed"
        $modules += [pscustomobject]@{ File = $plain; For = $Targets[$suffix]; Signed = $false }
    } else { throw "no module for $($Targets[$suffix]): $(Split-Path $signed -Leaf) (ignition-module\package-quake2-modl.ps1 -Target all)" }
}

if (-not $Repo) {
    $url = Invoke-Git remote get-url origin
    if ("$url" -match 'github\.com[:/]([^/]+/[^/]+?)(\.git)?$') { $Repo = $Matches[1] }
}
if ($Publish) {
    if (-not $Repo) { $problems += 'no GitHub repository (an origin remote, or -Repo OWNER/NAME)' }
    if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { $problems += 'the GitHub CLI (gh) is not installed (winget install GitHub.cli, then gh auth login)' }
}
if ($problems) {
    $problems | ForEach-Object { Write-Host -ForegroundColor Yellow "  ! $_" }
    if ($Publish) { throw 'not publishing; fix the above first' }
    Write-Host -ForegroundColor Yellow '  (warnings only without -Publish)'
}

$upstream = Get-Upstream
$stageRoot = Join-Path $env:TEMP "$Product-release-stage"
if (Test-Path $stageRoot) { Remove-Item $stageRoot -Recurse -Force }
New-Item -ItemType Directory -Force $stageRoot | Out-Null
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force $out | Out-Null

# --- The modules ---
foreach ($m in $modules) { Copy-Item $m.File $out }

# --- The setup zip: the install guide (its links to the docs made absolute, at this tag) and the scripts ---
$setupName = "$Product-$ver-setup"
$setup = Join-Path $stageRoot $setupName
New-Item -ItemType Directory -Force (Join-Path $setup 'scripts') | Out-Null
foreach ($f in $SetupFiles) { Copy-Item (Join-Path $root $f) (Join-Path $setup $f) }
$guide = [IO.File]::ReadAllText((Join-Path $root $InstallGuide), [Text.Encoding]::UTF8)   # UTF-8, which 5.1's Get-Content wouldn't assume
if ($Repo) {
    $docsDir = (Split-Path $InstallGuide -Parent) -replace '\\', '/'
    $base = "https://github.com/$Repo/blob/$tag"
    $guide = [regex]::Replace($guide, '\]\(\.\./([^)]+)\)', { param($x) "]($base/$($x.Groups[1].Value))" })
    $guide = [regex]::Replace($guide, '\]\(([\w-]+\.md(#[^)]*)?)\)', { param($x) "]($base/$docsDir/$($x.Groups[1].Value))" })
}
[IO.File]::WriteAllText((Join-Path $setup 'INSTALL.md'), $guide, [Text.UTF8Encoding]::new($false))
New-Zip (Join-Path $out "$setupName.zip") $setup

# --- The source zip: this repository at HEAD, and the upstream trees at their pins under upstream/ ---
$srcName = "$Product-$ver-source"
$src = Join-Path $stageRoot $srcName
New-Item -ItemType Directory -Force $src | Out-Null
$tar = Join-Path $stageRoot 'tree.tar'
# core.autocrlf off: the files as committed (LF), whichever machine makes the release
& git -C $root -c core.autocrlf=false archive --format=tar -o $tar HEAD
if ($LASTEXITCODE -ne 0) { throw 'git archive failed' }
& $bsdtar -x -f $tar -C $src
if ($LASTEXITCODE -ne 0) { throw 'tar could not unpack the source tree' }
$lines = @()
foreach ($u in $upstream.Trees) {
    $dir = Join-Path $root "vendor\$($u.Dir)"
    if (-not (Test-Path (Join-Path $dir '.git'))) { throw "vendor\$($u.Dir) is missing (scripts/get-toolchain.sh)" }
    $ErrorActionPreference = 'Continue'
    & git -C $dir cat-file -e "$($u.Commit)^{commit}" 2>$null
    $ok = $LASTEXITCODE -eq 0
    $ErrorActionPreference = 'Stop'
    if (-not $ok) { throw "vendor\$($u.Dir) lacks the pinned commit $($u.Commit) (scripts/get-toolchain.sh)" }
    & git -C $dir -c core.autocrlf=false archive --format=tar --prefix="upstream/$($u.Dir)/" -o $tar $u.Commit
    if ($LASTEXITCODE -ne 0) { throw "git archive failed in vendor\$($u.Dir)" }
    & $bsdtar -x -f $tar -C $src
    if ($LASTEXITCODE -ne 0) { throw "tar could not unpack vendor\$($u.Dir)" }
    $lines += "| ``upstream/$($u.Dir)/`` | $($u.Repo) | ``$($u.Tag)`` | ``$($u.Commit)`` |"
}
Remove-Item $tar -Force
$sources = @"
# Sources of $Title $ver

This folder is the complete source of the release's modules:
this repository at ``$tag`` (commit ``$head``),
and, under ``upstream/``, the GPL source trees it builds with, at the versions
``scripts/get-toolchain.sh`` pins:

| Folder | Repository | Tag | Commit |
|---|---|---|---|
$($lines -join "`n")

To build, follow ``docs/building.md``. ``scripts/get-toolchain.sh`` fetches its own copies of these
trees into ``vendor/``, with the compilers, which are not included here:

$(($upstream.Tools | ForEach-Object { "- $_" }) -join "`n")

The other components the modules include (Chicory, ASM, and the compilers' libraries) are under
permissive licenses; ``CREDITS.md`` lists them with their versions, and the module serves their
license texts at ``/system/quake2/licenses``.
"@
[IO.File]::WriteAllText((Join-Path $src 'SOURCES.md'), ($sources -replace "`r`n", "`n") + "`n", [Text.UTF8Encoding]::new($false))
New-Zip (Join-Path $out "$srcName.zip") $src
Remove-Item $stageRoot -Recurse -Force

# --- Checksums ---
# Byte order, as sort does in package-release.sh
[string[]]$names = Get-ChildItem $out -File | ForEach-Object Name
[Array]::Sort($names, [StringComparer]::OrdinalIgnoreCase)
$sums = $names | ForEach-Object { "$((Get-FileHash (Join-Path $out $_) -Algorithm SHA256).Hash.ToLowerInvariant())  $_" }
[IO.File]::WriteAllText((Join-Path $out 'SHA256SUMS.txt'), (($sums -join "`n") + "`n"), [Text.UTF8Encoding]::new($false))

# --- The modules' certificate, from the first signed module ---
$certLine = ''
$firstSigned = $modules | Where-Object Signed | Select-Object -First 1
if ($firstSigned) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($firstSigned.File)
    try {
        $entry = $zip.GetEntry('certificates.p7b')
        $ms = [IO.MemoryStream]::new(); $s = $entry.Open(); $s.CopyTo($ms); $s.Dispose()
        $coll = [Security.Cryptography.X509Certificates.X509Certificate2Collection]::new()
        $coll.Import($ms.ToArray())
        $c = $coll[0]
        $fp = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($c.RawData)) -replace '-', ':'
        $certLine = "**Module certificate** (self-signed; the gateway asks you to accept it): ``$($c.Subject)``, SHA-256 fingerprint ``$fp``."
    } finally { $zip.Dispose() }
}

# --- Draft release notes (edited on the draft before publishing) ---
$rows = @()
foreach ($m in $modules) { $rows += "| ``$(Split-Path $m.File -Leaf)`` | The module, for $($m.For)$(if (-not $m.Signed) { ' (UNSIGNED)' }) |" }
$rows += "| ``$setupName.zip`` | ``INSTALL.md`` and the scripts that copy your Quake II game data to the gateway |"
$rows += "| ``$srcName.zip`` | The complete source: this repository at ``$tag`` and the upstream Quake II code at its pinned versions |"
$rows += '| `SHA256SUMS.txt` | Checksums of the files above |'
$notes = @"
$Summary

## What's new

- (write this before publishing)

## Downloads

| File | What it is |
|---|---|
$($rows -join "`n")

To install, see ``INSTALL.md`` in the setup zip$(if ($Repo) { " ([on GitHub](https://github.com/$Repo/blob/$tag/$InstallGuide))" }).

$certLine
"@
$notesFile = Join-Path $out 'release-notes.md'
[IO.File]::WriteAllText($notesFile, ($notes.TrimEnd() -replace "`r`n", "`n") + "`n", [Text.UTF8Encoding]::new($false))

Write-Host ''
Write-Host "Release files in $out"
Get-ChildItem $out -File | Sort-Object Name | ForEach-Object {
    $size = if ($_.Length -ge 1MB) { "{0:N1} MB" -f ($_.Length / 1MB) } else { "{0:N1} KB" -f ($_.Length / 1KB) }
    Write-Host ("  {0,-62} {1,9}" -f $_.Name, $size)
}
Write-Host '  (release-notes.md is the draft text; it is not attached)'

# --- The draft GitHub release ---
if ($Publish) {
    $ErrorActionPreference = 'Continue'
    & gh release view $tag --repo $Repo *> $null
    $exists = $LASTEXITCODE -eq 0
    $ErrorActionPreference = 'Stop'
    if ($exists) { throw "release $tag already exists on $Repo (delete the draft on GitHub to make it again)" }
    $assets = Get-ChildItem $out -File | Where-Object Name -ne 'release-notes.md' | Sort-Object Name | ForEach-Object FullName
    $ghArgs = @('release', 'create', $tag, '--repo', $Repo, '--draft', '--verify-tag', '--title', "$Title $ver", '--notes-file', $notesFile)
    if ($isPre) { $ghArgs += '--prerelease' }
    & gh @ghArgs @assets
    if ($LASTEXITCODE -ne 0) { throw "gh release create failed (is the tag pushed? git push origin $tag)" }
    Write-Host ''
    Write-Host -ForegroundColor Green "Draft release $tag created on $Repo. Review it on GitHub (Releases), edit What's new, then Publish."
} else {
    Write-Host ''
    Write-Host "Not published. With -Publish, these become a draft release $tag on $(if ($Repo) { $Repo } else { 'GitHub (no origin remote yet)' })."
}

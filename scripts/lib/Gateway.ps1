# Gateway.ps1
# Shared by setup-ignition-container.ps1, deploy-assets.ps1 and deploy-module.ps1 (dot-sourced).
# Windows PowerShell 5.1 or PowerShell 7.

$script:RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$script:Ign = '/usr/local/bin/ignition'

function Stop-WithError([string]$Message) {
    Write-Host -ForegroundColor Red "ERROR: $Message"
    exit 1
}

# Runs docker; stops with an error when it fails.
function Invoke-Docker {
    & docker @args
    if ($LASTEXITCODE -ne 0) { Stop-WithError "docker $($args -join ' ') failed" }
}

# Runs docker with all output discarded and returns its exit code. Error output is expected here
# (a container that doesn't exist yet), and Windows PowerShell 5.1 turns redirected error output
# into a terminating error when $ErrorActionPreference is 'Stop', so it is relaxed for this call.
function Invoke-DockerQuiet {
    $ErrorActionPreference = 'Continue'
    & docker @args *> $null
    return $LASTEXITCODE
}

function Assert-Docker {
    if ((Invoke-DockerQuiet info) -ne 0) { Stop-WithError 'Docker is not running.' }
}

function Test-Container([string]$Name) {
    return (Invoke-DockerQuiet inspect $Name) -eq 0
}

function Assert-Container([string]$Name) {
    if (-not (Test-Container $Name)) { Stop-WithError "no container '$Name' (run scripts\setup-ignition-container.ps1 $Name first)" }
}

# Host port the container publishes the gateway on (8088 inside), or $null.
function Get-ContainerPort([string]$Name) {
    $ErrorActionPreference = 'Continue'
    $line = & docker port $Name 8088/tcp 2>$null | Select-Object -First 1
    if ($line -match ':(\d+)\s*$') { return [int]$Matches[1] }
    return $null
}

function Get-Text([string]$Url, [int]$Timeout = 5) {
    try { return (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec $Timeout).Content } catch { return '' }
}

function Send-Json([string]$Url, [string]$Json) {
    try { Invoke-WebRequest -Uri $Url -Method Post -ContentType 'application/json' -Body $Json -UseBasicParsing -TimeoutSec 10 | Out-Null; return $true }
    catch { return $false }
}

# Newest built module, or $Modl if given; a -signed.modl when $Signed; the showcase build's
# (-showcase.modl) when $Demo, else a release (never an older build's -demo.modl).
function Find-Modl([string]$Modl, [bool]$Signed, [bool]$Demo = $false) {
    if ($Modl) {
        if (-not (Test-Path -LiteralPath $Modl)) { Stop-WithError "not found: $Modl" }
        return (Resolve-Path -LiteralPath $Modl).Path
    }
    $files = Get-ChildItem -Path (Join-Path $script:RepoRoot 'ignition-module\build') -Filter 'quake2-perspective-v*.modl' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch '-ign2027' -and (($_.Name -match '-signed\.modl$') -eq $Signed) -and (($_.Name -match '-showcase(-signed)?\.modl$') -eq $Demo) -and $_.Name -notmatch '-demo(-signed)?\.modl$' } |
        Sort-Object LastWriteTime -Descending
    if (-not $files) {
        if ($Demo) { Stop-WithError 'no showcase module in ignition-module\build\ (mvn -Pdemo clean package, then package-quake2-modl -Demo; see docs\building.md)' }
        Stop-WithError 'no built module in ignition-module\build\ (see docs\building.md)'
    }
    return $files[0].FullName
}

# Copies the game data folder (standard layout, see import-game-data) to user-lib/quake2/.
function Copy-GameData([string]$Name, [string]$Data) {
    if (-not (Test-Path -LiteralPath (Join-Path $Data 'baseq2\pak0.pak'))) {
        Stop-WithError "no baseq2\pak0.pak in ${Data}: run scripts\import-game-data.ps1 <your Quake II folder> first"
    }
    $full = (Resolve-Path -LiteralPath $Data).Path
    Invoke-Docker exec -u root $Name mkdir -p "$script:Ign/user-lib/quake2"
    Invoke-Docker cp "$full\." "${Name}:$script:Ign/user-lib/quake2/"
    [void](Invoke-DockerQuiet exec -u root $Name chown -R ignition:ignition "$script:Ign/user-lib/quake2")
    $paks = Get-ChildItem -LiteralPath $full -Recurse -File -Filter '*.pak' |
        ForEach-Object { $_.FullName.Substring($full.Length).TrimStart('\').Replace('\', '/') } | Sort-Object
    $tracks = @(Get-ChildItem -LiteralPath $full -Recurse -File | Where-Object { $_.Directory.Name -eq 'music' }).Count
    Write-Host "Game data: $($paks -join ' ')"
    Write-Host "Music: $tracks tracks"
}

# Copies optional start page logos (up to 3 .png/.jpg/.jpeg/.svg, shown by name order) to
# user-lib/quake2/branding/, replacing what was there. Nothing happens if the folder has none.
function Copy-Branding([string]$Name, [string]$Dir) {
    $files = @(Get-ChildItem -LiteralPath $Dir -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Extension -match '^\.(png|jpe?g|svg)$' })
    if ($files.Count -eq 0) {
        Write-Host "Branding: none (optional; put up to 3 logos in $Dir)"
        return
    }
    [void](Invoke-DockerQuiet exec -u root $Name rm -rf "$script:Ign/user-lib/quake2/branding")
    Invoke-Docker exec -u root $Name mkdir -p "$script:Ign/user-lib/quake2/branding"
    foreach ($f in $files) { Invoke-Docker cp $f.FullName "${Name}:$script:Ign/user-lib/quake2/branding/" }
    [void](Invoke-DockerQuiet exec -u root $Name chown -R ignition:ignition "$script:Ign/user-lib/quake2/branding")
    $note = if ($files.Count -gt 3) { ' (the start page shows the first 3 by name)' } else { '' }
    Write-Host "Branding: $($files.Count) file(s)$note"
}

# Waits until the module reports its games ready on http://127.0.0.1:<port>. A first start (or new
# game data) builds the browsers' packs first, a few minutes on a small gateway.
function Wait-Ready([int]$Port) {
    $base = "http://127.0.0.1:$Port"   # 127.0.0.1, not localhost: avoids slow IPv6 attempts
    $start = Get-Date
    while (-not ((Get-Text "$base/system/quake2/health" 3) -match '"status":"ready"')) {
        if (((Get-Date) - $start).TotalSeconds -gt 900) { Stop-WithError 'module not ready after 15 minutes (docker logs <container>)' }
        Start-Sleep -Seconds 4
    }
    Write-Host "Ready after $([int]((Get-Date) - $start).TotalSeconds)s: $base/system/quake2"
}

# import-game-data.ps1
# Copy Quake II game data from an install into the standard layout the module uses.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as import-game-data.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 <your Quake II folder> [destination]
#
# The destination (default assets\quake2-data, gitignored) gets exactly what belongs in a
# gateway's user-lib\quake2\ folder, with lower-case names:
#
#   baseq2\     pak0.pak, pak1.pak, pak2.pak   (pak0.pak required: the 3.20 data)
#               players\...                     (the player models and skins, kept loose)
#               music\track02.ogg ...           (the music, optional)
#               video\eou1_.cin ...              (the cinematics, optional)
#   xatrix\     pak0.pak, video\*.cin           (The Reckoning, optional)
#   rogue\      pak0.pak, video\*.cin           (Ground Zero, optional)
#   ctf\        pak0.pak                        (ThreeWave CTF, optional)
#
# Folder and file names may be in any case in the source. Only numbered .pak files, the players
# folder, the music's trackNN.ogg files and the cinematics' .cin files are copied. The mission
# packs' music is in the re-release's tracks (12 to 21) with the base game's. The music comes from the 2023 re-release
# (rerelease\baseq2\music\), baseq2\music\, or the GOG release's music\TrackNN.ogg; the base game
# numbers its tracks the same way in all of them. The re-release's own game data (a newer format)
# is not copied. The module repacks this data for browsers at its first start (and whenever it
# changes), and serves only the tracks the maps use.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Source,
    [Parameter(Position = 1)][string]$Destination
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
    Write-Host -ForegroundColor Red "ERROR: not a folder: $Source"
    exit 1
}
$Source = (Resolve-Path -LiteralPath $Source).Path
if (-not $Destination) { $Destination = Join-Path (Split-Path $PSScriptRoot -Parent) 'assets\quake2-data' }

# Subfolder of $Parent named $Name in any case, or $null
function Find-Subdir([string]$Parent, [string]$Name) {
    Get-ChildItem -LiteralPath $Parent -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name.ToLowerInvariant() -eq $Name } | Select-Object -First 1
}

# Copies a folder tree with lower-case names
function Copy-Lower([string]$From, [string]$To) {
    New-Item -ItemType Directory -Force -Path $To | Out-Null
    foreach ($item in Get-ChildItem -LiteralPath $From) {
        $target = Join-Path $To $item.Name.ToLowerInvariant()
        if ($item.PSIsContainer) { Copy-Lower $item.FullName $target }
        else { Copy-Item -LiteralPath $item.FullName -Destination $target -Force }
    }
}

$game = Find-Subdir $Source 'baseq2'
if (-not $game) {
    Write-Host -ForegroundColor Red "ERROR: no baseq2 folder under $Source"
    exit 1
}
$dest = Join-Path $Destination 'baseq2'
$paks = 0
foreach ($f in Get-ChildItem -LiteralPath $game.FullName -File) {
    if ($f.Name.ToLowerInvariant() -match '^pak[0-9]{1,2}\.pak$') {
        New-Item -ItemType Directory -Force -Path $dest | Out-Null
        Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $dest $f.Name.ToLowerInvariant()) -Force
        $paks++
    }
}
$players = Find-Subdir $game.FullName 'players'
$models = 0
if ($players) {
    $to = Join-Path $dest 'players'
    if (Test-Path -LiteralPath $to) { Remove-Item -LiteralPath $to -Recurse -Force }
    Copy-Lower $players.FullName $to
    $models = @(Get-ChildItem -LiteralPath $to -Directory).Count
}
# Music: the re-release's, then baseq2's own, then GOG's (next to baseq2)
$tracks = 0
$candidates = @()
$re = Find-Subdir $Source 'rerelease'
if ($re) { $reBase = Find-Subdir $re.FullName 'baseq2'; if ($reBase) { $candidates += Find-Subdir $reBase.FullName 'music' } }
$candidates += Find-Subdir $game.FullName 'music'
$candidates += Find-Subdir $Source 'music'
foreach ($dir in $candidates) {
    if (-not $dir) { continue }
    foreach ($f in Get-ChildItem -LiteralPath $dir.FullName -File) {
        $n = $f.Name.ToLowerInvariant()
        if ($n -match '^track[0-9]{2}\.ogg$') {
            $musicDir = Join-Path $dest 'music'
            New-Item -ItemType Directory -Force -Path $musicDir | Out-Null
            Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $musicDir $n) -Force
            $tracks++
        }
    }
    if ($tracks -gt 0) { break }
}
# Cinematics: baseq2\video\*.cin
$movies = 0
$video = Find-Subdir $game.FullName 'video'
if ($video) {
    foreach ($f in Get-ChildItem -LiteralPath $video.FullName -File) {
        $n = $f.Name.ToLowerInvariant()
        if ($n.EndsWith('.cin')) {
            $videoDir = Join-Path $dest 'video'
            New-Item -ItemType Directory -Force -Path $videoDir | Out-Null
            Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $videoDir $n) -Force
            $movies++
        }
    }
}
Write-Host "baseq2: $paks pak(s), $models player model(s), $tracks music track(s), $movies cinematic(s)"

$pak0 = Join-Path $dest 'pak0.pak'
if (-not (Test-Path -LiteralPath $pak0)) {
    Write-Host -ForegroundColor Red "ERROR: no baseq2\pak0.pak found under $Source"
    exit 1
}

# The mission packs and CTF: their numbered paks and cinematics
foreach ($mod in 'xatrix', 'rogue', 'ctf') {
    $dir = Find-Subdir $Source $mod
    if (-not $dir) { continue }
    $mpaks = 0
    foreach ($f in Get-ChildItem -LiteralPath $dir.FullName -File) {
        $n = $f.Name.ToLowerInvariant()
        if ($n -match '^pak\d{1,2}\.pak$') {
            $modDir = Join-Path $Destination $mod
            New-Item -ItemType Directory -Force -Path $modDir | Out-Null
            Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $modDir $n) -Force
            $mpaks++
        }
    }
    $mmovies = 0
    $mvideo = Find-Subdir $dir.FullName 'video'
    if ($mvideo) {
        foreach ($f in Get-ChildItem -LiteralPath $mvideo.FullName -File) {
            $n = $f.Name.ToLowerInvariant()
            if ($n.EndsWith('.cin')) {
                $videoDir = Join-Path (Join-Path $Destination $mod) 'video'
                New-Item -ItemType Directory -Force -Path $videoDir | Out-Null
                Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $videoDir $n) -Force
                $mmovies++
            }
        }
    }
    if ($mpaks -gt 0) { Write-Host "${mod}: $mpaks pak(s), $mmovies cinematic(s)" }
}

# Name the version from pak0's checksum
$v = if ((Get-FileHash -LiteralPath $pak0 -Algorithm MD5).Hash -ieq '1ec55a724dc3109fd50dde71ab581d70') { 'Quake II 3.20 pak0' } else { 'unrecognized pak0 (not 3.20; may still work)' }
foreach ($n in 1, 2) {
    if (-not (Test-Path -LiteralPath (Join-Path $dest "pak$n.pak"))) { $v += ", no pak$n (the 3.20 point release adds it)" }
}
Write-Host "Imported into ${Destination}: $v"

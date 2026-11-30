# test-ignition-versions.ps1
# Install the module on one or more Ignition versions in Docker and smoke-test each one: the start
# page, health, licenses and admin state, a deathmatch hosted and ended, then a game started from
# the start page and played in headless Chrome (the browser check, the game data, the client on
# the WebSocket, base1 drawn).
# Prints a summary table for the README's compatibility section.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as test-ignition-versions.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\test-ignition-versions.ps1 <version>... [options]
#
#   e.g.  scripts\test-ignition-versions.ps1 8.3.0 8.3.1 2027.2.0-beta2
#
# Options:
#   -Port PORT      host port for the test gateways (default 18100)
#   -Seconds N      how long to play each game (default 20)
#   -Keep           keep each gateway running afterwards (default: delete it)
#   -Modl FILE      module to test (default: the newest ignition-module\build\quake2-perspective-v*.modl;
#                   for a 2027.x version, the newest -ign2027.modl)
#   -Signed         test the newest -signed.modl (-ign2027-signed.modl for 2027.x)
#   -Chrome PATH    Google Chrome (default: its usual place)
#
# Each version runs in its own container, quake2-test-<version>, one after another; an existing
# container of that name is deleted. Images not yet on this machine are downloaded (about 1.5 GB
# each). Needs Java 11 or later on the PATH and Google Chrome (scripts\lib\SmokeTest.java).

param(
    [Parameter(Mandatory = $true, Position = 0, ValueFromRemainingArguments = $true)][string[]]$Versions,
    [int]$Port = 18100,
    [int]$Seconds = 20,
    [switch]$Keep,
    [string]$Modl,
    [switch]$Signed,
    [string]$Chrome
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { Stop-WithError 'java not found on the PATH (needed for the smoke test)' }
$smoke = Join-Path $PSScriptRoot 'lib\SmokeTest.java'
$chromeCheck = Join-Path (Split-Path $PSScriptRoot -Parent) 'spike\browser-client\tools\ChromeCheck.java'
$setup = Join-Path $PSScriptRoot 'setup-ignition-container.ps1'

# The module for a version: the 2027.x build for 2027.x gateways (which refuse 8.3-declared modules)
function Get-ModlFor([string]$Version) {
    if ($Modl) { return Find-Modl $Modl $Signed.IsPresent }
    if ($Version -like '2027*') {
        $pattern = if ($Signed) { 'quake2-perspective-v*-ign2027-signed.modl' } else { 'quake2-perspective-v*-ign2027.modl' }
        $dir = Join-Path (Split-Path $PSScriptRoot -Parent) 'ignition-module\build'
        $f = Get-ChildItem -Path $dir -Filter $pattern -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $f) { Stop-WithError "no -ign2027 module for $Version (ignition-module\package-quake2-modl.ps1 -Target 2027)" }
        return $f.FullName
    }
    return Find-Modl '' $Signed.IsPresent
}

$rows = @()
$failed = 0
foreach ($v in $Versions) {
    $name = 'quake2-test-' + ($v -replace '[^A-Za-z0-9]', '-')
    $modlFile = Get-ModlFor $v
    Write-Host ''
    Write-Host "=== Ignition $v ($name, port $Port, $(Split-Path $modlFile -Leaf)) ==="
    # Another container on the port would stop this one starting (its own old container is replaced)
    $ErrorActionPreference = 'Continue'
    $busy = @(& docker ps --filter "publish=$Port" --format '{{.Names}}' 2>$null | Where-Object { $_ -and $_ -ne $name })
    $ErrorActionPreference = 'Stop'
    if ($busy.Count -gt 0) { Stop-WithError "port $Port is in use by container '$($busy[0])' (docker rm -f $($busy[0]), or use -Port)" }
    $t0 = Get-Date
    & $setup $name -Image $v -Port $Port -Modl $modlFile -Signed:$Signed -Yes
    if ($LASTEXITCODE -ne 0) {
        $rows += "| Ignition $v | Fail | Module did not start (docker logs $name) |"
        $failed++
        if (-not $Keep) { Invoke-DockerQuiet rm -f $name | Out-Null }
        continue
    }

    $ErrorActionPreference = 'Continue'
    $jreLine = & docker exec $name sh -c "$script:Ign/lib/runtime/jre-nix/bin/java -version 2>&1" | Select-Object -First 1
    $jre = if ("$jreLine" -match 'version "([^"]+)"') { $Matches[1] } else { '?' }
    $smokeArgs = @($smoke, "http://127.0.0.1:$Port", $Seconds, $chromeCheck)
    if ($Chrome) { $smokeArgs += $Chrome }
    $out = & java @smokeArgs 2>&1 | ForEach-Object { "$_" }
    $rc = $LASTEXITCODE
    # Errors and exceptions the module logged during the run
    $errors = @(& docker logs $name 2>&1 | ForEach-Object { "$_" } |
        Where-Object { $_ -match 'Q\.(Module|Servlet|Access|Engine|WebSocket)|Quake ?II' -and $_ -match '\| E \[|Exception' }).Count
    $ErrorActionPreference = 'Stop'

    $out | Where-Object { $_ -notmatch '^RESULT' } | ForEach-Object { Write-Host $_ }
    Write-Host "  module errors in the gateway log: $errors"
    $result = @{}
    $resultLine = $out | Where-Object { $_ -match '^RESULT' } | Select-Object -Last 1
    if ($resultLine) {
        foreach ($kv in ($resultLine -split ' ')) { if ($kv -match '^(\w+)=(.*)$') { $result[$Matches[1]] = $Matches[2] } }
    }
    $build = if ($result['ignition']) { $result['ignition'] -replace '_', ' ' } else { $v }
    $gw = "Ignition $build gateway (Docker, Linux, Java $jre)"
    if ($rc -eq 0 -and $errors -eq 0) {
        $rows += "| $gw | Tested | Smoke test passed: $($result['games'] -replace ',', ' '), base1 in Chrome after $($result['first']) s, $($result['mb']) MB of game data |"
    } else {
        $rows += "| $gw | Fail | See the output above; $errors module errors logged |"
        $failed++
    }
    Write-Host ("  took {0:N0}s" -f ((Get-Date) - $t0).TotalSeconds)
    if ($Keep) {
        Write-Host "  kept: http://127.0.0.1:$Port/system/quake2 (docker rm -f $name to remove)"
        $Port++   # the next one needs its own port
    } else {
        Invoke-DockerQuiet rm -f $name | Out-Null
    }
}

Write-Host ''
Write-Host '| Gateway | Status | Notes |'
Write-Host '|---|---|---|'
$rows | ForEach-Object { Write-Host $_ }
if ($failed -gt 0) {
    Write-Host ''
    Write-Host -ForegroundColor Red "$failed version(s) failed."
    exit 1
}

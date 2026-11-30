# setup-ignition-container.ps1
# Create a throwaway Ignition gateway in Docker with the Quake II module and your game data,
# commission it, and wait until its games are ready. Deletes an existing container of that name.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as setup-ignition-container.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 <container-name> [options]
#
# Options:
#   -Port PORT      host port for the gateway (default 18090)
#   -Image TAG      Ignition image tag (default 8.3.1)
#   -Data DIR       game data in the standard layout (default assets\quake2-data; create it with
#                   scripts\import-game-data.ps1)
#   -Branding DIR   optional start page logos (default assets\branding; up to 3 images)
#   -Modl FILE      module to install (default: newest ignition-module\build\quake2-perspective-v*.modl;
#                   a -signed.modl when -Signed is given)
#   -Signed         install the signed build; the gateway keeps refusing unsigned modules
#   -Heap MB        gateway Java heap (default 3072; a stock Ignition install has 1024)
#   -Yes            don't ask before deleting an existing container
#
# The gateway admin login is admin / $env:QUAKE2_TEST_ADMIN_PASSWORD (default quake2-test-pw).
# Afterwards: scripts\deploy-module.ps1 <name> for a new build, scripts\deploy-assets.ps1 <name>
# for new game data, docker rm -f <name> to remove it.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [int]$Port = 18090,
    [string]$Image = '8.3.1',
    [string]$Data,
    [string]$Branding,
    [string]$Modl,
    [switch]$Signed,
    [int]$Heap = 3072,
    [switch]$Yes
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
if (-not $Data) { $Data = Join-Path $script:RepoRoot 'assets\quake2-data' }
if (-not $Branding) { $Branding = Join-Path $script:RepoRoot 'assets\branding' }
$adminPw = if ($env:QUAKE2_TEST_ADMIN_PASSWORD) { $env:QUAKE2_TEST_ADMIN_PASSWORD } else { 'quake2-test-pw' }
$base = "http://127.0.0.1:$Port"

Assert-Docker
$file = Find-Modl $Modl ([bool]$Signed)
if ((Test-Container $Name) -and -not $Yes) {
    Write-Host "Container '$Name' exists. It will be DELETED and recreated, with all its gateway data."
    if ((Read-Host 'Type the container name to continue') -ne $Name) { Stop-WithError 'aborted (use -Yes to skip this prompt)' }
}
[void](Invoke-DockerQuiet rm -f $Name)
$jvm = @('--', "wrapper.java.maxmemory=$Heap")
if (-not $Signed) { $jvm += '-Dignition.allowunsignedmodules=true' }
$createArgs = @('create', '--name', $Name, '-p', "${Port}:8088",
    '-e', 'ACCEPT_IGNITION_EULA=Y', '-e', 'GATEWAY_ADMIN_USERNAME=admin', '-e', "GATEWAY_ADMIN_PASSWORD=$adminPw",
    '-e', 'IGNITION_EDITION=standard', "inductiveautomation/ignition:$Image") + $jvm
& docker @createArgs | Out-Null
if ($LASTEXITCODE -ne 0) { Stop-WithError 'docker create failed' }
# Modules must be in place before the first start, or the gateway ignores them.
Invoke-Docker cp $file "${Name}:$script:Ign/user-lib/modules/quake2-perspective.modl"
Invoke-Docker start $Name | Out-Null
Copy-GameData $Name $Data
Copy-Branding $Name $Branding
Write-Host "Module: $(Split-Path $file -Leaf); commissioning..."

# Accept the module's certificate, then finish commissioning and start the gateway.
$accepted = $false; $finished = $false; $empty = 0; $start = Get-Date
while (((Get-Date) - $start).TotalSeconds -lt 360) {
    # Only the module's own health JSON counts: while commissioning, every path serves its page
    if ((Get-Text "$base/system/quake2/health" 3) -match '"engine"') { break }
    $b = Get-Text "$base/bootstrap" 3
    if ($b -match '"modules"' -and -not $accepted) {
        if ((Get-Text "$base/get-step?step=modules") -match 'com\.quake2\.perspective') {
            $accepted = Send-Json "$base/post-step" '{"id":"modules","step":"modules","data":{"acceptedLicenses":[],"acceptedCertificates":["com.quake2.perspective"]}}'
        }
    } elseif ($b -match '"steps":\{\}' -and -not $finished) {
        $empty++
        if ($accepted -or $empty -ge 3) {
            $finished = Send-Json "$base/post-step" '{"id":"finished","step":"finished","data":{"startGateway":true}}'
        }
    }
    Start-Sleep -Seconds 4
}
Wait-Ready $Port
Write-Host "Gateway login: admin / $adminPw"

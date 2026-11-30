# deploy-module.ps1
# Install a new build of the module into a running test gateway, restart it, and wait until its
# games are ready. Windows PowerShell 5.1 or PowerShell 7; same behavior as deploy-module.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\deploy-module.ps1 <container-name> [-Modl FILE] [-Signed]
#
#   -Modl FILE   module to install (default: newest ignition-module\build\quake2-perspective-v*.modl)
#   -Signed      the newest -signed.modl instead
#
# The file keeps the name the gateway first installed, or the gateway reports the module missing.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [string]$Modl,
    [switch]$Signed
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
Assert-Container $Name
$file = Find-Modl $Modl ([bool]$Signed)
$port = Get-ContainerPort $Name
if (-not $port) { Stop-WithError "container '$Name' doesn't publish the gateway port" }
Invoke-Docker cp $file "${Name}:$script:Ign/user-lib/modules/quake2-perspective.modl"
Invoke-Docker restart $Name | Out-Null
Write-Host "Module: $(Split-Path $file -Leaf); restarting..."
Wait-Ready $port

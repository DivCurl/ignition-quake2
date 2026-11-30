# package-quake2-modl.ps1
# Packages the Quake II Perspective Ignition module into a deployable .modl file.
#
# Run from PowerShell (ExecutionPolicy Bypass if needed):
#   powershell -ExecutionPolicy Bypass -File ignition-module\package-quake2-modl.ps1
#
# Staging is done in %TEMP% to avoid file-lock conflicts with open editors.
# Output: ignition-module\build\quake2-perspective-vX.Y.Z.modl
#         ignition-module\build\quake2-perspective-vX.Y.Z-signed.modl  (if a signing keystore exists)
#
# Signing: if signing\quake2-signing.p12 (or $env:QUAKE2_SIGNING_KEYSTORE) exists, the module is also
# signed via signing\sign-modl.ps1. Create a keystore once with signing\new-signing-cert.ps1.
# Pass -NoSign to skip signing.
#
# Target Ignition line (-Target):
#   8.3   (default) requires Ignition 8.3.0+, as declared in module.xml
#   2027  declares Ignition 2027.2.0+ (2027.x gateways refuse 8.3-declared modules). Same compiled
#         code as the 8.3 build (compiled against the 8.3 SDK); passes the smoke test on
#         2027.2.0-beta2 (scripts/test-ignition-versions). Not compiled against the 2027 SDK.
#         Output: quake2-perspective-vX.Y.Z-ign2027.modl (and -ign2027-signed.modl)

param(
    [switch]$NoSign,
    [ValidateSet('8.3', '2027')][string]$Target = '8.3'
)

# Declared minimum Ignition version for the 2027.x build.
$Ign2027MinVersion = '2027.2.0'

$scriptDir = $PSScriptRoot                              # <repo>/ignition-module/
$src       = Split-Path $scriptDir -Parent              # <repo>/
$out       = Join-Path $scriptDir 'build'               # <repo>/ignition-module/build/
$stage     = Join-Path $env:TEMP 'quake2-modl-stage'      # %TEMP%/quake2-modl-stage/

# Read version from module.xml (used for .modl filename and display)
[xml]$xml = Get-Content (Join-Path $scriptDir 'module.xml')
$ver = $xml.modules.module.version
if ($Target -eq '2027') { $minIgn = $Ign2027MinVersion; $suffix = '-ign2027' }
else                    { $minIgn = $xml.modules.module.requiredIgnitionVersion; $suffix = '' }

Write-Host ""
Write-Host "============================================================"
Write-Host "  Quake II Perspective Module Packager  v$ver"
Write-Host "============================================================"
Write-Host "  Target:  Ignition $Target (requires $minIgn+)"
Write-Host "  Source:  $src"
Write-Host "  Stage:   $stage"
Write-Host "  Output:  $out"
Write-Host "============================================================"
if ($Target -eq '2027') {
    Write-Host -ForegroundColor Yellow "  2027.x build: the 8.3 build's code with the declared version changed;"
    Write-Host -ForegroundColor Yellow "  smoke-tested on 2027.2.0-beta2, not compiled against the 2027 SDK."
}
Write-Host ""

# Verify all inputs exist before touching anything (a missing JAR must not yield a partial .modl)
# gateway.jar plus its runtime jars (headless-renderer, Chicory, ASM), which the gateway build
# copies to gateway\target\lib\ as <groupId>.<artifactId>.jar. Every jar module.xml lists must exist.
$inputs = [ordered]@{ 'module.xml' = Join-Path $scriptDir 'module.xml' }
foreach ($jar in $xml.modules.module.jar) {
    $name = $jar.'#text'
    if ($name -eq 'gateway.jar') { $inputs[$name] = Join-Path $scriptDir 'gateway\target\gateway.jar' }
    else                         { $inputs[$name] = Join-Path $scriptDir "gateway\target\lib\$name" }
}
$missing = @($inputs.Values | Where-Object { -not (Test-Path $_) })
if ($missing) {
    Write-Host -ForegroundColor Red "ERROR: Missing build output(s) - build the module first (see README):"
    $missing | ForEach-Object { Write-Host -ForegroundColor Red "  $_" }
    exit 1
}

# Clean and create staging dir
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Path $stage | Out-Null

# Ensure output dir exists
if (-not (Test-Path $out)) { New-Item -ItemType Directory -Path $out | Out-Null }

# Copy module files into staging dir
foreach ($name in $inputs.Keys) { Copy-Item $inputs[$name] (Join-Path $stage $name) -ErrorAction Stop }

# Target line: set the declared minimum Ignition version in the STAGED module.xml only
$stagedXml = Join-Path $stage 'module.xml'
$text = [IO.File]::ReadAllText($stagedXml)
$text = $text -replace '<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>', "<requiredIgnitionVersion>$minIgn</requiredIgnitionVersion>"
[IO.File]::WriteAllText($stagedXml, $text, [Text.UTF8Encoding]::new($false))

Write-Host "Staged files:"
Get-ChildItem $stage | Format-Table Name, Length

# Zip staged files and copy as .modl
$zip  = Join-Path $env:TEMP "quake2-perspective-v$ver$suffix.zip"
$modl = Join-Path $out      "quake2-perspective-v$ver$suffix.modl"

if (Test-Path $zip)  { Remove-Item $zip  -Force }
if (Test-Path $modl) { Remove-Item $modl -Force }
$signedModl = $modl -replace '\.modl$', '-signed.modl'   # never leave a stale signed build behind
if (Test-Path $signedModl) { Remove-Item $signedModl -Force }

Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $zip -Force
Copy-Item $zip $modl

Write-Host ""
Write-Host "Done! Modl file:"
Get-Item $modl | Format-Table Name, Length

# Sign (optional)
$keystore = if ($env:QUAKE2_SIGNING_KEYSTORE) { $env:QUAKE2_SIGNING_KEYSTORE } else { Join-Path $scriptDir 'signing\quake2-signing.p12' }
if ($NoSign) {
    Write-Host "Skipping signing (-NoSign)."
} elseif (Test-Path $keystore) {
    & (Join-Path $scriptDir 'signing\sign-modl.ps1') -ModlIn $modl
    if ($LASTEXITCODE -ne 0) { Write-Host -ForegroundColor Red "Signing failed; the unsigned module above is still available."; exit 1 }
} else {
    Write-Host "Module is UNSIGNED (no keystore at $keystore)."
    Write-Host "To produce a signed module, run once:  signing\new-signing-cert.ps1"
}

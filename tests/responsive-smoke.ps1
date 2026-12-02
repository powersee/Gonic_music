param(
    [string]$AdbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [string]$Device = 'emulator-5580'
)
# Native Android layout geometry profiles plus the live Activity's real window insets.
# Profiles override only an inflation context; they are not seven physical-display runs.
$ErrorActionPreference = 'Stop'
if ($Device -notlike 'emulator-*') { throw 'Use a disposable emulator for layout tests.' }
$projectRoot = Split-Path -Parent $PSScriptRoot
$outputDir = Join-Path $projectRoot 'artifacts/responsive'
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
. (Join-Path $PSScriptRoot 'ui-snapshot.ps1')
function Invoke-Adb([string[]]$Arguments) {
    $result = & $AdbPath -s $Device @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $result" }
    return $result
}
$result = Invoke-Adb @('shell','am','instrument','-w',
    'io.github.gonicdrive.test/io.github.gonicdrive.ResponsiveLayoutInstrumentation')
$result | Set-Content -LiteralPath (Join-Path $outputDir 'native-layout-result.txt') -Encoding utf8
if (($result -join "`n") -notmatch 'PASS: live window safe area and 7 native layout profiles') {
    throw "Layout check failed: $result"
}
$result | Write-Output
Invoke-Adb @('shell','am','start','-W','-n','io.github.gonicdrive/.MainActivity') | Out-Null
Save-UiSnapshot $AdbPath $Device (Join-Path $outputDir 'home-verified.xml')
Invoke-Adb @('shell','screencap','-p','/sdcard/gonic-responsive.png') | Out-Null
Invoke-Adb @('pull','/sdcard/gonic-responsive.png',(Join-Path $outputDir 'home-verified.png')) | Out-Null

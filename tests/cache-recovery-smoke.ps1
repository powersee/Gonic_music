param(
    [string]$AdbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [string]$Device = 'emulator-5580'
)
# Standalone recovery fixture: resets only the explicitly selected disposable emulator app.
$ErrorActionPreference = 'Stop'
if ($Device -notlike 'emulator-*') { throw 'Use a disposable emulator only.' }
$outputDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'artifacts/cache'
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
$uiFile = Join-Path $outputDir 'cache-recovery-ui.xml'
function Adb([string[]]$Arguments) {
    $result = & $AdbPath -s $Device @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $result" }
}
function Read-Ui {
    Adb @('shell','uiautomator','dump','/sdcard/cache-recovery.xml')
    Adb @('pull','/sdcard/cache-recovery.xml',$uiFile)
    $script:tree = (Select-Xml -LiteralPath $uiFile -XPath '/hierarchy').Node
}
function Get-Id([string]$Id) {
    return $script:tree.SelectSingleNode("//node[@resource-id='io.github.gonicdrive:id/$Id']")
}
function Tap($Node) {
    $bounds = [regex]::Matches($Node.GetAttribute('bounds'), '\d+')
    $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
    $y = [int](([int]$bounds[1].Value + [int]$bounds[3].Value) / 2)
    Adb @('shell','input','tap',"$x","$y")
}
function Open-CacheSettings {
    for ($attempt=0; $attempt -lt 20; $attempt++) {
        Read-Ui
        if ($null -ne (Get-Id 'cache_audio_size')) { return }
        $entry = Get-Id 'settings_button'
        if ($null -ne $entry) { Tap $entry }
        else {
            $tab = Get-Id 'settings_tab_cache'
            if ($null -ne $tab) { Tap $tab }
        }
        Start-Sleep -Milliseconds 250
    }
    throw 'Cache settings did not open.'
}
foreach ($suffix in @('', '.new', '.bak')) {
    Adb @('shell','am','force-stop','io.github.gonicdrive')
    Adb @('shell','pm','clear','io.github.gonicdrive')
    Adb @('shell','run-as','io.github.gonicdrive','mkdir','-p','no_backup','cache/gonic-audio-v1')
    Adb @('shell','run-as','io.github.gonicdrive','touch',"no_backup/gonic-audio-v1.clear-pending$suffix",'cache/gonic-audio-v1/recovery-probe','cache/unrelated-probe')
    Adb @('shell','am','start','-W','-n','io.github.gonicdrive/.MainActivity')
    Open-CacheSettings
    $ready = $false
    for ($attempt=0; $attempt -lt 20; $attempt++) {
        Read-Ui
        $usage = Get-Id 'cache_audio_size'
        if ($null -ne $usage -and $usage.GetAttribute('text') -match '占用空间：\s*0(?:\.0+)?\s*(?:B|字节)') { $ready = $true; break }
        Start-Sleep -Milliseconds 250
    }
    if (-not $ready) { throw 'Recovered audio cache did not report zero usage.' }
    foreach ($markerSuffix in @('', '.new', '.bak')) {
        Adb @('shell','run-as','io.github.gonicdrive','toybox','test','!','-e',"no_backup/gonic-audio-v1.clear-pending$markerSuffix")
    }
    Adb @('shell','run-as','io.github.gonicdrive','toybox','test','!','-e','cache/gonic-audio-v1/recovery-probe')
    Adb @('shell','run-as','io.github.gonicdrive','toybox','test','-f','cache/unrelated-probe')
    Write-Output "PASS: Cold recovery consumes '$suffix' clear marker and preserves unrelated cache files"
}
Write-Output 'Cache recovery emulator smoke test: 3 checks passed.'

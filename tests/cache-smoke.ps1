param(
    [string]$AdbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [string]$Device = 'emulator-5580'
)
# Run after library-smoke.ps1 and library-network-smoke.ps1 on the configured demo emulator.
$ErrorActionPreference = 'Stop'
if ($Device -notlike 'emulator-*') { throw 'Use a disposable emulator only.' }
$outputDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'artifacts/cache'
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
$uiFile = Join-Path $outputDir 'cache-ui.xml'
$script:checks = 0
function Adb([string[]]$Arguments) {
    $result = & $AdbPath -s $Device @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $result" }
}
function Read-Ui {
    Adb @('shell','uiautomator','dump','/sdcard/cache-smoke.xml')
    Adb @('pull','/sdcard/cache-smoke.xml',$uiFile)
    $script:tree = (Select-Xml -LiteralPath $uiFile -XPath '/hierarchy').Node
}
function Get-Id([string]$Id) { $script:tree.SelectSingleNode("//node[@resource-id='io.github.gonicdrive:id/$Id']") }
function Wait-Id([string]$Id, [string]$Text = '', [int]$Attempts = 20) {
    for ($attempt=0; $attempt -lt $Attempts; $attempt++) {
        Read-Ui
        $node = Get-Id $Id
        if ($null -ne $node -and $node.GetAttribute('enabled') -eq 'true' -and $node.GetAttribute('text').Contains($Text)) { return $node }
        Start-Sleep -Milliseconds 250
    }
    throw "Expected $Id containing '$Text'."
}
function Wait-ActiveQueue {
    for ($attempt=0; $attempt -lt 20; $attempt++) {
        Read-Ui
        $titleNode = Get-Id 'song_title'
        $footerNode = Get-Id 'home_footer'
        if ($null -ne $titleNode -and $null -ne $footerNode -and $titleNode.GetAttribute('text') -ne '让音乐，随你出发' -and [regex]::IsMatch($footerNode.GetAttribute('text'), '·\s*\d+\s*/\s*\d+')) {
            return @($titleNode, $footerNode)
        }
        Start-Sleep -Milliseconds 250
    }
    throw 'Run the library smoke setup first so a song queue is loaded.'
}
function Find-Text([string]$Text) {
    foreach ($node in $script:tree.SelectNodes('//node')) {
        if ($node.GetAttribute('text') -eq $Text) { return $node }
    }
    return $null
}
function Wait-Text([string]$Text, [int]$Attempts = 20) {
    for ($attempt=0; $attempt -lt $Attempts; $attempt++) {
        Read-Ui
        $node = Find-Text $Text
        if ($null -ne $node) { return $node }
        Start-Sleep -Milliseconds 250
    }
    throw "Expected visible text '$Text'."
}
function Tap($Node) {
    if ($null -eq $Node) { throw 'Missing UI target.' }
    $bounds = [regex]::Matches($Node.GetAttribute('bounds'), '\d+')
    $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
    $y = [int](([int]$bounds[1].Value + [int]$bounds[3].Value) / 2)
    Adb @('shell','input','tap',"$x","$y")
}
function Tap-Text([string]$Text) { Tap (Wait-Text $Text) }
function Assert-True([bool]$Value, [string]$Description) {
    if (-not $Value) { throw "FAIL: $Description" }
    $script:checks++
    Write-Output "PASS: $Description"
}
function Is-ZeroUsage([string]$Text) { return ($Text -match '占用空间：\s*0(?:\.0+)?\s*(?:B|字节)') }
function Wait-UsageZero([string]$Id) {
    for ($attempt=0; $attempt -lt 40; $attempt++) {
        Read-Ui
        $node = Get-Id $Id
        if ($null -ne $node -and (Is-ZeroUsage $node.GetAttribute('text'))) { return $node.GetAttribute('text') }
        $refresh = Get-Id 'cache_refresh_button'
        if ($null -ne $refresh -and $refresh.GetAttribute('enabled') -eq 'true') { Tap $refresh }
        Start-Sleep -Milliseconds 350
    }
    $last = Get-Id $Id
    throw "Expected $Id to reach zero after cleanup; last value was '$($last.GetAttribute('text'))'."
}

Adb @('shell','am','start','-n','io.github.gonicdrive/.MainActivity')
$activeNodes = Wait-ActiveQueue
$titleBefore = $activeNodes[0].GetAttribute('text')
$footerBefore = $activeNodes[1].GetAttribute('text')
$positionMatch = [regex]::Match($footerBefore, '·\s*(\d+)\s*/\s*(\d+)')
if (-not $positionMatch.Success) { throw "Expected an active queue index in '$footerBefore'." }
$indexBefore = $positionMatch.Groups[1].Value
$countBefore = $positionMatch.Groups[2].Value
$playButton = Get-Id 'play_button'
if ($null -ne $playButton -and $playButton.GetAttribute('content-desc') -match '暂停') {
    Tap $playButton
    Wait-Id 'play_button' '播放' | Out-Null
}

# The cache page is reached through the existing connection settings entry.
Tap (Wait-Id 'settings_button')
Tap (Wait-Id 'cache_settings_button')
Wait-Id 'cache_audio_limit_button' | Out-Null
Wait-Id 'cache_message' '缓存占用已更新' | Out-Null

# Change the total audio limit, disable preloading, then recreate the page to check persistence.
$currentLimit = (Get-Id 'cache_audio_limit_button').GetAttribute('text')
$targetLimit = if ($currentLimit -like '*1 GiB*') { '256 MiB' } else { '1 GiB' }
Tap (Get-Id 'cache_audio_limit_button')
Tap-Text $targetLimit
Wait-Id 'cache_audio_limit_button' $targetLimit | Out-Null
$currentPreload = (Get-Id 'cache_preload_mode_button').GetAttribute('text')
if ($currentPreload -ne '关闭') {
    Tap (Get-Id 'cache_preload_mode_button')
    Tap-Text '关闭'
    Wait-Id 'cache_preload_mode_button' '关闭' | Out-Null
}
Tap (Wait-Id 'cache_back_button')
Tap (Wait-Id 'cache_settings_button')
Wait-Id 'cache_audio_limit_button' $targetLimit | Out-Null
Wait-Id 'cache_preload_mode_button' '关闭' | Out-Null
Write-Output 'PASS: Cache settings are saved and persist after reopening the page'

Wait-Id 'cache_message' '缓存占用已更新' | Out-Null
Adb @('shell','screencap','-p','/sdcard/gonic-cache-settings.png')
Adb @('pull','/sdcard/gonic-cache-settings.png',(Join-Path $outputDir 'cache-settings.png'))
$libraryBefore = (Get-Id 'cache_library_size').GetAttribute('text')
$audioBefore = (Get-Id 'cache_audio_size').GetAttribute('text')
if ((Is-ZeroUsage $libraryBefore) -or $libraryBefore -match '暂不可用|读取中') {
    throw "Expected nonzero library cache from the preceding library smoke test; found '$libraryBefore'."
}
if ((Is-ZeroUsage $audioBefore) -or $audioBefore -match '暂不可用|读取中') {
    throw "Expected nonzero audio cache from the preceding playback smoke test; found '$audioBefore'."
}

# Cancel both confirmations and ensure the displayed sizes are untouched.
Tap (Wait-Id 'cache_clear_library_button')
Wait-Text '清理音乐库缓存？' | Out-Null
Tap-Text '取消'
Wait-Id 'cache_clear_library_button' | Out-Null
Assert-True ((Get-Id 'cache_library_size').GetAttribute('text') -eq $libraryBefore) 'Canceling library-cache cleanup leaves its usage unchanged'

Tap (Wait-Id 'cache_clear_audio_button')
Wait-Text '清理音频缓存？' | Out-Null
Tap-Text '取消'
Wait-Id 'cache_clear_audio_button' | Out-Null
Assert-True ((Get-Id 'cache_audio_size').GetAttribute('text') -eq $audioBefore) 'Canceling audio-cache cleanup leaves its usage unchanged'

# Confirm each independent cleanup and verify the corresponding occupancy reaches zero.
Tap (Wait-Id 'cache_clear_library_button')
Wait-Text '清理音乐库缓存？' | Out-Null
Tap-Text '清理'
Wait-Id 'cache_message' '音乐库缓存已清理。' | Out-Null
$libraryAfter = Wait-UsageZero 'cache_library_size'
Assert-True ((Is-ZeroUsage $libraryAfter) -and -not (Is-ZeroUsage $libraryBefore)) 'Confirming library-cache cleanup changes its occupancy to zero'

Tap (Wait-Id 'cache_clear_audio_button')
Wait-Text '清理音频缓存？' | Out-Null
Tap-Text '清理'
Wait-Id 'cache_message' '已安排音频缓存清理' | Out-Null
# A paused player may still hold the current cached stream; first verify its queue is untouched.
Tap (Wait-Id 'cache_back_button')
Tap (Wait-Id 'back_button')
$titleAfter = (Wait-Id 'song_title' $titleBefore).GetAttribute('text')
$footerAfter = (Wait-Id 'home_footer').GetAttribute('text')
$positionAfter = [regex]::Match($footerAfter, '·\s*(\d+)\s*/\s*(\d+)')
Assert-True ($titleAfter -eq $titleBefore) 'Returning from cache settings preserves the current song'
Assert-True ($positionAfter.Success -and $positionAfter.Groups[1].Value -eq $indexBefore -and $positionAfter.Groups[2].Value -eq $countBefore) 'Returning from cache settings preserves the current queue index and size'

# Send Android media Stop after the preservation assertions to release the active stream.
Adb @('shell','input','keyevent','86')
Tap (Wait-Id 'settings_button')
Tap (Wait-Id 'cache_settings_button')
Wait-Id 'cache_message' '缓存占用已更新' | Out-Null
$audioAfter = Wait-UsageZero 'cache_audio_size'
Assert-True ((Is-ZeroUsage $audioAfter) -and -not (Is-ZeroUsage $audioBefore)) 'Audio cleanup reaches zero after the active stream is released'
Tap (Wait-Id 'cache_back_button')
Tap (Wait-Id 'back_button')
Write-Output "Cache settings emulator smoke test: $script:checks checks passed."

param(
    [string]$AdbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [string]$Device = 'emulator-5580',
    [int]$FirstPort = 8798,
    [int]$SecondPort = 8799
)
# Uses disposable emulator profiles only; both demo fixtures must already be running.
$ErrorActionPreference = 'Stop'
if ($Device -notlike 'emulator-*') { throw 'Use a disposable emulator for connection smoke tests.' }
$projectRoot = Split-Path -Parent $PSScriptRoot
$outputDir = Join-Path $projectRoot 'artifacts/connections'
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
$uiFile = Join-Path $outputDir 'ui.xml'
$script:tree = $null
$script:checks = 0
$homeName = 'Smoke-Home-' + [guid]::NewGuid().ToString('N').Substring(0, 6)
$carName = 'Smoke-Car-' + [guid]::NewGuid().ToString('N').Substring(0, 6)

function Invoke-Adb([string[]]$Arguments) {
    $result = & $AdbPath -s $Device @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $result" }
    return $result
}
. (Join-Path $PSScriptRoot 'ui-snapshot.ps1')
function Read-Ui {
    Save-UiSnapshot $AdbPath $Device $uiFile
    $script:tree = (Select-Xml -LiteralPath $uiFile -XPath '/hierarchy').Node
}
function Get-Id([string]$Id) {
    return $script:tree.SelectSingleNode("//node[@resource-id='io.github.gonicdrive:id/$Id']")
}
function Wait-Id([string]$Id, [string]$Text = '') {
    for ($attempt = 0; $attempt -lt 16; $attempt++) {
        Read-Ui
        $node = Get-Id $Id
        $matchesText = $null -ne $node -and ($Text -eq '' -or $node.GetAttribute('text').Contains($Text))
        if ($Id -eq 'home_footer' -and $null -ne $node -and $Text -ne '') {
            $matchesText = ($node.GetAttribute('text') -replace '\s','').EndsWith(($Text -replace '\s',''))
        }
        if ($null -ne $node -and $node.GetAttribute('enabled') -eq 'true' -and $matchesText) { return $node }
        $scroll = Get-Id 'settings_scroll'
        if ($null -eq $node -and $null -ne $scroll) {
            $bounds = [regex]::Matches($scroll.GetAttribute('bounds'), '\d+')
            $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
            $top = [int]$bounds[1].Value + 40
            $bottom = [int]$bounds[3].Value - 40
            if ($attempt -lt 8) { Invoke-Adb @('shell','input','swipe',"$x","$bottom","$x","$top",'220') | Out-Null }
            else { Invoke-Adb @('shell','input','swipe',"$x","$top","$x","$bottom",'220') | Out-Null }
        }
        Start-Sleep -Milliseconds 250
    }
    throw "Expected UI $Id containing '$Text'."
}
function Click-Node($Node) {
    if ($null -eq $Node -or $Node.GetAttribute('enabled') -ne 'true') { throw 'Missing or disabled control.' }
    $bounds = [regex]::Matches($Node.GetAttribute('bounds'), '\d+')
    $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
    $y = [int](([int]$bounds[1].Value + [int]$bounds[3].Value) / 2)
    Invoke-Adb @('shell','input','tap',"$x","$y") | Out-Null
}
function Click-Id([string]$Id) { Click-Node (Wait-Id $Id) }
function Click-SystemButton([string]$Id) {
    Read-Ui
    Click-Node ($script:tree.SelectSingleNode("//node[@resource-id='android:id/$Id']"))
}
function Hide-Keyboard { Invoke-Adb @('shell','input','keyevent','111') | Out-Null }
function Set-Field([string]$Id, [string]$Value) {
    $node = Wait-Id $Id
    $length = $node.GetAttribute('text').Length + 10
    Click-Node $node
    Invoke-Adb @('shell','input','keyevent','123') | Out-Null
    Invoke-Adb (@('shell','input','keyevent') + @('67') * $length) | Out-Null
    if ($Value -ne '') { Invoke-Adb @('shell','input','text',$Value) | Out-Null }
    Hide-Keyboard
}
function Assert-True([bool]$Value, [string]$Description) {
    if (-not $Value) { throw "FAIL: $Description" }
    $script:checks++
    Write-Output "PASS: $Description"
}
function Screenshot([string]$Name) {
    Invoke-Adb @('shell','screencap','-p',"/sdcard/$Name.png") | Out-Null
    Invoke-Adb @('pull',"/sdcard/$Name.png",(Join-Path $outputDir "$Name.png")) | Out-Null
}
function Select-Server([string]$Name) {
    Click-Id 'server_button'
    Read-Ui
    $node = $script:tree.SelectSingleNode("//node[starts-with(@text,'$Name') and @class='android.widget.CheckedTextView']")
    Click-Node $node
}
function Activate-Server([string]$Name) {
    Select-Server $Name
    Wait-Id 'settings_button' | Out-Null
}
function Save-Connection {
    Hide-Keyboard
    Click-Id 'save_button'
    Wait-Id 'settings_button' | Out-Null
}
function Restart-App {
    Invoke-Adb @('shell','am','force-stop','io.github.gonicdrive') | Out-Null
    Invoke-Adb @('shell','am','start','-n','io.github.gonicdrive/.MainActivity') | Out-Null
    Wait-Id 'settings_button' | Out-Null
}
function Fill-Connection([string]$Name, [int]$Port, [string]$Path = 'gonic') {
    Set-Field 'server_name' $Name
    Set-Field 'server_url' "http://127.0.0.1:$Port/$Path"
    Set-Field 'username' 'demo'
    Set-Field 'password' 'gonic-demo123'
}

$secondPath = 'gonic-smoke-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
Invoke-Adb @('reverse',"tcp:$FirstPort","tcp:$FirstPort") | Out-Null
Invoke-Adb @('reverse',"tcp:$SecondPort","tcp:$SecondPort") | Out-Null
Restart-App
Click-Id 'settings_button'
Click-Id 'add_server_button'
Fill-Connection $homeName $FirstPort
Read-Ui
Assert-True ($null -eq $script:tree.SelectSingleNode("//node[@resource-id='io.github.gonicdrive:id/source_button']")) 'Connection settings no longer expose a source button'
Save-Connection
Wait-Id 'home_footer' '/ 107' | Out-Null
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Replace(' ', '').EndsWith('/107')) 'New server A loads a random 107-song queue because the fixture ignores requested size 100'
Click-Id 'settings_button'
Wait-Id 'server_status' $homeName | Out-Null
Click-Id 'add_server_button'
$newServerUrl = (Wait-Id 'server_url').GetAttribute('text')
Assert-True ($newServerUrl -eq '' -or $newServerUrl -eq '192.168.1.10:4747 或 https://music.example.com') 'Adding a server opens an empty form'
Fill-Connection $carName $SecondPort $secondPath
Save-Connection
Wait-Id 'home_footer' '/ 7' | Out-Null
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Replace(' ', '').EndsWith('/7')) 'New server B defaults to its own random seven-song queue'
Click-Id 'settings_button'
Wait-Id 'server_status' $carName | Out-Null
Screenshot 'servers-settings'
Activate-Server $homeName
Wait-Id 'home_footer' '/ 107' | Out-Null
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Replace(' ', '').EndsWith('/107')) 'Selecting server A returns home and reloads its random 107-song queue without saving'
Click-Id 'settings_button'
Wait-Id 'server_status' $homeName | Out-Null
Set-Field 'password' 'incorrect-fixture-password'
Click-Id 'save_button'
Wait-Id 'settings_message' '用户名或密码' | Out-Null
Assert-True ((Wait-Id 'server_status').GetAttribute('text').Contains($homeName)) 'Failed authentication while editing preserves the active server'
Assert-True ((Wait-Id 'server_name').GetAttribute('text') -eq $homeName) 'Failed password edit stays in the editable server form'
Set-Field 'password' 'gonic-demo123'
Save-Connection
Wait-Id 'home_footer' '/ 107' | Out-Null
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Replace(' ', '').EndsWith('/107')) 'Correcting the edited password still tests and saves server A with its random 107-song queue'
Click-Id 'play_button'
Wait-Id 'status' '正在播放' | Out-Null
Click-Id 'settings_button'
Activate-Server $carName
Wait-Id 'home_footer' '/ 7' | Out-Null
Assert-True ((Wait-Id 'status').GetAttribute('text') -ne '正在播放') 'Directly switching while playing stops old playback and leaves the new queue paused'
Restart-App
Click-Id 'settings_button'
Wait-Id 'server_status' $carName | Out-Null
Assert-True ((Wait-Id 'server_button').GetAttribute('text').Contains('当前使用')) 'Process restart keeps the selected server'
Set-Field 'server_name' "$carName-Edited"
Save-Connection
Click-Id 'settings_button'
Wait-Id 'server_status' "$carName-Edited" | Out-Null
Assert-True ((Get-Id 'server_status').GetAttribute('text').Contains("$carName-Edited")) 'Editing updates the same saved server'
Click-Id 'server_button'
Read-Ui
$serverRows = @($script:tree.SelectNodes("//node[@class='android.widget.CheckedTextView']"))
Assert-True (@($serverRows | Where-Object { $_.GetAttribute('text').StartsWith($carName) }).Count -eq 1) 'Editing does not create a duplicate server'
Screenshot 'server-picker'
Click-SystemButton 'button2'
Set-Field 'server_name' 'Unsaved-Name'
Select-Server "$carName-Edited"
Assert-True ((Wait-Id 'server_name').GetAttribute('text') -eq 'Unsaved-Name') 'Selecting the current editing server is a no-op and retains dirty values'
Read-Ui
Assert-True ($null -eq $script:tree.SelectSingleNode("//node[@text='有尚未保存的修改']")) 'Selecting the same current server does not ask to discard'
Select-Server $homeName
Read-Ui
Assert-True ($null -ne $script:tree.SelectSingleNode("//node[@text='有尚未保存的修改']")) 'Switching servers with a dirty form asks before discarding'
Click-SystemButton 'button2'
Assert-True ((Wait-Id 'server_name').GetAttribute('text') -eq 'Unsaved-Name') 'Cancelling a server switch retains unsaved form values'
Assert-True ((Wait-Id 'server_status').GetAttribute('text').Contains("$carName-Edited")) 'Cancelling a dirty switch keeps server B active'
Assert-True ((Wait-Id 'server_button').GetAttribute('text').Contains("$carName-Edited")) 'Cancelling a dirty switch keeps the original server selected for editing'
Select-Server $homeName
Read-Ui
Assert-True ($null -ne $script:tree.SelectSingleNode("//node[@text='有尚未保存的修改']")) 'Retrying the dirty switch still requires confirmation'
Click-SystemButton 'button1'
Wait-Id 'settings_button' | Out-Null
Wait-Id 'home_footer' '/ 107' | Out-Null
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Replace(' ', '').EndsWith('/107')) 'Discarding dirty values activates server A and returns home with its 107-song queue'
Click-Id 'settings_button'
Wait-Id 'server_status' $homeName | Out-Null
Assert-True ((Wait-Id 'server_name').GetAttribute('text') -eq $homeName) 'Discarded server B edits do not replace server A name'
Activate-Server "$carName-Edited"
Wait-Id 'home_footer' '/ 7' | Out-Null
Click-Id 'settings_button'
Assert-True ((Wait-Id 'server_name').GetAttribute('text') -eq "$carName-Edited") 'Discarding a switch leaves the previously saved server B name unchanged'
Click-Id 'back_button'
Click-Id 'play_button'
Wait-Id 'status' '正在播放' | Out-Null
Click-Id 'settings_button'
Click-Id 'delete_server_button'
Click-SystemButton 'button2'
Assert-True ((Wait-Id 'server_status').GetAttribute('text').Contains("$carName-Edited")) 'Cancelling deletion keeps the active saved server'
Click-Id 'delete_server_button'
Click-SystemButton 'button1'
Wait-Id 'status' '尚未连接' | Out-Null
Assert-True ((Wait-Id 'song_title').GetAttribute('text') -eq '让音乐，随你出发') 'Deleting the current server stops playback and clears the player even with another server saved'
Click-Id 'settings_button'
Wait-Id 'server_status' '尚未选择服务器' | Out-Null
Assert-True ((Wait-Id 'server_url').GetAttribute('text') -ne "http://127.0.0.1:$SecondPort/$secondPath") 'Deleted current credentials are not retained in the form'
Click-Id 'server_button'
Read-Ui
$remainingRows = @($script:tree.SelectNodes("//node[@class='android.widget.CheckedTextView']"))
Assert-True (@($remainingRows | Where-Object { $_.GetAttribute('text').StartsWith($homeName) }).Count -eq 1) 'Deleting the current server preserves the other saved server'
Assert-True (@($remainingRows | Where-Object { $_.GetAttribute('text').StartsWith($carName) }).Count -eq 0) 'Deleted server B is removed from the picker'
Click-SystemButton 'button2'
Activate-Server $homeName
Wait-Id 'home_footer' '/ 107' | Out-Null
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Replace(' ', '').EndsWith('/107')) 'With no active server, selecting the remaining saved form returns home with its 107-song queue'
Click-Id 'settings_button'
Wait-Id 'server_status' $homeName | Out-Null
Click-Id 'delete_server_button'
Click-SystemButton 'button1'
Wait-Id 'status' '尚未连接' | Out-Null
Click-Id 'settings_button'
Wait-Id 'server_status' '尚未选择服务器' | Out-Null
Assert-True ((Wait-Id 'server_name').GetAttribute('text') -ne $homeName) 'Deleted server A is no longer retained as the editing form'
if ($remainingRows.Count -eq 1) {
    Assert-True ((Wait-Id 'server_url').GetAttribute('text') -eq 'https://music.example.com 或 http://192.168.1.10:4747') 'Deleting the last saved server leaves an empty setup form'
}
Screenshot 'after-delete'
Write-Output "Connection emulator smoke test: $script:checks checks passed."

param(
    [string]$AdbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [string]$Device = 'emulator-5580',
    [int]$DemoPort = 8798
)
# Run only against a disposable emulator with tests/demo_server.py listening locally.
$ErrorActionPreference = 'Stop'
if ($Device -notlike 'emulator-*') { throw 'This smoke test changes the demo connection; use a disposable emulator.' }
$projectRoot = Split-Path -Parent $PSScriptRoot
$outputDir = Join-Path $projectRoot 'artifacts/library'
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
$uiFile = Join-Path $outputDir 'ui.xml'
$script:tree = $null
$script:checks = 0

function Invoke-Adb([string[]]$Arguments) {
    $result = & $AdbPath -s $Device @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $result" }
    return $result
}
function Read-Ui {
    Invoke-Adb @('shell','uiautomator','dump','/sdcard/gonic-library-test.xml') | Out-Null
    Invoke-Adb @('pull','/sdcard/gonic-library-test.xml',$uiFile) | Out-Null
    $script:tree = (Select-Xml -LiteralPath $uiFile -XPath '/hierarchy').Node
}
function Get-Id([string]$Id) {
    return $script:tree.SelectSingleNode("//node[@resource-id='io.github.gonicdrive:id/$Id']")
}
function Wait-Id([string]$Id, [string]$Text = '') {
    for ($attempt = 0; $attempt -lt 8; $attempt++) {
        Read-Ui
        $node = Get-Id $Id
        if ($null -ne $node -and $node.GetAttribute('enabled') -eq 'true' -and ($Text -eq '' -or $node.GetAttribute('text').Contains($Text))) {
            $refresh = Get-Id 'library_refresh'
            if ($Id.StartsWith('library_') -and $null -ne $refresh -and $refresh.GetAttribute('enabled') -ne 'true') { continue }
            return $node
        }
        $scroll = Get-Id 'settings_scroll'
        if ($null -eq $node -and $null -ne $scroll) {
            $bounds = [regex]::Matches($scroll.GetAttribute('bounds'), '\d+')
            $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
            $top = [int]$bounds[1].Value + 40
            $bottom = [int]$bounds[3].Value - 40
            if ($attempt -lt 4) { Invoke-Adb @('shell','input','swipe',"$x","$bottom","$x","$top",'220') | Out-Null }
            else { Invoke-Adb @('shell','input','swipe',"$x","$top","$x","$bottom",'220') | Out-Null }
        }
    }
    throw "Expected UI $Id containing '$Text'."
}
function Click-Node($Node) {
    if ($null -eq $Node) { throw 'Cannot click a missing node.' }
    if ($Node.GetAttribute('enabled') -ne 'true') { throw "Disabled control: $($Node.GetAttribute('resource-id'))" }
    $numbers = [regex]::Matches($Node.GetAttribute('bounds'), '\d+')
    $x = [int](([int]$numbers[0].Value + [int]$numbers[2].Value) / 2)
    $y = [int](([int]$numbers[1].Value + [int]$numbers[3].Value) / 2)
    Invoke-Adb @('shell','input','tap',"$x","$y") | Out-Null
}
function Click-Id([string]$Id) { Click-Node (Wait-Id $Id) }
function Click-Row([int]$Index = 0) {
    Read-Ui
    $rows = @((Get-Id 'library_list').ChildNodes)
    if ($Index -ge $rows.Count) { throw "Missing library row $Index" }
    Click-Node $rows[$Index]
}
function Set-Field([string]$Id, [string]$Value) {
    $node = Wait-Id $Id
    $length = $node.GetAttribute('text').Length + 5
    Click-Node $node
    Invoke-Adb @('shell','input','keyevent','123') | Out-Null
    Invoke-Adb (@('shell','input','keyevent') + @('67') * $length) | Out-Null
    Invoke-Adb @('shell','input','text',$Value) | Out-Null
    Invoke-Adb @('shell','input','keyevent','111') | Out-Null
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

Invoke-Adb @('reverse',"tcp:$DemoPort","tcp:$DemoPort") | Out-Null
Invoke-Adb @('shell','am','force-stop','io.github.gonicdrive') | Out-Null
Invoke-Adb @('shell','am','start','-n','io.github.gonicdrive/.MainActivity') | Out-Null
Click-Id 'settings_button'
Set-Field 'server_url' "http://127.0.0.1:$DemoPort/gonic"
Set-Field 'username' 'demo'
Set-Field 'password' 'gonic-demo123'
Invoke-Adb @('shell','input','keyevent','111') | Out-Null
Click-Id 'save_button'
Wait-Id 'library_button' | Out-Null
Click-Id 'library_button'
Wait-Id 'library_summary' '张专辑' | Out-Null
Assert-True ((Get-Id 'library_list').ChildNodes.Count -ge 2) 'Album browsing shows both fixture albums'
Assert-True ((Get-Id 'tab_albums').GetAttribute('selected') -eq 'true') 'Selected album tab is accessible'
Screenshot 'albums'
Click-Row 0
Wait-Id 'library_back' '返回专辑' | Out-Null
Wait-Id 'library_summary' '点击歌曲播放' | Out-Null
Assert-True ((Get-Id 'library_list').ChildNodes.Count -gt 0) 'Album detail contains playable songs'
Screenshot 'album-detail'
Click-Row 0
Wait-Id 'song_title' | Out-Null
$albumSong = (Get-Id 'song_title').GetAttribute('text')
Assert-True ($albumSong -ne '让音乐，随你出发') 'Choosing an album song returns to the player'
Click-Id 'queue_button'
Wait-Id 'library_summary' '点击歌曲切换播放' | Out-Null
Assert-True ((Get-Id 'library_list').ChildNodes.Count -gt 0) 'Album songs become the current queue'
Screenshot 'queue'
Click-Row 1
Wait-Id 'song_title' | Out-Null
$secondSong = (Get-Id 'song_title').GetAttribute('text')
Assert-True ($secondSong -ne $albumSong) 'Selecting a different queue item changes the current song'
Click-Id 'library_button'
Click-Id 'tab_songs'
Wait-Id 'library_summary' '点击歌曲播放本页列表' | Out-Null
Assert-True ((Get-Id 'library_play_all').GetAttribute('text') -eq '播放本页') 'Song pagination explains the playback scope'
Assert-True ((Get-Id 'library_previous_page').GetAttribute('enabled') -eq 'false') 'The first song page has no previous page'
Screenshot 'songs'
Assert-True ((Get-Id 'library_next_page').GetAttribute('enabled') -eq 'true') 'The 107-song fixture has a second song page'
Click-Id 'library_next_page'
Wait-Id 'library_summary' '本页 7 首' | Out-Null
Assert-True ((Get-Id 'library_previous_page').GetAttribute('enabled') -eq 'true') 'The second song page can return to the first'
Assert-True ((Get-Id 'library_next_page').GetAttribute('enabled') -eq 'false') 'The last song page has no next page'
Screenshot 'songs-page2'
Click-Id 'library_previous_page'
Wait-Id 'library_summary' '本页 100 首' | Out-Null
Assert-True ((Get-Id 'library_page').GetAttribute('text').Contains('第 1 页')) 'Previous page restores the first 100 songs'
Click-Id 'library_next_page'
Wait-Id 'library_summary' '本页 7 首' | Out-Null
Click-Id 'library_play_all'
Wait-Id 'song_title' | Out-Null
Assert-True ((Get-Id 'song_title').GetAttribute('text') -ne '让音乐，随你出发') 'Play song page creates a playable queue'
Assert-True ((Get-Id 'home_footer').GetAttribute('text').Contains('/ 7')) 'Playing the second page queues its seven songs only'
Click-Id 'library_button'
Click-Id 'tab_playlists'
Wait-Id 'library_summary' '个歌单' | Out-Null
Assert-True ((Get-Id 'library_list').ChildNodes.Count -gt 0) 'Playlist browsing shows server playlists'
Click-Row 0
Wait-Id 'library_back' '返回歌单' | Out-Null
Wait-Id 'library_summary' '点击歌曲播放' | Out-Null
Screenshot 'playlist-detail'
Click-Id 'library_play_all'
Wait-Id 'song_title' | Out-Null
$playlistFirst = (Get-Id 'song_title').GetAttribute('text')
Click-Id 'next_button'
Wait-Id 'song_title' | Out-Null
$playlistSecond = (Get-Id 'song_title').GetAttribute('text')
Assert-True ($playlistSecond -ne $playlistFirst) 'Playlist playback supports the existing next control'
Click-Id 'play_button'
Screenshot 'player'
Invoke-Adb @('shell','am','force-stop','io.github.gonicdrive') | Out-Null
Invoke-Adb @('shell','am','start','-n','io.github.gonicdrive/.MainActivity') | Out-Null
Wait-Id 'song_title' $playlistSecond | Out-Null
Assert-True ((Get-Id 'song_title').GetAttribute('text') -eq $playlistSecond) 'The chosen queue and song survive process restart'
Click-Id 'library_button'
Wait-Id 'library_summary' '张专辑' | Out-Null
Click-Row 0
Wait-Id 'library_back' '返回专辑' | Out-Null
Click-Id 'library_back'
Wait-Id 'library_title' '音乐库' | Out-Null
Assert-True ((Get-Id 'tab_albums').GetAttribute('selected') -eq 'true') 'Back from album detail returns to the album list'
Click-Id 'library_back'
Wait-Id 'library_button' | Out-Null
Assert-True ($null -ne (Get-Id 'play_button')) 'Back from the library returns to the original player'
Write-Output "Library emulator smoke test: $script:checks checks passed."

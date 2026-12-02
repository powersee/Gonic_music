param(
    [string]$AdbPath = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [string]$Device = 'emulator-5580',
    [int]$DemoPort = 8798
)
# Run after library-smoke.ps1; temporarily disconnect only this emulator's demo tunnel.
$ErrorActionPreference = 'Stop'
if ($Device -notlike 'emulator-*') { throw 'Use a disposable emulator only.' }
$outputDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'artifacts/library'
$uiFile = Join-Path $outputDir 'network-ui.xml'
function Adb([string[]]$Arguments) {
    $result = & $AdbPath -s $Device @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $result" }
}
. (Join-Path $PSScriptRoot 'ui-snapshot.ps1')
function Read-Ui {
    Save-UiSnapshot $AdbPath $Device $uiFile
    $script:tree = (Select-Xml -LiteralPath $uiFile -XPath '/hierarchy').Node
}
function Get-Id([string]$Id) { $script:tree.SelectSingleNode("//node[@resource-id='io.github.gonicdrive:id/$Id']") }
function Wait-Id([string]$Id, [string]$Text = '') {
    for ($attempt=0; $attempt -lt 20; $attempt++) {
        Read-Ui
        $node = Get-Id $Id
        $refresh = Get-Id 'library_refresh'
        if ($null -ne $refresh -and $refresh.GetAttribute('enabled') -ne 'true') { Start-Sleep -Milliseconds 250; continue }
        if ($null -ne $node -and $node.GetAttribute('enabled') -eq 'true' -and $node.GetAttribute('text').Contains($Text)) { return $node }
        Start-Sleep -Milliseconds 250
    }
    throw "Expected $Id containing '$Text'."
}
function Tap($Node) {
    if ($null -eq $Node) { throw 'Missing UI target.' }
    $bounds = [regex]::Matches($Node.GetAttribute('bounds'), '\d+')
    $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
    $y = [int](([int]$bounds[1].Value + [int]$bounds[3].Value) / 2)
    Adb @('shell','input','tap',"$x","$y")
}
function Get-RowLabels($ListNode) {
    $labels = @()
    foreach ($row in $ListNode.ChildNodes) {
        # Short windows can clip a row's text children; the row exposes its complete metadata.
        $description = $row.GetAttribute('content-desc')
        if (-not [string]::IsNullOrWhiteSpace($description)) { $labels += $description; continue }
        $parts = @()
        foreach ($textNode in $row.SelectNodes(".//node[@text!='']")) {
            $value = $textNode.GetAttribute('text')
            if (-not [string]::IsNullOrWhiteSpace($value)) { $parts += $value }
        }
        if ($parts.Count -gt 0) { $labels += ($parts -join ' / ') }
        elseif ($row.GetAttribute('content-desc') -ne '') { $labels += $row.GetAttribute('content-desc') }
    }
    return ,$labels
}
function First-RowTitle($ListNode) {
    if ($ListNode.ChildNodes.Count -eq 0) { return '' }
    $description = $ListNode.ChildNodes[0].GetAttribute('content-desc')
    if ($description -match '^\d+，([^，]+)') { return ($Matches[1] -replace '^(?:当前|播放中)\s*·\s*','') }
    $texts = $ListNode.ChildNodes[0].SelectNodes(".//node[@text!='']")
    if ($texts.Count -eq 0) { return '' }
    $titleIndex = if ($texts.Count -gt 1 -and $texts[0].GetAttribute('text') -match '^\d+$') { 1 } else { 0 }
    return ($texts[$titleIndex].GetAttribute('text') -replace '^\d+\.\s*','' -replace '^(?:当前|播放中)\s*·\s*','')
}

Adb @('reverse',"tcp:$DemoPort","tcp:$DemoPort")
Adb @('shell','am','force-stop','io.github.gonicdrive')
Adb @('shell','am','start','-n','io.github.gonicdrive/.MainActivity')
Tap (Wait-Id 'library_button')
Wait-Id 'library_summary' '张专辑' | Out-Null
$onlineRows = Get-RowLabels (Get-Id 'library_list')
if ($onlineRows.Count -eq 0) { throw 'The online smoke setup must have cached album rows first.' }
Tap ((Get-Id 'library_list').ChildNodes[0])
Wait-Id 'library_summary' '点击歌曲播放' | Out-Null
$onlineDetailRows = Get-RowLabels (Get-Id 'library_list')
$detailCount = $onlineDetailRows.Count
if ($detailCount -eq 0) { throw 'The selected album must have cached song metadata.' }
Tap (Wait-Id 'library_back' '返回专辑')
Wait-Id 'library_summary' '张专辑' | Out-Null
$returnedRows = Get-RowLabels (Get-Id 'library_list')
if ($returnedRows.Count -ne $onlineRows.Count -or ($returnedRows -join "`n") -ne ($onlineRows -join "`n")) {
    throw 'Returning from cached album detail changed the online album rows.'
}

try {
    Adb @('reverse','--remove',"tcp:$DemoPort")

    # Drop the whole process so LibraryRepository must restore the saved snapshot from disk.
    Adb @('shell','am','force-stop','io.github.gonicdrive')
    Adb @('shell','am','start','-n','io.github.gonicdrive/.MainActivity')
    Tap (Wait-Id 'library_button')
    Wait-Id 'library_summary' '张专辑' | Out-Null
    $offlineRows = Get-RowLabels (Get-Id 'library_list')
    if ($offlineRows.Count -ne $onlineRows.Count -or ($offlineRows -join "`n") -ne ($onlineRows -join "`n")) {
        throw 'Cold offline startup did not restore the same album rows from the persisted cache.'
    }
    Write-Output 'PASS: A cold process restores the persisted album snapshot for offline browsing'

    # A manual refresh must fail visibly without replacing the disk-restored snapshot.
    Tap (Wait-Id 'library_refresh')
    Wait-Id 'library_message' '网络更新失败，已保留现有内容；点击刷新重试' | Out-Null
    $afterRefreshRows = Get-RowLabels (Get-Id 'library_list')
    if ($afterRefreshRows.Count -ne $onlineRows.Count -or ($afterRefreshRows -join "`n") -ne ($onlineRows -join "`n")) {
        throw 'A failed manual refresh changed the persisted cached album rows.'
    }
    Write-Output 'PASS: Failed manual refresh shows the Chinese error and preserves rows'

    # Open a cached detail snapshot and select a row tied to that exact snapshot version.
    Tap ((Get-Id 'library_list').ChildNodes[0])
    Wait-Id 'library_summary' '点击歌曲播放' | Out-Null
    $detailRows = Get-Id 'library_list'
    $offlineDetailRows = Get-RowLabels $detailRows
    if ($offlineDetailRows.Count -ne $detailCount -or ($offlineDetailRows -join "`n") -ne ($onlineDetailRows -join "`n")) {
        throw 'Cached album detail rows changed after process restart.'
    }
    $selectedTitle = First-RowTitle $detailRows
    if ([string]::IsNullOrWhiteSpace($selectedTitle)) { throw 'Could not read the selected cached song title.' }
    Tap $detailRows.ChildNodes[0]
    Wait-Id 'song_title' $selectedTitle | Out-Null
    Write-Output 'PASS: Selecting a song reuses the exact displayed snapshot metadata (offline playback not asserted)'
} finally {
    Adb @('reverse',"tcp:$DemoPort","tcp:$DemoPort")
}

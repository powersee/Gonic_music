# Optional test APK snapshot runner avoids uiautomator's one-second idle requirement during playback.
function Save-UiSnapshot([string]$AdbPath, [string]$Device, [string]$Destination) {
    if ($Device -notlike 'emulator-*') { throw 'Use a disposable emulator only.' }
    $component = 'io.github.gonicdrive.test/io.github.gonicdrive.UiSnapshotInstrumentation'
    if ($null -eq $script:hasSnapshotRunner) {
        $runners = & $AdbPath -s $Device shell pm list instrumentation 2>&1
        if ($LASTEXITCODE -ne 0) { throw 'Could not inspect emulator test runners.' }
        $script:hasSnapshotRunner = ($runners -join "`n").Contains($component)
    }
    if ($script:hasSnapshotRunner) {
        $result = & $AdbPath -s $Device shell am instrument -w $component 2>&1
        if ($LASTEXITCODE -ne 0 -or ($result -join "`n") -notmatch 'PASS: window snapshot') {
            throw "UI snapshot failed: $result"
        }
        $remote = '/sdcard/Android/data/io.github.gonicdrive.test/files/window.xml'
    } else {
        $remote = '/sdcard/gonic-smoke-window.xml'
        $result = & $AdbPath -s $Device shell uiautomator dump $remote 2>&1
        if ($LASTEXITCODE -ne 0 -or ($result -join "`n") -notmatch 'dumped to:') {
            throw 'UI could not become idle. Build/install assembleDebugAndroidTest to enable playback-safe snapshots.'
        }
    }
    & $AdbPath -s $Device pull $remote $Destination 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not retrieve UI snapshot.' }
}

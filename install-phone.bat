@echo off
setlocal EnableExtensions EnableDelayedExpansion
title Install Photo Library APK

set "APK=%~dp0app\build\outputs\apk\debug\app-debug.apk"
set "CHECK_ONLY="
if /i "%~1"=="--check" set "CHECK_ONLY=1"

if not exist "%APK%" (
    echo ERROR: app\build\outputs\apk\debug\app-debug.apk was not found. Build the debug APK first.
    goto failed
)

set "ADB="
if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if not defined ADB if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB for /f "delims=" %%A in ('where adb.exe 2^>nul') do if not defined ADB set "ADB=%%A"
if not defined ADB (
    echo ERROR: adb.exe was not found. Install Android SDK Platform-Tools.
    goto failed
)

echo APK: %APK%
echo ADB: %ADB%
echo.
set "DEVICE_LIST=%TEMP%\img-search-adb-%RANDOM%-%RANDOM%.txt"
"%ADB%" devices > "%DEVICE_LIST%" 2>&1
if errorlevel 1 (
    type "%DEVICE_LIST%"
    del /q "%DEVICE_LIST%" >nul 2>&1
    echo ERROR: Unable to list ADB devices.
    goto failed
)
type "%DEVICE_LIST%"
set "COUNT=0"
for /f "usebackq skip=1 tokens=1,2" %%A in ("%DEVICE_LIST%") do (
    if "%%B"=="device" (
        set "SERIAL=%%A"
        if /i not "!SERIAL:~0,9!"=="emulator-" (
            set /a COUNT+=1 >nul
            set "DEVICE_!COUNT!=%%A"
        )
    )
)
del /q "%DEVICE_LIST%" >nul 2>&1

if !COUNT! EQU 0 (
    echo ERROR: No authorized phone is online. Emulators are ignored.
    echo Check wireless debugging, the ADB connection and the phone authorization prompt.
    goto failed
)
if !COUNT! EQU 1 (
    set "TARGET=!DEVICE_1!"
    goto install
)

:choose
echo.
echo Select a phone:
for /l %%N in (1,1,!COUNT!) do echo   %%N. !DEVICE_%%N!
set "CHOICE="
set /p "CHOICE=Enter the phone number: "
set "TARGET="
for /l %%N in (1,1,!COUNT!) do if "!CHOICE!"=="%%N" set "TARGET=!DEVICE_%%N!"
if not defined TARGET (
    echo Invalid selection.
    goto choose
)

:install
echo.
echo Phone: !TARGET!
if defined CHECK_ONLY (
    echo CHECK PASSED: APK and connected phone are ready. No installation performed.
    exit /b 0
)
echo Installing APK. Existing app data will be kept.
"%ADB%" -s "!TARGET!" install -r "%APK%"
if errorlevel 1 (
    echo.
    echo ERROR: Installation failed. See the ADB message above.
    goto failed
)
echo.
echo Installation completed successfully.
pause
exit /b 0

:failed
echo.
if not defined CHECK_ONLY pause
exit /b 1

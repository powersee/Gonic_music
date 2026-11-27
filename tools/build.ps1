#Requires -Version 5.1
<#
.SYNOPSIS
Build GonicDrive using local JDK 17 and Android SDK 35.
.EXAMPLE
pwsh -NoProfile -ExecutionPolicy Bypass -File .\tools\build.ps1 :app:assembleDebug
.EXAMPLE
pwsh -NoProfile -ExecutionPolicy Bypass -File .\tools\build.ps1 --version
.NOTES
All environment changes are process-scoped. Tool downloads and writable caches stay
under .tools. Existing user-level Gradle caches are read only while being copied.
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$JdkPath,
    [string]$SdkPath,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$GradleArguments
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$projectRoot = Split-Path -Parent $PSScriptRoot
$toolsRoot = Join-Path $projectRoot '.tools'
$projectGradleHome = Join-Path $toolsRoot 'gradle-home'
$previousGradleHome = $env:GRADLE_USER_HOME
$gradleVersion = '9.6.0'

function Test-Jdk17([string]$Candidate) {
    if (-not $Candidate -or -not (Test-Path -LiteralPath (Join-Path $Candidate 'bin\javac.exe'))) {
        return $false
    }
    $releaseFile = Join-Path $Candidate 'release'
    if (-not (Test-Path -LiteralPath $releaseFile)) { return $false }
    $versionLine = Get-Content -LiteralPath $releaseFile | Where-Object { $_ -match '^JAVA_VERSION=' } | Select-Object -First 1
    return $null -ne $versionLine -and $versionLine -match '^JAVA_VERSION="17(?:\.|\+|")'
}

if ($JdkPath) {
    if (-not (Test-Jdk17 $JdkPath)) { throw '-JdkPath must point to a complete JDK 17 installation.' }
    $selectedJdk = (Resolve-Path -LiteralPath $JdkPath).Path
} else {
    $jdkCandidates = @($env:JAVA_HOME)
    $jdkRoots = @(
        (Join-Path $env:USERPROFILE '.jdks'),
        (Join-Path $env:USERPROFILE '.gradle\jdks'),
        (Join-Path $env:ProgramFiles 'Eclipse Adoptium'),
        (Join-Path $env:ProgramFiles 'Java')
    )
    foreach ($jdkRoot in $jdkRoots) {
        if (Test-Path -LiteralPath $jdkRoot) {
            $jdkCandidates += @(Get-ChildItem -LiteralPath $jdkRoot -Directory | Sort-Object Name | ForEach-Object { $_.FullName })
        }
    }
    $jdkCandidates += Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'
    $selectedJdk = $jdkCandidates | Where-Object { Test-Jdk17 $_ } | Select-Object -First 1
    if (-not $selectedJdk) {
        throw 'JDK 17 was not found. Supply -JdkPath; this script does not install or change a global JDK.'
    }
}

$localPropertiesPath = Join-Path $projectRoot 'local.properties'
$sdkCandidates = @($SdkPath)
if (-not $SdkPath) {
    $sdkCandidates += @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    if (Test-Path -LiteralPath $localPropertiesPath) {
        $sdkLine = Get-Content -LiteralPath $localPropertiesPath | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($sdkLine) { $sdkCandidates += ($sdkLine.Substring(8).Replace('\:', ':').Replace('\\', '\')) }
    }
    $sdkCandidates += Join-Path $env:LOCALAPPDATA 'Android\Sdk'
}
$selectedSdk = $sdkCandidates | Where-Object {
    $_ -and (Test-Path -LiteralPath (Join-Path $_ 'platforms\android-35\android.jar')) -and
    (Test-Path -LiteralPath (Join-Path $_ 'build-tools\36.0.0\aapt2.exe'))
} | Select-Object -First 1
if (-not $selectedSdk) {
    throw 'Android SDK needs platform android-35 and build-tools 36.0.0. Supply -SdkPath; no global SDK is installed by this script.'
}
$selectedSdk = (Resolve-Path -LiteralPath $selectedSdk).Path

New-Item -ItemType Directory -Path $projectGradleHome -Force | Out-Null
$projectTemp = Join-Path $toolsRoot 'tmp'
$projectAndroidHome = Join-Path $toolsRoot 'android-home'
New-Item -ItemType Directory -Path $projectTemp, $projectAndroidHome -Force | Out-Null
$env:JAVA_HOME = $selectedJdk
$env:ANDROID_HOME = $selectedSdk
$env:ANDROID_SDK_ROOT = $selectedSdk
$env:ANDROID_USER_HOME = Join-Path $projectAndroidHome '.android'
$env:ANDROID_PREFS_ROOT = $projectAndroidHome
$env:GRADLE_USER_HOME = $projectGradleHome
$env:TEMP = $projectTemp
$env:TMP = $projectTemp
$env:PATH = (Join-Path $selectedJdk 'bin') + [IO.Path]::PathSeparator + $env:PATH
# Use a project-local writable cache, including when a caller had configured a shared cache.
Remove-Item Env:GRADLE_RO_DEP_CACHE -ErrorAction SilentlyContinue

$propertiesLines = @()
if (Test-Path -LiteralPath $localPropertiesPath) {
    $propertiesLines = @(Get-Content -LiteralPath $localPropertiesPath | Where-Object { $_ -notmatch '^sdk\.dir=' })
}
$propertiesLines += 'sdk.dir=' + $selectedSdk.Replace('\', '/').Replace(':', '\:')
[IO.File]::WriteAllLines($localPropertiesPath, [string[]]$propertiesLines, [Text.UTF8Encoding]::new($false))

# Wrapper distributions may be reused by copying them; never run a distribution
# with its global Gradle user home and never copy cache locks.
$cacheSources = @($previousGradleHome, (Join-Path $env:USERPROFILE '.gradle')) |
    Where-Object { $_ -and ([IO.Path]::GetFullPath($_).TrimEnd('\') -ne $projectGradleHome.TrimEnd('\')) } |
    Select-Object -Unique
$distributionName = 'gradle-' + $gradleVersion + '-bin'
$distributionDirectory = 'gradle-' + $gradleVersion
foreach ($cacheSource in $cacheSources) {
    $sourceDistributions = Join-Path $cacheSource ('wrapper\dists\' + $distributionName)
    if (-not (Test-Path -LiteralPath $sourceDistributions)) { continue }
    foreach ($hashDirectory in Get-ChildItem -LiteralPath $sourceDistributions -Directory) {
        $sourceDistribution = Join-Path $hashDirectory.FullName $distributionDirectory
        if (-not (Test-Path -LiteralPath (Join-Path $sourceDistribution 'bin\gradle.bat'))) { continue }
        $targetHashDirectory = Join-Path $projectGradleHome ('wrapper\dists\' + $distributionName + '\' + $hashDirectory.Name)
        $targetDistribution = Join-Path $targetHashDirectory $distributionDirectory
        $readyMarker = Join-Path $targetHashDirectory ($distributionName + '.zip.ok')
        if (-not (Test-Path -LiteralPath $readyMarker)) {
            Write-Host "Reusing cached Gradle $gradleVersion in the project directory..."
            New-Item -ItemType Directory -Path $targetHashDirectory -Force | Out-Null
            Copy-Item -LiteralPath $sourceDistribution -Destination $targetHashDirectory -Recurse -Force
            New-Item -ItemType File -Path $readyMarker -Force | Out-Null
        }
    }
}

if (-not $GradleArguments -or $GradleArguments.Count -eq 0) { $GradleArguments = @(':app:assembleDebug') }
$informationOnly = @('--version', '-v', '--help', '-h') | Where-Object { $GradleArguments -contains $_ }
$seedMarker = Join-Path $projectGradleHome '.dependency-cache-seeded'
if (-not $informationOnly -and -not (Test-Path -LiteralPath $seedMarker)) {
    foreach ($cacheSource in $cacheSources) {
        $sourceModules = Join-Path $cacheSource 'caches\modules-2'
        if (-not (Test-Path -LiteralPath (Join-Path $sourceModules 'files-2.1'))) { continue }
        Write-Host 'Copying existing dependency cache into .tools (first build only)...'
        foreach ($cachePart in @('files-2.1', 'metadata-2.107')) {
            $sourcePart = Join-Path $sourceModules $cachePart
            if (-not (Test-Path -LiteralPath $sourcePart)) { continue }
            $targetPart = Join-Path $projectGradleHome ('caches\modules-2\' + $cachePart)
            New-Item -ItemType Directory -Path $targetPart -Force | Out-Null
            Copy-Item -Path (Join-Path $sourcePart '*') -Destination $targetPart -Recurse -Force -Exclude '*.lock', 'gc.properties'
        }
        New-Item -ItemType File -Path $seedMarker -Force | Out-Null
        break
    }
}

Write-Host "JAVA_HOME=$env:JAVA_HOME"
Write-Host "ANDROID_HOME=$env:ANDROID_HOME"
Write-Host "GRADLE_USER_HOME=$env:GRADLE_USER_HOME"
Push-Location $projectRoot
try {
    & (Join-Path $projectRoot 'gradlew.bat') --no-daemon @GradleArguments
    $gradleExitCode = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $gradleExitCode

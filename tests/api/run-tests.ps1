param(
    [string]$JavaBin = 'C:\Program Files\Android\Android Studio\jbr\bin'
)

$ErrorActionPreference = 'Stop'
$compiler = Join-Path $JavaBin 'javac.exe'
$runtime = Join-Path $JavaBin 'java.exe'
if (-not (Test-Path -LiteralPath $compiler) -or -not (Test-Path -LiteralPath $runtime)) {
    throw 'Set -JavaBin to a JDK 9+ bin directory containing javac.exe and java.exe.'
}

$workspace = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$output = Join-Path $PSScriptRoot 'build'
$classes = Join-Path $output 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$sourceRoot = Join-Path $workspace 'app/src/main/java/io/github/gonicdrive/api'
$apiSources = @('ServerConfig.java', 'Song.java', 'Album.java', 'Playlist.java', 'GonicClient.java') |
    ForEach-Object { Join-Path $sourceRoot $_ }

$apiLog = Join-Path $output 'compile-api.log'
$testLog = Join-Path $output 'compile-tests.log'
'Compiling API: javac --release 8 -encoding UTF-8 -Xlint:all,-options' |
    Set-Content -LiteralPath $apiLog -Encoding UTF8
& $compiler '-J-Duser.language=en' '-J-Dfile.encoding=UTF-8' '--release' '8' '-encoding' 'UTF-8' '-Xlint:all,-options' '-d' $classes @apiSources 2>&1 |
    Tee-Object -FilePath $apiLog -Append
if ($LASTEXITCODE -ne 0) { throw "API compilation failed ($LASTEXITCODE)." }
'API compilation succeeded.' | Tee-Object -FilePath $apiLog -Append
'Compiling JVM tests: javac --release 8 -encoding UTF-8 -Xlint:all,-options' |
    Set-Content -LiteralPath $testLog -Encoding UTF8
& $compiler '-J-Duser.language=en' '-J-Dfile.encoding=UTF-8' '--release' '8' '-encoding' 'UTF-8' '-Xlint:all,-options' '-cp' $classes '-d' $classes (Join-Path $PSScriptRoot 'GonicClientTest.java') 2>&1 |
    Tee-Object -FilePath $testLog -Append
if ($LASTEXITCODE -ne 0) { throw "Test compilation failed ($LASTEXITCODE)." }
'JVM test compilation succeeded.' | Tee-Object -FilePath $testLog -Append

& $runtime '-Dfile.encoding=UTF-8' '-cp' $classes 'GonicClientTest' 2>&1 |
    Tee-Object -FilePath (Join-Path $output 'test-results.log')
if ($LASTEXITCODE -ne 0) { throw "API tests failed ($LASTEXITCODE)." }

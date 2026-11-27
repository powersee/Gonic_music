@rem Copyright 2015 the original author or authors.
@rem Licensed under the Apache License, Version 2.0.
@rem https://www.apache.org/licenses/LICENSE-2.0
@rem SPDX-License-Identifier: Apache-2.0
@if "%DEBUG%"=="" @echo off
setlocal EnableExtensions
set "APP_HOME=%~dp0"
for %%i in ("%APP_HOME%.") do set "APP_HOME=%%~fi"
set "GRADLE_USER_HOME=%APP_HOME%\.tools\gradle-home"
set DEFAULT_JVM_OPTS="-Xmx64m" "-Xms64m"

if defined JAVA_HOME goto findJavaFromJavaHome
set "JAVA_EXE=java.exe"
%JAVA_EXE% -version >NUL 2>&1
if %ERRORLEVEL% equ 0 goto execute
echo ERROR: JAVA_HOME is not set. Run tools\build.ps1 to locate JDK 17. 1>&2
goto fail

:findJavaFromJavaHome
set "JAVA_HOME=%JAVA_HOME:"=%"
set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if exist "%JAVA_EXE%" goto execute
echo ERROR: JAVA_HOME does not contain bin\java.exe. 1>&2
goto fail

:execute
"%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=gradlew" -classpath "%APP_HOME%\gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
set "EXIT_CODE=%ERRORLEVEL%"
endlocal & exit /b %EXIT_CODE%

:fail
endlocal & exit /b 1

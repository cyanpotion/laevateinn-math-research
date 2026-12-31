@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0.." || exit /b 1
if exist "%CD%\.jdk\temurin-25\bin\javac.exe" (
    set "JAVA_HOME=%CD%\.jdk\temurin-25"
    set "PATH=%CD%\.jdk\temurin-25\bin;%PATH%"
)
call ".\mvnw.cmd" %*
set "mavenExitCode=%errorlevel%"
popd
exit /b %mavenExitCode%

@echo off
chcp 65001 >nul
cd /d "%~dp0"
title ModelCore - Java Build
setlocal EnableExtensions DisableDelayedExpansion
set "CLI=%~dp0cli\build\libs\ModelCore-CLI.jar"
if not exist "%CLI%" (
    echo [ModelCore] CLI JAR not found. Building the Java production CLI...
    call "%~dp0gradlew.bat" :modelcore-cli:jar --no-daemon
    if errorlevel 1 exit /b %errorlevel%
)
set "COMMAND=build"
set "PROFILE="
set "FORWARD=%*"
if /I "%~1"=="native" (
    set "COMMAND=native"
    set "FORWARD=%2 %3 %4 %5 %6 %7 %8 %9"
)
if /I "%~1"=="check" (
    set "COMMAND=check"
    set "FORWARD=%2 %3 %4 %5 %6 %7 %8 %9"
)
if /I "%~1"=="--native-only" (
    echo [ModelCore] --native-only is mapped to Java's --profile native-only.
    set "COMMAND=build"
    set "PROFILE=--profile native-only"
    set "FORWARD=%2 %3 %4 %5 %6 %7 %8 %9"
)
where java >nul 2>&1
if errorlevel 1 (
    echo [ModelCore] Java 21 or newer is required and was not found on PATH.
    exit /b 9009
)
java -jar "%CLI%" %COMMAND% %PROFILE% %FORWARD%
set "CODE=%ERRORLEVEL%"
exit /b %CODE%

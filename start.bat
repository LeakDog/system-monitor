@echo off
setlocal
cd /d "%~dp0"
chcp 65001 >nul
set "JAVA=java.exe"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
if exist "%~dp0.tools\jdk-21\bin\java.exe" set "JAVA=%~dp0.tools\jdk-21\bin\java.exe"
set "TEMP=%~dp0.cache\tmp"
set "TMP=%TEMP%"
if not exist "%TEMP%" mkdir "%TEMP%"
if not exist "target\system-monitor-1.0.0.jar" (
    echo Build first: powershell -ExecutionPolicy Bypass -File build.ps1
    exit /b 1
)
if not defined MONITOR_JAVA_OPTS set "MONITOR_JAVA_OPTS=-Xms64m -Xmx384m"
"%JAVA%" %MONITOR_JAVA_OPTS% -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Djava.awt.headless=true "-Djava.io.tmpdir=%TEMP%" -jar target\system-monitor-1.0.0.jar %*
exit /b %errorlevel%

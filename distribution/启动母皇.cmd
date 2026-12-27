@echo off
setlocal
chcp 65001 >nul
set "NODE_OPTIONS="
if not "%MW_KEEP_API_KEY%"=="1" set "MW_API_KEY="
set "NODE=node"
if exist "%~dp0runtime\node.exe" set "NODE=%~dp0runtime\node.exe"
"%NODE%" "%~dp0launch.mjs" %*
set "RESULT=%ERRORLEVEL%"
if not "%RESULT%"=="0" if "%~1"=="" pause
exit /b %RESULT%

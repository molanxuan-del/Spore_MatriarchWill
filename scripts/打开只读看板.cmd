@echo off
setlocal
chcp 65001 >nul
set "NODE_OPTIONS="
set "MW_API_KEY="
set "NODE=node"
if exist "%~dp0..\runtime\node.exe" set "NODE=%~dp0..\runtime\node.exe"
set "WORLD=%~1"
if not defined WORLD set /p "WORLD=请输入存档目录（无需引号） "
if not defined WORLD exit /b 1
"%NODE%" "%~dp0desktop.mjs" --open --world "%WORLD%"
pause

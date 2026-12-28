@echo off
setlocal
chcp 65001 >nul
set "NODE_OPTIONS="
set "MW_API_KEY="
set "NODE=node"
if exist "%~dp0..\runtime\node.exe" set "NODE=%~dp0..\runtime\node.exe"
set "WORLD=%~1"
if not defined WORLD set /p "WORLD=请输入存档目录（无需引号；直接回车打开离线只读观察台） "
if not defined WORLD (
  start "" "%~dp0..\dashboard\母皇意志-观察台.html"
  exit /b 0
)
"%NODE%" "%~dp0desktop.mjs" --open --world "%WORLD%"
pause

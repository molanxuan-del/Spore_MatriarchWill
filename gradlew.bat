@echo off
rem Source-only checkout. Bootstrap the pinned local distribution without a wrapper JAR.
setlocal
node "%~dp0build-source.cjs" %*
exit /b %ERRORLEVEL%

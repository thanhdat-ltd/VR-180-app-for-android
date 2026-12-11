@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\convert.ps1" %*
pause

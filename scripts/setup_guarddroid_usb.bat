@echo off
chcp 65001 >nul
title GuardDroid Setup
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0setup_guarddroid_usb.ps1" %*
echo.
pause

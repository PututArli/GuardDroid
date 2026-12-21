@echo off
title GuardDroid - Installer & Setup Lengkap Otomatis (GuardDroid + Shizuku)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0setup_guarddroid_usb.ps1" %*
echo.
pause

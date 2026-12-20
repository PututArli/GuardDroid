@echo off
setlocal enabledelayedexpansion
title GuardDroid - Setup USB ADB & Shizuku (Tahan Wi-Fi Mati)
color 0A

echo ===================================================================
echo   GuardDroid USB Setup - Auto Izin Permanen + Shizuku Mode USB
echo ===================================================================
echo.

:: Find adb.exe (prefer Android SDK platform-tools, fallback to PATH)
set "ADB_BIN=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not exist "%ADB_BIN%" (
    for /f "delims=" %%i in ('where adb 2^>nul') do (
        set "ADB_BIN=%%i"
        goto :found_adb
    )
    echo [ERROR] adb.exe tidak ditemukan di PATH maupun Android SDK.
    pause
    exit /b 1
)
:found_adb
echo [OK] Menggunakan ADB: "%ADB_BIN%"
echo.

echo [1/4] Merestart server ADB agar tidak bentrok...
"%ADB_BIN%" kill-server >nul 2>&1
"%ADB_BIN%" start-server >nul 2>&1

:wait_device
set "DEV_STATE="
for /f "skip=1 tokens=1,2" %%a in ('"%ADB_BIN%" devices') do (
    if not "%%a"=="" (
        set "DEV_ID=%%a"
        set "DEV_STATE=%%b"
        goto :check_state
    )
)

echo [MENUNGGU] Colokkan kabel USB HP Anda (mode Transfer File / MTP) dan aktifkan USB Debugging...
timeout /t 3 /nobreak >nul
goto :wait_device

:check_state
if /i "%DEV_STATE%"=="unauthorized" (
    echo.
    echo [PERLU KONFIRMASI DI LAYAR HP]
    echo Perangkat %DEV_ID% terdeteksi tetapi statusnya UNAUTHORIZED!
    echo  1. Buka kunci layar HP Anda sekarang.
    echo  2. Centang "Selalu izinkan dari komputer ini" (Always allow).
    echo  3. Ketuk "IZINKAN" / "ALLOW".
    echo  (Jika pop-up tidak muncul: matikan lalu nyalakan lagi USB Debugging di HP,
    echo   atau ketuk "Cabut otorisasi proses debug USB" lalu colok ulang kabel.)
    echo.
    timeout /t 3 /nobreak >nul
    goto :wait_device
)
if /i "%DEV_STATE%"=="offline" (
    echo [OFFLINE] Perangkat %DEV_ID% offline. Cabut lalu colok ulang kabel USB...
    timeout /t 3 /nobreak >nul
    goto :wait_device
)
if /i not "%DEV_STATE%"=="device" (
    echo [STATUS: %DEV_STATE%] Menunggu perangkat siap...
    timeout /t 3 /nobreak >nul
    goto :wait_device
)

echo [OK] Perangkat terotorisasi: %DEV_ID%
echo.

:: Optional: install newest APK in dist\ if GuardDroid isn't installed or older
set "SCRIPT_DIR=%~dp0"
for /f "delims=" %%f in ('dir /b /o-n "%SCRIPT_DIR%..\dist\GuardDroid-*.apk" 2^>nul') do (
    set "LATEST_APK=%SCRIPT_DIR%..\dist\%%f"
    goto :install_apk
)
goto :grant_perms

:install_apk
echo [2/4] Memasang APK terbaru: %LATEST_APK%
"%ADB_BIN%" -s %DEV_ID% install -r "%LATEST_APK%"
echo.

:grant_perms
echo [3/4] Memberikan seluruh izin GuardDroid + izin permanen WRITE_SECURE_SETTINGS...
"%ADB_BIN%" -s %DEV_ID% shell appops set com.guarddroid.app ACCESS_RESTRICTED_SETTINGS allow
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.RECEIVE_SMS
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.SEND_SMS
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.ACCESS_FINE_LOCATION
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.ACCESS_COARSE_LOCATION
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.ACCESS_BACKGROUND_LOCATION
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.READ_PHONE_STATE
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.POST_NOTIFICATIONS
"%ADB_BIN%" -s %DEV_ID% shell pm grant com.guarddroid.app android.permission.WRITE_SECURE_SETTINGS
"%ADB_BIN%" -s %DEV_ID% shell dumpsys deviceidle whitelist +com.guarddroid.app
echo [OK] Izin permanen selesai diterapkan.
echo.

echo [4/4] Menyalakan Shizuku mode USB (TAHAN WI-FI MATI)...
"%ADB_BIN%" -s %DEV_ID% shell "[ -f /sdcard/Android/data/moe.shizuku.privileged.api/start.sh ]" && (
    "%ADB_BIN%" -s %DEV_ID% shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
    echo [OK] Shizuku berhasil dinyalakan lewat USB! Kabel boleh dicabut dan Shizuku tetap hidup walau Wi-Fi dimatikan.
) || (
    echo [INFO] File start.sh Shizuku belum ditemukan. Pastikan aplikasi Shizuku sudah terpasang dan pernah dibuka minimal 1 kali.
)

echo.
echo ===================================================================
echo   SELESAI! Anda boleh mencabut kabel USB sekarang.
echo   Buka GuardDroid ^> Pengaturan ^> Hubungkan Shizuku ^> Uji Nyalakan Radio.
echo ===================================================================
pause

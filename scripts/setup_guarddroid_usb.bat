@echo off
setlocal enabledelayedexpansion
title GuardDroid - Setup USB Otomatis (Izin Permanen + Shizuku)

echo ===================================================================
echo   GuardDroid - Setup USB Otomatis (Tahan Wi-Fi Mati)
echo ===================================================================
echo.

set "ADB_BIN=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if exist "%ADB_BIN%" goto :found_adb

for /f "usebackq delims=" %%i in (`where adb 2^>nul`) do (
    set "ADB_BIN=%%i"
    goto :found_adb
)

echo [ERROR] adb.exe tidak ditemukan di PC ini.
echo Instal Android SDK Platform-Tools terlebih dahulu.
echo.
pause
exit /b 1

:found_adb
echo [OK] ADB ditemukan: %ADB_BIN%
echo.

echo [1/4] Menyiapkan server ADB...
"%ADB_BIN%" kill-server >nul 2>&1
"%ADB_BIN%" start-server >nul 2>&1
echo [OK] Server ADB siap.
echo.

set "TMP_DEV=%TEMP%\guarddroid_adb_devices.txt"
set "WAIT_COUNT=0"

:wait_device
set "DEV_ID="
set "DEV_STATE="
"%ADB_BIN%" devices > "%TMP_DEV%" 2>&1

for /f "usebackq skip=1 tokens=1,2" %%a in ("%TMP_DEV%") do (
    if not "%%a"=="" if not "%%b"=="" (
        set "DEV_ID=%%a"
        set "DEV_STATE=%%b"
        goto :check_state
    )
)

set /a WAIT_COUNT+=1
if !WAIT_COUNT! NEQ 1 goto :wait_tick
echo [MENUNGGU HP] Colokkan HP ke PC pakai kabel data USB:
echo   1. Di HP, buka Pengaturan ^> Opsi Pengembang ^> aktifkan USB Debugging.
echo   2. Saat kabel dicolok, pilih mode Transfer File / MTP di HP.
echo   3. Pastikan layar HP dalam keadaan terbuka, tidak terkunci.
echo.

:wait_tick
echo     Menunggu perangkat terdeteksi... [tekan Ctrl+C untuk batal]
ping -n 4 127.0.0.1 >nul
goto :wait_device

:check_state
if /i "%DEV_STATE%"=="unauthorized" goto :state_unauth
if /i "%DEV_STATE%"=="offline" goto :state_offline
if /i "%DEV_STATE%"=="device" goto :state_ready

echo [INFO] Status perangkat %DEV_ID%: %DEV_STATE%. Menunggu siap...
ping -n 4 127.0.0.1 >nul
goto :wait_device

:state_unauth
echo.
echo [PERLU IZIN DI LAYAR HP] Perangkat %DEV_ID% terdeteksi, status: UNAUTHORIZED
echo   1. Buka kunci layar HP Anda sekarang.
echo   2. Pada pop-up "Izinkan proses debug USB?", centang "Selalu izinkan".
echo   3. Ketuk tombol "IZINKAN" / "ALLOW".
echo.
echo   Jika pop-up tidak muncul di HP:
echo   - Buka Opsi Pengembang ^> ketuk "Cabut otorisasi proses debug USB"
echo   - Matikan lalu nyalakan lagi USB Debugging, lalu cabut-colok kabel.
echo.
ping -n 5 127.0.0.1 >nul
goto :wait_device

:state_offline
echo [OFFLINE] Perangkat %DEV_ID% offline. Cabut lalu colok ulang kabel USB...
ping -n 4 127.0.0.1 >nul
goto :wait_device

:state_ready
if exist "%TMP_DEV%" del /f /q "%TMP_DEV%" >nul 2>&1
echo [OK] HP terhubung dan terotorisasi: %DEV_ID%
echo.

set "SCRIPT_DIR=%~dp0"
set "LATEST_APK="
for /f "usebackq delims=" %%f in (`dir /b /o-d "%SCRIPT_DIR%..\dist\GuardDroid-*.apk" 2^>nul`) do (
    set "LATEST_APK=%SCRIPT_DIR%..\dist\%%f"
    goto :got_apk
)

:got_apk
if not defined LATEST_APK goto :skip_apk
echo [2/4] Memasang GuardDroid terbaru: %LATEST_APK%
"%ADB_BIN%" -s %DEV_ID% install -r "%LATEST_APK%"
if errorlevel 1 (
    echo [INFO] Instalasi dilewati atau gagal - pastikan GuardDroid sudah terpasang di HP.
) else (
    echo [OK] APK GuardDroid terpasang.
)
echo.
goto :grant_perms

:skip_apk
echo [2/4] File APK di folder dist tidak ditemukan, lanjut ke pemberian izin...
echo.

:grant_perms
echo [3/4] Memberikan semua izin GuardDroid + izin permanen WRITE_SECURE_SETTINGS...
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
echo [OK] Seluruh izin permanen selesai diberikan.
echo.

echo [4/4] Menyalakan Shizuku mode USB [TAHAN WI-FI MATI]...
"%ADB_BIN%" -s %DEV_ID% shell test -f /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
if errorlevel 1 goto :no_shizuku
"%ADB_BIN%" -s %DEV_ID% shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
echo [OK] Shizuku aktif via USB! Tetap hidup walau kabel dicabut dan Wi-Fi dimatikan.
goto :done

:no_shizuku
echo [INFO] Skrip Shizuku belum ada di HP.
echo        Jika ingin memakai Shizuku: pasang aplikasi Shizuku, buka sekali, lalu jalankan skrip ini lagi.

:done
echo.
echo ===================================================================
echo   SELESAI! Kabel USB sekarang boleh dicabut.
echo   Langkah terakhir di HP Anda:
echo     1. Buka GuardDroid ^> Beranda ^> pastikan status "Perangkat Aman".
echo     2. Buka Pengaturan ^> ketuk "Hubungkan Shizuku" ^> "Uji Nyalakan Radio".
echo     3. Khusus Xiaomi/POCO/Redmi: aktifkan juga "USB Debugging Setelan Keamanan".
echo ===================================================================
echo.
pause
endlocal

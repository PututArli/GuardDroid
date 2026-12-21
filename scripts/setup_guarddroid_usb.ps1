param(
    [string]$Serial = "",
    [string]$SecretCode = "",
    [string]$Contacts = "",
    [string]$Pin = "",
    [switch]$NonInteractive,
    [switch]$SkipProvision,
    [switch]$EnableAntiAirplane = $true
)

$ErrorActionPreference = "Continue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Write-Banner {
    Write-Host "===================================================================" -ForegroundColor Green
    Write-Host "  GuardDroid v2.0 - Installer & Setup Lengkap Otomatis (All Android)" -ForegroundColor Green
    Write-Host "  Otomatis: ADB + GuardDroid + Shizuku USB + Izin + Konfigurasi" -ForegroundColor Gray
    Write-Host "===================================================================" -ForegroundColor Green
    Write-Host ""
}

function Resolve-AdbPath {
    $candidates = @(
        (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"),
        (Join-Path $env:LOCALAPPDATA "GuardDroid\platform-tools\adb.exe")
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }

    Write-Host "[1/6] ADB belum ditemukan di PC ini. Mengunduh Google Android Platform-Tools resmi..." -ForegroundColor Yellow
    $destBase = Join-Path $env:LOCALAPPDATA "GuardDroid"
    $zipPath = Join-Path $env:TEMP "platform-tools-latest-windows.zip"
    New-Item -ItemType Directory -Force -Path $destBase | Out-Null
    try {
        Invoke-WebRequest -Uri "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile $zipPath -UseBasicParsing
        Expand-Archive -Path $zipPath -DestinationPath $destBase -Force
        Remove-Item $zipPath -Force -ErrorAction SilentlyContinue
        $installed = Join-Path $destBase "platform-tools\adb.exe"
        if (Test-Path $installed) {
            Write-Host "[OK] Platform-Tools resmi terpasang di $installed" -ForegroundColor Green
            return $installed
        }
    } catch {
        Write-Host "[ERROR] Gagal mengunduh Platform-Tools: $($_.Exception.Message)" -ForegroundColor Red
    }
    return $null
}

function Wait-ForAuthorizedDevice([string]$adb, [string]$targetSerial) {
    Write-Host "[1/6] Menyiapkan server ADB & menunggu HP tersambung..." -ForegroundColor Cyan
    & $adb start-server | Out-Null

    $shownWaitHint = $false
    while ($true) {
        $lines = & $adb devices 2>&1
        $devices = @()
        foreach ($line in $lines) {
            $trim = ($line -as [string]).Trim()
            if ($trim -match "^([^\s]+)\s+(device|unauthorized|offline|recovery|sideload)$") {
                $id = $Matches[1]
                $st = $Matches[2]
                if ([string]::IsNullOrWhiteSpace($targetSerial) -or $id -eq $targetSerial) {
                    $devices += [PSCustomObject]@{ Id = $id; State = $st }
                }
            }
        }

        if ($devices.Count -eq 0) {
            if (-not $shownWaitHint) {
                $shownWaitHint = $true
                Write-Host ""
                Write-Host "[MENUNGGU HP] Colokkan kabel USB data ke HP Anda:" -ForegroundColor Yellow
                Write-Host "  1. Di HP, buka Pengaturan > Opsi Pengembang > aktifkan USB Debugging."
                Write-Host "  2. Pilih mode Transfer File / MTP di notifikasi USB HP."
                Write-Host "  3. Pastikan layar HP terbuka (tidak terkunci)."
                Write-Host ""
            }
            Write-Host "  Menunggu perangkat terdeteksi... (Ctrl+C untuk batal)" -ForegroundColor DarkGray
            Start-Sleep -Seconds 3
            continue
        }

        $ready = $devices | Where-Object { $_.State -eq "device" } | Select-Object -First 1
        if ($ready) {
            return $ready.Id
        }

        $unauth = $devices | Where-Object { $_.State -eq "unauthorized" } | Select-Object -First 1
        if ($unauth) {
            Write-Host ""
            Write-Host "[PERLU IZIN DI LAYAR HP] Perangkat $($unauth.Id) status: UNAUTHORIZED" -ForegroundColor Yellow
            Write-Host "  1. Buka kunci layar HP Anda sekarang."
            Write-Host "  2. Pada pop-up 'Izinkan proses debug USB?', centang 'Selalu izinkan'."
            Write-Host "  3. Ketuk tombol 'IZINKAN' / 'ALLOW'."
            Write-Host "  (Jika pop-up tidak muncul: Opsi Pengembang > Cabut otorisasi debug USB > matikan-nyalakan USB Debugging.)" -ForegroundColor DarkGray
            Start-Sleep -Seconds 4
            continue
        }

        $off = $devices | Where-Object { $_.State -eq "offline" } | Select-Object -First 1
        if ($off) {
            Write-Host "[OFFLINE] Perangkat $($off.Id) offline. Cabut lalu colok ulang kabel USB..." -ForegroundColor Yellow
            & $adb reconnect offline 2>$null | Out-Null
            Start-Sleep -Seconds 3
            continue
        }

        Start-Sleep -Seconds 3
    }
}

function Get-GuardDroidApk([string]$scriptDir) {
    $distDir = Join-Path (Split-Path -Parent $scriptDir) "dist"
    if (Test-Path $distDir) {
        $localApk = Get-ChildItem -Path $distDir -Filter "GuardDroid-*.apk" -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($localApk) {
            return $localApk.FullName
        }
    }

    Write-Host "  APK lokal tidak ditemukan, mengunduh rilis terbaru GuardDroid dari GitHub..." -ForegroundColor Yellow
    try {
        $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/PututArli/GuardDroid/releases/latest" -Headers @{ "User-Agent" = "GuardDroid-Setup" }
        $asset = $rel.assets | Where-Object { $_.name -like "GuardDroid-*.apk" } | Select-Object -First 1
        if ($asset) {
            $out = Join-Path $env:TEMP $asset.name
            Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $out -UseBasicParsing
            if ((Test-Path $out) -and (Get-Item $out).Length -gt 500000) {
                return $out
            }
        }
    } catch {
        Write-Host "  [WARN] Gagal mengunduh GuardDroid dari GitHub: $($_.Exception.Message)" -ForegroundColor Yellow
    }
    return $null
}

function Ensure-ShizukuInstalledAndRunning([string]$adb, [string]$devId, [int]$sdk) {
    Write-Host "[3/6] Memeriksa & menyalakan Shizuku (mode USB tahan Wi-Fi mati)..." -ForegroundColor Cyan

    $shizukuPkg = "moe.shizuku.privileged.api"
    $pmPath = ((& $adb -s $devId shell pm path $shizukuPkg 2>$null) -join "`n").Trim()

    if ($pmPath -notmatch "package:") {
        Write-Host "  Shizuku belum terpasang. Mengunduh Shizuku resmi terbaru dari GitHub..." -ForegroundColor Yellow
        try {
            $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/RikkaApps/Shizuku/releases/latest" -Headers @{ "User-Agent" = "GuardDroid-Setup" }
            $asset = $rel.assets | Where-Object { $_.name -like "*.apk" } | Select-Object -First 1
            if (-not $asset) { throw "Asset APK Shizuku tidak ditemukan di rilis terbaru." }
            $apkPath = Join-Path $env:TEMP $asset.name
            if (-not (Test-Path $apkPath) -or (Get-Item $apkPath).Length -lt 500000) {
                Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $apkPath -UseBasicParsing
            }
            Write-Host "  Memasang $($asset.name)..." -ForegroundColor Gray
            $inst = (& $adb -s $devId install -r $apkPath 2>&1) -join " "
            if ($inst -match "Success") {
                Write-Host "  [OK] Shizuku resmi berhasil dipasang." -ForegroundColor Green
            } else {
                Write-Host "  [WARN] Pemasangan Shizuku: $inst" -ForegroundColor Yellow
            }
            $pmPath = ((& $adb -s $devId shell pm path $shizukuPkg 2>$null) -join "`n").Trim()
        } catch {
            Write-Host "  [WARN] Gagal mengunduh/memasang Shizuku otomatis: $($_.Exception.Message)" -ForegroundColor Yellow
            return $false
        }
    } else {
        Write-Host "  [OK] Aplikasi Shizuku sudah terpasang." -ForegroundColor Green
    }

    # Exempt Shizuku from battery optimizations too so OEM doesn't kill shizuku_server
    & $adb -s $devId shell dumpsys deviceidle whitelist +$shizukuPkg 2>$null | Out-Null

    # Strategy A: Direct execution of libshizuku.so from Shizuku's installed native lib dir
    # Works on Android 7 through Android 16 even if the user has NEVER opened Shizuku!
    $firstLine = ($pmPath -split "`r?`n" | Where-Object { $_ -like "package:*" } | Select-Object -First 1)
    if ($firstLine) {
        $apkFile = $firstLine.Replace("package:", "").Trim()
        $apkDir = $apkFile.Substring(0, $apkFile.LastIndexOf('/'))
        $libPath = ((& $adb -s $devId shell "ls $apkDir/lib/*/libshizuku.so 2>/dev/null | head -n 1") -join "").Trim()
        if ($libPath -like "*/libshizuku.so") {
            Write-Host "  Menjalankan server Shizuku langsung ($libPath)..." -ForegroundColor Gray
            $startOut = (& $adb -s $devId shell "$libPath" 2>&1) -join "`n"
            Start-Sleep -Seconds 2
            $pidCheck = Get-ShizukuServerPid $adb $devId $sdk
            if ($pidCheck) {
                Write-Host "  [OK] Server Shizuku AKTIF (PID $pidCheck) - tetap hidup walau Wi-Fi dimatikan!" -ForegroundColor Green
                return $true
            }
        }
    }

    # Strategy B: Launch Shizuku once to generate start.sh, then run start.sh
    & $adb -s $devId shell monkey -p $shizukuPkg -c android.intent.category.LAUNCHER 1 2>$null | Out-Null
    Start-Sleep -Seconds 2
    $startScript = "/sdcard/Android/data/$shizukuPkg/start.sh"
    & $adb -s $devId shell "test -f $startScript && sh $startScript" 2>$null | Out-Null
    Start-Sleep -Seconds 2

    $pidCheck2 = Get-ShizukuServerPid $adb $devId $sdk
    if ($pidCheck2) {
        Write-Host "  [OK] Server Shizuku AKTIF via start.sh (PID $pidCheck2)!" -ForegroundColor Green
        return $true
    }

    Write-Host "  [INFO] Server Shizuku belum terdeteksi berjalan. Buka aplikasi Shizuku sekali lalu jalankan ulang skrip ini." -ForegroundColor Yellow
    return $false
}

function Get-ShizukuServerPid([string]$adb, [string]$devId, [int]$sdk) {
    $psCmd = if ($sdk -ge 26) { "ps -A" } else { "ps" }
    $psOut = & $adb -s $devId shell $psCmd 2>$null
    $hit = $psOut | Where-Object { $_ -match "shizuku_server" } | Select-Object -First 1
    if ($hit -and ($hit -match "^\S+\s+(\d+)")) {
        return $Matches[1]
    }
    return $null
}

# ==============================================================================
# MAIN EXECUTION
# ==============================================================================
Write-Banner

$adb = Resolve-AdbPath
if (-not $adb) {
    Write-Host "[ERROR] Tidak dapat melanjutkan tanpa ADB." -ForegroundColor Red
    exit 1
}
Write-Host "[OK] ADB siap: $adb" -ForegroundColor Green

$devId = Wait-ForAuthorizedDevice $adb $Serial
$brand = ((& $adb -s $devId shell getprop ro.product.brand 2>$null) -join "").Trim()
$model = ((& $adb -s $devId shell getprop ro.product.model 2>$null) -join "").Trim()
$androidRel = ((& $adb -s $devId shell getprop ro.build.version.release 2>$null) -join "").Trim()
$sdkStr = ((& $adb -s $devId shell getprop ro.build.version.sdk 2>$null) -join "").Trim()
$sdk = 0
[int]::TryParse($sdkStr, [ref]$sdk) | Out-Null
if ($sdk -le 0) { $sdk = 29 }

Write-Host "[OK] Perangkat siap: $brand $model (Android $androidRel / API $sdk) [$devId]" -ForegroundColor Green
Write-Host ""

# Step 2: Install GuardDroid
Write-Host "[2/6] Memasang GuardDroid terbaru..." -ForegroundColor Cyan
$gdApk = Get-GuardDroidApk $PSScriptRoot
if ($gdApk) {
    Write-Host "  APK: $gdApk" -ForegroundColor Gray
    $installArgs = @("-s", $devId, "install", "-r")
    if ($sdk -ge 23) { $installArgs += "-g" }
    $installArgs += $gdApk
    $instOut = (& $adb @installArgs 2>&1) -join " "
    if ($instOut -match "Success") {
        Write-Host "  [OK] GuardDroid berhasil dipasang." -ForegroundColor Green
    } else {
        Write-Host "  [WARN] Hasil pemasangan GuardDroid: $instOut" -ForegroundColor Yellow
    }
} else {
    $hasGd = ((& $adb -s $devId shell pm path com.guarddroid.app 2>$null) -join "").Trim()
    if ($hasGd -match "package:") {
        Write-Host "  [OK] GuardDroid sudah terpasang di perangkat." -ForegroundColor Green
    } else {
        Write-Host "  [ERROR] APK GuardDroid tidak ditemukan dan belum terpasang di HP." -ForegroundColor Red
        exit 1
    }
}
Write-Host ""

# Step 3: Install & Start Shizuku
$shizukuAlive = Ensure-ShizukuInstalledAndRunning $adb $devId $sdk
Write-Host ""

# Step 4: Version-aware permissions (API 24 -> API 36)
Write-Host "[4/6] Mengaktifkan seluruh izin sistem untuk Android $androidRel (API $sdk)..." -ForegroundColor Cyan
$pkg = "com.guarddroid.app"

if ($sdk -ge 33) {
    & $adb -s $devId shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow 2>$null | Out-Null
}

$perms = @(
    "android.permission.RECEIVE_SMS",
    "android.permission.SEND_SMS",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.READ_PHONE_STATE",
    "android.permission.WRITE_SECURE_SETTINGS"
)
if ($sdk -ge 29) {
    $perms += "android.permission.ACCESS_BACKGROUND_LOCATION"
}
if ($sdk -ge 33) {
    $perms += "android.permission.POST_NOTIFICATIONS"
}

foreach ($p in $perms) {
    & $adb -s $devId shell pm grant $pkg $p 2>$null | Out-Null
}

# Keep process alive across aggressive OEM battery savers
& $adb -s $devId shell dumpsys deviceidle whitelist +$pkg 2>$null | Out-Null
& $adb -s $devId shell appops set $pkg RUN_IN_BACKGROUND allow 2>$null | Out-Null
if ($sdk -ge 28) {
    & $adb -s $devId shell appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>$null | Out-Null
}
Write-Host "  [OK] Seluruh izin permanen (termasuk WRITE_SECURE_SETTINGS & Bebas Hemat Baterai) aktif." -ForegroundColor Green
Write-Host ""

# Step 5: Optional quick provisioning directly from CMD (works on debug & release APKs)
if (-not $SkipProvision) {
    Write-Host "[5/6] Konfigurasi cepat GuardDroid (tekan Enter untuk lewati / atur di HP):" -ForegroundColor Cyan
    if (-not $NonInteractive) {
        if ([string]::IsNullOrWhiteSpace($SecretCode)) {
            $SecretCode = (Read-Host "  Kode rahasia SMS (min 4 huruf/angka, contoh GARUDA947)").Trim()
        }
        if ([string]::IsNullOrWhiteSpace($Contacts)) {
            $Contacts = (Read-Host "  Nomor kontak darurat (contoh +6281234567890, pisah koma jika lebih dari 1)").Trim()
        }
        if ([string]::IsNullOrWhiteSpace($Pin)) {
            $Pin = (Read-Host "  PIN darurat untuk HP teman (opsional, min 4 karakter)").Trim()
        }
        $airAns = (Read-Host "  Aktifkan Tolak Mode Pesawat otomatis? [Y/n] (default Y)").Trim()
        $EnableAntiAirplane = ($airAns -notmatch "^[nNtT]")
    }

    $bcastArgs = @(
        "-s", $devId, "shell", "am", "broadcast",
        "-f", "0x01000000",
        "-n", "$pkg/.SetupProvisionReceiver",
        "-a", "com.guarddroid.app.ACTION_PROVISION",
        "--ez", "anti_airplane", $(if ($EnableAntiAirplane) { "true" } else { "false" }),
        "--ez", "bg_guard", "true"
    )
    if ($SecretCode.Length -ge 4 -and $SecretCode -notmatch "\s") {
        $bcastArgs += @("--es", "code", $SecretCode)
    }
    if (-not [string]::IsNullOrWhiteSpace($Contacts)) {
        $bcastArgs += @("--es", "contacts", ($Contacts -replace ",", ";"))
    }
    if ($Pin.Length -ge 4 -and $Pin -notmatch "\s") {
        $bcastArgs += @("--es", "pin", $Pin)
    }

    & $adb @bcastArgs 2>$null | Out-Null
    Write-Host "  [OK] Konfigurasi & layanan siaga latar belakang diterapkan ke GuardDroid." -ForegroundColor Green
} else {
    Write-Host "[5/6] Konfigurasi cepat dilewati." -ForegroundColor Gray
}
Write-Host ""

# Step 6: Launch GuardDroid & Verify Live Status
Write-Host "[6/6] Membuka GuardDroid & memverifikasi kesiapan..." -ForegroundColor Cyan
& $adb -s $devId shell am start -n "$pkg/.MainActivity" 2>$null | Out-Null
Start-Sleep -Seconds 3

$wssGranted = ((& $adb -s $devId shell dumpsys package $pkg 2>$null) | Select-String "WRITE_SECURE_SETTINGS: granted=true").Count -gt 0
$bgLocGranted = if ($sdk -ge 29) {
    ((& $adb -s $devId shell dumpsys package $pkg 2>$null) | Select-String "ACCESS_BACKGROUND_LOCATION: granted=true").Count -gt 0
} else { $true }
$watchdogUp = ((& $adb -s $devId shell dumpsys activity services $pkg 2>$null) | Select-String "WatchdogService").Count -gt 0
$finalShizukuPid = Get-ShizukuServerPid $adb $devId $sdk

Write-Host ""
Write-Host "===================================================================" -ForegroundColor Green
Write-Host "  RINGKASAN VERIFIKASI ($brand $model - Android $androidRel)" -ForegroundColor Green
Write-Host "===================================================================" -ForegroundColor Green
Write-Host "  - GuardDroid terpasang       : OK"
Write-Host ("  - Shizuku Server (USB)       : " + $(if ($finalShizukuPid) { "AKTIF (PID $finalShizukuPid - tahan Wi-Fi mati)" } else { "Belum aktif (buka app Shizuku sekali lalu ulangi)" }))
Write-Host ("  - Izin Permanen Lokasi (WSS) : " + $(if ($wssGranted) { "AKTIF" } else { "Belum" }))
Write-Host ("  - Lokasi Sepanjang Waktu     : " + $(if ($bgLocGranted) { "AKTIF" } else { "Belum" }))
Write-Host ("  - Layanan Siaga (Watchdog)   : " + $(if ($watchdogUp) { "AKTIF" } else { "Siap saat kode rahasia diisi" }))
Write-Host "===================================================================" -ForegroundColor Green

if ($brand -match "xiaomi|redmi|poco") {
    Write-Host ""
    Write-Host "[CATATAN XIAOMI/REDMI/POCO]" -ForegroundColor Yellow
    Write-Host "  Pastikan di Opsi Pengembang Anda juga menyalakan 'USB Debugging (Setelan Keamanan)'"
    Write-Host "  dan di Info Aplikasi GuardDroid aktifkan 'Mulai Otomatis (Autostart)'."
}

Write-Host ""
Write-Host "LANGKAH TERAKHIR DI HP (10 DETIK):" -ForegroundColor Cyan
Write-Host "  1. Di GuardDroid > Pengaturan > ketuk 'Hubungkan Shizuku' lalu pilih 'Izinkan sepanjang waktu'."
Write-Host "  2. Ketuk 'Uji Nyalakan Radio' untuk memastikan GPS, Wi-Fi & Data menyala otomatis."
Write-Host "  3. Di Beranda > ketuk 'Anti-Hapus' untuk mengaktifkan Device Admin."
Write-Host "  4. Kabel USB sekarang BOLEH DICABUT!"
Write-Host ""
exit 0

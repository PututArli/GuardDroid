param(
    [string]$Serial = "",
    [string]$SecretCode = "",
    [string]$Contacts = "",
    [string]$Pin = "",
    [switch]$NonInteractive,
    [switch]$SkipProvision,
    [bool]$EnableAntiAirplane = $true
)

$ErrorActionPreference = "Continue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

# Enable ANSI VT100 colors on Windows 10/11 conhost + Windows Terminal
$script:Esc = [char]27
$script:Ansi = @{
    Reset   = "$($script:Esc)[0m"
    Bold    = "$($script:Esc)[1m"
    Dim     = "$($script:Esc)[38;2;139;148;158m"
    Mint    = "$($script:Esc)[38;2;52;211;153m"
    Green   = "$($script:Esc)[38;2;110;231;160m"
    White   = "$($script:Esc)[38;2;243;244;240m"
    Amber   = "$($script:Esc)[38;2;251;191;36m"
    Red     = "$($script:Esc)[38;2;248;113;113m"
    Cyan    = "$($script:Esc)[38;2;56;189;248m"
    Border  = "$($script:Esc)[38;2;63;72;82m"
}

function Format-ShellSingleQuote {
    param([string]$Value)
    return "'" + ($Value -replace "'", "'\''") + "'"
}

function Write-ModernHeader {
    $A = $script:Ansi
    if (-not $NonInteractive) {
        try { Clear-Host } catch { $null = $_ }
    }
    Write-Host ""
    Write-Host "$($A.Border)  ╭──────────────────────────────────────────────────────────────╮$($A.Reset)"
    Write-Host "$($A.Border)  │$($A.Reset)  $($A.Mint)$($A.Bold)◉  GuardDroid$($A.Reset) $($A.Dim)v2.0.1$($A.Reset)   $($A.White)Installer & Setup Otomatis$($A.Reset)           $($A.Border)│$($A.Reset)"
    Write-Host "$($A.Border)  │$($A.Reset)  $($A.Dim)ADB  •  GuardDroid  •  Shizuku USB  •  Izin  •  Konfigurasi$($A.Reset)  $($A.Border)│$($A.Reset)"
    Write-Host "$($A.Border)  ╰──────────────────────────────────────────────────────────────╯$($A.Reset)"
    Write-Host ""
}

function Write-StepBar {
    param(
        [int]$Index,
        [int]$Total,
        [string]$Title
    )
    $A = $script:Ansi
    $filled = [string]::new([char]0x2588, $Index * 2)
    $empty = [string]::new([char]0x2591, ($Total - $Index) * 2)
    Write-Host "  $($A.Mint)$filled$($A.Border)$empty$($A.Reset)  $($A.Dim)$Index/$Total$($A.Reset)  $($A.Bold)$($A.White)$Title$($A.Reset)"
}

function Write-OkLine {
    param([string]$Message)
    $A = $script:Ansi
    Write-Host "    $($A.Green)✓$($A.Reset)  $($A.White)$Message$($A.Reset)"
}

function Write-InfoLine {
    param([string]$Message)
    $A = $script:Ansi
    Write-Host "    $($A.Dim)▸  $Message$($A.Reset)"
}

function Write-WarnLine {
    param([string]$Message)
    $A = $script:Ansi
    Write-Host "    $($A.Amber)!  $Message$($A.Reset)"
}

function Write-ErrLine {
    param([string]$Message)
    $A = $script:Ansi
    Write-Host "    $($A.Red)✗  $Message$($A.Reset)"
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

    Write-WarnLine "ADB belum ditemukan. Mengunduh Google Platform-Tools resmi..."
    $destBase = Join-Path $env:LOCALAPPDATA "GuardDroid"
    $zipPath = Join-Path $env:TEMP "platform-tools-latest-windows.zip"
    $null = New-Item -ItemType Directory -Force -Path $destBase
    try {
        Invoke-WebRequest -Uri "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile $zipPath -UseBasicParsing
        Expand-Archive -Path $zipPath -DestinationPath $destBase -Force
        Remove-Item $zipPath -Force -ErrorAction SilentlyContinue
        $installed = Join-Path $destBase "platform-tools\adb.exe"
        if (Test-Path $installed) {
            Write-OkLine "Google Platform-Tools terpasang di $installed"
            return $installed
        }
    } catch {
        Write-ErrLine "Gagal mengunduh Platform-Tools: $($_.Exception.Message)"
    }
    return $null
}

function Wait-AuthorizedDevice {
    param(
        [string]$AdbPath,
        [string]$TargetSerial
    )
    $A = $script:Ansi
    $null = & $AdbPath start-server 2>&1

    $shownWaitHint = $false
    while ($true) {
        $lines = & $AdbPath devices 2>&1
        $devices = @()
        foreach ($line in $lines) {
            $trim = ($line -as [string]).Trim()
            if ($trim -match "^([^\s]+)\s+(device|unauthorized|offline|recovery|sideload)$") {
                $id = $Matches[1]
                $st = $Matches[2]
                if ([string]::IsNullOrWhiteSpace($TargetSerial) -or $id -eq $TargetSerial) {
                    $devices += [PSCustomObject]@{ Id = $id; State = $st }
                }
            }
        }

        if ($devices.Count -eq 0) {
            if (-not $shownWaitHint) {
                $shownWaitHint = $true
                Write-Host ""
                Write-Host "$($A.Border)    ╭─ Menunggu Perangkat USB ─────────────────────────────────╮$($A.Reset)"
                Write-Host "$($A.Border)    │$($A.Reset)  1. Buka $($A.White)Opsi Pengembang$($A.Reset) di HP lalu aktifkan $($A.Mint)USB Debugging$($A.Reset)  $($A.Border)│$($A.Reset)"
                Write-Host "$($A.Border)    │$($A.Reset)  2. Colok kabel data USB & pilih mode $($A.White)Transfer File / MTP$($A.Reset)    $($A.Border)│$($A.Reset)"
                Write-Host "$($A.Border)    │$($A.Reset)  3. Pastikan layar HP dalam keadaan terbuka (tidak terkunci)   $($A.Border)│$($A.Reset)"
                Write-Host "$($A.Border)    ╰────────────────────────────────────────────────────────────╯$($A.Reset)"
            }
            Write-InfoLine "Mencari perangkat USB... (Ctrl+C untuk batal)"
            Start-Sleep -Seconds 3
            continue
        }

        $ready = $devices | Where-Object { $_.State -eq "device" } | Select-Object -First 1
        if ($ready) { return $ready.Id }

        $unauth = $devices | Where-Object { $_.State -eq "unauthorized" } | Select-Object -First 1
        if ($unauth) {
            Write-Host ""
            Write-Host "$($A.Amber)    ╭─ Perlu Konfirmasi di Layar HP ($($unauth.Id)) ───────────────╮$($A.Reset)"
            Write-Host "$($A.Amber)    │$($A.Reset)  Buka kunci HP, centang $($A.White)Selalu izinkan$($A.Reset), lalu ketuk $($A.Mint)IZINKAN$($A.Reset)."
            Write-Host "$($A.Amber)    │$($A.Reset)  $($A.Dim)Pop-up tidak muncul? Cabut otorisasi debug USB lalu colok ulang.$($A.Reset)"
            Write-Host "$($A.Amber)    ╰────────────────────────────────────────────────────────────╯$($A.Reset)"
            Start-Sleep -Seconds 4
            continue
        }

        $off = $devices | Where-Object { $_.State -eq "offline" } | Select-Object -First 1
        if ($off) {
            Write-WarnLine "Perangkat $($off.Id) offline. Mencoba sambung ulang..."
            $null = & $AdbPath reconnect offline 2>&1
            Start-Sleep -Seconds 3
            continue
        }

        Start-Sleep -Seconds 3
    }
}

function Get-GuardDroidApk {
    param([string]$ScriptDir)
    $distDir = Join-Path (Split-Path -Parent $ScriptDir) "dist"
    if (Test-Path $distDir) {
        $localApk = Get-ChildItem -Path $distDir -Filter "GuardDroid-*.apk" -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($localApk) { return $localApk.FullName }
    }

    Write-InfoLine "APK lokal tidak ada, mengunduh rilis terbaru GuardDroid dari GitHub..."
    try {
        $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/PututArli/GuardDroid/releases/latest" -Headers @{ "User-Agent" = "GuardDroid-Setup" }
        $asset = $rel.assets | Where-Object { $_.name -like "GuardDroid-*.apk" } | Select-Object -First 1
        if ($asset) {
            $out = Join-Path $env:TEMP $asset.name
            Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $out -UseBasicParsing
            if ((Test-Path $out) -and (Get-Item $out).Length -gt 500000) { return $out }
        }
    } catch {
        Write-WarnLine "Gagal mengunduh GuardDroid dari GitHub: $($_.Exception.Message)"
    }
    return $null
}

function Get-ShizukuServerPid {
    param(
        [string]$AdbPath,
        [string]$DevId,
        [int]$SdkLevel
    )
    $psCmd = if ($SdkLevel -ge 26) { "ps -A" } else { "ps" }
    $psOut = & $AdbPath -s $DevId shell $psCmd 2>$null
    $hit = $psOut | Where-Object { $_ -match "shizuku_server" } | Select-Object -First 1
    if ($hit -and ($hit -match "^\S+\s+(\d+)")) {
        return $Matches[1]
    }
    return $null
}

function Initialize-ShizukuService {
    param(
        [string]$AdbPath,
        [string]$DevId,
        [int]$SdkLevel
    )
    $shizukuPkg = "moe.shizuku.privileged.api"
    $pmPath = ((& $AdbPath -s $DevId shell pm path $shizukuPkg 2>$null) -join "`n").Trim()

    if ($pmPath -notmatch "package:") {
        Write-InfoLine "Shizuku belum terpasang. Mengunduh rilis resmi RikkaApps/Shizuku..."
        try {
            $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/RikkaApps/Shizuku/releases/latest" -Headers @{ "User-Agent" = "GuardDroid-Setup" }
            $asset = $rel.assets | Where-Object { $_.name -like "*.apk" } | Select-Object -First 1
            if (-not $asset) { throw "Asset APK Shizuku tidak ditemukan." }
            $apkPath = Join-Path $env:TEMP $asset.name
            if (-not (Test-Path $apkPath) -or (Get-Item $apkPath).Length -lt 500000) {
                Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $apkPath -UseBasicParsing
            }
            Write-InfoLine "Memasang $($asset.name)..."
            $inst = (& $AdbPath -s $DevId install -r $apkPath 2>&1) -join " "
            if ($inst -match "Success") {
                Write-OkLine "Shizuku resmi ($($rel.tag_name)) terpasang"
            } else {
                Write-WarnLine "Pemasangan Shizuku: $inst"
            }
            $pmPath = ((& $AdbPath -s $DevId shell pm path $shizukuPkg 2>$null) -join "`n").Trim()
        } catch {
            Write-WarnLine "Gagal mengunduh/memasang Shizuku: $($_.Exception.Message)"
            return $null
        }
    } else {
        Write-OkLine "Aplikasi Shizuku sudah terpasang"
    }

    $null = & $AdbPath -s $DevId shell dumpsys deviceidle whitelist +$shizukuPkg 2>$null

    # Strategy A: Direct libshizuku.so execution (works across Android 7-16 without opening Shizuku)
    $firstLine = ($pmPath -split "`r?`n" | Where-Object { $_ -like "package:*" } | Select-Object -First 1)
    if ($firstLine) {
        $apkFile = $firstLine.Replace("package:", "").Trim()
        $apkDir = $apkFile.Substring(0, $apkFile.LastIndexOf('/'))
        $libPath = ((& $AdbPath -s $DevId shell "ls $apkDir/lib/*/libshizuku.so 2>/dev/null | head -n 1") -join "").Trim()
        if ($libPath -like "*/libshizuku.so") {
            Write-InfoLine "Menjalankan server Shizuku mode USB..."
            $null = & $AdbPath -s $DevId shell "$libPath" 2>&1
            Start-Sleep -Seconds 2
            $pidA = Get-ShizukuServerPid -AdbPath $AdbPath -DevId $DevId -SdkLevel $SdkLevel
            if ($pidA) {
                Write-OkLine "Shizuku Server AKTIF (PID $pidA, tahan Wi-Fi mati)"
                return $pidA
            }
        }
    }

    # Strategy B: Launch once to create start.sh, then run start.sh
    $null = & $AdbPath -s $DevId shell monkey -p $shizukuPkg -c android.intent.category.LAUNCHER 1 2>$null
    Start-Sleep -Seconds 2
    $startScript = "/sdcard/Android/data/$shizukuPkg/start.sh"
    $null = & $AdbPath -s $DevId shell "test -f $startScript && sh $startScript" 2>$null
    Start-Sleep -Seconds 2

    $pidB = Get-ShizukuServerPid -AdbPath $AdbPath -DevId $DevId -SdkLevel $SdkLevel
    if ($pidB) {
        Write-OkLine "Shizuku Server AKTIF via start.sh (PID $pidB)"
        return $pidB
    }

    Write-WarnLine "Shizuku Server belum terdeteksi berjalan (buka app Shizuku sekali lalu ulangi)"
    return $null
}

# ==============================================================================
# MAIN EXECUTION
# ==============================================================================
Write-ModernHeader
$A = $script:Ansi

# Step 1: ADB + Device Connection
Write-StepBar -Index 1 -Total 6 -Title "Menghubungkan Perangkat USB"
$adb = Resolve-AdbPath
if (-not $adb) {
    Write-ErrLine "ADB tidak tersedia. Setup dihentikan."
    exit 1
}
$devId = Wait-AuthorizedDevice -AdbPath $adb -TargetSerial $Serial
$brand = ((& $adb -s $devId shell getprop ro.product.brand 2>$null) -join "").Trim()
$model = ((& $adb -s $devId shell getprop ro.product.model 2>$null) -join "").Trim()
$androidRel = ((& $adb -s $devId shell getprop ro.build.version.release 2>$null) -join "").Trim()
$sdkStr = ((& $adb -s $devId shell getprop ro.build.version.sdk 2>$null) -join "").Trim()
$sdk = 0
$null = [int]::TryParse($sdkStr, [ref]$sdk)
if ($sdk -le 0) { $sdk = 29 }
Write-OkLine "Terhubung: $brand $model  (Android $androidRel / API $sdk)"
Write-Host ""

# Step 2: Install GuardDroid
Write-StepBar -Index 2 -Total 6 -Title "Memasang GuardDroid Terbaru"
$pkg = "com.guarddroid.app"
$gdApk = Get-GuardDroidApk -ScriptDir $PSScriptRoot
if ($gdApk) {
    Write-InfoLine "File: $(Split-Path -Leaf $gdApk)"
    $installArgs = @("-s", $devId, "install", "-r")
    if ($sdk -ge 23) { $installArgs += "-g" }
    $installArgs += $gdApk
    $instOut = (& $adb @installArgs 2>&1) -join " "
    if ($instOut -match "Success") {
        Write-OkLine "GuardDroid berhasil dipasang"
    } else {
        Write-WarnLine "Install output: $instOut"
    }
} else {
    $hasGd = ((& $adb -s $devId shell pm path $pkg 2>$null) -join "").Trim()
    if ($hasGd -match "package:") {
        Write-OkLine "GuardDroid sudah terpasang di HP"
    } else {
        Write-ErrLine "APK GuardDroid tidak ditemukan dan belum terpasang."
        exit 1
    }
}
Write-Host ""

# Step 3: Install & Start Shizuku
Write-StepBar -Index 3 -Total 6 -Title "Menyiapkan Shizuku Mode USB"
$null = Initialize-ShizukuService -AdbPath $adb -DevId $devId -SdkLevel $sdk
Write-Host ""

# Step 4: Version-Aware Permissions (API 24 -> API 36)
Write-StepBar -Index 4 -Total 6 -Title "Mengaktifkan Seluruh Izin Sistem (API $sdk)"
if ($sdk -ge 33) {
    $null = & $adb -s $devId shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow 2>$null
}
$perms = @(
    "android.permission.RECEIVE_SMS",
    "android.permission.SEND_SMS",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.READ_PHONE_STATE",
    "android.permission.WRITE_SECURE_SETTINGS"
)
if ($sdk -ge 29) { $perms += "android.permission.ACCESS_BACKGROUND_LOCATION" }
if ($sdk -ge 33) { $perms += "android.permission.POST_NOTIFICATIONS" }

foreach ($p in $perms) {
    $null = & $adb -s $devId shell pm grant $pkg $p 2>$null
}
$null = & $adb -s $devId shell dumpsys deviceidle whitelist +$pkg 2>$null
$null = & $adb -s $devId shell appops set $pkg RUN_IN_BACKGROUND allow 2>$null
if ($sdk -ge 28) {
    $null = & $adb -s $devId shell appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>$null
}
Write-OkLine "SMS, Lokasi Sepanjang Waktu, WRITE_SECURE_SETTINGS & Bebas Baterai aktif"
Write-Host ""

# Step 5: Provisioning with Verified ACK & POSIX Shell Quoting
Write-StepBar -Index 5 -Total 6 -Title "Konfigurasi Cepat GuardDroid"
$provisionVerified = $false
$provisionedCode = ""

if (-not $SkipProvision) {
    if (-not $NonInteractive) {
        Write-InfoLine "Isi di bawah atau tekan Enter untuk melewati:"
        if ([string]::IsNullOrWhiteSpace($SecretCode)) {
            while ($true) {
                $inCode = (Read-Host "    Kode rahasia SMS (min 4 karakter tanpa spasi, misal GARUDA947)").Trim()
                if ([string]::IsNullOrWhiteSpace($inCode)) { break }
                if ($inCode.Length -lt 4 -or $inCode -match "\s") {
                    Write-WarnLine "Kode harus minimal 4 karakter dan TANPA spasi. Coba lagi."
                    continue
                }
                $SecretCode = $inCode
                break
            }
        }
        if ([string]::IsNullOrWhiteSpace($Contacts)) {
            $Contacts = (Read-Host "    Nomor kontak darurat (contoh +6281234567890, pisah koma)").Trim()
        }
        if ([string]::IsNullOrWhiteSpace($Pin)) {
            while ($true) {
                $inPin = (Read-Host "    PIN HP teman (opsional, min 4 karakter tanpa spasi)").Trim()
                if ([string]::IsNullOrWhiteSpace($inPin)) { break }
                if ($inPin.Length -lt 4 -or $inPin -match "\s") {
                    Write-WarnLine "PIN harus minimal 4 karakter dan TANPA spasi. Coba lagi."
                    continue
                }
                $Pin = $inPin
                break
            }
        }
        $airAns = (Read-Host "    Aktifkan Tolak Mode Pesawat otomatis? [Y/n] (default Y)").Trim()
        $EnableAntiAirplane = ($airAns -notmatch "^[nNtT]")
    }

    # Build properly POSIX-quoted shell command so spaces/dashes in phone numbers NEVER break `am broadcast`
    $parts = [System.Collections.Generic.List[string]]::new()
    $parts.Add("am broadcast -f 0x01000000 -n $pkg/.SetupProvisionReceiver -a com.guarddroid.app.ACTION_PROVISION")
    $parts.Add("--ez anti_airplane " + $(if ($EnableAntiAirplane) { "true" } else { "false" }))
    $parts.Add("--ez bg_guard true")

    if ($SecretCode.Length -ge 4 -and $SecretCode -notmatch "\s") {
        $parts.Add("--es code " + (Format-ShellSingleQuote -Value $SecretCode))
    }
    if (-not [string]::IsNullOrWhiteSpace($Contacts)) {
        $cleanContacts = ($Contacts -replace "\s*,\s*", ";").Trim()
        $parts.Add("--es contacts " + (Format-ShellSingleQuote -Value $cleanContacts))
    }
    if ($Pin.Length -ge 4 -and $Pin -notmatch "\s") {
        $parts.Add("--es pin " + (Format-ShellSingleQuote -Value $Pin))
    }

    $shellCmd = $parts -join " "
    $bcastOut = (& $adb -s $devId shell $shellCmd 2>&1) -join "`n"

    if ($bcastOut -match "PROVISION_OK\|code=([^|`" ]*)") {
        $provisionVerified = $true
        $provisionedCode = $Matches[1]
        Write-OkLine "Konfigurasi terverifikasi masuk ke GuardDroid (Kode: $(if ($provisionedCode) { $provisionedCode } else { 'belum diisi' }))"
    } else {
        Write-WarnLine "Broadcast konfigurasi tidak mengembalikan ACK PROVISION_OK."
        Write-InfoLine "Detail: $($bcastOut.Trim())"
        Write-InfoLine "Pastikan HP sudah memasang GuardDroid v2.0.1+ (bukan versi lama)."
    }
} else {
    Write-InfoLine "Konfigurasi cepat dilewati."
}
Write-Host ""

# Step 6: Restart GuardDroid cleanly so UI immediately displays newly provisioned fields
Write-StepBar -Index 6 -Total 6 -Title "Membuka GuardDroid & Verifikasi Akhir"
$null = & $adb -s $devId shell am force-stop $pkg 2>$null
Start-Sleep -Milliseconds 400
$null = & $adb -s $devId shell am start -n "$pkg/.MainActivity" 2>$null
Start-Sleep -Seconds 3

$pkgDump = (& $adb -s $devId shell dumpsys package $pkg 2>$null) -join "`n"
$verMatch = [regex]::Match($pkgDump, "versionName=([^\s]+)")
$installedVer = if ($verMatch.Success) { $verMatch.Groups[1].Value } else { "?" }
$wssGranted = $pkgDump -match "WRITE_SECURE_SETTINGS: granted=true"
$bgLocGranted = if ($sdk -ge 29) { $pkgDump -match "ACCESS_BACKGROUND_LOCATION: granted=true" } else { $true }
$watchdogUp = ((& $adb -s $devId shell dumpsys activity services $pkg 2>$null) -join "`n") -match "WatchdogService"
$finalShizukuPid = Get-ShizukuServerPid -AdbPath $adb -DevId $devId -SdkLevel $sdk

$sVer = "$($A.Green)✓ v$installedVer$($A.Reset)"
$sShiz = if ($finalShizukuPid) { "$($A.Green)✓ AKTIF (PID $finalShizukuPid, tahan Wi-Fi mati)$($A.Reset)" } else { "$($A.Amber)! Belum aktif$($A.Reset)" }
$sWss = if ($wssGranted) { "$($A.Green)✓ AKTIF (permanen)$($A.Reset)" } else { "$($A.Amber)! Belum$($A.Reset)" }
$sLoc = if ($bgLocGranted) { "$($A.Green)✓ AKTIF$($A.Reset)" } else { "$($A.Amber)! Belum$($A.Reset)" }
$sWatch = if ($watchdogUp) { "$($A.Green)✓ AKTIF$($A.Reset)" } else { "$($A.Dim)• Aktif setelah kode diisi$($A.Reset)" }
$sCode = if ($provisionVerified -and $provisionedCode) { "$($A.Green)✓ $provisionedCode$($A.Reset)" } elseif ($provisionVerified) { "$($A.Dim)• Diatur di HP$($A.Reset)" } else { "$($A.Amber)! Cek di tab Pengaturan$($A.Reset)" }

Write-Host ""
Write-Host "$($A.Border)  ╭─ Ringkasan Verifikasi ($brand $model • Android $androidRel) ───────────╮$($A.Reset)"
Write-Host "$($A.Border)  │$($A.Reset)  GuardDroid           : $sVer"
Write-Host "$($A.Border)  │$($A.Reset)  Kode Rahasia SMS     : $sCode"
Write-Host "$($A.Border)  │$($A.Reset)  Shizuku Server (USB) : $sShiz"
Write-Host "$($A.Border)  │$($A.Reset)  Izin Permanen Lokasi : $sWss"
Write-Host "$($A.Border)  │$($A.Reset)  Lokasi Latar Belakang: $sLoc"
Write-Host "$($A.Border)  │$($A.Reset)  Layanan Siaga        : $sWatch"
Write-Host "$($A.Border)  ╰──────────────────────────────────────────────────────────────╯$($A.Reset)"

if ($brand -match "xiaomi|redmi|poco") {
    Write-Host ""
    Write-WarnLine "Xiaomi/Redmi/POCO: aktifkan 'USB Debugging (Setelan Keamanan)' di Opsi Pengembang & 'Autostart' di Info Aplikasi."
}

Write-Host ""
Write-Host "  $($A.Mint)$($A.Bold)Langkah Terakhir di HP (10 detik):$($A.Reset)"
Write-Host "    $($A.White)1.$($A.Reset) Buka $($A.Bold)Pengaturan$($A.Reset) > ketuk $($A.Mint)Hubungkan Shizuku$($A.Reset) > pilih $($A.White)Izinkan sepanjang waktu$($A.Reset)."
Write-Host "    $($A.White)2.$($A.Reset) Ketuk $($A.Mint)Uji Nyalakan Radio$($A.Reset) untuk cek GPS, Wi-Fi & Data menyala otomatis."
Write-Host "    $($A.White)3.$($A.Reset) Buka $($A.Bold)Beranda$($A.Reset) > ketuk $($A.Mint)Anti-Hapus$($A.Reset) agar aplikasi tidak bisa dicopot."
Write-Host "    $($A.Dim)Kabel USB sekarang boleh dicabut.$($A.Reset)"
Write-Host ""
exit 0

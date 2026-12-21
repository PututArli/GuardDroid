# GuardDroid

Aplikasi anti-pencurian dan pelacak perangkat Android berbasis SMS, tanpa server, tanpa akun, dan tanpa langganan.

---

## Cara Kerja GuardDroid (Penjelasan Simpel untuk Pemula)

Banyak orang mengira aplikasi pelacak HP harus login akun atau memantau lewat website. **GuardDroid berbeda:** sistemnya seperti **remote control lewat SMS biasa**, sehingga tetap bekerja meski tidak ada kuota internet.

Bayangkan ada dua HP:
- **HP A (HP Utama Anda yang Dijaga):** HP yang diinstal GuardDroid, diisi kode rahasia, diisi nomor kontak darurat, dan (opsional) diberi izin Root atau Shizuku.
- **HP B (HP Pelacak):** HP milik keluarga, HP cadangan Anda, atau HP teman yang Anda pegang saat HP A hilang. **HP B tidak perlu instal Shizuku, tidak perlu root, dan bahkan tidak wajib instal GuardDroid.**

### Alur Nyata Saat HP A Hilang

```text
[HP B: HP keluarga / cadangan]
        │
        │  1. Buka aplikasi SMS biasa, kirim kode rahasia ke nomor HP A
        │     Contoh isi SMS:  GARUDA947
        ▼
[HP A: HP Anda yang hilang (layar terkunci / data mati)]
        │
        │  2. GuardDroid di HP A menangkap SMS secara otomatis.
        │     Jika sudah Root/Shizuku, HP A menyalakan GPS, Data & Wi-Fi sendiri
        │     (bahkan mematikan Mode Pesawat).
        │  3. HP A membalas SMS berisi tautan Peta & Arah Google Maps ke HP B.
        ▼
[HP B: Menerima SMS balasan dalam 10-30 detik]
        │
        │  4. Ketuk tautan "Arah:" di SMS balasan -> Google Maps langsung
        │     membuka rute navigasi menuju posisi HP A (seperti Gojek).
        ▼
   Anda tinggal mengikuti arah Google Maps ke lokasi HP A!
```

### Dua Cara Melacak dari HP B (Pilih yang Paling Nyaman)

#### Cara 1: Tanpa Instal Aplikasi Apa Pun di HP B (Paling Cepat)
1. Ambil **HP B** (nomor yang sudah Anda daftarkan di *Kontak darurat* HP A).
2. Buka aplikasi **SMS biasa** (bukan WhatsApp).
3. Kirim SMS ke **nomor HP A** dengan isi hanya kode rahasia Anda, misalnya:
   ```text
   GARUDA947
   ```
   *(Jika Anda meminjam HP teman yang nomornya belum terdaftar di Kontak darurat, selipkan PIN darurat Anda, misalnya: `GARUDA947 4821`)*
4. Tunggu sekitar 10 sampai 30 detik. HP A akan membalas SMS seperti ini:
   ```text
   Peta: https://maps.google.com/?q=-6.175392,106.827153
   Arah: https://maps.google.com/maps?daddr=-6.175392,106.827153
   +/-5m | 19:20:11 | Bat 82% | Data Seluler
   Jl. Tugu Monas No.1, Gambir, Jakarta Pusat
   ```
5. Langsung **ketuk tautan `Arah:`** di SMS tersebut. Google Maps di HP B langsung terbuka dan memandu rute ke posisi HP A.

#### Cara 2: Memakai Tab "Peta" di GuardDroid pada HP B (Opsional)
Jika Anda juga menginstal GuardDroid di HP cadangan/keluarga (tanpa perlu setting izin root/Shizuku di HP B):
1. Kirim SMS `GARUDA947` ke nomor HP A seperti Cara 1.
2. Setelah SMS balasan masuk, **salin (copy)** teks SMS balasannya.
3. Buka GuardDroid di HP B > masuk ke tab **Peta** > geser ke bagian **Lacak HP hilang dari SMS balasan** > ketuk **Tempel**.
4. GuardDroid otomatis menampilkan titik HP A di peta, menghitung **jarak dan arah kompas** dari posisi Anda (misal `1.4 km ke arah Selatan`), lalu Anda cukup pilih mode **Motor / Mobil / Jalan** dan ketuk **Ikuti Arah di Google Maps**.

### Bagaimana Jika HP A Dimatikan atau Di-Restart Pencuri?
- **Saat HP A sedang mati total:** secara fisik tidak ada aplikasi di dunia yang bisa memancarkan sinyal saat baterai/CPU mati. Namun tepat sebelum HP A mati, GuardDroid menyimpan dan berusaha mengirim **lokasi terakhir sebelum mati** ke HP B.
- **Begitu HP A dinyalakan lagi oleh pencuri:**
  - Jika HP A **sudah di-root** (izin permanen di Magisk/KernelSU), GuardDroid langsung aktif lagi secara otomatis setelah restart. Anda tinggal kirim SMS `GARUDA947` lagi dari HP B, dan HP A tetap bisa menyalakan GPS/Data/Wi-Fi sendiri tanpa perlu menyalakan Shizuku ulang.
  - Jika pencuri mengganti kartu SIM, HP A **langsung otomatis mengirim SMS lokasi + info kartu baru** ke HP B tanpa perlu Anda SMS duluan.
  - Jika tadi ada SMS peringatan yang gagal terkirim karena offline/Mode Pesawat, HP A otomatis mengirimkannya begitu sinyal kembali.

---

## Fitur Utama

- **Peta interaktif & navigasi Google Maps langsung (seperti ojek online)**:
  - Tab **Peta** menampilkan titik lokasi perangkat beserta radius akurasi dan tombol **Ikuti Arah di Google Maps** (mendukung mode **Motor**, **Mobil**, dan **Jalan Kaki** langsung membuka navigasi turn-by-turn di aplikasi Google Maps).
  - Tempel SMS balasan dari HP yang hilang pada kolom **Lacak HP hilang dari SMS balasan** untuk menampilkan titik HP hilang di peta, menghitung jarak serta arah kompas dari posisi Anda, dan langsung mengikuti rute navigasi Google Maps.
  - Mendukung Google Maps Android SDK resmi (opsional dengan menambahkan `MAPS_API_KEY=...` di `local.properties`), dan tetap berjalan penuh tanpa API key lewat peta interaktif bawaan + navigasi langsung aplikasi Google Maps.
- **Deteksi 3x salah kunci layar (Intruder Alert)**: Saat Device Admin aktif, jika seseorang salah memasukkan PIN/pola layar 3 kali berturut-turut, GuardDroid otomatis mengirim lokasi + tautan arah Google Maps secara diam-diam ke kontak darurat.
- **Pesan layar darurat (`<kode> MSG <pesan>`)**: Menampilkan pesan layar penuh bahkan di atas layar terkunci disertai tombol panggil langsung ke pemilik.
- **Senter SOS jarak jauh (`<kode> FLASH`)**: Mengedipkan lampu flash kamera belakang selama 20 detik untuk membantu menemukan HP di tempat gelap.
- **Pelacakan lokasi & rute via SMS (`<kode>`)**: Mengambil koordinat GPS presisi (Fused Location + fallback `LocationManager`), lalu membalas tautan peta **dan** tautan rute arah Google Maps (`Arah: https://maps.google.com/maps?daddr=...`), akurasi meter, waktu, status baterai, status jaringan, dan alamat jalan.
- **Live tracking berkala (`<kode> TRACK`)**: Mengirim laporan lokasi otomatis setiap 2 menit sebanyak 10 kali (total 20 menit), dapat dihentikan kapan saja dengan `<kode> TRACK STOP` atau `<kode> STOP`.
- **Nyalakan GPS, data seluler, dan Wi-Fi dari jarak jauh**: Melalui Shizuku (tanpa root) atau `su` (root), GuardDroid dapat menyalakan kembali lokasi, data seluler, dan Wi-Fi sebelum mencari titik GPS.
- **Alarm keras menembus mode senyap (`<kode> RING`)**: Membunyikan alarm pada volume maksimal disertai getaran selama 30 detik. Perintah `<kode> STOP` langsung mematikan suara, getaran, dan mengembalikan volume semula.
- **Kunci layar jarak jauh & anti-uninstall (`<kode> LOCK`)**: Menggunakan Android Device Admin agar aplikasi tidak dapat dihapus langsung dari launcher dan layar dapat dikunci lewat SMS.
- **Peringatan otomatis ganti kartu SIM**: Merekam sidik jari SIM aktif (termasuk `subscriptionId` agar penggantian ke kartu baru dari operator yang sama tetap terdeteksi) dan mengirim lokasi otomatis ke nomor terpercaya pertama saat SIM diganti.
- **Peringatan baterai lemah**: Mengirim titik lokasi terakhir secara otomatis saat sistem memicu `BATTERY_LOW` (dibatasi maksimal 1 kali per 30 menit).
- **Otorisasi ganda (Nomor Terpercaya + PIN Darurat)**: Nomor pada daftar terpercaya dapat mengirim perintah langsung tanpa PIN. Jika mode PIN diaktifkan, Anda dapat mengendalikan HP dari nomor pinjaman mana saja dengan menyertakan kode rahasia dan PIN dalam satu SMS.
- **Hapus SMS pemicu otomatis (opsional)**: Dengan Shizuku/root, SMS perintah yang masuk dapat dihapus otomatis dari kotak masuk agar tidak terbaca oleh orang yang memegang HP.
- **Perlindungan saat HP offline, Mode Pesawat, atau dimatikan**:
  - Tidak butuh data seluler atau Wi-Fi: SMS perintah tetap masuk melalui jaringan seluler dan dibalas otomatis. Jika GPS tidak terjangkau di dalam ruangan, GuardDroid menyertakan **lokasi terakhir yang tersimpan (`LocationCache`)** serta **ID menara seluler (`MCC/MNC/TAC/CID`)**.
  - Saat HP dimatikan (`ACTION_SHUTDOWN`): GuardDroid langsung mencatat lokasi terakhir dan berupaya mengirim SMS peringatan sebelum daya putus; jika jaringan sudah mati, laporan masuk ke antrean persisten (`PendingSmsQueue`).
  - Saat HP menyala kembali (`BOOT_COMPLETED`) atau keluar dari Mode Pesawat (`AIRPLANE_MODE`): antrean laporan tertunda otomatis dikirim dengan titik lokasi terbaru (ditambah opsi laporan otomatis setiap HP menyala kembali).
- **Panduan darurat & kartu kontak siap bagikan di dalam aplikasi**: Dilengkapi panduan langkah nyata saat HP hilang, tombol **Bagikan Kontak** (Share sheet ke WhatsApp/SMS keluarga), dan menu **Verifikasi** opsional untuk cek GPS, SMS uji, serta alarm.

---

## Kebutuhan Sistem & Peran Perangkat

- Android 7.0 (API 24) atau lebih baru.
- Kartu SIM aktif dengan pulsa/kuota SMS untuk menerima dan membalas SMS.

### Apa yang Perlu Diinstal di Masing-Masing HP?

| Peran Perangkat | Perlu Instal GuardDroid? | Perlu Shizuku / Root? |
|---|---|---|
| **HP Pelacak** (HP cadangan / keluarga) | **Opsional.** Tanpa GuardDroid pun cukup kirim SMS biasa lalu ketuk tautan `Arah:` Google Maps di SMS balasan. Instal GuardDroid hanya jika ingin memakai tab **Peta** (tempel SMS balasan untuk melihat titik, jarak, kompas, dan navigasi). | **Tidak perlu.** Tidak butuh Shizuku, tidak butuh root, dan tidak butuh Device Admin. |
| **HP Dilindungi** (HP utama Anda) | **Wajib.** | **Opsional (sangat disarankan)** untuk menyalakan kembali GPS, data seluler, Wi-Fi, mematikan Mode Pesawat, dan menghapus SMS perintah dari kotak masuk. |

### Penting untuk HP Utama yang Sudah Root (Magisk / KernelSU / APatch)
Jika HP utama Anda **sudah di-root**, Anda **tidak wajib menginstal Shizuku**:
1. **Khusus KernelSU / APatch (Wajib!):** KernelSU dan APatch **tidak memunculkan pop-up izin otomatis** saat aplikasi meminta root. Buka dulu aplikasi **KernelSU / APatch > tab Superuser > cari GuardDroid > aktifkan izin root** sebelum menguji di GuardDroid.
2. **Khusus Magisk:** Pastikan GuardDroid tidak masuk ke dalam *DenyList* Magisk.
3. Buka GuardDroid > tab **Pengaturan** > bagian **Kontrol Penuh Root & Shizuku** > ketuk **Otorisasi Root**.
4. Jika muncul pop-up Magisk, pilih **Izinkan Selamanya (Grant Forever)**. GuardDroid otomatis mengaktifkan seluruh izin (SMS, Lokasi sepanjang waktu, Telepon, Bebas hemat baterai) sekaligus memverifikasi `uid=0`.
5. Ketuk **Uji Nyalakan Radio** (coba matikan dulu GPS/Wi-Fi/Data di status bar HP Anda) untuk melihat langsung GPS, Data seluler, dan Wi-Fi menyala otomatis via Root.
6. Pastikan sakelar **Auto nyalakan GPS**, **Auto nyalakan Data seluler**, **Auto nyalakan Wi-Fi**, **Siaga latar belakang**, dan (opsional) **Tolak Mode Pesawat otomatis** aktif, lalu ketuk **Simpan Pengaturan**.

**Keunggulan Root dibanding Shizuku non-root:** setelah izin root diberikan permanen, **walaupun HP dimatikan atau di-restart oleh pencuri, begitu HP menyala kembali seluruh kontrol jarak jauh (nyalakan GPS, data seluler, Wi-Fi, matikan Mode Pesawat & Hemat Baterai, dan ambil titik GPS baru secara langsung) langsung aktif kembali secara otomatis** tanpa perlu menjalankan Shizuku ulang.

---

## 1. Cara Instalasi APK di HP

File APK siap instal dapat diunduh langsung dari halaman **[GitHub Releases GuardDroid](https://github.com/PututArli/GuardDroid/releases)** (`GuardDroid-v2.0.1.apk`), atau dari hasil build lokal di `dist/GuardDroid-v2.0.1.apk` (`app/build/outputs/apk/debug/app-debug.apk`).

### Opsi A: Installer 1-Klik Otomatis di PC Windows (Tanpa Otak-Atik, Semua Android 7–16!)
Skrip **`scripts/setup_guarddroid_usb.bat`** (juga tersedia langsung di halaman Releases bersama `setup_guarddroid_usb.ps1`) melakukan **seluruh instalasi dan konfigurasi otomatis**:
- Otomatis mencari atau mengunduh **ADB Platform-Tools** resmi Google jika PC belum punya ADB.
- Otomatis memasang **GuardDroid terbaru** (dari folder `dist\` atau otomatis unduh dari GitHub Releases).
- Otomatis mengunduh, memasang **Shizuku resmi**, dan **langsung menyalakan server Shizuku mode USB (tahan Wi-Fi mati!)** tanpa perlu membuka Shizuku manual.
- Otomatis memberikan seluruh izin sistem sesuai versi Android (API 24 sampai API 36), termasuk `ACCESS_RESTRICTED_SETTINGS`, lokasi sepanjang waktu, bebas hemat baterai, dan izin permanen `WRITE_SECURE_SETTINGS`.
- Menanyakan konfigurasi cepat (Kode rahasia SMS, Kontak darurat, PIN darurat, Tolak Mode Pesawat otomatis) lalu langsung menerapkannya ke GuardDroid.

Langkah pakai:
1. Di HP, aktifkan **Opsi Pengembang > USB Debugging** *(khusus Xiaomi/Redmi/POCO: aktifkan juga **USB Debugging (Setelan Keamanan)**)*.
2. Buka kunci layar HP dan colokkan ke PC pakai kabel data USB (pilih mode **Transfer File / MTP**).
3. Klik dua kali file **`scripts/setup_guarddroid_usb.bat`**.
4. Saat pop-up **"Izinkan proses debug USB?"** muncul di layar HP, centang **Selalu izinkan** lalu ketuk **Izinkan**.
5. Jawab pertanyaan konfigurasi singkat (atau tekan Enter untuk atur nanti di HP), lalu tunggu hingga muncul ringkasan **VERIFIKASI OK** dan cabut kabel USB.

*(Jika pop-up izin USB tidak muncul dan muncul status `UNAUTHORIZED`: di HP buka Opsi Pengembang > ketuk **Cabut otorisasi proses debug USB**, matikan lalu nyalakan lagi USB Debugging, lalu cabut-colok kabel.)*

### Opsi B: Instal Langsung di HP (Tanpa PC)
1. Unduh file `GuardDroid-v2.0.apk` dari halaman Releases (atau salin ke penyimpanan HP).
2. Buka file tersebut melalui File Manager di HP.
3. Jika diminta, aktifkan izin **Instal aplikasi tidak dikenal (Install unknown apps)** untuk File Manager, lalu ketuk **Instal**.
4. Jika Google Play Protect menampilkan peringatan aplikasi tidak dikenal, ketuk **Detail selengkapnya > Tetap instal**.

### Opsi C: Instal Manual lewat CMD / ADB
```powershell
adb install -r "dist\GuardDroid-v2.0.apk"
```

---

## 2. Membuka Blokir Izin di Android 13, 14, 15, dan 16 (Wajib Dibaca)

Pada Android 13 ke atas, sistem memblokir izin sensitif (**SMS** dan **Device Admin**) untuk aplikasi APK yang diinstal manual lewat File Manager. Akibatnya, saat Anda menekan tombol izin, Android menolak secara diam-diam tanpa menampilkan dialog persetujuan.

Ada dua cara resmi untuk membukanya:

### Cara 1: Lewat Info Aplikasi (Tanpa PC, Tanpa Shizuku)
1. Buka GuardDroid, lalu ketuk **Kelola izin perangkat > Buka Info Aplikasi Android** di bagian bawah tab **Beranda** (atau di **Pengaturan > Opsi lanjutan**).
2. Di halaman **Info Aplikasi GuardDroid**, ketuk ikon **titik tiga** di pojok kanan atas layar.
3. Pilih **Izinkan pengaturan terbatas (Allow restricted settings)** dan konfirmasi dengan sidik jari/PIN layar Anda.
4. Masuk ke menu **Izin (Permissions)** di halaman yang sama, lalu aktifkan:
   - **SMS**: Izinkan.
   - **Lokasi (Location)**: pilih **Izinkan sepanjang waktu (Allow all the time)** dan aktifkan **Gunakan lokasi persis (Use precise location)**.
   - **Telepon (Phone)**: Izinkan.
   - **Notifikasi (Notifications)**: Izinkan.
5. Kembali ke GuardDroid. Semua status pada tab **Beranda** akan berubah menjadi **Perangkat Terlindungi**.

*Catatan untuk Samsung (One UI 6+):* Jika tombol titik tiga tidak muncul atau instalasi/pairing diblokir, matikan sementara **Pengaturan > Keamanan dan privasi > Pemblokir Otomatis (Auto Blocker)**, selesaikan pengaturan izin, lalu Anda dapat menyalakannya kembali.

### Cara 2: Otomatis 1 Ketuk via Shizuku
Jika Anda sudah menjalankan Shizuku (lihat bagian 4 di bawah) dan menyetujui akses GuardDroid di Shizuku, tombol **Izinkan semua akses otomatis via Shizuku** akan muncul di **Pengaturan > Opsi lanjutan**. Ketuk tombol tersebut sekali untuk:
- Membuka blokir `ACCESS_RESTRICTED_SETTINGS`.
- Memberikan izin SMS, Lokasi sepanjang waktu, Telepon/SIM, dan Notifikasi.
- Mengecualikan GuardDroid dari pembatasan hemat baterai.

### Cara 3: Lewat USB ADB dari PC
```powershell
adb shell appops set com.guarddroid.app ACCESS_RESTRICTED_SETTINGS allow
adb shell pm grant com.guarddroid.app android.permission.RECEIVE_SMS
adb shell pm grant com.guarddroid.app android.permission.SEND_SMS
adb shell pm grant com.guarddroid.app android.permission.ACCESS_FINE_LOCATION
adb shell pm grant com.guarddroid.app android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant com.guarddroid.app android.permission.ACCESS_BACKGROUND_LOCATION
adb shell pm grant com.guarddroid.app android.permission.READ_PHONE_STATE
adb shell pm grant com.guarddroid.app android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +com.guarddroid.app
```

---

## 3. Pengaturan Wajib di Aplikasi GuardDroid

Buka GuardDroid dan lengkapi ketiga tab berikut secara berurutan:

### Tab 1: Beranda
Selesaikan daftar **Perlu dilengkapi** (jika muncul) hingga status berubah menjadi **Perangkat Aman**:
1. **Izin SMS, Lokasi (Izinkan sepanjang waktu), Kartu SIM, dan Bebas Hemat Baterai**: ketuk masing-masing baris untuk mengaktifkan.
2. **Grid Kartu Cepat 2x2**: cek sekilas **Kode SMS**, **Kontak & PIN**, **Kontrol Root**, dan ketuk **Anti-Hapus** untuk mengaktifkan Device Admin agar aplikasi tidak mudah dicopot.
3. **Lokasi tersimpan**: GuardDroid terus merekam titik lokasi terakhir secara pasif (0% baterai tambahan) sebagai cadangan jika GPS dimatikan. Ketuk baris ini sekali untuk memastikan titik lokasi cadangan sudah terekam.

### Tab 2: Peta
- Lihat titik GPS HP ini secara langsung, atau tempel SMS balasan dari HP yang hilang pada kartu **Lacak HP Lain dari SMS**, lalu pilih mode **Motor / Mobil / Jalan** dan ketuk **Ikuti Arah di Google Maps**.

### Tab 3: Perintah SMS
- Ketuk perintah mana saja untuk menyalin ke clipboard.
- Jika mode **PIN** aktif dan Anda ingin menguji atau melacak dari **HP teman** (nomor belum terdaftar), ketuk tombol **`HP Lain (+PIN)`** di bagian atas agar teks yang disalin sudah otomatis menyertakan PIN Anda (contoh: `GARUDA947 4821 WAKE`).
- Cek **Aktivitas terbaru** di bagian bawah untuk melihat riwayat SMS masuk, balasan terkirim, atau percobaan yang ditolak.

### Tab 4: Pengaturan
1. **Akses SMS**: isi **Kode rahasia SMS** (min. 4 karakter tanpa spasi), **Kontak darurat** (1 nomor per baris), dan aktifkan **Izinkan lacak pakai PIN** jika ingin bisa melacak dari HP siapa saja.
2. **Kontrol Penuh Root & Shizuku**: ketuk **Hubungkan Shizuku** (atau **Otorisasi Root** pada HP rooted), lalu ketuk **Uji Nyalakan Radio** (coba matikan dulu GPS/Wi-Fi di status bar) untuk melihat perbandingan **Sebelum -> Sesudah** secara langsung.
3. **Perlindungan Otomatis**: pastikan **Siaga latar belakang** menyala agar SMS langsung diproses meski aplikasi ditutup.
4. Ketuk **Simpan Pengaturan**.

### Pengaturan Khusus Merek HP (Agar Tidak Dimatikan Sistem)
- **Xiaomi / Redmi / POCO (HyperOS / MIUI)**: *Info Aplikasi GuardDroid > Penghemat baterai > Tidak ada pembatasan*, aktifkan *Mulai otomatis (Autostart)*, dan di *Opsi Pengembang* aktifkan *USB Debugging (Setelan Keamanan)* untuk Shizuku.
- **OPPO / Realme / OnePlus (ColorOS)**: *Info Aplikasi GuardDroid > Penggunaan baterai > Izinkan aktivitas latar belakang* & *Izinkan mulai otomatis*.
- **Vivo / iQOO (FuntouchOS)**: *Info Aplikasi GuardDroid > Baterai > Penggunaan daya latar belakang tinggi* & *Mulai otomatis*.
- **Samsung (One UI)**: *Info Aplikasi GuardDroid > Baterai > Tidak dibatasi (Unrestricted)*.

---

## 4. Cara Menjalankan Shizuku (Tanpa Root)

Shizuku memungkinkan GuardDroid menyalakan GPS, data seluler, dan Wi-Fi dari jarak jauh tanpa root.

### Tanpa PC (Android 11+, Wireless Debugging)
1. Instal aplikasi **Shizuku** dari Google Play Store atau GitHub resmi.
2. Aktifkan **Opsi Pengembang**: buka *Pengaturan > Tentang Ponsel > ketuk Nomor Versi (Build Number) 7 kali*.
3. Hubungkan HP ke Wi-Fi.
4. Buka *Opsi Pengembang > aktifkan Wireless Debugging (Proses debug nirkabel)*.
5. Buka aplikasi Shizuku > pilih **Pairing** > buka *Wireless Debugging > Pasangkan perangkat dengan kode pemasangan*, lalu masukkan kode 6 digit di notifikasi Shizuku.
6. Kembali ke layar utama Shizuku dan ketuk **Start**.
7. Buka GuardDroid > tab **Status** > ketuk baris **Shizuku** > pilih **Izinkan sepanjang waktu**.

### Lewat Kabel USB PC (DISARANKAN untuk Non-Root agar TAHAN WI-FI MATI!)
Kenapa lewat USB jauh lebih baik daripada Wireless Debugging? Karena pada Android 11–16, **Wireless Debugging otomatis dimatikan oleh sistem begitu Wi-Fi dimatikan atau keluar rumah**, sehingga server Shizuku ikut berhenti. Sebaliknya, Shizuku yang dijalankan lewat **kabel USB PC** tetap hidup meski kabel dicabut dan **tetap aktif walau Wi-Fi dimatikan atau pindah ke data seluler** (hanya berhenti saat HP di-restart penuh).

Aktifkan **USB Debugging**, hubungkan kabel USB ke PC, lalu jalankan sekali:

```powershell
adb shell pm grant com.guarddroid.app android.permission.WRITE_SECURE_SETTINGS
adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
```

Atau jalankan skrip `scripts/start_shizuku_adb.sh` di Linux/macOS/Git Bash.

**Penting:** Pada HP non-root, proses Shizuku otomatis berhenti setiap kali HP di-restart (sedangkan izin `WRITE_SECURE_SETTINGS` tetap permanen di sistem). Untuk perlindungan yang **tahan Wi-Fi mati sekaligus tahan restart penuh**, gunakan akses **Root (Magisk / KernelSU / APatch)**.

---

## 5. Daftar Lengkap Perintah SMS

Contoh di bawah menggunakan kode rahasia `GARUDA947` dan PIN darurat `4821`. Huruf besar atau kecil tidak berpengaruh.

| Perintah dari Nomor Terpercaya | Perintah dari HP Pinjaman (Mode PIN Aktif) | Fungsi |
|---|---|---|
| `GARUDA947` | `GARUDA947 4821` | Menyalakan GPS, Data & Wi-Fi otomatis (via Root/Shizuku), menunggu GPS baru aktif, lalu membalas tautan Peta & Arah Google Maps |
| `GARUDA947 WAKE` | `GARUDA947 4821 WAKE` | Kontrol penuh: matikan Mode Pesawat & Hemat Baterai, paksa nyalakan GPS + Data + Wi-Fi, lalu kirim lokasi GPS baru |
| `GARUDA947 TRACK` | `GARUDA947 4821 TRACK` | Melacak berkala setiap 2 menit sebanyak 10 kali (20 menit) |
| `GARUDA947 TRACK STOP` | `GARUDA947 4821 TRACK STOP` | Menghentikan pelacakan berkala |
| `GARUDA947 RING` | `GARUDA947 4821 RING` | Membunyikan alarm keras + getar 30 detik (menembus mode senyap) |
| `GARUDA947 FLASH` | `GARUDA947 4821 FLASH` | Mengedipkan senter kamera belakang (SOS) selama 20 detik |
| `GARUDA947 MSG <teks>` | `GARUDA947 4821 MSG <teks>` | Menampilkan pesan darurat layar penuh di atas layar kunci + tombol panggil pemilik |
| `GARUDA947 STOP` | `GARUDA947 4821 STOP` | Mematikan alarm, senter SOS, dan/atau menghentikan pelacakan berkala |
| `GARUDA947 LOCK` | `GARUDA947 4821 LOCK` | Mengunci layar HP seketika (butuh Device Admin aktif) |
| `GARUDA947 DATA ON` | `GARUDA947 4821 DATA ON` | Menyalakan data seluler semua slot SIM (butuh Root/Shizuku) |
| `GARUDA947 DATA OFF` | `GARUDA947 4821 DATA OFF` | Mematikan data seluler (butuh Root/Shizuku) |
| `GARUDA947 WIFI ON` | `GARUDA947 4821 WIFI ON` | Menyalakan Wi-Fi (butuh Root/Shizuku) |
| `GARUDA947 WIFI OFF` | `GARUDA947 4821 WIFI OFF` | Mematikan Wi-Fi (butuh Root/Shizuku) |
| `GARUDA947 LOC ON` | `GARUDA947 4821 LOC ON` | Menyalakan GPS akurasi tinggi (butuh Root/Shizuku) |
| `GARUDA947 LOC OFF` | `GARUDA947 4821 LOC OFF` | Mematikan GPS (butuh Root/Shizuku) |
| `GARUDA947 AIRPLANE OFF` | `GARUDA947 4821 AIRPLANE OFF` | Mematikan Mode Pesawat (butuh Root/Shizuku) |
| `GARUDA947 STATUS` | `GARUDA947 4821 STATUS` | Mengecek baterai, GPS, jaringan, Root/Shizuku, Device Admin, izin latar belakang, dan info SIM |
| `GARUDA947 HELP` | `GARUDA947 4821 HELP` | Membalas ringkasan daftar perintah |

---

## 6. Troubleshooting Masalah Umum

| Gejala | Penyebab Utama | Solusi |
|---|---|---|
| Izin SMS/Lokasi selalu ditolak tanpa dialog muncul | Android 13+ memblokir *Restricted Settings* pada APK manual | Buka **Info Aplikasi GuardDroid > titik tiga kanan atas > Izinkan pengaturan terbatas**, atau tekan **Izinkan otomatis via Shizuku**. |
| `Kirim SMS uji` gagal di HP Dual-SIM | Pulsa SMS habis, tidak ada sinyal, atau SIM default SMS belum dipilih | Pastikan SIM aktif memiliki pulsa SMS dan cek pesan penyebab di kotak hasil uji (tab **Uji & Log**). GuardDroid otomatis memilih SIM aktif pertama jika default SMS belum disetel. |
| SMS perintah tidak dibalas saat layar mati lama | Penghemat baterai OEM (MIUI/ColorOS/OneUI) mematikan proses latar belakang | Aktifkan **Bebas hemat baterai** di GuardDroid dan aktifkan **Autostart / Tidak dibatasi** di pengaturan sistem HP. |
| Koordinat GPS kurang akurat di dalam ruangan | Sinyal satelit tertutup atap | Aktifkan toggle **Nyalakan Wi-Fi otomatis** di tab Pengaturan agar Google Fused Location memakai pemindaian Wi-Fi sekitar. |
| Perintah `DATA ON` / `LOC ON` gagal | Shizuku belum berjalan atau belum diberi izin | Jalankan Shizuku dan setujui akses GuardDroid di tab **Status**. |
| Aplikasi tidak bisa di-uninstall saat tidak dipakai lagi | Device Admin masih aktif (memang dirancang demikian) | Buka GuardDroid > tab **Status** > ketuk **Anti-uninstall & kunci layar** > pilih **Nonaktifkan**, lalu uninstall seperti biasa. |

---

## 7. Arsitektur & Cara Build dari Source Code

### Alur Kerja Internal
```text
SmsReceiver -> CommandRouter (kode) -> Authorizer (nomor terpercaya / PIN) -> LocateService (WakeLock + FGS)
                                                                                 |-- PrivilegedShell (Shizuku / root)
                                                                                 |-- Locator (Fused GPS + LocationManager fallback)
                                                                                 |-- AlarmPlayer (suara + getar + stop bersih)
                                                                                 |-- AdminReceiver (kunci layar + anti-uninstall)
                                                                                 |-- Reporter (Dual-SIM SMS + retry back-off)
                                                                                 +-- EventLog (riwayat lokal 20 entri)

BootSimReceiver    -> deteksi ganti SIM (subscriptionId + slot + operator)
LowBatteryReceiver -> kirim lokasi otomatis saat baterai lemah
```

### Build Manual (JDK 17/21 + Android SDK)
```powershell
./gradlew testDebugUnitTest assembleDebug
```
Hasil APK berada di `app/build/outputs/apk/debug/app-debug.apk`.

---

## Privasi & Penggunaan yang Sah

GuardDroid tidak memiliki server backend, tidak memakai SDK analitik, dan tidak mengirim data ke pihak ketiga. Seluruh konfigurasi disimpan secara lokal pada perangkat (`allowBackup="false"`), dan lokasi hanya dikirim lewat SMS ke nomor yang Anda otorisasi.

Gunakan aplikasi ini hanya pada perangkat milik Anda sendiri atau perangkat anggota keluarga dengan sepengetahuan dan persetujuan mereka. Lisensi: [MIT](LICENSE).

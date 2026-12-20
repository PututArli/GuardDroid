# Security Policy

## Melaporkan Kerentanan Keamanan

Jika Anda menemukan celah keamanan pada GuardDroid, terutama yang memungkinkan perintah SMS dijalankan tanpa kode rahasia yang benar, melewati daftar kontak terpercaya/PIN, atau membocorkan data lokasi ke pihak yang tidak sah, mohon laporkan secara privat sebelum membuka issue publik:

- Gunakan fitur **Report a vulnerability** (tab Security > Advisories) pada repositori `PututArli/GuardDroid`.
- Sertakan model perangkat, versi Android, dan langkah reproduksi yang jelas.

## Ruang Lingkup Keamanan

Kanal kendali jarak jauh GuardDroid hanya melalui SMS yang membawa kode rahasia pemilik (dan PIN opsional untuk nomor tak terdaftar). Tidak ada server backend atau akun cloud. Prinsip utama yang dijaga:

- Kode rahasia (minimal 4 karakter) wajib terverifikasi sebagai token utuh pada setiap perintah.
- Perintah tidak boleh terpicu oleh potongan kata di tengah pesan biasa.
- Penghapusan SMS pemicu via shell melakukan escaping SQL dan argumen shell untuk mencegah command injection.
- `android:allowBackup="false"` aktif agar kode rahasia dan PIN tidak ikut dicadangkan ke backup eksternal.

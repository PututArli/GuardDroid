# Contributing to GuardDroid

Terima kasih atas minat Anda membantu pengembangan GuardDroid. Proyek ini ditulis dengan Kotlin yang ringkas dan mudah diaudit.

## Cara Berkontribusi
- **Laporkan bug**: Buka Issue baru dengan menyertakan tipe HP, versi Android, dan langkah reproduksi.
- **Usulkan fitur**: Buka Issue untuk mendiskusikan kebutuhan dan skenario penggunaannya.
- **Kirim Pull Request**: Pastikan setiap PR fokus pada satu perubahan logis dan lulus unit test.

## Setup Pengembangan
1. Pasang JDK 17/21 dan Android SDK.
2. Clone repositori ini:
   ```bash
   git clone https://github.com/PututArli/GuardDroid.git
   cd GuardDroid
   ./gradlew testDebugUnitTest assembleDebug
   ```
3. File `local.properties` (termasuk `MAPS_API_KEY` opsional) otomatis diabaikan oleh Git. Jangan commit file tersebut.

## Penggunaan yang Bertanggung Jawab
GuardDroid ditujukan untuk melindungi perangkat milik sendiri atau perangkat keluarga dengan persetujuan pemiliknya. Kontribusi yang bertujuan menyembunyikan aplikasi secara diam-diam dari pemilik perangkat atau mengirim data ke server pihak ketiga tanpa izin akan ditolak.

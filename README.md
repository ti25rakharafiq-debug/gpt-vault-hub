# GPT Vault Hub

Aplikasi Android (Kotlin) untuk mengelola beberapa akun ChatGPT milik sendiri dalam satu tempat.
Paket `com.gptvaulthub.app`, Android 7.0+ (minSdk 24), target SDK 34.

## Fitur Utama

- **Multi-Akun Pastel**: tab akun berwarna dengan status dan persentase token.
- **Isolasi Cookie & 24 Identitas Perangkat** per akun.
- **GPT Token Meter** (`o200k_base` / `cl100k_base`). Angkanya perkiraan lokal, bukan angka resmi.
- **Router AI & Neural Topology**: Orkestrator Selektif, Smart Auto, Muter Otomatis, Bergantian, Kuota Longgar, Arena.
- **Maskot Gurita Chibi-Serem**: orb mengambang dan sapaan saat aplikasi dibuka.
- **Upload, Kamera, Voice Note, Share-In**.
- **Download langsung** ke `/storage/emulated/0/Download/` tanpa subfolder.
- **Backup JSON manual** (Merge / Replace). API key tidak ikut diekspor secara default.
- **Tema Light / Dark / System** dengan tombol switch manual.

## Instalasi APK

1. Buka menu **Releases** di repositori ini.
2. Unduh APK terbaru.
3. Izinkan "Instal dari sumber tidak dikenal", lalu pasang.

## Build via GitHub Actions

1. Push ke branch `main`.
2. Buka tab **Actions** dan tunggu workflow build selesai.
3. Unduh APK dari artifact workflow atau dari Releases.

Toolchain: Kotlin 1.9.24, AGP 8.5.0, JDK 17.

## Keamanan

- Tidak ada API key yang ditanam di kode. API key diisi manual di menu **Atur**.
- Tidak ada server lokal di perangkat (port 9090 tidak dipakai).
- File backup JSON dapat berisi cookie sesi. Perlakukan seperti kata sandi dan jangan dibagikan.

## Catatan Penggunaan

Aplikasi ini tidak berafiliasi dengan OpenAI. Otomatisasi, rotasi akun untuk melewati batas pemakaian,
dan penyamaran identitas perangkat dapat melanggar ketentuan layanan ChatGPT dan berisiko membuat akun
dibatasi atau diblokir. Gunakan dengan risiko sendiri.

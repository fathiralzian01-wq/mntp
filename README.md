# Shopee Bot (APK)

Build otomatis lewat GitHub Actions. Setelah push, buka tab **Actions** > build terbaru > **Artifacts** > `shopee-bot-apk`.

Cara pakai di HP:
1. Install APK. Android 13+: Pengaturan > Aplikasi > Shopee Bot > titik tiga > **Izinkan pengaturan terbatas**.
2. Buka app > tombol 1 > aktifkan **Shopee Bot** di Accessibility.
3. Isi jam sale, delay, varian > **MULAI**.
4. Buka halaman produk di Shopee dan diamkan. Captcha diselesaikan manual.

## Folder `captcha-solver/`
Berisi proyek Python `shopee-captcha-solver` (klien SadCaptcha untuk Selenium/Playwright/nodriver).
Proyek ini terpisah dari aplikasi Android (berjalan di desktop, butuh Python >= 3.10 dan API key SadCaptcha),
jadi tidak ikut ter-build oleh Gradle / GitHub Actions. Lihat `captcha-solver/README.md`.

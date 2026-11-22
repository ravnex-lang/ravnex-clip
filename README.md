# RAVNEX CLIP — bağımsız Android uygulaması ve işleme motoru

Bu kaynaklar, daha önce depoya konmuş OpenShorts/Capacitor web uygulamasından **ayrı olarak sıfırdan** yazılmıştır.

- `native-android/` — RAVNEX'e özel Java/Android APK istemcisi. Harici web sayfası değildir.
- `backend/` — self-hosted FFmpeg, faster-whisper ve OpenCV işlem motoru.
- `.github/workflows/android-apk.yml` — doğrudan Android projesini derler.
- `.github/workflows/native-engine-ci.yml` — MP4 ve HTTP entegrasyon testleri.

Uygulama sunucusuz gelişmiş otomatik transkripsiyon/klip render işlemi gerçekleştiremez. Telefon ve sunucunun ulaşabileceği adres, API anahtarı ve kurulum gereklidir. Bu, demo iddiası değil mimari sınırdır.

Mevcut depodaki `dashboard/` ve eski Python hizmetleri yeni Android uygulaması tarafından kullanılmaz. Bunlar geçmiş çalışma olarak korunmuştur; yeni mimari mevcut OpenShorts kodunu kopyalamaz.

Kullanım için `backend/README.md`'deki adımları izleyin. Yalnızca sahibi olduğunuz veya gerekli izinleri aldığınız videoları işleyin.
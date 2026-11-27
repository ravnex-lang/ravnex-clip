# RAVNEX Clip — Bağımsız Android 9:16 Video Üretim Stüdyosu

Reklamsız, filigransız, zorunlu ek ücret veya kişisel bilgisayar sunucusu gerektirmeden Android üzerinde (POCO X8 Pro / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan yerel Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec video klip uygulaması.

## Temel Özellikler

- **Gerçek 1080p 9:16 MP4 (opsiyonel 2K / 4K):** Tek geçişli OpenGL ES 2.0 + MediaCodec H.264/AAC kodlama, donanım kodlayıcısı (`MediaCodecInfo.VideoCapabilities`) canlı denetimi ve donanım → yazılım otomatik yedekleme.
- **Gerçek Sabit Kare Hızı (CFR):** 24 / 30 / 45 / 60 FPS (ve cihaz desteklerse opsiyonel 90 / 120 FPS) — `EGLExt.eglPresentationTimeANDROID` ile kesin kare zamanlaması.
- **Çoklu Anlamlı Klip (en az 3 klip, 10–60 sn ve opsiyonel 60–120+ sn):**
  - Bağlı AI sağlayıcısı varsa transkript tabanlı anlamsal seçim.
  - Çevrimdışı durumda cihaz içi PCM ses enerjisi + konuşma duraklaması + sahne kesme analizi.
  - Her klip izole işlenir ve tamamlanınca tek tek önizlenebilir, kesilebilir ve yeniden üretilebilir.
- **Dinamik Akıllı Kadraj + Manuel Düzenleme:** Gömülü çevrimdışı ML Kit yüz takibi + hareket/kenar algılama + sahne/konuşmacı geçişinde anında odaklama (`SmartCropEngine`), ayrıca Sığdır, Bulanık Arka Plan ve Manuel (X/Y/Zoom) modları.
- **Türkçe Otomatik Altyazı, Çeviri ve Bağımsız Satır Ortalama:**
  - `SubtitleRenderer` hiçbir zaman `StaticLayout` kullanmaz; her satır kendi ölçülen genişliğine göre `x = (canvasW - lineWidth) / 2` ile bağımsız ortalanır (2. ve 3. satır kayması yoktur).
  - Otomatik konuşma tanıma: **Groq Whisper** (`whisper-large-v3-turbo` / `whisper-large-v3`, kelime zaman damgalı) → **OpenAI Whisper** → **Gemini Doğrudan Ses Analizi**.
  - Çeviri: Bağlı AI sağlayıcıları veya **%100 ücretsiz çevrimdışı ML Kit Translate** (Türkçe ↔ İngilizce, Almanca, Fransızca, İspanyolca, Arapça, Rusça).
  - Serbest altyazı düzenleme, SRT içe/dışa aktarma, 5 görsel stil ve 3 konum (Üst / Orta / Alt).
- **Galeriden Yükleme, Önizleme, Tekli & Toplu Kaydetme:** Media3 ExoPlayer ile uygulama içi 9:16 önizleme, `MediaStore` üzerinden doğrudan `Movies/RAVNEX Clip` galerisine tekli/toplu kayıt, MP4+SRT ZIP paketi ve paylaşım.

## Hesap ve AI Entegrasyonları

- **Doğrudan AI API + Canlı Model Keşfi (HTTP 404 korumalı, şifreli yerel saklama ve gerçek canlı test):**
  - **Google Gemini** (`generativelanguage.googleapis.com/v1beta`), **Groq Cloud**, **NVIDIA NIM**, **OpenRouter** (**Tek Tıkla OAuth 2.0 PKCE Hesapla Giriş** + API anahtarı, `:free` modeller öncelikli), **Claude (Anthropic)**, **OpenAI API**, **DeepSeek**, **Kimi (Moonshot AI)**, **Mistral AI**, **Kendi Sunucun / Ollama / RAVNEX Backend**.
- **Abonelik ve Web Hesabı Köprüleri (gizlenmez, şeffaf durum + canlı erişim/uygulama testi):**
  - **Google AI Pro**, **ChatGPT Plus**, **Claude Pro / Web**, **Google Flow** — bu servisler tüketici web aboneliklerini 3. parti OAuth API olarak sunmadığı için dürüst biçimde etiketlenir; uygulama içi "İstemi Kopyala & Aç" + "JSON Yanıtı İçe Aktar" köprüsüyle ek API ücreti ödemeden kullanılabilir.
- **Video Kurgu Uygulamaları:** **CapCut** ve **Alight Motion** için gerçek `PackageManager` kurulum algılama ve `FileProvider` ile tek tıkla MP4 aktarımı.
- **Cihaz İçi Ücretsiz Motorlar:** ML Kit yüz takibi, ses+sahne analizi, ML Kit çevrimdışı çeviri ve donanım H.264/AAC kodlama her zaman çevrimdışı ve ücretsiz hazırdır.

## Android APK Kurulumu (POCO X8 Pro / Android 8–16)

1. GitHub Releases veya GitHub Actions → **Build RAVNEX Clip APK** (`develop` dalı) son yeşil çalıştırmadan **`RAVNEX-Clip-release-APK`** (`app-release.apk`) dosyasını indirin.
2. Android cihazınızda bilinmeyen kaynaklardan APK kurulumuna izin verip kurun (imzalıdır).
3. İsteğe bağlı: **Hesaplar** sekmesine girip hazır **Gemini**, **Groq** ve **NVIDIA** API anahtarlarınızı girin ve **"Gerçek Bağlantı Testi"** ile doğrulayın; dilerseniz **OpenRouter** ile tek tıkla hesap girişi yapın.

## Doğrulama

- `.github/workflows/build-apk.yml`: 10/10 JVM birim testi (anti-404 canlı katalog, HTTP 404/429/401 failover, Claude/Groq Whisper, bağımsız satır ortalama matematiği, akıllı kadraj ve çoklu klip seçimi) + imzalı Debug & Release APK derlemesi ve `apksigner` doğrulaması.
- `.github/workflows/android-local-video.yml`: KVM x86_64 Android emülatöründe gerçek 40 sn hareketli yüzlü H.264/AAC video ile 3 bağımsız 1080×1920 klip, 24/30/45/60 FPS `ffprobe` doğrulaması, piksel düzeyinde bağımsız Türkçe altyazı ortalama testi ve dinamik sol→sağ yüz takibi testi.
- `.github/workflows/android-emulator-smoke.yml`: Android emülatörde kurulum, açılış, sıfır çökme ve ekran görüntüsü doğrulaması.
- Ayrıntılı test kanıtları ve dürüst kısıtlamalar: `verification/TEST_REPORT.md`.
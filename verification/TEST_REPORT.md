# RAVNEX Clip — Uçtan Uca Doğrulama Raporu (27 Kasım 2026)

## Doğrulanan Sürüm & Mimari

- **Dal:** `develop` (`native-android/`, Kotlin 2.2.21 + Jetpack Compose + OpenGL ES 2.0 + MediaCodec/MediaMuxer + Media3 ExoPlayer 1.11.1 + ML Kit Face Detection / Language ID / Translate)
- **Hedef Uyumluluk:** `minSdk 26`, `targetSdk 35`, `compileSdk 36`, ABI: `arm64-v8a`, `armeabi-v7a`, `x86_64` (POCO X8 Pro / HyperOS / Android 8–16 uyumlu)

## Gerçek Android Emülatör MP4 & `ffprobe` Kanıtları

Aşağıdaki çıktılar GitHub Actions KVM x86_64 Android API 30 emülatörü üzerinde üretilip `ffprobe` ve piksel/kare analizi ile doğrulandı (`RAVNEX CLIP Android Offline MP4 Test`, koşu `#45992923787`, commit `333e8b2`):

| Çıktı Dosyası | Çözünürlük | Video / Ses | `avg_frame_rate` | Süre | Boyut / Bitrate | Durum |
|---|---|---|---|---|---|---|
| `verify_24fps.mp4` | `1080×1920` | `h264` / `aac` | `24/1` (24.00 FPS) | `4.01 sn` | `2.0 MB` / `4.2 Mbps` | PASS |
| `verify_30fps.mp4` | `1080×1920` | `h264` / `aac` | `30/1` (30.00 FPS) | `4.01 sn` | `2.4 MB` / `5.0 Mbps` | PASS |
| `verify_45fps.mp4` | `1080×1920` | `h264` / `aac` | `45/1` (45.00 FPS) | `4.01 sn` | `3.5 MB` / `7.3 Mbps` | PASS |
| `verify_60fps.mp4` | `1080×1920` | `h264` / `aac` | `60/1` (60.00 FPS) | `4.01 sn` | `4.5 MB` / `9.4 Mbps` | PASS |
| `e2e_clip_1.mp4` | `1080×1920` | `h264` / `aac` | `30/1` (30.00 FPS) | `10.41 sn` | `6.2 MB` / `5.0 Mbps` | PASS |
| `e2e_clip_2.mp4` | `1080×1920` | `h264` / `aac` | `30/1` (30.00 FPS) | `10.42 sn` | `6.2 MB` / `5.0 Mbps` | PASS |
| `e2e_clip_3.mp4` | `1080×1920` | `h264` / `aac` | `30/1` (30.00 FPS) | `10.42 sn` | `10.5 MB` / `8.5 Mbps` | PASS |

### Ek Doğrulanan Kontroller
- **Dinamik Akıllı Kadraj (ML Kit + SmartCropEngine):** 40 sn'lik 1280×720 kaynak videoda sol mavi paneldeki yüz (`e2e_clip_1_frame.png`), konuşmacı geçişiyle sağ kırmızı-kahve paneldeki yüz (`e2e_clip_2_frame.png`) ve soldan sağa kayan yüz (`e2e_clip_3.mp4` `t=1s/7s/9s`) gerçek ML Kit yüz algılamasıyla 9:16 kare merkezinde kilitli tutuldu.
- **Bağımsız Satır Ortalama (Türkçe Altyazı):** `ClipEngineInstrumentedTest.subtitleRendererCentersEveryTurkishLineIndependentlyByPixels` gerçek Android emülatöründe 3 satırlı Türkçe metni (`ÇĞIİÖŞÜçğıiöşü`) 1080×1920 piksel üzerinde ölçerek her satırın yatay merkez sapmasının `≤ 14 px` olduğunu doğruladı; ayrıca tüm E2E MP4 karelerinde yanmış altyazılar görsel olarak denetlendi.
- **Anti-404 AI Orkestrasyon & Birim Testleri (`RavnexCoreUnitTest`, 10/10 PASS):** Gemini 1.5 / TTS / Embedding filtresi, Groq `mixtral` / `llama-3.1-70b` / `orpheus` / `guard` filtresi, NVIDIA NIM & OpenRouter `:free` sıralaması, OkHttp `MockWebServer` ile gerçek HTTP 404 kendi kendine iyileşme, HTTP 401 dürüst hata bildirimi, Claude `x-api-key`/`anthropic-version` başlıkları, Groq Whisper `verbose_json` kelime zaman damgaları ve SRT gidiş-dönüş testi doğrulandı.

## Bilinen Gerçek Sınırlamalar (Dürüst Beyan)

1. **Fiziksel POCO X8 Pro Cihazı:** Bu ortamda fiziksel telefon bağlı değildir; donanım kodlayıcısı (`MediaCodecInfo.VideoCapabilities`) canlı sorgusu, MediaTek/Qualcomm HW→SW yedeklemesi, HyperOS foreground servisi ve `arm64-v8a` kütüphaneleri eklendi ancak fiziksel POCO X8 Pro üzerinde canlı kurulum/2K-4K-90/120 FPS testi kullanıcı cihazında yapılmalıdır.
2. **Canlı Üçüncü Parti AI Anahtarlarıyla Gerçek Ağ Çağrısı:** Depoda kullanıcıya ait canlı Gemini/Groq/NVIDIA API anahtarları saklı olmadığı için bu sağlayıcıların HTTP 404/401/429/200 davranışları `MockWebServer` + canlı 2026 dökümantasyon şemalarıyla test edildi; kullanıcı anahtarları uygulama içindeki **"Gerçek Bağlantı Testi"** butonuyla canlı doğrulanır.
3. **Tüketici Web Abonelikleri (Google AI Pro, ChatGPT Plus, Claude Pro, Google Flow):** Sağlayıcılar resmi 3. parti tüketici OAuth API'si sunmadığından doğrudan arka plan API çağrısı yapılamaz; uygulama bu sınırlamayı gizlemeden dürüstçe gösterir ve güvenli "İstemi Kopyala & Aç + JSON İçe Aktar" köprüsüyle aboneliğin kullanılmasını sağlar.
4. **Tamamen Çevrimdışı Türkçe Konuşma Tanıma (ASR):** APK boyutunu (~150–300 MB) şişirmemek ve yüksek WER kalitesizliğini engellemek için otomatik Türkçe konuşma tanıma Groq Whisper (ücretsiz katman) / Gemini Ses / OpenAI Whisper veya opsiyonel kişisel sunucu üzerinden çalışır; API anahtarı olmadan video kesme, dinamik yüz kadrajı, 24–60 FPS 1080p MP4 üretimi, elle/SRT altyazı ekleme ve ML Kit çevrimdışı çeviri tamamen çevrimdışı çalışır.
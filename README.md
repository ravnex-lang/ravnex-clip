# RAVNEX Clip V3 — Profesyonel Kalite ve Güvenilirlik Güncellemesi

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec 9:16 kısa video üretim stüdyosu.

> **Önemli Durum Notu:** V3 şu anda **`feature/ravnex-clip-v3`** geliştirme dalındadır (`versionName 3.0.0`, `versionCode 30`). Fiziksel POCO X8 Pro testi tamamlanmadan ve kalıcı release keystore sırları tanımlanmadan kararlı (`stable`) veya nihai dağıtım sürümü ilan edilmez.

## Sürüm Koruma ve Geri Dönüş (V1 & V2 Dokunulmadan Korundu)

- **V1 Kararlı Başlangıç Sürümü:** Commit `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` → Dal **`stable/v1-2e9e4da`**, etiket **`v1.0.0-baseline-2e9e4da`**, `develop` dalı değiştirilmeden korunmaktadır.
- **V2 Kararlı Yedek Sürümü:** Commit `26628bda5a7cdcd72677de37cc7dbd338f2bb630` (doğrulanan kod `b5fda954c0032cb5c304ab4a8ab9268d8880ad1d`) → Dal **`stable/v2`**, etiket **`v2.0.0-baseline-26628bd`**, dal `feature/ravnex-clip-v2` değiştirilmeden korunmaktadır.
  - V2 Geçici CI APK Artifact: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025615422/artifacts/15212333728` (son saklama tarihi: `2027-02-25T15:31:08Z`, sertifika SHA-256: `18f6407e...7372f5b`).
- **Paket Kimliği & Şema Uyumluluğu:** `applicationId = com.ravnex.clip` ve `ApiKeyStore.FILE_NAME = "ravnex_clip_keys_v2"` korunmuştur.

## APK İmzalama Gerçeği ve Kalıcı Release Keystore Kurulumu (Kritik)

- **V2 → V3 Yükseltme Gerçeği:** V2 CI APK'sı (`18f6407e...`) geçici bir GitHub Actions hata ayıklama sertifikasıyla imzalandığı için özel anahtarı geri getirilemez. Bu nedenle V2 üzerine doğrudan veri kayıpsız yükseltme iddia edilmez; kalıcı anahtarla imzalanmış ilk V3 kurulumunda bir defalık temiz kurulum gerekir.
- **Sıkı İmza Kapısı (`RAVNEX_STRICT_RELEASE_SIGNING`):** Depo sırları eksikse CI **asla** geçici sertifikalı bir APK'yı "Final Release" olarak etiketlemez; yalnızca açıkça **`RAVNEX-Clip-V3-TEST-APK`** üretir.
- **Güvenli Yedekleme & Geri Yükleme:** **Ayarlar → Güvenli Yedekleme & Geri Yükleme** üzerinden tüm klip geçmişi, SEO/meta verileri ve özel altyazı stillerini JSON olarak yedekleyip geri yükleyebilirsiniz (`containsApiKeys = false` — güvenlik gereği API anahtarları dışa aktarılmaz, temiz kurulumda bir defa yeniden girilir).
- **Kalıcı Release Keystore Kurulumu (4 Adım — Kendi Cihazınızda Çalıştırın; Parolaları Asla Sohbete/Koda Yazmayın):**
  1. Kendi bilgisayarınızda veya Termux üzerinde kalıcı PKCS12 keystore oluşturun ve güvenli bir parola yöneticisinde yedekleyin:
     ```bash
     keytool -genkeypair -v -keystore ravnex-release.p12 -storetype PKCS12 -alias ravnex_release \
       -keyalg RSA -keysize 4096 -validity 10000
     ```
  2. Dosyayı tek satır Base64'e çevirin:
     ```bash
     base64 -w 0 ravnex-release.p12 > ravnex-release.b64
     ```
  3. GitHub Deposu → **Settings → Secrets and variables → Actions → New repository secret** ekranında şu 4 sırrı tanımlayın:
     - `RAVNEX_KEYSTORE_BASE64` (`ravnex-release.b64` içeriği)
     - `RAVNEX_KEYSTORE_PASSWORD`
     - `RAVNEX_KEY_ALIAS` (`ravnex_release`)
     - `RAVNEX_KEY_PASSWORD`
  4. **Actions → Build RAVNEX Clip APK → Run workflow (`feature/ravnex-clip-v3`)** çalıştırın. CI artık **`RAVNEX-Clip-V3-RELEASE-FINAL-APK`** üretecek ve sonraki tüm V3.x güncellemeleri veri kayıpsız doğrudan üstüne kurulacaktır.

## V3 Başlıca Kalite ve Güvenilirlik Yükseltmeleri

1. **Gerçek AI Klip Seçimi V3:** İçerik türüne duyarlı seçim (`Otomatik / Podcast / Eğlence / Oyun / Vlog / Eğitim`), 27–60+ dakikalık tam video örtüşen pencereleri, pencere arası tekrar/yakın-kopya eleme (zaman + Türkçe kelime Jaccard benzerliği), konuşma başı/sonu ölü sessizlik kırpma (`>0.6s / >0.8s`), kesin `[minSec..maxSec]` kısa kaynak koruması (onaysız aralık dışı klip üretmez), ikinci tur anlatı doğrulaması ve dürüst multimodal açıklama (`Transkript + seçili örnek kareler; tüm video izlenmedi`).
2. **Akıllı Kadraj V3 (Ses-Görsel Füzyon & 8 Mod):** Gömülü ML Kit `.enableTracking()` anonim `trackingId` + klip zamanına hizalı PCM RMS ses enerjisi eşleşmeli çok kareli dudak varyansı + 2 karelik histerezis (sessiz esneme/bakışta yanlış konuşmacıya atlamaz), 3+ kişili grupta otomatik yüz-güvenli `BLUR_BG` geniş kadraj, 2 konuşmacılı podcastte otomatik `SPLIT_SCREEN`, oyun/yayında HUD-güvenli `GAMING_FACECAM`, yüz kesilmesini engelleyen otomatik zoom/headroom/altyazı güvenli bölge sınırlaması, birebir önizleme-render eşleşmesi ve ölçülebilir `CropQualityMetrics` (yüz kadrajda kalma oranı, sıçrama sayısı).
3. **Profesyonel Türkçe Altyazı & ASR V3 (14 Stil + Özel Stil):** 6 dakikalık 4 sn örtüşmeli ses parçaları + sınır tekrar birleştirme (`deduplicateOverlapCues`) + başarısız parça zaman aralığı raporlama, yetim kelime önlemeli dengeli 2 satır piksel genişliği kırma (%84 güvenli bölge + bağımsız satır ortalama), dürüst `hasRealWordTimestamps` ayrımı (gerçek Whisper kelime zamanı vs tahmini vurgu), opsiyonel zaman-damgası koruyan Türkçe imla düzeltme, gömülü yakılı altyazı risk uyarısı ve **ASR başarısız olduğunda zorunlu kullanıcı seçimi** (**"Altyazıyı Tekrar Dene"** vs **"Altyazısız Devam Et"** — asla sessiz başarı sayılmaz).
4. **Görüntü, Ses, Kararlılık & Kapak V3:** `QualityProfile` profiline bağlı `I-frame` aralığı + BT.709 SDR renk meta verisi, DC-offset giderme + gürültü kapılı konuşma normalizasyonu + yumuşak tepe sınırlayıcı, dışa aktarım sonrası A/V senkron sapması (`avSyncDriftMs`) ve render süresi ölçümü, eşzamanlı iş izolasyonu (`AtomicLong activeJobSequence`) ve ML Kit yüz kutusu kaçınmalı **Yüz-Güvenli Kapak JPG** (`CoverFrameExtractor`).
5. **AI Orkestrasyon, Maliyet Koruması & Hata Tanılama V3:** Varsayılan **Ücretsiz Mod AÇIK** + OpenRouter `$0 / :free` filtresi, HTTP `400` (Claude kredi vs geçersiz istek), `402` (DeepSeek/Mistral bakiye), `429` (OpenRouter yoğunluk vs günlük kota + `Retry-After`) kök neden tanılaması, geçici `429/5xx` sınırlı üstel geri çekilmeli tekrar deneme ve tüm log/denetim kayıtlarında anahtar gizleme (`redactSecrets`).

## Doğrulama ve Kanıtlar

V2 vs V3 karşılaştırmalı test tablosu, gerçek Android emülatör MP4 / `ffprobe` / SSIM (`0.9537`) / PSNR (`31.07 dB`) / 2-sürüm yerinde yükseltme (`v30 → v31`) kanıtları ve dürüst `PASS / FAIL / BLOCKED` tablosu [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında belgelenmiştir.
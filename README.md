# RAVNEX Clip V4 — Multi-Format Professional Video Studio

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec çoklu format video üretim stüdyosu.

> **Önemli Durum Notu:** V4 şu anda **`feature/ravnex-clip-v4`** geliştirme dalındadır (`versionName 4.0.0`, `versionCode 40`). Fiziksel POCO X8 Pro testi tamamlanmadan ve kalıcı `RAVNEX_KEYSTORE_*` sırları tanımlanmadan kararlı (`stable`) veya nihai dağıtım sürümü ilan edilmez. Hesap/bulut/Admin/abonelik/reklam/ödeme V4 kapsamı dışındadır.

## Sürüm Koruma ve Geri Dönüş (V1, V2 ve V3 Dokunulmadan Korundu)

- **V1 Kararlı Başlangıç Sürümü:** Commit `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` → Dal **`stable/v1-2e9e4da`**, etiket **`v1.0.0-baseline-2e9e4da`**, `develop` dalı değiştirilmeden korunmaktadır.
- **V2 Kararlı Yedek Sürümü:** Commit `26628bda5a7cdcd72677de37cc7dbd338f2bb630` → Dal **`stable/v2`**, etiket **`v2.0.0-baseline-26628bd`**, dal `feature/ravnex-clip-v2` korunmaktadır.
  - V2 Geçici CI APK Artifact: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025615422/artifacts/15212333728` (süre sonu: `2027-02-25T15:31:08Z`).
- **V3 Kararlı Referans Sürümü:** Commit `66f4924ac0af081c41e0f10b30e37d84a999f6f5` (doğrulanan kod `957048504793130c15d5da40ddeb5e47f4ec7ddb`) → Dal **`stable/v3`**, etiket **`v3.0.0-baseline-66f4924`**, dal `feature/ravnex-clip-v3` korunmaktadır.
  - V3 Geçici CI TEST APK Artifact: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46049416386/artifacts/15224212940` (süre sonu: `2027-02-25T18:25:55Z`).
- **Paket Kimliği & Şema Uyumluluğu:** `applicationId = com.ravnex.clip` ve şifreli anahtar deposu `ApiKeyStore.FILE_NAME = "ravnex_clip_keys_v2"` korunmuştur; V3 geçmiş/stil JSON verileri V4'e kayıpsız taşınır.

## V4 Başlıca Yeni Yetenekler ve Kalite Yükseltmeleri

1. **Çoklu Format Video Stüdyosu (8 Zorunlu Oran + Özel Boyut + Tek İş Çoklu Format):**
   - **Zorunlu oranlar:** `9:16` (`1080×1920`), `16:9` (`1920×1080`), `1:1` (`1080×1080`), `4:5` (`1080×1350`), `4:3` (`1440×1080`), `3:4` (`1080×1440`), `21:9` (`2520×1080` / donanım sınırında exact 7:3 korumalı güvenli boyut), **`Orijinal`** (kaynak en-boy ve yönünü korur) + **`Özel`** (çift piksel, cihaz kodlayıcı doğrulamalı).
   - **Tek İşte Çoklu Format:** Aynı kaynak video için tek ASR + tek klip analiziyle birden fazla oranda (`9:16 + 16:9 + 1:1` vb.) çakışmayan dosya adlarıyla (`_9x16`, `_16x9`, `_1x1`) üretim.
   - **Platform Hazır Ayarları:** YouTube Shorts, YouTube Yatay (`16:9`), TikTok, Instagram Reels, Instagram Akış (`4:5 / 1:1`), Facebook Reels, X (Twitter).
2. **Profesyonel Altyazı Motoru V4 (Sabit Boyut + 26 Stil + SRT & WebVTT):**
   - **V3 Yazı Boyutu Zıplaması Kökten Çözüldü:** Varsayılan **`Sabit Boyut (FIXED)`** modu + piksel genişliğine göre doğal konuşma grubu sayfalama (`paginateCuesByPixelWidth`), kısa ("Harika!") ve uzun Türkçe cümlelerin **birebir aynı piksel boyutunda** çıkmasını sağlar (gerçek Whisper kelime zaman damgalarını korur; yalnızca tek kırılmaz kelime taşarsa güvenli küçültme uygular). Opsiyonel yumuşak **`Dinamik Boyut`** (`%90–%106`) da sunulur.
   - **Çoklu Format Ölçekleme:** Kısa kenar normalizasyonu (`min(w, h) / 1080f`) ile `21:9` veya `16:9` çıktılarda yazı devasa büyümez; oran bazlı güvenli alanlar (`FormatSafeArea`) ve Türkçe bağlaç/yetim kelime önleme (`ve/de/da/ki/ile/bir/için`) uygulanır.
   - **26 Stüdyo Stili:** V3'teki 14 stilin tamamı korunur + 12 yeni özgün V4 stili (kategori filtreli, aktif kelime kutusu `WORD_PILL_ACCENT`, gerçek etiket varsa dürüst konuşmacı renklendirme, kapatılabilir animasyonlar).
   - **SRT + WebVTT (`.vtt`)** dışa/içe aktarım ve ASR hata penceresinden doğrudan SRT/VTT yapıştırma + gerçek video karesi üzerinde birebir WYSIWYG önizleme.
3. **Akıllı Kadraj V4:**
   - Güçlendirilmiş yüz-kesilmez baş/omuz ve kenar güvenliği (`faceSafeMargin` varsayılan `%36`, izole klip bazlı ML Kit `FaceDetector` ile klipler arası takip sızıntısı sıfırlandı).
   - Eşleşen oranda (`16:9 → 16:9`) gereksiz kırpma yerine **`FIT`**, dikeyden yataya (`9:16 → 16:9`) yüz kesmeyen **`BLUR_BG`**, orana uyumlu **`SPLIT_SCREEN`** (dikeyde üst-alt, yatay/karede yan yana) ve **`GAMING_FACECAM`** (dikeyde bölünmüş, yatay/karede PiP), 3+ grupta **`BLUR_BG`**, manuel kadraj kilidi / takip hızı / maks. zoom / güvenli marj ayarları.
4. **Görüntü, Ses & Depolama Kontrolü:**
   - Zorunlu `360p / 480p / 720p / 1080p` + opsiyonel `2K / 4K`; `24 / 30 / 45 / 60` + opsiyonel `90 / 120 FPS`; manuel bitrate kaydırıcısı + tahmini MB; opsiyonel donanım `H.265/HEVC` canlı kontrolü; 3 ses modu (`Orijinal`, `Dengeli + Limiter`, `Konuşma Netliği + Hafif Gürültü Azaltma`); işlem öncesi `StatFs` boş depolama kontrolü; yerel piksel boyutunu bozmayan çoklu oran kapak üretimi.
5. **Güvenli Yedekleme, Parolalı Şifreli Anahtar Kasası & Türkçe Yardım Merkezi:**
   - Varsayılan JSON yedeği **gizli anahtar içermez** (`containsApiKeys = false`).
   - İsteğe bağlı açık onaylı + güçlü parolalı (`>= 10` karakter) **`.ravnexvault`** API anahtar kasası (`PBKDF2WithHmacSHA256` 120.000 yineleme + `AES-256-GCM`, düz metin anahtar asla yazılmaz).
   - Uygulama içi 4 sekmeli **Türkçe Yardım Merkezi & Başlangıç Rehberi** (doğrulanmış resmi Groq, Google AI Studio, NVIDIA Build, OpenRouter anahtar sayfaları + HTTP 400/401/402/404/429 çözümleri).

## APK İmzalama Gerçeği ve Kalıcı Release Keystore Kurulumu

- **Sıkı İmza Kapısı (`RAVNEX_STRICT_RELEASE_SIGNING`):** `RAVNEX_KEYSTORE_*` sırları tanımlı değilse CI **asla** geçici imzalı APK'yı Final Release olarak yayımlamaz; yalnızca **`RAVNEX-Clip-V4-TEST-APK`** üretir.
- **V3 TEST → V4 TEST Geçiş Uyarısı:** Geçici TEST imzalı derlemeler farklı CI sertifikaları kullandığı için kurulum öncesinde **Ayarlar → Güvenli Yedekleme (JSON)** (ve isterseniz şifreli `.ravnexvault`) alıp kliplerinizi Galeriye kaydedin.
- **Kalıcı Release Keystore Kurulumu (4 Adım — Kendi Cihazınızda Çalıştırın):**
  1. `keytool -genkeypair -v -keystore ravnex-release.p12 -storetype PKCS12 -alias ravnex_release -keyalg RSA -keysize 4096 -validity 10000`
  2. `base64 -w 0 ravnex-release.p12 > ravnex-release.b64`
  3. GitHub Deposu → **Settings → Secrets and variables → Actions** altında `RAVNEX_KEYSTORE_BASE64`, `RAVNEX_KEYSTORE_PASSWORD`, `RAVNEX_KEY_ALIAS`, `RAVNEX_KEY_PASSWORD` sırlarını ekleyin.
  4. **Actions → Build RAVNEX Clip APK → Run workflow (`feature/ravnex-clip-v4`)** çalıştırın → kalıcı imzalı **`RAVNEX-Clip-V4-RELEASE-FINAL-APK`** üretilir ve sonraki tüm V4.x güncellemeleri veri kayıpsız doğrudan üstüne kurulur.

## Doğrulama ve Kanıtlar

V3 vs V4 karşılaştırması, tüm 8 zorunlu oranın gerçek Android emülatör MP4 / `ffprobe` / SSIM (`0.9537`) / PSNR (`31.07 dB`) / görsel kare denetimi / `v40 → v41` yerinde yükseltme kanıtları ve dürüst `PASS / FAIL / BLOCKED` tablosu [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında yer almaktadır.
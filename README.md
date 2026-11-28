# RAVNEX Clip V4.1 — Smart Crop & Multi-Format Quality Fix

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec çoklu format video üretim stüdyosu.

> **Önemli Durum Notu:** V4.1 bir yeni özellik sürümü değil, gerçek POCO X8 Pro çıktılarında (`4855.mp4–4869.mp4`) tespit edilen kadraj, bölünmüş ekran, altyazı okunabilirliği ve encoder bitrate sorunlarına yönelik **hata düzeltme ve kalite sürümüdür** (`feature/ravnex-clip-v4.1`, `versionName 4.1.0`, `versionCode 41`). Fiziksel POCO X8 Pro testi tamamlanmadan ve kalıcı `RAVNEX_KEYSTORE_*` sırları tanımlanmadan kararlı (`stable`) veya nihai dağıtım sürümü ilan edilmez. V5 / hesap / bulut / reklam / ödeme / Admin kapsam dışındadır.

## Sürüm Koruma ve Geri Dönüş (V1, V2, V3 ve V4 Dokunulmadan Korundu)

- **V1 Kararlı Başlangıç Sürümü:** Commit `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` → Dal **`stable/v1-2e9e4da`**, etiket **`v1.0.0-baseline-2e9e4da`**, `develop` dalı değiştirilmeden korunmaktadır.
- **V2 Kararlı Yedek Sürümü:** Commit `26628bda5a7cdcd72677de37cc7dbd338f2bb630` → Dal **`stable/v2`**, etiket **`v2.0.0-baseline-26628bd`**, dal `feature/ravnex-clip-v2` korunmaktadır.
  - V2 Geçici CI APK Artifact: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025615422/artifacts/15212333728` (süre sonu: `2027-02-25T15:31:08Z`).
- **V3 Kararlı Referans Sürümü:** Commit `66f4924ac0af081c41e0f10b30e37d84a999f6f5` (doğrulanan kod `957048504793130c15d5da40ddeb5e47f4ec7ddb`) → Dal **`stable/v3`**, etiket **`v3.0.0-baseline-66f4924`**, dal `feature/ravnex-clip-v3` korunmaktadır.
  - V3 Geçici CI TEST APK Artifact: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46049416386/artifacts/15224212940` (süre sonu: `2027-02-25T18:25:55Z`).
- **V4 Kararlı Referans Sürümü:** Commit `f488ff3cb80857d36e2e26e6918b118dbbfc2348` (doğrulanan V4 kod commit `d75fea1bd7ebb72e04db9d6fc01a7455439060af`) → Dal **`stable/v4`**, etiket **`v4.0.0-baseline-f488ff3`**, dal `feature/ravnex-clip-v4` korunmaktadır.
  - V4 Geçici CI TEST APK Artifact (`v40`): `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46073247894/artifacts/15234367756` (süre sonu: `2027-02-25T21:54:08Z`).
  - *Not:* V4 CI içinde yürütülen `v41` derlemesi yalnızca emülatör yükseltme testi için geçici üretildi ve son kullanıcıya dağıtılmadı; V4.1 dağıtım sürümü **`versionName 4.1.0` / `versionCode 41`** olup CI içinde `v41 → v42` yükseltmesi doğrulanmıştır.
- **Paket Kimliği & Şema Uyumluluğu:** `applicationId = com.ravnex.clip`, şifreli anahtar deposu `ApiKeyStore.FILE_NAME = "ravnex_clip_keys_v2"`, JSON yedek ve `.ravnexvault` şeması korunmuştur; V3/V4 geçmiş ve stil verileri V4.1'e geriye dönük uyumlu okunur.

## V4.1 Kök Neden Düzeltmeleri (Tüm V4 Yetenekleri Korunarak)

1. **Sahne Bazlı Dinamik Akıllı Kadraj (`SmartCropEngine` + `ClipRenderEngine`):**
   - **Klip Boyu Bulanıklık Kilidi Çözüldü (`4855–4857`, `4864–4869`):** V4'te tek bir klip-geneli `resolvedMode` seçildiği için geniş gruptan tek kişilik yakın çekime geçildiğinde klip sonuna kadar `BLUR_BG`'de kilitleniyordu. V4.1, klibi sahnelere ayırır (`segmentIntoScenes`) ve her anahtar karede (`CropKeyframe.activeMode`) keskin `FACE_TRACK` / `SPLIT_SCREEN` / `BLUR_BG` / `FIT` / `OBJECT_TRACK` geçişi yapar.
   - **Önce Grup Sığdırma (`canFitGroupInSingleCrop`) & Yumuşak 17-Tap Bokeh `BLUR_BG`:** Yakın 2–3 kişilik sahneler `1:1` / `4:5` / `9:16` tek keskin kadraja yüz kesilmeden sığıyorsa sıfır bulanıklık ve sıfır bölme çizgisiyle tek tam kare üretilir. Bulanıklık zorunluysa boş kenarlar kırpılarak ön plan büyütülür (`computeSmartBlurForegroundBox`) ve 17-tap çift halkalı radyal bokeh shader kullanılır.
   - **Kare-Hassas `OPTION_CLOSEST` Örnekleme, Çok Sinyalli Sahne Kesimi & Zemin/Kapı Bastırma (`4858–4860`):** `OPTION_CLOSEST_SYNC` GOP sapması kaldırıldı; RGB + histogram + `6×4` uzamsal ızgara ile aynı parlaklıktaki iç mekân kesimleri yakalanıp `±60 ms` ikili aramayla keskinleştirilir, kesimde eski ROI/takip durumu sıfırlanır ve alt zemin (`y > 0.78`) / yan kapı çerçeveleri (`x < 0.07 || x > 0.93`) bastırılır. Ayrıca son örnek zamanı `endMs - 60ms` içine kısıtlanarak klip bitiminde sonraki sahneye taşma engellendi.
   - **5 Kapılı Bölünmüş Ekran Doğrulayıcısı (`validateSplitScreenPanels` — `4861–4863`):** Aynı kişi/çakışan bölge tekrarı (`IoU <= 0.16`, `hOverlap <= 0.22`), panel kenarının yüzü ortadan kesmesi (`isAnyFaceSlicedByRect`) ve konuşmacı çıkınca boş panelde takılma tamamen engellendi; ayrıca GPU katmanında son güvenlik çakışma koruması (`rectIoU > 0.45 → tek panel`) bulunur.
   - **Oranlar Arası Sıra Bağımsızlığı & Döndürülmüş/SAR Kaynak Desteği:** Kaynak gözlemleri (`ClipObservationSet`) hedef orandan bağımsız tek kez çıkarılır ve `[9:16, 4:5, 1:1]` ile `[1:1, 4:5, 9:16]` birebir aynı sonucu verir; `KEY_ROTATION` (`90°/270°`) ve piksel en-boy oranı (`SAR`) okunur.
2. **Altyazı Okunabilirliği, Senkron ve Çakışma Koruması (`SubtitleRenderer` + `SubtitleParser`):**
   - Varsayılan **`Sabit Boyut (FIXED)`** ve 26 stil aynen korunurken oran bazlı okunabilirlik çarpanı eklendi (`9:16`: `1.18×`, `3:4 / 4:5`: `1.06×`, `1:1 / yatay`: `1.00×`) — böylece `9:16` çıktıda altyazı `1:1`'e kıyasla küçük görünmez.
   - Klip sınırı bir cümleyi ortadan böldüğünde metin kalan gerçek kelimelerden (`relWords`) yeniden kurulur; cümle içi `<= 240 ms` nefes boşlukları gerçek kelime zaman damgalarını bozmadan pürüzsüzleştirilir ve `KARAOKE_POP` büyümesi komşu kelime boşluğuyla sınırlandırılır.
3. **Kodlayıcı Bitrate ve Kalite Profili Ulaşılabilirliği:**
   - Destekleyen kodlayıcılarda `KEY_BITRATE_MODE = VBR` ve `KEY_PRIORITY = 1` (gerçek-zamanlı olmayan yüksek kalite önceliği) uygulanır; `H.265/HEVC` için `0.74×` hedef bitrate ve çıktı meta verisinde `targetBitrateKbps` kaydı bulunur.

## Korunan V4 Temel Özellikleri

- **8 Zorunlu Oran** (`9:16`, `16:9`, `1:1`, `4:5`, `4:3`, `3:4`, `21:9`, `Orijinal`) + **`Özel`** + **Tek İş Çoklu Format**
- **26 Altyazı Stili** + `FIXED` / `SOFT_DYNAMIC` + **SRT & WebVTT (`.vtt`)** + Gerçek Kare WYSIWYG Önizleme
- **`360p / 480p / 720p / 1080p`** (+ opsiyonel `2K / 4K`), **`24 / 30 / 45 / 60 FPS`** (+ opsiyonel `90 / 120 FPS`), 3 ses modu, çoklu oran kapak, SEO, geçmiş, gizli anahtarsız JSON yedek + isteğe bağlı AES-256-GCM `.ravnexvault` + Türkçe Yardım Merkezi.

## APK İmzalama Gerçeği ve Kalıcı Release Keystore Kurulumu

- **Sıkı İmza Kapısı (`RAVNEX_STRICT_RELEASE_SIGNING`):** `RAVNEX_KEYSTORE_*` sırları tanımlı değilse CI **asla** geçici imzalı APK'yı Final Release olarak yayımlamaz; yalnızca **`RAVNEX-Clip-V4.1-TEST-APK`** üretir.
- **V4 TEST → V4.1 TEST Geçiş Uyarısı:** V4 TEST APK'yı imzalayan geçici CI anahtarı kurtarılamayacağı için V4.1 TEST APK'yı kurmadan önce **Ayarlar → Güvenli Yedekleme (JSON)** (ve isterseniz şifreli `.ravnexvault`) alıp kliplerinizi Galeriye kaydedin, ardından V4'ü kaldırıp V4.1 TEST APK'yı kurun.
- **Kalıcı Release Keystore Kurulumu (4 Adım — Kendi Cihazınızda Çalıştırın):**
  1. `keytool -genkeypair -v -keystore ravnex-release.p12 -storetype PKCS12 -alias ravnex_release -keyalg RSA -keysize 4096 -validity 10000`
  2. `base64 -w 0 ravnex-release.p12 > ravnex-release.b64`
  3. GitHub Deposu → **Settings → Secrets and variables → Actions** altında `RAVNEX_KEYSTORE_BASE64`, `RAVNEX_KEYSTORE_PASSWORD`, `RAVNEX_KEY_ALIAS`, `RAVNEX_KEY_PASSWORD` sırlarını ekleyin.
  4. **Actions → Build RAVNEX Clip APK → Run workflow (`feature/ravnex-clip-v4.1`)** çalıştırın → kalıcı imzalı **`RAVNEX-Clip-V4.1-RELEASE-FINAL-APK`** üretilir ve sonraki tüm V4.x güncellemeleri veri kayıpsız doğrudan üstüne kurulur.

## Doğrulama ve Kanıtlar

V4.1 kök neden analizi, 5 çoklu sahne klibi × 3 oran = 15 gerçek 1080p MP4 `ffprobe` tablosu, V4 vs V4.1 yan yana görsel karşılaştırma sonuçları, bağımsız ground-truth yüz kutusu kontrolü, döndürülmüş `90°` + özel `960×1200` + `BALANCED/HIGH` bitrate kanıtları, SSIM (`0.9537`) / PSNR (`31.07 dB`), gerçek `v41 → v42` emülatör yükseltmesi ve dürüst `PASS / FAIL / BLOCKED` tablosu [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında yer almaktadır.
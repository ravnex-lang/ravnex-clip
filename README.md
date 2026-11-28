# RAVNEX Clip V4.2 — Professional AI Director

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec profesyonel akıllı kadraj ve çoklu format video üretim stüdyosu.

> **Önemli Durum Notu:** V4.2 bir arayüz yenilemesi değil, kadraj, kamera açısı kesimi, kişi/konuşmacı takibi, bölünmüş ekran, klip seçimi ve süre doğrulama sistemlerini profesyonel video editörü davranışına yükselten **AI Yönetmen (Professional AI Director)** sürümüdür (`feature/ravnex-clip-v4.2`, `versionName 4.2.0`, `versionCode 42`). Fiziksel POCO X8 Pro testi tamamlanmadan ve kalıcı `RAVNEX_KEYSTORE_*` sırları tanımlanmadan kararlı (`stable`) veya nihai ticari sürüm ilan edilmez. V5 / hesap / bulut / reklam / ödeme / Admin kapsam dışındadır.

## Sürüm Koruma ve Geri Dönüş (V1, V2, V3, V4 ve V4.1 Dokunulmadan Korundu)

- **V1 Kararlı Başlangıç Sürümü:** Commit `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` → Dal **`stable/v1-2e9e4da`**, etiket **`v1.0.0-baseline-2e9e4da`**, `develop` dalı değiştirilmeden korunmaktadır.
- **V2 Kararlı Yedek Sürümü:** Commit `26628bda5a7cdcd72677de37cc7dbd338f2bb630` → Dal **`stable/v2`**, etiket **`v2.0.0-baseline-26628bd`**, dal `feature/ravnex-clip-v2` korunmaktadır.
- **V3 Kararlı Referans Sürümü:** Commit `66f4924ac0af081c41e0f10b30e37d84a999f6f5` → Dal **`stable/v3`**, etiket **`v3.0.0-baseline-66f4924`**, dal `feature/ravnex-clip-v3` korunmaktadır.
- **V4 Kararlı Referans Sürümü:** Commit `f488ff3cb80857d36e2e26e6918b118dbbfc2348` → Dal **`stable/v4`**, etiket **`v4.0.0-baseline-f488ff3`**, dal `feature/ravnex-clip-v4` korunmaktadır.
- **V4.1 Kararlı Referans Sürümü:** Commit `553845e7b926490b45aeb8f872950a2993b26a00` (doğrulanan kod `5e1d33b7501220e38d790a9c73a472ad08905900`) → Dal **`stable/v4.1`**, etiket **`v4.1.0-baseline-553845e`**, dal `feature/ravnex-clip-v4.1` korunmaktadır.
  - V4.1 Geçici CI TEST APK Artifact (`v41`): `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46116976447/artifacts/15252571509` (süre sonu `2027-02-26T06:31:10Z`).
- **Paket Kimliği & Şema Uyumluluğu:** `applicationId = com.ravnex.clip`, şifreli anahtar deposu `ApiKeyStore.FILE_NAME = "ravnex_clip_keys_v2"`, JSON yedek ve `.ravnexvault` şeması korunmuştur; V3/V4/V4.1 geçmiş ve stil verileri V4.2'ye geriye dönük uyumlu okunur (`v42 → v43` yerinde yükseltme CI'da doğrulandı).

## V4.2 Professional AI Director — Temel Yenilikler (`com.ravnex.clip.director.*`)

**Altın Kural:** *Sahne içinde yumuşak ve stabil takip, sahneler arasında sıfır sürüklenmeli sert kesme (`STEP_HOLD`).*

1. **Ardışık Donanım-Yolu Kare-Hassas Sahne Kesimi (`ShotDetectionEngine`):**
   - `MediaExtractor + MediaCodec → Offscreen EGL Pbuffer (128×72 / 96×54)` ile sabit O(1) bellekte her çözülen karenin gerçek yeniden sıralanmış `ptsUs` değeri okunur (`frameStep = 1` klip içi; adaptif adım tam video taraması — eski 70 küçük resim kısıtı kaldırıldı).
   - Çok sinyalli PySceneDetect esinli karar: HSV renk farkı + 32-kutu histogram + Sobel kenar + `6×4` karo değişimi + küresel hareket telafisi (yumuşak kamera panını reddeder) + kayan adaptif eşik + tek kare flaş/strobe reddi + kademeli `DISSOLVE/FADE` ayrımı + `0.2–0.6 sn` hızlı kesim koruması.
   - `VideoDisplayGeometry` ile `MediaFormat` SAR, Stagefright `display-width/height` (`tkhd`), ISO BMFF `pasp` atomu ve `90°/180°/270°` döndürme eksiksiz çözülür (`960×720 SAR 4:3 → 1280×720`).
2. **Kaynak-PTS Kilitli Kadraj Senkronizasyonu (`CropTimeline` + `ClipRenderEngine`):**
   - Her çıktı karesinin kadrajı artık çıktı CFR zamanına değil, **tam o anda GPU dokusuna bağlı kaynak karenin gerçek `loadedRelPtsUs` zamanına** göre değerlendirilir; kesim sınırına hizalı CFR kare anahtarlaması ile `24/30/45/60 FPS` CFR ve gerçek `15→30 fps` VFR kaynaklarda **`0` cross-shot doku/kadraj uyuşmazlığı** sağlanır.
   - Her sahne kesiminde ve düzen değişiminde `InterpolationMode.STEP_HOLD` + `OneEuroFilter1D.reset()` + `ML Kit FaceDetector` sıfırlaması uygulanır; sahne sınırları arasında sıfır interpolasyon ve sıfır eski-ROI sızıntısı garantilenir.
3. **Sahne-İçi Kişi Takibi & Aktif Konuşmacı Yönetmeni (`SubjectTrackingEngine` + `ActiveSpeakerEstimator`):**
   - Casiez (2012) `OneEuroFilter1D` ile sabit sahnede `%0.26` RMS titreşim (`< %1` hedefi), hızlı harekette gecikmesiz takip; sahne-içi ByteTrack esinli IoU + hız + renk histogramı eşleşmesi (`<= 450 ms` kapanma toleransı), baş+omuz altın-oran kadraj çapası ve yüzsüz sahnede yerel SAD yama takibi.
   - Hece-bandı dudak salınımı + ses VAD birleşimi (sessiz dudak hareketi / esneme reddi, dış ses için `UNCERTAIN_OFFSCREEN`) ve ileriye bakışlı editoryal konuşmacı dönüş planlayıcısı (aynı yürüyen kişide asla sahte kesim üretmez).
4. **Maliyet-Fonksiyonlu Düzen Yönetmeni & Kullanıcı Tercihleri (`LayoutDirector`):**
   - Her sahne alt-aralığında açık maliyet fonksiyonu ile `FACE_TRACK` / `SPLIT_SCREEN` (5 kapılı doğrulama) / `GAMING_FACECAM` / `BLUR_BG` (yalnız geniş 3+ grup tek kareye sığmadığında, büyütülmüş keskin ön plan %67+) / `FIT` / `OBJECT_TRACK` seçimi; `<= 650 ms` aynı-sahne-içi ileri bakışla kesimin ilk karesinde anında doğru odak; `>= 350 ms` histerezis ile tek-kare algılama düşüşlerinde sıfır titreme.
   - Stüdyo Bölüm 5'te kullanıcı kontrolü: **Yönetmen Stili** (`Otomatik Yönetmen / Sabit Kadraj / Dinamik`), **Bölünmüş Ekran Tercihi** (`Otomatik / Üst-Alt / Sağ-Sol / Kapalı`), **Arka Plan Bulanıklığı** (`Otomatik / Yalnız Zorunlu / Kapalı`).
5. **Merkezi Klip Sınır & Süre Doğrulayıcısı (`ClipBoundaryValidator` + `HighlightAnalyzer` + `AIOrchestrator`):**
   - Pass 1, Pass 2 AI doğrulaması, çevrimdışı analiz, özel öneriler ve manuel kırpma dahil tüm yollar tek otoriter doğrulayıcıdan geçer (`NaN/Infinity/negatif/süre-dışı` reddi, doğal `100–300 ms` nefes tamponu, konuşma ortası sahne-kesimi koruması, export sonrası süre doğrulaması).

## Korunan Tüm Temel Özellikler

- **8 Zorunlu Oran** (`9:16`, `16:9`, `1:1`, `4:5`, `4:3`, `3:4`, `21:9`, `Orijinal`) + **`Özel`** + **Tek İş Çoklu Format**
- **26 Altyazı Stili** + `FIXED` / `SOFT_DYNAMIC` + oran bazlı okunabilirlik çarpanı + **SRT & WebVTT (`.vtt`)** + Gerçek Kare WYSIWYG Önizleme
- **`360p / 480p / 720p / 1080p`** (+ yetenek kontrollü `2K / 4K`), **`24 / 30 / 45 / 60 FPS`** (+ yetenek kontrollü `90 / 120 FPS`), 3 ses modu, çoklu oran kapak, SEO, geçmiş, gizli anahtarsız JSON yedek + isteğe bağlı AES-256-GCM `.ravnexvault` + Türkçe Yardım Merkezi.

## APK İmzalama Gerçeği ve Kalıcı Release Keystore Kurulumu

- **Sıkı İmza Kapısı (`RAVNEX_STRICT_RELEASE_SIGNING`):** `RAVNEX_KEYSTORE_*` sırları tanımlı değilse CI **asla** geçici imzalı APK'yı Final Release olarak yayımlamaz; yalnızca **`RAVNEX-Clip-V4.2-TEST-APK`** üretir.
- **V4.1 TEST → V4.2 TEST Geçiş Uyarısı:** V4.1 TEST APK'yı imzalayan geçici CI anahtarı kurtarılamayacağı için V4.2 TEST APK'yı kurmadan önce **Ayarlar → Güvenli Yedekleme (JSON)** (ve isterseniz `.ravnexvault`) alıp kliplerinizi Galeriye kaydedin, ardından V4.1'i kaldırıp V4.2 TEST APK'yı kurun.
- **Kalıcı Release Keystore Kurulumu (4 Adım):**
  1. `keytool -genkeypair -v -keystore ravnex-release.p12 -storetype PKCS12 -alias ravnex_release -keyalg RSA -keysize 4096 -validity 10000`
  2. `base64 -w 0 ravnex-release.p12 > ravnex-release.b64`
  3. GitHub Deposu → **Settings → Secrets and variables → Actions** altında `RAVNEX_KEYSTORE_BASE64`, `RAVNEX_KEYSTORE_PASSWORD`, `RAVNEX_KEY_ALIAS`, `RAVNEX_KEY_PASSWORD` sırlarını ekleyin.
  4. **Actions → Build RAVNEX Clip APK → Run workflow (`feature/ravnex-clip-v4.2`)** çalıştırın → kalıcı imzalı **`RAVNEX-Clip-V4.2-RELEASE-FINAL-APK`** üretilir.

## Doğrulama ve Kanıtlar

V4.2 sahne kesimi doğruluğu (`Precision 1.000 / Recall 1.000 / 0.0 ms sınır hatası`), CFR `24/30/45/60 FPS` & gerçek VFR (`15→30 fps`) & SAR `4:3` (`960×720 → 1280×720`) PTS-senkron kanıtları, `±3` kare kesim şeritleri, V4.1 vs V4.2 A/B MP4'ler, 5×3 = 15 çoklu sahne MP4 tablosu, 8 zorunlu oran + `GAMING_FACECAM` + SSIM (`0.9537`) / PSNR (`31.07 dB`), `v42 → v43` gerçek emülatör yükseltmesi, Bölüm 12 kütüphane karşılaştırması ve dürüst `PASS / FAIL / BLOCKED` tablosu [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında yer almaktadır.
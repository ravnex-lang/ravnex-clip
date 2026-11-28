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
3. **Sahne-İçi Broadcast Tripod Kilidi, Güvenli Ölü Bölge & Aktif Konuşmacı Yönetmeni (`SubjectTrackingEngine` + `ActiveSpeakerEstimator` + `LayoutDirector`):**
   - **Broadcast Tripod Lock:** Konuşmacı güvenli kadraj penceresi içinde kaldığı sürece kamera tam statik kilitlenir (`0.000` titreşim, `0.000` kayma, `0` zoom pompalaması); yalnızca kişi gerçekten yürüyüp ölü bölgeyi (`±3.2–6.5%`) aştığında hız sınırlı yumuşak takip (`OneEuroFilter1D`) devreye girer.
   - `1.1 sn` geçici kapanma toleransı (sıkı konum kilidiyle rastgele kayma yok), dudak-ROI RGB hareketi + dudak açıklığı + ses VAD birleşimi (`minDwell = 1.8 sn`), `UNCERTAIN_OFFSCREEN` anında iki kişi arasındaki boş ortaya atlama hatası kaldırıldı, onaylı aynı-oda açı değişimlerinde anında `STEP_HOLD` kesme.
4. **Maliyet-Fonksiyonlu Düzen Yönetmeni, Anti-Flicker Doğrulayıcı & Kullanıcı Tercihleri (`LayoutDirector`):**
   - Her sahne alt-aralığında açık maliyet fonksiyonu ile `FACE_TRACK` / `SPLIT_SCREEN` (5 kapılı doğrulama + `>= 1.1 sn` + yüz ölçek eşleşmesi) / `GAMING_FACECAM` / `BLUR_BG` (yalnız geniş 3+ grup `>= %46` karede tek kareye sığmadığında, sıkı 5./95. yüzdelik keskin ön plan) / `FIT` / `OBJECT_TRACK` seçimi; `>= 1.05 sn` & `>= 3` kare + geri-dönüş (passerby) reddi + render öncesi `validateAndSanitizePlan` anti-flicker doğrulaması.
   - Stüdyo Bölüm 5'te kullanıcı kontrolü: **Yönetmen Stili** (`Otomatik Yönetmen / Sabit Kadraj / Dinamik`), **Bölünmüş Ekran Tercihi** (`Otomatik / Üst-Alt / Sağ-Sol / Kapalı`), **Arka Plan Bulanıklığı** (`Otomatik / Yalnız Zorunlu / Kapalı`).
5. **Merkezi Klip Sınır & Süre Doğrulayıcısı + Gömülü Yazı Koruması (`ClipBoundaryValidator` + `HighlightAnalyzer` + `MediaInspector` + `SubtitleRenderer`):**
   - Pass 1, Pass 2 AI, çevrimdışı analiz (`±3.6 sn` sessizlik vadisi + konuşma ortası kesim cezası), Türkçe tam cümle sınır kilitleme (`±4.5 sn`, `>= 420 ms` duraklama, `ve/ama/çünkü` başlangıç/bitiş koruması) ve tek otoriter `ClipBoundaryValidator`.
   - `MediaInspector.detectExistingBurnedTextZone` (`BOTTOM`/`TOP`/`NONE`, 480px adım-1 satır-darbe analizi) + `SubtitleLayoutMath.resolveBurnedTextSafeStyle` ile kaynak videoda gömülü alt altyazı algılandığında varsayılan altyazılar otomatik olarak güvenli `Y=%66` bandına taşınarak üst üste binme engellenir; `SubtitleParser.sliceForClip` çakışmasız zaman çizelgesi ve kelime-sınır kelepçesi uygular.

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

V4.2 Kritik Kalite Düzeltmesi kapsamında açık lisanslı **gerçek canlı çekim (live-action CC-BY)** sinema, 2-kişilik diyalog, kürsü+geçen kişi, 6-kişilik panel, yürüyen takip kamerası ve gömülü alt yazılı kaynaklar üzerinde **V4.1 vs V4.2-Fixed yan yana MP4 ve görsel temas levhası** kanıtları, `60/60` JVM birim testi, CFR `24/30/45/60 FPS` & gerçek VFR (`15→30 fps`) & SAR `4:3` (`960×720 → 1280×720`) PTS-senkron kanıtları, 5×3 = 15 çoklu sahne MP4, 8 zorunlu oran + SSIM/PSNR, `v42 → v43` yerinde yükseltme ve dürüst kısıtlamalar [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında yer almaktadır.
# RAVNEX Clip V4.5 — Major Quality, Performance & Infrastructure Update

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec profesyonel akıllı kadraj, çok dilli altyazı ve çoklu format video üretim stüdyosu.

> **Önemli Durum Notu:** V4.5 (`feature/ravnex-clip-v4.5`, `versionName 4.5.0`, `versionCode 45`, `applicationId = com.ravnex.clip`), V4.2 Critical Quality Fix üzerine inşa edilen büyük kalite, kararlılık, performans, çoklu dil, çoklu AI model profili, Android 15/16 FGS dayanıklılığı ve güvenlik güncellemesidir. Fiziksel POCO X8 Pro testi tamamlanmadan ve kalıcı `RAVNEX_KEYSTORE_*` sırları tanımlanmadan nihai ticari dağıtım (`RELEASE-FINAL`) ilan edilmez. V5 / bulut senkronizasyonu / giriş-kayıt ekranı / reklam / ödeme / Admin kapsam dışındadır.

## Sürüm Koruma ve Geri Dönüş (V1–V4.2 Dokunulmadan Korundu)

- **V1 Kararlı Başlangıç:** `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` → `stable/v1-2e9e4da`, `v1.0.0-baseline-2e9e4da`, `develop` korundu.
- **V2 Kararlı Yedek:** `26628bda5a7cdcd72677de37cc7dbd338f2bb630` → `stable/v2`, `v2.0.0-baseline-26628bd`, `feature/ravnex-clip-v2` korundu.
- **V3 Kararlı Referans:** `66f4924ac0af081c41e0f10b30e37d84a999f6f5` → `stable/v3`, `v3.0.0-baseline-66f4924`, `feature/ravnex-clip-v3` korundu.
- **V4 Kararlı Referans:** `f488ff3cb80857d36e2e26e6918b118dbbfc2348` → `stable/v4`, `v4.0.0-baseline-f488ff3`, `feature/ravnex-clip-v4` korundu.
- **V4.1 Kararlı Referans:** `553845e7b926490b45aeb8f872950a2993b26a00` → `stable/v4.1`, `v4.1.0-baseline-553845e`, `feature/ravnex-clip-v4.1` korundu.
- **V4.2 Kararlı Referans:** `cf2083c3787614bcdda8e18107862fb5a817bf3f` → `feature/ravnex-clip-v4.2` (hiçbir önceki dal, etiket veya CI kanıtı silinmedi).
- **Paket Kimliği & Şema Uyumluluğu:** `applicationId = com.ravnex.clip`, şifreli anahtar deposu `ApiKeyStore.FILE_NAME = "ravnex_clip_keys_v2"`, v5 yedek/checkpoint geriye dönük uyumu (v4 yedeklerini sorunsuz okur) ve `v45 → v46` yerinde yükseltme emülatörde doğrulandı.

## V4.5 Temel Geliştirmeler ve Düzeltmeler

1. **P0 Çökme Düzeltmesi (`5_E9944F` — `44600 < 44680`) & Güvenli Aralık Koruyucuları:**
   - `SubtitleParser.sliceForClip`, `HighlightAnalyzer` ve `ClipEditorDialog` genelindeki `coerceIn` sınır ters dönmeleri tamamen giderildi; `DiagnosticLogStore` gizli anahtarları maskeleyerek dışa aktarılabilir tanı kaydı tutar.
2. **Saha AI Yönetmen Düzeltmeleri (`SmartCropEngine`, `SubjectTrackingEngine`, `ActiveSpeakerEstimator`, `LayoutDirector`):**
   - Tüm algılanan yüzler için yüksek çözünürlüklü `12×8` dudak ROI hareket yaması + ses-görüntü (AV) senkron aktif konuşmacı tahmini + Tripod Kilidinin gerçek konuşmacı geçişini engellememesi.
   - Anti-lamba / zemin / kapı sakin geri dönüş (saliency guard), sıkı `BLUR_BG` keskin ön plan alanı (`>= %45`), `detectMeaningfulScreenBox` ekran/slayt önceliği ve konuşmacı+ekran eş-kadrajı.
3. **Çoklu AI Kalite Profilleri & Klip-Odaklı Hızlı İyileştirme/Çeviri (`4_2A0F0A` %19 Takılma Çözümü):**
   - `Hızlı (FAST)` / `Dengeli (BALANCED)` / `Maksimum Kalite (MAX_QUALITY)` profilleri, güncel model kataloğu (`ModelCatalog`) ve otomatik sağlayıcı geçişi (Gemini / Groq / NVIDIA / OpenRouter / OpenAI / Anthropic / DeepSeek / Kimi).
   - Altyazı iyileştirme ve çeviri artık tüm uzun videoyu değil yalnızca seçilen kliplerin pencerelerini işler; canlı ilerleme sayacı, gerçek `cancelActiveCalls()`, `Tekrar Dene` (`retryFailedClip`) ve v5 kontrol noktası (checkpoint) desteği eklendi.
4. **Android 15/16 Ön Plan Hizmeti (FGS) & Atomik MP4 Render:**
   - `ClipProcessingService` için `FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING` + `onTimeout` güvenli duraklatma ve checkpoint kaydetme.
   - `ClipRenderEngine` atomik `.part → doğrulama → .mp4` yazımı ile yarım kalmış bozuk MP4 riskini ortadan kaldırır.
5. **12 Uygulama Dili, 12 Dilde Altyazı & Kontrollü Arayüz İyileştirmesi (`5219.jpg`):**
   - Sistem dili + 12 tam yerelleştirilmiş uygulama dili (`tr`, `en-US`, `en-GB`, `zh-CN`, `ja`, `ko`, `ru`, `es`, `it`, `ar` RTL, `de`, `fr`) — 13 `strings.xml` dosyasında %100 anahtar eşitliği ve aktif işi kesmeden anlık Compose dil/RTL geçişi.
   - `SubtitleRenderer` üzerinde boşluksuz CJK (`zh-CN`, `ja`, `ko`) `kinsoku` korumalı dengeli satır kırma, Arapça RTL bağlı harf şekillendirme ve `en-GB` İngiliz yazım desteği (`OnDeviceTranslator`).
   - `SubtitlePresetStudioSelector` ile `5219.jpg` hiyerarşi karmaşası giderildi: kompakt kategori çipleri ile renk örnekli 26 hazır stil kartı net biçimde ayrıldı.
6. **RAVNEX Yerel Misafir Temeli & Güvenlik Sertleştirmesi:**
   - `LocalAccountStore` yerel `guest_<uuid>` kimliği (`ApiKeyStore`'dan tamamen izole, V5 hazır sözleşme — sahte giriş/kayıt veya bulut senkronizasyonu yok).
   - `network_security_config.xml` (küresel `cleartextTrafficPermitted="false"`, yalnız loopback istisnası), daraltılmış `file_paths.xml` (`FileProvider`), 24 bayt kriptografik CSRF `state` doğrulamalı `OAuthPkceManager`, `containsApiKeys = false` v5 yedek şeması.

## İndirilebilir V4.5 TEST APK & Kalıcı Release Keystore Kurulumu

- **V4.5 TEST APK (Geçici Test İmzası — Final Release Değil):**
  - Doğrudan İndirme (izole orphan dal `artifacts/v4.5.0-test`): `https://github.com/ravnex-lang/ravnex-clip/raw/artifacts/v4.5.0-test/RAVNEX-Clip-V4.5-TEST-ONLY.apk`
  - Dosya Sayfası: `https://github.com/ravnex-lang/ravnex-clip/blob/artifacts/v4.5.0-test/RAVNEX-Clip-V4.5-TEST-ONLY.apk`
  - Boyut: `89,613,574` bayt (`~85.5 MiB`) | APK SHA-256: `66b6f3c800c707d38498926b8a23c3945253153ce2ddbf4a5da24ed71acb25e4`
- **Kalıcı Release Keystore Kurulumu (`RAVNEX-Clip-V4.5-RELEASE-FINAL.apk` için):**
  1. Yerel bilgisayarınızda `bash scripts/setup_permanent_release_keystore.sh` çalıştırın.
  2. GitHub Deposu → **Settings → Secrets and variables → Actions** altında `RAVNEX_KEYSTORE_BASE64`, `RAVNEX_KEYSTORE_PASSWORD`, `RAVNEX_KEY_ALIAS`, `RAVNEX_KEY_PASSWORD` sırlarını ekleyin.
  3. GitHub Actions aylık kotası yenilendiğinde **Actions → Build RAVNEX Clip APK → Run workflow (`feature/ravnex-clip-v4.5`)** çalıştırın → kalıcı imzalı **`RAVNEX-Clip-V4.5-RELEASE-FINAL.apk`** otomatik olarak GitHub Release (`v4.5.0`) altında yayımlanır.

## Doğrulama ve Kanıtlar

72/72 JVM birim testi, sıkı imza kapısı, `v45 → v46` deterministik sertifika ve yerinde yükseltme kanıtı, 8 alfabeli çok dilli Android Canvas altyazı doğrulaması, 5/5 KVM Android emülatör E2E suiti (`SSIM = 0.9537 / PSNR = 31.07 dB`, gerçek CC-BY canlı çekim A/B) ve dürüst kısıtlamalar [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında yer almaktadır.
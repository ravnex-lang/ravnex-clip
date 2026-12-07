# RAVNEX Clip V5.0.0 (versionCode 55) — Connected AI Ecosystem (7 Aralık 2026)

Reklamsız, zorunlu filigransız, bilgisayarsız ve tamamen çevrimdışı/hesapsız çalışmaya devam eden bağımsız native Android (`com.ravnex.clip`, POCO X8 Pro / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) AI içerik stüdyosunun **Connected AI Ecosystem** sürümüdür. V1–V4.9.2'nin tüm çalışan motorları (derli MIT `whisper.cpp v1.9.6` JNI, Silero VAD v5.1.2 ONNX, ML Kit GenAI/Selfie Segmentation, Alt 2 kilidi, bağımsız Filigran, 6 Kapak Şablonu, 5 sekmeli arayüz) korunarak **isteğe bağlı ortak RAVNEX hesabı (`ravnex-account-v1`)**, **çevrimdışı-öncelikli güvenli bulut senkronizasyonu (PostgreSQL + sıkı varsayılan-ret RLS + özel depolama)**, **Tüm Bulut Kapalı (Ana Kilit)**, **Türkçe TDK yazım/noktalama motoru**, **gerçek opsiyonel ASR güven skoru**, **`FramingDecisionTrace`** ve **7 platform × ≥5 özgün SEO başlık açısı** eklenmiştir.

> **Dürüst Durum Notu (`INCOMPLETE` — TEST APK Hazır, Fiziksel POCO X8 Pro & Canlı Supabase Kurulum Kabul Testi Bekleniyor):** V5.0.0 (`feature/ravnex-clip-v5-antigravity`, `versionName = 5.0.0`, `versionCode = 55`, `applicationId = com.ravnex.clip`) **201/201 JVM birim testi** (`186` V1–V4.9.2 regresyon + `15` yeni V5 testi), **canlı PostgreSQL 16.15 RLS & Rollback (`9/9 PASS`)**, host FFmpeg 9:16 1080×1920@60fps doğrulaması, `assembleDebug`, `assembleRelease`, `lintVitalRelease`, 3-ABI `libravnex_whisper.so`, `16/16` DEX sembolü ve GitHub `artifacts/v5-antigravity` (`ae0e6d4`) 6-parça sıfırdan klonlama/birleştirme (`7/7 OK`) doğrulamasından geçti. Canlı bir RAVNEX Supabase projesi henüz tedarik edilmemiştir (`NOT_PROVISIONED`); kullanıcı kendi ücretsiz Supabase projesini [MOBILE_SETUP_GUIDE.md](ecosystem/ravnex-account-v1/MOBILE_SETUP_GUIDE.md) ile telefon tarayıcısından bağlayabilir. Fiziksel POCO X8 Pro testi bu Linux VM'de yapılamadığı için açıkça `NOT_TESTED` olarak işaretlenmiştir.

## İndirilebilir V5.0.0 TEST APK (`artifacts/v5-antigravity`, Commit `ae0e6d4`)

> **Not:** Depo özel (`private`) olduğundan GitHub indirme bağlantıları oturum açılmış GitHub hesabı gerektirir.

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/ae0e6d4356492767145ac8543f28a65f4b7c487c/MANIFEST.md`
- **APK Boyutu:** `215,814,864` bayt (`205.82 MiB`) | **APK SHA-256:** `d65f0e8ed5796d6391447a8a5eef78ac97972d7f689bd2082996735946400a7d`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2–V4.9.2 ile birebir aynı sertifika** — POCO X8 Pro'da mevcut kurulumu kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **6 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`ae0e6d4356492767145ac8543f28a65f4b7c487c`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/RAVNEX-Clip-V5-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/RAVNEX-Clip-V5-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/RAVNEX-Clip-V5-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/RAVNEX-Clip-V5-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/RAVNEX-Clip-V5-TEST.apk.part005`
  - `part006`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/RAVNEX-Clip-V5-TEST.apk.part006`
  - `SHA256SUMS.txt`: `https://github.com/ravnex-lang/ravnex-clip/raw/ae0e6d4356492767145ac8543f28a65f4b7c487c/SHA256SUMS.txt`

---

# RAVNEX Clip V4.9+ Completion (4.9.2 · versionCode 54) — Autonomous AI Production Studio (6 Aralık 2026)

Reklamsız, zorunlu filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec + **derli MIT `whisper.cpp v1.9.6` JNI** yapay zeka içerik üretim stüdyosu. V1–V4.9.1'in tüm çalışan özellikleri korunarak **Alt 2 saha regresyonunun 6 kök nedeni** giderilmiş, **gerçek çevrimdışı `whisper.cpp` JNI + Silero VAD v5.1.2 ONNX + resmi ML Kit GenAI & Selfie Segmentation** derlenip paketlenmiş, **bağımsız Marka ve Filigran Stüdyosu** + **5 sekmeli mobil arayüz** + **YouTube OAuth 2.0 PKCE** + **Performans & Termal Telemetri** tamamlanmıştır.

> **Dürüst Durum Notu (`INCOMPLETE` — TEST APK Hazır, Fiziksel POCO X8 Pro Kabul Testi Bekleniyor):** V4.9+ Completion (`feature/ravnex-clip-v4.9-plus-completion-antigravity`, `versionName = 4.9.2`, `versionCode = 54`, `applicationId = com.ravnex.clip`) **186/186 JVM birim testi** (`169` önceki V1–V4.9.1 testi bozulmadan + `17` yeni V4.9.2 testi; gerçek `OrtSession` Silero VAD v5.1.2 ONNX çıkarımı, 10 senaryolu SEO kalite kıyaslaması, 6 kapak şablonu + WCAG kontrast, 13 dilli `strings_studio.xml` eşitliği, YouTube OAuth 2.0 PKCE + `channels.list?mine=true` + akış ilerlemeli yükleme, L2 manifesto round-trip ve telemetri testleri dahil), gerçek x86_64 host `whisper.cpp v1.9.6` + resmi `ggml-tiny-q5_1.bin` (`samples/jfk.wav`) ses transkripsiyon kanıtı, masaüstü FFmpeg 9:16 1080×1920@60fps Alt vs Alt 2 (`+202.0px`) doğrulaması, `assembleDebug`, `assembleRelease`, `lintVitalRelease`, 3-ABI `libravnex_whisper.so` (`arm64-v8a` `2.79 MB` ELF aarch64), `12/12` DEX sembol kontrolü ve GitHub `artifacts/v4.9-plus-completion-antigravity` 6-parça sıfırdan klonlama/birleştirme (`7/7 OK`) doğrulamasından geçti. Bu VM'de `/dev/kvm`, fiziksel POCO X8 Pro cihazı, canlı API/OAuth hesapları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığı için nihai ticari imza (`RELEASE-FINAL`) değil, açıkça etiketli **`RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk`** olarak sunulmaktadır.

## V4.9+ Completion (`4.9.2`) Temel Yenilikler & Kök Neden Çözümleri

- **Alt 2 (`LOWER_BOTTOM`) 6 Kök Neden Çözümü & Revizyon Takibi (`77a24b1`):** `SubtitleStyle.explicitPositionLock` (kullanıcı Alt 2 seçtiğinde `EditorialQualityGate` ve `resolveBurnedTextSafeStyle` tarafından sessizce yukarı çekilmez), `ProductionPresetStore.applyPresetPreservingUserStyle` (hazır presetler Alt 2, filigran ve manuel ROI'yi silmez), `ClipCandidate.outputRevision` + benzersiz `_r{rev}_` MP4 dosya adları + yeniden dışa aktarımda eski Galeri URI geçersizleştirme, `MultiFormatClipPlayer` `(path, mtime, rev)` anahtarlaması ve `ExportConfig.detectConflictingSettings()` tek dokunuşla çakışma çözücü.
- **Gerçek Yerel Anahtarsız AI (`9cdec66`):** Android NDK `27.2.12479018` + CMake `3.22.1` ile derli MIT **`whisper.cpp v1.9.6` JNI** (`libravnex_whisper.so`, 3 ABI) + SHA-256 doğrulamalı GGML ağırlık indirme (`LocalWhisperEngine` → `AsrPipeline` & tek-klip re-ASR), **gerçek Silero VAD v5.1.2 ONNX Runtime** (`ai.onnxruntime.OrtSession` → `ClipPipelineController` ses başlangıç hizalaması), **resmi Google ML Kit GenAI SDK** (`genai-prompt:1.0.0-beta4`, `genai-summarization`, `genai-rewriting` — sahte çevrimdışı LLM uydurmadan dürüst AICore durum kontrolü), **`Provider.HUGGINGFACE`** (`FREE_TIER`) & **`Provider.QWEN_DASHSCOPE`** (`PAID_API`) ve `AIOrchestrator` içinde canlı `AiHubRouter` + görsel modalite kapısı + gizli anahtar maskeleme.
- **Bağımsız Marka & Filigran Stüdyosu + 6 Şablonlu ML Kit Kapak Tasarımcısı (`ed2de4a`):** Filigran ayarı Altyazı kartının içinden çıkarılıp **bağımsız üst seviye "Marka ve Filigran"** kartına taşındı (altyazı kapalıyken de çalışır); `WatermarkStudioDialog` gerçek video karesi + zaman kaydırıcı + mıknatıslı merkez/güvenli alan kılavuzları + ince X/Y sürgüleri kazandı. `CoverDesignEngine` **6 kategori şablonu** + **resmi ML Kit Selfie Segmentation (`segmentation-selfie:16.0.0-beta6`)** ile yüzü değiştirmeden arka plan yumuşatma/karartma + WCAG 2.1 kontrast hesabı ekledi.
- **5 Sekmeli Mobil Arayüz, `LazyColumn` Klipler, YouTube OAuth 2.0 PKCE, L2 Manifesto & Performans Telemetrisi (`ed2de4a`):** **Stüdyo / Klipler / AI Merkezi / Yayın / Ayarlar** 5 sekmeli mimari, aranabilir açılır Stüdyo akordeonları, sabit alt Üret çubuğu, `LazyColumn` Klipler listesi, 13 dilli `strings_studio.xml` (`strings.xml` 74 anahtar korunarak), `PublishHubScreen` + `SocialOAuthManager` (Google OAuth 2.0 PKCE + `ravnexclip://oauth/youtube` + `channels.list?mine=true` + akış ilerlemeli yükleme), `RavnexProjectManifestExporter.importManifestJson` L2 round-trip doğrulama, `PerformanceBenchmarkStore` (RAM/termal/önbellek JSON dışa aktarım) ve varsayılan KAPALI isteğe bağlı başlangıç animasyonu / sessiz moda uyan tamamlanma sesi.

## İndirilebilir V4.9+ Completion TEST APK (`artifacts/v4.9-plus-completion-antigravity`, Commit `d88afae`)

> **Not:** Depo özel (`private`) olduğundan GitHub indirme bağlantıları oturum açılmış GitHub hesabı gerektirir.

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/d88afaec629edd3d2a567212eac7d5907a28c5e6/MANIFEST.md`
- **APK Boyutu:** `215,673,676` bayt (`205.68 MiB`) | **APK SHA-256:** `f1bb9b9b63e0aa081bb824d23638dc5993ee6a284f69ff7170d25f55007dd908`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2–V4.9.1 ile birebir aynı sertifika** — POCO X8 Pro'da mevcut kurulumu kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **6 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`d88afaec629edd3d2a567212eac7d5907a28c5e6`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part005`
  - `part006`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part006`
  - `SHA256SUMS.txt`: `https://github.com/ravnex-lang/ravnex-clip/raw/d88afaec629edd3d2a567212eac7d5907a28c5e6/SHA256SUMS.txt`

---

# RAVNEX Clip V4.9+ (4.9.1) — Autonomous AI Production Studio (6 Aralık 2026)

Reklamsız, zorunlu filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec yapay zeka içerik üretim stüdyosu. V1–V4.9.0'ın tüm çalışan özellikleri korunarak **6 kritik saha hatası (Bug A–F)** kök nedeninden çözülmüş; **RAVNEX AI Hub**, **Ücretsiz Yerel Model Merkezi**, **Marka Profilleri**, **SEO Stüdyosu + Katmanlı Kapak Tasarımcısı**, **Filigran & PNG Logo Stüdyosu**, **RAVNEX Sosyal Yayın Kuyruğu & Analitik**, **L1/L2/L3 3. Parti Editör Entegrasyonları** ve yeni **Mercan-Mor-Koyu Lacivert Uyarlanabilir Başlatıcı Simgesi** eklenmiştir.

> **Dürüst Durum Notu (`INCOMPLETE` — TEST APK Hazır, Fiziksel POCO X8 Pro Kabul Testi Bekleniyor):** V4.9+ (`feature/ravnex-clip-v4.9-plus-antigravity`, `versionName = 4.9.1`, `versionCode = 53`, `applicationId = com.ravnex.clip`) **169/169 JVM birim testi** (`152` mevcut V1–V4.9 regresyon testi + `17` yeni V4.9+ testi; `MockWebServer` 404/429 devre kesici, `LOCAL_ONLY` sıfır bulut çıkışı, YouTube Data API v3 `publishAt` + `thumbnails.set` + analitik + anahtar kelime, devam ettirilebilir HTTP 206 SHA-256 model indirme ve FFmpeg 9:16 1080×1920 MP4 doğrulaması dahil), `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2` (uyarlanabilir simge + `versionCode=53`), `apksigner verify`, `17/17` DEX sembol + ONNX kontrolü ve GitHub `artifacts/v4.9-plus-antigravity` 5-parça sıfırdan klonlama/birleştirme (`6/6 OK`) doğrulamasından geçti. Bu VM'de `/dev/kvm`, Android NDK (`whisper.cpp` çevrimdışı ASR derlemesi), fiziksel POCO X8 Pro cihazı, kullanıcının özel videoları, canlı API anahtarları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığı için nihai ticari sürüm (`RELEASE-FINAL`) değil, açıkça etiketli **`RAVNEX-Clip-V4.9-PLUS-TEST.apk`** olarak sunulmaktadır.

## V4.9+ Temel Yenilikler & Saha Hata Çözümleri (V1–V4.9 Korunarak)

- **P0 Saha Hataları A–F Kök Neden Çözümü (`71677f0`):**
  - **Bug A (Oyun/Webcam & Etkileşimli Manuel ROI Seçici):** `WebcamOverlayDetector` karanlık oda/çerçevesiz köşe iyileştirmesi; `ClipPipelineController` artık manuel `GAMING` modunda da görsel ön-analizi çalıştırır; gerçek çerçeve üzerinde sürükle/boyutlandır yapılabilen **`ManualRoiPickerDialog`** (`ManualRoiMath`) ve `LayoutDirector` sıkı `sourceFingerprint` izolasyonu (Video A'nın ROI'si Video B'ye asla sızmaz).
  - **Bug B (Aktif + Geçmiş İş Grupları Toplu İşlemler):** `ClipBatchOperations` + `ClipsScreen` arama, filtre (`Tümü/Hazır/Kaydedilmedi/Başarısız`), sıralama (`En Yeni/En Eski/Kaynak/Süre`), açılır iş grupları, çoklu seçim, idempotent Galeriye toplu kayıt (çift kopya atlama + ilerleme/iptal), ZIP paket, Yayın Kuyruğu'na aktarım ve onaylı toplu silme.
  - **Bug C (`"Sadece"` → `"SADECE"` Kök Neden Çözümü):** `TurkishCasing` Türkçe locale normalizasyonu (`İ/i`, `I/ı`, gerçek kısaltmalar `VPN/FPS/AI/4K` korunur), `OnDeviceOcrEngine` ekran afişi ALL-CAPS filtresi, `SubtitleContextDisambiguator` OCR/kullanıcı sözlüğü ayrımı, `SeoGenerator` ve `CoverFrameExtractor` doğal yazım varsayılanı + Instagram/TikTok'ta boş `youtubeTags`.
  - **Bug D (Ardışık İlgili Klip Birleştirme & Ön-Render Manuel Birleştir/Böl):** `HighlightSelectionMath.mergeAdjacentRelatedSegments` (`maxSec` sert sınırı & hariç tutulan aralık korumalı) + `StudioScreen` ön-render aday listesinde Birleştir / Böl eylemleri.
  - **Bug E (Dürüst 0-Yüz Metrikleri & Düzen Histerezisi):** `ShotDetectionEngine` `< 450 ms` mikro-çekim temizliği, `LayoutDirector.suppressRapidInterShotLayoutChurn` (`< 1.35 sn` salınım önleme), `EditorialQualityGate` 0 yüzlü videoda sahte `%100` yüz kapsama engeli (`N/A`) ve düzen geçişi cezası.
  - **Bug F (404/429 Model Sağlık Devre Kesicisi):** `ModelHealthRegistry` (`BLACKLISTED_404`, `QUOTA_EXHAUSTED_429` paylaşımlı kota grubu, `AUTH_INVALID`, `NO_BALANCE`) `AIOrchestrator` içine bağlandı; ikinci çağrıda aynı 404 modeline 0 tekrar istek atılır.
- **RAVNEX AI Hub & Ücretsiz Yerel Model Merkezi (`d344554`):** `AiExecutionPolicy` (`LOCAL_ONLY` / `FREE_CLOUD_ALLOWED` / `HYBRID`), bağımsız `DataUploadConsentMatrix`, `PromptInjectionGuard` + anahtar maskeleme, bilinmeyen fiyat ≠ ücretsiz koruması, `ModelCenterCatalog` (gömülü LR-ASD ONNX + ML Kit + indirilebilir SHA-256 doğrulamalı Silero VAD v5 ONNX + canlı ML Kit çevrimdışı çeviri indir/sil + gerçek Android AICore paket sorgusu + `ModelRamGuard` + çevrimdışı `OnDeviceAudioVad` + NDK eksikliği için dürüst `BLOCKED` çevrimdışı Whisper durumu).
- **Marka Profilleri, SEO Stüdyosu, Katmanlı Kapak, Filigran Stüdyosu & Yeni Mercan-Mor Simge (`3fbfb05`):** `BrandProfileStore` (`RAVNEX`, `Ezgi`, özel profiller), `SeoStudioEngine` QC doğrulaması + videosuz tek-klip SEO yenileme + opsiyonel YouTube Data API v3 anahtar kelime adaptörü, `CoverDesignEngine` (3 şablon, 4 oran, JPG/PNG dışa aktarım, JSON proje), `WatermarkStudioDialog` (sürükle-bırak X/Y, 9 nokta, güvenli PNG logo kopyası, %0–%100 opaklık, döndürme, zaman penceresi/fade, çakışma uyarısı) ve çift halka içermeyen mercan-pembe/mor/koyu-lacivert uyarlanabilir başlatıcı simgesi.
- **RAVNEX Sosyal Yayın Kuyruğu, Analitik & L1/L2/L3 Entegrasyonlar (`1ec47e1`):** `SocialCapabilityMatrix`, `PublicationQueueEngine` (otomatik yayın varsayılan KAPALI, içerik/hesap/zamanlama değişince anında onay düşürme, çift paylaşım/lease/`UNCERTAIN` çökme koruması), `ScheduledPublishJobService`, YouTube Data API v3 `publishAt` + `thumbnails.set` + `YouTubeAnalyticsAdapter` (`N/A` dürüstlüğü), `AnalyticsFeedbackEngine` (`< 5` gönderide `"Öğrenme için veri yetersiz"`) ve `EditorIntegrationRegistry` + `RavnexProjectManifestExporter` (CapCut, Alight Motion, VN, Node Video, Photoshop Express, Canva, Adobe Express).

## İndirilebilir V4.9+ TEST APK (`artifacts/v4.9-plus-antigravity`, Commit `c3b36bd`)

> **Not:** Depo özel (`private`) olduğundan GitHub indirme bağlantıları oturum açılmış GitHub hesabı gerektirir.

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/c3b36bdb386c8445f7148f1ee53e580839e96b36/MANIFEST.md`
- **APK Boyutu:** `178,181,674` bayt (`169.93 MiB`) | **APK SHA-256:** `44d892c6985ee199076b0774c0b6fefcde314369003ace8a6237e7ab36864ad8`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2–V4.9.0 ile birebir aynı sertifika** — POCO X8 Pro'da mevcut kurulumu kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **5 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`c3b36bdb386c8445f7148f1ee53e580839e96b36`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/c3b36bdb386c8445f7148f1ee53e580839e96b36/RAVNEX-Clip-V4.9-PLUS-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/c3b36bdb386c8445f7148f1ee53e580839e96b36/RAVNEX-Clip-V4.9-PLUS-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/c3b36bdb386c8445f7148f1ee53e580839e96b36/RAVNEX-Clip-V4.9-PLUS-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/c3b36bdb386c8445f7148f1ee53e580839e96b36/RAVNEX-Clip-V4.9-PLUS-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/c3b36bdb386c8445f7148f1ee53e580839e96b36/RAVNEX-Clip-V4.9-PLUS-TEST.apk.part005`

---

# RAVNEX Clip V4.9.0 — Final Production & Stability (6 Aralık 2026)

Reklamsız, zorunlu filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec video üretim stüdyosu. V4.8.0'ın tüm çalışan özellikleri korunarak **yanlış klibe yanlış altyazı basılması (~%80 saha sorunu) kök nedenleri**, manuel `±100 ms` altyazı zamanlama ayarı, tek klip altyazı yenileme/re-ASR, yeni **`Alt 2 (Biraz daha aşağı)`** altyazı konumu, profesyonel Android uyarlanabilir uygulama simgesi ve varsayılan KAPALI isteğe bağlı kişisel saydam filigran eklenmiştir.

> **Dürüst Durum Notu (`INCOMPLETE` — TEST APK Hazır, Fiziksel POCO X8 Pro Kabul Testi Bekleniyor):** V4.9.0 (`feature/ravnex-clip-v4.9-antigravity`, `versionName = 4.9.0`, `versionCode = 52`, `applicationId = com.ravnex.clip`) **152/152 JVM birim testi** (140 mevcut V1–V4.8 regresyon testi + 12 yeni V4.9 testi; 10 kliplik sıfır çapraz-sızıntı doğrulaması, V4.8 48-karakter önbellek çarpışma yeniden üretimi ve gerçek masaüstü FFmpeg piksel izolasyon doğrulaması dahil), `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` ve GitHub `artifacts/v4.9-antigravity` 5-parça sıfırdan klonlama/birleştirme (`6/6 OK`) doğrulamasından geçti. Bu VM'de `/dev/kvm`, fiziksel POCO X8 Pro cihazı, kullanıcının özel videoları, canlı API anahtarları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığı için nihai ticari sürüm (`RELEASE-FINAL`) değil, açıkça etiketli **`RAVNEX-Clip-V4.9-TEST.apk`** olarak sunulmaktadır. P2 isteğe bağlı sessizlik kesme ve intro/outro ekleme canlı MediaCodec A/V ekleme doğrulaması yapılamadığından bilinçli olarak ertelenmiştir.

## V4.9.0 Temel İyileştirmeler (V4.8'in Tamamı Korunarak)

- **P0 Yanlış Klibe Yanlış Altyazı Basılması Kök Neden Çözümü (`SubtitleProvenanceEngine` + `AsrPipeline` + `AIOrchestrator` + `ClipPipelineController` + `MediaInspector` + `ClipsScreen`):**
  1. V4.8'deki `polish_v45_${safeKey.take(48)}` kırpma çarpışması ve `AsrPipeline` 56-karakter parmak izi kırpması tam **SHA-256 içerik-özetli `v49` önbellek ad alanlarıyla** (`asr_v49_<sha256>` & `polish_v49_<sha256>`) ortadan kaldırıldı; her parça/paket dosyası `schemaVersion=49`, `sourceFingerprint`, `batchFingerprint` ve `cuesHash` doğrulaması yapar (eski `v45_*` bozuk önbellekler kullanıcı geçmişi veya MP4'lerine dokunmadan güvenle yoksayılır).
  2. `MediaInspector` hızlı 3-pencereli (baş/orta/son 64 KiB) SHA-256 içerik örneği (`contentHash`) ve ilk video/ses PTS başlangıçlarını kaydeder; aynı dosya adı/boyuta sahip farklı videolar artık çarpışamaz.
  3. Ham ASR çıktısı `PipelineState.rawGlobalSubtitles` içinde değişmez (immutable) tutulur; imla ve çeviri `cue.id` anahtarıyla sıkı eşlenir (`mergePolishByCueId` / `mergeTranslationByCueId` / `mergeScopedCuesById` — pozisyonel dizi indeks yazımı tamamen kaldırıldı; bilinmeyen/tekrarlı ID'ler reddedilir, kelime sayısı ayrışırsa eski `words` temizlenir, `verifyTimestampAndIdPreservation` canlı çağrılır).
  4. Her GPU render ve yeniden-dışa-aktarım öncesinde **`validateClipSubtitleProvenance` fail-closed bütünlük kapısı** çalışır; yabancı klip/kaynak sızıntısı veya taşan zaman damgası saptanırsa klip `READY` olmaz ve maskeli tanılama kaydı tutulur. `ClipsScreen` ve `reExportClip` çapraz kaynak klip düzenleme/render sızıntısını engeller.
- **P0 Zamanlama İnce Ayarı & Tek Klip Altyazı Yenileme (`SubtitleTimingEngine` + `AudioExtractor` + `AsrPipeline` + `ClipEditorDialog`):** Klip düzenleyiciye `±100 ms` adımlı / sıfırlanabilir manuel altyazı zamanlama kaydırması (`[-2000..+2000 ms]`), klip seçimi/kadraj analizini tekrarlamadan **"Ham Metinden Yenile"** ve **"Sesi Tekrar Çöz (Tek Klip ASR)"** seçenekleri ile video render zorlamadan **"Yalnız Altyazıyı Kaydet (SRT/VTT)"** eylemi eklendi.
- **P0 Yeni Altyazı Konumu `Alt 2 (Biraz daha aşağı)` (`SubtitlePosition.LOWER_BOTTOM`):** Mevcut varsayılan `Alt` (`BOTTOM`) konumu piksel-birebir korunarak 9:16, 4:5, 1:1, 16:9 ve 4K kanvaslarda `Alt`'ın ~3.5–4.5 yüzde puan altında, güvenli kenarlar içinde kalan `Alt 2` eklendi (26 stil, çift dil, 13 dil XML ve yedek/geri yükleme tam uyumlu).
- **P1 Profesyonel Android Uyarlanabilir Başlatıcı Simgesi (`AndroidManifest.xml` + `mipmap-*` + `drawable/ic_launcher_*`):** Koyu lacivert/siyah stüdyo zemininde elektrik mavi-camgöbeği stilize `R` + oynat/klip simgesi (uyarlanabilir ön/arka plan + Android 13–16 Material You tek-renk + `mdpi`–`xxxhdpi` yedek PNG'ler); videolara asla otomatik filigran olarak basılmaz.
- **P1 İsteğe Bağlı Kişisel Saydam Filigran (`PersonalWatermarkConfig` + `SubtitleRenderer` + `ClipRenderEngine`):** Varsayılan **KAPALI** (`enabled=false`, boş metin = sıfır piksel); açıldığında 4 köşe, %10–%40 saydamlık (varsayılan %22), boyut, renk, Part etiketi çakışma kaçınması, canlı WYSIWYG önizleme ve tek GPU overlay geçişiyle çalışır.

## İndirilebilir V4.9.0 TEST APK (`artifacts/v4.9-antigravity`, Commit `123d55a`)

> **Not:** Depo özel (`private`) olduğundan GitHub indirme bağlantıları oturum açılmış GitHub hesabı gerektirir.

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/123d55ac5f8df3c6bf14c14aed3fd185ae28f187/MANIFEST.md`
- **APK Boyutu:** `177,929,210` bayt (`169.69 MiB`) | **APK SHA-256:** `19680041d10dfd246a55ba77f5271df7bd4707ea0078c537faeec35f2fe18dfa`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2, V4.6.0, V4.7.0 ve V4.8.0 ile birebir aynı sertifika** — POCO X8 Pro'da mevcut kurulumu kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **5 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`123d55ac5f8df3c6bf14c14aed3fd185ae28f187`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/123d55ac5f8df3c6bf14c14aed3fd185ae28f187/RAVNEX-Clip-V4.9-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/123d55ac5f8df3c6bf14c14aed3fd185ae28f187/RAVNEX-Clip-V4.9-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/123d55ac5f8df3c6bf14c14aed3fd185ae28f187/RAVNEX-Clip-V4.9-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/123d55ac5f8df3c6bf14c14aed3fd185ae28f187/RAVNEX-Clip-V4.9-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/123d55ac5f8df3c6bf14c14aed3fd185ae28f187/RAVNEX-Clip-V4.9-TEST.apk.part005`

---

# RAVNEX Clip V4.8.0 — Professional Production & Quality (6 Aralık 2026)

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec video üretim stüdyosu. V4.7.0'ın tüm çalışan özellikleri ve performans kazanımları korunarak **erken çıkan ilk altyazı zamanlama kök nedeni**, yönetmen aktif konuşmacı/OCR-UI kadrajı, anlamlı klip bütünlüğü, isteğe bağlı akıllı vurgu yakınlaştırma, render sonrası kalite denetimi (QC), gürültü-güvenli ses DSP ve çift dilli tekrarsız SEO/kapak kalitesi yükseltilmiştir.

> **Dürüst Durum Notu (`INCOMPLETE` — TEST APK Hazır, Fiziksel POCO X8 Pro Kabul Testi Bekleniyor):** V4.8.0 (`feature/ravnex-clip-v4.8-antigravity`, `versionName = 4.8.0`, `versionCode = 51`, `applicationId = com.ravnex.clip`) **140/140 JVM birim testi** (127 mevcut regresyon + 13 yeni V4.8 testi + gerçek masaüstü FFmpeg/ffprobe 18 sn piksel-başlangıç ve 1080p 24/30/45/60 FPS doğrulaması), `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` ve GitHub `artifacts/v4.8-antigravity` 5-parça yeniden indirme/birleştirme (`6/6 OK`) doğrulamasından geçti. Bu VM'de `/dev/kvm`, fiziksel POCO X8 Pro cihazı, kullanıcının özel videoları, canlı API anahtarları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığı için nihai ticari sürüm (`RELEASE-FINAL`) değil, açıkça etiketli **`RAVNEX-Clip-V4.8-TEST.apk`** olarak sunulmaktadır. P2 isteğe bağlı sessizlik kesme ve intro/outro ekleme özellikleri canlı Android MediaCodec A/V ekleme doğrulaması yapılamadığı için günlük üretim güvenilirliğini riske atmamak adına bilinçli olarak ertelenmiştir.

## V4.8.0 Temel İyileştirmeler (V4.7'nin Tamamı Korunarak)

- **P0 Altyazı Başlangıç Zamanlaması & Ses-Görüntü PTS Eşitliği (`SubtitleTimingEngine` + `TimelineClockMapper` + `AudioExtractor` + `SubtitleParser` + `SubtitleRenderer` + `ClipRenderEngine`):** Konuşma ~5. saniyede başlarken ilk altyazının ~2. saniyede erken görünmesinin 5 kök nedeni giderildi: (1) 50 ms çözünürlüklü gürültü-uyarlamalı akustik VAD zarfıyla Whisper/Groq uzatılmış ilk kelime (`w0: 2.0s→5.35s`) ve erken segment başlangıçları gerçek konuşma başlangıcına çekilirken sonraki kelimelere **0 ms** dokunulmaz (`v47EarlyError=3000ms → v48Error=184ms`); derin sessizlikteki küçük hayalet satırlar temizlenir, kısık sesli uzun konuşmalar asla silinmez; (2) `SubtitleParser.sliceForClip` ve `SubtitleLayoutMath.paginateCuesByPixelWidth` tüm satırlarda `cue.startMs == words.first().startMs` kilidini korur; (3) `AudioExtractor.copyAacSegmentToM4a` ve `ClipRenderEngine.copyAudioIntoMuxer` `SEEK_TO_PREVIOUS_SYNC` + gerçek `actualAudioOriginMs` kullanır; (4) `transcodeSegmentToAacM4a` gecikmeli ilk ses PTS'sinde tam sıfır-PCM ön dolgu ekler; (5) önizleme, burn-in ve SRT/VTT tek doğruluk kaynağı (`TimelineClockMapper` + `findActiveCue` / `resolveActiveWordIndex`) kullanır.
- **P0 Yönetmen, ASD & Anlamlı Klip Bütünlüğü (`ActiveSpeakerEstimator` + `LayoutDirector` + `HighlightAnalyzer` + `EditorialQualityGate`):** Baskın konuşmacı geçiş gecikmesi kısaltılırken kısa gülüş/tepki histerezisi korundu (`latency=0ms`, `laughFalseSwitches=0`); yüzsüz ekran/slayt çekimlerinde `computeMeaningfulOcrClusterCenter` köşe filigranı ve gömülü altyazıyı eleyip gerçek UI/metin kümesine odaklanır; `HighlightSelectionMath.scoreNarrativeCompleteness` giriş kancası, ölü sessizlik ve tamamlanmış kapanışı puanlarken konuşmasız oyun/aksiyon kliplerine sıfır ceza uygular (`non-dialogue fairness`); `EditorialQualityGate` kaynak sınırlamaları ile motor hatalarını ayrı raporlar.
- **P1 Üretim Kalitesi:** Varsayılan **KAPALI** isteğe bağlı **Akıllı Vurgu Yakınlaştırma** (`applySmartEmphasisZoom`, ≥720p tek konuşmacı, ≤1.18x, yüz marjı + 3.5 sn bekleme korumalı); render sonrası PTS monotonluğu + ses-izi + A/V sapma denetimi (`MediaInspector.evaluatePostRenderQc` — bozuk dosya sağlam MP4'ün üzerine yazılmaz, `Kalite Uyarısı ⚠` ile kritik hata ayrılır); sessizlik gürültü tabanı korumalı ses DSP; zaman/ID koruma doğrulayıcısı; seçilebilir **Türkçe / English** tekrarsız toplu SEO (`SeoGenerator.ensureUniqueBatchTitles`); göz-açık yüz/keskinlik/OCR kapak puanlaması (`CoverFrameExtractor.scoreCoverCandidate`); `rotationDegrees` + `enableOcr` içeren `v48` önbellek anahtarı ve kayıpsız ayar/yedek uyumluluğu.

## İndirilebilir V4.8.0 TEST APK (`artifacts/v4.8-antigravity`, Commit `f181bb7`)

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/f181bb7070321377e556bae7df3d73e57f2c12b9/MANIFEST.md`
- **APK Boyutu:** `177,758,254` bayt (`169.52 MiB`) | **APK SHA-256:** `b27dafe5955a9928c8eb2d18297b379baf91bab9d6f9f56649d23267a66b13ab`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2, V4.6.0 ve V4.7.0 ile birebir aynı sertifika** — POCO X8 Pro'da mevcut kurulumu kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **5 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`f181bb7070321377e556bae7df3d73e57f2c12b9`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/f181bb7070321377e556bae7df3d73e57f2c12b9/RAVNEX-Clip-V4.8-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/f181bb7070321377e556bae7df3d73e57f2c12b9/RAVNEX-Clip-V4.8-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/f181bb7070321377e556bae7df3d73e57f2c12b9/RAVNEX-Clip-V4.8-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/f181bb7070321377e556bae7df3d73e57f2c12b9/RAVNEX-Clip-V4.8-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/f181bb7070321377e556bae7df3d73e57f2c12b9/RAVNEX-Clip-V4.8-TEST.apk.part005`

---

# RAVNEX Clip V4.7.0 — Director & Production Reliability (5 Aralık 2026)

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec video üretim stüdyosu. V4.6'nın tüm çalışan özellikleri korunarak saha kadraj/takip sorunları (`6075/6076/6077` sınıfı) ve `%23` / `%79` uzun bekleme kök nedenleri giderilmiştir.

> **Dürüst Durum Notu (`INCOMPLETE` — Fiziksel POCO X8 Pro Kabul Testi Bekleniyor):** V4.7.0 (`feature/ravnex-clip-v4.7-antigravity`, `versionName = 4.7.0`, `versionCode = 50`, `applicationId = com.ravnex.clip`) **127/127 JVM birim testi** (111 mevcut regresyon + 16 yeni V4.7 testi + gerçek fotoğraf `SourceActiveAreaDetector` & 40 sn LR-ASD ONNX benchmark), `ffmpeg`/`ffprobe` 1080p 24/30/45/60 FPS + letterbox doğrulaması, `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` ve GitHub `artifacts/v4.7-antigravity` 5-parça yeniden indirme/birleştirme (`6/6 OK`) doğrulamasından geçti. Bu VM'de `/dev/kvm`, fiziksel POCO X8 Pro cihazı, canlı API anahtarları, kullanıcının özel saha videoları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığı için **nihai ticari sürüm (`RELEASE-FINAL`)** değil, açıkça etiketli **`RAVNEX-Clip-V4.7-TEST.apk`** olarak sunulmaktadır.

## V4.7.0 Temel İyileştirmeler (V4.6'nın Tamamı Korunarak)

- **Kaynak Siyah Bant Ayıklama (`SourceActiveAreaDetector` + `CropTrackMath` + `ClipRenderEngine`):** Kaynak videoda gömülü letterbox / pillarbox siyah şeritleri çoklu kare oylaması (`>= %75` kalıcılık + iç dikiş kontrastı) ile algılar; karanlık gece sahneleri ve siyaha kararma geçişlerinde yanlış pozitif üretmez. `FIT`, `BLUR_BG`, `SPLIT_SCREEN` ve tekli kadrajda siyah bant sızıntısını `%27.9 → %0.0` seviyesine indirir.
- **Yönetmen Takibi & Ön-Render Aktif Onarım (`LayoutDirector` + `EditorialQualityGate`):** Profil-özel (`Sakin` / `Kararlı` / `Gelişmiş Dinamik`) öngörülü takip, ivme sınırlama, sert yüz-kenar güvenliği, tripod kilidi öncesi sıfır yüz kesilmesi kontrolü, `< 900 ms` kısa yüz kaybı sonrası aynı oda yer değişimi yakalama ve GPU render öncesi kırpılan yüzleri aktif olarak geri toplayan `EditorialQualityGate`. `Yüz Kapsama` ve `Kadraj Kalite` metrikleri artık ayrı hesaplanıp ayrı gösterilir.
- **Gerçek 25 Hz / PTS-Senkron ASD (`ShotDetectionEngine` + `AudioExtractor` + `ActiveSpeakerEstimator`):** `TimeBasedFrameGridSelector` ile 30 fps kaynaklarda 15 Hz'e düşme hatası giderildi (`30 fps → 25.25 Hz`, `24/25/60 fps` & VFR uyumlu); `alignPcmSegmentToWindow` ile `±40–80 ms` ses ön-dolgu kayması sıfırlandı; eşzamanlı konuşma (`CROSSTALK_BOTH`) ekran-dışı sesten (`UNCERTAIN_OFFSCREEN`) ayrıldı; sessiz çok-yüzlü çekimlerde gereksiz CPU ONNX çağrısı atlanır.
- **`%23` ve `%79` Takılma / Yavaşlık Kök Neden Çözümleri:** `AudioExtractor.transcodeSegmentToAacM4a` AAC EOS kilitlenmesi giderildi + `20 sn` stall koruyucu; `ShotDetectionEngine.decodeScheduledFramesSequential` + offscreen EGL tek geçişli tarama ile klip başına `~185×` rastgele GOP seek kaldırıldı; `ClipRenderEngine` canlı kare telemetrisi (`Kare X/Y · Z sn`) + `25 sn` watchdog + ön-swap encoder tahliyesi eklendi; `PipelineProgressTracker` + `BoundedClipObservationCache(max=8)` ile `%23` sabitlenmesi kaldırıldı, harici API beklemesi dürüst belirsiz (`indeterminate`) çubukla gösterilir.
- **Gömülü Altyazı Çakışma Koruması, Özelleştirilebilir Part Etiketi & 1:1 Önizleme:** `OnDeviceOcrEngine.detectEmbeddedSubtitleBand` + `SubtitleLayoutMath.resolveBurnedTextSafeStyle` kaynakta yakılı altyazıyı silmeden yeni altyazıyı güvenli boş banda kaydırır (kullanıcı manuel Y seçtiyse kilitli kalır). Opsiyonel Part etiketi için konum (`Sol Üst / Sağ Üst / Sol Alt`), boyut (`0.75x–1.45x`), metin/arka plan rengi ve üst/alt altyazı çakışma koruması eklendi. `ClipEditorDialog` manuel kadrajda 1:1 kırpılmış önizleme gösterir; arayüzdeki eski sürüm etiketleri (`V4.5` / `V4.5.2` / `V4.6`) temizlendi.

## İndirilebilir V4.7.0 TEST APK (`artifacts/v4.7-antigravity`, Commit `c556efc`)

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/c556efc0de4fa090f6c743fb357008d03aea278f/MANIFEST.md`
- **APK Boyutu:** `177,725,486` bayt (`169.49 MiB`) | **APK SHA-256:** `82c440575e597a0e3122bd983bd2b1dc368c40b6d5705d8a23d62cf1af5d0fc7`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2 ve V4.6.0 ile birebir aynı sertifika** — POCO X8 Pro'da mevcut V4.5.2/V4.6.0 kurulumunu kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **5 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`c556efc0de4fa090f6c743fb357008d03aea278f`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/c556efc0de4fa090f6c743fb357008d03aea278f/RAVNEX-Clip-V4.7-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/c556efc0de4fa090f6c743fb357008d03aea278f/RAVNEX-Clip-V4.7-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/c556efc0de4fa090f6c743fb357008d03aea278f/RAVNEX-Clip-V4.7-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/c556efc0de4fa090f6c743fb357008d03aea278f/RAVNEX-Clip-V4.7-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/c556efc0de4fa090f6c743fb357008d03aea278f/RAVNEX-Clip-V4.7-TEST.apk.part005`

---

# RAVNEX Clip V4.6.0 — Advanced Production (4 Aralık 2026)

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec video üretim stüdyosu. V4.5.2 üzerine çalışan tüm özellikleri bozmadan yeni üretim seçenekleri eklenmiştir.

> **Dürüst Durum Notu (`INCOMPLETE` — Fiziksel POCO X8 Pro Kabul Testi Bekleniyor):** V4.6.0 (`feature/ravnex-clip-v4.6-antigravity`, `versionName = 4.6.0`, `versionCode = 49`, `applicationId = com.ravnex.clip`) **111/111 JVM birim testi**, `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` ve GitHub 5-parça yeniden indirme/birleştirme doğrulamasından geçti; ancak bu VM'de `/dev/kvm`, fiziksel POCO X8 Pro cihazı, canlı API anahtarları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığı için **nihai sürüm (FINAL)** değil, açıkça etiketli **`RAVNEX-Clip-V4.6-TEST.apk`** olarak sunulmaktadır.

## V4.6.0 Yeni Özellikler (V4.5.2'nin Tamamı Korunarak)

- **4 Bağımsız Altyazı Çıktı Modu (`SubtitleOutputMode`):** `Kapalı` (sıfır yakım, sıfır otomatik SRT/VTT, ancak anlam analizi için engelleyici olmayan isteğe bağlı ASR), `Orijinal Dil`, `Yalnızca Hedef Dil` (sıfır kaynak dil sızıntısı; çeviri başarısız olursa orijinal dile sessizce dönmeden onay ister) ve `Çift Dil` (aynı dilde çift satır tekrarını önler).
- **Özel İsim Korumalı Çeviri (`SubtitleContextDisambiguator` + `AIOrchestrator` + `OnDeviceTranslator`):** Kişi/karakter adları (`"Ash"` → `"Kül"` olmaz, `"Ash"` korunur) hem bulut AI hem cihaz içi ML Kit çevirisinde yer tutucu ile korunurken gerçek ateş/volkan bağlamında `"volcanic ash"` çevrilebilir kalır; `Tor`/`Thor` ve özel sözlük koruması aynen sürer.
- **Üretim Sırası, Ardışık Kronolojik Seri & Opsiyonel `Part 1, 2, 3` (`ClipOrderingEngine` + `HighlightAnalyzer`):** Seçim stratejisinden bağımsız `Önerilen` / `Kronolojik (Eskiden Yeniye)` / `Karışık` (iş bazlı deterministik seed ile tekrar/devamda aynı sıra); 5 seçim stratejisi (`Klasik Dengeli`, `Bağlamsal Anlatı`, `Aksiyon/Oyun`, `Konuşma/Podcast`, `Ardışık Bölüm Serisi`); kart/dosya adı (`ravnex_part01_9x16`)/SEO tutarlı Part numaralandırma, opsiyonel sol-üst video Part etiketi (varsayılan KAPALI), silinen/başarısız Part boşluğu uyarısı (diğer Part'lar sessizce kaydırılmaz) ve opsiyonel render öncesi aday önizleme.
- **Yönetmen Profilleri, Webcam Ölçeği, GPU Renk Profilleri & Ses DSP:** `TrackingProfile` (`Klasik Güvenli`, `Sinema Sakin`, `Gelişmiş Dinamik`, `Özel`), geçiş yumuşaklığı, maks. pan hızı, ayarlanabilir webcam panel oranı (`%22–42`, Split KAPALI = 0 panel kuralı korundu), 6 GPU renk profili + pozlama/sıcaklık/hafif denoise (`Orijinal` = sıfır piksel değişikliği), `Dengeli Yayın Sesi` + `-6..+6 dB` ses kazancı (`Orijinal` 0 dB = bit-birebir passthrough), güvenli yeniden-render (hata olursa eski çalışan MP4 korunur).
- **Tek Dokunuş Üretim Preset'leri & Sıralı Çoklu Kaynak Kuyruğu:** 5 yerleşik + özel kaydedilebilir üretim preseti (`ProductionPresetStore`, `BackupRestoreManager` yedek/geri yükleme dahil, sıfır API anahtarı), tek tek çalışan hata-izoleli sıralı kaynak kuyruğu (`SourceQueueStateMachine`) ve v5/v6 → v7 kayıpsız ayar/checkpoint migrasyonu.

## İndirilebilir V4.6.0 TEST APK (`artifacts/v4.6-antigravity`, Commit `b8611b1`)

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/b8611b1955619523fda16f5f5d7116bb622c8211/MANIFEST.md`
- **APK Boyutu:** `177,676,766` bayt (`169.45 MiB`) | **APK SHA-256:** `37ebe7080eb79f4de6bd2f43165b718b50eba42cbaf4ab3e16f9afa0b7e8b308`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(**V4.5.2 ile birebir aynı sertifika** — POCO X8 Pro'da yüklü V4.5.2'yi kaldırmadan doğrudan üzerine kurabilirsiniz!)*
- **5 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`b8611b1955619523fda16f5f5d7116bb622c8211`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/b8611b1955619523fda16f5f5d7116bb622c8211/RAVNEX-Clip-V4.6-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/b8611b1955619523fda16f5f5d7116bb622c8211/RAVNEX-Clip-V4.6-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/b8611b1955619523fda16f5f5d7116bb622c8211/RAVNEX-Clip-V4.6-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/b8611b1955619523fda16f5f5d7116bb622c8211/RAVNEX-Clip-V4.6-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/b8611b1955619523fda16f5f5d7116bb622c8211/RAVNEX-Clip-V4.6-TEST.apk.part005`

---

# RAVNEX Clip V4.5.2 — Kişisel Üretim Kalitesi Güncellemesi (4 Aralık 2026)

Reklamsız, filigransız, bilgisayar veya zorunlu ücretli abonelik gerektirmeden Android üzerinde (**POCO X8 Pro** / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec akıllı kadraj, çok dilli altyazı ve çoklu format video üretim stüdyosu.

> **Dürüst Durum Notu (`INCOMPLETE` — Fiziksel Cihaz Onayı Bekleniyor):** V4.5.2 (`feature/ravnex-clip-v4.5.2-antigravity`, `versionName = 4.5.2`, `versionCode = 48`, `applicationId = com.ravnex.clip`) tüm 93/93 JVM birim testlerinden, gerçek 40 sn LR-ASD ONNX çıkarım testinden, `lintVitalRelease` ve `apksigner verify` kontrollerinden geçti; ancak VM ortamında `/dev/kvm`, fiziksel POCO X8 Pro cihazı, kullanıcının özel test videoları ve kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmadığından **nihai sürüm (FINAL)** ilan edilmemiştir; açıkça etiketli **TEST APK** olarak sunulur.

## V4.5.2 Öne Çıkan Düzeltmeler (`feature/ravnex-clip-v4.5.2-antigravity`)

- **P0 Merkezi `LayoutPolicy` (Bölünmüş Ekran KAPALI Garantisi):** `SplitPreference.DISABLED` seçiliyken `LayoutDirector`, `EditorialQualityGate`, `CropTrackMath`, `SmartCropEngine`, `ClipPipelineController` (devam ettirme dahil) ve `ClipRenderEngine` (son güvenlik katmanı) boyunca **sıfır** çoklu panel (`SPLIT_SCREEN` / `GAMING_FACECAM`) garantisi; bağımsız `GamingWebcamPreference` (`AUTO`/`ON`/`OFF`), v6 ayar/checkpoint şeması ve çelişki uyarısı.
- **P0 Gerçek Webcam / Oyun Ayrımı:** `WebcamOverlayDetector` RGB olmayan uydurma ROI'yi reddeder, çok kişili stüdyo ve donuk manken/poster yanlış pozitiflerini engeller; `HARD_CUT` sonrası eski ROI kesin sıfırlanır, yalnız çekim içi histerezis korunur.
- **P0 Gerçek 25 Hz Örtüşmeli LR-ASD ONNX & Manken/Zemin Reddi:** `LrAsdOnnxEngine` artık 750-kare (30 sn) kesmesi olmadan 75 kare / 25 örtüşme pencereleriyle 120 sn'ye kadar çalışır; 3 Hz seyrek tekrarlar asla `LR-ASD-ONNX` olarak raporlanmaz (`ShotDetectionEngine.extract25HzFaceCropsForMultiFaceShots`). `SubjectTrackingEngine` + `ActiveSpeakerEstimator` donuk manken/poster izlerini elerken göz kırpan sessiz canlı dinleyicileri korur; yüzsüz sahnelerde zemin/lamba/kapı/kaotik gürültüye kayma engellenir.
- **Dürüst Metrikler & Klip/Altyazı İyileştirmeleri:** `ClipsScreen` `"Yüz Kapsama: %X (N/M kare)"` ve gerçek LR-ASD pencere sayısını gösterir; `AnalysisInfoPanel` yazım hataları düzeltildi. `HighlightAnalyzer` çevrimdışı OCR/hareket olay puanlaması, cümle sınırı yaslama, 3-kare aday zaman şeritleri ve varsayılan KAPALI opt-in Gemini Video Analizi (`Files API` + `finally` silme) eklendi. `SubtitleContextDisambiguator` (VPN/Tor + çok kelimeli özel sözlük koruması, Marvel/Thor karşı-bağlamlı) artık AI imla kapalıyken bile her zaman çalışır.

## İndirilebilir V4.5.2 TEST APK (`artifacts/v4.5.2-antigravity`, Commit `67663ad`)

- **Manifest & Checksumlar:** `https://github.com/ravnex-lang/ravnex-clip/blob/67663ad3e2eec2454e2309448d2210ddd8b5f102/MANIFEST.md`
- **APK Boyutu:** `177,594,842` bayt (`169.37 MiB`) | **APK SHA-256:** `6b01cd9781c54f6daf99f1d48f389e4a69d15c45aab726d11448d813d0810135`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(TEST anahtarı — Cline V4.5.1 `0358c852...` sertifikasından farklıdır; güncellemeden önce uygulama içinden **Ayarlar → Yedekle / Dışa Aktar** alın)*
- **5 Parçalı (≤40 MiB) Değişmez Commit-Sabitli İndirme Bağlantıları (`67663ad3e2eec2454e2309448d2210ddd8b5f102`):**
  - `part001`: `https://github.com/ravnex-lang/ravnex-clip/raw/67663ad3e2eec2454e2309448d2210ddd8b5f102/RAVNEX-Clip-V4.5.2-TEST.apk.part001`
  - `part002`: `https://github.com/ravnex-lang/ravnex-clip/raw/67663ad3e2eec2454e2309448d2210ddd8b5f102/RAVNEX-Clip-V4.5.2-TEST.apk.part002`
  - `part003`: `https://github.com/ravnex-lang/ravnex-clip/raw/67663ad3e2eec2454e2309448d2210ddd8b5f102/RAVNEX-Clip-V4.5.2-TEST.apk.part003`
  - `part004`: `https://github.com/ravnex-lang/ravnex-clip/raw/67663ad3e2eec2454e2309448d2210ddd8b5f102/RAVNEX-Clip-V4.5.2-TEST.apk.part004`
  - `part005`: `https://github.com/ravnex-lang/ravnex-clip/raw/67663ad3e2eec2454e2309448d2210ddd8b5f102/RAVNEX-Clip-V4.5.2-TEST.apk.part005`

---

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
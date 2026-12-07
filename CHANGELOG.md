# CHANGELOG — RAVNEX Clip

## [5.0.0] (V5 Connected AI Ecosystem · versionCode 55) — 2026-12-07 (`feature/ravnex-clip-v5-antigravity`)
**Connected AI Ecosystem Sürümü (TEST APK — V4.5.2–V4.9.2 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro ve canlı Supabase kurulum onayı bekleniyor)**

### M0–M1: Ortak RAVNEX Ekosistem Temeli, PostgreSQL + Sıkı RLS & Mobil Kurulum (`bbf4aef`)
- **Backend Seçimi (2026 Doğrulanmış $0 Katman):** Kart gerektirmeyen Supabase Free Plan (500 MB PostgreSQL, 1 GB özel depolama, 5 GB egress, 50k MAU; 2 auth e-posta/saat ve 7 gün hareketsizlik duraklama sınırları açıkça belgelenerek) seçildi.
- **Sürümlü UP/DOWN SQL & Canlı PostgreSQL 16.15 RLS Doğrulaması:** `ecosystem/ravnex-account-v1/sql/0001` & `0002` (UP/DOWN) ve `verify_rls_security.sql` canlı PostgreSQL 16.15 üzerinde çalıştırıldı (`ALL_9_POSTGRES_RLS_SECURITY_TESTS_PASSED` + `ROLLBACK_MIGRATIONS_PASSED`: anon sıfır erişim, rol yükseltme engeli, `owner_uid` değiştirme engeli, yol kaçışı engeli, V6 `admin_audit_log` sıfır istemci erişimi, idempotent RPC + `CONFLICT` + `TOMBSTONE_CONFLICT`, `ravnex-clip` ↔ `ravnex-edit` uygulama izolasyonu, çapraz hesap izolasyonu).
- **Ekosistem Sözleşmesi & SDK:** `RAVNEX_ECOSYSTEM_CONTRACT_V1.md`, `MOBILE_SETUP_GUIDE.md` (telefon tarayıcısından kurulum), `config.example.json` ve TypeScript istemci SDK şablonu (`ravnexAccountClient.ts`) eklendi.

### M2: Android RAVNEX Hesabı, Keystore İzolasyonu, Çevrimdışı-Öncelikli Senkronizasyon & Güvenlik (`072b885`)
- **Modüler Hesap & Şifreli Oturum:** `RavnexEcosystemContracts`, `RavnexKeystoreSessionStore` (`ravnex_account_session_v5`, `ApiKeyStore` ve `LocalAccountStore`'dan tamamen izole; `service_role`/JWT/DB DSN engelleyici; hesap geçişinde önbellek temizliği) ve gerçek HTTPS `SupabaseAuthRepository` (e-posta kayıt/giriş/şifre sıfırlama/OTP, Google PKCE, yenileme, cihaz kaydı/iptali, çoklu uygulama uyarılı hesap silme talebi, yapılandırılmamış durumda dürüst `NOT_PROVISIONED`).
- **Çevrimdışı-Öncelikli Senkronizasyon Motoru:** `RavnexSyncEngine` (sahip+uygulama kapsamlı kalıcı outbox, idempotent tekrar, ayrık alanlarda 3-yollu otomatik birleştirme, aynı alan çakışmasında kör LWW olmadan `KEEP_LOCAL`/`KEEP_REMOTE`/`KEEP_BOTH`, tombstone diriltme engeli, kota/540 duraklama koruması, ilk bağlantı misafir veri sayım/seçim önizlemesi, cihazlar arası `sourceFingerprint` yeniden bağlama doğrulayıcısı), `SyncPayloadSecurityGuard` (API anahtarı/JWT/video/onaysız ham transkript engeli), `SupabaseCloudStorageRepository` (≤5 MB, MIME, yol kaçışı, SHA-256, imzalı URL) ve Wi-Fi/pil duyarlı `RavnexSyncJobService`.
- **Ana Bulut Kilidi, ZIP-Bomba Koruması & Manifesto v2:** `allCloudOff` ana kilidi (`ApiKeyStore` + `AiHubRouter` + `RavnexSyncEngine`), `BackupRestoreManager` SHA-256 + ZIP-bomba/zip-slip koruması (`BACKUP_SCHEMA_VERSION = 5` korunarak) ve Clip→Edit Açık Proje Manifestosu v2 (`SCHEMA_VERSION_V2 = 2`).

### M3–M4: Türkçe TDK Altyazı Motoru, Ölçülebilir 10 Koşullu ASR Benchmark, Kadraj İzleme, 5 Açılı SEO & Arayüz (`335b01b`)
- **Türkçe TDK Yazım & Noktalama:** `TurkishOrthographyEngine` (Unicode Türkçe kelime sınırları ile `varmı/denedinmi` ayırma, `cami/komik/üretimi` yanlış bölünme kalkanı, özel isim kesme işareti, birim/yüzde boşlukları, `SADECE` büyük harf düzeltmesi, varsayılan `FAITHFUL_SPOKEN` vs opsiyonel 1-tık geri alınabilir `CLEAN_EDITED`, yetim ek bırakmayan 1/2/3 satır dengeleme).
- **Gerçek Opsiyonel ASR Güven Skoru & 10 Koşullu Benchmark:** `SubtitleWord.confidence: Float?` ve `SubtitleCue.confidence: Float?` (yalnız gerçek motor olasılığı varsa doldurulur, yoksa `null`) + `AsrBenchmarkEvaluator` (10 Türkçe koşulda WER/CER/özel isim/noktalama/2s→5s ses başlangıç doğrulaması).
- **Kadraj & Seçim Sertleştirmesi + SEO:** `FramingDecisionTrace` (`requested → effective → rendered + ROI confidence`), `HighlightSelectionMath` sondan eklemeli Türkçe kök birleştirme iyileştirmesi (`20+25sn` sınırı `max60` vs `max30`), 7 platform × ≥5 özgün doğal SEO başlık açısı (`SeoGenerator`).
- **Ekosistem Arayüzü & 13 Dil:** `RavnexAccountSyncScreen`, `MainActivity` isteğe bağlı/kapatılabilir ilk açılış hesap penceresi (mevcut 4.9.2 kullanıcılarını kilitlemez) + `ravnexclip://oauth/ravnex` PKCE deep link, `SettingsScreen` & `AccountsScreen` giriş kartları ve 13 dilli `strings_studio.xml` (`35` anahtar; `strings.xml` `74` anahtar korundu).

### Test & Derleme (`335b01b` / `ae0e6d4`)
- **201/201 JVM birim testi PASS** (`186` mevcut V1–V4.9.2 regresyon + `15` yeni V5 testi), **canlı PostgreSQL 16.15 RLS & Rollback `9/9` PASS**, host FFmpeg 9:16 1080×1920@60fps PASS.
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2` (`versionCode=55`, `versionName=5.0.0`), `apksigner verify` (V4.5.2–V4.9.2 ile aynı sertifika `d8bb97d3...`), 3-ABI `libravnex_whisper.so`, `16/16` DEX sembolü ve GitHub `artifacts/v5-antigravity` (`ae0e6d4`) `7/7 OK` sıfırdan klonlama/birleştirme doğrulaması PASS.

---

## [4.9.2] (V4.9+ Completion · versionCode 54) — 2026-12-06 (`feature/ravnex-clip-v4.9-plus-completion-antigravity`)
**Autonomous AI Production Studio Tamamlama Sürümü (TEST APK — V4.5.2–V4.9.1 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro onayı bekleniyor)**

### M0–M1: Alt 2 Kök Neden Çözümü, Revizyon Takibi & Çakışma Çözücü (`77a24b1`)
- **Alt 2 (`LOWER_BOTTOM`) 6 Kök Neden Çözümü:** `SubtitleStyle.explicitPositionLock` eklendi; açıkça seçilen `Alt 2` artık `EditorialQualityGate` ve `resolveBurnedTextSafeStyle` tarafından sessizce yukarı (`Y=0.66/0.68`) taşınmıyor (otomatik `avoidEmbeddedSubtitles` test değişmezi korunarak). `ProductionPresetStore.applyPresetPreservingUserStyle` hazır preset seçiminde kullanıcı Alt 2, filigran ve manuel ROI ayarlarını korur.
- **Revizyonlu MP4 Çıktıları & Galeri URI Eşitleme:** `ClipCandidate` üzerine `outputRevision`, `visualConfigFingerprint`, `effectiveSubtitlePositionSummary`, `savedGalleryRevision` ve `framingTelemetrySummary` eklendi (`JobHistoryStore` kalıcı); `reExportClip` benzersiz `_r{rev}_` dosya adı üretir, eski Galeri kopyasını silmeden `savedGalleryUri` alanını günceller; `MultiFormatClipPlayer` `(path, mtime, rev)` anahtarlamasıyla eski önbellek karesini göstermez; `markClipSavedGalleryUri` hem aktif hem geçmiş işleri günceller.
- **Çakışma Algılayıcı & Birleştir/Böl Bütünlüğü:** `ExportConfig.detectConflictingSettings()` tek dokunuşla düzeltme önerileri üretir; `mergePendingCandidateWithNext` / `splitPendingCandidate` provenance/Part alanlarını yeniler.

### M2: Gerçek Yerel Anahtarsız AI — `whisper.cpp` JNI, Silero VAD ONNX, ML Kit GenAI & AI Hub (`9cdec66`)
- **Derli MIT `whisper.cpp v1.9.6` JNI (`libravnex_whisper.so`):** Android NDK `27.2.12479018` + CMake `3.22.1` ile 3 ABI (`arm64-v8a` `2.79 MB`, `armeabi-v7a` `2.03 MB`, `x86_64` `3.09 MB`) derlendi; `LocalWhisperEngine` (30 sn / 2 sn örtüşmeli parçalama, `finally { nativeFreeContext }` RAM tahliyesi, iptal desteği) `AsrPipeline` ve `ClipPipelineController` içine bağlandı; resmi SHA-256 doğrulamalı GGML ağırlıkları (`tiny-q5_1`, `base-q5_1`, `base-f16`) AI Merkezi'nden indirilir.
- **Gerçek Silero VAD v5.1.2 ONNX Runtime:** `OnDeviceAudioVad` artık indirilen `silero_vad_v5.1.2.onnx` modelini gerçek `ai.onnxruntime.OrtSession` (`input`, `state [2,1,128]`, `sr`) ile çalıştırır ve `ClipPipelineController` ses başlangıç hizalamasını (`AudioAnalysisResult.vadBackend`) besler.
- **Resmi Google ML Kit GenAI & AI Hub Canlı Bağlantı:** `MlKitGenAiEngine` (`genai-prompt:1.0.0-beta4`, `genai-summarization:1.0.0-beta1`, `genai-rewriting:1.0.0-beta1`) gerçek `checkStatus()`/`download()`/`generateContent()` uygular (sahte çevrimdışı LLM uydurmaz). `Provider.HUGGINGFACE` (`FREE_TIER`) ve `Provider.QWEN_DASHSCOPE` (`PAID_API`) eklendi; `AIOrchestrator.complete` içinde canlı `AiHubRouter.planRoute`, görsel modalite kapısı ve `PromptInjectionGuard.redactSecrets` zorunlu kılındı.

### M3–M4: Bağımsız Filigran, ML Kit Kapak Tasarımcısı, 5 Sekmeli Mobil Arayüz, YouTube OAuth PKCE & Telemetri (`ed2de4a`)
- **Bağımsız Marka & Filigran + Gerçek Video Kareli Önizleme:** Filigran ayarı Altyazı kartından çıkarılıp üst seviye bağımsız **Marka ve Filigran** kartına alındı (altyazı kapalıyken de çalışır); `WatermarkStudioDialog` gerçek video karesi + zaman kaydırıcı + mıknatıslı kılavuz + ince X/Y sürgüleri kazandı.
- **6 Şablonlu Kapak Tasarımcısı (ML Kit Selfie Segmentation):** `CoverDesignEngine` 6 kategori şablonu (`PODCAST_TALK`, `EDUCATION_TECH`, `SPORTS_DYNAMIC` eklendi), `com.google.mlkit:segmentation-selfie:16.0.0-beta6` ile yüzü değiştirmeden arka plan yumuşatma/karartma ve WCAG 2.1 kontrast hesabı kazandı.
- **5 Sekmeli Mobil Arayüz & 13 Dil:** `Stüdyo / Klipler / AI Merkezi / Yayın / Ayarlar` alt çubuğu, `CollapsibleSectionCard` aranabilir Stüdyo akordeonları, çakışma uyarı bandı, sabit alt Üret çubuğu, `LazyColumn` Klipler ekranı, 13 dilli `strings_studio.xml` (`strings.xml` 74 anahtar korundu), varsayılan KAPALI başlangıç animasyonu ve sessiz moda uyan tamamlanma sesi.
- **Yayın Merkezi, YouTube OAuth 2.0 PKCE, L2 Manifesto & Performans Telemetrisi:** `PublishHubScreen`, `SocialOAuthManager` (`S256` PKCE, yapılandırılabilir Client ID, `ravnexclip://oauth/youtube`, yenileme, iptal, `channels.list?mine=true`), `SocialShareHub` akış ilerlemeli yükleme, `RavnexProjectManifestExporter.importManifestJson` round-trip doğrulama ve `PerformanceBenchmarkStore` (RAM, termal, önbellek isabeti, temiz JSON dışa aktarım).

### Test & Derleme (`ed2de4a` / `d88afae`)
- **186/186 JVM birim testi PASS** (`169` mevcut V1–V4.9.1 testi + `17` yeni V4.9.2 testi), x86_64 host `whisper.cpp v1.9.6` gerçek JFK ses transkripsiyonu, gerçek Silero VAD v5.1.2 ONNX çıkarımı, FFmpeg 9:16 1080×1920@60fps Alt vs Alt 2 (`+202.0px`) doğrulaması.
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2` (`versionCode=54`, `versionName=4.9.2`), `apksigner verify` (V4.5.2–V4.9.1 ile aynı sertifika `d8bb97d3...`), 3-ABI `libravnex_whisper.so`, `12/12` DEX sembol kontrolü ve GitHub `artifacts/v4.9-plus-completion-antigravity` (`d88afae`) `7/7 OK` yeniden indirme/birleştirme doğrulaması PASS.

---

## [4.9.1] (V4.9+ · versionCode 53) — 2026-12-06 (`feature/ravnex-clip-v4.9-plus-antigravity`)
**Autonomous AI Production Studio Güncellemesi (TEST APK — V4.5.2–V4.9.0 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro onayı bekleniyor)**

### P0 Saha Hata Çözümleri (`71677f0`)
- **Bug A (Oyun/Webcam Algılama + Manuel ROI Seçici):** `WebcamOverlayDetector` karanlık oda adaptif kenar eşiği + genişletilmiş köşe taraması; `ClipPipelineController` manuel `GAMING` modunda görsel ön-analizi etkinleştirdi; etkileşimli `ManualRoiPickerDialog` (`ManualRoiMath`) ve `LayoutDirector` sıkı `sourceFingerprint` izolasyonu eklendi.
- **Bug B (Geçmiş İş Grupları Toplu İşlemleri):** `ClipBatchOperations` + `ClipsScreen` arama/filtre/sıralama, açılır aktif+geçmiş iş grupları, çoklu seçim, idempotent Galeriye kayıt (çift kopya atlama + ilerleme/iptal), ZIP paket, Yayın Kuyruğu'na gönderim ve onaylı toplu silme eklendi; alt çubuk toplam benzersiz klip sayacı düzeltildi.
- **Bug C (`"Sadece"` → `"SADECE"` Kök Neden Çözümü):** `TurkishCasing` normalizasyonu, `OnDeviceOcrEngine` ALL-CAPS afiş filtresi, `SubtitleContextDisambiguator` OCR/kullanıcı sözlüğü ayrımı, `SeoGenerator` doğal yazım + 5'e kadar alternatif + yalnız YouTube etiketleri ve `CoverFrameExtractor` doğal yazım varsayılanı uygulandı.
- **Bug D (Ardışık İlgili Klip Birleştirme & Ön-Render Manuel Birleştir/Böl):** `HighlightSelectionMath.mergeAdjacentRelatedSegments` (`maxSec` ve hariç tutulan aralık korumalı) + `StudioScreen` ön-render aday listesinde Birleştir/Böl kontrolleri eklendi.
- **Bug E (Dürüst 0-Yüz Metrikleri & Düzen Histerezisi):** `ShotDetectionEngine` `< 450 ms` mikro-çekim konsolidasyonu, `LayoutDirector.suppressRapidInterShotLayoutChurn` (`< 1.35 sn` salınım önleme), `EditorialQualityGate` 0 yüzlü videoda `faceCoverageAvailable=false` (`N/A`) ve yüksek geçiş cezası eklendi.
- **Bug F (404/429 Model Sağlık Devre Kesicisi):** `ModelHealthRegistry` (`BLACKLISTED_404`, `QUOTA_EXHAUSTED_429` paylaşımlı kota grubu, `AUTH_INVALID`, `NO_BALANCE`) `AIOrchestrator` içine bağlandı; anahtar güncellendiğinde `ApiKeyStore` engeli anında sıfırlar.

### AI Hub, Ücretsiz Model Merkezi, Marka/SEO/Kapak/Filigran Stüdyosu & Sosyal/L1-L3 (`d344554`, `3fbfb05`, `1ec47e1`)
- **RAVNEX AI Hub & Model Merkezi:** `AiExecutionPolicy` (`LOCAL_ONLY`/`FREE_CLOUD_ALLOWED`/`HYBRID`), `DataUploadConsentMatrix`, `PromptInjectionGuard`, `ModelCenterCatalog`, `ModelDownloadManager` (HTTP 206 devam + Wi-Fi + depolama + SHA-256 + bozuk dosya temizliği), `ModelRamGuard`, `OnDeviceAudioVad`, canlı ML Kit çevrimdışı dil indir/sil ve gerçek Android AICore paket sorgusu.
- **Stüdyo & Simge:** `BrandProfileStore` (`RAVNEX`, `Ezgi`, özel), `SeoStudioEngine` (QC + videosuz tek-klip yenileme + opsiyonel YouTube Data API v3 anahtar kelime), `CoverDesignEngine` (3 şablon, 4 oran, JPG/PNG, JSON proje), `WatermarkStudioDialog` (sürükle-bırak X/Y, 9 nokta, güvenli PNG logo, %0–%100 opaklık, döndürme, zaman penceresi/fade, çakışma uyarısı) ve yeni mercan-pembe/mor/koyu-lacivert uyarlanabilir başlatıcı simgesi.
- **RAVNEX Sosyal & L1/L2/L3:** `SocialCapabilityMatrix`, `PublicationQueueEngine` (otomatik yayın KAPALI, değişiklikte anında onay düşürme, çift paylaşım/lease/`UNCERTAIN` koruması), `ScheduledPublishJobService`, YouTube `publishAt` + `thumbnails.set` + `YouTubeAnalyticsAdapter` (`N/A`), `AnalyticsFeedbackEngine` (`< 5` yetersiz veri koruması) ve `EditorIntegrationRegistry` + `RavnexProjectManifestExporter`.

### Test & Derleme (`1ec47e1`)
- `169/169` JVM birim testi PASS (`152` mevcut V1–V4.9 regresyon + `17` yeni V4.9+ testi) + masaüstü FFmpeg 9:16 H.264/AAC doğrulaması.
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2` (`versionCode=53`, `<adaptive-icon>`, `ScheduledPublishJobService`), `apksigner verify` (V4.5.2–V4.9.0 ile birebir aynı sertifika `d8bb97d3...`), `17/17` DEX sembol + ONNX kontrolü ve GitHub `artifacts/v4.9-plus-antigravity` (`c3b36bd`) `6/6 OK` yeniden indirme/birleştirme doğrulaması PASS.

---

## [4.9.0] (versionCode 52) — 2026-12-06 (`feature/ravnex-clip-v4.9-antigravity`)
**Final Production & Stability Güncellemesi (TEST APK — V4.5.2–V4.8.0 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro onayı bekleniyor)**

### P0 Kritik Düzeltmeler
- **Yanlış Klibe Yanlış Altyazı Basılması (~%80 Saha Hatası) Kök Neden Çözümü (`d1733d9`):**
  - Yeni saf Kotlin `SubtitleProvenanceEngine` eklendi: tam SHA-256 içerik-özetli `asr_v49_*` ve `polish_v49_*` önbellek anahtarları (V4.8'deki `.take(48)` / `.take(56)` kırpma ve iç-indeks çarpışmasını tamamen yok eder), hızlı 3-pencereli dosya içerik özeti (`computeFileSampleHash`), deterministik kararlı `cue.id` / `originCueId` ataması ve sıkı `cue.id`-bazlı imla/çeviri birleştirme (`mergePolishByCueId`, `mergeTranslationByCueId`, `mergeScopedCuesById`).
  - `AsrPipeline` ve `AIOrchestrator` disk kontrol noktaları `schemaVersion=49`, `sourceFingerprint`, `batchFingerprint` ve `cuesHash` doğrulamasıyla sıkılaştırıldı; eski bozuk `v45_*` önbellekler kullanıcı verisi silinmeden yoksayılır.
  - `ClipPipelineController` değişmez `rawGlobalSubtitles` katmanına geçti, pozisyonel dizi indeks yazımını kaldırdı, her GPU render & yeniden dışa aktarım öncesi fail-closed `validateClipSubtitleProvenance` bütünlük kapısını ve çapraz kaynak korumasını (`ClipsScreen` + `reExportClip` + sıralı kuyruk önbellek temizliği) etkinleştirdi.
  - `MediaInspector.inspectFile` 3-pencereli SHA-256 `contentHash` ve ilk video/ses PTS başlangıçlarını kaydeder.
- **Manuel Zamanlama İnce Ayarı & Tek Klip Altyazı Yenileme (`d1733d9`, `0af2fd9`):** `SubtitleTimingEngine.applyManualTimingOffset` (`±100 ms` adım, `[-2000..+2000 ms]` sınır, ID/kelime korumalı), `AudioExtractor.extractSingleRangeAudioForAsr`, `AsrPipeline.transcribeSingleClipRange`, `ClipPipelineController.regenerateSubtitlesForClip` (kadraj/klip seçimini tekrarlamadan ham metinden yenileme veya tek klip ses yeniden transkripsiyon) ve `saveClipSubtitlesOnly` (yalnız SRT/VTT güncellemesi, gereksiz MP4 render yok) eklendi.
- **Yeni Altyazı Konumu `Alt 2 (Biraz daha aşağı)` (`0af2fd9`):** `SubtitlePosition.LOWER_BOTTOM` (`FormatSafeArea.lowerBottomAnchorFraction`, 9:16 `0.865f`, 4:5 `0.892f`, 1:1 `0.910f`, 16:9/21:9 `0.935f`) eklendi; mevcut `BOTTOM` (`Alt`) piksel-birebir korundu; 26 stil, gömülü altyazı/HUD kaçınması, 13 dil `strings.xml` ve yedek/geri yükleme uyumu tamamlandı.

### P1 Üretim & Marka Kalitesi
- **Profesyonel Android Uyarlanabilir Başlatıcı Simgesi (`0af2fd9`):** `AndroidManifest.xml` (`android:icon` / `android:roundIcon`), `mipmap-anydpi-v26/ic_launcher*.xml`, `drawable/ic_launcher_{background,foreground,monochrome}.xml` ve `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}` PNG yedekleri eklendi (videolara asla otomatik basılmaz).
- **İsteğe Bağlı Kişisel Saydam Filigran (`0af2fd9`):** `PersonalWatermarkConfig` (varsayılan **KAPALI**, boş metin = 0 piksel), 4 köşe, `%10–%40` saydamlık (varsayılan `%22`), boyut/renk/gölge, Part etiketi çakışma kaçınması, `ClipEditorDialog` canlı WYSIWYG önizleme, `ClipRenderEngine` tek GPU overlay dokusu ve `SubtitleStyleStore`/`StudioPreferencesStore`/`BackupRestoreManager` kalıcılığı eklendi.
- **P2 Bilinçli Erteleme:** Sessizlik kesme ve intro/outro ekleme canlı Android MediaCodec A/V doğrulaması yapılamadığı için kapsam dışında tutuldu.

### Test & Derleme (`021a7b9`)
- `152/152` JVM birim testi PASS (`140` mevcut V1–V4.8 regresyon testi + `12` yeni V4.9 testi: `V49SubtitleMixupAndProvenanceTest` 8, `V49Alt2IconWatermarkAndStabilityTest` 4 — 10 kliplik sıfır çapraz-sızıntı ve gerçek FFmpeg yanık altyazı piksel izolasyonu dahil).
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2` (uyarlanabilir simge + `versionCode=52`), `apksigner verify` (V4.5.2–V4.8.0 ile birebir aynı sertifika `d8bb97d3...`), 10/10 DEX sembol + ONNX kontrolü ve GitHub `artifacts/v4.9-antigravity` (`123d55a`) `6/6 OK` yeniden indirme/birleştirme doğrulaması PASS.

---

## [4.8.0] (versionCode 51) — 2026-12-06 (`feature/ravnex-clip-v4.8-antigravity`)
**Professional Production & Quality Güncellemesi (TEST APK — V4.5.2/V4.6.0/V4.7.0 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro onayı bekleniyor)**

### P0 Zorunlu Düzeltmeler & İyileştirmeler
- **Altyazı Başlangıç Zamanlaması & Ses PTS Eşitliği (`60fee9e`):** Yeni `SubtitleTimingEngine` ve `TimelineClockMapper` eklendi. 50 ms per-sample akustik RMS zarfıyla Whisper/Groq uzatılmış ilk kelime, konuşma öncesi erken kelime ve segment başlangıçları gerçek ses başlangıcına çekilirken sonraki kelimeler 0 ms bozulmadan korunur (`v47EarlyError=3000ms → v48Error=184ms`); derin sessizlik hayaletleri temizlenir, kısık sesli uzun konuşmalar korunur (`uncertainLowVadCuesPreserved`). `SubtitleParser.sliceForClip` ve `SubtitleLayoutMath.paginateCuesByPixelWidth` tüm satırlarda `cue.startMs == words.first().startMs` kilidini uygular; `AudioExtractor` `SEEK_TO_PREVIOUS_SYNC`, `actualAudioOriginMs`, `computeLeadingSilenceFrames` ve gürültü tabanı korumalı (`rms < 0.012`) DSP ile yükseltildi; `ClipRenderEngine` + `SubtitleRenderer` tek `SubtitleLayoutMath` doğruluk kaynağına bağlandı.
- **Yönetmen OCR/UI Odağı, Daha Hızlı ASD Geçişi & Anlamlı Klip Bütünlüğü (`fd6704e`):** `ActiveSpeakerEstimator.planEditorialSpeakerTurns` baskın konuşmacı geçişlerinde tepkiyi hızlandırıp kısa gülüş histerezisini korur; `LayoutDirector.computeMeaningfulOcrClusterCenter` yüzsüz ekran/slayt çekimlerinde köşe filigranı ve gömülü altyazıyı eleyip UI metin kümesine odaklanır; `HighlightSelectionMath.scoreNarrativeCompleteness` giriş kancası, ölü sessizlik ve kapanış bütünlüğünü konuşmasız klipleri cezalandırmadan puanlar; `EditorialQualityGate` kaynak kusurları ile motor kusurlarını ayrı raporlar ve altyazı sınır denetimi yapar.

### P1 Üretim Kalitesi İyileştirmeleri
- **İsteğe Bağlı Akıllı Vurgu Yakınlaştırma & Render Sonrası QC (`fd6704e`, `3ed441f`):** `LayoutDirector.applySmartEmphasisZoom` (varsayılan KAPALI, ≥720p tek konuşmacı, ≤1.18x, yüz marjı + 3.5 sn bekleme); `MediaInspector.evaluatePostRenderQc` PTS monotonluğu, kaynak ses varlığı ve A/V sapmasını denetler (bozuk dosya sağlam MP4'ün üzerine yazılmaz, `ClipsScreen` `Kalite Uyarısı ⚠` rozetini kritik hatadan ayırır).
- **Altyazı Bütünlüğü, Çift Dilli Tekrarsız SEO, Akıllı Kapak, Önbellek v48 & Temiz UI (`3ed441f`):** `SubtitleContextDisambiguator.verifyTimestampAndIdPreservation`; `SeoGenerator` Türkçe/İngilizce seçimi + `ensureUniqueBatchTitles` ile toplu başlık/kapak tekrarsızlığı; `CoverFrameExtractor.scoreCoverCandidate` (keskinlik + pozlama + göz-açık yüz + OCR kaçınma); `BoundedClipObservationCache` v48 (`rotationDegrees` + `enableOcr`); `StudioPreferencesStore` / `JobHistoryStore` kayıpsız ayar/geçmiş uyumu; `StudioScreen` temiz opt-in Akıllı Vurgu Yakınlaştırma + SEO Dili seçicisi.
- **P2 Bilinçli Erteleme:** İsteğe bağlı sessizlik kesme ve intro/outro ekleme canlı Android MediaCodec A/V ekleme doğrulaması yapılamadığı için günlük üretim güvenilirliğini riske atmamak adına V4.8'de kapsam dışı bırakıldı.

### Test & Derleme (`4b59b6f`)
- `140/140` JVM birim testi PASS (`127` mevcut regresyon + `13` yeni V4.8 testi: `V48SubtitleTimingAndSyncTest` 7, `V48DirectorSelectionAndP1QualityTest` 6 — gerçek masaüstü FFmpeg 18 sn piksel-başlangıç ve 1080p 24/30/45/60 FPS `ffprobe` doğrulaması dahil).
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` (V4.5.2/V4.6.0/V4.7.0 ile birebir aynı sertifika `d8bb97d3...`), 8/8 V4.8 DEX sembol/ONNX kontrolü ve GitHub `artifacts/v4.8-antigravity` (`f181bb7`) `6/6 OK` yeniden indirme/birleştirme doğrulaması PASS.

---

## [4.7.0] (versionCode 50) — 2026-12-05 (`feature/ravnex-clip-v4.7-antigravity`)
**Director & Production Reliability Güncellemesi (TEST APK — V4.5.2 ve V4.6.0 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro onayı bekleniyor)**

### Düzeltilen Saha Kök Nedenleri ve Yeni İyileştirmeler (V4.6'nın Tamamı Korundu)
- **Siyah Bant Ayıklama & Aktif Alan Kadrajı (`1e7be79`):** Yeni saf Kotlin `SourceActiveAreaDetector` gömülü letterbox / pillarbox siyah bantlarını `>= %75` kare kalıcılığı + iç dikiş kontrastı ile tespit eder; karanlık gece sahnesi ve siyaha kararma geçişlerinde yanlış pozitif üretmez. `CropTrackMath.toNormalizedCropRect`, `LayoutDirector` ve `ClipRenderEngine` (`FIT` / `BLUR_BG` / `SPLIT_SCREEN` / tekli kadraj) `activeContentRect` sınırlarına kilitlenerek gerçek fotoğraf letterbox testinde siyah bant sızıntısını `%27.9 → %0.0` seviyesine indirdi (`ffmpeg cropdetect`: `1080:1408` → `1080:1920`).
- **Yönetmen Takibi & Aktif Ön-Render Onarımı (`1e7be79`):** `LayoutDirector` profil-özel (`CINEMA_CALM` / `CLASSIC_SAFE` / `DYNAMIC_PRO`) öngörülü takip, ivme sınırlama, sert yüz-kenar güvenliği, tripod kilidi öncesi sıfır yüz kesilmesi doğrulaması ve `< 900 ms` yüz kaybında aynı oda yer değişimi yakalama eklendi (`fast_move` benchmark: `%42.1 → %100.0` yüz kapsama; profil gecikme farkı `0.262` vs `0.045`). `EditorialQualityGate.auditAndRepair` artık kırpılan yüzleri aktif olarak düzeltir, sığmayan geniş çoklu-özne aralıklarını dürüst raporlar ve `faceCoverageRatio` ile `framingQualityScore` metriklerini birbirinden ayırır.
- **Gerçek 25 Hz & PTS-Senkron ASD (`1e7be79`):** `TimeBasedFrameGridSelector` ile 30 fps videolardaki 15 Hz düşüşü düzeltildi (`30 fps → 25.25 Hz`, `24/25/60 fps` & VFR); `interpolateFaceBoxesAtPts` + `trackId` eşlemesi eklendi; `AudioExtractor.alignPcmSegmentToWindow` ses ön-dolgu PTS kaymasını sıfırladı; `ActiveSpeakerEstimator` eşzamanlı konuşmayı (`CROSSTALK_BOTH`) ekran-dışı sesten (`UNCERTAIN_OFFSCREEN`) ayırdı; sessiz çok-yüzlü çekimlerde CPU ONNX atlanır.
- **`%23` ve `%79` Takılma / Performans Düzeltmeleri (`1e7be79`):** `AudioExtractor.transcodeSegmentToAacM4a` AAC EOS kilitlenmesi giderildi (`isCancelled` + `20 sn` stall koruyucu + yarım dosya temizliği). `ShotDetectionEngine.decodeScheduledFramesSequential` + offscreen EGL tek geçişli tarama eklendi (`~185×` rastgele GOP seek yerine tek geçiş). `ClipRenderEngine` ön-swap encoder tahliyesi + `25 sn` stall watchdog + canlı kare telemetrisi (`Kare X/Y · Z sn`) eklendi. `PipelineProgressTracker` + `BoundedClipObservationCache(max=8)` ile `%23` sabitlenmesi kaldırıldı, harici API beklemesi dürüst belirsiz (`indeterminate`) ilerleme çubuğuyla gösterilir.
- **Gömülü Altyazı Koruması, Özelleştirilebilir Part Etiketi, 1:1 Önizleme & Temiz Arayüz (`01b8291`):** `OnDeviceOcrEngine.detectEmbeddedSubtitleBand` + `SubtitleLayoutMath.resolveBurnedTextSafeStyle` gömülü kaynak altyazısını silmeden yeni altyazıyı boş banda taşır (`avoidEmbeddedSubtitles` aç/kapat + manuel Y kilidi korunur). `SubtitleLayoutMath.computePartBadgeRect` + `drawPartBadge` ile Part etiketi konumu (`TOP_LEFT` / `TOP_RIGHT` / `BOTTOM_LEFT`), boyutu (`0.75x–1.45x`), metin/arka plan rengi ve üst/alt altyazı çakışma koruması eklendi. `ClipEditorDialog` manuel kadrajda 1:1 kırpılmış önizleme sunar; `ClipsScreen` `Yüz Kapsama` / `Kadraj Kalite` / `Siyah Bant Ayıklandı` / `Kadraj Onarım` rozetlerini ayrı gösterir; 13 dil dosyası dahil arayüzden eski `V4.5`/`V4.5.2`/`V4.6` etiketleri temizlendi.

### Test & Derleme (`8dfed3b`)
- `127/127` JVM birim testi PASS (`111` mevcut regresyon + `16` yeni V4.7 testi: `V47DirectorFramingAndQualityGateTest` 8, `V47AsdWebcamAndReliabilityTest` 8 — gerçek `test_studio_bg.jpg` letterbox ve gerçek `test_face_man.jpg`/`test_face_woman.jpg` 2×40 sn LR-ASD ONNX benchmark dahil).
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` (V4.5.2 & V4.6.0 ile birebir aynı sertifika `d8bb97d3...`), DEX sembol/ONNX doğrulaması ve GitHub `artifacts/v4.7-antigravity` (`c556efc`) `6/6 OK` yeniden indirme/birleştirme doğrulaması PASS.

---

## [4.6.0] (versionCode 49) — 2026-12-04 (`feature/ravnex-clip-v4.6-antigravity`)
**Advanced Production Güncellemesi (TEST APK — V4.5.2 ile aynı imza sertifikasıyla yerinde yükseltme uyumlu; fiziksel POCO X8 Pro onayı bekleniyor)**

### Yeni Özellikler ve Kalite İyileştirmeleri (V4.5.2'nin Tamamı Korundu)
- **4 Bağımsız Altyazı Çıktı Modu (`b9a05fa`, `90ef561`):** `SubtitleOutputMode` (`OFF` / `ORIGINAL_ONLY` / `TARGET_ONLY` / `DUAL_BILINGUAL`) tek doğruluk kaynağı olarak `SubtitleStyle` üzerine bağlandı. `OFF` modunda yakım ve otomatik SRT/VTT üretilmez, ancak anlam analizi için engelleyici olmayan isteğe bağlı ASR çalışabilir. `TARGET_ONLY` modunda kaynak dil sızıntısı ve çeviri hatasında sessizce orijinal dile dönme tamamen engellendi (`pendingTranslationFailureReason` kullanıcı onay diyaloğu + çevrilmiş metin üzerinden doğal sayfalama). `DUAL_BILINGUAL` aynı dilde çift satır tekrarını eler.
- **Özel İsim Korumalı Çeviri (`b9a05fa`):** `SubtitleContextDisambiguator` kişi/karakter adlarını (`"Ash"` → `"Ash"`, `"Kül"` değil) tespit edip hem bulut LLM hem cihaz içi ML Kit çevirisinde korur; gerçek ateş/volkan bağlamında (`"volcanic ash"`) literal çeviriye izin verir. `Tor`/`Thor` ve özel sözlük koruması korundu.
- **Üretim Sırası, Ardışık Kronolojik Seri & Opsiyonel Part Numaralandırma (`7cad91d`, `90ef561`):** `ClipOrderingEngine` seçim stratejisinden bağımsız `RECOMMENDED`, `CHRONOLOGICAL` (eskiden yeniye) ve deterministik tohumlu `SHUFFLED` sıralaması sunar (retry/resume sırasında sıra bozulmaz). `HighlightSelectionMath.selectContiguousChronologicalSeries` + 5 `ClipSelectionStrategy` eklendi. Opsiyonel `Part 1, 2, 3` numaralandırma kartlar, dosya adları (`ravnex_part01_9x16`) ve SEO başlıklarında tutarlı çalışır; silinen/başarısız Part için diğer Part'lar kaydırılmadan `ClipsScreen`'de eksik bölüm uyarısı gösterilir; sol-üst video Part etiketi opsiyonel ve varsayılan KAPALI'dır.
- **Yönetmen Profilleri, Webcam Ölçeği, GPU Renk & Ses DSP (`b9a05fa`, `7cad91d`, `90ef561`):** `TrackingProfile` (`CLASSIC_SAFE`, `CINEMA_CALM`, `DYNAMIC_PRO`, `CUSTOM`), geçiş yumuşaklığı, maks. pan hızı, ayarlanabilir webcam panel ölçeği (`%22–42`, `SplitPreference.DISABLED` = 0 panel değişmezi korundu), `ClipRenderEngine` `VIDEO_FS` üzerinde `uColorParams` (pozlama, sıcaklık, kenar-koruyucu hafif denoise) + `VideoColorMath`, `AudioExtractor.applyAudioDspInPlace` (`BALANCED_BROADCAST` + `-6..+6 dB` kazanç, `ORIGINAL_PASSTHROUGH` 0 dB bit-birebir) ve hata anında önceki çalışan MP4'ü koruyan güvenli yeniden-render eklendi.
- **Üretim Preset'leri, Aday Önizleme, Sıralı Çoklu Kaynak Kuyruğu & v7 Şema (`b9a05fa`, `7cad91d`, `90ef561`):** `ProductionPresetStore` (5 yerleşik + özel kullanıcı preset'i, `BackupRestoreManager` yedek dahil, sıfır API anahtarı), opsiyonel render öncesi aday inceleme diyaloğu (varsayılan kapalı), tek-tek hata-izoleli `SourceQueueStateMachine` çoklu kaynak kuyruğu ve v5/v6 → v7 kayıpsız `StudioPreferencesStore` & `JobHistoryStore` migrasyonu eklendi.

### Test & Derleme
- `111/111` JVM birim testi PASS (93 mevcut V4.5.2 regresyon testi + 18 yeni V4.6 testi: `SubtitleModesAndProperNounTest` 8, `ProductionOrderAndSeriesTest` 5, `V46QualityDspAndQueueTest` 5).
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` (V4.5.2 ile birebir aynı sertifika `d8bb97d3...`) ve GitHub `artifacts/v4.6-antigravity` (`b8611b1`) 6/6 SHA-256 yeniden indirme/birleştirme doğrulaması PASS.

---

## [4.5.2] (versionCode 48) — 2026-12-04 (`feature/ravnex-clip-v4.5.2-antigravity`)
**Kişisel Üretim Kalitesi Güncellemesi (TEST APK — fiziksel POCO X8 Pro onayı bekleniyor)**

### Düzeltilen P0 Hatalar
- **Bölünmüş Ekran KAPALI Garantisi (`27dd754`):** Merkezi `LayoutPolicy` eklendi ve `LayoutDirector`, `EditorialQualityGate`, `CropTrackMath`, `SmartCropEngine`, `ClipPipelineController` (yeni iş + yarım kalan işi devam ettirme) ve `ClipRenderEngine` (GPU çizimi öncesi son güvenlik katmanı) boyunca uygulandı. `SplitPreference.DISABLED` aktifken `SPLIT_SCREEN` veya `GAMING_FACECAM` çoklu panel üretimi imkânsız hale getirildi.
- **Bağımsız Oyun Yüz Kamerası Tercihi & v6 Şema (`27dd754`):** `GamingWebcamPreference` (`AUTO` / `ON` / `OFF`) eklendi; `StudioPreferencesStore` v6 şemasına (v5 geriye dönük uyumlu) yükseltildi; `AnalysisInfoPanel` durumu her yeni kaynak/işte temizlenir.
- **Gerçek Webcam / Oyun Ayrımı (`2a3265e`):** `WebcamOverlayDetector` RGB kanıtı olmadan ROI üretmeyi bıraktı; çok kişili stüdyo ve donuk manken/poster yanlış pozitifleri engellendi; `HARD_CUT` sınırlarında eski webcam ROI kesin sıfırlanır, yalnız aynı çekim içi kısa kayıplarda border kalıcılığıyla histerezis uygulanır.
- **Gerçek 25 Hz Örtüşmeli LR-ASD ONNX & Dürüstlük Kapısı (`0243f77`):** `LrAsdOnnxEngine` 750-kare (30 sn) kırpma sınırını kaldırdı (`MAX_TRACK_FRAMES = 3000`, 75-kare pencere / 25-kare örtüşme / merkez ağırlıklı birleştirme). `buildUniform25HzTrackCropsWithStats` ile `effectiveInputFps >= 10 Hz` olmayan seyrek 3 Hz karelerde asla sahte `LR-ASD-ONNX` etiketi verilmez (`0L - Long.MIN_VALUE` taşma hatası da yakalanıp giderildi). `ShotDetectionEngine.extract25HzFaceCropsForMultiFaceShots` yalnız çok-yüzlü çekimlerde gerçek 25 Hz kırpma sağlar.
- **Cansız Manken / Poster Reddi & Anti-Kayma (`0243f77`):** `SubjectTrackingEngine.evaluateTrackLiveness` göz kırpan sessiz canlı dinleyicileri korurken donuk manken/poster izlerini eler; `ActiveSpeakerEstimator` ve `LayoutDirector` bu izleri konuşmacı/split havuzundan çıkarır. `OBJECT_TRACK` kaotik lamba/zemin/kapı gürültüsünde sakin merkeze (`0.50, 0.44`) kilitlenir.
- **Dürüst Metrik Etiketleri (`0243f77`):** `ClipsScreen` `"Yüz Kapsama: %X (N/M kare)"` ve gerçek çalışan LR-ASD pencere sayısını gösterir; `AnalysisInfoPanel` yazım hataları (`Konuşmacı Sayısı`, `Kanıt / Ölçüm Özeti`) düzeltildi.

### Klip Seçimi & Altyazı İyileştirmeleri (`9823b4c`)
- **OCR/Hareket Puanlı Klip Seçimi & Cümle Sınırı Yaslama:** `HighlightSelectionMath.selectOfflineHighlights` konuşmasız oyun aksiyonu (OCR zafer/eleme olayları + hareket zirvesi) puanlar ve çevrimdışı klipleri de Türkçe cümle sınırlarına yaslar.
- **Multimodal Aday Doğrulama:** `HighlightEvidenceBuilder` 3-kare zaman şeritleri (`GİRİŞ · ORTA · FİNAL`), `ModelCatalogParser.inferCapabilities` (yalnız Gemini 2.0+ Flash/Pro için video yeteneği), `VideoSegmentRemuxer` ve varsayılan KAPALI opt-in `AIOrchestrator.completeWithVideo` (`Files API` + `finally` otomatik silme) entegre edildi.
- **Her Zaman Aktif Bağlam & Sözlük Koruması:** `SubtitleContextDisambiguator` artık AI imla kapalıyken bile seçilen klip altyazılarında çevrimdışı çalışır; büyük/küçük harf duyarsız VPN/Tor (`Thor → Tor`, Marvel/Odin karşı-bağlam korumalı) ve çok kelimeli özel sözlük (`Tor Browser`, `POCO X8 Pro`, vb.) zaman damgası kaymadan uygulanır. Studio arayüzüne Özel Terimler / Sözlük alanı ve opt-in Gemini Video Analizi anahtarı eklendi.

### Test & Derleme
- `93/93` JVM birim testi PASS (`RavnexCoreUnitTest` 72, `LayoutPolicyRegressionTest` 8, `WebcamAndContentRegressionTest` 4, `AsdAndMannequinRegressionTest` 4 — gerçek 40 sn LR-ASD ONNX dahil, `ClipSelectionAndSubtitleRegressionTest` 5).
- `assembleDebug`, `assembleRelease`, `lintVitalRelease`, `aapt2`, `apksigner verify` ve GitHub `artifacts/v4.5.2-antigravity` (`67663ad`) üzerinden yeniden indirme + 6/6 SHA-256 birleştirme doğrulaması PASS.

---

## [4.5.1] (versionCode 47) — 2026-12-03 (`feature/ravnex-clip-v4.5-plus` / Cline)
- Gerçek Analiz Bilgileri paneli (`AnalysisInfoPanel`), `LrAsdOnnxEngine`, `OnDeviceOcrEngine`, `WebcamOverlayDetector`, `ContentClassifier`, `EditorialQualityGate`, `SubtitleContextDisambiguator` ilk entegrasyonu.

## [4.5.0] (versionCode 45) — 2026-11-29 (`feature/ravnex-clip-v4.5`)
- P0 `5_E9944F` (`44600/44680`) çökme çözümü, 12 uygulama dili / 13 `strings.xml`, 26 altyazı stili, Android 15/16 FGS `mediaProcessing`, atomik `.part → .mp4`, v5 checkpoint/yedek, 5/5 emülatör E2E doğrulaması.

## [4.2.0] — [1.0.0]
- Önceki tüm kararlı dallar ve etiketler (`feature/ravnex-clip-v4.2`, `stable/v4.1`, `stable/v4`, `stable/v3`, `stable/v2`, `stable/v1-2e9e4da`) dokunulmadan korunmaktadır.

# RAVNEX Clip V3 — Profesyonel Kalite, Karşılaştırma ve Uçtan Uca Doğrulama Raporu (27 Kasım 2026)

## 1. Sürüm, Dal, Koruma ve CI Özeti

- **V3 Geliştirme Dalı:** `feature/ravnex-clip-v3` (`versionName 3.0.0`, `versionCode 30`, `applicationId = com.ravnex.clip`)
- **Doğrulanan V3 Kod Commit'i:** `957048504793130c15d5da40ddeb5e47f4ec7ddb` (ana özellik commit'i: `20352a36cbd184cac4dab1753ec923605fb1f9bb`)
- **Korunan Kararlı Referanslar (Dokunulmadı):**
  - **V1 Kararlı Başlangıç:** `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` (`stable/v1-2e9e4da`, `v1.0.0-baseline-2e9e4da`, `develop`)
  - **V2 Kararlı Yedek:** `26628bda5a7cdcd72677de37cc7dbd338f2bb630` (`stable/v2`, `v2.0.0-baseline-26628bd`, `feature/ravnex-clip-v2`; geçici V2 APK artifact: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025615422/artifacts/15212333728`, süre sonu `2027-02-25T15:31:08Z`, sertifika SHA-256: `18f6407e...7372f5b`)
- **V3 CI İş Akışı Koşuları (Tümü YEŞİL — Commit `9570485`):**
  - **APK Derleme, 23 JVM Test, İmza Kapısı & 2-Sürüm Sertifika Eşleşmesi:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46049416386`
    - **TEST APK (Geçici Test İmzası — Final Release Değil):** `RAVNEX-Clip-V3-TEST-APK` (Artifact ID `15224212940`, 48.1 MB, süre sonu `2027-02-25T18:25:55Z`, test sertifikası SHA-256: `3d516174...9ce439fd`)
    - **Debug APK:** `RAVNEX-Clip-V3-debug-APK` (Artifact ID `15224048092`, 52.2 MB, süre sonu `2027-02-25T18:25:55Z`)
    - **Sıkı İmza Kapısı Kanıtı:** `RAVNEX_KEYSTORE_*` sırları eksik olduğunda `-PravnexStrictReleaseSigning=true` beklenen hatayla geçici final dağıtımını engelledi (`Strict release signing gate verified OK`).
    - **Deterministik 2-Sürüm İmza Eşleşmesi (`v30 → v31`):** Aynı test anahtarıyla derlenen `v30` ve `v31` APK'ları `apksigner verify --print-certs` üzerinde birebir aynı SHA-256 (`f6523b25...ddeb87f4`) verdi (`DETERMINISTIC_2_VERSION_SIGNING_MATCH_VERIFIED_OK`).
  - **KVM Android Emülatör MP4, SSIM/PSNR, 2-Konuşmacı Podcast, Oyun HUD & Gerçek `v30 → v31` Yerinde Yükseltme:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46049416558` (`RAVNEX-CLIP-V3-Android-E2E-Evidence`, Artifact ID `15224308175`, 128.9 MB, süre sonu `2026-12-27T18:42:01Z`)
  - **Android Emülatör Açılış & 360dp Arayüz Ekran Görüntüsü:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46049416515` (`RAVNEX-CLIP-V3-Emulator-Screenshot`)

---

## 2. V2 vs V3 Başa Baş Kalite ve Güvenilirlik Karşılaştırması

| Kriter / Ölçüm | V2 (`stable/v2` · `b5fda95`) | V3 (`feature/ravnex-clip-v3` · `9570485`) | Doğrulama Yöntemi |
|---|---|---|---|
| **Aktif Konuşmacı Seçimi (Sessiz Esneme / Bakış)** | Yalnızca tek kare dudak aralığına bakıp sessiz esneyen kişiye yanlış atlıyor | ML Kit `.enableTracking()` + PCM ses enerjisi eşleşmeli çok kareli dudak varyansı + 2-kare histerezis (**0 yanlış atlama**) | `RavnexCoreUnitTest` #13 başa baş karşılaştırma |
| **3+ Kişili Grup Güvenliği** | İki yüze odaklanıp diğer yüzleri kesme riski | 3+ kişi algılandığında otomatik yüz-güvenli **`BLUR_BG`** geniş kadraj | `RavnexCoreUnitTest` #14 |
| **2-Konuşmacılı Gerçek Stüdyo Podcast (`SMART_AUTO`)** | Sentetik tek yüz + renk paneli üzerinde test edildi | Gerçek 2 insan yüzlü stüdyo videosunda otomatik **`SPLIT_SCREEN`**, **`faceInFrameRatio = %100`**, **`excessiveJumpCount = 0`** | Emülatör E2E `#46049416558` + görsel kare denetimi |
| **Oyun + Köşe Yüz Kamerası HUD (`SMART_AUTO`)** | Yalnızca JVM birim testinde doğrulandı | Gerçek emülatör MP4 üzerinde otomatik **`GAMING_FACECAM`** (üstte yüz kamerası, altta HUD kesilmeden) | Emülatör E2E `#46049416558` + `frame_gaming_facecam.png` |
| **Nesnel Görüntü Sadakati (SSIM / PSNR)** | Ölçülmedi | **`SSIM = 0.9537`**, **`PSNR = 31.07 dB`** (eşdeğer FFmpeg CRF-12 Lanczos kırpmasına karşı, 1080×1920 30 FPS) | Emülatör E2E `#46049416558` FFmpeg `ssim` + `psnr` |
| **A/V Senkron Sapması (`avSyncDriftMs`)** | Ölçülmedi | Tüm çıktılarda **`0–15 ms`** (hedef `<= 350 ms`) | `MediaInspector.inspectExportedMp4` + E2E JSON |
| **Klip Seçimi: Çakışma, Tekrar & Ölü Sessizlik** | Pencere arası metin tekilleştirme yok; 17 sn / 30 sn min durumda sessiz tam klip; klip çakışma eşiği 250–1500 ms | Zaman + Türkçe kelime Jaccard tekilleştirme, `>0.6s / >0.8s` ölü sessizlik kırpma, `<=100ms` sıfır çakışma, `<=15%` hariç tutma, kesin kısa kaynak koruması (onaysız `0` aralık dışı klip) | `RavnexCoreUnitTest` #17 + Emülatör E2E `#46049416558` |
| **Altyazı & ASR Güvenilirliği** | Örtüşmesiz 6 dk parça; ASR hatasında sessizce altyazısız devam; kelime zamanı kaynağını ayırt etmiyor | **4 sn örtüşmeli** 6 dk parça + sınır tekilleştirme + başarısız parça zaman aralığı + yetim kelime önlemeli 2 satır + dürüst `hasRealWordTimestamps` + **ASR hatasında açık kullanıcı seçim penceresi** + gömülü altyazı risk uyarısı | `RavnexCoreUnitTest` #15–16, #20 + `ClipEngineInstrumentedTest` |
| **Kapak Görseli Yerleşimi** | Sabit üst başlık (üstte yüz varsa kapatabilir) | ML Kit yüz kutusu tespiti ile yüzü kapatmayan dinamik **`chooseFaceSafeHeadlineY`** | `RavnexCoreUnitTest` #21 + `e2e_podcast_cover.jpg` görsel denetim |
| **API 400/402/429 Tanılama & Sır Gizleme** | Temel HTTP mesajı; 429 anında model/sağlayıcı atlıyordu | Sağlayıcı bazlı 400 (Claude kredi) / 402 (bakiye) / 429 (yoğunluk vs günlük kota + `Retry-After`) tanılaması, geçici 429/5xx tekrar deneme, `redactSecrets` | `RavnexCoreUnitTest` #18–19 |
| **APK İmzalama & Yerinde Yükseltme Kanıtı** | Geçici sertifika release olarak yüklendi; yükseltme testi yok | Sıkı imza kapısı (`TEST` vs `FINAL RELEASE` ayrımı), 2-sürüm `apksigner` sertifika eşleşmesi, **canlı emülatörde `adb install -r v31` yerinde yükseltme veri koruma kanıtı** + API anahtarsız güvenli JSON Yedekle/Geri Yükle | CI `#46049416386` & `#46049416558` + `RavnexCoreUnitTest` #22 |

---

## 3. Gerçek Android Emülatör MP4, `ffprobe`, SSIM/PSNR ve Yükseltme Kanıtları (`#46049416558`)

### A. Sabit Kare Hızı (CFR), 1080×1920 MP4, SSIM/PSNR ve Çoklu Kadraj Doğrulaması

| Çıktı Dosyası | Çözünürlük | Video / Ses | `avg_frame_rate` / `r_frame_rate` | Boyut / Bitrate | Nesnel / Görsel Doğrulama | Durum |
|---|---|---|---|---|---|---|
| `verify_24fps.mp4` | `1080×1920` | `h264` / `aac` | `24/1` / `24/1` | `4.4 MB` / `9.02 Mbps` | Kare sağlık PASS, Türkçe altyazı ortalı | **PASS** |
| `verify_30fps.mp4` | `1080×1920` | `h264` / `aac` | `30/1` / `30/1` | `5.2 MB` / `10.77 Mbps` | Kare sağlık PASS, Türkçe altyazı ortalı | **PASS** |
| `verify_45fps.mp4` | `1080×1920` | `h264` / `aac` | `45/1` / `45/1` | `7.7 MB` / `15.90 Mbps` | Kare sağlık PASS, Türkçe altyazı ortalı | **PASS** |
| `verify_60fps.mp4` | `1080×1920` | `h264` / `aac` | `60/1` / `60/1` | `8.2 MB` / `16.97 Mbps` | Kare sağlık PASS, Türkçe altyazı ortalı | **PASS** |
| `verify_clean_30fps.mp4` | `1080×1920` | `h264` / `aac` | `30/1` | `4.7 MB` | **`SSIM = 0.9537`**, **`PSNR = 31.07 dB`** (vs CRF-12 Lanczos referans) | **PASS** |
| `e2e_podcast_split.mp4` | `1080×1920` | `h264` / `aac` | `30/1` | `12 MB` | Otomatik `SPLIT_SCREEN`, `faceInFrameRatio = 1.00`, `A/V = 3 ms`, 2 gerçek yüz görsel doğrulandı | **PASS** |
| `verify_gaming_facecam.mp4` | `1080×1920` | `h264` / `aac` | `30/1` | `5.6 MB` | Otomatik `GAMING_FACECAM`, köşe kamera + alt HUD kesilmedi | **PASS** |
| `e2e_p1_cover_1..3.jpg` & `e2e_podcast_cover.jpg` | `1080×1920` | `JPEG` | — | `257–374 KB` | Yüz-güvenli üst başlık yerleşimi görsel doğrulandı | **PASS** |

### B. Çoklu Klip (Pass 1 + Pass 2), Kısa Kaynak Koruması ve Gerçek `v30 → v31` Yerinde Yükseltme

- **Pass 1 (55 sn `espeak-ng -v tr` Türkçe konuşmalı stüdyo videosu, 3 klip):** 3/3 `READY`, `faceInFrameRatio = 1.00`, `excessiveJumpCount = 0`, `avSyncDriftMs = 13–15 ms`, sol soğuk / sağ sıcak dinamik takip ve alt 2 satır Türkçe altyazı görsel + piksel doğrulandı.
- **Pass 2 (`excludePrevious = true`):** Farklı `jobId`, yeni zaman aralığı (`36.9–47.1 sn`), `historyJobsCount = 2`, Pass 1 klipleri silinmedi, `avSyncDriftMs = 0 ms`.
- **17 sn Kısa Kaynak (`10–60 sn`):** `shortSourceWarning` tetiklendi, 1 dürüst klip (`11.0 sn`, `avSyncDriftMs = 4 ms`) üretildi.
- **17 sn Kısa Kaynak Kesin Aralık Koruması (`30–60 sn`, `allow_short = false`):** `pass1 = []` — onaysız aralık dışı klip üretilmedi (`SHORT_17S_STRICT_30S_REJECTION_VERIFIED_OK`).
- **Gerçek Emülatör Yerinde Yükseltme (`v30 → v31`):** `v30` üzerinde işaretli iş geçmişi (`upgrade_sentinel_job_v30`) ve özel altyazı stili (`UpgradeSentinelStyle`) yazıldı → `adb install -r app-debug-v31.apk` ile kaldırmadan yükseltildi → `v31` doğrulamasında `versionCode = 31`, `foundSentinelJob = true`, `foundSentinelStyle = true`, `historyCount = 5`, `customStyleCount = 1` (`EMULATOR_IN_PLACE_UPGRADE_V30_TO_V31_DATA_PRESERVED_OK`).

---

## 4. JVM Birim & Karşılaştırma Testleri (`RavnexCoreUnitTest`, 23/23 PASS)

1–12. V2 çekirdek testleri (Gemini/Groq/OpenRouter `$0` katalog filtreleri, Ücretsiz Mod kilidi, HTTP 404 kendi kendine onarım, 402/429/400 yeşil göstermeme, WAV ASR probu, 60 dk / >55k karakter tam video pencereleme, değişken süre & hariç tutma, piksel genişliği ortalama, çakışma/halüsinasyon temizleme, SEO + `JobHistoryStore`).
13. `v3AudioVisualActiveSpeakerBeatsV2OnSilentYawnAndSwitchesOnSustainedSpeech` — **PASS**
14. `v3SmartCropSelectsBlurBgFor3PlusGroupAndProtectsFaceMarginsFromZoomSlicing` — **PASS**
15. `v3OverlappedChunkDeduplicationAndHonestWordTimestampFlags` — **PASS**
16. `v3AntiOrphanPixelWrappingBalancesTwoLinesCleanly` — **PASS**
17. `v3HighlightDeduplicationDeadAirTrimAndStrictShortSourceGuard` — **PASS**
18. `v3DiagnosticsClassify400_402_429AccuratelyAndRedactAllSecrets` — **PASS**
19. `v3OrchestratorRetriesTransient429AndSucceedsWithoutDroppingProvider` — **PASS**
20. `v3PolishTurkishSubtitlesFixesDiacriticsPreservesTimingsAndBlocksHallucinations` — **PASS**
21. `v3CoverHeadlinePlacementAvoidsDetectedFaceVerticalIntervals` — **PASS**
22. `v3BackupRestoreRoundtripPreservesHistoryMetricsAndStylesWithoutApiKeys` — **PASS**
23. `seoGeneratorAndJobHistoryStoreAndCompatibilityInvariantsHold` (`ravnex_clip_keys_v2`, 14 stil, 8 kadraj modu) — **PASS**

---

## 5. Dürüst PASS / FAIL / BLOCKED Durum Matrisi

| Özellik / Gereksinim | Durum | Kanıt / Açıklama |
|---|---|---|
| V1 (`stable/v1-2e9e4da`) ve V2 (`stable/v2`, `v2.0.0-baseline-26628bd`) dokunulmadan korunması | **PASS** | Git dalları, etiketler ve V2 CI APK artifact (`15212333728`) doğrulandı |
| Sıkı imza kapısı (`TEST` vs `FINAL RELEASE` ayrımı) + 2-sürüm `apksigner` SHA-256 eşleşmesi | **PASS** | CI `#46049416386` (strict gate + `v30/v31` eşleşen sertifika) |
| Emülatörde gerçek 2-sürüm yerinde yükseltme (`v30 → v31`) veri koruma + JSON Yedekle/Geri Yükle | **PASS** | CI `#46049416558` (`upgrade_probe_v31_verify.json`) + `RavnexCoreUnitTest` #22 |
| Gerçek AI Klip Seçimi V3 (örtüşen 60 dk pencere, tekrar eleme, ölü sessizlik kırpma, kesin kısa kaynak koruması) | **PASS** | `RavnexCoreUnitTest` #7, #8, #17 + Emülatör E2E `#46049416558` |
| Akıllı Kadraj V3 (ses-görsel aktif konuşmacı, 2-kişilik stüdyo `SPLIT_SCREEN`, 3+ grup `BLUR_BG`, oyun `GAMING_FACECAM`, yüz-kesilmez zoom) | **PASS** | Emülatör E2E `#46049416558` (`faceInFrameRatio = %96–100`, `jumps = 0`) + görsel kareler + `RavnexCoreUnitTest` #13–14 |
| Profesyonel Türkçe Altyazı & ASR V3 (4 sn örtüşmeli parça, yetim önlemeli 2 satır, dürüst kelime zamanı, ASR hata seçim penceresi, opsiyonel imla) | **PASS** | `ClipEngineInstrumentedTest` (`<=14px`, %84 güvenli bölge) + görsel kareler + `RavnexCoreUnitTest` #15–16, #20 |
| 1080×1920 9:16 CFR (24/30/45/60 FPS), BT.709, A/V senkron (`0–15 ms`), SSIM `0.9537` / PSNR `31.07 dB` | **PASS** | Emülatör E2E `#46049416558` `ffprobe` + FFmpeg `ssim`/`psnr` |
| Yüz-güvenli Kapak JPG + Grounded SEO Paketi + 14 stil / 8 kadraj / Pro Mod / Arayüz kararlılığı | **PASS** | Emülatör E2E `#46049416558` & `#46049416515` + görsel kapak/ekran görüntüleri |
| AI Maliyet Koruması (Ücretsiz Mod, OpenRouter `$0`, HTTP 400/402/429 tanılama, tekrar deneme, sır gizleme) | **PASS** | `RavnexCoreUnitTest` #2–6, #18–19 (MockWebServer) |
| **Kalıcı Release İmzalı Final APK Üretimi (`RAVNEX-Clip-V3-RELEASE-FINAL-APK`)** | **BLOCKED (Secret Eksik)** | Depoda `RAVNEX_KEYSTORE_*` sırları henüz tanımlı değil; geçici sertifikayla yanıltıcı final release üretilmedi (yalnızca `RAVNEX-Clip-V3-TEST-APK` üretildi). |
| **V2 Geçici APK → V3 Veri Kayıpsız Yerinde Güncelleme** | **BLOCKED (Kriptografik)** | V2 geçici CI debug keystore özel anahtarı kalıcı değildir ve APK'dan geri getirilemez; ilk geçişte tek seferlik temiz kurulum + güvenli JSON Yedekle/Geri Yükle gerekir. |
| **Fiziksel POCO X8 Pro Kurulum, 2K/4K/90/120 FPS Donanım Kodlayıcı, Pil/Termal & Gerçek 30–60 dk Video Testi** | **BLOCKED (Cihaz Yok)** | Bu ortamda fiziksel POCO X8 Pro bağlı değil; V3 kullanıcı telefon testi tamamlanmadan kararlı ilan edilmez. |
| **Canlı Kullanıcı API Anahtarları (Gemini/Groq/NVIDIA/OpenRouter) + Gerçek Türkçe İnsan Konuşması Bulut ASR/LLM** | **BLOCKED (Anahtar Yok)** | Ortamda canlı kullanıcı API anahtarı bulunmuyor; tüm uç noktalar ve 400/402/429/retry akışları MockWebServer ile, Türkçe konuşma ses kadansı ise `espeak-ng -v tr` ile doğrulandı. |
| **Fiziksel Cihazda Yüklü CapCut / Alight Motion Uygulama İçi Aktarım & Canlı Sosyal Medya OAuth Yayını** | **BLOCKED (Uygulama/OAuth Yok)** | MediaStore + Intent sorgulama + dürüst yönlendirme ve paylaşım akışları hazır; canlı doğrulama kurulu uygulamalar ve kullanıcı OAuth belirteci gerektirir. |
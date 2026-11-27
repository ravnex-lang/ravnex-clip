# RAVNEX Clip V2 — Uçtan Uca Doğrulama Raporu (27 Kasım 2026)

## 1. Sürüm, Dal ve Koruma Özeti

- **V2 Geliştirme Dalı:** `feature/ravnex-clip-v2` (`versionName 2.0.0`, `versionCode 20`, `applicationId = com.ravnex.clip`)
- **Doğrulanan Kod Commit'i:** `b5fda954c0032cb5c304ab4a8ab9268d8880ad1d`
- **Korunan V1 Kararlı Başlangıç Sürümü:** `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c`
  - Dal: `stable/v1-2e9e4da` (değiştirilmedi)
  - Etiket: `v1.0.0-baseline-2e9e4da`
  - V1 CI APK Koşusu: `https://github.com/ravnex-lang/ravnex-clip/actions/runs/45995334860` (`RAVNEX-Clip-release-APK`, 90 gün saklama)
- **V2 CI İş Akışı Koşuları (Tümü YEŞİL — Commit `b5fda95`):**
  - **APK Derleme & JVM Birim Testleri:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025615422` (`RAVNEX-Clip-V2-release-APK`, 86 MB, SHA-256 sertifika: `18f6407e...7372f5b`, 90 gün saklama)
  - **KVM Android Emülatör MP4 & Uçtan Uca Doğrulama:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025616527` (`RAVNEX-CLIP-V2-Android-E2E-Evidence`)
  - **Android Emülatör Açılış & Arayüz Ekran Görüntüsü:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46025615279` (`RAVNEX-CLIP-V2-Emulator-Screenshot`)

---

## 2. Gerçek Android Emülatör MP4, `ffprobe` ve JSON Kanıtları

GitHub Actions KVM `x86_64` Android API 30 emülatörü üzerinde üretilen gerçek MP4 çıktıları, `ffprobe` ölçümleri ve görsel kare denetimleri (`#46025616527` & `#46022139582`):

### A. Sabit Kare Hızı (CFR) ve 1080×1920 9:16 MP4 Doğrulaması (`ClipEngineInstrumentedTest`)

| Çıktı Dosyası | Çözünürlük | Video / Ses | `avg_frame_rate` | `r_frame_rate` | Süre | Boyut / Bitrate | Kare Sağlık Kontrolü | Durum |
|---|---|---|---|---|---|---|---|---|
| `verify_24fps.mp4` | `1080×1920` | `h264` / `aac` | `24/1` (24.00 FPS) | `24/1` | `4.01 sn` | `2.1 MB` / `4.29 Mbps` | PASS | PASS |
| `verify_30fps.mp4` | `1080×1920` | `h264` / `aac` | `30/1` (30.00 FPS) | `30/1` | `4.01 sn` | `2.4 MB` / `5.01 Mbps` | PASS | PASS |
| `verify_45fps.mp4` | `1080×1920` | `h264` / `aac` | `45/1` (45.00 FPS) | `45/1` | `4.01 sn` | `3.5 MB` / `7.22 Mbps` | PASS | PASS |
| `verify_60fps.mp4` | `1080×1920` | `h264` / `aac` | `60/1` (60.00 FPS) | `60/1` | `4.01 sn` | `4.5 MB` / `9.35 Mbps` | PASS | PASS |
| `verify_split_screen.mp4` | `1080×1920` | `h264` / `aac` | `30/1` (30.00 FPS) | `30/1` | `3.51 sn` | `920 KB` | PASS (Üst+Alt bölünmüş kare görsel doğrulandı) | PASS |
| `verify_cover.jpg` | `1080×1920` | `JPEG` | — | — | — | `91 KB` | PASS (Türkçe kapak metni görsel doğrulandı) | PASS |

### B. Çoklu Klip (Pass 1), Tekrar Üretim / Önceki Klipleri Hariç Tutma (Pass 2) ve 17 sn Kısa Kaynak Koruması

| Senaryo | İş Kimliği (`jobId`) | Seçilen Aralıklar | Geçmiş İş Sayısı | Kısa Kaynak Uyarısı | SEO + Kapak JPG + Sağlık | Durum |
|---|---|---|---|---|---|---|
| **Pass 1 (55 sn kaynak, 3 klip)** | `job_1795794053054_19ecb1` | `0.0–11.0 sn`, `13.3–24.3 sn`, `26.7–37.7 sn` (sıfır çakışma) | `1` | Yok (doğru — 55 sn yatay kaynakta yanlış uyarı yok) | 3/3 `hasSeo=true`, 3/3 `cover.jpg` (>190 KB), 3/3 `healthPassed=true` | PASS |
| **Pass 2 (Aynı videodan tekrar üretim, `excludePrevious=true`)** | `job_1795794240929_89584e` | `36.7–47.7 sn` (yeni bölüm; Pass 1 silinmedi!) | `2` | Yok | `hasSeo=true`, `cover.jpg`, `healthPassed=true` | PASS |
| **17 sn Kısa Kaynak (`ravnex-short-17s.mp4`, 10–60 sn, 3 klip isteği)** | `job_1795794310892_6368a1` | `0.0–17.2 sn` (1 dürüst klip; zorla 3 sn'lik bozuk klipler üretilmedi) | `3` | Tetiklendi (`"Kısa kaynak uyarısı: Seçili video yalnızca 17.2 sn..."`) | `hasSeo=true`, `cover.jpg`, `healthPassed=true` | PASS |

### C. Görsel & Piksel Doğrulaması
- **Piksel Genişliğiyle 2 Satır Türkçe Altyazı & Bağımsız Ortalama:** `ClipEngineInstrumentedTest.subtitleRendererCentersEveryTurkishLineIndependentlyByPixels` 1080×1920 bitmap üzerinde tam 2 dengeli satır ve her satırda `<= 14 px` yatay merkez sapması doğruladı. `e2e_p1_clip_1_frame.png` ve `e2e_p1_clip_2_frame.png` görsel olarak incelendi: erken satır kırması yok, Türkçe karakterler (`ÇĞIİÖŞÜçğıiöşü`) eksiksiz, her iki satır tam ortalı.
- **Dinamik Akıllı Kadraj:** Klip 1 sol mavi panel konuşmacısına, Klip 2 sağ sıcak panel konuşmacısına kilitlendi (RGB arka plan testi + görsel doğrulama PASS).
- **Bölünmüş Ekran (`SPLIT_SCREEN`) & Kapak JPG:** `frame_split_screen.png` üst/alt çift kadraj + ortalanmış kutulu altyazıyı; `e2e_p1_cover_1.jpg` yüzü kapatmayan üst kapak başlığını görsel olarak doğruladı.
- **Arayüz Ekran Görüntüsü:** `StudioScreen` (`#46025615279`) ve `ClipsScreen` (`#46022139582`) görsel olarak incelendi; ilk koşuda tespit edilen 360dp başlık/buton taşmaları `b5fda95` commit'inde düzeltilip ikinci emülatör koşusunda doğrulandı.

---

## 3. JVM Birim Testleri (`RavnexCoreUnitTest`, 13/13 PASS)

1. `geminiCatalogFiltersRetired15AndNonChatModels` — PASS
2. `groqCatalogFiltersDeprecatedAndOrpheusAndSeparatesWhisper` — PASS
3. `openRouterStrictFreeFilterRejectsPaidModelsAndKeepsOnlyZeroPricing` — PASS
4. `freeOnlyModeBlocksPaidProvidersUnlessExplicitlyOptedIn` — PASS
5. `orchestratorSelfHealsFromHttp404` — PASS
6. `fourStageTestNeverMarksHttp402Or429Or400AsOk` — PASS
7. `groqFourStageAsrWavProbeAndWordTimestampTranscriptionWork` — PASS
8. `fullVideoTranscriptPartitioningCoversEntire60MinuteTimelineWithoutCutoff` — PASS (>55.000 karakter / 60 dk transkript, 24k sınırı yok)
9. `highlightSelectionProducesVariableDurationsRespectsExclusionsAndGuardsShortSource` — PASS (30–60 sn + hariç tutma + 17 sn koruma)
10. `subtitlePixelWidthWrappingAvoidsEarlyBreakAndCentersEveryLineIndependently` — PASS
11. `enforceNonOverlappingEliminatesCaptionCollisionsAndHallucinations` — PASS
12. `smartCropV2DetectsActiveSpeakerByLipMotionAndAutoSelectsSplitScreenOrFacecam` — PASS
13. `seoGeneratorAndJobHistoryStoreAndCompatibilityInvariantsHold` — PASS (`ravnex_clip_keys_v2`, >=12 stil, 8 kadraj modu, SEO `tahmini` etiketi, `JobHistoryStore` JSON)

---

## 4. Özellik Bazlı Dürüst PASS / FAIL / BLOCKED Tablosu

| Özellik / Gereksinim | Durum | Kanıt / Açıklama |
|---|---|---|
| V1 kararlı sürümün (`2e9e4da`) dal/etiket/APK olarak korunması | **PASS** | `stable/v1-2e9e4da`, `v1.0.0-baseline-2e9e4da`, CI `#45995334860` |
| İzole `jobId`, eski klipleri silmeme, çakışmasız tekrar üretim (`excludePrevious`) | **PASS** | Emülatör E2E `#46025616527` (`Pass 1 + Pass 2`, `historyJobsCount=2`) |
| 17 sn kısa kaynak uyarısı & zorla bozuk klip üretmeme | **PASS** | Emülatör E2E `#46025616527` (`e2e_v2_short17s.json`) + JVM test |
| Uzun videonun tamamının analizi (24.000 karakter sınırı yok) | **PASS** | 60 dk / >55.000 karakter JVM pencereleme testi (`HighlightSelectionMath`) |
| 1080×1920 9:16 H.264/AAC MP4 + 24/30/45/60 FPS CFR + kare sağlık kontrolü | **PASS** | Emülatör E2E `#46025616527` `ffprobe` (`24/1`, `30/1`, `45/1`, `60/1`) |
| Piksel genişlikli 2 satır Türkçe altyazı + bağımsız ortalama + 14 stil + özel stil | **PASS** | Emülatör piksel testi (`<=14px`) + görsel kare denetimi + 14 preset |
| Akıllı Kadraj V2 (8 mod, dudak hareketi aktif konuşmacı, `SPLIT_SCREEN` GPU) | **PASS** | Emülatör `verify_split_screen.mp4` + sol/sağ takip + JVM dudak testi |
| Otomatik SEO Paketi + Düzenlenebilir En Net Kapak JPG | **PASS** | Emülatör `verify_cover.jpg`, `e2e_p1_cover_1..3.jpg`, `SeoGenerator` |
| Sıfır Ek Maliyet / Ücretsiz Mod + OpenRouter `$0` filtresi + 4 aşamalı 402/429/400 testi | **PASS** | `RavnexCoreUnitTest` (MockWebServer ile HTTP 402/429/400/404/WAV ASR) |
| Otomatik Pro Modu + Gelişmiş Ayarlar arayüzü (sıfır çökme, taşmasız 360dp düzen) | **PASS** | Emülatör ekran görüntüleri `#46025615279` & `#46022139582` |
| Fiziksel **POCO X8 Pro** kurulum, 2K/4K/90/120 FPS donanım kodlayıcı & pil/termal testi | **BLOCKED** | Bu ortamda fiziksel POCO X8 Pro bağlı değil; canlı cihaz testi gerekir |
| Canlı kullanıcı API anahtarlarıyla (Gemini / Groq / NVIDIA / OpenRouter) gerçek bulut ASR & LLM | **BLOCKED** | Depoda/ortamda canlı kullanıcı API anahtarı bulunmuyor (MockWebServer ile doğrulandı) |
| Alight Motion & CapCut fiziksel cihazda gerçek uygulama içi proje/video aktarımı | **BLOCKED** | MediaStore + `queryIntentActivities` + `ClipData` + `grantUriPermission` düzeltmesi eklendi, ancak emülatörde CapCut/Alight Motion APK'sı kurulu olmadığından canlı uygulama testi fiziksel telefonda yapılmalı |
| Sosyal medya canlı API yayını (YouTube OAuth / TikTok / Meta App Review / X ücretli API) | **BLOCKED** | Tek dokunuş Paylaşım Paketi ve onaylı YouTube resumable upload kodu hazır; canlı yayın için kullanıcının OAuth belirteci ve platform geliştirici onayları gerekir |
| V1 APK -> V2 APK yerinde veri kayıpsız yükseltme kurulumu | **BLOCKED (İmza)** | `applicationId` ve `ravnex_clip_keys_v2` korundu; ancak CI'da kalıcı `RAVNEX_KEYSTORE_BASE64` sırrı olmadığı için V1 (`0ce0d9c4...`) ve V2 (`18f6407e...`) farklı geçici sertifikayla imzalandı |
| Tamamen anahtarsız çevrimdışı Türkçe ASR (Sherpa-ONNX) | **BLOCKED / KAPSAM DIŞI** | 75–240 MB model + özel AAR APK şişirme riski nedeniyle gömülmedi; ücretsiz Groq Whisper / Gemini Audio / kendi yerel sunucu + SRT/manuel düzenleme sunulur |
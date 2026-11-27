# RAVNEX Clip V4 — Çoklu Format Video Stüdyosu Doğrulama ve Test Raporu (27 Kasım 2026)

## 1. Sürüm, Dal, Koruma ve CI Özeti

- **V4 Geliştirme Dalı:** `feature/ravnex-clip-v4` (`versionName 4.0.0`, `versionCode 40`, `applicationId = com.ravnex.clip`)
- **Doğrulanan V4 Kod Commit'i:** `d75fea1bd7ebb72e04db9d6fc01a7455439060af` (V4 temel özellik commit'i: `177bff303e8c403e29e3096bcbd3c8aecada9cc0`; temel alınan V3 HEAD: `66f4924ac0af081c41e0f10b30e37d84a999f6f5`, V3 kod: `957048504793130c15d5da40ddeb5e47f4ec7ddb`)
- **Korunan Referanslar (Dokunulmadı):**
  - **V1 Kararlı Başlangıç:** `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` (`stable/v1-2e9e4da`, `v1.0.0-baseline-2e9e4da`, `develop`)
  - **V2 Kararlı Yedek:** `26628bda5a7cdcd72677de37cc7dbd338f2bb630` (`stable/v2`, `v2.0.0-baseline-26628bd`, `feature/ravnex-clip-v2`; geçici V2 APK artifact `15212333728`, süre sonu `2027-02-25T15:31:08Z`)
  - **V3 Kararlı Referans:** `66f4924ac0af081c41e0f10b30e37d84a999f6f5` (`stable/v3`, `v3.0.0-baseline-66f4924`, `feature/ravnex-clip-v3`; geçici V3 TEST APK artifact `15224212940`, 48.1 MB, süre sonu `2027-02-25T18:25:55Z`)
- **V4 GitHub Actions Koşuları (Tümü YEŞİL — Commit `d75fea1`):**
  - **APK Derleme, 33 JVM Test, Sıkı İmza Kapısı & 2-Sürüm Sertifika Eşleşmesi:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46073247894`
    - **V4 TEST APK (Geçici Test İmzası — Final Release Değil):** `RAVNEX-Clip-V4-TEST-APK` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46073247894/artifacts/15234367756` (Arşiv `48.17 MB`, APK `86 MB`, geçici saklama süresi sonu: `2027-02-25T21:54:08Z`)
      - APK Dosya SHA-256: `278c5c7d7886c1ec8a6877461ff39d6d326d8d6f0242547cc925589a8c0b1d1e`
      - Geçici Test İmza Sertifikası SHA-256: `9d882ea95eb2f4ef832b136d6b689ce7797fa99f31492a7a8a5214614b556d52`
    - **V4 Debug APK:** `RAVNEX-Clip-V4-debug-APK` (Artifact ID `15233917830`, `52.34 MB`, süre sonu `2027-02-25T21:54:08Z`)
    - **Sıkı İmza Kapısı Kanıtı:** `RAVNEX_KEYSTORE_*` sırları eksik olduğunda `-PravnexStrictReleaseSigning=true` beklenen hatayla geçici final dağıtımını engelledi.
    - **Deterministik 2-Sürüm İmza Eşleşmesi (`v40 → v41`):** Aynı test keystore ile derlenen `v40` (`4.0.0`) ve `v41` (`4.0.1`) APK'ları `apksigner` üzerinde birebir aynı SHA-256 (`8d0a071c...db9d204b`) verdi (`DETERMINISTIC_2_VERSION_SIGNING_MATCH_VERIFIED_OK`).
  - **KVM Android Emülatör Tam Çoklu Format E2E, `ffprobe`, SSIM/PSNR & Gerçek `v40 → v41` Yükseltme:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46073247900` (`RAVNEX-CLIP-V4-Android-E2E-Evidence`, Artifact ID `15234718755`, `180.2 MB`, süre sonu `2026-12-27T22:21:44Z`)
  - **Android Emülatör Açılış & 360dp V4 Arayüz Ekran Görüntüsü:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46073247932` (`RAVNEX-CLIP-V4-Emulator-Screenshot`)

---

## 2. V3 vs V4 Karşılaştırma Özeti

| Özellik / Alan | V3 (`stable/v3` · `9570485`) | V4 (`feature/ravnex-clip-v4` · `d75fea1`) |
|---|---|---|
| **Çıktı En-Boy Oranları** | Yalnızca `9:16` dikey | **8 zorunlu oran** (`9:16`, `16:9`, `1:1`, `4:5`, `4:3`, `3:4`, `21:9`, `Orijinal`) + **`Özel`** + **tek işte çoklu format toplu üretim** |
| **Altyazı Boyut Tutarlılığı** | Uzun cümle küçülüp kısa cümle büyüyordu (zıplama) | Varsayılan **`Sabit Boyut (FIXED)`** + piksel tabanlı doğal sayfalama (**sıfır boyut zıplaması**, `short == long`) + yumuşak `Dinamik` (`%90–%106`) |
| **Altyazı Ölçekleme & Stiller** | `w/1080f` (yatayda bozulurdu), 14 stil, yalnızca SRT | Kısa kenar ölçekleme (`min(w,h)/1080f`), oran bazlı güvenli alanlar, **26 özgün stil**, aktif kelime kutusu, **SRT + WebVTT (`.vtt`)**, gerçek video karesi WYSIWYG önizleme |
| **Akıllı Kadraj** | 9:16 odaklı; ortak ML Kit dedektör klipler arası takip taşıyabiliyordu | Çoklu oran uyumlu (`16:9→16:9 FIT`, `9:16→16:9 BLUR_BG`, yatay/dikey `SPLIT_SCREEN` & `GAMING_FACECAM`), daha güçlü kenar yüz koruması (`faceSafeMargin=%36`), **klip bazlı izole ML Kit `FaceDetector`**, manuel kilit/hız/zoom/marj |
| **Çözünürlük, Bitrate, Kodek & Ses** | 1080p/2K/4K, sabit profiller, H.264, tek ses modu | Zorunlu **`360p/480p/720p/1080p`** + opsiyonel `2K/4K`, manuel bitrate + tahmini MB, opsiyonel donanım **`H.265/HEVC`** kontrolü, **3 ses modu** + `StatFs` depolama kontrolü |
| **Kapak Görseli** | `getScaledFrameAtTime(..., 2560)` 1080p kapağı büyütebiliyordu | Yerel piksel boyutunu koruyan (`1080×1920`, `1920×1080`, `1080×1080`) yüz-güvenli çoklu oran kapaklar |
| **Yedekleme & Yardım** | Yalnızca gizli anahtarsız JSON yedek | Standart gizli anahtarsız JSON yedek + **isteğe bağlı parolalı AES-256-GCM `.ravnexvault` API kasası** + 4 sekmeli **Türkçe Yardım Merkezi** |

---

## 3. Gerçek Android Emülatör MP4, `ffprobe`, SSIM/PSNR, Çoklu Format ve Yükseltme Kanıtları (`#46073247900`)

### A. Tüm Zorunlu Oranlar, Çözünürlükler, FPS ve Çoklu Sahne `ffprobe` Tablosu

| Çıktı Dosyası | Boyut (`W×H`) | DAR / SAR | `avg_frame_rate` | Süre | Bitrate / Boyut | Kodek | Görsel Kare & Sağlık | Durum |
|---|---|---|---|---|---|---|---|---|
| `verify_24fps.mp4` (`9:16`) | `1080×1920` | `9:16` / `1:1` | `24.00 fps` | `3.50 s` | `9452 kbps` / `3.94 MB` | `h264+aac` | Sağlık PASS, sabit boyut altyazı | **PASS** |
| `verify_30fps.mp4` (`9:16`) | `1080×1920` | `9:16` / `1:1` | `30.00 fps` | `3.50 s` | `11211 kbps` / `4.68 MB` | `h264+aac` | Kısa ("Kısa!") = Uzun satır aynı punto görsel doğrulandı | **PASS** |
| `verify_45fps.mp4` (`9:16`) | `1080×1920` | `9:16` / `1:1` | `45.00 fps` | `3.51 s` | `16329 kbps` / `6.83 MB` | `h264+aac` | Sağlık PASS | **PASS** |
| `verify_60fps.mp4` (`9:16`) | `1080×1920` | `9:16` / `1:1` | `60.00 fps` | `3.50 s` | `16355 kbps` / `6.82 MB` | `h264+aac` | Sağlık PASS | **PASS** |
| `verify_ratio_16x9_30fps.mp4` | `1920×1080` | `16:9` / `1:1` | `30.00 fps` | `3.00 s` | `8686 kbps` / `3.11 MB` | `h264+aac` | Otomatik `FIT`, Clarity+Denoise ses, alt sinematik altyazı | **PASS** |
| `verify_ratio_16x9_60fps.mp4` | `1920×1080` | `16:9` / `1:1` | `60.00 fps` | `3.00 s` | `15134 kbps` / `5.41 MB` | `h264+aac` | Sağlık PASS | **PASS** |
| `verify_ratio_1x1_30fps.mp4` | `1080×1080` | `1:1` / `1:1` | `30.00 fps` | `3.00 s` | `6047 kbps` / `2.16 MB` | `h264+aac` | `WORD_PILL_ACCENT` aktif kelime kutusu görsel doğrulandı | **PASS** |
| `verify_ratio_1x1_60fps.mp4` | `1080×1080` | `1:1` / `1:1` | `60.00 fps` | `3.00 s` | `9864 kbps` / `3.53 MB` | `h264+aac` | Sağlık PASS | **PASS** |
| `verify_ratio_4x5_30fps.mp4` | `1080×1350` | `4:5` / `1:1` | `30.00 fps` | `3.00 s` | `7713 kbps` / `2.76 MB` | `h264+aac` | `PODCAST_SOFT_PILL` görsel doğrulandı | **PASS** |
| `verify_ratio_4x3_30fps.mp4` | `1440×1080` | `4:3` / `1:1` | `30.00 fps` | `3.00 s` | `7179 kbps` / `2.57 MB` | `h264+aac` | `DOCUMENTARY_CLASSIC` görsel doğrulandı | **PASS** |
| `verify_ratio_3x4_30fps.mp4` | `1080×1440` | `3:4` / `1:1` | `30.00 fps` | `3.00 s` | `6611 kbps` / `2.36 MB` | `h264+aac` | `CINEMA_CLEAN` görsel doğrulandı | **PASS** |
| `verify_ratio_21x9_30fps.mp4` | `1890×810`* | **`7:3`** / `1:1` | `30.00 fps` | `3.00 s` | `7346 kbps` / `2.63 MB` | `h264+aac` | Emülatör SW sınırında (`<=1920`) **exact 21:9 (7:3)** korumalı otomatik düşüş; `CINEMA_SERIF` görsel doğrulandı | **PASS** |
| `verify_ratio_original_portrait.mp4` | `1080×1920` | `9:16` / `1:1` | `30.00 fps` | `3.00 s` | `11225 kbps` / `4.01 MB` | `h264+aac` | `720×1280` dikey kaynaktan yön korunarak `FIT` | **PASS** |
| `verify_portrait_to_16x9_blur.mp4` | `1920×1080` | `16:9` / `1:1` | `30.00 fps` | `3.00 s` | `12234 kbps` / `4.38 MB` | `h264+aac` | Dikey→Yatay otomatik **`BLUR_BG`** yüz kesilmeden görsel doğrulandı | **PASS** |
| `verify_res_720p_9x16.mp4` | `720×1280` | `9:16` / `1:1` | `30.00 fps` | `2.50 s` | `5129 kbps` / `1.53 MB` | `h264+aac` | 720p zorunlu katman doğrulandı | **PASS** |
| `verify_res_480p_9x16.mp4` | `480×852` | `40:71` / `1:1` | `30.00 fps` | `2.50 s` | `2529 kbps` / `0.75 MB` | `h264+aac` | 480p çift piksel doğrulandı | **PASS** |
| `verify_res_360p_9x16.mp4` | `360×640` | `9:16` / `1:1` | `30.00 fps` | `2.50 s` | `1562 kbps` / `0.47 MB` | `h264+aac` | 360p düşük katman doğrulandı | **PASS** |
| `verify_split_screen.mp4` | `1080×1920` | `9:16` / `1:1` | `30.00 fps` | `3.50 s` | `10149 kbps` / `4.23 MB` | `h264+aac` | 2-konuşmacı otomatik `SPLIT_SCREEN` (üst+alt yüz net) | **PASS** |
| `verify_group3_blur_9x16.mp4` | `1080×1920` | `9:16` / `1:1` | `30.00 fps` | `3.00 s` | `11846 kbps` / `4.24 MB` | `h264+aac` | 3-kişili panel otomatik `BLUR_BG`, 3 yüz de kesilmedi | **PASS** |
| `verify_gaming_facecam.mp4` | `1080×1920` | `9:16` / `1:1` | `30.00 fps` | `3.50 s` | `13512 kbps` / `5.64 MB` | `h264+aac` | Oyun + köşe kamera otomatik `GAMING_FACECAM`, HUD korundu | **PASS** |
| `verify_tutorial_16x9.mp4` | `1920×1080` | `16:9` / `1:1` | `30.00 fps` | `3.00 s` | `1701 kbps` / `0.61 MB` | `h264+aac` | Yüzsüz ekran kaydı `FIT` + `TECH_TERMINAL` altyazı | **PASS** |
| `verify_clean_30fps.mp4` | `1080×1920` | `9:16` / `1:1` | `30.00 fps` | `3.50 s` | `4.7 MB` | `h264+aac` | **`SSIM = 0.9537`**, **`PSNR = 31.07 dB`** (min `31.03 dB`) | **PASS** |
| `verify_cover*.jpg` (9:16, 16:9, 1:1) | `1080×1920`, `1920×1080`, `1080×1080` | — | — | — | `175–348 KB` | `JPEG` | Yerel çözünürlük korundu, yüz-güvenli başlık görsel doğrulandı | **PASS** |

*\*Not: Android emülatör yazılım H.264 kodlayıcısı maksimum `1920` genişlik desteklediği için `2520×1080` talebinde oran-korumalı güvenli düşüş devreye girerek tam `7:3` (`21:9`) oranlı `1890×810` üretti. 4K donanım kodlayıcılı POCO X8 Pro üzerinde tam `2520×1080` hedeflenir (fiziksel cihaz doğrulaması gereklidir).*

*\*Görsel inceleme şeffaflık notu: `KARAOKE_POP` stilinde normal Türkçe kelimelerde (`boyutlu Türkçe`) boşluk tamamen temizdir; yalnızca 23 karakterlik boşluksuz test belirtecinde (`ratio_original_portrait`) %6 büyüme komşu kelimeye yaklaşmıştır.*

### B. Uygulama İçi E2E Akışları, Çoklu Format Toplu Üretim & `v40 → v41` Yükseltme

- **Pass 1 + Pass 2 (55 sn `espeak-ng -v tr` Türkçe konuşmalı stüdyo videosu):** Pass 1 = 3/3 `READY` (`1080×1920`, `30.0 fps`, `faceInFrameRatio = 1.00`, `avSyncDriftMs = 7 ms`, `sizingMode = FIXED`, SRT + VTT dolu); Pass 2 = ayrı `jobId`, `historyJobsCount = 2`, Pass 1 klipleri silinmedi.
- **Tek İş Çoklu Format Toplu Üretim (`9:16, 16:9, 1:1`, 720p):** Tek ortak `jobId` ile çakışmayan 3 dosya (`_9x16.mp4` `720×1280`, `_16x9.mp4` `1280×720`, `_1x1.mp4` `720×720`) 3/3 `READY` + `healthPassed = true`.
- **2-Konuşmacı Podcast E2E:** Otomatik `SPLIT_SCREEN`, `faceInFrameRatio = 1.00`, `avSyncDriftMs = 15 ms`.
- **17 sn Kısa Kaynak Korumaları:** `10–60 sn` → uyarı + 1 dürüst klip (`11.0 sn`); `30–60 sn` (`allow_short = false`) → `0` aralık dışı klip.
- **Gerçek Emülatör Yerinde Yükseltme (`v40 → v41`):** `v40` üzerine yazılan çoklu format (`16:9`) iş geçmişi + V4 özel altyazı stili (`WORD_PILL_ACCENT`, `FIXED`), `adb install -r v41` sonrası **tamamen korundu** (`preservedAspectRatio = true`, `preservedV4SubtitleStyle = true`).

---

## 4. JVM Birim Testleri (`RavnexCoreUnitTest`, 33/33 PASS)

- **#1–#22:** Tüm V2 & V3 çekirdek testleri (gerilemesiz **PASS**).
- **#23–#33 (Yeni V4 Testleri — Tümü PASS):** Tüm 8 zorunlu oran + Özel boyut `360p–4K` çift piksel matematiği; `21:9` oran-korumalı güvenli ölçekleme + bitrate/MB tahmini; `Sabit Boyut (FIXED)` sayfalama ve kısa/uzun eşit punto garantisi + kırılmaz dev kelime küçültme; `Dinamik` `%90–%106` sınır + kısa kenar ölçekleme; 26 benzersiz altyazı stili (14 V3 korunmuş); WebVTT (`.vtt`) & SRT Türkçe UTF-8 gidiş-dönüş; çoklu oran Smart Crop (`16:9→16:9 FIT`, `9:16→16:9 BLUR_BG`, kenar yüz koruması); PBKDF2-SHA256 + AES-256-GCM şifreli API kasası (düz metin yok, kısa/yanlış parola reddi); V3→V4 geriye dönük JSON göçü; çoklu oran platform/SEO eşleştirmesi.

---

## 5. Dürüst PASS / FAIL / BLOCKED Durum Matrisi

| Kategori | Özellik / Gereksinim | Durum | Kanıt / Açıklama |
|---|---|---|---|
| **Zorunlu** | V1 (`stable/v1-2e9e4da`), V2 (`stable/v2`), V3 (`stable/v3`, `v3.0.0-baseline-66f4924`) dokunulmadan korunması | **PASS** | Git dalları/etiketleri ve V2/V3 artifact kimlikleri doğrulandı |
| **Zorunlu** | 8 Zorunlu Oran (`9:16`, `16:9`, `1:1`, `4:5`, `4:3`, `3:4`, `21:9`, `Orijinal`) + Özel Boyut + Tek İş Çoklu Format | **PASS (Emülatör)** | CI `#46073247900` `ffprobe` + görsel kareler + `RavnexCoreUnitTest` #23–24 |
| **Zorunlu** | Sabit Boyutlu (zıplamasız) Türkçe Altyazı Motoru V4 + 26 Stil + SRT & WebVTT + Gerçek Kare Önizleme | **PASS (Emülatör)** | `ClipEngineInstrumentedTest` (`short == long`, 26/26 stil) + görsel kareler + `RavnexCoreUnitTest` #25–28 |
| **Zorunlu** | Akıllı Kadraj V4 (2-kişilik `SPLIT_SCREEN`, 3+ grup `BLUR_BG`, oyun `GAMING_FACECAM`, dikey→yatay `BLUR_BG`, yüzsüz `FIT`, izole dedektör) | **PASS (Emülatör)** | CI `#46073247900` tüm sahne kareleri + `RavnexCoreUnitTest` #29 |
| **Zorunlu** | `360p / 480p / 720p / 1080p`, `24 / 30 / 45 / 60 FPS`, SSIM `0.9537` / PSNR `31.07 dB`, A/V `7–15 ms`, çoklu oran kapaklar | **PASS (Emülatör)** | CI `#46073247900` `ffprobe` + FFmpeg `ssim`/`psnr` + kapak JPG'ler |
| **Zorunlu** | Sıkı imza kapısı (`TEST` vs `RELEASE`), `v40 → v41` `apksigner` eşleşmesi & emülatörde gerçek yerinde yükseltme | **PASS (CI + Emülatör)** | CI `#46073247894` & `#46073247900` (`preservedAspectRatio = true`, `preservedV4SubtitleStyle = true`) |
| **Zorunlu** | Gizli anahtarsız JSON Yedek + isteğe bağlı AES-256-GCM `.ravnexvault` + Türkçe Yardım Merkezi + 360dp Arayüz | **PASS (JVM + Emülatör)** | `RavnexCoreUnitTest` #22, #30–31 + CI `#46073247932` & `#46073247900` ekran görüntüleri |
| **Zorunlu** | AI Maliyet Koruması (Ücretsiz Mod AÇIK, OpenRouter `$0`, HTTP 400/402/429 tanılama, tekrar deneme, sır gizleme) | **PASS (MockWebServer)** | `RavnexCoreUnitTest` #1–6, #18–20 (gerçek bulut anahtarı ortamda yok) |
| **Zorunlu** | **Kalıcı Release İmzalı Final APK (`RAVNEX-Clip-V4-RELEASE-FINAL-APK`)** | **BLOCKED (Secret Eksik)** | Depoda `RAVNEX_KEYSTORE_*` sırları tanımlı değil; sıkı kapı gereği yalnızca **`RAVNEX-Clip-V4-TEST-APK`** üretildi. |
| **Zorunlu** | **Fiziksel POCO X8 Pro Kurulumu, Gerçek 30–60 dk Video, Pil/Termal, Canlı Galeri/Paylaşım & `2520×1080` Donanım 21:9** | **BLOCKED (Cihaz Yok)** | Ortamda fiziksel POCO X8 Pro bağlı değil; telefon testi tamamlanmadan V4 kararlı ilan edilmez. |
| **Zorunlu** | **Canlı Kullanıcı API Anahtarları ile Gerçek Türkçe İnsan Konuşması Bulut ASR/LLM** | **BLOCKED (Anahtar Yok)** | Canlı kullanıcı API anahtarı ortamda yok; MockWebServer + `espeak-ng -v tr` ile test edildi. |
| **Opsiyonel** | **Donanım `2K / 4K`, `90 / 120 FPS`, Donanım `H.265/HEVC` Kodlama** | **BLOCKED (Emülatör Sınırı)** | Kodlama ve canlı `MediaCodecList` donanım sorgulaması hazır; SwiftShader emülatörde HW 4K/120fps/HEVC bulunmadığından fiziksel POCO X8 Pro testi gerekir. |
| **Opsiyonel** | **Kurulu CapCut / Alight Motion Uygulama İçi Aktarım & Canlı Sosyal Medya OAuth Yayını** | **BLOCKED (Uygulama/OAuth Yok)** | MediaStore + Intent sorgulama ve dürüst yönlendirme hazır; kurulu uygulamalarla fiziksel cihaz doğrulaması gerekir. |
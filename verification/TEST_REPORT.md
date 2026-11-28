# RAVNEX Clip V4.1 — Smart Crop & Multi-Format Quality Fix Doğrulama Raporu (28 Kasım 2026)

## 1. Sürüm, Dal, Koruma ve CI Özeti

- **V4.1 Çalışma Dalı:** `feature/ravnex-clip-v4.1` (`versionName 4.1.0`, `versionCode 41`, `applicationId = com.ravnex.clip`)
- **Doğrulanan V4.1 Kod Commit'i:** `5e1d33b7501220e38d790a9c73a472ad08905900` (temel V4.1 motor commit'i: `4fa764fecfe55f9fd85b7fbd39ad27f590600da2`; temel alınan V4 HEAD: `f488ff3cb80857d36e2e26e6918b118dbbfc2348`, doğrulanmış V4 kodu: `d75fea1bd7ebb72e04db9d6fc01a7455439060af`)
- **Korunan Tüm Referanslar (Dokunulmadı):**
  - **V1 Kararlı Başlangıç:** `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` (`stable/v1-2e9e4da`, `v1.0.0-baseline-2e9e4da`, `develop`)
  - **V2 Kararlı Yedek:** `26628bda5a7cdcd72677de37cc7dbd338f2bb630` (`stable/v2`, `v2.0.0-baseline-26628bd`, `feature/ravnex-clip-v2`; geçici V2 APK artifact `15212333728`, süre sonu `2027-02-25T15:31:08Z`)
  - **V3 Kararlı Referans:** `66f4924ac0af081c41e0f10b30e37d84a999f6f5` (`stable/v3`, `v3.0.0-baseline-66f4924`, `feature/ravnex-clip-v3`; geçici V3 TEST APK artifact `15224212940`, süre sonu `2027-02-25T18:25:55Z`)
  - **V4 Kararlı Referans:** `f488ff3cb80857d36e2e26e6918b118dbbfc2348` (**`stable/v4`**, **`v4.0.0-baseline-f488ff3`**, `feature/ravnex-clip-v4`; geçici V4 TEST APK `v40` artifact `15234367756`, süre sonu `2027-02-25T21:54:08Z`; V4 E2E `#46073247900`)
- **V4.1 GitHub Actions Koşuları (3/3 İş Akışı, 4/4 İş — Tümü YEŞİL — Commit `5e1d33b`):**
  1. **APK Derleme, 41 JVM Test, Sıkı İmza Kapısı & `v41 → v42` Sertifika Eşleşmesi:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46116976447`
     - **V4.1 TEST APK (Geçici Test İmzası — Final Release Değil):** `RAVNEX-Clip-V4.1-TEST-APK` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46116976447/artifacts/15252571509` (`RAVNEX-Clip-V4.1-TEST-ONLY.apk`, `86 MB` / ZIP `48.23 MB`, geçici saklama süresi sonu: `2027-02-26T06:31:10Z`)
       - APK Dosya SHA-256: `301177387a4a79690d24f4ffd0c5ce46d0edede9a93ae975582f2fba0f7d0466`
       - Geçici Test İmza Sertifikası SHA-256: `b736a6d47f7083da67ee4206ed1b56af840e79eb2a398fc5323c283763268ca2`
     - **V4.1 Debug APK:** `RAVNEX-Clip-V4.1-debug-APK` (Artifact ID `15252761016`, `52.41 MB`, süre sonu `2027-02-26T06:31:10Z`)
     - **Birim Test Sonuçları:** `RAVNEX-Clip-V4.1-unit-test-results` (Artifact ID `15252511916`, 41/41 PASS, süre sonu `2026-12-28T06:42:58Z`)
     - **Sıkı İmza Kapısı:** `RAVNEX_KEYSTORE_*` sırları eksik olduğunda `-PravnexStrictReleaseSigning=true` beklenen hata (`RAVNEX_STRICT_RELEASE_SIGNING`) ile geçici final dağıtımını engelledi.
     - **Deterministik 2-Sürüm Sertifika Eşleşmesi (`v41 → v42`):** Aynı test keystore ile derlenen `v41` (`4.1.0`) ve `v42` (`4.1.1`) APK'ları birebir aynı SHA-256 (`32c5e68c6cff0d76b362a971fe3c00e034ebfa05368d226d5ae55640d7721271`) üretti.
  2. **KVM Android Emülatör Tam V4.1 E2E (2 Paralel İş — 47 Gerçek MP4, 7 V4 vs V4.1 Görsel Karşılaştırma, Bağımsız Ground-Truth, PSNR/SSIM & Gerçek `v41 → v42` Yükseltme):** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46116976481`
     - **İş 1 (`mp4` — 36m 4s):** `RAVNEX-CLIP-V4.1-MultiScene-Comparison-Evidence` (Artifact ID `15253570137`, `291.5 MB`, süre sonu `2026-12-28T07:07:02Z`)
     - **İş 2 (`app_flows_upgrade` — 24m 12s):** `RAVNEX-CLIP-V4.1-AppFlow-Upgrade-Evidence` (Artifact ID `15251864535`, `88.8 MB`, süre sonu `2026-12-28T06:55:17Z`)
  3. **Android Emülatör Açılış & 360dp V4.1 Arayüz Ekran Görüntüsü:** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46116976432` (`RAVNEX-CLIP-V4.1-Emulator-Screenshot`, Artifact ID `15252048941`, süre sonu `2026-12-12T06:39:57Z`)

---

## 2. Gerçek Cihaz (`4855.mp4–4869.mp4`) Hataları, Kök Nedenler ve V4.1 Düzeltmeleri

> **Test Verisi Şeffaflık Notu:** Kullanıcının fiziksel POCO X8 Pro çıktıları (`4855.mp4–4869.mp4`) bu VM ortamında bulunmadığı için (`upload/` dizini yok), aynı 5 gerçek sahne senaryosu (`3-kişili grup → yakın çekim`, `sağ/sol kesim + kapı/fayans zemin`, `2-konuşmacı bölünmüş → çıkış`, `yakın 2-kişili grup → 3-kişili grup`, `geniş grup → sağ yakın çekim`) + `90°` döndürülmüş kamera kaydı + özel `960×1200` + `espeak-ng -v tr` Türkçe konuşmalı gerçekçi çoklu sahne fikstürleriyle (`ravnex-multiscene-v41.mp4`, `ravnex-rotated90.mp4`, `test_face_man/woman/person3.jpg`) yeniden üretilip V4 Legacy ile yan yana karşılaştırılmıştır.

| Gerçek Cihaz Hatası | V4 Kök Nedeni | V4.1 Kalıcı Düzeltmesi | Doğrulanan Sonuç |
|---|---|---|---|
| `4855–4857`, `4864–4869`: Geniş gruptan tek kişilik yakın çekime geçince klip boyu `BLUR_BG` kilidi | Tek klip-geneli `resolvedMode` ve `groupRatio >= 0.26f → BLUR_BG` kuralı | `segmentIntoScenes` + per-keyframe `activeMode` geçişi + `canFitGroupInSingleCrop` + `computeSmartBlurForegroundBox` + 17-tap radyal bokeh | Clip 1 & 5: V4 `100%` blur → V4.1 **`47%`** (yalnız 3-kişili sahnede blur; yakın çekimde tam ekran keskin `FACE_TRACK`) |
| `4858–4860`: Zemin fayansı/kapıya odaklanma ve sahne kesimi sonrası eski ROI takılması | `OPTION_CLOSEST_SYNC` GOP sıçraması + ham Sobel kenar ağırlığı + gri ton kesim eşiği | Kare-hassas `OPTION_CLOSEST` + `detectSceneCutRgb` (luma+RGB+histogram+6×4 ızgara) + `±60 ms` ikili kesim araması + zemin/kapı bastırmalı saliency + kesimde durum sıfırlama + `endMs - 60ms` sınır kısıtı | Clip 2 (`9:16/4:5/1:1`): Sağ konuşmacı (`0.805`) → kesimde anında sol konuşmacı (`0.195`), **`0%`** blur, kapı/zemine sapma yok |
| `4862` (`4:5`): Üst ve alt bölünmüş panelde aynı sahnenin tekrarlanması | `4:5` üst-alt panelinde `panelAspect = 1.61 → baseW = 0.907` (iki panel %86 aynı kareyi kırpıyordu) | 5 kapılı `validateSplitScreenPanels` (`IoU <= 0.16`, `hOverlap <= 0.22`, karşı-yüz yok) + GPU son güvenlik koruması (`rectIoU > 0.45 → tek panel`) | Clip 3 (`4:5`): V4 Legacy `dup=16` → V4.1 **`dup=0`, `seam=0`**, üstte erkek altta kadın, çıkışta otomatik `FACE_TRACK` |
| `4863` (`1:1`): Dikey bölme çizgisinin yüzü kesmesi ve konuşmacı çıkınca boş panel | `SPLIT_SCREEN` yüz boyutunu ve panel kenar kesişimini kontrol etmiyordu | `isAnyFaceSlicedByRect` + `isFaceStrictlySafeInRect` + konuşmacı çıkınca sahne geçişiyle `FACE_TRACK`'e dönüş + yakın 2-kişide `1:1` tek keskin kare | Clip 3 (`1:1`): `seam=0`, çıkışta boş panel yok; Clip 4 (`1:1`): V4 `100%` blur → V4.1 yakın 2-kişiyi tek keskin tam karede birleştirir |
| `9:16` altyazının `1:1`'e göre küçük kalması ve cümle kesim/nefes boşluğu riski | Tüm oranlarda aynı `shortEdgeScale` katsayısı; `sliceForClip` metni `relWords`'den kurmuyordu | `aspectLegibilityMultiplier` (`9:16: 1.18×`, `3:4/4:5: 1.06×`, `1:1/yatay: 1.00×`) + `FIXED` korunması + `relWords` senkronu + `<=240 ms` nefes köprüsü | `compare_subtitles_9x16_vs_1x1.png`: Eşit telefon genişliğinde `9:16` altyazı belirgin biçimde daha okunaklı, `Kısa!` == uzun satır punto korundu |
| Düşük/değişken VBR bitrate ve profilin kodlayıcıya ulaşması | `KEY_BITRATE_MODE = VBR` yalnızca profil varsa set ediliyordu; `KEY_PRIORITY = 1` yoktu | VBR destek kontrolü + `KEY_PRIORITY = 1` + HEVC `0.74×` ölçeği + `targetBitrateKbps` kaydı | `BALANCED`: hedef `9840` / gerçek **`9607 kbps`**; `HIGH`: hedef `13440` / gerçek **`12008 kbps`** (`9:16` klipler `10.9–15.6 Mbps`) |

---

## 3. V4.1 15 Çoklu Sahne MP4 (5 Klip × 3 Oran) `ffprobe` & Ground-Truth Sonuçları (`#46116976481`)

| Dosya | Boyut | FPS | Gerçek / Hedef kbps | V4.1 Sahne / Geçiş | V4.1 Blur% | V4.1 Seam / Dup | V4 Legacy Mod (Blur%) |
|---|---|---|---|---|---|---|---|
| `v41_clip1_9x16.mp4` | `1080×1920` | `30.00` | `11766 / 13440` | `2 / 1` | **`47%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip1_4x5.mp4` | `1080×1350` | `30.00` | `7823 / 9997` | `2 / 1` | **`47%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip1_1x1.mp4` | `1080×1080` | `30.00` | `5804 / 8289` | `2 / 1` | **`47%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip2_9x16.mp4` | `1080×1920` | `30.00` | `10972 / 13440` | `2 / 0` | **`0%`** | `0 / 0` | `FACE_TRACK (0%)` |
| `v41_clip2_4x5.mp4` | `1080×1350` | `30.00` | `6736 / 9997` | `2 / 0` | **`0%`** | `0 / 0` | `FACE_TRACK (0%)` |
| `v41_clip2_1x1.mp4` | `1080×1080` | `30.00` | `4944 / 8289` | `2 / 0` | **`0%`** | `0 / 0` | `FACE_TRACK (0%)` |
| `v41_clip3_9x16.mp4` | `1080×1920` | `30.00` | `12438 / 13440` | `2 / 1` | **`0%`** | `0 / 0` | `SPLIT_SCREEN (0%)` |
| `v41_clip3_4x5.mp4` | `1080×1350` | `30.00` | `9042 / 9997` | `2 / 1` | **`0%`** | `0 / 0` | `SPLIT_SCREEN (dup=16)` |
| `v41_clip3_1x1.mp4` | `1080×1080` | `30.00` | `5465 / 8289` | `2 / 1` | **`0%`** | `0 / 0` | `SPLIT_SCREEN (boş panel)` |
| `v41_clip4_9x16.mp4` | `1080×1920` | `30.00` | `11966 / 13440` | `2 / 1` | **`53%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip4_4x5.mp4` | `1080×1350` | `30.00` | `8621 / 9997` | `2 / 1` | **`53%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip4_1x1.mp4` | `1080×1080` | `30.00` | `5780 / 8289` | `2 / 1` | **`53%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip5_9x16.mp4` | `1080×1920` | `30.00` | `11265 / 13440` | `2 / 1` | **`47%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip5_4x5.mp4` | `1080×1350` | `30.00` | `7250 / 9997` | `2 / 1` | **`47%`** | `0 / 0` | `BLUR_BG (100%)` |
| `v41_clip5_1x1.mp4` | `1080×1080` | `30.00` | `5526 / 8289` | `2 / 1` | **`47%`** | `0 / 0` | `BLUR_BG (100%)` |

- **Özel & Döndürülmüş Kaynak + Nesnel Görüntü Sadakati + Gerileme Koruması:**
  - `v41_custom_960x1200.mp4`: `960×1200`, `30.00 fps`, `h264+aac`, görsel kare temiz (`Özel 960×1200 boyut doğrulaması`).
  - `v41_rotated90_upright.mp4`: Kodlanmış `1280×720` + `rotation=-90` kaynaktan tam dik `1080×1920` (`FIT`), `30.00 fps`, görsel kare dikey ve keskin.
  - **21 Çekirdek Çoklu Format/Çözünürlük/FPS MP4 (`24/30/45/60 fps`, 8 zorunlu oran, `360p/480p/720p/1080p`, 26 altyazı stili, 3 kapak, SRT+VTT):** 21/21 **PASS**.
  - **Nesnel Video Sadakati (`verify_clean_30fps.mp4`):** **`SSIM All = 0.9537`**, **`PSNR avg = 31.07 dB`** (`min 31.03 dB`).
  - **Oran Sıra Bağımsızlığı (`[9:16, 4:5, 1:1] == [1:1, 4:5, 9:16]`):** `orderIndependenceVerified = true`.
- **Tam Uygulama E2E Akışları & `v41 → v42` Gerçek Emülatör Yükseltmesi (`app_flows_upgrade`):**
  - **Pass 1 + Pass 2 Yeniden Üretim (`v41 / 4.1.0`):** Pass 1 = 3/3 `READY` (`1080×1920`, `30 fps`, `10.4–15.6 Mbps`, A/V sapma `7 ms`, `faceInFrameRatio = 1.00`, `FIXED`, SRT+VTT); Pass 2 = 1 yeni çakışmayan klip, `historyJobsCount = 2`.
  - **Tek İş 3-Oran Toplu Üretim (`9:16, 16:9, 1:1` @ 720p):** Tek ortak `jobId`, çakışmayan 3 dosya (`720×1280`, `1280×720`, `720×720`), A/V sapma `7 ms`, 3/3 `READY`.
  - **2-Konuşmacı Podcast E2E:** Otomatik `SPLIT_SCREEN`, `faceInFrameRatio = 1.00`, `seam = 0`, `dup = 0`.
  - **17 sn Kısa Kaynak Korumaları:** `10–60 sn` → uyarı + 1 dürüst klip (`11.0 sn`); `30–60 sn` katı koruma → `0` klip.
  - **Gerçek Yerinde Emülatör Yükseltmesi (`v41 → v42`):** `v41` üzerine yazılan çoklu format geçmişi ve V4.1 özel stili, `adb install -r v42` sonrası kayıpsız korundu (`versionCode: 41 → 42`, `historyCount: 6 → 6`, `customStyleCount: 1 → 1`, `preservedAspectRatio = true`, `preservedV4SubtitleStyle = true`).

---

## 4. JVM Birim Testleri (`RavnexCoreUnitTest`, 41/41 PASS)

- **#1–#33:** Tüm V2, V3 ve V4 çekirdek testleri (gerilemesiz **PASS**).
- **#34–#41 (Yeni V4.1 Testleri — Tümü PASS):** Senaryo A–G sahne bazlı kadraj geçişleri; negatif `4:5` tekrar panel & `1:1` yüz-kesen bölme reddi; zemin/kapı bastırmalı saliency + aynı parlaklıktaki iç mekân sahne kesimi + eski ROI sıfırlama; 3-kişili grup vs oyun köşe kamerası karışıklık önleme; oranlar arası sıra bağımsızlığı; `9:16` vs `1:1` altyazı okunabilirlik çarpanı + `relWords` kesim senkronu + `<=240 ms` nefes köprüsü; HEVC/H.264 bitrate & V4→V4.1 JSON geriye dönük uyumluluk.

---

## 5. Dürüst PASS / FAIL / BLOCKED Durum Matrisi

| Kategori | Özellik / Gereksinim | Durum | Kanıt / Açıklama |
|---|---|---|---|
| **Sürüm Koruma** | V1 (`stable/v1-2e9e4da`), V2 (`stable/v2`), V3 (`stable/v3`), V4 (`stable/v4`, `v4.0.0-baseline-f488ff3`) dokunulmadan korunması | **PASS** | Git dalları, etiketleri ve V4 TEST APK (`15234367756`) doğrulandı |
| **V4.1 Kadraj** | Sahne bazlı `BLUR_BG ↔ FACE_TRACK ↔ SPLIT_SCREEN` geçişi (klip boyu bulanıklık kilidi çözümü) | **PASS (Sentetik/Fotogerçekçi Emülatör)** | 15 çoklu sahne MP4 + 7 V4 vs V4.1 karşılaştırma PNG + bağımsız ground-truth kontrolü (`#46116976481`) |
| **V4.1 Split** | 5 kapılı bölünmüş ekran güvenliği (`dup=0`, `seam=0`, çıkışta `FACE_TRACK`) + `1:1` yakın 2-kişide tek keskin kare | **PASS (Sentetik/Fotogerçekçi Emülatör)** | Clip 3 (`4:5`, `1:1`, `9:16`) & Clip 4 (`1:1`) görsel kareler + `RavnexCoreUnitTest` #34–#35 |
| **V4.1 Takip** | `OPTION_CLOSEST`, çok sinyalli kesim + `±60 ms` arama, zemin/kapı bastırma, oran sıra bağımsızlığı, döndürülmüş `90°` & `960×1200` | **PASS (Emülatör + JVM)** | `v41_rotated90_upright.mp4`, `v41_custom_960x1200.mp4`, `orderIndependenceVerified=true`, `RavnexCoreUnitTest` #36–#38 |
| **V4.1 Altyazı** | `9:16` (`1.18×`) vs `1:1` (`1.00×`) okunabilirlik + `FIXED` korunması + 26 stil + `relWords` senkron + `<=240 ms` nefes köprüsü | **PASS (Emülatör + JVM)** | `compare_subtitles_9x16_vs_1x1.png` + 26/26 stil + `RavnexCoreUnitTest` #39–#40 |
| **V4.1 Kalite** | `BALANCED` (`9.61 Mbps`) vs `HIGH` (`12.01 Mbps`) ulaşılabilirliği, 17-tap bokeh, SSIM `0.9537` / PSNR `31.07 dB`, A/V `7 ms` | **PASS (Emülatör)** | CI `#46116976481` `ffprobe` + FFmpeg `ssim`/`psnr` + görsel kareler |
| **V4 Gerileme** | 8 zorunlu oran, `360p–1080p`, `24/30/45/60 FPS`, tek iş çoklu format, Pass1+Pass2, 17s koruma, JSON/vault, 360dp UI | **PASS (CI + Emülatör)** | 41/41 JVM testi (`#46116976447`) + 21 çekirdek MP4 + App Flows (`#46116976481`) + UI (`#46116976432`) |
| **İmza & Yükseltme** | Sıkı imza kapısı (`TEST` vs `RELEASE`), `v41 → v42` `apksigner` eşleşmesi & emülatörde gerçek yerinde yükseltme | **PASS (CI + Emülatör)** | `#46116976447` (`v41==v42` SHA-256 eşleşti) & `#46116976481` (`v41→v42` veri korundu) |
| **Final İmza** | **Kalıcı Release İmzalı Final APK (`RAVNEX-Clip-V4.1-RELEASE-FINAL-APK`)** | **BLOCKED (Secret Eksik)** | Depoda `RAVNEX_KEYSTORE_*` sırları henüz tanımlı değil; sıkı kapı gereği yalnızca **`RAVNEX-Clip-V4.1-TEST-APK`** üretildi. |
| **Fiziksel Cihaz** | **POCO X8 Pro üzerinde gerçek kullanıcı kaynak videosu (`4855–4869.mp4` kaynağı), 30–60 dk uzun video, canlı galeri/paylaşım, HW 2K/4K/90/120fps/HEVC** | **BLOCKED (Cihaz & Kaynak Dosya Yok)** | Ortamda fiziksel POCO X8 Pro ve orijinal kaynak video dosyası yok; gerçek telefon testi tamamlanmadan V4.1 kararlı ilan edilmez. |
| **Canlı Bulut API** | **Kullanıcının gerçek Groq/Gemini/NVIDIA/OpenRouter anahtarlarıyla canlı insan sesi Türkçe ASR/LLM** | **BLOCKED (Canlı Anahtar Yok)** | Ortamda canlı kullanıcı anahtarı yok; MockWebServer + `espeak-ng -v tr` ile test edildi. |
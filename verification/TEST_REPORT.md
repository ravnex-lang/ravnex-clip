# RAVNEX Clip V4.2 — Critical Quality Fix & Professional AI Director Doğrulama Raporu (28 Kasım 2026)

## 1. Sürüm, Dal, Koruma ve CI Özeti

- **V4.2 Çalışma Dalı:** `feature/ravnex-clip-v4.2` (`versionName 4.2.0`, `versionCode 42`, `applicationId = com.ravnex.clip`)
- **Doğrulanan V4.2 Kritik Kalite Düzeltmesi Commit'leri:**
  - Kök neden mimari yenileme (Broadcast Tripod Lock, Dead-Zone Sled, gerçek çekim sahne kalibrasyonu, anti-flicker doğrulayıcı, gömülü yazı koruması, gerçek CC-BY A/B CI): `5dbcd13982f21f39044211a81a04c4cb32e7d518`
  - Aynı-oda onaylı konu yer değişimi `STEP_HOLD` kesimi + 480px adım-1 gömülü yazı darbe analizi: `3cbfc48f59378bf176908f70c1fc354af38ab042`
  - Android API 26–36 `HARDWARE` bitmap güvenli kopya & gömülü yazı satır-darbe kalibrasyonu (son uygulama kodu commit'i): `50e4f8ceaae38fa0d8d0e169e35c3434e7639931`
  - Gerçek CC-BY *Tears of Steel* 16:9 `1280×720` CI ölçekleme düzeltmesi: `8f6d5120fc33d0ca46e15701b2548d57b052dad4`
- **Korunan Tüm Önceki Referanslar (Dokunulmadı):**
  - **V1 Kararlı Başlangıç:** `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` (`stable/v1-2e9e4da`, `v1.0.0-baseline-2e9e4da`, `develop`)
  - **V2 Kararlı Yedek:** `26628bda5a7cdcd72677de37cc7dbd338f2bb630` (`stable/v2`, `v2.0.0-baseline-26628bd`, `feature/ravnex-clip-v2`)
  - **V3 Kararlı Referans:** `66f4924ac0af081c41e0f10b30e37d84a999f6f5` (`stable/v3`, `v3.0.0-baseline-66f4924`, `feature/ravnex-clip-v3`)
  - **V4 Kararlı Referans:** `f488ff3cb80857d36e2e26e6918b118dbbfc2348` (`stable/v4`, `v4.0.0-baseline-f488ff3`, `feature/ravnex-clip-v4`)
  - **V4.1 Kararlı Referans:** `553845e7b926490b45aeb8f872950a2993b26a00` (`stable/v4.1`, `v4.1.0-baseline-553845e`, `feature/ravnex-clip-v4.1`; V4.1 TEST APK artifact `15252571509`, süre sonu `2027-02-26T06:31:10Z`).
- **V4.2 Güncel GitHub Actions Koşuları (3/3 İş Akışı, 7/7 İş — Tümü YEŞİL):**
  1. **APK Derleme, 60 JVM Test, Sıkı İmza Kapısı & `v42 → v43` Sertifika Eşleşmesi (`50e4f8c`):** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46186523267`
     - **V4.2 TEST APK (Geçici Test İmzası — Final Release Değil):** `RAVNEX-Clip-V4.2-TEST-APK` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46186523267/artifacts/15279669938` (`RAVNEX-Clip-V4.2-TEST-ONLY.apk`, ZIP `48,332,966` bayt, geçici saklama süresi sonu: `2027-02-26T20:27:51Z`)
       - APK Dosya SHA-256: `2a0f29029f559cb7b78fa1bd001bc259150b3b7669c577f39c1d30200fe258b1`
       - Geçici Test İmza Sertifikası SHA-256: `a6261bfe83074140242994d6b20488c7ffbdc78c2ac9761ab0ef1699d533971f`
     - **V4.2 Debug APK:** `RAVNEX-Clip-V4.2-debug-APK` (`https://github.com/ravnex-lang/ravnex-clip/actions/runs/46186523267/artifacts/15279983713`, `52,584,951` bayt, süre sonu `2027-02-26T20:27:51Z`)
     - **60 JVM Birim Test Sonuçları:** `RAVNEX-Clip-V4.2-unit-test-results` (`https://github.com/ravnex-lang/ravnex-clip/actions/runs/46186523267/artifacts/15279998429`, `60/60 PASS`, `0` fail, `0` skip)
     - **Sıkı İmza Kapısı:** `RAVNEX_KEYSTORE_*` sırları eksik olduğunda `-PravnexStrictReleaseSigning=true` beklenen `RAVNEX_STRICT_RELEASE_SIGNING` hatası ile geçici final dağıtımını engelledi (`v42 → v43` deterministik sertifika eşleşmesi `DETERMINISTIC_2_VERSION_SIGNING_MATCH_VERIFIED_OK`).
  2. **KVM Android Emülatör Tam V4.2 E2E (5 Paralel İş — Tümü YEŞİL — `8f6d512`):** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46187464477`
     - **İş 1 (`real_footage_ab` — GERÇEK CANLI ÇEKİM CC-BY A/B):** `RAVNEX-CLIP-V4.2-RealFootage-AB-Evidence` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46187464477/artifacts/15281440438` (`199.4 MB`, süre sonu `2026-12-28T21:07:56Z`) — 5 gerçek canlı çekim kaynakta V4.1 vs V4.2-Fixed `1080×1920` MP4'ler, 5 yan yana karşılaştırma MP4'ü (`compare_v41_vs_v42_*.mp4`), 5 yüksek çözünürlüklü 3-satırlı görsel levha (`sheet_ab_*.png`), `v42_real_footage_ab.json` ve gerçek gömülü alt yazı koruma MP4/karesi (`frame_burned_text_safe.png`).
     - **İş 2 (`director`):** `RAVNEX-CLIP-V4.2-Director-AB-Evidence` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46187464477/artifacts/15280818390` (`122.9 MB`) — sahne kesimi P=1.0/R=1.0, `±3` kare kesim şeritleri, CFR `24/30/45/60 FPS`, gerçek VFR `15→30 fps`, SAR `4:3` anamorfik MP4, 26 altyazı stili.
     - **İş 3 (`v41_multiscene`):** `RAVNEX-CLIP-V4.2-MultiScene-15MP4-Evidence` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46187464477/artifacts/15281930935` (`186.2 MB`) — 5×3 = 15 çoklu sahne 1080p MP4, `90°` döndürülmüş dikey, özel `960×1200`, 7 V4 Legacy levha.
     - **İş 4 (`formats_psnr`):** `RAVNEX-CLIP-V4.2-Formats-PSNR-Evidence` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46187464477/artifacts/15281003194` (`99.7 MB`) — 8 zorunlu oran, `360p–1080p`, `24/30/45/60 FPS`, `GAMING_FACECAM`, 3-kişili grup `BLUR_BG`, `SPLIT_SCREEN`, FFmpeg `SSIM/PSNR`.
     - **İş 5 (`app_flows_upgrade`):** `RAVNEX-CLIP-V4.2-AppFlow-Upgrade-Evidence` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46187464477/artifacts/15280373441` (`86.2 MB`) — Pass 1 + Pass 2 yeniden üretim, 3-oran toplu iş, podcast split, 17 sn koruma, gerçek `v42 → v43` yerinde yükseltme.
  3. **Android Emülatör Açılış & 360dp V4.2 Arayüz Ekran Görüntüsü (`50e4f8c`):** `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46186523312` (`RAVNEX-CLIP-V4.2-Emulator-Screenshot` → `https://github.com/ravnex-lang/ravnex-clip/actions/runs/46186523312/artifacts/15280166825`).

---

## 2. V4.2 Kritik Kalite Düzeltmesi — Tespit Edilen Kök Nedenler & Yapısal Çözümler

1. **Aşırı Hassas Sahne Kesimi & Yürüme/Pan Sahte Kesimleri (`ShotDetectionEngine.kt`):** Eski V4.2 `sameColorAngleCut` (`score>=12.5, ratio>=1.95`) ve Pass 2 `DISSOLVE` gerçek videolarda kamera panı ve yürüyen oyuncularda sahte sahne bölünmesine, ML Kit/filtre sıfırlamasına ve ani düzen sıçramalarına yol açıyordu. Çözüm: `±12.5%` küresel hareket telafisi (`dx -4..4, dy -2..2`), keskin darbe filtresi (`isSharpImpulse`), gerçek çekimle kalibre edilmiş eşikler ve `!spanIsPan` dissolve koruması.
2. **Sabit Konuşmacıda Sürekli Kamera Titremesi, Kafa Dönüşü Salınımı & Zoom Pompalaması (`SubjectTrackingEngine.kt` + `LayoutDirector.kt`):**
   - Eski `gazeShiftX` baş açısı değiştikçe sabit konuşmacıda kadrajı sağa-sola `%3–4` sallıyordu; `OneEuroFilter1D(0.55, 1.55)` 3 fps'te gürültüyü neredeyse hiç süzmüyordu; ML Kit kutu genişliği titreşimi zoom/kenar pompalaması yaratıyordu.
   - **Yapısal Çözüm:** 2 kademeli çevrimdışı çekim stabilizasyonu: **Tier 1 Broadcast Tripod Lock** (konuşmacı güvenli pencere içinde kaldığında tüm çekimi medyan `(medX, medY, medW, medH)` üzerine tam statik kilitler → **`0.0000` titreşim/kayma**), **Tier 2 Virtual Safe-Zone Dead-Zone Window (`±3.2–6.5%`) + Hız Sınırlı Sakin Takip** (yalnız gerçek yürüme/harekette devreye girer), `1.1 sn` konum-kilitli kapanma toleransı ve onaylı aynı-oda açı yer değişimlerinde (`>= 0.34`) anında `STEP_HOLD` kesim.
3. **`UNCERTAIN_OFFSCREEN` Boş Orta Sıçraması (`LayoutDirector.kt`):** 2 kişili `FACE_TRACK` çekiminde konuşmacı güveni tek kare düştüğünde eski kod kadrajı iki kişi arasındaki boş duvara (`average(left, right)`) savurup iki yüzü birden yarıdan kesiyordu. Kaldırıldı; artık onaylı aktif konuşmacı sabit tutuluyor (grup ortası yalnızca `canFitGroupInSingleCrop == true` ise kullanılır).
4. **Gereksiz `SPLIT_SCREEN` / `BLUR_BG` ve Sahne İçi Titreme (`LayoutDirector.kt` + `SmartCropEngine.kt`):**
   - Sahne içi rejim geçiş eşiği `350 ms` → `>= 1.05 sn` & `>= 3` ardışık kare + 1.2 sn geri-dönüş (passerby) reddine çıkarıldı.
   - Genel `AUTO` modda `SPLIT_SCREEN` yalnızca gerçek simetrik yan yana 2-kişilik oturumlu çekimlerde (`>= 2 sn, duo >= %75, pass >= %82, sizeRatio >= 0.62, sepX >= 0.40, aspect < 0.85`) açılır; tek kişi yakın çekim her zaman tam ekran keskin kalır.
   - `BLUR_BG` son çareye çekildi (`groupRatio >= %46` + `!fitsInOne` + `>= 1.0 sn`), 5./95. yüzdelik sıkı ön plan kutusuyla net alan artırıldı ve render öncesi `validateAndSanitizePlan` `< 1.05 sn` izole blur/split adacıklarını otomatik bastırır.
5. **Kaynak Videodaki Gömülü Altyazıyla Çakışma & Cümle Ortası Klip Sınırları (`MediaInspector.kt`, `SubtitleRenderer.kt`, `SubtitleParser.kt`, `HighlightAnalyzer.kt`):**
   - `MediaInspector.detectExistingBurnedTextZone` (`480px`, `HARDWARE` bitmap güvenli kopya, adım-1 yatay harf-darbe satır analizi) kaynakta alt/üst gömülü yazı tespit ettiğinde `SubtitleLayoutMath.resolveBurnedTextSafeStyle` varsayılan alt altyazıyı otomatik **`Y=%66`** güvenli banda kaydırarak üst üste binmeyi önler.
   - `HighlightSelectionMath.snapProposalToCueBoundaries` arama penceresi `±4.5 sn` yapıldı; `>= 420 ms` konuşma duraklamaları cümle sınırı sayılır, Türkçe bağlaç başlangıcı (`ve/ama/çünkü`) ve havada kalan bitişlerden kaçınılır; çevrimdışı analizde aktif konuşma ortası kesimlere `-20` ceza puanı eklendi.

---

## 3. Gerçek Canlı Çekim (CC-BY Live-Action) A/B Karşılaştırması — V4.1 vs V4.2-Fixed (`#46187464477`)

> **Kaynaklar:** Açık lisanslı gerçek kameralı yapımlar — *Tears of Steel* (Blender Foundation, CC-BY 3.0) ve *Defying the Nazis Panel Discussion HD* (Wikimedia Commons, CC-BY) — Android API 30 emülatörde **gerçek ML Kit Face Detection + gerçek GPU MediaCodec 1080×1920 render** ile V4.1 ve V4.2-Fixed birebir aynı girdi üzerinde yarıştırıldı ve tüm temas levhaları görsel olarak incelendi (`RAVNEX-CLIP-V4.2-RealFootage-AB-Evidence`, Artifact `#15281440438`).

| Gerçek Video (1280×720) | Sürüm | Çekim | Kesim | Gereksiz Hareket | Yatay Yol (`PathX`) | Sabit Titreşim (`JitRMS`) | Yüz Kadrajda (`Face%`) | Split `%` | Blur `%` | Baskın Mod | Görsel İnceleme Özeti |
|---|---|---|---|---|---|---|---|---|---|---|---|
| **`cinema_cuts`** (12s, 3 gerçek kesim + 3 oyuncu + keskin nişancı) | V4.1 | `1` | `0` | `11` | `0.197` | `0.0000` | `100.0%` | `0%` | `63.2%` | `BLUR_BG` | 3 gerçek kesimi kaçırdı, `t=2.64s` sahnesinde gereksiz blurda takılı kaldı |
| **`cinema_cuts`** | **V4.2** | **`4`** | **`3`** | **`0`** | **`0.000`** | **`0.0000`** | **`100.0%`** | **`0%`** | **`54.9%`** | `FACE_TRACK` / `BLUR_BG` | **3/3 gerçek kesim tam karede**, `t=2.64s` ve keskin nişancı tam ekran keskin, yalnızca 3'lü geniş grupta blur, **`0` gereksiz hareket** |
| **`dialogue_bridge`** (12s, 0 kesim, 2 kişi dış mekan ±75° kafa dönüşü) | V4.1 | `1` | `0` | `16` | `0.572` | `0.0000` | `100.0%` | `0%` | `0%` | `FACE_TRACK` | `t=0.72s` ve `t=11.04s`'de kadraj kayarak **her iki oyuncunun yüzünü kenardan kesti** |
| **`dialogue_bridge`** | **V4.2** | **`1`** | **`0`** | **`6`** | **`0.088`** | `0.0143` | **`100.0%`** | **`0%`** | **`0%`** | **`FACE_TRACK`** | **%85 daha az kamera kayması (`0.572→0.088`)**, 0 yanlış kesim, 0 split/blur, tüm karelerde konuşmacı tam ortalı ve kesiksiz |
| **`panel_passerby`** (12s, 0 kesim, kürsü konuşmacı) | V4.1 | `1` | `0` | `11` | `0.142` | `0.0000` | `100.0%` | `0%` | `0%` | `FACE_TRACK` | Sabit konuşmacıda 11 kez sağa-sola gereksiz kayma |
| **`panel_passerby`** | **V4.2** | **`1`** | **`0`** | **`0`** | **`0.000`** | **`0.0000`** | **`100.0%`** | **`0%`** | **`0%`** | **`FACE_TRACK`** | **Broadcast Tripod Lock: `0` hareket, `0.000` kayma, `0.0000` titreşim**, baş-omuz-kürsü tam sabit |
| **`cinema_walking`** (10s, 0 kesim, yürüyen oyuncu + takip kamerası) | V4.1 | `1` | `0` | `18` | `0.346` | `0.0000` | `100.0%` | `0%` | `0%` | `FACE_TRACK` | 18 adım titrek takip; `t=9.2s` 90° tam yan profilde kenara yaklaştı |
| **`cinema_walking`** | **V4.2** | **`1`** | **`0`** | **`6`** | **`0.241`** | `0.0137` | **`100.0%`** | **`0%`** | **`0%`** | **`FACE_TRACK`** | **%67 daha az hareket (`18→6`)**, 0 yanlış kesim; *dürüst kısıt:* `t=9.2s` tam 90° yan profilde ML Kit yüzü kaybettiği için oyuncu sol kenara yaklaşır |
| **`panel_6person`** (16s, 0 kesim, uzak geniş salon 6 kişi — ML Kit `0/50` yüz!) | V4.1 | `1` | `0` | `33` | `1.191` | `0.0000` | — | `0%` | `0%` | `OBJECT_TRACK` | Uzak küçük yüzler (<%4 yükseklik) ML Kit eşiğinin altında -> `OBJECT_TRACK` hareketli kişiyi izledi |
| **`panel_6person`** | **V4.2** | **`1`** | **`0`** | **`34`** | `1.620` | `0.0000` | — | `0%` | `0%` | `OBJECT_TRACK` | *Dürüst kısıt:* Uzak salon çekiminde ML Kit `0/50` yüz algıladığından `OBJECT_TRACK` aktif hareket eden işaret dili tercümanı/konuşmacıya kaydı (`BLUR_BG` açılmadı) |
| **`real_burned_sub_source`** (6s, gömülü alt yazılı gerçek video) | **V4.2** | — | — | — | — | — | — | — | — | `BurnedTextZone.BOTTOM` | **Otomatik `Y=%66` kaydırma görsel doğrulandı (`frame_burned_text_safe.png`)**: yeni Türkçe altyazı gömülü alt yazının üstünde, yüzü kapatmadan sıfır çakışmayla yandı |

- **Yerel JVM Gerçek Video Sahne Kesimi Doğrulaması (`RavnexCoreUnitTest #60`):** `tos_lab_cuts.mp4` (`[1.083, 6.500, 9.167]` — 3/3 tek kare isabet), `real_panel_seated.mp4` (`[14.367]` — 1/1 tek kare isabet), `tos_real_dialogue_25_40.mp4` (`0` FP), `real_panel_multi.mp4` (`0` FP), `tos_action_moving.mp4` (`0` FP) — **%100 Precision / %100 Recall**.

---

## 4. JVM Birim Testleri (`RavnexCoreUnitTest`, 60/60 PASS) & Sentetik Regresyon Matrisi

- **#1–#56:** Tüm V2, V3, V4, V4.1 ve V4.2 AI Director testleri (gerilemesiz **PASS**).
- **#57–#60 (4 Yeni V4.2 Kritik Kalite Düzeltmesi Testi — Tümü PASS):**
  - `#57`: Broadcast Tripod Lock (`0.0000` titreşim/kayma, ±30° kafa dönüşü + 1.0 sn kapanma) + yürüyen oyuncuda ölü-bölge takibi ve kapanma kilidi.
  - `#58`: Kürsü arkasından geçen kişi (passerby) reddi (`0` split, `0` blur), `UNCERTAIN_OFFSCREEN` anında boş ortaya sıçramama, `validateAndSanitizePlan` `< 1.05 sn` izole blur adacığı bastırma + `STEP_HOLD` onarımı.
  - `#59`: Türkçe tam cümle sınır kilitleme (`>= 420 ms` duraklama, `ve/çünkü` koruması), `BurnedTextZone` sınıflandırıcı + otomatik `Y=0.66` kaydırma, `SubtitleParser.sliceForClip` `>= 15 ms` ayrım ve kelime-sınır kelepçesi.
  - `#60`: 5 gerçek CC-BY canlı çekim MP4 üzerinde `ShotDetectorMath` 100% P / 100% R doğrulaması.
- **Tüm V4.2 & V4.1 E2E Regresyon İşleri (`#46187464477` — 5/5 YEŞİL):** `director`, `v41_multiscene` (5×3=15 MP4), `formats_psnr` (8 oran, 360p–1080p, 24/30/45/60 FPS, SSIM/PSNR), `app_flows_upgrade` (Pass 1+2, 3-oran toplu iş, 17s koruma, `v42→v43` yerinde yükseltme), `real_footage_ab` (5 gerçek canlı çekim A/B + gömülü yazı koruması).

---

## 5. Dürüst PASS / FAIL / BLOCKED Durum Matrisi

| Kategori | Özellik / Gereksinim | Durum | Kanıt / Dürüst Açıklama |
|---|---|---|---|
| **Sürüm Koruma** | V1, V2, V3, V4, V4.1 dalları/etiketleri, `com.ravnex.clip` & veri şeması | **PASS** | Hiçbir önceki dal/etiket değiştirilmedi; `v42→v43` emülatörde doğrulandı |
| **Sabit Kadraj & Titreşim** | Broadcast Tripod Lock (`0.000` kayma), ölü bölge, `1.1s` kapanma kilidi, `UNCERTAIN_OFFSCREEN` düzeltmesi | **PASS (Gerçek CC-BY + JVM)** | `panel_passerby`: `0` hareket / `0.000` kayma; `dialogue_bridge`: `%85` daha az kayma, 0 kesik yüz (`#15281440438`) |
| **Sahne Kesimi & PTS-Senkron** | Gerçek çekimde 0 yanlış kesim, sert kesimde `STEP_HOLD` (`0` cross-shot mismatch, CFR/VFR/SAR) | **PASS (Gerçek CC-BY + Emülatör)** | `cinema_cuts` 3/3 tam kesim; sürekli çekimlerde 0 FP; CFR/VFR/SAR 0 mismatch (`#46187464477`) |
| **Split-Screen & Blur Disiplini** | Gereksiz split/blur engelleme, passerby reddi, `<1.05s` anti-flicker doğrulayıcı | **PASS (Gerçek CC-BY + Emülatör)** | 5 gerçek çekimde `0%` gereksiz split; solo çekimlerde `0%` blur; podcast split & blur-kapalı geçişleri PASS |
| **Gömülü Yazı & Altyazı Senkronu** | Kaynaktaki gömülü alt yazıyı algılayıp otomatik `Y=%66` güvenli banda alma, cümle sınırı, çakışmasız zamanlama | **PASS (Gerçek Video + JVM)** | `frame_burned_text_safe.png` görsel doğrulandı (sıfır çakışma); `#59` JVM PASS |
| **Çoklu Format / FPS / Gerileme** | 8 oran, `360p–1080p`, `24/30/45/60 FPS`, 5×3=15 MP4, 26 stil, `v42→v43`, 360dp UI | **PASS (CI + Emülatör)** | `#46186523267` (60/60 JVM), `#46187464477` (5/5 iş), `#46186523312` (360dp UI) |
| **Uzak Küçük Yüzler & 90° Profil** | Geniş salonda `<%4` boylu uzak yüzler (`panel_6person`: `0/50` ML Kit yüzü) ve tam 90° silüet (`cinema_walking t=9.2s`) | **SINIRLI (Bilinen ML Kit Kısıtı)** | Cihaz içi ML Kit Face Detection çok uzak küçük yüzleri ve tam 90° yan silüetleri görmez; bu durumlarda `OBJECT_TRACK` veya son güvenilir konum kilidi devreye girer (tam vücut/kişi algılayıcı eklenmeden tamamen çözülmez). |
| **Final Release İmza** | Kalıcı imzalı `RAVNEX-Clip-V4.2-RELEASE-FINAL-APK` | **BLOCKED (Secret Eksik)** | Depoda `RAVNEX_KEYSTORE_*` sırları yok; yalnızca `RAVNEX-Clip-V4.2-TEST-APK` (`#15279669938`) üretildi. |
| **Fiziksel POCO X8 Pro & Kullanıcı Videoları** | Kullanıcının kendi özel videoları üzerinde gerçek POCO X8 Pro cihaz testi, HW 2K/4K/90/120fps, galeri/paylaşım | **BLOCKED (Fiziksel Cihaz & Özel Videolar Yok)** | Bulut ortamında fiziksel POCO X8 Pro ve kullanıcının reddettiği özel videolar bulunmadığı için gerçek telefon kabulü henüz doğrulanmamıştır. |
| **Canlı Bulut API** | Kullanıcının gerçek Groq/Gemini/NVIDIA/OpenRouter anahtarlarıyla canlı Türkçe ASR/LLM | **BLOCKED (Canlı Anahtar Yok)** | Ortamda canlı kullanıcı API anahtarı yok. |
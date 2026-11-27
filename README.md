# RAVNEX Clip V2 — Bağımsız Android 9:16 Video Üretim Stüdyosu

Reklamsız, filigransız, zorunlu ücretli API veya kişisel bilgisayar sunucusu gerektirmeden Android üzerinde (POCO X8 Pro / Android 8–16, `arm64-v8a` / `armeabi-v7a` / `x86_64`) çalışan bağımsız Kotlin + Jetpack Compose + OpenGL ES 2.0 + MediaCodec video klip, akıllı kadraj, Türkçe altyazı ve SEO yayın stüdyosu.

## Sürüm Koruma ve Geri Dönüş (V1 -> V2)

- **Aktif V2 geliştirme dalı:** `feature/ravnex-clip-v2` (`versionName 2.0.0`, `versionCode 20`, paket kimliği `com.ravnex.clip` korunmuştur).
- **Korunan V1 kararlı başlangıç sürümü:** Commit `2e9e4da270a8fd6064ba1d75c54fb84f9581e45c` (fiziksel cihazda denenmiş sürüm) ayrı dal **`stable/v1-2e9e4da`** ve etiket **`v1.0.0-baseline-2e9e4da`** ile değiştirilmeden saklanmaktadır (`develop` dalı da korunmuştur).
- **Ayar & Anahtar Uyumluluğu:** V1 şifreli anahtar deposu (`ravnex_clip_keys_v2`) ve tüm anahtar adları korunmuştur.
- **İmza Notu:** GitHub Actions üzerinde kalıcı `RAVNEX_KEYSTORE_BASE64` sırrı tanımlanmadığında her CI koşusu geçici hata ayıklama sertifikası üretir; farklı imzalı bir APK'nın doğrudan üstüne kurulum Android tarafından engellenir (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Kalıcı güncelleme imzası için depo sırlarına `RAVNEX_KEYSTORE_BASE64`, `RAVNEX_KEYSTORE_PASSWORD`, `RAVNEX_KEY_ALIAS`, `RAVNEX_KEY_PASSWORD` eklenebilir; aksi halde kurulumdan önce önemli kliplerinizi Galeriye kaydedin.

## V2 Temel Özellikler

1. **Otomatik Pro Modu + Gelişmiş Ayarlar:** Varsayılan tek dokunuşlu akış (Kaynak + Hedef Platform + Klip Adedi + Süre -> 1080p 9:16 MP4 + Altyazı + Kapak JPG + SEO Paketi) ve genişletilebilir Gelişmiş Ayarlar.
2. **İzole İş Yönetimi & Tekrar Üretim Koruması:**
   - Her üretim benzersiz `jobId` (`files/ravnex_jobs/<jobId>/`) alır; önceki üretimler ve klipler silinmez.
   - Aynı videodan tekrar klip üretirken **"Önceki Klipleri Hariç Tut"** seçeneğiyle farklı zaman aralıkları seçilir.
   - Kısa veya daha önce dışa aktarılmış çıktı dosyası yanlışlıkla kaynak seçilirse açık uyarı ve onay penceresi gösterilir.
   - Kaynak video değiştiğinde eski transkript anında geçersiz kılınır; iptal veya kesinti sonrası kontrol noktasından devam edilebilir.
3. **Tüm Videoyu Kapsayan Akıllı Klip Seçimi:**
   - 24.000 karakter kesmesi kaldırıldı; uzun videolar örtüşen pencerelere (`HighlightSelectionMath.partitionFullTranscript`) bölünerek baştan sona analiz edilir.
   - 10–60 sn, 30–60 sn ve opsiyonel 60–120 sn aralıklarında içeriğe göre değişken doğal süreler seçilir (tüm klipler 60 sn'ye sabitlenmez).
   - Yerel ses+sahne analizi her zaman açıkça **"Cihaz İçi Ses+Sahne Analizi (AI Değil)"** olarak etiketlenir.
4. **Profesyonel Türkçe Altyazı Motoru (14 Modern Hazır Stil + Özel Stil Kaydı):**
   - 6 dakikalık kompakt ses parçaları, kaynak parmak izli kontrol noktası ve parça başına tekrar deneme (`AsrPipeline`). Boş veya hatalı ASR sessizce başarı sayılmaz.
   - Gerçek `Paint.measureText` piksel genişliğiyle satır kırma (erken karakter kırması yok), varsayılan en fazla 2 satır, her satırda bağımsız yatay ortalama (`x = (canvasW - lineWidth) / 2`) ve çakışmasız zaman damgası (`enforceNonOverlapping`).
   - 14 hazır stil, 6 yazı tipi, renk/vurgu/kenarlık/gölge/kutu saydamlığı/satır aralığı/ince konum/karaoke pop/çift dil çeviri, SRT içe/dışa aktarma ve birebir WYSIWYG önizleme.
5. **Akıllı Kadraj V2 (8 Mod):** ML Kit yüz + dudak konturuyla (`CONTOUR_MODE_ALL`) aktif konuşmacı algılama; sahneye göre otomatik **Konuşmacı Takibi**, **Bölünmüş Ekran** (üst-alt çift konuşmacı), **Oyun + Yüz Kamerası**, **Ana Nesne/Hareket**, **Tam Görüntü**, **Bulanık Arka Plan** ve **Manuel (X/Y/Zoom)**.
6. **Görüntü & Ses Kalitesi:** 1080×1920 9:16 H.264/AAC MP4 (24/30/45/60 FPS zorunlu; opsiyonel 2K/4K ve 90/120 FPS canlı donanım denetimli), 4 kalite profili (`Kaynak Kaliteyi Koru`, `Dengeli`, `Yüksek`, `Maksimum`), yumuşak PCM tepe sınırlayıcı (ses patlamalarını azaltır) ve dışa aktarım sonrası siyah/bozuk kare sağlık kontrolü.
7. **Sıfır Ek Maliyet / Ücretsiz Mod AI Yönetişimi:**
   - Varsayılan **Ücretsiz Mod AÇIK**: OpenAI, Claude, DeepSeek ve Moonshot gibi ücretli API'ler açık izin olmadan çağrılmaz.
   - OpenRouter canlı kataloğu yalnızca `pricing.prompt == 0 && pricing.completion == 0` / `:free` / `openrouter/free` modelleriyle filtrelenir.
   - Ayrı 4 aşamalı gerçek bağlantı testi (**1. Anahtar · 2. Canlı Katalog · 3. Gerçek Sohbet · 4. Gerçek WAV ASR**); HTTP 402/429/400/401/404 asla yeşil gösterilmez.
   - Canlı AI kullanım ve maliyet denetim kaydı + manuel tüketici abonelik köprüsü (**Google AI Pro, ChatGPT Plus, Claude Pro, Google Flow**).
8. **Harici Video Editörleri, SEO Yayın Paketi, Kapak JPG & Sosyal Paylaşım Merkezi:**
   - **CapCut** ve **Alight Motion** için `MediaStore` + `PackageManager.queryIntentActivities` + `ClipData` + `grantUriPermission` kontrollü aktarım; doğrudan Intent desteklemeyen sürümlerde videoyu `Movies/RAVNEX Clip` klasörüne kaydedip dürüst yönlendirme verir.
   - Otomatik **SEO Yayın Paketi** (platform başlığı + 3 alternatif, açıklama, hashtagler, YouTube etiketleri, kanca ve açıkça `tahmini` etiketli tutma analizi) + düzenlenebilir en net **9:16 Kapak JPG** (`CoverFrameExtractor`).
   - **YouTube Shorts, TikTok, Instagram Reels, Facebook Reels, X** için 2026 resmi API şartlarının şeffaf açıklaması, tek dokunuş **Paylaşım Paketi** ve onaylı opsiyonel **YouTube Data API v3** yükleme.

## Kurulum (POCO X8 Pro / Android 8–16)

1. GitHub Actions → **Build RAVNEX Clip APK** (`feature/ravnex-clip-v2` dalı) son yeşil çalıştırmasından **`RAVNEX-Clip-V2-release-APK`** (`app-release.apk`) dosyasını indirin (90 gün saklanır).
2. Bilinmeyen kaynak kurulum izniyle APK'yı yükleyin.
3. İsteğe bağlı olarak **Hesaplar** sekmesinden ücretsiz **Gemini**, **Groq**, **NVIDIA** anahtarlarınızı veya **OpenRouter OAuth** girişinizi ekleyin ve **"4 Aşamalı Test"** ile doğrulayın.

## Doğrulama ve Dürüst Sınırlamalar

Tüm gerçek Android emülatör MP4, `ffprobe`, ekran görüntüsü, birim testi ve PASS/FAIL/BLOCKED kanıtları [`verification/TEST_REPORT.md`](verification/TEST_REPORT.md) dosyasında belgelenmiştir.
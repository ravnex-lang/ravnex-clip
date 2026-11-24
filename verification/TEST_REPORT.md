# RAVNEX CLIP Android doğrulaması — 24 Kasım 2026

**INCOMPLETE.** Model dosyalarını içeren güncel APK ve gerçek Türkçe konuşmadan
başlayan tam AI üretim zinciri bu oturumda doğrulanamadı.

| Kontrol | Sonuç | Ölçülen kapsam ve kanıt |
| --- | --- | --- |
| Android derleme, imza ve açılış | PASS | SDK 36 ile uygulama ve test APK'ları derlendi. Yerel test APK'sı imza ve 16 KB hizalama kontrolünden geçti, Android 10 x86_64 emülatörüne kuruldu. |
| Galeri ve kaynak önizleme | PASS | Cihaz testi 1/1. 60,14 saniyelik sesli MP4 seçildi, kaynak bilgisi ekranda gösterildi, dosya boyutu okundu ve Media3 önizlemesi açıldı. |
| Doğrudan HTTPS video | BLOCKED | Emülatör `raw.githubusercontent.com` adını çözümleyemedi. Uygulama kullanıcıya Türkçe hata mesajı gösterdi. |
| 10 saniyelik klip dışa aktarma | PASS | Kodlayıcı üç adet 10 saniyelik test klibi üretti. |
| 15–120 saniye ve üzeri klipler | BLOCKED | Bu sürelerdeki AI seçimi ve dışa aktarma kapasitesi ölçülmedi. |
| 5 dakikalık ses çözme ve iptal | PASS | Cihaz testi 1/1. Tekrarlanarak 300,009 saniyeye uzatılan 25,53 MB MP4'ün sesi 112,46 saniyede çözüldü. 13 PCM penceresi gözlendi, en büyük pencere 26 saniyeydi ve örneklenen en yüksek işlem belleği 65.747 KiB PSS oldu. İlk pencereden sonra iptal edilen ikinci okumada kod çözücü kapandı. |
| 30 dakikalık ses çözme | FAIL | 153,16 MB tekrarlı kaynakla ilk deneme, hızlandırmasız emülatörün 510 saniyelik test sınırında durdu. Biçim sorgularının azaltılmasından sonra 5 dakikalık test tamamlandı. |
| 9:16 H.264/AAC, gerçek 24 ve 30 FPS | PASS | İki 198×352 / 24 FPS ve bir 144×256 / 30 FPS çıktı FFprobe ile ölçüldü. FFmpeg üç dosyayı baştan sona hatasız çözdü. |
| Ses ve video zaman çizelgesi | PASS | Üç çıktının ses izi okundu. Kaynakla karşılaştırılan toplam 15 ses penceresinde AAC zaman damgası hesaba katıldığında fark 1 ms'nin altında kaldı. Türkçe altyazı senkronu ayrıca doğrulama gerektiriyor. |
| 1080p, 2K, 4K ve 45–120 FPS | BLOCKED | Yetersiz kaynak için 4K/120 FPS reddi doğrulandı. Yüksek profillerde gerçek MP4 ve POCO cihaz ölçümü alınamadı. |
| MP4 kaydetme, indirme, paylaşım menüsü ve ZIP | PASS | Cihaz testi 1/1. MP4 önizlendi ve galeriye yazıldı. Android paylaşım menüsü açıldı. Tek MP4 ve iki MP4 içeren ZIP, İndirilenler klasörüne kaydedildi. ZIP içeriği ve tek dosya SHA-256 ile orijinal çıktılarla karşılaştırıldı. |
| Klip tekrar filtresi, altyazı düzenleme ve yarım kalan üretim | PASS | Beş Android birim testi geçti. Süre ve klip sayısı sınırına göre yalnızca yarım kalan otomatik kliplerin seçildiği sınandı. Tam AI akışında yeniden başlatma ayrıca doğrulanmalı. |
| Model indirme regresyonları | PASS | Kontrollü model indirme testleri 3/3. APK'dan çıkarılan model için SHA-256 kontrolü ve yanlış önbellek kopyasının yenilenmesi eklendi. |
| Paketli modellerin Android'de yüklenmesi | BLOCKED | Gerçek model dosyasının ilk açılışı ve doğrulanmış model önbelleğiyle tekrar açılış denenemedi. |
| Gerçek Türkçe ASR, AI klip seçimi, hareketli yüz kadrajı ve gömülü altyazı | BLOCKED | Çalışan ortam, resmî Hugging Face metadata adresini ve Türkçe test veri adreslerini HTTP 403 ile reddetti. Bu özelliklere ait çıktı kanıtı üretilmedi. |
| Son GitHub Actions APK ve POCO X8 Pro | BLOCKED | GitHub API 403 döndürdü. [45278008740 koşusunun](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45278008740) modelleri ve imzası doğrulanamadı. Fiziksel POCO cihazı bağlı değildi. |
| Ayrı FastAPI/FFmpeg backend | PASS | Mevcut entegrasyon testleri 10/10 geçti. |

Yazılım emülasyonunda test edilen iki 24 FPS MP4, Blender Foundation'ın
Big Buck Bunny (CC BY 3.0) filminden Android kodlayıcısıyla üretildi.
Android'in İndirilenler klasöründen alınan ZIP'in SHA-256 değeri
`7fba09af427e2d44dcb5d03f2ea8ba39e9627b4f8948f6db708efb3aebca3f79`.
ZIP testi, ilk dosya seçicisi denemesinin ardından doğrudan MediaStore
kaydıyla tekrar çalıştırıldı. Her iki MP4, arşivde yeniden doğrulandı.

Kullanılan emülatörde KVM yoktu. Telefon termal sınırları ve AI modelinin
uzun videodaki süresi için bu ölçümlerden sonuç çıkarılmaz.

- [PR #5 kontrol sayfası](https://github.com/ravnex-lang/ravnex-clip/pull/5/checks)
- [APK iş akışı](https://github.com/ravnex-lang/ravnex-clip/actions/workflows/android-apk.yml)
- [Android MP4 test iş akışı](https://github.com/ravnex-lang/ravnex-clip/actions/workflows/android-local-video.yml)

---

## Önceki doğrulamalar

# RAVNEX CLIP Android doğrulaması — 23 Kasım 2026

**INCOMPLETE.** Modelleri içeren dağıtım APK'sı ve Android'de baştan sona üretilmiş
AI MP4 bu oturumda doğrulanamadı. Android dışa aktarma motoru, gerçek bir kaynak videoyla ayrıca doğrulandı.

| Kontrol | Sonuç | Kanıt |
| --- | --- | --- |
| Android uygulama ve test derlemesi | PASS | JDK 17, Gradle 8.11.1, SDK 36 ile `assembleDebug` ve `assembleDebugAndroidTest` tamamlandı. |
| APK imzası ve 16 KB paket hizalaması | PASS | `apksigner verify` ve `zipalign -c -P 16 4` yerel debug paketi için geçti. |
| Mobil ekranın açılması | PASS | Modelleri içermeyen debug APK, yazılım emülasyonuyla Android 10 x86_64 üzerinde kuruldu ve Türkçe stüdyo ekranı açıldı. |
| Galeri içe aktarma ve kaynak önizleme | PASS | Android cihaz testi 1/1 geçti. Galeri seçicisinden 60,14 sn, 640×360, yaklaşık 24 FPS ve ses izli MP4 alındı. Media3 önizlemesi çalıştı ve kaynak için 4K/120 FPS reddi doğrulandı. |
| HTTPS MP4 içe aktarma | BLOCKED | Emülatördeki cihaz testi `raw.githubusercontent.com` için DNS çözümleme hatasıyla durdu. Aynı 60 saniyelik MP4 bulut ana makinesinden indirildi ve galeri akışında kullanıldı. |
| Model indirme ve bütünlük denetimi | PASS | Üç kontrollü regresyon testi geçti. Süresi dolmuş indirme adresi yenilendi, doğrulanmış önbellek ağsız kullanıldı ve yanlış hash taşıyan yansı dosyası reddedildi. |
| Soğuk önbellekle model hazırlama | BLOCKED | Çalışan bulut ortamı resmî Hugging Face metadata isteğini 403 ile reddetti. Gerekli model manifestleri oluşmadığı için dağıtım APK'sı kapısı açılmadı. |
| Klip tekrar filtresi ve altyazı düzenleme | PASS | Üç Android birim testi geçti. Kapsam, yinelenen seçimler, sessizlikte aday üretilmemesi ve metin düzeltmesinde kelime zamanlarıydı. |
| Mevcut özel backend | PASS | `pytest -q backend/tests` ile 10 test geçti. |
| Türkçe ASR, gömülü altyazı ve hareketli kadraj | BLOCKED | Model erişimi HTTP 403 döndürdü. Türkçe insan sesi benchmark'ı da kaynak indirme aşamasında 403 ile durdu. |
| Android MP4 kodlayıcısı | PASS | Android 10 cihaz testi 1/1 geçti. Big Buck Bunny kaynağının 1–11. saniyeleri, görüntüleme boyutu 198×352 olan 24 FPS H.264/AAC MP4 olarak dışa aktarıldı. FFmpeg dosyanın tamamını hatasız çözdü. AAC zaman damgası hesaba katıldığında ölçülen altı ses aralığındaki en büyük kayma 5,43 ms idi. |
| 1080p, 2K, 4K ve yüksek FPS | BLOCKED | Bu profillerle Android otomatik üretimi ve fiziksel cihaz ölçümü alınamadı. |
| MP4 kaydetme, indirme ve toplu ZIP | BLOCKED | Tam Android üretim akışı APK'ya modeller dahil edilerek henüz koşulmadı. |
| Dağıtım APK'sı ve GitHub Actions | BLOCKED | Yerel paketleme kontrolü eksik Whisper modeliyle dağıtımı durdurdu. GitHub Actions API erişimi 403 döndürdü. |

İlk MP4 kodlayıcı testi, kod çözücü açılırken Media3'ün 25 saniyelik örnek
zaman aşımına takıldı. 90 saniyelik sınırlı beklemeyle tekrar koşulan test
çıktıyı üretti. Örnek video, Blender Foundation'ın Big Buck Bunny (CC BY 3.0)
filminin MediaElement test kaynağından üretildi. Çıktı SHA-256 değeri
`f635724ae7ee09d8c80697e571eb70277310ccf227dbd8749bc059f9677563d9`.

Actions iş akışı sözdizimi `actionlint` ile doğrulandı. APK yüklemesi, imza
ve paket içindeki model hash'leri doğrulandıktan ve aynı APK cihaz
testinden geçtikten sonra açılır. Koşuların sonuçlarını okumak için gereken
GitHub API isteği bu ortamda 403 döndürdü. Başarılı koşunun artefakt adı
`RAVNEX-CLIP-Native-Android-APK` ve içindeki kurulum dosyası `app-debug.apk`.

- [APK iş akışı](https://github.com/ravnex-lang/ravnex-clip/actions/workflows/android-apk.yml)
- [Android MP4 test iş akışı](https://github.com/ravnex-lang/ravnex-clip/actions/workflows/android-local-video.yml)

---

## Önceki sürümün raporu

# RAVNEX CLIP — Doğrulama raporu, 23 Kasım 2026

## Kontrol edilen kaynak

- Native Android: Java + Media3 Transformer 1.11.1, Android compileSdk 36, debug APK versionCode 3, versionName 0.3.0.
- Self-hosted Python FastAPI/FFmpeg/faster-whisper video motoru.
- Native app has **two separate modes**: (a) offline local time-distributed 9:16 H264/AAC MP4 clips using phone codecs without any server; (b) richer server-powered ASR/face-motion heuristic selection/captioning requiring a reachable running server.

## Doğrulananlar

- GitHub Actions native Android APK compile **success** on commit `dcc854ed42b8fcba0fcd79a649ecedc2094cc749`; run [#45128762270](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45128762270); APK ~4.6 MB, with compiled Media3 native transformation dependencies.
- Previous native app emulator UI boot passed; latest app UI emulator smoke [#45128762235](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45128762235) **success**.
- Backend Python/FFmpeg integration tests locally `8/8 passed` on 23 November, including 1080x1920 H.264, AAC audio sync, Unicode/ASS caption rendering, upload, ZIP, API auth, caption correction, and synthetic motion-based crop track.
- Real speech Turkish ASR: one human voice 8 reference words, 2 errors, WER 25% with faster-whisper small. This is inadequate for guaranteeing user-specified quality on diverse speech.

## Not yet proven to meet acceptance

- Android **offline** MP4 encoding from actual device source through Media3 Transformer: dedicated Android emulator video+audio test at [#45128762307](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45128762307). Consult current run status, not merely successful compilation. An Android emulator is not a physical POCO device.
- Automatic meaningful highlight selection in offline mode (offline uses time-distributed segments, not AI).
- Offline Turkish speech recognition, burned subtitles and dynamic face tracking: **not implemented**. These features require the separate backend.
- No hosted, always-on private video processing server was provisioned; `backend/compose.yaml` is a self-host installation recipe, not a deployment.
- Speech accuracy on many Turkish voices/music environments, 2K/4K 90/120 FPS across devices, 30+ minute end-to-end stress testing, natural speaker transitions, social network URL downloads, secure internet tunnel, YouTube limitations.
- Long-term job persistence, retries, concurrent users, storage cleanup and independent Android physical hardware tests.

## Failure policy

A successful APK compilation means installable code, **not** a ready end-to-end AI product. Hardware encoder errors (unsupported 4K, frame rate) must be surfaced rather than masked. Input FPS limitations and upscaling do not create true detail.

No paid subscription or public publication has been initiated.
# RAVNEX CLIP

RAVNEX CLIP'in cihaz içi üretim akışı, Türkçe videolardan 9:16 klipler
üretmek için Whisper, çok dilli E5 ve MediaPipe kullanır. Doğrulanan dağıtım
paketi bu modelleri APK içinde taşır. Telefon akışı için ücretli hizmet veya
API anahtarı gerekmez. Güncel sürüm durumuna [test raporundan](verification/TEST_REPORT.md) ulaşılabilir.

## APK ve kullanım

GitHub Actions'ta **RAVNEX CLIP Native Android APK** koşusunun
`RAVNEX-CLIP-Native-Android-APK` artefaktını indirip `app-debug.apk` dosyasını açın.
İş akışı, aynı APK ile Android dışa aktarma testleri geçince paketi yayımlar.
Bu özel APK'yı indirmek için depo erişimi gerekir. GitHub Actions debug imzası
önceki APK ile eşleşmiyorsa Android, uygulama üzerine kuruluma izin vermeyebilir.
Proje ve uygulama verileriniz için eski kurulumu koruyun.

1. Galeriden video veya hakkınız olan, herkese erişilebilir doğrudan HTTPS MP4
   bağlantısı seçin. YouTube sayfası gibi bağlantılar telefon modunda açılmaz.
2. Süre, klip sayısı, çözünürlük ve FPS seçin. Kaynak 9:16 kadrajda istenen
   piksel sayısına ve kare hızına yetmelidir. Örneğin 1920×1080 yatay kayıt,
   kırpıldıktan sonra 1080×1920 yerel piksel sağlayamaz. Bu tür kaynaklar için
   **Kaynak boyutu** seçeneği, ölçek büyütmeden 9:16 çıktı boyutu hesaplar.
   Boyut desteği ayrıca telefonun H.264 kodlayıcısına bağlıdır.
3. **Telefonda otomatik klip üret** ile konuşma analizi, farklı kliplerin
   seçimi, hareketli kadraj ve gömülü altyazı aşamalarını başlatın.
   Yeterli farklı bölüm bulunmadığında sonuç adedi düşer.
4. MP4'ü oynatın, Galeri'ye kaydedin veya klipleri ZIP olarak indirin.
   Altyazı, kadraj veya süre düzenlemesinden sonra **Yeniden dışa aktar** ile
   güncel MP4 oluşturun. Android 10 ve üzeri, indirilen MP4 ve ZIP dosyalarını
   İndirilenler klasörüne kaydeder.

Konuşma analizi için ses izi ve 10 saniye ile 90 dakika arasında bir kaynak gerekir. Bağlantı
indirme sınırı 6 GB ve ayrılabilir telefon depolamasıdır. Bunlar güvenlik
sınırlarıdır. Cihaz başına doğrulanmış azami video boyutu ve işlem süresi
test raporundan kontrol edilmelidir.

## Geliştirme ve doğrulama

Android SDK 36, Build Tools 35.0.0, NDK 27.3.13750724, CMake 3.22.1,
JDK 17 ve Gradle 8.11.1 kullanılır. Model boyutları nedeniyle ilk derleme
birkaç yüz MB indirir. `prepare-offline.sh` model dosyalarını ve sürüm
bilgilerini hazırlar. Resmî sürüm bilgileri ve hash'ler derleme önbelleğinde
saklanır. Önbellekteki dosyalar doğrulamadan geçerse derleme tekrar ağ
isteği yapmadan devam eder. APK'nın içindeki model baytları ve dosya
imzası da yüklemeden önce doğrulanır.

```sh
cd native-android
bash prepare-offline.sh
gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest -PrequireOfflineAssets
```

**RAVNEX CLIP Android Offline MP4 Test** akışı, emülatörde galeri seçiciyi,
Türkçe insan sesi ve hareketli görüntüyle klip üretimini, önizlemeyi,
kaydetmeyi ve HTTPS içe aktarmayı çalıştırır. MP4'ün çözünürlüğü, FPS'si,
ses izi ve altyazı pikselleri artefaktlarla incelenir. Gerçek konuşan yüz
ve fiziksel cihaz uyumluluğu için ayrıca bu koşullarda test gerekir.
Doğrulama durumu ve ölçülen sonuçlar için [test raporuna](verification/TEST_REPORT.md) bakın.

## İsteğe bağlı mevcut özel sunucu

Requires Linux or macOS/Windows with Python 3.11+, FFmpeg+ffprobe installed and reachable, enough free storage and CPU/RAM for offline Whisper. On some hosts, faster-whisper `small` model can require multiple GB RAM; large models need more. It is not deployed simply by compiling an APK.

```sh
cd backend
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
export RAVNEX_API_KEY='choose-a-long-random-secret'
export RAVNEX_WHISPER_MODEL='small'
uvicorn api:app --host 0.0.0.0 --port 8765
```

Set the address reachable from the phone in the Android server configuration; for LAN, both devices need the same network. Do not expose plaintext HTTP and the API key over untrusted networks. Use TLS for internet-accessible deployments. No payment has been made or hosting provisioned.

### One-command Docker deployment on your own PC/VPS

On a Linux/Docker machine, copy `backend/.env.example` to `backend/.env`, set a strong unique `RAVNEX_API_KEY`, then run from the `backend` directory:

```sh
docker compose --env-file .env up --build -d
```

Server is at `http://<host-LAN-ip>:8765`, accessible from the app when on the same trusted network. For the public internet, put a TLS reverse proxy/tunnel in front of it; **do not expose the API key over HTTP**. Docker is not installed by this APK, and no hosted server has been provisioned.

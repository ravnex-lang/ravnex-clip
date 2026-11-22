# RAVNEX CLIP — teknik doğrulama raporu (23 Kasım 2026)

## Uygulama ve sınırlar

RAVNEX CLIP, mevcut depodaki eski OpenShorts/Capacitor tabanından bağımsız yazılan yerel Android istemcisi (`native-android/`) ve self-hosted video motorundan (`backend/`) oluşur. İstemci, sunucu bağlantısı olmadan AI klip üretemez. Sunucu bu çalışma sırasında bir kullanıcının bilgisayarına, özel ağına veya VPS'ine **kurulmadı**. Bu nedenle **tam sürüm değildir**.

## Doğrulanmış sonuçlar

- Güncel özgün Android APK derlemesi (Java/Android): **başarılı**, [GitHub run #45075890501](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45075890501). APK boyutu 23565 bayt, SHA-256: `d8bd30a4f642b565c2a0e597f1ebb86a745d5713b2f303a7638655210a8fb335`. Gerçek telefon üzerinde kullanılmadı.
- Yerel testler: **8/8 başarılı**, `python -m pytest -q backend/tests/test_engine.py` (backend klasöründe).
- Güncel backend CI: **8/8 başarılı**, [GitHub run #45075890638](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45075890638).
- FFmpeg H.264/AAC MP4 1080×1920, Türkçe Unicode ASS altyazı, ses-video akışı süre farkı <0,18 saniye (sentetik medya örneğinde).
- Video yükleme, güvenli API anahtarı denetimi, MP4/ZIP indirme, altyazı sözcük düzeltmesi sonrası yeniden MP4 kodlama, manuel kadraj.
- Hareketli sentetik özneyle otomatik kırpma konumunun değiştiği test edildi; odak komutları 4 Hz aralıklarla doğrusal ara değer üretiyor. Gerçek insan/çok konuşmacılı video kalitesi doğrulanmadı.
- Dört farklı ASS renk/boyut stili ve üç farklı altyazı konumu için birim testler (altta/ortada/üstte).
- `faster-whisper tiny` testinde eSpeak sentetik Türkçe ses üzerinde başarısız kalite: "Merhaba. Bukiye. Bukiye. Bukiye. Merhaba. Bukiye.". Bu, kullanıma hazır altyazı kalitesi değildir.
- `faster-whisper small` ile gerçek insan tarafından okunmuş tek Türkçe değerlendirme sesinde 8 referans sözcükten 2 kelime düzeyinde hata (**WER %25**). Kaynak: LDC2006S33 halka açık değerlendirme WAV; ses telif hakları sahibindedir. Test raporu [GitHub run #45075344163](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45075344163). Bu tek örnek tüm konuşmalar için başarı garantisi değildir.

## Kalan kritik testler

- Gerçek fiziksel Android cihazda galeriden içe aktarma, Android depolama izni, bağlantı, senkronizasyon, indirme ve uygulama yaşam döngüsü.
- Android emülatöre APK yüklenip açılış ekran görüntüsü alındı. İlk test betiğinin final kontrol komutu shell sözdizimi hatasıyla başarısız oldu (uygulama çökmesi değil). Düzeltme sonrası yeniden testin sonucu ayrıca kontrol edilmeli.
- Birden fazla gerçek Türkçe konuşma kaydında WER/CER, müzik/gürültü ve uzun süreli konuşma testi.
- Birden çok gerçek yüz, hızlı hareket, kamera değişimi ve yatay 16:9 içinde konuşmacı odaklama testi.
- 2K/4K çözünürlükte ve 90/120 FPS kodlama, cihazda oynatma ve gerçek performans/termal/maliyet ölçümü.
- 30+ dakikalık uzun videoda çökme, disk/işlem süresi ve başarısızlık toparlama.
- Kullanıcının erişebildiği kendi sunucusu. Sunucusuz gerçek üretim **mümkün değil**.

## Güvenlik / kısıtlar

- APK debug imzalıdır. Yeni CI debug derlemesi farklı sertifikayla imzalanabilir, mevcut sürümü üstüne kurmak her zaman çalışmayabilir.
- Yerel HTTP sadece güvenilir LAN/VPN üzerinde kullanılmalıdır. Dış erişimde HTTPS veya Tailscale/WireGuard ve güçlü API anahtarı gerekir. Anahtarı sohbete veya herkese açık depoya göndermeyin.
- Bazı YouTube/Vimeo bağlantıları site kısıtları nedeniyle indirilemeyebilir; sadece hak sahipli içerikler içe aktarılmalı.
- 4K düşük çözünürlüklü kaynağın ayrıntısını artırmaz; 120 FPS kaynakta yoksa kare çoğaltma mümkündür.
- Kare takipçisi ön yüz algılayıcı bulunmazsa hareket tabanlı odağa geri döner. Bu kalite garantisi değildir.
- Kalıcı iş kuyruğu, kullanım temizliği, çoklu kullanıcı yetkileri, son kullanıcı uygulama mağazası imzalama/yayınlama bu sürümde yoktur.

## 23 Kasım son değişiklikleri

- Android APK altyazı: kalın, küçük, sarı, kutulu; konum: alt/orta/üst. Süre seçenekleri 10–600 saniye.
- Son iş kimliği telefonda saklanır; uygulama yeniden açılınca durum yeniden sorgulanabilir.
- 4 Hz interpolasyonla daha akıcı kadraj takip komutları.
- Telefon üzerindeki servis bağlantısı ve cihazda uçtan uca uzun gerçek video üretimi hâlâ doğrulanmadı.
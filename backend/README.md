# RAVNEX CLIP — bağımsız yerel video motoru

Bu motor OpenShorts kodunu kullanmaz. Girdi: yerel video veya izinli tek video bağlantısı. Çıktı: ayrı MP4, ASS altyazı görüntüye işlenmiş, ZIP indirme.

## Kurulum (PC / VPS / GPU sunucusu gerekir)

```sh
cd backend
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
# FFmpeg ve ffprobe ayrıca PATH içinde olmalı; libass + libx264 gerekli.
export RAVNEX_API_KEY='uzun-rastgele-kisisel-anahtar'
export RAVNEX_WHISPER_MODEL='small'  # doğruluk için medium/large-v3 değerlendir
export RAVNEX_WHISPER_DEVICE='cpu'   # uygun CTranslate2/CUDA kuruluysa cuda
uvicorn api:app --host 0.0.0.0 --port 8765
```

İlk konuşma tanıma işlemi Whisper modelini indirir; indirme/model erişimi ve işlem süresi cihazın kapasitesine bağlıdır. GPU, depolama, elektrik ve internet ücretsiz/sınırsız değildir. **Sunucuyu doğrudan internete HTTP olarak açmayın**: VPN (Tailscale/WireGuard), HTTPS ve API anahtarı kullanın. Yerel ağ için de anahtar kullanın. Telefon APK'sında sunucu URL'sini ve anahtarını girin. Bu süreçte anahtarı sohbete göndermeyin.

## API

- `GET /health` FFmpeg sağlık testi.
- `POST /jobs/file` `multipart/form-data`: `video` dosyası + `settings` JSON metin.
- `POST /jobs/url` JSON: `url` HTTPS YouTube/Vimeo video bağlantısı ve `settings` nesnesi. Platformların telif/kullanım şartlarını gözetin; indirme her zaman mümkün olmayabilir.
- `GET /jobs/{id}` `queued`, `downloading`, `transcribing`, `rendering`, `ready`, `error` durumları.
- `GET /jobs/{id}/clips/{index}` MP4 dosyası.
- `GET /jobs/{id}/bundle` tüm MP4'leri ZIP olarak indirme.

Tüm iş API'lerinde `X-Api-Key` üstbilgisi kullanılır. Ayarlar `duration=10..600`, `count=1..12`, `resolution=1080p|2K|4K`, `fps=24|30|45|60|90|120`, `caption_style=bold|small|yellow|box`, `caption_position=bottom|middle|top`, isteğe bağlı `focus_x=0..1`. İş sonuçları `RAVNEX_DATA` dizininde tutulur. Güvenli saklama/temizlik/cihaz kapasitesi yönetimi kullanıcıya aittir.

Android uygulamasında son iş kimliği cihazda saklanır; uygulama yeniden açıldığında **Son işlemi yeniden kontrol et** düğmesiyle aynı sunucu çalıştığı sürece durum sorgulanabilir.

## Teknik sınırlamalar

- `faster-whisper` kelime zaman damgaları sunar ama her konuşmacı, müzik ve gürültüde hatasız değildir. ASR modelinin üretim doğruluğu gerçek Türkçe konuşma testleriyle ayrıca doğrulanmalıdır.
- Yüz takibi OpenCV önden yüz algılayıcı + hareket ipucunu kullanır. Yan profil, kalabalık veya sahneye göre kadrajı garantilemez. `focus_x` manuel odak sağlar. Gerçek çift konuşmacı split-screen henüz yoktur.
- Klip seçimi konuşma yoğunluğu ve cümle sonlarıyla çalışan sezgisel algoritmadır, garantili viral skor veya semantik AI değildir.
- Kaynak çözünürlüğü düşükse 4K yalnızca yeniden ölçeklemedir; 90/120 fps kaynakta yoksa tekrar kare üretilebilir.
- İşler tek çalışan kuyrukta sıralanır, yeniden başlatmada RAM'deki iş geçmişi kaybolur; dosyalar diskte kalır. Kamuya açık hizmet için kalıcı kuyruk, dosya silme, kota ve erişim güvenliği gerekir.
- Altyazı metnini uygulama üzerinden sonradan düzenleme ve derlenmiş APK'nın gerçek cihaz testi henüz tamamlanmadıysa bu özellikler tamamlanmış sayılamaz.
# RAVNEX CLIP — özel sürüm / doğrulanabilir ilk katman

Bu katman, OpenShorts (MIT) kaynak kodunu bozmadan kendi web/API/FFmpeg iş akışını ekler. Reklam, filigran, üyelik ve yazılımsal günlük/aylık üretim kotası içermez.

## Çalıştırma

Docker destekleyen PC veya Linux sunucusu gerekir; telefon mobil arayüzü kullanır. CPU + Whisper için 4–8 GB RAM tavsiye edilir.

Depo kökünde, GitHub'a GÖNDERİLMEYEN .env dosyası oluşturun:

~~~dotenv
RAVNEX_CLIP_USERNAME=ravnex
RAVNEX_CLIP_PASSWORD=benzersiz-uzun-bir-sifre
WHISPER_MODEL=base
# Yabancı konuşmalar için opsiyonel:
GEMINI_API_KEY=
~~~

~~~bash
docker compose -f docker-compose.ravnex.yml up --build -d
~~~

Yerel arayüz: http://127.0.0.1:8765. HTTP Basic giriş şifresi ister. Varsayılan port yalnızca localhost dinler. Telefondan erişim için HTTPS ters proxy veya özel VPN (Tailscale gibi) gerekir. TLS olmadan portu açık internete taşımayın.

## İş akışı

- Video yükleyin; aynı kaynağa ait SRT isteğe bağlıdır.
- SRT yoksa Faster-Whisper ile otomatik konuşma tanınır. Model ilk kullanımda indirilebilir.
- İlk sürüm konuşma yoğunluğundan çakışmayan klipler seçer. Bu semantik AI viral an tespiti değildir.
- Yabancı konuşmaların Türkçe altyazısı için Gemini API anahtarı gerekir. Google AI Pro hesabı otomatik ücretsiz API erişimi sağlamaz.
- FFmpeg videoyu merkezden 9:16 kırpar, altyazıyı yakar ve 1080×1920 H.264 MP4 ile ayrı SRT üretir.
- Her MP4 ffprobe ile doğrulanır. Kesim ve SRT düzenlenerek yeniden MP4 üretilebilir.

## Kapsam ve sınırlar

Doğrulanmış: Gerçek video yükleme, Türkçe SRT, otomatik kesim, MP4/SRT indirme, korumalı erişim, düzenleme ve gerçek 1080×1920 MP4 renderı; yerel testte 5/5 test geçti.

Henüz doğrulanmamış: Whisper modelinin indirilmesi ve gerçek konuşma tanıma doğruluğu; canlı Gemini çeviri; yüzü takip eden dinamik kadraj; gerçek uzak sunucuda Android erişimi.

Kaynak ve çıktılar yerel Docker volume'da saklanır. Tek seferde bir CPU render çalışır; günlük/aylık sayısal kota yoktur. Donanım, disk ve harici API sınırları geçerlidir.

## Otomatik test

~~~bash
pip install pytest fastapi uvicorn python-multipart httpx
pytest -q tests/test_ravnex_local.py
~~~

Test, FFmpeg ile sentetik sesli kaynak oluşturur, API'ye yükler, Türkçe SRT'li MP4 çıkarır, 1080×1920/H.264/AAC ffprobe doğrular, sonra kesim ve SRT değiştirerek tekrar render yapar. API anahtarı veya Whisper model indirimi gerekmez.

Kök MIT lisansı ve NOTICE dosyaları korunur. OpenShorts ticari servislerine ya da kapalı kaynak modüllere bağımlılık yoktur.

# RAVNEX Ortak Hesap & Bulut Senkronizasyonu — Mobil Kurulum Rehberi (Kart Gerektirmeyen $0 Supabase Free)

Bu rehber, bilgisayarı olmayan bir kullanıcının **yalnızca telefon tarayıcısı** (POCO X8 Pro / Chrome) üzerinden ücretsiz Supabase projesi açıp RAVNEX Clip V5'i kendi özel bulut hesabına bağlaması için hazırlanmıştır.

> **Önemli Dürüstlük Notu (2026 Ücretsiz Katman Sınırları):**
> - Supabase Free Plan **$0 / kredi kartı gerektirmez**: `500 MB` PostgreSQL veritabanı, `1 GB` özel dosya depolama, `5 GB` aylık egress, `50.000` MAU.
> - **Bilinen kısıtlar:** Proje **7 gün işlem görmezse otomatik duraklatılır** (Supabase panelinden tek tıkla "Restore project" ile geri açılır), yerleşik e-posta gönderici saatte **2 doğrulama/şifre e-postası** ile sınırlıdır (geniş kullanıcı açılımında özel SMTP gerekir), otomatik yedekleme yoktur (yerel şifreli yedekleme RAVNEX Clip içinde her zaman aktiftir).
> - **Video dosyaları asla buluta yüklenmez.** Yalnızca ayar, profil, marka, preset, proje/klip metadatası ve kullanıcı açıkça izin verirse küçük (≤5 MB) özel logo/kapak görselleri senkronize edilir.

---

## Adım 1 — Supabase Projesi Oluştur (Telefon Tarayıcısından)
1. Telefon tarayıcısında `https://supabase.com/dashboard` adresini açın ve GitHub veya e-posta ile giriş yapın.
2. **New project** → Organizasyon seçin → Proje adı örn. `ravnex-ecosystem` → Bölge olarak size en yakın bölgeyi (örn. `eu-central-1` Frankfurt) seçin → Güçlü bir veritabanı şifresi belirleyin (bu şifre **asla** uygulamaya girilmeyecek).
3. Proje hazır olana kadar (~1–2 dakika) bekleyin.

## Adım 2 — Veritabanı Şemasını ve Sıkı RLS Kurallarını Yükle
1. Sol menüden **SQL Editor** → **New query** açın.
2. Bu depodaki `ecosystem/ravnex-account-v1/sql/0001_ravnex_account_and_sync_up.sql` dosyasının içeriğini yapıştırıp **Run** butonuna basın.
3. Yeni bir sorguda `ecosystem/ravnex-account-v1/sql/0002_ravnex_rls_and_private_storage_up.sql` dosyasının içeriğini yapıştırıp **Run** butonuna basın.
4. **Storage** bölümüne gidin → `ravnex-private-assets` kovasının **Private (Özel)** olarak oluşturulduğunu doğrulayın. (Public toggle **KAPALI** olmalıdır.)

## Adım 3 — Authentication & Deep Link Ayarları
1. **Authentication** → **Providers** → **Email** sağlayıcısının açık olduğunu doğrulayın.
2. İsteğe bağlı Google OAuth kullanmak isterseniz **Google** sağlayıcısını açıp Google Cloud OAuth istemci bilgilerini girin.
3. **Authentication** → **URL Configuration** → **Redirect URLs** listesine şu adresi ekleyin:
   ```text
   ravnexclip://oauth/ravnex
   ```
   (Gelecekte eklenecek diğer RAVNEX uygulamaları için: `ravnexedit://oauth/ravnex`, `ravnexkarar://oauth/ravnex`, `ravnextools://oauth/ravnex`).

## Adım 4 — Yalnızca Güvenli Genel Anahtarı Kopyala
1. **Project Settings** → **API** (veya **Data API / API Keys**) sayfasına gidin.
2. Şu iki değeri kopyalayın:
   - **Project URL**: `https://<proje-kodunuz>.supabase.co`
   - **Publishable / anon key**: `sb_publishable_...` veya `anon` JWT anahtarı.
3. **KESİNLİKLE KOPYALAMAYIN:** `service_role` / `secret` anahtarını veya `postgres://` bağlantı adresini **asla** telefon uygulamasına girmeyin. RAVNEX Clip V5 bu tür anahtarları güvenlik gereği otomatik olarak reddeder.

## Adım 5 — RAVNEX Clip V5 İçinden Bağla
1. Uygulamada **Ayarlar → RAVNEX Hesabı & Bulut Senkronizasyonu** (veya **Hesaplar** sekmesindeki RAVNEX kartı) ekranını açın.
2. **Sunucu Yapılandırması** bölümüne **Project URL** ve **Publishable Key** değerlerini yapıştırıp kaydedin.
3. **E-posta ile Kayıt Ol / Giriş Yap** veya **Google ile Giriş (PKCE)** adımıyla oturum açın.
4. İlk kez oturum açtığınızda uygulama, cihazınızdaki misafir verilerinin sayısını gösterir ve **ne yapmak istediğinizi sorar** (hiçbir veriyi sormadan yüklemez veya silmez).
5. **Senkronizasyon** varsayılan olarak kapalı başlar; istediğiniz kapsamları (Ayarlar, Presetler, Marka Profilleri, Proje/Klip Metadatası) tek tek açabilirsiniz.
6. İstediğiniz zaman **Tüm Bulut İşlemlerini Kapat (Master Kill Switch)** ile hem hesap senkronizasyonunu hem bulut AI isteklerini anında durdurabilirsiniz.

## Adım 6 — Geri Alma (Rollback) Gerektiğinde
Veritabanı şemasını temizce geri almak için SQL Editor'de sırasıyla şu dosyaları çalıştırabilirsiniz:
1. `ecosystem/ravnex-account-v1/sql/0002_ravnex_rls_and_private_storage_down.sql`
2. `ecosystem/ravnex-account-v1/sql/0001_ravnex_account_and_sync_down.sql`

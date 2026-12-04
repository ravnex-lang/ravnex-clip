# RAVNEX Clip V4.6.0 — TEST APK Dağıtım Manifesti (4 Aralık 2026)

> **Etiket:** `RAVNEX-Clip-V4.6-TEST.apk` (Kişisel Üretim / Test İmzalı — Nihai ticari dağıtım değildir)

## Paket ve İmza Bilgileri
- **Paket Kimliği:** `com.ravnex.clip`
- **Sürüm:** `versionName = 4.6.0` | `versionCode = 49`
- **Hedef / Derleme SDK:** `minSdk = 26` | `targetSdk = 35` | `compileSdk = 36`
- **ABI:** `arm64-v8a`, `armeabi-v7a`, `x86_64`
- **Kaynak Dal / Commit:** `feature/ravnex-clip-v4.6-antigravity` @ `90ef561f0970cd02b6393fc7d5f1cbb8cfda6e6c`
- **APK Boyutu:** `177,676,766` bayt (`169.45 MiB`)
- **APK SHA-256:** `37ebe7080eb79f4de6bd2f43165b718b50eba42cbaf4ab3e16f9afa0b7e8b308`
- **İmza Sertifikası SHA-256 (v2):** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876`
- **Yerinde Yükseltme (In-Place Upgrade):** Sertifika SHA-256 değeri **V4.5.2 (`67663ad`) ile birebir aynıdır** (`versionCode 48 → 49`). POCO X8 Pro üzerinde yüklü V4.5.2'yi **kaldırmadan doğrudan üzerine kurabilirsiniz** (yine de alışkanlık olarak Ayarlar → Yedekle önerilir).

## Parçalar (≤40 MiB)
- `RAVNEX-Clip-V4.6-TEST.apk.part001`
- `RAVNEX-Clip-V4.6-TEST.apk.part002`
- `RAVNEX-Clip-V4.6-TEST.apk.part003`
- `RAVNEX-Clip-V4.6-TEST.apk.part004`
- `RAVNEX-Clip-V4.6-TEST.apk.part005`
- `SHA256SUMS.txt`

## Termux Tek Komutla Birleştirme ve Doğrulama
5 parçayı aynı klasöre (ör. `/sdcard/Download`) indirdikten sonra Termux'ta çalıştırın:

```bash
cat RAVNEX-Clip-V4.6-TEST.apk.part00{1,2,3,4,5} > RAVNEX-Clip-V4.6-TEST.apk && echo "37ebe7080eb79f4de6bd2f43165b718b50eba42cbaf4ab3e16f9afa0b7e8b308  RAVNEX-Clip-V4.6-TEST.apk" | sha256sum -c -
```

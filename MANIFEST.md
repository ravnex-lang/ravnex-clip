# RAVNEX Clip V4.8.0 — TEST APK Artifact Manifest (6 Aralık 2026)

> **Dürüst Etiket:** Bu dosya **`RAVNEX-Clip-V4.8-TEST.apk`** olarak imzalanmıştır (ticari `RELEASE-FINAL` değildir; depoda kalıcı `RAVNEX_KEYSTORE_*` sırları bulunmamaktadır). İmza sertifikası **V4.5.2, V4.6.0 ve V4.7.0 ile birebir aynıdır** (`d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876`) — POCO X8 Pro üzerinde mevcut sürümü kaldırmadan doğrudan üzerine kurabilirsiniz.

## Kimlik & Doğrulama Bilgileri
- **Kaynak Dalı:** `feature/ravnex-clip-v4.8-antigravity`
- **APK Derleme Kaynak Commit SHA:** `4b59b6fc1149cc780bf0b053b46d5df111cea1e1`
- **Paket:** `com.ravnex.clip` | **Sürüm:** `4.8.0` (`versionCode = 51`)
- **SDK / ABI:** `minSdk = 26` | `targetSdk = 35` | `compileSdk = 36` | `arm64-v8a`, `armeabi-v7a`, `x86_64`
- **Tam APK Boyutu:** `177,758,254` bayt (`169.52 MiB`)
- **Tam APK SHA-256:** `b27dafe5955a9928c8eb2d18297b379baf91bab9d6f9f56649d23267a66b13ab`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` (APK Signature Scheme v2)
- **Gömülü ONNX Modeli (`lr_asd_talkset.onnx`):** `3,367,201` bayt · SHA-256 `3279f26512a10acce439371cce6bcca21354c1ca2147a3ffc4ba22cd73f8d86b`
- **Birim Testleri & Lint:** `140/140 PASS (fail=0, err=0, skip=0)`, `assembleDebug`, `assembleRelease`, `lintVitalRelease` PASS.

## Parça Listesi (≤ 40 MiB)
- `RAVNEX-Clip-V4.8-TEST.apk.part001` — `41,943,040` bayt (`40.00 MiB`) · SHA-256: `56aee618656c236edbee4063ff1c38559d82d95e8449af6530bfa927a260db48`
- `RAVNEX-Clip-V4.8-TEST.apk.part002` — `41,943,040` bayt (`40.00 MiB`) · SHA-256: `dcc45b7f18c47054c008b81e05fa872d0c3346e06b5037ab5a4a699d8057d635`
- `RAVNEX-Clip-V4.8-TEST.apk.part003` — `41,943,040` bayt (`40.00 MiB`) · SHA-256: `fe2b6537e660c021f296514495b8dbe2c62b859eeb41e5cdf1b81d314180a4f1`
- `RAVNEX-Clip-V4.8-TEST.apk.part004` — `41,943,040` bayt (`40.00 MiB`) · SHA-256: `0b1cce104c3018179ecb67dad5020d49b5d6cf4f9f3d87c54f130c176c701a35`
- `RAVNEX-Clip-V4.8-TEST.apk.part005` — `9,986,094` bayt (`9.52 MiB`) · SHA-256: `9cc9e795bd85497ff74a7611c7244946b84fb5716915ec623afd10cbcb8f0427`

## Termux / Android Birleştirme ve Doğrulama Komutu
Tüm parçaları aynı klasöre (ör. `/sdcard/Yeni klasör`) indirdikten sonra:
```bash
cd "/sdcard/Yeni klasör" && cat RAVNEX-Clip-V4.8-TEST.apk.part001 RAVNEX-Clip-V4.8-TEST.apk.part002 RAVNEX-Clip-V4.8-TEST.apk.part003 RAVNEX-Clip-V4.8-TEST.apk.part004 RAVNEX-Clip-V4.8-TEST.apk.part005 > RAVNEX-Clip-V4.8-TEST.apk && echo "b27dafe5955a9928c8eb2d18297b379baf91bab9d6f9f56649d23267a66b13ab  RAVNEX-Clip-V4.8-TEST.apk" | sha256sum -c -
```
Çıktı `RAVNEX-Clip-V4.8-TEST.apk: OK` olduğunda APK'ya dokunarak doğrudan kurabilirsiniz.

# RAVNEX Clip V4.9+ (4.9.1 / versionCode 53) — TEST APK Artifact Manifest

> **Dürüst Etiket:** `RAVNEX-Clip-V4.9-PLUS-TEST.apk` (Test imzalı geliştirme derlemesi — fiziksel POCO X8 Pro saha testi bekleniyor; `RELEASE-FINAL` değildir).
> **Yerinde Yükseltme Uyumlu:** V4.5.2, V4.6.0, V4.7.0, V4.8.0 ve V4.9.0 ile **birebir aynı imza sertifikası** (`d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876`) ile imzalanmıştır; mevcut kurulumu kaldırmadan doğrudan üzerine kurabilirsiniz.

## Kimlik & Derleme Kanıtı
- **Uygulama Kimliği:** `com.ravnex.clip`
- **Sürüm:** `versionName = 4.9.1` | `versionCode = 53`
- **SDK / ABI:** `minSdk = 26` | `targetSdk = 35` | `compileSdk = 36` | `arm64-v8a`, `armeabi-v7a`, `x86_64`
- **Kaynak Dal:** `feature/ravnex-clip-v4.9-plus-antigravity`
- **APK Kaynak Commit SHA:** `1ec47e1ff6a7fe927c0a6c015934d35975ccb71d`
- **Tam APK Boyutu:** `178,181,674` bayt (`169.93 MiB`)
- **Tam APK SHA-256:** `44d892c6985ee199076b0774c0b6fefcde314369003ace8a6237e7ab36864ad8`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876`
- **JVM Birim Testleri:** `169/169 PASS (fail=0, err=0, skip=0)` (`152` mevcut V1–V4.9 + `17` yeni V4.9+ testi)
- **Vital Lint & DEX/ONNX:** `lintVitalRelease PASS`, `17/17` V4.9+ DEX sembolü, `lr_asd_talkset.onnx` (`3,367,201 B`) doğrulandı.

## Parça Listesi (≤ 40 MiB)
| Parça | Boyut (Bayt) | SHA-256 |
|---|---|---|
| `RAVNEX-Clip-V4.9-PLUS-TEST.apk.part001` | `39,845,888` | `07eb13b59f767334d81cdf5ffc1b0efd2f0b8686432dfdbaed3e64e2e9746651` |
| `RAVNEX-Clip-V4.9-PLUS-TEST.apk.part002` | `39,845,888` | `7902d3da6e19606312e607023214e3464a3cf80e6e094e57c1500d25c8a4aade` |
| `RAVNEX-Clip-V4.9-PLUS-TEST.apk.part003` | `39,845,888` | `a9f4098bd71f81181acb8860c971d93cafb02afb3990b8a85758af393d6b4bea` |
| `RAVNEX-Clip-V4.9-PLUS-TEST.apk.part004` | `39,845,888` | `bfae52723f92b4de534f0c5a9bdb4fa19f6aa3cdc7df81cd2e5fc34261e46ab8` |
| `RAVNEX-Clip-V4.9-PLUS-TEST.apk.part005` | `18,798,122` | `4e2c4f995d16f13e2db0d0379bce5eb40077eed4af94ed509fa6cf7c5e76a61c` |

## POCO X8 Pro / Termux Birleştirme & Doğrulama Komutu (`/sdcard/Yeni klasör`)

Parçaların tamamını (`part001`–`part005`) ve `SHA256SUMS.txt` dosyasını telefonunuzda `/sdcard/Yeni klasör` klasörüne indirdikten sonra Termux'ta şu tek komutu çalıştırın:

```bash
cd "/sdcard/Yeni klasör" && \
cat RAVNEX-Clip-V4.9-PLUS-TEST.apk.part001 RAVNEX-Clip-V4.9-PLUS-TEST.apk.part002 RAVNEX-Clip-V4.9-PLUS-TEST.apk.part003 RAVNEX-Clip-V4.9-PLUS-TEST.apk.part004 RAVNEX-Clip-V4.9-PLUS-TEST.apk.part005 > RAVNEX-Clip-V4.9-PLUS-TEST.apk && \
sha256sum -c SHA256SUMS.txt && \
ls -lh RAVNEX-Clip-V4.9-PLUS-TEST.apk
```

Beklenen doğrulama çıktısı:
- Tüm satırlar `OK` (`6/6 OK`)
- Tam APK SHA-256: `44d892c6985ee199076b0774c0b6fefcde314369003ace8a6237e7ab36864ad8`
- Ardından Dosyalar uygulamasından `/sdcard/Yeni klasör/RAVNEX-Clip-V4.9-PLUS-TEST.apk` dosyasına dokunup **Güncelle / Yükle** seçeneğini onaylayın.

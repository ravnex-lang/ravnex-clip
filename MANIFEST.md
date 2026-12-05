# RAVNEX Clip V4.7.0 — TEST APK Artifact Manifest (5 Aralık 2026)

> **Dürüst Etiket:** Bu dosya geçici Android Debug/TEST anahtarıyla imzalanmıştır (`RAVNEX-Clip-V4.7-TEST.apk`). Nihai ticari `RELEASE-FINAL` değildir; ancak **V4.5.2 ve V4.6.0 ile birebir aynı sertifikayı (`d8bb97d3...`)** taşıdığı için POCO X8 Pro üzerindeki mevcut V4.5.2 / V4.6.0 kurulumunun üzerine verilerinizi silmeden doğrudan kurulabilir.

## Paket ve İmza Bilgileri
- **Uygulama Kimliği (`applicationId`):** `com.ravnex.clip`
- **Sürüm:** `4.7.0` (`versionCode = 50`)
- **Hedef / Derleme SDK:** `minSdk = 26` | `targetSdk = 35` | `compileSdk = 36`
- **Desteklenen ABI'ler:** `arm64-v8a`, `armeabi-v7a`, `x86_64`
- **Kaynak Dal / Commit:** `feature/ravnex-clip-v4.7-antigravity` @ `8dfed3b4b6dc97043530ce4b992a9c62e7427919`
- **APK Boyutu:** `177,725,486` bayt (`169.49` MiB)
- **APK SHA-256:** `82c440575e597a0e3122bd983bd2b1dc368c40b6d5705d8a23d62cf1af5d0fc7`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(V4.5.2 & V4.6.0 ile birebir aynı)*
- **Birim Test & Lint Durumu:** `127/127 PASS (fail=0, err=0, skip=0)` + `assembleDebug` + `assembleRelease` + `lintVitalRelease` PASS

## Parçalar (`<= 40 MiB`, Toplam 5 Parça)

| Dosya | Boyut | SHA-256 |
|---|---|---|
| `RAVNEX-Clip-V4.7-TEST.apk.part001` | `41,943,040` B | `5a6373e4572fe1c5cbb7c9283e55ce573275b9199c6d2f0a6a1a000951d6877f` |
| `RAVNEX-Clip-V4.7-TEST.apk.part002` | `41,943,040` B | `f034ef55bb55d1f365e319ad870c20e2be061c5490cf3553638c7430d2871252` |
| `RAVNEX-Clip-V4.7-TEST.apk.part003` | `41,943,040` B | `824fa0352d8116159a8afa4f777a7b5c34a496bba1c8c147ee878082079e90c8` |
| `RAVNEX-Clip-V4.7-TEST.apk.part004` | `41,943,040` B | `045c22918cab4fa1914d0111dac467f8db2c8cfdbac4402fb38d9b761722949d` |
| `RAVNEX-Clip-V4.7-TEST.apk.part005` | `9,953,326` B | `ddee002ab108dcddb72f4501022a1d19b6171b358f3d5cf95e29686127bd75f3` |

## Telefon (Termux) veya Linux'ta Birleştirme ve Doğrulama

```bash
cat RAVNEX-Clip-V4.7-TEST.apk.part* > RAVNEX-Clip-V4.7-TEST.apk
sha256sum -c SHA256SUMS.txt
```

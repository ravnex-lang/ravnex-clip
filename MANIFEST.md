# RAVNEX Clip V4.5.2 TEST APK — Artifact Manifest

- **Artifact:** `RAVNEX-Clip-V4.5.2-TEST.apk`
- **Package:** `com.ravnex.clip`
- **Version:** `versionName = 4.5.2`, `versionCode = 48`
- **Target Device:** POCO X8 Pro / Android 16 (`arm64-v8a`, `armeabi-v7a`, `x86_64`)
- **Total Size:** `177,594,842` bytes (`169.37 MiB`)
- **Full APK SHA-256:** `6b01cd9781c54f6daf99f1d48f389e4a69d15c45aab726d11448d813d0810135`
- **Signer #1 Certificate SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` (Android Debug TEST keystore — `IS_PERMANENT_RELEASE_SIGNED = false`)
- **Source Branch:** `feature/ravnex-clip-v4.5.2-antigravity`
- **Source Commit SHA:** `9823b4c`
- **Build Command:** `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintVitalRelease -PravnexVersionCode=48 -PravnexVersionName=4.5.2 --no-daemon`
- **Automated Checks:** `93/93` JVM unit tests PASS (`fail=0, err=0`), `lintVitalRelease` PASS, `apksigner verify` PASS (APK Signature Scheme v2).

## İmza Uyumluluğu Uyarısı (Önemli!)
- Bu APK, yerel TEST anahtarıyla (`d8bb97d3...`) imzalanmıştır (V4.5.0 TEST sertifikasıyla aynıdır, ancak Cline V4.5.1 `0358c852...` sertifikasından FARKLIDIR).
- Telefonunuzda Cline V4.5.1 (`versionCode=47`) yüklüyse Android doğrudan üstüne güncellemeye izin vermez.
- **Körlemesine kaldırma YAPMAYIN!** Önce mevcut RAVNEX Clip içinden **Ayarlar → Yedekle / Dışa Aktar** ile ayar, stil ve geçmiş yedeğinizi alın; ardından V4.5.2 TEST APK'yı kurup yedeği içe aktarın (API anahtarları güvenlik gereği yedeklenmez, yeniden girilir).

## Parçalar (`split -b 40M`)
| Dosya | Bayt | SHA-256 |
|---|---:|---|
| `RAVNEX-Clip-V4.5.2-TEST.apk.part001` | 41943040 | `5fab5f676f6edfd6fc41b4edf13233d6867b0e41a556006ef1142fc2f448de31` |
| `RAVNEX-Clip-V4.5.2-TEST.apk.part002` | 41943040 | `f474fcc3132fe26432b07dd52749d529d0c892123bc09ccb5e33da9dc8c34f74` |
| `RAVNEX-Clip-V4.5.2-TEST.apk.part003` | 41943040 | `38162d98b4c2997a872ab0a499e286686f5860d9ed4483cc3bc912766c4da016` |
| `RAVNEX-Clip-V4.5.2-TEST.apk.part004` | 41943040 | `a654d5ea84f15d0f153664d9585efaad1fd79a5be3e65fcca24b17c42dc4b9d7` |
| `RAVNEX-Clip-V4.5.2-TEST.apk.part005` | 9822682 | `2137e73ded3da6d9eb44fc427e056cf0fcf849dd2c4afd94bbcbaa9f79165f2e` |

## Termux Birleştirme ve Doğrulama Komutu
5 parçayı aynı klasöre indirdikten sonra tek komutla birleştirip SHA-256 doğrulayın:
```bash
cat RAVNEX-Clip-V4.5.2-TEST.apk.part001 RAVNEX-Clip-V4.5.2-TEST.apk.part002 RAVNEX-Clip-V4.5.2-TEST.apk.part003 RAVNEX-Clip-V4.5.2-TEST.apk.part004 RAVNEX-Clip-V4.5.2-TEST.apk.part005 > RAVNEX-Clip-V4.5.2-TEST.apk && echo "6b01cd9781c54f6daf99f1d48f389e4a69d15c45aab726d11448d813d0810135  RAVNEX-Clip-V4.5.2-TEST.apk" | sha256sum -c -
```

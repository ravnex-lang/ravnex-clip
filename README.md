# RAVNEX Clip V4.5.0 — TEST APK Distribution Branch (Orphan)

> **UYARI / NOTICE:** `RAVNEX-Clip-V4.5-TEST-ONLY.apk` geçici test (Android debug/ephemeral) sertifikası ile imzalanmıştır; **nihai kalıcı dağıtım (Final Release) APK'sı değildir**. Kalıcı imzalı `RAVNEX-Clip-V4.5-RELEASE-FINAL.apk` için `scripts/setup_permanent_release_keystore.sh` ile 4 `RAVNEX_KEYSTORE_*` GitHub Secret tanımlanmalıdır.

## Neden bu izole orphan dalda paylaşıldı?
- GitHub Actions depolama kotası (eski V1–V4.2 kanıtları korunarak ~7.78 GB) ve aylık dakika kotası dolduğu için `actions/upload-artifact@v4` adımında yükleme engellendi.
- Eski sürümlere, dallara, APK'lara ve kanıtlara **dokunulmadan** ve `feature/ravnex-clip-v4.5` kaynak kod geçmişini şişirmeden doğrudan indirilebilir APK sunmak amacıyla izole orphan `artifacts/v4.5.0-test` dalı oluşturuldu.

## Paket Bilgileri
- **Paket Kimliği:** `com.ravnex.clip`
- **Sürüm:** `4.5.0` (`versionCode = 45`), `minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`
- **Kaynak Kod Dalı:** `feature/ravnex-clip-v4.5`
- **CI Testleri Doğrulanan Commit:** `428265b75691f4a3921bee784cc812abda0df8d4` (`b0fd6ce4151be191decd3de61a1a7783fc6ae934` ile `native-android/` farkı sıfırdır)
- **Boyut:** `89,613,574` byte (~85.5 MiB)
- **APK SHA-256:** `66b6f3c800c707d38498926b8a23c3945253153ce2ddbf4a5da24ed71acb25e4`
- **Ephemeral Test Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876`

## Doğrulanmış GitHub Actions Test Koşuları (Commit `428265b`)
- **Build + 72/72 JVM Unit Tests + Strict Signing Gate + v45->v46 Cert Match:** https://github.com/ravnex-lang/ravnex-clip/actions/runs/46240496135
- **Android Emulator Launch Smoke Test (0 FATAL EXCEPTION):** https://github.com/ravnex-lang/ravnex-clip/actions/runs/46240496134
- **Android Emulator Full E2E MP4, Real CC-BY A/B, 8-Script Multilingual Subtitles & v45->v46 Upgrade (5/5 suit geçti):** https://github.com/ravnex-lang/ravnex-clip/actions/runs/46240496156

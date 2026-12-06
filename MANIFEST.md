# RAVNEX Clip V4.9+ Completion (4.9.2 · versionCode 54) — TEST APK Artifact

- **Dosya Adı:** `RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk`
- **Sürüm:** `versionName = 4.9.2` · `versionCode = 54` · `applicationId = com.ravnex.clip`
- **Kaynak Dal:** `feature/ravnex-clip-v4.9-plus-completion-antigravity`
- **APK Kaynak Commit:** `ed2de4a530a28d1a8ce3198aa54deec064de4f37`
- **APK Boyutu:** `215673676` bayt (`205.68 MiB`, 6 parça × ≤40 MiB)
- **Tam APK SHA-256:** `f1bb9b9b63e0aa081bb824d23638dc5993ee6a284f69ff7170d25f55007dd908`
- **İmza Sertifikası SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(V4.5.2–V4.9.1 TEST APK'ları ile birebir aynı sertifika — POCO X8 Pro'da doğrudan üzerine kurulabilir!)*
- **Gömülü Yerel Kütüphaneler:** `libravnex_whisper.so` (MIT `whisper.cpp` v1.9.6 JNI — `arm64-v8a`, `armeabi-v7a`, `x86_64`), `libonnxruntime.so` (LR-ASD + Silero VAD v5.1.2 ONNX), `assets/models/lr_asd_talkset.onnx`.

## Termux Tek Komutla Birleştirme ve Doğrulama (`/sdcard/Yeni klasör`)

Tüm 6 parçayı (`part001..part006`) ve `SHA256SUMS.txt` dosyasını telefonunuzda `/sdcard/Yeni klasör` klasörüne indirdikten sonra Termux'ta çalıştırın:

```bash
cd "/sdcard/Yeni klasör" && cat RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk.part* > RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk && sha256sum -c SHA256SUMS.txt
```

Tüm satırlar `: OK` çıktısı verdiğinde dosya yöneticisinden `RAVNEX-Clip-V4.9-PLUS-COMPLETION-TEST.apk` dosyasına dokunarak doğrudan kurabilirsiniz.

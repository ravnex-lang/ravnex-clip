# RAVNEX Clip V4.9.0 — Verified TEST APK Artifact

> **Status:** `TEST APK READY / INCOMPLETE` (built and verified on Linux VM; physical POCO X8 Pro / Android 16 live acceptance pending; signed with existing TEST certificate matching V4.5.2–V4.8.0 for in-place upgrade).
> **Note:** This repository is private; GitHub raw/blob download links require an authenticated GitHub session.

## Build Metadata
- **Package ID:** `com.ravnex.clip`
- **Version:** `versionName = 4.9.0` | `versionCode = 52`
- **SDK:** `minSdk = 26` | `targetSdk = 35` | `compileSdk = 36`
- **Native ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86_64`
- **Source Branch:** `feature/ravnex-clip-v4.9-antigravity`
- **Source Commit SHA:** `021a7b9521161d65e2bdba6c3acf215cb3ee8e20`
- **APK File Name:** `RAVNEX-Clip-V4.9-TEST.apk`
- **APK Size:** `177929210` bytes (`169.69 MiB`)
- **APK SHA-256:** `19680041d10dfd246a55ba77f5271df7bd4707ea0078c537faeec35f2fe18dfa`
- **APK Signature Scheme:** v2 (`apksigner verify` PASS)
- **Signer Certificate SHA-256:** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876` *(Identical to V4.5.2, V4.6.0, V4.7.0, and V4.8.0 — direct in-place upgrade compatible on POCO X8 Pro!)*
- **Adaptive Launcher Icon:** `@mipmap/ic_launcher` / `@mipmap/ic_launcher_round` (background + foreground + Android 13+ monochrome + mdpi..xxxhdpi fallback PNGs)
- **Embedded ONNX Model:** `assets/models/lr_asd_talkset.onnx` (`3,367,201` bytes, SHA-256 `3279f26512a10acce439371cce6bcca21354c1ca2147a3ffc4ba22cd73f8d86b`)

## Split Parts (<= 40 MiB each)
- `RAVNEX-Clip-V4.9-TEST.apk.part001` (41943040 bytes)
- `RAVNEX-Clip-V4.9-TEST.apk.part002` (41943040 bytes)
- `RAVNEX-Clip-V4.9-TEST.apk.part003` (41943040 bytes)
- `RAVNEX-Clip-V4.9-TEST.apk.part004` (41943040 bytes)
- `RAVNEX-Clip-V4.9-TEST.apk.part005` (10157050 bytes)

## Reassembly & Integrity Verification
```bash
cat RAVNEX-Clip-V4.9-TEST.apk.part001 \
    RAVNEX-Clip-V4.9-TEST.apk.part002 \
    RAVNEX-Clip-V4.9-TEST.apk.part003 \
    RAVNEX-Clip-V4.9-TEST.apk.part004 \
    RAVNEX-Clip-V4.9-TEST.apk.part005 > RAVNEX-Clip-V4.9-TEST.apk
sha256sum -c SHA256SUMS.txt
```

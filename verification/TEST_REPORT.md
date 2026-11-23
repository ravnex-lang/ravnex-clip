# RAVNEX CLIP — Doğrulama raporu, 23 Kasım 2026

## Kontrol edilen kaynak

- Native Android: Java + Media3 Transformer 1.11.1, Android compileSdk 36, debug APK versionCode 3, versionName 0.3.0.
- Self-hosted Python FastAPI/FFmpeg/faster-whisper video motoru.
- Native app has **two separate modes**: (a) offline local time-distributed 9:16 H264/AAC MP4 clips using phone codecs without any server; (b) richer server-powered ASR/face-motion heuristic selection/captioning requiring a reachable running server.

## Doğrulananlar

- GitHub Actions native Android APK compile **success** on commit `dcc854ed42b8fcba0fcd79a649ecedc2094cc749`; run [#45128762270](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45128762270); APK ~4.6 MB, with compiled Media3 native transformation dependencies.
- Previous native app emulator UI boot passed; latest app UI emulator smoke [#45128762235](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45128762235) **success**.
- Backend Python/FFmpeg integration tests locally `8/8 passed` on 23 November, including 1080x1920 H.264, AAC audio sync, Unicode/ASS caption rendering, upload, ZIP, API auth, caption correction, and synthetic motion-based crop track.
- Real speech Turkish ASR: one human voice 8 reference words, 2 errors, WER 25% with faster-whisper small. This is inadequate for guaranteeing user-specified quality on diverse speech.

## Not yet proven to meet acceptance

- Android **offline** MP4 encoding from actual device source through Media3 Transformer: dedicated Android emulator video+audio test at [#45128762307](https://github.com/ravnex-lang/ravnex-clip/actions/runs/45128762307). Consult current run status, not merely successful compilation. An Android emulator is not a physical POCO device.
- Automatic meaningful highlight selection in offline mode (offline uses time-distributed segments, not AI).
- Offline Turkish speech recognition, burned subtitles and dynamic face tracking: **not implemented**. These features require the separate backend.
- No hosted, always-on private video processing server was provisioned; `backend/compose.yaml` is a self-host installation recipe, not a deployment.
- Speech accuracy on many Turkish voices/music environments, 2K/4K 90/120 FPS across devices, 30+ minute end-to-end stress testing, natural speaker transitions, social network URL downloads, secure internet tunnel, YouTube limitations.
- Long-term job persistence, retries, concurrent users, storage cleanup and independent Android physical hardware tests.

## Failure policy

A successful APK compilation means installable code, **not** a ready end-to-end AI product. Hardware encoder errors (unsupported 4K, frame rate) must be surfaced rather than masked. Input FPS limitations and upscaling do not create true detail.

No paid subscription or public publication has been initiated.
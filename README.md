# RAVNEX CLIP — Private Android video production

**Android native Java client** with two genuinely different processing modes:

1. **Offline on-device 9:16 MP4 clipping** (Media3 Transformer; no server required). Clips are time-distributed, **NOT** selected by AI. Uses Android hardware/software video codecs, so supported output formats depend on the device. Does not generate captions or track faces. User can save each MP4 or all clips as ZIP.
2. **Private AI-assisted server mode** (FastAPI + FFmpeg + faster-whisper + motion/face framing). Needs an independently reachable running server and `RAVNEX_API_KEY` configured; a compiled APK does not provide cloud processing. Auto-transcription, word-timed embedded subtitles, heuristic sentence-aware segments and tracking run in this separate backend.

## Android APK

Go to GitHub Actions → **RAVNEX CLIP Native Android APK** → latest successful build → artifact `RAVNEX-CLIP-Native-Android-APK` → unzip `app-debug.apk`. This debug APK is intended for private use; it is not a Play Store release. Installing over a differently signed version can require uninstalling the old app.

The `TELEFONDA 9:16 KLİP OLUŞTUR (AI DEĞİL)` button works without an endpoint. Select a gallery video and start processing. On-device processing **does not use the requested fps selector** (it preserves decoder-appropriate timing). Quality is 1080p/2K/4K based on chosen height subject to encoder capability. A high requested resolution may fail and must not be represented as an upscale quality improvement.

## Backend (AI mode)

Requires Linux or macOS/Windows with Python 3.11+, FFmpeg+ffprobe installed and reachable, enough free storage and CPU/RAM for offline Whisper. On some hosts, faster-whisper `small` model can require multiple GB RAM; large models need more. It is not deployed simply by compiling an APK.

```sh
cd backend
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
export RAVNEX_API_KEY='choose-a-long-random-secret'
export RAVNEX_WHISPER_MODEL='small'
uvicorn api:app --host 0.0.0.0 --port 8765
```

Set the address reachable from the phone in the Android server configuration; for LAN, both devices need the same network. Do not expose plaintext HTTP and the API key over untrusted networks. Use TLS for internet-accessible deployments. No payment has been made or hosting provisioned.

### One-command Docker deployment on your own PC/VPS

On a Linux/Docker machine, copy `backend/.env.example` to `backend/.env`, set a strong unique `RAVNEX_API_KEY`, then run from the `backend` directory:

```sh
docker compose --env-file .env up --build -d
```

Server is at `http://<host-LAN-ip>:8765`, accessible from the app when on the same trusted network. For the public internet, put a TLS reverse proxy/tunnel in front of it; **do not expose the API key over HTTP**. Docker is not installed by this APK, and no hosted server has been provisioned.

## Actual verification

- `.github/workflows/native-engine-ci.yml`: backend integration tests with real rendered MP4 and API operations.
- `.github/workflows/asr-human-benchmark.yml`: 1 real human Turkish speech sample; WER 25% on `small` (not a quality guarantee; larger diverse benchmark required).
- `.github/workflows/android-local-video.yml`: Android emulator encodes actual source fixture to portrait MP4 and validates video/audio streams; **consult the workflow run status for evidence**.
- `.github/workflows/android-emulator-smoke.yml`: UI launch screenshot check.
- `verification/TEST_REPORT.md`: limitations.

This project is **not marketed as a completed AI-auto-clip SaaS**: automatic selection is heuristic and model-based quality/face tracking is not validated against a broad dataset. Device codec limits and required self-hosted compute remain.
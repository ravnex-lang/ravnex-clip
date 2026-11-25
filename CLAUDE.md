# CLAUDE.md — RAVNEX CLIP (private Android app)

**Read and execute [docs/RAVNEX_CLIP_SHIP_TASK.md](docs/RAVNEX_CLIP_SHIP_TASK.md) first.**

This repository includes historical OpenShorts code, but the current requested deliverable is RAVNEX CLIP: an installable, genuinely working private Android app for long-video-to-Shorts. Do not use old OpenShorts product assumptions, branding, API key menus, or SaaS features as the default deliverable.

Source of truth:
- `README.md` — current user-facing modes and deployment instructions.
- `verification/TEST_REPORT.md` — prior evidence and caveats (recheck live CI statuses).
- `native-android/` — current native Android Media3 app.
- `backend/` — independent FastAPI, faster-whisper and FFmpeg processor; not deployed automatically by an APK.
- `.github/workflows/` — APK / emulator / backend verification workflows.

**Do the work, run tests, fix errors, and ship verifiable artifacts.** A compiled APK alone does not constitute functioning AI highlight selection, Turkish subtitles or intelligent framing. Do not conceal external server requirements or compute costs. Follow existing licenses, preserve private user data, and avoid paid resources without approval. Avoid changing project identity or starting new unrelated apps.

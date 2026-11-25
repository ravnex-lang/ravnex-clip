# AGENTS.md — RAVNEX CLIP / Codex one-task delivery

You are the implementation agent. The only mission is to complete the EXISTING private RAVNEX CLIP Android application in this repository, not create a prototype, alternative, dashboard, or planning document.

## First read, in order
1. `docs/RAVNEX_CLIP_SHIP_TASK.md` — COMPLETE specification, user acceptance criteria, architecture constraints and mandatory end-to-end tests.
2. `README.md` — existing honest features and installation.
3. `verification/TEST_REPORT.md` — old tests and evidence, REVERIFY.
4. `native-android/`, `backend/`, `.github/workflows/` — actual implementation.

## Strict execution mode
- Inspect code and workflow runs, implement code, execute tests, diagnose failures, fix them, and repeat. No staged proposal, no separate demo, no renamed OpenShorts mockup, no empty screens, no decorative AI claims.
- Reuse existing Java Media3 native clipper and FastAPI/FFmpeg/Whisper backend where useful. Android app must work on a real phone without a PC-operated personal backend for the principal promised experience. If models/compute make the full offline feature set infeasible, report concrete blocker instead of fabricating hosted/unlimited functionality.
- Priority: gallery import → complete meaningful clips → Turkish subtitle recognition and editable synced burned captions → moving subject crop → 9:16 MP4 preview/save/share → stable UI and true capability-checked FPS/resolution settings.
- AI auto highlights must not be time-distributed intervals disguised as intelligent analysis. Remote backend is optional only if honestly deployed and secured with explicitly available resources; no surprise costs, subscriptions, passwords, or fabricated backend.
- Verify advertised 1080p/2K/4K, 24/30/45/60/90/120 fps, 10–120+ sec; unsupported device/source settings need a clear truthful limitation and no fake interpolation/upscaling.
- Correct every failed Android/FFmpeg/API CI build and use actual MP4 input-output evidence. Test subtitles and moving crop on FINAL exported video, Turkish human voice, and honest encoder metadata; verify real device compatibility if device is available.
- Preserve repository privacy, historical code/licensing, user data; do not delete project or request paid infrastructure.
- Commit code (not just docs) with comprehensible messages. Build Android APK through GitHub Actions. Provide accessible artifact and test workflow run URLs. If artifacts expire, produce a downloadable release artifact through authorized means, otherwise give exact Actions build URL.
- Do not stop at initial diagnosis/notes if you can make substantive implementation changes. Do not repeatedly ask questions answered by repo. Do not promise arbitrary completion time or pretend to run after agent session ends.
- Definition of done is the strict PASS/FAIL/BLOCKED checklist in `docs/RAVNEX_CLIP_SHIP_TASK.md`; only call it **FULLY COMPLETE** when every accepted core user journey is E2E-proven. If not, mark **INCOMPLETE** with exact tested features/blockers instead of marketing an unfinished app as final.

## User-facing format (Turkish)
Return one concise final report with: exact APK download/build location, commit SHA, end-to-end MP4 verification evidence, feature PASS/FAIL/BLOCKED table, and any real unavoidable limitations. Avoid filler.

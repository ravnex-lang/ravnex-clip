# RAVNEX CLIP — Engineering delivery contract (2026-11-23)

This is a real implementation assignment. Produce a tested, installable private Android application; do not substitute plans, mockups, or a renamed third-party UI. Work autonomously on the existing private repository, inspect code, implement, run tests, fix failures, commit meaningful changes, and deliver APK artifacts and reproducible evidence. Do not claim full completion unless independently verified. Keep the repository private. Never purchase infrastructure or publish/erase private data without user permission.

## Actual state and entry points
- Android client: `native-android/`, Java + Android Media3 Transformer, built by `.github/workflows/native-engine-ci.yml` and related native workflows.
- Private backend: `backend/`, Python FastAPI + FFmpeg + faster-whisper + OpenCV. `backend/compose.yaml` is a recipe ONLY; no always-on server has been provisioned.
- Existing local mode: time-distributed 9:16 clipping without AI highlights, subtitles, or face tracking. The Android FPS picker does not control local output. DO NOT advertise local mode as AI.
- Existing backend mode: word-timed subtitles, heuristic segments, motion/face-assisted framing, requires a reachable configured server and secret. Accuracy is not adequately validated; one recorded Turkish speech sample had WER 25%.
- Read `README.md` and `verification/TEST_REPORT.md` first, then inspect current source, recent commits, workflow runs and actual Android test results; the report may be stale.
- Other historical OpenShorts directories may exist. Audit before reuse; do not let historical CLAUDE.md/OpenShorts assumptions override this RAVNEX-specific product contract. Preserve relevant OSS licensing/attribution.

## End-user requirement
A single PRIVATE Android app, operated primarily on a POCO Android phone without a personal PC:
1. Select local video from Android gallery, show media metadata; accept supported public/legal video URLs with clear error messages for prohibited or unsupported sources. Do not imply arbitrary YouTube URLs are universally downloadable.
2. Analyze long videos and identify meaningfully complete Shorts/Reels segments; scene transitions, speech boundaries, semantic highlights where feasible; avoid random/time-only segments as the AI final mode.
3. Generate multiple independent vertical 9:16 portrait MP4 clips, optionally ZIP/download all.
4. Auto transcribe Turkish accurately, correctable text, word/phrase-timed subtitles burned into output, smooth display, no repetitive hallucinated nonsense, no cut-off text.
5. Dynamic face/speaker/subject follow framing, stable 9:16 moving crop (not static center crop); sensible fallback for no face and multiple speakers; manual adjustment when automatic framing fails.
6. Requested output 1080p, 2K, 4K; 24/30/45/60/90/120 fps, and clips 10–120 seconds plus longer. Only advertise options actually supported by installed encoder and source; no fake enhancement or synthetic 'true 120 fps'. Provide validation and graceful fallback or explicit rejection where hardware cannot do it. Keep audio/video sync.
7. No per-video SaaS quota/API subscription dependency. Prefer on-device/open-source processing for truly independent local use. A remote AI worker is acceptable only when optional, self-hostable, secured, and its real operational CPU/GPU/storage/network costs are documented. With no available always-on PC/VPS, do not pretend a local APK can provide free limitless remote compute.

## Required engineering approach
- Choose the best architecture after inspecting actual state; may refactor/rewrite parts if tests justify, but reuse working components to save time.
- First make the DEFAULT user journey real: gallery MP4 -> automatic candidate clip(s) -> correctly timed Turkish subtitles -> moving 9:16 crop -> downloadable final MP4 on Android. No paid endpoint shall be silently required.
- For on-device ASR/face tracking, evaluate viable Android offline model/tooling (e.g. whisper.cpp/ONNX with quantized model, device-friendly ML vision), test actual performance/compatibility. If infeasible on target hardware, clearly split honest offline/core mode and explicit optional backend mode. Avoid a fake unified UI that stalls.
- If backend is indispensable, provision only infrastructure the account already authorizes (do not purchase anything), wire environment securely, HTTPS, auth, storage retention and cleanup; run server-to-Android end-to-end test. A GitHub Actions ephemeral runner is NOT a persistent production AI server. Vercel static hosting alone is NOT a GPU video backend.
- Maintain accessible Turkish interface, robust permissions, video progress, cancel/retry, fault visibility, no crashes or silent hangs. Mobile-first.
- Use tests: backend real MP4 and spoken Turkish (multiple voices if possible), caption WER/time alignment, moving talking head reframe, physical Android test if accessible, Android emulator with real H264/AAC source and generated portrait output, long-video memory, codec/resolution/FPS capability rejection, APK install/launch.
- Run/review native build, emulator smoke, offline_mp4, backend integration workflows. On failures: inspect actual logs, fix, rerun; no pretending green build proves a working AI pipeline.
- Fix documentation and remove/relabel irrelevant old OpenShorts branding and nonfunctional tabs without falsely claiming proprietary authorship. Respect OSS licenses.
- Avoid unnecessary new subscriptions, API keys, platform sprawl, and unrelated features. Never ask user to paste passwords or tokens into chat.

## Delivery / strict definition of done
A) downloadable APK artifact accessible via GitHub Actions in this private repo,
B) relevant backend installation/runtime artifacts if needed, explicitly stating where it runs,
C) video artifacts from real end-to-end Android processing, showing subtitles and framing,
D) reproducible tests with pass/fail evidence, GitHub commit SHA/run URLs,
E) known limitations honestly noted, especially 4K/120fps, no-PC constraints and ASR accuracy.
Only say FULLY COMPLETE if all user-visible requirements are verified end-to-end. Otherwise say INCOMPLETE and provide maximum actually working deliverable and exact blockers. Do not report 'thinking', 'code exists', 'CI build green', or 'prompt generated' as the finished product.

## Execution instruction
Start implementation now. Do not stop at writing a plan or ask routine engineering questions. Do not delete branches, project data or repositories. Commit working fixes as you proceed. Keep a short final report in Turkish with actual artifact links, not claims without evidence.

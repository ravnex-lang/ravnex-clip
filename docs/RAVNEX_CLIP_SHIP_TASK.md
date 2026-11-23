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


## Additional explicit user-facing acceptance criteria

These are requirements, not optional future marketing items. Implement and test where technically feasible; if blocked, explicitly report it rather than hiding it.

### Import and project flow
- The app is one cohesive Android product, not a set of unrelated apps, demos or external SaaS dashboards.
- Gallery upload and supported URL import must both have clear UI paths, meaningful progress, errors and user-visible result state; test them separately.
- Preview the source and each generated clip, allowing the user to select, delete, rename, adjust start/end boundaries and re-export clips without repeating the entire upload.
- Support longer input videos subject to realistic on-device RAM/storage/thermal/runtime limits. Report actual maximum tested input length and failure behavior rather than promising infinite input duration.

### Subtitle controls and accuracy
- Default language Turkish; auto recognition must be benchmarked with actual human Turkish voices, including noisy/music-overlaid speech if possible. No duplicated or invented phrases silently passing into final exports.
- Provide at least readable, modern 9:16 subtitle presets with adjustable position, text size and correction/editing, and avoid covering faces or important scene content.
- Word/phrase timing must remain synchronized after cropping, re-timing and clip trim; preview and exported MP4 must agree.
- Explain local vs server transcription limits openly. Never silently switch to an unrelated paid ASR endpoint.

### Framing and output controls
- 9:16 is the core output. Track speaking/moving subject across time with gentle transitions, avoid cutoff faces, jumpy camera and bad crops; provide a manual correction control.
- Expose the explicit FPS options 24, 30, 45, 60, 90 and 120 and resolution 1080p, 2K, 4K, with supported/unsupported statuses for the target device. Verify metadata of the **exported file** rather than treating selector presence as implementation.
- Provide clip durations from 10 to 120 seconds (10/15/30/45/60/90/120 options) and longer if possible. Allow auto-discovered meaningful durations within chosen bounds.
- Preserve original audio without unintended muting or timing shifts; H.264/AAC MP4 is the interoperability baseline. Exports can be saved to Android gallery and shared; multiple MP4s can be downloaded individually and in bulk.
- No fake AI-generated frames/4K detail/fps claims or watermark from unrelated third-party products. Correct codec/quality limitations in UI.

### Release proof and failure transparency
- A user can install the deliverable APK and complete a real gallery-to-final-video workflow on Android without managing a developer console or secret key. If this is not possible for advanced AI mode, the release is **NOT** fully complete even if local time-based clipping works.
- Provide evidence for BOTH actual caption overlay AND dynamic reframing in the exported MP4, not merely screenshots or green build jobs.
- Use a feature-by-feature PASS/FAIL/BLOCKED matrix: gallery ingest, URL ingest, highlight quality, Turkish ASR, subtitle timing, dynamic crop, output resolution/FPS, duration controls, APK install, MP4 save, bulk export, cost/no quota.
- No claim of completely unlimited free AI cloud processing without an actually operating independently funded server. Explain offline limits, processor requirements and hosting fees in plain Turkish.
- Do not promise an arbitrary deadline, autonomous work when no agent is running, or 100% accuracy/hardware compatibility when untested.

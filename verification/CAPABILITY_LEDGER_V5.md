# RAVNEX CLIP V5.0.0 — Capability & Verification Ledger

**Version Target:** `5.0.0` (`versionCode = 55`, `applicationId = com.ravnex.clip`)  
**Branch:** `feature/ravnex-clip-v5-antigravity`  
**Honesty Rule:** Every item distinguishes between **LOCAL_HOST_VERIFIED** (JVM / MockWebServer / PostgreSQL 16 / FFmpeg / NDK), **NOT_PROVISIONED / BLOCKED_EXTERNAL** (no live Supabase instance or user credentials in CI/VM), and **NOT_TESTED_ON_PHYSICAL_DEVICE** (POCO X8 Pro / Android 16 hardware).

| # | Area | Status | Evidence / Blocker |
|---|---|---|---|
| 1 | V1–V4.9.2 Baseline Regression (`186/186` JVM tests, `strings.xml == 74`, Prefs schema 7/9, Backup schema 5) | IN_PROGRESS (Baseline 186/186 PASS) | Verified on base commit `8f2b0c8`; re-verified at final V5 delivery |
| 2 | Shared Backend Architecture Decision (Supabase Free $0 vs Firebase Storage Blaze) | VERIFIED | Web-verified 2026 plans; documented in `MOBILE_SETUP_GUIDE.md` & `RAVNEX_ECOSYSTEM_CONTRACT_V1.md` |
| 3 | PostgreSQL Schema + Strict RLS + Private Storage + Rollback SQL (`0001`/`0002` UP & DOWN) | LIVE_POSTGRES_VERIFIED | Executed live on PostgreSQL 16.15 via `verify_rls_security.sql`: `ALL_9_POSTGRES_RLS_SECURITY_TESTS_PASSED` + `ROLLBACK_MIGRATIONS_PASSED` |
| 4 | Live Cloud Supabase Provisioning (`*.supabase.co` live tenant) | BLOCKED_EXTERNAL (`NOT_PROVISIONED`) | No Supabase account/credentials/project URL present in repo or environment; app explicitly displays `NOT_PROVISIONED` until user configures their own HTTPS URL + publishable key |
| 5 | Android Account/Auth/Session Store + Multi-Client Sync Outbox + Conflict Resolver + Private Storage | IN_PROGRESS | Planned for M2 + MockWebServer JVM tests |
| 6 | Turkish TDK Orthography/Punctuation + `confidence: Float?` + 10-Condition ASR Benchmark | IN_PROGRESS | Planned for M3 + JVM tests |
| 7 | FramingDecisionTrace + Strict `maxSec` Merge Boundary + Webcam Policies + SEO >=5 Angles | IN_PROGRESS | Planned for M3 + JVM tests |
| 8 | Connected Ecosystem UI + Optional First-Launch Prompt + 13-Locale `strings_studio.xml` | IN_PROGRESS | Planned for M4 |
| 9 | Real `RAVNEX-Clip-V5-TEST.apk` Build, NDK 3-ABI, Signer Continuity (`d8bb97d3...`), `artifacts/v5-antigravity` Fresh-Clone Verify | IN_PROGRESS | Planned for M5 |
| 10 | Physical POCO X8 Pro / Android 16 Install, Live Camera/Media3/OAuth/Supabase Sync Field Run | NOT_TESTED_ON_PHYSICAL_DEVICE | No physical Android device attached to remote Linux VM; detailed POCO X8 Pro field test checklist provided at delivery |

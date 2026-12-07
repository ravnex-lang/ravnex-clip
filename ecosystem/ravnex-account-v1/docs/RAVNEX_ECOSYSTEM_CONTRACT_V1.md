# RAVNEX Ecosystem Contract v1 (`ravnex-account-v1`)

**Status:** Active Specification & Implemented Reference Contract (V5.0.0)  
**Target Apps:** `ravnex-clip` (implemented now), `ravnex-edit`, `ravnex-karar`, `ravnex-tools`, `ravnex-web` (future consumers).  
**Backend Architecture:** Supabase Auth (GoTrue) + PostgreSQL 16 + Strict Default-Deny RLS + Private Storage (`ravnex-private-assets`).

---

## 1. Identity & Multi-App Scope Model

| Concept | Field | Contract |
|---|---|---|
| Global User Identity | `owner_uid` (`uuid`) | Matches `auth.uid()` from Supabase GoTrue. Shared across all RAVNEX apps. |
| Application Namespace | `app_id` (`text`) | Allowed enum: `ravnex-clip`, `ravnex-edit`, `ravnex-karar`, `ravnex-tools`, `ravnex-web`. |
| Shared Global Profile | `public.profiles` | One row per `owner_uid`: `display_name`, `locale`, `avatar_storage_path`, `account_status`, `role` (`'user'` immutable by client). |
| Device Registry | `public.user_devices` | Per `(owner_uid, app_id, device_id)`: `device_name`, `platform`, `app_version`, `last_seen_at`, `revoked_at`. |
| V6 Admin Preparation | `public.admin_audit_log` | Schema reserved with RLS enabled and **ZERO** policies for `anon`/`authenticated`. Clients have no read or write access. |

### Cross-App Isolation Rule
Every client request sends the header `x-ravnex-app-id: <app_id>` (or `app_id` claim inside JWT `app_metadata` when configured). PostgreSQL RLS function `public.ravnex_effective_app_id()` enforces that a client operating under `ravnex-clip` cannot read or mutate `ravnex-edit` rows (and vice versa), while still sharing the same `profiles` identity!

---

## 2. Canonical Sync Entity Tables & Rules

All entity tables share:
- `owner_uid uuid NOT NULL`
- `app_id text NOT NULL`
- `entity_id text NOT NULL`
- `revision bigint NOT NULL DEFAULT 1`
- `payload jsonb NOT NULL`
- `payload_hash text NOT NULL`
- `is_tombstone boolean NOT NULL DEFAULT false`
- `deleted_at timestamptz NULL`
- `updated_at timestamptz NOT NULL DEFAULT now()`

| Entity Type (`entity_type`) | Table | Default Sync | Never Synced |
|---|---|---|---|
| `app_preferences` | `public.app_preferences` | Opt-in (metadata) | API keys, OAuth tokens, keystore material |
| `production_preset` | `public.production_presets` | Opt-in (metadata) | Local absolute filesystem paths |
| `brand_profile` | `public.brand_profiles` | Opt-in (metadata) | Raw un-consented videos |
| `project_index` | `public.project_index` | Opt-in (metadata + `source_fingerprint`) | Raw source MP4 / rendered MP4 binaries |
| `clip_metadata` | `public.clip_metadata` | Opt-in (timings, subtitles summary, framing trace; raw transcript separate opt-in) | Raw video frames / audio blobs |
| `publication_draft` | `public.publication_drafts` | Opt-in (titles, captions, hashtags, schedule metadata) | Platform OAuth access/refresh tokens |
| `asset_index` | `public.asset_index` | Separate opt-in (`≤ 5 MB` logos, covers, avatars only) | Files `> 5 MB` or non-image/non-json MIME types |

---

## 3. Idempotent Mutation & Optimistic Conflict RPC

Clients mutate via `POST /rest/v1/rpc/ravnex_apply_sync_operation` with:
```json
{
  "p_operation_id": "op_uuid_v4",
  "p_app_id": "ravnex-clip",
  "p_entity_type": "brand_profile",
  "p_entity_id": "brand_main",
  "p_expected_revision": 2,
  "p_is_tombstone": false,
  "p_payload": { "name": "RAVNEX Gaming" },
  "p_payload_hash": "sha256_hex"
}
```

Server response contract:
- `status = "APPLIED"`: Mutation committed; `revision` incremented; `change_seq` returned.
- `status = "DUPLICATE_ACK"`: Same `(owner_uid, app_id, operation_id)` was already processed; returns original `revision` and `change_seq` without double-applying.
- `status = "CONFLICT"`: Current server revision `!= p_expected_revision`; server returns `server_revision` and `server_payload` so the client performs disjoint-field merge or asks the user (`KEEP_LOCAL` / `KEEP_REMOTE` / `KEEP_BOTH`). **No blind Last-Write-Wins.**
- `status = "TOMBSTONE_CONFLICT"`: Entity was explicitly deleted (`is_tombstone = true`) at `server_revision`; stale clients cannot silently resurrect deleted records.

---

## 4. Private Storage Path Contract (`ravnex-private-assets`)

- Bucket `ravnex-private-assets` MUST have `public = false`.
- Required object path prefix:
  ```text
  <owner_uid>/<app_id>/<asset_kind>/<safe_filename>
  ```
  where `<asset_kind>` ∈ `{avatars, logos, covers, manifests}` and `<safe_filename>` rejects `..`, backslashes, and control chars.
- Allowed MIME types: `image/png`, `image/jpeg`, `image/webp`, `application/json`.
- Client-side & server-side max size: **5 MiB** (`5,242,880` bytes). Signed URLs expire in `≤ 3600` seconds.

---

## 5. Clip → Edit Open Project Manifest v2

Clip exports a portable JSON manifest (`schemaVersion = 2`) that `ravnex-edit` and `ravnex-web` can import cleanly:
- `sourceFingerprint`: `{ sha256Prefix, sizeBytes, durationMs, width, height, fps }` — enables cross-device re-linking when the user selects the matching local source video on another phone.
- `clips[]`: `clipId`, `startMs`, `endMs`, `partIndex`, `partTotal`, `aspectRatio`, `framingDecisionTrace`, `subtitleStyleId`, `subtitleCues[]` (with `cueId`, `startMs`, `endMs`, `text`, `confidence`), `audioProfile`, `watermarkOverlay`, `seoDraft`.
- Zero platform secrets or machine-specific private keys are ever emitted.

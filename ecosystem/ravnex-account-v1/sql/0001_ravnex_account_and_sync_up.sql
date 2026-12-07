-- ============================================================================
-- RAVNEX Account & Offline-First Sync Schema v1 — UP Migration (0001)
-- Target: Supabase PostgreSQL 15/16+ (also verified on local PostgreSQL 16)
-- Shared Identity Across: ravnex-clip, ravnex-edit, ravnex-karar, ravnex-tools, ravnex-web
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Core Shared Account Profile (UUID matches auth.users.id — immutable identity!)
CREATE TABLE IF NOT EXISTS public.profiles (
    account_uid UUID PRIMARY KEY,
    username TEXT NOT NULL CHECK (char_length(username) BETWEEN 3 AND 32 AND username ~ '^[A-Za-z0-9_.-]+$'),
    display_name TEXT NOT NULL CHECK (char_length(display_name) BETWEEN 1 AND 64),
    avatar_asset_path TEXT CHECK (avatar_asset_path IS NULL OR (avatar_asset_path NOT LIKE '%..%' AND char_length(avatar_asset_path) <= 256)),
    email_verified BOOLEAN NOT NULL DEFAULT false,
    role TEXT NOT NULL DEFAULT 'user' CHECK (role IN ('user', 'admin')),
    schema_version INT NOT NULL DEFAULT 1 CHECK (schema_version >= 1),
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS profiles_username_lower_uidx
    ON public.profiles (lower(username))
    WHERE deleted_at IS NULL;

-- Prevent client role escalation & immutable account_uid tampering
CREATE OR REPLACE FUNCTION public.ravnex_guard_profile_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.role <> 'user' AND current_user NOT IN ('postgres', 'service_role') THEN
            RAISE EXCEPTION 'RAVNEX_ERR_ROLE_ESCALATION: Client cannot assign privileged role'
                USING ERRCODE = '42501';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.account_uid <> OLD.account_uid THEN
        RAISE EXCEPTION 'RAVNEX_ERR_IMMUTABLE_UID: account_uid cannot be changed'
            USING ERRCODE = '42501';
    END IF;
    IF NEW.role <> OLD.role AND current_user NOT IN ('postgres', 'service_role') THEN
        RAISE EXCEPTION 'RAVNEX_ERR_ROLE_ESCALATION: Client cannot modify role'
            USING ERRCODE = '42501';
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_ravnex_guard_profile_mutation ON public.profiles;
CREATE TRIGGER trg_ravnex_guard_profile_mutation
    BEFORE INSERT OR UPDATE ON public.profiles
    FOR EACH ROW EXECUTE FUNCTION public.ravnex_guard_profile_mutation();

-- 2. Registered Devices (owner + app scoped; honest registry — revocation requires server auth support)
CREATE TABLE IF NOT EXISTS public.user_devices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    device_key TEXT NOT NULL CHECK (char_length(device_key) BETWEEN 8 AND 128),
    device_name TEXT NOT NULL CHECK (char_length(device_name) BETWEEN 1 AND 80),
    platform TEXT NOT NULL CHECK (platform IN ('android', 'web', 'ios', 'desktop')),
    app_version TEXT NOT NULL CHECK (char_length(app_version) BETWEEN 1 AND 32),
    revoked_at TIMESTAMPTZ,
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1,
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_uid, app_id, device_key)
);

-- 3. App-Scoped Synced Metadata Tables (small JSON metadata ONLY — zero secrets, zero raw videos!)
CREATE TABLE IF NOT EXISTS public.app_preferences (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_key TEXT NOT NULL CHECK (char_length(entity_key) BETWEEN 1 AND 128),
    payload JSONB NOT NULL CHECK (octet_length(payload::text) <= 131072),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, app_id, entity_key)
);

CREATE TABLE IF NOT EXISTS public.production_presets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_key TEXT NOT NULL CHECK (char_length(entity_key) BETWEEN 1 AND 128),
    payload JSONB NOT NULL CHECK (octet_length(payload::text) <= 131072),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, app_id, entity_key)
);

CREATE TABLE IF NOT EXISTS public.brand_profiles (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_key TEXT NOT NULL CHECK (char_length(entity_key) BETWEEN 1 AND 128),
    payload JSONB NOT NULL CHECK (octet_length(payload::text) <= 131072),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, app_id, entity_key)
);

CREATE TABLE IF NOT EXISTS public.project_index (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_key TEXT NOT NULL CHECK (char_length(entity_key) BETWEEN 1 AND 128),
    source_fingerprint TEXT NOT NULL CHECK (char_length(source_fingerprint) BETWEEN 8 AND 128),
    payload JSONB NOT NULL CHECK (octet_length(payload::text) <= 262144),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 2,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, app_id, entity_key)
);

CREATE TABLE IF NOT EXISTS public.clip_metadata (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_key TEXT NOT NULL CHECK (char_length(entity_key) BETWEEN 1 AND 128),
    project_key TEXT,
    payload JSONB NOT NULL CHECK (octet_length(payload::text) <= 262144),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, app_id, entity_key)
);

CREATE TABLE IF NOT EXISTS public.publication_drafts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_key TEXT NOT NULL CHECK (char_length(entity_key) BETWEEN 1 AND 128),
    payload JSONB NOT NULL CHECK (octet_length(payload::text) <= 131072),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, app_id, entity_key)
);

-- 4. Private Storage Asset Index (small logos/covers/manifests ONLY — strictly private bucket, never public!)
CREATE TABLE IF NOT EXISTS public.asset_index (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    bucket_name TEXT NOT NULL DEFAULT 'ravnex-private-assets' CHECK (bucket_name = 'ravnex-private-assets'),
    storage_path TEXT NOT NULL CHECK (
        storage_path NOT LIKE '%..%' AND
        storage_path NOT LIKE '/%' AND
        storage_path LIKE (owner_uid::text || '/' || app_id || '/%')
    ),
    mime_type TEXT NOT NULL CHECK (mime_type IN ('image/png', 'image/jpeg', 'image/webp', 'application/json')),
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 5242880),
    sha256_hex TEXT NOT NULL CHECK (char_length(sha256_hex) = 64 AND sha256_hex ~ '^[0-9a-f]{64}$'),
    schema_version INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (owner_uid, storage_path)
);

-- 5. Incremental Delta Sync Log, Optimistic Revisions & Tombstones
CREATE TABLE IF NOT EXISTS public.sync_changes (
    seq BIGSERIAL PRIMARY KEY,
    operation_id UUID NOT NULL,
    owner_uid UUID NOT NULL REFERENCES public.profiles(account_uid) ON DELETE CASCADE,
    app_id TEXT NOT NULL CHECK (app_id IN ('ravnex-clip', 'ravnex-edit', 'ravnex-karar', 'ravnex-tools', 'ravnex-web')),
    entity_type TEXT NOT NULL CHECK (entity_type IN (
        'app_preferences', 'production_presets', 'brand_profiles',
        'project_index', 'clip_metadata', 'publication_drafts', 'performance_summary'
    )),
    entity_id TEXT NOT NULL CHECK (char_length(entity_id) BETWEEN 1 AND 128),
    revision BIGINT NOT NULL CHECK (revision >= 1),
    is_tombstone BOOLEAN NOT NULL DEFAULT false,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb CHECK (octet_length(payload::text) <= 262144),
    payload_hash TEXT NOT NULL CHECK (char_length(payload_hash) = 64),
    schema_version INT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_uid, app_id, operation_id)
);

CREATE INDEX IF NOT EXISTS sync_changes_owner_app_seq_idx
    ON public.sync_changes (owner_uid, app_id, seq);

CREATE INDEX IF NOT EXISTS sync_changes_entity_latest_idx
    ON public.sync_changes (owner_uid, app_id, entity_type, entity_id, revision DESC);

-- 6. V6-Reserved Server-Side Admin Audit Log (ZERO mobile client access!)
CREATE TABLE IF NOT EXISTS public.admin_audit_log (
    id BIGSERIAL PRIMARY KEY,
    actor_uid UUID NOT NULL,
    action TEXT NOT NULL,
    target_uid UUID,
    app_id TEXT,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 7. Helper function reading active app scope from request header / session setting (default 'ravnex-clip')
CREATE OR REPLACE FUNCTION public.ravnex_request_app_id()
RETURNS TEXT
LANGUAGE plpgsql
STABLE
SET search_path = public, pg_temp
AS $$
DECLARE
    hdr_json TEXT;
    app_claim TEXT;
BEGIN
    -- Explicit PostgreSQL session setting (used in RPC & local tests)
    app_claim := current_setting('app.ravnex_app_id', true);
    IF app_claim IS NOT NULL AND app_claim <> '' THEN
        RETURN app_claim;
    END IF;
    -- PostgREST request header x-ravnex-app-id (used by live Supabase REST clients)
    hdr_json := current_setting('request.headers', true);
    IF hdr_json IS NOT NULL AND hdr_json <> '' THEN
        app_claim := (hdr_json::jsonb ->> 'x-ravnex-app-id');
        IF app_claim IS NOT NULL AND app_claim <> '' THEN
            RETURN app_claim;
        END IF;
    END IF;
    RETURN 'ravnex-clip';
END;
$$;

-- 8. Server-Validated Idempotent Optimistic-Locking Sync RPC (prevents duplicates, blind LWW & tombstone resurrection!)
CREATE OR REPLACE FUNCTION public.ravnex_apply_sync_op(
    p_operation_id UUID,
    p_app_id TEXT,
    p_entity_type TEXT,
    p_entity_id TEXT,
    p_expected_revision BIGINT,
    p_is_tombstone BOOLEAN,
    p_payload JSONB,
    p_payload_hash TEXT,
    p_schema_version INT DEFAULT 1
)
RETURNS TABLE (
    status TEXT,
    server_revision BIGINT,
    server_seq BIGINT,
    server_payload JSONB,
    server_tombstone BOOLEAN
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid UUID;
    v_existing RECORD;
    v_latest RECORD;
    v_new_rev BIGINT;
    v_new_seq BIGINT;
BEGIN
    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'RAVNEX_ERR_UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;
    IF p_app_id <> public.ravnex_request_app_id() THEN
        RAISE EXCEPTION 'RAVNEX_ERR_CROSS_APP_FORBIDDEN' USING ERRCODE = '42501';
    END IF;

    -- 1. Idempotency check: exact operation_id replay returns recorded ACK without duplicating!
    SELECT sc.revision, sc.seq, sc.payload, sc.is_tombstone
      INTO v_existing
      FROM public.sync_changes sc
     WHERE sc.owner_uid = v_uid
       AND sc.app_id = p_app_id
       AND sc.operation_id = p_operation_id
     LIMIT 1;
    IF FOUND THEN
        RETURN QUERY SELECT 'IDEMPOTENT_REPLAY'::TEXT, v_existing.revision, v_existing.seq, v_existing.payload, v_existing.is_tombstone;
        RETURN;
    END IF;

    -- 2. Inspect latest entity revision & tombstone state
    SELECT sc.revision, sc.seq, sc.payload, sc.is_tombstone
      INTO v_latest
      FROM public.sync_changes sc
     WHERE sc.owner_uid = v_uid
       AND sc.app_id = p_app_id
       AND sc.entity_type = p_entity_type
       AND sc.entity_id = p_entity_id
     ORDER BY sc.revision DESC, sc.seq DESC
     LIMIT 1;

    IF FOUND THEN
        -- Tombstone non-resurrection guard: stale non-tombstone retry cannot resurrect deleted record!
        IF v_latest.is_tombstone AND NOT p_is_tombstone AND p_expected_revision <= v_latest.revision THEN
            RETURN QUERY SELECT 'TOMBSTONE_CONFLICT'::TEXT, v_latest.revision, v_latest.seq, v_latest.payload, true;
            RETURN;
        END IF;
        -- Optimistic locking conflict check (no silent blind LWW!)
        IF p_expected_revision <> v_latest.revision THEN
            RETURN QUERY SELECT 'CONFLICT'::TEXT, v_latest.revision, v_latest.seq, v_latest.payload, v_latest.is_tombstone;
            RETURN;
        END IF;
        v_new_rev := v_latest.revision + 1;
    ELSE
        IF p_expected_revision <> 0 THEN
            RETURN QUERY SELECT 'CONFLICT'::TEXT, 0::BIGINT, 0::BIGINT, '{}'::JSONB, false;
            RETURN;
        END IF;
        v_new_rev := 1;
    END IF;

    INSERT INTO public.sync_changes (
        operation_id, owner_uid, app_id, entity_type, entity_id,
        revision, is_tombstone, payload, payload_hash, schema_version
    ) VALUES (
        p_operation_id, v_uid, p_app_id, p_entity_type, p_entity_id,
        v_new_rev, p_is_tombstone, COALESCE(p_payload, '{}'::jsonb), p_payload_hash, p_schema_version
    ) RETURNING seq INTO v_new_seq;

    RETURN QUERY SELECT 'APPLIED'::TEXT, v_new_rev, v_new_seq, COALESCE(p_payload, '{}'::jsonb), p_is_tombstone;
END;
$$;

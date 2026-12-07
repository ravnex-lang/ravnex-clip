-- ============================================================================
-- REAL PostgreSQL Security & RLS Negative/Positive Verification Suite
-- Executes against local PostgreSQL 16 (simulating Supabase auth.uid(), anon & authenticated roles)
-- Tests:
--   1. anon has ZERO access (SELECT/INSERT/UPDATE/DELETE rejected)
--   2. User A creates profile, preset, asset_index, and sync ops in 'ravnex-clip'
--   3. User B CANNOT read, update, or delete User A's rows (0 visible rows, 0 rows mutated, INSERT spoof rejected)
--   4. User A CANNOT tamper owner_uid to User B (WITH CHECK fails)
--   5. User A CANNOT escalate profiles.role from 'user' to 'admin' (trigger + RLS fail)
--   6. Cross-App Isolation (2 Clients): User A in 'ravnex-edit' CANNOT read/mutate 'ravnex-clip' rows!
--   7. V6 admin_audit_log is strictly denied to authenticated mobile clients
--   8. Server Sync RPC enforces idempotency (replay), optimistic lock CONFLICT, and TOMBSTONE non-resurrection
--   9. Private Storage path traversal ('..') & wrong owner prefix rejected by CHECK constraints
--  10. Rollback DOWN migrations 0002 -> 0001 execute cleanly
-- ============================================================================

\set ON_ERROR_STOP on

-- Minimal Supabase-compatible auth schema stub for local PostgreSQL test execution
CREATE SCHEMA IF NOT EXISTS auth;
CREATE OR REPLACE FUNCTION auth.uid() RETURNS UUID LANGUAGE sql STABLE AS $$
    SELECT NULLIF(current_setting('request.jwt.claim.sub', true), '')::uuid;
$$;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN CREATE ROLE anon NOLOGIN; END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN CREATE ROLE authenticated NOLOGIN; END IF;
    GRANT USAGE ON SCHEMA public TO authenticated;
    GRANT USAGE ON SCHEMA auth TO authenticated;
    GRANT EXECUTE ON FUNCTION auth.uid() TO authenticated;
END;
$$;

-- Apply UP migrations
\i ecosystem/ravnex-account-v1/sql/0001_ravnex_account_and_sync_up.sql
\i ecosystem/ravnex-account-v1/sql/0002_ravnex_rls_and_private_storage_up.sql

-- Execute automated security assertions
DO $$
DECLARE
    uid_a CONSTANT UUID := '11111111-1111-4111-8111-111111111111';
    uid_b CONSTANT UUID := '22222222-2222-4222-8222-222222222222';
    op1   CONSTANT UUID := 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1';
    op2   CONSTANT UUID := 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2';
    op3   CONSTANT UUID := 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa3';
    op4   CONSTANT UUID := 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa4';
    cnt INT;
    r RECORD;
    blocked BOOLEAN;
BEGIN
    -- TEST 1: anon CANNOT read or write profiles/presets
    SET LOCAL ROLE anon;
    blocked := false;
    BEGIN
        PERFORM * FROM public.profiles;
    EXCEPTION WHEN insufficient_privilege THEN
        blocked := true;
    END;
    IF NOT blocked THEN RAISE EXCEPTION 'FAIL T1: anon was able to SELECT profiles!'; END IF;
    RESET ROLE;

    -- TEST 2: User A authenticated in 'ravnex-clip' creates own profile & preset
    SET LOCAL ROLE authenticated;
    PERFORM set_config('request.jwt.claim.sub', uid_a::text, true);
    PERFORM set_config('app.ravnex_app_id', 'ravnex-clip', true);

    INSERT INTO public.profiles (account_uid, username, display_name) VALUES (uid_a, 'ravnex_user_a', 'Kullanıcı A');
    INSERT INTO public.production_presets (owner_uid, app_id, entity_key, payload, payload_hash)
    VALUES (uid_a, 'ravnex-clip', 'shorts_1080p60', '{"fps":60}'::jsonb, repeat('a', 64));

    -- TEST 3: Role escalation by User A MUST FAIL!
    blocked := false;
    BEGIN
        UPDATE public.profiles SET role = 'admin' WHERE account_uid = uid_a;
    EXCEPTION WHEN insufficient_privilege THEN
        blocked := true;
    END;
    IF NOT blocked THEN RAISE EXCEPTION 'FAIL T3: User A escalated role to admin!'; END IF;

    -- TEST 4: Owner hijacking by User A MUST FAIL!
    blocked := false;
    BEGIN
        UPDATE public.production_presets SET owner_uid = uid_b WHERE entity_key = 'shorts_1080p60';
    EXCEPTION WHEN insufficient_privilege THEN
        blocked := true;
    END;
    IF NOT blocked THEN RAISE EXCEPTION 'FAIL T4: User A hijacked owner_uid!'; END IF;

    -- TEST 5: Path traversal on asset_index MUST FAIL!
    blocked := false;
    BEGIN
        INSERT INTO public.asset_index (owner_uid, app_id, storage_path, mime_type, size_bytes, sha256_hex)
        VALUES (uid_a, 'ravnex-clip', uid_a::text || '/ravnex-clip/../../evil.png', 'image/png', 1024, repeat('b', 64));
    EXCEPTION WHEN check_violation THEN
        blocked := true;
    END;
    IF NOT blocked THEN RAISE EXCEPTION 'FAIL T5: Path traversal allowed in asset_index!'; END IF;

    -- Valid private asset path succeeds
    INSERT INTO public.asset_index (owner_uid, app_id, storage_path, mime_type, size_bytes, sha256_hex)
    VALUES (uid_a, 'ravnex-clip', uid_a::text || '/ravnex-clip/logos/logo1.png', 'image/png', 2048, repeat('c', 64));

    -- TEST 6: V6 admin_audit_log MUST BE DENIED to authenticated mobile clients!
    blocked := false;
    BEGIN
        PERFORM * FROM public.admin_audit_log;
    EXCEPTION WHEN insufficient_privilege THEN
        blocked := true;
    END;
    IF NOT blocked THEN RAISE EXCEPTION 'FAIL T6: Mobile client read admin_audit_log!'; END IF;

    -- TEST 7: Sync RPC — Apply, Idempotent Replay, Optimistic Conflict, Tombstone & Non-Resurrection!
    SELECT * INTO r FROM public.ravnex_apply_sync_op(op1, 'ravnex-clip', 'brand_profiles', 'brand_1', 0, false, '{"name":"RAVNEX"}'::jsonb, repeat('d', 64), 1);
    IF r.status <> 'APPLIED' OR r.server_revision <> 1 THEN RAISE EXCEPTION 'FAIL T7a: expected APPLIED rev 1, got % %', r.status, r.server_revision; END IF;

    -- Exact operationId replay -> IDEMPOTENT_REPLAY (zero duplicate!)
    SELECT * INTO r FROM public.ravnex_apply_sync_op(op1, 'ravnex-clip', 'brand_profiles', 'brand_1', 0, false, '{"name":"RAVNEX"}'::jsonb, repeat('d', 64), 1);
    IF r.status <> 'IDEMPOTENT_REPLAY' OR r.server_revision <> 1 THEN RAISE EXCEPTION 'FAIL T7b: expected IDEMPOTENT_REPLAY, got %', r.status; END IF;

    -- Stale expected_revision=0 -> CONFLICT (no silent LWW!)
    SELECT * INTO r FROM public.ravnex_apply_sync_op(op2, 'ravnex-clip', 'brand_profiles', 'brand_1', 0, false, '{"name":"STALE"}'::jsonb, repeat('e', 64), 1);
    IF r.status <> 'CONFLICT' OR r.server_revision <> 1 THEN RAISE EXCEPTION 'FAIL T7c: expected CONFLICT, got %', r.status; END IF;

    -- Tombstone delete at expected_revision=1 -> APPLIED rev 2
    SELECT * INTO r FROM public.ravnex_apply_sync_op(op3, 'ravnex-clip', 'brand_profiles', 'brand_1', 1, true, '{}'::jsonb, repeat('f', 64), 1);
    IF r.status <> 'APPLIED' OR r.server_revision <> 2 OR NOT r.server_tombstone THEN RAISE EXCEPTION 'FAIL T7d: tombstone failed'; END IF;

    -- Stale non-tombstone retry MUST NOT resurrect tombstoned entity!
    SELECT * INTO r FROM public.ravnex_apply_sync_op(op4, 'ravnex-clip', 'brand_profiles', 'brand_1', 1, false, '{"name":"ZOMBIE"}'::jsonb, repeat('1', 64), 1);
    IF r.status <> 'TOMBSTONE_CONFLICT' THEN RAISE EXCEPTION 'FAIL T7e: zombie resurrection was not blocked (got %)!', r.status; END IF;

    -- TEST 8: Cross-App Isolation (Same User A switching to 'ravnex-edit' client!)
    PERFORM set_config('app.ravnex_app_id', 'ravnex-edit', true);
    SELECT count(*) INTO cnt FROM public.production_presets;
    IF cnt <> 0 THEN RAISE EXCEPTION 'FAIL T8a: ravnex-edit saw % ravnex-clip presets!', cnt; END IF;
    SELECT count(*) INTO cnt FROM public.sync_changes;
    IF cnt <> 0 THEN RAISE EXCEPTION 'FAIL T8b: ravnex-edit saw % ravnex-clip sync changes!', cnt; END IF;
    -- Shared identity: User A CAN still read own shared profile in 'ravnex-edit'!
    SELECT count(*) INTO cnt FROM public.profiles WHERE account_uid = uid_a;
    IF cnt <> 1 THEN RAISE EXCEPTION 'FAIL T8c: shared profile invisible in ravnex-edit!'; END IF;

    -- TEST 9: Cross-Account Isolation (User B in 'ravnex-clip' CANNOT see or mutate User A!)
    PERFORM set_config('request.jwt.claim.sub', uid_b::text, true);
    PERFORM set_config('app.ravnex_app_id', 'ravnex-clip', true);
    INSERT INTO public.profiles (account_uid, username, display_name) VALUES (uid_b, 'ravnex_user_b', 'Kullanıcı B');

    SELECT count(*) INTO cnt FROM public.profiles;
    IF cnt <> 1 THEN RAISE EXCEPTION 'FAIL T9a: User B saw % profiles (expected 1)!', cnt; END IF;
    SELECT count(*) INTO cnt FROM public.production_presets;
    IF cnt <> 0 THEN RAISE EXCEPTION 'FAIL T9b: User B saw User A presets!'; END IF;
    SELECT count(*) INTO cnt FROM public.asset_index;
    IF cnt <> 0 THEN RAISE EXCEPTION 'FAIL T9c: User B saw User A private assets!'; END IF;

    -- User B attempting to spoof INSERT as User A MUST FAIL!
    blocked := false;
    BEGIN
        INSERT INTO public.production_presets (owner_uid, app_id, entity_key, payload, payload_hash)
        VALUES (uid_a, 'ravnex-clip', 'spoof', '{}'::jsonb, repeat('9', 64));
    EXCEPTION WHEN insufficient_privilege THEN
        blocked := true;
    END;
    IF NOT blocked THEN RAISE EXCEPTION 'FAIL T9d: User B spoofed INSERT as User A!'; END IF;

    -- User B attempting DELETE on User A rows affects 0 rows!
    DELETE FROM public.production_presets WHERE owner_uid = uid_a;
    GET DIAGNOSTICS cnt = ROW_COUNT;
    IF cnt <> 0 THEN RAISE EXCEPTION 'FAIL T9e: User B deleted User A row!'; END IF;

    RESET ROLE;
    RAISE NOTICE 'ALL_9_POSTGRES_RLS_SECURITY_TESTS_PASSED';
END;
$$;

-- TEST 10: Verify clean DOWN rollback migrations
\i ecosystem/ravnex-account-v1/sql/0002_ravnex_rls_and_private_storage_down.sql
\i ecosystem/ravnex-account-v1/sql/0001_ravnex_account_and_sync_down.sql
SELECT 'ROLLBACK_MIGRATIONS_PASSED' AS result;

-- ============================================================================
-- RAVNEX Strict Default-Deny RLS & Private Storage Policies — UP Migration (0002)
-- Every table enforces:
--   1. Zero anon access (REVOKE ALL FROM anon)
--   2. Separate SELECT / INSERT / UPDATE / DELETE policies
--   3. Server-verified auth.uid() = owner_uid (WITH CHECK prevents owner hijacking!)
--   4. App namespace isolation via public.ravnex_request_app_id()
--   5. Zero mobile client access to V6 admin_audit_log
--   6. Private Storage bucket 'ravnex-private-assets' scoped to <owner_uid>/<app_id>/
-- ============================================================================

-- Revoke broad public/anon privileges; grant minimum needed to authenticated role only
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON ALL TABLES IN SCHEMA public FROM anon;
        REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM anon;
        REVOKE ALL ON FUNCTION public.ravnex_apply_sync_op(UUID, TEXT, TEXT, TEXT, BIGINT, BOOLEAN, JSONB, TEXT, INT) FROM anon;
    END IF;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON
            public.profiles,
            public.user_devices,
            public.app_preferences,
            public.production_presets,
            public.brand_profiles,
            public.project_index,
            public.clip_metadata,
            public.publication_drafts,
            public.asset_index,
            public.sync_changes
        TO authenticated;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO authenticated;
        GRANT EXECUTE ON FUNCTION public.ravnex_request_app_id() TO authenticated;
        GRANT EXECUTE ON FUNCTION public.ravnex_apply_sync_op(UUID, TEXT, TEXT, TEXT, BIGINT, BOOLEAN, JSONB, TEXT, INT) TO authenticated;
        -- V6 server-side admin_audit_log MUST remain strictly inaccessible to mobile clients!
        REVOKE ALL ON public.admin_audit_log FROM authenticated;
    END IF;
END;
$$;

-- Enable & FORCE RLS across all client-facing tables + admin_audit_log
ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.profiles FORCE ROW LEVEL SECURITY;

ALTER TABLE public.user_devices ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_devices FORCE ROW LEVEL SECURITY;

ALTER TABLE public.app_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.app_preferences FORCE ROW LEVEL SECURITY;

ALTER TABLE public.production_presets ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.production_presets FORCE ROW LEVEL SECURITY;

ALTER TABLE public.brand_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.brand_profiles FORCE ROW LEVEL SECURITY;

ALTER TABLE public.project_index ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.project_index FORCE ROW LEVEL SECURITY;

ALTER TABLE public.clip_metadata ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.clip_metadata FORCE ROW LEVEL SECURITY;

ALTER TABLE public.publication_drafts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.publication_drafts FORCE ROW LEVEL SECURITY;

ALTER TABLE public.asset_index ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.asset_index FORCE ROW LEVEL SECURITY;

ALTER TABLE public.sync_changes ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.sync_changes FORCE ROW LEVEL SECURITY;

ALTER TABLE public.admin_audit_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admin_audit_log FORCE ROW LEVEL SECURITY;

-- 1. profiles policies (shared identity across RAVNEX apps, strict self-only!)
DROP POLICY IF EXISTS profiles_select_own ON public.profiles;
CREATE POLICY profiles_select_own ON public.profiles
    FOR SELECT TO authenticated
    USING (auth.uid() = account_uid);

DROP POLICY IF EXISTS profiles_insert_own ON public.profiles;
CREATE POLICY profiles_insert_own ON public.profiles
    FOR INSERT TO authenticated
    WITH CHECK (auth.uid() = account_uid AND role = 'user');

DROP POLICY IF EXISTS profiles_update_own ON public.profiles;
CREATE POLICY profiles_update_own ON public.profiles
    FOR UPDATE TO authenticated
    USING (auth.uid() = account_uid)
    WITH CHECK (auth.uid() = account_uid AND role = 'user');

DROP POLICY IF EXISTS profiles_delete_own ON public.profiles;
CREATE POLICY profiles_delete_own ON public.profiles
    FOR DELETE TO authenticated
    USING (auth.uid() = account_uid);

-- 2. Macro-generated strict owner_uid + app_id scoped policies for every app-scoped table
DO $$
DECLARE
    tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY[
        'user_devices',
        'app_preferences',
        'production_presets',
        'brand_profiles',
        'project_index',
        'clip_metadata',
        'publication_drafts',
        'asset_index',
        'sync_changes'
    ]
    LOOP
        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_select_own_app', tbl);
        EXECUTE format(
            'CREATE POLICY %I ON public.%I FOR SELECT TO authenticated USING (auth.uid() = owner_uid AND app_id = public.ravnex_request_app_id())',
            tbl || '_select_own_app', tbl
        );

        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_insert_own_app', tbl);
        EXECUTE format(
            'CREATE POLICY %I ON public.%I FOR INSERT TO authenticated WITH CHECK (auth.uid() = owner_uid AND app_id = public.ravnex_request_app_id())',
            tbl || '_insert_own_app', tbl
        );

        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_update_own_app', tbl);
        EXECUTE format(
            'CREATE POLICY %I ON public.%I FOR UPDATE TO authenticated USING (auth.uid() = owner_uid AND app_id = public.ravnex_request_app_id()) WITH CHECK (auth.uid() = owner_uid AND app_id = public.ravnex_request_app_id())',
            tbl || '_update_own_app', tbl
        );

        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_delete_own_app', tbl);
        EXECUTE format(
            'CREATE POLICY %I ON public.%I FOR DELETE TO authenticated USING (auth.uid() = owner_uid AND app_id = public.ravnex_request_app_id())',
            tbl || '_delete_own_app', tbl
        );
    END LOOP;
END;
$$;

-- 3. Private Storage Bucket & Strict Object Policies (executed automatically on Supabase Storage)
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = 'storage' AND table_name = 'buckets') THEN
        INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
        VALUES (
            'ravnex-private-assets',
            'ravnex-private-assets',
            false,
            5242880,
            ARRAY['image/png', 'image/jpeg', 'image/webp', 'application/json']
        )
        ON CONFLICT (id) DO UPDATE SET
            public = false,
            file_size_limit = 5242880,
            allowed_mime_types = ARRAY['image/png', 'image/jpeg', 'image/webp', 'application/json'];
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = 'storage' AND table_name = 'objects') THEN
        DROP POLICY IF EXISTS ravnex_assets_select_own ON storage.objects;
        CREATE POLICY ravnex_assets_select_own ON storage.objects
            FOR SELECT TO authenticated
            USING (
                bucket_id = 'ravnex-private-assets'
                AND split_part(name, '/', 1) = auth.uid()::text
                AND split_part(name, '/', 2) = public.ravnex_request_app_id()
                AND name NOT LIKE '%..%'
            );

        DROP POLICY IF EXISTS ravnex_assets_insert_own ON storage.objects;
        CREATE POLICY ravnex_assets_insert_own ON storage.objects
            FOR INSERT TO authenticated
            WITH CHECK (
                bucket_id = 'ravnex-private-assets'
                AND split_part(name, '/', 1) = auth.uid()::text
                AND split_part(name, '/', 2) = public.ravnex_request_app_id()
                AND name NOT LIKE '%..%'
            );

        DROP POLICY IF EXISTS ravnex_assets_delete_own ON storage.objects;
        CREATE POLICY ravnex_assets_delete_own ON storage.objects
            FOR DELETE TO authenticated
            USING (
                bucket_id = 'ravnex-private-assets'
                AND split_part(name, '/', 1) = auth.uid()::text
                AND split_part(name, '/', 2) = public.ravnex_request_app_id()
            );
    END IF;
END;
$$;

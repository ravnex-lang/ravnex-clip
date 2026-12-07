-- ============================================================================
-- RAVNEX Strict Default-Deny RLS & Private Storage Policies — DOWN Rollback (0002)
-- ============================================================================

DO $$
DECLARE
    tbl TEXT;
BEGIN
    DROP POLICY IF EXISTS profiles_select_own ON public.profiles;
    DROP POLICY IF EXISTS profiles_insert_own ON public.profiles;
    DROP POLICY IF EXISTS profiles_update_own ON public.profiles;
    DROP POLICY IF EXISTS profiles_delete_own ON public.profiles;

    FOREACH tbl IN ARRAY ARRAY[
        'user_devices', 'app_preferences', 'production_presets', 'brand_profiles',
        'project_index', 'clip_metadata', 'publication_drafts', 'asset_index', 'sync_changes'
    ]
    LOOP
        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_select_own_app', tbl);
        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_insert_own_app', tbl);
        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_update_own_app', tbl);
        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', tbl || '_delete_own_app', tbl);
    END LOOP;

    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = 'storage' AND table_name = 'objects') THEN
        DROP POLICY IF EXISTS ravnex_assets_select_own ON storage.objects;
        DROP POLICY IF EXISTS ravnex_assets_insert_own ON storage.objects;
        DROP POLICY IF EXISTS ravnex_assets_delete_own ON storage.objects;
    END IF;
END;
$$;

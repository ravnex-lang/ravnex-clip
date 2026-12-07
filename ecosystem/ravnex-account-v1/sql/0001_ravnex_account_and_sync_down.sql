-- ============================================================================
-- RAVNEX Account & Offline-First Sync Schema v1 — DOWN Rollback Migration (0001)
-- ============================================================================

DROP FUNCTION IF EXISTS public.ravnex_apply_sync_op(UUID, TEXT, TEXT, TEXT, BIGINT, BOOLEAN, JSONB, TEXT, INT);
DROP FUNCTION IF EXISTS public.ravnex_request_app_id();
DROP TABLE IF EXISTS public.admin_audit_log;
DROP TABLE IF EXISTS public.sync_changes;
DROP TABLE IF EXISTS public.asset_index;
DROP TABLE IF EXISTS public.publication_drafts;
DROP TABLE IF EXISTS public.clip_metadata;
DROP TABLE IF EXISTS public.project_index;
DROP TABLE IF EXISTS public.brand_profiles;
DROP TABLE IF EXISTS public.production_presets;
DROP TABLE IF EXISTS public.app_preferences;
DROP TABLE IF EXISTS public.user_devices;
DROP TRIGGER IF EXISTS trg_ravnex_guard_profile_mutation ON public.profiles;
DROP FUNCTION IF EXISTS public.ravnex_guard_profile_mutation();
DROP TABLE IF EXISTS public.profiles;

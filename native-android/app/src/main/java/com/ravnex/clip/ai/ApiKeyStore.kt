package com.ravnex.clip.ai

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted local store for API keys, OAuth PKCE state, Strict Free-Mode governance,
 * per-provider enable/paid-opt-in switches, custom/cloud engine endpoints, and user preferences.
 *
 * UPGRADE COMPATIBILITY: Strictly preserves V1 FILE_NAME ("ravnex_clip_keys_v2") and all V1 keys
 * ("key_<id>", "oauth_<id>", "model_<id>", "primary_provider", "custom_base_url") so existing
 * user keys from commit 2e9e4da migrate with ZERO data loss.
 */
class ApiKeyStore(context: Context) {

    private val prefs: SharedPreferences = openPrefs(context.applicationContext)

    @Suppress("DEPRECATION")
    private fun openPrefs(ctx: Context): SharedPreferences = try {
        val masterKey = MasterKey.Builder(ctx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            ctx,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        Log.w(TAG, "EncryptedSharedPreferences unavailable, falling back to private prefs: ${e.message}")
        ctx.getSharedPreferences("${FILE_NAME}_fallback", Context.MODE_PRIVATE)
    }

    private fun retailProvider(provider: Provider): Boolean = provider == Provider.GEMINI || provider == Provider.GROQ

    // --- V1-compatible API Key Accessors ---
    fun get(provider: Provider): String? =
        if (retailProvider(provider)) prefs.getString("key_${provider.id}", null)?.trim()?.takeIf { it.isNotEmpty() } else null

    fun set(provider: Provider, key: String, viaOAuth: Boolean = false) {
        if (!retailProvider(provider)) return
        prefs.edit()
            .putString("key_${provider.id}", key.trim())
            .putBoolean("oauth_${provider.id}", viaOAuth)
            .apply()
        ModelHealthRegistry.global.clearProvider(provider)
    }

    fun isConnectedViaOAuth(provider: Provider): Boolean =
        prefs.getBoolean("oauth_${provider.id}", false) && get(provider) != null

    fun remove(provider: Provider) {
        prefs.edit()
            .remove("key_${provider.id}")
            .remove("oauth_${provider.id}")
            .remove("model_${provider.id}")
            .apply()
        ModelHealthRegistry.global.clearProvider(provider)
    }

    fun getCustomBaseUrl(): String =
        prefs.getString("custom_base_url", "")?.trim().orEmpty()

    fun setCustomBaseUrl(url: String) {
        prefs.edit().putString("custom_base_url", url.trim().trimEnd('/')).apply()
    }

    fun getPreferredModel(provider: Provider): String? =
        prefs.getString("model_${provider.id}", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setPreferredModel(provider: Provider, model: String?) {
        val ed = prefs.edit()
        if (model.isNullOrBlank()) ed.remove("model_${provider.id}") else ed.putString("model_${provider.id}", model.trim())
        ed.apply()
    }

    fun getPrimaryProvider(): Provider? {
        val id = prefs.getString("primary_provider", null) ?: return null
        return Provider.entries.firstOrNull { it.id == id }
    }

    fun setPrimaryProvider(provider: Provider?) {
        val ed = prefs.edit()
        if (provider == null) ed.remove("primary_provider") else ed.putString("primary_provider", provider.id)
        ed.apply()
    }

    fun savePkceVerifier(provider: Provider, verifier: String) {
        prefs.edit().putString("pkce_${provider.id}", verifier).apply()
    }

    fun consumePkceVerifier(provider: Provider): String? {
        val v = prefs.getString("pkce_${provider.id}", null)
        prefs.edit().remove("pkce_${provider.id}").apply()
        return v
    }

    /** V4.5 Cryptographic OAuth state token for CSRF protection on custom-scheme callbacks. */
    fun saveOAuthState(provider: Provider, state: String) {
        prefs.edit().putString("oauth_state_${provider.id}", state).apply()
    }

    fun consumeOAuthState(provider: Provider): String? {
        val s = prefs.getString("oauth_state_${provider.id}", null)
        prefs.edit().remove("oauth_state_${provider.id}").apply()
        return s
    }

    /** V4.5 Live-catalog-backed AI quality profile (default BALANCED so heavy tasks use capable models). */
    fun getAiQualityProfile(): AiQualityProfile =
        AiQualityProfile.fromIdOrName(prefs.getString("v45_ai_quality_profile", AiQualityProfile.BALANCED.id))

    fun setAiQualityProfile(profile: AiQualityProfile) {
        prefs.edit().putString("v45_ai_quality_profile", profile.id).apply()
    }

    // --- V2 Zero-Cost & Spending Safety Controls (Section 11) ---
    /** Default TRUE: blocks paid/unknown-cost providers & paid OpenRouter models unless explicitly unlocked. */
    fun isFreeOnlyMode(): Boolean = prefs.getBoolean("v2_free_only_mode", true)

    fun setFreeOnlyMode(enabled: Boolean) {
        prefs.edit().putBoolean("v2_free_only_mode", enabled).apply()
    }

    /** Per-provider manual disable switch so user can pause any provider without deleting its key. */
    fun isProviderEnabled(provider: Provider): Boolean =
        retailProvider(provider) && prefs.getBoolean("v2_enabled_${provider.id}", true)

    fun setProviderEnabled(provider: Provider, enabled: Boolean) {
        prefs.edit().putBoolean("v2_enabled_${provider.id}", enabled).apply()
    }

    /** Explicit per-provider opt-in to allow a PAID_API provider (OpenAI / Claude / DeepSeek / Moonshot). */
    fun isPaidProviderAllowed(provider: Provider): Boolean =
        if (provider.costTier.safeInFreeMode) true
        else prefs.getBoolean("v2_paid_allow_${provider.id}", false)

    fun setPaidProviderAllowed(provider: Provider, allowed: Boolean) {
        prefs.edit().putBoolean("v2_paid_allow_${provider.id}", allowed).apply()
    }

    /** Returns true ONLY if provider has credentials, is enabled, and satisfies Free-Only spending safety. */
    fun isAllowedToCall(provider: Provider): Boolean {
        if (!retailProvider(provider)) return false
        if (!isConfigured(provider)) return false
        if (!isProviderEnabled(provider)) return false
        if (isFreeOnlyMode() && !provider.costTier.safeInFreeMode && !isPaidProviderAllowed(provider)) {
            return false
        }
        return true
    }

    // --- Optional Cloud Render & Social OAuth Credentials ---
    fun getCloudEndpoint(provider: CloudRenderProvider): String =
        prefs.getString("v2_cloud_url_${provider.id}", provider.baseUrl)?.trim().orEmpty()

    fun setCloudEndpoint(provider: CloudRenderProvider, url: String) {
        prefs.edit().putString("v2_cloud_url_${provider.id}", url.trim().trimEnd('/')).apply()
    }

    fun getCloudApiKey(provider: CloudRenderProvider): String? =
        prefs.getString("v2_cloud_key_${provider.id}", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setCloudApiKey(provider: CloudRenderProvider, key: String) {
        prefs.edit().putString("v2_cloud_key_${provider.id}", key.trim()).apply()
    }

    fun getYouTubeAccessToken(): String? =
        prefs.getString("v2_youtube_access_token", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setYouTubeAccessToken(token: String) {
        if (token.isBlank()) {
            prefs.edit()
                .remove("v2_youtube_access_token")
                .remove("v492_yt_auth_mode")
                .apply()
        } else {
            prefs.edit().putString("v2_youtube_access_token", token.trim()).apply()
        }
    }

    fun getYouTubeOAuthClientId(): String? =
        prefs.getString("v492_yt_oauth_client_id", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setYouTubeOAuthClientId(clientId: String) {
        if (clientId.isBlank()) prefs.edit().remove("v492_yt_oauth_client_id").apply()
        else prefs.edit().putString("v492_yt_oauth_client_id", clientId.trim()).apply()
    }

    fun getYouTubeRefreshToken(): String? =
        prefs.getString("v492_yt_refresh_token", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setYouTubeRefreshToken(token: String) {
        if (token.isBlank()) prefs.edit().remove("v492_yt_refresh_token").apply()
        else prefs.edit().putString("v492_yt_refresh_token", token.trim()).apply()
    }

    fun getYouTubeAuthMode(): com.ravnex.clip.social.SocialAuthMode {
        val raw = prefs.getString("v492_yt_auth_mode", null)
        if (!raw.isNullOrBlank()) return com.ravnex.clip.social.SocialAuthMode.fromId(raw)
        return if (getYouTubeAccessToken() != null) com.ravnex.clip.social.SocialAuthMode.TOKEN_PASTED
        else com.ravnex.clip.social.SocialAuthMode.NOT_CONFIGURED
    }

    fun setYouTubeAuthMode(mode: com.ravnex.clip.social.SocialAuthMode) {
        prefs.edit().putString("v492_yt_auth_mode", mode.id).apply()
    }

    fun getYouTubeChannelSummary(): String? =
        prefs.getString("v492_yt_channel_summary", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setYouTubeChannelSummary(summary: String?) {
        if (summary.isNullOrBlank()) prefs.edit().remove("v492_yt_channel_summary").apply()
        else prefs.edit().putString("v492_yt_channel_summary", summary.trim()).apply()
    }

    fun saveYouTubePendingPkce(verifier: String, state: String) {
        prefs.edit()
            .putString("v492_yt_pkce_verifier", verifier)
            .putString("v492_yt_pkce_state", state)
            .apply()
    }

    fun consumeYouTubePendingPkce(): Pair<String?, String?> {
        val v = prefs.getString("v492_yt_pkce_verifier", null)
        val s = prefs.getString("v492_yt_pkce_state", null)
        clearYouTubePendingPkce()
        return v to s
    }

    fun clearYouTubePendingPkce() {
        prefs.edit()
            .remove("v492_yt_pkce_verifier")
            .remove("v492_yt_pkce_state")
            .apply()
    }

    fun clearYouTubeSession() {
        prefs.edit()
            .remove("v2_youtube_access_token")
            .remove("v492_yt_refresh_token")
            .remove("v492_yt_auth_mode")
            .remove("v492_yt_channel_summary")
            .remove("v492_yt_pkce_verifier")
            .remove("v492_yt_pkce_state")
            .apply()
    }

    fun hasExternalUploadConsent(): Boolean = prefs.getBoolean("v2_external_upload_consent", false)

    fun setExternalUploadConsent(accepted: Boolean) {
        prefs.edit().putBoolean("v2_external_upload_consent", accepted).apply()
    }

    // --- V5 Master All-Cloud-Off Kill Switch (blocks ALL cloud AI & sync independently of LOCAL_ONLY AI policy) ---
    fun isAllCloudOff(): Boolean = prefs.getBoolean("v5_all_cloud_off", false)

    fun setAllCloudOff(enabled: Boolean) {
        prefs.edit().putBoolean("v5_all_cloud_off", enabled).apply()
    }

    // --- V4.9+ RAVNEX AI Hub Policy, Granular Upload Consent Matrix & Model Center Prefs ---
    fun getRawAiExecutionPolicy(): com.ravnex.clip.ai.hub.AiExecutionPolicy =
        com.ravnex.clip.ai.hub.AiExecutionPolicy.fromId(prefs.getString("v49p_ai_exec_policy", com.ravnex.clip.ai.hub.AiExecutionPolicy.HYBRID.id))

    fun getAiExecutionPolicy(): com.ravnex.clip.ai.hub.AiExecutionPolicy =
        if (isAllCloudOff()) com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY else getRawAiExecutionPolicy()

    fun setAiExecutionPolicy(policy: com.ravnex.clip.ai.hub.AiExecutionPolicy) {
        prefs.edit().putString("v49p_ai_exec_policy", policy.id).apply()
    }

    fun getDataUploadConsent(): com.ravnex.clip.ai.hub.DataUploadConsentMatrix =
        com.ravnex.clip.ai.hub.DataUploadConsentMatrix(
            allowCloudAsrAudioUpload = prefs.getBoolean("v49p_consent_asr_audio", false),
            allowCloudVideoCandidateUpload = prefs.getBoolean("v49p_consent_video_cand", false),
            allowCloudTextAndSeoUpload = prefs.getBoolean("v49p_consent_text_seo", false),
            allowExternalCloudRenderUpload = prefs.getBoolean("v2_external_upload_consent", false),
            allowDesignAndSocialCloudUpload = prefs.getBoolean("v49p_consent_design_social", false)
        )

    fun setDataUploadConsent(matrix: com.ravnex.clip.ai.hub.DataUploadConsentMatrix) {
        prefs.edit()
            .putBoolean("v49p_consent_asr_audio", matrix.allowCloudAsrAudioUpload)
            .putBoolean("v49p_consent_video_cand", matrix.allowCloudVideoCandidateUpload)
            .putBoolean("v49p_consent_text_seo", matrix.allowCloudTextAndSeoUpload)
            .putBoolean("v2_external_upload_consent", matrix.allowExternalCloudRenderUpload)
            .putBoolean("v49p_consent_design_social", matrix.allowDesignAndSocialCloudUpload)
            .apply()
    }

    fun isModelDownloadWifiOnly(): Boolean = prefs.getBoolean("v49p_model_wifi_only", true)

    fun setModelDownloadWifiOnly(wifiOnly: Boolean) {
        prefs.edit().putBoolean("v49p_model_wifi_only", wifiOnly).apply()
    }

    fun isConfigured(provider: Provider): Boolean = retailProvider(provider) && get(provider) != null

    fun configured(): List<Provider> = Provider.entries.filter { isConfigured(it) }

    fun activeSafeProviders(): List<Provider> = Provider.entries.filter { isAllowedToCall(it) }

    companion object {
        private const val TAG = "ApiKeyStore"
        // Preserved identically from V1 for seamless upgrade with zero key loss!
        const val FILE_NAME = "ravnex_clip_keys_v2"
    }
}

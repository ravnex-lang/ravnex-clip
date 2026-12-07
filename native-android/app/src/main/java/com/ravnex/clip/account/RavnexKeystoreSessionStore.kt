package com.ravnex.clip.account

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Simple key-value storage backend abstraction allowing Android Keystore
 * `EncryptedSharedPreferences` in production and deterministic in-memory storage in JVM unit tests.
 */
interface RavnexKeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
    fun keysWithPrefix(prefix: String): Set<String>
}

class InMemoryRavnexKeyValueStorage : RavnexKeyValueStorage {
    private val map = ConcurrentHashMap<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
    override fun getBoolean(key: String, default: Boolean): Boolean =
        map[key]?.toBooleanStrictOrNull() ?: default
    override fun putBoolean(key: String, value: Boolean) {
        map[key] = value.toString()
    }
    override fun remove(key: String) {
        map.remove(key)
    }
    override fun keysWithPrefix(prefix: String): Set<String> =
        map.keys.filter { it.startsWith(prefix) }.toSet()
}

class AndroidPrefsKeyValueStorage(private val prefs: SharedPreferences) : RavnexKeyValueStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String?) {
        val ed = prefs.edit()
        if (value == null) ed.remove(key) else ed.putString(key, value)
        ed.apply()
    }
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
    override fun keysWithPrefix(prefix: String): Set<String> =
        prefs.all.keys.filter { it.startsWith(prefix) }.toSet()
}

/**
 * V5 Dedicated Encrypted Session & Ecosystem Account Store (`ravnex_account_session_v5`).
 *
 * Isolation guarantees:
 * - Completely isolated from `ApiKeyStore` (`ravnex_clip_keys_v2`) and `LocalAccountStore` (`ravnex_local_account_v45`).
 * - Implements `RavnexTokenContract` for compatibility with V4.5 contract tests.
 * - Strictly namespaces cached profiles & sync metadata per `(ownerUid, appId)` so switching accounts
 *   never leaks Account A's cached profile or session tokens into Account B.
 */
class RavnexKeystoreSessionStore(
    private val storage: RavnexKeyValueStorage
) : RavnexTokenContract {

    constructor(context: Context) : this(AndroidPrefsKeyValueStorage(openEncryptedPrefs(context.applicationContext)))

    fun getEndpointConfig(): RavnexCloudEndpointConfig? {
        val raw = storage.getString(KEY_ENDPOINT_CONFIG) ?: return null
        return runCatching { RavnexCloudEndpointConfig.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun saveEndpointConfig(
        config: RavnexCloudEndpointConfig,
        allowLoopbackHttp: Boolean = false
    ): EndpointValidationResult {
        val validation = config.validate(allowLoopbackHttp = allowLoopbackHttp)
        if (!validation.valid) return validation
        val previous = getEndpointConfig()
        storage.putString(KEY_ENDPOINT_CONFIG, config.toJson().toString())
        // If endpoint origin changed, immediately invalidate any stale session tied to the previous server!
        if (previous != null && !previous.normalizedUrl.equals(config.normalizedUrl, ignoreCase = true)) {
            clearSession()
        }
        return validation
    }

    fun clearEndpointConfig() {
        storage.remove(KEY_ENDPOINT_CONFIG)
        clearSession()
    }

    fun getSession(): RavnexAuthSession? {
        val raw = storage.getString(KEY_ACTIVE_SESSION) ?: return null
        return runCatching { RavnexAuthSession.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun saveSession(session: RavnexAuthSession) {
        val previous = getSession()
        if (previous != null && previous.userId != session.userId) {
            // Account switch detected: purge previous account's volatile profile cache immediately!
            clearAccountCaches(previous.userId)
        }
        storage.putString(KEY_ACTIVE_SESSION, session.toJson().toString())
    }

    fun clearSession() {
        val prevUid = getSession()?.userId
        storage.remove(KEY_ACTIVE_SESSION)
        storage.remove(KEY_OAUTH_PKCE_VERIFIER)
        storage.remove(KEY_OAUTH_STATE)
        if (prevUid != null) {
            clearAccountCaches(prevUid)
        }
    }

    override fun hasCoreSessionToken(): Boolean = getSession()?.accessToken?.isNotBlank() == true

    override fun clearCoreSessionToken() = clearSession()

    fun saveCachedProfile(profile: RavnexCloudProfile) {
        storage.putString(profileCacheKey(profile.ownerUid), profile.toJson().toString())
    }

    fun getCachedProfile(ownerUid: String): RavnexCloudProfile? {
        val raw = storage.getString(profileCacheKey(ownerUid)) ?: return null
        return runCatching { RavnexCloudProfile.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun clearAccountCaches(ownerUid: String) {
        storage.remove(profileCacheKey(ownerUid))
        storage.keysWithPrefix("acct_cache_${ownerUid}_").forEach { storage.remove(it) }
    }

    fun getOrCreateDeviceId(): String {
        val existing = storage.getString(KEY_DEVICE_ID)?.trim()
        if (!existing.isNullOrBlank() && existing.length >= 12) return existing
        val fresh = "dev_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        storage.putString(KEY_DEVICE_ID, fresh)
        return fresh
    }

    fun isFirstLaunchAccountPromptDismissed(): Boolean =
        storage.getBoolean(KEY_FIRST_LAUNCH_PROMPT_DISMISSED, false)

    fun setFirstLaunchAccountPromptDismissed(dismissed: Boolean) {
        storage.putBoolean(KEY_FIRST_LAUNCH_PROMPT_DISMISSED, dismissed)
    }

    fun isGuestMigrationHandledFor(ownerUid: String): Boolean =
        storage.getBoolean("guest_migrated_$ownerUid", false)

    fun markGuestMigrationHandledFor(ownerUid: String) {
        storage.putBoolean("guest_migrated_$ownerUid", true)
    }

    fun saveOAuthPkce(verifier: String, state: String) {
        storage.putString(KEY_OAUTH_PKCE_VERIFIER, verifier)
        storage.putString(KEY_OAUTH_STATE, state)
    }

    fun consumeOAuthPkce(): Pair<String, String>? {
        val v = storage.getString(KEY_OAUTH_PKCE_VERIFIER)
        val s = storage.getString(KEY_OAUTH_STATE)
        storage.remove(KEY_OAUTH_PKCE_VERIFIER)
        storage.remove(KEY_OAUTH_STATE)
        return if (!v.isNullOrBlank() && !s.isNullOrBlank()) v to s else null
    }

    fun computeBackendStatus(allCloudOff: Boolean, quotaOrPaused: Boolean = false): CloudBackendStatus {
        if (allCloudOff) return CloudBackendStatus.ALL_CLOUD_OFF
        val cfg = getEndpointConfig()
        if (cfg == null || !cfg.validate(allowLoopbackHttp = true).valid) {
            return CloudBackendStatus.NOT_PROVISIONED
        }
        val session = getSession() ?: return CloudBackendStatus.CONFIGURED_SIGNED_OUT
        if (quotaOrPaused) return CloudBackendStatus.PAUSED_OR_QUOTA
        if (session.isExpired() && session.refreshToken.isBlank()) {
            return CloudBackendStatus.SESSION_EXPIRED
        }
        return CloudBackendStatus.SIGNED_IN
    }

    private fun profileCacheKey(ownerUid: String): String = "profile_cache_$ownerUid"

    companion object {
        const val FILE_NAME = "ravnex_account_session_v5"
        private const val TAG = "RavnexSessionStore"
        private const val KEY_ENDPOINT_CONFIG = "endpoint_config_json"
        private const val KEY_ACTIVE_SESSION = "active_session_json"
        private const val KEY_DEVICE_ID = "stable_device_id"
        private const val KEY_FIRST_LAUNCH_PROMPT_DISMISSED = "first_launch_account_prompt_dismissed"
        private const val KEY_OAUTH_PKCE_VERIFIER = "ravnex_oauth_pkce_verifier"
        private const val KEY_OAUTH_STATE = "ravnex_oauth_state"

        @Suppress("DEPRECATION")
        private fun openEncryptedPrefs(ctx: Context): SharedPreferences = try {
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
            Log.w(TAG, "EncryptedSharedPreferences unavailable for RAVNEX session, falling back: ${e.message}")
            ctx.getSharedPreferences("${FILE_NAME}_fallback", Context.MODE_PRIVATE)
        }
    }
}

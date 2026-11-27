package com.ravnex.clip.ai

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted local store for API keys, OpenRouter OAuth PKCE tokens/verifiers,
 * custom server endpoint URLs, and optional pinned model preferences.
 * Gracefully recovers if Android KeyStore becomes invalidated after a ROM/key reset.
 */
class ApiKeyStore(context: Context) {

    private val prefs: SharedPreferences = openPrefs(context.applicationContext)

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

    fun get(provider: Provider): String? =
        prefs.getString("key_${provider.id}", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun set(provider: Provider, key: String, viaOAuth: Boolean = false) {
        prefs.edit()
            .putString("key_${provider.id}", key.trim())
            .putBoolean("oauth_${provider.id}", viaOAuth)
            .apply()
    }

    fun isConnectedViaOAuth(provider: Provider): Boolean =
        prefs.getBoolean("oauth_${provider.id}", false) && get(provider) != null

    fun remove(provider: Provider) {
        prefs.edit()
            .remove("key_${provider.id}")
            .remove("oauth_${provider.id}")
            .remove("model_${provider.id}")
            .apply()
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

    fun isConfigured(provider: Provider): Boolean = when (provider) {
        Provider.CUSTOM_SERVER -> getCustomBaseUrl().startsWith("http")
        else -> get(provider) != null
    }

    fun configured(): List<Provider> = Provider.entries.filter { isConfigured(it) }

    companion object {
        private const val TAG = "ApiKeyStore"
        private const val FILE_NAME = "ravnex_clip_keys_v2"
    }
}

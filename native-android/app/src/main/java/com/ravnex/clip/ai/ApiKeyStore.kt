package com.ravnex.clip.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** API keys are stored only on-device, encrypted with an Android Keystore master key. Never in source. */
class ApiKeyStore(context: Context) {
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "ravnex_ai_keys",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun get(provider: Provider): String? = prefs.getString(provider.id, null)?.takeIf { it.isNotBlank() }
    fun set(provider: Provider, key: String) = prefs.edit().putString(provider.id, key.trim()).apply()
    fun remove(provider: Provider) = prefs.edit().remove(provider.id).apply()
    fun configured(): List<Provider> = Provider.values().filter { get(it) != null }
}

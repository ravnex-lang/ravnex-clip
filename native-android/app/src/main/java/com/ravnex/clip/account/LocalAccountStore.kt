package com.ravnex.clip.account

import android.content.Context
import org.json.JSONObject
import java.util.UUID

/**
 * V4.5 Local Guest Profile Store (Section 12):
 *  - Persists a deterministic local `guest_<uuid>` identity and optional local workspace display name.
 *  - Strictly stored in `ravnex_local_account_v45`, completely independent of `ApiKeyStore` (`ravnex_clip_keys_v2`)
 *    so AI provider keys and RAVNEX local profile never mix or collide!
 */
object LocalAccountStore {

    const val PREFS_NAME = "ravnex_local_account_v45"
    private const val KEY_PROFILE_JSON = "local_profile_json"

    fun getOrCreateProfile(context: Context): RavnexLocalProfile {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PROFILE_JSON, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching { RavnexLocalProfile.fromJson(JSONObject(raw)) }.getOrNull()
            if (parsed != null && parsed.guestId.startsWith("guest_")) return parsed
        }
        val fresh = createFreshGuestProfile()
        saveProfile(context, fresh)
        return fresh
    }

    fun createFreshGuestProfile(displayName: String = "Misafir Stüdyo"): RavnexLocalProfile =
        RavnexLocalProfile(
            guestId = "guest_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            displayName = displayName.trim().ifBlank { "Misafir Stüdyo" }.take(40),
            workspaceId = "local_default",
            mode = RavnexAccountMode.LOCAL_GUEST,
            createdAtMs = System.currentTimeMillis()
        )

    fun saveProfile(context: Context, profile: RavnexLocalProfile) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_PROFILE_JSON, profile.toJson().toString()).apply()
    }

    fun updateDisplayName(context: Context, newName: String): RavnexLocalProfile {
        val current = getOrCreateProfile(context)
        val updated = current.copy(displayName = newName.trim().ifBlank { "Misafir Stüdyo" }.take(40))
        saveProfile(context, updated)
        return updated
    }
}

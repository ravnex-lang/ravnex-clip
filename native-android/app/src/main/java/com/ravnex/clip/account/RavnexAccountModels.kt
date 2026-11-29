package com.ravnex.clip.account

import org.json.JSONObject

/**
 * V4.5 Local-First Account & RAVNEX Core Infrastructure Contracts (Section 12):
 *  - Strictly local-guest foundation ready for future V5 RAVNEX Core integration.
 *  - Zero fake login/registration UI, zero V5 cloud sync, zero ads/billing, and
 *    100% isolated from AI provider API keys (`ApiKeyStore`).
 */
enum class RavnexAccountMode(val id: String) {
    /** Active V4.5 mode: deterministic local guest identity, zero login required, 100% offline-capable. */
    LOCAL_GUEST("local_guest"),
    /** Reserved contract for future V5 RAVNEX Core SSO (NOT active in V4.5). */
    CORE_RESERVED("core_reserved")
}

data class RavnexLocalProfile(
    val guestId: String,
    val displayName: String = "Misafir Stüdyo",
    val workspaceId: String = "local_default",
    val mode: RavnexAccountMode = RavnexAccountMode.LOCAL_GUEST,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schemaVersion", 1)
        .put("guestId", guestId)
        .put("displayName", displayName)
        .put("workspaceId", workspaceId)
        .put("mode", mode.id)
        .put("createdAtMs", createdAtMs)

    companion object {
        fun fromJson(o: JSONObject): RavnexLocalProfile {
            val rawGuest = o.optString("guestId", "").trim()
            val validGuest = if (rawGuest.startsWith("guest_") && rawGuest.length >= 12) rawGuest else "guest_restored"
            return RavnexLocalProfile(
                guestId = validGuest,
                displayName = o.optString("displayName", "Misafir Stüdyo").trim().ifBlank { "Misafir Stüdyo" }.take(40),
                workspaceId = o.optString("workspaceId", "local_default").trim().ifBlank { "local_default" },
                mode = RavnexAccountMode.entries.firstOrNull { it.id == o.optString("mode") } ?: RavnexAccountMode.LOCAL_GUEST,
                createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()).coerceAtLeast(1L)
            )
        }
    }
}

/** Reserved V5 RAVNEX Core token storage contract (implemented locally as no-op in V4.5). */
interface RavnexTokenContract {
    fun hasCoreSessionToken(): Boolean
    fun clearCoreSessionToken()
}

/** Reserved V5 RAVNEX Core API client contract (NOT invoked over network in V4.5). */
interface RavnexCoreApiContract {
    val apiContractVersion: String
    fun isCoreEnabledInBuild(): Boolean
}

object V45LocalCoreContractStub : RavnexTokenContract, RavnexCoreApiContract {
    override val apiContractVersion: String = "ravnex-core-v1-reserved"
    override fun hasCoreSessionToken(): Boolean = false
    override fun clearCoreSessionToken() = Unit
    override fun isCoreEnabledInBuild(): Boolean = false
}

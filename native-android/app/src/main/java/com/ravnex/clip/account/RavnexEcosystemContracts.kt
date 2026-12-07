package com.ravnex.clip.account

import org.json.JSONObject
import java.net.URI
import java.util.Base64

/**
 * V5 Shared RAVNEX Ecosystem Identity & Contract Models (`ravnex-account-v1`).
 * Designed as an app-agnostic contract shared by `ravnex-clip`, `ravnex-edit`,
 * `ravnex-karar`, `ravnex-tools`, and `ravnex-web`.
 *
 * Security invariants:
 * - Publishable/anon key ONLY on client devices.
 * - Rejects `service_role`, `sb_secret_`, and `postgres://` database connection strings.
 * - Never prints access/refresh tokens in `toString()`.
 */
enum class RavnexAppId(val id: String, val displayName: String, val oauthScheme: String) {
    CLIP("ravnex-clip", "RAVNEX Clip", "ravnexclip"),
    EDIT("ravnex-edit", "RAVNEX Edit", "ravnexedit"),
    KARAR("ravnex-karar", "RAVNEX Karar", "ravnexkarar"),
    TOOLS("ravnex-tools", "RAVNEX Tools", "ravnextools"),
    WEB("ravnex-web", "RAVNEX Web", "https");

    companion object {
        fun fromId(id: String?): RavnexAppId? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

enum class CloudBackendStatus(val labelTr: String) {
    NOT_PROVISIONED("Bulut Sunucusu Yapılandırılmadı (Yerel Mod Aktif)"),
    ALL_CLOUD_OFF("Tüm Bulut İşlemleri Kapalı (Ana Kilit Aktif)"),
    CONFIGURED_SIGNED_OUT("Sunucu Hazır · Oturum Kapalı"),
    SIGNED_IN("RAVNEX Hesabı Bağlı"),
    SESSION_EXPIRED("Oturum Süresi Doldu · Yeniden Giriş Gerekli"),
    PAUSED_OR_QUOTA("Bulut Duraklatıldı veya Kota Sınırında (Yerel Çalışma Sürüyor)")
}

data class EndpointValidationResult(
    val valid: Boolean,
    val errorTr: String? = null
)

data class RavnexCloudEndpointConfig(
    val projectUrl: String,
    val publishableKey: String,
    val storageBucket: String = DEFAULT_STORAGE_BUCKET,
    val oauthRedirectUri: String = DEFAULT_OAUTH_REDIRECT_URI
) {
    val normalizedUrl: String
        get() = projectUrl.trim().trimEnd('/')

    fun validate(allowLoopbackHttp: Boolean = false): EndpointValidationResult {
        val rawUrl = normalizedUrl
        val rawKey = publishableKey.trim()
        if (rawUrl.isBlank()) {
            return EndpointValidationResult(false, "Supabase Proje URL'si boş olamaz.")
        }
        val uri = runCatching { URI(rawUrl) }.getOrNull()
            ?: return EndpointValidationResult(false, "Geçersiz Proje URL formatı.")
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val isLoopback = host == "127.0.0.1" || host == "localhost"
        if (scheme != "https" && !(allowLoopbackHttp && scheme == "http" && isLoopback)) {
            return EndpointValidationResult(false, "Güvenlik gereği yalnızca HTTPS proje adresleri kabul edilir.")
        }
        if (host.isBlank()) {
            return EndpointValidationResult(false, "Proje URL'sinde geçerli bir alan adı bulunamadı.")
        }
        if (rawKey.length < 16) {
            return EndpointValidationResult(false, "Publishable / anon anahtarı eksik veya çok kısa.")
        }
        if (containsForbiddenServerSecret(rawUrl) || containsForbiddenServerSecret(rawKey)) {
            return EndpointValidationResult(
                false,
                "GÜVENLİK ENGELİ: service_role / secret anahtarları veya PostgreSQL bağlantı dizeleri istemci uygulamasına girilemez."
            )
        }
        if (storageBucket.isBlank() || !BUCKET_REGEX.matches(storageBucket)) {
            return EndpointValidationResult(false, "Geçersiz özel depolama kovası (bucket) adı.")
        }
        return EndpointValidationResult(true)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("projectUrl", normalizedUrl)
        .put("publishableKey", publishableKey.trim())
        .put("storageBucket", storageBucket.trim().ifEmpty { DEFAULT_STORAGE_BUCKET })
        .put("oauthRedirectUri", oauthRedirectUri.trim().ifEmpty { DEFAULT_OAUTH_REDIRECT_URI })

    override fun toString(): String =
        "RavnexCloudEndpointConfig(url=$normalizedUrl, bucket=$storageBucket, keyLen=${publishableKey.length})"

    companion object {
        const val DEFAULT_STORAGE_BUCKET = "ravnex-private-assets"
        const val DEFAULT_OAUTH_REDIRECT_URI = "ravnexclip://oauth/ravnex"
        private val BUCKET_REGEX = Regex("^[a-z0-9][a-z0-9\\-_]{2,62}$")
        private val FORBIDDEN_PATTERNS = listOf(
            Regex("service_role", RegexOption.IGNORE_CASE),
            Regex("sb_secret_", RegexOption.IGNORE_CASE),
            Regex("^postgres(ql)?://", RegexOption.IGNORE_CASE)
        )

        fun containsForbiddenServerSecret(candidate: String): Boolean {
            val trimmed = candidate.trim()
            if (FORBIDDEN_PATTERNS.any { it.containsMatchIn(trimmed) }) return true
            // Inspect JWT payload if candidate looks like a 3-segment JWT to block embedded service_role tokens!
            val parts = trimmed.split('.')
            if (parts.size == 3 && parts[0].startsWith("eyJ")) {
                val payloadJson = runCatching {
                    val padded = parts[1].replace('-', '+').replace('_', '/')
                        .let { s -> s + "=".repeat((4 - s.length % 4) % 4) }
                    String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
                }.getOrNull()
                if (payloadJson != null) {
                    val role = runCatching { JSONObject(payloadJson).optString("role", "") }.getOrDefault("")
                    if (role.equals("service_role", ignoreCase = true) || role.equals("supabase_admin", ignoreCase = true)) {
                        return true
                    }
                }
            }
            return false
        }

        fun fromJson(o: JSONObject): RavnexCloudEndpointConfig? {
            val url = o.optString("projectUrl", "").trim()
            val key = o.optString("publishableKey", "").trim()
            if (url.isBlank() || key.isBlank()) return null
            return RavnexCloudEndpointConfig(
                projectUrl = url,
                publishableKey = key,
                storageBucket = o.optString("storageBucket", DEFAULT_STORAGE_BUCKET).trim().ifBlank { DEFAULT_STORAGE_BUCKET },
                oauthRedirectUri = o.optString("oauthRedirectUri", DEFAULT_OAUTH_REDIRECT_URI).trim().ifBlank { DEFAULT_OAUTH_REDIRECT_URI }
            )
        }
    }
}

data class RavnexAuthSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSec: Long,
    val userId: String,
    val email: String,
    val provider: String = "email",
    val endpointOrigin: String = "",
    val signedInAtMs: Long = System.currentTimeMillis()
) {
    fun isExpired(nowEpochSec: Long = System.currentTimeMillis() / 1000L, skewSec: Long = 45L): Boolean =
        expiresAtEpochSec <= (nowEpochSec + skewSec)

    fun toJson(): JSONObject = JSONObject()
        .put("accessToken", accessToken)
        .put("refreshToken", refreshToken)
        .put("expiresAtEpochSec", expiresAtEpochSec)
        .put("userId", userId)
        .put("email", email)
        .put("provider", provider)
        .put("endpointOrigin", endpointOrigin)
        .put("signedInAtMs", signedInAtMs)

    /** Never leaks raw JWT or refresh tokens into logs or crash reports. */
    override fun toString(): String =
        "RavnexAuthSession(userId=$userId, email=${maskEmail(email)}, provider=$provider, expiresAt=$expiresAtEpochSec)"

    companion object {
        fun maskEmail(email: String): String {
            val parts = email.split('@')
            if (parts.size != 2 || parts[0].length < 2) return "***"
            return "${parts[0].take(2)}***@${parts[1]}"
        }

        fun fromJson(o: JSONObject): RavnexAuthSession? {
            val access = o.optString("accessToken", "").trim()
            val uid = o.optString("userId", "").trim()
            if (access.isBlank() || uid.isBlank()) return null
            return RavnexAuthSession(
                accessToken = access,
                refreshToken = o.optString("refreshToken", "").trim(),
                expiresAtEpochSec = o.optLong("expiresAtEpochSec", 0L),
                userId = uid,
                email = o.optString("email", "").trim(),
                provider = o.optString("provider", "email").trim().ifBlank { "email" },
                endpointOrigin = o.optString("endpointOrigin", "").trim(),
                signedInAtMs = o.optLong("signedInAtMs", System.currentTimeMillis())
            )
        }
    }
}

data class RavnexCloudProfile(
    val ownerUid: String,
    val displayName: String,
    val email: String,
    val locale: String = "tr",
    val avatarStoragePath: String? = null,
    val role: String = "user",
    val accountStatus: String = "active",
    val updatedAtIso: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("owner_uid", ownerUid)
        .put("display_name", displayName)
        .put("email", email)
        .put("locale", locale)
        .put("avatar_storage_path", avatarStoragePath)
        .put("role", role)
        .put("account_status", accountStatus)
        .put("updated_at", updatedAtIso)

    companion object {
        fun fromJson(o: JSONObject): RavnexCloudProfile = RavnexCloudProfile(
            ownerUid = o.optString("owner_uid", ""),
            displayName = o.optString("display_name", "RAVNEX Kullanıcısı").trim().ifBlank { "RAVNEX Kullanıcısı" },
            email = o.optString("email", "").trim(),
            locale = o.optString("locale", "tr").trim().ifBlank { "tr" },
            avatarStoragePath = o.optString("avatar_storage_path", "").trim().takeIf { it.isNotBlank() && it != "null" },
            role = o.optString("role", "user").trim().ifBlank { "user" },
            accountStatus = o.optString("account_status", "active").trim().ifBlank { "active" },
            updatedAtIso = o.optString("updated_at", "")
        )
    }
}

data class RavnexDeviceRecord(
    val deviceId: String,
    val appId: String,
    val deviceName: String,
    val platform: String = "android",
    val appVersion: String,
    val lastSeenAtIso: String = "",
    val revokedAtIso: String? = null
) {
    val isRevoked: Boolean get() = !revokedAtIso.isNullOrBlank()

    companion object {
        fun fromJson(o: JSONObject): RavnexDeviceRecord = RavnexDeviceRecord(
            deviceId = o.optString("device_id", ""),
            appId = o.optString("app_id", RavnexAppId.CLIP.id),
            deviceName = o.optString("device_name", "Android Cihaz"),
            platform = o.optString("platform", "android"),
            appVersion = o.optString("app_version", "5.0.0"),
            lastSeenAtIso = o.optString("last_seen_at", ""),
            revokedAtIso = o.optString("revoked_at", "").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

sealed class AccountOpResult<out T> {
    data class Success<T>(val data: T, val noticeTr: String? = null) : AccountOpResult<T>()
    data class NotProvisioned(val reasonTr: String) : AccountOpResult<Nothing>()
    data class Unauthorized(val reasonTr: String) : AccountOpResult<Nothing>()
    data class RateLimitedOrQuota(
        val httpCode: Int,
        val reasonTr: String,
        val retryAfterSec: Int? = null
    ) : AccountOpResult<Nothing>()
    data class ProjectPaused(val reasonTr: String) : AccountOpResult<Nothing>()
    data class ValidationError(val reasonTr: String) : AccountOpResult<Nothing>()
    data class NetworkError(val reasonTr: String) : AccountOpResult<Nothing>()

    val isSuccess: Boolean get() = this is Success
}

data class AccountDeletionReceipt(
    val ownerUid: String,
    val affectedApps: List<RavnexAppId>,
    val remoteStatusMarked: Boolean,
    val hardDeletionRequiredServerSide: Boolean,
    val messageTr: String
)

interface RavnexAccountRepository {
    val appId: RavnexAppId
    suspend fun signUpEmail(email: String, password: String, displayName: String): AccountOpResult<RavnexAuthSession?>
    suspend fun signInEmail(email: String, password: String): AccountOpResult<RavnexAuthSession>
    suspend fun sendPasswordReset(email: String): AccountOpResult<Unit>
    suspend fun sendEmailOtp(email: String): AccountOpResult<Unit>
    suspend fun verifyEmailOtp(email: String, token: String): AccountOpResult<RavnexAuthSession>
    suspend fun exchangeOAuthPkceCode(authCode: String, codeVerifier: String): AccountOpResult<RavnexAuthSession>
    suspend fun refreshSession(refreshToken: String): AccountOpResult<RavnexAuthSession>
    suspend fun getCurrentUser(accessToken: String): AccountOpResult<RavnexAuthSession>
    suspend fun signOut(accessToken: String?): AccountOpResult<Unit>
}

interface RavnexProfileRepository {
    suspend fun fetchProfile(session: RavnexAuthSession): AccountOpResult<RavnexCloudProfile>
    suspend fun updateProfile(
        session: RavnexAuthSession,
        displayName: String,
        locale: String,
        avatarStoragePath: String? = null
    ): AccountOpResult<RavnexCloudProfile>
    suspend fun requestCrossAppAccountDeletion(
        session: RavnexAuthSession,
        confirmationPhrase: String
    ): AccountOpResult<AccountDeletionReceipt>
}

interface RavnexDeviceRegistry {
    suspend fun registerDevice(session: RavnexAuthSession, device: RavnexDeviceRecord): AccountOpResult<RavnexDeviceRecord>
    suspend fun listDevices(session: RavnexAuthSession): AccountOpResult<List<RavnexDeviceRecord>>
    suspend fun revokeDevice(session: RavnexAuthSession, deviceId: String): AccountOpResult<Unit>
}

package com.ravnex.clip.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Real HTTPS Supabase GoTrue + PostgREST client implementing shared RAVNEX Account,
 * Profile, and Multi-App Device Registry (`ravnex-account-v1`).
 *
 * Truthfulness & Safety Guarantees:
 * - Strictly returns `AccountOpResult.NotProvisioned` when no valid endpoint is configured.
 * - Immediately blocks all network traffic when `isAllCloudOff()` returns true.
 * - Always attaches `x-ravnex-app-id: <appId.id>` so PostgreSQL RLS isolates cross-app rows.
 * - Never embeds or transmits `service_role` keys; never modifies `role` or `owner_uid`.
 * - Clearly surfaces Supabase Free Plan limitations (429 / 2 auth emails per hr / 7-day inactivity pause).
 */
class SupabaseAuthRepository(
    override val appId: RavnexAppId = RavnexAppId.CLIP,
    private val sessionStore: RavnexKeystoreSessionStore,
    private val isAllCloudOff: () -> Boolean = { false },
    private val allowLoopbackHttp: Boolean = false,
    private val httpClient: OkHttpClient = defaultClient()
) : RavnexAccountRepository, RavnexProfileRepository, RavnexDeviceRegistry {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun requireReadyEndpoint(): Pair<RavnexCloudEndpointConfig?, AccountOpResult<Nothing>?> {
        if (isAllCloudOff()) {
            return null to AccountOpResult.ValidationError(
                "Tüm Bulut İşlemleri Kapalı (Ana Kilit) aktif. Hesap/bulut işlemi için önce ana kilidi kapatın."
            )
        }
        val cfg = sessionStore.getEndpointConfig()
        if (cfg == null) {
            return null to AccountOpResult.NotProvisioned(
                "RAVNEX bulut sunucusu henüz yapılandırılmadı (NOT_PROVISIONED). " +
                    "Ücretsiz Supabase projenizin HTTPS URL ve Publishable Key bilgilerini girerek bağlayabilirsiniz."
            )
        }
        val validation = cfg.validate(allowLoopbackHttp = allowLoopbackHttp)
        if (!validation.valid) {
            return null to AccountOpResult.ValidationError(validation.errorTr ?: "Geçersiz sunucu yapılandırması.")
        }
        return cfg to null
    }

    fun buildGoogleOAuthPkceUrl(codeChallenge: String, state: String): AccountOpResult<String> {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return err!!
        val redirect = URLEncoder.encode(cfg.oauthRedirectUri, "UTF-8")
        val challenge = URLEncoder.encode(codeChallenge, "UTF-8")
        val st = URLEncoder.encode(state, "UTF-8")
        val url = "${cfg.normalizedUrl}/auth/v1/authorize?provider=google&redirect_to=$redirect" +
            "&code_challenge=$challenge&code_challenge_method=S256&state=$st"
        return AccountOpResult.Success(url)
    }

    override suspend fun signUpEmail(
        email: String,
        password: String,
        displayName: String
    ): AccountOpResult<RavnexAuthSession?> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val cleanEmail = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(cleanEmail)) {
            return@withContext AccountOpResult.ValidationError("Geçerli bir e-posta adresi girin.")
        }
        if (password.length < 8) {
            return@withContext AccountOpResult.ValidationError("Şifre en az 8 karakter olmalıdır.")
        }
        val body = JSONObject()
            .put("email", cleanEmail)
            .put("password", password)
            .put("data", JSONObject().put("display_name", displayName.trim().ifBlank { "RAVNEX Kullanıcısı" }.take(64)))
        executeJsonRequest(
            cfg = cfg,
            method = "POST",
            path = "/auth/v1/signup",
            body = body.toString(),
            accessToken = null,
            isAuthEmailRoute = true
        ) { raw ->
            val obj = JSONObject(raw)
            val parsedSession = parseSessionObject(obj, cfg.normalizedUrl, "email")
            if (parsedSession != null) {
                sessionStore.saveSession(parsedSession)
                AccountOpResult.Success(parsedSession, "Kayıt tamamlandı ve oturum açıldı ✓")
            } else {
                AccountOpResult.Success(
                    null,
                    "Kayıt alındı. E-posta kutunuzdaki doğrulama bağlantısını onayladıktan sonra giriş yapın."
                )
            }
        }
    }

    override suspend fun signInEmail(
        email: String,
        password: String
    ): AccountOpResult<RavnexAuthSession> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val cleanEmail = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(cleanEmail) || password.isBlank()) {
            return@withContext AccountOpResult.ValidationError("Geçerli e-posta ve şifre girin.")
        }
        val body = JSONObject().put("email", cleanEmail).put("password", password)
        executeJsonRequest(
            cfg = cfg,
            method = "POST",
            path = "/auth/v1/token?grant_type=password",
            body = body.toString(),
            accessToken = null
        ) { raw ->
            val session = parseSessionObject(JSONObject(raw), cfg.normalizedUrl, "email")
                ?: return@executeJsonRequest AccountOpResult.NetworkError("Sunucu geçerli oturum jetonu döndürmedi.")
            sessionStore.saveSession(session)
            AccountOpResult.Success(session)
        }
    }

    override suspend fun sendPasswordReset(email: String): AccountOpResult<Unit> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val cleanEmail = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(cleanEmail)) {
            return@withContext AccountOpResult.ValidationError("Geçerli bir e-posta adresi girin.")
        }
        val body = JSONObject().put("email", cleanEmail)
        executeJsonRequest(
            cfg = cfg,
            method = "POST",
            path = "/auth/v1/recover",
            body = body.toString(),
            accessToken = null,
            isAuthEmailRoute = true
        ) {
            AccountOpResult.Success(
                Unit,
                "Şifre sıfırlama bağlantısı gönderildi. (Supabase Free yerleşik SMTP saatte en fazla 2 e-posta ile sınırlıdır.)"
            )
        }
    }

    override suspend fun sendEmailOtp(email: String): AccountOpResult<Unit> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val cleanEmail = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(cleanEmail)) {
            return@withContext AccountOpResult.ValidationError("Geçerli bir e-posta adresi girin.")
        }
        val body = JSONObject().put("email", cleanEmail).put("create_user", true)
        executeJsonRequest(
            cfg = cfg,
            method = "POST",
            path = "/auth/v1/otp",
            body = body.toString(),
            accessToken = null,
            isAuthEmailRoute = true
        ) {
            AccountOpResult.Success(Unit, "Doğrulama kodu e-posta adresinize gönderildi.")
        }
    }

    override suspend fun verifyEmailOtp(email: String, token: String): AccountOpResult<RavnexAuthSession> =
        withContext(Dispatchers.IO) {
            val (cfg, err) = requireReadyEndpoint()
            if (cfg == null) return@withContext err!!
            val cleanEmail = email.trim().lowercase()
            if (!EMAIL_REGEX.matches(cleanEmail) || token.trim().length < 4) {
                return@withContext AccountOpResult.ValidationError("E-posta ve doğrulama kodunu eksiksiz girin.")
            }
            val body = JSONObject()
                .put("email", cleanEmail)
                .put("token", token.trim())
                .put("type", "email")
            executeJsonRequest(
                cfg = cfg,
                method = "POST",
                path = "/auth/v1/verify",
                body = body.toString(),
                accessToken = null
            ) { raw ->
                val session = parseSessionObject(JSONObject(raw), cfg.normalizedUrl, "email_otp")
                    ?: return@executeJsonRequest AccountOpResult.NetworkError("OTP doğrulama oturumu alınamadı.")
                sessionStore.saveSession(session)
                AccountOpResult.Success(session)
            }
        }

    override suspend fun exchangeOAuthPkceCode(
        authCode: String,
        codeVerifier: String
    ): AccountOpResult<RavnexAuthSession> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        if (authCode.isBlank() || codeVerifier.isBlank()) {
            return@withContext AccountOpResult.ValidationError("OAuth PKCE doğrulama kodu veya verifier eksik.")
        }
        val body = JSONObject()
            .put("auth_code", authCode.trim())
            .put("code_verifier", codeVerifier.trim())
        executeJsonRequest(
            cfg = cfg,
            method = "POST",
            path = "/auth/v1/token?grant_type=pkce",
            body = body.toString(),
            accessToken = null
        ) { raw ->
            val session = parseSessionObject(JSONObject(raw), cfg.normalizedUrl, "google_pkce")
                ?: return@executeJsonRequest AccountOpResult.NetworkError("Google OAuth oturum jetonu alınamadı.")
            sessionStore.saveSession(session)
            AccountOpResult.Success(session)
        }
    }

    override suspend fun refreshSession(refreshToken: String): AccountOpResult<RavnexAuthSession> =
        withContext(Dispatchers.IO) {
            val (cfg, err) = requireReadyEndpoint()
            if (cfg == null) return@withContext err!!
            if (refreshToken.isBlank()) {
                return@withContext AccountOpResult.Unauthorized("Yenileme jetonu yok; yeniden giriş yapın.")
            }
            val body = JSONObject().put("refresh_token", refreshToken.trim())
            executeJsonRequest(
                cfg = cfg,
                method = "POST",
                path = "/auth/v1/token?grant_type=refresh_token",
                body = body.toString(),
                accessToken = null
            ) { raw ->
                val session = parseSessionObject(JSONObject(raw), cfg.normalizedUrl, "refresh")
                    ?: return@executeJsonRequest AccountOpResult.Unauthorized("Oturum yenilenemedi; yeniden giriş yapın.")
                sessionStore.saveSession(session)
                AccountOpResult.Success(session)
            }
        }

    override suspend fun getCurrentUser(accessToken: String): AccountOpResult<RavnexAuthSession> =
        withContext(Dispatchers.IO) {
            val (cfg, err) = requireReadyEndpoint()
            if (cfg == null) return@withContext err!!
            executeJsonRequest(
                cfg = cfg,
                method = "GET",
                path = "/auth/v1/user",
                body = null,
                accessToken = accessToken
            ) { raw ->
                val obj = JSONObject(raw)
                val uid = obj.optString("id", "").trim()
                if (uid.isBlank()) return@executeJsonRequest AccountOpResult.Unauthorized("Kullanıcı kimliği doğrulanamadı.")
                val existing = sessionStore.getSession()
                val updated = RavnexAuthSession(
                    accessToken = accessToken,
                    refreshToken = existing?.refreshToken.orEmpty(),
                    expiresAtEpochSec = existing?.expiresAtEpochSec ?: (System.currentTimeMillis() / 1000L + 3600L),
                    userId = uid,
                    email = obj.optString("email", existing?.email.orEmpty()),
                    provider = existing?.provider ?: "email",
                    endpointOrigin = cfg.normalizedUrl
                )
                sessionStore.saveSession(updated)
                AccountOpResult.Success(updated)
            }
        }

    override suspend fun signOut(accessToken: String?): AccountOpResult<Unit> = withContext(Dispatchers.IO) {
        val cfg = sessionStore.getEndpointConfig()
        if (cfg != null && !accessToken.isNullOrBlank() && !isAllCloudOff()) {
            // Best-effort server revoke; always clear local session even if offline!
            runCatching {
                val req = baseRequestBuilder(cfg, "/auth/v1/logout", accessToken)
                    .post("{}".toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().use { /* ignore offline error */ }
            }
        }
        sessionStore.clearSession()
        AccountOpResult.Success(Unit, "Oturum kapatıldı ve cihazdaki RAVNEX hesap jetonları temizlendi ✓")
    }

    /** Ensures session access token is valid, transparently refreshing if expired. */
    suspend fun ensureValidSession(): AccountOpResult<RavnexAuthSession> {
        val current = sessionStore.getSession()
            ?: return AccountOpResult.Unauthorized("Aktif RAVNEX oturumu yok.")
        if (!current.isExpired()) return AccountOpResult.Success(current)
        if (current.refreshToken.isBlank()) {
            return AccountOpResult.Unauthorized("Oturum süresi doldu; yeniden giriş yapın.")
        }
        return refreshSession(current.refreshToken)
    }

    override suspend fun fetchProfile(session: RavnexAuthSession): AccountOpResult<RavnexCloudProfile> =
        withContext(Dispatchers.IO) {
            val (cfg, err) = requireReadyEndpoint()
            if (cfg == null) return@withContext err!!
            val encodedUid = URLEncoder.encode(session.userId, "UTF-8")
            executeJsonRequest(
                cfg = cfg,
                method = "GET",
                path = "/rest/v1/profiles?owner_uid=eq.$encodedUid&select=*",
                body = null,
                accessToken = session.accessToken
            ) { raw ->
                val arr = JSONArray(raw)
                val profile = if (arr.length() > 0) {
                    RavnexCloudProfile.fromJson(arr.getJSONObject(0))
                } else {
                    RavnexCloudProfile(
                        ownerUid = session.userId,
                        displayName = session.email.substringBefore('@').ifBlank { "RAVNEX Kullanıcısı" },
                        email = session.email
                    )
                }
                sessionStore.saveCachedProfile(profile)
                AccountOpResult.Success(profile)
            }
        }

    override suspend fun updateProfile(
        session: RavnexAuthSession,
        displayName: String,
        locale: String,
        avatarStoragePath: String?
    ): AccountOpResult<RavnexCloudProfile> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val safeName = displayName.trim().take(64)
        if (safeName.isBlank()) {
            return@withContext AccountOpResult.ValidationError("Görünen ad boş olamaz.")
        }
        // Explicitly NEVER sends `role`, `owner_uid`, or `account_status` escalation fields!
        val body = JSONObject()
            .put("display_name", safeName)
            .put("locale", locale.trim().ifBlank { "tr" }.take(16))
        if (avatarStoragePath != null) {
            body.put("avatar_storage_path", avatarStoragePath)
        }
        val encodedUid = URLEncoder.encode(session.userId, "UTF-8")
        executeJsonRequest(
            cfg = cfg,
            method = "PATCH",
            path = "/rest/v1/profiles?owner_uid=eq.$encodedUid",
            body = body.toString(),
            accessToken = session.accessToken,
            extraHeaders = mapOf("Prefer" to "return=representation")
        ) { raw ->
            val arr = JSONArray(raw)
            val updated = if (arr.length() > 0) {
                RavnexCloudProfile.fromJson(arr.getJSONObject(0))
            } else {
                RavnexCloudProfile(
                    ownerUid = session.userId,
                    displayName = safeName,
                    email = session.email,
                    locale = locale,
                    avatarStoragePath = avatarStoragePath
                )
            }
            sessionStore.saveCachedProfile(updated)
            AccountOpResult.Success(updated, "Profil güncellendi ✓")
        }
    }

    override suspend fun requestCrossAppAccountDeletion(
        session: RavnexAuthSession,
        confirmationPhrase: String
    ): AccountOpResult<AccountDeletionReceipt> = withContext(Dispatchers.IO) {
        if (!confirmationPhrase.trim().equals("HESABI SIL", ignoreCase = true) &&
            !confirmationPhrase.trim().equals("DELETE ACCOUNT", ignoreCase = true)
        ) {
            return@withContext AccountOpResult.ValidationError(
                "Onay için 'HESABI SIL' yazmanız gerekir. Bu işlem tüm RAVNEX uygulamalarını (Clip, Edit, Karar, Tools, Web) etkiler."
            )
        }
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val encodedUid = URLEncoder.encode(session.userId, "UTF-8")
        val body = JSONObject().put("account_status", "deletion_requested")
        val markRes = executeJsonRequest(
            cfg = cfg,
            method = "PATCH",
            path = "/rest/v1/profiles?owner_uid=eq.$encodedUid",
            body = body.toString(),
            accessToken = session.accessToken,
            extraHeaders = mapOf("Prefer" to "return=representation")
        ) { AccountOpResult.Success(true) }

        val marked = markRes is AccountOpResult.Success
        // Revoke current device & sign out locally immediately!
        runCatching { revokeDevice(session, sessionStore.getOrCreateDeviceId()) }
        signOut(session.accessToken)
        AccountOpResult.Success(
            AccountDeletionReceipt(
                ownerUid = session.userId,
                affectedApps = RavnexAppId.entries,
                remoteStatusMarked = marked,
                hardDeletionRequiredServerSide = true,
                messageTr = if (marked) {
                    "Hesap silme talebi kaydedildi ve yerel oturum kapatıldı. " +
                        "Güvenlik gereği istemcide service_role anahtarı bulunmadığından kalıcı auth.users silme işlemi Supabase paneli veya sunucu Edge Function üzerinden tamamlanır."
                } else {
                    "Yerel oturum kapatıldı ancak sunucuya silme talebi işlenemedi; lütfen Supabase panelinden hesabı silin."
                }
            )
        )
    }

    override suspend fun registerDevice(
        session: RavnexAuthSession,
        device: RavnexDeviceRecord
    ): AccountOpResult<RavnexDeviceRecord> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireReadyEndpoint()
        if (cfg == null) return@withContext err!!
        val body = JSONObject()
            .put("owner_uid", session.userId)
            .put("app_id", appId.id)
            .put("device_id", device.deviceId)
            .put("device_name", device.deviceName.take(80))
            .put("platform", device.platform.take(24))
            .put("app_version", device.appVersion.take(32))
        executeJsonRequest(
            cfg = cfg,
            method = "POST",
            path = "/rest/v1/user_devices?on_conflict=owner_uid,app_id,device_id",
            body = body.toString(),
            accessToken = session.accessToken,
            extraHeaders = mapOf("Prefer" to "resolution=merge-duplicates,return=representation")
        ) { raw ->
            val arr = JSONArray(raw)
            val saved = if (arr.length() > 0) RavnexDeviceRecord.fromJson(arr.getJSONObject(0)) else device
            AccountOpResult.Success(saved)
        }
    }

    override suspend fun listDevices(session: RavnexAuthSession): AccountOpResult<List<RavnexDeviceRecord>> =
        withContext(Dispatchers.IO) {
            val (cfg, err) = requireReadyEndpoint()
            if (cfg == null) return@withContext err!!
            val encodedUid = URLEncoder.encode(session.userId, "UTF-8")
            val encodedApp = URLEncoder.encode(appId.id, "UTF-8")
            executeJsonRequest(
                cfg = cfg,
                method = "GET",
                path = "/rest/v1/user_devices?owner_uid=eq.$encodedUid&app_id=eq.$encodedApp&order=last_seen_at.desc",
                body = null,
                accessToken = session.accessToken
            ) { raw ->
                val arr = JSONArray(raw)
                val out = (0 until arr.length()).map { RavnexDeviceRecord.fromJson(arr.getJSONObject(it)) }
                AccountOpResult.Success(out)
            }
        }

    override suspend fun revokeDevice(session: RavnexAuthSession, deviceId: String): AccountOpResult<Unit> =
        withContext(Dispatchers.IO) {
            val (cfg, err) = requireReadyEndpoint()
            if (cfg == null) return@withContext err!!
            val encodedUid = URLEncoder.encode(session.userId, "UTF-8")
            val encodedApp = URLEncoder.encode(appId.id, "UTF-8")
            val encodedDev = URLEncoder.encode(deviceId, "UTF-8")
            val body = JSONObject().put("revoked_at", java.time.Instant.now().toString())
            executeJsonRequest(
                cfg = cfg,
                method = "PATCH",
                path = "/rest/v1/user_devices?owner_uid=eq.$encodedUid&app_id=eq.$encodedApp&device_id=eq.$encodedDev",
                body = body.toString(),
                accessToken = session.accessToken
            ) {
                AccountOpResult.Success(Unit, "Cihaz kaydı iptal edildi ✓")
            }
        }

    private fun baseRequestBuilder(
        cfg: RavnexCloudEndpointConfig,
        path: String,
        accessToken: String?,
        extraHeaders: Map<String, String> = emptyMap()
    ): Request.Builder {
        val builder = Request.Builder()
            .url("${cfg.normalizedUrl}$path")
            .header("apikey", cfg.publishableKey.trim())
            .header("Accept", "application/json")
            .header("x-ravnex-app-id", appId.id)
        if (!accessToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return builder
    }

    private fun <T> executeJsonRequest(
        cfg: RavnexCloudEndpointConfig,
        method: String,
        path: String,
        body: String?,
        accessToken: String?,
        extraHeaders: Map<String, String> = emptyMap(),
        isAuthEmailRoute: Boolean = false,
        onSuccess: (String) -> AccountOpResult<T>
    ): AccountOpResult<T> {
        val reqBuilder = baseRequestBuilder(cfg, path, accessToken, extraHeaders)
        when (method) {
            "GET" -> reqBuilder.get()
            "POST" -> reqBuilder.post((body ?: "{}").toRequestBody(jsonMediaType))
            "PATCH" -> reqBuilder.patch((body ?: "{}").toRequestBody(jsonMediaType))
            "DELETE" -> if (body != null) reqBuilder.delete(body.toRequestBody(jsonMediaType)) else reqBuilder.delete()
            else -> reqBuilder.method(method, body?.toRequestBody(jsonMediaType))
        }
        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    runCatching { onSuccess(raw) }.getOrElse { e ->
                        AccountOpResult.NetworkError("Sunucu yanıtı işlenemedi: ${e.message ?: "geçersiz JSON"}")
                    }
                } else {
                    mapHttpError(resp.code, raw, resp.header("Retry-After")?.toIntOrNull(), isAuthEmailRoute)
                }
            }
        } catch (e: Exception) {
            AccountOpResult.NetworkError("Ağ bağlantısı kurulamadı (yerel çalışma kesintisiz sürer): ${e.message ?: "ağ hatası"}")
        }
    }

    private fun mapHttpError(
        code: Int,
        body: String,
        retryAfterSec: Int?,
        isAuthEmailRoute: Boolean
    ): AccountOpResult<Nothing> {
        val msg = extractErrorMessage(body)
        if (code == 540 || msg.contains("paused", ignoreCase = true) || msg.contains("inactive", ignoreCase = true)) {
            return AccountOpResult.ProjectPaused(
                "Supabase projesi 7 gün hareketsizlik nedeniyle duraklatılmış görünüyor (HTTP $code). " +
                    "Supabase panelinden 'Restore project' yaparak tekrar aktif edebilirsiniz; yerel verileriniz güvende."
            )
        }
        return when (code) {
            401 -> AccountOpResult.Unauthorized("Oturum yetkisiz veya süresi doldu (HTTP 401): $msg")
            403 -> AccountOpResult.Unauthorized("Erişim RLS/yetki politikası tarafından reddedildi (HTTP 403): $msg")
            402 -> AccountOpResult.RateLimitedOrQuota(
                402,
                "Bulut kota veya plan sınırına ulaşıldı (HTTP 402). Senkronizasyon duraklatıldı; yerel çalışma devam eder."
            )
            429 -> AccountOpResult.RateLimitedOrQuota(
                429,
                if (isAuthEmailRoute) {
                    "E-posta gönderim hız sınırına ulaşıldı (HTTP 429). Supabase Free yerleşik SMTP saatte 2 e-posta ile sınırlıdır; biraz bekleyin veya özel SMTP tanımlayın."
                } else {
                    "İstek hız sınırına ulaşıldı (HTTP 429). Kısa süre sonra otomatik yeniden denenecek."
                },
                retryAfterSec = retryAfterSec
            )
            in 400..499 -> AccountOpResult.ValidationError("İstek reddedildi (HTTP $code): $msg")
            else -> AccountOpResult.NetworkError("Sunucu geçici olarak yanıt veremedi (HTTP $code): $msg")
        }
    }

    private fun parseSessionObject(obj: JSONObject, endpointOrigin: String, provider: String): RavnexAuthSession? {
        val access = obj.optString("access_token", "").trim()
        val refresh = obj.optString("refresh_token", "").trim()
        val userObj = obj.optJSONObject("user")
        val uid = userObj?.optString("id", "")?.trim().orEmpty()
        val email = userObj?.optString("email", "")?.trim().orEmpty()
        if (access.isBlank() || uid.isBlank()) return null
        val expiresAt = obj.optLong("expires_at", 0L).takeIf { it > 0L }
            ?: (System.currentTimeMillis() / 1000L + obj.optLong("expires_in", 3600L).coerceAtLeast(60L))
        return RavnexAuthSession(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSec = expiresAt,
            userId = uid,
            email = email,
            provider = provider,
            endpointOrigin = endpointOrigin
        )
    }

    private fun extractErrorMessage(raw: String): String {
        val parsed = runCatching {
            val o = JSONObject(raw)
            o.optString("msg", "").ifBlank {
                o.optString("error_description", "").ifBlank {
                    o.optString("message", "").ifBlank { o.optString("error", "") }
                }
            }
        }.getOrNull()
        return (parsed?.takeIf { it.isNotBlank() } ?: raw.take(140)).ifBlank { "bilinmeyen hata" }
    }

    companion object {
        private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

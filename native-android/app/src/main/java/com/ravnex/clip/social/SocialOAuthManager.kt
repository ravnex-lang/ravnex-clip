package com.ravnex.clip.social

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.ModelCatalog
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Explicit social auth state — NEVER conflates manual token paste with real OAuth 2.0 PKCE! */
enum class SocialAuthMode(val id: String, val labelTr: String) {
    NOT_CONFIGURED("not_configured", "Bağlı Değil"),
    OAUTH_CONNECTED("oauth_connected", "OAuth 2.0 PKCE Bağlı ✓"),
    TOKEN_PASTED("token_pasted", "Manuel Erişim Belirteci (Geçici)");

    companion object {
        fun fromId(id: String?): SocialAuthMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true) } ?: NOT_CONFIGURED
    }
}

data class YouTubeChannelInfo(
    val ok: Boolean,
    val channelId: String = "",
    val title: String = "",
    val customUrl: String = "",
    val subscriberCount: Long = 0L,
    val videoCount: Long = 0L,
    val messageTr: String = ""
)

data class OAuthTokenOutcome(
    val ok: Boolean,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresInSec: Long = 0L,
    val httpCode: Int = 0,
    val messageTr: String = ""
)

/**
 * V4.9.2 Real Google / YouTube OAuth 2.0 PKCE Client & Channel Verifier (A09):
 *  - ZERO hardcoded OAuth client secrets or fabricated credentials!
 *  - User configures their own Google Cloud Android/Installed OAuth Client ID (stored encrypted in [ApiKeyStore]).
 *  - Builds standard RFC 7636 PKCE (`S256`) authorization URL with CSRF `state`, launches Chrome Custom Tabs,
 *    handles `ravnexclip://oauth/youtube?code=...&state=...`, exchanges code for access+refresh tokens,
 *    refreshes expired tokens, revokes tokens cleanly, and verifies the authenticated channel via
 *    official `GET /youtube/v3/channels?part=snippet,statistics&mine=true`.
 */
object SocialOAuthManager {

    const val REDIRECT_URI = "ravnexclip://oauth/youtube"
    const val GOOGLE_AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    const val GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
    const val GOOGLE_REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"
    const val YOUTUBE_API_BASE = "https://www.googleapis.com/youtube/v3"

    const val SCOPE_YOUTUBE_UPLOAD = "https://www.googleapis.com/auth/youtube.upload"
    const val SCOPE_YOUTUBE_READONLY = "https://www.googleapis.com/auth/youtube.readonly"
    const val SCOPE_YT_ANALYTICS_READONLY = "https://www.googleapis.com/auth/yt-analytics.readonly"

    /** Pure-Kotlin RFC 7636 PKCE verifier/challenge + CSRF state generator (100% JVM unit-testable!). */
    fun generatePkceBundle(): Triple<String, String, String> {
        val rng = SecureRandom()
        val vBytes = ByteArray(48).also { rng.nextBytes(it) }
        val sBytes = ByteArray(24).also { rng.nextBytes(it) }
        val enc = Base64.getUrlEncoder().withoutPadding()
        val verifier = enc.encodeToString(vBytes)
        val state = enc.encodeToString(sBytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = enc.encodeToString(digest)
        return Triple(verifier, challenge, state)
    }

    /** Builds standard Google OAuth 2.0 PKCE URL with minimal YouTube upload + readonly scopes. */
    fun buildGoogleAuthorizeUrl(
        clientId: String,
        codeChallenge: String,
        state: String,
        includeAnalyticsScope: Boolean = false,
        redirectUri: String = REDIRECT_URI
    ): String {
        val scopes = buildList {
            add(SCOPE_YOUTUBE_UPLOAD)
            add(SCOPE_YOUTUBE_READONLY)
            if (includeAnalyticsScope) add(SCOPE_YT_ANALYTICS_READONLY)
        }.joinToString(" ")
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        return "$GOOGLE_AUTH_ENDPOINT" +
            "?client_id=${enc(clientId.trim())}" +
            "&redirect_uri=${enc(redirectUri)}" +
            "&response_type=code" +
            "&scope=${enc(scopes)}" +
            "&code_challenge=${enc(codeChallenge)}" +
            "&code_challenge_method=S256" +
            "&access_type=offline" +
            "&prompt=consent" +
            "&state=${enc(state)}"
    }

    /** Starts real Chrome Custom Tabs OAuth 2.0 PKCE flow; returns false with reason if Client ID is not configured. */
    fun launchYouTubeOAuthFlow(
        context: Context,
        keyStore: ApiKeyStore,
        includeAnalyticsScope: Boolean = false
    ): Pair<Boolean, String> {
        val clientId = keyStore.getYouTubeOAuthClientId()?.trim().orEmpty()
        if (clientId.isBlank()) {
            return false to "Önce Google Cloud OAuth İstemci Kimliğinizi (Client ID) girin. Gömülü sahte OAuth anahtarı kullanılmaz."
        }
        val (verifier, challenge, state) = generatePkceBundle()
        keyStore.saveYouTubePendingPkce(verifier, state)
        val url = buildGoogleAuthorizeUrl(clientId, challenge, state, includeAnalyticsScope)
        return runCatching {
            val intent = CustomTabsIntent.Builder().setShowTitle(true).build()
            intent.launchUrl(context, Uri.parse(url))
            true to "Google OAuth PKCE tarayıcıda açıldı; onayladıktan sonra uygulamaya otomatik dönülecektir."
        }.getOrElse { e ->
            false to "Tarayıcı açılamadı: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Handles `ravnexclip://oauth/youtube?code=...&state=...` with strict CSRF state check & code exchange. */
    fun handleCallbackUri(
        callbackUri: Uri,
        keyStore: ApiKeyStore,
        tokenEndpoint: String = GOOGLE_TOKEN_ENDPOINT,
        http: OkHttpClient = ModelCatalog.defaultClient()
    ): OAuthTokenOutcome {
        val err = callbackUri.getQueryParameter("error")
        if (!err.isNullOrBlank()) {
            keyStore.clearYouTubePendingPkce()
            return OAuthTokenOutcome(false, messageTr = "Google OAuth iptal edildi veya reddedildi: $err")
        }
        val code = callbackUri.getQueryParameter("code")?.trim().orEmpty()
        val returnedState = callbackUri.getQueryParameter("state")?.trim().orEmpty()
        val (savedVerifier, savedState) = keyStore.consumeYouTubePendingPkce()
        if (code.isBlank() || savedVerifier.isNullOrBlank() || savedState.isNullOrBlank()) {
            return OAuthTokenOutcome(false, messageTr = "Eksik OAuth yetkilendirme kodu veya PKCE doğrulayıcısı.")
        }
        if (returnedState != savedState) {
            return OAuthTokenOutcome(false, messageTr = "CSRF güvenlik durumu (state) eşleşmedi; yanıt güvenlik gereği reddedildi.")
        }
        val clientId = keyStore.getYouTubeOAuthClientId()?.trim().orEmpty()
        if (clientId.isBlank()) {
            return OAuthTokenOutcome(false, messageTr = "OAuth Client ID bulunamadı.")
        }
        val res = exchangeAuthorizationCode(
            clientId = clientId,
            code = code,
            codeVerifier = savedVerifier,
            redirectUri = REDIRECT_URI,
            tokenEndpoint = tokenEndpoint,
            http = http
        )
        if (res.ok && !res.accessToken.isNullOrBlank()) {
            keyStore.setYouTubeAccessToken(res.accessToken)
            res.refreshToken?.takeIf { it.isNotBlank() }?.let { keyStore.setYouTubeRefreshToken(it) }
            keyStore.setYouTubeAuthMode(SocialAuthMode.OAUTH_CONNECTED)
        }
        return res
    }

    /** Exchanges PKCE authorization code for OAuth access + refresh tokens (injectable endpoint for MockWebServer tests!). */
    fun exchangeAuthorizationCode(
        clientId: String,
        code: String,
        codeVerifier: String,
        redirectUri: String = REDIRECT_URI,
        tokenEndpoint: String = GOOGLE_TOKEN_ENDPOINT,
        http: OkHttpClient = ModelCatalog.defaultClient()
    ): OAuthTokenOutcome {
        val form = FormBody.Builder()
            .add("client_id", clientId.trim())
            .add("code", code.trim())
            .add("code_verifier", codeVerifier.trim())
            .add("grant_type", "authorization_code")
            .add("redirect_uri", redirectUri)
            .build()
        return executeTokenRequest(tokenEndpoint, form, http)
    }

    /** Refreshes an expired OAuth access token using a stored refresh_token. */
    fun refreshAccessToken(
        clientId: String,
        refreshToken: String,
        tokenEndpoint: String = GOOGLE_TOKEN_ENDPOINT,
        http: OkHttpClient = ModelCatalog.defaultClient()
    ): OAuthTokenOutcome {
        if (clientId.isBlank() || refreshToken.isBlank()) {
            return OAuthTokenOutcome(false, messageTr = "Yenileme için Client ID ve refresh_token gerekli.")
        }
        val form = FormBody.Builder()
            .add("client_id", clientId.trim())
            .add("refresh_token", refreshToken.trim())
            .add("grant_type", "refresh_token")
            .build()
        return executeTokenRequest(tokenEndpoint, form, http)
    }

    /** Revokes an active access/refresh token cleanly against Google's official revoke endpoint. */
    fun revokeToken(
        token: String,
        revokeEndpoint: String = GOOGLE_REVOKE_ENDPOINT,
        http: OkHttpClient = ModelCatalog.defaultClient()
    ): Pair<Boolean, String> {
        if (token.isBlank()) return true to "Kayıtlı belirteç yoktu; yerel oturum temizlendi."
        return try {
            val form = FormBody.Builder().add("token", token.trim()).build()
            val req = Request.Builder().url(revokeEndpoint).post(form).build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) true to "Google OAuth belirteci uzaktan iptal edildi ve yerel kasa temizlendi ✓"
                else false to "Sunucu iptal yanıtı HTTP ${resp.code} (yerel belirteç yine de silindi)."
            }
        } catch (e: Exception) {
            false to "Uzak iptal isteği başarısız (${e.javaClass.simpleName}); yerel belirteç temizlendi."
        }
    }

    /** Calls official YouTube Data API v3 `channels.list?part=snippet,statistics&mine=true` to verify connected channel! */
    fun fetchMyYouTubeChannel(
        accessToken: String,
        apiBaseUrl: String = YOUTUBE_API_BASE,
        http: OkHttpClient = ModelCatalog.defaultClient()
    ): YouTubeChannelInfo {
        if (accessToken.isBlank()) {
            return YouTubeChannelInfo(false, messageTr = "YouTube erişim belirteci bulunamadı.")
        }
        return try {
            val req = Request.Builder()
                .url("${apiBaseUrl.trimEnd('/')}/channels?part=snippet,statistics&mine=true")
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return YouTubeChannelInfo(false, messageTr = "YouTube kanal doğrulama hatası (HTTP ${resp.code}): ${raw.take(160)}")
                }
                val root = JSONObject(raw)
                val item = root.optJSONArray("items")?.optJSONObject(0)
                    ?: return YouTubeChannelInfo(false, messageTr = "Bu Google hesabında aktif YouTube kanalı bulunamadı.")
                val snippet = item.optJSONObject("snippet")
                val stats = item.optJSONObject("statistics")
                val chId = item.optString("id", "")
                val title = snippet?.optString("title", "").orEmpty().ifBlank { "YouTube Kanalı" }
                val handle = snippet?.optString("customUrl", "").orEmpty()
                val subs = stats?.optString("subscriberCount", "0")?.toLongOrNull() ?: 0L
                val vids = stats?.optString("videoCount", "0")?.toLongOrNull() ?: 0L
                YouTubeChannelInfo(
                    ok = true,
                    channelId = chId,
                    title = title,
                    customUrl = handle,
                    subscriberCount = subs,
                    videoCount = vids,
                    messageTr = "Doğrulandı: $title ${if (handle.isNotBlank()) "($handle)" else ""} · $vids video ✓"
                )
            }
        } catch (e: Exception) {
            YouTubeChannelInfo(false, messageTr = "Kanal doğrulama ağ hatası: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun executeTokenRequest(endpoint: String, form: FormBody, http: OkHttpClient): OAuthTokenOutcome {
        return try {
            val req = Request.Builder().url(endpoint).post(form).build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return OAuthTokenOutcome(
                        ok = false,
                        httpCode = resp.code,
                        messageTr = "OAuth belirteç değişimi başarısız (HTTP ${resp.code}): ${raw.take(180)}"
                    )
                }
                val j = JSONObject(raw)
                val access = j.optString("access_token", "").trim()
                val refresh = j.optString("refresh_token", "").trim().takeIf { it.isNotEmpty() }
                val exp = j.optLong("expires_in", 3600L)
                if (access.isBlank()) {
                    return OAuthTokenOutcome(false, httpCode = resp.code, messageTr = "OAuth yanıtında access_token yok.")
                }
                OAuthTokenOutcome(
                    ok = true,
                    accessToken = access,
                    refreshToken = refresh,
                    expiresInSec = exp,
                    httpCode = resp.code,
                    messageTr = "YouTube OAuth 2.0 PKCE bağlantısı tamamlandı ✓"
                )
            }
        } catch (e: Exception) {
            OAuthTokenOutcome(false, messageTr = "OAuth ağ hatası: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

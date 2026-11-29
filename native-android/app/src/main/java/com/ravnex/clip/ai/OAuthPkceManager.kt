package com.ravnex.clip.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Implements RFC 7636 OAuth 2.0 PKCE (S256) for OpenRouter so users can sign in with their
 * OpenRouter account in 1 tap (Chrome Custom Tabs -> ravnexclip://oauth/openrouter?code=...)
 * without manually copying API keys, and access free (:free) & paid multi-provider models.
 */
class OAuthPkceManager(
    private val keyStore: ApiKeyStore,
    private val http: OkHttpClient = ModelCatalog.defaultClient()
) {

    companion object {
        const val CALLBACK_URI = "ravnexclip://oauth/openrouter"
        private const val OPENROUTER_AUTH_URL = "https://openrouter.ai/auth"
        private const val OPENROUTER_EXCHANGE_URL = "https://openrouter.ai/api/v1/auth/keys"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * Pure-JVM testable OAuth 2.0 callback validator (Section 14 security hardening):
         * Strictly verifies scheme (`ravnexclip`), host (`oauth`), exact path (`/openrouter`),
         * non-blank `code`, and constant-time CSRF `state` match!
         */
        fun validateCallback(
            scheme: String?,
            host: String?,
            path: String?,
            code: String?,
            returnedState: String?,
            expectedState: String?
        ): Result<String> {
            if (!scheme.equals("ravnexclip", ignoreCase = true) || !host.equals("oauth", ignoreCase = true)) {
                return Result.failure(SecurityException("Geçersiz OAuth yönlendirme şeması."))
            }
            if (path != "/openrouter") {
                return Result.failure(SecurityException("Beklenmeyen OAuth geri dönüş yolu: $path"))
            }
            val cleanCode = code?.trim().orEmpty()
            if (cleanCode.length < 4) {
                return Result.failure(IllegalArgumentException("OAuth yetkilendirme kodu eksik."))
            }
            val exp = expectedState?.trim().orEmpty()
            val ret = returnedState?.trim().orEmpty()
            if (exp.isEmpty() || ret.isEmpty() ||
                !MessageDigest.isEqual(exp.toByteArray(Charsets.UTF_8), ret.toByteArray(Charsets.UTF_8))
            ) {
                return Result.failure(SecurityException("OAuth state doğrulaması başarısız (CSRF koruması). Lütfen girişi yeniden başlatın."))
            }
            return Result.success(cleanCode)
        }
    }

    /** Generates a 32-byte cryptographically random PKCE verifier and S256 challenge. */
    fun generateVerifierAndChallenge(): Pair<String, String> {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = encodeUrlSafe(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = encodeUrlSafe(digest)
        return verifier to challenge
    }

    /** Generates a 24-byte cryptographically random OAuth CSRF state nonce. */
    fun generateStateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return encodeUrlSafe(bytes)
    }

    private fun encodeUrlSafe(bytes: ByteArray): String = try {
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    } catch (_: Throwable) {
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** Opens OpenRouter OAuth PKCE authorization screen in a secure Chrome Custom Tab with CSRF state protection. */
    fun startOpenRouterSignIn(context: Context) {
        val (verifier, challenge) = generateVerifierAndChallenge()
        val state = generateStateToken()
        keyStore.savePkceVerifier(Provider.OPENROUTER, verifier)
        keyStore.saveOAuthState(Provider.OPENROUTER, state)
        val callbackWithState = Uri.parse(CALLBACK_URI).buildUpon()
            .appendQueryParameter("state", state)
            .build()
            .toString()
        val authUri = Uri.parse(OPENROUTER_AUTH_URL).buildUpon()
            .appendQueryParameter("callback_url", callbackWithState)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
        openUrl(context, authUri.toString())
    }

    /** Validates callback URI (scheme/host/path/CSRF state) then exchanges the authorization code via PKCE. */
    fun exchangeOpenRouterCallback(uri: Uri): String {
        val expectedState = keyStore.consumeOAuthState(Provider.OPENROUTER)
        val validatedCode = validateCallback(
            scheme = uri.scheme,
            host = uri.host,
            path = uri.path,
            code = uri.getQueryParameter("code"),
            returnedState = uri.getQueryParameter("state"),
            expectedState = expectedState
        ).getOrElse { throw it }
        return exchangeOpenRouterCode(validatedCode)
    }

    /** Exchanges the authorization code received via ravnexclip://oauth/openrouter?code=... for a user API key. */
    fun exchangeOpenRouterCode(code: String): String {
        val verifier = keyStore.consumePkceVerifier(Provider.OPENROUTER)
            ?: throw IllegalStateException("OAuth PKCE oturumu bulunamadı; tekrar giriş başlatın.")

        val payload = JSONObject()
            .put("code", code)
            .put("code_verifier", verifier)
            .put("code_challenge_method", "S256")
            .toString()

        val req = Request.Builder()
            .url(OPENROUTER_EXCHANGE_URL)
            .post(payload.toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .build()

        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiException(Provider.OPENROUTER, resp.code, body.take(250))
            }
            val key = JSONObject(body).optString("key", "").trim()
            if (key.isEmpty()) throw IllegalStateException("OpenRouter anahtar döndürmedi.")
            keyStore.set(Provider.OPENROUTER, key, viaOAuth = true)
            return key
        }
    }

    fun openUrl(context: Context, url: String) {
        val uri = Uri.parse(url)
        try {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
        } catch (_: Throwable) {
            val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        }
    }
}

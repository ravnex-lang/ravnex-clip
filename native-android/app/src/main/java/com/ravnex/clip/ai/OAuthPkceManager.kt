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
    }

    /** Generates a 32-byte cryptographically random PKCE verifier and S256 challenge. */
    fun generateVerifierAndChallenge(): Pair<String, String> {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return verifier to challenge
    }

    /** Opens OpenRouter OAuth PKCE authorization screen in a secure Chrome Custom Tab. */
    fun startOpenRouterSignIn(context: Context) {
        val (verifier, challenge) = generateVerifierAndChallenge()
        keyStore.savePkceVerifier(Provider.OPENROUTER, verifier)
        val authUri = Uri.parse(OPENROUTER_AUTH_URL).buildUpon()
            .appendQueryParameter("callback_url", CALLBACK_URI)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
        openUrl(context, authUri.toString())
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

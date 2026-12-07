package com.ravnex.clip.sync

import com.ravnex.clip.account.AccountOpResult
import com.ravnex.clip.account.RavnexAppId
import com.ravnex.clip.account.RavnexAuthSession
import com.ravnex.clip.account.RavnexKeystoreSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

enum class PrivateAssetKind(val folder: String) {
    AVATARS("avatars"),
    LOGOS("logos"),
    COVERS("covers"),
    MANIFESTS("manifests")
}

data class PrivateAssetUploadReceipt(
    val storagePath: String,
    val mimeType: String,
    val sizeBytes: Int,
    val sha256Hex: String
)

/**
 * Private Storage client for Supabase bucket `ravnex-private-assets` (`public = false`).
 *
 * Security invariants mirrored from PostgreSQL RLS:
 * - Canonical owner+app scoped path: `<ownerUid>/<appId>/<assetKind>/<safeFileName>`.
 * - Blocks path traversal (`..`, `\`, leading `/`, null bytes).
 * - Blocks raw videos and oversized files (strict max 5 MiB).
 * - Strictly requires `optInSmallPrivateAssets == true` (except user-triggered profile avatar) and `!allCloudOff`.
 */
class SupabaseCloudStorageRepository(
    private val appId: RavnexAppId = RavnexAppId.CLIP,
    private val sessionStore: RavnexKeystoreSessionStore,
    private val isAllCloudOff: () -> Boolean = { false },
    private val allowLoopbackHttp: Boolean = false,
    private val httpClient: OkHttpClient = defaultClient()
) {

    fun buildSafeObjectPath(
        ownerUid: String,
        kind: PrivateAssetKind,
        fileName: String
    ): Result<String> {
        val cleanUid = ownerUid.trim()
        val cleanName = fileName.trim()
        if (cleanUid.isBlank() || cleanUid.contains('/') || cleanUid.contains("..")) {
            return Result.failure(IllegalArgumentException("Geçersiz kullanıcı kimliği."))
        }
        if (cleanName.isBlank() || cleanName.contains("..") || cleanName.contains('/') ||
            cleanName.contains('\\') || cleanName.contains('\u0000') || !SAFE_FILENAME_REGEX.matches(cleanName)
        ) {
            return Result.failure(IllegalArgumentException("Güvenlik engeli: geçersiz dosya adı ('$cleanName')."))
        }
        return Result.success("$cleanUid/${appId.id}/${kind.folder}/$cleanName")
    }

    fun validateAsset(bytes: ByteArray, mimeType: String, fileName: String): String? {
        val cleanMime = mimeType.trim().lowercase()
        if (bytes.isEmpty()) return "Boş dosya yüklenemez."
        if (bytes.size > MAX_ASSET_BYTES) {
            return "Dosya boyutu 5 MB sınırını aşıyor (${bytes.size / 1024} KB). Video ve büyük medya dosyaları buluta yüklenmez."
        }
        if (cleanMime !in ALLOWED_MIME_TYPES) {
            return "Desteklenmeyen dosya türü ('$cleanMime'). Yalnızca PNG, JPEG, WebP ve JSON kabul edilir."
        }
        if (fileName.contains("..") || fileName.contains('/') || fileName.contains('\\')) {
            return "Güvenlik engeli: dosya yolunda '..' veya dizin ayracı bulunamaz."
        }
        return null
    }

    suspend fun uploadPrivateAsset(
        session: RavnexAuthSession,
        kind: PrivateAssetKind,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        smallAssetsOptIn: Boolean
    ): AccountOpResult<PrivateAssetUploadReceipt> = withContext(Dispatchers.IO) {
        if (isAllCloudOff()) {
            return@withContext AccountOpResult.ValidationError("Tüm Bulut İşlemleri Kapalı — dosya yüklenemez.")
        }
        if (kind != PrivateAssetKind.AVATARS && !smallAssetsOptIn) {
            return@withContext AccountOpResult.ValidationError(
                "Küçük özel varlık yükleme izni kapalı. Logo/kapak senkronizasyonu için ayrı izni açın."
            )
        }
        val cfg = sessionStore.getEndpointConfig()
            ?: return@withContext AccountOpResult.NotProvisioned("RAVNEX bulut sunucusu yapılandırılmadı.")
        val cfgVal = cfg.validate(allowLoopbackHttp = allowLoopbackHttp)
        if (!cfgVal.valid) return@withContext AccountOpResult.ValidationError(cfgVal.errorTr ?: "Geçersiz yapılandırma.")

        validateAsset(bytes, mimeType, fileName)?.let { err ->
            return@withContext AccountOpResult.ValidationError(err)
        }
        val safePath = buildSafeObjectPath(session.userId, kind, fileName).getOrElse {
            return@withContext AccountOpResult.ValidationError(it.message ?: "Geçersiz yol.")
        }
        val sha256 = sha256Hex(bytes)
        val req = Request.Builder()
            .url("${cfg.normalizedUrl}/storage/v1/object/${cfg.storageBucket}/$safePath")
            .header("apikey", cfg.publishableKey.trim())
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("x-ravnex-app-id", appId.id)
            .header("x-upsert", "true")
            .post(bytes.toRequestBody(mimeType.lowercase().toMediaType()))
            .build()

        try {
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    AccountOpResult.Success(
                        PrivateAssetUploadReceipt(
                            storagePath = safePath,
                            mimeType = mimeType.lowercase(),
                            sizeBytes = bytes.size,
                            sha256Hex = sha256
                        )
                    )
                } else when (resp.code) {
                    401, 403 -> AccountOpResult.Unauthorized("Özel depolama izni reddedildi (HTTP ${resp.code}).")
                    402, 413 -> AccountOpResult.RateLimitedOrQuota(resp.code, "Depolama boyut veya kota sınırı aşıldı (HTTP ${resp.code}).")
                    429 -> AccountOpResult.RateLimitedOrQuota(429, "Depolama hız sınırı aşıldı (HTTP 429).")
                    540 -> AccountOpResult.ProjectPaused("Supabase projesi duraklatılmış.")
                    else -> AccountOpResult.NetworkError("Dosya yüklenemedi (HTTP ${resp.code}): ${raw.take(120)}")
                }
            }
        } catch (e: Exception) {
            AccountOpResult.NetworkError("Özel depolama ağ hatası: ${e.message}")
        }
    }

    suspend fun createSignedDownloadUrl(
        session: RavnexAuthSession,
        storagePath: String,
        expiresInSec: Int = 900
    ): AccountOpResult<String> = withContext(Dispatchers.IO) {
        if (isAllCloudOff()) {
            return@withContext AccountOpResult.ValidationError("Tüm Bulut İşlemleri Kapalı.")
        }
        val cfg = sessionStore.getEndpointConfig()
            ?: return@withContext AccountOpResult.NotProvisioned("RAVNEX bulut sunucusu yapılandırılmadı.")
        if (storagePath.contains("..") || !storagePath.startsWith("${session.userId}/${appId.id}/")) {
            return@withContext AccountOpResult.ValidationError("Güvenlik engeli: yalnızca kendi uygulama yolunuz için imzalı URL üretilebilir.")
        }
        val clampedExpiry = expiresInSec.coerceIn(60, 3600)
        val body = JSONObject().put("expiresIn", clampedExpiry)
        val req = Request.Builder()
            .url("${cfg.normalizedUrl}/storage/v1/object/sign/${cfg.storageBucket}/$storagePath")
            .header("apikey", cfg.publishableKey.trim())
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("x-ravnex-app-id", appId.id)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        try {
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val signedPart = JSONObject(raw).optString("signedURL", "").trim()
                    if (signedPart.isBlank()) {
                        AccountOpResult.NetworkError("İmzalı indirme bağlantısı döndürülmedi.")
                    } else {
                        val fullUrl = if (signedPart.startsWith("http")) signedPart else "${cfg.normalizedUrl}/storage/v1$signedPart"
                        AccountOpResult.Success(fullUrl)
                    }
                } else {
                    AccountOpResult.Unauthorized("İmzalı URL oluşturulamadı (HTTP ${resp.code}).")
                }
            }
        } catch (e: Exception) {
            AccountOpResult.NetworkError("İmzalı URL ağ hatası: ${e.message}")
        }
    }

    companion object {
        const val MAX_ASSET_BYTES = 5 * 1024 * 1024 // 5 MiB hard cap
        val ALLOWED_MIME_TYPES = setOf("image/png", "image/jpeg", "image/webp", "application/json")
        private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._\\-]{0,120}$")

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

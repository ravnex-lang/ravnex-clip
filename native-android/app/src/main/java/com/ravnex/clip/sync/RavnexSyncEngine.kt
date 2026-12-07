package com.ravnex.clip.sync

import com.ravnex.clip.account.AccountOpResult
import com.ravnex.clip.account.RavnexAppId
import com.ravnex.clip.account.RavnexAuthSession
import com.ravnex.clip.account.RavnexCloudEndpointConfig
import com.ravnex.clip.account.RavnexKeyValueStorage
import com.ravnex.clip.account.RavnexKeystoreSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.min

enum class SyncEntityType(val wireName: String, val labelTr: String) {
    APP_PREFERENCES("app_preferences", "Uygulama Ayarları"),
    PRODUCTION_PRESET("production_preset", "Üretim Preseti"),
    BRAND_PROFILE("brand_profile", "Marka Profili"),
    PROJECT_INDEX("project_index", "Proje Dizini"),
    CLIP_METADATA("clip_metadata", "Klip Metadatası"),
    PUBLICATION_DRAFT("publication_draft", "Yayın Taslağı"),
    ASSET_INDEX("asset_index", "Küçük Özel Varlık (≤5 MB)");

    companion object {
        fun fromWire(wire: String?): SyncEntityType? =
            entries.firstOrNull { it.wireName.equals(wire?.trim(), ignoreCase = true) }
    }
}

/**
 * Granular opt-in sync & master kill-switch preferences.
 * Safe defaults: `syncEnabled = false`, `optInRawTranscripts = false`, `optInSmallPrivateAssets = false`.
 * Separate from AI `LOCAL_ONLY` mode, while `allCloudOff = true` shuts down BOTH cloud AI and cloud sync!
 */
data class RavnexSyncPreferences(
    val allCloudOff: Boolean = false,
    val syncEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val syncPreferences: Boolean = true,
    val syncPresets: Boolean = true,
    val syncBrandProfiles: Boolean = true,
    val syncProjectsAndClipMetadata: Boolean = true,
    val syncPublicationDrafts: Boolean = true,
    val optInRawTranscripts: Boolean = false,
    val optInSmallPrivateAssets: Boolean = false
) {
    fun isEntityTypeEnabled(type: SyncEntityType): Boolean {
        if (allCloudOff || !syncEnabled) return false
        return when (type) {
            SyncEntityType.APP_PREFERENCES -> syncPreferences
            SyncEntityType.PRODUCTION_PRESET -> syncPresets
            SyncEntityType.BRAND_PROFILE -> syncBrandProfiles
            SyncEntityType.PROJECT_INDEX, SyncEntityType.CLIP_METADATA -> syncProjectsAndClipMetadata
            SyncEntityType.PUBLICATION_DRAFT -> syncPublicationDrafts
            SyncEntityType.ASSET_INDEX -> optInSmallPrivateAssets
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("allCloudOff", allCloudOff)
        .put("syncEnabled", syncEnabled)
        .put("wifiOnly", wifiOnly)
        .put("syncPreferences", syncPreferences)
        .put("syncPresets", syncPresets)
        .put("syncBrandProfiles", syncBrandProfiles)
        .put("syncProjectsAndClipMetadata", syncProjectsAndClipMetadata)
        .put("syncPublicationDrafts", syncPublicationDrafts)
        .put("optInRawTranscripts", optInRawTranscripts)
        .put("optInSmallPrivateAssets", optInSmallPrivateAssets)

    companion object {
        fun fromJson(o: JSONObject): RavnexSyncPreferences = RavnexSyncPreferences(
            allCloudOff = o.optBoolean("allCloudOff", false),
            syncEnabled = o.optBoolean("syncEnabled", false),
            wifiOnly = o.optBoolean("wifiOnly", true),
            syncPreferences = o.optBoolean("syncPreferences", true),
            syncPresets = o.optBoolean("syncPresets", true),
            syncBrandProfiles = o.optBoolean("syncBrandProfiles", true),
            syncProjectsAndClipMetadata = o.optBoolean("syncProjectsAndClipMetadata", true),
            syncPublicationDrafts = o.optBoolean("syncPublicationDrafts", true),
            optInRawTranscripts = o.optBoolean("optInRawTranscripts", false),
            optInSmallPrivateAssets = o.optBoolean("optInSmallPrivateAssets", false)
        )
    }
}

class SyncSecurityViolationException(message: String) : SecurityException(message)

/**
 * Strict client-side firewall ensuring API keys, OAuth tokens, passwords, raw video files,
 * and un-consented raw transcripts can NEVER enter the cloud sync outbox!
 */
object SyncPayloadSecurityGuard {

    const val MAX_JSON_PAYLOAD_BYTES = 512 * 1024 // 512 KiB max metadata row

    private val FORBIDDEN_KEY_REGEX = Regex(
        "(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token|oauth[_-]?token|client[_-]?secret|service[_-]?role|password|passphrase|private[_-]?key|keystore|pkce[_-]?verifier|raw[_-]?video[_-]?bytes)"
    )
    private val RAW_TRANSCRIPT_KEY_REGEX = Regex(
        "(?i)^(rawTranscript|fullTranscript|raw_transcript|wordTimestamps|word_timestamps)$"
    )
    private val FORBIDDEN_VALUE_PATTERNS = listOf(
        Regex("AIza[0-9A-Za-z_\\-]{20,}"),
        Regex("sk-[0-9A-Za-z_\\-]{16,}"),
        Regex("gsk_[0-9A-Za-z_\\-]{16,}"),
        Regex("nvapi-[0-9A-Za-z_\\-]{16,}"),
        Regex("ya29\\.[0-9A-Za-z_\\-.]{16,}"),
        Regex("sb_secret_[0-9A-Za-z_\\-]{10,}"),
        Regex("^postgres(ql)?://", RegexOption.IGNORE_CASE),
        Regex("eyJ[A-Za-z0-9_\\-]{12,}\\.[A-Za-z0-9_\\-]{12,}\\.[A-Za-z0-9_\\-]{12,}")
    )
    private val FORBIDDEN_VIDEO_UPLOAD_REGEX = Regex(
        "(?i)^(video/(mp4|quicktime|x-matroska|webm)|.*\\.(mp4|mov|mkv|webm|avi))$"
    )

    fun validateOutgoingPayload(
        payload: JSONObject,
        optInRawTranscripts: Boolean
    ) {
        val serialized = payload.toString().toByteArray(Charsets.UTF_8)
        if (serialized.size > MAX_JSON_PAYLOAD_BYTES) {
            throw SyncSecurityViolationException(
                "Bulut senkronizasyon metadatası 512 KiB sınırını aşıyor (${serialized.size} bayt). Video veya büyük ikili dosyalar metadataya eklenemez."
            )
        }
        inspectObject(payload, optInRawTranscripts, path = "$")
    }

    private fun inspectObject(obj: JSONObject, optInRawTranscripts: Boolean, path: String) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val fullPath = "$path.$k"
            if (FORBIDDEN_KEY_REGEX.containsMatchIn(k)) {
                throw SyncSecurityViolationException("GÜVENLİK ENGELİ: '$fullPath' gizli anahtar/jeton alanı buluta senkronize edilemez.")
            }
            if (!optInRawTranscripts && RAW_TRANSCRIPT_KEY_REGEX.matches(k)) {
                throw SyncSecurityViolationException("İZİN ENGELİ: Ham transkript alanı ('$fullPath') ayrı transkript onayı açılmadan buluta gönderilemez.")
            }
            val value = obj.opt(k)
            inspectValue(k, value, optInRawTranscripts, fullPath)
        }
    }

    private fun inspectValue(key: String, value: Any?, optInRawTranscripts: Boolean, path: String) {
        when (value) {
            is JSONObject -> inspectObject(value, optInRawTranscripts, path)
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    inspectValue(key, value.opt(i), optInRawTranscripts, "$path[$i]")
                }
            }
            is String -> {
                val trimmed = value.trim()
                if (FORBIDDEN_VALUE_PATTERNS.any { it.containsMatchIn(trimmed) }) {
                    throw SyncSecurityViolationException("GÜVENLİK ENGELİ: '$path' içinde gizli anahtar/JWT deseni tespit edildi; bulut gönderimi durduruldu.")
                }
                if ((key.equals("mimeType", ignoreCase = true) || key.equals("mime_type", ignoreCase = true) ||
                        key.equals("uploadFile", ignoreCase = true) || key.equals("storagePath", ignoreCase = true)) &&
                    FORBIDDEN_VIDEO_UPLOAD_REGEX.matches(trimmed)
                ) {
                    throw SyncSecurityViolationException("POLİTİKA ENGELİ: Video dosyaları buluta yüklenmez ('$path' = '$trimmed').")
                }
            }
        }
    }

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

data class SyncOutboxOperation(
    val operationId: String,
    val ownerUid: String,
    val appId: String,
    val entityType: SyncEntityType,
    val entityId: String,
    val expectedRevision: Long,
    val payloadJson: String,
    val payloadHash: String,
    val isTombstone: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val attemptCount: Int = 0,
    val nextRetryAtMs: Long = 0L,
    val lastError: String? = null
) {
    fun toJson(): JSONObject = JSONObject()
        .put("operationId", operationId)
        .put("ownerUid", ownerUid)
        .put("appId", appId)
        .put("entityType", entityType.wireName)
        .put("entityId", entityId)
        .put("expectedRevision", expectedRevision)
        .put("payloadJson", payloadJson)
        .put("payloadHash", payloadHash)
        .put("isTombstone", isTombstone)
        .put("createdAtMs", createdAtMs)
        .put("attemptCount", attemptCount)
        .put("nextRetryAtMs", nextRetryAtMs)
        .put("lastError", lastError)

    companion object {
        fun fromJson(o: JSONObject): SyncOutboxOperation? {
            val type = SyncEntityType.fromWire(o.optString("entityType", "")) ?: return null
            val opId = o.optString("operationId", "").trim()
            val owner = o.optString("ownerUid", "").trim()
            val eid = o.optString("entityId", "").trim()
            if (opId.isBlank() || owner.isBlank() || eid.isBlank()) return null
            return SyncOutboxOperation(
                operationId = opId,
                ownerUid = owner,
                appId = o.optString("appId", RavnexAppId.CLIP.id),
                entityType = type,
                entityId = eid,
                expectedRevision = o.optLong("expectedRevision", 0L),
                payloadJson = o.optString("payloadJson", "{}"),
                payloadHash = o.optString("payloadHash", ""),
                isTombstone = o.optBoolean("isTombstone", false),
                createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                attemptCount = o.optInt("attemptCount", 0),
                nextRetryAtMs = o.optLong("nextRetryAtMs", 0L),
                lastError = o.optString("lastError", "").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }
}

enum class ConflictResolutionStrategy {
    KEEP_LOCAL,
    KEEP_REMOTE,
    KEEP_BOTH
}

data class SyncConflictRecord(
    val conflictId: String,
    val ownerUid: String,
    val appId: String,
    val entityType: SyncEntityType,
    val entityId: String,
    val localRevision: Long,
    val serverRevision: Long,
    val basePayloadJson: String?,
    val localPayloadJson: String,
    val serverPayloadJson: String,
    val conflictingFields: List<String>,
    val isTombstoneConflict: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("conflictId", conflictId)
        .put("ownerUid", ownerUid)
        .put("appId", appId)
        .put("entityType", entityType.wireName)
        .put("entityId", entityId)
        .put("localRevision", localRevision)
        .put("serverRevision", serverRevision)
        .put("basePayloadJson", basePayloadJson)
        .put("localPayloadJson", localPayloadJson)
        .put("serverPayloadJson", serverPayloadJson)
        .put("conflictingFields", JSONArray(conflictingFields))
        .put("isTombstoneConflict", isTombstoneConflict)
        .put("createdAtMs", createdAtMs)

    companion object {
        fun fromJson(o: JSONObject): SyncConflictRecord? {
            val type = SyncEntityType.fromWire(o.optString("entityType", "")) ?: return null
            val cid = o.optString("conflictId", "").trim()
            if (cid.isBlank()) return null
            val fieldsArr = o.optJSONArray("conflictingFields") ?: JSONArray()
            val fields = (0 until fieldsArr.length()).mapNotNull { fieldsArr.optString(it, "").takeIf { s -> s.isNotBlank() } }
            return SyncConflictRecord(
                conflictId = cid,
                ownerUid = o.optString("ownerUid", ""),
                appId = o.optString("appId", RavnexAppId.CLIP.id),
                entityType = type,
                entityId = o.optString("entityId", ""),
                localRevision = o.optLong("localRevision", 0L),
                serverRevision = o.optLong("serverRevision", 0L),
                basePayloadJson = o.optString("basePayloadJson", "").takeIf { it.isNotBlank() && it != "null" },
                localPayloadJson = o.optString("localPayloadJson", "{}"),
                serverPayloadJson = o.optString("serverPayloadJson", "{}"),
                conflictingFields = fields,
                isTombstoneConflict = o.optBoolean("isTombstoneConflict", false),
                createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
            )
        }
    }
}

sealed class FieldMergeOutcome {
    data class AutoMerged(val mergedPayload: JSONObject, val mergedFields: Set<String>) : FieldMergeOutcome()
    data class NeedsUserResolution(val conflictingFields: List<String>) : FieldMergeOutcome()
}

/**
 * Deterministic 3-way JSON field merger — ZERO blind Last-Write-Wins!
 * - Disjoint field edits relative to `basePayload` auto-merge cleanly.
 * - Overlapping edits on the same field ALWAYS escalate to explicit user choice (`KEEP_LOCAL` / `KEEP_REMOTE` / `KEEP_BOTH`).
 */
object SyncConflictResolver {

    fun attemptThreeWayMerge(
        basePayload: JSONObject?,
        localPayload: JSONObject,
        serverPayload: JSONObject
    ): FieldMergeOutcome {
        val allKeys = linkedSetOf<String>()
        basePayload?.keys()?.forEachRemaining { allKeys.add(it) }
        localPayload.keys().forEachRemaining { allKeys.add(it) }
        serverPayload.keys().forEachRemaining { allKeys.add(it) }

        val merged = JSONObject()
        val conflicting = mutableListOf<String>()
        val changedMergedFields = linkedSetOf<String>()

        for (key in allKeys) {
            val baseVal = canonicalValue(basePayload?.opt(key))
            val localVal = canonicalValue(localPayload.opt(key))
            val serverVal = canonicalValue(serverPayload.opt(key))

            if (localVal == serverVal) {
                if (localPayload.has(key)) merged.put(key, localPayload.get(key))
                continue
            }
            if (basePayload != null) {
                val localChanged = localVal != baseVal
                val serverChanged = serverVal != baseVal
                when {
                    localChanged && !serverChanged -> {
                        if (localPayload.has(key)) merged.put(key, localPayload.get(key))
                        changedMergedFields.add(key)
                    }
                    !localChanged && serverChanged -> {
                        if (serverPayload.has(key)) merged.put(key, serverPayload.get(key))
                        changedMergedFields.add(key)
                    }
                    localChanged && serverChanged -> conflicting.add(key)
                }
            } else {
                // Without a common ancestor, any diverging field MUST NOT be overwritten blindly!
                if (!localPayload.has(key) && serverPayload.has(key)) {
                    merged.put(key, serverPayload.get(key))
                    changedMergedFields.add(key)
                } else if (localPayload.has(key) && !serverPayload.has(key)) {
                    merged.put(key, localPayload.get(key))
                    changedMergedFields.add(key)
                } else {
                    conflicting.add(key)
                }
            }
        }

        return if (conflicting.isEmpty()) {
            FieldMergeOutcome.AutoMerged(merged, changedMergedFields)
        } else {
            FieldMergeOutcome.NeedsUserResolution(conflicting)
        }
    }

    private fun canonicalValue(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "__NULL__"
        is JSONObject -> canonicalJsonObject(v)
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canonicalValue(v.opt(it)) }
        else -> v.toString()
    }

    private fun canonicalJsonObject(o: JSONObject): String {
        val sortedKeys = o.keys().asSequence().toList().sorted()
        return sortedKeys.joinToString(",", "{", "}") { k -> "\"$k\":${canonicalValue(o.opt(k))}" }
    }
}

/** First-link guest data migration preview — never silently uploads or deletes local guest data! */
data class GuestMigrationSummary(
    val guestId: String,
    val jobsCount: Int,
    val customSubtitlePresetsCount: Int,
    val customProductionPresetsCount: Int,
    val brandProfilesCount: Int,
    val hasStudioPreferences: Boolean
) {
    val totalItemCount: Int
        get() = jobsCount + customSubtitlePresetsCount + customProductionPresetsCount + brandProfilesCount +
            (if (hasStudioPreferences) 1 else 0)
}

enum class GuestMigrationChoice(val labelTr: String) {
    MERGE_SELECTED_TO_ACCOUNT("Seçili Misafir Verilerini Hesaba Aktar ve Birleştir"),
    KEEP_LOCAL_ONLY_NO_UPLOAD("Misafir Verilerini Sadece Bu Cihazda Tut (Buluta Yükleme)"),
    START_FRESH_KEEP_LOCAL_BACKUP("Hesap Görünümüyle Temiz Başla (Misafir Verisi Silinmez)")
}

/** Cross-device source video re-link verification via `sourceFingerprint`. */
enum class SourceRelinkStatus(val labelTr: String) {
    MATCHED_LOCAL_FILE("Kaynak Video Doğrulandı ✓"),
    SOURCE_MISSING_RELINK_REQUIRED("Kaynak Video Bu Cihazda Yok · Yeniden Bağlama Gerekli"),
    FINGERPRINT_MISMATCH("Seçilen Dosya Orijinal Kaynak Video ile Eşleşmiyor")
}

data class SourceRelinkCheck(
    val status: SourceRelinkStatus,
    val expectedFingerprint: String,
    val actualFingerprint: String?,
    val detailTr: String
)

object SourceRelinkVerifier {
    fun buildFingerprint(sizeBytes: Long, durationMs: Long, headerSha256Prefix: String): String =
        "fp_v1_${sizeBytes}_${durationMs}_${headerSha256Prefix.trim().lowercase().take(16)}"

    fun verify(expectedFingerprint: String, localFileExists: Boolean, candidateFingerprint: String?): SourceRelinkCheck {
        val exp = expectedFingerprint.trim()
        if (exp.isBlank()) {
            return SourceRelinkCheck(
                SourceRelinkStatus.SOURCE_MISSING_RELINK_REQUIRED,
                exp,
                candidateFingerprint,
                "Proje metadatası kaynak parmak izi içermiyor; kaynağı yeniden seçin."
            )
        }
        if (!localFileExists || candidateFingerprint.isNullOrBlank()) {
            return SourceRelinkCheck(
                SourceRelinkStatus.SOURCE_MISSING_RELINK_REQUIRED,
                exp,
                null,
                "Bulut senkronizasyonu video dosyasını taşımaz; düzenleme/render için kaynak videoyu bu cihazda seçin."
            )
        }
        return if (exp.equals(candidateFingerprint.trim(), ignoreCase = true)) {
            SourceRelinkCheck(
                SourceRelinkStatus.MATCHED_LOCAL_FILE,
                exp,
                candidateFingerprint,
                "Kaynak video parmak izi birebir doğrulandı ✓"
            )
        } else {
            SourceRelinkCheck(
                SourceRelinkStatus.FINGERPRINT_MISMATCH,
                exp,
                candidateFingerprint,
                "Farklı bir video seçildi (beklenen: ${exp.take(28)}..., seçilen: ${candidateFingerprint.take(28)}...)."
            )
        }
    }
}

/** Server RPC mutation result returned by `ravnex_apply_sync_operation`. */
enum class RemoteSyncOpStatus {
    APPLIED,
    DUPLICATE_ACK,
    CONFLICT,
    TOMBSTONE_CONFLICT
}

data class RemoteSyncOpResponse(
    val status: RemoteSyncOpStatus,
    val revision: Long,
    val changeSeq: Long? = null,
    val serverRevision: Long? = null,
    val serverPayloadJson: String? = null
)

data class RemoteSyncChangeEvent(
    val seq: Long,
    val appId: String,
    val entityType: SyncEntityType,
    val entityId: String,
    val revision: Long,
    val isTombstone: Boolean,
    val payloadJson: String,
    val payloadHash: String
)

data class SyncRunSummary(
    val pushedCount: Int,
    val duplicateAckCount: Int,
    val autoMergedCount: Int,
    val conflictCount: Int,
    val pulledCount: Int,
    val pendingOutboxCount: Int,
    val lastAckAtMs: Long,
    val pausedByQuotaOrProject: Boolean = false,
    val statusMessageTr: String
)

interface RavnexSyncTransport {
    suspend fun pushOperation(
        session: RavnexAuthSession,
        op: SyncOutboxOperation
    ): AccountOpResult<RemoteSyncOpResponse>

    suspend fun pullChanges(
        session: RavnexAuthSession,
        appId: RavnexAppId,
        afterSeq: Long,
        limit: Int = 100
    ): AccountOpResult<List<RemoteSyncChangeEvent>>
}

/** Real Supabase PostgREST + RPC sync transport implementing `ravnex-account-v1`. */
class SupabaseSyncTransport(
    private val appId: RavnexAppId = RavnexAppId.CLIP,
    private val sessionStore: RavnexKeystoreSessionStore,
    private val allowLoopbackHttp: Boolean = false,
    private val httpClient: OkHttpClient = defaultClient()
) : RavnexSyncTransport {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun requireCfg(): Pair<RavnexCloudEndpointConfig?, AccountOpResult<Nothing>?> {
        val cfg = sessionStore.getEndpointConfig()
            ?: return null to AccountOpResult.NotProvisioned("RAVNEX bulut sunucusu yapılandırılmadı (NOT_PROVISIONED).")
        val v = cfg.validate(allowLoopbackHttp = allowLoopbackHttp)
        if (!v.valid) return null to AccountOpResult.ValidationError(v.errorTr ?: "Geçersiz sunucu yapılandırması.")
        return cfg to null
    }

    override suspend fun pushOperation(
        session: RavnexAuthSession,
        op: SyncOutboxOperation
    ): AccountOpResult<RemoteSyncOpResponse> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireCfg()
        if (cfg == null) return@withContext err!!
        val rpcBody = JSONObject()
            .put("p_operation_id", op.operationId)
            .put("p_app_id", op.appId)
            .put("p_entity_type", op.entityType.wireName)
            .put("p_entity_id", op.entityId)
            .put("p_expected_revision", op.expectedRevision)
            .put("p_is_tombstone", op.isTombstone)
            .put("p_payload", JSONObject(op.payloadJson))
            .put("p_payload_hash", op.payloadHash)

        val req = Request.Builder()
            .url("${cfg.normalizedUrl}/rest/v1/rpc/ravnex_apply_sync_operation")
            .header("apikey", cfg.publishableKey.trim())
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("x-ravnex-app-id", appId.id)
            .header("Accept", "application/json")
            .post(rpcBody.toString().toRequestBody(jsonMediaType))
            .build()

        executeTransportCall(req) { raw ->
            val obj = JSONObject(raw)
            val statusStr = obj.optString("status", "")
            val status = when (statusStr) {
                "APPLIED" -> RemoteSyncOpStatus.APPLIED
                "DUPLICATE_ACK" -> RemoteSyncOpStatus.DUPLICATE_ACK
                "CONFLICT" -> RemoteSyncOpStatus.CONFLICT
                "TOMBSTONE_CONFLICT" -> RemoteSyncOpStatus.TOMBSTONE_CONFLICT
                else -> return@executeTransportCall AccountOpResult.NetworkError("Bilinmeyen RPC durumu: $statusStr")
            }
            val serverPayload = obj.optJSONObject("server_payload")?.toString()
            AccountOpResult.Success(
                RemoteSyncOpResponse(
                    status = status,
                    revision = obj.optLong("revision", obj.optLong("server_revision", op.expectedRevision)),
                    changeSeq = if (obj.has("change_seq")) obj.optLong("change_seq") else null,
                    serverRevision = if (obj.has("server_revision")) obj.optLong("server_revision") else null,
                    serverPayloadJson = serverPayload
                )
            )
        }
    }

    override suspend fun pullChanges(
        session: RavnexAuthSession,
        appId: RavnexAppId,
        afterSeq: Long,
        limit: Int
    ): AccountOpResult<List<RemoteSyncChangeEvent>> = withContext(Dispatchers.IO) {
        val (cfg, err) = requireCfg()
        if (cfg == null) return@withContext err!!
        val encApp = URLEncoder.encode(appId.id, "UTF-8")
        val clampedLimit = limit.coerceIn(1, 500)
        val url = "${cfg.normalizedUrl}/rest/v1/sync_changes?app_id=eq.$encApp&seq=gt.${afterSeq.coerceAtLeast(0L)}&order=seq.asc&limit=$clampedLimit"
        val req = Request.Builder()
            .url(url)
            .header("apikey", cfg.publishableKey.trim())
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("x-ravnex-app-id", appId.id)
            .header("Accept", "application/json")
            .get()
            .build()

        executeTransportCall(req) { raw ->
            val arr = JSONArray(raw)
            val out = mutableListOf<RemoteSyncChangeEvent>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val type = SyncEntityType.fromWire(o.optString("entity_type", "")) ?: continue
                val payloadObj = o.optJSONObject("payload") ?: JSONObject()
                out.add(
                    RemoteSyncChangeEvent(
                        seq = o.optLong("seq", 0L),
                        appId = o.optString("app_id", appId.id),
                        entityType = type,
                        entityId = o.optString("entity_id", ""),
                        revision = o.optLong("revision", 1L),
                        isTombstone = o.optBoolean("is_tombstone", false),
                        payloadJson = payloadObj.toString(),
                        payloadHash = o.optString("payload_hash", "")
                    )
                )
            }
            AccountOpResult.Success(out)
        }
    }

    private fun <T> executeTransportCall(
        req: Request,
        onSuccess: (String) -> AccountOpResult<T>
    ): AccountOpResult<T> = try {
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.isSuccessful) {
                runCatching { onSuccess(raw) }.getOrElse { e ->
                    AccountOpResult.NetworkError("Senkronizasyon yanıtı işlenemedi: ${e.message}")
                }
            } else when (resp.code) {
                401, 403 -> AccountOpResult.Unauthorized("Senkronizasyon yetkisi reddedildi (HTTP ${resp.code}).")
                402 -> AccountOpResult.RateLimitedOrQuota(402, "Bulut depolama/kota sınırına ulaşıldı (HTTP 402).")
                429 -> AccountOpResult.RateLimitedOrQuota(429, "Bulut hız sınırı aşıldı (HTTP 429).", resp.header("Retry-After")?.toIntOrNull())
                540 -> AccountOpResult.ProjectPaused("Supabase projesi hareketsizlik nedeniyle duraklatılmış (HTTP 540).")
                else -> {
                    if (raw.contains("paused", ignoreCase = true)) {
                        AccountOpResult.ProjectPaused("Supabase projesi duraklatılmış; panelden yeniden açın.")
                    } else {
                        AccountOpResult.NetworkError("Bulut senkronizasyon hatası (HTTP ${resp.code}): ${raw.take(120)}")
                    }
                }
            }
        }
    } catch (e: Exception) {
        AccountOpResult.NetworkError("Çevrimdışı veya ağ hatası (kuyruk yerel olarak korunuyor): ${e.message}")
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * V5 Offline-First Persistent Outbox Sync Engine.
 *
 * Guarantees:
 * - Strictly scoped per `(ownerUid, appId)` so multi-account switches & multi-app clients never leak state.
 * - Enforces `SyncPayloadSecurityGuard` before writing ANY item to the persistent outbox.
 * - Handles idempotent replays (`DUPLICATE_ACK`), disjoint-field auto-merge, explicit conflict records,
 *   tombstone non-resurrection, retry backoff, and graceful quota/paused-project degradation.
 */
class RavnexSyncEngine(
    private val appId: RavnexAppId = RavnexAppId.CLIP,
    private val storage: RavnexKeyValueStorage,
    private val transport: RavnexSyncTransport,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    fun loadPreferences(): RavnexSyncPreferences {
        val raw = storage.getString(KEY_SYNC_PREFS) ?: return RavnexSyncPreferences()
        return runCatching { RavnexSyncPreferences.fromJson(JSONObject(raw)) }.getOrDefault(RavnexSyncPreferences())
    }

    fun savePreferences(prefs: RavnexSyncPreferences) {
        storage.putString(KEY_SYNC_PREFS, prefs.toJson().toString())
    }

    fun setAllCloudOff(enabled: Boolean): RavnexSyncPreferences {
        val updated = loadPreferences().copy(allCloudOff = enabled)
        savePreferences(updated)
        return updated
    }

    fun isAllCloudOff(): Boolean = loadPreferences().allCloudOff

    fun enqueueUpsert(
        ownerUid: String,
        entityType: SyncEntityType,
        entityId: String,
        payload: JSONObject,
        operationId: String = "op_${UUID.randomUUID().toString().replace("-", "")}"
    ): SyncOutboxOperation {
        val prefs = loadPreferences()
        SyncPayloadSecurityGuard.validateOutgoingPayload(payload, optInRawTranscripts = prefs.optInRawTranscripts)
        val expectedRev = getEntityRevision(ownerUid, entityType, entityId)
        val canonicalJson = payload.toString()
        val op = SyncOutboxOperation(
            operationId = operationId,
            ownerUid = ownerUid,
            appId = appId.id,
            entityType = entityType,
            entityId = entityId,
            expectedRevision = expectedRev,
            payloadJson = canonicalJson,
            payloadHash = SyncPayloadSecurityGuard.sha256Hex(canonicalJson),
            isTombstone = false,
            createdAtMs = clockMs()
        )
        val outbox = loadOutbox(ownerUid).toMutableList()
        // Coalesce pending non-tombstone draft for same entity ONLY if never attempted yet; otherwise preserve idempotent operationId!
        val idx = outbox.indexOfFirst { it.entityType == entityType && it.entityId == entityId && it.attemptCount == 0 && !it.isTombstone }
        if (idx >= 0) outbox[idx] = op else outbox.add(op)
        saveOutbox(ownerUid, outbox)
        saveLocalShadow(ownerUid, entityType, entityId, canonicalJson)
        return op
    }

    fun enqueueDelete(
        ownerUid: String,
        entityType: SyncEntityType,
        entityId: String,
        operationId: String = "del_${UUID.randomUUID().toString().replace("-", "")}"
    ): SyncOutboxOperation {
        val expectedRev = getEntityRevision(ownerUid, entityType, entityId)
        val payloadJson = JSONObject().put("deleted", true).put("deletedAtMs", clockMs()).toString()
        val op = SyncOutboxOperation(
            operationId = operationId,
            ownerUid = ownerUid,
            appId = appId.id,
            entityType = entityType,
            entityId = entityId,
            expectedRevision = expectedRev,
            payloadJson = payloadJson,
            payloadHash = SyncPayloadSecurityGuard.sha256Hex(payloadJson),
            isTombstone = true,
            createdAtMs = clockMs()
        )
        val outbox = loadOutbox(ownerUid).toMutableList()
        outbox.add(op)
        saveOutbox(ownerUid, outbox)
        markLocalTombstone(ownerUid, entityType, entityId, true)
        return op
    }

    fun loadOutbox(ownerUid: String): List<SyncOutboxOperation> {
        val raw = storage.getString(scopedKey(ownerUid, "outbox")) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { SyncOutboxOperation.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun loadConflicts(ownerUid: String): List<SyncConflictRecord> {
        val raw = storage.getString(scopedKey(ownerUid, "conflicts")) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { SyncConflictRecord.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun getLastChangeSeq(ownerUid: String): Long =
        storage.getString(scopedKey(ownerUid, "last_seq"))?.toLongOrNull() ?: 0L

    fun getLastAckAtMs(ownerUid: String): Long =
        storage.getString(scopedKey(ownerUid, "last_ack_ms"))?.toLongOrNull() ?: 0L

    fun getLocalShadow(ownerUid: String, entityType: SyncEntityType, entityId: String): JSONObject? {
        val raw = storage.getString(entityKey(ownerUid, entityType, entityId, "shadow")) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun isLocalTombstone(ownerUid: String, entityType: SyncEntityType, entityId: String): Boolean =
        storage.getBoolean(entityKey(ownerUid, entityType, entityId, "tombstone"), false)

    fun getEntityRevision(ownerUid: String, entityType: SyncEntityType, entityId: String): Long =
        storage.getString(entityKey(ownerUid, entityType, entityId, "rev"))?.toLongOrNull() ?: 0L

    fun estimateOutboxBytes(ownerUid: String): Long =
        loadOutbox(ownerUid).sumOf { it.payloadJson.toByteArray(Charsets.UTF_8).size.toLong() }

    /**
     * Resolves a user-confirmed conflict explicitly (`KEEP_LOCAL`, `KEEP_REMOTE`, or `KEEP_BOTH`).
     */
    fun resolveConflict(
        ownerUid: String,
        conflictId: String,
        strategy: ConflictResolutionStrategy
    ): SyncOutboxOperation? {
        val conflicts = loadConflicts(ownerUid).toMutableList()
        val conflict = conflicts.firstOrNull { it.conflictId == conflictId } ?: return null
        conflicts.removeAll { it.conflictId == conflictId }
        saveConflicts(ownerUid, conflicts)

        return when (strategy) {
            ConflictResolutionStrategy.KEEP_REMOTE -> {
                saveEntityRevision(ownerUid, conflict.entityType, conflict.entityId, conflict.serverRevision)
                saveBaseSnapshot(ownerUid, conflict.entityType, conflict.entityId, conflict.serverPayloadJson)
                saveLocalShadow(ownerUid, conflict.entityType, conflict.entityId, conflict.serverPayloadJson)
                markLocalTombstone(ownerUid, conflict.entityType, conflict.entityId, conflict.isTombstoneConflict)
                null
            }
            ConflictResolutionStrategy.KEEP_LOCAL -> {
                if (conflict.isTombstoneConflict) {
                    // Respect tombstone non-resurrection on original ID: create a fresh copy ID instead!
                    val copyId = "${conflict.entityId}_restored_${clockMs() % 10000}"
                    saveEntityRevision(ownerUid, conflict.entityType, copyId, 0L)
                    enqueueUpsert(ownerUid, conflict.entityType, copyId, JSONObject(conflict.localPayloadJson))
                } else {
                    saveEntityRevision(ownerUid, conflict.entityType, conflict.entityId, conflict.serverRevision)
                    saveBaseSnapshot(ownerUid, conflict.entityType, conflict.entityId, conflict.serverPayloadJson)
                    enqueueUpsert(ownerUid, conflict.entityType, conflict.entityId, JSONObject(conflict.localPayloadJson))
                }
            }
            ConflictResolutionStrategy.KEEP_BOTH -> {
                // Keep remote on original ID and duplicate local safely under a new entity ID!
                saveEntityRevision(ownerUid, conflict.entityType, conflict.entityId, conflict.serverRevision)
                saveBaseSnapshot(ownerUid, conflict.entityType, conflict.entityId, conflict.serverPayloadJson)
                saveLocalShadow(ownerUid, conflict.entityType, conflict.entityId, conflict.serverPayloadJson)
                val copyId = "${conflict.entityId}_copy_${clockMs() % 10000}"
                saveEntityRevision(ownerUid, conflict.entityType, copyId, 0L)
                enqueueUpsert(ownerUid, conflict.entityType, copyId, JSONObject(conflict.localPayloadJson))
            }
        }
    }

    /** Executes one full idempotent push + incremental pull cycle for `(session.userId, appId)`. */
    suspend fun syncNow(
        session: RavnexAuthSession,
        onRemoteChangeApplied: ((RemoteSyncChangeEvent) -> Unit)? = null
    ): SyncRunSummary {
        val ownerUid = session.userId
        val prefs = loadPreferences()
        if (prefs.allCloudOff) {
            return SyncRunSummary(
                pushedCount = 0, duplicateAckCount = 0, autoMergedCount = 0,
                conflictCount = loadConflicts(ownerUid).size, pulledCount = 0,
                pendingOutboxCount = loadOutbox(ownerUid).size, lastAckAtMs = getLastAckAtMs(ownerUid),
                statusMessageTr = "Tüm Bulut İşlemleri Kapalı (Ana Kilit) — sıfır ağ trafiği."
            )
        }
        if (!prefs.syncEnabled) {
            return SyncRunSummary(
                pushedCount = 0, duplicateAckCount = 0, autoMergedCount = 0,
                conflictCount = loadConflicts(ownerUid).size, pulledCount = 0,
                pendingOutboxCount = loadOutbox(ownerUid).size, lastAckAtMs = getLastAckAtMs(ownerUid),
                statusMessageTr = "Bulut senkronizasyonu kapalı (yerel öncelikli mod)."
            )
        }

        val now = clockMs()
        val outbox = loadOutbox(ownerUid).toMutableList()
        val remaining = mutableListOf<SyncOutboxOperation>()
        var pushed = 0
        var dupAcks = 0
        var autoMerged = 0
        var newConflicts = 0
        var pausedByQuota = false
        var errorNote: String? = null

        var i = 0
        while (i < outbox.size) {
            val op = outbox[i]
            i++
            if (op.ownerUid != ownerUid || op.appId != appId.id) {
                continue
            }
            if (!prefs.isEntityTypeEnabled(op.entityType)) {
                remaining.add(op)
                continue
            }
            if (op.nextRetryAtMs > now) {
                remaining.add(op)
                continue
            }
            // Re-run security guard right before network transmission!
            val guardCheck = runCatching {
                SyncPayloadSecurityGuard.validateOutgoingPayload(JSONObject(op.payloadJson), prefs.optInRawTranscripts)
            }
            if (guardCheck.isFailure) {
                errorNote = guardCheck.exceptionOrNull()?.message
                // Drop security-violating item so secrets NEVER leave the device!
                continue
            }

            when (val res = transport.pushOperation(session, op)) {
                is AccountOpResult.Success -> {
                    val data = res.data
                    when (data.status) {
                        RemoteSyncOpStatus.APPLIED -> {
                            pushed++
                            saveEntityRevision(ownerUid, op.entityType, op.entityId, data.revision)
                            saveBaseSnapshot(ownerUid, op.entityType, op.entityId, op.payloadJson)
                            markLocalTombstone(ownerUid, op.entityType, op.entityId, op.isTombstone)
                            saveLastAckAtMs(ownerUid, clockMs())
                        }
                        RemoteSyncOpStatus.DUPLICATE_ACK -> {
                            dupAcks++
                            saveEntityRevision(ownerUid, op.entityType, op.entityId, data.revision)
                            saveLastAckAtMs(ownerUid, clockMs())
                        }
                        RemoteSyncOpStatus.CONFLICT -> {
                            val serverRev = data.serverRevision ?: data.revision
                            val serverJson = data.serverPayloadJson ?: "{}"
                            val baseObj = loadBaseSnapshot(ownerUid, op.entityType, op.entityId)
                            val merge = SyncConflictResolver.attemptThreeWayMerge(
                                basePayload = baseObj,
                                localPayload = JSONObject(op.payloadJson),
                                serverPayload = JSONObject(serverJson)
                            )
                            when (merge) {
                                is FieldMergeOutcome.AutoMerged -> {
                                    autoMerged++
                                    saveEntityRevision(ownerUid, op.entityType, op.entityId, serverRev)
                                    saveBaseSnapshot(ownerUid, op.entityType, op.entityId, serverJson)
                                    val mergedStr = merge.mergedPayload.toString()
                                    saveLocalShadow(ownerUid, op.entityType, op.entityId, mergedStr)
                                    // Queue fresh merged operation against latest serverRevision!
                                    outbox.add(
                                        SyncOutboxOperation(
                                            operationId = "merge_${UUID.randomUUID().toString().replace("-", "")}",
                                            ownerUid = ownerUid,
                                            appId = appId.id,
                                            entityType = op.entityType,
                                            entityId = op.entityId,
                                            expectedRevision = serverRev,
                                            payloadJson = mergedStr,
                                            payloadHash = SyncPayloadSecurityGuard.sha256Hex(mergedStr),
                                            isTombstone = false,
                                            createdAtMs = clockMs()
                                        )
                                    )
                                }
                                is FieldMergeOutcome.NeedsUserResolution -> {
                                    newConflicts++
                                    recordConflict(
                                        ownerUid,
                                        SyncConflictRecord(
                                            conflictId = "cfl_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                                            ownerUid = ownerUid,
                                            appId = appId.id,
                                            entityType = op.entityType,
                                            entityId = op.entityId,
                                            localRevision = op.expectedRevision,
                                            serverRevision = serverRev,
                                            basePayloadJson = baseObj?.toString(),
                                            localPayloadJson = op.payloadJson,
                                            serverPayloadJson = serverJson,
                                            conflictingFields = merge.conflictingFields,
                                            isTombstoneConflict = false,
                                            createdAtMs = clockMs()
                                        )
                                    )
                                }
                            }
                        }
                        RemoteSyncOpStatus.TOMBSTONE_CONFLICT -> {
                            newConflicts++
                            val serverRev = data.serverRevision ?: data.revision
                            saveEntityRevision(ownerUid, op.entityType, op.entityId, serverRev)
                            markLocalTombstone(ownerUid, op.entityType, op.entityId, true)
                            recordConflict(
                                ownerUid,
                                SyncConflictRecord(
                                    conflictId = "tomb_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                                    ownerUid = ownerUid,
                                    appId = appId.id,
                                    entityType = op.entityType,
                                    entityId = op.entityId,
                                    localRevision = op.expectedRevision,
                                    serverRevision = serverRev,
                                    basePayloadJson = loadBaseSnapshot(ownerUid, op.entityType, op.entityId)?.toString(),
                                    localPayloadJson = op.payloadJson,
                                    serverPayloadJson = data.serverPayloadJson ?: "{\"deleted\":true}",
                                    conflictingFields = listOf("__deleted_on_server__"),
                                    isTombstoneConflict = true,
                                    createdAtMs = clockMs()
                                )
                            )
                        }
                    }
                }
                is AccountOpResult.ProjectPaused -> {
                    pausedByQuota = true
                    errorNote = res.reasonTr
                    remaining.add(op.copy(attemptCount = op.attemptCount + 1, lastError = res.reasonTr))
                    // Stop further network attempts in this cycle; keep remaining outbox untouched!
                    remaining.addAll(outbox.subList(i, outbox.size))
                    break
                }
                is AccountOpResult.RateLimitedOrQuota -> {
                    pausedByQuota = true
                    errorNote = res.reasonTr
                    val backoffMs = ((res.retryAfterSec ?: 60) * 1000L).coerceAtLeast(15_000L)
                    remaining.add(
                        op.copy(
                            attemptCount = op.attemptCount + 1,
                            nextRetryAtMs = clockMs() + backoffMs,
                            lastError = res.reasonTr
                        )
                    )
                    remaining.addAll(outbox.subList(i, outbox.size))
                    break
                }
                is AccountOpResult.NotProvisioned -> {
                    errorNote = res.reasonTr
                    remaining.add(op)
                    remaining.addAll(outbox.subList(i, outbox.size))
                    break
                }
                is AccountOpResult.Unauthorized -> {
                    errorNote = res.reasonTr
                    remaining.add(op.copy(lastError = res.reasonTr))
                    remaining.addAll(outbox.subList(i, outbox.size))
                    break
                }
                is AccountOpResult.ValidationError, is AccountOpResult.NetworkError -> {
                    val reason = when (res) {
                        is AccountOpResult.ValidationError -> res.reasonTr
                        is AccountOpResult.NetworkError -> res.reasonTr
                        else -> "Ağ hatası"
                    }
                    errorNote = reason
                    val nextAttempt = op.attemptCount + 1
                    val backoffMs = min(3_600_000L, 5_000L * (1L shl min(nextAttempt, 8)))
                    remaining.add(
                        op.copy(
                            attemptCount = nextAttempt,
                            nextRetryAtMs = clockMs() + backoffMs,
                            lastError = reason
                        )
                    )
                }
            }
        }
        saveOutbox(ownerUid, remaining)

        // Incremental pull changes (skip if paused by quota/project or not provisioned/unauth)
        var pulled = 0
        if (!pausedByQuota && errorNote == null) {
            val cursor = getLastChangeSeq(ownerUid)
            when (val pullRes = transport.pullChanges(session, appId, cursor)) {
                is AccountOpResult.Success -> {
                    var maxSeq = cursor
                    for (ev in pullRes.data) {
                        if (ev.appId != appId.id) continue
                        val localRev = getEntityRevision(ownerUid, ev.entityType, ev.entityId)
                        if (ev.revision > localRev) {
                            // Never let a stale non-tombstone resurrect a higher-rev tombstone!
                            if (isLocalTombstone(ownerUid, ev.entityType, ev.entityId) && !ev.isTombstone && ev.revision <= localRev) {
                                continue
                            }
                            saveEntityRevision(ownerUid, ev.entityType, ev.entityId, ev.revision)
                            saveBaseSnapshot(ownerUid, ev.entityType, ev.entityId, ev.payloadJson)
                            saveLocalShadow(ownerUid, ev.entityType, ev.entityId, ev.payloadJson)
                            markLocalTombstone(ownerUid, ev.entityType, ev.entityId, ev.isTombstone)
                            pulled++
                            onRemoteChangeApplied?.invoke(ev)
                        }
                        if (ev.seq > maxSeq) maxSeq = ev.seq
                    }
                    if (maxSeq > cursor) {
                        storage.putString(scopedKey(ownerUid, "last_seq"), maxSeq.toString())
                    }
                    saveLastAckAtMs(ownerUid, clockMs())
                }
                is AccountOpResult.ProjectPaused -> {
                    pausedByQuota = true
                    errorNote = pullRes.reasonTr
                }
                is AccountOpResult.RateLimitedOrQuota -> {
                    pausedByQuota = true
                    errorNote = pullRes.reasonTr
                }
                is AccountOpResult.Unauthorized -> errorNote = pullRes.reasonTr
                is AccountOpResult.NotProvisioned -> errorNote = pullRes.reasonTr
                is AccountOpResult.ValidationError -> errorNote = pullRes.reasonTr
                is AccountOpResult.NetworkError -> errorNote = pullRes.reasonTr
            }
        }

        val totalConflicts = loadConflicts(ownerUid).size
        val summaryMsg = when {
            errorNote != null -> errorNote
            totalConflicts > 0 -> "Senkronizasyon tamamlandı ancak $totalConflicts çakışma kullanıcı seçimi bekliyor."
            else -> "Senkronizasyon güncel ✓ ($pushed gönderildi, $pulled alındı, $autoMerged otomatik birleştirildi)"
        }
        return SyncRunSummary(
            pushedCount = pushed,
            duplicateAckCount = dupAcks,
            autoMergedCount = autoMerged,
            conflictCount = totalConflicts,
            pulledCount = pulled,
            pendingOutboxCount = remaining.size,
            lastAckAtMs = getLastAckAtMs(ownerUid),
            pausedByQuotaOrProject = pausedByQuota,
            statusMessageTr = summaryMsg
        )
    }

    fun clearAccountSyncState(ownerUid: String) {
        val prefix = "sync_${appId.id}_${ownerUid}_"
        storage.keysWithPrefix(prefix).forEach { storage.remove(it) }
    }

    private fun scopedKey(ownerUid: String, suffix: String): String =
        "sync_${appId.id}_${ownerUid}_$suffix"

    private fun entityKey(ownerUid: String, type: SyncEntityType, entityId: String, field: String): String =
        "sync_${appId.id}_${ownerUid}_ent_${type.wireName}_${entityId}_$field"

    private fun saveOutbox(ownerUid: String, ops: List<SyncOutboxOperation>) {
        val arr = JSONArray()
        ops.forEach { arr.put(it.toJson()) }
        storage.putString(scopedKey(ownerUid, "outbox"), arr.toString())
    }

    private fun saveConflicts(ownerUid: String, conflicts: List<SyncConflictRecord>) {
        val arr = JSONArray()
        conflicts.forEach { arr.put(it.toJson()) }
        storage.putString(scopedKey(ownerUid, "conflicts"), arr.toString())
    }

    private fun recordConflict(ownerUid: String, record: SyncConflictRecord) {
        val list = loadConflicts(ownerUid).toMutableList()
        list.removeAll { it.entityType == record.entityType && it.entityId == record.entityId }
        list.add(record)
        saveConflicts(ownerUid, list)
    }

    private fun saveEntityRevision(ownerUid: String, type: SyncEntityType, entityId: String, rev: Long) {
        storage.putString(entityKey(ownerUid, type, entityId, "rev"), rev.toString())
    }

    private fun saveBaseSnapshot(ownerUid: String, type: SyncEntityType, entityId: String, json: String) {
        storage.putString(entityKey(ownerUid, type, entityId, "base"), json)
    }

    private fun loadBaseSnapshot(ownerUid: String, type: SyncEntityType, entityId: String): JSONObject? {
        val raw = storage.getString(entityKey(ownerUid, type, entityId, "base")) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun saveLocalShadow(ownerUid: String, type: SyncEntityType, entityId: String, json: String) {
        storage.putString(entityKey(ownerUid, type, entityId, "shadow"), json)
    }

    private fun markLocalTombstone(ownerUid: String, type: SyncEntityType, entityId: String, tombstone: Boolean) {
        storage.putBoolean(entityKey(ownerUid, type, entityId, "tombstone"), tombstone)
    }

    private fun saveLastAckAtMs(ownerUid: String, ms: Long) {
        storage.putString(scopedKey(ownerUid, "last_ack_ms"), ms.toString())
    }

    companion object {
        private const val KEY_SYNC_PREFS = "ravnex_sync_preferences_v5"
    }
}

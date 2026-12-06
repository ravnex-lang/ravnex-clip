package com.ravnex.clip.social

import android.content.Context
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.TargetPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

enum class PublishItemState(val labelTr: String, val isTerminal: Boolean) {
    DRAFT("Taslak", false),
    REVIEW("İnceleme / Onay Bekliyor", false),
    APPROVED("Onaylandı", false),
    SCHEDULED("Zamanlandı", false),
    UPLOADING("Yükleniyor", false),
    PROCESSING("İşleniyor", false),
    PUBLISHED("Yayınlandı ✓", true),
    FAILED("Başarısız", false),
    CANCELLED("İptal Edildi", true),
    UNCERTAIN("Belirsiz (Kontrol Gerekli)", false);

    companion object {
        fun fromName(name: String?): PublishItemState =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DRAFT
    }
}

data class PublishQueueItem(
    val id: String = "pub_${UUID.randomUUID().toString().take(10)}",
    val clipId: String,
    val sourceDisplayName: String,
    val videoFilePath: String,
    val videoFileBytes: Long = 0L,
    val coverImagePath: String = "",
    val platform: TargetPlatform = TargetPlatform.YOUTUBE_SHORTS,
    val accountId: String = "default_local",
    val brandProfileId: String = "",
    val title: String,
    val description: String,
    val tags: List<String> = emptyList(),
    val privacyStatus: String = "private",
    val scheduledAtEpochMs: Long? = null,
    val scheduledAtIsoUtc: String? = null,
    val timezoneId: String = "Europe/Istanbul",
    val state: PublishItemState = PublishItemState.REVIEW,
    val approvedFingerprint: String? = null,
    val approvedAtMs: Long? = null,
    val idempotencyKey: String = "",
    val activeLeaseOwner: String? = null,
    val leaseExpiresAtMs: Long = 0L,
    val uploadSessionUrl: String? = null,
    val remotePostId: String? = null,
    val remoteWatchUrl: String? = null,
    val retryCount: Int = 0,
    val lastErrorTr: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    /** Deterministic SHA-256 fingerprint of EVERY publish-critical field — any change immediately invalidates approval! */
    fun computeApprovalFingerprint(): String {
        val canonical = listOf(
            clipId,
            videoFilePath,
            videoFileBytes.toString(),
            coverImagePath,
            platform.id,
            accountId,
            title.trim(),
            description.trim(),
            tags.joinToString(","),
            privacyStatus.lowercase(),
            scheduledAtIsoUtc.orEmpty()
        ).joinToString("|")
        return sha256Hex(canonical)
    }

    /** True ONLY when user explicitly approved this exact unmodified content/account/schedule! */
    val isApprovalValid: Boolean
        get() = !approvedFingerprint.isNullOrBlank() && approvedFingerprint == computeApprovalFingerprint()

    fun resolvedIdempotencyKey(): String = idempotencyKey.ifBlank {
        sha256Hex("$clipId|${platform.id}|$accountId|$videoFileBytes")
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("clipId", clipId)
        put("sourceDisplayName", sourceDisplayName)
        put("videoFilePath", videoFilePath)
        put("videoFileBytes", videoFileBytes)
        put("coverImagePath", coverImagePath)
        put("platform", platform.name)
        put("accountId", accountId)
        put("brandProfileId", brandProfileId)
        put("title", title)
        put("description", description)
        put("tags", JSONArray(tags))
        put("privacyStatus", privacyStatus)
        scheduledAtEpochMs?.let { put("scheduledAtEpochMs", it) }
        scheduledAtIsoUtc?.let { put("scheduledAtIsoUtc", it) }
        put("timezoneId", timezoneId)
        put("state", state.name)
        approvedFingerprint?.let { put("approvedFingerprint", it) }
        approvedAtMs?.let { put("approvedAtMs", it) }
        put("idempotencyKey", resolvedIdempotencyKey())
        activeLeaseOwner?.let { put("activeLeaseOwner", it) }
        put("leaseExpiresAtMs", leaseExpiresAtMs)
        uploadSessionUrl?.let { put("uploadSessionUrl", it) }
        remotePostId?.let { put("remotePostId", it) }
        remoteWatchUrl?.let { put("remoteWatchUrl", it) }
        put("retryCount", retryCount)
        lastErrorTr?.let { put("lastErrorTr", it) }
        put("createdAtMs", createdAtMs)
        put("updatedAtMs", updatedAtMs)
    }

    companion object {
        fun sha256Hex(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun fromJson(o: JSONObject): PublishQueueItem {
            val tagArr = o.optJSONArray("tags")
            val tags = mutableListOf<String>()
            if (tagArr != null) {
                for (i in 0 until tagArr.length()) {
                    val t = tagArr.optString(i, "").trim()
                    if (t.isNotEmpty()) tags += t
                }
            }
            return PublishQueueItem(
                id = o.optString("id", "pub_${System.currentTimeMillis()}"),
                clipId = o.optString("clipId", ""),
                sourceDisplayName = o.optString("sourceDisplayName", ""),
                videoFilePath = o.optString("videoFilePath", ""),
                videoFileBytes = o.optLong("videoFileBytes", 0L),
                coverImagePath = o.optString("coverImagePath", ""),
                platform = runCatching { TargetPlatform.valueOf(o.optString("platform", TargetPlatform.YOUTUBE_SHORTS.name)) }
                    .getOrDefault(TargetPlatform.YOUTUBE_SHORTS),
                accountId = o.optString("accountId", "default_local"),
                brandProfileId = o.optString("brandProfileId", ""),
                title = o.optString("title", ""),
                description = o.optString("description", ""),
                tags = tags,
                privacyStatus = o.optString("privacyStatus", "private"),
                scheduledAtEpochMs = if (o.has("scheduledAtEpochMs") && !o.isNull("scheduledAtEpochMs")) o.optLong("scheduledAtEpochMs") else null,
                scheduledAtIsoUtc = o.optString("scheduledAtIsoUtc", "").takeIf { it.isNotBlank() },
                timezoneId = o.optString("timezoneId", "Europe/Istanbul"),
                state = PublishItemState.fromName(o.optString("state")),
                approvedFingerprint = o.optString("approvedFingerprint", "").takeIf { it.isNotBlank() },
                approvedAtMs = if (o.has("approvedAtMs") && !o.isNull("approvedAtMs")) o.optLong("approvedAtMs") else null,
                idempotencyKey = o.optString("idempotencyKey", ""),
                activeLeaseOwner = o.optString("activeLeaseOwner", "").takeIf { it.isNotBlank() },
                leaseExpiresAtMs = o.optLong("leaseExpiresAtMs", 0L),
                uploadSessionUrl = o.optString("uploadSessionUrl", "").takeIf { it.isNotBlank() },
                remotePostId = o.optString("remotePostId", "").takeIf { it.isNotBlank() },
                remoteWatchUrl = o.optString("remoteWatchUrl", "").takeIf { it.isNotBlank() },
                retryCount = o.optInt("retryCount", 0),
                lastErrorTr = o.optString("lastErrorTr", "").takeIf { it.isNotBlank() },
                createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                updatedAtMs = o.optLong("updatedAtMs", System.currentTimeMillis())
            )
        }
    }
}

enum class PublishPreflightBlockReason(val labelTr: String) {
    NONE("Uygun"),
    NOT_APPROVED("Kullanıcı onayı yok veya içerik değiştirildiği için onay düştü"),
    DUPLICATE_ALREADY_PUBLISHED("Bu klip aynı hesap/platforma zaten yüklendi (çift paylaşım engellendi)"),
    LEASE_ACTIVE("Başka bir yükleme oturumu hâlâ aktif (çift yükleme engellendi)"),
    UNCERTAIN_NEEDS_RECONCILE("Önceki yükleme ağ kopması nedeniyle belirsiz — çift paylaşımı önlemek için önce kontrol edin"),
    ACCOUNT_MISMATCH("Hedef hesap kimliği aktif hesapla uyuşmuyor"),
    MISSING_VIDEO_FILE("MP4 video dosyası diskte bulunamadı"),
    SCHEDULED_IN_FUTURE("Zamanlanan yayın saati henüz gelmedi"),
    TERMINAL_STATE("Bu öğe zaten tamamlandı veya iptal edildi")
}

data class PublishPreflightResult(
    val allowed: Boolean,
    val reason: PublishPreflightBlockReason = PublishPreflightBlockReason.NONE,
    val detailTr: String = ""
)

/**
 * Pure-Kotlin Idempotent Publication Queue State Machine & Crash-Recovery Guard (§12).
 *  - Auto-publish is STRICTLY OFF by default.
 *  - Editing ANY publish field (title, description, privacy, account, schedule, cover) IMMEDIATELY invalidates approval!
 *  - Single active lease + content/account/platform idempotency key + remotePostId guard prevent duplicate posts!
 */
object PublicationQueueEngine {

    const val DEFAULT_LEASE_DURATION_MS = 5L * 60L * 1000L // 5 min lease

    fun createDraftFromClip(
        clip: ClipCandidate,
        platform: TargetPlatform = clip.seo?.platform ?: TargetPlatform.YOUTUBE_SHORTS,
        accountId: String = "default_local",
        brandProfileId: String = clip.seo?.brandProfileId.orEmpty(),
        privacyStatus: String = "private"
    ): PublishQueueItem {
        val file = clip.outputFile
        val item = PublishQueueItem(
            clipId = clip.id,
            sourceDisplayName = clip.sourceDisplayName,
            videoFilePath = file?.absolutePath.orEmpty(),
            videoFileBytes = file?.takeIf { it.exists() }?.length() ?: 0L,
            coverImagePath = clip.coverImageFile?.takeIf { it.exists() }?.absolutePath.orEmpty(),
            platform = platform,
            accountId = accountId,
            brandProfileId = brandProfileId,
            title = (clip.seo?.primaryTitle ?: clip.title).take(platform.maxTitleChars),
            description = SocialShareHub.buildFormattedCaption(clip, platform),
            tags = if (platform == TargetPlatform.YOUTUBE_SHORTS || platform == TargetPlatform.YOUTUBE_LANDSCAPE) {
                clip.seo?.youtubeTags ?: listOf("Shorts")
            } else emptyList(),
            privacyStatus = privacyStatus.takeIf { it in setOf("private", "unlisted", "public") } ?: "private",
            state = PublishItemState.REVIEW
        )
        return item.copy(idempotencyKey = item.resolvedIdempotencyKey())
    }

    /** Explicitly approves an item and binds the approval to its exact SHA-256 content/account/schedule fingerprint. */
    fun approve(item: PublishQueueItem, nowMs: Long = System.currentTimeMillis()): PublishQueueItem {
        val fp = item.computeApprovalFingerprint()
        val nextState = if (item.scheduledAtEpochMs != null && item.scheduledAtEpochMs > nowMs) {
            PublishItemState.SCHEDULED
        } else {
            PublishItemState.APPROVED
        }
        return item.copy(
            state = nextState,
            approvedFingerprint = fp,
            approvedAtMs = nowMs,
            lastErrorTr = null,
            updatedAtMs = nowMs
        )
    }

    /**
     * Applies user edits (title, description, privacy, account, schedule, cover).
     * SECURITY INVARIANT: If ANY publish-critical field changes, existing approval is IMMEDIATELY INVALIDATED
     * and item reverts to [PublishItemState.REVIEW]!
     */
    fun editAndInvalidateApprovalIfChanged(
        original: PublishQueueItem,
        transform: (PublishQueueItem) -> PublishQueueItem,
        nowMs: Long = System.currentTimeMillis()
    ): PublishQueueItem {
        val edited = transform(original)
        val oldFp = original.computeApprovalFingerprint()
        val newFp = edited.computeApprovalFingerprint()
        return if (oldFp != newFp) {
            edited.copy(
                state = PublishItemState.REVIEW,
                approvedFingerprint = null,
                approvedAtMs = null,
                idempotencyKey = edited.copy(idempotencyKey = "").resolvedIdempotencyKey(),
                updatedAtMs = nowMs
            )
        } else {
            edited.copy(updatedAtMs = nowMs)
        }
    }

    fun cancel(item: PublishQueueItem, nowMs: Long = System.currentTimeMillis()): PublishQueueItem =
        item.copy(
            state = PublishItemState.CANCELLED,
            activeLeaseOwner = null,
            leaseExpiresAtMs = 0L,
            updatedAtMs = nowMs
        )

    /** Strict preflight gate verifying approval, zero duplicate upload, lease lock, account match, and file presence. */
    fun checkPreflight(
        item: PublishQueueItem,
        allQueueItems: List<PublishQueueItem>,
        activeAccountId: String,
        nowMs: Long = System.currentTimeMillis(),
        respectScheduleTime: Boolean = false,
        fileExistsCheck: (String) -> Boolean = { path -> path.isNotBlank() && File(path).let { it.isFile && it.length() >= 4096L } }
    ): PublishPreflightResult {
        if (item.state.isTerminal) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.TERMINAL_STATE, "Öğe durumu: ${item.state.labelTr}")
        }
        if (item.state == PublishItemState.UNCERTAIN) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.UNCERTAIN_NEEDS_RECONCILE, PublishPreflightBlockReason.UNCERTAIN_NEEDS_RECONCILE.labelTr)
        }
        if (!item.remotePostId.isNullOrBlank()) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.DUPLICATE_ALREADY_PUBLISHED, "Uzak gönderi kimliği zaten mevcut: ${item.remotePostId}")
        }
        val key = item.resolvedIdempotencyKey()
        val dup = allQueueItems.firstOrNull { other ->
            other.id != item.id &&
                other.resolvedIdempotencyKey() == key &&
                (other.state == PublishItemState.PUBLISHED || other.state == PublishItemState.UPLOADING || !other.remotePostId.isNullOrBlank())
        }
        if (dup != null) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.DUPLICATE_ALREADY_PUBLISHED, "Aynı içerik/hesap için zaten kayıt mevcut (${dup.id}).")
        }
        if (item.accountId != activeAccountId) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.ACCOUNT_MISMATCH, "Beklenen hesap: ${item.accountId}, aktif hesap: $activeAccountId")
        }
        if (!item.isApprovalValid || (item.state != PublishItemState.APPROVED && item.state != PublishItemState.SCHEDULED)) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.NOT_APPROVED, PublishPreflightBlockReason.NOT_APPROVED.labelTr)
        }
        if (item.activeLeaseOwner != null && item.leaseExpiresAtMs > nowMs) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.LEASE_ACTIVE, "Aktif kilit: ${item.activeLeaseOwner}")
        }
        if (respectScheduleTime && item.scheduledAtEpochMs != null && item.scheduledAtEpochMs > nowMs) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.SCHEDULED_IN_FUTURE, "Zamanlanan saat henüz gelmedi.")
        }
        if (!fileExistsCheck(item.videoFilePath)) {
            return PublishPreflightResult(false, PublishPreflightBlockReason.MISSING_VIDEO_FILE, "Dosya yok: ${item.videoFilePath}")
        }
        return PublishPreflightResult(true)
    }

    fun acquireUploadLease(item: PublishQueueItem, workerId: String, nowMs: Long = System.currentTimeMillis()): PublishQueueItem =
        item.copy(
            state = PublishItemState.UPLOADING,
            activeLeaseOwner = workerId,
            leaseExpiresAtMs = nowMs + DEFAULT_LEASE_DURATION_MS,
            updatedAtMs = nowMs
        )

    fun markPublished(
        item: PublishQueueItem,
        remotePostId: String,
        watchUrl: String?,
        nowMs: Long = System.currentTimeMillis()
    ): PublishQueueItem = item.copy(
        state = PublishItemState.PUBLISHED,
        remotePostId = remotePostId,
        remoteWatchUrl = watchUrl,
        activeLeaseOwner = null,
        leaseExpiresAtMs = 0L,
        lastErrorTr = null,
        updatedAtMs = nowMs
    )

    /** Marks a network-dropped upload as UNCERTAIN so retries NEVER silently create duplicate posts! */
    fun markUncertainAfterNetworkDrop(
        item: PublishQueueItem,
        sessionUrl: String?,
        errorTr: String,
        nowMs: Long = System.currentTimeMillis()
    ): PublishQueueItem = item.copy(
        state = PublishItemState.UNCERTAIN,
        uploadSessionUrl = sessionUrl ?: item.uploadSessionUrl,
        activeLeaseOwner = null,
        leaseExpiresAtMs = 0L,
        retryCount = item.retryCount + 1,
        lastErrorTr = errorTr,
        updatedAtMs = nowMs
    )

    fun markFailedBeforeUpload(
        item: PublishQueueItem,
        errorTr: String,
        nowMs: Long = System.currentTimeMillis()
    ): PublishQueueItem = item.copy(
        state = PublishItemState.FAILED,
        activeLeaseOwner = null,
        leaseExpiresAtMs = 0L,
        retryCount = item.retryCount + 1,
        lastErrorTr = errorTr,
        updatedAtMs = nowMs
    )
}

object PublicationQueueStore {

    private const val FILE_NAME = "ravnex_publish_queue_v1.json"

    fun serialize(items: List<PublishQueueItem>): String = JSONObject().apply {
        put("schemaVersion", 1)
        put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })
    }.toString(2)

    fun deserialize(raw: String): List<PublishQueueItem> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<PublishQueueItem>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { out += PublishQueueItem.fromJson(it) }
        }
        return out
    }

    private fun storeFile(context: Context): File = File(context.filesDir, FILE_NAME)

    fun loadAll(context: Context): List<PublishQueueItem> {
        val f = storeFile(context)
        if (!f.isFile) return emptyList()
        return runCatching { deserialize(f.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
    }

    fun saveAll(context: Context, items: List<PublishQueueItem>) {
        val f = storeFile(context)
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        runCatching {
            tmp.writeText(serialize(items), Charsets.UTF_8)
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun upsert(context: Context, item: PublishQueueItem): List<PublishQueueItem> {
        val cur = loadAll(context)
        val next = listOf(item) + cur.filterNot { it.id == item.id }
        saveAll(context, next)
        return next
    }

    fun remove(context: Context, itemId: String): List<PublishQueueItem> {
        val next = loadAll(context).filterNot { it.id == itemId }
        saveAll(context, next)
        return next
    }
}

package com.ravnex.clip.pipeline

import java.util.UUID

enum class SourceQueueStatus(val labelTr: String) {
    PENDING("Sırada"),
    PROCESSING("İşleniyor"),
    COMPLETED("Tamamlandı"),
    FAILED("Başarısız"),
    CANCELLED("İptal Edildi")
}

data class SourceQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String,
    val status: SourceQueueStatus = SourceQueueStatus.PENDING,
    val producedClipCount: Int = 0,
    val errorMessage: String? = null
)

/**
 * Pure-Kotlin sequential multi-source queue state machine (§9 P2):
 *  - Strictly 1 active source at a time (prevents concurrent GPU/RAM OOM on mobile).
 *  - Fault-isolated: marking item N as FAILED still advances cleanly to item N+1.
 *  - Cancel marks remaining PENDING items cleanly without touching already-COMPLETED sources.
 */
object SourceQueueStateMachine {

    fun enqueue(
        existing: List<SourceQueueItem>,
        newItems: List<Pair<String, String>>,
        maxQueueSize: Int = 10
    ): List<SourceQueueItem> {
        val currentUris = existing.filter { it.status == SourceQueueStatus.PENDING || it.status == SourceQueueStatus.PROCESSING }
            .map { it.uriString }.toSet()
        val additions = newItems.filter { (uri, _) -> uri.isNotBlank() && uri !in currentUris }
            .map { (uri, name) ->
                SourceQueueItem(
                    uriString = uri,
                    displayName = name.ifBlank { "video.mp4" },
                    status = SourceQueueStatus.PENDING
                )
            }
        return (existing + additions).take(maxQueueSize)
    }

    fun nextPending(queue: List<SourceQueueItem>): SourceQueueItem? =
        queue.firstOrNull { it.status == SourceQueueStatus.PENDING }

    fun markProcessing(queue: List<SourceQueueItem>, id: String): List<SourceQueueItem> =
        queue.map { if (it.id == id) it.copy(status = SourceQueueStatus.PROCESSING, errorMessage = null) else it }

    fun markCompleted(queue: List<SourceQueueItem>, id: String, clipCount: Int): List<SourceQueueItem> =
        queue.map { if (it.id == id) it.copy(status = SourceQueueStatus.COMPLETED, producedClipCount = clipCount, errorMessage = null) else it }

    fun markFailed(queue: List<SourceQueueItem>, id: String, reason: String): List<SourceQueueItem> =
        queue.map { if (it.id == id) it.copy(status = SourceQueueStatus.FAILED, errorMessage = reason) else it }

    fun cancelRemaining(queue: List<SourceQueueItem>): List<SourceQueueItem> =
        queue.map {
            if (it.status == SourceQueueStatus.PENDING || it.status == SourceQueueStatus.PROCESSING) {
                it.copy(status = SourceQueueStatus.CANCELLED)
            } else it
        }

    fun removeItem(queue: List<SourceQueueItem>, id: String): List<SourceQueueItem> =
        queue.filterNot { it.id == id && it.status != SourceQueueStatus.PROCESSING }
}

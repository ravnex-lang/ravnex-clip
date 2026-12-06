package com.ravnex.clip.storage

import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.JobRecord

enum class ClipListFilter(val id: String, val labelTr: String) {
    ALL("all", "Tümü"),
    READY("ready", "Hazır"),
    UNSAVED("unsaved", "Kaydedilmedi"),
    FAILED("failed", "Başarısız")
}

enum class ClipListSort(val id: String, val labelTr: String) {
    NEWEST("newest", "En Yeni"),
    OLDEST("oldest", "En Eski"),
    SOURCE("source", "Kaynak Adı"),
    DURATION("duration", "Süre")
}

data class ClipJobGroup(
    val groupId: String,
    val title: String,
    val subtitle: String,
    val createdAtMs: Long,
    val isActiveJob: Boolean,
    val clips: List<ClipCandidate>
) {
    val readyClips: List<ClipCandidate>
        get() = clips.filter { it.status == ClipStatus.READY && it.outputFile?.exists() == true }
}

data class GalleryBatchSavePlan(
    val toSave: List<ClipCandidate>,
    val alreadySavedCount: Int,
    val missingFileCount: Int
)

/**
 * Pure-Kotlin V4.9+ Job-Group & Selection-Based Batch Operations Logic (Bug B / §15 — 100% JVM unit-testable!).
 *
 * Works identically on active job AND every past job in `jobHistory`, even when the app restarts and active
 * job clips are empty!
 */
object ClipBatchOperations {

    /**
     * Unifies active job + preserved past jobHistory into clean deduplicated [ClipJobGroup]s with search, filter & sort.
     */
    fun buildJobGroups(
        activeJobId: String,
        activeClips: List<ClipCandidate>,
        jobHistory: List<JobRecord>,
        searchQuery: String = "",
        filter: ClipListFilter = ClipListFilter.ALL,
        sort: ClipListSort = ClipListSort.NEWEST
    ): List<ClipJobGroup> {
        val q = searchQuery.trim().lowercase()
        val seenIds = HashSet<String>()
        val rawGroups = mutableListOf<ClipJobGroup>()

        fun matchesFilter(c: ClipCandidate): Boolean {
            if (q.isNotEmpty()) {
                val hay = "${c.title} ${c.seo?.primaryTitle.orEmpty()} ${c.sourceDisplayName} ${c.resolvedPartLabel.orEmpty()}".lowercase()
                if (q !in hay) return false
            }
            return when (filter) {
                ClipListFilter.ALL -> true
                ClipListFilter.READY -> c.status == ClipStatus.READY
                ClipListFilter.UNSAVED -> c.status == ClipStatus.READY && c.exportInfo?.savedGalleryUri.isNullOrBlank()
                ClipListFilter.FAILED -> c.status == ClipStatus.FAILED
            }
        }

        if (activeClips.isNotEmpty()) {
            val filteredActive = activeClips.filter(::matchesFilter)
            activeClips.forEach { seenIds += it.id }
            if (filteredActive.isNotEmpty()) {
                val srcName = activeClips.firstOrNull { it.sourceDisplayName.isNotBlank() }?.sourceDisplayName ?: "Aktif İş"
                rawGroups += ClipJobGroup(
                    groupId = activeJobId.ifBlank { "active_job" },
                    title = "Aktif Üretim · $srcName",
                    subtitle = "${filteredActive.size} klip",
                    createdAtMs = Long.MAX_VALUE,
                    isActiveJob = true,
                    clips = sortClips(filteredActive, sort)
                )
            }
        }

        val sortedJobs = when (sort) {
            ClipListSort.OLDEST -> jobHistory.sortedBy { it.createdAtMs }
            ClipListSort.SOURCE -> jobHistory.sortedBy { it.sourceDisplayName.lowercase() }
            else -> jobHistory.sortedByDescending { it.createdAtMs }
        }

        for (job in sortedJobs) {
            if (job.jobId == activeJobId && activeClips.isNotEmpty()) continue
            val distinctClips = job.clips.filter { it.id !in seenIds }
            distinctClips.forEach { seenIds += it.id }
            val filtered = distinctClips.filter(::matchesFilter)
            if (filtered.isNotEmpty()) {
                rawGroups += ClipJobGroup(
                    groupId = job.jobId,
                    title = job.sourceDisplayName.ifBlank { "Önceki İş" },
                    subtitle = "${job.platform.shortLabel} · ${filtered.size} klip",
                    createdAtMs = job.createdAtMs,
                    isActiveJob = false,
                    clips = sortClips(filtered, sort)
                )
            }
        }
        return rawGroups
    }

    private fun sortClips(clips: List<ClipCandidate>, sort: ClipListSort): List<ClipCandidate> = when (sort) {
        ClipListSort.DURATION -> clips.sortedByDescending { it.durationMs }
        ClipListSort.SOURCE -> clips.sortedBy { it.sourceDisplayName.lowercase() }
        ClipListSort.OLDEST -> clips.sortedBy { it.index }
        ClipListSort.NEWEST -> clips
    }

    /**
     * Plans an idempotent Gallery batch save: skips clips already saved with a valid gallery URI when
     * `skipAlreadySaved == true` so repeated clicks never flood Movies/RAVNEX Clip with duplicates!
     */
    fun planGalleryBatchSave(
        selectedClips: List<ClipCandidate>,
        skipAlreadySaved: Boolean = true,
        fileExistsCheck: (ClipCandidate) -> Boolean = { it.outputFile?.exists() == true }
    ): GalleryBatchSavePlan {
        val toSave = mutableListOf<ClipCandidate>()
        var alreadySaved = 0
        var missing = 0
        for (c in selectedClips) {
            if (c.status != ClipStatus.READY || !fileExistsCheck(c)) {
                missing++
                continue
            }
            if (skipAlreadySaved && !c.exportInfo?.savedGalleryUri.isNullOrBlank()) {
                alreadySaved++
                continue
            }
            toSave += c
        }
        return GalleryBatchSavePlan(toSave, alreadySaved, missing)
    }

    /** Counts total distinct clips across active job + preserved jobHistory (for accurate bottom-bar badge!). */
    fun totalDistinctClipCount(activeClips: List<ClipCandidate>, jobHistory: List<JobRecord>): Int {
        val ids = HashSet<String>()
        activeClips.forEach { ids += it.id }
        jobHistory.forEach { j -> j.clips.forEach { ids += it.id } }
        return ids.size
    }
}

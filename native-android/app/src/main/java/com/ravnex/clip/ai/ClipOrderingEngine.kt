package com.ravnex.clip.ai

import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.SeoPackage
import kotlin.random.Random

/**
 * Pure-Kotlin V4.6 Production Ordering & Optional Series Part Numbering Engine (§6.A):
 *  - Strictly decoupled from highlight selection strategy so RECOMMENDED / CHRONOLOGICAL / SHUFFLED
 *    can be applied reliably to ANY selected clip list.
 *  - Deterministic shuffle seed ensures identical ordering across retry/resume without losing or duplicating clips.
 *  - Source-scoped `seriesId` guarantees different source videos never mix Part 1/2/3 sequences.
 *  - `detectMissingPartNumbers` explicitly reports deleted or FAILED part gaps WITHOUT silently renumbering
 *    surviving clips!
 */
object ClipOrderingEngine {

    private val EXISTING_PART_PREFIX = Regex("""^(?:part|bölüm|ep\.?|episode)\s*\d+\s*[·:\-–—]\s*""", RegexOption.IGNORE_CASE)

    /** Builds a deterministic source-scoped series identifier so distinct source videos never collide. */
    fun buildSourceSeriesId(sourceFingerprint: String, jobId: String): String {
        val fpHex = sourceFingerprint.hashCode().toUInt().toString(16).padStart(8, '0')
        val jobTail = jobId.takeLast(8).ifBlank { "job" }
        return "series_${fpHex}_$jobTail"
    }

    /** Computes a deterministic non-zero shuffle seed for a job. */
    fun defaultSeedForJob(jobStartedMs: Long, sourceFingerprint: String): Long {
        val raw = jobStartedMs xor (sourceFingerprint.hashCode().toLong() shl 17) xor 0x5EED_4600L
        return if (raw == 0L) 0x46A1_9F01L else raw
    }

    /**
     * Applies [orderMode] and optional [enablePartNumbering] to logical clips BEFORE aspect-ratio expansion
     * so all aspect ratios (9:16, 16:9, 1:1…) of the same clip share identical `index`, `partNumber`, and `seriesId`.
     */
    fun applyOrderAndPartNumbers(
        clips: List<ClipCandidate>,
        orderMode: ClipOrderMode,
        enablePartNumbering: Boolean,
        orderSeed: Long,
        seriesId: String?,
        burnPartBadge: Boolean = false
    ): List<ClipCandidate> {
        if (clips.isEmpty()) return emptyList()

        val ordered: List<ClipCandidate> = when (orderMode) {
            ClipOrderMode.RECOMMENDED -> clips
            ClipOrderMode.CHRONOLOGICAL -> clips.sortedWith(
                compareBy<ClipCandidate>({ it.startMs }, { it.endMs }, { it.id })
            )
            ClipOrderMode.SHUFFLED -> {
                // Canonicalize input order by (startMs, endMs, id) before seeded shuffle so identical sets
                // with the same seed ALWAYS yield the exact same deterministic permutation across retries!
                val canonical = clips.sortedWith(compareBy<ClipCandidate>({ it.startMs }, { it.endMs }, { it.id }))
                val rng = Random(if (orderSeed == 0L) 0x46A1_9F01L else orderSeed)
                canonical.shuffled(rng)
            }
        }

        val resolvedSeriesId = if (enablePartNumbering) {
            seriesId?.takeIf { it.isNotBlank() }
                ?: buildSourceSeriesId(ordered.first().sourceFingerprint, ordered.first().jobId)
        } else null

        return ordered.mapIndexed { idx, clip ->
            val seqNum = idx + 1
            if (enablePartNumbering) {
                val cleanBaseTitle = stripPartPrefix(clip.title)
                val partLabel = clip.customPartLabel?.takeIf { it.isNotBlank() } ?: "Part $seqNum"
                val titled = if (cleanBaseTitle.isBlank()) partLabel else "$partLabel · $cleanBaseTitle"
                clip.copy(
                    index = seqNum,
                    title = titled,
                    partNumber = seqNum,
                    seriesId = resolvedSeriesId,
                    burnPartBadgeOnVideo = burnPartBadge
                )
            } else {
                clip.copy(
                    index = seqNum,
                    partNumber = null,
                    seriesId = null,
                    customPartLabel = null,
                    burnPartBadgeOnVideo = false
                )
            }
        }
    }

    /**
     * Detects missing or failed Part numbers within a series WITHOUT silently renumbering surviving clips (§6.A):
     *  - If Part 2 was deleted from [Part 1, Part 3], returns `[2]`.
     *  - If Part 2 FAILED while Part 1 & Part 3 are READY, returns `[2]`.
     *  - Never mixes clips from different `seriesId`s if [seriesIdFilter] is supplied.
     */
    fun detectMissingPartNumbers(
        clips: List<ClipCandidate>,
        expectedTotalParts: Int? = null,
        seriesIdFilter: String? = null
    ): List<Int> {
        val scoped = clips.filter { c ->
            c.partNumber != null && c.partNumber > 0 &&
                (seriesIdFilter.isNullOrBlank() || c.seriesId == seriesIdFilter)
        }
        if (scoped.isEmpty()) return emptyList()

        val maxPresent = scoped.maxOf { it.partNumber!! }
        val upper = maxOf(maxPresent, expectedTotalParts ?: 0)
        if (upper <= 1) return emptyList()

        val byPart = scoped.groupBy { it.partNumber!! }
        val missing = mutableListOf<Int>()
        for (p in 1..upper) {
            val group = byPart[p]
            if (group.isNullOrEmpty() || group.all { it.status == ClipStatus.FAILED }) {
                missing += p
            }
        }
        return missing
    }

    /** Integrates the optional Part label consistently into SEO primary title & cover headline without duplication. */
    fun applyPartToSeo(seo: SeoPackage, partLabel: String?): SeoPackage {
        val cleanLabel = partLabel?.trim()?.takeIf { it.isNotBlank() } ?: return seo
        val baseTitle = stripPartPrefix(seo.primaryTitle)
        val newTitle = if (seo.primaryTitle.startsWith(cleanLabel, ignoreCase = true)) {
            seo.primaryTitle
        } else {
            "$cleanLabel · $baseTitle"
        }
        val baseCover = stripPartPrefix(seo.coverHeadline)
        val newCover = if (seo.coverHeadline.startsWith(cleanLabel, ignoreCase = true)) {
            seo.coverHeadline
        } else {
            "$cleanLabel · $baseCover".take(42)
        }
        return seo.copy(primaryTitle = newTitle, coverHeadline = newCover)
    }

    private fun stripPartPrefix(raw: String): String =
        raw.trim().replace(EXISTING_PART_PREFIX, "").trim()
}

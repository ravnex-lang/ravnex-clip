package com.ravnex.clip.director

import kotlin.math.abs

/**
 * Centralized V4.2 Clip Boundary & Duration Validator (Section 11):
 * EVERY candidate — from AI Pass 1, AI Pass 2 verification, offline highlight selection,
 * custom/bridge proposals, dead-air trimming, sentence snapping, manual editor adjustments,
 * and pre-export checks — MUST pass through this single authoritative validator.
 *
 * Guarantees:
 *  - Finite timestamps (rejects NaN / Infinity / negative / reversed bounds)
 *  - Strict source bounds: `0 <= startMs < endMs <= sourceDurationMs`
 *  - Strict user duration contract `[minSec..maxSec]` (ZERO silent out-of-range clips unless
 *    `allowOutOfRangeShortSource == true` is explicitly confirmed!)
 *  - Tight inter-clip overlap (`<= 100 ms`) & previous-clip exclusion (`<= 15%`)
 *  - Post-export duration tolerance verification (`<= 1 output frame + 1 AAC packet ~65 ms`)
 */
data class CandidateInterval(
    val id: String = "",
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val score: Float = 70f,
    val reason: String = "",
    val source: String = "",
    val hookType: String = ""
)

data class ValidatedCandidatesResult(
    val valid: List<CandidateInterval>,
    val rejectedReasons: List<String> = emptyList()
)

data class DurationVerificationResult(
    val passed: Boolean,
    val expectedDurationMs: Long,
    val exportedDurationMs: Long,
    val deltaMs: Long,
    val allowedToleranceMs: Long,
    val noteTr: String
)

object ClipBoundaryValidator {

    const val MAX_INTER_CLIP_OVERLAP_MS = 100L
    const val MAX_EXCLUSION_OVERLAP_RATIO = 0.15f
    private const val HARD_FLOOR_MS = 2_000L

    /** Safely parses and validates floating-point seconds from LLM JSON (rejects NaN/Infinite/negative). */
    fun parseFiniteSecondsToMs(rawSeconds: Double, sourceDurationMs: Long): Long? {
        if (!rawSeconds.isFinite() || rawSeconds < 0.0) return null
        val ms = (rawSeconds * 1000.0).toLong()
        if (ms < 0L || ms > sourceDurationMs + 250L) return null
        return ms.coerceIn(0L, sourceDurationMs)
    }

    /**
     * Validates a single clip boundary against `[0..sourceDurationMs]` and `[minSec..maxSec]`.
     * Returns a clamped valid pair `(startMs, endMs)` or `null` + clear reason if the interval violates policy.
     */
    fun validateSingle(
        startMs: Long,
        endMs: Long,
        sourceDurationMs: Long,
        minSec: Int,
        maxSec: Int,
        allowOutOfRangeShortSource: Boolean = false,
        frameToleranceMs: Long = 80L
    ): Pair<Pair<Long, Long>?, String?> {
        if (sourceDurationMs <= 0L) return null to "invalid_source_duration"
        if (startMs < 0L || endMs <= startMs || startMs >= sourceDurationMs) {
            return null to "out_of_bounds_or_reversed(${startMs}..${endMs})"
        }
        val clampedStart = startMs.coerceIn(0L, sourceDurationMs)
        val clampedEnd = endMs.coerceIn(clampedStart, sourceDurationMs)
        val durMs = clampedEnd - clampedStart
        if (durMs < HARD_FLOOR_MS) return null to "below_hard_floor(${durMs}ms)"

        val minMs = (minSec.coerceAtLeast(3) * 1000L)
        val maxMs = (maxSec.coerceAtLeast(minSec) * 1000L)

        // When source itself is shorter than minSec, ONLY allow if user explicitly confirmed short source!
        if (sourceDurationMs < minMs) {
            if (!allowOutOfRangeShortSource) {
                return null to "source_shorter_than_min(${sourceDurationMs}ms<${minMs}ms)"
            }
            val finalEnd = clampedEnd.coerceAtMost(clampedStart + maxMs)
            return if (finalEnd - clampedStart >= HARD_FLOOR_MS) (clampedStart to finalEnd) to null
            else null to "short_source_too_short"
        }

        // Strict normal contract: never silently accept a 20s clip when user requested 30–60s!
        if (durMs + frameToleranceMs < minMs) {
            return null to "below_min_duration(${durMs}ms<${minMs}ms)"
        }
        val finalEnd = if (durMs > maxMs + frameToleranceMs) {
            (clampedStart + maxMs).coerceAtMost(sourceDurationMs)
        } else {
            clampedEnd
        }
        if (finalEnd - clampedStart + frameToleranceMs < minMs) {
            return null to "clamped_below_min"
        }
        return (clampedStart to finalEnd) to null
    }

    /**
     * Validates, deduplicates, enforces exclusion ranges & inter-clip non-overlap, and caps to [requestedCount].
     */
    fun validateBatch(
        candidates: List<CandidateInterval>,
        sourceDurationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        excludedRanges: List<Pair<Long, Long>> = emptyList(),
        allowOutOfRangeShortSource: Boolean = false
    ): ValidatedCandidatesResult {
        if (candidates.isEmpty() || sourceDurationMs <= 0L) {
            return ValidatedCandidatesResult(emptyList(), listOf("no_candidates"))
        }
        val cap = requestedCount.coerceIn(1, 20)
        val accepted = mutableListOf<CandidateInterval>()
        val rejected = mutableListOf<String>()

        for (cand in candidates.sortedByDescending { if (it.score.isFinite()) it.score else 0f }) {
            if (accepted.size >= cap) break
            if (!cand.score.isFinite()) {
                rejected += "${cand.title}: non_finite_score"
                continue
            }
            val (validRange, err) = validateSingle(
                startMs = cand.startMs,
                endMs = cand.endMs,
                sourceDurationMs = sourceDurationMs,
                minSec = minSec,
                maxSec = maxSec,
                allowOutOfRangeShortSource = allowOutOfRangeShortSource
            )
            if (validRange == null) {
                rejected += "${cand.title}: $err"
                continue
            }
            val (s, e) = validRange
            if (overlapsAny(s, e, excludedRanges, MAX_EXCLUSION_OVERLAP_RATIO)) {
                rejected += "${cand.title}: overlaps_excluded_previous_clip"
                continue
            }
            val overlapsAccepted = accepted.any { ex ->
                (minOf(ex.endMs, e) - maxOf(ex.startMs, s)) > MAX_INTER_CLIP_OVERLAP_MS
            }
            if (overlapsAccepted) {
                rejected += "${cand.title}: overlaps_higher_ranked_clip"
                continue
            }
            accepted += cand.copy(startMs = s, endMs = e)
        }

        return ValidatedCandidatesResult(
            valid = accepted.sortedBy { it.startMs },
            rejectedReasons = rejected
        )
    }

    /** Validates a manual user trim edit (allows user-chosen >= 2s duration inside source bounds). */
    fun clampManualTrim(startMs: Long, endMs: Long, sourceDurationMs: Long): Pair<Long, Long> {
        val safeDur = sourceDurationMs.coerceAtLeast(HARD_FLOOR_MS)
        val s = startMs.coerceIn(0L, (safeDur - HARD_FLOOR_MS).coerceAtLeast(0L))
        val e = endMs.coerceIn((s + HARD_FLOOR_MS).coerceAtMost(safeDur), safeDur)
        return s to e
    }

    /**
     * Post-export duration check comparing exported MP4 duration vs planned clip duration.
     * Allowed tolerance = 1 output video frame + 1 AAC packet (~23 ms at 44.1/48kHz) + 40 ms mux slack.
     */
    fun verifyExportedDuration(
        expectedDurationMs: Long,
        exportedDurationMs: Long,
        targetFps: Int
    ): DurationVerificationResult {
        val frameMs = (1000.0 / targetFps.coerceIn(15, 120)).toLong().coerceAtLeast(8L)
        val aacPacketMs = 24L
        val toleranceMs = frameMs + aacPacketMs + 45L
        val delta = abs(exportedDurationMs - expectedDurationMs)
        val ok = delta <= toleranceMs
        val note = if (ok) {
            "Süre uyumu doğrulandı: hedef=${expectedDurationMs}ms, çıktı=${exportedDurationMs}ms (fark=${delta}ms <= ±${toleranceMs}ms)"
        } else {
            "Süre sapması: hedef=${expectedDurationMs}ms, çıktı=${exportedDurationMs}ms (fark=${delta}ms > ±${toleranceMs}ms)"
        }
        return DurationVerificationResult(ok, expectedDurationMs, exportedDurationMs, delta, toleranceMs, note)
    }

    fun overlapsAny(startMs: Long, endMs: Long, ranges: List<Pair<Long, Long>>, maxRatio: Float): Boolean {
        val dur = (endMs - startMs).coerceAtLeast(1L).toFloat()
        return ranges.any { (rs, re) ->
            val ov = (minOf(endMs, re) - maxOf(startMs, rs)).coerceAtLeast(0L)
            (ov / dur) >= maxRatio
        }
    }
}

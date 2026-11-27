package com.ravnex.clip.ai

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Base64
import android.util.Log
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioAnalysisResult
import com.ravnex.clip.video.AudioExtractor
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs

data class RawHighlightSegment(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val score: Float,
    val reason: String,
    val source: String
)

data class TranscriptWindow(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val formattedText: String
)

data class HighlightAnalysisOutcome(
    val clips: List<ClipCandidate>,
    val audioAnalysis: AudioAnalysisResult
)

/**
 * Pure-Kotlin V3 full-video highlight selection math (100% JVM unit-testable):
 *  - Splits ANY length transcript into overlapping full-video windows (ZERO 24,000-char truncation!).
 *  - Cross-window near-duplicate elimination (time overlap + Turkish token Jaccard similarity).
 *  - Speech-pause & word-cue dead-air trimming (strips >0.6s leading / >0.8s trailing dead air while keeping natural sentences).
 *  - Strict [minSec..maxSec] guard: never silently outputs out-of-range clips when source < minSec unless explicitly confirmed.
 *  - Burst-adaptive variable clip durations with <=100ms zero overlap & <=15% exclusion overlap.
 *  - Explicitly labels local heuristic selection as NOT AI!
 */
object HighlightSelectionMath {

    private val TR_LOCALE = Locale("tr", "TR")
    private val STOP_WORDS = setOf(
        "ve", "ile", "bir", "bu", "şu", "o", "da", "de", "ki", "mi", "mı", "mu", "mü",
        "için", "ama", "fakat", "daha", "çok", "gibi", "olan", "ben", "sen", "biz", "siz",
        "var", "yok", "yani", "işte", "şey", "the", "and", "for", "that", "this", "with"
    )

    /**
     * Partitions the ENTIRE video's cues into overlapping chapters (default <= 5.5 min or <= 8,500 chars each)
     * so even a 60–120 minute video is analyzed from 00:00 to the very end without dropping the tail!
     */
    fun partitionFullTranscript(
        cues: List<SubtitleCue>,
        maxWindowDurationMs: Long = 330_000L,
        overlapMs: Long = 25_000L,
        maxCharsPerWindow: Int = 8_500
    ): List<TranscriptWindow> {
        if (cues.isEmpty()) return emptyList()
        val sorted = cues.sortedBy { it.startMs }
        val windows = mutableListOf<TranscriptWindow>()
        var startIdx = 0
        var winIdx = 0

        while (startIdx < sorted.size) {
            val winStartMs = sorted[startIdx].startMs
            val sb = StringBuilder()
            var endIdx = startIdx
            var winEndMs = sorted[startIdx].endMs

            while (endIdx < sorted.size) {
                val c = sorted[endIdx]
                val sp = if (!c.speakerLabel.isNullOrBlank()) "[${c.speakerLabel}] " else ""
                val line = "[${"%.1f".format(c.startMs / 1000.0)}s-${"%.1f".format(c.endMs / 1000.0)}s] $sp${c.text}\n"
                val exceedsTime = (c.endMs - winStartMs) > maxWindowDurationMs && endIdx > startIdx
                val exceedsChars = (sb.length + line.length) > maxCharsPerWindow && endIdx > startIdx
                if (exceedsTime || exceedsChars) break
                sb.append(line)
                winEndMs = c.endMs
                endIdx++
            }
            windows += TranscriptWindow(winIdx++, winStartMs, winEndMs, sb.toString().trim())
            if (endIdx >= sorted.size) break

            // Advance with overlap so a strong story spanning a chapter boundary is evaluated intact.
            val nextStartTime = (winEndMs - overlapMs).coerceAtLeast(winStartMs + 10_000L)
            var nextIdx = endIdx
            while (nextIdx > startIdx + 1 && sorted[nextIdx - 1].startMs >= nextStartTime) {
                nextIdx--
            }
            startIdx = if (nextIdx <= startIdx) endIdx else nextIdx
        }
        return windows
    }

    /**
     * V3 cross-window near-duplicate elimination:
     * Keeps the highest-scoring candidate when two proposals overlap >30% in time OR share >=55% Turkish content tokens.
     */
    fun deduplicateNarrativeProposals(
        proposals: List<AiHighlightProposal>,
        cues: List<SubtitleCue>
    ): List<AiHighlightProposal> {
        if (proposals.size <= 1) return proposals
        val kept = mutableListOf<AiHighlightProposal>()
        val keptTokenSets = mutableListOf<Set<String>>()

        for (cand in proposals.sortedByDescending { it.score }) {
            val candDur = (cand.endMs - cand.startMs).coerceAtLeast(1L)
            val candTokens = extractContentTokens(
                cues.filter { it.endMs > cand.startMs && it.startMs < cand.endMs }
                    .joinToString(" ") { it.text }
            )
            val candTitleTokens = extractContentTokens(cand.title)

            var isDup = false
            for (i in kept.indices) {
                val ex = kept[i]
                val exDur = (ex.endMs - ex.startMs).coerceAtLeast(1L)
                val ovMs = (minOf(ex.endMs, cand.endMs) - maxOf(ex.startMs, cand.startMs)).coerceAtLeast(0L)
                val minDur = minOf(exDur, candDur).toFloat()
                if (ovMs / minDur > 0.30f) {
                    isDup = true
                    break
                }
                val exTokens = keptTokenSets[i]
                if (candTokens.size >= 5 && exTokens.size >= 5 && jaccard(candTokens, exTokens) >= 0.55f) {
                    isDup = true
                    break
                }
                val exTitleTokens = extractContentTokens(ex.title)
                if (candTitleTokens.size >= 2 && exTitleTokens.size >= 2 &&
                    abs(cand.startMs - ex.startMs) <= 45_000L &&
                    jaccard(candTitleTokens, exTitleTokens) >= 0.75f
                ) {
                    isDup = true
                    break
                }
            }
            if (!isDup) {
                kept += cand
                keptTokenSets += candTokens
            }
        }
        return kept
    }

    /**
     * V3 dead-air trimming + sentence-boundary snapping:
     * Strips leading dead air (>600ms before first spoken word) and trailing silence (>800ms after last spoken word),
     * then snaps cleanly to sentence boundaries within [minSec..maxSec] so clips start crisp and never cut mid-sentence.
     */
    fun trimDeadAirToSpeech(
        proposal: AiHighlightProposal,
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int
    ): AiHighlightProposal {
        if (cues.isEmpty()) return proposal
        val minMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val maxMs = (maxSec * 1000L).coerceAtLeast(minMs)

        var start = proposal.startMs.coerceIn(0L, (durationMs - 2_000L).coerceAtLeast(0L))
        var end = proposal.endMs.coerceIn(start + 2_000L, durationMs)

        val inside = cues.filter { it.endMs > start + 200L && it.startMs < end - 200L }.sortedBy { it.startMs }
        if (inside.isNotEmpty()) {
            val firstWordStart = inside.first().words.firstOrNull()?.startMs ?: inside.first().startMs
            val lastWordEnd = inside.last().words.lastOrNull()?.endMs ?: inside.last().endMs

            // Trim leading dead air > 600ms if duration stays within minMs
            if (firstWordStart - start > 600L) {
                val trimmedStart = (firstWordStart - 150L).coerceAtLeast(start)
                if (end - trimmedStart >= minMs) {
                    start = trimmedStart
                }
            }
            // Trim trailing silence > 800ms if duration stays within minMs
            if (end - lastWordEnd > 800L) {
                val trimmedEnd = (lastWordEnd + 220L).coerceAtMost(end)
                if (trimmedEnd - start >= minMs) {
                    end = trimmedEnd
                }
            }
        }

        val trimmed = proposal.copy(startMs = start, endMs = end.coerceAtMost((start + maxMs).coerceAtMost(durationMs)))
        return snapProposalToCueBoundaries(trimmed, cues, durationMs, minSec, maxSec)
    }

    /**
     * Multi-signal V3 offline selection across the ENTIRE video:
     * Fuses PCM speech-burst energy, dynamic variance, pause boundaries, dead-air penalty, and visual scene transitions.
     * - Produces burst-adaptive variable durations across [minSec..maxSec] (never uniform fixed blocks!).
     * - Strict short-source guard: if durationMs < minSec*1000 and !allowOutOfRangeShortSource, returns emptyList()!
     * - Tight <=100ms zero-overlap and <=15% exclusion overlap guarantees!
     */
    fun selectOfflineHighlights(
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        rmsEnvelope: FloatArray,
        windowMs: Int,
        pauseTimestampsMs: List<Long>,
        sceneCutTimestampsMs: List<Long>,
        excludedRanges: List<Pair<Long, Long>> = emptyList(),
        allowOutOfRangeShortSource: Boolean = false
    ): List<RawHighlightSegment> {
        val safeDur = durationMs.coerceAtLeast(1_000L)
        val count = requestedCount.coerceIn(1, 12)
        val hardMinMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val hardMaxMs = (maxSec * 1000L).coerceAtLeast(hardMinMs)

        // Strict short-source guard: never silently return out-of-range clips unless user explicitly approved short source!
        if (safeDur < hardMinMs) {
            if (!allowOutOfRangeShortSource) return emptyList()
            return if (safeDur >= 3_000L && !overlapsAny(0L, safeDur, excludedRanges, 0.70f)) {
                listOf(
                    RawHighlightSegment(
                        title = "Tam Kaynak Bölümü",
                        startMs = 0L,
                        endMs = safeDur,
                        score = 60f,
                        reason = "Kullanıcı onayıyla minimum süreden ($minSec sn) kısa kaynağın tamamı alındı",
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                )
            } else emptyList()
        }

        val maxFeasible = (safeDur / hardMinMs).toInt().coerceAtLeast(1)
        val finalCount = count.coerceAtMost(maxFeasible)

        // Burst-adaptive candidate durations across [hardMinMs..hardMaxMs] so clips genuinely vary by speech structure
        val span = (hardMaxMs - hardMinMs).coerceAtLeast(0L)
        val lengthRatios = floatArrayOf(0.12f, 0.32f, 0.54f, 0.76f, 0.95f)
        val candidateLengths = lengthRatios.map { r ->
            (hardMinMs + (span * r).toLong()).coerceIn(hardMinMs, hardMaxMs).coerceAtMost(safeDur)
        }.distinct()

        val boundaries = (pauseTimestampsMs + sceneCutTimestampsMs).sorted()
        val candidates = mutableListOf<RawHighlightSegment>()
        val strideMs = (hardMinMs / 3L).coerceIn(1_800L, 5_000L)

        for (targetLen in candidateLengths) {
            var start = 0L
            while (start + hardMinMs <= safeDur) {
                val rawEnd = (start + targetLen).coerceAtMost(safeDur)
                var snappedStart = snapToNearestBoundary(start, boundaries, 2_000L)
                    .coerceIn(0L, (safeDur - hardMinMs).coerceAtLeast(0L))
                var snappedEnd = snapToNearestBoundary(rawEnd, boundaries, 2_400L)
                    .coerceIn(snappedStart + hardMinMs, (snappedStart + hardMaxMs).coerceAtMost(safeDur))

                // Trim leading/trailing dead air from RMS envelope if clip remains >= hardMinMs
                if (rmsEnvelope.isNotEmpty() && windowMs > 0) {
                    val trimmedStart = trimQuietLead(rmsEnvelope, windowMs, snappedStart, snappedEnd, hardMinMs)
                    val trimmedEnd = trimQuietTail(rmsEnvelope, windowMs, trimmedStart, snappedEnd, hardMinMs)
                    snappedStart = trimmedStart
                    snappedEnd = trimmedEnd
                }

                if ((snappedEnd - snappedStart) in hardMinMs..hardMaxMs &&
                    !overlapsAny(snappedStart, snappedEnd, excludedRanges, 0.15f)
                ) {
                    val energy = averageEnergy(rmsEnvelope, windowMs, snappedStart, snappedEnd)
                    val variance = energyVariance(rmsEnvelope, windowMs, snappedStart, snappedEnd)
                    val hookEnergy = averageEnergy(rmsEnvelope, windowMs, snappedStart, (snappedStart + 2_500L).coerceAtMost(snappedEnd))
                    val tailEnergy = averageEnergy(rmsEnvelope, windowMs, (snappedEnd - 1_500L).coerceAtLeast(snappedStart), snappedEnd)
                    val activeSpeechRatio = activeFraction(rmsEnvelope, windowMs, snappedStart, snappedEnd, 0.16f)
                    val sceneCount = sceneCutTimestampsMs.count { it in snappedStart..snappedEnd }
                    val sceneBonus = (sceneCount * 4.0f).coerceAtMost(12f)
                    val pauseBoundaryBonus =
                        (if (pauseTimestampsMs.any { abs(it - snappedStart) <= 850L }) 7f else 0f) +
                        (if (pauseTimestampsMs.any { abs(it - snappedEnd) <= 850L }) 7f else 0f)
                    val deadAirPenalty = ((1f - activeSpeechRatio) * 14f).coerceAtMost(12f)
                    val burstFitBonus = if (hookEnergy >= 0.25f && tailEnergy >= 0.15f) 4f else 0f

                    val score = (38f + energy * 18f + variance * 18f + hookEnergy * 11f +
                        activeSpeechRatio * 10f + sceneBonus + pauseBoundaryBonus + burstFitBonus - deadAirPenalty)
                        .coerceIn(40f, 96f)

                    val reason = when {
                        hookEnergy > 0.52f && sceneCount >= 1 -> "Güçlü giriş, aktif konuşma yoğunluğu ve sahne geçişi"
                        variance > 0.42f && pauseBoundaryBonus >= 7f -> "Doğal duraklama sınırları ve dinamik ses vurgusu"
                        sceneCount >= 2 -> "Görsel açıdan hareketli sahne akışı"
                        else -> "Dengeli konuşma yoğunluğu ve tamamlanmış bölüm sınırları"
                    }

                    candidates += RawHighlightSegment(
                        title = "",
                        startMs = snappedStart,
                        endMs = snappedEnd,
                        score = score,
                        reason = reason,
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                }
                start += strideMs
            }
        }

        // Greedy selection encouraging natural duration diversity across chosen clips & <=100ms zero overlap
        val chosen = mutableListOf<RawHighlightSegment>()
        for (cand in candidates.sortedByDescending { it.score }) {
            if (chosen.size >= finalCount) break
            val overlapsChosen = chosen.any { existing ->
                val ov = minOf(existing.endMs, cand.endMs) - maxOf(existing.startMs, cand.startMs)
                ov > 100L
            }
            if (!overlapsChosen) chosen += cand
        }

        // Fill remaining feasible non-excluded slots ONLY if unused non-overlapping time genuinely exists.
        if (chosen.size < finalCount) {
            var probe = 0L
            var fillIdx = 0
            while (chosen.size < finalCount && probe + hardMinMs <= safeDur) {
                val variedRatio = lengthRatios[(fillIdx * 2) % lengthRatios.size]
                val variedLen = (hardMinMs + (span * variedRatio).toLong()).coerceIn(hardMinMs, hardMaxMs)
                val e = (probe + variedLen).coerceAtMost(safeDur)
                val collidesChosen = chosen.any { minOf(it.endMs, e) - maxOf(it.startMs, probe) > 100L }
                val collidesExcluded = overlapsAny(probe, e, excludedRanges, 0.15f)
                if (!collidesChosen && !collidesExcluded && (e - probe) >= hardMinMs) {
                    chosen += RawHighlightSegment(
                        title = "",
                        startMs = probe,
                        endMs = e,
                        score = 56f,
                        reason = "Çakışmayan uygun bölüm (yerel zaman-sinyal seçimi)",
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                    probe = e + 200L
                    fillIdx++
                } else {
                    probe += 1_200L
                }
            }
        }

        return chosen.sortedBy { it.startMs }.mapIndexed { i, seg ->
            seg.copy(title = if (seg.title.isBlank()) "Öne Çıkan Bölüm ${i + 1}" else seg.title)
        }
    }

    /** Snaps AI-selected start/end timestamps cleanly to nearby cue sentence endings so sentences are never cut mid-word. */
    fun snapProposalToCueBoundaries(
        proposal: AiHighlightProposal,
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int
    ): AiHighlightProposal {
        if (cues.isEmpty()) return proposal
        val minMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val maxMs = (maxSec * 1000L).coerceAtLeast(minMs)

        // Snap start to nearest cue start within ±2.5s (preferring cue right after terminal punctuation)
        val nearStarts = cues.filter { abs(it.startMs - proposal.startMs) <= 2_500L }
        val sortedCues = cues.sortedBy { it.startMs }
        val sentenceStart = nearStarts.firstOrNull { c ->
            val idx = sortedCues.indexOf(c)
            idx == 0 || (idx > 0 && sortedCues[idx - 1].text.trim().lastOrNull() in setOf('.', '!', '?'))
        }
        val bestStartCue = sentenceStart ?: nearStarts.minByOrNull { abs(it.startMs - proposal.startMs) }
        val newStart = (bestStartCue?.startMs ?: proposal.startMs).coerceIn(0L, (durationMs - 2_000L).coerceAtLeast(0L))

        // Snap end to nearest cue end within ±3.2s, strongly preferring terminal punctuation (. ! ?)
        val nearEnds = cues.filter {
            abs(it.endMs - proposal.endMs) <= 3_200L &&
                it.endMs >= newStart + minMs &&
                it.endMs <= (newStart + maxMs).coerceAtMost(durationMs)
        }
        val punctEnd = nearEnds.filter { it.text.trim().lastOrNull() in setOf('.', '!', '?') }
            .minByOrNull { abs(it.endMs - proposal.endMs) }
        val bestEndCue = punctEnd ?: nearEnds.minByOrNull { abs(it.endMs - proposal.endMs) }

        var newEnd = (bestEndCue?.endMs ?: proposal.endMs).coerceIn(newStart + 2_000L, durationMs)
        if (newEnd - newStart > maxMs) newEnd = (newStart + maxMs).coerceAtMost(durationMs)
        return proposal.copy(startMs = newStart, endMs = newEnd)
    }

    fun mergeAiAndFallback(
        aiProposals: List<AiHighlightProposal>,
        aiLabel: String,
        fallback: List<RawHighlightSegment>,
        requestedCount: Int,
        excludedRanges: List<Pair<Long, Long>> = emptyList(),
        cues: List<SubtitleCue> = emptyList()
    ): List<RawHighlightSegment> {
        val dedupedAi = deduplicateNarrativeProposals(aiProposals, cues)
        val out = mutableListOf<RawHighlightSegment>()
        for (p in dedupedAi.sortedByDescending { it.score }) {
            if (out.size >= requestedCount) break
            val overlapsOut = out.any { minOf(it.endMs, p.endMs) - maxOf(it.startMs, p.startMs) > 100L }
            val overlapsExcl = overlapsAny(p.startMs, p.endMs, excludedRanges, 0.15f)
            if (!overlapsOut && !overlapsExcl) {
                val reasonPrefix = if (p.hookType.isNotBlank()) "[${p.hookType}] " else ""
                out += RawHighlightSegment(p.title, p.startMs, p.endMs, p.score, "$reasonPrefix${p.reason}", aiLabel)
            }
        }
        // Only supplement from fallback if AI returned fewer than requested AND genuine free segments exist
        for (fb in fallback.sortedByDescending { it.score }) {
            if (out.size >= requestedCount) break
            val overlapsOut = out.any { minOf(it.endMs, fb.endMs) - maxOf(it.startMs, fb.startMs) > 100L }
            val overlapsExcl = overlapsAny(fb.startMs, fb.endMs, excludedRanges, 0.15f)
            if (!overlapsOut && !overlapsExcl) out += fb
        }
        return out.sortedBy { it.startMs }
    }

    fun overlapsAny(startMs: Long, endMs: Long, ranges: List<Pair<Long, Long>>, maxRatio: Float): Boolean {
        val dur = (endMs - startMs).coerceAtLeast(1L).toFloat()
        return ranges.any { (rs, re) ->
            val ov = (minOf(endMs, re) - maxOf(startMs, rs)).coerceAtLeast(0L)
            (ov / dur) >= maxRatio
        }
    }

    private fun extractContentTokens(text: String): Set<String> =
        text.lowercase(TR_LOCALE)
            .replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .toSet()

    private fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return if (union <= 0) 0f else inter.toFloat() / union.toFloat()
    }

    private fun trimQuietLead(rms: FloatArray, windowMs: Int, startMs: Long, endMs: Long, minMs: Long): Long {
        var cur = startMs
        val maxTrimEnd = (endMs - minMs).coerceAtLeast(startMs)
        val maxShift = minOf(startMs + 2_500L, maxTrimEnd)
        while (cur + windowMs <= maxShift) {
            val idx = (cur / windowMs).toInt().coerceIn(0, rms.lastIndex)
            if (rms[idx] >= 0.16f) break
            cur += windowMs
        }
        return cur
    }

    private fun trimQuietTail(rms: FloatArray, windowMs: Int, startMs: Long, endMs: Long, minMs: Long): Long {
        var cur = endMs
        val minTrimEnd = (startMs + minMs).coerceAtMost(endMs)
        val minShift = maxOf(endMs - 2_500L, minTrimEnd)
        while (cur - windowMs >= minShift) {
            val idx = ((cur - windowMs) / windowMs).toInt().coerceIn(0, rms.lastIndex)
            if (rms[idx] >= 0.14f) break
            cur -= windowMs
        }
        return cur
    }

    private fun activeFraction(rms: FloatArray, windowMs: Int, startMs: Long, endMs: Long, threshold: Float): Float {
        if (rms.isEmpty() || windowMs <= 0) return 0.5f
        val sIdx = (startMs / windowMs).toInt().coerceIn(0, rms.lastIndex)
        val eIdx = (endMs / windowMs).toInt().coerceIn(sIdx, rms.lastIndex)
        var active = 0
        for (i in sIdx..eIdx) if (rms[i] >= threshold) active++
        return active.toFloat() / (eIdx - sIdx + 1).coerceAtLeast(1)
    }

    private fun snapToNearestBoundary(targetMs: Long, boundaries: List<Long>, toleranceMs: Long): Long {
        if (boundaries.isEmpty()) return targetMs
        var best = targetMs
        var bestDist = toleranceMs + 1L
        for (b in boundaries) {
            val d = abs(b - targetMs)
            if (d < bestDist) {
                bestDist = d
                best = b
            }
        }
        return best
    }

    private fun averageEnergy(rms: FloatArray, windowMs: Int, startMs: Long, endMs: Long): Float {
        if (rms.isEmpty() || windowMs <= 0) return 0f
        val sIdx = (startMs / windowMs).toInt().coerceIn(0, rms.lastIndex)
        val eIdx = (endMs / windowMs).toInt().coerceIn(sIdx, rms.lastIndex)
        var sum = 0f
        for (i in sIdx..eIdx) sum += rms[i]
        return sum / (eIdx - sIdx + 1)
    }

    private fun energyVariance(rms: FloatArray, windowMs: Int, startMs: Long, endMs: Long): Float {
        if (rms.isEmpty() || windowMs <= 0) return 0f
        val sIdx = (startMs / windowMs).toInt().coerceIn(0, rms.lastIndex)
        val eIdx = (endMs / windowMs).toInt().coerceIn(sIdx, rms.lastIndex)
        val mean = averageEnergy(rms, windowMs, startMs, endMs)
        var acc = 0f
        for (i in sIdx..eIdx) {
            val d = rms[i] - mean
            acc += d * d
        }
        return (acc / (eIdx - sIdx + 1)).coerceIn(0f, 1f) * 4f
    }
}

/**
 * Full-video V3 Highlight Analyzer (Section 4):
 *  1. Analyzes full audio energy + pause boundaries + coarse visual scene cuts across the ENTIRE video,
 *     and returns the AudioAnalysisResult so SmartCropEngine reuses it without decoding audio twice!
 *  2. If transcript + free/permitted AI provider exist:
 *     - Map: partitions the ENTIRE transcript (no 24k cutoff!) into overlapping chapters & collects top candidates.
 *     - Deduplicate: removes cross-window near-duplicates via time + Turkish token Jaccard overlap.
 *     - Trim & Snap: strips >0.6s leading / >0.8s trailing dead air & snaps to complete sentences.
 *     - Reduce & Critique: single quota-conscious 2nd-pass narrative/multimodal verification with honest disclosure
 *       ("Transkript + seçili örnek kareler; tüm video izlenmedi").
 *  3. Strictly enforces [minSec..maxSec] (never silently produces out-of-range short clips without confirmation)
 *     and honors [excludedRanges] (<=15% overlap) for diverse re-generation!
 */
class HighlightAnalyzer(private val orchestrator: AIOrchestrator?) {

    companion object {
        private const val TAG = "HighlightAnalyzer"
    }

    fun analyzeAndSelect(
        jobId: String,
        sourcePath: String,
        sourceFingerprint: String,
        sourceDisplayName: String,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        globalCues: List<SubtitleCue>,
        excludedRanges: List<Pair<Long, Long>>,
        defaultCropMode: CropMode,
        manualFocusX: Float,
        manualFocusY: Float,
        manualZoom: Float,
        subtitleStyle: SubtitleStyle,
        contentType: VideoContentType = VideoContentType.AUTO,
        allowOutOfRangeShortSource: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): List<ClipCandidate> = analyzeAndSelectWithAudio(
        jobId = jobId,
        sourcePath = sourcePath,
        sourceFingerprint = sourceFingerprint,
        sourceDisplayName = sourceDisplayName,
        durationMs = durationMs,
        minSec = minSec,
        maxSec = maxSec,
        requestedCount = requestedCount,
        globalCues = globalCues,
        excludedRanges = excludedRanges,
        defaultCropMode = defaultCropMode,
        manualFocusX = manualFocusX,
        manualFocusY = manualFocusY,
        manualZoom = manualZoom,
        subtitleStyle = subtitleStyle,
        contentType = contentType,
        allowOutOfRangeShortSource = allowOutOfRangeShortSource,
        onStatus = onStatus
    ).clips

    fun analyzeAndSelectWithAudio(
        jobId: String,
        sourcePath: String,
        sourceFingerprint: String,
        sourceDisplayName: String,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        globalCues: List<SubtitleCue>,
        excludedRanges: List<Pair<Long, Long>>,
        defaultCropMode: CropMode,
        manualFocusX: Float,
        manualFocusY: Float,
        manualZoom: Float,
        subtitleStyle: SubtitleStyle,
        contentType: VideoContentType = VideoContentType.AUTO,
        allowOutOfRangeShortSource: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): HighlightAnalysisOutcome {
        onStatus("Tüm videonun ses enerjisi ve konuşma duraklamaları analiz ediliyor…")
        val audio: AudioAnalysisResult = AudioExtractor.analyzeAudioEnergy(sourcePath, durationMs)

        onStatus("Tüm videonun sahne geçişleri ve hareket yoğunluğu taranıyor…")
        val sceneCuts = detectCoarseSceneCuts(sourcePath, durationMs)

        val offlineSegments = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durationMs,
            minSec = minSec,
            maxSec = maxSec,
            requestedCount = requestedCount,
            rmsEnvelope = audio.rmsEnvelope,
            windowMs = audio.windowMs,
            pauseTimestampsMs = audio.pauseTimestampsMs,
            sceneCutTimestampsMs = sceneCuts,
            excludedRanges = excludedRanges,
            allowOutOfRangeShortSource = allowOutOfRangeShortSource
        )

        val finalSegments = if (
            orchestrator != null &&
            globalCues.isNotEmpty() &&
            (durationMs >= minSec * 1000L || allowOutOfRangeShortSource) &&
            orchestrator.hasAnyProviderFor(Task.CONTENT_ANALYSIS)
        ) {
            runFullVideoAiSelection(
                sourcePath = sourcePath,
                cues = globalCues,
                durationMs = durationMs,
                minSec = minSec,
                maxSec = maxSec,
                requestedCount = requestedCount,
                excludedRanges = excludedRanges,
                contentType = contentType,
                offlineFallback = offlineSegments,
                onStatus = onStatus
            )
        } else {
            offlineSegments
        }

        val clips = finalSegments.mapIndexed { idx, seg ->
            ClipCandidate(
                jobId = jobId,
                sourceFingerprint = sourceFingerprint,
                sourceDisplayName = sourceDisplayName,
                index = idx + 1,
                title = seg.title,
                startMs = seg.startMs,
                endMs = seg.endMs,
                score = seg.score,
                reason = seg.reason,
                selectionSource = seg.source,
                cropMode = defaultCropMode,
                manualFocusX = manualFocusX,
                manualFocusY = manualFocusY,
                manualZoom = manualZoom,
                subtitles = SubtitleParser.sliceForClip(globalCues, seg.startMs, seg.endMs),
                subtitleStyle = subtitleStyle
            )
        }
        return HighlightAnalysisOutcome(clips = clips, audioAnalysis = audio)
    }

    private fun runFullVideoAiSelection(
        sourcePath: String,
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        excludedRanges: List<Pair<Long, Long>>,
        contentType: VideoContentType,
        offlineFallback: List<RawHighlightSegment>,
        onStatus: (String) -> Unit
    ): List<RawHighlightSegment> {
        val orch = orchestrator ?: return offlineFallback
        return try {
            val windows = HighlightSelectionMath.partitionFullTranscript(cues)
            val allProposals = mutableListOf<AiHighlightProposal>()
            var primaryProviderUsed: Provider? = null
            var primaryModelUsed = ""

            if (windows.size <= 1) {
                onStatus("AI tüm video transkriptinden en anlamlı $requestedCount klibi seçiyor…")
                val prompt = AIOrchestrator.buildHighlightPrompt(
                    transcript = windows.first().formattedText,
                    durationMs = durationMs,
                    minSec = minSec,
                    maxSec = maxSec,
                    requestedCount = requestedCount,
                    excludedRanges = excludedRanges,
                    contentType = contentType
                )
                val res = orch.complete(Task.CONTENT_ANALYSIS, prompt)
                primaryProviderUsed = res.provider
                primaryModelUsed = res.model
                allProposals += AIOrchestrator.parseHighlightResponse(res.text, durationMs, minSec, maxSec)
            } else {
                // Full-video overlapping Map-Reduce: analyze EVERY chapter so 27–60+ min videos are never truncated!
                val perWinTarget = (if (windows.size <= 4) 3 else 2).coerceAtLeast(2)
                for (win in windows) {
                    onStatus("Tüm video analizi — Bölüm ${win.index + 1}/${windows.size} (${win.startMs / 60000}dk–${win.endMs / 60000}dk)…")
                    val prompt = AIOrchestrator.buildHighlightPrompt(
                        transcript = win.formattedText,
                        durationMs = durationMs,
                        minSec = minSec,
                        maxSec = maxSec,
                        requestedCount = perWinTarget,
                        excludedRanges = excludedRanges,
                        contentType = contentType
                    )
                    runCatching {
                        val res = orch.complete(Task.CONTENT_ANALYSIS, prompt)
                        if (primaryProviderUsed == null) {
                            primaryProviderUsed = res.provider
                            primaryModelUsed = res.model
                        }
                        allProposals += AIOrchestrator.parseHighlightResponse(res.text, durationMs, minSec, maxSec)
                    }
                }
            }

            if (allProposals.isEmpty()) return offlineFallback

            // V3: Cross-window deduplication + dead-air trimming + sentence-boundary snapping + strict range check
            val minMs = if (durationMs >= minSec * 1000L) minSec * 1000L else 3_000L
            var refined = HighlightSelectionMath.deduplicateNarrativeProposals(allProposals, cues)
                .map { HighlightSelectionMath.trimDeadAirToSpeech(it, cues, durationMs, minSec, maxSec) }
                .filter { (it.endMs - it.startMs) >= minMs && !HighlightSelectionMath.overlapsAny(it.startMs, it.endMs, excludedRanges, 0.15f) }

            if (refined.isEmpty()) return offlineFallback

            // Global Reduce + optional Multimodal thumbnail & 2nd-model critique (max 1 compact verification call!)
            var verifiedSuffix = ""
            if (refined.size > requestedCount || orch.orderedPermittedProviders(Task.CONTENT_ANALYSIS).size >= 2) {
                val topCandidates = refined.sortedByDescending { it.score }.take((requestedCount * 2).coerceAtMost(8))
                val reviewResult = runSecondPassVerification(
                    orch = orch,
                    sourcePath = sourcePath,
                    candidates = topCandidates,
                    durationMs = durationMs,
                    minSec = minSec,
                    maxSec = maxSec,
                    requestedCount = requestedCount,
                    contentType = contentType,
                    firstProvider = primaryProviderUsed,
                    onStatus = onStatus
                )
                if (reviewResult != null) {
                    val reviewedRefined = HighlightSelectionMath.deduplicateNarrativeProposals(reviewResult.first, cues)
                        .map { HighlightSelectionMath.trimDeadAirToSpeech(it, cues, durationMs, minSec, maxSec) }
                        .filter { (it.endMs - it.startMs) >= minMs }
                    if (reviewedRefined.isNotEmpty()) {
                        refined = reviewedRefined
                        verifiedSuffix = " + Doğrulama: ${reviewResult.second}"
                    }
                }
            }

            val aiLabel = "AI: ${primaryProviderUsed?.displayName ?: "AI"} · $primaryModelUsed$verifiedSuffix"
            HighlightSelectionMath.mergeAiAndFallback(
                aiProposals = refined,
                aiLabel = aiLabel,
                fallback = offlineFallback,
                requestedCount = requestedCount,
                excludedRanges = excludedRanges,
                cues = cues
            )
        } catch (e: Exception) {
            Log.w(TAG, "AI highlight selection failed, falling back honestly to local analysis: ${ModelCatalogParser.redactSecrets(e.message.orEmpty())}")
            offlineFallback
        }
    }

    /**
     * Quota-conscious 2nd-pass global narrative critique & multimodal sample-frame check:
     * Uses at most 1 compact API call and HONESTLY discloses that only selected sample frames (not the full video) were inspected.
     */
    private fun runSecondPassVerification(
        orch: AIOrchestrator,
        sourcePath: String,
        candidates: List<AiHighlightProposal>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        contentType: VideoContentType,
        firstProvider: Provider?,
        onStatus: (String) -> Unit
    ): Pair<List<AiHighlightProposal>, String>? {
        return runCatching {
            val candJson = JSONArray()
            candidates.forEachIndexed { idx, c ->
                candJson.put(org.json.JSONObject()
                    .put("id", idx + 1)
                    .put("title", c.title)
                    .put("startSec", c.startMs / 1000.0)
                    .put("endSec", c.endMs / 1000.0)
                    .put("score", c.score.toInt())
                    .put("reason", c.reason))
            }
            val thumbs = extractCandidateThumbnails(sourcePath, candidates.take(4))
            val visionProviders = orch.orderedPermittedProviders(Task.VISION)
            val useVision = thumbs.isNotEmpty() && visionProviders.isNotEmpty()
            val secondTextProviders = if (firstProvider != null) {
                orch.orderedPermittedProviders(Task.CONTENT_ANALYSIS, excludeProviders = setOf(firstProvider))
            } else emptyList()

            val prompt = """
                Aşağıda ${contentType.labelTr} türünde bir videonun tamamından çıkarılmış aday klipler var.
                Görevin: Tek başına anlam bütünlüğü zayıf, cümle ortasında kesilen veya birbirini tekrarlayan adayları ele; en güçlü kanca + gelişme + kapanışa sahip, çakışmayan en iyi $requestedCount klibi seç ve sırala.
                ${if (useVision) "Ekli küçük görseller ilk adayların seçili orta kareleridir (tüm video değil); görsel açıdan net/canlı sahnelere öncelik ver." else ""}
                Her klip $minSec–$maxSec sn aralığında ve içeriğe göre farklı sürelerde olabilir.
                YALNIZCA geçerli JSON dizisi döndür:
                [{"title":"...","startSec":...,"endSec":...,"score":94,"hookType":"...","reason":"..."}]

                Adaylar:
                $candJson
            """.trimIndent()

            onStatus(
                if (useVision) "Multimodal aday kontrolü yapılıyor (transkript + seçili örnek kareler)…"
                else "İkinci model ile aday kliplerin anlatı kalitesi doğrulanıyor…"
            )
            val res = when {
                useVision -> orch.complete(Task.VISION, prompt, imagesJpegBase64 = thumbs)
                secondTextProviders.isNotEmpty() && firstProvider != null ->
                    orch.complete(Task.CONTENT_ANALYSIS, prompt, excludeProviders = setOf(firstProvider))
                else -> orch.complete(Task.CONTENT_ANALYSIS, prompt)
            }
            val parsed = AIOrchestrator.parseHighlightResponse(res.text, durationMs, minSec, maxSec)
            val modeNote = if (useVision) " (Transkript + seçili örnek kareler; tüm video izlenmedi)" else " (Transkript doğrulaması)"
            if (parsed.isNotEmpty()) parsed to "${res.provider.displayName}·${res.model}$modeNote" else null
        }.getOrNull()
    }

    private fun extractCandidateThumbnails(sourcePath: String, candidates: List<AiHighlightProposal>): List<String> {
        val out = mutableListOf<String>()
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(sourcePath)
            for (c in candidates) {
                val midUs = ((c.startMs + c.endMs) / 2L) * 1000L
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    r.getScaledFrameAtTime(midUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256)
                } else {
                    r.getFrameAtTime(midUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } ?: continue
                try {
                    val baos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 60, baos)
                    out += Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                } finally {
                    bmp.recycle()
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { r.release() }
        }
        return out
    }

    private fun detectCoarseSceneCuts(sourcePath: String, durationMs: Long): List<Long> {
        val cuts = mutableListOf<Long>()
        val samples = (durationMs / 2500L).toInt().coerceIn(6, 70)
        val stepMs = (durationMs / samples).coerceAtLeast(1000L)
        val retriever = MediaMetadataRetriever()
        var prevLuma: ByteArray? = null
        try {
            retriever.setDataSource(sourcePath)
            for (i in 0 until samples) {
                val tMs = i * stepMs
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 64, 64)
                } else {
                    retriever.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } ?: continue
                try {
                    val cur = sampleTinyLuma(bmp, 16, 9)
                    prevLuma?.let { prev ->
                        var diff = 0L
                        for (k in cur.indices) diff += abs((cur[k].toInt() and 0xFF) - (prev[k].toInt() and 0xFF))
                        if (diff.toFloat() / (cur.size * 255f) > 0.23f) cuts += tMs
                    }
                    prevLuma = cur
                } finally {
                    bmp.recycle()
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
        return cuts
    }

    private fun sampleTinyLuma(bmp: Bitmap, gw: Int, gh: Int): ByteArray {
        val out = ByteArray(gw * gh)
        val sw = bmp.width
        val sh = bmp.height
        var idx = 0
        for (y in 0 until gh) {
            val py = (y * sh / gh).coerceIn(0, sh - 1)
            for (x in 0 until gw) {
                val px = (x * sw / gw).coerceIn(0, sw - 1)
                val c = bmp.getPixel(px, py)
                out[idx++] = (((c shr 16 and 0xFF) * 77 + (c shr 8 and 0xFF) * 150 + (c and 0xFF) * 29) shr 8).toByte()
            }
        }
        return out
    }
}

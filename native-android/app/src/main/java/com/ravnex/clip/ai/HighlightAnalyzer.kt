package com.ravnex.clip.ai

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Base64
import android.util.Log
import com.ravnex.clip.director.CandidateInterval
import com.ravnex.clip.director.ClipBoundaryValidator
import com.ravnex.clip.director.ShotDetectionEngine
import com.ravnex.clip.director.SourceShotIndex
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
    val audioAnalysis: AudioAnalysisResult,
    val sourceShotIndex: SourceShotIndex? = null
)

/**
 * Pure-Kotlin V4.2 full-video highlight selection math (100% JVM unit-testable):
 *  - Splits ANY length transcript into overlapping full-video windows (ZERO 24,000-char truncation!).
 *  - Cross-window near-duplicate elimination (time overlap + Turkish token Jaccard similarity).
 *  - Speech-pause & word-cue dead-air trimming with natural 100–300 ms breath buffers strictly within [minSec..maxSec].
 *  - Calibrated 5-factor scoring (Anlatı/Süreklilik 30%, Hook 20%, Kapanış 20%, Görsel/İşitsel 20%, Özgünlük 10%,
 *    tuned per VideoContentType).
 *  - ALL candidates pass through centralized `ClipBoundaryValidator` (ZERO min/max violations, <=100ms inter-clip
 *    overlap, <=15% exclusion overlap).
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
     * Cross-window near-duplicate elimination:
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
     * V4.9+ Bug D / §05 Adjacent Related Clip Merger:
     * Merges consecutive related clips (e.g. 20s + 25s -> ~45s within maxSec = 60s) into ONE complete,
     * coherent narrative clip instead of fragmenting one story into broken pieces.
     *
     * Strict hard invariants:
     *  - NEVER exceeds `maxSec * 1000L` (e.g. `maxSec = 30` strictly forbids merging 20s + 25s!).
     *  - NEVER merges across gaps larger than `maxGapMs` (default 3.2s) or across excluded ranges.
     *  - NEVER exceeds `sourceDurationMs` or invents artificial filler clips when count decreases.
     */
    fun mergeAdjacentRelatedSegments(
        segments: List<RawHighlightSegment>,
        cues: List<SubtitleCue>,
        minSec: Int,
        maxSec: Int,
        sourceDurationMs: Long,
        excludedRanges: List<Pair<Long, Long>> = emptyList(),
        maxGapMs: Long = 3_200L
    ): List<RawHighlightSegment> {
        if (segments.size <= 1) return segments
        val hardMinMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val hardMaxMs = (maxSec * 1000L).coerceAtLeast(hardMinMs)
        val safeDur = sourceDurationMs.coerceAtLeast(1_000L)
        val sorted = segments.sortedBy { it.startMs }
        val result = mutableListOf<RawHighlightSegment>()
        var current = sorted.first()

        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val gapMs = next.startMs - current.endMs
            val mergedStart = current.startMs.coerceIn(0L, safeDur)
            val mergedEnd = next.endMs.coerceIn(mergedStart, safeDur)
            val mergedDur = mergedEnd - mergedStart

            val withinDuration = mergedDur in hardMinMs..hardMaxMs
            val gapClose = gapMs in -500L..maxGapMs
            val exclusionClear = !ClipBoundaryValidator.overlapsAny(
                mergedStart,
                mergedEnd,
                excludedRanges,
                ClipBoundaryValidator.MAX_EXCLUSION_OVERLAP_RATIO
            )
            val shouldMerge = withinDuration && gapClose && exclusionClear &&
                areAdjacentSegmentsRelated(current, next, cues, gapMs)

            if (shouldMerge) {
                val mergedScore = ((current.score + next.score) * 0.5f + 2.5f).coerceAtMost(98f)
                val mergedReason = if (current.reason == next.reason) {
                    "${current.reason} (ilgili ardışık bölüm bütünleştirildi)"
                } else {
                    "İlgili ardışık iki bölüm tek bütünlüklü anlatıda birleştirildi"
                }
                current = current.copy(
                    endMs = mergedEnd,
                    score = mergedScore,
                    reason = mergedReason
                )
            } else {
                result += current
                current = next
            }
        }
        result += current
        return result
    }

    private fun areAdjacentSegmentsRelated(
        a: RawHighlightSegment,
        b: RawHighlightSegment,
        cues: List<SubtitleCue>,
        gapMs: Long
    ): Boolean {
        val cuesA = cues.filter { it.endMs > a.startMs && it.startMs < a.endMs }.sortedBy { it.startMs }
        val cuesB = cues.filter { it.endMs > b.startMs && it.startMs < b.endMs }.sortedBy { it.startMs }
        if (cuesA.isEmpty() || cuesB.isEmpty()) {
            // Without transcript cues, only merge very tight continuous action segments (<= 1.0s gap)
            return gapMs in -300L..1_000L
        }
        val tokensA = extractContentTokens(cuesA.joinToString(" ") { it.text })
        val tokensB = extractContentTokens(cuesB.joinToString(" ") { it.text })
        val sim = jaccard(tokensA, tokensB)
        if (sim >= 0.14f) return true
        // V5 Turkish agglutinative stem similarity (e.g., "ayarlarını" <-> "ayarlarıyla" share 5-char root "ayarl")
        val stemsA = tokensA.map { it.take(5) }.toSet()
        val stemsB = tokensB.map { it.take(5) }.toSet()
        if (stemsA.size >= 3 && stemsB.size >= 3 && jaccard(stemsA, stemsB) >= 0.14f) return true

        val lastAText = cuesA.last().text.trim()
        val firstBText = cuesB.first().text.trim()
        val lastAChar = lastAText.lastOrNull()
        val aEndedMidThought = lastAChar != null && lastAChar !in setOf('.', '!', '?', '…')
        val firstBWord = firstBText.lowercase(TR_LOCALE)
            .replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
            .trim()
            .substringBefore(' ')
        val bContinuesThought = firstBWord in setOf(
            "ve", "ama", "fakat", "ancak", "çünkü", "yani", "sonra", "ardından", "ayrıca",
            "hatta", "üstelik", "böylece", "sonuç", "sonuçta", "özetle", "kısacası", "dolayısıyla",
            "bu", "o", "işte", "and", "but", "so", "because", "then", "also"
        )
        if ((aEndedMidThought || bContinuesThought) && gapMs <= 2_600L) return true

        // Continuous dialogue with minimal pause (<= 1.2s) and shared title topic or shared speaker
        val sharedSpeaker = !cuesA.last().speakerLabel.isNullOrBlank() &&
            cuesA.last().speakerLabel == cuesB.first().speakerLabel
        if (gapMs <= 1_200L && (sharedSpeaker || jaccard(extractContentTokens(a.title), extractContentTokens(b.title)) >= 0.25f)) {
            return true
        }
        return false
    }

    /**
     * V4.2 dead-air trimming + natural 100–300 ms breath buffers + sentence-boundary snapping:
     *  - Strips leading dead air (>600ms) & trailing silence (>800ms) while preserving 140ms lead-in and 220ms tail breath.
     *  - Respects `hasRealWordTimestamps` (does not aggressively sub-slice estimated word timings).
     *  - Snaps cleanly to complete sentences within `[minSec..maxSec]` so spoken thoughts are NEVER chopped by a mid-sentence shot cut!
     */
    fun trimDeadAirToSpeech(
        proposal: AiHighlightProposal,
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int
    ): AiHighlightProposal {
        if (cues.isEmpty() || durationMs <= 0L) return proposal
        val minMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val maxMs = (maxSec * 1000L).coerceAtLeast(minMs)
        val minFloor = minOf(2_000L, durationMs)

        var start = proposal.startMs.coerceIn(0L, (durationMs - minFloor).coerceAtLeast(0L))
        var end = proposal.endMs.coerceIn((start + minFloor).coerceAtMost(durationMs), durationMs)

        val inside = cues.filter { it.endMs > start + 200L && it.startMs < end - 200L }.sortedBy { it.startMs }
        if (inside.isNotEmpty()) {
            val firstCue = inside.first()
            val lastCue = inside.last()
            val firstHasRealWords = firstCue.hasRealWordTimestamps && firstCue.words.isNotEmpty()
            val lastHasRealWords = lastCue.hasRealWordTimestamps && lastCue.words.isNotEmpty()

            val firstWordStart = if (firstHasRealWords) firstCue.words.first().startMs else firstCue.startMs
            val lastWordEnd = if (lastHasRealWords) lastCue.words.last().endMs else lastCue.endMs

            // Natural 140 ms lead-in breath buffer when stripping >600ms dead air
            if (firstWordStart - start > 600L) {
                val trimmedStart = (firstWordStart - 140L).coerceAtLeast(start)
                if (end - trimmedStart >= minMs) {
                    start = trimmedStart
                }
            }
            // Natural 220 ms tail breath buffer when stripping >800ms trailing silence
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
     * Multi-signal V4.2 offline selection across the ENTIRE video (with optional full-video shot index):
     * Fuses PCM speech-burst energy, dynamic variance, pause boundaries, dead-air penalty, and full-video shot density
     * using calibrated 5-factor editorial weights tuned per `VideoContentType`.
     * - Shot cuts inside continuous speech NEVER prematurely terminate a spoken segment!
     * - Passes ALL final intervals through centralized `ClipBoundaryValidator.validateBatch` (ZERO min/max violations!).
     */
    /**
     * V4.6 Contiguous Chronological Series Partitioning (§6.A & §6.B):
     * Splits the source video sequentially from start to end into non-overlapping `[minSec..maxSec]` chapters
     * snapped cleanly to complete sentences (`.!?…`) or speech pauses, with zero artificial duplicate filling
     * when source duration cannot satisfy `requestedCount * minSec`.
     */
    fun selectContiguousChronologicalSeries(
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        cues: List<SubtitleCue> = emptyList(),
        pauseTimestampsMs: List<Long> = emptyList(),
        sceneCutTimestampsMs: List<Long> = emptyList(),
        excludedRanges: List<Pair<Long, Long>> = emptyList(),
        allowOutOfRangeShortSource: Boolean = false
    ): List<RawHighlightSegment> {
        val safeDur = durationMs.coerceAtLeast(1_000L)
        val count = requestedCount.coerceIn(1, 12)
        val hardMinMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val hardMaxMs = (maxSec * 1000L).coerceAtLeast(hardMinMs)

        if (safeDur < hardMinMs) {
            if (!allowOutOfRangeShortSource) return emptyList()
            return listOf(
                RawHighlightSegment(
                    title = "Bölüm 1",
                    startMs = 0L,
                    endMs = safeDur,
                    score = 72f,
                    reason = "Kullanıcı onayıyla minimum süreden ($minSec sn) kısa kaynağın tamamı Bölüm 1 olarak alındı",
                    source = "Ardışık Kronolojik Seri Bölümleme"
                )
            )
        }

        val sortedCues = cues.sortedBy { it.startMs }
        val sentenceEnds = sortedCues.mapIndexedNotNull { idx, q ->
            val endsPunct = q.text.trim().lastOrNull() in setOf('.', '!', '?', '…')
            val longPause = idx == sortedCues.lastIndex || (sortedCues[idx + 1].startMs - q.endMs) >= 380L
            if (endsPunct || longPause) (q.endMs + 160L).coerceAtMost(safeDur) else null
        }
        val allBoundaries = (sentenceEnds + pauseTimestampsMs + sceneCutTimestampsMs).distinct().sorted()

        val maxFeasible = (safeDur / hardMinMs).toInt().coerceAtLeast(1)
        val targetCount = count.coerceAtMost(maxFeasible)
        val idealLen = (safeDur / targetCount).coerceIn(hardMinMs, hardMaxMs)

        val rawCandidates = mutableListOf<CandidateInterval>()
        var cursorMs = 0L
        var chapterIdx = 0
        while (chapterIdx < targetCount && cursorMs + hardMinMs <= safeDur) {
            // Skip any previously excluded range cleanly without overlapping
            val blocking = excludedRanges.firstOrNull { (es, ee) ->
                cursorMs < ee && (cursorMs + hardMinMs) > es
            }
            if (blocking != null) {
                cursorMs = blocking.second.coerceAtLeast(cursorMs + 500L)
                continue
            }
            if (cursorMs + hardMinMs > safeDur) break

            val remaining = safeDur - cursorMs
            val isLastPlanned = chapterIdx == targetCount - 1
            val rawEnd = if (isLastPlanned && remaining <= hardMaxMs) {
                safeDur
            } else {
                (cursorMs + idealLen).coerceAtMost(safeDur)
            }

            val minEnd = (cursorMs + hardMinMs).coerceAtMost(safeDur)
            val maxEnd = (cursorMs + hardMaxMs).coerceAtMost(safeDur)

            // Prefer complete sentence boundary inside [minEnd..maxEnd] within ±4.0s of rawEnd
            val bestSentenceEnd = sentenceEnds
                .filter { it in minEnd..maxEnd && abs(it - rawEnd) <= 4_000L }
                .minByOrNull { abs(it - rawEnd) }
            val bestAnyBoundary = allBoundaries
                .filter { it in minEnd..maxEnd && abs(it - rawEnd) <= 3_500L }
                .minByOrNull { abs(it - rawEnd) }

            val chosenEnd = (bestSentenceEnd ?: bestAnyBoundary ?: rawEnd).coerceIn(minEnd, maxEnd)
            val dur = chosenEnd - cursorMs
            if (dur in hardMinMs..hardMaxMs &&
                !ClipBoundaryValidator.overlapsAny(cursorMs, chosenEnd, excludedRanges, ClipBoundaryValidator.MAX_EXCLUSION_OVERLAP_RATIO)
            ) {
                val chapterNum = chapterIdx + 1
                rawCandidates += CandidateInterval(
                    title = "Bölüm $chapterNum",
                    startMs = cursorMs,
                    endMs = chosenEnd,
                    score = (84f - chapterIdx * 0.5f).coerceAtLeast(68f),
                    reason = "Kaynak videonun $chapterNum. ardışık kronolojik bölümü (doğal sınırda çakışmasız)",
                    source = "Ardışık Kronolojik Seri Bölümleme"
                )
                chapterIdx++
                cursorMs = chosenEnd
            } else {
                cursorMs += 1_000L
            }
        }

        val validated = ClipBoundaryValidator.validateBatch(
            candidates = rawCandidates,
            sourceDurationMs = safeDur,
            minSec = minSec,
            maxSec = maxSec,
            requestedCount = targetCount,
            excludedRanges = excludedRanges,
            allowOutOfRangeShortSource = allowOutOfRangeShortSource
        ).valid.sortedBy { it.startMs }

        return validated.mapIndexed { idx, seg ->
            RawHighlightSegment(
                title = "Bölüm ${idx + 1}",
                startMs = seg.startMs,
                endMs = seg.endMs,
                score = seg.score,
                reason = seg.reason,
                source = seg.source
            )
        }
    }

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
        allowOutOfRangeShortSource: Boolean = false,
        contentType: VideoContentType = VideoContentType.AUTO,
        ocrEvents: List<com.ravnex.clip.ml.OcrTimelineEvent> = emptyList(),
        motionScoresByMs: List<Pair<Long, Float>> = emptyList(),
        cues: List<SubtitleCue> = emptyList(),
        selectionStrategy: com.ravnex.clip.model.ClipSelectionStrategy = com.ravnex.clip.model.ClipSelectionStrategy.CLASSIC_BALANCED
    ): List<RawHighlightSegment> {
        if (selectionStrategy == com.ravnex.clip.model.ClipSelectionStrategy.CHRONOLOGICAL_SERIES) {
            return selectContiguousChronologicalSeries(
                durationMs = durationMs,
                minSec = minSec,
                maxSec = maxSec,
                requestedCount = requestedCount,
                cues = cues,
                pauseTimestampsMs = pauseTimestampsMs,
                sceneCutTimestampsMs = sceneCutTimestampsMs,
                excludedRanges = excludedRanges,
                allowOutOfRangeShortSource = allowOutOfRangeShortSource
            )
        }
        val safeDur = durationMs.coerceAtLeast(1_000L)
        val count = requestedCount.coerceIn(1, 12)
        val hardMinMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val hardMaxMs = (maxSec * 1000L).coerceAtLeast(hardMinMs)

        // Strict short-source guard via centralized ClipBoundaryValidator
        if (safeDur < hardMinMs) {
            if (!allowOutOfRangeShortSource) return emptyList()
            val shortCheck = ClipBoundaryValidator.validateBatch(
                candidates = listOf(
                    CandidateInterval(
                        title = "Tam Kaynak Bölümü",
                        startMs = 0L,
                        endMs = safeDur,
                        score = 60f,
                        reason = "Kullanıcı onayıyla minimum süreden ($minSec sn) kısa kaynağın tamamı alındı",
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                ),
                sourceDurationMs = safeDur,
                minSec = minSec,
                maxSec = maxSec,
                requestedCount = 1,
                excludedRanges = excludedRanges,
                allowOutOfRangeShortSource = true
            )
            return shortCheck.valid.map {
                RawHighlightSegment(it.title, it.startMs, it.endMs, it.score, it.reason, it.source)
            }
        }

        val maxFeasible = (safeDur / hardMinMs).toInt().coerceAtLeast(1)
        val finalCount = count.coerceAtMost(maxFeasible)

        // Calibrated 5-factor weights (sum = 1.0): Continuity/Narrative, Hook, Payoff/Closure, Audio/Visual, Distinctiveness
        val (wNarr, wHook, wPayoff, wAv, wUniq) = when (selectionStrategy) {
            com.ravnex.clip.model.ClipSelectionStrategy.CONTEXTUAL_NARRATIVE -> floatArrayOf(0.40f, 0.18f, 0.24f, 0.08f, 0.10f)
            com.ravnex.clip.model.ClipSelectionStrategy.ACTION_GAMING -> floatArrayOf(0.15f, 0.28f, 0.17f, 0.30f, 0.10f)
            com.ravnex.clip.model.ClipSelectionStrategy.SPEECH_PODCAST -> floatArrayOf(0.38f, 0.18f, 0.24f, 0.10f, 0.10f)
            else -> when (contentType) {
                VideoContentType.GAMING -> floatArrayOf(0.20f, 0.25f, 0.20f, 0.25f, 0.10f)
                VideoContentType.PODCAST_INTERVIEW, VideoContentType.EDUCATION -> floatArrayOf(0.35f, 0.20f, 0.22f, 0.13f, 0.10f)
                VideoContentType.ENTERTAINMENT_MULTI -> floatArrayOf(0.26f, 0.22f, 0.22f, 0.20f, 0.10f)
                else -> floatArrayOf(0.30f, 0.20f, 0.20f, 0.20f, 0.10f)
            }
        }

        // Burst-adaptive candidate durations across [hardMinMs..hardMaxMs]
        val span = (hardMaxMs - hardMinMs).coerceAtLeast(0L)
        val lengthRatios = floatArrayOf(0.12f, 0.32f, 0.54f, 0.76f, 0.95f)
        val candidateLengths = lengthRatios.map { r ->
            (hardMinMs + (span * r).toLong()).coerceIn(hardMinMs, hardMaxMs).coerceAtMost(safeDur)
        }.distinct()

        // Prefer speech pause boundaries for start/end snapping; use shot cuts ONLY when audio is quiet there
        // so an editorial cut mid-sentence NEVER breaks a spoken thought!
        val quietShotBoundaries = sceneCutTimestampsMs.filter { cutMs ->
            rmsEnvelope.isEmpty() || windowMs <= 0 ||
                averageEnergy(rmsEnvelope, windowMs, (cutMs - 200L).coerceAtLeast(0L), (cutMs + 200L).coerceAtMost(safeDur)) < 0.22f
        }
        val boundaries = (pauseTimestampsMs + quietShotBoundaries).sorted()
        val candidates = mutableListOf<CandidateInterval>()
        val strideMs = (hardMinMs / 3L).coerceIn(1_800L, 5_000L)

        for (targetLen in candidateLengths) {
            var start = 0L
            while (start + hardMinMs <= safeDur) {
                val rawEnd = (start + targetLen).coerceAtMost(safeDur)
                var snappedStart = snapToNearestBoundary(start, boundaries, 3_200L)
                    .coerceIn(0L, (safeDur - hardMinMs).coerceAtLeast(0L))
                val maxEndBound = (snappedStart + hardMaxMs).coerceAtMost(safeDur)
                val minEndBound = (snappedStart + hardMinMs).coerceAtMost(maxEndBound)
                var snappedEnd = snapToNearestBoundary(rawEnd, boundaries, 3_600L)
                    .coerceIn(minEndBound, maxEndBound)

                if (rmsEnvelope.isNotEmpty() && windowMs > 0) {
                    val trimmedStart = trimQuietLead(rmsEnvelope, windowMs, snappedStart, snappedEnd, hardMinMs)
                    val trimmedEnd = trimQuietTail(rmsEnvelope, windowMs, trimmedStart, snappedEnd, hardMinMs)
                    snappedStart = trimmedStart
                    snappedEnd = trimmedEnd
                }

                if ((snappedEnd - snappedStart) in hardMinMs..hardMaxMs &&
                    !ClipBoundaryValidator.overlapsAny(snappedStart, snappedEnd, excludedRanges, 0.15f)
                ) {
                    val energy = averageEnergy(rmsEnvelope, windowMs, snappedStart, snappedEnd)
                    val variance = energyVariance(rmsEnvelope, windowMs, snappedStart, snappedEnd)
                    val hookEnergy = averageEnergy(rmsEnvelope, windowMs, snappedStart, (snappedStart + 2_500L).coerceAtMost(snappedEnd))
                    val tailEnergy = averageEnergy(rmsEnvelope, windowMs, (snappedEnd - 1_500L).coerceAtLeast(snappedStart), snappedEnd)
                    val activeSpeechRatio = activeFraction(rmsEnvelope, windowMs, snappedStart, snappedEnd, 0.16f)
                    val sceneCount = sceneCutTimestampsMs.count { it in snappedStart..snappedEnd }

                    val hasStartPause = pauseTimestampsMs.any { abs(it - snappedStart) <= 850L }
                    val hasEndPause = pauseTimestampsMs.any { abs(it - snappedEnd) <= 850L }

                    // Penalize cutting directly through active speech (mid-word / mid-sentence cuts!)
                    val startEdgeRms = if (snappedStart > 350L && rmsEnvelope.isNotEmpty() && windowMs > 0) {
                        averageEnergy(rmsEnvelope, windowMs, (snappedStart - 180L).coerceAtLeast(0L), (snappedStart + 180L).coerceAtMost(safeDur))
                    } else 0f
                    val endEdgeRms = if (snappedEnd < safeDur - 350L && rmsEnvelope.isNotEmpty() && windowMs > 0) {
                        averageEnergy(rmsEnvelope, windowMs, (snappedEnd - 180L).coerceAtLeast(0L), (snappedEnd + 180L).coerceAtMost(safeDur))
                    } else 0f
                    val midSpeechCutPenalty = (if (!hasStartPause && startEdgeRms >= 0.24f) 10f else 0f) +
                        (if (!hasEndPause && endEdgeRms >= 0.24f) 10f else 0f)

                    // 5 normalized factors in [0..100]
                    val narrFactor = (activeSpeechRatio * 75f + (if (hasStartPause) 15f else 0f) + (if (hasEndPause) 10f else 0f)).coerceIn(0f, 100f)
                    val hookFactor = (hookEnergy * 95f + (if (hasStartPause) 12f else 0f)).coerceIn(0f, 100f)
                    val payoffFactor = ((if (hasEndPause) 45f else 15f) + tailEnergy * 55f).coerceIn(0f, 100f)
                    val avFactor = (energy * 42f + variance * 38f + (sceneCount * 8f).coerceAtMost(28f)).coerceIn(0f, 100f)
                    val uniqFactor = (55f + (variance * 30f).coerceAtMost(35f)).coerceIn(0f, 100f)

                    val deadAirPenaltyRaw = ((1f - activeSpeechRatio) * 14f).coerceAtMost(12f)

                    // V4.5+ / V4.6 visual event factor: OCR banners/score deltas + motion peaks
                    val visualEvt = visualEventFactor(snappedStart, snappedEnd, ocrEvents, motionScoresByMs)
                    val visualWeight = if (ocrEvents.isEmpty() && motionScoresByMs.isEmpty()) 0f
                    else if (selectionStrategy == com.ravnex.clip.model.ClipSelectionStrategy.ACTION_GAMING) 0.30f
                    else when (contentType) {
                        VideoContentType.GAMING -> 0.24f
                        VideoContentType.EDUCATION -> 0.14f
                        VideoContentType.ENTERTAINMENT_MULTI -> 0.12f
                        else -> 0.08f
                    }
                    val deadAirPenalty = deadAirPenaltyRaw * (1f - (visualEvt / 100f).coerceIn(0f, 0.85f))
                    val narrCheck = scoreNarrativeCompleteness(
                        startMs = snappedStart,
                        endMs = snappedEnd,
                        cues = cues,
                        rmsEnvelope = rmsEnvelope,
                        windowMs = windowMs
                    )
                    val baseScore = narrFactor * wNarr + hookFactor * wHook + payoffFactor * wPayoff +
                        avFactor * wAv + uniqFactor * wUniq
                    val rawScore = (baseScore * (1f - visualWeight) + visualEvt * visualWeight +
                        (if (visualEvt >= 55f) visualEvt * 0.08f else 0f) +
                        narrCheck.netAdjustment -
                        deadAirPenalty - midSpeechCutPenalty).coerceIn(32f, 96f)

                    val topOcr = ocrEvents
                        .filter { it.ptsUs / 1000L in snappedStart..snappedEnd }
                        .maxByOrNull { it.weight }
                    val reason = when {
                        topOcr != null && topOcr.weight >= 0.6f -> "Ekran olayı: ${topOcr.label} (OCR) + görsel hareket zirvesi"
                        visualEvt >= 60f && activeSpeechRatio < 0.25f -> "Konuşmasız yüksek aksiyon / görsel hareket zirvesi"
                        narrCheck.hasDialogue && narrCheck.hasStrongOpening && narrCheck.hasCompleteClosing ->
                            "Tamamlanmış giriş-kapanış konuşma bütünlüğü + dengeli vurgu"
                        hookEnergy > 0.52f && sceneCount >= 1 -> "Güçlü giriş, aktif konuşma yoğunluğu ve sahne geçişi"
                        variance > 0.42f && (hasStartPause || hasEndPause) -> "Doğal duraklama sınırları ve dinamik ses vurgusu"
                        sceneCount >= 2 -> "Görsel açıdan hareketli sahne akışı"
                        else -> "Dengeli konuşma yoğunluğu ve tamamlanmış bölüm sınırları"
                    }

                    candidates += CandidateInterval(
                        title = "",
                        startMs = snappedStart,
                        endMs = snappedEnd,
                        score = rawScore,
                        reason = reason,
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                }
                start += strideMs
            }
        }

        // Centralized validation: enforces strict [minSec..maxSec], <=100ms inter-clip overlap, <=15% exclusion overlap!
        val validated = ClipBoundaryValidator.validateBatch(
            candidates = candidates,
            sourceDurationMs = safeDur,
            minSec = minSec,
            maxSec = maxSec,
            requestedCount = finalCount,
            excludedRanges = excludedRanges,
            allowOutOfRangeShortSource = allowOutOfRangeShortSource
        ).valid.toMutableList()

        // Fill remaining feasible non-excluded slots ONLY if unused non-overlapping time genuinely exists.
        if (validated.size < finalCount) {
            var probe = 0L
            var fillIdx = 0
            while (validated.size < finalCount && probe + hardMinMs <= safeDur) {
                val variedRatio = lengthRatios[(fillIdx * 2) % lengthRatios.size]
                val variedLen = (hardMinMs + (span * variedRatio).toLong()).coerceIn(hardMinMs, hardMaxMs)
                val e = (probe + variedLen).coerceAtMost(safeDur)
                val collidesChosen = validated.any { minOf(it.endMs, e) - maxOf(it.startMs, probe) > ClipBoundaryValidator.MAX_INTER_CLIP_OVERLAP_MS }
                val collidesExcluded = ClipBoundaryValidator.overlapsAny(probe, e, excludedRanges, ClipBoundaryValidator.MAX_EXCLUSION_OVERLAP_RATIO)
                val (okRange, _) = ClipBoundaryValidator.validateSingle(probe, e, safeDur, minSec, maxSec, allowOutOfRangeShortSource)
                if (!collidesChosen && !collidesExcluded && okRange != null) {
                    validated += CandidateInterval(
                        title = "",
                        startMs = okRange.first,
                        endMs = okRange.second,
                        score = 56f,
                        reason = "Çakışmayan uygun bölüm (yerel zaman-sinyal seçimi)",
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                    probe = okRange.second + 200L
                    fillIdx++
                } else {
                    probe += 1_200L
                }
            }
        }

        val sortedFinal = validated.sortedBy { it.startMs }.toMutableList()
        if (cues.isNotEmpty() && safeDur >= hardMinMs) {
            for (idx in sortedFinal.indices) {
                val cur = sortedFinal[idx]
                val snapped = snapProposalToCueBoundaries(
                    proposal = AiHighlightProposal(cur.title, cur.startMs, cur.endMs, cur.score, cur.reason),
                    cues = cues,
                    durationMs = safeDur,
                    minSec = minSec,
                    maxSec = maxSec
                )
                val dur = snapped.endMs - snapped.startMs
                val collidesNeighbor = sortedFinal.indices.any { other ->
                    other != idx && minOf(sortedFinal[other].endMs, snapped.endMs) -
                        maxOf(sortedFinal[other].startMs, snapped.startMs) > ClipBoundaryValidator.MAX_INTER_CLIP_OVERLAP_MS
                }
                val collidesExcl = ClipBoundaryValidator.overlapsAny(
                    snapped.startMs, snapped.endMs, excludedRanges, ClipBoundaryValidator.MAX_EXCLUSION_OVERLAP_RATIO
                )
                if (dur in hardMinMs..hardMaxMs && !collidesNeighbor && !collidesExcl) {
                    sortedFinal[idx] = cur.copy(startMs = snapped.startMs, endMs = snapped.endMs)
                }
            }
        }

        return sortedFinal.sortedBy { it.startMs }.mapIndexed { i, seg ->
            RawHighlightSegment(
                title = if (seg.title.isBlank()) "Öne Çıkan Bölüm ${i + 1}" else seg.title,
                startMs = seg.startMs,
                endMs = seg.endMs,
                score = seg.score,
                reason = seg.reason,
                source = seg.source
            )
        }
    }

    private val TR_CONTINUATION_STARTERS = setOf(
        "ve", "ama", "fakat", "ancak", "çünkü", "lakin", "veya", "ya", "de", "da", "ki", "yani", "hatta"
    )
    private val TR_DANGLING_ENDERS = setOf(
        "ve", "ama", "fakat", "ancak", "çünkü", "ile", "için", "bir", "bu", "şu", "o", "ki", "ya", "hem", "diye", "gibi", "kadar", "veya"
    )
    private val TR_FILLER_OPENING_PREFIXES = listOf(
        "merhaba arkadaşlar", "selam arkadaşlar", "hoş geldiniz", "evet arkadaşlar", "şimdi arkadaşlar",
        "arkadaşlar bugün", "evet şimdi", "eee ", "şey ", "yani şöyle"
    )
    private val HOOK_SIGNAL_WORDS = setOf(
        "neden", "nasıl", "aslında", "dikkat", "sakın", "en", "büyük", "hata", "gerçek", "sır",
        "fark", "kural", "önemli", "kritik", "burada", "işte", "bakın", "dinle", "dur", "why", "how", "never", "secret"
    )

    /** V4.8 Transparent breakdown of narrative hook & closing completeness for a candidate clip window. */
    data class NarrativeScoreBreakdown(
        val hasDialogue: Boolean,
        val leadingDeadAirMs: Long,
        val hasStrongOpening: Boolean,
        val hasMidSentenceStart: Boolean,
        val hasFillerOpening: Boolean,
        val hasCompleteClosing: Boolean,
        val hasDanglingEnding: Boolean,
        val netAdjustment: Float
    )

    /**
     * V4.8 Pure-Kotlin Narrative Hook & Closing Completeness Evaluator:
     *  - Dialogue clips: rewards clean sentence starts, direct hooks, and complete terminal punctuation/pause endings;
     *    penalizes leading dead air (> 650 ms before first spoken cue), mid-sentence starts (`ve/ama/çünkü`),
     *    filler greetings, and dangling conjunction cutoffs.
     *  - Non-dialogue / gaming / visual clips (`cues.isEmpty()` or speech coverage < 15%): returns neutral `0f`
     *    so silent action/montage clips are NEVER unfairly penalized!
     */
    fun scoreNarrativeCompleteness(
        startMs: Long,
        endMs: Long,
        cues: List<SubtitleCue>,
        rmsEnvelope: FloatArray = FloatArray(0),
        windowMs: Int = 50
    ): NarrativeScoreBreakdown {
        val durMs = (endMs - startMs).coerceAtLeast(1L)
        if (cues.isEmpty()) {
            return NarrativeScoreBreakdown(
                hasDialogue = false, leadingDeadAirMs = 0L, hasStrongOpening = false,
                hasMidSentenceStart = false, hasFillerOpening = false,
                hasCompleteClosing = false, hasDanglingEnding = false, netAdjustment = 0f
            )
        }
        val inside = cues.filter { it.endMs > startMs + 150L && it.startMs < endMs - 150L }.sortedBy { it.startMs }
        if (inside.isEmpty()) {
            return NarrativeScoreBreakdown(
                hasDialogue = false, leadingDeadAirMs = 0L, hasStrongOpening = false,
                hasMidSentenceStart = false, hasFillerOpening = false,
                hasCompleteClosing = false, hasDanglingEnding = false, netAdjustment = 0f
            )
        }
        val coveredMs = inside.sumOf { (minOf(it.endMs, endMs) - maxOf(it.startMs, startMs)).coerceAtLeast(0L) }
        val speechCoverage = coveredMs.toFloat() / durMs.toFloat()
        if (speechCoverage < 0.15f) {
            // Non-dialogue fairness: mostly visual/action clip -> zero narrative penalty
            return NarrativeScoreBreakdown(
                hasDialogue = false, leadingDeadAirMs = 0L, hasStrongOpening = false,
                hasMidSentenceStart = false, hasFillerOpening = false,
                hasCompleteClosing = false, hasDanglingEnding = false, netAdjustment = 0f
            )
        }

        val firstCue = inside.first()
        val lastCue = inside.last()
        val leadingDeadAir = (firstCue.startMs - startMs).coerceAtLeast(0L)
        val firstTrim = firstCue.text.trim()
        val firstLower = firstTrim.lowercase(TR_LOCALE)
        val firstWord = firstLower.replace(Regex("[^a-zçğıöşü0-9\\s]"), " ").trim().substringBefore(' ')
        val firstTokens = firstLower.replace(Regex("[^a-zçğıöşü0-9\\s]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }

        // Check if start sliced mid-cue (> 450 ms into the first cue!)
        val slicedFirstCue = firstCue.startMs < startMs - 450L
        val midSentenceStart = slicedFirstCue || firstWord in TR_CONTINUATION_STARTERS
        val fillerOpening = TR_FILLER_OPENING_PREFIXES.any { firstLower.startsWith(it) }
        val strongOpening = !midSentenceStart && !fillerOpening && leadingDeadAir <= 650L &&
            (firstTrim.contains('?') || firstTrim.contains('!') || firstTokens.take(5).any { it in HOOK_SIGNAL_WORDS })

        val lastTrim = lastCue.text.trim()
        val lastLower = lastTrim.lowercase(TR_LOCALE)
        val lastWord = lastLower.replace(Regex("[^a-zçğıöşü0-9\\s]"), " ").trim().substringAfterLast(' ')
        val slicedLastCue = lastCue.endMs > endMs + 450L
        val endsWithTerminalPunct = lastTrim.lastOrNull() in setOf('.', '!', '?', '…')
        val trailingGapMs = (endMs - lastCue.endMs).coerceAtLeast(0L)
        val danglingEnding = slicedLastCue || (lastWord in TR_DANGLING_ENDERS && !endsWithTerminalPunct)
        val completeClosing = !danglingEnding && (endsWithTerminalPunct || trailingGapMs >= 220L)

        var adj = 0f
        if (strongOpening) adj += 5.5f
        else if (!midSentenceStart && !fillerOpening && leadingDeadAir <= 650L) adj += 2.0f
        if (leadingDeadAir > 1_200L) adj -= 6.0f
        else if (leadingDeadAir > 650L) adj -= 3.0f
        if (midSentenceStart) adj -= 7.5f
        if (fillerOpening) adj -= 4.5f
        if (completeClosing) adj += 5.0f
        if (danglingEnding) adj -= 7.0f

        // Bonus if acoustic energy also confirms quiet lead-out rather than abrupt loud mid-word cut
        if (rmsEnvelope.isNotEmpty() && windowMs > 0) {
            val endBin = ((endMs - 80L).coerceAtLeast(0L) / windowMs).toInt().coerceIn(0, rmsEnvelope.lastIndex)
            if (rmsEnvelope[endBin] < 0.14f && completeClosing) adj += 1.5f
        }

        return NarrativeScoreBreakdown(
            hasDialogue = true,
            leadingDeadAirMs = leadingDeadAir,
            hasStrongOpening = strongOpening,
            hasMidSentenceStart = midSentenceStart,
            hasFillerOpening = fillerOpening,
            hasCompleteClosing = completeClosing,
            hasDanglingEnding = danglingEnding,
            netAdjustment = adj.coerceIn(-16f, 12f)
        )
    }

    /**
     * Snaps AI/local start/end timestamps cleanly to complete Turkish sentence boundaries (terminal punctuation
     * OR natural >= 420ms inter-cue speech pause) within ±4.5s, strictly bounded by `[minSec..maxSec]`,
     * avoiding mid-sentence continuation starters (`ve/ama/çünkü`) and dangling ending words!
     */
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

        val sortedCues = cues.sortedBy { it.startMs }

        fun firstWordOf(cue: SubtitleCue): String =
            cue.text.trim().lowercase(TR_LOCALE).replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
                .trim().substringBefore(' ')

        fun lastWordOf(cue: SubtitleCue): String =
            cue.text.trim().lowercase(TR_LOCALE).replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
                .trim().substringAfterLast(' ')

        fun isSentenceBreakBefore(idx: Int): Boolean {
            if (idx <= 0) return true
            val prev = sortedCues[idx - 1]
            val cur = sortedCues[idx]
            val endsPunct = prev.text.trim().lastOrNull() in setOf('.', '!', '?', '…')
            val longPause = (cur.startMs - prev.endMs) >= 420L
            return endsPunct || longPause
        }

        fun isSentenceEndAt(idx: Int): Boolean {
            val cur = sortedCues[idx]
            val endsPunct = cur.text.trim().lastOrNull() in setOf('.', '!', '?', '…')
            val longPauseAfter = idx == sortedCues.lastIndex || (sortedCues[idx + 1].startMs - cur.endMs) >= 420L
            return endsPunct || longPauseAfter
        }

        // 1. Choose best complete-sentence start within ±4.5s
        val nearStartIndices = sortedCues.indices.filter { abs(sortedCues[it].startMs - proposal.startMs) <= 4_500L }
        val bestStartIdx = nearStartIndices.minByOrNull { idx ->
            val distSec = abs(sortedCues[idx].startMs - proposal.startMs) / 1000.0
            val breakBonus = if (isSentenceBreakBefore(idx)) -4.0 else 0.0
            val contPenalty = if (firstWordOf(sortedCues[idx]) in TR_CONTINUATION_STARTERS) 3.5 else 0.0
            distSec + breakBonus + contPenalty
        }
        val minFloor = minOf(2_000L, durationMs.coerceAtLeast(0L))
        val rawStart = bestStartIdx?.let { (sortedCues[it].startMs - 140L).coerceAtLeast(0L) } ?: proposal.startMs
        val newStart = rawStart.coerceIn(0L, (durationMs - minFloor).coerceAtLeast(0L))

        // 2. Choose best complete-sentence end within ±4.5s strictly respecting [minMs..maxMs]
        val nearEndIndices = sortedCues.indices.filter { idx ->
            val endWithBreath = (sortedCues[idx].endMs + 200L).coerceAtMost(durationMs)
            abs(sortedCues[idx].endMs - proposal.endMs) <= 4_500L &&
                endWithBreath >= newStart + minMs &&
                sortedCues[idx].endMs <= (newStart + maxMs).coerceAtMost(durationMs)
        }
        val bestEndIdx = nearEndIndices.minByOrNull { idx ->
            val distSec = abs(sortedCues[idx].endMs - proposal.endMs) / 1000.0
            val punctBonus = if (sortedCues[idx].text.trim().lastOrNull() in setOf('.', '!', '?', '…')) -4.8 else 0.0
            val pauseBonus = if (isSentenceEndAt(idx)) -2.5 else 0.0
            val danglePenalty = if (lastWordOf(sortedCues[idx]) in TR_DANGLING_ENDERS) 4.2 else 0.0
            distSec + punctBonus + pauseBonus + danglePenalty
        }

        val rawEnd = bestEndIdx?.let { (sortedCues[it].endMs + 200L).coerceAtMost(durationMs) } ?: proposal.endMs
        val endMinBound = (newStart + minFloor).coerceAtMost(durationMs.coerceAtLeast(newStart))
        var newEnd = rawEnd.coerceIn(endMinBound, durationMs.coerceAtLeast(endMinBound))
        if (newEnd - newStart > maxMs) newEnd = (newStart + maxMs).coerceAtMost(durationMs)
        return proposal.copy(startMs = newStart, endMs = newEnd)
    }

    fun mergeAiAndFallback(
        aiProposals: List<AiHighlightProposal>,
        aiLabel: String,
        fallback: List<RawHighlightSegment>,
        requestedCount: Int,
        excludedRanges: List<Pair<Long, Long>> = emptyList(),
        cues: List<SubtitleCue> = emptyList(),
        durationMs: Long = Long.MAX_VALUE / 4L,
        minSec: Int = 3,
        maxSec: Int = 3600,
        allowOutOfRangeShortSource: Boolean = false
    ): List<RawHighlightSegment> {
        val dedupedAi = deduplicateNarrativeProposals(aiProposals, cues)
        val effectiveDur = if (durationMs < Long.MAX_VALUE / 8L) {
            durationMs
        } else {
            maxOf(
                dedupedAi.maxOfOrNull { it.endMs } ?: 0L,
                fallback.maxOfOrNull { it.endMs } ?: 0L,
                10_000L
            )
        }

        // First validate AI proposals strictly via ClipBoundaryValidator (AI priority over fallback)
        // V4.8 gently rewards complete hook+payoff boundaries when re-ranking competing AI proposals.
        val aiCandidates = dedupedAi.map { p ->
            val reasonPrefix = if (p.hookType.isNotBlank()) "[${p.hookType}] " else ""
            val narr = scoreNarrativeCompleteness(p.startMs, p.endMs, cues)
            val adjScore = (p.score + narr.netAdjustment * 0.35f).coerceIn(30f, 99f)
            CandidateInterval(
                title = p.title,
                startMs = p.startMs,
                endMs = p.endMs,
                score = adjScore,
                reason = "$reasonPrefix${p.reason}",
                source = aiLabel,
                hookType = p.hookType
            )
        }
        val validatedAi = ClipBoundaryValidator.validateBatch(
            candidates = aiCandidates,
            sourceDurationMs = effectiveDur,
            minSec = minSec,
            maxSec = maxSec,
            requestedCount = requestedCount,
            excludedRanges = excludedRanges,
            allowOutOfRangeShortSource = allowOutOfRangeShortSource
        ).valid

        val out = validatedAi.map {
            RawHighlightSegment(it.title, it.startMs, it.endMs, it.score, it.reason, it.source)
        }.toMutableList()

        // Only supplement from validated fallback if AI returned fewer than requested AND genuine free segments exist
        if (out.size < requestedCount && fallback.isNotEmpty()) {
            val fbValidated = ClipBoundaryValidator.validateBatch(
                candidates = fallback.map { fb ->
                    CandidateInterval(
                        title = fb.title,
                        startMs = fb.startMs,
                        endMs = fb.endMs,
                        score = fb.score,
                        reason = fb.reason,
                        source = fb.source
                    )
                },
                sourceDurationMs = effectiveDur,
                minSec = minSec,
                maxSec = maxSec,
                requestedCount = requestedCount,
                excludedRanges = excludedRanges,
                allowOutOfRangeShortSource = allowOutOfRangeShortSource
            ).valid
            for (fb in fbValidated.sortedByDescending { it.score }) {
                if (out.size >= requestedCount) break
                val overlapsOut = out.any {
                    minOf(it.endMs, fb.endMs) - maxOf(it.startMs, fb.startMs) > ClipBoundaryValidator.MAX_INTER_CLIP_OVERLAP_MS
                }
                if (!overlapsOut) {
                    out += RawHighlightSegment(fb.title, fb.startMs, fb.endMs, fb.score, fb.reason, fb.source)
                }
            }
        }
        return out.sortedBy { it.startMs }
    }

    fun overlapsAny(startMs: Long, endMs: Long, ranges: List<Pair<Long, Long>>, maxRatio: Float): Boolean =
        ClipBoundaryValidator.overlapsAny(startMs, endMs, ranges, maxRatio)

    /**
     * V4.5+ visual event factor in [0..100] for a candidate window:
     *  - OCR timeline events (victory/defeat banners, kill feed, score deltas, slide transitions) weighted by
     *    their confidence, with a bonus when the event lands in the hook (first 30%) or payoff (last 35%) zone.
     *  - Motion peak relative to the whole-source median (so a static talking-head never looks "action-heavy").
     * Returns 0 when no visual signals exist so audio-only callers keep V4.5 scoring unchanged.
     */
    fun visualEventFactor(
        startMs: Long,
        endMs: Long,
        ocrEvents: List<com.ravnex.clip.ml.OcrTimelineEvent>,
        motionScoresByMs: List<Pair<Long, Float>>
    ): Float {
        if (endMs <= startMs || (ocrEvents.isEmpty() && motionScoresByMs.isEmpty())) return 0f
        val len = (endMs - startMs).toFloat()
        var ocrScore = 0f
        for (ev in ocrEvents) {
            val tMs = ev.ptsUs / 1000L
            if (tMs < startMs || tMs > endMs) continue
            val rel = (tMs - startMs) / len
            val zoneBonus = when {
                rel <= 0.30f -> 1.25f
                rel >= 0.65f -> 1.35f
                else -> 1.0f
            }
            ocrScore += ev.weight.coerceIn(0f, 1f) * 38f * zoneBonus
        }
        ocrScore = ocrScore.coerceAtMost(70f)

        var motionScore = 0f
        if (motionScoresByMs.isNotEmpty()) {
            val sortedVals = motionScoresByMs.map { it.second }.sorted()
            val median = sortedVals[sortedVals.size / 2]
            val inside = motionScoresByMs.filter { it.first in startMs..endMs }.map { it.second }
            if (inside.isNotEmpty()) {
                val peak = inside.maxOrNull() ?: 0f
                val mean = inside.average().toFloat()
                val rel = ((peak - median) / (median + 0.02f)).coerceIn(0f, 4f)
                motionScore = (rel * 9f + mean * 60f).coerceAtMost(45f)
            }
        }
        return (ocrScore + motionScore).coerceIn(0f, 100f)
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
        // Keep ~140ms lead-in breath when we trimmed forward
        return if (cur > startMs) (cur - 140L).coerceAtLeast(startMs) else cur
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
        // Keep ~200ms tail breath when we trimmed backward
        return if (cur < endMs) (cur + 200L).coerceAtMost(endMs) else cur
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
 * Full-video V4.2 Highlight Analyzer (Sections 10 & 11):
 *  1. Analyzes full audio energy + pause boundaries + full-video sequential `ShotDetectionEngine.scanFullSource`
 *     (ZERO 70-thumbnail truncation!), caching `SourceShotIndex` for reuse by `ClipPipelineController`.
 *  2. If transcript + free/permitted AI provider exist:
 *     - Map: partitions the ENTIRE transcript into overlapping chapters & collects top candidates.
 *     - Deduplicate + Trim & Snap (with 100–300 ms breath buffers) + centralized `ClipBoundaryValidator`.
 *     - Reduce & Critique: single quota-conscious 2nd-pass verification ALSO strictly validated through
 *       `ClipBoundaryValidator` (fixing V4.1's unvalidated 2nd-pass leak!).
 *  3. Strictly enforces `[minSec..maxSec]` (ZERO silent out-of-range clips without confirmation)
 *     and honors `[excludedRanges]` (`<=15%` overlap) for diverse re-generation!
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
        precomputedShotIndex: SourceShotIndex? = null,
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
        precomputedShotIndex = precomputedShotIndex,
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
        precomputedShotIndex: SourceShotIndex? = null,
        visualPreAnalysis: com.ravnex.clip.crop.SourceVisualPreAnalysis? = null,
        allowCloudVideoUpload: Boolean = false,
        workDir: java.io.File? = null,
        selectionStrategy: com.ravnex.clip.model.ClipSelectionStrategy = com.ravnex.clip.model.ClipSelectionStrategy.CLASSIC_BALANCED,
        precomputedAudio: AudioAnalysisResult? = null,
        mergeAdjacentRelatedClips: Boolean = true,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float, String, Boolean) -> Unit = { _, _, _ -> },
        onStatus: (String) -> Unit = {}
    ): HighlightAnalysisOutcome {
        if (isCancelled()) throw java.util.concurrent.CancellationException("Highlight analysis cancelled")
        val audio: AudioAnalysisResult = precomputedAudio ?: run {
            onStatus("Tüm videonun ses enerjisi ve konuşma duraklamaları analiz ediliyor…")
            onProgress(0.02f, "Ses enerjisi taranıyor…", false)
            AudioExtractor.analyzeAudioEnergy(
                sourcePath = sourcePath,
                durationMs = durationMs,
                onProgress = { p ->
                    onProgress(0.02f + p * 0.23f, "Ses enerjisi analizi (%${(p * 100).toInt()})", false)
                },
                isCancelled = isCancelled
            )
        }
        onProgress(0.25f, "Ses analizi tamamlandı", false)

        if (isCancelled()) throw java.util.concurrent.CancellationException("Highlight analysis cancelled")
        val shotIndex: SourceShotIndex? = precomputedShotIndex ?: run {
            onStatus("Tüm videonun gerçek sahne kesimleri indeksleniyor…")
            onProgress(0.26f, "Sahne kesimleri taranıyor…", false)
            runCatching {
                ShotDetectionEngine().scanFullSource(
                    sourcePath = sourcePath,
                    sourceFingerprint = sourceFingerprint,
                    durationMs = durationMs,
                    onProgress = { p ->
                        onProgress(0.26f + p * 0.29f, "Sahne indeksleme (%${(p * 100).toInt()})", false)
                    },
                    isCancelled = isCancelled
                )
            }.onFailure {
                if (it is java.util.concurrent.CancellationException) throw it
                Log.w(TAG, "Full-source ShotDetectionEngine fallback: ${it.message}")
            }.getOrNull()
        }
        onProgress(0.56f, "Sahne indeksi hazır (${shotIndex?.shots?.size ?: 1} çekim)", false)

        val sceneCuts: List<Long> = if (shotIndex != null && shotIndex.shots.size > 1) {
            shotIndex.cutTimestampsMs
        } else {
            detectCoarseSceneCutsFallback(sourcePath, durationMs)
        }

        if (isCancelled()) throw java.util.concurrent.CancellationException("Highlight analysis cancelled")
        val preMergeSegments = if (selectionStrategy == com.ravnex.clip.model.ClipSelectionStrategy.CHRONOLOGICAL_SERIES) {
            onStatus("Kaynak video doğal sınırlarda ardışık kronolojik bölümlere ayrılıyor…")
            onProgress(0.75f, "Ardışık kronolojik bölümler hesaplanıyor…", false)
            HighlightSelectionMath.selectContiguousChronologicalSeries(
                durationMs = durationMs,
                minSec = minSec,
                maxSec = maxSec,
                requestedCount = requestedCount,
                cues = globalCues,
                pauseTimestampsMs = audio.pauseTimestampsMs,
                sceneCutTimestampsMs = sceneCuts,
                excludedRanges = excludedRanges,
                allowOutOfRangeShortSource = allowOutOfRangeShortSource
            )
        } else {
            onProgress(0.60f, "Yerel aday puanlama hesaplanıyor…", false)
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
                allowOutOfRangeShortSource = allowOutOfRangeShortSource,
                contentType = contentType,
                ocrEvents = visualPreAnalysis?.classification?.ocrSummary?.events.orEmpty(),
                motionScoresByMs = visualPreAnalysis?.motionScoresByMs.orEmpty(),
                cues = globalCues,
                selectionStrategy = selectionStrategy
            )

            if (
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
                    allowOutOfRangeShortSource = allowOutOfRangeShortSource,
                    offlineFallback = offlineSegments,
                    visualPreAnalysis = visualPreAnalysis,
                    allowCloudVideoUpload = allowCloudVideoUpload,
                    workDir = workDir,
                    isCancelled = isCancelled,
                    onProgress = { frac, detail, indet ->
                        onProgress(0.62f + frac * 0.34f, detail, indet)
                    },
                    onStatus = onStatus
                )
            } else {
                offlineSegments
            }
        }

        // V4.9+ Bug D: Merge consecutive related clips into ONE coherent narrative when strictly within [minSec..maxSec]
        val finalSegments = if (
            mergeAdjacentRelatedClips &&
            selectionStrategy != com.ravnex.clip.model.ClipSelectionStrategy.CHRONOLOGICAL_SERIES &&
            preMergeSegments.size > 1
        ) {
            HighlightSelectionMath.mergeAdjacentRelatedSegments(
                segments = preMergeSegments,
                cues = globalCues,
                minSec = minSec,
                maxSec = maxSec,
                sourceDurationMs = durationMs,
                excludedRanges = excludedRanges
            )
        } else {
            preMergeSegments
        }

        onProgress(0.97f, "Klip sınırları doğrulanıyor…", false)
        // Final mandatory ClipBoundaryValidator gate before turning into ClipCandidates
        val validatedFinal = ClipBoundaryValidator.validateBatch(
            candidates = finalSegments.map {
                CandidateInterval(
                    title = it.title,
                    startMs = it.startMs,
                    endMs = it.endMs,
                    score = it.score,
                    reason = it.reason,
                    source = it.source
                )
            },
            sourceDurationMs = durationMs,
            minSec = minSec,
            maxSec = maxSec,
            requestedCount = requestedCount,
            excludedRanges = excludedRanges,
            allowOutOfRangeShortSource = allowOutOfRangeShortSource
        ).valid

        val clips = validatedFinal.mapIndexed { idx, seg ->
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
                subtitles = runCatching {
                    SubtitleParser.sliceForClip(globalCues, seg.startMs, seg.endMs)
                }.onFailure { err ->
                    Log.w(TAG, "Isolated clip ${idx + 1} subtitle slice fallback: ${err.message}")
                }.getOrDefault(emptyList()),
                subtitleStyle = subtitleStyle
            )
        }
        onProgress(1.0f, "${clips.size} klip seçildi", false)
        return HighlightAnalysisOutcome(clips = clips, audioAnalysis = audio, sourceShotIndex = shotIndex)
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
        allowOutOfRangeShortSource: Boolean,
        offlineFallback: List<RawHighlightSegment>,
        visualPreAnalysis: com.ravnex.clip.crop.SourceVisualPreAnalysis? = null,
        allowCloudVideoUpload: Boolean = false,
        workDir: java.io.File? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float, String, Boolean) -> Unit = { _, _, _ -> },
        onStatus: (String) -> Unit
    ): List<RawHighlightSegment> {
        val orch = orchestrator ?: return offlineFallback
        return try {
            val windows = HighlightSelectionMath.partitionFullTranscript(cues)
            val allProposals = mutableListOf<AiHighlightProposal>()
            var primaryProviderUsed: Provider? = null
            var primaryModelUsed = ""

            if (windows.size <= 1) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("AI highlight cancelled")
                val msg = "AI tüm video transkriptinden en anlamlı $requestedCount klibi seçiyor…"
                onStatus(msg)
                onProgress(0.10f, "Harici AI yanıtı bekleniyor…", true)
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
                allProposals += AIOrchestrator.parseHighlightResponse(
                    res.text, durationMs, minSec, maxSec, allowOutOfRangeShortSource
                )
                onProgress(0.65f, "AI ilk adayları döndürdü (${allProposals.size})", false)
            } else {
                val perWinTarget = (if (windows.size <= 4) 3 else 2).coerceAtLeast(2)
                for (win in windows) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("AI highlight cancelled")
                    val msg = "Tüm video analizi — Bölüm ${win.index + 1}/${windows.size} (${win.startMs / 60000}dk–${win.endMs / 60000}dk)…"
                    onStatus(msg)
                    onProgress((win.index.toFloat() / windows.size.coerceAtLeast(1)) * 0.65f, msg, true)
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
                        allProposals += AIOrchestrator.parseHighlightResponse(
                            res.text, durationMs, minSec, maxSec, allowOutOfRangeShortSource
                        )
                    }
                    onProgress(((win.index + 1f) / windows.size.coerceAtLeast(1)) * 0.65f, "Bölüm ${win.index + 1}/${windows.size} tamamlandı", false)
                }
            }

            if (allProposals.isEmpty()) return offlineFallback

            var refined = filterAndValidateProposals(
                proposals = allProposals,
                cues = cues,
                durationMs = durationMs,
                minSec = minSec,
                maxSec = maxSec,
                excludedRanges = excludedRanges,
                allowOutOfRangeShortSource = allowOutOfRangeShortSource
            )
            if (refined.isEmpty()) return offlineFallback

            var verifiedSuffix = ""
            if (!isCancelled() && (refined.size > requestedCount || orch.orderedPermittedProviders(Task.CONTENT_ANALYSIS).size >= 2)) {
                onProgress(0.72f, "AI 2. tur doğrulama bekleniyor…", true)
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
                    allowOutOfRangeShortSource = allowOutOfRangeShortSource,
                    visualPreAnalysis = visualPreAnalysis,
                    allowCloudVideoUpload = allowCloudVideoUpload,
                    workDir = workDir,
                    onStatus = onStatus
                )
                onProgress(0.95f, "Doğrulama tamamlandı", false)
                if (reviewResult != null) {
                    val reviewedRefined = filterAndValidateProposals(
                        proposals = reviewResult.first,
                        cues = cues,
                        durationMs = durationMs,
                        minSec = minSec,
                        maxSec = maxSec,
                        excludedRanges = excludedRanges,
                        allowOutOfRangeShortSource = allowOutOfRangeShortSource
                    )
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
                cues = cues,
                durationMs = durationMs,
                minSec = minSec,
                maxSec = maxSec,
                allowOutOfRangeShortSource = allowOutOfRangeShortSource
            )
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "AI highlight selection failed, falling back honestly to local analysis: ${ModelCatalogParser.redactSecrets(e.message.orEmpty())}")
            offlineFallback
        }
    }

    private fun filterAndValidateProposals(
        proposals: List<AiHighlightProposal>,
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        excludedRanges: List<Pair<Long, Long>>,
        allowOutOfRangeShortSource: Boolean
    ): List<AiHighlightProposal> {
        return HighlightSelectionMath.deduplicateNarrativeProposals(proposals, cues)
            .map { HighlightSelectionMath.trimDeadAirToSpeech(it, cues, durationMs, minSec, maxSec) }
            .mapNotNull { p ->
                val (validRange, _) = ClipBoundaryValidator.validateSingle(
                    startMs = p.startMs,
                    endMs = p.endMs,
                    sourceDurationMs = durationMs,
                    minSec = minSec,
                    maxSec = maxSec,
                    allowOutOfRangeShortSource = allowOutOfRangeShortSource
                )
                if (validRange == null) return@mapNotNull null
                if (ClipBoundaryValidator.overlapsAny(validRange.first, validRange.second, excludedRanges, ClipBoundaryValidator.MAX_EXCLUSION_OVERLAP_RATIO)) {
                    return@mapNotNull null
                }
                p.copy(startMs = validRange.first, endMs = validRange.second)
            }
    }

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
        allowOutOfRangeShortSource: Boolean,
        visualPreAnalysis: com.ravnex.clip.crop.SourceVisualPreAnalysis? = null,
        allowCloudVideoUpload: Boolean = false,
        workDir: java.io.File? = null,
        onStatus: (String) -> Unit
    ): Pair<List<AiHighlightProposal>, String>? {
        return runCatching {
            val ocrEvents = visualPreAnalysis?.classification?.ocrSummary?.events.orEmpty()
            val motion = visualPreAnalysis?.motionScoresByMs.orEmpty()
            val candJson = HighlightEvidenceBuilder.buildCandidateEvidenceJson(candidates, ocrEvents, motion)

            // Path A (strictly opt-in): Gemini native Video Input on compact stream-copied candidate segments.
            if (allowCloudVideoUpload && workDir != null) {
                val videoOutcome = runCatching {
                    tryGeminiVideoVerification(orch, sourcePath, candidates, candJson, durationMs, minSec, maxSec,
                        requestedCount, contentType, allowOutOfRangeShortSource, workDir, onStatus)
                }.onFailure { Log.w(TAG, "Gemini Video Input skipped honestly: ${ModelCatalogParser.redactSecrets(it.message.orEmpty())}") }
                    .getOrNull()
                if (videoOutcome != null) return@runCatching videoOutcome
            }

            // Path B: 3-frame temporal contact strips (hook / mid / payoff) per candidate + transcript + events.
            val strips = extractCandidateTemporalStrips(sourcePath, candidates.take(6))
            val visionProviders = orch.orderedPermittedProviders(Task.VISION)
            val useVision = strips.isNotEmpty() && visionProviders.isNotEmpty()
            val secondTextProviders = if (firstProvider != null) {
                orch.orderedPermittedProviders(Task.CONTENT_ANALYSIS, excludeProviders = setOf(firstProvider))
            } else emptyList()

            val visualNote = if (useVision) {
                "Ekli her görsel, aynı id'li adayın 3 karelik zaman şerididir (soldan sağa: GİRİŞ/kanca · ORTA · FİNAL/kapanış); " +
                    "üst bantta aday id'si ve [başlangıç–bitiş sn] yazar. Bu tüm video değildir; yalnızca örnek karelerdir."
            } else ""
            val prompt = HighlightEvidenceBuilder.buildVerificationPrompt(
                contentTypeLabel = contentType.labelTr,
                requestedCount = requestedCount,
                minSec = minSec,
                maxSec = maxSec,
                candidatesJson = candJson.toString(),
                visualNote = visualNote
            )

            onStatus(
                if (useVision) "Multimodal aday kontrolü (3-kare zaman şeridi + transkript + ekran olayları)…"
                else "İkinci model ile aday kliplerin anlatı kalitesi doğrulanıyor…"
            )
            val res = when {
                useVision -> orch.complete(Task.VISION, prompt, imagesJpegBase64 = strips)
                secondTextProviders.isNotEmpty() && firstProvider != null ->
                    orch.complete(Task.CONTENT_ANALYSIS, prompt, excludeProviders = setOf(firstProvider))
                else -> orch.complete(Task.CONTENT_ANALYSIS, prompt)
            }
            val parsed = AIOrchestrator.parseHighlightResponse(
                res.text, durationMs, minSec, maxSec, allowOutOfRangeShortSource
            )
            val modeNote = if (useVision) {
                " (Multimodal: 3-Kare Şerit + Transkript + Olaylar; tüm video izlenmedi)"
            } else " (Transkript + olay doğrulaması)"
            if (parsed.isNotEmpty()) parsed to "${res.provider.displayName}·${res.model}$modeNote" else null
        }.getOrNull()
    }

    private fun tryGeminiVideoVerification(
        orch: AIOrchestrator,
        sourcePath: String,
        candidates: List<AiHighlightProposal>,
        candJson: JSONArray,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        contentType: VideoContentType,
        allowOutOfRangeShortSource: Boolean,
        workDir: java.io.File,
        onStatus: (String) -> Unit
    ): Pair<List<AiHighlightProposal>, String>? {
        if (!orch.isProviderPermitted(Provider.GEMINI)) return null
        val segDir = java.io.File(workDir, "gemini_video_segments").apply { mkdirs() }
        val segments = mutableListOf<VideoSegmentInput>()
        try {
            onStatus("Gemini Video Input için aday segmentleri kayıpsız kesiliyor…")
            candidates.take(4).forEachIndexed { idx, c ->
                val out = java.io.File(segDir, "cand_${idx + 1}.mp4")
                val clippedEnd = minOf(c.endMs, c.startMs + maxSec * 1000L + 2_000L)
                val rem = com.ravnex.clip.video.VideoSegmentRemuxer.remuxSegment(sourcePath, c.startMs, clippedEnd, out)
                if (rem != null) {
                    segments += VideoSegmentInput(
                        file = rem.file,
                        fps = 1.0,
                        label = "Aday #${idx + 1} — kaynak videoda [${"%.1f".format(java.util.Locale.US, rem.actualStartMs / 1000.0)}–" +
                            "${"%.1f".format(java.util.Locale.US, rem.actualEndMs / 1000.0)} sn] (segment 0 sn = bu başlangıç)"
                    )
                }
            }
            if (segments.isEmpty()) return null
            val prompt = HighlightEvidenceBuilder.buildVerificationPrompt(
                contentTypeLabel = contentType.labelTr,
                requestedCount = requestedCount,
                minSec = minSec,
                maxSec = maxSec,
                candidatesJson = candJson.toString(),
                visualNote = "Her aday için gerçek video segmenti (görüntü + ses) eklendi; segmentleri izleyerek görsel aksiyon, " +
                    "duygu, kanca ve kapanışı değerlendir. startSec/endSec değerlerini KAYNAK videonun mutlak saniyeleriyle ver."
            )
            val vr = orch.completeWithVideo(prompt, segments, userConsentedCloudVideoUpload = true)
            val parsed = AIOrchestrator.parseHighlightResponse(vr.ai.text, durationMs, minSec, maxSec, allowOutOfRangeShortSource)
            if (parsed.isEmpty()) return null
            val cleanup = if (vr.transport == "files_api") ", Files API ${vr.deletedFileNames.size}/${vr.uploadedFileNames.size} silindi" else ""
            return parsed to "${vr.ai.provider.displayName}·${vr.ai.model} (Gemini Video Input: ${segments.size} aday segmenti gerçekten izlendi, ${vr.transport}$cleanup)"
        } finally {
            segments.forEach { runCatching { it.file.delete() } }
            runCatching { segDir.delete() }
        }
    }

    /**
     * Builds one JPEG per candidate containing 3 temporally ordered frames (hook / mid / payoff) side by side,
     * with an explicit header band: candidate id + absolute [start–end] seconds, so vision models can reason
     * about progression instead of a single middle thumbnail.
     */
    private fun extractCandidateTemporalStrips(sourcePath: String, candidates: List<AiHighlightProposal>): List<String> {
        val out = mutableListOf<String>()
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(sourcePath)
            candidates.forEachIndexed { idx, c ->
                val times = HighlightEvidenceBuilder.stripSampleTimesMs(c.startMs, c.endMs)
                val frames = times.mapNotNull { tMs ->
                    val us = tMs * 1000L
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
                    } else {
                        r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }
                if (frames.isEmpty()) return@forEachIndexed
                try {
                    val cellH = 180
                    val cells = frames.map { f ->
                        val w = (f.width.toFloat() / f.height.coerceAtLeast(1) * cellH).toInt().coerceIn(80, 360)
                        w
                    }
                    val headerH = 26
                    val totalW = cells.sum() + (frames.size - 1) * 4
                    val strip = Bitmap.createBitmap(totalW, cellH + headerH, Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(strip)
                    canvas.drawColor(android.graphics.Color.BLACK)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        textSize = 17f
                    }
                    val header = "#${idx + 1} [${"%.1f".format(java.util.Locale.US, c.startMs / 1000.0)}–${"%.1f".format(java.util.Locale.US, c.endMs / 1000.0)} sn]  GİRİŞ · ORTA · FİNAL"
                    canvas.drawText(header, 6f, 19f, paint)
                    var x = 0
                    frames.forEachIndexed { fi, f ->
                        val dst = android.graphics.Rect(x, headerH, x + cells[fi], headerH + cellH)
                        canvas.drawBitmap(f, null, dst, null)
                        x += cells[fi] + 4
                    }
                    val baos = ByteArrayOutputStream()
                    strip.compress(Bitmap.CompressFormat.JPEG, 62, baos)
                    strip.recycle()
                    out += Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                } finally {
                    frames.forEach { it.recycle() }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { r.release() }
        }
        return out
    }

    /** Safety-net fallback ONLY if hardware sequential `ShotDetectionEngine.scanFullSource` fails on an exotic codec. */
    private fun detectCoarseSceneCutsFallback(sourcePath: String, durationMs: Long): List<Long> {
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

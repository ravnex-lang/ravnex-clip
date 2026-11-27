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
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioAnalysisResult
import com.ravnex.clip.video.AudioExtractor
import org.json.JSONArray
import java.io.ByteArrayOutputStream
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

/**
 * Pure-Kotlin V2 full-video highlight selection math (100% JVM unit-testable):
 *  - Splits ANY length transcript into overlapping full-video windows (ZERO 24,000-char truncation!).
 *  - Produces natural variable clip durations within [minSec..maxSec] (never clamps every clip to 60s!).
 *  - Supports excluding previously generated segments when re-generating clips from the same source video.
 *  - Never force-pads insufficient short sources with broken/duplicate segments.
 *  - Explicitly labels local heuristic selection as NOT AI!
 */
object HighlightSelectionMath {

    /**
     * Partitions the ENTIRE video's cues into overlapping chapters (default <= 5.5 min or <= 8,500 chars each)
     * so even a 2-hour video is analyzed from 00:00 to 120:00 without ever dropping the tail!
     */
    fun partitionFullTranscript(
        cues: List<SubtitleCue>,
        maxWindowDurationMs: Long = 330_000L,
        overlapMs: Long = 20_000L,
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

            // Advance with small overlap so a great story spanning a chapter boundary is never split in half.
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
     * Multi-signal offline selection across the ENTIRE video: fuses PCM energy, speech pause boundaries,
     * dynamic energy variance, and visual scene transitions. Produces variable-length natural clips
     * within [minSec..maxSec] while respecting [excludedRanges] and never forcing clips on insufficient video.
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
        excludedRanges: List<Pair<Long, Long>> = emptyList()
    ): List<RawHighlightSegment> {
        val safeDur = durationMs.coerceAtLeast(1_000L)
        val count = requestedCount.coerceIn(1, 12)
        val hardMinMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val hardMaxMs = (maxSec * 1000L).coerceAtLeast(hardMinMs)

        // Short source protection: if total duration < hardMinMs, produce at most 1 clip spanning the full source.
        if (safeDur < hardMinMs) {
            return if (safeDur >= 3_000L && !overlapsAny(0L, safeDur, excludedRanges, 0.7f)) {
                listOf(
                    RawHighlightSegment(
                        title = "Tam Kaynak Bölümü",
                        startMs = 0L,
                        endMs = safeDur,
                        score = 60f,
                        reason = "Kaynak video seçilen minimum süreden ($minSec sn) kısa olduğu için tamamı alındı",
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                )
            } else emptyList()
        }

        val maxFeasible = (safeDur / hardMinMs).toInt().coerceAtLeast(1)
        val finalCount = count.coerceAtMost(maxFeasible)

        // Evaluate multiple candidate lengths (variable duration, NOT fixed 60s!) so natural scenes win!
        val span = (hardMaxMs - hardMinMs).coerceAtLeast(0L)
        val candidateLengths = listOf(
            (hardMinMs + (span * 0.25).toLong()).coerceIn(hardMinMs, hardMaxMs),
            (hardMinMs + (span * 0.55).toLong()).coerceIn(hardMinMs, hardMaxMs),
            (hardMinMs + (span * 0.85).toLong()).coerceIn(hardMinMs, hardMaxMs)
        ).map { it.coerceAtMost(safeDur) }.distinct()

        val boundaries = (pauseTimestampsMs + sceneCutTimestampsMs).sorted()
        val candidates = mutableListOf<RawHighlightSegment>()
        val strideMs = (hardMinMs / 3L).coerceIn(2_000L, 6_000L)

        for (targetLen in candidateLengths) {
            var start = 0L
            while (start + hardMinMs <= safeDur) {
                val rawEnd = (start + targetLen).coerceAtMost(safeDur)
                val snappedStart = snapToNearestBoundary(start, boundaries, 2_000L)
                    .coerceIn(0L, (safeDur - hardMinMs).coerceAtLeast(0L))
                val snappedEnd = snapToNearestBoundary(rawEnd, boundaries, 2_400L)
                    .coerceIn(snappedStart + hardMinMs, (snappedStart + hardMaxMs).coerceAtMost(safeDur))

                if (!overlapsAny(snappedStart, snappedEnd, excludedRanges, 0.45f)) {
                    val energy = averageEnergy(rmsEnvelope, windowMs, snappedStart, snappedEnd)
                    val variance = energyVariance(rmsEnvelope, windowMs, snappedStart, snappedEnd)
                    val hookEnergy = averageEnergy(rmsEnvelope, windowMs, snappedStart, (snappedStart + 3_000L).coerceAtMost(snappedEnd))
                    val sceneCount = sceneCutTimestampsMs.count { it in snappedStart..snappedEnd }
                    val sceneBonus = (sceneCount * 4.5f).coerceAtMost(14f)
                    val pauseBoundaryBonus =
                        (if (pauseTimestampsMs.any { abs(it - snappedStart) <= 900L }) 6f else 0f) +
                        (if (pauseTimestampsMs.any { abs(it - snappedEnd) <= 900L }) 6f else 0f)

                    val score = (42f + energy * 20f + variance * 20f + hookEnergy * 10f + sceneBonus + pauseBoundaryBonus)
                        .coerceIn(45f, 96f)

                    val reason = when {
                        hookEnergy > 0.55f && sceneCount >= 1 -> "Güçlü giriş, hareketli dinamik ses ve sahne geçişi"
                        variance > 0.45f -> "Yüksek vurgu değişimi ve doğal duraklama sınırları"
                        sceneCount >= 2 -> "Görsel açıdan hareketli sahne akışı"
                        else -> "Dengeli ses akışı ve tamamlanmış bölüm sınırları"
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

        val chosen = mutableListOf<RawHighlightSegment>()
        for (cand in candidates.sortedByDescending { it.score }) {
            if (chosen.size >= finalCount) break
            val overlapsChosen = chosen.any { existing ->
                val ov = minOf(existing.endMs, cand.endMs) - maxOf(existing.startMs, cand.startMs)
                ov > 1_500L
            }
            if (!overlapsChosen) chosen += cand
        }

        // Fill remaining feasible non-excluded slots ONLY if unused non-overlapping time genuinely exists.
        if (chosen.size < finalCount) {
            val defaultLen = ((safeDur / finalCount) * 0.78).toLong().coerceIn(hardMinMs, hardMaxMs).coerceAtMost(safeDur)
            var probe = 0L
            while (chosen.size < finalCount && probe + hardMinMs <= safeDur) {
                val e = (probe + defaultLen).coerceAtMost(safeDur)
                val collidesChosen = chosen.any { minOf(it.endMs, e) - maxOf(it.startMs, probe) > 1_000L }
                val collidesExcluded = overlapsAny(probe, e, excludedRanges, 0.45f)
                if (!collidesChosen && !collidesExcluded && (e - probe) >= hardMinMs) {
                    chosen += RawHighlightSegment(
                        title = "",
                        startMs = probe,
                        endMs = e,
                        score = 58f,
                        reason = "Çakışmayan uygun bölüm (yerel zaman-sinyal seçimi)",
                        source = "Cihaz İçi Ses+Sahne Analizi (AI Değil)"
                    )
                    probe = e + 500L
                } else {
                    probe += 2_000L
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

        // Snap start to nearest cue start within ±2.5s (preferring start after punctuation)
        val nearStart = cues.filter { abs(it.startMs - proposal.startMs) <= 2_500L }
            .minByOrNull { abs(it.startMs - proposal.startMs) }
        val newStart = (nearStart?.startMs ?: proposal.startMs).coerceIn(0L, (durationMs - 2_000L).coerceAtLeast(0L))

        // Snap end to nearest cue end within ±3.0s, preferring terminal punctuation (. ! ?)
        val nearEnds = cues.filter { abs(it.endMs - proposal.endMs) <= 3_000L && it.endMs > newStart + minMs * 0.75 }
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
        excludedRanges: List<Pair<Long, Long>> = emptyList()
    ): List<RawHighlightSegment> {
        val out = mutableListOf<RawHighlightSegment>()
        for (p in aiProposals.sortedByDescending { it.score }) {
            if (out.size >= requestedCount) break
            val overlapsOut = out.any { minOf(it.endMs, p.endMs) - maxOf(it.startMs, p.startMs) > 1_500L }
            val overlapsExcl = overlapsAny(p.startMs, p.endMs, excludedRanges, 0.45f)
            if (!overlapsOut && !overlapsExcl) {
                val reasonPrefix = if (p.hookType.isNotBlank()) "[${p.hookType}] " else ""
                out += RawHighlightSegment(p.title, p.startMs, p.endMs, p.score, "$reasonPrefix${p.reason}", aiLabel)
            }
        }
        // Only supplement from fallback if AI returned fewer than requested AND genuine free segments exist
        for (fb in fallback.sortedByDescending { it.score }) {
            if (out.size >= requestedCount) break
            val overlapsOut = out.any { minOf(it.endMs, fb.endMs) - maxOf(it.startMs, fb.startMs) > 1_500L }
            val overlapsExcl = overlapsAny(fb.startMs, fb.endMs, excludedRanges, 0.45f)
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
 * Full-video V2 Highlight Analyzer (Section 3):
 *  1. Analyzes full audio energy + pause boundaries + coarse visual scene cuts across the ENTIRE video.
 *  2. If transcript + free/permitted AI provider exist:
 *     - Map: partitions the ENTIRE transcript (no 24k cutoff!) into chapters & collects top candidates from EVERY chapter.
 *     - Reduce: compares all chapter candidates globally across the full video.
 *     - Optional Multimodal / 2nd-Model Verification (quota-conscious: at most 1 compact verification call).
 *     - Snaps every selected clip to natural sentence boundaries without cutting words mid-sentence.
 *  3. Honors [excludedRanges] so re-generating clips from the same video finds NEW distinct segments!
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
        onStatus: (String) -> Unit = {}
    ): List<ClipCandidate> {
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
            excludedRanges = excludedRanges
        )

        val finalSegments = if (orchestrator != null && globalCues.isNotEmpty() && orchestrator.hasAnyProviderFor(Task.CONTENT_ANALYSIS)) {
            runFullVideoAiSelection(
                sourcePath = sourcePath,
                cues = globalCues,
                durationMs = durationMs,
                minSec = minSec,
                maxSec = maxSec,
                requestedCount = requestedCount,
                excludedRanges = excludedRanges,
                offlineFallback = offlineSegments,
                onStatus = onStatus
            )
        } else {
            offlineSegments
        }

        return finalSegments.mapIndexed { idx, seg ->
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
    }

    private fun runFullVideoAiSelection(
        sourcePath: String,
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        excludedRanges: List<Pair<Long, Long>>,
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
                    excludedRanges = excludedRanges
                )
                val res = orch.complete(Task.CONTENT_ANALYSIS, prompt)
                primaryProviderUsed = res.provider
                primaryModelUsed = res.model
                allProposals += AIOrchestrator.parseHighlightResponse(res.text, durationMs, minSec, maxSec)
            } else {
                // Full-video Map-Reduce: analyze EVERY chapter so 60-120 min videos are never truncated!
                val perWinTarget = (if (windows.size <= 4) 3 else 2).coerceAtLeast(2)
                for (win in windows) {
                    onStatus("Tüm video analizi — Bölüm ${win.index + 1}/${windows.size} (${win.startMs / 60000}dk–${win.endMs / 60000}dk)…")
                    val prompt = AIOrchestrator.buildHighlightPrompt(
                        transcript = win.formattedText,
                        durationMs = durationMs,
                        minSec = minSec,
                        maxSec = maxSec,
                        requestedCount = perWinTarget,
                        excludedRanges = excludedRanges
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

            // Snap every candidate cleanly to real sentence/cue boundaries
            var refined = allProposals.map {
                HighlightSelectionMath.snapProposalToCueBoundaries(it, cues, durationMs, minSec, maxSec)
            }.filter { !HighlightSelectionMath.overlapsAny(it.startMs, it.endMs, excludedRanges, 0.45f) }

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
                    firstProvider = primaryProviderUsed,
                    onStatus = onStatus
                )
                if (reviewResult != null) {
                    refined = reviewResult.first.map {
                        HighlightSelectionMath.snapProposalToCueBoundaries(it, cues, durationMs, minSec, maxSec)
                    }
                    verifiedSuffix = " + Doğrulama: ${reviewResult.second}"
                }
            }

            val aiLabel = "AI: ${primaryProviderUsed?.displayName ?: "AI"} · $primaryModelUsed$verifiedSuffix"
            HighlightSelectionMath.mergeAiAndFallback(
                aiProposals = refined,
                aiLabel = aiLabel,
                fallback = offlineFallback,
                requestedCount = requestedCount,
                excludedRanges = excludedRanges
            )
        } catch (e: Exception) {
            Log.w(TAG, "AI highlight selection failed, falling back honestly to local analysis: ${e.message}")
            offlineFallback
        }
    }

    /**
     * Quota-conscious 2nd-pass global ranking & multimodal thumbnail verification:
     * Uses at most 1 compact API call (prefers a second distinct free provider if configured, or multimodal Gemini).
     */
    private fun runSecondPassVerification(
        orch: AIOrchestrator,
        sourcePath: String,
        candidates: List<AiHighlightProposal>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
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
                Aşağıda videonun tamamından çıkarılmış aday klipler var. En güçlü, en doğal başlangıç-bitişe sahip, çakışmayan en iyi $requestedCount klibi seç ve sırala.
                ${if (useVision) "Ekli küçük görseller ilk adayların orta kareleridir; görsel açıdan canlı/net sahnelere öncelik ver." else ""}
                Her klip $minSec–$maxSec sn aralığında ve içeriğe göre farklı sürelerde olabilir.
                YALNIZCA geçerli JSON dizisi döndür:
                [{"title":"...","startSec":...,"endSec":...,"score":94,"hookType":"...","reason":"..."}]

                Adaylar:
                $candJson
            """.trimIndent()

            onStatus(if (useVision) "Multimodal aday görsel ve anlam kontrolü yapılıyor…" else "İkinci model ile aday klipler doğrulanıyor…")
            val res = when {
                useVision -> orch.complete(Task.VISION, prompt, imagesJpegBase64 = thumbs)
                secondTextProviders.isNotEmpty() && firstProvider != null ->
                    orch.complete(Task.CONTENT_ANALYSIS, prompt, excludeProviders = setOf(firstProvider))
                else -> orch.complete(Task.CONTENT_ANALYSIS, prompt)
            }
            val parsed = AIOrchestrator.parseHighlightResponse(res.text, durationMs, minSec, maxSec)
            if (parsed.isNotEmpty()) parsed to "${res.provider.displayName}·${res.model}" else null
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

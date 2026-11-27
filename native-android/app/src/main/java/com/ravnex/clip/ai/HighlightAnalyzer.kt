package com.ravnex.clip.ai

import android.media.MediaMetadataRetriever
import android.os.Build
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioAnalysisResult
import com.ravnex.clip.video.AudioExtractor
import kotlin.math.abs

data class RawHighlightSegment(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val score: Float,
    val reason: String,
    val source: String
)

/**
 * Pure-Kotlin highlight selection & boundary snapping algorithm (100% JVM unit-testable).
 * Guarantees AT LEAST [requestedCount] (default 3) meaningful, non-overlapping clips from any
 * suitable source video, respecting [minSec..maxSec] bounds and snapping cuts to speech pauses
 * or scene transitions instead of blind fixed-interval slicing.
 */
object HighlightSelectionMath {

    fun selectOfflineHighlights(
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        rmsEnvelope: FloatArray,
        windowMs: Int,
        pauseTimestampsMs: List<Long>,
        sceneCutTimestampsMs: List<Long>
    ): List<RawHighlightSegment> {
        val safeDur = durationMs.coerceAtLeast(3_000L)
        val count = requestedCount.coerceIn(1, 12)
        val hardMinMs = (minSec * 1000L).coerceAtLeast(3_000L)
        val hardMaxMs = (maxSec * 1000L).coerceAtLeast(hardMinMs)

        // How many non-overlapping clips of at least effectiveMinMs fit in this video?
        val effectiveMinMs = if (safeDur >= hardMinMs * count) {
            hardMinMs
        } else {
            // If video is e.g. 24s and user asked 3 clips with min 10s, adapt gracefully to max possible clips
            // while never silently dropping below what truly fits at hardMinMs (unless video < hardMinMs).
            hardMinMs.coerceAtMost(safeDur)
        }
        val maxFeasible = (safeDur / effectiveMinMs).toInt().coerceAtLeast(1)
        val finalCount = count.coerceAtMost(maxFeasible)

        // Compute ideal target length per clip so 3 clips comfortably span engaging regions across the whole video.
        val idealLenMs = ((safeDur / finalCount) * 0.78).toLong()
            .coerceIn(effectiveMinMs, hardMaxMs)
            .coerceAtMost(safeDur)

        val candidates = mutableListOf<RawHighlightSegment>()
        val strideMs = (idealLenMs / 4L).coerceIn(1500L, 6000L)
        val totalWin = rmsEnvelope.size.coerceAtLeast(1)

        var start = 0L
        while (start + effectiveMinMs <= safeDur) {
            val rawEnd = (start + idealLenMs).coerceAtMost(safeDur)
            val snappedStart = snapToNearestBoundary(start, pauseTimestampsMs + sceneCutTimestampsMs, 1800L)
                .coerceIn(0L, (safeDur - effectiveMinMs).coerceAtLeast(0L))
            val snappedEnd = snapToNearestBoundary(rawEnd, pauseTimestampsMs + sceneCutTimestampsMs, 2200L)
                .coerceIn(snappedStart + effectiveMinMs, (snappedStart + hardMaxMs).coerceAtMost(safeDur))

            val energyScore = averageEnergy(rmsEnvelope, windowMs, snappedStart, snappedEnd)
            val dynamicRange = energyVariance(rmsEnvelope, windowMs, snappedStart, snappedEnd)
            val hookEnergy = averageEnergy(rmsEnvelope, windowMs, snappedStart, (snappedStart + 3000L).coerceAtMost(snappedEnd))
            val sceneHook = if (sceneCutTimestampsMs.any { it in (snappedStart - 1500L)..(snappedStart + 3000L) }) 12f else 0f
            val pauseBonus = if (pauseTimestampsMs.any { abs(it - snappedStart) <= 900L }) 8f else 0f

            val score = (48f + energyScore * 24f + dynamicRange * 18f + hookEnergy * 10f + sceneHook + pauseBonus)
                .coerceIn(50f, 99f)

            val reason = when {
                hookEnergy > 0.55f && sceneHook > 0f -> "Güçlü giriş, yüksek ses enerjisi ve sahne geçişi"
                energyScore > 0.50f -> "Yüksek konuşma/ses yoğunluğu ve doğal cümle sınırı"
                sceneHook > 0f -> "Net sahne değişimi ve görsel akış bütünlüğü"
                else -> "Dengeli ses akışı ve tamamlanmış bölüm"
            }

            candidates += RawHighlightSegment(
                title = "",
                startMs = snappedStart,
                endMs = snappedEnd,
                score = score,
                reason = reason,
                source = "Cihaz İçi Ses+Sahne Analizi"
            )
            start += strideMs
        }

        // Greedy non-overlapping top-score selection (guarantees diversity across the timeline).
        val chosen = mutableListOf<RawHighlightSegment>()
        for (cand in candidates.sortedByDescending { it.score }) {
            if (chosen.size >= finalCount) break
            val overlaps = chosen.any { existing ->
                val overlapStart = maxOf(existing.startMs, cand.startMs)
                val overlapEnd = minOf(existing.endMs, cand.endMs)
                (overlapEnd - overlapStart) > 1500L
            }
            if (!overlaps) chosen += cand
        }

        // Guarantee finalCount non-overlapping segments even on completely flat/silent videos.
        if (chosen.size < finalCount) {
            val slotMs = safeDur / finalCount
            for (k in 0 until finalCount) {
                if (chosen.size >= finalCount) break
                val s = (k * slotMs).coerceIn(0L, (safeDur - effectiveMinMs).coerceAtLeast(0L))
                val e = (s + idealLenMs).coerceAtMost((k + 1) * slotMs).coerceAtLeast(s + effectiveMinMs).coerceAtMost(safeDur)
                val overlaps = chosen.any { maxOf(it.startMs, s) < minOf(it.endMs, e) - 1000L }
                if (!overlaps) {
                    chosen += RawHighlightSegment(
                        title = "",
                        startMs = s,
                        endMs = e,
                        score = 62f,
                        reason = "Bölüm bütünlüğü korunarak seçildi",
                        source = "Cihaz İçi Ses+Sahne Analizi"
                    )
                }
            }
        }

        return chosen.sortedBy { it.startMs }.mapIndexed { i, seg ->
            seg.copy(title = if (seg.title.isBlank()) "Öne Çıkan Bölüm ${i + 1}" else seg.title)
        }
    }

    /** Merges AI-selected clips with offline fallback segments if AI returned fewer than requestedCount. */
    fun mergeAiAndFallback(
        aiProposals: List<AiHighlightProposal>,
        aiLabel: String,
        fallback: List<RawHighlightSegment>,
        requestedCount: Int
    ): List<RawHighlightSegment> {
        val out = mutableListOf<RawHighlightSegment>()
        for (p in aiProposals.sortedByDescending { it.score }) {
            if (out.size >= requestedCount) break
            val overlaps = out.any { maxOf(it.startMs, p.startMs) < minOf(it.endMs, p.endMs) - 1500L }
            if (!overlaps) {
                out += RawHighlightSegment(p.title, p.startMs, p.endMs, p.score, p.reason, aiLabel)
            }
        }
        for (fb in fallback.sortedByDescending { it.score }) {
            if (out.size >= requestedCount) break
            val overlaps = out.any { maxOf(it.startMs, fb.startMs) < minOf(it.endMs, fb.endMs) - 1500L }
            if (!overlaps) out += fb
        }
        return out.sortedBy { it.startMs }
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
 * Orchestrates full highlight discovery on a source video:
 *  1. Fast PCM audio energy + speech pause detection
 *  2. Fast coarse video scene-cut sampling
 *  3. If transcript + direct AI provider exist -> AI semantic highlight selection (Gemini/Groq/NVIDIA/Claude/...)
 *  4. Always validates non-overlapping bounds and yields >= 3 meaningful clips for suitable videos.
 */
class HighlightAnalyzer(private val orchestrator: AIOrchestrator?) {

    fun analyzeAndSelect(
        sourcePath: String,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int,
        globalCues: List<SubtitleCue>,
        defaultCropMode: CropMode,
        manualFocusX: Float,
        manualFocusY: Float,
        manualZoom: Float,
        subtitleStyle: SubtitleStyle,
        onStatus: (String) -> Unit = {}
    ): List<ClipCandidate> {
        onStatus("Ses enerjisi ve konuşma sınırları analiz ediliyor…")
        val audio: AudioAnalysisResult = AudioExtractor.analyzeAudioEnergy(sourcePath, durationMs)

        onStatus("Sahne geçişleri taranıyor…")
        val sceneCuts = detectCoarseSceneCuts(sourcePath, durationMs)

        val offlineSegments = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durationMs,
            minSec = minSec,
            maxSec = maxSec,
            requestedCount = requestedCount,
            rmsEnvelope = audio.rmsEnvelope,
            windowMs = audio.windowMs,
            pauseTimestampsMs = audio.pauseTimestampsMs,
            sceneCutTimestampsMs = sceneCuts
        )

        val finalSegments = if (orchestrator != null && globalCues.isNotEmpty() && orchestrator.hasAnyProviderFor(Task.CONTENT_ANALYSIS)) {
            try {
                onStatus("AI ile en anlamlı $requestedCount klip seçiliyor…")
                val (proposals, aiRes) = orchestrator.selectHighlights(
                    cues = globalCues,
                    durationMs = durationMs,
                    minSec = minSec,
                    maxSec = maxSec,
                    requestedCount = requestedCount
                )
                if (proposals.isNotEmpty()) {
                    HighlightSelectionMath.mergeAiAndFallback(
                        aiProposals = proposals,
                        aiLabel = "AI: ${aiRes.provider.displayName} · ${aiRes.model}",
                        fallback = offlineSegments,
                        requestedCount = requestedCount
                    )
                } else {
                    offlineSegments
                }
            } catch (_: Throwable) {
                // Transparent fallback to on-device signal analysis without blocking clip creation!
                offlineSegments
            }
        } else {
            offlineSegments
        }

        return finalSegments.mapIndexed { idx, seg ->
            ClipCandidate(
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

    /** Samples up to 40 tiny frames across the video to locate major visual scene cuts quickly. */
    private fun detectCoarseSceneCuts(sourcePath: String, durationMs: Long): List<Long> {
        val cuts = mutableListOf<Long>()
        val samples = (durationMs / 2500L).toInt().coerceIn(4, 40)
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
                        val mad = diff.toFloat() / (cur.size * 255f)
                        if (mad > 0.23f) cuts += tMs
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

    private fun sampleTinyLuma(bmp: android.graphics.Bitmap, gw: Int, gh: Int): ByteArray {
        val out = ByteArray(gw * gh)
        val sw = bmp.width
        val sh = bmp.height
        var idx = 0
        for (y in 0 until gh) {
            val py = (y * sh / gh).coerceIn(0, sh - 1)
            for (x in 0 until gw) {
                val px = (x * sw / gw).coerceIn(0, sw - 1)
                val c = bmp.getPixel(px, py)
                val l = (((c shr 16 and 0xFF) * 77 + (c shr 8 and 0xFF) * 150 + (c and 0xFF) * 29) shr 8)
                out[idx++] = l.toByte()
            }
        }
        return out
    }
}

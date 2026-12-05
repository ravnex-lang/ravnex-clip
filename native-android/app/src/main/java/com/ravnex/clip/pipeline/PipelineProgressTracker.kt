package com.ravnex.clip.pipeline

import com.ravnex.clip.crop.ClipObservationSet

/**
 * Explicit ordered production pipeline stages with calibrated monotonic overall progress bands.
 * Eliminates the V4.6 pinned %23 / %79 progress freezes by giving every real stage honest fractional progress
 * and explicit indeterminate-wait marking during opaque network API calls.
 */
enum class PipelineStage(
    val id: String,
    val labelTr: String,
    val startFraction: Float,
    val endFraction: Float
) {
    PREPARE("prepare", "Hazırlık & Doğrulama", 0.00f, 0.04f),
    ASR_TRANSCRIPTION("asr", "Konuşma & Altyazı Çözümleme", 0.04f, 0.18f),
    VISUAL_PREANALYSIS("visual_pre", "Görsel İçerik Ön Analizi", 0.18f, 0.22f),
    AUDIO_ENERGY("audio_energy", "Ses Enerjisi & Duraklama Analizi", 0.22f, 0.26f),
    SHOT_INDEX("shot_index", "Tam Video Sahne İndeksleme", 0.26f, 0.31f),
    HIGHLIGHT_SELECTION("highlights", "Anlamlı Klip Seçimi", 0.31f, 0.38f),
    SUBTITLE_POLISH_TRANSLATE("subtitles", "Altyazı İmla & Çeviri", 0.38f, 0.43f),
    CLIP_TRACKING_AND_RENDER("clip_render", "Kadraj Takibi & GPU Kodlama", 0.43f, 0.93f),
    SEO_AND_COVER("seo_cover", "SEO & Kapak Hazırlama", 0.93f, 0.99f),
    COMPLETE("complete", "Tamamlandı", 1.00f, 1.00f)
}

/** Snapshot emitted by [PipelineProgressTracker] for UI status cards, FGS notifications, and diagnostics. */
data class PipelineProgressSnapshot(
    val stage: PipelineStage,
    val overallProgress: Float,
    val stageFraction: Float,
    val stageNameTr: String,
    val detailTr: String,
    val isIndeterminate: Boolean,
    val elapsedMs: Long,
    val frameTelemetry: String?,
    val queueStatusLabel: String?,
    val stageTimingsMs: Map<String, Long>,
    val fallbackReason: String?
) {
    fun formatTimingsSummary(): String {
        if (stageTimingsMs.isEmpty()) return ""
        return stageTimingsMs.entries.joinToString(" · ") { (k, ms) ->
            val sec = ms / 1000.0
            "$k: ${"%.1f".format(sec)}s"
        }
    }
}

/**
 * Pure-Kotlin monotonic pipeline progress & stage-timing tracker (100% JVM unit-testable):
 *  - Guarantees `overallProgress` is strictly monotonic non-decreasing within one job `[0f..1f]`.
 *  - Tracks wall-clock timing per stage so real bottlenecks are measurable instead of guessed.
 *  - Separates multi-source queue progress (`queueStatusLabel`) from single-job stage progress.
 */
class PipelineProgressTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val startedAtMs: Long = clockMs()
    private var activeStage: PipelineStage = PipelineStage.PREPARE
    private var activeStageStartMs: Long = startedAtMs
    private var highestOverall: Float = 0f
    private var lastStageFraction: Float = 0f
    private var lastDetail: String = ""
    private var indeterminate: Boolean = false
    private var frameTelemetry: String? = null
    private var queueLabel: String? = null
    private var fallbackReason: String? = null
    private val timings = LinkedHashMap<String, Long>()

    fun setQueuePosition(currentIndex1Based: Int, totalItems: Int) {
        queueLabel = if (totalItems > 1) "Kuyruk: $currentIndex1Based/$totalItems video" else null
    }

    fun setFallbackReason(reason: String?) {
        if (!reason.isNullOrBlank()) {
            fallbackReason = reason
        }
    }

    fun setFrameTelemetry(renderedFrames: Int, totalFrames: Int, currentSec: Float) {
        frameTelemetry = if (totalFrames > 0) {
            "Kare $renderedFrames/$totalFrames · ${"%.1f".format(currentSec)} sn"
        } else null
    }

    fun clearFrameTelemetry() {
        frameTelemetry = null
    }

    fun update(
        stage: PipelineStage,
        stageFraction: Float,
        detail: String = "",
        isIndeterminate: Boolean = false
    ): PipelineProgressSnapshot {
        val now = clockMs()
        if (stage != activeStage) {
            val prevDur = (now - activeStageStartMs).coerceAtLeast(0L)
            timings[activeStage.id] = (timings[activeStage.id] ?: 0L) + prevDur
            activeStage = stage
            activeStageStartMs = now
            if (stage != PipelineStage.CLIP_TRACKING_AND_RENDER) {
                frameTelemetry = null
            }
        }
        val clampedStageFrac = stageFraction.coerceIn(0f, 1f)
        lastStageFraction = clampedStageFrac
        if (detail.isNotBlank()) lastDetail = detail
        indeterminate = isIndeterminate

        val mapped = if (stage == PipelineStage.COMPLETE) {
            1.0f
        } else {
            stage.startFraction + (stage.endFraction - stage.startFraction) * clampedStageFrac
        }
        if (mapped > highestOverall) {
            highestOverall = mapped.coerceIn(0f, 1f)
        }
        return snapshot(now)
    }

    fun updateClipSubStep(
        clipIndex0: Int,
        totalClips: Int,
        clipFraction: Float,
        detail: String = "",
        isIndeterminate: Boolean = false
    ): PipelineProgressSnapshot {
        val safeTotal = totalClips.coerceAtLeast(1)
        val clampedClip = clipFraction.coerceIn(0f, 1f)
        val combinedFrac = ((clipIndex0.coerceAtLeast(0) + clampedClip) / safeTotal.toFloat()).coerceIn(0f, 1f)
        return update(
            stage = PipelineStage.CLIP_TRACKING_AND_RENDER,
            stageFraction = combinedFrac,
            detail = detail,
            isIndeterminate = isIndeterminate
        )
    }

    fun finish(detail: String = "Tamamlandı"): PipelineProgressSnapshot {
        val now = clockMs()
        val prevDur = (now - activeStageStartMs).coerceAtLeast(0L)
        timings[activeStage.id] = (timings[activeStage.id] ?: 0L) + prevDur
        activeStage = PipelineStage.COMPLETE
        activeStageStartMs = now
        highestOverall = 1.0f
        lastStageFraction = 1.0f
        lastDetail = detail
        indeterminate = false
        frameTelemetry = null
        return snapshot(now)
    }

    fun snapshot(nowMs: Long = clockMs()): PipelineProgressSnapshot = PipelineProgressSnapshot(
        stage = activeStage,
        overallProgress = highestOverall,
        stageFraction = lastStageFraction,
        stageNameTr = activeStage.labelTr,
        detailTr = lastDetail,
        isIndeterminate = indeterminate,
        elapsedMs = (nowMs - startedAtMs).coerceAtLeast(0L),
        frameTelemetry = frameTelemetry,
        queueStatusLabel = queueLabel,
        stageTimingsMs = timings.toMap(),
        fallbackReason = fallbackReason
    )
}

/**
 * V4.7 Bounded Source-Scoped LRU Cache for expensive clip visual/audio observations (`maxEntries = 8`):
 *  - Keyed safely by `(sourceFingerprint, startMs, endMs, enableFaceDetection, ANALYZER_CACHE_VERSION)`.
 *  - Invalidates cleanly whenever source video changes or analyzer version bumps so stale data NEVER leaks!
 *  - Dramatically accelerates multi-format exports (9:16 + 4:5 + 1:1), candidate review -> render, and clip re-exports!
 */
class BoundedClipObservationCache(
    private val maxEntries: Int = 8
) {
    companion object {
        const val ANALYZER_CACHE_VERSION = 48
    }

    private val map = object : LinkedHashMap<String, ClipObservationSet>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ClipObservationSet>?): Boolean =
            size > maxEntries
    }

    private var activeSourceFingerprint: String = ""

    @Synchronized
    fun buildKey(
        sourceFingerprint: String,
        startMs: Long,
        endMs: Long,
        enableFaceDetection: Boolean,
        rotationDegrees: Int = 0,
        enableOcr: Boolean = true
    ): String =
        "v${ANALYZER_CACHE_VERSION}|$sourceFingerprint|${startMs}_${endMs}|face=$enableFaceDetection|rot=$rotationDegrees|ocr=$enableOcr"

    @Synchronized
    fun get(
        sourceFingerprint: String,
        startMs: Long,
        endMs: Long,
        enableFaceDetection: Boolean,
        rotationDegrees: Int = 0,
        enableOcr: Boolean = true
    ): ClipObservationSet? {
        if (sourceFingerprint.isBlank() || sourceFingerprint != activeSourceFingerprint) return null
        return map[buildKey(sourceFingerprint, startMs, endMs, enableFaceDetection, rotationDegrees, enableOcr)]
    }

    @Synchronized
    fun put(
        sourceFingerprint: String,
        startMs: Long,
        endMs: Long,
        enableFaceDetection: Boolean,
        value: ClipObservationSet,
        rotationDegrees: Int = value.rotationDegrees,
        enableOcr: Boolean = true
    ) {
        if (sourceFingerprint.isBlank()) return
        if (activeSourceFingerprint.isNotEmpty() && activeSourceFingerprint != sourceFingerprint) {
            map.clear()
        }
        activeSourceFingerprint = sourceFingerprint
        map[buildKey(sourceFingerprint, startMs, endMs, enableFaceDetection, rotationDegrees, enableOcr)] = value
    }

    @Synchronized
    fun invalidateIfDifferentSource(sourceFingerprint: String) {
        if (sourceFingerprint != activeSourceFingerprint) {
            map.clear()
            activeSourceFingerprint = sourceFingerprint
        }
    }

    @Synchronized
    fun clear() {
        map.clear()
        activeSourceFingerprint = ""
    }

    @Synchronized
    fun size(): Int = map.size
}

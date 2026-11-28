package com.ravnex.clip.director

import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.TransitionType

/**
 * V4.2 First-Class AI Director Domain Models (Sections 4, 5, 6, 7, 8, 9, 10):
 *  - Every interval uses half-open `[startPtsUs, endPtsUs)` semantics in exact microsecond presentation time.
 *  - Single deterministic conversion between absolute source PTS and clip-local PTS (`absPtsUs - clipStartUs`).
 *  - Explicit `shotId`, `layoutId`, and `interpolation` guarantee ZERO cross-shot or cross-layout interpolation!
 */

data class Shot(
    val shotId: Int,
    /** Exact decoded source presentation timestamp of the first frame in this shot (microseconds). */
    val startPtsUs: Long,
    /** Exclusive end presentation timestamp of this shot (microseconds). */
    val endPtsUs: Long,
    val transitionType: TransitionType = TransitionType.HARD_CUT,
    val confidence: Float = 1.0f,
    val peakScore: Float = 0f,
    val reason: String = ""
) {
    val durationUs: Long get() = (endPtsUs - startPtsUs).coerceAtLeast(0L)
    val startMs: Long get() = startPtsUs / 1000L
    val endMs: Long get() = endPtsUs / 1000L

    fun containsPtsUs(ptsUs: Long): Boolean = ptsUs >= startPtsUs && ptsUs < endPtsUs
}

/**
 * Shared full-video shot index cached per `(sourceFingerprint, directorVersion)`.
 * Eliminates the old 70-thumbnail `OPTION_CLOSEST_SYNC` bottleneck in highlight selection and framing.
 */
data class SourceShotIndex(
    val sourceFingerprint: String,
    val durationUs: Long,
    val avgFrameDurationUs: Long,
    val isVfrDetected: Boolean,
    val shots: List<Shot>,
    val scannedFrameCount: Int,
    val scanDurationMs: Long,
    val algorithmTag: String = "RavnexAdaptiveShotV4.2"
) {
    val cutTimestampsMs: List<Long>
        get() = shots.drop(1).filter { it.transitionType != TransitionType.FLASH_IGNORED }.map { it.startMs }

    fun sliceForClip(clipStartUs: Long, clipEndUs: Long): List<Shot> {
        val clipped = shots.mapNotNull { s ->
            val st = maxOf(s.startPtsUs, clipStartUs)
            val en = minOf(s.endPtsUs, clipEndUs)
            if (en <= st) null else s.copy(
                startPtsUs = st - clipStartUs,
                endPtsUs = en - clipStartUs,
                transitionType = if (st <= clipStartUs) TransitionType.START else s.transitionType
            )
        }
        if (clipped.isEmpty()) {
            return listOf(Shot(0, 0L, (clipEndUs - clipStartUs).coerceAtLeast(1_000L), TransitionType.START, 1f, 0f, "single_shot"))
        }
        return clipped.mapIndexed { idx, s -> s.copy(shotId = idx) }
    }
}

/** Lightweight compact frame extracted by sequential low-res MediaCodec + FBO pass. */
data class DecodedRgbFrame(
    val ptsUs: Long,
    val width: Int,
    val height: Int,
    /** Packed RGB24 bytes (`width * height * 3`), constant small footprint (~27 KB at 128×72). */
    val rgb: ByteArray
)

/** Per-frame multi-cue subject observation (head + shoulders + appearance + lip state). */
data class SubjectObservation(
    val ptsUs: Long,
    val shotId: Int,
    val localTrackId: Int,
    val faceCenterX: Float,
    val faceCenterY: Float,
    val faceW: Float,
    val faceH: Float,
    /** Estimated head+shoulders upper-body framing center (accounts for headroom & gaze lead-room). */
    val frameCenterX: Float,
    val frameCenterY: Float,
    val headYawDeg: Float = 0f,
    val headRollDeg: Float = 0f,
    val lipApertureNorm: Float = 0f,
    val lipMotionEnergy: Float = 0f,
    val confidence: Float = 1f,
    val isCoastedOcclusion: Boolean = false,
    val isCornerWebcam: Boolean = false
)

/** Shot-scoped persistent subject trajectory (strictly reset at every hard cut; ZERO biometric DB). */
data class SubjectTrack(
    val shotId: Int,
    val localTrackId: Int,
    val observations: List<SubjectObservation>,
    val avgConfidence: Float,
    val isCornerWebcam: Boolean = false
) {
    val startPtsUs: Long get() = observations.firstOrNull()?.ptsUs ?: 0L
    val endPtsUs: Long get() = observations.lastOrNull()?.ptsUs ?: 0L
}

enum class SpeakerCertainty {
    SPEAKING_HIGH,
    SPEAKING_MEDIUM,
    UNCERTAIN_OFFSCREEN,
    SILENT
}

data class ActiveSpeakerFrameResult(
    val ptsUs: Long,
    val activeTrackId: Int?,
    val certainty: SpeakerCertainty,
    val confidence: Float,
    val speechScoreByTrack: Map<Int, Float> = emptyMap(),
    val reason: String = ""
)

/** Cost-evaluated editorial layout decision spanning `[startPtsUs, endPtsUs)` inside a single shot. */
data class LayoutSegment(
    val layoutId: Int,
    val shotId: Int,
    val startPtsUs: Long,
    val endPtsUs: Long,
    val layout: CropMode,
    val splitStackedVertical: Boolean? = null,
    val primaryTrackId: Int? = null,
    val secondaryTrackId: Int? = null,
    val blurForegroundBox: NormalizedCropRect? = null,
    val sharpAreaRatio: Float = 1f,
    val costScore: Float = 0f,
    val reason: String = "",
    val rejectedAlternatives: List<String> = emptyList(),
    val fallbackApplied: Boolean = false
) {
    val startMs: Long get() = startPtsUs / 1000L
    val endMs: Long get() = endPtsUs / 1000L
}

/**
 * Exact frame-level director pose in clip-local source presentation time `[0, clipDurUs)`.
 * Whenever `shotId` or `layoutId` changes, `interpolation` MUST be `STEP_HOLD` and NO cross-boundary
 * coordinate, zoom, panel, or foreground-box interpolation is ever permitted!
 */
data class CropPose(
    val ptsUs: Long,
    val shotId: Int,
    val layoutId: Int,
    val activeMode: CropMode,
    val centerX: Float,
    val centerY: Float,
    val zoom: Float = 1.0f,
    val secondaryX: Float = 0.78f,
    val secondaryY: Float = 0.42f,
    val secondaryZoom: Float = 1.15f,
    val primaryFaceW: Float = 0f,
    val primaryFaceH: Float = 0f,
    val secondaryFaceW: Float = 0f,
    val secondaryFaceH: Float = 0f,
    val splitStackedVertical: Boolean? = null,
    val fgLeft: Float = 0f,
    val fgTop: Float = 0f,
    val fgWidth: Float = 1f,
    val fgHeight: Float = 1f,
    val interpolation: InterpolationMode = InterpolationMode.SMOOTH,
    val confidence: Float = 1f,
    val decisionReason: String = "",
    val sharpAreaRatio: Float = 1f
) {
    fun toCropKeyframe(): CropKeyframe = CropKeyframe(
        timeMs = ptsUs / 1000L,
        centerX = centerX,
        centerY = centerY,
        zoom = zoom,
        isSceneCut = interpolation == InterpolationMode.STEP_HOLD,
        secondaryX = secondaryX,
        secondaryY = secondaryY,
        secondaryZoom = secondaryZoom,
        primaryFaceW = primaryFaceW,
        primaryFaceH = primaryFaceH,
        activeMode = activeMode,
        secondaryFaceW = secondaryFaceW,
        secondaryFaceH = secondaryFaceH,
        splitStackedVertical = splitStackedVertical,
        fgLeft = fgLeft,
        fgTop = fgTop,
        fgWidth = fgWidth,
        fgHeight = fgHeight,
        sceneId = shotId,
        confidence = confidence,
        decisionReason = decisionReason,
        ptsUs = ptsUs,
        layoutId = layoutId,
        interpolation = interpolation,
        sharpAreaRatio = sharpAreaRatio
    )
}

/**
 * Exact deterministic `[start, end)` timeline shared identically by Preview and GPU Render!
 * Strictly enforces:
 *  - Deterministic lookup at any source `relPtsUs`
 *  - ZERO interpolation across different `shotId`, different `layoutId`, different `activeMode`,
 *    different `splitStackedVertical`, or any `STEP_HOLD` boundary!
 */
data class CropTimeline(
    val clipStartUs: Long,
    val clipEndUs: Long,
    val targetAspect: Float,
    val shots: List<Shot>,
    val layoutSegments: List<LayoutSegment>,
    val poses: List<CropPose>,
    val directorSummaryTr: String = ""
) {
    val cutPtsUsList: List<Long>
        get() = buildList {
            shots.drop(1).filter { it.transitionType == TransitionType.HARD_CUT }.forEach { add(it.startPtsUs) }
            layoutSegments.drop(1).forEach { add(it.startPtsUs) }
        }.distinct().sorted()

    fun toCropKeyframes(): List<CropKeyframe> = poses.map { it.toCropKeyframe() }

    /** Deterministic single pose at exact clip-local source presentation timestamp `sourceRelPtsUs`. */
    fun poseAtSourcePtsUs(sourceRelPtsUs: Long): CropPose =
        evaluatePoseAtPtsUs(poses, sourceRelPtsUs)

    /** Returns the shot containing exact clip-local source presentation timestamp `sourceRelPtsUs`. */
    fun shotAtSourcePtsUs(sourceRelPtsUs: Long): Shot? =
        shots.firstOrNull { it.containsPtsUs(sourceRelPtsUs) }
            ?: shots.lastOrNull { sourceRelPtsUs >= it.startPtsUs }
            ?: shots.firstOrNull()

    companion object {
        fun evaluatePoseAtPtsUs(poses: List<CropPose>, sourceRelPtsUs: Long): CropPose {
            if (poses.isEmpty()) {
                return CropPose(sourceRelPtsUs, 0, 0, CropMode.FACE_TRACK, 0.5f, 0.44f)
            }
            if (poses.size == 1 || sourceRelPtsUs <= poses.first().ptsUs) return poses.first()
            if (sourceRelPtsUs >= poses.last().ptsUs) return poses.last()

            var lo = 0
            var hi = poses.lastIndex
            while (lo + 1 < hi) {
                val mid = (lo + hi) ushr 1
                if (poses[mid].ptsUs <= sourceRelPtsUs) lo = mid else hi = mid
            }
            val a = poses[lo]
            val b = poses[hi]
            if (sourceRelPtsUs == a.ptsUs) return a

            // HARD CUT / LAYOUT BOUNDARY INVARIANT (Section 6):
            // NEVER interpolate across different shotId, layoutId, activeMode, split orientation, or STEP_HOLD!
            if (b.interpolation == InterpolationMode.STEP_HOLD ||
                a.shotId != b.shotId ||
                a.layoutId != b.layoutId ||
                a.activeMode != b.activeMode ||
                a.splitStackedVertical != b.splitStackedVertical ||
                b.ptsUs <= a.ptsUs
            ) {
                return a
            }

            val rawT = ((sourceRelPtsUs - a.ptsUs).toDouble() / (b.ptsUs - a.ptsUs).toDouble()).toFloat().coerceIn(0f, 1f)
            val t = rawT * rawT * (3f - 2f * rawT)
            return CropPose(
                ptsUs = sourceRelPtsUs,
                shotId = a.shotId,
                layoutId = a.layoutId,
                activeMode = a.activeMode,
                centerX = a.centerX + (b.centerX - a.centerX) * t,
                centerY = a.centerY + (b.centerY - a.centerY) * t,
                zoom = a.zoom + (b.zoom - a.zoom) * t,
                secondaryX = a.secondaryX + (b.secondaryX - a.secondaryX) * t,
                secondaryY = a.secondaryY + (b.secondaryY - a.secondaryY) * t,
                secondaryZoom = a.secondaryZoom + (b.secondaryZoom - a.secondaryZoom) * t,
                primaryFaceW = a.primaryFaceW + (b.primaryFaceW - a.primaryFaceW) * t,
                primaryFaceH = a.primaryFaceH + (b.primaryFaceH - a.primaryFaceH) * t,
                secondaryFaceW = a.secondaryFaceW + (b.secondaryFaceW - a.secondaryFaceW) * t,
                secondaryFaceH = a.secondaryFaceH + (b.secondaryFaceH - a.secondaryFaceH) * t,
                splitStackedVertical = a.splitStackedVertical,
                fgLeft = a.fgLeft + (b.fgLeft - a.fgLeft) * t,
                fgTop = a.fgTop + (b.fgTop - a.fgTop) * t,
                fgWidth = a.fgWidth + (b.fgWidth - a.fgWidth) * t,
                fgHeight = a.fgHeight + (b.fgHeight - a.fgHeight) * t,
                interpolation = InterpolationMode.SMOOTH,
                confidence = a.confidence + (b.confidence - a.confidence) * t,
                decisionReason = a.decisionReason,
                sharpAreaRatio = a.sharpAreaRatio + (b.sharpAreaRatio - a.sharpAreaRatio) * t
            )
        }

        /** Backwards-compatible exact microsecond evaluation directly on `List<CropKeyframe>`. */
        fun evaluateKeyframeAtPtsUs(track: List<CropKeyframe>, sourceRelPtsUs: Long): CropKeyframe {
            if (track.isEmpty()) return CropKeyframe(sourceRelPtsUs / 1000L, 0.5f, 0.44f, 1.0f, false, ptsUs = sourceRelPtsUs)
            if (track.size == 1 || sourceRelPtsUs <= track.first().effectivePtsUs) return track.first()
            if (sourceRelPtsUs >= track.last().effectivePtsUs) return track.last()

            var lo = 0
            var hi = track.lastIndex
            while (lo + 1 < hi) {
                val mid = (lo + hi) ushr 1
                if (track[mid].effectivePtsUs <= sourceRelPtsUs) lo = mid else hi = mid
            }
            val a = track[lo]
            val b = track[hi]
            if (sourceRelPtsUs == a.effectivePtsUs) return a

            // STRICT HARD-CUT & LAYOUT-BOUNDARY STEP/HOLD GUARD:
            // Zero cross-shot or cross-layout interpolation!
            val crossBoundary = b.isSceneCut ||
                b.interpolation == InterpolationMode.STEP_HOLD ||
                a.sceneId != b.sceneId ||
                a.layoutId != b.layoutId ||
                a.activeMode != b.activeMode ||
                a.splitStackedVertical != b.splitStackedVertical ||
                b.effectivePtsUs <= a.effectivePtsUs
            if (crossBoundary) {
                return a
            }

            val rawT = ((sourceRelPtsUs - a.effectivePtsUs).toDouble() / (b.effectivePtsUs - a.effectivePtsUs).toDouble())
                .toFloat().coerceIn(0f, 1f)
            val t = rawT * rawT * (3f - 2f * rawT)
            return CropKeyframe(
                timeMs = sourceRelPtsUs / 1000L,
                centerX = a.centerX + (b.centerX - a.centerX) * t,
                centerY = a.centerY + (b.centerY - a.centerY) * t,
                zoom = a.zoom + (b.zoom - a.zoom) * t,
                isSceneCut = false,
                secondaryX = a.secondaryX + (b.secondaryX - a.secondaryX) * t,
                secondaryY = a.secondaryY + (b.secondaryY - a.secondaryY) * t,
                secondaryZoom = a.secondaryZoom + (b.secondaryZoom - a.secondaryZoom) * t,
                primaryFaceW = a.primaryFaceW + (b.primaryFaceW - a.primaryFaceW) * t,
                primaryFaceH = a.primaryFaceH + (b.primaryFaceH - a.primaryFaceH) * t,
                activeMode = a.activeMode,
                secondaryFaceW = a.secondaryFaceW + (b.secondaryFaceW - a.secondaryFaceW) * t,
                secondaryFaceH = a.secondaryFaceH + (b.secondaryFaceH - a.secondaryFaceH) * t,
                splitStackedVertical = a.splitStackedVertical,
                fgLeft = a.fgLeft + (b.fgLeft - a.fgLeft) * t,
                fgTop = a.fgTop + (b.fgTop - a.fgTop) * t,
                fgWidth = a.fgWidth + (b.fgWidth - a.fgWidth) * t,
                fgHeight = a.fgHeight + (b.fgHeight - a.fgHeight) * t,
                sceneId = a.sceneId,
                confidence = a.confidence + (b.confidence - a.confidence) * t,
                decisionReason = a.decisionReason,
                ptsUs = sourceRelPtsUs,
                layoutId = a.layoutId,
                interpolation = InterpolationMode.SMOOTH,
                sharpAreaRatio = a.sharpAreaRatio + (b.sharpAreaRatio - a.sharpAreaRatio) * t
            )
        }
    }
}

/**
 * Per-rendered-frame PTS & ROI audit record emitted by ClipRenderEngine for verification & diagnostics (zero PII).
 */
data class FrameRenderTelemetry(
    val outputFrameIndex: Int,
    val outputPtsUs: Long,
    val sourceRelPtsUs: Long,
    val sourceAbsPtsUs: Long,
    val shotId: Int,
    val layoutId: Int,
    val effectiveMode: CropMode,
    val centerX: Float,
    val centerY: Float,
    val zoom: Float,
    val gpuSafetyFallbackTriggered: Boolean = false
)

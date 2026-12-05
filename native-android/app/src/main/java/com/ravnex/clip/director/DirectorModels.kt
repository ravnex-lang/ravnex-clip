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
    val isCornerWebcam: Boolean = false,
    /** V4.5 Forehead-compensated high-res 640px mouth+jaw motion energy (populated equally for ALL faces). */
    val mouthPatchEnergy: Float = 0f,
    /** ML Kit smiling probability [0..1] (-1 if unavailable). */
    val smilingProb: Float = -1f,
    /** V4.5+ Real MIT-licensed LR-ASD ONNX neural speaking probability [0..1] (-1f when unavailable/fallback). */
    val lrAsdProb: Float = -1f,
    /** V4.5+ Speech-band spectral ratio [0..1] (`300..3400 Hz` / total audio energy; -1f when unavailable). */
    val speechBandRatio: Float = -1f,
    /** V4.5.2 ML Kit eye-open probabilities & head pitch for living-person vs frozen-mannequin separation. */
    val leftEyeOpenProb: Float = -1f,
    val rightEyeOpenProb: Float = -1f,
    val headPitchDeg: Float = 0f
)

/** Compact time-ordered 112x112 grayscale face crop decoded at ~25 Hz for genuine LR-ASD temporal inference. */
data class HighRateFaceCropSample(
    val ptsUs: Long,
    val faceCenterX: Float,
    val faceCenterY: Float,
    val gray112Bytes: ByteArray,
    /** V4.7 Optional persistent track ID from 3 Hz tracker to prevent cross-track face contamination. */
    val trackId: Int? = null
)

/** Shot-scoped persistent subject trajectory (strictly reset at every hard cut; ZERO biometric DB). */
data class SubjectTrack(
    val shotId: Int,
    val localTrackId: Int,
    val observations: List<SubjectObservation>,
    val avgConfidence: Float,
    val isCornerWebcam: Boolean = false,
    /** V4.5.2 Temporal biological liveness score [0..1] (separates real quiet listeners from frozen mannequins/posters). */
    val livenessScore: Float = 1f,
    val isLikelyStaticDecor: Boolean = false
) {
    val startPtsUs: Long get() = observations.firstOrNull()?.ptsUs ?: 0L
    val endPtsUs: Long get() = observations.lastOrNull()?.ptsUs ?: 0L
}

enum class SpeakerCertainty {
    SPEAKING_HIGH,
    SPEAKING_MEDIUM,
    /** V4.7 Distinct simultaneous speech by 2+ visible subjects (safe group/steady hold, distinct from offscreen voiceover). */
    CROSSTALK_BOTH,
    UNCERTAIN_OFFSCREEN,
    SILENT
}

data class ActiveSpeakerFrameResult(
    val ptsUs: Long,
    val activeTrackId: Int?,
    val certainty: SpeakerCertainty,
    val confidence: Float,
    val speechScoreByTrack: Map<Int, Float> = emptyMap(),
    val reason: String = "",
    val asdBackendTag: String = "AV-Heuristic"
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
    val sharpAreaRatio: Float = 1f,
    /** Verified explicit panel source/dest rects & mask shape (Single Source of Truth for GPU Renderer). */
    val camSourceRect: NormalizedCropRect? = null,
    val camDestRect: NormalizedCropRect? = null,
    val camMaskShape: OverlayMaskShape = OverlayMaskShape.NONE,
    val gameSourceRect: NormalizedCropRect? = null,
    val gameDestRect: NormalizedCropRect? = null,
    /** V4.7 Persistent active content area excluding baked-in black bars (null = full 0..1 frame). */
    val activeContentRect: NormalizedCropRect? = null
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
        sharpAreaRatio = sharpAreaRatio,
        camSourceRect = camSourceRect,
        camDestRect = camDestRect,
        camMaskShape = camMaskShape,
        gameSourceRect = gameSourceRect,
        gameDestRect = gameDestRect,
        activeContentRect = activeContentRect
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
    val directorSummaryTr: String = "",
    val asdBackendTag: String = "AV-Heuristic",
    val activeContentRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f)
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
                sharpAreaRatio = a.sharpAreaRatio + (b.sharpAreaRatio - a.sharpAreaRatio) * t,
                camSourceRect = a.camSourceRect,
                camDestRect = a.camDestRect,
                camMaskShape = a.camMaskShape,
                gameSourceRect = lerpRect(a.gameSourceRect, b.gameSourceRect, t),
                gameDestRect = a.gameDestRect,
                activeContentRect = a.activeContentRect
            )
        }

        private fun lerpRect(a: NormalizedCropRect?, b: NormalizedCropRect?, t: Float): NormalizedCropRect? {
            if (a == null) return null
            if (b == null) return a
            return NormalizedCropRect(
                left = a.left + (b.left - a.left) * t,
                top = a.top + (b.top - a.top) * t,
                width = a.width + (b.width - a.width) * t,
                height = a.height + (b.height - a.height) * t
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
                sharpAreaRatio = a.sharpAreaRatio + (b.sharpAreaRatio - a.sharpAreaRatio) * t,
                camSourceRect = a.camSourceRect,
                camDestRect = a.camDestRect,
                camMaskShape = a.camMaskShape,
                gameSourceRect = lerpRect(a.gameSourceRect, b.gameSourceRect, t),
                gameDestRect = a.gameDestRect,
                activeContentRect = a.activeContentRect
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

/** Resolved upright display geometry accounting for coded size, non-square SAR (VUI / tkhd / pasp), and rotation. */
data class DisplayGeometryResult(
    val displayW: Int,
    val displayH: Int,
    val rotationDegrees: Int,
    val sarNum: Int,
    val sarDen: Int
)

/**
 * Pure-Kotlin authoritative display-geometry resolver across Android API 26–36+.
 * Resolves SAR in strict priority order:
 *  1) Explicit MediaFormat SAR (`KEY_PIXEL_ASPECT_RATIO_WIDTH/HEIGHT` or `sar-width/height`)
 *  2) Stagefright `display-width` / `display-height` (MP4 `tkhd`)
 *  3) Direct ISO BMFF `pasp` atom scan in the first/last 256 KB of the MP4 file (handles API 30 where MPEG4Extractor omits SAR keys)
 * Applies SAR on coded pre-rotation pixels first, then applies 90/180/270 rotation.
 */
object VideoDisplayGeometry {

    fun resolve(
        codedW: Int,
        codedH: Int,
        rotationDegrees: Int,
        formatSarW: Int = 1,
        formatSarH: Int = 1,
        formatDisplayW: Int = 0,
        formatDisplayH: Int = 0,
        mp4FilePath: String? = null
    ): DisplayGeometryResult {
        val safeW = codedW.coerceAtLeast(16)
        val safeH = codedH.coerceAtLeast(16)
        val normRot = ((rotationDegrees % 360) + 360) % 360

        var sarNum = if (formatSarW > 0 && formatSarH > 0) formatSarW else 1
        var sarDen = if (formatSarW > 0 && formatSarH > 0) formatSarH else 1

        if (sarNum == sarDen && formatDisplayW > 0 && formatDisplayH > 0) {
            // Check whether Stagefright display-width/display-height encodes non-square pixels
            val refW = if ((normRot == 90 || normRot == 270) && formatDisplayW == safeH && formatDisplayH == safeW) safeH else safeW
            val refH = if ((normRot == 90 || normRot == 270) && formatDisplayW == safeH && formatDisplayH == safeW) safeW else safeH
            val num = formatDisplayW.toLong() * refH.toLong()
            val den = formatDisplayH.toLong() * refW.toLong()
            if (num > 0L && den > 0L && kotlin.math.abs(num - den) * 100L > den) {
                val g = gcd(num, den)
                sarNum = (num / g).toInt().coerceAtLeast(1)
                sarDen = (den / g).toInt().coerceAtLeast(1)
            }
        }

        if (sarNum == sarDen && !mp4FilePath.isNullOrBlank()) {
            val pasp = readMp4PaspSar(mp4FilePath)
            if (pasp != null && pasp.first > 0 && pasp.second > 0 && pasp.first != pasp.second) {
                val g = gcd(pasp.first.toLong(), pasp.second.toLong())
                sarNum = (pasp.first / g).toInt().coerceAtLeast(1)
                sarDen = (pasp.second / g).toInt().coerceAtLeast(1)
            }
        }

        val codedDispW = if (sarNum != sarDen) {
            ((safeW.toDouble() * sarNum.toDouble() / sarDen.toDouble()) + 0.5).toInt().coerceAtLeast(16)
        } else safeW
        val codedDispH = safeH

        val uprightW = if (normRot == 90 || normRot == 270) codedDispH else codedDispW
        val uprightH = if (normRot == 90 || normRot == 270) codedDispW else codedDispH

        return DisplayGeometryResult(
            displayW = uprightW,
            displayH = uprightH,
            rotationDegrees = normRot,
            sarNum = sarNum,
            sarDen = sarDen
        )
    }

    /** Scans the ISO BMFF `pasp` atom (16 bytes: size=16, 'pasp', hSpacing:u32, vSpacing:u32) in head/tail 256 KB. */
    fun readMp4PaspSar(filePath: String): Pair<Int, Int>? {
        return try {
            val file = java.io.File(filePath)
            if (!file.exists() || !file.isFile || file.length() < 24L) return null
            val fileLen = file.length()
            val window = minOf(262_144L, fileLen).toInt()
            java.io.RandomAccessFile(file, "r").use { raf ->
                val headBuf = ByteArray(window)
                raf.readFully(headBuf)
                findPaspInBytes(headBuf)?.let { return it }

                if (fileLen > window) {
                    val tailStart = (fileLen - window).coerceAtLeast(0L)
                    raf.seek(tailStart)
                    val tailBuf = ByteArray(window)
                    raf.readFully(tailBuf)
                    findPaspInBytes(tailBuf)?.let { return it }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    internal fun findPaspInBytes(buf: ByteArray): Pair<Int, Int>? {
        val limit = buf.size - 16
        if (limit < 0) return null
        var i = 0
        while (i <= limit) {
            // Exact ISO BMFF `pasp` box signature: size == 0x00000010 (16) followed by ASCII "pasp"
            if (buf[i] == 0.toByte() &&
                buf[i + 1] == 0.toByte() &&
                buf[i + 2] == 0.toByte() &&
                buf[i + 3] == 16.toByte() &&
                buf[i + 4] == 'p'.code.toByte() &&
                buf[i + 5] == 'a'.code.toByte() &&
                buf[i + 6] == 's'.code.toByte() &&
                buf[i + 7] == 'p'.code.toByte()
            ) {
                val h = readBeInt(buf, i + 8)
                val v = readBeInt(buf, i + 12)
                if (h in 1..10_000 && v in 1..10_000) {
                    return h to v
                }
            }
            i++
        }
        return null
    }

    private fun readBeInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun gcd(a: Long, b: Long): Long {
        var x = kotlin.math.abs(a)
        var y = kotlin.math.abs(b)
        while (y != 0L) {
            val t = x % y
            x = y
            y = t
        }
        return x.coerceAtLeast(1L)
    }
}


package com.ravnex.clip.crop

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.NormalizedCropRect
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

data class DetectedFaceSample(
    val normX: Float,
    val normY: Float,
    val normW: Float,
    val normH: Float,
    val headYawDeg: Float = 0f,
    /** Normalized lip opening height (lipGapPx / faceHeightPx), used to identify active speaker. */
    val lipApertureNorm: Float = 0f
)

data class RawFrameFocus(
    val timeMs: Long,
    val detectedX: Float?,
    val detectedY: Float?,
    val confidence: Float,
    val isSceneCut: Boolean,
    val secondaryX: Float? = null,
    val secondaryY: Float? = null,
    val secondaryZoom: Float = 1.15f
)

data class CropPlanResult(
    val resolvedMode: CropMode,
    val track: List<CropKeyframe>,
    val sceneSummaryTr: String
)

/**
 * Pure-Kotlin V2 crop geometry, active-speaker lip-motion detector, scene layout auto-director,
 * and trajectory smoother (100% JVM unit-testable).
 */
object CropTrackMath {

    const val TARGET_ASPECT = 9f / 16f

    /**
     * Selects the active speaker among multiple faces in a frame using:
     *  - Lip-aperture temporal change (strongest indicator of who is actually talking)
     *  - Face prominence (area)
     *  - Forward-facing gaze bonus
     *  - Smooth continuity hysteresis to avoid distracting speaker ping-ponging
     */
    fun selectActiveSpeaker(
        faces: List<DetectedFaceSample>,
        prevLipBySlot: Map<Int, Float>,
        prevPrimaryX: Float?
    ): DetectedFaceSample? {
        if (faces.isEmpty()) return null
        if (faces.size == 1) return faces.first()

        return faces.maxByOrNull { f ->
            val slot = (f.normX * 4f).toInt().coerceIn(0, 3)
            val prevLip = prevLipBySlot[slot] ?: f.lipApertureNorm
            val lipDelta = abs(f.lipApertureNorm - prevLip)
            // Speaking lips move noticeably between 2.5 fps samples (0.015..0.12 normalized)
            val speakingScore = (lipDelta * 14f).coerceAtMost(1.2f) + (f.lipApertureNorm * 3.5f).coerceAtMost(0.45f)
            val areaScore = (f.normW * f.normH * 5.0f).coerceAtMost(1.0f)
            val frontBonus = (1f - (abs(f.headYawDeg) / 90f).coerceIn(0f, 1f)) * 0.22f
            val continuity = if (prevPrimaryX != null) {
                (1f - abs(f.normX - prevPrimaryX)).coerceIn(0f, 1f) * 0.28f
            } else 0f
            speakingScore + areaScore + frontBonus + continuity
        }
    }

    /**
     * Automatically determines the optimal vertical framing layout for SMART_AUTO based on
     * face counts, horizontal separation, corner webcam placement, and motion distribution.
     */
    fun resolveAutoLayout(
        frameFaces: List<List<DetectedFaceSample>>,
        motionFrameRatio: Float
    ): Pair<CropMode, String> {
        if (frameFaces.isEmpty()) return CropMode.OBJECT_TRACK to "Hareket / ana odak takibi"
        val total = frameFaces.size.toFloat()

        var dualSpeakerFrames = 0
        var cornerFacecamFrames = 0
        var anyFaceFrames = 0

        for (faces in frameFaces) {
            if (faces.isEmpty()) continue
            anyFaceFrames++
            if (faces.size >= 2) {
                val sorted = faces.sortedByDescending { it.normW * it.normH }
                val a = sorted[0]
                val b = sorted[1]
                val sep = abs(a.normX - b.normX)
                val sizeRatio = minOf(a.normW, b.normW) / maxOf(a.normW, b.normW).coerceAtLeast(0.001f)
                if (sep >= 0.22f && sizeRatio >= 0.42f && a.normW >= 0.055f && b.normW >= 0.055f) {
                    dualSpeakerFrames++
                }
            } else if (faces.size == 1) {
                val f = faces[0]
                val inHorizontalCorner = f.normX <= 0.27f || f.normX >= 0.73f
                val inVerticalCorner = f.normY <= 0.34f || f.normY >= 0.66f
                val isSmallWebcam = f.normW in 0.045f..0.24f && f.normH <= 0.36f
                if (inHorizontalCorner && inVerticalCorner && isSmallWebcam) {
                    cornerFacecamFrames++
                }
            }
        }

        val dualRatio = dualSpeakerFrames / total
        val facecamRatio = cornerFacecamFrames / total
        val faceRatio = anyFaceFrames / total

        return when {
            dualRatio >= 0.34f ->
                CropMode.SPLIT_SCREEN to "Çift konuşmacı algılandı -> Bölünmüş Ekran"
            facecamRatio >= 0.38f && motionFrameRatio >= 0.25f ->
                CropMode.GAMING_FACECAM to "Köşe yüz kamerası + geniş ekran -> Oyun/Yüz Kamerası"
            faceRatio >= 0.22f ->
                CropMode.FACE_TRACK to "Aktif konuşmacı / yüz takibi"
            else ->
                CropMode.OBJECT_TRACK to "Ana nesne ve hareket takibi"
        }
    }

    fun smoothTrack(
        samples: List<RawFrameFocus>,
        defaultX: Float = 0.5f,
        defaultY: Float = 0.45f,
        deadband: Float = 0.024f,
        smoothAlpha: Float = 0.36f,
        maxPanPerSec: Float = 0.65f,
        speakerJumpThreshold: Float = 0.30f,
        zoom: Float = 1.0f
    ): List<CropKeyframe> {
        if (samples.isEmpty()) {
            return listOf(CropKeyframe(0L, defaultX.coerceIn(0f, 1f), defaultY.coerceIn(0f, 1f), zoom, false))
        }
        val out = ArrayList<CropKeyframe>(samples.size)
        var curX = samples.first().detectedX ?: defaultX
        var curY = samples.first().detectedY ?: defaultY
        var curSecX = samples.first().secondaryX ?: 0.78f
        var curSecY = samples.first().secondaryY ?: 0.42f
        var prevTimeMs = samples.first().timeMs

        for ((idx, s) in samples.withIndex()) {
            val dtSec = ((s.timeMs - prevTimeMs).coerceAtLeast(1L)) / 1000f
            val targetX = (s.detectedX ?: curX).coerceIn(0f, 1f)
            val targetY = (s.detectedY ?: curY).coerceIn(0f, 1f)
            val targetSecX = (s.secondaryX ?: curSecX).coerceIn(0f, 1f)
            val targetSecY = (s.secondaryY ?: curSecY).coerceIn(0f, 1f)

            val isSpeakerJump = idx > 0 && s.detectedX != null && s.confidence >= 0.6f &&
                abs(targetX - curX) >= speakerJumpThreshold
            val hardCut = idx == 0 || s.isSceneCut || isSpeakerJump

            if (hardCut) {
                curX = (s.detectedX ?: defaultX).coerceIn(0f, 1f)
                curY = (s.detectedY ?: defaultY).coerceIn(0f, 1f)
                curSecX = targetSecX
                curSecY = targetSecY
            } else {
                val maxStep = (maxPanPerSec * dtSec).coerceAtLeast(0.02f)
                val dx = targetX - curX
                val dy = targetY - curY
                if (abs(dx) > deadband) {
                    curX = (curX + (dx * smoothAlpha).coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
                }
                if (abs(dy) > deadband * 1.4f) {
                    curY = (curY + (dy * smoothAlpha * 0.75f).coerceIn(-maxStep * 0.7f, maxStep * 0.7f)).coerceIn(0f, 1f)
                }

                val sdx = targetSecX - curSecX
                val sdy = targetSecY - curSecY
                if (abs(sdx) > deadband) {
                    curSecX = (curSecX + (sdx * smoothAlpha).coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
                }
                if (abs(sdy) > deadband * 1.4f) {
                    curSecY = (curSecY + (sdy * smoothAlpha * 0.75f).coerceIn(-maxStep * 0.7f, maxStep * 0.7f)).coerceIn(0f, 1f)
                }
            }

            out += CropKeyframe(
                timeMs = s.timeMs,
                centerX = curX,
                centerY = curY,
                zoom = zoom.coerceIn(1.0f, 2.5f),
                isSceneCut = hardCut && idx > 0,
                secondaryX = curSecX,
                secondaryY = curSecY,
                secondaryZoom = s.secondaryZoom.coerceIn(1.0f, 2.5f)
            )
            prevTimeMs = s.timeMs
        }
        return out
    }

    /** Evaluates smooth interpolated focus at clip-local timeMs (snapping cleanly on scene cuts). */
    fun evaluateAt(track: List<CropKeyframe>, timeMs: Long): CropKeyframe {
        if (track.isEmpty()) return CropKeyframe(timeMs, 0.5f, 0.45f, 1.0f, false)
        if (track.size == 1 || timeMs <= track.first().timeMs) return track.first()
        if (timeMs >= track.last().timeMs) return track.last()

        var lo = 0
        var hi = track.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (track[mid].timeMs <= timeMs) lo = mid else hi = mid
        }
        val a = track[lo]
        val b = track[hi]
        if (b.isSceneCut || b.timeMs <= a.timeMs) return a

        val rawT = ((timeMs - a.timeMs).toFloat() / (b.timeMs - a.timeMs).toFloat()).coerceIn(0f, 1f)
        val t = rawT * rawT * (3f - 2f * rawT)
        return CropKeyframe(
            timeMs = timeMs,
            centerX = a.centerX + (b.centerX - a.centerX) * t,
            centerY = a.centerY + (b.centerY - a.centerY) * t,
            zoom = a.zoom + (b.zoom - a.zoom) * t,
            isSceneCut = false,
            secondaryX = a.secondaryX + (b.secondaryX - a.secondaryX) * t,
            secondaryY = a.secondaryY + (b.secondaryY - a.secondaryY) * t,
            secondaryZoom = a.secondaryZoom + (b.secondaryZoom - a.secondaryZoom) * t
        )
    }

    /**
     * Converts a normalized focus center + zoom into a strict targetAspect NormalizedCropRect
     * inside an upright source frame of (srcDisplayW x srcDisplayH).
     */
    fun toNormalizedCropRect(
        srcDisplayW: Int,
        srcDisplayH: Int,
        focusX: Float,
        focusY: Float,
        zoom: Float = 1.0f,
        targetAspect: Float = TARGET_ASPECT
    ): NormalizedCropRect {
        if (srcDisplayW <= 0 || srcDisplayH <= 0) {
            return NormalizedCropRect(0f, 0f, 1f, 1f)
        }
        val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat()
        val safeZoom = zoom.coerceIn(1.0f, 2.5f)

        val baseW: Float
        val baseH: Float
        if (srcAspect > targetAspect) {
            baseH = 1.0f
            baseW = (targetAspect / srcAspect).coerceIn(0.05f, 1.0f)
        } else {
            baseW = 1.0f
            baseH = (srcAspect / targetAspect).coerceIn(0.05f, 1.0f)
        }

        val cropW = (baseW / safeZoom).coerceIn(0.08f, 1.0f)
        val cropH = (baseH / safeZoom).coerceIn(0.08f, 1.0f)

        val left = (focusX - cropW / 2f).coerceIn(0f, (1f - cropW).coerceAtLeast(0f))
        val top = (focusY - cropH * 0.42f).coerceIn(0f, (1f - cropH).coerceAtLeast(0f))
        return NormalizedCropRect(left, top, cropW, cropH)
    }
}

/**
 * V2 On-device Smart Crop Engine using bundled offline ML Kit Face Detection with Lip Contours
 * (active speaker detection) + motion/edge saliency + scene-aware layout auto-director
 * (FACE_TRACK / SPLIT_SCREEN / GAMING_FACECAM / OBJECT_TRACK).
 */
class SmartCropEngine {

    companion object {
        private const val TAG = "SmartCropEngine"
        private const val SCENE_CUT_THRESHOLD = 0.24f
    }

    // Contour mode provides UPPER_LIP_BOTTOM & LOWER_LIP_TOP for active speaker lip-aperture tracking!
    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
            .setMinFaceSize(0.05f)
            .build()
    )

    private data class FrameObs(
        val relMs: Long,
        val faces: List<DetectedFaceSample>,
        val motionPos: Pair<Float, Float>?,
        val edgePos: Pair<Float, Float>?,
        val isSceneCut: Boolean
    )

    /**
     * Full V2 analyzer returning the resolved layout mode, smoothed keyframe track (primary + secondary),
     * and a transparent Turkish scene summary.
     */
    suspend fun analyzeCropPlan(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        mode: CropMode,
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.45f,
        manualZoom: Float = 1.0f,
        sampleFps: Float = 2.5f,
        onProgress: (Float) -> Unit = {}
    ): CropPlanResult {
        val durMs = (endMs - startMs).coerceAtLeast(500L)
        if (mode == CropMode.FIT || mode == CropMode.BLUR_BG) {
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = mode,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f)),
                sceneSummaryTr = mode.labelTr
            )
        }
        if (mode == CropMode.MANUAL) {
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = CropMode.MANUAL,
                track = listOf(
                    CropKeyframe(
                        0L,
                        manualFocusX.coerceIn(0f, 1f),
                        manualFocusY.coerceIn(0f, 1f),
                        manualZoom.coerceIn(1f, 2.5f)
                    )
                ),
                sceneSummaryTr = "Manuel odak (${(manualFocusX * 100).toInt()}%, ${(manualFocusY * 100).toInt()}%, ${String.format("%.1fx", manualZoom)})"
            )
        }

        val stepMs = (1000f / sampleFps.coerceIn(1f, 4f)).toLong().coerceAtLeast(250L)
        val totalSamples = ((durMs / stepMs).toInt() + 1).coerceIn(2, 160)

        val observations = ArrayList<FrameObs>(totalSamples)
        val retriever = MediaMetadataRetriever()
        var prevLuma: ByteArray? = null
        var motionFrames = 0

        try {
            retriever.setDataSource(sourcePath)
            for (i in 0 until totalSamples) {
                val relMs = if (i == totalSamples - 1) durMs else (i * stepMs).coerceAtMost(durMs)
                val absUs = (startMs + relMs) * 1000L

                val bmp = extractScaledFrame(retriever, absUs, 320)
                if (bmp == null) {
                    observations += FrameObs(relMs, emptyList(), null, null, false)
                    onProgress((i + 1f) / totalSamples * 0.9f)
                    continue
                }

                try {
                    val curLuma = downsampleLuma(bmp, 48, 27)
                    val sceneDiff = prevLuma?.let { meanAbsDiff(it, curLuma) } ?: 0f
                    val isSceneCut = prevLuma != null && sceneDiff > SCENE_CUT_THRESHOLD

                    val needsFaces = mode != CropMode.OBJECT_TRACK
                    val faces = if (needsFaces) detectAllFaces(bmp) else emptyList()

                    val motionPos = if (prevLuma != null && !isSceneCut) {
                        computeMotionCentroid(prevLuma, curLuma, 48, 27)
                    } else null
                    if (motionPos != null) motionFrames++
                    val edgePos = if (faces.isEmpty() && motionPos == null) {
                        computeEdgeSaliencyCentroid(curLuma, 48, 27)
                    } else null

                    observations += FrameObs(relMs, faces, motionPos, edgePos, isSceneCut)
                    prevLuma = curLuma
                } finally {
                    bmp.recycle()
                }
                onProgress((i + 1f) / totalSamples * 0.9f)
            }
        } catch (e: Exception) {
            Log.w(TAG, "SmartCrop tracking fell back to center: ${e.message}")
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = if (mode == CropMode.SMART_AUTO) CropMode.FACE_TRACK else mode,
                track = listOf(CropKeyframe(0L, 0.5f, 0.45f, 1.0f)),
                sceneSummaryTr = "Varsayılan orta kadraj (kare tarama başarısız)"
            )
        } finally {
            runCatching { retriever.release() }
        }

        val motionRatio = motionFrames.toFloat() / observations.size.coerceAtLeast(1)
        val (resolvedMode, summary) = if (mode == CropMode.SMART_AUTO) {
            CropTrackMath.resolveAutoLayout(observations.map { it.faces }, motionRatio)
        } else {
            mode to mode.labelTr
        }

        val samples = buildRawSamplesForMode(observations, resolvedMode)
        val defaultZoom = when (resolvedMode) {
            CropMode.SPLIT_SCREEN -> 1.08f
            else -> 1.0f
        }
        val track = CropTrackMath.smoothTrack(
            samples = samples,
            defaultX = if (resolvedMode == CropMode.SPLIT_SCREEN) 0.28f else 0.5f,
            defaultY = 0.42f,
            zoom = defaultZoom
        )
        onProgress(1f)
        return CropPlanResult(resolvedMode, track, summary)
    }

    /** Convenience wrapper for tests/callers needing only the smoothed keyframe track. */
    suspend fun computeCropTrack(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        mode: CropMode,
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.45f,
        manualZoom: Float = 1.0f,
        sampleFps: Float = 2.5f,
        onProgress: (Float) -> Unit = {}
    ): List<CropKeyframe> = analyzeCropPlan(
        sourcePath, startMs, endMs, mode, manualFocusX, manualFocusY, manualZoom, sampleFps, onProgress
    ).track

    private fun buildRawSamplesForMode(
        observations: List<FrameObs>,
        resolvedMode: CropMode
    ): List<RawFrameFocus> {
        val out = ArrayList<RawFrameFocus>(observations.size)
        val prevLipBySlot = mutableMapOf<Int, Float>()
        var lastPrimaryX: Float? = null
        var lastLeftSpeaker = 0.27f to 0.40f
        var lastRightSpeaker = 0.73f to 0.40f
        var lastFacecam = 0.84f to 0.22f

        for (obs in observations) {
            when (resolvedMode) {
                CropMode.SPLIT_SCREEN -> {
                    val sortedByX = obs.faces
                        .sortedByDescending { it.normW * it.normH }
                        .take(2)
                        .sortedBy { it.normX }
                    if (sortedByX.size >= 2) {
                        lastLeftSpeaker = sortedByX[0].normX to sortedByX[0].normY
                        lastRightSpeaker = sortedByX[1].normX to sortedByX[1].normY
                    } else if (sortedByX.size == 1) {
                        val f = sortedByX[0]
                        if (f.normX < 0.5f) lastLeftSpeaker = f.normX to f.normY
                        else lastRightSpeaker = f.normX to f.normY
                    }
                    out += RawFrameFocus(
                        timeMs = obs.relMs,
                        detectedX = lastLeftSpeaker.first,
                        detectedY = lastLeftSpeaker.second,
                        confidence = if (sortedByX.isNotEmpty()) 1f else 0.4f,
                        isSceneCut = obs.isSceneCut,
                        secondaryX = lastRightSpeaker.first,
                        secondaryY = lastRightSpeaker.second,
                        secondaryZoom = 1.08f
                    )
                }

                CropMode.GAMING_FACECAM -> {
                    // Secondary = corner webcam (top pane); Primary = main gameplay center/motion (bottom pane)
                    val camFace = obs.faces.minByOrNull { it.normW * it.normH }
                    if (camFace != null) {
                        lastFacecam = camFace.normX to camFace.normY
                    }
                    val gameFocus = obs.motionPos ?: obs.edgePos ?: (0.5f to 0.52f)
                    out += RawFrameFocus(
                        timeMs = obs.relMs,
                        detectedX = gameFocus.first,
                        detectedY = gameFocus.second,
                        confidence = if (obs.motionPos != null) 0.7f else 0.45f,
                        isSceneCut = obs.isSceneCut,
                        secondaryX = lastFacecam.first,
                        secondaryY = lastFacecam.second,
                        secondaryZoom = 1.65f
                    )
                }

                CropMode.OBJECT_TRACK -> {
                    val pos = obs.motionPos ?: obs.edgePos
                    out += RawFrameFocus(
                        timeMs = obs.relMs,
                        detectedX = pos?.first,
                        detectedY = pos?.second,
                        confidence = if (obs.motionPos != null) 0.75f else if (pos != null) 0.45f else 0f,
                        isSceneCut = obs.isSceneCut
                    )
                }

                else -> {
                    // FACE_TRACK / SMART_AUTO resolved to active speaker tracking
                    val active = CropTrackMath.selectActiveSpeaker(
                        faces = obs.faces,
                        prevLipBySlot = prevLipBySlot,
                        prevPrimaryX = if (obs.isSceneCut) null else lastPrimaryX
                    )
                    for (f in obs.faces) {
                        val slot = (f.normX * 4f).toInt().coerceIn(0, 3)
                        prevLipBySlot[slot] = f.lipApertureNorm
                    }
                    if (active != null) {
                        lastPrimaryX = active.normX
                        out += RawFrameFocus(
                            timeMs = obs.relMs,
                            detectedX = active.normX,
                            detectedY = active.normY,
                            confidence = 1.0f,
                            isSceneCut = obs.isSceneCut
                        )
                    } else {
                        val fallback = obs.motionPos ?: obs.edgePos
                        out += RawFrameFocus(
                            timeMs = obs.relMs,
                            detectedX = fallback?.first,
                            detectedY = fallback?.second,
                            confidence = if (obs.motionPos != null) 0.65f else if (fallback != null) 0.4f else 0f,
                            isSceneCut = obs.isSceneCut
                        )
                    }
                }
            }
        }
        return out
    }

    private fun extractScaledFrame(retriever: MediaMetadataRetriever, timeUs: Long, maxWidth: Int): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxWidth,
                    maxWidth
                ) ?: retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_PREVIOUS_SYNC,
                    maxWidth,
                    maxWidth
                )
            } else {
                val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return null
                if (raw.width <= maxWidth) raw else {
                    val h = (raw.height.toFloat() * maxWidth / raw.width).toInt().coerceAtLeast(16)
                    Bitmap.createScaledBitmap(raw, maxWidth, h, true).also { if (it !== raw) raw.recycle() }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun detectAllFaces(bmp: Bitmap): List<DetectedFaceSample> {
        return try {
            val faces = faceDetector.process(InputImage.fromBitmap(bmp, 0)).await()
            if (faces.isEmpty()) return emptyList()
            val w = bmp.width.toFloat().coerceAtLeast(1f)
            val h = bmp.height.toFloat().coerceAtLeast(1f)

            faces.mapNotNull { face ->
                val box = face.boundingBox
                val normW = box.width() / w
                val normH = box.height() / h
                if (normW < 0.04f || normH < 0.04f) return@mapNotNull null

                // Compute lip opening height from ML Kit lip contours when present
                val upperLip = face.getContour(FaceContour.UPPER_LIP_BOTTOM)?.points
                val lowerLip = face.getContour(FaceContour.LOWER_LIP_TOP)?.points
                val lipApertureNorm = if (!upperLip.isNullOrEmpty() && !lowerLip.isNullOrEmpty()) {
                    val uAvgY = upperLip.map { it.y }.average().toFloat()
                    val lAvgY = lowerLip.map { it.y }.average().toFloat()
                    (abs(lAvgY - uAvgY) / box.height().toFloat().coerceAtLeast(1f)).coerceIn(0f, 0.5f)
                } else 0f

                DetectedFaceSample(
                    normX = (box.exactCenterX() / w).coerceIn(0f, 1f),
                    normY = (box.exactCenterY() / h).coerceIn(0f, 1f),
                    normW = normW.coerceIn(0f, 1f),
                    normH = normH.coerceIn(0f, 1f),
                    headYawDeg = face.headEulerAngleY,
                    lipApertureNorm = lipApertureNorm
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit face detect failed: ${e.message}")
            emptyList()
        }
    }

    private fun downsampleLuma(bmp: Bitmap, gw: Int, gh: Int): ByteArray {
        val out = ByteArray(gw * gh)
        val sw = bmp.width
        val sh = bmp.height
        val stepX = sw.toFloat() / gw
        val stepY = sh.toFloat() / gh
        var idx = 0
        for (y in 0 until gh) {
            val py = (y * stepY).toInt().coerceIn(0, sh - 1)
            for (x in 0 until gw) {
                val px = (x * stepX).toInt().coerceIn(0, sw - 1)
                val c = bmp.getPixel(px, py)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val luma = ((r * 77 + g * 150 + b * 29) shr 8).coerceIn(0, 255)
                out[idx++] = luma.toByte()
            }
        }
        return out
    }

    private fun meanAbsDiff(a: ByteArray, b: ByteArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var sum = 0L
        for (i in a.indices) {
            sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        }
        return sum.toFloat() / (a.size * 255f)
    }

    private fun computeMotionCentroid(prev: ByteArray, cur: ByteArray, gw: Int, gh: Int): Pair<Float, Float>? {
        var totalW = 0f
        var sumX = 0f
        var sumY = 0f
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val idx = y * gw + x
                val diff = abs((cur[idx].toInt() and 0xFF) - (prev[idx].toInt() and 0xFF))
                if (diff > 18) {
                    val weight = diff.toFloat() * diff.toFloat()
                    totalW += weight
                    sumX += (x + 0.5f) / gw * weight
                    sumY += (y + 0.5f) / gh * weight
                }
            }
        }
        if (totalW < 25_000f) return null
        return (sumX / totalW).coerceIn(0.08f, 0.92f) to (sumY / totalW).coerceIn(0.15f, 0.85f)
    }

    private fun computeEdgeSaliencyCentroid(luma: ByteArray, gw: Int, gh: Int): Pair<Float, Float>? {
        var totalW = 0f
        var sumX = 0f
        var sumY = 0f
        for (y in 1 until gh - 1) {
            for (x in 1 until gw - 1) {
                val idx = y * gw + x
                val gx = abs((luma[idx + 1].toInt() and 0xFF) - (luma[idx - 1].toInt() and 0xFF))
                val gy = abs((luma[idx + gw].toInt() and 0xFF) - (luma[idx - gw].toInt() and 0xFF))
                val mag = gx + gy
                if (mag > 32) {
                    val weight = mag.toFloat()
                    totalW += weight
                    sumX += (x + 0.5f) / gw * weight
                    sumY += (y + 0.5f) / gh * weight
                }
            }
        }
        if (totalW < 500f) return null
        return (sumX / totalW).coerceIn(0.10f, 0.90f) to (sumY / totalW).coerceIn(0.20f, 0.80f)
    }

    fun close() {
        runCatching { faceDetector.close() }
    }
}

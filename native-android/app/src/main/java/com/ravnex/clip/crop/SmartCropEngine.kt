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
import com.ravnex.clip.model.CropQualityMetrics
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.VideoContentType
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.sqrt

data class DetectedFaceSample(
    val normX: Float,
    val normY: Float,
    val normW: Float,
    val normH: Float,
    val headYawDeg: Float = 0f,
    /** Normalized lip opening height (lipGapPx / faceHeightPx). */
    val lipApertureNorm: Float = 0f,
    /** Anonymous ML Kit persistent trackingId across consecutive frames (zero identity recognition). */
    val trackingId: Int? = null
)

data class SpeakerDecision(
    val selected: DetectedFaceSample?,
    val confidence: Float,
    val switchedFromPrevious: Boolean
)

data class RawFrameFocus(
    val timeMs: Long,
    val detectedX: Float?,
    val detectedY: Float?,
    val confidence: Float,
    val isSceneCut: Boolean,
    val secondaryX: Float? = null,
    val secondaryY: Float? = null,
    val secondaryZoom: Float = 1.15f,
    val faceW: Float = 0f,
    val faceH: Float = 0f
)

data class CropPlanResult(
    val resolvedMode: CropMode,
    val track: List<CropKeyframe>,
    val sceneSummaryTr: String,
    val metrics: CropQualityMetrics = CropQualityMetrics()
)

/**
 * Pure-Kotlin V3 Smart Crop geometry, audio-visual synchronized active-speaker estimator,
 * persistent anonymous track-ID hysteresis, multi-person safe framing auto-director,
 * face-margin / headroom / subtitle safe-zone clamping, and measurable quality evaluator.
 * (100% JVM unit-testable for head-to-head V2 vs V3 benchmarking!)
 */
object CropTrackMath {

    const val TARGET_ASPECT = 9f / 16f

    /**
     * Resolves an anonymous track key per face: prefers ML Kit's persistent trackingId,
     * falling back to coarse horizontal spatial slot when trackingId is unavailable.
     */
    fun trackKeyFor(face: DetectedFaceSample): Int =
        face.trackingId ?: (10_000 + (face.normX * 5f).toInt().coerceIn(0, 4))

    /**
     * V3 Audio-Visual Synchronized Active Speaker Estimator:
     *  - Never relies on raw face size or single-frame lip gap alone.
     *  - Credits multi-frame lip-aperture oscillation (variance + delta) ONLY when synchronized
     *    clip PCM audio energy confirms actual speech (`audioRms >= 0.16f`).
     *  - Combines anonymous track-ID persistence + hysteresis so brief 1-frame glances/yawns
     *    never cause jarring speaker jumps.
     *  - Outputs an honest confidence score [0..1] so ambiguous multi-person scenes trigger
     *    safe wide/split framing instead of slicing faces!
     */
    fun selectActiveSpeakerV3(
        faces: List<DetectedFaceSample>,
        lipHistoryByTrack: Map<Int, List<Float>>,
        audioRms: Float,
        currentTrackKey: Int?,
        pendingSwitchTrackKey: Int?,
        pendingSwitchStreak: Int
    ): Triple<SpeakerDecision, Int?, Int> {
        if (faces.isEmpty()) {
            return Triple(SpeakerDecision(null, 0f, false), null, 0)
        }
        if (faces.size == 1) {
            val only = faces.first()
            val key = trackKeyFor(only)
            return Triple(SpeakerDecision(only, 0.92f, currentTrackKey != null && currentTrackKey != key), null, 0)
        }

        val speechActive = audioRms >= 0.16f
        val scored = faces.map { f ->
            val key = trackKeyFor(f)
            val hist = lipHistoryByTrack[key].orEmpty() + f.lipApertureNorm
            val recent = hist.takeLast(5)
            val lipStd = stdDev(recent)
            val lipDelta = if (recent.size >= 2) abs(recent.last() - recent[recent.size - 2]) else 0f

            // Speech oscillation score ONLY activates when audio track actually has voice energy!
            val avSpeechScore = if (speechActive) {
                val energyWeight = ((audioRms - 0.12f) / 0.65f).coerceIn(0.35f, 1.2f)
                ((lipStd * 22f + lipDelta * 12f) * energyWeight).coerceAtMost(1.65f)
            } else {
                0f
            }

            // Moderate prominence & forward-gaze priors (capped so a silent large face cannot beat an active speaker!)
            val areaScore = (sqrt((f.normW * f.normH).toDouble()).toFloat() * 1.4f).coerceAtMost(0.55f)
            val frontBonus = (1f - (abs(f.headYawDeg) / 90f).coerceIn(0f, 1f)) * 0.20f
            val continuity = if (currentTrackKey != null && key == currentTrackKey) 0.34f else 0f

            Triple(f, key, avSpeechScore + areaScore + frontBonus + continuity)
        }.sortedByDescending { it.third }

        val top = scored[0]
        val second = scored[1]
        val margin = (top.third - second.third).coerceAtLeast(0f)
        val rawConfidence = when {
            !speechActive -> 0.40f
            margin >= 0.35f -> 0.90f
            margin >= 0.18f -> 0.72f
            else -> 0.45f
        }

        // Hysteresis gate: if currently locked on a valid face still in frame, require 2 consecutive wins
        // (or overwhelming audio-visual lead >= 0.55) before cutting to another speaker!
        val currentStillVisible = currentTrackKey != null && scored.any { it.second == currentTrackKey }
        if (currentStillVisible && top.second != currentTrackKey) {
            val newStreak = if (pendingSwitchTrackKey == top.second) pendingSwitchStreak + 1 else 1
            val overwhelming = speechActive && margin >= 0.55f
            if (!overwhelming && newStreak < 2) {
                val stayFace = scored.first { it.second == currentTrackKey }.first
                return Triple(SpeakerDecision(stayFace, 0.65f, false), top.second, newStreak)
            }
            return Triple(SpeakerDecision(top.first, rawConfidence, true), null, 0)
        }

        return Triple(SpeakerDecision(top.first, rawConfidence, currentTrackKey != null && currentTrackKey != top.second), null, 0)
    }

    /** Backwards-compatible V2 helper kept for comparative V2-vs-V3 regression tests. */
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
     * V4 Multi-Format Scene-Aware Auto Director:
     *  - Matching orientation/aspect (e.g., 16:9 -> 16:9 or 9:16 -> 9:16): NEVER over-crops! Returns FIT.
     *  - Portrait source -> Landscape/Ultrawide output: returns BLUR_BG so heads/bodies are never chopped.
     *  - Landscape source -> Portrait/Square: preserves V3 audio-visual active speaker, 2-speaker SPLIT_SCREEN,
     *    3+ group BLUR_BG, gaming GAMING_FACECAM, and face-free OBJECT_TRACK!
     */
    fun resolveAutoLayout(
        frameFaces: List<List<DetectedFaceSample>>,
        motionFrameRatio: Float,
        contentType: VideoContentType = VideoContentType.AUTO,
        lowConfidenceMultiRatio: Float = 0f,
        srcDisplayW: Int = 1920,
        srcDisplayH: Int = 1080,
        targetAspect: Float = TARGET_ASPECT
    ): Pair<CropMode, String> {
        val srcAspect = if (srcDisplayW > 0 && srcDisplayH > 0) srcDisplayW.toFloat() / srcDisplayH.toFloat() else (16f / 9f)
        val aspectDelta = abs(srcAspect - targetAspect) / maxOf(srcAspect, targetAspect).coerceAtLeast(0.1f)

        // 0. Source and target aspect already match closely (e.g., 16:9 -> 16:9, 9:16 -> 9:16, Original) -> Zero unnecessary crop!
        if (aspectDelta <= 0.14f) {
            return CropMode.FIT to "Kaynak oranıyla uyumlu (${srcDisplayW}×${srcDisplayH}) -> Gereksiz kırpma yok"
        }

        // 0b. Portrait source into Landscape / Ultrawide target -> BLUR_BG avoids brutal vertical slicing!
        if (srcAspect < 0.85f && targetAspect > 1.15f) {
            return CropMode.BLUR_BG to "Dikey kaynak yatay orana aktarılıyor -> Kişi kesmeden bulanık arka plan"
        }

        if (frameFaces.isEmpty()) return CropMode.OBJECT_TRACK to "Hareket / ana odak takibi"
        val total = frameFaces.size.toFloat()

        var dualSpeakerFrames = 0
        var groupThreePlusFrames = 0
        var closeDuoUncropSafeFrames = 0
        var cornerFacecamFrames = 0
        var anyFaceFrames = 0

        for (faces in frameFaces) {
            if (faces.isEmpty()) continue
            anyFaceFrames++
            val hasCornerWebcam = faces.any { f ->
                val inHorizontalCorner = f.normX <= 0.28f || f.normX >= 0.72f
                val inVerticalCorner = f.normY <= 0.36f || f.normY >= 0.64f
                val isSmallWebcam = f.normW in 0.04f..0.26f && f.normH <= 0.40f
                inHorizontalCorner && inVerticalCorner && isSmallWebcam
            }
            if (hasCornerWebcam && (faces.size == 1 || contentType == VideoContentType.GAMING)) {
                cornerFacecamFrames++
            }
            if (faces.size >= 3) {
                val prominent = faces.count { it.normW >= 0.045f && it.normH >= 0.055f }
                if (prominent >= 3) groupThreePlusFrames++
            }
            if (faces.size >= 2) {
                val sorted = faces.sortedByDescending { it.normW * it.normH }
                val a = sorted[0]
                val b = sorted[1]
                val sep = abs(a.normX - b.normX)
                val sizeRatio = minOf(a.normW, b.normW) / maxOf(a.normW, b.normW).coerceAtLeast(0.001f)
                if (sep >= 0.22f && sizeRatio >= 0.40f && a.normW >= 0.05f && b.normW >= 0.05f) {
                    dualSpeakerFrames++
                } else if (sep < 0.22f && sizeRatio >= 0.50f) {
                    closeDuoUncropSafeFrames++
                }
            }
        }

        val dualRatio = dualSpeakerFrames / total
        val groupRatio = groupThreePlusFrames / total
        val facecamRatio = cornerFacecamFrames / total
        val faceRatio = anyFaceFrames / total
        val closeDuoRatio = closeDuoUncropSafeFrames / total

        // Wide landscape outputs (4:3, 16:9, 21:9) from landscape sources: never split unnecessarily unless portrait/square!
        val isWideOutput = targetAspect >= 1.25f

        return when {
            // 1. Gaming + corner webcam (on portrait/square split cam+HUD; on wide landscape keep full HUD uncut!)
            facecamRatio >= 0.32f && (motionFrameRatio >= 0.20f || contentType == VideoContentType.GAMING) ->
                if (isWideOutput) CropMode.FIT to "Geniş oranda oyun + HUD tam görünürlük"
                else CropMode.GAMING_FACECAM to "Köşe yüz kamerası + geniş oyun/ekran -> Oyun + Yüz Kamerası"

            // 2. 3+ people group entertainment/panel -> NEVER slice faces; use clean BLUR_BG full-frame!
            groupRatio >= 0.26f ->
                CropMode.BLUR_BG to "Çok kişili grup sahnesi ($groupThreePlusFrames kare) -> Tüm Kişiler Güvenli Geniş Kadraj"

            // 3. 2 well-separated speakers on vertical/square outputs -> SPLIT_SCREEN keeps both uncut!
            !isWideOutput && dualRatio >= 0.30f && (contentType == VideoContentType.PODCAST_INTERVIEW ||
                contentType == VideoContentType.ENTERTAINMENT_MULTI ||
                lowConfidenceMultiRatio >= 0.30f || dualRatio >= 0.36f) ->
                CropMode.SPLIT_SCREEN to "Çift konuşmacı algılandı -> Bölünmüş Ekran (iki yüz de kadrajda)"

            // 4. Close multi-person reaction shot where active speaker confidence is low -> safe wide BLUR_BG!
            !isWideOutput && (closeDuoRatio >= 0.32f && lowConfidenceMultiRatio >= 0.45f) ->
                CropMode.BLUR_BG to "Yakın çok kişili reaksiyon sahnesi -> Yüz kesmeden geniş kadraj"

            // 5. Clear single/alternating speaker
            faceRatio >= 0.20f ->
                CropMode.FACE_TRACK to "Ses-görüntü eşleşmeli aktif konuşmacı takibi"

            // 6. Face-free video (e.g. tutorial / screen recording / landscape scene)
            else ->
                if (isWideOutput) CropMode.FIT to "Yüzsüz geniş sahne -> Tam ekran oran korumalı yerleşim"
                else CropMode.OBJECT_TRACK to "Ana nesne ve hareket takibi"
        }
    }

    fun smoothTrack(
        samples: List<RawFrameFocus>,
        defaultX: Float = 0.5f,
        defaultY: Float = 0.44f,
        deadband: Float = 0.030f,
        smoothAlpha: Float = 0.30f,
        maxPanPerSec: Float = 0.54f,
        speakerJumpThreshold: Float = 0.30f,
        zoom: Float = 1.0f,
        cropSettings: SmartCropSettings = SmartCropSettings()
    ): List<CropKeyframe> {
        val speed = cropSettings.trackingSpeed.coerceIn(0.45f, 1.6f)
        val effDeadband = (deadband / speed).coerceIn(0.015f, 0.065f)
        val effAlpha = (smoothAlpha * speed).coerceIn(0.14f, 0.55f)
        val effMaxPan = (maxPanPerSec * speed).coerceIn(0.24f, 0.95f)
        val effZoom = zoom.coerceIn(1.0f, cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f))

        if (samples.isEmpty()) {
            return listOf(CropKeyframe(0L, defaultX.coerceIn(0f, 1f), defaultY.coerceIn(0f, 1f), effZoom, false))
        }
        val out = ArrayList<CropKeyframe>(samples.size)
        var curX = samples.first().detectedX ?: defaultX
        var curY = samples.first().detectedY ?: defaultY
        var curSecX = samples.first().secondaryX ?: 0.78f
        var curSecY = samples.first().secondaryY ?: 0.42f
        var curFaceW = samples.first().faceW
        var curFaceH = samples.first().faceH
        var prevTimeMs = samples.first().timeMs

        for ((idx, s) in samples.withIndex()) {
            val dtSec = ((s.timeMs - prevTimeMs).coerceAtLeast(1L)) / 1000f
            val targetX = (s.detectedX ?: curX).coerceIn(0f, 1f)
            val targetY = (s.detectedY ?: curY).coerceIn(0f, 1f)
            val targetSecX = (s.secondaryX ?: curSecX).coerceIn(0f, 1f)
            val targetSecY = (s.secondaryY ?: curSecY).coerceAtLeast(0f).coerceAtMost(1f)

            val isSpeakerJump = idx > 0 && s.detectedX != null && s.confidence >= 0.65f &&
                abs(targetX - curX) >= speakerJumpThreshold
            val hardCut = idx == 0 || s.isSceneCut || isSpeakerJump

            if (hardCut) {
                curX = (s.detectedX ?: defaultX).coerceIn(0f, 1f)
                curY = (s.detectedY ?: defaultY).coerceIn(0f, 1f)
                curSecX = targetSecX
                curSecY = targetSecY
                curFaceW = s.faceW
                curFaceH = s.faceH
            } else {
                val maxStep = (effMaxPan * dtSec).coerceAtLeast(0.016f)
                val dx = targetX - curX
                val dy = targetY - curY
                if (abs(dx) > effDeadband) {
                    curX = (curX + (dx * effAlpha).coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
                }
                if (abs(dy) > effDeadband * 1.45f) {
                    curY = (curY + (dy * effAlpha * 0.68f).coerceIn(-maxStep * 0.62f, maxStep * 0.62f)).coerceIn(0f, 1f)
                }
                val sdx = targetSecX - curSecX
                val sdy = targetSecY - curSecY
                if (abs(sdx) > effDeadband) {
                    curSecX = (curSecX + (sdx * effAlpha).coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
                }
                if (abs(sdy) > effDeadband * 1.45f) {
                    curSecY = (curSecY + (sdy * effAlpha * 0.68f).coerceIn(-maxStep * 0.62f, maxStep * 0.62f)).coerceIn(0f, 1f)
                }
                if (s.faceW > 0f) curFaceW = curFaceW * 0.6f + s.faceW * 0.4f
                if (s.faceH > 0f) curFaceH = curFaceH * 0.6f + s.faceH * 0.4f
            }

            out += CropKeyframe(
                timeMs = s.timeMs,
                centerX = curX,
                centerY = curY,
                zoom = effZoom,
                isSceneCut = hardCut && idx > 0,
                secondaryX = curSecX,
                secondaryY = curSecY,
                secondaryZoom = s.secondaryZoom.coerceIn(1.0f, 2.5f),
                primaryFaceW = curFaceW,
                primaryFaceH = curFaceH
            )
            prevTimeMs = s.timeMs
        }
        return out
    }

    /** Evaluates smooth interpolated focus at clip-local timeMs (snapping cleanly on scene cuts). */
    fun evaluateAt(track: List<CropKeyframe>, timeMs: Long): CropKeyframe {
        if (track.isEmpty()) return CropKeyframe(timeMs, 0.5f, 0.44f, 1.0f, false)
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
            secondaryZoom = a.secondaryZoom + (b.secondaryZoom - a.secondaryZoom) * t,
            primaryFaceW = a.primaryFaceW + (b.primaryFaceW - a.primaryFaceW) * t,
            primaryFaceH = a.primaryFaceH + (b.primaryFaceH - a.primaryFaceH) * t
        )
    }

    /**
     * V4 Uncut Face-Safe Crop Geometry:
     * Converts focus center + zoom + optional detected face box extents into a strict [targetAspect]
     * NormalizedCropRect enforcing generous head/upper-body clearance, left/right edge-slicing prevention,
     * and subtitle safe-zone headroom!
     */
    fun toNormalizedCropRect(
        srcDisplayW: Int,
        srcDisplayH: Int,
        focusX: Float,
        focusY: Float,
        zoom: Float = 1.0f,
        targetAspect: Float = TARGET_ASPECT,
        faceW: Float = 0f,
        faceH: Float = 0f,
        faceSafeMargin: Float = 0.36f
    ): NormalizedCropRect {
        if (srcDisplayW <= 0 || srcDisplayH <= 0) {
            return NormalizedCropRect(0f, 0f, 1f, 1f)
        }
        val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat()
        var safeZoom = zoom.coerceIn(1.0f, 2.5f)
        val marginFactor = faceSafeMargin.coerceIn(0.20f, 0.55f)

        val baseW: Float
        val baseH: Float
        if (srcAspect > targetAspect) {
            baseH = 1.0f
            baseW = (targetAspect / srcAspect).coerceIn(0.05f, 1.0f)
        } else {
            baseW = 1.0f
            baseH = (srcAspect / targetAspect).coerceIn(0.05f, 1.0f)
        }

        // V4 stricter uncut face/head-and-shoulder zoom cap (fixes edge slicing reported in V3!)
        if (faceW > 0.02f) {
            val neededW = (faceW * (1.0f + marginFactor * 2.4f)).coerceAtMost(baseW)
            val maxSafeZoomW = (baseW / neededW).coerceIn(1.0f, 2.5f)
            if (safeZoom > maxSafeZoomW) safeZoom = maxSafeZoomW
        }
        if (faceH > 0.02f) {
            val neededH = (faceH * (1.0f + marginFactor * 2.9f)).coerceAtMost(baseH)
            val maxSafeZoomH = (baseH / neededH).coerceIn(1.0f, 2.5f)
            if (safeZoom > maxSafeZoomH) safeZoom = maxSafeZoomH
        }

        val cropW = (baseW / safeZoom).coerceIn(0.08f, 1.0f)
        val cropH = (baseH / safeZoom).coerceIn(0.08f, 1.0f)

        var left = (focusX - cropW / 2f).coerceIn(0f, (1f - cropW).coerceAtLeast(0f))
        // Place face comfortably in upper-middle third (~38% vertical on portrait, ~42% on landscape)
        val anchorFrac = when {
            faceH > 0.02f && targetAspect < 1.0f -> 0.37f
            faceH > 0.02f -> 0.41f
            else -> 0.44f
        }
        var top = (focusY - cropH * anchorFrac).coerceIn(0f, (1f - cropH).coerceAtLeast(0f))

        // Explicit edge-safety nudge: keep full face + side margin strictly inside [left, left + cropW] & [top, top + cropH]
        if (faceW > 0.02f) {
            val padX = faceW * (0.5f + marginFactor * 0.75f)
            val reqLeft = (focusX - padX).coerceAtLeast(0f)
            val reqRight = (focusX + padX).coerceAtMost(1f)
            if (reqLeft < left) left = reqLeft
            if (reqRight > left + cropW) left = (reqRight - cropW).coerceAtLeast(0f)
            left = left.coerceIn(0f, (1f - cropW).coerceAtLeast(0f))
        }
        if (faceH > 0.02f) {
            val padTop = faceH * (0.55f + marginFactor * 0.65f)
            val padBot = faceH * (0.55f + marginFactor * 0.45f)
            val reqTop = (focusY - padTop).coerceAtLeast(0f)
            val reqBot = (focusY + padBot).coerceAtMost(1f)
            if (reqTop < top) top = reqTop
            if (reqBot > top + cropH) top = (reqBot - cropH).coerceAtLeast(0f)
            top = top.coerceIn(0f, (1f - cropH).coerceAtLeast(0f))
        }
        return NormalizedCropRect(left, top, cropW, cropH)
    }

    /**
     * Computes objective V4 framing quality metrics across a clip for ANY [targetAspect]
     * (face-in-frame %, speaker switches, excessive jumps).
     */
    fun evaluateCropQuality(
        resolvedMode: CropMode,
        track: List<CropKeyframe>,
        frameFaces: List<Pair<Long, List<DetectedFaceSample>>>,
        srcDisplayW: Int,
        srcDisplayH: Int,
        speakerSwitches: Int,
        lowConfidenceFallbacks: Int,
        analysisTimeMs: Long,
        targetAspect: Float = TARGET_ASPECT
    ): CropQualityMetrics {
        var faceFrames = 0
        var keptUncut = 0
        for ((tMs, faces) in frameFaces) {
            if (faces.isEmpty()) continue
            faceFrames++
            if (resolvedMode == CropMode.FIT || resolvedMode == CropMode.BLUR_BG) {
                keptUncut++
                continue
            }
            val kf = evaluateAt(track, tMs)
            if (resolvedMode == CropMode.SPLIT_SCREEN) {
                val halfAspect = if (targetAspect < 1.0f) {
                    targetAspect / 0.498f
                } else {
                    targetAspect * 0.498f
                }
                val topR = toNormalizedCropRect(srcDisplayW, srcDisplayH, kf.centerX, kf.centerY, kf.zoom, halfAspect)
                val botR = toNormalizedCropRect(srcDisplayW, srcDisplayH, kf.secondaryX, kf.secondaryY, kf.secondaryZoom, halfAspect)
                val topTwo = faces.sortedByDescending { it.normW * it.normH }.take(2)
                val allIn = topTwo.all { f -> isFaceInsideRect(f, topR) || isFaceInsideRect(f, botR) }
                if (allIn) keptUncut++
            } else {
                val rect = toNormalizedCropRect(
                    srcDisplayW, srcDisplayH, kf.centerX, kf.centerY, kf.zoom,
                    targetAspect = targetAspect,
                    faceW = kf.primaryFaceW, faceH = kf.primaryFaceH
                )
                val best = faces.minByOrNull { abs(it.normX - kf.centerX) }
                if (best != null && isFaceInsideRect(best, rect)) keptUncut++
            }
        }

        var excessiveJumps = 0
        for (i in 1 until track.size) {
            val prev = track[i - 1]
            val cur = track[i]
            val dist = abs(cur.centerX - prev.centerX)
            if (!cur.isSceneCut && dist > 0.22f) excessiveJumps++
        }

        val ratio = if (faceFrames > 0) keptUncut.toFloat() / faceFrames.toFloat() else 1f
        return CropQualityMetrics(
            faceInFrameRatio = ratio,
            totalFaceFrames = faceFrames,
            speakerSwitchCount = speakerSwitches,
            excessiveJumpCount = excessiveJumps,
            lowConfidenceFallbackFrames = lowConfidenceFallbacks,
            analysisTimeMs = analysisTimeMs
        )
    }

    private fun isFaceInsideRect(f: DetectedFaceSample, r: NormalizedCropRect): Boolean {
        val marginX = f.normW * 0.42f
        val marginY = f.normH * 0.42f
        return (f.normX - marginX >= r.left - 0.02f) &&
            (f.normX + marginX <= r.left + r.width + 0.02f) &&
            (f.normY - marginY >= r.top - 0.02f) &&
            (f.normY + marginY <= r.top + r.height + 0.02f)
    }

    private fun stdDev(values: List<Float>): Float {
        if (values.size < 2) return 0f
        val mean = values.average().toFloat()
        var sumSq = 0f
        for (v in values) {
            val d = v - mean
            sumSq += d * d
        }
        return sqrt((sumSq / values.size).toDouble()).toFloat()
    }
}

/**
 * V3 On-Device Smart Crop Engine:
 *  - Bundled offline ML Kit Face Detection with anonymous persistent `trackingId` (enableTracking)
 *    + lip contours (`CONTOUR_MODE_ALL`) + expression classification.
 *  - Synchronized with clip PCM audio RMS envelope so lip motion only switches speaker during real voice!
 *  - Safe multi-person / low-confidence framing fallback (SPLIT_SCREEN for duos, BLUR_BG for 3+ groups).
 *  - Adaptive sampling rate on longer clips + objective CropQualityMetrics reporting.
 */
class SmartCropEngine {

    companion object {
        private const val TAG = "SmartCropEngine"
        private const val SCENE_CUT_THRESHOLD = 0.24f
    }

    // Anonymous trackingId + lip contours + classification (100% bundled offline, zero APK bloat!)
    // Created fresh per clip plan so ML Kit enableTracking() state NEVER leaks across unrelated clips/videos!
    private fun createFaceDetector() = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .enableTracking()
            .setMinFaceSize(0.05f)
            .build()
    )

    private data class FrameObs(
        val relMs: Long,
        val faces: List<DetectedFaceSample>,
        val motionPos: Pair<Float, Float>?,
        val edgePos: Pair<Float, Float>?,
        val isSceneCut: Boolean,
        val audioRms: Float
    )

    suspend fun analyzeCropPlan(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        mode: CropMode,
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.45f,
        manualZoom: Float = 1.0f,
        sampleFps: Float = 2.5f,
        contentType: VideoContentType = VideoContentType.AUTO,
        audioRmsEnvelope: FloatArray? = null,
        audioWindowMs: Int = 250,
        targetAspect: Float = CropTrackMath.TARGET_ASPECT,
        cropSettings: SmartCropSettings = SmartCropSettings(),
        onProgress: (Float) -> Unit = {}
    ): CropPlanResult {
        val startedMs = System.currentTimeMillis()
        val durMs = (endMs - startMs).coerceAtLeast(500L)
        if (mode == CropMode.FIT || mode == CropMode.BLUR_BG) {
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = mode,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f)),
                sceneSummaryTr = mode.labelTr,
                metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs)
            )
        }
        if (mode == CropMode.MANUAL || cropSettings.lockManualFraming) {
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
                sceneSummaryTr = "Manuel kilitli odak (${(manualFocusX * 100).toInt()}%, ${(manualFocusY * 100).toInt()}%, ${String.format("%.1fx", manualZoom)})",
                metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs)
            )
        }

        // Adaptive sampling rate: crisp 2.5 fps on short clips, gentle 1.8 fps on long 60s+ clips to optimize battery/heat!
        val effectiveFps = when {
            durMs >= 55_000L -> minOf(sampleFps, 1.8f)
            durMs >= 30_000L -> minOf(sampleFps, 2.2f)
            else -> sampleFps
        }.coerceIn(1.0f, 4.0f)

        val stepMs = (1000f / effectiveFps).toLong().coerceAtLeast(250L)
        val totalSamples = ((durMs / stepMs).toInt() + 1).coerceIn(2, 150)

        val observations = ArrayList<FrameObs>(totalSamples)
        val retriever = MediaMetadataRetriever()
        val clipFaceDetector = if (mode != CropMode.OBJECT_TRACK) createFaceDetector() else null
        var prevLuma: ByteArray? = null
        var motionFrames = 0
        var srcDisplayW = 1280
        var srcDisplayH = 720

        try {
            retriever.setDataSource(sourcePath)
            val rw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val rh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            srcDisplayW = if (rot == 90 || rot == 270) rh else rw
            srcDisplayH = if (rot == 90 || rot == 270) rw else rh

            // Fast-path: when SMART_AUTO sees source and target aspect already match (e.g. 16:9 -> 16:9 or Original),
            // avoid pointless face scanning & over-cropping!
            if (mode == CropMode.SMART_AUTO) {
                val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat().coerceAtLeast(1f)
                val delta = abs(srcAspect - targetAspect) / maxOf(srcAspect, targetAspect).coerceAtLeast(0.1f)
                if (delta <= 0.14f) {
                    onProgress(1f)
                    return CropPlanResult(
                        resolvedMode = CropMode.FIT,
                        track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f)),
                        sceneSummaryTr = "Kaynak oranıyla uyumlu (${srcDisplayW}×${srcDisplayH}) -> Gereksiz kırpma yok",
                        metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs)
                    )
                }
                if (srcAspect < 0.85f && targetAspect > 1.15f) {
                    onProgress(1f)
                    return CropPlanResult(
                        resolvedMode = CropMode.BLUR_BG,
                        track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f)),
                        sceneSummaryTr = "Dikey kaynak yatay orana aktarılıyor -> Yüz kesmeden bulanık arka plan",
                        metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs)
                    )
                }
            }

            for (i in 0 until totalSamples) {
                val relMs = if (i == totalSamples - 1) durMs else (i * stepMs).coerceAtMost(durMs)
                val absMs = startMs + relMs
                val absUs = absMs * 1000L
                val rmsAtFrame = sampleAudioRms(audioRmsEnvelope, audioWindowMs, absMs)

                val bmp = extractScaledFrame(retriever, absUs, 420)
                if (bmp == null) {
                    observations += FrameObs(relMs, emptyList(), null, null, false, rmsAtFrame)
                    onProgress((i + 1f) / totalSamples * 0.9f)
                    continue
                }

                try {
                    val curLuma = downsampleLuma(bmp, 48, 27)
                    val sceneDiff = prevLuma?.let { meanAbsDiff(it, curLuma) } ?: 0f
                    val isSceneCut = prevLuma != null && sceneDiff > SCENE_CUT_THRESHOLD

                    val faces = if (clipFaceDetector != null) detectAllFaces(clipFaceDetector, bmp) else emptyList()

                    val motionPos = if (prevLuma != null && !isSceneCut) {
                        computeMotionCentroid(prevLuma, curLuma, 48, 27)
                    } else null
                    if (motionPos != null) motionFrames++
                    val edgePos = if (faces.isEmpty() && motionPos == null) {
                        computeEdgeSaliencyCentroid(curLuma, 48, 27)
                    } else null

                    observations += FrameObs(relMs, faces, motionPos, edgePos, isSceneCut, rmsAtFrame)
                    prevLuma = curLuma
                } finally {
                    bmp.recycle()
                }
                onProgress((i + 1f) / totalSamples * 0.9f)
            }
        } catch (e: Exception) {
            Log.w(TAG, "SmartCrop tracking fell back to safe wide/blur: ${e.message}")
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = if (mode == CropMode.SMART_AUTO) CropMode.BLUR_BG else mode,
                track = listOf(CropKeyframe(0L, 0.5f, 0.44f, 1.0f)),
                sceneSummaryTr = "Yerel güvenli yedek kadraj (kare tarama başarısız — AI değil)",
                metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs)
            )
        } finally {
            runCatching { clipFaceDetector?.close() }
            runCatching { retriever.release() }
        }

        val lowConfMultiRatio = estimateLowConfidenceMultiRatio(observations)
        val motionRatio = motionFrames.toFloat() / observations.size.coerceAtLeast(1)
        val (resolvedMode, summary) = if (mode == CropMode.SMART_AUTO) {
            CropTrackMath.resolveAutoLayout(
                frameFaces = observations.map { it.faces },
                motionFrameRatio = motionRatio,
                contentType = contentType,
                lowConfidenceMultiRatio = lowConfMultiRatio,
                srcDisplayW = srcDisplayW,
                srcDisplayH = srcDisplayH,
                targetAspect = targetAspect
            )
        } else {
            mode to mode.labelTr
        }

        val (samples, switches, lowConfCount) = buildRawSamplesForMode(observations, resolvedMode)
        val defaultZoom = when (resolvedMode) {
            CropMode.SPLIT_SCREEN -> 1.05f
            else -> 1.0f
        }
        val track = CropTrackMath.smoothTrack(
            samples = samples,
            defaultX = if (resolvedMode == CropMode.SPLIT_SCREEN) 0.28f else 0.5f,
            defaultY = 0.42f,
            zoom = defaultZoom,
            cropSettings = cropSettings
        )

        val metrics = CropTrackMath.evaluateCropQuality(
            resolvedMode = resolvedMode,
            track = track,
            frameFaces = observations.map { it.relMs to it.faces },
            srcDisplayW = srcDisplayW,
            srcDisplayH = srcDisplayH,
            speakerSwitches = switches,
            lowConfidenceFallbacks = lowConfCount,
            analysisTimeMs = System.currentTimeMillis() - startedMs,
            targetAspect = targetAspect
        )
        onProgress(1f)
        return CropPlanResult(resolvedMode, track, summary, metrics)
    }

    /** Convenience wrapper for callers/tests needing only the smoothed keyframe track. */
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
        sourcePath, startMs, endMs, mode, manualFocusX, manualFocusY, manualZoom, sampleFps, onProgress = onProgress
    ).track

    private fun estimateLowConfidenceMultiRatio(observations: List<FrameObs>): Float {
        val multi = observations.filter { it.faces.size >= 2 }
        if (multi.isEmpty()) return 0f
        val lipHist = mutableMapOf<Int, MutableList<Float>>()
        var curKey: Int? = null
        var pendKey: Int? = null
        var pendStreak = 0
        var lowConf = 0

        for (obs in multi) {
            val (dec, nPend, nStreak) = CropTrackMath.selectActiveSpeakerV3(
                faces = obs.faces,
                lipHistoryByTrack = lipHist,
                audioRms = obs.audioRms,
                currentTrackKey = curKey,
                pendingSwitchTrackKey = pendKey,
                pendingSwitchStreak = pendStreak
            )
            pendKey = nPend
            pendStreak = nStreak
            dec.selected?.let { curKey = CropTrackMath.trackKeyFor(it) }
            if (dec.confidence < 0.55f) lowConf++
            for (f in obs.faces) {
                val k = CropTrackMath.trackKeyFor(f)
                val list = lipHist.getOrPut(k) { mutableListOf() }
                list += f.lipApertureNorm
                if (list.size > 6) list.removeAt(0)
            }
        }
        return lowConf.toFloat() / multi.size.toFloat()
    }

    private fun buildRawSamplesForMode(
        observations: List<FrameObs>,
        resolvedMode: CropMode
    ): Triple<List<RawFrameFocus>, Int, Int> {
        val out = ArrayList<RawFrameFocus>(observations.size)
        val lipHist = mutableMapOf<Int, MutableList<Float>>()
        var curTrackKey: Int? = null
        var pendTrackKey: Int? = null
        var pendStreak = 0
        var switches = 0
        var lowConfFrames = 0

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
                        secondaryZoom = 1.06f
                    )
                }

                CropMode.GAMING_FACECAM -> {
                    // Secondary = corner webcam (top pane); Primary = gameplay center/motion (bottom HUD-safe pane)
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
                        secondaryZoom = 1.55f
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

                CropMode.BLUR_BG, CropMode.FIT -> {
                    out += RawFrameFocus(obs.relMs, 0.5f, 0.5f, 1f, false)
                }

                else -> {
                    // FACE_TRACK with V3 audio-visual synchronized active-speaker tracking + persistent trackingId!
                    if (obs.isSceneCut) {
                        curTrackKey = null
                        pendTrackKey = null
                        pendStreak = 0
                    }
                    val (decision, nextPendKey, nextPendStreak) = CropTrackMath.selectActiveSpeakerV3(
                        faces = obs.faces,
                        lipHistoryByTrack = lipHist,
                        audioRms = obs.audioRms,
                        currentTrackKey = curTrackKey,
                        pendingSwitchTrackKey = pendTrackKey,
                        pendingSwitchStreak = pendStreak
                    )
                    pendTrackKey = nextPendKey
                    pendStreak = nextPendStreak
                    if (decision.switchedFromPrevious) switches++
                    if (decision.selected != null && decision.confidence < 0.55f) lowConfFrames++

                    for (f in obs.faces) {
                        val k = CropTrackMath.trackKeyFor(f)
                        val list = lipHist.getOrPut(k) { mutableListOf() }
                        list += f.lipApertureNorm
                        if (list.size > 6) list.removeAt(0)
                    }

                    val active = decision.selected
                    if (active != null) {
                        curTrackKey = CropTrackMath.trackKeyFor(active)
                        out += RawFrameFocus(
                            timeMs = obs.relMs,
                            detectedX = active.normX,
                            detectedY = active.normY,
                            confidence = decision.confidence,
                            isSceneCut = obs.isSceneCut,
                            faceW = active.normW,
                            faceH = active.normH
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
        return Triple(out, switches, lowConfFrames)
    }

    private fun sampleAudioRms(envelope: FloatArray?, windowMs: Int, absMs: Long): Float {
        if (envelope == null || envelope.isEmpty() || windowMs <= 0) return 0.50f
        val idx = (absMs / windowMs).toInt().coerceIn(0, envelope.lastIndex)
        // Take max over ±1 window (750ms) so lip-audio sync tolerates slight codec latency
        val lo = (idx - 1).coerceAtLeast(0)
        val hi = (idx + 1).coerceAtMost(envelope.lastIndex)
        var best = 0f
        for (i in lo..hi) if (envelope[i] > best) best = envelope[i]
        return best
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

    private suspend fun detectAllFaces(
        detector: com.google.mlkit.vision.face.FaceDetector,
        bmp: Bitmap
    ): List<DetectedFaceSample> {
        return try {
            val faces = detector.process(InputImage.fromBitmap(bmp, 0)).await()
            if (faces.isEmpty()) return emptyList()
            val w = bmp.width.toFloat().coerceAtLeast(1f)
            val h = bmp.height.toFloat().coerceAtLeast(1f)

            faces.mapNotNull { face ->
                val box = face.boundingBox
                val normW = box.width() / w
                val normH = box.height() / h
                if (normW < 0.04f || normH < 0.04f) return@mapNotNull null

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
                    lipApertureNorm = lipApertureNorm,
                    trackingId = face.trackingId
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
        // Per-clip FaceDetector instances are closed in analyzeCropPlan's finally block.
    }
}

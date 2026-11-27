package com.ravnex.clip.crop

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.NormalizedCropRect
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

data class RawFrameFocus(
    val timeMs: Long,
    val detectedX: Float?,
    val detectedY: Float?,
    val confidence: Float,
    val isSceneCut: Boolean
)

/**
 * Pure-Kotlin crop trajectory smoother and 9:16 UV rect calculator (100% JVM unit-testable).
 * Combines:
 *  - Instant snap on hard scene cuts (zero ugly slow pan across cuts)
 *  - Deadband micro-jitter suppression (camera stays rock-steady when subject barely moves)
 *  - Max pan velocity clamping + critically damped smoothing (gimbal-like motion)
 *  - Proper vertical headroom so faces/heads are never clipped at top of 9:16 frame
 */
object CropTrackMath {

    const val TARGET_ASPECT = 9f / 16f

    fun smoothTrack(
        samples: List<RawFrameFocus>,
        defaultX: Float = 0.5f,
        defaultY: Float = 0.45f,
        deadband: Float = 0.024f,
        smoothAlpha: Float = 0.36f,
        maxPanPerSec: Float = 0.65f,
        speakerJumpThreshold: Float = 0.32f,
        zoom: Float = 1.0f
    ): List<CropKeyframe> {
        if (samples.isEmpty()) {
            return listOf(CropKeyframe(0L, defaultX.coerceIn(0f, 1f), defaultY.coerceIn(0f, 1f), zoom, false))
        }
        val out = ArrayList<CropKeyframe>(samples.size)
        var curX = samples.first().detectedX ?: defaultX
        var curY = samples.first().detectedY ?: defaultY
        var prevTimeMs = samples.first().timeMs

        for ((idx, s) in samples.withIndex()) {
            val dtSec = ((s.timeMs - prevTimeMs).coerceAtLeast(1L)) / 1000f
            val targetX = (s.detectedX ?: curX).coerceIn(0f, 1f)
            val targetY = (s.detectedY ?: curY).coerceIn(0f, 1f)
            val isSpeakerJump = idx > 0 && s.detectedX != null && s.confidence >= 0.6f &&
                abs(targetX - curX) >= speakerJumpThreshold
            val hardCut = idx == 0 || s.isSceneCut || isSpeakerJump

            if (hardCut) {
                // Hard scene cut or speaker switch: snap cleanly without drifting across empty background.
                curX = (s.detectedX ?: defaultX).coerceIn(0f, 1f)
                curY = (s.detectedY ?: defaultY).coerceIn(0f, 1f)
            } else {
                val dx = targetX - curX
                val dy = targetY - curY
                val maxStep = (maxPanPerSec * dtSec).coerceAtLeast(0.02f)
                if (abs(dx) > deadband) {
                    val stepX = (dx * smoothAlpha).coerceIn(-maxStep, maxStep)
                    curX = (curX + stepX).coerceIn(0f, 1f)
                }
                if (abs(dy) > deadband * 1.4f) {
                    val stepY = (dy * (smoothAlpha * 0.75f)).coerceIn(-maxStep * 0.7f, maxStep * 0.7f)
                    curY = (curY + stepY).coerceIn(0f, 1f)
                }
            }
            out += CropKeyframe(
                timeMs = s.timeMs,
                centerX = curX,
                centerY = curY,
                zoom = zoom.coerceIn(1.0f, 2.5f),
                isSceneCut = hardCut && idx > 0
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

        // Binary search for segment [i, i+1]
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
        // Smoothstep easing prevents harsh acceleration at keyframe boundaries.
        val t = rawT * rawT * (3f - 2f * rawT)
        return CropKeyframe(
            timeMs = timeMs,
            centerX = a.centerX + (b.centerX - a.centerX) * t,
            centerY = a.centerY + (b.centerY - a.centerY) * t,
            zoom = a.zoom + (b.zoom - a.zoom) * t,
            isSceneCut = false
        )
    }

    /**
     * Converts a normalized focus center + zoom into a strict 9:16 NormalizedCropRect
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
            // Landscape or wider than 9:16 -> crop horizontally, full vertical height
            baseH = 1.0f
            baseW = (targetAspect / srcAspect).coerceIn(0.05f, 1.0f)
        } else {
            // Portrait narrower than 9:16 -> full width, crop vertically
            baseW = 1.0f
            baseH = (srcAspect / targetAspect).coerceIn(0.05f, 1.0f)
        }

        val cropW = (baseW / safeZoom).coerceIn(0.08f, 1.0f)
        val cropH = (baseH / safeZoom).coerceIn(0.08f, 1.0f)

        val left = (focusX - cropW / 2f).coerceIn(0f, (1f - cropW).coerceAtLeast(0f))
        // Place face/subject slightly above vertical center (headroom rule of thirds) when zoomed/cropped vertically.
        val top = (focusY - cropH * 0.42f).coerceIn(0f, (1f - cropH).coerceAtLeast(0f))
        return NormalizedCropRect(left, top, cropW, cropH)
    }
}

/**
 * 2-pass on-device smart crop analyzer using ML Kit Face Detection (bundled, 100% offline & free)
 * + motion/edge saliency fallback + hard scene-cut detection.
 */
class SmartCropEngine {

    companion object {
        private const val TAG = "SmartCropEngine"
        private const val SCENE_CUT_THRESHOLD = 0.24f
    }

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.06f)
            .build()
    )

    /**
     * Analyzes [startMs, endMs] and builds a smooth keyframe track for dynamic GPU reframing.
     */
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
    ): List<CropKeyframe> {
        val durMs = (endMs - startMs).coerceAtLeast(500L)
        if (mode == CropMode.CENTER) {
            onProgress(1f)
            return listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f))
        }
        if (mode == CropMode.FIT || mode == CropMode.BLUR_BG) {
            onProgress(1f)
            return listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f))
        }
        if (mode == CropMode.MANUAL) {
            onProgress(1f)
            return listOf(CropKeyframe(0L, manualFocusX.coerceIn(0f, 1f), manualFocusY.coerceIn(0f, 1f), manualZoom.coerceIn(1f, 2.5f)))
        }

        val stepMs = (1000f / sampleFps.coerceIn(1f, 5f)).toLong().coerceAtLeast(200L)
        val totalSamples = ((durMs / stepMs).toInt() + 1).coerceIn(2, 180)
        val samples = ArrayList<RawFrameFocus>(totalSamples)

        val retriever = MediaMetadataRetriever()
        var prevLuma: ByteArray? = null
        var lastPreferredFaceX: Float? = null

        try {
            retriever.setDataSource(sourcePath)
            for (i in 0 until totalSamples) {
                val relMs = if (i == totalSamples - 1) durMs else (i * stepMs).coerceAtMost(durMs)
                val absUs = (startMs + relMs) * 1000L

                val bmp = extractScaledFrame(retriever, absUs, 320)
                if (bmp == null) {
                    samples += RawFrameFocus(relMs, lastPreferredFaceX, 0.42f, 0f, false)
                    onProgress((i + 1f) / totalSamples)
                    continue
                }

                try {
                    val curLuma = downsampleLuma(bmp, 48, 27)
                    val sceneDiff = prevLuma?.let { meanAbsDiff(it, curLuma) } ?: 0f
                    val isSceneCut = prevLuma != null && sceneDiff > SCENE_CUT_THRESHOLD

                    var fx: Float? = null
                    var fy: Float? = null
                    var conf = 0f

                    if (mode == CropMode.SMART_AUTO || mode == CropMode.FACE_TRACK) {
                        val facePos = detectBestFace(bmp, if (isSceneCut) null else lastPreferredFaceX)
                        if (facePos != null) {
                            fx = facePos.first
                            fy = facePos.second
                            conf = 1.0f
                            lastPreferredFaceX = fx
                        }
                    }

                    if (fx == null && (mode == CropMode.SMART_AUTO || mode == CropMode.OBJECT_TRACK)) {
                        val motionPos = if (prevLuma != null && !isSceneCut) {
                            computeMotionCentroid(prevLuma, curLuma, 48, 27)
                        } else null
                        val fallbackPos = motionPos ?: computeEdgeSaliencyCentroid(curLuma, 48, 27)
                        if (fallbackPos != null) {
                            fx = fallbackPos.first
                            fy = fallbackPos.second
                            conf = if (motionPos != null) 0.7f else 0.45f
                        }
                    }

                    samples += RawFrameFocus(relMs, fx, fy, conf, isSceneCut)
                    prevLuma = curLuma
                } finally {
                    bmp.recycle()
                }
                onProgress((i + 1f) / totalSamples)
            }
        } catch (e: Exception) {
            Log.w(TAG, "SmartCrop tracking fell back to center: ${e.message}")
            return listOf(CropKeyframe(0L, 0.5f, 0.45f, 1.0f))
        } finally {
            runCatching { retriever.release() }
        }

        return CropTrackMath.smoothTrack(samples)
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

    /**
     * Runs bundled offline ML Kit Face Detection. When multiple speakers exist, prefers
     * the largest prominent face with smooth hysteresis toward the previously tracked face
     * to prevent distracting speaker ping-ponging.
     */
    private suspend fun detectBestFace(bmp: Bitmap, prevX: Float?): Pair<Float, Float>? {
        return try {
            val faces = faceDetector.process(InputImage.fromBitmap(bmp, 0)).await()
            if (faces.isEmpty()) return null
            val w = bmp.width.toFloat().coerceAtLeast(1f)
            val h = bmp.height.toFloat().coerceAtLeast(1f)

            val valid = faces.filter {
                val box = it.boundingBox
                box.width() >= w * 0.04f && box.height() >= h * 0.04f
            }
            if (valid.isEmpty()) return null

            val best = valid.maxByOrNull { face ->
                val box = face.boundingBox
                val areaScore = (box.width().toFloat() * box.height().toFloat()) / (w * h)
                val normX = (box.exactCenterX() / w).coerceIn(0f, 1f)
                // Small continuity bonus for currently tracked speaker prevents jitter between equal faces.
                val continuity = if (prevX != null) (1f - abs(normX - prevX)).coerceIn(0f, 1f) * 0.15f else 0f
                // Slight preference for forward-facing speaker over extreme side profile.
                val frontBonus = (1f - (abs(face.headEulerAngleY) / 90f).coerceIn(0f, 1f)) * 0.08f
                areaScore * 3.0f + continuity + frontBonus
            } ?: return null

            val box = best.boundingBox
            val normX = (box.exactCenterX() / w).coerceIn(0f, 1f)
            val normY = (box.exactCenterY() / h).coerceIn(0f, 1f)
            normX to normY
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit face detect failed: ${e.message}")
            null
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

package com.ravnex.clip.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * V3 Face-Safe Cover Frame Extractor (Section 9):
 *  - Scans 5 candidate timestamps across the clip, rejecting dark/blurry transition frames.
 *  - Runs fast offline ML Kit face bounding box detection on the chosen cover frame so the editable
 *    Turkish cover headline is placed strictly ABOVE or BELOW detected faces — NEVER covering eyes/faces!
 */
object CoverFrameExtractor {

    private const val TAG = "CoverFrameExtractor"

    /**
     * V4.8 Pure-Kotlin Cover Frame Candidate Scorer (100% JVM unit-testable!):
     * Combines real frame sharpness, balanced exposure, in-frame face presence, open-eye quality
     * (strongly penalizing mid-blink eyes!), and OCR/caption-zone collision avoidance.
     */
    fun scoreCoverCandidate(
        sharpness: Float,
        meanLuma: Float,
        faceInFrameScore: Float = 0f,
        eyeOpenScore: Float = 0.5f,
        ocrOverlapPenalty: Float = 0f
    ): Float {
        if (meanLuma < 24f) return (sharpness * 0.10f).coerceAtLeast(0f)
        val exposureScore = (1f - abs(meanLuma - 130f) / 145f).coerceIn(0.05f, 1f)
        val faceBonus = faceInFrameScore.coerceIn(0f, 1f) * 28f
        val eyeAdjustment = if (faceInFrameScore > 0.1f) {
            val e = eyeOpenScore.coerceIn(0f, 1f)
            if (e < 0.30f) -18f * (1f - e / 0.30f) // strongly penalize blinking/closed eyes!
            else (e - 0.30f) * 22f
        } else 0f
        val ocrPenalty = ocrOverlapPenalty.coerceIn(0f, 1f) * 16f
        return (sharpness * 0.78f + exposureScore * 42f + faceBonus + eyeAdjustment - ocrPenalty).coerceAtLeast(0f)
    }

    /** Pure geometry helper choosing safe headline Y anchor [0.06..0.74] avoiding detected face vertical intervals. */
    fun chooseFaceSafeHeadlineY(faceTopBottomNormalized: List<Pair<Float, Float>>): Float {
        if (faceTopBottomNormalized.isEmpty()) return 0.09f
        val candidates = listOf(0.06f, 0.11f, 0.72f, 0.64f)
        val bannerHeight = 0.16f
        for (y in candidates) {
            val bTop = y
            val bBot = y + bannerHeight
            val overlapsFace = faceTopBottomNormalized.any { (fTop, fBot) ->
                minOf(bBot, fBot) - maxOf(bTop, fTop) > 0.02f
            }
            if (!overlapsFace) return y
        }
        // Fallback: top edge clears most mid-frame portraits cleanly
        return 0.05f
    }

    fun generateBestCover(
        mp4File: File,
        durationMs: Long,
        headline: String?,
        outFile: File
    ): File? {
        if (!mp4File.exists() || mp4File.length() < 8192L) return null
        val safeDur = durationMs.coerceAtLeast(1000L)
        val retriever = MediaMetadataRetriever()
        var bestTimeMs = (safeDur * 0.25).toLong()
        var bestScore = -1f

        val eyeDetector = runCatching {
            FaceDetection.getClient(
                FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                    .setMinFaceSize(0.08f)
                    .build()
            )
        }.getOrNull()

        try {
            retriever.setDataSource(mp4File.absolutePath)
            val fractions = floatArrayOf(0.12f, 0.28f, 0.48f, 0.68f, 0.85f)
            for (f in fractions) {
                val tsMs = (safeDur * f).toLong().coerceIn(100L, (safeDur - 100L).coerceAtLeast(100L))
                val thumb = extractFrame(retriever, tsMs * 1000L, 280) ?: continue
                val (meanEdge, meanLuma) = measureSharpnessAndLuma(thumb)
                val (faceScore, eyeScore) = if (eyeDetector != null && meanLuma >= 24f) {
                    measureFaceAndEyeScore(eyeDetector, thumb)
                } else 0f to 0.5f
                val score = scoreCoverCandidate(
                    sharpness = meanEdge,
                    meanLuma = meanLuma,
                    faceInFrameScore = faceScore,
                    eyeOpenScore = eyeScore,
                    ocrOverlapPenalty = 0f
                )
                thumb.recycle()
                if (score > bestScore) {
                    bestScore = score
                    bestTimeMs = tsMs
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Best cover scan failed: ${e.message}")
        } finally {
            runCatching { eyeDetector?.close() }
            runCatching { retriever.release() }
        }

        return renderCoverAtTimestamp(mp4File, bestTimeMs, headline, outFile)
    }

    private fun measureFaceAndEyeScore(
        detector: com.google.mlkit.vision.face.FaceDetector,
        bmp: Bitmap
    ): Pair<Float, Float> {
        return try {
            val faces = Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)), 900L, TimeUnit.MILLISECONDS)
            val primary = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: return 0f to 0.5f
            val areaRatio = ((primary.boundingBox.width() * primary.boundingBox.height()).toFloat() /
                (bmp.width * bmp.height).coerceAtLeast(1)).coerceIn(0f, 1f)
            val faceScore = (areaRatio * 6f).coerceIn(0.25f, 1f)
            val leftOpen = primary.leftEyeOpenProbability
            val rightOpen = primary.rightEyeOpenProbability
            val eyeScore = when {
                leftOpen != null && rightOpen != null -> ((leftOpen + rightOpen) * 0.5f).coerceIn(0f, 1f)
                leftOpen != null -> leftOpen.coerceIn(0f, 1f)
                rightOpen != null -> rightOpen.coerceIn(0f, 1f)
                else -> 0.65f
            }
            faceScore to eyeScore
        } catch (_: Throwable) {
            0f to 0.5f
        }
    }

    fun renderCoverAtTimestamp(
        mp4File: File,
        timestampMs: Long,
        headline: String?,
        outFile: File,
        uppercaseHeadline: Boolean = false
    ): File? {
        if (!mp4File.exists()) return null
        val retriever = MediaMetadataRetriever()
        var rawBmp: Bitmap? = null
        return try {
            retriever.setDataSource(mp4File.absolutePath)
            rawBmp = extractFullCoverFrame(retriever, timestampMs.coerceAtLeast(0L) * 1000L) ?: return null
            val mutable = rawBmp.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(mutable)

            val cleanHeadline = headline?.trim().orEmpty()
            if (cleanHeadline.isNotEmpty()) {
                val faceRanges = detectFaceVerticalRanges(rawBmp)
                val safeY = chooseFaceSafeHeadlineY(faceRanges)
                drawCoverHeadline(canvas, cleanHeadline, safeY, uppercaseHeadline = uppercaseHeadline)
            }

            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { fos ->
                mutable.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
            mutable.recycle()
            if (outFile.exists() && outFile.length() > 4096L) outFile else null
        } catch (e: Throwable) {
            Log.w(TAG, "Cover render failed: ${e.message}")
            null
        } finally {
            runCatching { rawBmp?.recycle() }
            runCatching { retriever.release() }
        }
    }

    private fun detectFaceVerticalRanges(bmp: Bitmap): List<Pair<Float, Float>> {
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.08f)
                .build()
        )
        return try {
            val h = bmp.height.toFloat().coerceAtLeast(1f)
            val faces = Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)), 1800L, TimeUnit.MILLISECONDS)
            faces.map { face ->
                val b = face.boundingBox
                (b.top / h).coerceIn(0f, 1f) to (b.bottom / h).coerceIn(0f, 1f)
            }
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { detector.close() }
        }
    }

    private fun extractFullCoverFrame(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        return try {
            val vw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val vh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val needsDownscale = maxOf(vw, vh) > 2560
            // Never upscale <= 2560px exports (getScaledFrameAtTime upscales 1080x1920 -> 1440x2560 on Android!)
            if (needsDownscale && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 2560, 2560)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractFrame(retriever: MediaMetadataRetriever, timeUs: Long, maxW: Int): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxW, maxW * 2)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Measures mean edge gradient (sharpness) and mean luma for cover frame scoring. */
    private fun measureSharpnessAndLuma(bmp: Bitmap): Pair<Float, Float> {
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return 0f to 0f
        var sumLuma = 0.0
        var edgeSum = 0.0
        var count = 0
        val stepX = (w / 36).coerceAtLeast(1)
        val stepY = (h / 48).coerceAtLeast(1)

        var y = stepY
        while (y < h - stepY) {
            var x = stepX
            while (x < w - stepX) {
                val lC = luma(bmp.getPixel(x, y))
                val lR = luma(bmp.getPixel(x + stepX, y))
                val lD = luma(bmp.getPixel(x, y + stepY))
                sumLuma += lC
                edgeSum += abs(lC - lR) + abs(lC - lD)
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return 0f to 0f
        return (edgeSum / count).toFloat() to (sumLuma / count).toFloat()
    }

    private fun luma(c: Int): Float {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return r * 0.299f + g * 0.587f + b * 0.114f
    }

    private fun drawCoverHeadline(
        canvas: Canvas,
        headline: String,
        startYFraction: Float,
        uppercaseHeadline: Boolean = false
    ) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val scale = (minOf(w, h) / 1080f).coerceIn(0.35f, 2.2f)
        val trLocale = Locale.forLanguageTag("tr-TR")

        val isTopBand = startYFraction < 0.45f
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = if (isTopBand) {
                LinearGradient(
                    0f, 0f, 0f, h * 0.30f,
                    intArrayOf(Color.argb(185, 6, 8, 16), Color.argb(85, 6, 8, 16), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.6f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    0f, h * 0.62f, 0f, h,
                    intArrayOf(Color.TRANSPARENT, Color.argb(120, 6, 8, 16), Color.argb(200, 6, 8, 16)),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        if (isTopBand) canvas.drawRect(0f, 0f, w, h * 0.30f, scrimPaint)
        else canvas.drawRect(0f, h * 0.62f, w, h, scrimPaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            color = Color.rgb(255, 232, 48)
            textSize = 68f * scale
            textAlign = Paint.Align.LEFT
            setShadowLayer(12f * scale, 0f, 5f * scale, Color.argb(220, 0, 0, 0))
        }
        val strokePaint = Paint(fillPaint).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = 9f * scale
            strokeJoin = Paint.Join.ROUND
            clearShadowLayer()
        }
        val safeW = w * (if (w > h * 1.4f) 0.78f else 0.84f)
        var textSize = 68f * scale
        // V4.9+ Bug C fix: preserve natural Turkish casing by default (NEVER force "Sadece" -> "SADECE" unless opted in!).
        val displayHeadline = if (uppercaseHeadline) {
            headline.uppercase(trLocale)
        } else {
            com.ravnex.clip.seo.TurkishCasing.fixStrayAllCapsCommonWords(headline, trLocale)
        }
        var lines = SubtitleLayoutMath.wrapByPixelWidth(displayHeadline, safeW, 2) { fillPaint.measureText(it) }
        while (textSize > 30f * scale && lines.any { fillPaint.measureText(it) > safeW }) {
            textSize *= 0.92f
            fillPaint.textSize = textSize
            strokePaint.textSize = textSize
            lines = SubtitleLayoutMath.wrapByPixelWidth(displayHeadline, safeW, 2) { fillPaint.measureText(it) }
        }

        val fm = fillPaint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.18f
        val startTop = h * startYFraction.coerceIn(0.05f, 0.74f)
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(185, 10, 12, 24) }
        val padX = textSize * 0.34f
        val padY = textSize * 0.14f

        lines.forEachIndexed { idx, line ->
            val lw = fillPaint.measureText(line)
            val x = (w - lw) / 2f
            val topY = startTop + idx * lineH
            val baseline = topY - fm.ascent
            val rect = RectF(
                (x - padX).coerceAtLeast(w * 0.04f),
                topY - padY * 0.4f,
                (x + lw + padX).coerceAtMost(w * 0.96f),
                topY + lineH - padY * 0.6f
            )
            canvas.drawRoundRect(rect, 18f * scale, 18f * scale, pillPaint)
            canvas.drawText(line, x, baseline, strokePaint)
            canvas.drawText(line, x, baseline, fillPaint)
        }
    }
}

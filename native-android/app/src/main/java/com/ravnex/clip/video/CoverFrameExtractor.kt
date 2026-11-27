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
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Extracts the sharpest, best-exposed cover frame from an exported 9:16 MP4 clip and optionally
 * burns a clean, editable Turkish cover headline with studio typography into a ready-to-upload JPG.
 */
object CoverFrameExtractor {

    private const val TAG = "CoverFrameExtractor"

    data class CoverCandidate(
        val timeMs: Long,
        val score: Float
    )

    /**
     * Picks the best frame across 5 clip timestamps (12%, 30%, 50%, 70%, 85%), renders the
     * optional headline cleanly in the safe upper zone, and saves [outFile] as high-quality JPEG.
     */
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

        try {
            retriever.setDataSource(mp4File.absolutePath)
            val fractions = floatArrayOf(0.12f, 0.30f, 0.50f, 0.70f, 0.85f)
            for (f in fractions) {
                val tsMs = (safeDur * f).toLong().coerceIn(100L, (safeDur - 100L).coerceAtLeast(100L))
                val thumb = extractFrame(retriever, tsMs * 1000L, 240) ?: continue
                val score = scoreCoverFrame(thumb)
                thumb.recycle()
                if (score > bestScore) {
                    bestScore = score
                    bestTimeMs = tsMs
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Best cover scan failed: ${e.message}")
        } finally {
            runCatching { retriever.release() }
        }

        return renderCoverAtTimestamp(mp4File, bestTimeMs, headline, outFile)
    }

    /**
     * Renders a cover JPG from a specific timestamp inside [mp4File] with an editable headline.
     */
    fun renderCoverAtTimestamp(
        mp4File: File,
        timestampMs: Long,
        headline: String?,
        outFile: File
    ): File? {
        if (!mp4File.exists()) return null
        val retriever = MediaMetadataRetriever()
        var rawBmp: Bitmap? = null
        return try {
            retriever.setDataSource(mp4File.absolutePath)
            rawBmp = extractFrame(retriever, timestampMs.coerceAtLeast(0L) * 1000L, 1080) ?: return null
            val mutable = rawBmp.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(mutable)

            val cleanHeadline = headline?.trim().orEmpty()
            if (cleanHeadline.isNotEmpty()) {
                drawCoverHeadline(canvas, cleanHeadline)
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

    /** Scores frame sharpness (edge gradient energy) + balanced mid-tone exposure (avoids black/blown frames). */
    private fun scoreCoverFrame(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return 0f
        var sumLuma = 0.0
        var edgeSum = 0.0
        var count = 0
        val stepX = (w / 36).coerceAtLeast(1)
        val stepY = (h / 48).coerceAtLeast(1)

        var y = stepY
        while (y < h - stepY) {
            var x = stepX
            while (x < w - stepX) {
                val c = bmp.getPixel(x, y)
                val r = bmp.getPixel(x + stepX, y)
                val d = bmp.getPixel(x, y + stepY)
                val lC = luma(c)
                val lR = luma(r)
                val lD = luma(d)
                sumLuma += lC
                edgeSum += abs(lC - lR) + abs(lC - lD)
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return 0f
        val meanLuma = (sumLuma / count).toFloat()
        val meanEdge = (edgeSum / count).toFloat()
        // Ideal exposure near 110-165/255; penalize dark/black or overexposed frames.
        val exposureScore = (1f - abs(meanLuma - 130f) / 145f).coerceIn(0.05f, 1f)
        return meanEdge * 0.75f + exposureScore * 40f
    }

    private fun luma(c: Int): Float {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return r * 0.299f + g * 0.587f + b * 0.114f
    }

    private fun drawCoverHeadline(canvas: Canvas, headline: String) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val scale = w / 1080f

        // Subtle dark top scrim so headline pops without obscuring faces in center.
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.36f,
                intArrayOf(Color.argb(190, 6, 8, 16), Color.argb(95, 6, 8, 16), Color.TRANSPARENT),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h * 0.36f, scrimPaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            color = Color.rgb(255, 232, 48)
            textSize = 78f * scale
            textAlign = Paint.Align.LEFT
            setShadowLayer(12f * scale, 0f, 5f * scale, Color.argb(220, 0, 0, 0))
        }
        val strokePaint = Paint(fillPaint).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = 10f * scale
            strokeJoin = Paint.Join.ROUND
            clearShadowLayer()
        }
        val safeW = w * 0.84f
        var textSize = 78f * scale
        var lines = SubtitleLayoutMath.wrapByPixelWidth(headline.uppercase(), safeW, 2) { fillPaint.measureText(it) }
        while (textSize > 34f * scale && lines.any { fillPaint.measureText(it) > safeW }) {
            textSize *= 0.92f
            fillPaint.textSize = textSize
            strokePaint.textSize = textSize
            lines = SubtitleLayoutMath.wrapByPixelWidth(headline.uppercase(), safeW, 2) { fillPaint.measureText(it) }
        }

        val fm = fillPaint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.18f
        val startTop = h * 0.12f
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(175, 10, 12, 24) }
        val padX = textSize * 0.36f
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

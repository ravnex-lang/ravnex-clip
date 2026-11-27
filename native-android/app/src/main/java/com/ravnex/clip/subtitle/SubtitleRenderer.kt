package com.ravnex.clip.subtitle

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.ravnex.clip.model.SubtitleAnimation
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TranslationDisplayMode
import kotlin.math.abs

data class MeasuredSubtitleLine(
    val text: String,
    val words: List<String>,
    val x: Float,
    val baselineY: Float,
    val topY: Float,
    val lineWidth: Float,
    val lineHeight: Float,
    val isSecondaryTranslation: Boolean = false
)

/**
 * Pure layout geometry calculator (Android Paint-free core so pixel-width wrapping and
 * independent per-line centering are 100% JVM unit-testable).
 *
 * V2 Upgrades:
 *  - Wraps by REAL measured pixel width against safeWidth (never early character-count wrapping!).
 *  - Optimal balanced 2-line split minimizing |width(line1) - width(line2)| so captions look studio-grade.
 *  - Default max 2 lines (configurable 1..3).
 *  - EVERY SINGLE LINE is centered independently using its OWN measured width:
 *        x_i = (canvasWidth - width_i) / 2f + horizontalOffsetPx
 *    Zero StaticLayout / DynamicLayout drift!
 */
object SubtitleLayoutMath {

    /**
     * Wraps [text] using exact measured pixel widths up to [maxPixelWidth] and [maxLines].
     * Never splits a word in half. When 2 lines are required, picks the split point that balances
     * both lines visually while maximizing use of the horizontal safe area.
     */
    fun wrapByPixelWidth(
        text: String,
        maxPixelWidth: Float,
        maxLines: Int = 2,
        measureWidth: (String) -> Float
    ): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        if (words.size == 1 || maxLines <= 1) return listOf(cleaned)

        // Fits comfortably on 1 single line -> NEVER break early!
        if (measureWidth(cleaned) <= maxPixelWidth) return listOf(cleaned)

        // V3 Anti-Orphan Balanced 2-Line Split: minimizes |w1 - w2| AND heavily penalizes leaving
        // a lone single short word stranded on line 2 (or line 1)!
        var bestSplitIdx = -1
        var bestCost = Float.MAX_VALUE
        for (i in 1 until words.size) {
            val l1Words = words.subList(0, i)
            val l2Words = words.subList(i, words.size)
            val l1 = l1Words.joinToString(" ")
            val l2 = l2Words.joinToString(" ")
            val w1 = measureWidth(l1)
            val w2 = measureWidth(l2)
            if (w1 <= maxPixelWidth && w2 <= maxPixelWidth) {
                val balanceDiff = abs(w1 - w2)
                // Heavy penalty if splitting leaves a lone 1-word orphan on line 2 when >= 3 words exist
                val orphanPenalty = when {
                    words.size >= 3 && l2Words.size == 1 -> maxPixelWidth * 0.65f
                    words.size >= 3 && l1Words.size == 1 -> maxPixelWidth * 0.45f
                    else -> 0f
                }
                val cost = balanceDiff + orphanPenalty
                if (cost < bestCost) {
                    bestCost = cost
                    bestSplitIdx = i
                }
            }
        }
        if (bestSplitIdx > 0) {
            return listOf(
                words.subList(0, bestSplitIdx).joinToString(" "),
                words.subList(bestSplitIdx, words.size).joinToString(" ")
            )
        }

        // Greedy pixel wrap up to maxLines (caller will shrink font size if still overflowing).
        val lines = mutableListOf<String>()
        val cur = StringBuilder()
        for (w in words) {
            val candidate = if (cur.isEmpty()) w else "$cur $w"
            if (cur.isNotEmpty() && measureWidth(candidate) > maxPixelWidth) {
                lines += cur.toString()
                cur.clear()
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(w)
        }
        if (cur.isNotEmpty()) lines += cur.toString()

        // If user capped maxLines (e.g. 2) and greedy produced more, merge tail evenly into maxLines
        // so caller's font-size auto-fit shrinks smoothly to fit cleanly inside maxLines!
        if (lines.size > maxLines) {
            return rebalanceWordCount(words, maxLines)
        }
        return lines
    }

    private fun rebalanceWordCount(words: List<String>, lineCount: Int): List<String> {
        val target = lineCount.coerceIn(1, words.size)
        val out = mutableListOf<String>()
        val totalChars = words.sumOf { it.length + 1 }
        val targetPerLine = (totalChars.toFloat() / target).coerceAtLeast(6f)
        var idx = 0
        for (l in 0 until target) {
            val sb = StringBuilder()
            val remainingLines = target - l
            while (idx < words.size) {
                val wordsLeftAfter = words.size - idx - 1
                if (remainingLines > 1 && sb.isNotEmpty() && sb.length >= targetPerLine && wordsLeftAfter >= remainingLines - 1) {
                    break
                }
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(words[idx])
                idx++
            }
            if (sb.isNotEmpty()) out += sb.toString()
        }
        return out
    }

    /** Backwards-compatible character-based wrapper kept for legacy callers & unit tests. */
    fun wrapBalanced(text: String, maxCharsPerLine: Int): List<String> =
        wrapByPixelWidth(text, maxCharsPerLine.coerceAtLeast(8).toFloat(), maxLines = 3) { it.length.toFloat() }

    /**
     * Computes independent centered X coordinate for EVERY line.
     * Guarantee: when horizontalOffsetFraction == 0, (line.x + line.lineWidth / 2f) == canvasWidth / 2f.
     */
    fun computeCenteredLines(
        primaryLines: List<String>,
        secondaryLines: List<String>,
        canvasWidth: Float,
        canvasHeight: Float,
        position: SubtitlePosition,
        lineHeight: Float,
        ascent: Float,
        descent: Float,
        customVerticalY: Float? = null,
        horizontalOffsetFraction: Float = 0f,
        measureWidth: (String, Boolean) -> Float
    ): List<MeasuredSubtitleLine> {
        val allEntries = primaryLines.map { it to false } + secondaryLines.map { it to true }
        if (allEntries.isEmpty()) return emptyList()

        val secondaryGap = if (primaryLines.isNotEmpty() && secondaryLines.isNotEmpty()) lineHeight * 0.20f else 0f
        val totalBlockHeight = allEntries.size * lineHeight + secondaryGap

        val anchorTop = if (customVerticalY != null) {
            canvasHeight * customVerticalY.coerceIn(0.08f, 0.88f) - totalBlockHeight / 2f
        } else {
            when (position) {
                SubtitlePosition.TOP -> canvasHeight * 0.11f
                SubtitlePosition.MIDDLE -> (canvasHeight - totalBlockHeight) / 2f
                SubtitlePosition.BOTTOM -> canvasHeight * 0.84f - totalBlockHeight
            }
        }
        val startTop = anchorTop.coerceIn(
            canvasHeight * 0.05f,
            (canvasHeight - totalBlockHeight - canvasHeight * 0.05f).coerceAtLeast(0f)
        )

        val hShift = canvasWidth * horizontalOffsetFraction.coerceIn(-0.15f, 0.15f)
        val textHeight = descent - ascent
        val out = mutableListOf<MeasuredSubtitleLine>()
        var cursorY = startTop
        var addedGap = false

        for ((lineText, isSecondary) in allEntries) {
            if (isSecondary && primaryLines.isNotEmpty() && !addedGap) {
                cursorY += secondaryGap
                addedGap = true
            }
            val w = measureWidth(lineText, isSecondary)
            val centeredX = ((canvasWidth - w) / 2f + hShift)
                .coerceIn(canvasWidth * 0.04f, (canvasWidth * 0.96f - w).coerceAtLeast(canvasWidth * 0.04f))
            val baseline = cursorY - ascent + (lineHeight - textHeight) / 2f
            out += MeasuredSubtitleLine(
                text = lineText,
                words = lineText.split(' ').filter { it.isNotEmpty() },
                x = centeredX,
                baselineY = baseline,
                topY = cursorY,
                lineWidth = w,
                lineHeight = lineHeight,
                isSecondaryTranslation = isSecondary
            )
            cursorY += lineHeight
        }
        return out
    }
}

/**
 * Unified V2 Subtitle Renderer used identically for live WYSIWYG Preview AND final GPU MP4 burn-in.
 * Features:
 *  - Exact Paint pixel-width wrapping (uses 86% horizontal safe area cleanly, zero early breaks)
 *  - Default max 2 lines (configurable 1..3)
 *  - Independent per-line horizontal centering (zero 2nd/3rd line drift)
 *  - 14 studio presets, 6 font families, stroke, soft shadow, custom background box,
 *    word highlight, karaoke pop scale, soft fade entry, and dual bilingual translation!
 */
class SubtitleRenderer(var style: SubtitleStyle = SubtitleStyle()) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val highlightPaint = Paint(fillPaint)
    private val strokePaint = Paint(fillPaint).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val secondaryFillPaint = Paint(fillPaint)
    private val secondaryStrokePaint = Paint(strokePaint)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun findActiveCue(cues: List<SubtitleCue>, clipTimeMs: Long): SubtitleCue? =
        cues.firstOrNull { clipTimeMs in it.startMs..it.endMs }

    fun drawCue(canvas: Canvas, cue: SubtitleCue, clipTimeMs: Long = cue.startMs) {
        if (!style.enabled) return
        val (primaryText, secondaryText) = resolveTexts(cue)
        if (primaryText.isBlank() && secondaryText.isBlank()) return

        val useWordAnim = (style.wordHighlightAnimation ||
            style.animation == SubtitleAnimation.WORD_HIGHLIGHT ||
            style.animation == SubtitleAnimation.KARAOKE_POP) &&
            style.translationMode != TranslationDisplayMode.TRANSLATED_ONLY

        val activeWordIndex = if (useWordAnim && cue.words.isNotEmpty()) {
            cue.words.indexOfFirst { clipTimeMs in it.startMs..it.endMs }
                .takeIf { it >= 0 }
                ?: cue.words.indexOfLast { clipTimeMs >= it.startMs }.coerceAtLeast(-1)
        } else -1

        val entryProgress = ((clipTimeMs - cue.startMs).coerceAtLeast(0L) / 140f).coerceIn(0f, 1f)
        val alphaMultiplier = if (style.animation == SubtitleAnimation.SOFT_FADE) entryProgress else 1f

        drawText(canvas, primaryText, secondaryText, activeWordIndex, alphaMultiplier)
    }

    fun draw(canvas: Canvas, text: String) {
        if (!style.enabled || text.isBlank()) return
        drawText(canvas, text, "", -1, 1f)
    }

    fun renderToBitmap(
        width: Int,
        height: Int,
        cue: SubtitleCue,
        clipTimeMs: Long,
        reusableBitmap: Bitmap? = null
    ): Bitmap {
        val bmp = if (reusableBitmap != null && reusableBitmap.width == width && reusableBitmap.height == height) {
            reusableBitmap.eraseColor(Color.TRANSPARENT)
            reusableBitmap
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        val canvas = Canvas(bmp)
        drawCue(canvas, cue, clipTimeMs)
        return bmp
    }

    private fun resolveTexts(cue: SubtitleCue): Pair<String, String> = when (style.translationMode) {
        TranslationDisplayMode.ORIGINAL_ONLY -> cue.text.trim() to ""
        TranslationDisplayMode.TRANSLATED_ONLY -> (cue.translatedText?.takeIf { it.isNotBlank() } ?: cue.text).trim() to ""
        TranslationDisplayMode.DUAL_BILINGUAL -> {
            val translated = cue.translatedText?.takeIf { it.isNotBlank() && it.trim() != cue.text.trim() }.orEmpty()
            cue.text.trim() to translated.trim()
        }
    }

    private fun drawText(
        canvas: Canvas,
        primaryText: String,
        secondaryText: String,
        activeWordIndex: Int,
        alphaMultiplier: Float
    ) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val scaleFactor = w / 1080f
        // V3: Use 84% horizontal safe area (8% left + 8% right) measured in ACTUAL pixels for clean platform UI clearance!
        val safeWidth = w * 0.84f
        val maxLines = style.maxLines.coerceIn(1, 3)

        val tf = Typeface.create(style.fontFamily.androidFamily, style.fontFamily.styleFlags)
        fillPaint.typeface = tf
        highlightPaint.typeface = tf
        strokePaint.typeface = tf
        secondaryFillPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        secondaryStrokePaint.typeface = secondaryFillPaint.typeface

        var primarySize = style.textSizePx * scaleFactor
        fillPaint.textSize = primarySize
        secondaryFillPaint.textSize = primarySize * 0.80f

        var primaryLines = if (primaryText.isNotBlank()) {
            SubtitleLayoutMath.wrapByPixelWidth(primaryText, safeWidth, maxLines) { fillPaint.measureText(it) }
        } else emptyList()
        var secondaryLines = if (secondaryText.isNotBlank()) {
            SubtitleLayoutMath.wrapByPixelWidth(secondaryText, safeWidth, 2) { secondaryFillPaint.measureText(it) }
        } else emptyList()
        if (primaryLines.isEmpty() && secondaryLines.isEmpty()) return

        // Shrink smoothly only if a forced-line cap or giant single word exceeds safeWidth.
        while (primarySize > 22f * scaleFactor) {
            val maxP = primaryLines.maxOfOrNull { fillPaint.measureText(it) } ?: 0f
            val maxS = secondaryLines.maxOfOrNull { secondaryFillPaint.measureText(it) } ?: 0f
            if (maxOf(maxP, maxS) <= safeWidth) break
            primarySize *= 0.93f
            fillPaint.textSize = primarySize
            secondaryFillPaint.textSize = primarySize * 0.80f
            primaryLines = if (primaryText.isNotBlank()) {
                SubtitleLayoutMath.wrapByPixelWidth(primaryText, safeWidth, maxLines) { fillPaint.measureText(it) }
            } else emptyList()
            secondaryLines = if (secondaryText.isNotBlank()) {
                SubtitleLayoutMath.wrapByPixelWidth(secondaryText, safeWidth, 2) { secondaryFillPaint.measureText(it) }
            } else emptyList()
        }

        val alphaByte = (255f * alphaMultiplier.coerceIn(0f, 1f)).toInt()
        val strokeW = if (style.strokeWidthPx <= 0.1f) 0f
        else (style.strokeWidthPx * scaleFactor * (primarySize / (62f * scaleFactor))).coerceAtLeast(1.5f * scaleFactor)

        fillPaint.color = withAlpha(style.textColor, alphaByte)
        highlightPaint.textSize = primarySize
        highlightPaint.color = withAlpha(style.highlightColor, alphaByte)
        strokePaint.textSize = primarySize
        strokePaint.color = withAlpha(style.strokeColor, alphaByte)
        strokePaint.strokeWidth = strokeW

        if (style.shadowRadiusPx > 0.5f) {
            val sr = style.shadowRadiusPx * scaleFactor
            fillPaint.setShadowLayer(sr, 0f, sr * 0.45f, Color.argb((190 * alphaMultiplier).toInt(), 0, 0, 0))
            highlightPaint.setShadowLayer(sr, 0f, sr * 0.45f, Color.argb((210 * alphaMultiplier).toInt(), 0, 0, 0))
        } else {
            fillPaint.clearShadowLayer()
            highlightPaint.clearShadowLayer()
        }

        secondaryFillPaint.color = withAlpha(Color.rgb(228, 236, 255), alphaByte)
        secondaryStrokePaint.textSize = secondaryFillPaint.textSize
        secondaryStrokePaint.color = withAlpha(style.strokeColor, alphaByte)
        secondaryStrokePaint.strokeWidth = strokeW * 0.80f

        val bgAlpha = (style.backgroundAlpha.coerceIn(0, 255) * alphaMultiplier).toInt()
        bgPaint.color = Color.argb(
            bgAlpha,
            Color.red(style.backgroundColor),
            Color.green(style.backgroundColor),
            Color.blue(style.backgroundColor)
        )

        val fm = fillPaint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * style.lineSpacingMultiplier.coerceIn(1.05f, 1.60f)

        val measured = SubtitleLayoutMath.computeCenteredLines(
            primaryLines = primaryLines,
            secondaryLines = secondaryLines,
            canvasWidth = w,
            canvasHeight = h,
            position = style.position,
            lineHeight = lineHeight,
            ascent = fm.ascent,
            descent = fm.descent,
            customVerticalY = style.customVerticalY,
            horizontalOffsetFraction = style.horizontalOffsetFraction
        ) { line, isSec ->
            if (isSec) secondaryFillPaint.measureText(line) else fillPaint.measureText(line)
        }

        val padX = primarySize * 0.34f
        val padY = primarySize * 0.11f
        val cornerRadius = primarySize * 0.24f
        val spaceW = fillPaint.measureText(" ")
        val karaokePop = style.animation == SubtitleAnimation.KARAOKE_POP

        var globalWordCounter = 0
        for (line in measured) {
            if (bgAlpha > 0) {
                val rect = RectF(
                    (line.x - padX).coerceAtLeast(w * 0.02f),
                    line.topY + padY * 0.45f,
                    (line.x + line.lineWidth + padX).coerceAtMost(w * 0.98f),
                    line.topY + line.lineHeight - padY * 0.45f
                )
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
            }

            if (line.isSecondaryTranslation) {
                if (strokeW > 0f) canvas.drawText(line.text, line.x, line.baselineY, secondaryStrokePaint)
                canvas.drawText(line.text, line.x, line.baselineY, secondaryFillPaint)
            } else if (activeWordIndex >= 0 && line.words.isNotEmpty()) {
                var cursorX = line.x
                line.words.forEachIndexed { idxInLine, word ->
                    val isActive = globalWordCounter == activeWordIndex
                    val ww = fillPaint.measureText(word)
                    if (isActive && karaokePop) {
                        canvas.save()
                        val pivotX = cursorX + ww / 2f
                        val pivotY = line.baselineY - primarySize * 0.32f
                        canvas.scale(1.08f, 1.08f, pivotX, pivotY)
                        if (strokeW > 0f) canvas.drawText(word, cursorX, line.baselineY, strokePaint)
                        canvas.drawText(word, cursorX, line.baselineY, highlightPaint)
                        canvas.restore()
                    } else {
                        if (strokeW > 0f) canvas.drawText(word, cursorX, line.baselineY, strokePaint)
                        canvas.drawText(word, cursorX, line.baselineY, if (isActive) highlightPaint else fillPaint)
                    }
                    cursorX += ww
                    if (idxInLine < line.words.lastIndex) cursorX += spaceW
                    globalWordCounter++
                }
            } else {
                if (strokeW > 0f) canvas.drawText(line.text, line.x, line.baselineY, strokePaint)
                canvas.drawText(line.text, line.x, line.baselineY, fillPaint)
                globalWordCounter += line.words.size
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}

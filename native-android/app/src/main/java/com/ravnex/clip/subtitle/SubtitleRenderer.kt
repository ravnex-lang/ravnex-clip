package com.ravnex.clip.subtitle

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TranslationDisplayMode
import kotlin.math.abs
import kotlin.math.ceil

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
 * Pure layout geometry calculator (Android Paint-free core so exact centering can be unit-tested on JVM).
 * EVERY SINGLE LINE is centered independently using its OWN measured width:
 *     x_i = (canvasWidth - width_i) / 2f
 * Never uses StaticLayout or DynamicLayout, eliminating 2nd/3rd line horizontal drift completely.
 */
object SubtitleLayoutMath {

    /**
     * Turkish-safe word wrapping with balanced line distribution.
     * Never splits a word in the middle; if 2+ lines are needed, balances word widths so
     * a 6-word Turkish phrase wraps nicely as 3+3 instead of 5+1.
     */
    fun wrapBalanced(text: String, maxCharsPerLine: Int): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        val limit = maxCharsPerLine.coerceAtLeast(8)
        if (cleaned.length <= limit) return listOf(cleaned)

        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        if (words.size == 1) return words

        // Greedy count tells us the minimal number of lines needed.
        val greedy = wrapGreedy(words, limit)
        if (greedy.size <= 1) return greedy

        // Rebalance across `greedy.size` lines using target char budget per line.
        val targetLines = greedy.size.coerceAtMost(3)
        val totalChars = cleaned.length
        val idealPerLine = ceil(totalChars.toDouble() / targetLines).toInt().coerceAtMost(limit)

        val balanced = mutableListOf<String>()
        var idx = 0
        for (lineIdx in 0 until targetLines) {
            if (idx >= words.size) break
            val remainingLines = targetLines - lineIdx
            if (remainingLines == 1) {
                // Put rest of words, wrapping greedily if still over hard limit.
                balanced += wrapGreedy(words.subList(idx, words.size), limit)
                idx = words.size
                break
            }
            val sb = StringBuilder()
            while (idx < words.size) {
                val w = words[idx]
                val nextLen = if (sb.isEmpty()) w.length else sb.length + 1 + w.length
                val wordsLeftAfter = words.size - idx - 1
                if (sb.isNotEmpty() && nextLen > limit) break
                if (sb.isNotEmpty() && sb.length >= idealPerLine - 2 && wordsLeftAfter >= remainingLines - 1) {
                    // Decide whether adding w brings us closer to idealPerLine without exceeding limit.
                    val diffWithout = abs(idealPerLine - sb.length)
                    val diffWith = abs(idealPerLine - nextLen)
                    if (diffWith > diffWithout) break
                }
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(w)
                idx++
            }
            if (sb.isNotEmpty()) balanced += sb.toString()
        }
        return balanced.ifEmpty { greedy }
    }

    private fun wrapGreedy(words: List<String>, limit: Int): List<String> {
        val lines = mutableListOf<String>()
        val cur = StringBuilder()
        for (w in words) {
            if (cur.isNotEmpty() && cur.length + 1 + w.length > limit) {
                lines += cur.toString()
                cur.clear()
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(w)
        }
        if (cur.isNotEmpty()) lines += cur.toString()
        return lines
    }

    /**
     * Computes independent centered X coordinate for each line.
     * Guarantee: (line.x + line.lineWidth / 2f) == canvasWidth / 2f for EVERY line.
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
        measureWidth: (String, Boolean) -> Float
    ): List<MeasuredSubtitleLine> {
        val allEntries = primaryLines.map { it to false } + secondaryLines.map { it to true }
        if (allEntries.isEmpty()) return emptyList()

        val secondaryGap = if (primaryLines.isNotEmpty() && secondaryLines.isNotEmpty()) lineHeight * 0.22f else 0f
        val totalBlockHeight = allEntries.size * lineHeight + secondaryGap

        val startTop = when (position) {
            SubtitlePosition.TOP -> canvasHeight * 0.11f
            SubtitlePosition.MIDDLE -> (canvasHeight - totalBlockHeight) / 2f
            SubtitlePosition.BOTTOM -> canvasHeight * 0.84f - totalBlockHeight // 16% Shorts/Reels UI safe zone
        }.coerceIn(canvasHeight * 0.05f, (canvasHeight - totalBlockHeight - canvasHeight * 0.05f).coerceAtLeast(0f))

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
            val centeredX = (canvasWidth - w) / 2f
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
 * Renders subtitles with EVERY SINGLE LINE independently centered on the video frame.
 * Used identically for both live preview overlays and final 1080p/2K/4K MP4 GPU burn-in.
 */
class SubtitleRenderer(var style: SubtitleStyle = SubtitleStyle()) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val highlightPaint = Paint(fillPaint)
    private val strokePaint = Paint(fillPaint).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val secondaryFillPaint = Paint(fillPaint).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val secondaryStrokePaint = Paint(strokePaint)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun wrap(text: String, maxChars: Int = style.maxCharsPerLine): List<String> =
        SubtitleLayoutMath.wrapBalanced(text, maxChars)

    /** Resolves active cue + optional active word index at clipTimeMs. */
    fun findActiveCue(cues: List<SubtitleCue>, clipTimeMs: Long): SubtitleCue? =
        cues.firstOrNull { clipTimeMs in it.startMs..it.endMs }

    fun drawCue(canvas: Canvas, cue: SubtitleCue, clipTimeMs: Long = cue.startMs) {
        if (!style.enabled) return
        val (primaryText, secondaryText) = resolveTexts(cue)
        if (primaryText.isBlank() && secondaryText.isBlank()) return

        val activeWordIndex = if (style.wordHighlightAnimation && cue.words.isNotEmpty() &&
            style.translationMode != TranslationDisplayMode.TRANSLATED_ONLY
        ) {
            cue.words.indexOfFirst { clipTimeMs in it.startMs..it.endMs }
                .takeIf { it >= 0 }
                ?: cue.words.indexOfLast { clipTimeMs >= it.startMs }.coerceAtLeast(-1)
        } else -1

        drawText(canvas, primaryText, secondaryText, activeWordIndex)
    }

    fun draw(canvas: Canvas, text: String) {
        if (!style.enabled || text.isBlank()) return
        drawText(canvas, text, "", -1)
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

    private fun drawText(canvas: Canvas, primaryText: String, secondaryText: String, activeWordIndex: Int) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Scale text size relative to 1080px reference width so 1080p, 2K, 4K and phone preview match identically.
        val scaleFactor = w / 1080f
        val safeWidth = w * 0.88f // 6% left + 6% right safe margin
        var primarySize = style.textSizePx * scaleFactor

        val primaryLines = if (primaryText.isNotBlank()) wrap(primaryText) else emptyList()
        val secondaryLines = if (secondaryText.isNotBlank()) wrap(secondaryText, style.maxCharsPerLine + 4) else emptyList()
        if (primaryLines.isEmpty() && secondaryLines.isEmpty()) return

        fillPaint.textSize = primarySize
        secondaryFillPaint.textSize = primarySize * 0.82f

        // Auto-shrink smoothly until the widest line fits safely inside 88% canvas width.
        while (primarySize > 18f * scaleFactor) {
            val maxPrimary = primaryLines.maxOfOrNull { fillPaint.measureText(it) } ?: 0f
            val maxSecondary = secondaryLines.maxOfOrNull { secondaryFillPaint.measureText(it) } ?: 0f
            if (maxOf(maxPrimary, maxSecondary) <= safeWidth) break
            primarySize *= 0.92f
            fillPaint.textSize = primarySize
            secondaryFillPaint.textSize = primarySize * 0.82f
        }

        val strokeW = (style.strokeWidthPx * scaleFactor * (primarySize / (62f * scaleFactor))).coerceAtLeast(1.5f * scaleFactor)
        fillPaint.color = style.textColor
        highlightPaint.textSize = primarySize
        highlightPaint.color = style.highlightColor
        strokePaint.textSize = primarySize
        strokePaint.color = style.strokeColor
        strokePaint.strokeWidth = strokeW

        secondaryFillPaint.color = Color.rgb(225, 232, 255)
        secondaryStrokePaint.textSize = secondaryFillPaint.textSize
        secondaryStrokePaint.color = style.strokeColor
        secondaryStrokePaint.strokeWidth = strokeW * 0.85f

        bgPaint.color = Color.argb(style.backgroundAlpha.coerceIn(0, 255), 10, 10, 16)

        val fm = fillPaint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * 1.24f

        val measured = SubtitleLayoutMath.computeCenteredLines(
            primaryLines = primaryLines,
            secondaryLines = secondaryLines,
            canvasWidth = w,
            canvasHeight = h,
            position = style.position,
            lineHeight = lineHeight,
            ascent = fm.ascent,
            descent = fm.descent
        ) { line, isSec ->
            if (isSec) secondaryFillPaint.measureText(line) else fillPaint.measureText(line)
        }

        val padX = primarySize * 0.36f
        val padY = primarySize * 0.12f
        val cornerRadius = primarySize * 0.28f
        val spaceW = fillPaint.measureText(" ")

        var globalWordCounter = 0
        for (line in measured) {
            if (style.backgroundAlpha > 0) {
                val rect = RectF(
                    (line.x - padX).coerceAtLeast(w * 0.02f),
                    line.topY + padY * 0.5f,
                    (line.x + line.lineWidth + padX).coerceAtMost(w * 0.98f),
                    line.topY + line.lineHeight - padY * 0.5f
                )
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
            }

            if (line.isSecondaryTranslation) {
                canvas.drawText(line.text, line.x, line.baselineY, secondaryStrokePaint)
                canvas.drawText(line.text, line.x, line.baselineY, secondaryFillPaint)
            } else if (activeWordIndex >= 0 && line.words.isNotEmpty()) {
                // Draw word-by-word starting at this line's exact centered X so centering stays pixel-perfect.
                var cursorX = line.x
                line.words.forEachIndexed { idxInLine, word ->
                    val wordPaint = if (globalWordCounter == activeWordIndex) highlightPaint else fillPaint
                    canvas.drawText(word, cursorX, line.baselineY, strokePaint)
                    canvas.drawText(word, cursorX, line.baselineY, wordPaint)
                    cursorX += fillPaint.measureText(word)
                    if (idxInLine < line.words.lastIndex) cursorX += spaceW
                    globalWordCounter++
                }
            } else {
                canvas.drawText(line.text, line.x, line.baselineY, strokePaint)
                canvas.drawText(line.text, line.x, line.baselineY, fillPaint)
                globalWordCounter += line.words.size
            }
        }
    }
}

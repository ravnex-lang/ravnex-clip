package com.ravnex.clip.subtitle

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

enum class SubtitlePosition { TOP, MIDDLE, BOTTOM }

data class SubtitleStyle(
    val textSizePx: Float = 64f,
    val textColor: Int = Color.WHITE,
    val strokeColor: Int = Color.BLACK,
    val strokeWidthPx: Float = 3f,
    val backgroundAlpha: Int = 150,
    val position: SubtitlePosition = SubtitlePosition.BOTTOM,
    val maxCharsPerLine: Int = 35,
    val visible: Boolean = true
)

/**
 * Draws subtitles with EVERY line centered independently (fixes 2nd/3rd line drift caused by
 * StaticLayout alignment). No StaticLayout/DynamicLayout: each line is measured and drawn separately.
 */
class SubtitleRenderer(var style: SubtitleStyle = SubtitleStyle()) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD); textAlign = Paint.Align.LEFT
    }
    private val stroke = Paint(fill).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Word-based wrapping; never splits Turkish words. Over-long single words get their own line. */
    fun wrap(text: String, maxChars: Int = style.maxCharsPerLine): List<String> {
        val lines = mutableListOf<String>(); val cur = StringBuilder()
        for (word in text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            if (cur.isNotEmpty() && cur.length + 1 + word.length > maxChars) { lines += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(word)
        }
        if (cur.isNotEmpty()) lines += cur.toString()
        return lines
    }

    fun draw(canvas: Canvas, text: String) {
        if (!style.visible || text.isBlank()) return
        val w = canvas.width.toFloat(); val h = canvas.height.toFloat()
        val safeW = w * 0.90f // 5% left/right safe padding
        var size = style.textSizePx
        fill.textSize = size
        var lines = wrap(text)
        // Shrink until the widest line fits in the safe area (prevents cut-off text).
        while (size > 20f && lines.maxOf { fill.measureText(it) } > safeW - size) { size *= 0.92f; fill.textSize = size }
        stroke.textSize = size; stroke.strokeWidth = style.strokeWidthPx * (size / 64f).coerceAtLeast(1f)
        fill.color = style.textColor; stroke.color = style.strokeColor
        bg.color = Color.argb(style.backgroundAlpha, 0, 0, 0)
        val fm = fill.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * 1.18f
        val block = lineHeight * lines.size
        val top = when (style.position) {
            SubtitlePosition.TOP -> h * 0.12f
            SubtitlePosition.MIDDLE -> (h - block) / 2f
            SubtitlePosition.BOTTOM -> h * 0.85f - block // 15% bottom safe area (Shorts/Reels UI)
        }
        val padX = size * 0.35f; val padY = size * 0.10f
        lines.forEachIndexed { i, line ->
            val textWidth = fill.measureText(line)
            val x = (w - textWidth) / 2f          // each line centered by its OWN width
            val lineTop = top + i * lineHeight
            val baseline = lineTop - fm.ascent + (lineHeight - (fm.descent - fm.ascent)) / 2f
            if (style.backgroundAlpha > 0) {
                val r = RectF(x - padX, lineTop + padY, x + textWidth + padX, lineTop + lineHeight - padY)
                canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, bg)
            }
            canvas.drawText(line, x, baseline, stroke)
            canvas.drawText(line, x, baseline, fill)
        }
    }
}

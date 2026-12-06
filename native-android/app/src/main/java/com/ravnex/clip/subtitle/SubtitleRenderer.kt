package com.ravnex.clip.subtitle

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.PartBadgePosition
import com.ravnex.clip.model.SubtitleAnimation
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleSizingMode
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.TranslationDisplayMode
import java.util.Locale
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
 * Format-specific safe-area bounds so subtitles stay clear of Shorts/Reels/TikTok UI buttons
 * on portrait canvases and maintain cinematic centered lower-third margins on 16:9 / 21:9 / 1:1.
 */
data class FormatSafeArea(
    val horizontalSafeFraction: Float,
    val topAnchorFraction: Float,
    val bottomAnchorFraction: Float,
    val verticalEdgeClampFraction: Float,
    /** V4.9 Alt 2 (`LOWER_BOTTOM`) anchor ~3.5–4.5 percentage points below standard `BOTTOM`, strictly inside safe bounds! */
    val lowerBottomAnchorFraction: Float = (bottomAnchorFraction + 0.042f).coerceAtMost(0.94f)
) {
    companion object {
        fun forCanvas(canvasWidth: Float, canvasHeight: Float): FormatSafeArea {
            val aspect = if (canvasHeight > 0f) canvasWidth / canvasHeight else (9f / 16f)
            return when {
                // Tall vertical (9:16) — BOTTOM stays 0.82f untouched; LOWER_BOTTOM (Alt 2) sits cleanly at 0.865f
                aspect < 0.70f -> FormatSafeArea(
                    horizontalSafeFraction = 0.84f,
                    topAnchorFraction = 0.11f,
                    bottomAnchorFraction = 0.82f,
                    verticalEdgeClampFraction = 0.05f,
                    lowerBottomAnchorFraction = 0.865f
                )
                // Medium vertical (3:4, 4:5)
                aspect < 0.90f -> FormatSafeArea(
                    horizontalSafeFraction = 0.85f,
                    topAnchorFraction = 0.10f,
                    bottomAnchorFraction = 0.85f,
                    verticalEdgeClampFraction = 0.05f,
                    lowerBottomAnchorFraction = 0.892f
                )
                // Square (1:1)
                aspect < 1.18f -> FormatSafeArea(
                    horizontalSafeFraction = 0.86f,
                    topAnchorFraction = 0.09f,
                    bottomAnchorFraction = 0.87f,
                    verticalEdgeClampFraction = 0.05f,
                    lowerBottomAnchorFraction = 0.910f
                )
                // Landscape (4:3, 16:9) — centered cinematic lower-third (78% width)
                aspect < 2.05f -> FormatSafeArea(
                    horizontalSafeFraction = 0.78f,
                    topAnchorFraction = 0.08f,
                    bottomAnchorFraction = 0.90f,
                    verticalEdgeClampFraction = 0.05f,
                    lowerBottomAnchorFraction = 0.935f
                )
                // Ultrawide (21:9) — keep captions comfortably inside central 68% viewing field
                else -> FormatSafeArea(
                    horizontalSafeFraction = 0.68f,
                    topAnchorFraction = 0.08f,
                    bottomAnchorFraction = 0.90f,
                    verticalEdgeClampFraction = 0.05f,
                    lowerBottomAnchorFraction = 0.935f
                )
            }
        }
    }
}

/**
 * Pure-Kotlin V4 Subtitle Layout & Fixed-Size Pagination Core (100% JVM unit-testable!):
 *  - Wraps strictly by REAL measured pixel widths against format-specific safeWidth.
 *  - Turkish linguistic anti-orphan balancing: prevents stranding short Turkish conjunctions/particles
 *    (`ve`, `de`, `da`, `ki`, `mi`, `ile`, `bir`, `ama`, etc.) at line-1 end or alone on line 2!
 *  - Fixed-Size Pagination (`paginateCuesByPixelWidth`): splits overly long sentences into natural
 *    sequential timed sub-cues so EVERY cue renders at the EXACT chosen fixed font size without
 *    shrinking long sentences or enlarging short phrases!
 *  - Independent per-line horizontal centering:
 *        x_i = (canvasWidth - width_i) / 2f + horizontalOffsetPx
 */
object SubtitleLayoutMath {

    private val TR_LOCALE = Locale.forLanguageTag("tr-TR")
    private val TURKISH_GLUE_WORDS = setOf(
        "ve", "de", "da", "ki", "mi", "mı", "mu", "mü", "ile", "bir", "bu", "şu", "o",
        "ne", "ama", "hem", "ya", "ise", "için", "en", "çok", "daha", "her", "hiç", "veya"
    )

    /**
     * Short-edge normalization so 1080×1920 (9:16), 1920×1080 (16:9), 1080×1080 (1:1), 2520×1080 (21:9)
     * share a clean 1080px reference scale (never blows up 2.3× on 21:9!).
     */
    fun shortEdgeScale(canvasWidth: Float, canvasHeight: Float): Float =
        (minOf(canvasWidth, canvasHeight) / 1080f).coerceIn(0.25f, 3.0f)

    /**
     * V4.1 Aspect-aware perceptual legibility multiplier:
     * On tall 9:16 (1080×1920), 58px is only 3.0% of canvas height vs 5.4% on 1:1 (1080×1080),
     * making 9:16 captions look visibly tiny on phones. Boosting tall portrait canvases cleanly by
     * 1.18× (9:16) and 1.06× (4:5 / 3:4) restores pro Shorts/Reels legibility while leaving 1:1 and
     * landscape 100% unchanged, and keeping FIXED font size strictly constant across every cue!
     */
    fun aspectLegibilityMultiplier(canvasWidth: Float, canvasHeight: Float): Float {
        val aspect = if (canvasHeight > 0f) canvasWidth / canvasHeight else (9f / 16f)
        return when {
            aspect < 0.65f -> 1.18f // Tall vertical (9:16)
            aspect < 0.85f -> 1.06f // Medium vertical (3:4, 4:5)
            else -> 1.00f           // Square (1:1) and landscape (4:3, 16:9, 21:9) unchanged
        }
    }

    /** Single unified base pixel font size shared identically by WYSIWYG Preview, pagination, and GPU MP4 burn-in. */
    fun effectiveBaseFontPx(textSizePx: Float, canvasWidth: Float, canvasHeight: Float): Float =
        textSizePx * shortEdgeScale(canvasWidth, canvasHeight) * aspectLegibilityMultiplier(canvasWidth, canvasHeight)

    /**
     * Automatically protects newly burned RAVNEX subtitles from colliding with existing burned-in captions
     * detected on the source video (`BOTTOM` / `TOP` or exact OCR [embeddedSubtitleBoxes]).
     *
     * Rules:
     *  - Never alters or erases source burned-in pixels (only shifts our newly rendered subtitle band).
     *  - Respects user override: does nothing when `!style.enabled`, `!style.avoidEmbeddedSubtitles`,
     *    or when the user explicitly locked `style.customVerticalY != null`.
     */
    /** Exact vertical pixel delta between standard `BOTTOM` (Alt) and `LOWER_BOTTOM` (Alt 2) on a given canvas. */
    fun computeAlt2DeltaPx(canvasWidth: Float, canvasHeight: Float): Float {
        val safe = FormatSafeArea.forCanvas(canvasWidth, canvasHeight)
        return (safe.lowerBottomAnchorFraction - safe.bottomAnchorFraction) * canvasHeight
    }

    fun resolveBurnedTextSafeStyle(
        style: SubtitleStyle,
        detectedZone: com.ravnex.clip.video.MediaInspector.BurnedTextZone,
        embeddedSubtitleBoxes: List<NormalizedCropRect> = emptyList()
    ): Pair<SubtitleStyle, String?> {
        if (!style.enabled || !style.avoidEmbeddedSubtitles || style.customVerticalY != null || style.explicitPositionLock) {
            return style to null
        }

        if (embeddedSubtitleBoxes.isNotEmpty()) {
            val bandTop = embeddedSubtitleBoxes.minOf { it.top }.coerceIn(0f, 1f)
            val bandBottom = embeddedSubtitleBoxes.maxOf { it.top + it.height }.coerceIn(bandTop, 1f)
            val targetY = style.position.defaultYFraction
            val collides = targetY >= (bandTop - 0.08f) && targetY <= (bandBottom + 0.08f)
            if (collides) {
                return when {
                    bandTop >= 0.52f -> {
                        val safeY = (bandTop - 0.11f).coerceIn(0.24f, 0.70f)
                        style.copy(customVerticalY = safeY) to
                            "Kaynakta alt gömülü altyazı algılandı (silinmez) -> yeni altyazı otomatik Y=%${(safeY * 100f).toInt()} güvenli banda taşındı."
                    }
                    bandBottom <= 0.42f -> {
                        val safeY = (bandBottom + 0.12f).coerceIn(0.32f, 0.80f)
                        style.copy(customVerticalY = safeY) to
                            "Kaynakta üst gömülü altyazı algılandı (silinmez) -> yeni altyazı otomatik Y=%${(safeY * 100f).toInt()} güvenli banda taşındı."
                    }
                    else -> {
                        val safeY = if (bandTop > 0.30f) {
                            (bandTop - 0.10f).coerceIn(0.18f, 0.68f)
                        } else {
                            (bandBottom + 0.12f).coerceIn(0.55f, 0.82f)
                        }
                        style.copy(customVerticalY = safeY) to
                            "Kaynakta gömülü yazı algılandı (silinmez) -> yeni altyazı otomatik Y=%${(safeY * 100f).toInt()} güvenli banda taşındı."
                    }
                }
            }
        }

        return when (detectedZone) {
            com.ravnex.clip.video.MediaInspector.BurnedTextZone.BOTTOM -> {
                if (style.position == SubtitlePosition.BOTTOM || style.position == SubtitlePosition.LOWER_BOTTOM) {
                    style.copy(customVerticalY = 0.66f) to
                        "Kaynakta alt gömülü yazı algılandı -> çakışmayı önlemek için altyazı konumu otomatik Y=%66 güvenli banda taşındı."
                } else style to null
            }
            com.ravnex.clip.video.MediaInspector.BurnedTextZone.TOP -> {
                if (style.position == SubtitlePosition.TOP) {
                    style.copy(customVerticalY = 0.80f) to
                        "Kaynakta üst gömülü yazı algılandı -> çakışmayı önlemek için altyazı konumu otomatik alt güvenli banda taşındı."
                } else style to null
            }
            com.ravnex.clip.video.MediaInspector.BurnedTextZone.NONE -> style to null
        }
    }

    /**
     * Pure JVM-testable geometry for the opt-in Series Part badge (`TOP_LEFT`, `TOP_RIGHT`, `BOTTOM_LEFT`).
     * Automatically prevents overlap with TOP or BOTTOM/LOWER_BOTTOM burned subtitles while keeping the badge
     * inside the platform safe area (never colliding with Shorts/Reels right-hand UI controls).
     */
    fun computePartBadgeRect(
        canvasW: Float,
        canvasH: Float,
        textWidthPx: Float,
        textHeightPx: Float,
        padX: Float,
        padY: Float,
        style: SubtitleStyle
    ): NormalizedCropRect {
        val w = canvasW.coerceAtLeast(1f)
        val h = canvasH.coerceAtLeast(1f)
        val boxW = (textWidthPx + padX * 2f).coerceIn(1f, w * 0.72f)
        val boxH = (textHeightPx + padY * 2f).coerceIn(1f, h * 0.18f)
        val marginX = w * 0.052f
        val marginY = h * 0.052f
        val subY = (style.customVerticalY ?: style.position.defaultYFraction).coerceIn(0.08f, 0.92f)
        val topSubCollides = style.enabled && subY < 0.24f && ((marginY + boxH) / h) > (subY - 0.06f)

        val leftPx: Float
        val topPx: Float
        when (style.partBadgePosition) {
            PartBadgePosition.TOP_LEFT -> {
                leftPx = marginX
                topPx = if (topSubCollides) {
                    // Subtitle occupies top band -> cleanly relocate badge to safe lower-left band above Shorts UI
                    (h * 0.81f - boxH).coerceIn(h * 0.55f, h - boxH - marginY)
                } else {
                    marginY
                }
            }
            PartBadgePosition.TOP_RIGHT -> {
                leftPx = (w - marginX - boxW).coerceAtLeast(marginX)
                topPx = if (topSubCollides) {
                    (h * 0.81f - boxH).coerceIn(h * 0.55f, h - boxH - marginY)
                } else {
                    marginY
                }
            }
            PartBadgePosition.BOTTOM_LEFT -> {
                leftPx = marginX
                val defaultBottomTop = (h * 0.83f - boxH).coerceIn(marginY, h - boxH - marginY)
                val bottomSubCollides = style.enabled && subY in 0.68f..0.92f
                topPx = if (bottomSubCollides) {
                    // Keep badge in lower-left zone, safely above bottom subtitle block
                    ((subY - 0.14f) * h - boxH).coerceIn(h * 0.52f, h * 0.72f - boxH)
                } else {
                    defaultBottomTop
                }
            }
        }

        val leftN = (leftPx / w).coerceIn(0.02f, 0.96f)
        val topN = (topPx / h).coerceIn(0.02f, 0.96f)
        val widthN = (boxW / w).coerceIn(0.02f, (0.98f - leftN).coerceAtLeast(0.02f))
        val heightN = (boxH / h).coerceIn(0.02f, (0.98f - topN).coerceAtLeast(0.02f))
        return NormalizedCropRect(leftN, topN, widthN, heightN)
    }

    /**
     * V4.9 Pure JVM-testable geometry for the opt-in Personal Transparent Watermark (§09).
     *  - Returns `null` when watermark is disabled OR text is blank (ZERO pixels drawn by default!).
     *  - Keeps watermark safely inside frame margins across 9:16, 16:9, 1:1, 4:5, 1080p, and 4K.
     *  - Avoids direct collision with an active Part badge occupying the same corner by cleanly stacking
     *    right below (for top corners) or right above (for bottom corners) without silently changing the user's corner!
     */
    fun computePersonalWatermarkRect(
        canvasW: Float,
        canvasH: Float,
        textWidthPx: Float,
        textHeightPx: Float,
        style: SubtitleStyle,
        hasActivePartBadge: Boolean = false
    ): NormalizedCropRect? {
        val wm = style.personalWatermark
        if (!wm.isEffectivelyActive) return null
        val w = canvasW.coerceAtLeast(1f)
        val h = canvasH.coerceAtLeast(1f)
        val aspect = w / h
        val boxW = textWidthPx.coerceIn(1f, w * 0.76f)
        val boxH = textHeightPx.coerceIn(1f, h * 0.14f)
        val marginX = w * 0.048f
        val topMarginY = h * 0.045f
        val bottomMarginY = if (aspect < 0.70f) h * 0.062f else h * 0.048f

        val sameCornerAsPart = hasActivePartBadge && (
            (wm.corner == com.ravnex.clip.model.WatermarkCorner.TOP_LEFT && style.partBadgePosition == PartBadgePosition.TOP_LEFT) ||
                (wm.corner == com.ravnex.clip.model.WatermarkCorner.TOP_RIGHT && style.partBadgePosition == PartBadgePosition.TOP_RIGHT) ||
                (wm.corner == com.ravnex.clip.model.WatermarkCorner.BOTTOM_LEFT && style.partBadgePosition == PartBadgePosition.BOTTOM_LEFT)
            )
        val partBadgeClearancePx = if (sameCornerAsPart) h * 0.062f else 0f

        val leftPx: Float
        val topPx: Float
        if (wm.useCustomPosition) {
            // Respect user's explicit drag placement strictly inside safe canvas edges without silently overriding!
            val cx = wm.customNormX.coerceIn(0.03f, 0.97f) * w
            val cy = wm.customNormY.coerceIn(0.03f, 0.97f) * h
            leftPx = (cx - boxW * 0.5f).coerceIn(w * 0.02f, (w - boxW - w * 0.02f).coerceAtLeast(w * 0.02f))
            topPx = (cy - boxH * 0.5f).coerceIn(h * 0.02f, (h - boxH - h * 0.02f).coerceAtLeast(h * 0.02f))
        } else {
            val anchor = wm.effectiveAnchor9
            when (anchor) {
                com.ravnex.clip.model.WatermarkAnchor9.TOP_LEFT -> {
                    leftPx = marginX
                    topPx = (topMarginY + partBadgeClearancePx).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.TOP_CENTER -> {
                    leftPx = ((w - boxW) * 0.5f).coerceAtLeast(marginX)
                    topPx = topMarginY
                }
                com.ravnex.clip.model.WatermarkAnchor9.TOP_RIGHT -> {
                    leftPx = (w - marginX - boxW).coerceAtLeast(marginX)
                    topPx = (topMarginY + partBadgeClearancePx).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.MIDDLE_LEFT -> {
                    leftPx = marginX
                    topPx = ((h - boxH) * 0.5f).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.CENTER -> {
                    leftPx = ((w - boxW) * 0.5f).coerceAtLeast(marginX)
                    topPx = ((h - boxH) * 0.5f).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.MIDDLE_RIGHT -> {
                    leftPx = (w - marginX - boxW).coerceAtLeast(marginX)
                    topPx = ((h - boxH) * 0.5f).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.BOTTOM_LEFT -> {
                    leftPx = marginX
                    topPx = (h - bottomMarginY - boxH - partBadgeClearancePx).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.BOTTOM_CENTER -> {
                    leftPx = ((w - boxW) * 0.5f).coerceAtLeast(marginX)
                    topPx = (h - bottomMarginY - boxH).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
                com.ravnex.clip.model.WatermarkAnchor9.BOTTOM_RIGHT -> {
                    leftPx = (w - marginX - boxW).coerceAtLeast(marginX)
                    topPx = (h - bottomMarginY - boxH).coerceIn(topMarginY, h - boxH - bottomMarginY)
                }
            }
        }

        val leftN = (leftPx / w).coerceIn(0.02f, 0.96f)
        val topN = (topPx / h).coerceIn(0.02f, 0.96f)
        val widthN = (boxW / w).coerceIn(0.01f, (0.98f - leftN).coerceAtLeast(0.01f))
        val heightN = (boxH / h).coerceIn(0.01f, (0.98f - topN).coerceAtLeast(0.01f))
        return NormalizedCropRect(leftN, topN, widthN, heightN)
    }

    /**
     * Non-destructive UI collision warning helper (§11): flags potential overlap with Subtitle (Alt/Alt 2)
     * or Part badge WITHOUT silently overwriting the user's manual custom (X, Y) coordinates!
     */
    fun detectWatermarkCollisions(
        wmRect: NormalizedCropRect?,
        style: SubtitleStyle,
        hasActivePartBadge: Boolean
    ): List<String> {
        if (wmRect == null) return emptyList()
        val warnings = mutableListOf<String>()
        val wmCy = wmRect.top + wmRect.height * 0.5f
        val wmCx = wmRect.left + wmRect.width * 0.5f

        if (style.enabled) {
            val subY = style.customVerticalY ?: when (style.position) {
                SubtitlePosition.TOP -> 0.14f
                SubtitlePosition.MIDDLE -> 0.50f
                SubtitlePosition.BOTTOM -> 0.78f
                SubtitlePosition.LOWER_BOTTOM -> 0.84f
            }
            if (kotlin.math.abs(wmCy - subY) < 0.085f && wmCx in 0.16f..0.84f) {
                warnings += "Filigran, altyazı bandı (${style.position.labelTr}) ile çakışabilir."
            }
        }
        if (hasActivePartBadge) {
            val badgeRect = when (style.partBadgePosition) {
                PartBadgePosition.TOP_LEFT -> NormalizedCropRect(0.03f, 0.03f, 0.24f, 0.08f)
                PartBadgePosition.TOP_RIGHT -> NormalizedCropRect(0.73f, 0.03f, 0.24f, 0.08f)
                PartBadgePosition.BOTTOM_LEFT -> NormalizedCropRect(0.03f, 0.87f, 0.24f, 0.08f)
            }
            val ovX = minOf(wmRect.left + wmRect.width, badgeRect.left + badgeRect.width) - maxOf(wmRect.left, badgeRect.left)
            val ovY = minOf(wmRect.top + wmRect.height, badgeRect.top + badgeRect.height) - maxOf(wmRect.top, badgeRect.top)
            if (ovX > 0.01f && ovY > 0.01f) {
                warnings += "Filigran, Part rozeti (${style.partBadgePosition.labelTr}) ile yakın konumda."
            }
        }
        return warnings
    }

    /** Suggests a clean corner that does not collide with active Part badge or TOP/BOTTOM subtitles (UI hint only). */
    fun suggestNonCollidingWatermarkCorner(
        style: SubtitleStyle,
        hasActivePartBadge: Boolean
    ): com.ravnex.clip.model.WatermarkCorner {
        val occupiedByPart = if (hasActivePartBadge) {
            when (style.partBadgePosition) {
                PartBadgePosition.TOP_LEFT -> com.ravnex.clip.model.WatermarkCorner.TOP_LEFT
                PartBadgePosition.TOP_RIGHT -> com.ravnex.clip.model.WatermarkCorner.TOP_RIGHT
                PartBadgePosition.BOTTOM_LEFT -> com.ravnex.clip.model.WatermarkCorner.BOTTOM_LEFT
            }
        } else null
        val preference = if (style.enabled && style.position == SubtitlePosition.TOP) {
            listOf(
                com.ravnex.clip.model.WatermarkCorner.BOTTOM_RIGHT,
                com.ravnex.clip.model.WatermarkCorner.BOTTOM_LEFT,
                com.ravnex.clip.model.WatermarkCorner.TOP_RIGHT,
                com.ravnex.clip.model.WatermarkCorner.TOP_LEFT
            )
        } else {
            listOf(
                com.ravnex.clip.model.WatermarkCorner.TOP_RIGHT,
                com.ravnex.clip.model.WatermarkCorner.TOP_LEFT,
                com.ravnex.clip.model.WatermarkCorner.BOTTOM_RIGHT,
                com.ravnex.clip.model.WatermarkCorner.BOTTOM_LEFT
            )
        }
        return preference.firstOrNull { it != occupiedByPart } ?: com.ravnex.clip.model.WatermarkCorner.TOP_RIGHT
    }

    data class SubtitleCoverageStats(
        val cueCount: Int,
        val coveredMs: Long,
        val clipDurationMs: Long,
        val coverageRatio: Float,
        val gapCount: Int,
        val maxGapMs: Long
    )

    /** Honest diagnostic measuring subtitle timeline coverage vs silence gaps (never fabricates captions). */
    fun analyzeSubtitleCoverage(cues: List<SubtitleCue>, clipDurationMs: Long): SubtitleCoverageStats {
        val dur = clipDurationMs.coerceAtLeast(1L)
        if (cues.isEmpty()) return SubtitleCoverageStats(0, 0L, dur, 0f, 1, dur)
        val sorted = cues.sortedBy { it.startMs }
        var covered = 0L
        var gaps = 0
        var maxGap = 0L
        if (sorted.first().startMs > 300L) {
            gaps++
            maxGap = maxOf(maxGap, sorted.first().startMs)
        }
        for (i in sorted.indices) {
            val s = sorted[i].startMs.coerceIn(0L, dur)
            val e = sorted[i].endMs.coerceIn(s, dur)
            covered += (e - s)
            if (i + 1 < sorted.size) {
                val gap = (sorted[i + 1].startMs - e).coerceAtLeast(0L)
                if (gap > 250L) {
                    gaps++
                    if (gap > maxGap) maxGap = gap
                }
            }
        }
        val tailGap = (dur - sorted.last().endMs).coerceAtLeast(0L)
        if (tailGap > 300L) {
            gaps++
            if (tailGap > maxGap) maxGap = tailGap
        }
        return SubtitleCoverageStats(
            cueCount = sorted.size,
            coveredMs = covered.coerceAtMost(dur),
            clipDurationMs = dur,
            coverageRatio = (covered.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
            gapCount = gaps,
            maxGapMs = maxGap
        )
    }

    private val KINSOKU_NO_LINE_START = setOf(
        '。', '、', '，', '！', '？', '：', '；', '）', '」', '』', '】', '》', '〉',
        '・', 'ー', '々', 'っ', 'ゃ', 'ゅ', 'ょ', 'ッ', 'ャ', 'ュ', 'ョ',
        '.', ',', '!', '?', ';', ':', ')', ']', '}'
    )
    private val CJK_CLAUSE_BREAK_END = setOf('。', '、', '，', '！', '？', '：', '；', '」', '』', '】', ',', '.', '!', '?')

    fun isCjkChar(c: Char): Boolean {
        val code = c.code
        return code in 0x4E00..0x9FFF || // CJK Unified Ideographs
            code in 0x3400..0x4DBF ||    // CJK Extension A
            code in 0x3040..0x309F ||    // Hiragana
            code in 0x30A0..0x30FF ||    // Katakana
            code in 0xAC00..0xD7AF ||    // Hangul Syllables
            code in 0x3000..0x303F ||    // CJK Symbols and Punctuation
            code in 0xFF00..0xFFEF       // Fullwidth Forms
    }

    fun isRtlChar(c: Char): Boolean {
        val code = c.code
        return code in 0x0590..0x05FF || // Hebrew
            code in 0x0600..0x06FF ||    // Arabic
            code in 0x0750..0x077F ||    // Arabic Supplement
            code in 0x08A0..0x08FF ||    // Arabic Extended-A
            code in 0xFB50..0xFDFF ||    // Arabic Presentation Forms-A
            code in 0xFE70..0xFEFF       // Arabic Presentation Forms-B
    }

    fun containsCjk(text: String): Boolean {
        var cjk = 0
        for (ch in text) if (isCjkChar(ch)) {
            cjk++
            if (cjk >= 2) return true
        }
        return false
    }

    fun containsRtl(text: String): Boolean = text.any { isRtlChar(it) }

    /**
     * Tokenizes CJK text (zh-CN / ja-JP / dense ko-KR) into indivisible visual atoms:
     *  - Keeps Latin/ASCII words & numbers intact (e.g. "1080p", "RAVNEX").
     *  - Splits CJK ideographs/kana individually while gluing forbidden line-start `kinsoku` punctuation
     *    (`。、，！？：；）」』】`) onto the preceding atom so a wrapped line NEVER starts with dangling punctuation!
     */
    fun tokenizeCjkUnits(text: String): List<String> {
        val out = mutableListOf<String>()
        val asciiBuf = StringBuilder()
        fun flushAscii() {
            if (asciiBuf.isNotEmpty()) {
                out += asciiBuf.toString()
                asciiBuf.clear()
            }
        }
        for (ch in text) {
            when {
                ch.isWhitespace() -> {
                    flushAscii()
                    if (out.isNotEmpty() && !out.last().endsWith(" ")) {
                        out[out.lastIndex] = out.last() + " "
                    }
                }
                ch in KINSOKU_NO_LINE_START -> {
                    flushAscii()
                    if (out.isNotEmpty()) {
                        out[out.lastIndex] = out.last() + ch
                    } else {
                        out += ch.toString()
                    }
                }
                isCjkChar(ch) -> {
                    flushAscii()
                    out += ch.toString()
                }
                else -> asciiBuf.append(ch)
            }
        }
        flushAscii()
        return out.map { it.trimEnd() }.filter { it.isNotEmpty() }
    }

    /** True when text needs space-free CJK character wrapping (e.g. zh-CN, ja-JP, or unspaced ko-KR). */
    private fun shouldUseCjkCharWrap(cleaned: String, spaceWords: List<String>): Boolean {
        if (!containsCjk(cleaned)) return false
        // If there are very few spaces relative to CJK characters (typical Chinese/Japanese), use CJK unit wrapping!
        val cjkCount = cleaned.count { isCjkChar(it) }
        return spaceWords.size <= 2 || (cjkCount >= 6 && spaceWords.size < cjkCount / 3)
    }

    /**
     * Computes the exact rendered font size for a cue under FIXED vs DYNAMIC mode.
     *  - FIXED (default): strictly returns [baseFontPx] UNLESS a single unbreakable word exceeds [safeWidth]
     *    (in which case only the minimal unavoidable shrink is applied so zero overflow happens).
     *  - DYNAMIC (optional): smooth, tightly bounded scaling [0.90x .. 1.06x] based on line fill density,
     *    eliminating jarring size jumps!
     */
    fun resolveCueFontSizePx(
        text: String,
        baseFontPx: Float,
        safeWidth: Float,
        maxLines: Int,
        sizingMode: SubtitleSizingMode,
        measureAtSize: (String, Float) -> Float
    ): Float {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return baseFontPx
        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        val atomicTokens = if (shouldUseCjkCharWrap(cleaned, words)) tokenizeCjkUnits(cleaned) else words

        // Check if any SINGLE unbreakable word/atom exceeds safeWidth at baseFontPx
        val widestSingleWord = atomicTokens.maxOfOrNull { measureAtSize(it, baseFontPx) } ?: 0f
        if (widestSingleWord > safeWidth && widestSingleWord > 0f) {
            return (baseFontPx * (safeWidth / widestSingleWord) * 0.98f).coerceAtLeast(baseFontPx * 0.25f)
        }

        if (sizingMode == SubtitleSizingMode.FIXED) {
            // In FIXED mode, normal multi-word cues are paginated BEFORE render so font stays strictly constant!
            // If an unpaginated huge text was still passed directly (e.g. direct drawText call), ONLY shrink
            // as an overflow safety net if lines genuinely overflow maxLines * safeWidth.
            val wrapped = wrapByPixelWidth(cleaned, safeWidth, maxLines) { measureAtSize(it, baseFontPx) }
            val maxLineW = wrapped.maxOfOrNull { measureAtSize(it, baseFontPx) } ?: 0f
            return if (maxLineW <= safeWidth + 0.5f) {
                baseFontPx
            } else {
                (baseFontPx * (safeWidth / maxLineW) * 0.98f).coerceAtLeast(baseFontPx * 0.50f)
            }
        }

        // DYNAMIC mode: smooth, subtle bounded adjustment [0.90x .. 1.06x] — never drastic leaps!
        val singleLineW = measureAtSize(cleaned, baseFontPx)
        val fillRatio = singleLineW / (safeWidth * maxLines.coerceAtLeast(1))
        val dynamicMult = when {
            fillRatio <= 0.35f -> 1.06f
            fillRatio <= 0.65f -> 1.02f
            fillRatio <= 0.92f -> 0.98f
            else -> 0.90f
        }
        val target = baseFontPx * dynamicMult
        val wrapped = wrapByPixelWidth(cleaned, safeWidth, maxLines) { measureAtSize(it, target) }
        val maxW = wrapped.maxOfOrNull { measureAtSize(it, target) } ?: 0f
        return if (maxW <= safeWidth + 0.5f) target else (target * (safeWidth / maxW) * 0.98f).coerceAtLeast(baseFontPx * 0.55f)
    }

    /**
     * V4.6 Strict 4-Mode Subtitle Text Resolver (§7.A — shared identically by Preview, Renderer, and JVM tests!):
     *  - OFF (`!style.enabled`) -> empty (ZERO burned subtitle).
     *  - ORIGINAL_ONLY -> `cue.text` only.
     *  - TARGET_ONLY (`TRANSLATED_ONLY`) -> `cue.translatedText` ONLY (NEVER silently falls back to original language!).
     *  - DUAL_BILINGUAL -> original + translated (deduplicates identical text when source == target!).
     */
    fun resolveDisplayTexts(cue: SubtitleCue, style: SubtitleStyle): Pair<String, String> {
        if (!style.enabled) return "" to ""
        return when (style.translationMode) {
            TranslationDisplayMode.ORIGINAL_ONLY -> cue.text.trim() to ""
            TranslationDisplayMode.TRANSLATED_ONLY -> cue.translatedText?.trim().orEmpty() to ""
            TranslationDisplayMode.DUAL_BILINGUAL -> {
                val orig = cue.text.trim()
                val tr = cue.translatedText?.trim().orEmpty()
                val second = if (tr.isNotEmpty() && !tr.equals(orig, ignoreCase = true)) tr else ""
                orig to second
            }
        }
    }

    /**
     * V4.5 / V4.6 Fixed-Size Natural Speech-Group Paginator (Turkish, Latin, Cyrillic, Arabic RTL & CJK-aware):
     * Splits any cue that would overflow [maxLines] lines at the chosen fixed font size into sequential
     * natural sub-cues, strictly preserving real per-word timestamps (`hasRealWordTimestamps`) in original mode
     * and paginating `translatedText` directly (with cue-level timing, never fake translated word timing) in `TRANSLATED_ONLY` mode!
     */
    fun paginateCuesByPixelWidth(
        cues: List<SubtitleCue>,
        safeWidth: Float,
        maxLines: Int = 2,
        translationMode: TranslationDisplayMode = TranslationDisplayMode.ORIGINAL_ONLY,
        measureWidth: (String) -> Float
    ): List<SubtitleCue> {
        if (cues.isEmpty()) return emptyList()
        val limitLines = maxLines.coerceIn(1, 3)
        val isTranslatedOnly = translationMode == TranslationDisplayMode.TRANSLATED_ONLY
        val out = mutableListOf<SubtitleCue>()

        for (cue in cues) {
            val rawSource = if (isTranslatedOnly) cue.translatedText.orEmpty() else cue.text
            val cleaned = rawSource.replace(Regex("\\s+"), " ").trim()
            if (cleaned.isEmpty()) continue

            // Fast path: already fits cleanly in <= limitLines at the exact fixed font size!
            val testLines = wrapByPixelWidth(cleaned, safeWidth, limitLines, measureWidth)
            val fitsCleanly = testLines.size <= limitLines && testLines.all { measureWidth(it) <= safeWidth + 0.5f }
            if (fitsCleanly) {
                out += cue
                continue
            }

            val spaceTokens = cleaned.split(' ').filter { it.isNotEmpty() }
            val isCjkUnspaced = shouldUseCjkCharWrap(cleaned, spaceTokens)
            val rawTokens = if (isCjkUnspaced) tokenizeCjkUnits(cleaned) else spaceTokens
            val joinSep = if (isCjkUnspaced) "" else " "
            if (rawTokens.size <= 1) {
                out += cue
                continue
            }
            val timedWords: List<SubtitleWord> = if (!isTranslatedOnly && !isCjkUnspaced && cue.words.size == rawTokens.size) {
                cue.words
            } else if (!isTranslatedOnly && !isCjkUnspaced && cue.words.isNotEmpty() && cue.hasRealWordTimestamps) {
                cue.words
            } else {
                val dur = (cue.endMs - cue.startMs).coerceAtLeast(250L)
                val totalWeight = rawTokens.sumOf { it.length.coerceAtLeast(1) }.toDouble()
                var cursor = cue.startMs.toDouble()
                rawTokens.map { tok ->
                    val share = (tok.length.coerceAtLeast(1) / totalWeight) * dur
                    val s = cursor.toLong()
                    cursor += share
                    val e = cursor.toLong().coerceAtLeast(s + 70L)
                    SubtitleWord(tok, s, e)
                }
            }

            val pages = mutableListOf<MutableList<SubtitleWord>>()
            var curPage = mutableListOf<SubtitleWord>()

            fun pageFits(words: List<SubtitleWord>): Boolean {
                if (words.size <= 1) return true
                val candidate = words.joinToString(joinSep) { it.text }
                val wrapped = wrapByPixelWidth(candidate, safeWidth, limitLines, measureWidth)
                return wrapped.size <= limitLines && wrapped.all { measureWidth(it) <= safeWidth + 0.5f }
            }

            for (w in timedWords) {
                val probe = curPage + w
                if (curPage.isNotEmpty() && !pageFits(probe)) {
                    val lastTokNorm = curPage.last().text.lowercase(TR_LOCALE).trimEnd(',', '.', '!', '?', ';', ':')
                    if (!isCjkUnspaced && curPage.size >= 3 && lastTokNorm in TURKISH_GLUE_WORDS) {
                        val carry = curPage.removeAt(curPage.lastIndex)
                        pages += curPage
                        curPage = mutableListOf(carry, w)
                    } else {
                        pages += curPage
                        curPage = mutableListOf(w)
                    }
                } else {
                    curPage += w
                }
            }
            if (curPage.isNotEmpty()) pages += curPage

            // Anti-orphan page balance: if the final page has a single lone word/char, try borrowing 1 unit from previous page
            if (pages.size >= 2 && pages.last().size == 1 && pages[pages.lastIndex - 1].size >= 3) {
                val prev = pages[pages.lastIndex - 1]
                val borrowed = prev.last()
                val candLast = listOf(borrowed) + pages.last()
                if (pageFits(candLast)) {
                    prev.removeAt(prev.lastIndex)
                    pages.last().add(0, borrowed)
                }
            }

            val trText = if (isTranslatedOnly) null else cue.translatedText?.trim()?.takeIf { it.isNotEmpty() }
            val trIsCjk = trText != null && shouldUseCjkCharWrap(trText, trText.split(Regex("\\s+")).filter { it.isNotEmpty() })
            val trUnits = if (trText == null) emptyList() else if (trIsCjk) tokenizeCjkUnits(trText) else trText.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val trJoin = if (trIsCjk) "" else " "
            var trCursor = 0

            pages.forEachIndexed { pIdx, pageWords ->
                val pText = pageWords.joinToString(joinSep) { it.text }.trim()
                val pStart = if (pIdx == 0 && !cue.hasRealWordTimestamps) cue.startMs else pageWords.first().startMs
                var pEnd = if (pIdx == pages.lastIndex && !cue.hasRealWordTimestamps) cue.endMs else pageWords.last().endMs.coerceAtLeast(pStart + 180L)
                if (pIdx < pages.lastIndex) {
                    val nextPageStart = pages[pIdx + 1].first().startMs
                    val gap = nextPageStart - pEnd
                    if (gap in 1L..240L) {
                        pEnd = (nextPageStart - 15L).coerceAtLeast(pEnd)
                    }
                }
                if (isTranslatedOnly) {
                    out += SubtitleCue(
                        startMs = pStart,
                        endMs = pEnd.coerceAtLeast(pStart + 180L),
                        text = cue.text,
                        translatedText = pText,
                        speakerLabel = cue.speakerLabel,
                        words = emptyList(),
                        hasRealWordTimestamps = false
                    )
                } else {
                    val pTranslated = if (trUnits.isNotEmpty()) {
                        val share = ((pageWords.size.toFloat() / timedWords.size.coerceAtLeast(1)) * trUnits.size).toInt().coerceAtLeast(1)
                        val endTr = if (pIdx == pages.lastIndex) trUnits.size else (trCursor + share).coerceAtMost(trUnits.size)
                        val slice = if (trCursor < endTr) trUnits.subList(trCursor, endTr).joinToString(trJoin) else ""
                        trCursor = endTr
                        slice.ifBlank { null }
                    } else null

                    out += SubtitleCue(
                        startMs = pStart,
                        endMs = pEnd.coerceAtLeast(pStart + 180L),
                        text = pText,
                        translatedText = pTranslated,
                        speakerLabel = cue.speakerLabel,
                        words = if (isCjkUnspaced) emptyList() else pageWords.toList(),
                        hasRealWordTimestamps = if (isCjkUnspaced) false else cue.hasRealWordTimestamps
                    )
                }
            }
        }
        return SubtitleParser.enforceNonOverlapping(out)
    }

    /**
     * Single source of truth for active cue lookup across Preview, GPU Burn-In, and JVM tests.
     * Strictly returns `null` before `cue.startMs` and after `cue.endMs` (zero pre-roll ghost display!).
     */
    fun findActiveCue(cues: List<SubtitleCue>, clipTimeMs: Long): SubtitleCue? =
        cues.firstOrNull { clipTimeMs >= it.startMs && clipTimeMs <= it.endMs }

    /**
     * Single source of truth for active word index highlight across Preview, GPU Burn-In, and JVM tests:
     *  - Disabled in `TRANSLATED_ONLY`, when `!cue.hasRealWordTimestamps`, or when animations are OFF.
     *  - Strictly returns `-1` before `words.first().startMs` (never pre-highlights word 0 during silence!).
     */
    fun resolveActiveWordIndex(cue: SubtitleCue, style: SubtitleStyle, clipTimeMs: Long): Int {
        if (!style.enabled || !cue.hasRealWordTimestamps || cue.words.isEmpty()) return -1
        if (style.translationMode == TranslationDisplayMode.TRANSLATED_ONLY) return -1
        val animOff = style.animation == SubtitleAnimation.NONE && !style.wordHighlightAnimation
        val useWordAnim = !animOff && (style.wordHighlightAnimation ||
            style.animation == SubtitleAnimation.WORD_HIGHLIGHT ||
            style.animation == SubtitleAnimation.KARAOKE_POP)
        if (!useWordAnim) return -1
        if (clipTimeMs < cue.words.first().startMs) return -1
        return cue.words.indexOfFirst { clipTimeMs in it.startMs..it.endMs }
            .takeIf { it >= 0 }
            ?: cue.words.indexOfLast { clipTimeMs >= it.startMs }.coerceAtLeast(-1)
    }

    /**
     * Wraps [text] using exact measured pixel widths up to [maxPixelWidth] and [maxLines].
     *  - Latin / Turkish / Cyrillic / Arabic / Korean (spaced): word-boundary balanced anti-orphan wrapping.
     *  - CJK (Simplified Chinese zh-CN, Japanese ja-JP, unspaced Korean): character & kinsoku-aware balanced wrapping
     *    so lines NEVER overflow and NEVER start with forbidden CJK punctuation (`。、，！？：；）」』】`)!
     */
    fun wrapByPixelWidth(
        text: String,
        maxPixelWidth: Float,
        maxLines: Int = 2,
        measureWidth: (String) -> Float
    ): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        if (maxLines <= 1) return listOf(cleaned)

        // Fits comfortably on 1 single line -> NEVER break early!
        if (measureWidth(cleaned) <= maxPixelWidth) return listOf(cleaned)

        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        if (shouldUseCjkCharWrap(cleaned, words)) {
            return wrapCjkByPixelWidth(cleaned, maxPixelWidth, maxLines, measureWidth)
        }
        if (words.size == 1) return listOf(cleaned)

        // V4 Anti-Orphan & Turkish Clause-Aware Balanced 2-Line Split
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
                val orphanPenalty = when {
                    words.size >= 3 && l2Words.size == 1 -> maxPixelWidth * 0.70f
                    words.size >= 3 && l1Words.size == 1 -> maxPixelWidth * 0.45f
                    else -> 0f
                }
                val l1LastClean = l1Words.last().lowercase(TR_LOCALE).trimEnd(',', '.', '!', '?', ';', ':')
                val gluePenalty = if (l1LastClean in TURKISH_GLUE_WORDS) maxPixelWidth * 0.28f else 0f
                val punctBonus = if (l1Words.last().lastOrNull() in setOf(',', ';', ':', '.', '!', '?')) -maxPixelWidth * 0.16f else 0f
                val cost = balanceDiff + orphanPenalty + gluePenalty + punctBonus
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

        // Greedy pixel wrap up to maxLines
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

        if (lines.size > maxLines) {
            return rebalanceWordCount(words, maxLines)
        }
        return lines
    }

    private fun wrapCjkByPixelWidth(
        cleaned: String,
        maxPixelWidth: Float,
        maxLines: Int,
        measureWidth: (String) -> Float
    ): List<String> {
        val units = tokenizeCjkUnits(cleaned)
        if (units.size <= 1) return listOf(cleaned)

        // Balanced 2-line split respecting kinsoku atoms & clause punctuation
        var bestSplit = -1
        var bestCost = Float.MAX_VALUE
        for (i in 1 until units.size) {
            val l1 = units.subList(0, i).joinToString("")
            val l2 = units.subList(i, units.size).joinToString("")
            val w1 = measureWidth(l1)
            val w2 = measureWidth(l2)
            if (w1 <= maxPixelWidth && w2 <= maxPixelWidth) {
                val diff = abs(w1 - w2)
                val orphan = if (units.size >= 5 && (i == 1 || units.size - i == 1)) maxPixelWidth * 0.65f else 0f
                val clauseBonus = if (l1.lastOrNull() in CJK_CLAUSE_BREAK_END) -maxPixelWidth * 0.18f else 0f
                val cost = diff + orphan + clauseBonus
                if (cost < bestCost) {
                    bestCost = cost
                    bestSplit = i
                }
            }
        }
        if (bestSplit > 0) {
            return listOf(
                units.subList(0, bestSplit).joinToString(""),
                units.subList(bestSplit, units.size).joinToString("")
            )
        }

        // Greedy CJK pixel wrap up to maxLines
        val lines = mutableListOf<String>()
        val cur = StringBuilder()
        for (u in units) {
            val cand = cur.toString() + u
            if (cur.isNotEmpty() && measureWidth(cand) > maxPixelWidth) {
                lines += cur.toString()
                cur.clear()
            }
            cur.append(u)
        }
        if (cur.isNotEmpty()) lines += cur.toString()

        if (lines.size > maxLines) {
            val target = maxLines.coerceIn(1, units.size)
            val perLine = (units.size.toFloat() / target).coerceAtLeast(1f)
            val rebalanced = mutableListOf<String>()
            var idx = 0
            for (l in 0 until target) {
                val endIdx = if (l == target - 1) units.size else ((l + 1) * perLine).toInt().coerceIn(idx + 1, units.size - (target - l - 1))
                rebalanced += units.subList(idx, endIdx).joinToString("")
                idx = endIdx
            }
            return rebalanced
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
     * Computes independent centered X coordinate for EVERY line respecting format-specific safe areas.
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

        val safe = FormatSafeArea.forCanvas(canvasWidth, canvasHeight)
        val secondaryGap = if (primaryLines.isNotEmpty() && secondaryLines.isNotEmpty()) lineHeight * 0.20f else 0f
        val totalBlockHeight = allEntries.size * lineHeight + secondaryGap

        val anchorTop = if (customVerticalY != null) {
            canvasHeight * customVerticalY.coerceIn(0.08f, 0.92f) - totalBlockHeight / 2f
        } else {
            when (position) {
                SubtitlePosition.TOP -> canvasHeight * safe.topAnchorFraction
                SubtitlePosition.MIDDLE -> (canvasHeight - totalBlockHeight) / 2f
                SubtitlePosition.BOTTOM -> canvasHeight * safe.bottomAnchorFraction - totalBlockHeight
                SubtitlePosition.LOWER_BOTTOM -> canvasHeight * safe.lowerBottomAnchorFraction - totalBlockHeight
            }
        }
        val clampPad = canvasHeight * safe.verticalEdgeClampFraction
        val startTop = anchorTop.coerceIn(
            clampPad,
            (canvasHeight - totalBlockHeight - clampPad).coerceAtLeast(0f)
        )

        val hShift = canvasWidth * horizontalOffsetFraction.coerceIn(-0.15f, 0.15f)
        val textHeight = descent - ascent
        val out = mutableListOf<MeasuredSubtitleLine>()
        var cursorY = startTop
        var addedGap = false
        val sideClamp = canvasWidth * ((1f - safe.horizontalSafeFraction) * 0.35f).coerceAtLeast(0.03f)

        for ((lineText, isSecondary) in allEntries) {
            if (isSecondary && primaryLines.isNotEmpty() && !addedGap) {
                cursorY += secondaryGap
                addedGap = true
            }
            val w = measureWidth(lineText, isSecondary)
            val centeredX = ((canvasWidth - w) / 2f + hShift)
                .coerceIn(sideClamp, (canvasWidth - sideClamp - w).coerceAtLeast(sideClamp))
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
 * Unified V4 Subtitle Renderer used identically for live WYSIWYG Preview AND final GPU MP4 burn-in.
 * V4 Highlights:
 *  - Default FIXED font size mode + natural speech-group pagination (zero shrink/grow jumps!)
 *  - Short-edge multi-format scaling & per-aspect safe areas (9:16, 16:9, 1:1, 4:5, 4:3, 3:4, 21:9, Original)
 *  - 26 distinct studio presets, active word pill highlight, honest speaker color coding (only when labeled),
 *    independent per-line horizontal centering, and FPS-stable smooth animations (fully disableable!).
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
    private val activeWordBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val speakerPalette = intArrayOf(
        Color.WHITE,
        Color.rgb(255, 232, 120),
        Color.rgb(138, 232, 255),
        Color.rgb(176, 255, 170)
    )

    fun findActiveCue(cues: List<SubtitleCue>, clipTimeMs: Long): SubtitleCue? =
        SubtitleLayoutMath.findActiveCue(cues, clipTimeMs)

    /**
     * Pre-paginates a clip's cues for [canvasWidth] × [canvasHeight] so EVERY cue renders cleanly
     * inside `style.maxLines` at the exact fixed font size without ever shrinking long sentences!
     */
    fun prepareCuesForCanvas(cues: List<SubtitleCue>, canvasWidth: Int, canvasHeight: Int): List<SubtitleCue> {
        if (!style.enabled || cues.isEmpty() || canvasWidth <= 0 || canvasHeight <= 0) return cues
        val w = canvasWidth.toFloat()
        val h = canvasHeight.toFloat()
        val safe = FormatSafeArea.forCanvas(w, h)
        val safeWidth = w * safe.horizontalSafeFraction
        val baseSize = SubtitleLayoutMath.effectiveBaseFontPx(style.textSizePx, w, h)

        fillPaint.typeface = Typeface.create(style.fontFamily.androidFamily, style.fontFamily.styleFlags)
        fillPaint.textSize = baseSize

        return SubtitleLayoutMath.paginateCuesByPixelWidth(
            cues = cues,
            safeWidth = safeWidth,
            maxLines = style.maxLines.coerceIn(1, 3),
            translationMode = style.translationMode
        ) { fillPaint.measureText(it) }
    }

    /**
     * Opt-in Series Part badge overlay (ONLY called when user explicitly enables
     * `burnPartBadgeOnVideo`; default OFF — NEVER burns unsolicited overlays or watermarks!).
     * Honors `partBadgePosition` (TOP_LEFT / TOP_RIGHT / BOTTOM_LEFT), `partBadgeSizeScale`,
     * `partBadgeTextColor`, and `partBadgeBgColor`, with automatic TOP/BOTTOM subtitle collision avoidance.
     */
    fun drawPartBadge(canvas: Canvas, partLabel: String) {
        val clean = partLabel.trim().take(24)
        if (clean.isEmpty()) return
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val scale = SubtitleLayoutMath.shortEdgeScale(w, h) * style.partBadgeSizeScale.coerceIn(0.75f, 1.45f)
        val badgeTextColor = style.partBadgeTextColor
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            textSize = 36f * scale
            color = badgeTextColor
            textAlign = Paint.Align.LEFT
        }
        val bgRgb = style.partBadgeBgColor
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, Color.red(bgRgb), Color.green(bgRgb), Color.blue(bgRgb))
        }
        val textW = badgePaint.measureText(clean)
        val fm = badgePaint.fontMetrics
        val textH = fm.descent - fm.ascent
        val padX = 20f * scale
        val padY = 10f * scale
        val norm = SubtitleLayoutMath.computePartBadgeRect(
            canvasW = w,
            canvasH = h,
            textWidthPx = textW,
            textHeightPx = textH,
            padX = padX,
            padY = padY,
            style = style
        )
        val left = norm.left * w
        val top = norm.top * h
        val rect = RectF(left, top, (norm.left + norm.width) * w, (norm.top + norm.height) * h)
        canvas.drawRoundRect(rect, 14f * scale, 14f * scale, pillPaint)
        canvas.drawText(clean, left + padX, top + padY - fm.ascent, badgePaint)
    }

    @Volatile
    private var cachedLogoPath: String = ""
    @Volatile
    private var cachedLogoBitmap: Bitmap? = null

    private fun loadCachedLogoBitmap(path: String): Bitmap? {
        if (path.isBlank()) return null
        if (path == cachedLogoPath && cachedLogoBitmap != null && cachedLogoBitmap?.isRecycled == false) {
            return cachedLogoBitmap
        }
        val f = java.io.File(path)
        if (!f.isFile || f.length() < 64L || f.length() > 12L * 1024L * 1024L) return null
        val decoded = runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return null
        cachedLogoPath = path
        cachedLogoBitmap = decoded
        return decoded
    }

    /**
     * V4.9 / V4.9+ Opt-in Personal Watermark & Brand Studio (§11):
     * Strictly OFF by default (`enabled == false` or empty text+logo or opacity == 0 draws ZERO pixels!).
     * Supports TEXT, transparent PNG LOGO, TEXT_AND_LOGO, 9-point + free drag (X, Y), rotation, font, outline,
     * full 0..100% opacity, time window, and subtle fade-in/out.
     */
    fun drawPersonalWatermark(
        canvas: Canvas,
        hasActivePartBadge: Boolean = false,
        clipTimeMs: Long = 0L,
        clipDurationMs: Long = Long.MAX_VALUE
    ) {
        val wm = style.personalWatermark
        if (!wm.isEffectivelyActive) return
        val temporalAlpha = wm.temporalAlphaAt(clipTimeMs, clipDurationMs)
        if (temporalAlpha <= 0.002f) return
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val wantText = wm.contentType != com.ravnex.clip.model.WatermarkContentType.LOGO && wm.sanitizedText.isNotEmpty()
        val wantLogo = wm.contentType != com.ravnex.clip.model.WatermarkContentType.TEXT && wm.hasValidLogoPath
        val logoBmp = if (wantLogo) loadCachedLogoBitmap(wm.logoFilePath) else null
        val clean = if (wantText) wm.sanitizedText else ""
        if (clean.isEmpty() && logoBmp == null) return

        val baseScale = SubtitleLayoutMath.shortEdgeScale(w, h)
        val scale = baseScale * wm.sizeScale.coerceIn(0.65f, 1.60f)
        val effectiveOpacity = (wm.opacity.coerceIn(0f, 1f) * temporalAlpha).coerceIn(0f, 1f)
        val alphaInt = (effectiveOpacity * 255f).toInt().coerceIn(0, 255)
        if (alphaInt <= 0) return

        val baseRgb = wm.colorArgb
        val tf = Typeface.create(wm.fontFamily.androidFamily, wm.fontFamily.styleFlags)
        val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = tf
            textSize = 28f * scale
            color = Color.argb(alphaInt, Color.red(baseRgb), Color.green(baseRgb), Color.blue(baseRgb))
            textAlign = Paint.Align.LEFT
            if (wm.shadowEnabled) {
                val shadowAlpha = (alphaInt * 0.65f).toInt().coerceIn(8, 160)
                setShadowLayer(4f * scale, 1.5f * scale, 1.5f * scale, Color.argb(shadowAlpha, 0, 0, 0))
            }
        }
        val outlinePaint = if (wm.outlineEnabled) {
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = tf
                textSize = wmPaint.textSize
                style = Paint.Style.STROKE
                strokeWidth = 3.2f * scale
                strokeJoin = Paint.Join.ROUND
                color = Color.argb(alphaInt, Color.red(wm.outlineColorArgb), Color.green(wm.outlineColorArgb), Color.blue(wm.outlineColorArgb))
                textAlign = Paint.Align.LEFT
            }
        } else null

        var finalTextW = 0f
        var textH = 0f
        var ascent = 0f
        if (clean.isNotEmpty()) {
            val maxTextW = w * 0.68f
            val measuredW = wmPaint.measureText(clean)
            if (measuredW > maxTextW && measuredW > 1f) {
                val shrunk = (wmPaint.textSize * (maxTextW / measuredW)).coerceAtLeast(14f * baseScale)
                wmPaint.textSize = shrunk
                outlinePaint?.textSize = shrunk
            }
            finalTextW = wmPaint.measureText(clean)
            val fm = wmPaint.fontMetrics
            textH = fm.descent - fm.ascent
            ascent = fm.ascent
        }

        var logoDrawW = 0f
        var logoDrawH = 0f
        if (logoBmp != null && logoBmp.width > 0 && logoBmp.height > 0) {
            val targetH = (56f * baseScale * wm.logoScale.coerceIn(0.5f, 2.0f)).coerceIn(22f, h * 0.16f)
            val ratio = logoBmp.width.toFloat() / logoBmp.height.toFloat()
            logoDrawH = targetH
            logoDrawW = (targetH * ratio).coerceIn(20f, w * 0.34f)
            if (logoDrawW >= w * 0.34f && ratio > 0.01f) {
                logoDrawH = logoDrawW / ratio
            }
        }

        val gapPx = if (logoDrawW > 0f && finalTextW > 0f) 10f * baseScale else 0f
        val totalBoxW = (logoDrawW + gapPx + finalTextW).coerceAtLeast(1f)
        val totalBoxH = maxOf(logoDrawH, textH).coerceAtLeast(1f)

        val norm = SubtitleLayoutMath.computePersonalWatermarkRect(
            canvasW = w,
            canvasH = h,
            textWidthPx = totalBoxW,
            textHeightPx = totalBoxH,
            style = style,
            hasActivePartBadge = hasActivePartBadge
        ) ?: return

        val left = norm.left * w
        val top = norm.top * h
        val centerX = left + totalBoxW * 0.5f
        val centerY = top + totalBoxH * 0.5f

        canvas.save()
        if (kotlin.math.abs(wm.rotationDeg) > 0.2f) {
            canvas.rotate(wm.rotationDeg.coerceIn(-45f, 45f), centerX, centerY)
        }
        var cursorX = left
        if (logoBmp != null && logoDrawW > 0f && logoDrawH > 0f) {
            val logoTop = top + (totalBoxH - logoDrawH) * 0.5f
            val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = alphaInt
            }
            canvas.drawBitmap(
                logoBmp,
                null,
                RectF(cursorX, logoTop, cursorX + logoDrawW, logoTop + logoDrawH),
                logoPaint
            )
            cursorX += logoDrawW + gapPx
        }
        if (clean.isNotEmpty()) {
            val textTop = top + (totalBoxH - textH) * 0.5f
            val baseline = textTop - ascent
            outlinePaint?.let { canvas.drawText(clean, cursorX, baseline, it) }
            canvas.drawText(clean, cursorX, baseline, wmPaint)
        }
        canvas.restore()
    }

    /** Returns the exact pixel font size that will be drawn for [cue] on [canvasWidth] × [canvasHeight] (testable!). */
    fun measureRenderedFontSizePx(canvasWidth: Int, canvasHeight: Int, cue: SubtitleCue): Float {
        val w = canvasWidth.toFloat()
        val h = canvasHeight.toFloat()
        val safe = FormatSafeArea.forCanvas(w, h)
        val safeWidth = w * safe.horizontalSafeFraction
        val baseSize = SubtitleLayoutMath.effectiveBaseFontPx(style.textSizePx, w, h)
        val tf = Typeface.create(style.fontFamily.androidFamily, style.fontFamily.styleFlags)
        fillPaint.typeface = tf
        val (primary, _) = resolveTexts(cue)
        return SubtitleLayoutMath.resolveCueFontSizePx(
            text = primary,
            baseFontPx = baseSize,
            safeWidth = safeWidth,
            maxLines = style.maxLines.coerceIn(1, 3),
            sizingMode = style.sizingMode
        ) { str, sz ->
            fillPaint.textSize = sz
            fillPaint.measureText(str)
        }
    }

    fun drawCue(canvas: Canvas, cue: SubtitleCue, clipTimeMs: Long = cue.startMs) {
        if (!style.enabled) return
        val (primaryText, secondaryText) = resolveTexts(cue)
        if (primaryText.isBlank() && secondaryText.isBlank()) return

        val activeWordIndex = SubtitleLayoutMath.resolveActiveWordIndex(cue, style, clipTimeMs)
        val entryProgress = ((clipTimeMs - cue.startMs).coerceAtLeast(0L) / 140f).coerceIn(0f, 1f)
        val alphaMultiplier = if (style.animation == SubtitleAnimation.SOFT_FADE) entryProgress else 1f
        val speakerColorOverride = resolveHonestSpeakerColor(cue.speakerLabel)

        drawText(canvas, primaryText, secondaryText, activeWordIndex, alphaMultiplier, speakerColorOverride)
    }

    fun draw(canvas: Canvas, text: String) {
        if (!style.enabled || text.isBlank()) return
        drawText(canvas, text, "", -1, 1f, null)
    }

    fun renderToBitmap(
        width: Int,
        height: Int,
        cue: SubtitleCue?,
        clipTimeMs: Long,
        reusableBitmap: Bitmap? = null,
        partBadgeLabel: String? = null,
        clipDurationMs: Long = Long.MAX_VALUE
    ): Bitmap {
        val bmp = if (reusableBitmap != null && reusableBitmap.width == width && reusableBitmap.height == height) {
            reusableBitmap.eraseColor(Color.TRANSPARENT)
            reusableBitmap
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        val canvas = Canvas(bmp)
        if (cue != null) drawCue(canvas, cue, clipTimeMs)
        val hasBadge = !partBadgeLabel.isNullOrBlank()
        partBadgeLabel?.takeIf { it.isNotBlank() }?.let { drawPartBadge(canvas, it) }
        if (style.personalWatermark.isEffectivelyActive) {
            drawPersonalWatermark(
                canvas = canvas,
                hasActivePartBadge = hasBadge,
                clipTimeMs = clipTimeMs,
                clipDurationMs = clipDurationMs
            )
        }
        return bmp
    }

    private fun resolveHonestSpeakerColor(speakerLabel: String?): Int? {
        if (!style.speakerColorCoding) return null
        val clean = speakerLabel?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val idx = (abs(clean.lowercase(Locale.ROOT).hashCode()) % speakerPalette.size)
        return speakerPalette[idx]
    }

    private fun resolveTexts(cue: SubtitleCue): Pair<String, String> =
        SubtitleLayoutMath.resolveDisplayTexts(cue, style)

    private fun drawText(
        canvas: Canvas,
        primaryText: String,
        secondaryText: String,
        activeWordIndex: Int,
        alphaMultiplier: Float,
        speakerColorOverride: Int?
    ) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val safe = FormatSafeArea.forCanvas(w, h)
        val scaleFactor = SubtitleLayoutMath.shortEdgeScale(w, h)
        val safeWidth = w * safe.horizontalSafeFraction
        val maxLines = style.maxLines.coerceIn(1, 3)

        val tf = Typeface.create(style.fontFamily.androidFamily, style.fontFamily.styleFlags)
        fillPaint.typeface = tf
        highlightPaint.typeface = tf
        strokePaint.typeface = tf
        secondaryFillPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        secondaryStrokePaint.typeface = secondaryFillPaint.typeface

        val baseSize = SubtitleLayoutMath.effectiveBaseFontPx(style.textSizePx, w, h)
        val primarySize = if (primaryText.isNotBlank()) {
            SubtitleLayoutMath.resolveCueFontSizePx(
                text = primaryText,
                baseFontPx = baseSize,
                safeWidth = safeWidth,
                maxLines = maxLines,
                sizingMode = style.sizingMode
            ) { str, sz ->
                fillPaint.textSize = sz
                fillPaint.measureText(str)
            }
        } else baseSize

        fillPaint.textSize = primarySize
        secondaryFillPaint.textSize = primarySize * 0.80f

        val primaryLines = if (primaryText.isNotBlank()) {
            SubtitleLayoutMath.wrapByPixelWidth(primaryText, safeWidth, maxLines) { fillPaint.measureText(it) }
        } else emptyList()
        val secondaryLines = if (secondaryText.isNotBlank()) {
            SubtitleLayoutMath.wrapByPixelWidth(secondaryText, safeWidth, 2) { secondaryFillPaint.measureText(it) }
        } else emptyList()
        if (primaryLines.isEmpty() && secondaryLines.isEmpty()) return

        val alphaByte = (255f * alphaMultiplier.coerceIn(0f, 1f)).toInt()
        val strokeW = if (style.strokeWidthPx <= 0.1f) 0f
        else (style.strokeWidthPx * scaleFactor * (primarySize / (60f * scaleFactor).coerceAtLeast(1f))).coerceAtLeast(1.4f * scaleFactor)

        val resolvedTextColor = speakerColorOverride ?: style.textColor
        fillPaint.color = withAlpha(resolvedTextColor, alphaByte)
        highlightPaint.textSize = primarySize
        highlightPaint.color = withAlpha(if (style.highlightBoxActiveWord) Color.WHITE else style.highlightColor, alphaByte)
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
        activeWordBoxPaint.color = withAlpha(style.highlightColor, (235f * alphaMultiplier).toInt())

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

            val drawWholeConnectedLine = SubtitleLayoutMath.containsRtl(line.text) ||
                (SubtitleLayoutMath.containsCjk(line.text) && line.words.size <= 2)
            if (line.isSecondaryTranslation) {
                if (strokeW > 0f) canvas.drawText(line.text, line.x, line.baselineY, secondaryStrokePaint)
                canvas.drawText(line.text, line.x, line.baselineY, secondaryFillPaint)
            } else if (!drawWholeConnectedLine && activeWordIndex >= 0 && line.words.isNotEmpty()) {
                var cursorX = line.x
                line.words.forEachIndexed { idxInLine, word ->
                    val isActive = globalWordCounter == activeWordIndex
                    val ww = fillPaint.measureText(word)
                    if (isActive && style.highlightBoxActiveWord) {
                        val wordPadX = primarySize * 0.14f
                        val wordRect = RectF(
                            (cursorX - wordPadX).coerceAtLeast(w * 0.02f),
                            line.topY + padY * 0.55f,
                            (cursorX + ww + wordPadX).coerceAtMost(w * 0.98f),
                            line.topY + line.lineHeight - padY * 0.55f
                        )
                        canvas.drawRoundRect(wordRect, cornerRadius * 0.85f, cornerRadius * 0.85f, activeWordBoxPaint)
                    }
                    if (isActive && karaokePop) {
                        // Subtle active-word emphasis strictly bounded by available space so long words NEVER collide!
                        val maxSafeScale = if (line.words.size > 1 && ww > 1f) {
                            (1f + (spaceW * 0.72f) / ww).coerceIn(1.01f, 1.05f)
                        } else 1.05f
                        canvas.save()
                        val pivotX = cursorX + ww / 2f
                        val pivotY = line.baselineY - primarySize * 0.32f
                        canvas.scale(maxSafeScale, maxSafeScale, pivotX, pivotY)
                        if (strokeW > 0f) canvas.drawText(word, cursorX, line.baselineY, strokePaint)
                        canvas.drawText(word, cursorX, line.baselineY, highlightPaint)
                        canvas.restore()
                    } else {
                        if (strokeW > 0f && !(isActive && style.highlightBoxActiveWord)) {
                            canvas.drawText(word, cursorX, line.baselineY, strokePaint)
                        }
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

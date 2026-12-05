package com.ravnex.clip.director

import com.ravnex.clip.model.NormalizedCropRect
import kotlin.math.sqrt

/**
 * Result of multi-frame persistent source black-bar (letterbox / pillarbox) detection.
 */
data class ActiveContentAreaResult(
    val activeRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f),
    val hasLetterbox: Boolean = false,
    val hasPillarbox: Boolean = false,
    val topBarRatio: Float = 0f,
    val bottomBarRatio: Float = 0f,
    val leftBarRatio: Float = 0f,
    val rightBarRatio: Float = 0f,
    val framesAnalyzed: Int = 0,
    val validNonBlackFrames: Int = 0
) {
    val hasAnyBlackBars: Boolean get() = hasLetterbox || hasPillarbox
    val activeAreaRatio: Float get() = (activeRect.width * activeRect.height).coerceIn(0f, 1f)
}

/**
 * V4.7 Pure-Kotlin Persistent Source Active Area Detector (100% JVM unit-testable):
 *  - Detects baked-in letterbox (top/bottom) and pillarbox (left/right) black bars across multiple frames.
 *  - Strictly distinguishes real baked-in black matte bars from:
 *      * Fade-to-black transitions (entirely dark frames are excluded from bar voting)
 *      * Dark night scenes / textured studio backgrounds (requires uniform low-variance black strips
 *        present on >= 75% of valid frames PLUS a distinct brightness/texture step at the inner seam)
 *  - Returns a conservative [NormalizedCropRect] strictly inside `[0..1]` so SmartCrop, LayoutDirector,
 *    FIT, and BLUR_BG never waste vertical screen space on source black bars!
 */
object SourceActiveAreaDetector {

    private const val FULL_FRAME_BLACK_MEAN_MAX = 18f
    private const val LINE_MEAN_LUMA_MAX = 18f
    private const val LINE_P95_LUMA_MAX = 32f
    private const val LINE_STD_MAX = 10.5f
    private const val MIN_BAR_FRACTION = 0.035f
    private const val MAX_BAR_FRACTION = 0.34f
    private const val MIN_ACTIVE_WIDTH = 0.44f
    private const val MIN_ACTIVE_HEIGHT = 0.40f
    private const val SEAM_CONTRAST_MIN_DELTA = 12f
    private const val SEAM_INTERIOR_STD_MIN = 8.5f
    private const val SEAM_FRINGE_INSET = 0.006f

    private val FULL_RECT = NormalizedCropRect(0f, 0f, 1f, 1f)

    fun isFullFrame(rect: NormalizedCropRect?): Boolean {
        if (rect == null) return true
        return rect.left <= 0.01f && rect.top <= 0.01f && rect.width >= 0.98f && rect.height >= 0.98f
    }

    fun detectActiveContentRect(frames: List<DecodedRgbFrame>): ActiveContentAreaResult {
        if (frames.isEmpty()) return ActiveContentAreaResult()

        // Subsample evenly up to 36 frames for O(1) bounded speed
        val step = maxOf(1, frames.size / 36)
        val sampled = ArrayList<DecodedRgbFrame>(36)
        var i = 0
        while (i < frames.size && sampled.size < 36) {
            val f = frames[i]
            if (f.width >= 16 && f.height >= 16 && f.rgb.size >= f.width * f.height * 3) {
                sampled += f
            }
            i += step
        }
        if (sampled.isEmpty()) return ActiveContentAreaResult()

        val topBars = ArrayList<Float>(sampled.size)
        val bottomBars = ArrayList<Float>(sampled.size)
        val leftBars = ArrayList<Float>(sampled.size)
        val rightBars = ArrayList<Float>(sampled.size)
        var validNonBlack = 0

        for (frame in sampled) {
            val w = frame.width
            val h = frame.height
            val luma = computeLumaPlane(frame.rgb, w, h)

            // Skip nearly all-black fade frames so fades never create fake black bars
            var frameSum = 0.0
            var brightCount = 0
            for (v in luma) {
                frameSum += v
                if (v > 24) brightCount++
            }
            val frameMean = (frameSum / luma.size).toFloat()
            val brightRatio = brightCount.toFloat() / luma.size.toFloat()
            if (frameMean < FULL_FRAME_BLACK_MEAN_MAX && brightRatio < 0.14f) {
                continue
            }
            validNonBlack++

            val maxRows = (h * MAX_BAR_FRACTION).toInt().coerceAtLeast(1)
            val maxCols = (w * MAX_BAR_FRACTION).toInt().coerceAtLeast(1)

            // Scan top rows
            var topRows = 0
            while (topRows < maxRows && isUniformDarkRow(luma, w, topRows)) {
                topRows++
            }
            val topFrac = if (topRows.toFloat() / h >= MIN_BAR_FRACTION &&
                hasInteriorContrastRow(luma, w, h, topRows, direction = +1)
            ) topRows.toFloat() / h else 0f
            topBars += topFrac

            // Scan bottom rows
            var botRows = 0
            while (botRows < maxRows && isUniformDarkRow(luma, w, h - 1 - botRows)) {
                botRows++
            }
            val botFrac = if (botRows.toFloat() / h >= MIN_BAR_FRACTION &&
                hasInteriorContrastRow(luma, w, h, h - 1 - botRows, direction = -1)
            ) botRows.toFloat() / h else 0f
            bottomBars += botFrac

            // Scan left cols
            var leftCols = 0
            while (leftCols < maxCols && isUniformDarkCol(luma, w, h, leftCols)) {
                leftCols++
            }
            val leftFrac = if (leftCols.toFloat() / w >= MIN_BAR_FRACTION &&
                hasInteriorContrastCol(luma, w, h, leftCols, direction = +1)
            ) leftCols.toFloat() / w else 0f
            leftBars += leftFrac

            // Scan right cols
            var rightCols = 0
            while (rightCols < maxCols && isUniformDarkCol(luma, w, h, w - 1 - rightCols)) {
                rightCols++
            }
            val rightFrac = if (rightCols.toFloat() / w >= MIN_BAR_FRACTION &&
                hasInteriorContrastCol(luma, w, h, w - 1 - rightCols, direction = -1)
            ) rightCols.toFloat() / w else 0f
            rightBars += rightFrac
        }

        if (validNonBlack == 0) {
            return ActiveContentAreaResult(
                activeRect = FULL_RECT,
                framesAnalyzed = sampled.size,
                validNonBlackFrames = 0
            )
        }

        // Conservative 25th percentile: a black bar must persist across >= 75% of valid frames!
        // Any real visual content entering that strip on > 25% of frames cancels the bar safely.
        val persistentTop = conservativePercentile(topBars, 0.25f)
        val persistentBottom = conservativePercentile(bottomBars, 0.25f)
        val persistentLeft = conservativePercentile(leftBars, 0.25f)
        val persistentRight = conservativePercentile(rightBars, 0.25f)

        val finalTop = if (persistentTop >= MIN_BAR_FRACTION) (persistentTop + SEAM_FRINGE_INSET).coerceAtMost(MAX_BAR_FRACTION) else 0f
        val finalBottom = if (persistentBottom >= MIN_BAR_FRACTION) (persistentBottom + SEAM_FRINGE_INSET).coerceAtMost(MAX_BAR_FRACTION) else 0f
        val finalLeft = if (persistentLeft >= MIN_BAR_FRACTION) (persistentLeft + SEAM_FRINGE_INSET).coerceAtMost(MAX_BAR_FRACTION) else 0f
        val finalRight = if (persistentRight >= MIN_BAR_FRACTION) (persistentRight + SEAM_FRINGE_INSET).coerceAtMost(MAX_BAR_FRACTION) else 0f

        var actLeft = finalLeft
        var actTop = finalTop
        var actWidth = 1f - finalLeft - finalRight
        var actHeight = 1f - finalTop - finalBottom

        var hasLetterbox = finalTop > 0f || finalBottom > 0f
        var hasPillarbox = finalLeft > 0f || finalRight > 0f

        if (actWidth < MIN_ACTIVE_WIDTH) {
            actLeft = 0f
            actWidth = 1f
            hasPillarbox = false
        }
        if (actHeight < MIN_ACTIVE_HEIGHT) {
            actTop = 0f
            actHeight = 1f
            hasLetterbox = false
        }

        val rect = NormalizedCropRect(
            left = actLeft.coerceIn(0f, 0.45f),
            top = actTop.coerceIn(0f, 0.45f),
            width = actWidth.coerceIn(MIN_ACTIVE_WIDTH, 1f - actLeft.coerceIn(0f, 0.45f)),
            height = actHeight.coerceIn(MIN_ACTIVE_HEIGHT, 1f - actTop.coerceIn(0f, 0.45f))
        )

        return ActiveContentAreaResult(
            activeRect = if (hasLetterbox || hasPillarbox) rect else FULL_RECT,
            hasLetterbox = hasLetterbox,
            hasPillarbox = hasPillarbox,
            topBarRatio = if (hasLetterbox) finalTop else 0f,
            bottomBarRatio = if (hasLetterbox) finalBottom else 0f,
            leftBarRatio = if (hasPillarbox) finalLeft else 0f,
            rightBarRatio = if (hasPillarbox) finalRight else 0f,
            framesAnalyzed = sampled.size,
            validNonBlackFrames = validNonBlack
        )
    }

    private fun computeLumaPlane(rgb: ByteArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        var p = 0
        var idx = 0
        val total = w * h
        while (idx < total) {
            val r = rgb[p].toInt() and 0xFF
            val g = rgb[p + 1].toInt() and 0xFF
            val b = rgb[p + 2].toInt() and 0xFF
            out[idx] = (77 * r + 150 * g + 29 * b) shr 8
            p += 3
            idx++
        }
        return out
    }

    private fun isUniformDarkRow(luma: IntArray, w: Int, row: Int): Boolean {
        val base = row * w
        var sum = 0.0
        var sumSq = 0.0
        var brightPixels = 0
        val p95Budget = (w * 0.05f).toInt().coerceAtLeast(1)
        for (x in 0 until w) {
            val v = luma[base + x]
            sum += v
            sumSq += v * v
            if (v > LINE_P95_LUMA_MAX) brightPixels++
        }
        if (brightPixels > p95Budget) return false
        val mean = (sum / w).toFloat()
        if (mean > LINE_MEAN_LUMA_MAX) return false
        val variance = (sumSq / w - mean * mean).coerceAtLeast(0.0)
        return sqrt(variance).toFloat() <= LINE_STD_MAX
    }

    private fun isUniformDarkCol(luma: IntArray, w: Int, h: Int, col: Int): Boolean {
        var sum = 0.0
        var sumSq = 0.0
        var brightPixels = 0
        val p95Budget = (h * 0.05f).toInt().coerceAtLeast(1)
        for (y in 0 until h) {
            val v = luma[y * w + col]
            sum += v
            sumSq += v * v
            if (v > LINE_P95_LUMA_MAX) brightPixels++
        }
        if (brightPixels > p95Budget) return false
        val mean = (sum / h).toFloat()
        if (mean > LINE_MEAN_LUMA_MAX) return false
        val variance = (sumSq / h - mean * mean).coerceAtLeast(0.0)
        return sqrt(variance).toFloat() <= LINE_STD_MAX
    }

    private fun hasInteriorContrastRow(luma: IntArray, w: Int, h: Int, startRow: Int, direction: Int): Boolean {
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (offset in 1..4) {
            val r = startRow + direction * offset
            if (r !in 0 until h) break
            val base = r * w
            for (x in 0 until w) {
                val v = luma[base + x]
                sum += v
                sumSq += v * v
                count++
            }
        }
        if (count == 0) return false
        val mean = (sum / count).toFloat()
        val std = sqrt((sumSq / count - mean * mean).coerceAtLeast(0.0)).toFloat()
        return mean >= LINE_MEAN_LUMA_MAX + SEAM_CONTRAST_MIN_DELTA || std >= SEAM_INTERIOR_STD_MIN
    }

    private fun hasInteriorContrastCol(luma: IntArray, w: Int, h: Int, startCol: Int, direction: Int): Boolean {
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (offset in 1..4) {
            val c = startCol + direction * offset
            if (c !in 0 until w) break
            for (y in 0 until h) {
                val v = luma[y * w + c]
                sum += v
                sumSq += v * v
                count++
            }
        }
        if (count == 0) return false
        val mean = (sum / count).toFloat()
        val std = sqrt((sumSq / count - mean * mean).coerceAtLeast(0.0)).toFloat()
        return mean >= LINE_MEAN_LUMA_MAX + SEAM_CONTRAST_MIN_DELTA || std >= SEAM_INTERIOR_STD_MIN
    }

    private fun conservativePercentile(values: List<Float>, p: Float): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}

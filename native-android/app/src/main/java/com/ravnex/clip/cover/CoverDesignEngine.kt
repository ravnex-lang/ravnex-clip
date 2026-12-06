package com.ravnex.clip.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.os.Build
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.seo.TurkishCasing
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/** 6 genuinely distinct local category cover design templates (A07 / §10). */
enum class CoverTemplateStyle(val id: String, val labelTr: String, val descTr: String) {
    CLEAN_PREMIUM("clean_premium", "Clean Premium", "Koyu sinematik karartma + temiz başlık + ince marka vurgusu"),
    GAMING_ACTION("gaming_action", "Gaming / Action", "Enerjik neon vurgu çerçevesi + rozet + güçlü yüksek kontrast başlık"),
    CINEMATIC_EDITORIAL("cinematic_editorial", "Cinematic Editorial", "Üst-alt yumuşak vinyet + zarif dergi tipografisi + minimal çizgi"),
    PODCAST_TALK("podcast_talk", "Podcast / Sohbet", "Sıcak stüdyo vinyeti + dikey vurgu şeridi + ses dalgası motifi"),
    EDUCATION_TECH("education_tech", "Eğitim / Teknoloji", "Temiz teknik ızgara + köşe çerçeve + net okunaklı başlık"),
    SPORTS_DYNAMIC("sports_dynamic", "Spor / Dinamik", "Eğimli yüksek enerjili şerit + güçlü vurgu + keskin kontrast");

    companion object {
        fun fromId(id: String?): CoverTemplateStyle =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true) } ?: CLEAN_PREMIUM
    }
}

/** Platform-accurate cover export aspect presets with safe-zone dimensions (§10). */
enum class CoverAspectPreset(val id: String, val labelTr: String, val width: Int, val height: Int) {
    VERTICAL_9_16("9_16", "9:16 Shorts/Reels", 1080, 1920),
    LANDSCAPE_16_9("16_9", "16:9 YouTube", 1920, 1080),
    PORTRAIT_4_5("4_5", "4:5 Instagram", 1080, 1350),
    SQUARE_1_1("1_1", "1:1 Kare", 1080, 1080);

    val aspect: Float get() = width.toFloat() / height.toFloat()

    companion object {
        fun fromId(id: String?): CoverAspectPreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true) } ?: VERTICAL_9_16
    }
}

data class CoverTextLayer(
    val text: String,
    val normX: Float = 0.50f,
    val normY: Float = 0.16f,
    val scale: Float = 1.0f,
    val rotationDeg: Float = 0f,
    val colorArgb: Int = Color.WHITE,
    val strokeEnabled: Boolean = true,
    /** Default FALSE — natural Turkish casing! User may explicitly switch ON for visual ALL-CAPS style. */
    val uppercaseVisualStyle: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("text", text)
        put("normX", normX.toDouble())
        put("normY", normY.toDouble())
        put("scale", scale.toDouble())
        put("rotationDeg", rotationDeg.toDouble())
        put("colorArgb", colorArgb)
        put("strokeEnabled", strokeEnabled)
        put("uppercaseVisualStyle", uppercaseVisualStyle)
    }

    companion object {
        fun fromJson(o: JSONObject): CoverTextLayer = CoverTextLayer(
            text = o.optString("text", ""),
            normX = o.optDouble("normX", 0.50).toFloat().coerceIn(0.08f, 0.92f),
            normY = o.optDouble("normY", 0.16).toFloat().coerceIn(0.06f, 0.92f),
            scale = o.optDouble("scale", 1.0).toFloat().coerceIn(0.6f, 1.8f),
            rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat().coerceIn(-35f, 35f),
            colorArgb = o.optInt("colorArgb", Color.WHITE),
            strokeEnabled = o.optBoolean("strokeEnabled", true),
            uppercaseVisualStyle = o.optBoolean("uppercaseVisualStyle", false)
        )
    }
}

data class CoverLogoLayer(
    val filePath: String = "",
    val normX: Float = 0.86f,
    val normY: Float = 0.09f,
    val scale: Float = 1.0f,
    val opacity: Float = 0.85f
) {
    val isActive: Boolean get() = filePath.isNotBlank() && opacity > 0.01f

    fun toJson(): JSONObject = JSONObject().apply {
        put("filePath", filePath)
        put("normX", normX.toDouble())
        put("normY", normY.toDouble())
        put("scale", scale.toDouble())
        put("opacity", opacity.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject): CoverLogoLayer = CoverLogoLayer(
            filePath = o.optString("filePath", ""),
            normX = o.optDouble("normX", 0.86).toFloat().coerceIn(0.06f, 0.94f),
            normY = o.optDouble("normY", 0.09).toFloat().coerceIn(0.06f, 0.94f),
            scale = o.optDouble("scale", 1.0).toFloat().coerceIn(0.4f, 2.0f),
            opacity = o.optDouble("opacity", 0.85).toFloat().coerceIn(0f, 1f)
        )
    }
}

/**
 * Editable Layered Local Cover Project (serializable to JSON for lossless editing & undo/reset, A07 / §10).
 */
data class CoverProject(
    val frameTimestampMs: Long = 1_000L,
    val template: CoverTemplateStyle = CoverTemplateStyle.CLEAN_PREMIUM,
    val aspect: CoverAspectPreset = CoverAspectPreset.VERTICAL_9_16,
    val accentColorArgb: Int = 0xFFFF2E63.toInt(),
    val scrimIntensity: Float = 0.58f,
    val badgeText: String = "",
    val headline: CoverTextLayer = CoverTextLayer(""),
    val subheadline: CoverTextLayer = CoverTextLayer("", normX = 0.50f, normY = 0.28f, scale = 0.65f),
    val logo: CoverLogoLayer = CoverLogoLayer(),
    /** V4.9.2 A07: Local ML Kit Selfie Segmentation softens/dims background while preserving the real human subject untouched! */
    val subjectSeparationEnabled: Boolean = false,
    val backgroundBlurDimStrength: Float = 0.55f
) {
    fun toJsonString(): String = JSONObject().apply {
        put("schemaVersion", 2)
        put("frameTimestampMs", frameTimestampMs)
        put("template", template.id)
        put("aspect", aspect.id)
        put("accentColorArgb", accentColorArgb)
        put("scrimIntensity", scrimIntensity.toDouble())
        put("badgeText", badgeText)
        put("headline", headline.toJson())
        put("subheadline", subheadline.toJson())
        put("logo", logo.toJson())
        put("subjectSeparationEnabled", subjectSeparationEnabled)
        put("backgroundBlurDimStrength", backgroundBlurDimStrength.toDouble())
    }.toString(2)

    companion object {
        fun fromJsonString(raw: String): CoverProject? = runCatching {
            val o = JSONObject(raw)
            CoverProject(
                frameTimestampMs = o.optLong("frameTimestampMs", 1_000L).coerceAtLeast(0L),
                template = CoverTemplateStyle.fromId(o.optString("template", CoverTemplateStyle.CLEAN_PREMIUM.id)),
                aspect = CoverAspectPreset.fromId(o.optString("aspect", CoverAspectPreset.VERTICAL_9_16.id)),
                accentColorArgb = o.optInt("accentColorArgb", 0xFFFF2E63.toInt()),
                scrimIntensity = o.optDouble("scrimIntensity", 0.58).toFloat().coerceIn(0f, 1f),
                badgeText = o.optString("badgeText", ""),
                headline = o.optJSONObject("headline")?.let { CoverTextLayer.fromJson(it) } ?: CoverTextLayer(""),
                subheadline = o.optJSONObject("subheadline")?.let { CoverTextLayer.fromJson(it) } ?: CoverTextLayer("", normX = 0.50f, normY = 0.28f, scale = 0.65f),
                logo = o.optJSONObject("logo")?.let { CoverLogoLayer.fromJson(it) } ?: CoverLogoLayer(),
                subjectSeparationEnabled = o.optBoolean("subjectSeparationEnabled", false),
                backgroundBlurDimStrength = o.optDouble("backgroundBlurDimStrength", 0.55).toFloat().coerceIn(0f, 1f)
            )
        }.getOrNull()
    }
}

/** Pure-Kotlin geometry, safe-zone & WCAG contrast math for Cover Design Engine (100% JVM unit-testable!). */
object CoverLayoutMath {

    /** Platform crop safe zone (avoids YouTube/Reels/TikTok edge UI overlays & feed crops). */
    fun safeZoneRect(aspect: CoverAspectPreset): NormalizedCropRect = when (aspect) {
        CoverAspectPreset.VERTICAL_9_16 -> NormalizedCropRect(0.08f, 0.12f, 0.84f, 0.68f)
        CoverAspectPreset.LANDSCAPE_16_9 -> NormalizedCropRect(0.06f, 0.08f, 0.88f, 0.80f)
        CoverAspectPreset.PORTRAIT_4_5 -> NormalizedCropRect(0.07f, 0.09f, 0.86f, 0.80f)
        CoverAspectPreset.SQUARE_1_1 -> NormalizedCropRect(0.07f, 0.08f, 0.86f, 0.82f)
    }

    /** Clamps a layer coordinate cleanly inside the template safe zone. */
    fun clampToSafeZone(normX: Float, normY: Float, aspect: CoverAspectPreset): Pair<Float, Float> {
        val z = safeZoneRect(aspect)
        val cx = normX.coerceIn(z.left, z.left + z.width)
        val cy = normY.coerceIn(z.top, z.top + z.height)
        return cx to cy
    }

    /** Computes center-crop source rect mapping a raw frame `(srcW, srcH)` cleanly into target `(dstW, dstH)` without distortion. */
    fun centerCropSourceRect(srcW: Int, srcH: Int, dstW: Int, dstH: Int): NormalizedCropRect {
        val sW = srcW.coerceAtLeast(1).toFloat()
        val sH = srcH.coerceAtLeast(1).toFloat()
        val srcAspect = sW / sH
        val dstAspect = dstW.coerceAtLeast(1).toFloat() / dstH.coerceAtLeast(1).toFloat()
        return if (srcAspect > dstAspect) {
            val cropW = (dstAspect / srcAspect).coerceIn(0.1f, 1f)
            NormalizedCropRect((1f - cropW) * 0.5f, 0f, cropW, 1f)
        } else {
            val cropH = (srcAspect / dstAspect).coerceIn(0.1f, 1f)
            NormalizedCropRect(0f, (1f - cropH) * 0.5f, 1f, cropH)
        }
    }

    /** Pure-Kotlin WCAG 2.1 relative luminance `[0..1]` from ARGB int (no Android Color stub dependency!). */
    fun relativeLuminance(argb: Int): Float {
        fun lin(c: Int): Double {
            val s = (c and 0xFF) / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val r = lin(argb ushr 16)
        val g = lin(argb ushr 8)
        val b = lin(argb)
        return (0.2126 * r + 0.7152 * g + 0.0722 * b).toFloat().coerceIn(0f, 1f)
    }

    /** Pure-Kotlin WCAG 2.1 contrast ratio `[1..21]` between foreground and background ARGB colors. */
    fun contrastRatio(fgArgb: Int, bgArgb: Int): Float {
        val l1 = relativeLuminance(fgArgb)
        val l2 = relativeLuminance(bgArgb)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return ((lighter + 0.05f) / (darker + 0.05f)).coerceIn(1f, 21f)
    }

    /** Returns crisp readable text color (white or near-black) for a background luminance value. */
    fun recommendedTextColorForLuminance(bgLuminance: Float): Int =
        if (bgLuminance > 0.45f) 0xFF0E111B.toInt() else 0xFFFFFFFF.toInt()
}

/**
 * Local Android Canvas Layered Cover Exporter (A07 / §10).
 * Exports crisp JPG or PNG directly from any clip frame + editable [CoverProject] layers with ZERO video re-encoding,
 * optionally applying real on-device ML Kit Selfie Segmentation to soften/dim the background behind the real human subject!
 */
object CoverDesignEngine {

    fun renderCoverProject(
        mp4File: File,
        project: CoverProject,
        outFile: File,
        exportPng: Boolean = false
    ): File? {
        if (!mp4File.exists() || mp4File.length() < 4096L) return null
        val retriever = MediaMetadataRetriever()
        var frameBmp: Bitmap? = null
        return try {
            retriever.setDataSource(mp4File.absolutePath)
            val tsUs = project.frameTimestampMs.coerceAtLeast(0L) * 1000L
            frameBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1920, 1920)
                    ?: retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null

            val outW = project.aspect.width
            val outH = project.aspect.height
            val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(outBmp)

            // 1. Background frame center-cropped cleanly to target aspect ratio (zero stretching!)
            val cropN = CoverLayoutMath.centerCropSourceRect(frameBmp.width, frameBmp.height, outW, outH)
            val srcRect = android.graphics.Rect(
                (cropN.left * frameBmp.width).toInt().coerceIn(0, frameBmp.width - 1),
                (cropN.top * frameBmp.height).toInt().coerceIn(0, frameBmp.height - 1),
                ((cropN.left + cropN.width) * frameBmp.width).toInt().coerceIn(1, frameBmp.width),
                ((cropN.top + cropN.height) * frameBmp.height).toInt().coerceIn(1, frameBmp.height)
            )
            val dstRect = android.graphics.Rect(0, 0, outW, outH)
            canvas.drawBitmap(frameBmp, srcRect, dstRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))

            // 1b. Optional real on-device ML Kit Selfie Segmentation: softens & dims background while keeping human subject sharp & unaltered!
            if (project.subjectSeparationEnabled && project.backgroundBlurDimStrength > 0.02f) {
                applyMlKitSubjectSeparation(outBmp, project.backgroundBlurDimStrength)
            }

            // 2. Template-specific gradient scrim, framing accents & lighting
            drawTemplateBackdrop(canvas, outW.toFloat(), outH.toFloat(), project)

            // 3. Optional Badge Pill Layer
            val cleanBadge = project.badgeText.trim().take(24)
            if (cleanBadge.isNotEmpty()) {
                drawBadgePill(canvas, outW.toFloat(), outH.toFloat(), cleanBadge, project)
            }

            // 4. Optional PNG Logo Layer (safe bounded decode, aspect ratio preserved)
            if (project.logo.isActive) {
                drawLogoLayer(canvas, outW.toFloat(), outH.toFloat(), project.logo)
            }

            // 5. Headline & Subheadline Layers (natural Turkish casing by default; optional ALL-CAPS visual switch!)
            if (project.headline.text.isNotBlank()) {
                drawTextLayer(canvas, outW.toFloat(), outH.toFloat(), project.headline, isHeadline = true, template = project.template, accentColor = project.accentColorArgb)
            }
            if (project.subheadline.text.isNotBlank()) {
                drawTextLayer(canvas, outW.toFloat(), outH.toFloat(), project.subheadline, isHeadline = false, template = project.template, accentColor = project.accentColorArgb)
            }

            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { fos ->
                val fmt = if (exportPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                outBmp.compress(fmt, if (exportPng) 100 else 93, fos)
            }
            outBmp.recycle()
            if (outFile.exists() && outFile.length() > 4096L) outFile else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { frameBmp?.recycle() }
            runCatching { retriever.release() }
        }
    }

    /**
     * Real on-device ML Kit Selfie Segmentation (`com.google.mlkit:segmentation-selfie:16.0.0-beta6`):
     * Computes foreground confidence mask `[0..1]` on a fast downscaled copy, builds a blurred + dimmed
     * background copy, and softly blends background vs crisp original subject without altering the subject's face!
     */
    private fun applyMlKitSubjectSeparation(targetBmp: Bitmap, strength: Float) {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val segmenter = Segmentation.getClient(opts)
        val probeW = 360
        val probeH = (targetBmp.height.toFloat() * probeW / targetBmp.width.coerceAtLeast(1)).toInt().coerceIn(180, 640)
        var probeBmp: Bitmap? = null
        var softBg: Bitmap? = null
        try {
            probeBmp = Bitmap.createScaledBitmap(targetBmp, probeW, probeH, true)
            val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(probeBmp, 0)), 4, TimeUnit.SECONDS)
            val mw = mask.width
            val mh = mask.height
            if (mw <= 0 || mh <= 0) return
            val buf = mask.buffer
            buf.rewind()
            val conf = FloatArray(mw * mh)
            var fgCount = 0
            for (i in conf.indices) {
                val c = buf.float.coerceIn(0f, 1f)
                conf[i] = c
                if (c >= 0.55f) fgCount++
            }
            // Only apply if a real person occupies at least 4% and at most 92% of the frame
            val fgFrac = fgCount.toFloat() / conf.size.toFloat()
            if (fgFrac < 0.04f || fgFrac > 0.92f) return

            // Fast studio background soften + dim (downscale/upscale Gaussian-like blur, zero RenderScript deprecation!)
            val blurScale = (14f - strength.coerceIn(0.1f, 1f) * 9f).toInt().coerceIn(5, 16)
            val tinyW = (targetBmp.width / blurScale).coerceAtLeast(24)
            val tinyH = (targetBmp.height / blurScale).coerceAtLeast(24)
            val tiny = Bitmap.createScaledBitmap(targetBmp, tinyW, tinyH, true)
            softBg = Bitmap.createScaledBitmap(tiny, targetBmp.width, targetBmp.height, true)
            tiny.recycle()

            val bgCanvas = Canvas(softBg)
            val dimAlpha = (strength.coerceIn(0f, 1f) * 140f).toInt().coerceIn(25, 160)
            bgCanvas.drawColor(Color.argb(dimAlpha, 8, 12, 24))

            val w = targetBmp.width
            val h = targetBmp.height
            val fgRow = IntArray(w)
            val bgRow = IntArray(w)
            for (y in 0 until h) {
                targetBmp.getPixels(fgRow, 0, w, 0, y, w, 1)
                softBg.getPixels(bgRow, 0, w, 0, y, w, 1)
                val my = ((y.toLong() * mh) / h).toInt().coerceIn(0, mh - 1)
                val rowOff = my * mw
                for (x in 0 until w) {
                    val mx = ((x.toLong() * mw) / w).toInt().coerceIn(0, mw - 1)
                    val c = conf[rowOff + mx]
                    // Smooth feather between 0.35..0.68 so edges look natural, keeping >=0.68 100% crisp subject
                    val alpha = ((c - 0.35f) / 0.33f).coerceIn(0f, 1f)
                    if (alpha < 0.99f) {
                        val fp = fgRow[x]
                        val bp = bgRow[x]
                        val inv = 1f - alpha
                        val r = (Color.red(fp) * alpha + Color.red(bp) * inv).toInt().coerceIn(0, 255)
                        val g = (Color.green(fp) * alpha + Color.green(bp) * inv).toInt().coerceIn(0, 255)
                        val b = (Color.blue(fp) * alpha + Color.blue(bp) * inv).toInt().coerceIn(0, 255)
                        fgRow[x] = Color.rgb(r, g, b)
                    }
                }
                targetBmp.setPixels(fgRow, 0, w, 0, y, w, 1)
            }
        } catch (_: Throwable) {
            // Best-effort local enhancement: never fail cover export if segmentation is unavailable.
        } finally {
            runCatching { probeBmp?.recycle() }
            runCatching { softBg?.recycle() }
            runCatching { segmenter.close() }
        }
    }

    private fun drawTemplateBackdrop(canvas: Canvas, w: Float, h: Float, project: CoverProject) {
        val alphaTop = (project.scrimIntensity.coerceIn(0f, 1f) * 215f).toInt().coerceIn(0, 230)
        val alphaBot = (project.scrimIntensity.coerceIn(0f, 1f) * 195f).toInt().coerceIn(0, 220)
        val topPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h * 0.42f, Color.argb(alphaTop, 8, 12, 24), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w, h * 0.42f, topPaint)

        val botPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, h * 0.60f, 0f, h, Color.TRANSPARENT, Color.argb(alphaBot, 8, 12, 24), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, h * 0.60f, w, h, botPaint)

        val accent = project.accentColorArgb
        when (project.template) {
            CoverTemplateStyle.CLEAN_PREMIUM -> {
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
                val barW = w * 0.14f
                val barH = h * 0.006f
                canvas.drawRoundRect(RectF((w - barW) * 0.5f, h * 0.055f, (w + barW) * 0.5f, h * 0.055f + barH), barH, barH, barPaint)
            }
            CoverTemplateStyle.GAMING_ACTION -> {
                val strokeW = minOf(w, h) * 0.012f
                val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = strokeW
                    shader = LinearGradient(0f, 0f, w, h, accent, 0xFF8B5CF6.toInt(), Shader.TileMode.CLAMP)
                }
                val pad = strokeW * 2.2f
                canvas.drawRoundRect(RectF(pad, pad, w - pad, h - pad), pad * 1.4f, pad * 1.4f, framePaint)
            }
            CoverTemplateStyle.CINEMATIC_EDITORIAL -> {
                val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(170, Color.red(accent), Color.green(accent), Color.blue(accent))
                    strokeWidth = minOf(w, h) * 0.003f
                }
                canvas.drawLine(w * 0.14f, h * 0.90f, w * 0.86f, h * 0.90f, linePaint)
            }
            CoverTemplateStyle.PODCAST_TALK -> {
                // Warm studio side accent + minimalist audio equalizer bars near bottom
                val sidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
                canvas.drawRoundRect(RectF(w * 0.05f, h * 0.10f, w * 0.064f, h * 0.34f), 8f, 8f, sidePaint)
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(185, Color.red(accent), Color.green(accent), Color.blue(accent))
                }
                val heights = floatArrayOf(0.018f, 0.036f, 0.052f, 0.028f, 0.044f, 0.022f, 0.038f)
                val baseW = w * 0.014f
                val startX = w * 0.5f - (heights.size * baseW * 1.9f) * 0.5f
                heights.forEachIndexed { idx, hf ->
                    val bx = startX + idx * baseW * 1.9f
                    val bh = h * hf
                    canvas.drawRoundRect(RectF(bx, h * 0.91f - bh, bx + baseW, h * 0.91f), baseW * 0.5f, baseW * 0.5f, barPaint)
                }
            }
            CoverTemplateStyle.EDUCATION_TECH -> {
                // Crisp technical corner brackets + subtle structured divider
                val strokeW = minOf(w, h) * 0.006f
                val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(210, 56, 189, 248) // clean cyan-tech accent
                    style = Paint.Style.STROKE
                    strokeWidth = strokeW
                }
                val pad = minOf(w, h) * 0.05f
                val arm = minOf(w, h) * 0.08f
                canvas.drawLine(pad, pad, pad + arm, pad, cornerPaint)
                canvas.drawLine(pad, pad, pad, pad + arm, cornerPaint)
                canvas.drawLine(w - pad - arm, pad, w - pad, pad, cornerPaint)
                canvas.drawLine(w - pad, pad, w - pad, pad + arm, cornerPaint)
                canvas.drawLine(pad, h - pad, pad + arm, h - pad, cornerPaint)
                canvas.drawLine(pad, h - pad - arm, pad, h - pad, cornerPaint)
                canvas.drawLine(w - pad - arm, h - pad, w - pad, h - pad, cornerPaint)
                canvas.drawLine(w - pad, h - pad - arm, w - pad, h - pad, cornerPaint)
            }
            CoverTemplateStyle.SPORTS_DYNAMIC -> {
                // High-energy angled speed slashes at top & bottom corners
                val slashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    strokeWidth = minOf(w, h) * 0.014f
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(w * 0.06f, h * 0.08f, w * 0.24f, h * 0.04f, slashPaint)
                canvas.drawLine(w * 0.76f, h * 0.95f, w * 0.94f, h * 0.91f, slashPaint)
            }
        }
    }

    private fun drawBadgePill(canvas: Canvas, w: Float, h: Float, badgeText: String, project: CoverProject) {
        val scale = minOf(w, h) / 1080f
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f * scale
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val tw = textPaint.measureText(badgeText)
        val padX = 28f * scale
        val padY = 14f * scale
        val fm = textPaint.fontMetrics
        val th = fm.descent - fm.ascent
        val cx = w * 0.5f
        val topY = h * 0.078f
        val rect = RectF(cx - tw * 0.5f - padX, topY, cx + tw * 0.5f + padX, topY + th + padY * 2f)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = project.accentColorArgb }
        canvas.drawRoundRect(rect, 14f * scale, 14f * scale, bgPaint)
        canvas.drawText(badgeText, cx, topY + padY - fm.ascent, textPaint)
    }

    private fun drawLogoLayer(canvas: Canvas, w: Float, h: Float, logo: CoverLogoLayer) {
        val f = File(logo.filePath)
        if (!f.isFile || f.length() < 64L || f.length() > 10L * 1024L * 1024L) return
        val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return
        try {
            if (bmp.width <= 0 || bmp.height <= 0) return
            val targetShort = (minOf(w, h) * 0.14f * logo.scale.coerceIn(0.4f, 2.0f))
            val ratio = bmp.width.toFloat() / bmp.height.toFloat()
            val drawW = if (ratio >= 1f) targetShort else targetShort * ratio
            val drawH = if (ratio >= 1f) targetShort / ratio else targetShort
            val cx = (logo.normX * w).coerceIn(drawW * 0.5f + 16f, w - drawW * 0.5f - 16f)
            val cy = (logo.normY * h).coerceIn(drawH * 0.5f + 16f, h - drawH * 0.5f - 16f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (logo.opacity.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
            }
            canvas.drawBitmap(bmp, null, RectF(cx - drawW * 0.5f, cy - drawH * 0.5f, cx + drawW * 0.5f, cy + drawH * 0.5f), paint)
        } finally {
            bmp.recycle()
        }
    }

    private fun drawTextLayer(
        canvas: Canvas,
        w: Float,
        h: Float,
        layer: CoverTextLayer,
        isHeadline: Boolean,
        template: CoverTemplateStyle,
        accentColor: Int
    ) {
        val scale = (minOf(w, h) / 1080f) * layer.scale.coerceIn(0.6f, 1.8f)
        val formatted = TurkishCasing.formatCoverHeadline(
            layer.text,
            forceUppercaseVisualStyle = layer.uppercaseVisualStyle,
            maxChars = if (isHeadline) 44 else 64
        )
        if (formatted.isBlank()) return

        val baseSize = (if (isHeadline) 74f else 42f) * scale
        val tf = when (template) {
            CoverTemplateStyle.GAMING_ACTION, CoverTemplateStyle.SPORTS_DYNAMIC -> Typeface.create("sans-serif-black", Typeface.BOLD)
            CoverTemplateStyle.CINEMATIC_EDITORIAL -> Typeface.create("serif", Typeface.BOLD)
            CoverTemplateStyle.EDUCATION_TECH -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
            CoverTemplateStyle.PODCAST_TALK, CoverTemplateStyle.CLEAN_PREMIUM -> Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layer.colorArgb
            textSize = baseSize
            typeface = tf
            textAlign = Paint.Align.CENTER
            setShadowLayer(12f * scale, 0f, 4f * scale, Color.argb(180, 0, 0, 0))
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (template == CoverTemplateStyle.GAMING_ACTION && isHeadline) Color.argb(235, 10, 12, 22) else Color.argb(200, 0, 0, 0)
            style = Paint.Style.STROKE
            strokeWidth = (if (isHeadline) 9f else 5f) * scale
            strokeJoin = Paint.Join.ROUND
            textSize = baseSize
            typeface = tf
            textAlign = Paint.Align.CENTER
        }

        val maxW = w * 0.84f
        val lines = wrapCoverText(formatted, maxW, maxLines = 2) { s -> fillPaint.measureText(s) }
        val fm = fillPaint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.12f
        val totalH = lineH * lines.size
        val cx = (layer.normX * w).coerceIn(w * 0.12f, w * 0.88f)
        val cy = (layer.normY * h).coerceIn(totalH * 0.5f + 24f, h - totalH * 0.5f - 24f)

        canvas.save()
        if (kotlin.math.abs(layer.rotationDeg) > 0.2f) {
            canvas.rotate(layer.rotationDeg.coerceIn(-35f, 35f), cx, cy)
        }
        var curTop = cy - totalH * 0.5f
        for (line in lines) {
            val baseline = curTop - fm.ascent
            if (layer.strokeEnabled) canvas.drawText(line, cx, baseline, strokePaint)
            canvas.drawText(line, cx, baseline, fillPaint)
            curTop += lineH
        }
        if (isHeadline && template == CoverTemplateStyle.CLEAN_PREMIUM) {
            val ulPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
            canvas.drawRoundRect(RectF(cx - 56f * scale, curTop + 6f * scale, cx + 56f * scale, curTop + 12f * scale), 4f, 4f, ulPaint)
        }
        canvas.restore()
    }

    private fun wrapCoverText(text: String, maxWidthPx: Float, maxLines: Int, measure: (String) -> Float): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var current = StringBuilder()
        for (w in words) {
            val candidate = if (current.isEmpty()) w else "$current $w"
            if (measure(candidate) <= maxWidthPx || current.isEmpty()) {
                current = StringBuilder(candidate)
            } else {
                out += current.toString()
                if (out.size >= maxLines) return out
                current = StringBuilder(w)
            }
        }
        if (current.isNotEmpty() && out.size < maxLines) out += current.toString()
        return out
    }
}

package com.ravnex.clip.subtitle

import android.content.Context
import com.ravnex.clip.model.SubtitleAnimation
import com.ravnex.clip.model.SubtitleFontFamily
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleSizingMode
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TranslationDisplayMode
import org.json.JSONArray
import org.json.JSONObject

data class SavedSubtitlePreset(
    val name: String,
    val style: SubtitleStyle
)

/** Persists user-created custom subtitle styles cleanly across sessions and app upgrades. */
class SubtitleStyleStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("ravnex_subtitle_styles_v2", Context.MODE_PRIVATE)

    fun listCustomPresets(): List<SavedSubtitlePreset> {
        val raw = prefs.getString("presets_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name", "").trim()
                if (name.isEmpty()) return@mapNotNull null
                SavedSubtitlePreset(name, fromJson(o.getJSONObject("style"), name))
            }
        }.getOrDefault(emptyList())
    }

    fun saveCustomPreset(name: String, style: SubtitleStyle) {
        val clean = name.trim().take(30)
        if (clean.isEmpty()) return
        val current = listCustomPresets().filterNot { it.name.equals(clean, ignoreCase = true) } +
            SavedSubtitlePreset(clean, style.copy(customPresetName = clean))
        val arr = JSONArray()
        current.takeLast(16).forEach { p ->
            arr.put(JSONObject().put("name", p.name).put("style", toJson(p.style)))
        }
        prefs.edit().putString("presets_json", arr.toString()).apply()
    }

    fun deleteCustomPreset(name: String) {
        val remaining = listCustomPresets().filterNot { it.name.equals(name, ignoreCase = true) }
        val arr = JSONArray()
        remaining.forEach { p -> arr.put(JSONObject().put("name", p.name).put("style", toJson(p.style))) }
        prefs.edit().putString("presets_json", arr.toString()).apply()
    }

    companion object {
        fun toJson(s: SubtitleStyle): JSONObject = JSONObject()
            .put("enabled", s.enabled)
            .put("preset", s.preset.name)
            .put("font", s.fontFamily.name)
            .put("pos", s.position.name)
            .put("customY", s.customVerticalY?.toDouble() ?: JSONObject.NULL)
            .put("hOff", s.horizontalOffsetFraction.toDouble())
            .put("sizing", s.sizingMode.name)
            .put("size", s.textSizePx.toDouble())
            .put("textColor", s.textColor)
            .put("hiColor", s.highlightColor)
            .put("strokeColor", s.strokeColor)
            .put("strokeW", s.strokeWidthPx.toDouble())
            .put("shadowR", s.shadowRadiusPx.toDouble())
            .put("bgColor", s.backgroundColor)
            .put("bgAlpha", s.backgroundAlpha)
            .put("lineSpace", s.lineSpacingMultiplier.toDouble())
            .put("maxLines", s.maxLines)
            .put("anim", s.animation.name)
            .put("wordHi", s.wordHighlightAnimation)
            .put("wordBox", s.highlightBoxActiveWord)
            .put("spkColor", s.speakerColorCoding)
            .put("trMode", s.translationMode.name)
            .put("avoidEmbedded", s.avoidEmbeddedSubtitles)
            .put("explicitPosLock", s.explicitPositionLock)
            .put("partBadgePos", s.partBadgePosition.id)
            .put("partBadgeScale", s.partBadgeSizeScale.toDouble())
            .put("partBadgeTextColor", s.partBadgeTextColor)
            .put("partBadgeBgColor", s.partBadgeBgColor)
            .put(
                "personalWatermark",
                JSONObject()
                    .put("enabled", s.personalWatermark.enabled)
                    .put("text", s.personalWatermark.sanitizedText)
                    .put("corner", s.personalWatermark.corner.id)
                    .put("sizeScale", s.personalWatermark.sizeScale.toDouble())
                    .put("opacity", s.personalWatermark.opacity.toDouble())
                    .put("colorArgb", s.personalWatermark.colorArgb)
                    .put("shadowEnabled", s.personalWatermark.shadowEnabled)
                    .put("contentType", s.personalWatermark.contentType.id)
                    .put("logoFilePath", s.personalWatermark.logoFilePath)
                    .apply {
                        s.personalWatermark.anchor9?.let { put("anchor9", it.id) }
                        put("useCustomPosition", s.personalWatermark.useCustomPosition)
                        put("customNormX", s.personalWatermark.customNormX.toDouble())
                        put("customNormY", s.personalWatermark.customNormY.toDouble())
                        put("rotationDeg", s.personalWatermark.rotationDeg.toDouble())
                        put("fontFamily", s.personalWatermark.fontFamily.name)
                        put("outlineEnabled", s.personalWatermark.outlineEnabled)
                        put("outlineColorArgb", s.personalWatermark.outlineColorArgb)
                        put("logoScale", s.personalWatermark.logoScale.toDouble())
                        s.personalWatermark.timeStartMs?.let { put("timeStartMs", it) }
                        s.personalWatermark.timeEndMs?.let { put("timeEndMs", it) }
                        put("fadeDurationMs", s.personalWatermark.fadeDurationMs)
                    }
            )

        fun fromJson(o: JSONObject, customName: String? = null): SubtitleStyle {
            val wmObj = o.optJSONObject("personalWatermark")
            val personalWatermark = if (wmObj != null) {
                com.ravnex.clip.model.PersonalWatermarkConfig(
                    enabled = wmObj.optBoolean("enabled", false),
                    text = wmObj.optString("text", "").take(com.ravnex.clip.model.PersonalWatermarkConfig.MAX_TEXT_LENGTH),
                    corner = com.ravnex.clip.model.WatermarkCorner.fromIdOrName(wmObj.optString("corner", "top_right")),
                    sizeScale = wmObj.optDouble("sizeScale", 1.0).toFloat().coerceIn(0.75f, 1.80f),
                    opacity = wmObj.optDouble("opacity", com.ravnex.clip.model.PersonalWatermarkConfig.DEFAULT_OPACITY.toDouble())
                        .toFloat()
                        .coerceIn(
                            com.ravnex.clip.model.PersonalWatermarkConfig.STUDIO_MIN_OPACITY,
                            com.ravnex.clip.model.PersonalWatermarkConfig.STUDIO_MAX_OPACITY
                        ),
                    colorArgb = wmObj.optInt("colorArgb", android.graphics.Color.WHITE),
                    shadowEnabled = wmObj.optBoolean("shadowEnabled", true),
                    contentType = com.ravnex.clip.model.WatermarkContentType.fromIdOrName(wmObj.optString("contentType", "text")),
                    logoFilePath = wmObj.optString("logoFilePath", ""),
                    anchor9 = wmObj.optString("anchor9", "").takeIf { it.isNotBlank() }?.let {
                        com.ravnex.clip.model.WatermarkAnchor9.fromIdOrName(it)
                    },
                    useCustomPosition = wmObj.optBoolean("useCustomPosition", false),
                    customNormX = wmObj.optDouble("customNormX", 0.86).toFloat().coerceIn(0.04f, 0.96f),
                    customNormY = wmObj.optDouble("customNormY", 0.08).toFloat().coerceIn(0.04f, 0.96f),
                    rotationDeg = wmObj.optDouble("rotationDeg", 0.0).toFloat().coerceIn(-45f, 45f),
                    fontFamily = runCatching { SubtitleFontFamily.valueOf(wmObj.optString("fontFamily", "SANS_MEDIUM")) }
                        .getOrDefault(SubtitleFontFamily.SANS_MEDIUM),
                    outlineEnabled = wmObj.optBoolean("outlineEnabled", false),
                    outlineColorArgb = wmObj.optInt("outlineColorArgb", android.graphics.Color.BLACK),
                    logoScale = wmObj.optDouble("logoScale", 1.0).toFloat().coerceIn(0.50f, 2.0f),
                    timeStartMs = if (wmObj.has("timeStartMs") && !wmObj.isNull("timeStartMs")) wmObj.optLong("timeStartMs") else null,
                    timeEndMs = if (wmObj.has("timeEndMs") && !wmObj.isNull("timeEndMs")) wmObj.optLong("timeEndMs") else null,
                    fadeDurationMs = wmObj.optLong("fadeDurationMs", 0L).coerceIn(0L, 1_500L)
                )
            } else {
                com.ravnex.clip.model.PersonalWatermarkConfig()
            }
            return SubtitleStyle(
                enabled = o.optBoolean("enabled", true),
                preset = runCatching { SubtitlePreset.valueOf(o.optString("preset")) }.getOrDefault(SubtitlePreset.MODERN_BOLD),
                fontFamily = runCatching { SubtitleFontFamily.valueOf(o.optString("font")) }.getOrDefault(SubtitleFontFamily.SANS_BLACK),
                position = runCatching { SubtitlePosition.valueOf(o.optString("pos")) }.getOrDefault(SubtitlePosition.BOTTOM),
                customVerticalY = if (o.isNull("customY")) null else o.optDouble("customY").toFloat(),
                horizontalOffsetFraction = o.optDouble("hOff", 0.0).toFloat(),
                sizingMode = runCatching { SubtitleSizingMode.valueOf(o.optString("sizing", "FIXED")) }.getOrDefault(SubtitleSizingMode.FIXED),
                textSizePx = o.optDouble("size", 58.0).toFloat(),
                textColor = o.optInt("textColor", android.graphics.Color.WHITE),
                highlightColor = o.optInt("hiColor", android.graphics.Color.YELLOW),
                strokeColor = o.optInt("strokeColor", android.graphics.Color.BLACK),
                strokeWidthPx = o.optDouble("strokeW", 6.5).toFloat(),
                shadowRadiusPx = o.optDouble("shadowR", 6.0).toFloat(),
                backgroundColor = o.optInt("bgColor", android.graphics.Color.rgb(10, 10, 16)),
                backgroundAlpha = o.optInt("bgAlpha", 155),
                lineSpacingMultiplier = o.optDouble("lineSpace", 1.26).toFloat(),
                maxLines = o.optInt("maxLines", 2).coerceIn(1, 3),
                animation = runCatching { SubtitleAnimation.valueOf(o.optString("anim")) }.getOrDefault(SubtitleAnimation.NONE),
                wordHighlightAnimation = o.optBoolean("wordHi", false),
                highlightBoxActiveWord = o.optBoolean("wordBox", false),
                speakerColorCoding = o.optBoolean("spkColor", false),
                translationMode = runCatching { TranslationDisplayMode.valueOf(o.optString("trMode")) }.getOrDefault(TranslationDisplayMode.ORIGINAL_ONLY),
                customPresetName = customName,
                avoidEmbeddedSubtitles = o.optBoolean("avoidEmbedded", true),
                partBadgePosition = com.ravnex.clip.model.PartBadgePosition.fromIdOrName(o.optString("partBadgePos", "top_left")),
                partBadgeSizeScale = o.optDouble("partBadgeScale", 1.0).toFloat().coerceIn(0.75f, 1.45f),
                partBadgeTextColor = o.optInt("partBadgeTextColor", android.graphics.Color.WHITE),
                partBadgeBgColor = o.optInt("partBadgeBgColor", android.graphics.Color.rgb(14, 16, 26)),
                personalWatermark = personalWatermark,
                explicitPositionLock = o.optBoolean("explicitPosLock", false)
            )
        }

        fun watermarkToJson(wm: com.ravnex.clip.model.PersonalWatermarkConfig): JSONObject =
            toJson(SubtitleStyle(personalWatermark = wm)).getJSONObject("personalWatermark")

        fun watermarkFromJson(o: JSONObject): com.ravnex.clip.model.PersonalWatermarkConfig =
            fromJson(JSONObject().put("personalWatermark", o)).personalWatermark
    }
}

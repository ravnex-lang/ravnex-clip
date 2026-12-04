package com.ravnex.clip.storage

import android.content.Context
import com.ravnex.clip.ai.AiQualityProfile
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.DirectorEditMode
import com.ravnex.clip.model.EnhancementConfig
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.RenderEngineMode
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoCodecPreference
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.director.LayoutPolicy
import com.ravnex.clip.subtitle.SubtitleStyleStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * V4.5 / V4.5.2 Persistent Studio Preferences Store (Section 9, §3.E):
 * Persists user's active Studio configuration (format ratios, resolution/FPS, AI Director mode,
 * layout policy incl. splitPreference, gamingWebcamPreference, gamingPanelStyle, blurPolicy,
 * manual ROI, subtitle style/preset/sizing/position, translation language, Turkish polish,
 * AI quality profile, glossary) cleanly across restarts and upgrades without ever storing API keys!
 */
object StudioPreferencesStore {

    private const val PREFS_NAME = "ravnex_studio_prefs_v45"
    private const val KEY_CONFIG_JSON = "export_config_json"
    const val CURRENT_SCHEMA_VERSION = 6

    fun save(context: Context, config: ExportConfig) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_CONFIG_JSON, toJson(config).toString()).apply()
        }
    }

    fun load(context: Context): ExportConfig {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_CONFIG_JSON, null) ?: return ExportConfig()
            fromJson(JSONObject(raw))
        }.getOrDefault(ExportConfig())
    }

    private fun rectToJson(r: NormalizedCropRect): JSONObject = JSONObject()
        .put("left", r.left.toDouble())
        .put("top", r.top.toDouble())
        .put("width", r.width.toDouble())
        .put("height", r.height.toDouble())

    private fun rectFromJson(o: JSONObject?): NormalizedCropRect? {
        if (o == null) return null
        val l = o.optDouble("left", -1.0).toFloat()
        val t = o.optDouble("top", -1.0).toFloat()
        val w = o.optDouble("width", -1.0).toFloat()
        val h = o.optDouble("height", -1.0).toFloat()
        if (!l.isFinite() || !t.isFinite() || !w.isFinite() || !h.isFinite() || w <= 0.02f || h <= 0.02f) return null
        return NormalizedCropRect(l.coerceIn(0f, 0.98f), t.coerceIn(0f, 0.98f), w.coerceIn(0.02f, 1f), h.coerceIn(0.02f, 1f))
    }

    fun toJson(c: ExportConfig): JSONObject = JSONObject().apply {
        put("schemaVersion", CURRENT_SCHEMA_VERSION)
        put("layoutPolicySchemaVersion", LayoutPolicy.LAYOUT_POLICY_SCHEMA_VERSION)
        put("layoutPolicyFingerprint", LayoutPolicy.resolve(c.cropSettings).policyFingerprint)
        put("autoProMode", c.autoProMode)
        put("contentType", c.contentType.id)
        put("targetPlatform", c.targetPlatform.id)
        put("aspectRatios", JSONArray(c.outputAspectRatios.map { it.id }))
        put("customWidth", c.customWidth)
        put("customHeight", c.customHeight)
        put("resolution", c.resolution.id)
        put("fps", c.fps.fps)
        put("qualityProfile", c.qualityProfile.id)
        if (c.manualBitrateKbps != null) put("manualBitrateKbps", c.manualBitrateKbps)
        put("videoCodec", c.videoCodec.id)
        put("audioProcessMode", c.audioProcessMode.id)
        put("renderEngine", c.renderEngine.id)
        put("minDurationSec", c.minDurationSec)
        put("maxDurationSec", c.maxDurationSec)
        put("autoIdealDuration", c.autoIdealDuration)
        put("clipCount", c.clipCount)
        put("excludePreviousClips", c.excludePreviousClips)
        put("cropMode", c.cropMode.name)
        put("cropSettings", JSONObject().apply {
            put("trackingSpeed", c.cropSettings.trackingSpeed.toDouble())
            put("maxAutoZoom", c.cropSettings.maxAutoZoom.toDouble())
            put("faceSafeMargin", c.cropSettings.faceSafeMargin.toDouble())
            put("lockManualFraming", c.cropSettings.lockManualFraming)
            put("editMode", c.cropSettings.editMode.id)
            put("splitPreference", c.cropSettings.splitPreference.id)
            put("blurPolicy", c.cropSettings.blurPolicy.id)
            put("showDiagnosticsPanel", c.cropSettings.showDiagnosticsPanel)
            put("gamingWebcamPreference", c.cropSettings.gamingWebcamPreference.id)
            put("gamingPanelStyle", c.cropSettings.gamingPanelStyle.id)
            c.cropSettings.manualWebcamRoi?.let { put("manualWebcamRoi", rectToJson(it)) }
            c.cropSettings.manualGameRoi?.let { put("manualGameRoi", rectToJson(it)) }
            if (c.cropSettings.manualRoiSourceFingerprint.isNotBlank()) {
                put("manualRoiSourceFingerprint", c.cropSettings.manualRoiSourceFingerprint)
            }
        })
        put("manualFocusX", c.manualFocusX.toDouble())
        put("manualFocusY", c.manualFocusY.toDouble())
        put("manualZoom", c.manualZoom.toDouble())
        put("subtitleStyle", SubtitleStyleStore.toJson(c.subtitleStyle))
        put("speechLanguage", c.speechLanguage)
        put("translateTo", c.translateTo.code)
        put("polishTurkishSubtitlesWithAi", c.polishTurkishSubtitlesWithAi)
        put("aiQualityProfile", c.aiQualityProfile.id)
        put("enhancement", JSONObject()
            .put("enabled", c.enhancement.enabled)
            .put("sharpness", c.enhancement.sharpness.toDouble())
            .put("contrast", c.enhancement.contrast.toDouble())
            .put("saturation", c.enhancement.saturation.toDouble())
            .put("audioNormalize", c.enhancement.audioNormalize))
        put("generateSeoAndCover", c.generateSeoAndCover)
        put("allowCloudVideoUpload", c.allowCloudVideoUpload)
        if (c.customGlossaryText.isNotBlank()) put("customGlossaryText", c.customGlossaryText)
    }

    fun fromJson(o: JSONObject): ExportConfig {
        val ratiosArr = o.optJSONArray("aspectRatios")
        val ratios = if (ratiosArr != null && ratiosArr.length() > 0) {
            (0 until ratiosArr.length()).map { VideoAspectRatio.fromIdOrName(ratiosArr.optString(it)) }.distinct()
        } else listOf(VideoAspectRatio.VERTICAL_9_16)

        val csObj = o.optJSONObject("cropSettings")
        val cropSettings = if (csObj != null) {
            SmartCropSettings(
                trackingSpeed = csObj.optDouble("trackingSpeed", 1.0).toFloat().coerceIn(0.45f, 1.6f),
                maxAutoZoom = csObj.optDouble("maxAutoZoom", 1.25).toFloat().coerceIn(1.0f, 2.5f),
                faceSafeMargin = csObj.optDouble("faceSafeMargin", 0.36).toFloat().coerceIn(0.20f, 0.55f),
                lockManualFraming = csObj.optBoolean("lockManualFraming", false),
                editMode = DirectorEditMode.entries.firstOrNull { it.id == csObj.optString("editMode") } ?: DirectorEditMode.PRO_DIRECTOR,
                splitPreference = SplitPreference.entries.firstOrNull { it.id == csObj.optString("splitPreference") } ?: SplitPreference.AUTO,
                blurPolicy = BlurPolicy.entries.firstOrNull { it.id == csObj.optString("blurPolicy") } ?: BlurPolicy.AUTO,
                showDiagnosticsPanel = csObj.optBoolean("showDiagnosticsPanel", false),
                gamingWebcamPreference = GamingWebcamPreference.entries.firstOrNull { it.id == csObj.optString("gamingWebcamPreference") }
                    ?: GamingWebcamPreference.AUTO,
                gamingPanelStyle = GamingPanelStyle.entries.firstOrNull { it.id == csObj.optString("gamingPanelStyle") }
                    ?: GamingPanelStyle.AUTO_TOP_CAM,
                manualWebcamRoi = rectFromJson(csObj.optJSONObject("manualWebcamRoi")),
                manualGameRoi = rectFromJson(csObj.optJSONObject("manualGameRoi")),
                manualRoiSourceFingerprint = csObj.optString("manualRoiSourceFingerprint", "")
            )
        } else SmartCropSettings()

        val enhObj = o.optJSONObject("enhancement")
        val enhancement = if (enhObj != null) {
            EnhancementConfig(
                enabled = enhObj.optBoolean("enabled", false),
                sharpness = enhObj.optDouble("sharpness", 0.16).toFloat(),
                contrast = enhObj.optDouble("contrast", 1.03).toFloat(),
                saturation = enhObj.optDouble("saturation", 1.04).toFloat(),
                audioNormalize = enhObj.optBoolean("audioNormalize", true)
            )
        } else EnhancementConfig()

        val subObj = o.optJSONObject("subtitleStyle")
        val subtitleStyle = if (subObj != null) {
            runCatching { SubtitleStyleStore.fromJson(subObj) }.getOrDefault(com.ravnex.clip.model.SubtitleStyle())
        } else com.ravnex.clip.model.SubtitleStyle()

        val minSec = o.optInt("minDurationSec", 10).coerceIn(5, 180)
        val maxSec = o.optInt("maxDurationSec", 60).coerceIn(minSec, 240)

        return ExportConfig(
            autoProMode = o.optBoolean("autoProMode", true),
            contentType = VideoContentType.entries.firstOrNull { it.id == o.optString("contentType") } ?: VideoContentType.AUTO,
            targetPlatform = TargetPlatform.entries.firstOrNull { it.id == o.optString("targetPlatform") } ?: TargetPlatform.YOUTUBE_SHORTS,
            outputAspectRatios = ratios,
            customWidth = o.optInt("customWidth", 1080).coerceIn(320, 4096),
            customHeight = o.optInt("customHeight", 1920).coerceIn(240, 4096),
            resolution = ResolutionPreset.fromIdOrName(o.optString("resolution", "1080p")),
            fps = FpsOption.fromInt(o.optInt("fps", 30)),
            qualityProfile = QualityProfile.entries.firstOrNull { it.id == o.optString("qualityProfile") } ?: QualityProfile.HIGH,
            manualBitrateKbps = if (o.has("manualBitrateKbps") && !o.isNull("manualBitrateKbps")) o.optInt("manualBitrateKbps") else null,
            videoCodec = VideoCodecPreference.entries.firstOrNull { it.id == o.optString("videoCodec") } ?: VideoCodecPreference.H264_COMPATIBLE,
            audioProcessMode = AudioProcessMode.entries.firstOrNull { it.id == o.optString("audioProcessMode") } ?: AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
            renderEngine = RenderEngineMode.entries.firstOrNull { it.id == o.optString("renderEngine") } ?: RenderEngineMode.RAVNEX_LOCAL,
            minDurationSec = minSec,
            maxDurationSec = maxSec,
            autoIdealDuration = o.optBoolean("autoIdealDuration", false),
            clipCount = o.optInt("clipCount", 3).coerceIn(1, 12),
            excludePreviousClips = o.optBoolean("excludePreviousClips", true),
            cropMode = runCatching { CropMode.valueOf(o.optString("cropMode")) }.getOrDefault(CropMode.SMART_AUTO),
            cropSettings = cropSettings,
            manualFocusX = o.optDouble("manualFocusX", 0.5).toFloat().coerceIn(0f, 1f),
            manualFocusY = o.optDouble("manualFocusY", 0.5).toFloat().coerceIn(0f, 1f),
            manualZoom = o.optDouble("manualZoom", 1.0).toFloat().coerceIn(1f, 2.5f),
            subtitleStyle = subtitleStyle,
            speechLanguage = o.optString("speechLanguage", "auto").ifBlank { "auto" },
            translateTo = LanguageOption.fromCodeOrName(o.optString("translateTo", "none")),
            polishTurkishSubtitlesWithAi = o.optBoolean("polishTurkishSubtitlesWithAi", false),
            aiQualityProfile = AiQualityProfile.fromIdOrName(o.optString("aiQualityProfile", AiQualityProfile.BALANCED.id)),
            enhancement = enhancement,
            generateSeoAndCover = o.optBoolean("generateSeoAndCover", true),
            allowCloudVideoUpload = o.optBoolean("allowCloudVideoUpload", false),
            customGlossaryText = o.optString("customGlossaryText", "")
        )
    }
}

package com.ravnex.clip.storage

import android.content.Context
import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.ClipSelectionStrategy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.EnhancementConfig
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.SubtitleOutputMode
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.TrackingProfile
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoColorProfile
import com.ravnex.clip.model.VideoContentType
import org.json.JSONArray
import org.json.JSONObject

data class SavedProductionPreset(
    val id: String,
    val name: String,
    val descTr: String,
    val isBuiltIn: Boolean,
    val config: ExportConfig
)

/**
 * V4.6 Saved Production Presets Store (§9):
 *  - Ships 5 ready-to-use built-in 1-tap workflows (Shorts 1080p60, Gaming+Webcam, Podcast/Interview,
 *    Quick Test 720p30, Chronological Series Part 1/2/3).
 *  - Persists user-created custom production presets cleanly across restarts and Backup/Restore
 *    without ever storing API keys!
 */
object ProductionPresetStore {

    private const val PREFS_NAME = "ravnex_production_presets_v46"
    private const val KEY_CUSTOM_PRESETS = "custom_production_presets_json"

    fun builtInPresets(): List<SavedProductionPreset> = listOf(
        SavedProductionPreset(
            id = "builtin_shorts_1080p60",
            name = "Shorts 1080p60",
            descTr = "9:16 · 1080p · 60 FPS · Akıllı Otomatik · Sabit Altyazı",
            isBuiltIn = true,
            config = ExportConfig(
                contentType = VideoContentType.AUTO,
                targetPlatform = TargetPlatform.YOUTUBE_SHORTS,
                outputAspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
                resolution = ResolutionPreset.FHD_1080P,
                fps = FpsOption.FPS_60,
                qualityProfile = QualityProfile.HIGH,
                audioProcessMode = AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
                clipCount = 3,
                minDurationSec = 15,
                maxDurationSec = 58,
                cropMode = CropMode.SMART_AUTO,
                cropSettings = SmartCropSettings().withProfile(TrackingProfile.CLASSIC_SAFE),
                clipOrderMode = ClipOrderMode.RECOMMENDED,
                clipSelectionStrategy = ClipSelectionStrategy.CLASSIC_BALANCED
            )
        ),
        SavedProductionPreset(
            id = "builtin_gaming_webcam",
            name = "Gaming + Webcam",
            descTr = "9:16 · 1080p60 · Üst Kamera + Oyun · Aksiyon/Oyun Seçimi",
            isBuiltIn = true,
            config = ExportConfig(
                contentType = VideoContentType.GAMING,
                targetPlatform = TargetPlatform.YOUTUBE_SHORTS,
                outputAspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
                resolution = ResolutionPreset.FHD_1080P,
                fps = FpsOption.FPS_60,
                qualityProfile = QualityProfile.HIGH,
                audioProcessMode = AudioProcessMode.BALANCED_BROADCAST,
                clipCount = 4,
                minDurationSec = 12,
                maxDurationSec = 50,
                cropMode = CropMode.SMART_AUTO,
                cropSettings = SmartCropSettings()
                    .withProfile(TrackingProfile.DYNAMIC_PRO)
                    .copy(
                        splitPreference = SplitPreference.AUTO,
                        gamingWebcamPreference = GamingWebcamPreference.ON,
                        gamingPanelStyle = GamingPanelStyle.AUTO_TOP_CAM,
                        webcamScaleFraction = 0.30f
                    ),
                enhancement = EnhancementConfig().withColorProfile(VideoColorProfile.GAMING_VIVID),
                clipOrderMode = ClipOrderMode.RECOMMENDED,
                clipSelectionStrategy = ClipSelectionStrategy.ACTION_GAMING
            )
        ),
        SavedProductionPreset(
            id = "builtin_podcast",
            name = "Podcast / Röportaj",
            descTr = "9:16 · 1080p30 · Sakin Sinema Takibi · Yayın Sesi · Konuşma Odaklı",
            isBuiltIn = true,
            config = ExportConfig(
                contentType = VideoContentType.PODCAST_INTERVIEW,
                targetPlatform = TargetPlatform.INSTAGRAM_REELS,
                outputAspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
                resolution = ResolutionPreset.FHD_1080P,
                fps = FpsOption.FPS_30,
                qualityProfile = QualityProfile.HIGH,
                audioProcessMode = AudioProcessMode.SPEECH_CLARITY_DENOISE,
                clipCount = 4,
                minDurationSec = 20,
                maxDurationSec = 60,
                cropMode = CropMode.SMART_AUTO,
                cropSettings = SmartCropSettings().withProfile(TrackingProfile.CINEMA_CALM),
                clipOrderMode = ClipOrderMode.RECOMMENDED,
                clipSelectionStrategy = ClipSelectionStrategy.SPEECH_PODCAST
            )
        ),
        SavedProductionPreset(
            id = "builtin_quick_test_720p30",
            name = "Hızlı Test 720p30",
            descTr = "9:16 · 720p · 30 FPS · 2 Klip · Hızlı kontrol için hafif çıktı",
            isBuiltIn = true,
            config = ExportConfig(
                contentType = VideoContentType.AUTO,
                targetPlatform = TargetPlatform.YOUTUBE_SHORTS,
                outputAspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
                resolution = ResolutionPreset.HD_720P,
                fps = FpsOption.FPS_30,
                qualityProfile = QualityProfile.BALANCED,
                audioProcessMode = AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
                clipCount = 2,
                minDurationSec = 10,
                maxDurationSec = 30,
                cropMode = CropMode.SMART_AUTO,
                clipOrderMode = ClipOrderMode.RECOMMENDED,
                clipSelectionStrategy = ClipSelectionStrategy.CLASSIC_BALANCED
            )
        ),
        SavedProductionPreset(
            id = "builtin_chrono_series",
            name = "Kronolojik Seri (Part 1, 2, 3)",
            descTr = "9:16 · Ardışık bölümleme · Kronolojik sıra · Part numaralandırma açık",
            isBuiltIn = true,
            config = ExportConfig(
                contentType = VideoContentType.AUTO,
                targetPlatform = TargetPlatform.TIKTOK,
                outputAspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
                resolution = ResolutionPreset.FHD_1080P,
                fps = FpsOption.FPS_30,
                qualityProfile = QualityProfile.HIGH,
                audioProcessMode = AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
                clipCount = 5,
                minDurationSec = 20,
                maxDurationSec = 60,
                cropMode = CropMode.SMART_AUTO,
                clipOrderMode = ClipOrderMode.CHRONOLOGICAL,
                clipSelectionStrategy = ClipSelectionStrategy.CHRONOLOGICAL_SERIES,
                seriesPartNumberingEnabled = true,
                burnPartBadgeOnVideo = false
            )
        )
    )

    fun listCustomPresets(context: Context): List<SavedProductionPreset> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM_PRESETS, null) ?: return emptyList()
        return fromJsonArrayString(raw)
    }

    fun listAll(context: Context): List<SavedProductionPreset> =
        builtInPresets() + listCustomPresets(context)

    /**
     * V4.9.2 Safe Preset Application:
     * Built-in presets apply workflow/platform/resolution/FPS/framing defaults WITHOUT silently wiping out
     * the user's explicit SubtitleStyle (including Alt 2 / LOWER_BOTTOM & Personal Watermark), language settings,
     * active brand profile, AI execution policy, or current video's Manual ROI!
     * User-saved custom presets restore their full saved snapshot while still preserving current video Manual ROI.
     */
    fun applyPresetPreservingUserStyle(current: ExportConfig, preset: SavedProductionPreset): ExportConfig {
        val baseCrop = preset.config.cropSettings.copy(
            manualWebcamRoi = current.cropSettings.manualWebcamRoi,
            manualGameRoi = current.cropSettings.manualGameRoi,
            manualRoiSourceFingerprint = current.cropSettings.manualRoiSourceFingerprint
        )
        return if (preset.isBuiltIn) {
            preset.config.copy(
                autoProMode = current.autoProMode,
                aiQualityProfile = current.aiQualityProfile,
                customGlossaryText = current.customGlossaryText,
                subtitleStyle = current.subtitleStyle,
                speechLanguage = current.speechLanguage,
                translateTo = current.translateTo,
                polishTurkishSubtitlesWithAi = current.polishTurkishSubtitlesWithAi,
                seoLanguage = current.seoLanguage,
                activeBrandProfileId = current.activeBrandProfileId,
                aiExecutionPolicyId = current.aiExecutionPolicyId,
                autoPublishEnabled = current.autoPublishEnabled,
                cropSettings = baseCrop
            )
        } else {
            preset.config.copy(
                autoProMode = current.autoProMode,
                aiQualityProfile = current.aiQualityProfile,
                customGlossaryText = current.customGlossaryText,
                cropSettings = baseCrop
            )
        }
    }

    fun saveCustomPreset(context: Context, name: String, config: ExportConfig): List<SavedProductionPreset> {
        val clean = name.trim().take(36)
        if (clean.isEmpty()) return listCustomPresets(context)
        val existing = listCustomPresets(context).filterNot { it.name.equals(clean, ignoreCase = true) }
        val desc = "${config.primaryAspectRatio.shortLabel} · ${config.resolution.label} · ${config.fps.fps} FPS · ${config.clipOrderMode.labelTr.substringBefore(' ')}"
        val next = (existing + SavedProductionPreset(
            id = "custom_${clean.lowercase().replace(Regex("[^a-z0-9]+"), "_")}",
            name = clean,
            descTr = desc,
            isBuiltIn = false,
            config = config
        )).takeLast(12)
        persistCustomList(context, next)
        return next
    }

    fun deleteCustomPreset(context: Context, id: String): List<SavedProductionPreset> {
        val next = listCustomPresets(context).filterNot { it.id == id }
        persistCustomList(context, next)
        return next
    }

    fun mergeRestoredPresets(context: Context, restored: List<SavedProductionPreset>) {
        if (restored.isEmpty()) return
        val current = listCustomPresets(context).toMutableList()
        for (p in restored) {
            if (p.isBuiltIn || p.name.isBlank()) continue
            current.removeAll { it.name.equals(p.name, ignoreCase = true) }
            current += p.copy(isBuiltIn = false)
        }
        persistCustomList(context, current.takeLast(16))
    }

    private fun persistCustomList(context: Context, list: List<SavedProductionPreset>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CUSTOM_PRESETS, toJsonArray(list).toString()).apply()
    }

    // --- Pure JSON codecs (JVM unit-testable) ---

    fun toJsonArray(presets: List<SavedProductionPreset>): JSONArray = JSONArray().apply {
        presets.filterNot { it.isBuiltIn }.forEach { p ->
            put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("descTr", p.descTr)
                    .put("config", StudioPreferencesStore.toJson(p.config))
            )
        }
    }

    fun fromJsonArray(arr: JSONArray?): List<SavedProductionPreset> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name", "").trim()
            val cfgObj = o.optJSONObject("config") ?: return@mapNotNull null
            if (name.isEmpty()) return@mapNotNull null
            val cfg = runCatching { StudioPreferencesStore.fromJson(cfgObj) }.getOrNull() ?: return@mapNotNull null
            SavedProductionPreset(
                id = o.optString("id").ifBlank { "custom_$i" },
                name = name,
                descTr = o.optString("descTr", ""),
                isBuiltIn = false,
                config = cfg
            )
        }
    }

    fun fromJsonArrayString(raw: String): List<SavedProductionPreset> =
        runCatching { fromJsonArray(JSONArray(raw)) }.getOrDefault(emptyList())
}

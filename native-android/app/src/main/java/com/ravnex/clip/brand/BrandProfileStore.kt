package com.ravnex.clip.brand

import android.content.Context
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.PersonalWatermarkConfig
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.subtitle.SubtitleStyleStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Isolated Creator / Brand Profile (§11).
 * Keeps channel tone, language, forbidden words, CTA, default cover theme, watermark defaults, and share privacy
 * strictly separated per brand (e.g., "RAVNEX" vs "Ezgi" vs custom creator profiles).
 */
data class BrandProfile(
    val id: String,
    val name: String,
    val targetLanguage: LanguageOption = LanguageOption.TURKISH,
    val defaultPlatform: TargetPlatform = TargetPlatform.YOUTUBE_SHORTS,
    val toneTr: String = "Net, dürüst, akıcı ve abartısız",
    val forbiddenWords: List<String> = emptyList(),
    val ctaText: String = "",
    val defaultCoverTemplateId: String = "clean_premium",
    val defaultCoverAccentArgb: Int = 0xFFFF2E63.toInt(),
    val defaultWatermark: PersonalWatermarkConfig = PersonalWatermarkConfig(enabled = false),
    val defaultSharePrivacy: String = "private"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("targetLanguage", targetLanguage.name)
        put("defaultPlatform", defaultPlatform.name)
        put("toneTr", toneTr)
        put("forbiddenWords", JSONArray(forbiddenWords))
        put("ctaText", ctaText)
        put("defaultCoverTemplateId", defaultCoverTemplateId)
        put("defaultCoverAccentArgb", defaultCoverAccentArgb)
        put("defaultWatermark", SubtitleStyleStore.watermarkToJson(defaultWatermark))
        put("defaultSharePrivacy", defaultSharePrivacy)
    }

    companion object {
        fun fromJson(o: JSONObject): BrandProfile {
            val fwArr = o.optJSONArray("forbiddenWords")
            val forbidden = mutableListOf<String>()
            if (fwArr != null) {
                for (i in 0 until fwArr.length()) {
                    val w = fwArr.optString(i, "").trim()
                    if (w.isNotEmpty()) forbidden += w
                }
            }
            val lang = runCatching { LanguageOption.valueOf(o.optString("targetLanguage", LanguageOption.TURKISH.name)) }
                .getOrDefault(LanguageOption.TURKISH)
            val platform = runCatching { TargetPlatform.valueOf(o.optString("defaultPlatform", TargetPlatform.YOUTUBE_SHORTS.name)) }
                .getOrDefault(TargetPlatform.YOUTUBE_SHORTS)
            val wm = o.optJSONObject("defaultWatermark")
                ?.let { SubtitleStyleStore.watermarkFromJson(it) }
                ?: PersonalWatermarkConfig(enabled = false)
            return BrandProfile(
                id = o.optString("id", "custom_${System.currentTimeMillis()}").ifBlank { "custom" },
                name = o.optString("name", "Marka Profili").ifBlank { "Marka Profili" },
                targetLanguage = lang,
                defaultPlatform = platform,
                toneTr = o.optString("toneTr", "Net, dürüst, akıcı"),
                forbiddenWords = forbidden.distinct(),
                ctaText = o.optString("ctaText", ""),
                defaultCoverTemplateId = o.optString("defaultCoverTemplateId", "clean_premium"),
                defaultCoverAccentArgb = o.optInt("defaultCoverAccentArgb", 0xFFFF2E63.toInt()),
                defaultWatermark = wm,
                defaultSharePrivacy = o.optString("defaultSharePrivacy", "private")
                    .takeIf { it in setOf("private", "unlisted", "public") } ?: "private"
            )
        }
    }
}

object BrandProfileStore {

    private const val FILE_NAME = "ravnex_brand_profiles_v1.json"

    val defaultProfiles: List<BrandProfile> = listOf(
        BrandProfile(
            id = "brand_ravnex",
            name = "RAVNEX",
            targetLanguage = LanguageOption.TURKISH,
            defaultPlatform = TargetPlatform.YOUTUBE_SHORTS,
            toneTr = "Teknoloji & içerik üretimi odaklı, net, doğal Türkçe, clickbait yok",
            forbiddenWords = listOf("şok", "inanamayacaksınız", "garanti viral"),
            ctaText = "Faydalı bulduysan kaydet ve abone ol.",
            defaultCoverTemplateId = "clean_premium",
            defaultCoverAccentArgb = 0xFFFF2E63.toInt(),
            defaultWatermark = PersonalWatermarkConfig(enabled = false, text = ""),
            defaultSharePrivacy = "private"
        ),
        BrandProfile(
            id = "brand_ezgi",
            name = "Ezgi",
            targetLanguage = LanguageOption.TURKISH,
            defaultPlatform = TargetPlatform.INSTAGRAM_REELS,
            toneTr = "Samimi, sade, akıcı günlük anlatım, doğal başlık",
            forbiddenWords = listOf("clickbait", "şok gelişme"),
            ctaText = "Yorumlarda fikrini paylaş.",
            defaultCoverTemplateId = "cinematic_editorial",
            defaultCoverAccentArgb = 0xFF8B5CF6.toInt(),
            defaultWatermark = PersonalWatermarkConfig(enabled = false, text = ""),
            defaultSharePrivacy = "private"
        )
    )

    fun serializeState(profiles: List<BrandProfile>, activeId: String?): String = JSONObject().apply {
        put("schemaVersion", 1)
        put("activeProfileId", activeId ?: JSONObject.NULL)
        put("profiles", JSONArray().apply { profiles.forEach { put(it.toJson()) } })
    }.toString(2)

    fun deserializeState(raw: String): Pair<List<BrandProfile>, String?> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return defaultProfiles to null
        val arr = root.optJSONArray("profiles")
        val list = mutableListOf<BrandProfile>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list += BrandProfile.fromJson(obj)
            }
        }
        val active = root.optString("activeProfileId", "").takeIf { it.isNotBlank() }
        return (if (list.isEmpty()) defaultProfiles else list.distinctBy { it.id }) to active
    }

    private fun storeFile(context: Context): File = File(context.filesDir, FILE_NAME)

    fun loadAll(context: Context): Pair<List<BrandProfile>, String?> {
        val f = storeFile(context)
        if (!f.isFile) return defaultProfiles to null
        return runCatching { deserializeState(f.readText(Charsets.UTF_8)) }
            .getOrDefault(defaultProfiles to null)
    }

    fun saveAll(context: Context, profiles: List<BrandProfile>, activeId: String?) {
        val f = storeFile(context)
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        runCatching {
            tmp.writeText(serializeState(profiles, activeId), Charsets.UTF_8)
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun upsertProfile(context: Context, profile: BrandProfile, setAsActive: Boolean = false): List<BrandProfile> {
        val (existing, activeId) = loadAll(context)
        val updated = existing.filterNot { it.id == profile.id } + profile
        saveAll(context, updated, if (setAsActive) profile.id else activeId)
        return updated
    }

    fun setActiveProfileId(context: Context, profileId: String?) {
        val (existing, _) = loadAll(context)
        saveAll(context, existing, profileId)
    }

    fun getActiveProfile(context: Context): BrandProfile? {
        val (profiles, activeId) = loadAll(context)
        if (activeId.isNullOrBlank()) return null
        return profiles.firstOrNull { it.id == activeId }
    }

    fun deleteProfile(context: Context, profileId: String): List<BrandProfile> {
        val (existing, activeId) = loadAll(context)
        val remaining = existing.filterNot { it.id == profileId }.ifEmpty { defaultProfiles }
        val nextActive = if (activeId == profileId) null else activeId
        saveAll(context, remaining, nextActive)
        return remaining
    }
}

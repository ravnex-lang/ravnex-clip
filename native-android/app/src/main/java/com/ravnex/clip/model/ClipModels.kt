package com.ravnex.clip.model

import android.graphics.Color
import android.net.Uri
import java.io.File
import java.util.UUID

enum class TargetPlatform(
    val id: String,
    val labelTr: String,
    val shortLabel: String,
    val recommendedMaxSec: Int,
    val maxTitleChars: Int,
    val androidPackages: List<String>
) {
    YOUTUBE_SHORTS("youtube_shorts", "YouTube Shorts", "Shorts", 60, 100, listOf("com.google.android.youtube")),
    TIKTOK("tiktok", "TikTok", "TikTok", 60, 150, listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")),
    INSTAGRAM_REELS("instagram_reels", "Instagram Reels", "Reels", 60, 125, listOf("com.instagram.android")),
    FACEBOOK_REELS("facebook_reels", "Facebook Reels", "FB Reels", 60, 125, listOf("com.facebook.katana")),
    X_VIDEO("x_video", "X (Twitter)", "X", 60, 200, listOf("com.twitter.android"))
}

/** V3 Video Content Type for tailored clip selection, framing & Pro Mode presets. */
enum class VideoContentType(val id: String, val labelTr: String, val aiGuidanceTr: String) {
    AUTO("auto", "Otomatik Algıla", "İçerik türünü transkript ve sahne akışına göre otomatik belirle"),
    PODCAST_INTERVIEW("podcast", "Podcast / Röportaj", "Güçlü fikir, tartışma, çarpıcı soru-cevap, hikaye ve net konuşmacı geçişleri"),
    ENTERTAINMENT_MULTI("entertainment", "Eğlence / Çok Kişili", "Espri, şaşırtıcı tepki, grup dinamiği, yükselen enerji ve tam punchline bitişi"),
    GAMING("gaming", "Oyun / Yayın", "Kritik oyun anı, yüksek gerilim, ani tepki, komik hata veya zafer anı (HUD güvenliği korunur)"),
    VLOG("vlog", "Vlog / Günlük", "Merak uyandıran olay, mekan değişimi, samimi itiraf veya kısa hikaye arkı"),
    EDUCATION("education", "Eğitim / Bilgi", "Net bilgi paketi, adım adım çözüm, şaşırtıcı gerçek veya uygulanabilir ipucu")
}

enum class QualityProfile(val id: String, val labelTr: String, val multiplier: Float, val iFrameIntervalSec: Int, val descTr: String) {
    SOURCE_PRESERVE("source", "Kaynak Kaliteyi Koru", 0.95f, 2, "Kaynak bitrate ve netliğini korur, gereksiz dosya şişirmesini önler"),
    BALANCED("balanced", "Dengeli", 0.82f, 2, "Hızlı kodlama ve sosyal medya yüklemesi için dengeli boyut"),
    HIGH("high", "Yüksek (Önerilen)", 1.12f, 2, "Profesyonel netlik, keskin altyazı ve düşük sıkıştırma kaybı"),
    MAXIMUM("maximum", "Maksimum", 1.48f, 1, "En yüksek bitrate + 1 sn anahtar kare (maksimum hareket keskinliği)")
}

enum class RenderEngineMode(val id: String, val labelTr: String, val descTr: String) {
    RAVNEX_LOCAL("local", "RAVNEX Yerel GPU (Varsayılan)", "%100 cihaz içi, ücretsiz, filigransız, çevrimdışı"),
    CLOUD_ENGINE("cloud", "Harici / Kendi Bulut Motorum", "Yapılandırılan özel FFmpeg/Shotstack/JSON2Video motoru"),
    HYBRID_ENGINE("hybrid", "Hibrit (Bulut + Yerel Yedek)", "Bulut dener, hata olursa otomatik yerel GPU ile tamamlar")
}

enum class ResolutionPreset(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    val optional: Boolean = false
) {
    FHD_1080P("1080p", "1080p", 1080, 1920, false),
    QHD_2K("2K", "2K", 1440, 2560, true),
    UHD_4K("4K", "4K", 2160, 3840, true);

    fun recommendedBitrate(fps: Int, quality: QualityProfile = QualityProfile.HIGH, sourceBitrateBps: Long = 0L): Int {
        val base = when (this) {
            FHD_1080P -> when {
                fps >= 90 -> 22_000_000
                fps >= 45 -> 16_000_000
                else -> 12_000_000
            }
            QHD_2K -> when {
                fps >= 90 -> 38_000_000
                fps >= 45 -> 28_000_000
                else -> 20_000_000
            }
            UHD_4K -> when {
                fps >= 90 -> 62_000_000
                fps >= 45 -> 48_000_000
                else -> 36_000_000
            }
        }
        if (quality == QualityProfile.SOURCE_PRESERVE && sourceBitrateBps > 1_200_000L) {
            val fpsScale = (fps / 30f).coerceIn(0.8f, 2.0f)
            val target = (sourceBitrateBps * 1.12f * fpsScale).toLong()
            return target.coerceIn(5_500_000L, (base * 1.45f).toLong()).toInt()
        }
        return (base * quality.multiplier).toInt().coerceIn(4_500_000, 72_000_000)
    }
}

enum class FpsOption(val fps: Int, val optional: Boolean = false) {
    FPS_24(24, false),
    FPS_30(30, false),
    FPS_45(45, false),
    FPS_60(60, false),
    FPS_90(90, true),
    FPS_120(120, true);

    companion object {
        fun fromInt(value: Int): FpsOption = entries.firstOrNull { it.fps == value } ?: FPS_30
    }
}

enum class CropMode(val labelTr: String, val descriptionTr: String) {
    SMART_AUTO("Akıllı Otomatik", "Ses-görüntü aktif konuşmacı, çift ekran, grup güvenliği veya oyun modunu otomatik seçer"),
    FACE_TRACK("Konuşmacı Takibi", "Anonim yüz kimliği + ses eşleşmeli dudak hareketiyle konuşanı güvenli boşlukla takip eder"),
    OBJECT_TRACK("Ana Nesne & Hareket", "Hareketli nesneyi veya sahne odak noktasını takip eder"),
    SPLIT_SCREEN("Bölünmüş Ekran", "İki konuşmacılı podcast/röportajda üst-alt çift kadraj uygular"),
    GAMING_FACECAM("Oyun + Yüz Kamerası", "Üstte yüz kamerası, altta HUD güvenli oyun/ekran görüntüsü oluşturur"),
    FIT("Tam Görüntü", "Yatay kareyi kesmeden 9:16 içine eksiksiz yerleştirir"),
    BLUR_BG("Bulanık Arka Plan", "Grup sahnelerinde tüm kişileri net korur, arkayı bulanık 9:16 doldurur"),
    MANUAL("Manuel Kadraj", "Yatay/dikey odak ve yakınlaştırmayı siz belirlersiniz")
}

data class CropKeyframe(
    val timeMs: Long,
    /** Primary focus horizontal center [0..1] in upright display coordinates. */
    val centerX: Float,
    /** Primary focus vertical center [0..1] in upright display coordinates. */
    val centerY: Float,
    val zoom: Float = 1.0f,
    val isSceneCut: Boolean = false,
    /** Secondary focus point used in SPLIT_SCREEN (speaker B) or GAMING_FACECAM (corner webcam). */
    val secondaryX: Float = 0.78f,
    val secondaryY: Float = 0.42f,
    val secondaryZoom: Float = 1.15f,
    /** Optional detected primary face box extents (normalized) used to enforce uncut face margins! */
    val primaryFaceW: Float = 0f,
    val primaryFaceH: Float = 0f
)

data class CropQualityMetrics(
    val faceInFrameRatio: Float = 1f,
    val totalFaceFrames: Int = 0,
    val speakerSwitchCount: Int = 0,
    val excessiveJumpCount: Int = 0,
    val lowConfidenceFallbackFrames: Int = 0,
    val analysisTimeMs: Long = 0L
)

data class NormalizedCropRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

data class SubtitleWord(
    val text: String,
    val startMs: Long,
    val endMs: Long
)

data class SubtitleCue(
    val id: String = UUID.randomUUID().toString(),
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val translatedText: String? = null,
    val speakerLabel: String? = null,
    val words: List<SubtitleWord> = emptyList(),
    /** True ONLY when words came from real ASR word-level timestamps (e.g. Groq Whisper); false = estimated timing! */
    val hasRealWordTimestamps: Boolean = false
)

enum class SubtitlePosition(val labelTr: String, val defaultYFraction: Float) {
    TOP("Üst", 0.14f),
    MIDDLE("Orta", 0.50f),
    BOTTOM("Alt", 0.79f)
}

enum class SubtitleFontFamily(val id: String, val labelTr: String, val androidFamily: String, val styleFlags: Int) {
    SANS_BLACK("sans_black", "Kalın Modern", "sans-serif-black", android.graphics.Typeface.BOLD),
    SANS_BOLD("sans_bold", "Temiz Sans", "sans-serif", android.graphics.Typeface.BOLD),
    SANS_CONDENSED("sans_condensed", "Dar / Başlık", "sans-serif-condensed", android.graphics.Typeface.BOLD),
    SANS_MEDIUM("sans_medium", "Dengeli Orta", "sans-serif-medium", android.graphics.Typeface.NORMAL),
    SERIF_BOLD("serif_bold", "Sinematik Serif", "serif", android.graphics.Typeface.BOLD),
    MONO_BOLD("mono_bold", "Oyun / Mono", "monospace", android.graphics.Typeface.BOLD)
}

enum class SubtitleAnimation(val id: String, val labelTr: String) {
    NONE("none", "Sabit"),
    WORD_HIGHLIGHT("word_highlight", "Kelime Vurgusu"),
    KARAOKE_POP("karaoke_pop", "Karaoke Pop"),
    SOFT_FADE("soft_fade", "Yumuşak Giriş")
}

/** 14 modern studio presets (>= 12 required) covering Shorts, Reels, TikTok, Podcasts, News, Gaming & Bilingual. */
enum class SubtitlePreset(val id: String, val labelTr: String) {
    MODERN_BOLD("modern_bold", "Kalın Modern"),
    HORMOZI_YELLOW("hormozi_yellow", "Hormozi Sarı Karaoke"),
    NEON_PURPLE("neon_purple", "RAVNEX Mor Vurgu"),
    YELLOW_POP("yellow_pop", "Altın Sarı Vurgu"),
    BOXED_CLEAN("boxed_clean", "Podcast Kutu"),
    MINIMAL_SHADOW("minimal_shadow", "Minimal Gölge"),
    CRIMSON_HOOK("crimson_hook", "Kırmızı Kanca"),
    CYAN_FLOW("cyan_flow", "Turkuaz Akış"),
    GREEN_VIRAL("green_viral", "Neon Yeşil Viral"),
    CINEMA_SERIF("cinema_serif", "Sinematik Serif"),
    YELLOW_BOX_BLACK("yellow_box_black", "Sarı Bant / Siyah"),
    GAMING_ARCADE("gaming_arcade", "Oyun / Arcade"),
    NEWS_LOWER("news_lower", "Haber Bandı"),
    DUAL_BILINGUAL_PRO("dual_bilingual_pro", "Çift Dil Pro")
}

enum class TranslationDisplayMode(val labelTr: String) {
    ORIGINAL_ONLY("Yalnızca Orijinal"),
    TRANSLATED_ONLY("Yalnızca Çeviri"),
    DUAL_BILINGUAL("Çift Dil (Alt Alta)")
}

enum class LanguageOption(val code: String, val labelTr: String) {
    NONE("none", "Çeviri Yok"),
    TURKISH("tr", "Türkçe"),
    ENGLISH("en", "İngilizce"),
    GERMAN("de", "Almanca"),
    FRENCH("fr", "Fransızca"),
    SPANISH("es", "İspanyolca"),
    ARABIC("ar", "Arapça"),
    RUSSIAN("ru", "Rusça")
}

data class SubtitleStyle(
    val enabled: Boolean = true,
    val preset: SubtitlePreset = SubtitlePreset.MODERN_BOLD,
    val fontFamily: SubtitleFontFamily = SubtitleFontFamily.SANS_BLACK,
    val position: SubtitlePosition = SubtitlePosition.BOTTOM,
    /** Fine vertical anchor [0.10..0.88] when customized; null uses position default. */
    val customVerticalY: Float? = null,
    /** Fine horizontal offset [-0.15..0.15]; 0.0 keeps strict independent center alignment. */
    val horizontalOffsetFraction: Float = 0f,
    /** V3 balanced mobile-legible default (58px at 1080p width — crisp without overwhelming faces). */
    val textSizePx: Float = 58f,
    val textColor: Int = Color.WHITE,
    val highlightColor: Int = Color.rgb(255, 224, 51),
    val strokeColor: Int = Color.BLACK,
    val strokeWidthPx: Float = 6.5f,
    val shadowRadiusPx: Float = 6f,
    val backgroundColor: Int = Color.rgb(10, 10, 16),
    val backgroundAlpha: Int = 155,
    val lineSpacingMultiplier: Float = 1.26f,
    /** Default max 2 lines per screen (user can customize 1..3). */
    val maxLines: Int = 2,
    /** Legacy char hint kept only as fallback; V3 wraps by real Paint pixel width + anti-orphan balancing! */
    val maxCharsPerLine: Int = 36,
    val animation: SubtitleAnimation = SubtitleAnimation.NONE,
    val wordHighlightAnimation: Boolean = false,
    val translationMode: TranslationDisplayMode = TranslationDisplayMode.ORIGINAL_ONLY,
    val customPresetName: String? = null
) {
    fun withPreset(newPreset: SubtitlePreset): SubtitleStyle = when (newPreset) {
        SubtitlePreset.MODERN_BOLD -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 58f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK, strokeWidthPx = 6.5f, shadowRadiusPx = 6f,
            backgroundColor = Color.rgb(10, 10, 16), backgroundAlpha = 150,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false
        )
        SubtitlePreset.HORMOZI_YELLOW -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 64f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 232, 31),
            strokeColor = Color.BLACK, strokeWidthPx = 9f, shadowRadiusPx = 8f,
            backgroundAlpha = 0, animation = SubtitleAnimation.KARAOKE_POP, wordHighlightAnimation = true
        )
        SubtitlePreset.NEON_PURPLE -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 58f, textColor = Color.WHITE, highlightColor = Color.rgb(164, 146, 255),
            strokeColor = Color.rgb(24, 12, 54), strokeWidthPx = 7.5f, shadowRadiusPx = 9f,
            backgroundColor = Color.rgb(26, 18, 52), backgroundAlpha = 140,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true
        )
        SubtitlePreset.YELLOW_POP -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.rgb(255, 230, 48), highlightColor = Color.WHITE,
            strokeColor = Color.BLACK, strokeWidthPx = 8f, shadowRadiusPx = 6f,
            backgroundAlpha = 90, animation = SubtitleAnimation.NONE, wordHighlightAnimation = false
        )
        SubtitlePreset.BOXED_CLEAN -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 56f, textColor = Color.WHITE, highlightColor = Color.rgb(108, 99, 255),
            strokeColor = Color.BLACK, strokeWidthPx = 2.5f, shadowRadiusPx = 2f,
            backgroundColor = Color.rgb(12, 14, 22), backgroundAlpha = 215,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false
        )
        SubtitlePreset.MINIMAL_SHADOW -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_MEDIUM,
            textSizePx = 54f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK, strokeWidthPx = 4f, shadowRadiusPx = 10f,
            backgroundAlpha = 0, animation = SubtitleAnimation.SOFT_FADE, wordHighlightAnimation = false
        )
        SubtitlePreset.CRIMSON_HOOK -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 72, 102),
            strokeColor = Color.BLACK, strokeWidthPx = 7.5f, shadowRadiusPx = 7f,
            backgroundColor = Color.rgb(34, 8, 16), backgroundAlpha = 145,
            animation = SubtitleAnimation.KARAOKE_POP, wordHighlightAnimation = true
        )
        SubtitlePreset.CYAN_FLOW -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 58f, textColor = Color.rgb(235, 252, 255), highlightColor = Color.rgb(46, 232, 255),
            strokeColor = Color.rgb(6, 28, 38), strokeWidthPx = 6.5f, shadowRadiusPx = 8f,
            backgroundAlpha = 110, animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true
        )
        SubtitlePreset.GREEN_VIRAL -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 62f, textColor = Color.WHITE, highlightColor = Color.rgb(74, 245, 132),
            strokeColor = Color.BLACK, strokeWidthPx = 8.5f, shadowRadiusPx = 7f,
            backgroundAlpha = 0, animation = SubtitleAnimation.KARAOKE_POP, wordHighlightAnimation = true
        )
        SubtitlePreset.CINEMA_SERIF -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SERIF_BOLD,
            textSizePx = 56f, textColor = Color.rgb(250, 246, 236), highlightColor = Color.rgb(255, 214, 120),
            strokeColor = Color.BLACK, strokeWidthPx = 4f, shadowRadiusPx = 12f,
            backgroundAlpha = 0, animation = SubtitleAnimation.SOFT_FADE, wordHighlightAnimation = false
        )
        SubtitlePreset.YELLOW_BOX_BLACK -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_CONDENSED,
            textSizePx = 60f, textColor = Color.rgb(14, 14, 18), highlightColor = Color.rgb(185, 20, 45),
            strokeColor = Color.TRANSPARENT, strokeWidthPx = 0f, shadowRadiusPx = 0f,
            backgroundColor = Color.rgb(255, 218, 36), backgroundAlpha = 240,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false
        )
        SubtitlePreset.GAMING_ARCADE -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.MONO_BOLD,
            textSizePx = 54f, textColor = Color.rgb(255, 255, 255), highlightColor = Color.rgb(0, 245, 212),
            strokeColor = Color.rgb(120, 20, 140), strokeWidthPx = 6.5f, shadowRadiusPx = 10f,
            backgroundColor = Color.rgb(14, 8, 28), backgroundAlpha = 175,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true
        )
        SubtitlePreset.NEWS_LOWER -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_CONDENSED,
            textSizePx = 56f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 196, 0),
            strokeColor = Color.BLACK, strokeWidthPx = 2f, shadowRadiusPx = 0f,
            backgroundColor = Color.rgb(18, 22, 34), backgroundAlpha = 235,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false
        )
        SubtitlePreset.DUAL_BILINGUAL_PRO -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 54f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK, strokeWidthPx = 6f, shadowRadiusPx = 5f,
            backgroundColor = Color.rgb(10, 12, 20), backgroundAlpha = 180,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false,
            translationMode = TranslationDisplayMode.DUAL_BILINGUAL
        )
    }
}

data class EnhancementConfig(
    val enabled: Boolean = false,
    val sharpness: Float = 0.18f,
    val contrast: Float = 1.04f,
    val saturation: Float = 1.05f,
    val audioNormalize: Boolean = true
)

data class VideoMetadata(
    val uri: Uri,
    val displayName: String,
    val localFilePath: String,
    val codedWidth: Int,
    val codedHeight: Int,
    val rotationDegrees: Int,
    val durationMs: Long,
    val fps: Float,
    val hasAudio: Boolean,
    val audioMime: String?,
    val audioSampleRate: Int,
    val audioChannels: Int,
    val bitrateBps: Long,
    val fileSizeBytes: Long
) {
    val displayWidth: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) codedHeight else codedWidth
    val displayHeight: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) codedWidth else codedHeight

    /** Unique fingerprint preventing transcript/subtitle leakage across different source videos. */
    val fingerprint: String
        get() = "${displayName}_${fileSizeBytes}_${durationMs}_${codedWidth}x${codedHeight}"

    /** True when source video looks suspiciously short (e.g., accidentally re-picked a 17s exported clip). */
    fun isShortForMultiClip(minDurationSec: Int, requestedCount: Int): Boolean {
        val requiredMs = (minDurationSec * requestedCount * 1000L).coerceAtLeast(25_000L)
        return durationMs < requiredMs
    }
}

data class SeoPackage(
    val platform: TargetPlatform,
    val primaryTitle: String,
    val alternativeTitles: List<String>,
    val description: String,
    val keywords: List<String>,
    val hashtags: List<String>,
    val youtubeTags: List<String>,
    val coverHeadline: String,
    val summary: String,
    val targetAudience: String,
    val hookSuggestion: String,
    /** Always clearly marked as heuristic/AI estimate, NEVER real platform trend data or guaranteed views. */
    val estimatedRetentionLabel: String,
    val generatedBy: String
)

enum class ClipStatus {
    PENDING,
    TRACKING,
    ENCODING,
    READY,
    FAILED
}

data class ExportedVideoInfo(
    val width: Int,
    val height: Int,
    val fps: Float,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val bitrateKbps: Int,
    val hasAudio: Boolean,
    val videoCodec: String,
    val encoderUsed: String,
    val healthCheckPassed: Boolean = true,
    val healthNote: String? = null,
    val savedGalleryUri: String? = null,
    val avSyncDriftMs: Long = 0L,
    val renderDurationMs: Long = 0L
)

data class ClipCandidate(
    val id: String = UUID.randomUUID().toString(),
    val jobId: String = "",
    val sourceFingerprint: String = "",
    val sourceDisplayName: String = "",
    val index: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val score: Float,
    val reason: String,
    val selectionSource: String,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    /** Resolved concrete layout chosen by SMART_AUTO director (e.g., FACE_TRACK, SPLIT_SCREEN, BLUR_BG, GAMING_FACECAM). */
    val resolvedCropMode: CropMode = CropMode.FACE_TRACK,
    val cropMetrics: CropQualityMetrics? = null,
    val manualFocusX: Float = 0.5f,
    val manualFocusY: Float = 0.5f,
    val manualZoom: Float = 1.0f,
    val cropTrack: List<CropKeyframe> = emptyList(),
    val subtitles: List<SubtitleCue> = emptyList(),
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val seo: SeoPackage? = null,
    val coverImageFile: File? = null,
    val outputFile: File? = null,
    val exportInfo: ExportedVideoInfo? = null,
    val status: ClipStatus = ClipStatus.PENDING,
    val progress: Float = 0f,
    val errorMessage: String? = null
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class AiUsageEvent(
    val timestampMs: Long = System.currentTimeMillis(),
    val taskLabel: String,
    val providerName: String,
    val model: String,
    val costTier: String,
    val success: Boolean,
    val detail: String
)

data class JobRecord(
    val jobId: String,
    val createdAtMs: Long,
    val sourceFingerprint: String,
    val sourceDisplayName: String,
    val sourceDurationMs: Long,
    val sourceResolution: String,
    val sourceFps: Float,
    val platform: TargetPlatform,
    val clips: List<ClipCandidate>,
    val completed: Boolean
)

data class ExportConfig(
    val autoProMode: Boolean = true,
    val contentType: VideoContentType = VideoContentType.AUTO,
    val targetPlatform: TargetPlatform = TargetPlatform.YOUTUBE_SHORTS,
    val resolution: ResolutionPreset = ResolutionPreset.FHD_1080P,
    val fps: FpsOption = FpsOption.FPS_30,
    val qualityProfile: QualityProfile = QualityProfile.HIGH,
    val renderEngine: RenderEngineMode = RenderEngineMode.RAVNEX_LOCAL,
    val minDurationSec: Int = 10,
    val maxDurationSec: Int = 60,
    val clipCount: Int = 3,
    val excludePreviousClips: Boolean = true,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    val manualFocusX: Float = 0.5f,
    val manualFocusY: Float = 0.5f,
    val manualZoom: Float = 1.0f,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val speechLanguage: String = "auto",
    val translateTo: LanguageOption = LanguageOption.NONE,
    val polishTurkishSubtitlesWithAi: Boolean = false,
    val enhancement: EnhancementConfig = EnhancementConfig(),
    val generateSeoAndCover: Boolean = true
)

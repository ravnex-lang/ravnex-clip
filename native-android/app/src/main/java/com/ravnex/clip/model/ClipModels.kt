package com.ravnex.clip.model

import android.graphics.Color
import android.net.Uri
import java.io.File
import java.util.UUID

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

    fun recommendedBitrate(fps: Int): Int {
        val base = when (this) {
            FHD_1080P -> when {
                fps >= 90 -> 24_000_000
                fps >= 45 -> 18_000_000
                else -> 12_000_000
            }
            QHD_2K -> when {
                fps >= 90 -> 40_000_000
                fps >= 45 -> 30_000_000
                else -> 22_000_000
            }
            UHD_4K -> when {
                fps >= 90 -> 65_000_000
                fps >= 45 -> 52_000_000
                else -> 40_000_000
            }
        }
        return base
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
    SMART_AUTO("Akıllı Otomatik", "Yüz takibi + hareket algılama (sahne kesmelerine duyarlı)"),
    FACE_TRACK("Yüz Takibi", "ML Kit yüz algılama ile konuşmacıyı odakta tutar"),
    OBJECT_TRACK("Hareket & Konu", "Hareketli nesne veya sahne merkezini takip eder"),
    CENTER("Merkez 9:16", "Videoyu tam ortadan 9:16 keser"),
    FIT("Sığdır", "Tüm yatay kareyi bozmadan 9:16 içine yerleştirir"),
    BLUR_BG("Bulanık Arka Plan", "Yatay videoyu ortada korur, arkayı bulanık 9:16 doldurur"),
    MANUAL("Manuel Kadraj", "Yatay/dikey odak ve yakınlaştırmayı siz belirlersiniz")
}

data class CropKeyframe(
    val timeMs: Long,
    /** Normalized horizontal center [0..1] in upright display coordinates. */
    val centerX: Float,
    /** Normalized vertical center [0..1] in upright display coordinates. */
    val centerY: Float,
    /** Optional zoom multiplier >= 1.0f. */
    val zoom: Float = 1.0f,
    /** True when a hard scene cut occurs here (camera snaps without slow pan). */
    val isSceneCut: Boolean = false
)

/** Normalized UV crop rectangle in [0..1] of upright source display frame. */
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
    val words: List<SubtitleWord> = emptyList()
)

enum class SubtitlePosition(val labelTr: String) {
    TOP("Üst"),
    MIDDLE("Orta"),
    BOTTOM("Alt")
}

enum class SubtitlePreset(val labelTr: String) {
    MODERN_BOLD("Kalın Modern"),
    YELLOW_POP("Sarı Vurgu"),
    BOXED_CLEAN("Arka Plan Kutusu"),
    MINIMAL_SHADOW("Minimal Gölge"),
    KARAOKE_HIGHLIGHT("Kelime Vurgulu")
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
    val position: SubtitlePosition = SubtitlePosition.BOTTOM,
    val textSizePx: Float = 62f,
    val textColor: Int = Color.WHITE,
    val highlightColor: Int = Color.rgb(255, 224, 51),
    val strokeColor: Int = Color.BLACK,
    val strokeWidthPx: Float = 7f,
    val backgroundAlpha: Int = 155,
    val maxCharsPerLine: Int = 26,
    val wordHighlightAnimation: Boolean = false,
    val translationMode: TranslationDisplayMode = TranslationDisplayMode.ORIGINAL_ONLY
) {
    fun withPreset(newPreset: SubtitlePreset): SubtitleStyle = when (newPreset) {
        SubtitlePreset.MODERN_BOLD -> copy(
            preset = newPreset,
            textColor = Color.WHITE,
            highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK,
            strokeWidthPx = 7f,
            backgroundAlpha = 150,
            wordHighlightAnimation = false
        )
        SubtitlePreset.YELLOW_POP -> copy(
            preset = newPreset,
            textColor = Color.rgb(255, 230, 48),
            highlightColor = Color.WHITE,
            strokeColor = Color.BLACK,
            strokeWidthPx = 9f,
            backgroundAlpha = 95,
            wordHighlightAnimation = false
        )
        SubtitlePreset.BOXED_CLEAN -> copy(
            preset = newPreset,
            textColor = Color.WHITE,
            highlightColor = Color.rgb(108, 99, 255),
            strokeColor = Color.BLACK,
            strokeWidthPx = 3f,
            backgroundAlpha = 205,
            wordHighlightAnimation = false
        )
        SubtitlePreset.MINIMAL_SHADOW -> copy(
            preset = newPreset,
            textColor = Color.WHITE,
            highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK,
            strokeWidthPx = 6f,
            backgroundAlpha = 0,
            wordHighlightAnimation = false
        )
        SubtitlePreset.KARAOKE_HIGHLIGHT -> copy(
            preset = newPreset,
            textColor = Color.WHITE,
            highlightColor = Color.rgb(255, 215, 0),
            strokeColor = Color.BLACK,
            strokeWidthPx = 8f,
            backgroundAlpha = 145,
            wordHighlightAnimation = true
        )
    }
}

data class EnhancementConfig(
    val enabled: Boolean = false,
    val sharpness: Float = 0.25f,
    val contrast: Float = 1.06f,
    val saturation: Float = 1.08f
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
    /** Upright display width after applying rotation metadata. */
    val displayWidth: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) codedHeight else codedWidth
    /** Upright display height after applying rotation metadata. */
    val displayHeight: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) codedWidth else codedHeight
}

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
    val savedGalleryUri: String? = null
)

data class ClipCandidate(
    val id: String = UUID.randomUUID().toString(),
    val index: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val score: Float,
    val reason: String,
    val selectionSource: String,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    val manualFocusX: Float = 0.5f,
    val manualFocusY: Float = 0.5f,
    val manualZoom: Float = 1.0f,
    val cropTrack: List<CropKeyframe> = emptyList(),
    val subtitles: List<SubtitleCue> = emptyList(),
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val outputFile: File? = null,
    val exportInfo: ExportedVideoInfo? = null,
    val status: ClipStatus = ClipStatus.PENDING,
    val progress: Float = 0f,
    val errorMessage: String? = null
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class ExportConfig(
    val resolution: ResolutionPreset = ResolutionPreset.FHD_1080P,
    val fps: FpsOption = FpsOption.FPS_30,
    val minDurationSec: Int = 10,
    val maxDurationSec: Int = 60,
    val clipCount: Int = 3,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    val manualFocusX: Float = 0.5f,
    val manualFocusY: Float = 0.5f,
    val manualZoom: Float = 1.0f,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val speechLanguage: String = "tr",
    val translateTo: LanguageOption = LanguageOption.NONE,
    val enhancement: EnhancementConfig = EnhancementConfig()
)

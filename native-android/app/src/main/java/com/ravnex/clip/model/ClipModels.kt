package com.ravnex.clip.model

import android.graphics.Color
import android.net.Uri
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * V4 Multi-Format Output Aspect Ratios (Section 4):
 * Covers every mandatory standard ratio (9:16, 16:9, 1:1, 4:5, 4:3, 3:4, 21:9, Original) + Custom.
 */
enum class VideoAspectRatio(
    val id: String,
    val labelTr: String,
    val shortLabel: String,
    val ratioW: Int,
    val ratioH: Int,
    val fileTag: String,
    val platformHintTr: String
) {
    VERTICAL_9_16("9:16", "9:16 Dikey", "9:16", 9, 16, "9x16", "Shorts · Reels · TikTok (tam ekran dikey)"),
    LANDSCAPE_16_9("16:9", "16:9 Yatay", "16:9", 16, 9, "16x9", "YouTube Yatay · X · Sunum"),
    SQUARE_1_1("1:1", "1:1 Kare", "1:1", 1, 1, "1x1", "Instagram · X · Kare Gönderi"),
    PORTRAIT_4_5("4:5", "4:5 Akış Dikey", "4:5", 4, 5, "4x5", "Instagram / Facebook Akış"),
    CLASSIC_4_3("4:3", "4:3 Klasik Yatay", "4:3", 4, 3, "4x3", "Klasik Yatay · Eğitim / Sunum"),
    PORTRAIT_3_4("3:4", "3:4 Portre", "3:4", 3, 4, "3x4", "Dikey Gönderi · Portre"),
    ULTRAWIDE_21_9("21:9", "21:9 Sinematik", "21:9", 21, 9, "21x9", "Sinematik Geniş (gerçek 7:3 · 2520×1080)"),
    ORIGINAL("original", "Orijinal Oran", "Orijinal", 0, 0, "orig", "Kaynak en-boy ve yönünü aynen korur"),
    CUSTOM("custom", "Özel Boyut", "Özel", 0, 0, "custom", "Kullanıcı tanımlı çift piksel boyut");

    fun numericAspect(srcDisplayW: Int = 1920, srcDisplayH: Int = 1080, customW: Int = 1080, customH: Int = 1920): Float =
        when (this) {
            ORIGINAL -> if (srcDisplayW > 0 && srcDisplayH > 0) srcDisplayW.toFloat() / srcDisplayH.toFloat() else (16f / 9f)
            CUSTOM -> if (customW > 0 && customH > 0) customW.toFloat() / customH.toFloat() else (9f / 16f)
            else -> ratioW.toFloat() / ratioH.toFloat()
        }

    companion object {
        val mandatoryPresets: List<VideoAspectRatio> = listOf(
            VERTICAL_9_16, LANDSCAPE_16_9, SQUARE_1_1, PORTRAIT_4_5,
            CLASSIC_4_3, PORTRAIT_3_4, ULTRAWIDE_21_9, ORIGINAL
        )

        fun fromIdOrName(value: String?): VideoAspectRatio {
            if (value.isNullOrBlank()) return VERTICAL_9_16
            return entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: VERTICAL_9_16
        }
    }
}

/**
 * Pure multi-format dimension & bitrate math (100% JVM unit-testable).
 * Always guarantees strictly even (divisible by 2) dimensions for H.264/H.265 YUV420P encoders.
 */
object OutputDimensionMath {

    fun toEven(value: Int, minVal: Int = 240, maxVal: Int = 4096): Int {
        val clamped = value.coerceIn(minVal, maxVal)
        return (clamped / 2) * 2
    }

    /**
     * Resolves exact (width, height) for any [aspect] + [resolution] tier.
     * For 1080p tier:
     *  - 9:16 = 1080×1920, 16:9 = 1920×1080, 1:1 = 1080×1080, 4:5 = 1080×1350,
     *    4:3 = 1440×1080, 3:4 = 1080×1440, 21:9 = 2520×1080 (exact 7:3).
     *  - ORIGINAL preserves source orientation and aspect scaled cleanly to the chosen short-side tier.
     *  - CUSTOM clamps to safe even pixel bounds [320..4096].
     */
    fun resolveDimensions(
        aspect: VideoAspectRatio,
        resolution: ResolutionPreset,
        srcDisplayW: Int = 1920,
        srcDisplayH: Int = 1080,
        customW: Int = 1080,
        customH: Int = 1920
    ): Pair<Int, Int> {
        val shortEdge = resolution.shortEdgePx
        return when (aspect) {
            VideoAspectRatio.VERTICAL_9_16 -> toEven(shortEdge) to toEven((shortEdge * 16.0 / 9.0).roundToInt())
            VideoAspectRatio.LANDSCAPE_16_9 -> toEven((shortEdge * 16.0 / 9.0).roundToInt()) to toEven(shortEdge)
            VideoAspectRatio.SQUARE_1_1 -> toEven(shortEdge) to toEven(shortEdge)
            VideoAspectRatio.PORTRAIT_4_5 -> toEven(shortEdge) to toEven((shortEdge * 5.0 / 4.0).roundToInt())
            VideoAspectRatio.CLASSIC_4_3 -> toEven((shortEdge * 4.0 / 3.0).roundToInt()) to toEven(shortEdge)
            VideoAspectRatio.PORTRAIT_3_4 -> toEven(shortEdge) to toEven((shortEdge * 4.0 / 3.0).roundToInt())
            VideoAspectRatio.ULTRAWIDE_21_9 -> toEven((shortEdge * 7.0 / 3.0).roundToInt()) to toEven(shortEdge)
            VideoAspectRatio.ORIGINAL -> {
                val sw = srcDisplayW.coerceAtLeast(320)
                val sh = srcDisplayH.coerceAtLeast(240)
                val srcShort = minOf(sw, sh).toDouble()
                val scale = shortEdge.toDouble() / srcShort
                val w = toEven((sw * scale).roundToInt(), minVal = 240, maxVal = 4096)
                val h = toEven((sh * scale).roundToInt(), minVal = 240, maxVal = 4096)
                w to h
            }
            VideoAspectRatio.CUSTOM -> toEven(customW, minVal = 320, maxVal = 4096) to toEven(customH, minVal = 240, maxVal = 4096)
        }
    }

    /**
     * Proposes the nearest encoder-safe even dimensions that STRICTLY preserve [width]/[height] aspect ratio
     * when a wide format like 21:9 (2520×1080) or Custom exceeds hardware encoder limits.
     * NEVER silently alters aspect ratio!
     */
    fun scaleDownPreservingAspect(
        width: Int,
        height: Int,
        maxLongEdge: Int,
        maxShortEdge: Int
    ): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1080 to 1920
        val isLandscape = width >= height
        val longEdge = maxOf(width, height)
        val shortEdge = minOf(width, height)
        val scaleLong = if (longEdge > maxLongEdge) maxLongEdge.toDouble() / longEdge else 1.0
        val scaleShort = if (shortEdge > maxShortEdge) maxShortEdge.toDouble() / shortEdge else 1.0
        val scale = minOf(scaleLong, scaleShort).coerceIn(0.15, 1.0)
        val targetAspect = width.toDouble() / height.toDouble()

        val scaledShort = toEven((shortEdge * scale).roundToInt(), minVal = 240, maxVal = maxShortEdge)
        var bestW = toEven((width * scale).roundToInt(), minVal = 240, maxVal = if (isLandscape) maxLongEdge else maxShortEdge)
        var bestH = toEven((height * scale).roundToInt(), minVal = 240, maxVal = if (isLandscape) maxShortEdge else maxLongEdge)
        var bestErr = abs((bestW.toDouble() / bestH.toDouble()) - targetAspect)

        // Fine search around scaledShort to minimize aspect-ratio rounding drift while keeping even pixels
        for (delta in -16..16 step 2) {
            val candShort = (scaledShort + delta).coerceIn(240, maxShortEdge)
            val candW = if (isLandscape) toEven((candShort * targetAspect).roundToInt(), 240, maxLongEdge) else toEven(candShort, 240, maxShortEdge)
            val candH = if (isLandscape) toEven(candShort, 240, maxShortEdge) else toEven((candShort / targetAspect).roundToInt(), 240, maxLongEdge)
            if (maxOf(candW, candH) <= maxLongEdge && minOf(candW, candH) <= maxShortEdge) {
                val err = abs((candW.toDouble() / candH.toDouble()) - targetAspect)
                if (err < bestErr) {
                    bestErr = err
                    bestW = candW
                    bestH = candH
                }
            }
        }
        return bestW to bestH
    }

    /** Area-, FPS-, and codec-aware bitrate calculation supporting 360p through 4K and every aspect ratio. */
    fun recommendedBitrateBps(
        width: Int,
        height: Int,
        fps: Int,
        quality: QualityProfile = QualityProfile.HIGH,
        sourceBitrateBps: Long = 0L,
        manualBitrateKbps: Int? = null,
        codec: VideoCodecPreference = VideoCodecPreference.H264_COMPATIBLE
    ): Int {
        if (manualBitrateKbps != null && manualBitrateKbps > 0) {
            val (minKbps, maxKbps) = manualBitrateBoundsKbps(width, height, fps)
            return manualBitrateKbps.coerceIn(minKbps, maxKbps) * 1000
        }
        val pixels = (width.toLong() * height.toLong()).coerceAtLeast(360L * 480L)
        val areaScale = (pixels.toDouble() / (1080.0 * 1920.0)).coerceIn(0.14, 4.5)
        val base1080 = when {
            fps >= 90 -> 22_000_000.0
            fps >= 45 -> 16_000_000.0
            else -> 12_000_000.0
        }
        val codecFactor = if (codec == VideoCodecPreference.H265_HEVC_OPTIONAL) 0.74 else 1.0
        val baseForDim = (base1080 * Math.pow(areaScale, 0.84) * codecFactor).toLong().coerceIn(900_000L, 68_000_000L)
        if (quality == QualityProfile.SOURCE_PRESERVE && sourceBitrateBps > 500_000L) {
            val fpsScale = (fps / 30f).coerceIn(0.8f, 2.0f)
            val target = (sourceBitrateBps * 1.10f * fpsScale * codecFactor).toLong()
            return target.coerceIn((baseForDim * 0.45).toLong().coerceAtLeast(900_000L), (baseForDim * 1.45).toLong()).toInt()
        }
        return (baseForDim * quality.multiplier).toInt().coerceIn(900_000, 72_000_000)
    }

    fun manualBitrateBoundsKbps(width: Int, height: Int, fps: Int): Pair<Int, Int> {
        val pixels = (width.toLong() * height.toLong()).coerceAtLeast(360L * 480L)
        val areaScale = (pixels.toDouble() / (1080.0 * 1920.0)).coerceIn(0.14, 4.5)
        val fpsScale = (fps / 30.0).coerceIn(0.8, 2.2)
        val minKbps = (2_200 * areaScale * fpsScale).roundToInt().coerceIn(600, 12_000)
        val maxKbps = (28_000 * areaScale * fpsScale).roundToInt().coerceIn(4_000, 80_000)
        return minKbps to maxKbps
    }

    fun estimateFileSizeMb(videoBitrateBps: Int, durationSec: Float, audioBitrateBps: Int = 160_000): Float {
        val totalBytes = ((videoBitrateBps.toLong() + audioBitrateBps.toLong()) * durationSec.coerceAtLeast(1f) / 8.0)
        return (totalBytes / (1024.0 * 1024.0)).toFloat()
    }
}

enum class TargetPlatform(
    val id: String,
    val labelTr: String,
    val shortLabel: String,
    val recommendedMaxSec: Int,
    val maxTitleChars: Int,
    val androidPackages: List<String>,
    val recommendedAspect: VideoAspectRatio = VideoAspectRatio.VERTICAL_9_16,
    val officialSpecNoteTr: String = "9:16 dikey önerilir"
) {
    YOUTUBE_SHORTS(
        "youtube_shorts", "YouTube Shorts", "Shorts", 180, 100,
        listOf("com.google.android.youtube"),
        VideoAspectRatio.VERTICAL_9_16,
        "Resmi kural: 9:16 dikey veya 1:1 kare, 3 dk'ya kadar (1080p önerilir)"
    ),
    TIKTOK(
        "tiktok", "TikTok", "TikTok", 60, 150,
        listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        VideoAspectRatio.VERTICAL_9_16,
        "Resmi öneri: 9:16 dikey (1080×1920); yatay/kare de yüklenebilir"
    ),
    INSTAGRAM_REELS(
        "instagram_reels", "Instagram Reels", "Reels", 90, 125,
        listOf("com.instagram.android"),
        VideoAspectRatio.VERTICAL_9_16,
        "Resmi öneri: 9:16 dikey (1080×1920); akışta orta 4:5 önizlenir"
    ),
    INSTAGRAM_FEED(
        "instagram_feed", "Instagram Akış (4:5 / 1:1)", "IG Akış", 60, 125,
        listOf("com.instagram.android"),
        VideoAspectRatio.PORTRAIT_4_5,
        "Akış gönderileri için 4:5 (1080×1350) veya 1:1 (1080×1080)"
    ),
    YOUTUBE_LANDSCAPE(
        "youtube_landscape", "YouTube Yatay (16:9)", "YT Yatay", 180, 100,
        listOf("com.google.android.youtube"),
        VideoAspectRatio.LANDSCAPE_16_9,
        "Standart YouTube oynatıcı: 16:9 yatay (1920×1080 veya üzeri)"
    ),
    FACEBOOK_REELS(
        "facebook_reels", "Facebook Reels", "FB Reels", 90, 125,
        listOf("com.facebook.katana"),
        VideoAspectRatio.VERTICAL_9_16,
        "9:16 dikey Reels veya 4:5 / 1:1 akış gönderisi"
    ),
    X_VIDEO(
        "x_video", "X (Twitter)", "X", 140, 200,
        listOf("com.twitter.android"),
        VideoAspectRatio.LANDSCAPE_16_9,
        "16:9 yatay, 1:1 kare veya 9:16 dikey desteklenir"
    )
}

/** Video Content Type for tailored clip selection, framing & Pro Mode presets. */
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

enum class VideoCodecPreference(val id: String, val labelTr: String, val mimeType: String, val optional: Boolean = false) {
    H264_COMPATIBLE("h264", "H.264 (En Uyumlu)", "video/avc", false),
    H265_HEVC_OPTIONAL("h265", "H.265 / HEVC (Donanım*)", "video/hevc", true)
}

enum class AudioProcessMode(val id: String, val labelTr: String, val descTr: String) {
    ORIGINAL_PASSTHROUGH("original", "Orijinal Ses", "Kaynak AAC ise yeniden kodlamadan doğrudan kopyalar"),
    SPEECH_NORMALIZE_LIMITER("normalize", "Dengeli + Limiter (Önerilen)", "DC-offset giderme, güvenli konuşma seviyeleme ve yumuşak tepe sınırlayıcı"),
    SPEECH_CLARITY_DENOISE("clarity", "Konuşma Netliği + Hafif Gürültü Azaltma", "Düşük frekans uğultu filtresi + yumuşak gürültü kapısı + ses seviyeleme"),
    BALANCED_BROADCAST("broadcast", "Yayın Dengesi (Vokal + Limiter)", "Konuşma orta bandını dengeler, ani patlamaları yumuşatır ve clipping koruması uygular")
}

enum class RenderEngineMode(val id: String, val labelTr: String, val descTr: String) {
    RAVNEX_LOCAL("local", "RAVNEX Yerel GPU (Varsayılan)", "%100 cihaz içi, ücretsiz, filigransız, çevrimdışı"),
    CLOUD_ENGINE("cloud", "Harici / Kendi Bulut Motorum", "Yapılandırılan özel FFmpeg/Shotstack/JSON2Video motoru"),
    HYBRID_ENGINE("hybrid", "Hibrit (Bulut + Yerel Yedek)", "Bulut dener, hata olursa otomatik yerel GPU ile tamamlar")
}

/**
 * V4 Resolution Tiers (Section 8):
 * 360p, 480p, 720p, 1080p mandatory + 2K, 4K optional.
 * Backwards-compatible `width` / `height` represent the 9:16 default portrait dimensions;
 * use [resolveDimensions] for exact aspect-specific pixel dimensions!
 */
enum class ResolutionPreset(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    val shortEdgePx: Int,
    val optional: Boolean = false
) {
    SD_360P("360p", "360p", 360, 640, 360, false),
    SD_480P("480p", "480p", 480, 854, 480, false),
    HD_720P("720p", "720p", 720, 1280, 720, false),
    FHD_1080P("1080p", "1080p", 1080, 1920, 1080, false),
    QHD_2K("2K", "2K", 1440, 2560, 1440, true),
    UHD_4K("4K", "4K", 2160, 3840, 2160, true);

    fun resolveDimensions(
        aspect: VideoAspectRatio = VideoAspectRatio.VERTICAL_9_16,
        srcDisplayW: Int = 1920,
        srcDisplayH: Int = 1080,
        customW: Int = 1080,
        customH: Int = 1920
    ): Pair<Int, Int> = OutputDimensionMath.resolveDimensions(aspect, this, srcDisplayW, srcDisplayH, customW, customH)

    fun recommendedBitrate(fps: Int, quality: QualityProfile = QualityProfile.HIGH, sourceBitrateBps: Long = 0L): Int =
        OutputDimensionMath.recommendedBitrateBps(width, height, fps, quality, sourceBitrateBps)

    companion object {
        fun fromIdOrName(value: String?): ResolutionPreset {
            if (value.isNullOrBlank()) return FHD_1080P
            return entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: FHD_1080P
        }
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
    SMART_AUTO("Akıllı Otomatik", "Oran ve içeriğe göre aktif konuşmacı, çift ekran, grup güvenliği veya tam kareyi seçer"),
    FACE_TRACK("Konuşmacı Takibi", "Anonim yüz kimliği + ses-dudak eşleşmesiyle baş/omuz güvenli boşluklu takip"),
    OBJECT_TRACK("Ana Nesne & Hareket", "Hareketli nesneyi veya sahne odak noktasını takip eder"),
    SPLIT_SCREEN("Bölünmüş Ekran", "İki konuşmacılı sahnede dikeyde üst-alt, yatay/karede yan yana çift kadraj"),
    GAMING_FACECAM("Oyun + Yüz Kamerası", "Yüz kamerasını ve HUD/ekran metnini kesmeden orana uyumlu düzenler"),
    FIT("Tam Görüntü", "Kaynak kareyi kesmeden ve esnetmeden hedef orana eksiksiz yerleştirir"),
    BLUR_BG("Bulanık Arka Plan", "Grup ve farklı yönlü sahnelerde tüm kişileri korur, arkayı bulanık doldurur"),
    MANUAL("Manuel Kadraj", "Yatay/dikey odak, zoom sınırı ve kilidi siz belirlersiniz")
}

/** V4.2 Professional AI Director within-shot editorial tracking behavior (Section 8). */
enum class DirectorEditMode(val id: String, val labelTr: String, val descTr: String) {
    PRO_DIRECTOR("pro_director", "Profesyonel Kurgu", "Sahne içinde yumuşak takip, konuşmacı değişiminde net kesme, kamera kesiminde anında geçiş"),
    SMOOTH_FOLLOW("smooth_follow", "Yumuşak Takip", "Aynı çekim içinde One-Euro filtreli doğal pan takibi (gerçek kamera kesiminde sert geçiş)"),
    LOCKED_FRAME("locked_frame", "Sabit Kadraj", "Her çekimde sabit güvenli kadrajı korur, yalnızca gerçek kamera açısı değişince yeniler"),
    SPEAKER_CUT("speaker_cut", "Konuşmacıya Kes", "Aktif konuşmacı değiştiğinde kısa doğrulama süresiyle doğrudan yeni konuşmacıya keser")
}

/** V4.2 User split-screen layout policy (Section 9). */
enum class SplitPreference(val id: String, val labelTr: String) {
    AUTO("auto", "Otomatik"),
    DISABLED("disabled", "Bölünme Kapalı"),
    TOP_BOTTOM("top_bottom", "Üst-Alt"),
    LEFT_RIGHT("left_right", "Sağ-Sol")
}

/** V4.2 User BLUR_BG fallback policy (Section 9). */
enum class BlurPolicy(val id: String, val labelTr: String) {
    AUTO("auto", "Otomatik"),
    DISABLED("disabled", "Blur Kapalı (Tam/Tek Kadraj)")
}

/**
 * V4.5.2 Independent Gaming + Webcam multi-panel preference (§3.C):
 * Cannot override global [SplitPreference.DISABLED]; when global split is allowed,
 * lets the user independently enable/disable gaming webcam multi-panel compositions.
 */
enum class GamingWebcamPreference(val id: String, val labelTr: String, val descTr: String) {
    AUTO("auto", "Otomatik", "Doğrulanmış oyun yüz kamerasında ve genel bölünme açıkken çift panel uygular"),
    ON("on", "Açık (İzinli)", "Doğrulanmış oyun kamerasında çift paneli tercih eder (genel bölünme kapalıysa devre dışı)"),
    OFF("off", "Kapalı", "Oyun + yüz kamerası çift paneli oluşturmaz; tek kare oyun/konu kadrajı kullanır")
}

/** V4.2 Shot transition classification (Section 5). */
enum class TransitionType {
    START,
    HARD_CUT,
    DISSOLVE,
    FADE_IN,
    FADE_OUT,
    FLASH_IGNORED
}

/** V4.2 Explicit timeline pose interpolation rule (Section 6). */
enum class InterpolationMode {
    STEP_HOLD,
    SMOOTH,
    MANUAL
}

/** Director Tracking Profiles mapped onto SmartCropSettings (general purpose names; legacy IDs preserved). */
enum class TrackingProfile(
    val id: String,
    val labelTr: String,
    val descTr: String,
    val trackingSpeed: Float,
    val maxAutoZoom: Float,
    val faceSafeMargin: Float,
    val transitionSmoothness: Float,
    val maxPanSpeedPerSec: Float,
    val editMode: DirectorEditMode
) {
    CLASSIC_SAFE(
        "classic_safe",
        "Kararlı (Varsayılan)",
        "Dengeli takip hızı, güvenli yüz kenar payı ve düşük kamera titreşimi",
        trackingSpeed = 1.0f, maxAutoZoom = 1.25f, faceSafeMargin = 0.36f,
        transitionSmoothness = 0.55f, maxPanSpeedPerSec = 0.42f, editMode = DirectorEditMode.PRO_DIRECTOR
    ),
    CINEMA_CALM(
        "cinema_calm",
        "Sakin / Tripod Öncelikli",
        "Daha geniş yüz payı, sınırlı zoom ve sakin kamera hareketi (yüz kesilmesini azaltır)",
        trackingSpeed = 0.72f, maxAutoZoom = 1.14f, faceSafeMargin = 0.42f,
        transitionSmoothness = 0.78f, maxPanSpeedPerSec = 0.28f, editMode = DirectorEditMode.PRO_DIRECTOR
    ),
    DYNAMIC_PRO(
        "dynamic_pro",
        "Dinamik Takip",
        "Hızlı hareketli sahneler ve çevik konuşmacı geçişleri için yüksek tepkili takip",
        trackingSpeed = 1.28f, maxAutoZoom = 1.32f, faceSafeMargin = 0.34f,
        transitionSmoothness = 0.40f, maxPanSpeedPerSec = 0.56f, editMode = DirectorEditMode.SPEAKER_CUT
    ),
    CUSTOM(
        "custom",
        "Özel İnce Ayar",
        "Kullanıcının belirlediği özel hız, yumuşaklık, zoom ve kenar payı",
        trackingSpeed = 1.0f, maxAutoZoom = 1.25f, faceSafeMargin = 0.36f,
        transitionSmoothness = 0.55f, maxPanSpeedPerSec = 0.42f, editMode = DirectorEditMode.PRO_DIRECTOR
    );

    companion object {
        fun fromIdOrName(value: String?): TrackingProfile {
            if (value.isNullOrBlank()) return CLASSIC_SAFE
            val norm = value.trim().lowercase()
            if (norm == "stable" || norm == "kararli" || norm == "classic" || norm == "v452_safe") {
                return CLASSIC_SAFE
            }
            return entries.firstOrNull { it.id.equals(norm, ignoreCase = true) || it.name.equals(norm, ignoreCase = true) }
                ?: CLASSIC_SAFE
        }
    }
}

/**
 * Output Production Ordering — strictly decoupled from highlight selection strategy!
 *  - RECOMMENDED preserves ranked potential order by default.
 *  - CHRONOLOGICAL sorts selected clips strictly by real source startMs (oldest -> newest) with deterministic tie-break.
 *  - SHUFFLED deterministically permutes quality-validated candidates using a persisted per-job seed (stable across retry/resume!).
 */
enum class ClipOrderMode(val id: String, val labelTr: String, val descTr: String) {
    RECOMMENDED("recommended", "Önerilen (Potansiyel Sırası)", "Mevcut anlamlı klip seçimi ve potansiyel puanı sırası (varsayılan)"),
    CHRONOLOGICAL("chronological", "Kronolojik (Eskiden Yeniye)", "Seçilen klipleri kaynak videodaki gerçek zaman sırasına göre dizer"),
    SHUFFLED("shuffled", "Karışık (Rastgele Sıra)", "Seçilen kaliteli kliplerin sırasını iş başında deterministik olarak karıştırır");

    companion object {
        fun fromIdOrName(value: String?): ClipOrderMode =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: RECOMMENDED
    }
}

/**
 * Clip Selection Strategy — extends balanced selection without removing existing modes.
 */
enum class ClipSelectionStrategy(val id: String, val labelTr: String, val descTr: String) {
    CLASSIC_BALANCED("classic", "Dengeli (Varsayılan)", "Çok faktörlü ses, sahne ve ekran metni dengeli klip seçimi"),
    CONTEXTUAL_NARRATIVE("narrative", "Bağlamsal Anlatı", "Tamamlanmış düşünce, güçlü giriş-gelişme-kapanış ve cümle bütünlüğüne öncelik"),
    ACTION_GAMING("action_gaming", "Aksiyon / Oyun Odaklı", "Ekran olayları (OCR), görsel hareket zirveleri ve enerji patlamalarına öncelik"),
    SPEECH_PODCAST("speech_podcast", "Konuşma / Podcast Odaklı", "Kesintisiz konuşma yoğunluğu, doğal duraklama ve konuşmacı vurgusuna öncelik"),
    CHRONOLOGICAL_SERIES("series_contiguous", "Ardışık Bölüm Serisi (Part 1, 2, 3…)", "Kaynak videoyu cümle/olay sınırlarında çakışmasız ardışık bölümlere ayırır");

    companion object {
        fun fromIdOrName(value: String?): ClipSelectionStrategy =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: CLASSIC_BALANCED
    }
}

/** Fine Smart Crop & AI Director Tuning Controls. */
data class SmartCropSettings(
    /** Sensitivity [0.5..1.5]: lower = calmer/wider deadband, higher = more responsive tracking. */
    val trackingSpeed: Float = 1.0f,
    /** Upper zoom cap enforced during auto-tracking to prevent face slicing [1.0..2.0]. */
    val maxAutoZoom: Float = 1.25f,
    /** Extra safe margin around detected face [0.20..0.55]. */
    val faceSafeMargin: Float = 0.36f,
    /** When true, freezes horizontal/vertical crop at manualFocusX/Y across the clip. */
    val lockManualFraming: Boolean = false,
    /** Director editorial cutting/tracking behavior. */
    val editMode: DirectorEditMode = DirectorEditMode.PRO_DIRECTOR,
    /** Split-screen orientation or opt-out control (DISABLED forbids ALL app-created multi-panel layouts!). */
    val splitPreference: SplitPreference = SplitPreference.AUTO,
    /** Blur background opt-out control (never blurs when DISABLED). */
    val blurPolicy: BlurPolicy = BlurPolicy.AUTO,
    /** Optional in-app diagnostics panel toggle (NEVER burns debug overlay into exported MP4!). */
    val showDiagnosticsPanel: Boolean = false,
    /** Independent Gaming + Webcam panel opt-in/out (strictly subordinated to SplitPreference.DISABLED). */
    val gamingWebcamPreference: GamingWebcamPreference = GamingWebcamPreference.AUTO,
    /** Gaming+Webcam panel layout preference (default: AUTO_TOP_CAM). */
    val gamingPanelStyle: com.ravnex.clip.director.GamingPanelStyle = com.ravnex.clip.director.GamingPanelStyle.AUTO_TOP_CAM,
    /** Optional user-drawn manual webcam & gameplay ROI (scoped strictly to manualRoiSourceFingerprint). */
    val manualWebcamRoi: NormalizedCropRect? = null,
    val manualGameRoi: NormalizedCropRect? = null,
    val manualRoiSourceFingerprint: String = "",
    /** Ready-made tracking profile (CLASSIC_SAFE = "Kararlı (Varsayılan)"). */
    val trackingProfile: TrackingProfile = TrackingProfile.CLASSIC_SAFE,
    /** Camera motion smoothness [0.20..0.95] (higher = calmer One-Euro low-pass filtering). */
    val transitionSmoothness: Float = 0.55f,
    /** Max horizontal pan speed in normalized frame width/sec [0.18..0.75]. */
    val maxPanSpeedPerSec: Float = 0.42f,
    /** Adjustable webcam panel height/size ratio in gaming split/PiP [0.22..0.42]. */
    val webcamScaleFraction: Float = 0.31f,
    /** V4.8 Opt-in smart emphasis zoom on sustained vocal peaks (default OFF; bounded & face-safe). */
    val smartEmphasisZoomEnabled: Boolean = false
) {
    fun withProfile(profile: TrackingProfile): SmartCropSettings =
        if (profile == TrackingProfile.CUSTOM) copy(trackingProfile = profile)
        else copy(
            trackingProfile = profile,
            trackingSpeed = profile.trackingSpeed,
            maxAutoZoom = profile.maxAutoZoom,
            faceSafeMargin = profile.faceSafeMargin,
            transitionSmoothness = profile.transitionSmoothness,
            maxPanSpeedPerSec = profile.maxPanSpeedPerSec,
            editMode = profile.editMode
        )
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
    val primaryFaceH: Float = 0f,
    /** Per-scene concrete render mode (enables scene-by-scene switching without stuck BLUR_BG/SPLIT_SCREEN). */
    val activeMode: CropMode? = null,
    /** Secondary subject face box extents (protects Speaker B / webcam from panel boundary slicing). */
    val secondaryFaceW: Float = 0f,
    val secondaryFaceH: Float = 0f,
    /** Explicit split orientation when activeMode == SPLIT_SCREEN (true = Top/Bottom; false = Left/Right). */
    val splitStackedVertical: Boolean? = null,
    /** Tight safe foreground source ROI used by Smart BLUR_BG to maximize sharp area without cropping subjects. */
    val fgLeft: Float = 0f,
    val fgTop: Float = 0f,
    val fgWidth: Float = 1f,
    val fgHeight: Float = 1f,
    /** Scene telemetry (zero PII): scene index, confidence [0..1], and concise decision reason. */
    val sceneId: Int = 0,
    val confidence: Float = 1f,
    val decisionReason: String = "",
    /** Exact clip-local source presentation timestamp in microseconds (-1L falls back to timeMs * 1000L). */
    val ptsUs: Long = -1L,
    /** Layout segment identifier: interpolation is STRICTLY FORBIDDEN whenever sceneId or layoutId differs! */
    val layoutId: Int = 0,
    /** Explicit interpolation rule at this keyframe boundary (STEP_HOLD on every shot/layout/virtual-cut boundary). */
    val interpolation: InterpolationMode = if (isSceneCut) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
    /** Fraction [0..1] of output pixels occupied by sharp foreground content (1.0 for full-bleed modes). */
    val sharpAreaRatio: Float = 1f,
    /** Explicit verified panel source/dest rects & mask shape (Single Source of Truth for Renderer!). */
    val camSourceRect: NormalizedCropRect? = null,
    val camDestRect: NormalizedCropRect? = null,
    val camMaskShape: com.ravnex.clip.director.OverlayMaskShape = com.ravnex.clip.director.OverlayMaskShape.NONE,
    val gameSourceRect: NormalizedCropRect? = null,
    val gameDestRect: NormalizedCropRect? = null,
    /** V4.7 Persistent active content area excluding baked-in source black letterbox/pillarbox bars (null = full 0..1). */
    val activeContentRect: NormalizedCropRect? = null
) {
    val effectivePtsUs: Long get() = if (ptsUs >= 0L) ptsUs else timeMs * 1000L
}

data class CropQualityMetrics(
    val faceInFrameRatio: Float = 1f,
    val totalFaceFrames: Int = 0,
    val speakerSwitchCount: Int = 0,
    val excessiveJumpCount: Int = 0,
    val lowConfidenceFallbackFrames: Int = 0,
    val analysisTimeMs: Long = 0L,
    val sceneCount: Int = 1,
    val modeSwitchCount: Int = 0,
    val blurFrameRatio: Float = 0f,
    val splitFrameRatio: Float = 0f,
    val splitSeamViolationCount: Int = 0,
    val splitDuplicateViolationCount: Int = 0,
    val fallbackWarningTr: String? = null,
    /** Director diagnostics & precision telemetry. */
    val detectedShotCount: Int = 1,
    val hardCutCount: Int = 0,
    val dissolveCount: Int = 0,
    val identitySwitchCount: Int = 0,
    val jitterRmsNorm: Float = 0f,
    val avgSharpAreaRatio: Float = 1f,
    val crossShotLeakCount: Int = 0,
    val directorSummaryTr: String = "",
    /** Active Speaker model backend, detected content category & webcam ROI telemetry. */
    val asdBackendTag: String = "AV-Heuristic",
    val detectedContentSummary: String = "",
    val webcamDetected: Boolean = false,
    val qualityGateRepairs: Int = 0,
    /** Honest inference execution telemetry (strictly separates model load vs real inference windows!). */
    val asdWindowsAttempted: Int = 0,
    val asdWindowsSucceeded: Int = 0,
    val asdWindowsFailed: Int = 0,
    val asdEffectiveFps: Float = 0f,
    val staticDecorTracksRejected: Int = 0,
    /** V4.7 Separated editorial framing quality score [0..1] (independent of faceInFrameRatio!). */
    val framingQualityScore: Float = 1f,
    val faceClipViolationsRepaired: Int = 0,
    val unfitMultiSubjectIntervals: Int = 0,
    val sourceBlackBarDetected: Boolean = false,
    val asdInferenceMs: Long = 0L,
    /** V4.9+ Honest flag: false when 0 faces were detected so UI shows N/A instead of misleading 100%! */
    val faceCoverageAvailable: Boolean = totalFaceFrames > 0,
    /** V4.9+ Raw source shot cuts separated clearly from director layout mode switches. */
    val sourceShotCount: Int = detectedShotCount,
    /** V4.9+ Explainable quality score breakdown shown honestly in Clips telemetry. */
    val framingQualityBreakdownTr: String = ""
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
    val endMs: Long,
    /** V5 Optional real ASR word confidence [0..1]; strictly null when engine supplies no probability (never fabricated). */
    val confidence: Float? = null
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
    val hasRealWordTimestamps: Boolean = false,
    /** V4.9 Source video fingerprint provenance (prevents cross-source subtitle contamination). */
    val sourceFingerprint: String = "",
    /** V4.9 Stable immutable raw ASR cue ID preserved through timing alignment, polish, translation, and slicing. */
    val originCueId: String = "",
    /** V5 Optional real ASR cue confidence [0..1]; strictly null when engine provides no score (never faked). */
    val confidence: Float? = null
)

enum class SubtitlePosition(val labelTr: String, val defaultYFraction: Float) {
    TOP("Üst", 0.14f),
    MIDDLE("Orta", 0.50f),
    BOTTOM("Alt", 0.79f),
    LOWER_BOTTOM("Alt 2 (Biraz daha aşağı)", 0.855f)
}

/** V4 Subtitle Sizing Behavior (Section 5): FIXED is default so text NEVER jumps large/small between cues! */
enum class SubtitleSizingMode(val id: String, val labelTr: String, val descTr: String) {
    FIXED(
        "fixed",
        "Sabit Boyut (Önerilen)",
        "Kısa ve uzun cümlelerde yazı boyutu aynı kalır; uzun cümleler doğal parçalara bölünür (yalnızca tek kelime taşmasında zorunlu küçültme)"
    ),
    DYNAMIC(
        "dynamic",
        "Dinamik Boyut (Yumuşak)",
        "Sınırlı aralıkta (%90–%106) yumuşak ölçekleme; ani zıplama yapmaz"
    )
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
    NONE("none", "Sabit (Animasyon Yok)"),
    WORD_HIGHLIGHT("word_highlight", "Kelime Vurgusu"),
    KARAOKE_POP("karaoke_pop", "Karaoke Pop"),
    SOFT_FADE("soft_fade", "Yumuşak Giriş")
}

/**
 * 26 distinct professional subtitle studio presets (preserving all 14 V3 presets + 12 genuinely distinct V4 presets!).
 */
enum class SubtitlePreset(val id: String, val labelTr: String, val categoryTr: String) {
    // --- Preserved 14 V3 presets (identical enum names & IDs) ---
    MODERN_BOLD("modern_bold", "Kalın Modern", "Klasik"),
    HORMOZI_YELLOW("hormozi_yellow", "Hormozi Sarı Karaoke", "Karaoke"),
    NEON_PURPLE("neon_purple", "RAVNEX Mor Vurgu", "Kelime Vurgu"),
    YELLOW_POP("yellow_pop", "Altın Sarı Vurgu", "Klasik"),
    BOXED_CLEAN("boxed_clean", "Podcast Kutu", "Podcast"),
    MINIMAL_SHADOW("minimal_shadow", "Minimal Gölge", "Minimal"),
    CRIMSON_HOOK("crimson_hook", "Kırmızı Kanca", "Karaoke"),
    CYAN_FLOW("cyan_flow", "Turkuaz Akış", "Kelime Vurgu"),
    GREEN_VIRAL("green_viral", "Neon Yeşil Viral", "Karaoke"),
    CINEMA_SERIF("cinema_serif", "Sinematik Serif", "Sinematik"),
    YELLOW_BOX_BLACK("yellow_box_black", "Sarı Bant / Siyah", "Kutulu"),
    GAMING_ARCADE("gaming_arcade", "Oyun / Arcade", "Oyun"),
    NEWS_LOWER("news_lower", "Haber Bandı", "Haber"),
    DUAL_BILINGUAL_PRO("dual_bilingual_pro", "Çift Dil Pro", "Çift Dil"),

    // --- 12 Distinct New V4 Studio Presets (26 total >= 25 target!) ---
    CINEMA_CLEAN("cinema_clean", "Sade Sinematik", "Sinematik"),
    PODCAST_SOFT_PILL("podcast_soft_pill", "Podcast Yumuşak Kart", "Podcast"),
    KARAOKE_MINT("karaoke_mint", "Karaoke Nane", "Karaoke"),
    WORD_PILL_ACCENT("word_pill_accent", "Aktif Kelime Kutusu", "Kelime Vurgu"),
    MINIMAL_OUTLINE("minimal_outline", "İnce Kontur Minimal", "Minimal"),
    DOCUMENTARY_CLASSIC("documentary_classic", "Belgesel Klasik", "Sinematik"),
    TECH_TERMINAL("tech_terminal", "Teknoloji / Kod", "Eğitim"),
    VLOG_WARM_CORAL("vlog_warm_coral", "Vlog Sıcak Mercan", "Vlog"),
    NEWS_TICKER_RED("news_ticker_red", "Son Dakika Kırmızı", "Haber"),
    STUDIO_HIGH_CONTRAST("studio_high_contrast", "Yüksek Kontrast", "Erişilebilir"),
    PASTEL_CREAM_DARK("pastel_cream_dark", "Pastel Krem & Gece", "Minimal"),
    ELECTRIC_BLUE_PUNCH("electric_blue_punch", "Elektrik Mavi Vurgu", "Kelime Vurgu")
}

enum class TranslationDisplayMode(val labelTr: String) {
    ORIGINAL_ONLY("Yalnızca Orijinal"),
    TRANSLATED_ONLY("Yalnızca Çeviri"),
    DUAL_BILINGUAL("Çift Dil (Alt Alta)")
}

/**
 * V4.6 Unified Four Subtitle Output Modes (§7.A) — single source of truth backed directly by
 * `(SubtitleStyle.enabled, SubtitleStyle.translationMode)` so legacy settings migrate losslessly
 * with ZERO parallel/desyncing state!
 */
enum class SubtitleOutputMode(val id: String, val labelTr: String, val descTr: String) {
    OFF("off", "Kapalı", "Videoya altyazı yakılmaz ve otomatik SRT/VTT eklenmez; transkript analizi bağımsız çalışabilir"),
    ORIGINAL_ONLY("original", "Orijinal Dil", "Konuşulan kaynak dilin altyazısı tek başına gösterilir"),
    TARGET_ONLY("target_only", "Yalnızca Hedef Dil", "Yalnızca seçilen hedef dilin çevirisi yakılır (kaynak satırı görünmez, ses orijinal kalır)"),
    DUAL_BILINGUAL("dual", "Çift Dil", "Orijinal dil ve seçilen hedef dil alt alta birlikte gösterilir");

    companion object {
        fun fromStyle(enabled: Boolean, translationMode: TranslationDisplayMode): SubtitleOutputMode = when {
            !enabled -> OFF
            translationMode == TranslationDisplayMode.TRANSLATED_ONLY -> TARGET_ONLY
            translationMode == TranslationDisplayMode.DUAL_BILINGUAL -> DUAL_BILINGUAL
            else -> ORIGINAL_ONLY
        }

        fun fromIdOrName(value: String?): SubtitleOutputMode =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: ORIGINAL_ONLY
    }
}

/**
 * V4.5 All 12 Mandatory Subtitle Translation Targets + NONE (Section 11):
 * Preserves legacy enum names (`ENGLISH` -> `en-US`, `TURKISH`, `GERMAN`, `FRENCH`, `SPANISH`, `ARABIC`, `RUSSIAN`)
 * while adding `ENGLISH_GB` (`en-GB`), `CHINESE_SIMPLIFIED` (`zh-CN`), `JAPANESE` (`ja-JP`), `KOREAN` (`ko-KR`), and `ITALIAN` (`it-IT`).
 */
enum class LanguageOption(
    val code: String,
    val labelTr: String,
    val nativeLabel: String,
    val baseIsoCode: String,
    val isRtl: Boolean = false,
    val isCjk: Boolean = false
) {
    NONE("none", "Çeviri Yok", "None", "none"),
    TURKISH("tr-TR", "Türkçe", "Türkçe", "tr"),
    ENGLISH("en-US", "İngilizce (ABD)", "English (US)", "en"),
    ENGLISH_GB("en-GB", "İngilizce (İngiltere)", "English (UK)", "en"),
    CHINESE_SIMPLIFIED("zh-CN", "Çince (Basitleştirilmiş)", "简体中文", "zh", isCjk = true),
    JAPANESE("ja-JP", "Japonca", "日本語", "ja", isCjk = true),
    KOREAN("ko-KR", "Korece", "한국어", "ko", isCjk = true),
    RUSSIAN("ru-RU", "Rusça", "Русский", "ru"),
    SPANISH("es-ES", "İspanyolca", "Español", "es"),
    ITALIAN("it-IT", "İtalyanca", "Italiano", "it"),
    ARABIC("ar", "Arapça", "العربية", "ar", isRtl = true),
    GERMAN("de-DE", "Almanca", "Deutsch", "de"),
    FRENCH("fr-FR", "Fransızca", "Français", "fr");

    companion object {
        val translationTargets: List<LanguageOption> = entries.filter { it != NONE }

        fun fromCodeOrName(value: String?): LanguageOption {
            if (value.isNullOrBlank()) return NONE
            val norm = value.trim().replace('_', '-')
            return entries.firstOrNull {
                it.code.equals(norm, ignoreCase = true) ||
                    it.name.equals(norm, ignoreCase = true) ||
                    (norm.equals("en", ignoreCase = true) && it == ENGLISH) ||
                    (norm.equals("tr", ignoreCase = true) && it == TURKISH) ||
                    (norm.equals("zh", ignoreCase = true) && it == CHINESE_SIMPLIFIED) ||
                    (norm.equals("ja", ignoreCase = true) && it == JAPANESE) ||
                    (norm.equals("ko", ignoreCase = true) && it == KOREAN) ||
                    (norm.equals("ru", ignoreCase = true) && it == RUSSIAN) ||
                    (norm.equals("es", ignoreCase = true) && it == SPANISH) ||
                    (norm.equals("it", ignoreCase = true) && it == ITALIAN) ||
                    (norm.equals("de", ignoreCase = true) && it == GERMAN) ||
                    (norm.equals("fr", ignoreCase = true) && it == FRENCH)
            } ?: NONE
        }
    }
}

/** V4.7 Customizable safe anchor corner for opt-in Part badge overlay. */
enum class PartBadgePosition(val id: String, val labelTr: String) {
    TOP_LEFT("top_left", "Sol Üst"),
    TOP_RIGHT("top_right", "Sağ Üst"),
    BOTTOM_LEFT("bottom_left", "Sol Alt");

    companion object {
        fun fromIdOrName(value: String?): PartBadgePosition =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: TOP_LEFT
    }
}

/** V4.9 Opt-in personal transparent watermark corner (default OFF; NEVER burns automatic app branding!). */
enum class WatermarkCorner(val id: String, val labelTr: String) {
    TOP_LEFT("top_left", "Sol Üst"),
    TOP_RIGHT("top_right", "Sağ Üst"),
    BOTTOM_LEFT("bottom_left", "Sol Alt"),
    BOTTOM_RIGHT("bottom_right", "Sağ Alt");

    companion object {
        fun fromIdOrName(value: String?): WatermarkCorner =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: TOP_RIGHT
    }
}

/** V4.9+ Watermark Studio content mode (TEXT, transparent PNG LOGO, or TEXT_AND_LOGO). */
enum class WatermarkContentType(val id: String, val labelTr: String) {
    TEXT("text", "Metin / @Kanal"),
    LOGO("logo", "Logo (PNG)"),
    TEXT_AND_LOGO("text_logo", "Logo + Metin");

    companion object {
        fun fromIdOrName(value: String?): WatermarkContentType =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: TEXT
    }
}

/** V4.9+ 9-point (3x3) Watermark anchor preset grid (maps cleanly from legacy 4 corners too). */
enum class WatermarkAnchor9(val id: String, val labelTr: String, val normX: Float, val normY: Float) {
    TOP_LEFT("top_left", "Sol Üst", 0.06f, 0.07f),
    TOP_CENTER("top_center", "Üst Orta", 0.50f, 0.07f),
    TOP_RIGHT("top_right", "Sağ Üst", 0.94f, 0.07f),
    MIDDLE_LEFT("middle_left", "Sol Orta", 0.06f, 0.50f),
    CENTER("center", "Merkez", 0.50f, 0.50f),
    MIDDLE_RIGHT("middle_right", "Sağ Orta", 0.94f, 0.50f),
    BOTTOM_LEFT("bottom_left", "Sol Alt", 0.06f, 0.92f),
    BOTTOM_CENTER("bottom_center", "Alt Orta", 0.50f, 0.92f),
    BOTTOM_RIGHT("bottom_right", "Sağ Alt", 0.94f, 0.92f);

    companion object {
        fun fromCorner(corner: WatermarkCorner): WatermarkAnchor9 = when (corner) {
            WatermarkCorner.TOP_LEFT -> TOP_LEFT
            WatermarkCorner.TOP_RIGHT -> TOP_RIGHT
            WatermarkCorner.BOTTOM_LEFT -> BOTTOM_LEFT
            WatermarkCorner.BOTTOM_RIGHT -> BOTTOM_RIGHT
        }

        fun fromIdOrName(value: String?): WatermarkAnchor9 =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: TOP_RIGHT
    }
}

/**
 * V4.9 / V4.9+ Optional user-customizable transparent personal Watermark & Brand Studio.
 * Strictly OFF by default (`enabled = false`, `text = ""`, `logoFilePath = ""`); when disabled or empty, ZERO pixels are drawn!
 */
data class PersonalWatermarkConfig(
    val enabled: Boolean = false,
    val text: String = "",
    val corner: WatermarkCorner = WatermarkCorner.TOP_RIGHT,
    /** Relative text scale [0.75..1.40] around clean subtle 28px@1080p base. */
    val sizeScale: Float = 1.0f,
    /** Transparent opacity [0.00..1.00] (default 0.22 = 22% subtle non-intrusive watermark; legacy range 0.10..0.40 preserved). */
    val opacity: Float = 0.22f,
    /** Watermark RGB color (default clean white; alpha is strictly controlled by [opacity]). */
    val colorArgb: Int = Color.WHITE,
    val shadowEnabled: Boolean = true,
    /** V4.9+ Watermark Studio: TEXT / LOGO (PNG) / TEXT_AND_LOGO. */
    val contentType: WatermarkContentType = WatermarkContentType.TEXT,
    /** V4.9+ Safe internal local copy of user-selected PNG transparent logo. */
    val logoFilePath: String = "",
    /** V4.9+ Optional 9-point anchor override (null = derive directly from legacy [corner]). */
    val anchor9: WatermarkAnchor9? = null,
    /** V4.9+ Free normalized drag position override (`[0.04..0.96]`). */
    val useCustomPosition: Boolean = false,
    val customNormX: Float = 0.86f,
    val customNormY: Float = 0.08f,
    /** V4.9+ Rotation angle in degrees (`[-45f..45f]`). */
    val rotationDeg: Float = 0f,
    /** V4.9+ Optional font family and outline stroke. */
    val fontFamily: SubtitleFontFamily = SubtitleFontFamily.SANS_MEDIUM,
    val outlineEnabled: Boolean = false,
    val outlineColorArgb: Int = Color.BLACK,
    /** V4.9+ Relative PNG logo scale (`[0.50..2.00]`, aspect ratio strictly locked). */
    val logoScale: Float = 1.0f,
    /** V4.9+ Optional time-window visibility in clip-local ms (null = full clip duration). */
    val timeStartMs: Long? = null,
    val timeEndMs: Long? = null,
    /** V4.9+ Optional subtle fade-in/out duration in ms (`[0..1500]`, default 0 = static). */
    val fadeDurationMs: Long = 0L
) {
    companion object {
        const val MAX_TEXT_LENGTH = 32
        const val MIN_OPACITY = 0.10f
        const val MAX_OPACITY = 0.40f
        const val STUDIO_MIN_OPACITY = 0.0f
        const val STUDIO_MAX_OPACITY = 1.0f
        const val DEFAULT_OPACITY = 0.22f
    }

    val sanitizedText: String
        get() = text.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(MAX_TEXT_LENGTH)

    val hasValidLogo: Boolean
        get() = logoFilePath.isNotBlank() && java.io.File(logoFilePath).let { it.isFile && it.length() > 32L }

    val hasValidLogoPath: Boolean
        get() = hasValidLogo

    val resolvedAnchor9: WatermarkAnchor9
        get() = anchor9 ?: WatermarkAnchor9.fromCorner(corner)

    val effectiveAnchor9: WatermarkAnchor9
        get() = resolvedAnchor9

    val isEffectivelyActive: Boolean
        get() {
            if (!enabled || opacity <= 0.005f) return false
            return when (contentType) {
                WatermarkContentType.TEXT -> sanitizedText.isNotEmpty()
                WatermarkContentType.LOGO -> hasValidLogo
                WatermarkContentType.TEXT_AND_LOGO -> sanitizedText.isNotEmpty() || hasValidLogo
            }
        }

    /** Computes time-window + fade alpha multiplier `[0..1]` for [clipTimeMs] inside [clipDurationMs]. */
    fun temporalAlphaAt(clipTimeMs: Long, clipDurationMs: Long): Float {
        if (!isEffectivelyActive) return 0f
        val start = (timeStartMs ?: 0L).coerceAtLeast(0L)
        val end = (timeEndMs ?: clipDurationMs.coerceAtLeast(start + 1L)).coerceAtLeast(start + 1L)
        if (clipTimeMs < start || clipTimeMs > end) return 0f
        val fade = fadeDurationMs.coerceIn(0L, 1_500L)
        if (fade <= 0L) return 1f
        val inFactor = ((clipTimeMs - start).toFloat() / fade.toFloat()).coerceIn(0f, 1f)
        val outFactor = ((end - clipTimeMs).toFloat() / fade.toFloat()).coerceIn(0f, 1f)
        return minOf(inFactor, outFactor)
    }
}

data class SubtitleStyle(
    val enabled: Boolean = true,
    val preset: SubtitlePreset = SubtitlePreset.MODERN_BOLD,
    val fontFamily: SubtitleFontFamily = SubtitleFontFamily.SANS_BLACK,
    val position: SubtitlePosition = SubtitlePosition.BOTTOM,
    /** Fine vertical anchor [0.10..0.88] when customized; null uses format-specific position safe area. */
    val customVerticalY: Float? = null,
    /** Fine horizontal offset [-0.15..0.15]; 0.0 keeps strict independent center alignment. */
    val horizontalOffsetFraction: Float = 0f,
    /** V4 sizing mode: FIXED by default so short/long cues maintain rock-solid visual size! */
    val sizingMode: SubtitleSizingMode = SubtitleSizingMode.FIXED,
    /** Reference font size in pixels at 1080px short edge (e.g., 58px at 1080×1920 or 1920×1080). */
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
    /** Legacy char hint kept for backwards compatibility; V4 wraps strictly by measured pixel width! */
    val maxCharsPerLine: Int = 36,
    val animation: SubtitleAnimation = SubtitleAnimation.NONE,
    val wordHighlightAnimation: Boolean = false,
    /** Draws a colored pill highlight directly behind the currently spoken word (WORD_PILL_ACCENT preset). */
    val highlightBoxActiveWord: Boolean = false,
    /** Applies subtle speaker tint ONLY when reliable speakerLabel exists (never invents fake speaker IDs). */
    val speakerColorCoding: Boolean = false,
    val translationMode: TranslationDisplayMode = TranslationDisplayMode.ORIGINAL_ONLY,
    val customPresetName: String? = null,
    /** V4.7 Automatically shift non-locked RAVNEX subtitles out of detected embedded source subtitle bands. */
    val avoidEmbeddedSubtitles: Boolean = true,
    /** V4.7 Opt-in Part badge position & style (only used when ClipCandidate.burnPartBadgeOnVideo == true). */
    val partBadgePosition: PartBadgePosition = PartBadgePosition.TOP_LEFT,
    val partBadgeSizeScale: Float = 1.0f,
    val partBadgeTextColor: Int = Color.WHITE,
    val partBadgeBgColor: Int = Color.rgb(14, 16, 26),
    /** V4.9 Opt-in personal transparent watermark (default OFF; empty text draws zero pixels). */
    val personalWatermark: PersonalWatermarkConfig = PersonalWatermarkConfig(),
    /** V4.9.2 Explicit user position lock (e.g. when user picks Alt 2 / LOWER_BOTTOM so heuristic auto-shift never silently overrides it). */
    val explicitPositionLock: Boolean = false
) {
    /** Unified 4-mode projection backed directly by `(enabled, translationMode)` (zero parallel state). */
    val outputMode: SubtitleOutputMode
        get() = SubtitleOutputMode.fromStyle(enabled, translationMode)

    /** Deterministic visual style fingerprint used to prevent stale render/preview reuse when Alt 2, watermark, or style changes. */
    fun visualConfigFingerprint(): String {
        val wm = personalWatermark
        val raw = listOf(
            "en=$enabled",
            "pre=${preset.id}",
            "font=${fontFamily.id}",
            "pos=${position.name}",
            "cy=${customVerticalY?.let { "%.4f".format(java.util.Locale.US, it) } ?: "auto"}",
            "lock=$explicitPositionLock",
            "hx=${"%.3f".format(java.util.Locale.US, horizontalOffsetFraction)}",
            "sz=${sizingMode.id}:${"%.1f".format(java.util.Locale.US, textSizePx)}",
            "col=$textColor:$highlightColor:$strokeColor:${"%.1f".format(java.util.Locale.US, strokeWidthPx)}:$backgroundColor:$backgroundAlpha",
            "ml=$maxLines",
            "an=${animation.id}:$wordHighlightAnimation:$highlightBoxActiveWord",
            "tr=${translationMode.name}",
            "av=$avoidEmbeddedSubtitles",
            "pb=${partBadgePosition.id}:${"%.2f".format(java.util.Locale.US, partBadgeSizeScale)}:$partBadgeTextColor:$partBadgeBgColor",
            "wm=${wm.enabled}:${wm.contentType.id}:${wm.sanitizedText}:${wm.logoFilePath}:${wm.effectiveAnchor9.id}:${wm.useCustomPosition}:${"%.3f".format(java.util.Locale.US, wm.customNormX)}:${"%.3f".format(java.util.Locale.US, wm.customNormY)}:${"%.2f".format(java.util.Locale.US, wm.opacity)}:${"%.2f".format(java.util.Locale.US, wm.sizeScale)}:${"%.2f".format(java.util.Locale.US, wm.logoScale)}:${"%.1f".format(java.util.Locale.US, wm.rotationDeg)}:${wm.colorArgb}:${wm.fontFamily.name}:${wm.outlineEnabled}:${wm.shadowEnabled}:${wm.timeStartMs}:${wm.timeEndMs}:${wm.fadeDurationMs}"
        ).joinToString("|")
        return runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            md.digest(raw.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
        }.getOrElse { raw.hashCode().toUInt().toString(16) }
    }

    /** Human-readable summary of the effective vertical position actually applied to render. */
    fun effectivePositionSummaryTr(canvasWidth: Float = 1080f, canvasHeight: Float = 1920f): String {
        if (!enabled) return "Altyazı Kapalı"
        val safe = com.ravnex.clip.subtitle.FormatSafeArea.forCanvas(canvasWidth, canvasHeight)
        return if (customVerticalY != null) {
            val pct = (customVerticalY.coerceIn(0.08f, 0.92f) * 100f)
            "${position.labelTr.substringBefore(" (")} → Özel Y=%${"%.1f".format(java.util.Locale.US, pct)}"
        } else {
            val anchor = when (position) {
                SubtitlePosition.TOP -> safe.topAnchorFraction
                SubtitlePosition.MIDDLE -> 0.50f
                SubtitlePosition.BOTTOM -> safe.bottomAnchorFraction
                SubtitlePosition.LOWER_BOTTOM -> safe.lowerBottomAnchorFraction
            }
            val lockTag = if (explicitPositionLock) " · Kilitli" else ""
            "${position.labelTr.substringBefore(" (")} · Y=%${"%.1f".format(java.util.Locale.US, anchor * 100f)}$lockTag"
        }
    }

    fun withOutputMode(mode: SubtitleOutputMode): SubtitleStyle = when (mode) {
        SubtitleOutputMode.OFF -> copy(enabled = false)
        SubtitleOutputMode.ORIGINAL_ONLY -> copy(enabled = true, translationMode = TranslationDisplayMode.ORIGINAL_ONLY)
        SubtitleOutputMode.TARGET_ONLY -> copy(enabled = true, translationMode = TranslationDisplayMode.TRANSLATED_ONLY)
        SubtitleOutputMode.DUAL_BILINGUAL -> copy(enabled = true, translationMode = TranslationDisplayMode.DUAL_BILINGUAL)
    }

    fun withPreset(newPreset: SubtitlePreset): SubtitleStyle = when (newPreset) {
        SubtitlePreset.MODERN_BOLD -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 58f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK, strokeWidthPx = 6.5f, shadowRadiusPx = 6f,
            backgroundColor = Color.rgb(10, 10, 16), backgroundAlpha = 150,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.HORMOZI_YELLOW -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 62f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 232, 31),
            strokeColor = Color.BLACK, strokeWidthPx = 9f, shadowRadiusPx = 8f,
            backgroundAlpha = 0, animation = SubtitleAnimation.KARAOKE_POP,
            wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.NEON_PURPLE -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 58f, textColor = Color.WHITE, highlightColor = Color.rgb(164, 146, 255),
            strokeColor = Color.rgb(24, 12, 54), strokeWidthPx = 7.5f, shadowRadiusPx = 9f,
            backgroundColor = Color.rgb(26, 18, 52), backgroundAlpha = 140,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.YELLOW_POP -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.rgb(255, 230, 48), highlightColor = Color.WHITE,
            strokeColor = Color.BLACK, strokeWidthPx = 8f, shadowRadiusPx = 6f,
            backgroundAlpha = 90, animation = SubtitleAnimation.NONE,
            wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.BOXED_CLEAN -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 56f, textColor = Color.WHITE, highlightColor = Color.rgb(108, 99, 255),
            strokeColor = Color.BLACK, strokeWidthPx = 2.5f, shadowRadiusPx = 2f,
            backgroundColor = Color.rgb(12, 14, 22), backgroundAlpha = 215,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.MINIMAL_SHADOW -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_MEDIUM,
            textSizePx = 54f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK, strokeWidthPx = 4f, shadowRadiusPx = 10f,
            backgroundAlpha = 0, animation = SubtitleAnimation.SOFT_FADE,
            wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.CRIMSON_HOOK -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 72, 102),
            strokeColor = Color.BLACK, strokeWidthPx = 7.5f, shadowRadiusPx = 7f,
            backgroundColor = Color.rgb(34, 8, 16), backgroundAlpha = 145,
            animation = SubtitleAnimation.KARAOKE_POP, wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.CYAN_FLOW -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 58f, textColor = Color.rgb(235, 252, 255), highlightColor = Color.rgb(46, 232, 255),
            strokeColor = Color.rgb(6, 28, 38), strokeWidthPx = 6.5f, shadowRadiusPx = 8f,
            backgroundAlpha = 110, animation = SubtitleAnimation.WORD_HIGHLIGHT,
            wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.GREEN_VIRAL -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.WHITE, highlightColor = Color.rgb(74, 245, 132),
            strokeColor = Color.BLACK, strokeWidthPx = 8.5f, shadowRadiusPx = 7f,
            backgroundAlpha = 0, animation = SubtitleAnimation.KARAOKE_POP,
            wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.CINEMA_SERIF -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SERIF_BOLD,
            textSizePx = 56f, textColor = Color.rgb(250, 246, 236), highlightColor = Color.rgb(255, 214, 120),
            strokeColor = Color.BLACK, strokeWidthPx = 4f, shadowRadiusPx = 12f,
            backgroundAlpha = 0, animation = SubtitleAnimation.SOFT_FADE,
            wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.YELLOW_BOX_BLACK -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_CONDENSED,
            textSizePx = 58f, textColor = Color.rgb(14, 14, 18), highlightColor = Color.rgb(185, 20, 45),
            strokeColor = Color.TRANSPARENT, strokeWidthPx = 0f, shadowRadiusPx = 0f,
            backgroundColor = Color.rgb(255, 218, 36), backgroundAlpha = 240,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.GAMING_ARCADE -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.MONO_BOLD,
            textSizePx = 54f, textColor = Color.rgb(255, 255, 255), highlightColor = Color.rgb(0, 245, 212),
            strokeColor = Color.rgb(120, 20, 140), strokeWidthPx = 6.5f, shadowRadiusPx = 10f,
            backgroundColor = Color.rgb(14, 8, 28), backgroundAlpha = 175,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.NEWS_LOWER -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_CONDENSED,
            textSizePx = 56f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 196, 0),
            strokeColor = Color.BLACK, strokeWidthPx = 2f, shadowRadiusPx = 0f,
            backgroundColor = Color.rgb(18, 22, 34), backgroundAlpha = 235,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.DUAL_BILINGUAL_PRO -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 54f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.BLACK, strokeWidthPx = 6f, shadowRadiusPx = 5f,
            backgroundColor = Color.rgb(10, 12, 20), backgroundAlpha = 180,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false,
            translationMode = TranslationDisplayMode.DUAL_BILINGUAL
        )

        // --- 12 Distinct V4 Presets ---
        SubtitlePreset.CINEMA_CLEAN -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_MEDIUM,
            textSizePx = 52f, textColor = Color.rgb(245, 245, 248), highlightColor = Color.rgb(255, 238, 175),
            strokeColor = Color.argb(180, 0, 0, 0), strokeWidthPx = 2.5f, shadowRadiusPx = 12f,
            backgroundAlpha = 0, lineSpacingMultiplier = 1.28f,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.PODCAST_SOFT_PILL -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 55f, textColor = Color.rgb(252, 248, 240), highlightColor = Color.rgb(255, 184, 108),
            strokeColor = Color.TRANSPARENT, strokeWidthPx = 0f, shadowRadiusPx = 3f,
            backgroundColor = Color.rgb(20, 22, 32), backgroundAlpha = 205, lineSpacingMultiplier = 1.30f,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.KARAOKE_MINT -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.WHITE, highlightColor = Color.rgb(66, 255, 198),
            strokeColor = Color.rgb(8, 34, 28), strokeWidthPx = 8f, shadowRadiusPx = 7f,
            backgroundAlpha = 0, animation = SubtitleAnimation.KARAOKE_POP,
            wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.WORD_PILL_ACCENT -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 58f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 45, 107),
            strokeColor = Color.BLACK, strokeWidthPx = 5.5f, shadowRadiusPx = 6f,
            backgroundColor = Color.rgb(10, 10, 16), backgroundAlpha = 95,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true, highlightBoxActiveWord = true
        )
        SubtitlePreset.MINIMAL_OUTLINE -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 54f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 224, 51),
            strokeColor = Color.rgb(14, 14, 18), strokeWidthPx = 4.5f, shadowRadiusPx = 0f,
            backgroundAlpha = 0, animation = SubtitleAnimation.NONE,
            wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.DOCUMENTARY_CLASSIC -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SERIF_BOLD,
            textSizePx = 53f, textColor = Color.rgb(252, 245, 224), highlightColor = Color.rgb(235, 192, 92),
            strokeColor = Color.rgb(18, 14, 10), strokeWidthPx = 3f, shadowRadiusPx = 11f,
            backgroundColor = Color.rgb(12, 10, 8), backgroundAlpha = 135,
            animation = SubtitleAnimation.SOFT_FADE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.TECH_TERMINAL -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.MONO_BOLD,
            textSizePx = 52f, textColor = Color.rgb(218, 255, 232), highlightColor = Color.rgb(52, 235, 140),
            strokeColor = Color.rgb(4, 24, 16), strokeWidthPx = 3.5f, shadowRadiusPx = 4f,
            backgroundColor = Color.rgb(10, 18, 24), backgroundAlpha = 215,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.VLOG_WARM_CORAL -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BOLD,
            textSizePx = 58f, textColor = Color.rgb(255, 250, 246), highlightColor = Color.rgb(255, 120, 96),
            strokeColor = Color.rgb(40, 14, 12), strokeWidthPx = 6.5f, shadowRadiusPx = 7f,
            backgroundColor = Color.rgb(28, 14, 18), backgroundAlpha = 115,
            animation = SubtitleAnimation.WORD_HIGHLIGHT, wordHighlightAnimation = true, highlightBoxActiveWord = false
        )
        SubtitlePreset.NEWS_TICKER_RED -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_CONDENSED,
            textSizePx = 56f, textColor = Color.WHITE, highlightColor = Color.rgb(255, 214, 46),
            strokeColor = Color.TRANSPARENT, strokeWidthPx = 0f, shadowRadiusPx = 2f,
            backgroundColor = Color.rgb(168, 16, 38), backgroundAlpha = 235,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.STUDIO_HIGH_CONTRAST -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.rgb(255, 255, 255), highlightColor = Color.rgb(255, 242, 0),
            strokeColor = Color.BLACK, strokeWidthPx = 4f, shadowRadiusPx = 0f,
            backgroundColor = Color.BLACK, backgroundAlpha = 245,
            animation = SubtitleAnimation.NONE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.PASTEL_CREAM_DARK -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_MEDIUM,
            textSizePx = 56f, textColor = Color.rgb(255, 246, 224), highlightColor = Color.rgb(255, 198, 226),
            strokeColor = Color.rgb(22, 18, 42), strokeWidthPx = 5f, shadowRadiusPx = 9f,
            backgroundColor = Color.rgb(20, 16, 38), backgroundAlpha = 145,
            animation = SubtitleAnimation.SOFT_FADE, wordHighlightAnimation = false, highlightBoxActiveWord = false
        )
        SubtitlePreset.ELECTRIC_BLUE_PUNCH -> copy(
            preset = newPreset, fontFamily = SubtitleFontFamily.SANS_BLACK,
            textSizePx = 60f, textColor = Color.WHITE, highlightColor = Color.rgb(64, 178, 255),
            strokeColor = Color.rgb(8, 18, 42), strokeWidthPx = 8f, shadowRadiusPx = 8f,
            backgroundAlpha = 0, animation = SubtitleAnimation.WORD_HIGHLIGHT,
            wordHighlightAnimation = true, highlightBoxActiveWord = true
        )
    }
}

/** V4.6 Subtle GPU color profiles (§8); ORIGINAL leaves source pixels untouched by default! */
enum class VideoColorProfile(
    val id: String,
    val labelTr: String,
    val descTr: String,
    val exposure: Float,
    val contrast: Float,
    val saturation: Float,
    val sharpness: Float,
    val temperature: Float,
    val denoiseStrength: Float
) {
    ORIGINAL("original", "Orijinal (Varsayılan)", "Kaynak rengi ve dokuyu aynen korur", 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, 0.0f),
    CLEAN_BOOST("clean_boost", "Temiz Netlik", "Hafif kontrast, netlik ve doğal canlılık (cilt tonu korumalı)", 0.02f, 1.05f, 1.06f, 0.16f, 0.0f, 0.08f),
    WARM_CINEMA("warm_cinema", "Sıcak Sinematik", "Hafif sıcak renk tonu ve dengeli kontrast", 0.01f, 1.06f, 1.05f, 0.12f, 0.08f, 0.06f),
    COOL_CRISP("cool_crisp", "Serin Keskin", "Teknoloji/eğitim videoları için temiz serin ton ve netlik", 0.02f, 1.05f, 1.03f, 0.18f, -0.07f, 0.05f),
    GAMING_VIVID("gaming_vivid", "Oyun Canlı", "Oyun kayıtları için kontrollü doygunluk ve kenar netliği", 0.02f, 1.07f, 1.12f, 0.20f, 0.0f, 0.0f),
    CUSTOM("custom", "Özel İnce Ayar", "Kullanıcının belirlediği pozlama, kontrast, doygunluk, sıcaklık ve netlik", 0.0f, 1.03f, 1.04f, 0.16f, 0.0f, 0.0f);

    companion object {
        fun fromIdOrName(value: String?): VideoColorProfile =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: ORIGINAL
    }
}

data class EnhancementConfig(
    val enabled: Boolean = false,
    val sharpness: Float = 0.16f,
    val contrast: Float = 1.03f,
    val saturation: Float = 1.04f,
    val audioNormalize: Boolean = true,
    /** V4.6 Controlled exposure lift [-0.25..+0.25] (default 0.0 = neutral). */
    val exposure: Float = 0.0f,
    /** V4.6 Warm(+)/Cool(-) white-balance shift [-0.20..+0.20] (default 0.0 = neutral). */
    val temperature: Float = 0.0f,
    /** V4.6 Edge-preserving light spatial denoise [0.0..0.35] (default 0.0 = off). */
    val denoiseStrength: Float = 0.0f,
    /** V4.6 Selected color profile preset (ORIGINAL disables tint/boost). */
    val colorProfile: VideoColorProfile = VideoColorProfile.ORIGINAL
) {
    fun withColorProfile(profile: VideoColorProfile): EnhancementConfig = when (profile) {
        VideoColorProfile.ORIGINAL -> copy(
            enabled = false,
            colorProfile = profile,
            exposure = 0.0f,
            contrast = 1.0f,
            saturation = 1.0f,
            sharpness = 0.0f,
            temperature = 0.0f,
            denoiseStrength = 0.0f
        )
        VideoColorProfile.CUSTOM -> copy(enabled = true, colorProfile = profile)
        else -> copy(
            enabled = true,
            colorProfile = profile,
            exposure = profile.exposure,
            contrast = profile.contrast,
            saturation = profile.saturation,
            sharpness = profile.sharpness,
            temperature = profile.temperature,
            denoiseStrength = profile.denoiseStrength
        )
    }
}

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
    val fileSizeBytes: Long,
    /** V4.9 Fast 3-window SHA-256 content sample hash (prevents same-name/same-size collisions across videos). */
    val contentHash: String = "",
    /** V4.9 First source container video PTS in microseconds (0 when video starts at 0). */
    val firstVideoPtsUs: Long = 0L,
    /** V4.9 First source container audio PTS in microseconds (0 when audio starts at 0). */
    val firstAudioPtsUs: Long = 0L
) {
    val displayWidth: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) codedHeight else codedWidth
    val displayHeight: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) codedWidth else codedHeight

    /** Unique content-grounded fingerprint preventing transcript/subtitle leakage across different source videos. */
    val fingerprint: String
        get() = if (contentHash.isNotBlank()) {
            "${displayName}_${fileSizeBytes}_${durationMs}_${codedWidth}x${codedHeight}_$contentHash"
        } else {
            "${displayName}_${fileSizeBytes}_${durationMs}_${codedWidth}x${codedHeight}"
        }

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
    val generatedBy: String,
    /** V4.9+ Provenance & QC metadata (zero breaking changes to legacy JSON). */
    val clipId: String = "",
    val brandProfileId: String = "default",
    val qcPassed: Boolean = true,
    val qcNotes: List<String> = emptyList(),
    val trendResearchNote: String = "Trend araştırması yapılmadı"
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
    val renderDurationMs: Long = 0L,
    val aspectRatioLabel: String = "9:16",
    val audioModeUsed: String = "",
    val targetBitrateKbps: Int = 0,
    /** V4.5+ Honest encoder bitrate diagnostics separating requested target vs measured VBR/CBR output. */
    val bitrateModeUsed: String = "VBR",
    val encoderBitrateNote: String = "",
    val asdBackendUsed: String = "",
    val detectedContentLabel: String = "",
    /** V4.8 Post-render QC classification separating healthy MP4 vs quality warnings vs critical failure. */
    val qcStatusLabel: String = "",
    val qcWarnings: List<String> = emptyList(),
    val ptsMonotonic: Boolean = true
)

/** V5 Structured framing decision audit trace (§09): requested -> effective -> actual rendered mode + ROI confidence. */
data class FramingDecisionTrace(
    val requestedMode: CropMode,
    val effectiveMode: CropMode,
    val actualRenderedMode: CropMode,
    val fallbackReason: String? = null,
    val roiConfidence: Float? = null,
    val roiSource: String = "NONE"
) {
    fun toSummaryTr(): String = buildString {
        append("İstenen: ${requestedMode.labelTr} → Etkin: ${effectiveMode.labelTr} → Render: ${actualRenderedMode.labelTr}")
        val roiTag = when {
            roiSource == "MANUAL" -> "Manuel ROI (%${((roiConfidence ?: 0.99f) * 100f).toInt()})"
            roiConfidence != null && roiConfidence > 0f -> "Otomatik ROI (%${(roiConfidence * 100f).toInt()})"
            else -> "Yok"
        }
        append(" · Webcam ROI: $roiTag")
        fallbackReason?.takeIf { it.isNotBlank() }?.let { append(" · Fallback: ${it.take(60)}") }
    }
}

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
    val aspectRatio: VideoAspectRatio = VideoAspectRatio.VERTICAL_9_16,
    val outputWidth: Int = 1080,
    val outputHeight: Int = 1920,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    /** Resolved concrete layout chosen by SMART_AUTO director (e.g., FACE_TRACK, SPLIT_SCREEN, BLUR_BG, GAMING_FACECAM, FIT). */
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
    val errorMessage: String? = null,
    /** V4.6 Optional logical Part number (1, 2, 3...) when series Part numbering is enabled; NEVER silently renumbered on delete/fail! */
    val partNumber: Int? = null,
    /** V4.6 Source-scoped series identifier so different source videos never mix Part sequences. */
    val seriesId: String? = null,
    /** V4.6 Optional user-editable Part label (e.g. "Bölüm 1", "Part 1"); defaults to "Part $partNumber" when partNumber != null. */
    val customPartLabel: String? = null,
    /** V4.6 Opt-in video badge burning ("PART 1") — default OFF so no forced watermark/overlay ever appears! */
    val burnPartBadgeOnVideo: Boolean = false,
    /** V4.9 Verified subtitle package provenance hash (proven non-contaminated for [sourceFingerprint] & `[startMs, endMs]`). */
    val subtitleProvenanceHash: String = "",
    /** V4.9 User manual fine-tune subtitle timing offset in milliseconds (`[-2000..+2000]`, 0 = automatic). */
    val subtitleTimingOffsetMs: Long = 0L,
    /** V4.9 Concise redacted subtitle provenance audit badge/note. */
    val subtitleProvenanceNote: String? = null,
    /** V4.9.2 Explicit monotonic output revision (incremented on every re-render so stale MP4/preview/Gallery URIs never collide). */
    val outputRevision: Int = 1,
    /** V4.9.2 Visual config fingerprint (SubtitleStyle + Alt 2 + Watermark + CropMode) at render time. */
    val visualConfigFingerprint: String = "",
    /** V4.9.2 Effective rendered subtitle position readout (e.g. "Alt 2 · Y=%86.5 · Kilitli"). */
    val effectiveSubtitlePositionSummary: String? = null,
    /** V4.9.2 Tracks which revision was saved to Gallery so a newly re-rendered revision is clearly marked unsaved. */
    val savedGalleryRevision: Int = 0,
    /** V4.9.2 Explicit requested -> effective -> rendered framing & ROI telemetry summary. */
    val framingTelemetrySummary: String? = null,
    /** V5 Structured framing decision audit trace (requested -> effective -> actual rendered + ROI confidence). */
    val framingDecisionTrace: FramingDecisionTrace? = null
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)

    /** Effective human-readable Part label if series Part numbering is active on this clip. */
    val resolvedPartLabel: String?
        get() = customPartLabel?.takeIf { it.isNotBlank() } ?: partNumber?.let { "Part $it" }

    /** True only when the CURRENT outputRevision has been saved to Gallery. */
    val isCurrentRevisionSavedToGallery: Boolean
        get() = !exportInfo?.savedGalleryUri.isNullOrBlank() &&
            (savedGalleryRevision == 0 || savedGalleryRevision == outputRevision)
}

data class ConfigConflict(
    val id: String,
    val titleTr: String,
    val detailTr: String,
    val fixLabelTr: String,
    val fix: (ExportConfig) -> ExportConfig
)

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
    val completed: Boolean,
    /** V4.6 Persisted output ordering metadata (preserves deterministic shuffle & Part series across restarts). */
    val clipOrderMode: ClipOrderMode = ClipOrderMode.RECOMMENDED,
    val orderSeed: Long = 0L,
    val seriesPartNumberingEnabled: Boolean = false,
    val seriesId: String? = null
)

data class ExportConfig(
    val autoProMode: Boolean = true,
    val contentType: VideoContentType = VideoContentType.AUTO,
    val targetPlatform: TargetPlatform = TargetPlatform.YOUTUBE_SHORTS,
    /** V4 multi-format output selection (default 9:16; user can enable multiple ratios in ONE job!). */
    val outputAspectRatios: List<VideoAspectRatio> = listOf(VideoAspectRatio.VERTICAL_9_16),
    val customWidth: Int = 1080,
    val customHeight: Int = 1920,
    val resolution: ResolutionPreset = ResolutionPreset.FHD_1080P,
    val fps: FpsOption = FpsOption.FPS_30,
    val qualityProfile: QualityProfile = QualityProfile.HIGH,
    /** Optional manual bitrate override in kbps; null uses auto resolution/FPS/profile target. */
    val manualBitrateKbps: Int? = null,
    val videoCodec: VideoCodecPreference = VideoCodecPreference.H264_COMPATIBLE,
    val audioProcessMode: AudioProcessMode = AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
    /** V4.6 Optional fine audio output gain in dB [-6.0..+6.0] (default 0.0 = unity). */
    val audioGainDb: Float = 0.0f,
    val renderEngine: RenderEngineMode = RenderEngineMode.RAVNEX_LOCAL,
    val minDurationSec: Int = 10,
    val maxDurationSec: Int = 60,
    val autoIdealDuration: Boolean = false,
    val clipCount: Int = 3,
    val excludePreviousClips: Boolean = true,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    val cropSettings: SmartCropSettings = SmartCropSettings(),
    val manualFocusX: Float = 0.5f,
    val manualFocusY: Float = 0.5f,
    val manualZoom: Float = 1.0f,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val speechLanguage: String = "auto",
    val translateTo: LanguageOption = LanguageOption.NONE,
    val polishTurkishSubtitlesWithAi: Boolean = false,
    val aiQualityProfile: com.ravnex.clip.ai.AiQualityProfile = com.ravnex.clip.ai.AiQualityProfile.BALANCED,
    val enhancement: EnhancementConfig = EnhancementConfig(),
    val generateSeoAndCover: Boolean = true,
    /** V4.8 Selectable SEO output language (Turkish or English; defaults to Turkish). */
    val seoLanguage: LanguageOption = LanguageOption.TURKISH,
    /** V4.5+ Explicit opt-in for sending short candidate video clips to Gemini Video Understanding API. */
    val allowCloudVideoUpload: Boolean = false,
    /** V4.5+ Optional user glossary terms (comma/newline separated) for Tor/Thor & proper-noun subtitle accuracy. */
    val customGlossaryText: String = "",
    /** V4.6 Output ordering mode (default RECOMMENDED preserves exact V4.5.2 behavior). */
    val clipOrderMode: ClipOrderMode = ClipOrderMode.RECOMMENDED,
    /** V4.6 Clip selection strategy (default CLASSIC_BALANCED preserves exact V4.5.2 behavior). */
    val clipSelectionStrategy: ClipSelectionStrategy = ClipSelectionStrategy.CLASSIC_BALANCED,
    /** V4.6 Optional Part 1 / Part 2 / Part 3 series numbering (default OFF). */
    val seriesPartNumberingEnabled: Boolean = false,
    /** V4.6 Optional Part badge burned onto video top-left (default OFF — never forced). */
    val burnPartBadgeOnVideo: Boolean = false,
    /** V4.6 Optional candidate review before GPU render (default OFF — 1-tap instant production preserved). */
    val reviewCandidatesBeforeRender: Boolean = false,
    /** V4.9+ Bug D: Merge consecutive related clips within maxDurationSec instead of splitting one narrative. */
    val mergeAdjacentRelatedClips: Boolean = true,
    /** V4.9+ §06 AI Hub execution policy (local_only / free_cloud_allowed / hybrid). */
    val aiExecutionPolicyId: String = "hybrid",
    /** V4.9+ §09 Active creator brand profile ID (isolated tone, forbidden words, cover & watermark defaults). */
    val activeBrandProfileId: String = "default",
    /** V4.9+ §12 Social auto-publish guard: STRICTLY OFF by default (requires explicit per-item approval). */
    val autoPublishEnabled: Boolean = false
) {
    val primaryAspectRatio: VideoAspectRatio
        get() = outputAspectRatios.firstOrNull() ?: VideoAspectRatio.VERTICAL_9_16

    /** Unified 4-mode subtitle output projection backed directly by `subtitleStyle`. */
    val subtitleOutputMode: SubtitleOutputMode
        get() = subtitleStyle.outputMode

    /** V4.9.2 Detects conflicting studio settings and offers deterministic 1-tap fixes (NEVER silently overrides policy!). */
    fun detectConflictingSettings(): List<ConfigConflict> {
        val out = mutableListOf<ConfigConflict>()
        if (cropMode == CropMode.GAMING_FACECAM && cropSettings.gamingWebcamPreference == GamingWebcamPreference.OFF) {
            out += ConfigConflict(
                id = "gaming_webcam_off",
                titleTr = "Oyun + Webcam modu seçili ama Webcam Paneli KAPALI",
                detailTr = "Politika gereği Webcam Kapalı ayarı sessizce bozulmaz; yalnızca oyun alanı işlenir.",
                fixLabelTr = "Webcam Panelini Aç",
                fix = { c -> c.copy(cropSettings = c.cropSettings.copy(gamingWebcamPreference = GamingWebcamPreference.ON)) }
            )
        }
        if ((cropMode == CropMode.SPLIT_SCREEN || cropMode == CropMode.GAMING_FACECAM) &&
            cropSettings.splitPreference == SplitPreference.DISABLED
        ) {
            out += ConfigConflict(
                id = "multipanel_split_off",
                titleTr = "Çoklu panel modu seçili ama Bölünmüş Ekran KAPALI",
                detailTr = "Bölünmüş Ekran KAPALI olduğu için çift panel üretilmez, tek panel fallback kullanılır.",
                fixLabelTr = "Bölünmüş Ekranı Otomatik Yap",
                fix = { c -> c.copy(cropSettings = c.cropSettings.copy(splitPreference = SplitPreference.AUTO)) }
            )
        }
        if (cropMode == CropMode.BLUR_BG && cropSettings.blurPolicy == BlurPolicy.DISABLED) {
            out += ConfigConflict(
                id = "blur_mode_policy_off",
                titleTr = "Bulanık Arka Plan modu seçili ama Bulanıklık Politikası KAPALI",
                detailTr = "Bulanıklık politikası kapalı olduğundan çıktı net sığdırma (FIT) ile üretilir.",
                fixLabelTr = "Bulanıklığı Otomatik Yap",
                fix = { c -> c.copy(cropSettings = c.cropSettings.copy(blurPolicy = BlurPolicy.AUTO)) }
            )
        }
        if ((subtitleStyle.outputMode == SubtitleOutputMode.TARGET_ONLY || subtitleStyle.outputMode == SubtitleOutputMode.DUAL_BILINGUAL) &&
            translateTo == LanguageOption.NONE
        ) {
            out += ConfigConflict(
                id = "translation_mode_no_target",
                titleTr = "Çeviri altyazı modu açık ama Hedef Dil seçilmedi",
                detailTr = "Hedef dil seçmeden '${subtitleStyle.outputMode.labelTr}' modu çeviri üretemez.",
                fixLabelTr = "Hedef Dili İngilizce Yap",
                fix = { c -> c.copy(translateTo = LanguageOption.ENGLISH) }
            )
        }
        if (subtitleStyle.enabled && subtitleStyle.position == SubtitlePosition.LOWER_BOTTOM &&
            subtitleStyle.avoidEmbeddedSubtitles && !subtitleStyle.explicitPositionLock && subtitleStyle.customVerticalY == null
        ) {
            out += ConfigConflict(
                id = "alt2_auto_shift_unlocked",
                titleTr = "Alt 2 seçili ancak 'Gömülü yazıdan otomatik kaçın' konumu yukarı çekebilir",
                detailTr = "Kaynak videonun alt şeridinde yazı/HUD algılanırsa Alt 2 yukarı kaydırılabilir. Konumu kilitleyin.",
                fixLabelTr = "Alt 2 Konumunu Kilitle",
                fix = { c -> c.copy(subtitleStyle = c.subtitleStyle.copy(explicitPositionLock = true)) }
            )
        }
        return out
    }
}

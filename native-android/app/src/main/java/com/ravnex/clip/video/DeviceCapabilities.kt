package com.ravnex.clip.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.OutputDimensionMath
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoCodecPreference

enum class SupportLevel(val labelTr: String) {
    SUPPORTED_HW("Donanım ✓"),
    SUPPORTED_SW("Yazılım (Yavaş)"),
    UNSUPPORTED("Desteklenmiyor")
}

data class CapabilityEntry(
    val resolution: ResolutionPreset,
    val fps: FpsOption,
    val support: SupportLevel,
    val encoderName: String?,
    val note: String? = null
)

data class DimensionCapabilityCheck(
    val requestedWidth: Int,
    val requestedHeight: Int,
    val fps: Int,
    val codec: VideoCodecPreference,
    val support: SupportLevel,
    val encoderName: String?,
    val suggestedSafeDimensions: Pair<Int, Int>? = null,
    val noteTr: String? = null
)

data class EncoderCandidate(
    val name: String,
    val isHardware: Boolean,
    val supportsHighProfile: Boolean,
    val supportsMainProfile: Boolean,
    val mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC
)

/**
 * V4 Device Capability Prober:
 * Queries real MediaCodecInfo.VideoCapabilities on the active Android device for H.264 (mandatory)
 * and optional H.265/HEVC across ALL aspect ratios (9:16, 16:9, 1:1, 4:5, 4:3, 3:4, 21:9, Custom).
 * When 21:9 (2520x1080) or Custom exceeds encoder limits, proposes the nearest safe dimensions
 * that STRICTLY preserve the aspect ratio (never silently changes aspect ratio or claims fake support).
 */
object DeviceCapabilities {

    private var cachedByMime: MutableMap<String, List<MediaCodecInfo>> = mutableMapOf()

    private fun encodersForMime(mime: String): List<MediaCodecInfo> {
        cachedByMime[mime]?.let { return it }
        val list = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
        } catch (_: Throwable) {
            emptyList()
        }
        cachedByMime[mime] = list
        return list
    }

    fun isSoftwareCodec(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("omx.google.") ||
            lower.startsWith("c2.android.") ||
            lower.contains(".sw.") ||
            lower.contains("ffmpeg")
    }

    fun isHardwareEncoder(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !isSoftwareCodec(info.name)
        } else {
            !isSoftwareCodec(info.name)
        }
    }

    /** Returns ordered list of encoders capable of (width, height, fps) for [mime]: HW first, SW fallback next. */
    fun findEncodersFor(
        width: Int,
        height: Int,
        fps: Int,
        mime: String = MediaFormat.MIMETYPE_VIDEO_AVC
    ): List<EncoderCandidate> {
        val hw = mutableListOf<EncoderCandidate>()
        val sw = mutableListOf<EncoderCandidate>()
        val fallbackSw = mutableListOf<EncoderCandidate>()

        val isHevc = mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
        for (info in encodersForMime(mime)) {
            val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
            val vCaps = caps.videoCapabilities ?: continue
            val isHw = isHardwareEncoder(info)
            val profiles = caps.profileLevels?.map { it.profile }?.toSet().orEmpty()
            val candidate = EncoderCandidate(
                name = info.name,
                isHardware = isHw,
                supportsHighProfile = !isHevc && (MediaCodecInfo.CodecProfileLevel.AVCProfileHigh in profiles),
                supportsMainProfile = if (isHevc) {
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain in profiles
                } else {
                    MediaCodecInfo.CodecProfileLevel.AVCProfileMain in profiles
                },
                mimeType = mime
            )

            // Android HALs often advertise landscape bounds (e.g. 1920x1080) even when portrait 1080x1920 works identically.
            val exactSupported = runCatching {
                vCaps.areSizeAndRateSupported(width, height, fps.toDouble()) ||
                    vCaps.areSizeAndRateSupported(height, width, fps.toDouble())
            }.getOrDefault(false)
            val sizeSupported = runCatching {
                vCaps.isSizeSupported(width, height) ||
                    vCaps.isSizeSupported(height, width)
            }.getOrDefault(false)

            if (exactSupported) {
                if (isHw) hw += candidate else sw += candidate
            } else if (sizeSupported) {
                if (isHw) hw += candidate else fallbackSw += candidate
            }
        }
        return hw + sw + fallbackSw
    }

    /** True when the device has a real hardware H.265/HEVC encoder for the given dimensions & FPS. */
    fun supportsHardwareHevc(width: Int, height: Int, fps: Int): Boolean =
        findEncodersFor(width, height, fps, MediaFormat.MIMETYPE_VIDEO_HEVC).any { it.isHardware }

    /**
     * Checks encoder support for ANY arbitrary dimensions (e.g., 2520x1080 21:9 or custom) and,
     * if unsupported, computes the nearest supported even-pixel resolution preserving the EXACT aspect ratio.
     */
    fun checkSupportForDimensions(
        width: Int,
        height: Int,
        fps: Int,
        codec: VideoCodecPreference = VideoCodecPreference.H264_COMPATIBLE
    ): DimensionCapabilityCheck {
        val candidates = findEncodersFor(width, height, fps, codec.mimeType)
        val firstHw = candidates.firstOrNull { it.isHardware }
        if (firstHw != null) {
            return DimensionCapabilityCheck(width, height, fps, codec, SupportLevel.SUPPORTED_HW, firstHw.name)
        }
        val firstSw = candidates.firstOrNull { !it.isHardware }
        if (firstSw != null && codec == VideoCodecPreference.H264_COMPATIBLE) {
            return DimensionCapabilityCheck(
                width, height, fps, codec, SupportLevel.SUPPORTED_SW, firstSw.name,
                noteTr = "Donanım kodlayıcısı ${width}×${height} @ $fps FPS raporlamıyor; yazılım H.264 kullanılacak."
            )
        }
        // Compute safe aspect-preserving fallback within real encoder max width/height bounds
        val (maxLong, maxShort) = queryMaxEncoderEdges(codec.mimeType)
        val suggested = OutputDimensionMath.scaleDownPreservingAspect(width, height, maxLong, maxShort)
            .takeIf { it.first != width || it.second != height }
        val note = if (codec == VideoCodecPreference.H265_HEVC_OPTIONAL) {
            "Bu cihazda ${width}×${height} @ $fps FPS için donanım H.265 kodlayıcı bulunamadı; H.264 önerilir."
        } else if (suggested != null) {
            "${width}×${height} @ $fps FPS kodlayıcı sınırını aşıyor. Aynı oranı koruyan güvenli boyut önerisi: ${suggested.first}×${suggested.second}."
        } else {
            "Bu cihazın kodlayıcısı ${width}×${height} @ $fps FPS desteklemiyor."
        }
        return DimensionCapabilityCheck(
            requestedWidth = width,
            requestedHeight = height,
            fps = fps,
            codec = codec,
            support = SupportLevel.UNSUPPORTED,
            encoderName = null,
            suggestedSafeDimensions = suggested,
            noteTr = note
        )
    }

    private fun queryMaxEncoderEdges(mime: String): Pair<Int, Int> {
        var bestLong = 1920
        var bestShort = 1080
        for (info in encodersForMime(mime)) {
            val vCaps = runCatching { info.getCapabilitiesForType(mime)?.videoCapabilities }.getOrNull() ?: continue
            val maxW = runCatching { vCaps.supportedWidths.upper }.getOrDefault(1920)
            val maxH = runCatching { vCaps.supportedHeights.upper }.getOrDefault(1080)
            val l = maxOf(maxW, maxH)
            val s = minOf(maxW, maxH)
            if (l > bestLong) bestLong = l
            if (s > bestShort) bestShort = s
        }
        return bestLong.coerceIn(1280, 4096) to bestShort.coerceIn(720, 2160)
    }

    fun checkSupport(resolution: ResolutionPreset, fps: FpsOption): CapabilityEntry {
        val check = checkSupportForDimensions(resolution.width, resolution.height, fps.fps, VideoCodecPreference.H264_COMPATIBLE)
        return CapabilityEntry(
            resolution = resolution,
            fps = fps,
            support = check.support,
            encoderName = check.encoderName,
            note = check.noteTr
        )
    }

    fun fullMatrix(): List<CapabilityEntry> {
        val out = mutableListOf<CapabilityEntry>()
        for (res in ResolutionPreset.entries) {
            for (fps in FpsOption.entries) {
                out += checkSupport(res, fps)
            }
        }
        return out
    }

    fun summaryText(): String {
        val avcEnc = encodersForMime(MediaFormat.MIMETYPE_VIDEO_AVC)
        val hevcEnc = encodersForMime(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val hwAvc = avcEnc.filter { isHardwareEncoder(it) }.map { it.name }
        val swAvc = avcEnc.filter { !isHardwareEncoder(it) }.map { it.name }
        val hwHevc = hevcEnc.filter { isHardwareEncoder(it) }.map { it.name }
        val (maxLong, maxShort) = queryMaxEncoderEdges(MediaFormat.MIMETYPE_VIDEO_AVC)
        return buildString {
            append("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n")
            append("Donanım H.264: ${if (hwAvc.isEmpty()) "Yok" else hwAvc.joinToString()}\n")
            append("Yazılım H.264: ${if (swAvc.isEmpty()) "Yok" else swAvc.joinToString()}\n")
            append("Donanım H.265/HEVC: ${if (hwHevc.isEmpty()) "Yok (H.264 kullanılır)" else hwHevc.joinToString()}\n")
            append("Maks. H.264 Kodlayıcı Sınırı: ${maxLong}×${maxShort}")
        }
    }

    /** Backwards-compatible V3 signature delegating to V4 multi-format warnings. */
    fun qualityWarnings(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceFps: Float,
        targetRes: ResolutionPreset,
        targetFps: FpsOption
    ): List<String> = qualityWarningsForFormat(
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        sourceFps = sourceFps,
        aspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
        targetRes = targetRes,
        targetFps = targetFps,
        codec = VideoCodecPreference.H264_COMPATIBLE,
        customW = 1080,
        customH = 1920
    )

    /** Honest multi-format source-vs-target quality & hardware warnings (never promises fake upscaling/interpolation). */
    fun qualityWarningsForFormat(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceFps: Float,
        aspectRatios: List<VideoAspectRatio>,
        targetRes: ResolutionPreset,
        targetFps: FpsOption,
        codec: VideoCodecPreference = VideoCodecPreference.H264_COMPATIBLE,
        customW: Int = 1080,
        customH: Int = 1920
    ): List<String> {
        val warnings = mutableListOf<String>()
        val activeRatios = aspectRatios.ifEmpty { listOf(VideoAspectRatio.VERTICAL_9_16) }

        for (ratio in activeRatios) {
            val (w, h) = targetRes.resolveDimensions(ratio, sourceWidth, sourceHeight, customW, customH)
            val cap = checkSupportForDimensions(w, h, targetFps.fps, codec)
            if (cap.support == SupportLevel.UNSUPPORTED) {
                warnings += "${ratio.shortLabel} (${w}×${h} @ ${targetFps.fps} FPS): ${cap.noteTr ?: "Desteklenmiyor."}"
            } else if (cap.support == SupportLevel.SUPPORTED_SW && (targetRes.optional || targetFps.optional || ratio == VideoAspectRatio.ULTRAWIDE_21_9)) {
                warnings += "${ratio.shortLabel} (${w}×${h} @ ${targetFps.fps} FPS) donanım hızlandırmalı değil; yazılım kodlama yavaş olabilir."
            }
            val sourceMax = maxOf(sourceWidth, sourceHeight)
            val targetMax = maxOf(w, h)
            if (sourceMax > 0 && targetMax > sourceMax * 1.35f) {
                warnings += "${ratio.shortLabel}: Kaynak çözünürlük (${sourceWidth}×${sourceHeight}) hedef (${w}×${h}) altında; büyütme kaynakta olmayan gerçek detay üretmez."
            }
        }
        if (sourceFps > 1f && targetFps.fps > sourceFps * 1.08f) {
            warnings += "Kaynak video ${"%.1f".format(sourceFps)} FPS. ${targetFps.fps} FPS çıktısı sabit kare hızı (CFR) kare tekrarıyla üretilir; yapay ara kare (interpolasyon) üretilmez."
        }
        return warnings.distinct()
    }
}

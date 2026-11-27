package com.ravnex.clip.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.ResolutionPreset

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

data class EncoderCandidate(
    val name: String,
    val isHardware: Boolean,
    val supportsHighProfile: Boolean,
    val supportsMainProfile: Boolean
)

/**
 * Queries real MediaCodecInfo.VideoCapabilities on the active Android device
 * (e.g. POCO X8 Pro MediaTek/Qualcomm HW codecs or emulator SW codecs).
 * Never claims fake support for unsupported 4K/120fps configurations.
 */
object DeviceCapabilities {

    private var cachedEncoders: List<MediaCodecInfo>? = null

    private fun avcEncoders(): List<MediaCodecInfo> {
        cachedEncoders?.let { return it }
        val list = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
                }
        } catch (_: Throwable) {
            emptyList()
        }
        cachedEncoders = list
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

    /** Returns ordered list of AVC encoders capable of (width, height, fps): HW first, SW fallback next. */
    fun findEncodersFor(width: Int, height: Int, fps: Int): List<EncoderCandidate> {
        val hw = mutableListOf<EncoderCandidate>()
        val sw = mutableListOf<EncoderCandidate>()
        val fallbackSw = mutableListOf<EncoderCandidate>()

        for (info in avcEncoders()) {
            val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
                ?: continue
            val vCaps = caps.videoCapabilities ?: continue
            val isHw = isHardwareEncoder(info)
            val profiles = caps.profileLevels?.map { it.profile }?.toSet().orEmpty()
            val candidate = EncoderCandidate(
                name = info.name,
                isHardware = isHw,
                supportsHighProfile = MediaCodecInfo.CodecProfileLevel.AVCProfileHigh in profiles,
                supportsMainProfile = MediaCodecInfo.CodecProfileLevel.AVCProfileMain in profiles
            )

            // Check both portrait (width x height) and transposed (height x width) because Android
            // HAL profiles typically list 1920x1080 landscape bounds even when 1080x1920 works identically.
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

    fun checkSupport(resolution: ResolutionPreset, fps: FpsOption): CapabilityEntry {
        val candidates = findEncodersFor(resolution.width, resolution.height, fps.fps)
        val firstHw = candidates.firstOrNull { it.isHardware }
        if (firstHw != null) {
            return CapabilityEntry(
                resolution = resolution,
                fps = fps,
                support = SupportLevel.SUPPORTED_HW,
                encoderName = firstHw.name
            )
        }
        val firstSw = candidates.firstOrNull { !it.isHardware }
        if (firstSw != null) {
            return CapabilityEntry(
                resolution = resolution,
                fps = fps,
                support = SupportLevel.SUPPORTED_SW,
                encoderName = firstSw.name,
                note = "Donanım kodlayıcısı bu modu raporlamıyor; yazılım kodlayıcı ile işlenecek."
            )
        }
        return CapabilityEntry(
            resolution = resolution,
            fps = fps,
            support = SupportLevel.UNSUPPORTED,
            encoderName = null,
            note = "Bu cihazın H.264 kodlayıcısı ${resolution.label} @ ${fps.fps} FPS desteklemiyor."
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
        val encoders = avcEncoders()
        val hwNames = encoders.filter { isHardwareEncoder(it) }.map { it.name }
        val swNames = encoders.filter { !isHardwareEncoder(it) }.map { it.name }
        return buildString {
            append("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n")
            append("Donanım H.264: ${if (hwNames.isEmpty()) "Yok" else hwNames.joinToString()}\n")
            append("Yazılım H.264: ${if (swNames.isEmpty()) "Yok" else swNames.joinToString()}")
        }
    }

    /** Honest source-vs-target quality warnings (never promises fake upscaling or synthetic frames). */
    fun qualityWarnings(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceFps: Float,
        targetRes: ResolutionPreset,
        targetFps: FpsOption
    ): List<String> {
        val warnings = mutableListOf<String>()
        val cap = checkSupport(targetRes, targetFps)
        if (cap.support == SupportLevel.UNSUPPORTED) {
            warnings += "${targetRes.label} @ ${targetFps.fps} FPS bu cihazda desteklenmiyor. 1080p ve 24/30/60 FPS önerilir."
        } else if (cap.support == SupportLevel.SUPPORTED_SW && (targetRes.optional || targetFps.optional)) {
            warnings += "${targetRes.label} @ ${targetFps.fps} FPS donanım hızlandırmalı değil; yazılım kodlama yavaş olabilir."
        }
        if (sourceFps > 1f && targetFps.fps > sourceFps * 1.08f) {
            warnings += "Kaynak video ${"%.1f".format(sourceFps)} FPS. ${targetFps.fps} FPS çıktısı sabit kare hızı (CFR) uyumu ile oluşturulur; yapay ara kare üretilmez."
        }
        val sourceMax = maxOf(sourceWidth, sourceHeight)
        if (sourceMax > 0 && targetRes.height > sourceMax * 1.35f) {
            warnings += "Kaynak çözünürlük (${sourceWidth}×${sourceHeight}) seçilen ${targetRes.label} hedefin altında; ölçekleme gerçek ek detay üretmez."
        }
        return warnings
    }
}

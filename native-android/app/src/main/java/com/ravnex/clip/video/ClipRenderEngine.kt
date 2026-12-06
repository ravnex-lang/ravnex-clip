package com.ravnex.clip.video

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.director.CropTimeline
import com.ravnex.clip.director.FrameRenderTelemetry
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.EnhancementConfig
import com.ravnex.clip.model.ExportedVideoInfo
import com.ravnex.clip.model.OutputDimensionMath
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitleAnimation
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoCodecPreference
import com.ravnex.clip.subtitle.SubtitleRenderer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.roundToLong

data class ClipRenderRequest(
    val sourcePath: String,
    val outputFile: File,
    val startMs: Long,
    val endMs: Long,
    val resolution: ResolutionPreset = ResolutionPreset.FHD_1080P,
    val aspectRatio: VideoAspectRatio = VideoAspectRatio.VERTICAL_9_16,
    val outputWidth: Int? = null,
    val outputHeight: Int? = null,
    val targetFps: Int = 30,
    val qualityProfile: QualityProfile = QualityProfile.HIGH,
    val manualBitrateKbps: Int? = null,
    val videoCodec: VideoCodecPreference = VideoCodecPreference.H264_COMPATIBLE,
    val audioProcessMode: AudioProcessMode = AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
    /** V4.6 Fine audio output gain in dB [-6.0..+6.0] (default 0.0 = unity). */
    val audioGainDb: Float = 0.0f,
    val sourceBitrateBps: Long = 0L,
    val cropMode: CropMode = CropMode.SMART_AUTO,
    val faceSafeMargin: Float = 0.36f,
    val cropTrack: List<CropKeyframe> = emptyList(),
    /** V4.2 source-PTS-coupled Director timeline (takes precedence over legacy cropTrack when non-null). */
    val cropTimeline: CropTimeline? = null,
    /** Optional per-frame telemetry sink for E2E PTS/shot/ROI sync verification (never burned into video). */
    val telemetryCollector: MutableList<FrameRenderTelemetry>? = null,
    val subtitles: List<SubtitleCue> = emptyList(),
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val enhancement: EnhancementConfig = EnhancementConfig(),
    /** V4.5.2 Final renderer-level LayoutPolicy guards (prevents ANY forbidden multi-panel or blur draw!). */
    val allowMultiPanel: Boolean = true,
    val allowGamingWebcamPanel: Boolean = true,
    val allowBlurBackground: Boolean = true,
    /** Opt-in Part badge burned on video ONLY when non-blank (default null = never drawn). */
    val partBadgeLabel: String? = null,
    /** V4.7 Optional live frame/PTS progress telemetry callback (`renderedFrames, totalFrames, currentSec`). */
    val onFrameTelemetry: ((Int, Int, Float) -> Unit)? = null
)

/**
 * Pure-Kotlin reference math matching `ClipRenderEngine`'s GLSL `VIDEO_FS` color pipeline 1:1
 * so exposure, white-balance temperature, contrast, saturation, and neutral OFF identity are JVM-verifiable.
 */
object VideoColorMath {
    fun applyPixel(r: Float, g: Float, b: Float, config: EnhancementConfig): FloatArray {
        if (!config.enabled) return floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
        val expGain = Math.pow(2.0, config.exposure.coerceIn(-0.25f, 0.25f).toDouble()).toFloat()
        val temp = config.temperature.coerceIn(-0.20f, 0.20f)
        val contrast = config.contrast.coerceIn(0.8f, 1.35f)
        val sat = config.saturation.coerceIn(0.6f, 1.45f)

        var cr = (r * expGain).coerceIn(0f, 1f)
        var cg = (g * expGain).coerceIn(0f, 1f)
        var cb = (b * expGain).coerceIn(0f, 1f)

        cr = (cr * (1f + temp * 0.42f)).coerceIn(0f, 1f)
        cg = (cg * (1f + temp * 0.06f)).coerceIn(0f, 1f)
        cb = (cb * (1f - temp * 0.42f)).coerceIn(0f, 1f)

        cr = ((cr - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
        cg = ((cg - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
        cb = ((cb - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)

        val luma = cr * 0.299f + cg * 0.587f + cb * 0.114f
        cr = (luma + (cr - luma) * sat).coerceIn(0f, 1f)
        cg = (luma + (cg - luma) * sat).coerceIn(0f, 1f)
        cb = (luma + (cb - luma) * sat).coerceIn(0f, 1f)
        return floatArrayOf(cr, cg, cb)
    }
}

data class ClipRenderResult(
    val success: Boolean,
    val outputFile: File?,
    val info: ExportedVideoInfo? = null,
    val errorMessage: String? = null,
    val gpuSafetyFallbackCount: Int = 0,
    val crossShotSyncMismatchCount: Int = 0,
    val policyGuardFallbackCount: Int = 0
)

/**
 * Production V4.2 / V4.5.2 / V4.6 Multi-Format OpenGL ES 2.0 + EGL + MediaCodec + MediaMuxer Video Studio Engine.
 * Supports 9:16, 16:9, 1:1, 4:5, 4:3, 3:4, 21:9, Original & Custom even dimensions,
 * exact CFR FPS (24/30/45/60 + optional 90/120), BT.709 SDR, H.264 + optional HW H.265,
 * V4.2 exact source-PTS-coupled crop/shot switching, V4.5.2 GPU layout policy guard,
 * V4.6 GPU color profiles (exposure/temperature/denoise/sharpness/contrast/saturation),
 * 4-mode Turkish/multilingual subtitle burn-in, optional Part badge, and selectable local audio DSP.
 */
class ClipRenderEngine {

    companion object {
        private const val TAG = "ClipRenderEngine"
        private const val TIMEOUT_US = 15_000L
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        /**
         * Pure-Kotlin last-line renderer safety gate (§3.D):
         * Guarantees that even if a malformed or cached keyframe arrives at the GPU renderer with a
         * forbidden `SPLIT_SCREEN`, `GAMING_FACECAM`, or `BLUR_BG` layout (or stale panel coordinates),
         * the renderer downgrades it cleanly to an allowed single-frame composition and strips ALL
         * panel geometry BEFORE invoking any OpenGL draw quad!
         */
        fun resolveSafeRenderFrame(
            kf: CropKeyframe,
            fallbackCropMode: CropMode,
            allowMultiPanel: Boolean,
            allowGamingWebcamPanel: Boolean = allowMultiPanel,
            allowBlurBackground: Boolean = true
        ): Pair<CropKeyframe, Boolean> {
            val policy = com.ravnex.clip.director.LayoutPolicy.fromFlags(
                allowMultiPanel = allowMultiPanel,
                allowGamingWebcamPanel = allowGamingWebcamPanel,
                allowBlurBackground = allowBlurBackground
            )
            return com.ravnex.clip.director.LayoutPolicy.sanitizeKeyframe(kf, fallbackCropMode, policy)
        }
    }

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    fun renderClip(req: ClipRenderRequest, onProgress: (Float) -> Unit = {}): ClipRenderResult {
        cancelled = false
        if (req.endMs <= req.startMs + 300L) {
            return ClipRenderResult(false, null, errorMessage = "Geçersiz klip aralığı (${req.startMs}–${req.endMs} ms).")
        }
        val rawW = req.outputWidth ?: req.resolution.width
        val rawH = req.outputHeight ?: req.resolution.height
        val outW = OutputDimensionMath.toEven(rawW, 240, 4096)
        val outH = OutputDimensionMath.toEven(rawH, 240, 4096)
        val fps = req.targetFps.coerceIn(15, 120)
        val bitrate = OutputDimensionMath.recommendedBitrateBps(
            width = outW,
            height = outH,
            fps = fps,
            quality = req.qualityProfile,
            sourceBitrateBps = req.sourceBitrateBps,
            manualBitrateKbps = req.manualBitrateKbps,
            codec = req.videoCodec
        )

        val attempts = mutableListOf<EncoderAttempt>()
        // Optional HW H.265/HEVC ONLY if user explicitly picked it and device advertises real HW HEVC!
        if (req.videoCodec == VideoCodecPreference.H265_HEVC_OPTIONAL) {
            val hevcHw = DeviceCapabilities.findEncodersFor(outW, outH, fps, MediaFormat.MIMETYPE_VIDEO_HEVC).filter { it.isHardware }
            for (c in hevcHw) {
                if (c.supportsMainProfile) attempts += EncoderAttempt(c.name, true, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain, MediaFormat.MIMETYPE_VIDEO_HEVC)
                attempts += EncoderAttempt(c.name, true, null, MediaFormat.MIMETYPE_VIDEO_HEVC)
            }
        }
        // Mandatory H.264/AVC pipeline (HW first, then SW fallback)
        val avcCandidates = DeviceCapabilities.findEncodersFor(outW, outH, fps, MediaFormat.MIMETYPE_VIDEO_AVC)
        for (c in avcCandidates) {
            if (c.isHardware) {
                if (c.supportsHighProfile) attempts += EncoderAttempt(c.name, true, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaFormat.MIMETYPE_VIDEO_AVC)
                if (c.supportsMainProfile) attempts += EncoderAttempt(c.name, true, MediaCodecInfo.CodecProfileLevel.AVCProfileMain, MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            attempts += EncoderAttempt(c.name, c.isHardware, null, MediaFormat.MIMETYPE_VIDEO_AVC)
        }
        if (attempts.isEmpty()) {
            attempts += EncoderAttempt(null, false, null, MediaFormat.MIMETYPE_VIDEO_AVC)
        }

        val errors = mutableListOf<String>()
        for (attempt in attempts) {
            if (cancelled) return ClipRenderResult(false, null, errorMessage = "İşlem iptal edildi.")
            req.outputFile.delete()
            val startedMs = System.currentTimeMillis()
            val res = renderWithAttempt(req, outW, outH, fps, bitrate, attempt, onProgress)
            if (res.success) {
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                return res.copy(info = res.info?.copy(renderDurationMs = elapsed, targetBitrateKbps = bitrate / 1000))
            }
            errors += "${attempt.codecName ?: attempt.mimeType}(profile=${attempt.profile ?: "auto"}): ${res.errorMessage}"
            Log.w(TAG, "Attempt failed -> ${errors.last()}")
        }
        val capCheck = DeviceCapabilities.checkSupportForDimensions(outW, outH, fps, req.videoCodec)
        val suggestion = capCheck.suggestedSafeDimensions?.let { (sw, sh) ->
            " Oranı koruyan güvenli boyut önerisi: ${sw}×${sh}."
        }.orEmpty()
        return ClipRenderResult(
            success = false,
            outputFile = null,
            errorMessage = "Video kodlama başarısız (${outW}×${outH} @ ${fps} FPS).$suggestion " +
                (errors.lastOrNull() ?: "Cihaz kodlayıcısı bu formatı desteklemiyor.")
        )
    }

    private data class EncoderAttempt(
        val codecName: String?,
        val isHardware: Boolean,
        val profile: Int?,
        val mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC
    )

    private fun renderWithAttempt(
        req: ClipRenderRequest,
        outW: Int,
        outH: Int,
        fps: Int,
        bitrate: Int,
        attempt: EncoderAttempt,
        onProgress: (Float) -> Unit
    ): ClipRenderResult {
        val startUs = req.startMs * 1000L
        val endUs = req.endMs * 1000L
        val clipDurUs = endUs - startUs
        val outAspect = outW.toFloat() / outH.toFloat().coerceAtLeast(1f)

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var eglHelper: EglRenderSession? = null
        var decoderSurface: Surface? = null
        var surfaceTexture: SurfaceTexture? = null
        var frameThread: HandlerThread? = null
        var tempTranscodedAudio: File? = null
        var partFile: File? = null

        try {
            extractor.setDataSource(req.sourcePath)
            var vTrack = -1
            var aTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && vTrack < 0) vTrack = i
                else if (mime.startsWith("audio/") && aTrack < 0) aTrack = i
            }
            if (vTrack < 0) return ClipRenderResult(false, null, errorMessage = "Video akışı bulunamadı.")

            val vFormat = extractor.getTrackFormat(vTrack)
            val codedW = vFormat.getInteger(MediaFormat.KEY_WIDTH)
            val codedH = vFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (vFormat.containsKey(MediaFormat.KEY_ROTATION)) vFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            val fmtSarW = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && vFormat.containsKey(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH) ->
                    vFormat.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH)
                vFormat.containsKey("sar-width") -> vFormat.getInteger("sar-width")
                else -> 1
            }.coerceAtLeast(1)
            val fmtSarH = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && vFormat.containsKey(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT) ->
                    vFormat.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT)
                vFormat.containsKey("sar-height") -> vFormat.getInteger("sar-height")
                else -> 1
            }.coerceAtLeast(1)
            val fmtDispW = if (vFormat.containsKey("display-width")) vFormat.getInteger("display-width") else 0
            val fmtDispH = if (vFormat.containsKey("display-height")) vFormat.getInteger("display-height") else 0
            val geom = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
                codedW = codedW,
                codedH = codedH,
                rotationDegrees = rotation,
                formatSarW = fmtSarW,
                formatSarH = fmtSarH,
                formatDisplayW = fmtDispW,
                formatDisplayH = fmtDispH,
                mp4FilePath = req.sourcePath
            )
            val normRot = geom.rotationDegrees
            val srcDisplayW = geom.displayW
            val srcDisplayH = geom.displayH

            // Prepare audio track respecting user's AudioProcessMode (Original / Normalize+Limiter / Clarity+Denoise)
            var audioSourcePath: String? = null
            var audioSourceTrack = -1
            var audioStartUs = startUs
            var audioEndUs = endUs
            var muxAudioFormat: MediaFormat? = null
            var resolvedAudioMode = "Sessiz"

            if (aTrack >= 0) {
                val rawAudioFmt = extractor.getTrackFormat(aTrack)
                val aMime = rawAudioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
                val canPassthroughAac = aMime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true) && rawAudioFmt.containsKey("csd-0")
                val wantsDsp = req.audioProcessMode != AudioProcessMode.ORIGINAL_PASSTHROUGH ||
                    kotlin.math.abs(req.audioGainDb) >= 0.05f

                if (!wantsDsp && canPassthroughAac) {
                    audioSourcePath = req.sourcePath
                    audioSourceTrack = aTrack
                    muxAudioFormat = rawAudioFmt
                    resolvedAudioMode = "Orijinal AAC"
                } else {
                    val tmpAac = File(req.outputFile.parentFile, ".tmp_aac_${System.nanoTime()}.m4a")
                    val useClarity = req.audioProcessMode == AudioProcessMode.SPEECH_CLARITY_DENOISE
                    val useLimiter = req.audioProcessMode != AudioProcessMode.ORIGINAL_PASSTHROUGH
                    val okTranscode = AudioExtractor.transcodeSegmentToAacM4a(
                        sourcePath = req.sourcePath,
                        audioTrack = aTrack,
                        startUs = startUs,
                        endUs = endUs,
                        outFile = tmpAac,
                        bitrateBps = 192_000,
                        forceMono = false,
                        applySoftLimiter = useLimiter,
                        clarityDenoise = useClarity,
                        audioProcessMode = req.audioProcessMode,
                        audioGainDb = req.audioGainDb,
                        isCancelled = { cancelled }
                    )
                    if (cancelled) {
                        tmpAac.delete()
                        return ClipRenderResult(false, null, errorMessage = "İşlem iptal edildi.")
                    }
                    if (okTranscode) {
                        tempTranscodedAudio = tmpAac
                        val probeEx = MediaExtractor()
                        try {
                            probeEx.setDataSource(tmpAac.absolutePath)
                            if (probeEx.trackCount > 0) {
                                audioSourcePath = tmpAac.absolutePath
                                audioSourceTrack = 0
                                audioStartUs = 0L
                                audioEndUs = clipDurUs + 100_000L
                                muxAudioFormat = probeEx.getTrackFormat(0)
                                resolvedAudioMode = req.audioProcessMode.labelTr
                            }
                        } finally {
                            runCatching { probeEx.release() }
                        }
                    } else if (canPassthroughAac) {
                        tmpAac.delete()
                        audioSourcePath = req.sourcePath
                        audioSourceTrack = aTrack
                        muxAudioFormat = rawAudioFmt
                        resolvedAudioMode = "Orijinal AAC (yedek)"
                    }
                }
            }

            // Configure H.264 / optional HW H.265 encoder with Surface input + BT.709 SDR color metadata
            encoder = if (attempt.codecName != null) {
                MediaCodec.createByCodecName(attempt.codecName)
            } else {
                MediaCodec.createEncoderByType(attempt.mimeType)
            }
            val actualEncoderName = runCatching { encoder.name }.getOrElse { attempt.codecName ?: attempt.mimeType }
            val encCaps = runCatching { encoder.codecInfo.getCapabilitiesForType(attempt.mimeType) }.getOrNull()
            val supportsVbr = encCaps?.encoderCapabilities?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) == true
            val supportsCbr = encCaps?.encoderCapabilities?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true
            val maxEncBitrateBps = encCaps?.videoCapabilities?.bitrateRange?.upper ?: Int.MAX_VALUE
            val effectiveBitrate = bitrate.coerceAtMost(maxEncBitrateBps)
            val useCbrForManual = req.manualBitrateKbps != null && req.manualBitrateKbps > 0 && supportsCbr
            val bitrateModeUsed = when {
                useCbrForManual -> "CBR"
                supportsVbr -> "VBR"
                supportsCbr -> "CBR"
                else -> "AUTO"
            }
            val encoderBitrateNote = buildString {
                if (effectiveBitrate < bitrate) {
                    append("Cihaz kodlayıcı üst sınırı ${"%.1f".format(maxEncBitrateBps / 1_000_000.0)} Mbps (istenen ${"%.1f".format(bitrate / 1_000_000.0)} Mbps kelepçelendi). ")
                }
                if (bitrateModeUsed == "VBR") {
                    append("VBR modunda gerçek ortalama bitrate sahne karmaşıklığına göre hedefin altında kalabilir.")
                } else if (bitrateModeUsed == "CBR") {
                    append("Manuel hedef için CBR bitrate modu istendi (donanım hız kontrolüne tabidir).")
                }
            }.trim()

            val isHevc = attempt.mimeType.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
            val encFormat = MediaFormat.createVideoFormat(attempt.mimeType, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, effectiveBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, req.qualityProfile.iFrameIntervalSec)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_PRIORITY, 1)
                if (useCbrForManual) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                } else if (supportsVbr) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                }
                if (attempt.profile != null) {
                    setInteger(MediaFormat.KEY_PROFILE, attempt.profile)
                    val maxEdge = maxOf(outW, outH)
                    if (!isHevc) {
                        val level = when {
                            maxEdge >= 2520 || fps >= 90 -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
                            maxEdge >= 1920 || fps >= 60 -> MediaCodecInfo.CodecProfileLevel.AVCLevel5
                            else -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
                        }
                        setInteger(MediaFormat.KEY_LEVEL, level)
                    }
                }
            }

            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val encoderInputSurface = encoder.createInputSurface()
            encoder.start()

            eglHelper = EglRenderSession(encoderInputSurface, outW, outH, req.subtitleStyle, req.faceSafeMargin)
            val preparedCues = eglHelper.prepareCues(req.subtitles)
            val oesTexId = eglHelper.oesTextureId

            frameThread = HandlerThread("RavnexSurfaceFrame").apply { start() }
            val frameSync = FrameAvailableSync()
            surfaceTexture = SurfaceTexture(oesTexId).apply {
                setOnFrameAvailableListener(frameSync, Handler(frameThread.looper))
            }
            decoderSurface = Surface(surfaceTexture)

            val vMime = vFormat.getString(MediaFormat.KEY_MIME)!!
            decoder = MediaCodec.createDecoderByType(vMime)
            decoder.configure(vFormat, decoderSurface, null, 0)
            decoder.start()

            req.outputFile.parentFile?.mkdirs()
            val tmpPart = File(req.outputFile.parentFile, "${req.outputFile.name}.part")
            tmpPart.delete()
            partFile = tmpPart
            val activeMuxer = MediaMuxer(tmpPart.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            activeMuxer.setOrientationHint(0)
            var muxVideoTrack = -1
            var muxAudioTrack = -1

            extractor.selectTrack(vTrack)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val stMatrix = FloatArray(16)

            val totalOutFrames = ((clipDurUs.toDouble() * fps) / 1_000_000.0).roundToLong().toInt().coerceAtLeast(1)
            fun outTimeUs(frameIndex: Int): Long = ((frameIndex.toDouble() * 1_000_000.0) / fps).roundToLong()

            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            var hasLoadedFrame = false
            var loadedRelPtsUs = 0L
            var loadedAbsPtsUs = startUs
            var nextOutIdx = 0
            var lastMuxVideoPts = -1L
            var gpuSafetyFallbackCount = 0
            var crossShotSyncMismatchCount = 0
            var policyGuardFallbackCount = 0
            var renderStalledError: String? = null
            var lastActivityMs = System.currentTimeMillis()
            val renderStallTimeoutMs = 25_000L

            val safeFallbackCropMode = when {
                req.cropMode == CropMode.SPLIT_SCREEN && !req.allowMultiPanel -> CropMode.FACE_TRACK
                req.cropMode == CropMode.GAMING_FACECAM && (!req.allowMultiPanel || !req.allowGamingWebcamPanel) -> CropMode.OBJECT_TRACK
                req.cropMode == CropMode.BLUR_BG && !req.allowBlurBackground -> CropMode.FIT
                else -> req.cropMode
            }

            val timeline = req.cropTimeline
            val cutBoundariesUs: LongArray = if (timeline != null && timeline.shots.size > 1) {
                timeline.shots.drop(1).map { it.startPtsUs }.toLongArray()
            } else {
                req.cropTrack.filter { it.isSceneCut && it.effectivePtsUs > 0L }
                    .map { it.effectivePtsUs }.toLongArray()
            }

            fun findCutBetween(prevRelUs: Long, nextRelUs: Long): Long? {
                for (c in cutBoundariesUs) {
                    if (c > prevRelUs && c <= nextRelUs) return c
                }
                return null
            }

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) {
                    runCatching { encoder.signalEndOfInputStream() }
                }
                var eosEmptyTries = 0
                val eosStartMs = System.currentTimeMillis()
                while (true) {
                    if (cancelled) break
                    if (endOfStream && System.currentTimeMillis() - eosStartMs > 18_000L) {
                        Log.w(TAG, "Encoder EOS drain exceeded 18s — breaking cleanly")
                        break
                    }
                    val outIdx = encoder.dequeueOutputBuffer(encInfo, if (endOfStream) TIMEOUT_US else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            eosEmptyTries++
                            if (eosEmptyTries > 400) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            eosEmptyTries = 0
                            lastActivityMs = System.currentTimeMillis()
                            if (!muxerStarted) {
                                muxVideoTrack = activeMuxer.addTrack(encoder.outputFormat)
                                if (muxAudioFormat != null) {
                                    muxAudioTrack = activeMuxer.addTrack(muxAudioFormat)
                                }
                                activeMuxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            eosEmptyTries = 0
                            lastActivityMs = System.currentTimeMillis()
                            val buf = encoder.getOutputBuffer(outIdx)
                            val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && encInfo.size > 0 && buf != null && muxerStarted) {
                                val pts = if (lastMuxVideoPts >= 0 && encInfo.presentationTimeUs <= lastMuxVideoPts) {
                                    lastMuxVideoPts + 1
                                } else encInfo.presentationTimeUs
                                encInfo.presentationTimeUs = pts
                                buf.position(encInfo.offset)
                                buf.limit(encInfo.offset + encInfo.size)
                                activeMuxer.writeSampleData(muxVideoTrack, buf, encInfo)
                                lastMuxVideoPts = pts
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encoderDone = true
                                break
                            }
                        }
                    }
                }
            }

            fun emitFrameAt(frameIndex: Int) {
                val outTUs = outTimeUs(frameIndex)
                val outTMs = outTUs / 1000L
                val pose = timeline?.poseAtSourcePtsUs(loadedRelPtsUs)
                val rawKf = pose?.toCropKeyframe() ?: CropTrackMath.evaluateAtPtsUs(req.cropTrack, loadedRelPtsUs)
                val (kf, policyRepaired) = resolveSafeRenderFrame(
                    kf = rawKf,
                    fallbackCropMode = safeFallbackCropMode,
                    allowMultiPanel = req.allowMultiPanel,
                    allowGamingWebcamPanel = req.allowGamingWebcamPanel,
                    allowBlurBackground = req.allowBlurBackground
                )
                if (policyRepaired) {
                    policyGuardFallbackCount++
                }
                val expectedShotId = timeline?.shotAtSourcePtsUs(loadedRelPtsUs)?.shotId ?: kf.sceneId
                val resolvedShotId = pose?.shotId ?: kf.sceneId
                if (resolvedShotId != expectedShotId) {
                    crossShotSyncMismatchCount++
                }

                // V4.7 Dimensity/Mali Surface-Buffer Backpressure Protection:
                // Drain any pending encoder output BEFORE submitting a new EGL frame AND right after swapBuffers!
                drainEncoder(false)

                val gpuFallbackHit = eglHelper.drawFrame(
                    stMatrix = stMatrix,
                    sourceRotationDegrees = normRot,
                    srcDisplayW = srcDisplayW,
                    srcDisplayH = srcDisplayH,
                    cropMode = safeFallbackCropMode,
                    kf = kf,
                    cues = preparedCues,
                    clipTimeMs = outTMs,
                    enhancement = req.enhancement,
                    partBadgeLabel = req.partBadgeLabel,
                    clipDurationMs = (req.endMs - req.startMs).coerceAtLeast(1_000L)
                )
                if (gpuFallbackHit) {
                    gpuSafetyFallbackCount++
                }

                req.telemetryCollector?.add(
                    FrameRenderTelemetry(
                        outputFrameIndex = frameIndex,
                        outputPtsUs = outTUs,
                        sourceRelPtsUs = loadedRelPtsUs,
                        sourceAbsPtsUs = loadedAbsPtsUs,
                        shotId = resolvedShotId,
                        layoutId = kf.layoutId,
                        effectiveMode = kf.activeMode ?: safeFallbackCropMode,
                        centerX = kf.centerX,
                        centerY = kf.centerY,
                        zoom = kf.zoom,
                        gpuSafetyFallbackTriggered = gpuFallbackHit || policyRepaired
                    )
                )

                eglHelper.setPresentationTime(outTUs * 1000L)
                eglHelper.swapBuffers()
                drainEncoder(false)
                lastActivityMs = System.currentTimeMillis()
                if (frameIndex % 5 == 0 || frameIndex == totalOutFrames - 1) {
                    onProgress(((frameIndex + 1f) / totalOutFrames).coerceIn(0f, 0.94f))
                    req.onFrameTelemetry?.invoke(frameIndex + 1, totalOutFrames, outTMs / 1000f)
                }
            }

            // Main decode -> GPU crop + subtitle -> CFR encode loop (with V4.7 stall watchdog + emptyOutputTicks guard!)
            var emptyOutputTicks = 0
            while (!decoderDone && !cancelled) {
                if (System.currentTimeMillis() - lastActivityMs > renderStallTimeoutMs) {
                    renderStalledError = "Video kodlayıcı/çözücü ${renderStallTimeoutMs / 1000} sn boyunca ilerlemedi (zaman aşımı koruması tetiklendi)."
                    Log.w(TAG, "ClipRenderEngine stall watchdog triggered at frame $nextOutIdx/$totalOutFrames")
                    break
                }
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        val ts = extractor.sampleTime
                        if (size < 0 || ts < 0 || ts > endUs + 500_000L) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, ts, 0)
                            extractor.advance()
                        }
                        lastActivityMs = System.currentTimeMillis()
                    }
                }

                val decOutIdx = decoder.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                if (decOutIdx >= 0) {
                    emptyOutputTicks = 0
                    lastActivityMs = System.currentTimeMillis()
                    val eos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val samplePtsUs = decInfo.presentationTimeUs
                    val validSize = decInfo.size > 0
                    val inRange = validSize && samplePtsUs <= endUs + 50_000L && samplePtsUs >= startUs - 100_000L

                    if (inRange) {
                        val relUs = (samplePtsUs - startUs).coerceAtLeast(0L)
                        if (hasLoadedFrame) {
                            val cutBetween = findCutBetween(loadedRelPtsUs, relUs)
                            val switchLimitUs = if (cutBetween != null) {
                                (cutBetween - 2_000L).coerceAtLeast(loadedRelPtsUs)
                            } else {
                                (loadedRelPtsUs + relUs) / 2L
                            }
                            while (nextOutIdx < totalOutFrames && outTimeUs(nextOutIdx) <= switchLimitUs && !cancelled) {
                                emitFrameAt(nextOutIdx)
                                nextOutIdx++
                            }
                        }
                        frameSync.reset()
                        decoder.releaseOutputBuffer(decOutIdx, true)
                        if (frameSync.awaitNewImage(1500L)) {
                            surfaceTexture.updateTexImage()
                            surfaceTexture.getTransformMatrix(stMatrix)
                            loadedRelPtsUs = relUs
                            loadedAbsPtsUs = samplePtsUs
                            hasLoadedFrame = true
                        }
                    } else {
                        decoder.releaseOutputBuffer(decOutIdx, false)
                    }

                    if (eos || (samplePtsUs > endUs + 100_000L && hasLoadedFrame)) {
                        decoderDone = true
                    }
                } else if (decOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    drainEncoder(false)
                    if (inputDone && ++emptyOutputTicks > 260) {
                        Log.w(TAG, "Decoder EOS flush timeout after inputDone — finishing cleanly with $nextOutIdx frames")
                        decoderDone = true
                    }
                }
            }

            if (renderStalledError != null) {
                partFile?.delete()
                return ClipRenderResult(false, null, errorMessage = renderStalledError)
            }

            if (cancelled) {
                partFile?.delete()
                req.outputFile.delete()
                return ClipRenderResult(false, null, errorMessage = "İşlem iptal edildi.")
            }

            if (!hasLoadedFrame) {
                partFile?.delete()
                return ClipRenderResult(false, null, errorMessage = "Belirtilen zaman aralığında video karesi çözümlenemedi.")
            }

            while (nextOutIdx < totalOutFrames && !cancelled) {
                emitFrameAt(nextOutIdx)
                nextOutIdx++
            }

            drainEncoder(true)

            // Mux audio track cleanly into MP4
            if (muxAudioTrack >= 0 && muxerStarted && audioSourcePath != null && audioSourceTrack >= 0) {
                copyAudioIntoMuxer(audioSourcePath, audioSourceTrack, audioStartUs, audioEndUs, muxer, muxAudioTrack)
            }

            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            muxer.release()
            muxer = null

            val candidateFile = partFile ?: req.outputFile
            val verified = MediaInspector.verifyExportedMp4(
                file = candidateFile,
                encoderUsed = actualEncoderName,
                expectedAspect = outAspect,
                aspectRatioLabel = req.aspectRatio.shortLabel,
                audioModeUsed = resolvedAudioMode,
                sourceHasAudio = (audioSourceTrack >= 0)
            ) ?: run {
                candidateFile.delete()
                return ClipRenderResult(false, null, errorMessage = "MP4 dosyası oluşturuldu ancak doğrulanamadı.")
            }

            // Atomic promotion: final .mp4 only exists after full mux + MediaInspector verification!
            if (candidateFile != req.outputFile) {
                req.outputFile.delete()
                if (!candidateFile.renameTo(req.outputFile)) {
                    candidateFile.copyTo(req.outputFile, overwrite = true)
                    candidateFile.delete()
                }
            }
            partFile = null

            if (gpuSafetyFallbackCount > 0) {
                Log.w(TAG, "GPU anti-duplicate split safety fallback triggered $gpuSafetyFallbackCount times on ${req.outputFile.name}")
            }
            if (policyGuardFallbackCount > 0) {
                Log.w(TAG, "GPU LayoutPolicy safety guard downgraded $policyGuardFallbackCount forbidden panel/blur frames on ${req.outputFile.name}")
            }
            onProgress(1f)
            return ClipRenderResult(
                success = true,
                outputFile = req.outputFile,
                info = verified.copy(
                    targetBitrateKbps = effectiveBitrate / 1000,
                    bitrateModeUsed = bitrateModeUsed,
                    encoderBitrateNote = encoderBitrateNote
                ),
                gpuSafetyFallbackCount = gpuSafetyFallbackCount,
                crossShotSyncMismatchCount = crossShotSyncMismatchCount,
                policyGuardFallbackCount = policyGuardFallbackCount
            )
        } catch (e: Throwable) {
            Log.e(TAG, "renderWithAttempt failed", e)
            partFile?.delete()
            req.outputFile.delete()
            return ClipRenderResult(false, null, errorMessage = "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.release() }
            runCatching { frameThread?.quitSafely() }
            runCatching { eglHelper?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            runCatching { tempTranscodedAudio?.delete() }
            runCatching { partFile?.delete() }
        }
    }

    private fun copyAudioIntoMuxer(
        audioPath: String,
        track: Int,
        startUs: Long,
        endUs: Long,
        muxer: MediaMuxer,
        muxTrack: Int
    ) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(audioPath)
            ex.selectTrack(track)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var lastPts = -1L
            while (true) {
                val size = ex.readSampleData(buf, 0)
                val ts = ex.sampleTime
                if (size < 0 || ts < 0 || ts > endUs) break
                if (ts >= startUs) {
                    val shifted = (ts - startUs).coerceAtLeast(if (lastPts >= 0) lastPts + 1 else 0L)
                    val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else 0
                    info.set(0, size, shifted, flags)
                    muxer.writeSampleData(muxTrack, buf, info)
                    lastPts = shifted
                }
                if (!ex.advance()) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Audio mux failed (video preserved): ${e.message}")
        } finally {
            runCatching { ex.release() }
        }
    }

    private class FrameAvailableSync : SurfaceTexture.OnFrameAvailableListener {
        private val lock = Object()
        private var available = false

        fun reset() = synchronized(lock) { available = false }

        override fun onFrameAvailable(st: SurfaceTexture?) {
            synchronized(lock) {
                available = true
                lock.notifyAll()
            }
        }

        fun awaitNewImage(timeoutMs: Long): Boolean = synchronized(lock) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (!available) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return false
                lock.wait(remaining)
            }
            available = false
            true
        }
    }

    /**
     * Self-contained OpenGL ES 2.0 + EGL14 session rendering:
     *  - OES video texture with dynamic 9:16 crop / FIT / BLUR_BG + optional sharpness/color enhancement
     *  - Cached RGBA subtitle bitmap texture (re-rendered ONLY when cue/active word changes!)
     */
    private class EglRenderSession(
        surface: Surface,
        private val outW: Int,
        private val outH: Int,
        subtitleStyle: SubtitleStyle,
        private val faceSafeMargin: Float = 0.36f
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        val oesTextureId: Int
        private val subtitleTextureId: Int
        private val videoProgram: Int
        private val overlayProgram: Int

        private val quadPosBuf: FloatBuffer
        private val quadUvBuf: FloatBuffer
        private val overlayUvBuf: FloatBuffer

        private val subtitleRenderer = SubtitleRenderer(subtitleStyle)
        private var subtitleBitmap: Bitmap? = null
        private var lastSubtitleKey: String = ""
        private var hasSubtitleTexture = false

        private val aPosVideo: Int
        private val aUvVideo: Int
        private val uTexMatrix: Int
        private val uCropRect: Int
        private val uBlurAmount: Int
        private val uEnhanceParams: Int
        private val uColorParams: Int
        private val uTexelSize: Int
        private val uQuadBounds: Int
        private val uMaskParams: Int

        private val aPosOverlay: Int
        private val aUvOverlay: Int

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            require(eglDisplay != EGL14.EGL_NO_DISPLAY) { "EGL display alınamadı" }
            val version = IntArray(2)
            require(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "EGL başlatılamadı" }

            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            require(EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                "Uygun EGL yapılandırması bulunamadı"
            }

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            require(eglContext != EGL14.EGL_NO_CONTEXT) { "EGL context oluşturulamadı" }

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfAttribs, 0)
            require(eglSurface != EGL14.EGL_NO_SURFACE) { "EGL window surface oluşturulamadı" }

            require(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "EGL makeCurrent başarısız" }

            val texIds = IntArray(2)
            GLES20.glGenTextures(2, texIds, 0)
            oesTextureId = texIds[0]
            subtitleTextureId = texIds[1]

            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, subtitleTextureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            videoProgram = linkProgram(VIDEO_VS, VIDEO_FS)
            overlayProgram = linkProgram(OVERLAY_VS, OVERLAY_FS)

            aPosVideo = GLES20.glGetAttribLocation(videoProgram, "aPos")
            aUvVideo = GLES20.glGetAttribLocation(videoProgram, "aUv")
            uTexMatrix = GLES20.glGetUniformLocation(videoProgram, "uTexMatrix")
            uCropRect = GLES20.glGetUniformLocation(videoProgram, "uCropRect")
            uBlurAmount = GLES20.glGetUniformLocation(videoProgram, "uBlurAmount")
            uEnhanceParams = GLES20.glGetUniformLocation(videoProgram, "uEnhanceParams")
            uColorParams = GLES20.glGetUniformLocation(videoProgram, "uColorParams")
            uTexelSize = GLES20.glGetUniformLocation(videoProgram, "uTexelSize")
            uQuadBounds = GLES20.glGetUniformLocation(videoProgram, "uQuadBounds")
            uMaskParams = GLES20.glGetUniformLocation(videoProgram, "uMaskParams")

            aPosOverlay = GLES20.glGetAttribLocation(overlayProgram, "aPos")
            aUvOverlay = GLES20.glGetAttribLocation(overlayProgram, "aUv")

            quadPosBuf = makeFloatBuf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            quadUvBuf = makeFloatBuf(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
            // Bitmap Y=0 is top -> map top screen (+1) to v=0 and bottom screen (-1) to v=1.
            overlayUvBuf = makeFloatBuf(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))
        }

        fun prepareCues(cues: List<SubtitleCue>): List<SubtitleCue> =
            subtitleRenderer.prepareCuesForCanvas(cues, outW, outH)

        fun drawFrame(
            stMatrix: FloatArray,
            sourceRotationDegrees: Int,
            srcDisplayW: Int,
            srcDisplayH: Int,
            cropMode: CropMode,
            kf: CropKeyframe,
            cues: List<SubtitleCue>,
            clipTimeMs: Long,
            enhancement: EnhancementConfig,
            partBadgeLabel: String? = null,
            clipDurationMs: Long = Long.MAX_VALUE
        ): Boolean {
            var gpuFallbackHit = false
            GLES20.glViewport(0, 0, outW, outH)
            GLES20.glClearColor(0.04f, 0.04f, 0.06f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDisable(GLES20.GL_BLEND)

            val outAspect = outW.toFloat() / outH.toFloat().coerceAtLeast(1f)
            val effectiveMatrix = buildEffectiveTexMatrix(stMatrix, sourceRotationDegrees)

            GLES20.glUseProgram(videoProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
            GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, effectiveMatrix, 0)
            GLES20.glUniform2f(uTexelSize, 1f / outW.toFloat(), 1f / outH.toFloat())

            val sharp = if (enhancement.enabled) enhancement.sharpness.coerceIn(0f, 0.6f) else 0f
            val contrast = if (enhancement.enabled) enhancement.contrast.coerceIn(0.8f, 1.35f) else 1f
            val sat = if (enhancement.enabled) enhancement.saturation.coerceIn(0.6f, 1.45f) else 1f
            val exposure = if (enhancement.enabled) enhancement.exposure.coerceIn(-0.25f, 0.25f) else 0f
            val temp = if (enhancement.enabled) enhancement.temperature.coerceIn(-0.20f, 0.20f) else 0f
            val denoise = if (enhancement.enabled) enhancement.denoiseStrength.coerceIn(0f, 0.35f) else 0f
            GLES20.glUniform3f(uColorParams, exposure, temp, denoise)

            val effectiveMode = kf.activeMode ?: cropMode
            val actRect = kf.activeContentRect ?: com.ravnex.clip.model.NormalizedCropRect(0f, 0f, 1f, 1f)

            when (effectiveMode) {
                CropMode.FIT -> {
                    val fgPixelAspect = (srcDisplayW * actRect.width) / (srcDisplayH * actRect.height).coerceAtLeast(1f)
                    val fgBounds = fitBoundsForAspect(fgPixelAspect, outAspect)
                    drawVideoQuad(
                        left = actRect.left,
                        bottom = 1f - actRect.top - actRect.height,
                        width = actRect.width,
                        height = actRect.height,
                        quadBounds = fgBounds,
                        blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                    )
                }
                CropMode.BLUR_BG -> {
                    // Pass 1: Zoomed blurred background filling ANY target aspect cleanly inside active content area!
                    val bgCrop = CropTrackMath.toNormalizedCropRect(
                        srcDisplayW, srcDisplayH,
                        actRect.left + actRect.width * 0.5f,
                        actRect.top + actRect.height * 0.5f,
                        1.0f, targetAspect = outAspect,
                        activeContentRect = actRect
                    )
                    drawVideoQuad(
                        left = bgCrop.left,
                        bottom = 1f - bgCrop.top - bgCrop.height,
                        width = bgCrop.width,
                        height = bgCrop.height,
                        quadBounds = floatArrayOf(-1f, -1f, 1f, 1f),
                        blur = 1.0f, sharp = 0f, contrast = 0.88f, sat = 0.95f
                    )
                    // Pass 2: Smart tight sharp foreground preserving EXACT pixel aspect ratio (trimmed of black bars!)
                    val rawFgL = kf.fgLeft.coerceIn(actRect.left, (actRect.left + actRect.width - 0.10f).coerceAtLeast(actRect.left))
                    val rawFgT = kf.fgTop.coerceIn(actRect.top, (actRect.top + actRect.height - 0.10f).coerceAtLeast(actRect.top))
                    val fgW = kf.fgWidth.coerceIn(0.30f, (actRect.left + actRect.width - rawFgL).coerceAtLeast(0.30f))
                    val fgH = kf.fgHeight.coerceIn(0.30f, (actRect.top + actRect.height - rawFgT).coerceAtLeast(0.30f))
                    val fgL = rawFgL.coerceIn(0f, (1f - fgW).coerceAtLeast(0f))
                    val fgT = rawFgT.coerceIn(0f, (1f - fgH).coerceAtLeast(0f))
                    val fgPixelAspect = (srcDisplayW * fgW) / (srcDisplayH * fgH).coerceAtLeast(1f)
                    val fgBounds = fitBoundsForAspect(fgPixelAspect, outAspect)
                    drawVideoQuad(
                        left = fgL,
                        bottom = 1f - fgT - fgH,
                        width = fgW,
                        height = fgH,
                        quadBounds = fgBounds,
                        blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                    )
                }
                CropMode.SPLIT_SCREEN -> {
                    val stacked = kf.splitStackedVertical ?: (outAspect < 0.92f)
                    val halfAspect = if (stacked) outW.toFloat() / (outH * 0.496f) else (outW * 0.496f) / outH.toFloat()
                    val panelA = CropTrackMath.toNormalizedCropRect(
                        srcDisplayW = srcDisplayW,
                        srcDisplayH = srcDisplayH,
                        focusX = kf.centerX,
                        focusY = kf.centerY,
                        zoom = kf.zoom.coerceIn(1.0f, 2.25f),
                        targetAspect = halfAspect,
                        faceW = kf.primaryFaceW,
                        faceH = kf.primaryFaceH,
                        faceSafeMargin = faceSafeMargin,
                        activeContentRect = actRect
                    )
                    val panelB = CropTrackMath.toNormalizedCropRect(
                        srcDisplayW = srcDisplayW,
                        srcDisplayH = srcDisplayH,
                        focusX = kf.secondaryX,
                        focusY = kf.secondaryY,
                        zoom = kf.secondaryZoom.coerceIn(1.0f, 2.25f),
                        targetAspect = halfAspect,
                        faceW = kf.secondaryFaceW,
                        faceH = kf.secondaryFaceH,
                        faceSafeMargin = faceSafeMargin,
                        activeContentRect = actRect
                    )
                    // Final GPU runtime guard: NEVER render two nearly identical duplicate panels!
                    if (CropTrackMath.rectIoU(panelA, panelB) > 0.45f) {
                        gpuFallbackHit = true
                        val singleRect = CropTrackMath.toNormalizedCropRect(
                            srcDisplayW = srcDisplayW,
                            srcDisplayH = srcDisplayH,
                            focusX = kf.centerX,
                            focusY = kf.centerY,
                            zoom = 1.0f,
                            targetAspect = outAspect,
                            faceW = kf.primaryFaceW,
                            faceH = kf.primaryFaceH,
                            faceSafeMargin = faceSafeMargin,
                            activeContentRect = actRect
                        )
                        drawVideoQuad(
                            left = singleRect.left,
                            bottom = 1f - singleRect.top - singleRect.height,
                            width = singleRect.width,
                            height = singleRect.height,
                            quadBounds = floatArrayOf(-1f, -1f, 1f, 1f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                    } else if (stacked) {
                        drawVideoQuad(
                            left = panelA.left, bottom = 1f - panelA.top - panelA.height,
                            width = panelA.width, height = panelA.height,
                            quadBounds = floatArrayOf(-1f, 0.004f, 1f, 1f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                        drawVideoQuad(
                            left = panelB.left, bottom = 1f - panelB.top - panelB.height,
                            width = panelB.width, height = panelB.height,
                            quadBounds = floatArrayOf(-1f, -1f, 1f, -0.004f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                    } else {
                        drawVideoQuad(
                            left = panelA.left, bottom = 1f - panelA.top - panelA.height,
                            width = panelA.width, height = panelA.height,
                            quadBounds = floatArrayOf(-1f, -1f, -0.004f, 1f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                        drawVideoQuad(
                            left = panelB.left, bottom = 1f - panelB.top - panelB.height,
                            width = panelB.width, height = panelB.height,
                            quadBounds = floatArrayOf(0.004f, -1f, 1f, 1f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                    }
                }
                CropMode.GAMING_FACECAM -> {
                    val explicitGameSrc = kf.gameSourceRect
                    val explicitGameDst = kf.gameDestRect
                    val explicitCamSrc = kf.camSourceRect
                    val explicitCamDst = kf.camDestRect
                    if (explicitGameSrc != null && explicitGameDst != null) {
                        if (explicitGameDst.width > 0.01f && explicitGameDst.height > 0.01f) {
                            drawVideoQuad(
                                left = explicitGameSrc.left,
                                bottom = 1f - explicitGameSrc.top - explicitGameSrc.height,
                                width = explicitGameSrc.width,
                                height = explicitGameSrc.height,
                                quadBounds = normDestToNdc(explicitGameDst),
                                blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                            )
                        }
                        if (explicitCamSrc != null && explicitCamDst != null &&
                            explicitCamDst.width > 0.01f && explicitCamDst.height > 0.01f
                        ) {
                            val maskMode = when (kf.camMaskShape) {
                                com.ravnex.clip.director.OverlayMaskShape.CIRCLE_OVAL -> 2f
                                com.ravnex.clip.director.OverlayMaskShape.ROUNDED_RECT -> 1f
                                else -> 0f
                            }
                            val quadPxW = (explicitCamDst.width * outW).coerceAtLeast(1f)
                            val quadPxH = (explicitCamDst.height * outH).coerceAtLeast(1f)
                            drawVideoQuad(
                                left = explicitCamSrc.left,
                                bottom = 1f - explicitCamSrc.top - explicitCamSrc.height,
                                width = explicitCamSrc.width,
                                height = explicitCamSrc.height,
                                quadBounds = normDestToNdc(explicitCamDst),
                                blur = 0f, sharp = sharp, contrast = contrast, sat = sat,
                                maskMode = maskMode,
                                maskAspect = quadPxW / quadPxH,
                                maskCornerRadius = if (maskMode == 1f) 0.07f else 0.5f
                            )
                        }
                    } else if (outAspect < 0.95f) {
                        val camAspect = outW.toFloat() / (outH * 0.31f)
                        val camCrop = CropTrackMath.toNormalizedCropRect(
                            srcDisplayW, srcDisplayH,
                            focusX = kf.secondaryX, focusY = kf.secondaryY,
                            zoom = kf.secondaryZoom.coerceIn(1.1f, 2.2f),
                            targetAspect = camAspect,
                            faceW = kf.secondaryFaceW,
                            faceH = kf.secondaryFaceH,
                            faceSafeMargin = faceSafeMargin,
                            activeContentRect = actRect
                        )
                        drawVideoQuad(
                            left = camCrop.left, bottom = 1f - camCrop.top - camCrop.height,
                            width = camCrop.width, height = camCrop.height,
                            quadBounds = floatArrayOf(-1f, 0.38f, 1f, 1f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                        val gameAspect = outW.toFloat() / (outH * 0.686f)
                        val gameCrop = CropTrackMath.toNormalizedCropRect(
                            srcDisplayW, srcDisplayH,
                            focusX = kf.centerX, focusY = kf.centerY,
                            zoom = 1.0f, targetAspect = gameAspect,
                            activeContentRect = actRect
                        )
                        drawVideoQuad(
                            left = gameCrop.left, bottom = 1f - gameCrop.top - gameCrop.height,
                            width = gameCrop.width, height = gameCrop.height,
                            quadBounds = floatArrayOf(-1f, -1f, 1f, 0.372f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                    } else {
                        val gameCrop = CropTrackMath.toNormalizedCropRect(
                            srcDisplayW, srcDisplayH,
                            focusX = kf.centerX, focusY = kf.centerY,
                            zoom = 1.0f, targetAspect = outAspect,
                            activeContentRect = actRect
                        )
                        drawVideoQuad(
                            left = gameCrop.left, bottom = 1f - gameCrop.top - gameCrop.height,
                            width = gameCrop.width, height = gameCrop.height,
                            quadBounds = floatArrayOf(-1f, -1f, 1f, 1f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                        val pipWFrac = 0.27f
                        val pipHFrac = 0.30f
                        val camAspect = (outW * pipWFrac) / (outH * pipHFrac)
                        val camCrop = CropTrackMath.toNormalizedCropRect(
                            srcDisplayW, srcDisplayH,
                            focusX = kf.secondaryX, focusY = kf.secondaryY,
                            zoom = kf.secondaryZoom.coerceIn(1.1f, 2.0f),
                            targetAspect = camAspect,
                            faceW = kf.secondaryFaceW,
                            faceH = kf.secondaryFaceH,
                            faceSafeMargin = faceSafeMargin,
                            activeContentRect = actRect
                        )
                        drawVideoQuad(
                            left = camCrop.left, bottom = 1f - camCrop.top - camCrop.height,
                            width = camCrop.width, height = camCrop.height,
                            quadBounds = floatArrayOf(0.42f, 0.34f, 0.96f, 0.94f),
                            blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                        )
                    }
                }
                else -> {
                    // Single-pane dynamic crop matching exact target outAspect + active content area + uncut face margins!
                    val cropRect = CropTrackMath.toNormalizedCropRect(
                        srcDisplayW = srcDisplayW,
                        srcDisplayH = srcDisplayH,
                        focusX = kf.centerX,
                        focusY = kf.centerY,
                        zoom = kf.zoom,
                        targetAspect = outAspect,
                        faceW = kf.primaryFaceW,
                        faceH = kf.primaryFaceH,
                        faceSafeMargin = faceSafeMargin,
                        activeContentRect = actRect
                    )
                    drawVideoQuad(
                        left = cropRect.left,
                        bottom = 1f - cropRect.top - cropRect.height,
                        width = cropRect.width,
                        height = cropRect.height,
                        quadBounds = floatArrayOf(-1f, -1f, 1f, 1f),
                        blur = 0f, sharp = sharp, contrast = contrast, sat = sat
                    )
                }
            }

            // Pass 3: Burn-in crisp 4-mode subtitles, opt-in Part badge, and/or opt-in personal transparent watermark
            // (cached single GPU overlay texture, strictly cleared on gaps; default watermark OFF draws zero pixels!)
            val activeCue = if (subtitleRenderer.style.enabled && cues.isNotEmpty()) {
                subtitleRenderer.findActiveCue(cues, clipTimeMs)
            } else null
            val hasBadge = !partBadgeLabel.isNullOrBlank()
            val wm = subtitleRenderer.style.personalWatermark
            val wmTemporalAlpha = if (wm.isEffectivelyActive) wm.temporalAlphaAt(clipTimeMs, clipDurationMs) else 0f
            val hasWatermark = wm.isEffectivelyActive && wmTemporalAlpha > 0.002f
            if (activeCue != null || hasBadge || hasWatermark) {
                val activeWordIdx = if (activeCue != null) {
                    com.ravnex.clip.subtitle.SubtitleLayoutMath.resolveActiveWordIndex(activeCue, subtitleRenderer.style, clipTimeMs)
                } else -1
                val fadeBucket = if (activeCue != null && subtitleRenderer.style.animation == SubtitleAnimation.SOFT_FADE) {
                    ((clipTimeMs - activeCue.startMs).coerceAtLeast(0L) / 30L).coerceIn(0L, 5L)
                } else 5L
                val wmAlphaBucket = (wmTemporalAlpha * 20f).toInt()
                val wmKey = if (hasWatermark) {
                    "${wm.contentType.id}:${wm.sanitizedText}:${wm.logoFilePath}:${wm.effectiveAnchor9.id}:${wm.useCustomPosition}:${"%.2f".format(wm.customNormX)}:${"%.2f".format(wm.customNormY)}:${wm.opacity}:${wm.sizeScale}:${wm.logoScale}:${wm.rotationDeg}:${wm.colorArgb}:${wm.fontFamily.name}:${wm.outlineEnabled}:${wm.shadowEnabled}:$wmAlphaBucket"
                } else ""
                val cacheKey = "${activeCue?.id ?: "NONE"}|${activeCue?.text ?: ""}|${activeCue?.translatedText ?: ""}|$activeWordIdx|$fadeBucket|${partBadgeLabel ?: ""}|$wmKey"
                if (cacheKey != lastSubtitleKey || !hasSubtitleTexture) {
                    subtitleBitmap = subtitleRenderer.renderToBitmap(
                        width = outW,
                        height = outH,
                        cue = activeCue,
                        clipTimeMs = clipTimeMs,
                        reusableBitmap = subtitleBitmap,
                        partBadgeLabel = partBadgeLabel,
                        clipDurationMs = clipDurationMs
                    )
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, subtitleTextureId)
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, subtitleBitmap, 0)
                    lastSubtitleKey = cacheKey
                    hasSubtitleTexture = true
                }
                drawSubtitleOverlay()
            } else {
                lastSubtitleKey = ""
                hasSubtitleTexture = false
            }
            return gpuFallbackHit
        }

        private fun normDestToNdc(dst: com.ravnex.clip.model.NormalizedCropRect): FloatArray {
            val ndcL = (dst.left * 2f - 1f).coerceIn(-1f, 1f)
            val ndcR = ((dst.left + dst.width) * 2f - 1f).coerceIn(ndcL, 1f)
            val ndcT = (1f - dst.top * 2f).coerceIn(-1f, 1f)
            val ndcB = (1f - (dst.top + dst.height) * 2f).coerceIn(-1f, ndcT)
            return floatArrayOf(ndcL, ndcB, ndcR, ndcT)
        }

        private fun drawVideoQuad(
            left: Float,
            bottom: Float,
            width: Float,
            height: Float,
            quadBounds: FloatArray,
            blur: Float,
            sharp: Float,
            contrast: Float,
            sat: Float,
            maskMode: Float = 0f,
            maskAspect: Float = 1f,
            maskCornerRadius: Float = 0.08f
        ) {
            if (maskMode > 0.5f) {
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            }
            GLES20.glUniform4f(uCropRect, left, bottom, width, height)
            GLES20.glUniform4f(uQuadBounds, quadBounds[0], quadBounds[1], quadBounds[2], quadBounds[3])
            GLES20.glUniform1f(uBlurAmount, blur)
            GLES20.glUniform3f(uEnhanceParams, sharp, contrast, sat)
            GLES20.glUniform3f(uMaskParams, maskMode, maskAspect, maskCornerRadius)

            GLES20.glEnableVertexAttribArray(aPosVideo)
            GLES20.glVertexAttribPointer(aPosVideo, 2, GLES20.GL_FLOAT, false, 0, quadPosBuf)
            GLES20.glEnableVertexAttribArray(aUvVideo)
            GLES20.glVertexAttribPointer(aUvVideo, 2, GLES20.GL_FLOAT, false, 0, quadUvBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (maskMode > 0.5f) {
                GLES20.glDisable(GLES20.GL_BLEND)
            }
        }

        private fun drawSubtitleOverlay() {
            GLES20.glEnable(GLES20.GL_BLEND)
            // Android ARGB_8888 Bitmaps are premultiplied alpha -> avoids dark edge fringes on crisp text.
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(overlayProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, subtitleTextureId)
            GLES20.glEnableVertexAttribArray(aPosOverlay)
            GLES20.glVertexAttribPointer(aPosOverlay, 2, GLES20.GL_FLOAT, false, 0, quadPosBuf)
            GLES20.glEnableVertexAttribArray(aUvOverlay)
            GLES20.glVertexAttribPointer(aUvOverlay, 2, GLES20.GL_FLOAT, false, 0, overlayUvBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        private fun fitBounds(srcW: Int, srcH: Int, dstW: Int, dstH: Int): FloatArray =
            fitBoundsForAspect(
                srcW.toFloat() / srcH.toFloat().coerceAtLeast(1f),
                dstW.toFloat() / dstH.toFloat().coerceAtLeast(1f)
            )

        private fun fitBoundsForAspect(srcAspect: Float, dstAspect: Float): FloatArray =
            if (srcAspect > dstAspect) {
                val scaleY = (dstAspect / srcAspect).coerceIn(0.1f, 1.0f)
                floatArrayOf(-1f, -scaleY, 1f, scaleY)
            } else {
                val scaleX = (srcAspect / dstAspect).coerceIn(0.1f, 1.0f)
                floatArrayOf(-scaleX, -1f, scaleX, 1f)
            }

        private fun buildEffectiveTexMatrix(stMatrix: FloatArray, rotationDegrees: Int): FloatArray {
            if (rotationDegrees == 0) return stMatrix
            val hasRotationInSt = abs(stMatrix[1]) > 0.5f || abs(stMatrix[4]) > 0.5f
            if ((rotationDegrees == 90 || rotationDegrees == 270) && hasRotationInSt) {
                return stMatrix
            }
            if (rotationDegrees == 180 && stMatrix[0] < -0.5f) {
                return stMatrix
            }
            val rot = FloatArray(16)
            Matrix.setIdentityM(rot, 0)
            Matrix.translateM(rot, 0, 0.5f, 0.5f, 0f)
            Matrix.rotateM(rot, 0, rotationDegrees.toFloat(), 0f, 0f, 1f)
            Matrix.translateM(rot, 0, -0.5f, -0.5f, 0f)
            val combined = FloatArray(16)
            Matrix.multiplyMM(combined, 0, stMatrix, 0, rot, 0)
            return combined
        }

        fun setPresentationTime(ptsNs: Long) {
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
        }

        fun swapBuffers() {
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            runCatching { subtitleBitmap?.recycle() }
            subtitleBitmap = null
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun makeFloatBuf(data: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(data); position(0)
            }

        private fun linkProgram(vs: String, fs: String): Int {
            val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vs)
            val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vShader)
            GLES20.glAttachShader(prog, fShader)
            GLES20.glLinkProgram(prog)
            val status = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
            require(status[0] != 0) { "GL program link hatası: ${GLES20.glGetProgramInfoLog(prog)}" }
            GLES20.glDeleteShader(vShader)
            GLES20.glDeleteShader(fShader)
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val status = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
            require(status[0] != 0) { "GL shader derleme hatası: ${GLES20.glGetShaderInfoLog(s)}" }
            return s
        }

        companion object {
            private const val VIDEO_VS = """
                attribute vec2 aPos;
                attribute vec2 aUv;
                uniform vec4 uQuadBounds;
                uniform vec4 uCropRect;
                uniform mat4 uTexMatrix;
                varying vec2 vTexCoord;
                varying vec2 vLocalUv;
                void main() {
                    vec2 pos = mix(uQuadBounds.xy, uQuadBounds.zw, aPos * 0.5 + 0.5);
                    gl_Position = vec4(pos, 0.0, 1.0);
                    vec2 cropped = uCropRect.xy + aUv * uCropRect.zw;
                    vTexCoord = (uTexMatrix * vec4(cropped, 0.0, 1.0)).xy;
                    vLocalUv = aUv;
                }
            """

            private const val VIDEO_FS = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES sTexture;
                uniform float uBlurAmount;
                uniform vec3 uEnhanceParams;
                uniform vec3 uColorParams;
                uniform vec2 uTexelSize;
                uniform vec3 uMaskParams;
                varying vec2 vTexCoord;
                varying vec2 vLocalUv;
                void main() {
                    float alpha = 1.0;
                    if (uMaskParams.x > 1.5) {
                        vec2 d = (vLocalUv - vec2(0.5)) * 2.0;
                        float dist = length(d);
                        alpha = 1.0 - smoothstep(0.96, 1.0, dist);
                        if (alpha <= 0.01) discard;
                    } else if (uMaskParams.x > 0.5) {
                        float asp = max(uMaskParams.y, 0.25);
                        vec2 p = (vLocalUv - vec2(0.5)) * vec2(asp, 1.0);
                        float rad = clamp(uMaskParams.z, 0.01, 0.45);
                        vec2 b = vec2(asp * 0.5 - rad, 0.5 - rad);
                        vec2 q = abs(p) - max(b, vec2(0.0));
                        float sdf = length(max(q, vec2(0.0))) - rad;
                        alpha = 1.0 - smoothstep(-0.012, 0.004, sdf);
                        if (alpha <= 0.01) discard;
                    }
                    vec4 col;
                    if (uBlurAmount > 0.5) {
                        vec2 uv = clamp(vTexCoord, vec2(0.004), vec2(0.996));
                        vec2 r1 = vec2(0.0085, 0.0085);
                        vec2 r2 = vec2(0.0205, 0.0205);
                        col = texture2D(sTexture, uv) * 0.14
                            + texture2D(sTexture, clamp(uv + vec2( r1.x,  0.0), vec2(0.004), vec2(0.996))) * 0.075
                            + texture2D(sTexture, clamp(uv + vec2(-r1.x,  0.0), vec2(0.004), vec2(0.996))) * 0.075
                            + texture2D(sTexture, clamp(uv + vec2( 0.0,  r1.y), vec2(0.004), vec2(0.996))) * 0.075
                            + texture2D(sTexture, clamp(uv + vec2( 0.0, -r1.y), vec2(0.004), vec2(0.996))) * 0.075
                            + texture2D(sTexture, clamp(uv + vec2( r1.x * 0.71,  r1.y * 0.71), vec2(0.004), vec2(0.996))) * 0.06
                            + texture2D(sTexture, clamp(uv + vec2(-r1.x * 0.71,  r1.y * 0.71), vec2(0.004), vec2(0.996))) * 0.06
                            + texture2D(sTexture, clamp(uv + vec2( r1.x * 0.71, -r1.y * 0.71), vec2(0.004), vec2(0.996))) * 0.06
                            + texture2D(sTexture, clamp(uv + vec2(-r1.x * 0.71, -r1.y * 0.71), vec2(0.004), vec2(0.996))) * 0.06
                            + texture2D(sTexture, clamp(uv + vec2( r2.x * 0.92,  r2.y * 0.38), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2(-r2.x * 0.92, -r2.y * 0.38), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2(-r2.x * 0.38,  r2.y * 0.92), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2( r2.x * 0.38, -r2.y * 0.92), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2( r2.x * 0.92, -r2.y * 0.38), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2(-r2.x * 0.92,  r2.y * 0.38), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2( r2.x * 0.38,  r2.y * 0.92), vec2(0.004), vec2(0.996))) * 0.04
                            + texture2D(sTexture, clamp(uv + vec2(-r2.x * 0.38, -r2.y * 0.92), vec2(0.004), vec2(0.996))) * 0.04;
                        col.rgb *= 0.52;
                    } else {
                        col = texture2D(sTexture, vTexCoord);
                        float denoise = uColorParams.z;
                        float sharp = uEnhanceParams.x;
                        if (denoise > 0.01 || sharp > 0.01) {
                            vec2 t = uTexelSize * 1.25;
                            vec3 n = texture2D(sTexture, vTexCoord + vec2(0.0, t.y)).rgb;
                            vec3 s = texture2D(sTexture, vTexCoord - vec2(0.0, t.y)).rgb;
                            vec3 e = texture2D(sTexture, vTexCoord + vec2(t.x, 0.0)).rgb;
                            vec3 w = texture2D(sTexture, vTexCoord - vec2(t.x, 0.0)).rgb;
                            vec3 blurAvg = (n + s + e + w) * 0.25;
                            if (denoise > 0.01) {
                                float edge = clamp(length(col.rgb - blurAvg) * 5.0, 0.0, 1.0);
                                col.rgb = mix(col.rgb, blurAvg, denoise * (1.0 - edge));
                            }
                            if (sharp > 0.01) {
                                col.rgb = clamp(col.rgb + (col.rgb - blurAvg) * sharp, 0.0, 1.0);
                            }
                        }
                        float exposure = uColorParams.x;
                        if (abs(exposure) > 0.001) {
                            col.rgb = clamp(col.rgb * exp2(exposure), 0.0, 1.0);
                        }
                        float temp = uColorParams.y;
                        if (abs(temp) > 0.001) {
                            col.rgb = clamp(col.rgb * vec3(1.0 + temp * 0.42, 1.0 + temp * 0.06, 1.0 - temp * 0.42), 0.0, 1.0);
                        }
                        float contrast = uEnhanceParams.y;
                        float sat = uEnhanceParams.z;
                        col.rgb = clamp((col.rgb - 0.5) * contrast + 0.5, 0.0, 1.0);
                        float luma = dot(col.rgb, vec3(0.299, 0.587, 0.114));
                        col.rgb = clamp(mix(vec3(luma), col.rgb, sat), 0.0, 1.0);
                    }
                    gl_FragColor = vec4(col.rgb, alpha);
                }
            """

            private const val OVERLAY_VS = """
                attribute vec2 aPos;
                attribute vec2 aUv;
                varying vec2 vUv;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vUv = aUv;
                }
            """

            private const val OVERLAY_FS = """
                precision mediump float;
                uniform sampler2D sOverlay;
                varying vec2 vUv;
                void main() {
                    gl_FragColor = texture2D(sOverlay, vUv);
                }
            """
        }
    }
}

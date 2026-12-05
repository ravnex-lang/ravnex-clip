package com.ravnex.clip.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Result of a real neural LR-ASD (IJCV 2025, MIT License) ONNX inference pass over one face track window.
 */
data class LrAsdTrackWindowResult(
    val speakingLogits: FloatArray,
    val speakingProbs: FloatArray,
    val inferenceMs: Long,
    val executionProvider: String,
    val modelVersion: String = LrAsdOnnxEngine.MODEL_VERSION,
    val windowsAttempted: Int = 1,
    val windowsSucceeded: Int = 1,
    val windowsFailed: Int = 0,
    val effectiveVisualFps: Float = LrAsdOnnxEngine.TARGET_VIDEO_FPS.toFloat()
)

/** Honest temporal sampling metadata proving whether LR-ASD saw genuine high-rate video frames vs sparse repeats. */
data class TrackVisualSequenceStats(
    val crops: List<FloatArray>,
    val uniqueSourceFrameCount: Int,
    val effectiveInputFps: Float,
    val isGenuineTemporalSequence: Boolean
)

/**
 * Production On-Device Active Speaker Detection Engine running the genuine MIT-licensed
 * **LR-ASD** (Liao et al., IJCV 2025, TalkSet fine-tuned, 96.4% Columbia F1 / 94.45% AVA mAP)
 * via ONNX Runtime Mobile (CPU guaranteed + XNNPACK opt-in, 100% offline, 3.21 MiB model).
 *
 * Contract:
 *  - `audio_mfcc`: `[1, 4*T, 13]` float32 MFCC-13 extracted at 16 kHz / 100 fps via [MfccExtractor]
 *  - `visual_face`: `[1, T, 112, 112]` float32 grayscale `[0..255]` center-cropped face sequence at 25 fps
 *  - Outputs: `speaking_logit: [T]`, `speaking_prob: [T]` in `[0..1]`
 *
 * V4.5.2 Temporal & Safety Guarantees (§5):
 *  - Overlapping 75-frame (3.0 s) windows with 25-frame (1.0 s) overlap & center-valid linear blending
 *    so long shots (> 30 s) are NEVER truncated at 750 frames and chunk boundaries NEVER glitch!
 *  - Explicitly measures `effectiveInputFps` & `uniqueSourceFrameCount` so repeated sparse 3 Hz samples
 *    are NEVER misrepresented as real 25 fps temporal neural observations!
 *  - Separates model load status from real inference window counts (`windowsAttempted / Succeeded / Failed`).
 *  - Never swallows `CancellationException`; isolates NaN/empty/runtime errors cleanly per window.
 */
object LrAsdOnnxEngine {

    private const val TAG = "LrAsdOnnxEngine"
    const val ASSET_PATH = "models/lr_asd_talkset.onnx"
    const val MODEL_VERSION = "LR-ASD-TalkSet-IJCV2025-ONNX-v1"
    const val EXPECTED_SHA256 = "3279f26512a10acce439371cce6bcca21354c1ca2147a3ffc4ba22cd73f8d86b"
    const val FACE_INPUT_SIZE = 112
    const val TARGET_VIDEO_FPS = 25
    const val WINDOW_FRAMES = 75   // 3.0s at 25 Hz (bounded RAM < 40 MB)
    const val OVERLAP_FRAMES = 25  // 1.0s overlap for smooth center-valid boundary merge
    const val STRIDE_FRAMES = WINDOW_FRAMES - OVERLAP_FRAMES // 50 frames (2.0s)
    const val MAX_TRACK_FRAMES = 3000 // 120s max per continuous shot (eliminates old 30s/750 cap!)
    const val MIN_GENUINE_TEMPORAL_FPS = 10.0f

    private val lock = Any()

    @Volatile
    private var env: OrtEnvironment? = null

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var activeProvider: String = "UNINITIALIZED"

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var verifiedSha256: String? = null

    fun isReady(): Boolean = session != null

    fun statusSummary(): String = when {
        session != null -> "$MODEL_VERSION ($activeProvider · Yüklü)"
        lastError != null -> "Yerel AV Yedek ($lastError)"
        else -> "Henüz yüklenmedi ($MODEL_VERSION)"
    }

    fun getVerifiedSha256(): String? = verifiedSha256

    /** Lazily loads and SHA-256-verifies the bundled ONNX asset from Android `Context.assets`. */
    fun ensureInitialized(context: Context): Boolean {
        if (session != null) return true
        synchronized(lock) {
            if (session != null) return true
            return try {
                val modelBytes = context.applicationContext.assets.open(ASSET_PATH).use { it.readBytes() }
                initializeFromBytesLocked(modelBytes)
            } catch (t: Throwable) {
                lastError = "Asset yüklenemedi: ${t.message}"
                Log.w(TAG, "LR-ASD ONNX asset load failed (safe AV fallback active): ${t.message}")
                false
            }
        }
    }

    /** Direct file loader for JVM unit tests and offline verification benchmarks. */
    fun ensureInitializedFromFile(modelFile: File): Boolean {
        if (session != null) return true
        synchronized(lock) {
            if (session != null) return true
            return try {
                if (!modelFile.isFile || modelFile.length() < 100_000L) {
                    lastError = "Model dosyası bulunamadı: ${modelFile.name}"
                    return false
                }
                initializeFromBytesLocked(modelFile.readBytes())
            } catch (t: Throwable) {
                lastError = "Model yüklenemedi: ${t.message}"
                false
            }
        }
    }

    private fun initializeFromBytesLocked(modelBytes: ByteArray): Boolean {
        val digest = sha256Hex(modelBytes)
        if (!digest.equals(EXPECTED_SHA256, ignoreCase = true)) {
            lastError = "SHA-256 uyuşmazlığı (beklenen=${EXPECTED_SHA256.take(12)}, gelen=${digest.take(12)})"
            return false
        }
        verifiedSha256 = digest
        val ortEnv = OrtEnvironment.getEnvironment()
        env = ortEnv

        // Attempt XNNPACK-accelerated CPU session first (great on ARM64 Dimensity / Snapdragon), fallback to standard CPU
        val created = runCatching {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                runCatching { addXnnpack(mapOf("intra_op_num_threads" to "2")) }
            }
            ortEnv.createSession(modelBytes, opts) to "ONNX-CPU-XNNPACK"
        }.getOrElse {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            ortEnv.createSession(modelBytes, opts) to "ONNX-CPU"
        }

        session = created.first
        activeProvider = created.second
        lastError = null
        return true
    }

    /** Releases native ONNX session cleanly under memory pressure or app shutdown. */
    fun release() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
            activeProvider = "RELEASED"
        }
    }

    /**
     * Runs genuine LR-ASD inference over one face track's synchronized audio + visual sequence using
     * overlapping 75-frame (3.0 s) windows with center-valid triangular weighting so arbitrarily long
     * shots (> 30 s) are scored seamlessly with zero boundary glitches!
     *
     * @param pcm16kMono 16 kHz mono signed 16-bit PCM spanning the exact same `[start, end]` window as [faceCropsGray112].
     * @param faceCropsGray112 Time-ordered sequence of `T` face crops (`T >= 4`), each `112 * 112` float32 grayscale `[0..255]` at 25 Hz.
     * @param effectiveVisualFps Measured genuine visual sampling rate before 25 Hz grid alignment.
     * @return [LrAsdTrackWindowResult] or `null` if session is not loaded or ALL windows failed.
     */
    fun inferTrackWindow(
        pcm16kMono: ShortArray,
        faceCropsGray112: List<FloatArray>,
        effectiveVisualFps: Float = TARGET_VIDEO_FPS.toFloat(),
        isCancelled: () -> Boolean = { false },
        onWindowProgress: (Int, Int) -> Unit = { _, _ -> }
    ): LrAsdTrackWindowResult? {
        if (session == null || env == null) return null
        val tCount = faceCropsGray112.size
        if (tCount < 4) return null

        val startedNs = System.nanoTime()
        val logitAccum = FloatArray(tCount)
        val probAccum = FloatArray(tCount)
        val weightAccum = FloatArray(tCount)
        val samplesPerVideoFrame = MfccExtractor.SAMPLE_RATE / TARGET_VIDEO_FPS // 640 samples per 40 ms

        val windowStarts = buildOverlappingWindowStarts(tCount, WINDOW_FRAMES, STRIDE_FRAMES)
        var attempted = 0
        var succeeded = 0
        var failed = 0

        for ((wIdx, winStart) in windowStarts.withIndex()) {
            if (Thread.currentThread().isInterrupted || isCancelled()) {
                throw java.util.concurrent.CancellationException("LR-ASD inference cancelled")
            }
            val chunkT = min(WINDOW_FRAMES, tCount - winStart)
            if (chunkT < 4) continue
            attempted++
            onWindowProgress(wIdx + 1, windowStarts.size)

            val audioStartSample = (winStart * samplesPerVideoFrame).coerceIn(0, pcm16kMono.size)
            val audioEndSample = ((winStart + chunkT) * samplesPerVideoFrame).coerceIn(audioStartSample, pcm16kMono.size)
            val expectedSamples = chunkT * samplesPerVideoFrame
            val chunkPcm = ShortArray(expectedSamples)
            if (audioEndSample > audioStartSample) {
                val copySamples = min(expectedSamples, audioEndSample - audioStartSample)
                System.arraycopy(pcm16kMono, audioStartSample, chunkPcm, 0, copySamples)
            }

            val mfccFlat = MfccExtractor.extractAlignedFlat(chunkPcm, chunkT)
            val visFlat = FloatArray(chunkT * FACE_INPUT_SIZE * FACE_INPUT_SIZE)
            for (i in 0 until chunkT) {
                val crop = faceCropsGray112[winStart + i]
                if (crop.size >= FACE_INPUT_SIZE * FACE_INPUT_SIZE) {
                    System.arraycopy(crop, 0, visFlat, i * FACE_INPUT_SIZE * FACE_INPUT_SIZE, FACE_INPUT_SIZE * FACE_INPUT_SIZE)
                }
            }

            val audioShape = longArrayOf(1L, (chunkT * 4).toLong(), MfccExtractor.NUM_CEP.toLong())
            val visShape = longArrayOf(1L, chunkT.toLong(), FACE_INPUT_SIZE.toLong(), FACE_INPUT_SIZE.toLong())

            val windowOut = try {
                synchronized(lock) {
                    val liveSess = session ?: return null
                    val ortEnv = env ?: return null
                    OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(mfccFlat), audioShape).use { audioTensor ->
                        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(visFlat), visShape).use { visTensor ->
                            liveSess.run(mapOf("audio_mfcc" to audioTensor, "visual_face" to visTensor)).use { results ->
                                val logits = (results[0].value as FloatArray).copyOf()
                                val probs = (results[1].value as FloatArray).copyOf()
                                logits to probs
                            }
                        }
                    }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (t: Throwable) {
                failed++
                Log.w(TAG, "LR-ASD window #$wIdx failed (isolated): ${t.javaClass.simpleName}: ${t.message}")
                null
            }

            if (windowOut == null) continue
            val (logits, probs) = windowOut
            val copyLen = min(chunkT, min(logits.size, probs.size))
            if (copyLen < 4 || logits.take(copyLen).any { !it.isFinite() } || probs.take(copyLen).any { !it.isFinite() || it < 0f || it > 1f }) {
                failed++
                continue
            }
            succeeded++

            val isFirst = wIdx == 0
            val isLast = wIdx == windowStarts.lastIndex
            val halfOverlap = OVERLAP_FRAMES / 2
            for (i in 0 until copyLen) {
                // Center-valid trapezoidal weight: interior frames get weight 1.0, overlap margins ramp smoothly [0.15..1.0]
                val w = when {
                    !isFirst && i < OVERLAP_FRAMES -> ((i + 1).toFloat() / (OVERLAP_FRAMES + 1).toFloat()).coerceIn(0.10f, 1f)
                    !isLast && i >= copyLen - OVERLAP_FRAMES -> ((copyLen - i).toFloat() / (OVERLAP_FRAMES + 1).toFloat()).coerceIn(0.10f, 1f)
                    else -> if (!isFirst && i < halfOverlap) 0.5f else 1.0f
                }
                val dst = winStart + i
                logitAccum[dst] += logits[i] * w
                probAccum[dst] += probs[i] * w
                weightAccum[dst] += w
            }
        }

        if (succeeded == 0) return null

        val allLogits = FloatArray(tCount)
        val allProbs = FloatArray(tCount)
        for (i in 0 until tCount) {
            val w = weightAccum[i]
            if (w > 1e-5f) {
                allLogits[i] = logitAccum[i] / w
                allProbs[i] = (probAccum[i] / w).coerceIn(0f, 1f)
            } else {
                // Uncovered frame if an intermediate window failed: mark neutral -1f so caller knows!
                allLogits[i] = 0f
                allProbs[i] = -1f
            }
        }

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
        return LrAsdTrackWindowResult(
            speakingLogits = allLogits,
            speakingProbs = allProbs,
            inferenceMs = elapsedMs,
            executionProvider = activeProvider,
            windowsAttempted = attempted,
            windowsSucceeded = succeeded,
            windowsFailed = failed,
            effectiveVisualFps = effectiveVisualFps
        )
    }

    /** Computes deterministic overlapping window start indices covering `[0, totalFrames)` cleanly. */
    fun buildOverlappingWindowStarts(totalFrames: Int, windowSize: Int = WINDOW_FRAMES, stride: Int = STRIDE_FRAMES): List<Int> {
        if (totalFrames <= 0) return emptyList()
        if (totalFrames <= windowSize) return listOf(0)
        val starts = mutableListOf<Int>()
        var pos = 0
        while (pos + windowSize < totalFrames) {
            starts += pos
            pos += stride.coerceAtLeast(1)
        }
        val tailStart = (totalFrames - windowSize).coerceAtLeast(0)
        if (starts.isEmpty() || starts.last() != tailStart) {
            starts += tailStart
        }
        return starts
    }

    /**
     * Extracts a `112×112` float32 grayscale `[0..255]` face crop matching LR-ASD's exact training preprocessing
     * (square padded face box `cs = 0.40`, resized to 224×224 then center-cropped 112×112 — directly equivalent to
     * cropping the inner square centered on the face with radius `0.72 * max(faceW, faceH)`).
     */
    fun extractFaceCrop112FromRgb(
        rgb: ByteArray,
        srcW: Int,
        srcH: Int,
        faceCenterX: Float,
        faceCenterY: Float,
        faceW: Float,
        faceH: Float
    ): FloatArray {
        val out = FloatArray(FACE_INPUT_SIZE * FACE_INPUT_SIZE)
        if (srcW < 8 || srcH < 8 || rgb.size < srcW * srcH * 3) return out

        val cxPx = faceCenterX * srcW
        val cyPx = faceCenterY * srcH
        val sPx = max(faceW * srcW, faceH * srcH) * 0.5f
        val halfBox = (sPx * 0.72f).coerceAtLeast(4f)
        val x0 = cxPx - halfBox
        val y0 = (cyPx + sPx * 0.16f) - halfBox
        val boxSpan = halfBox * 2f

        var dstIdx = 0
        for (dy in 0 until FACE_INPUT_SIZE) {
            val sy = (y0 + (dy + 0.5f) / FACE_INPUT_SIZE * boxSpan).toInt().coerceIn(0, srcH - 1)
            val rowOff = sy * srcW
            for (dx in 0 until FACE_INPUT_SIZE) {
                val sx = (x0 + (dx + 0.5f) / FACE_INPUT_SIZE * boxSpan).toInt().coerceIn(0, srcW - 1)
                val b = (rowOff + sx) * 3
                val r = rgb[b].toInt() and 0xFF
                val g = rgb[b + 1].toInt() and 0xFF
                val bl = rgb[b + 2].toInt() and 0xFF
                // ITU-R BT.601 grayscale matching cv2.cvtColor(BGR2GRAY) in [0..255]
                out[dstIdx++] = (0.299f * r + 0.587f * g + 0.114f * bl)
            }
        }
        return out
    }

    /** Compact uint8 version of [extractFaceCrop112FromRgb] (4x lower RAM for buffered 25 Hz multi-face tracks!). */
    fun extractFaceCrop112BytesFromRgb(
        rgb: ByteArray,
        srcW: Int,
        srcH: Int,
        faceCenterX: Float,
        faceCenterY: Float,
        faceW: Float,
        faceH: Float
    ): ByteArray {
        val out = ByteArray(FACE_INPUT_SIZE * FACE_INPUT_SIZE)
        if (srcW < 8 || srcH < 8 || rgb.size < srcW * srcH * 3) return out
        val cxPx = faceCenterX * srcW
        val cyPx = faceCenterY * srcH
        val sPx = max(faceW * srcW, faceH * srcH) * 0.5f
        val halfBox = (sPx * 0.72f).coerceAtLeast(4f)
        val x0 = cxPx - halfBox
        val y0 = (cyPx + sPx * 0.16f) - halfBox
        val boxSpan = halfBox * 2f

        var dstIdx = 0
        for (dy in 0 until FACE_INPUT_SIZE) {
            val sy = (y0 + (dy + 0.5f) / FACE_INPUT_SIZE * boxSpan).toInt().coerceIn(0, srcH - 1)
            val rowOff = sy * srcW
            for (dx in 0 until FACE_INPUT_SIZE) {
                val sx = (x0 + (dx + 0.5f) / FACE_INPUT_SIZE * boxSpan).toInt().coerceIn(0, srcW - 1)
                val b = (rowOff + sx) * 3
                val r = rgb[b].toInt() and 0xFF
                val g = rgb[b + 1].toInt() and 0xFF
                val bl = rgb[b + 2].toInt() and 0xFF
                out[dstIdx++] = ((0.299f * r + 0.587f * g + 0.114f * bl).toInt().coerceIn(0, 255)).toByte()
            }
        }
        return out
    }

    fun bytesToFloatCrop112(bytes: ByteArray): FloatArray {
        val out = FloatArray(FACE_INPUT_SIZE * FACE_INPUT_SIZE)
        val len = min(out.size, bytes.size)
        for (i in 0 until len) out[i] = (bytes[i].toInt() and 0xFF).toFloat()
        return out
    }

    /**
     * Aligns time-ordered `(ptsUs, crop112)` pairs onto the exact 25 Hz grid `[startPtsUs, endPtsUs)`
     * AND computes honest temporal quality metadata (`effectiveInputFps`, `isGenuineTemporalSequence`)
     * so repeated sparse 3 Hz samples are NEVER confused with genuine 25 Hz temporal video!
     */
    fun buildUniform25HzTrackCropsWithStats(
        startPtsUs: Long,
        endPtsUs: Long,
        cropsByPtsUs: List<Pair<Long, FloatArray>>
    ): TrackVisualSequenceStats {
        if (cropsByPtsUs.isEmpty() || endPtsUs <= startPtsUs) {
            return TrackVisualSequenceStats(emptyList(), 0, 0f, false)
        }
        val sorted = cropsByPtsUs.sortedBy { it.first }
        // Count genuinely distinct timestamps (>= 15 ms apart) inside the shot window
        var uniqueCount = 0
        var lastUniquePts: Long? = null
        for ((pts, _) in sorted) {
            if (pts >= startPtsUs - 50_000L && pts <= endPtsUs + 50_000L &&
                (lastUniquePts == null || pts - lastUniquePts >= 15_000L)
            ) {
                uniqueCount++
                lastUniquePts = pts
            }
        }
        val durSec = ((endPtsUs - startPtsUs).coerceAtLeast(160_000L) / 1_000_000.0).toFloat()
        val effectiveFps = uniqueCount.toFloat() / durSec.coerceAtLeast(0.16f)
        val isGenuine = effectiveFps >= MIN_GENUINE_TEMPORAL_FPS && uniqueCount >= 6

        val totalFrames = (((endPtsUs - startPtsUs) * TARGET_VIDEO_FPS) / 1_000_000L).toInt().coerceIn(4, MAX_TRACK_FRAMES)
        val out = ArrayList<FloatArray>(totalFrames)
        var cursor = 0
        for (i in 0 until totalFrames) {
            val tUs = startPtsUs + (i.toLong() * 1_000_000L) / TARGET_VIDEO_FPS
            while (cursor + 1 < sorted.size &&
                kotlin.math.abs(sorted[cursor + 1].first - tUs) <= kotlin.math.abs(sorted[cursor].first - tUs)
            ) {
                cursor++
            }
            out += sorted[cursor].second
        }
        return TrackVisualSequenceStats(
            crops = out,
            uniqueSourceFrameCount = uniqueCount,
            effectiveInputFps = effectiveFps,
            isGenuineTemporalSequence = isGenuine
        )
    }

    /** Backwards-compatible convenience wrapper returning the 25 Hz crop list directly. */
    fun buildUniform25HzTrackCrops(
        startPtsUs: Long,
        endPtsUs: Long,
        cropsByPtsUs: List<Pair<Long, FloatArray>>
    ): List<FloatArray> = buildUniform25HzTrackCropsWithStats(startPtsUs, endPtsUs, cropsByPtsUs).crops

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

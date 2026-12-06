package com.ravnex.clip.modelcenter

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt

data class SpeechActivitySegment(
    val startMs: Long,
    val endMs: Long,
    val avgRms: Float
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class VadExecutionResult(
    val segments: List<SpeechActivitySegment>,
    val backendTag: String,
    val usedOnnx: Boolean,
    val onnxFramesEvaluated: Int = 0,
    val meanSpeechProbability: Float = 0f,
    val fallbackNoteTr: String? = null
)

/**
 * Dual-Backend On-Device Voice Activity Detector (keyless local AI engine, A05 / §07):
 *  1. **REAL Silero VAD v5.1.2 ONNX Runtime** (`ai.onnxruntime.OrtSession`) when `silero_vad_v5.1.2.onnx`
 *     has been downloaded & SHA-256 verified in Model Center — evaluates 512-sample 16 kHz frames with
 *     64-sample continuity context + `[2, 1, 128]` recurrent state tensor (`input`, `state`, `sr`)!
 *  2. **Deterministic Zero-Dependency Energy + ZCR Fallback** (`0 MB`) when Silero ONNX is not downloaded
 *     or unavailable — NEVER fabricates ONNX usage!
 */
object OnDeviceAudioVad {

    private const val SAMPLE_RATE_HZ = 16_000
    private const val FRAME_MS = 30
    private const val FRAME_SAMPLES = SAMPLE_RATE_HZ * FRAME_MS / 1000 // 480 samples (energy fallback)
    private const val SILERO_WINDOW_SAMPLES = 512                      // 32 ms @ 16 kHz (Silero v5 exact window)
    private const val SILERO_CONTEXT_SAMPLES = 64                      // 4 ms left context required by Silero v5

    const val BACKEND_SILERO_ONNX = "Silero-VAD-v5-ONNX"
    const val BACKEND_ENERGY_FALLBACK = "Deterministic-Energy-VAD"

    /**
     * Runs real Silero VAD v5 ONNX inference when [sileroModelFile] exists and loads cleanly,
     * falling back transparently to deterministic energy+ZCR VAD with honest [VadExecutionResult.backendTag].
     */
    fun detectSpeechSegmentsWithEngine(
        pcm16kMono: ShortArray,
        sileroModelFile: File? = null,
        minSpeechMs: Long = 240L,
        mergeSilenceGapMs: Long = 320L,
        speechProbThreshold: Float = 0.45f
    ): VadExecutionResult {
        if (pcm16kMono.size < FRAME_SAMPLES) {
            return VadExecutionResult(emptyList(), BACKEND_ENERGY_FALLBACK, usedOnnx = false)
        }
        if (sileroModelFile != null && sileroModelFile.isFile && sileroModelFile.length() > 16_384L) {
            val onnxOutcome = runCatching {
                runSileroVadOnnx(
                    pcm16kMono = pcm16kMono,
                    modelFile = sileroModelFile,
                    minSpeechMs = minSpeechMs,
                    mergeSilenceGapMs = mergeSilenceGapMs,
                    threshold = speechProbThreshold
                )
            }
            if (onnxOutcome.isSuccess) {
                return onnxOutcome.getOrThrow()
            }
            val fallbackSegs = detectSpeechSegmentsEnergy(pcm16kMono, minSpeechMs, mergeSilenceGapMs)
            return VadExecutionResult(
                segments = fallbackSegs,
                backendTag = BACKEND_ENERGY_FALLBACK,
                usedOnnx = false,
                fallbackNoteTr = "Silero ONNX çalıştırılamadı (${onnxOutcome.exceptionOrNull()?.javaClass?.simpleName}); enerji VAD yedeği kullanıldı."
            )
        }
        val segs = detectSpeechSegmentsEnergy(pcm16kMono, minSpeechMs, mergeSilenceGapMs)
        return VadExecutionResult(
            segments = segs,
            backendTag = BACKEND_ENERGY_FALLBACK,
            usedOnnx = false
        )
    }

    private fun runSileroVadOnnx(
        pcm16kMono: ShortArray,
        modelFile: File,
        minSpeechMs: Long,
        mergeSilenceGapMs: Long,
        threshold: Float
    ): VadExecutionResult {
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        env.createSession(modelFile.absolutePath, opts).use { session ->
            val inputNames = session.inputNames
            val usesV5State = "state" in inputNames
            val totalFrames = pcm16kMono.size / SILERO_WINDOW_SAMPLES
            if (totalFrames <= 0) {
                return VadExecutionResult(emptyList(), BACKEND_SILERO_ONNX, usedOnnx = true)
            }

            val probs = FloatArray(totalFrames)
            val rmsPerFrame = FloatArray(totalFrames)
            var stateArr = FloatArray(2 * 1 * 128) // Silero v5 state [2, 1, 128]
            var hArr = FloatArray(2 * 1 * 64)      // Silero v4 legacy fallback [2, 1, 64]
            var cArr = FloatArray(2 * 1 * 64)
            val contextBuf = FloatArray(SILERO_CONTEXT_SAMPLES)
            val inputBuf = FloatArray(if (usesV5State) SILERO_CONTEXT_SAMPLES + SILERO_WINDOW_SAMPLES else SILERO_WINDOW_SAMPLES)

            val srTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE_HZ.toLong())), longArrayOf(1))
            try {
                for (f in 0 until totalFrames) {
                    val base = f * SILERO_WINDOW_SAMPLES
                    var sumSq = 0.0
                    if (usesV5State) {
                        System.arraycopy(contextBuf, 0, inputBuf, 0, SILERO_CONTEXT_SAMPLES)
                        for (i in 0 until SILERO_WINDOW_SAMPLES) {
                            val v = (pcm16kMono[base + i] / 32768.0f).coerceIn(-1f, 1f)
                            inputBuf[SILERO_CONTEXT_SAMPLES + i] = v
                            sumSq += (v * v).toDouble()
                        }
                        System.arraycopy(inputBuf, inputBuf.size - SILERO_CONTEXT_SAMPLES, contextBuf, 0, SILERO_CONTEXT_SAMPLES)
                    } else {
                        for (i in 0 until SILERO_WINDOW_SAMPLES) {
                            val v = (pcm16kMono[base + i] / 32768.0f).coerceIn(-1f, 1f)
                            inputBuf[i] = v
                            sumSq += (v * v).toDouble()
                        }
                    }
                    rmsPerFrame[f] = sqrt(sumSq / SILERO_WINDOW_SAMPLES).toFloat()

                    val inTensor = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(inputBuf),
                        longArrayOf(1L, inputBuf.size.toLong())
                    )
                    if (usesV5State) {
                        val stateTensor = OnnxTensor.createTensor(
                            env,
                            FloatBuffer.wrap(stateArr),
                            longArrayOf(2L, 1L, 128L)
                        )
                        try {
                            val inputs = mapOf("input" to inTensor, "state" to stateTensor, "sr" to srTensor)
                            session.run(inputs).use { out ->
                                probs[f] = extractScalarProb(out[0].value)
                                if (out.size() > 1) {
                                    flattenFloatTensor(out[1].value, stateArr)
                                }
                            }
                        } finally {
                            inTensor.close()
                            stateTensor.close()
                        }
                    } else {
                        val hTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(hArr), longArrayOf(2L, 1L, 64L))
                        val cTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(cArr), longArrayOf(2L, 1L, 64L))
                        try {
                            val inputs = mapOf("input" to inTensor, "h" to hTensor, "c" to cTensor, "sr" to srTensor)
                            session.run(inputs).use { out ->
                                probs[f] = extractScalarProb(out[0].value)
                                if (out.size() > 1) flattenFloatTensor(out[1].value, hArr)
                                if (out.size() > 2) flattenFloatTensor(out[2].value, cArr)
                            }
                        } finally {
                            inTensor.close()
                            hTensor.close()
                            cTensor.close()
                        }
                    }
                }
            } finally {
                srTensor.close()
            }

            // Hysteresis thresholding (onset >= threshold, release < threshold * 0.65)
            val releaseThr = (threshold * 0.65f).coerceAtLeast(0.18f)
            val frameDurMs = (SILERO_WINDOW_SAMPLES * 1000.0 / SAMPLE_RATE_HZ) // 32.0 ms
            val rawSegments = mutableListOf<SpeechActivitySegment>()
            var inSpeech = false
            var segStartFrame = 0
            var rmsSum = 0f
            var rmsCnt = 0

            for (f in 0 until totalFrames) {
                val p = probs[f]
                val active = if (!inSpeech) p >= threshold else p >= releaseThr
                if (active) {
                    if (!inSpeech) {
                        inSpeech = true
                        segStartFrame = f
                        rmsSum = 0f
                        rmsCnt = 0
                    }
                    rmsSum += rmsPerFrame[f]
                    rmsCnt++
                } else if (inSpeech) {
                    val sMs = (segStartFrame * frameDurMs).toLong()
                    val eMs = (f * frameDurMs).toLong()
                    if (eMs > sMs) rawSegments += SpeechActivitySegment(sMs, eMs, rmsSum / rmsCnt.coerceAtLeast(1))
                    inSpeech = false
                }
            }
            if (inSpeech) {
                val sMs = (segStartFrame * frameDurMs).toLong()
                val eMs = (totalFrames * frameDurMs).toLong()
                if (eMs > sMs) rawSegments += SpeechActivitySegment(sMs, eMs, rmsSum / rmsCnt.coerceAtLeast(1))
            }

            val merged = mergeSegments(rawSegments, minSpeechMs, mergeSilenceGapMs)
            val meanProb = if (probs.isNotEmpty()) probs.average().toFloat() else 0f
            return VadExecutionResult(
                segments = merged,
                backendTag = BACKEND_SILERO_ONNX,
                usedOnnx = true,
                onnxFramesEvaluated = totalFrames,
                meanSpeechProbability = meanProb
            )
        }
    }

    private fun extractScalarProb(rawVal: Any?): Float = when (rawVal) {
        is FloatArray -> rawVal.firstOrNull() ?: 0f
        is Array<*> -> extractScalarProb(rawVal.firstOrNull())
        is Number -> rawVal.toFloat()
        else -> 0f
    }.coerceIn(0f, 1f)

    private fun flattenFloatTensor(rawVal: Any?, dest: FloatArray) {
        var idx = 0
        fun walk(v: Any?) {
            when (v) {
                is FloatArray -> {
                    val copy = minOf(v.size, dest.size - idx)
                    if (copy > 0) {
                        System.arraycopy(v, 0, dest, idx, copy)
                        idx += copy
                    }
                }
                is Array<*> -> v.forEach { walk(it) }
            }
        }
        walk(rawVal)
    }

    /** Backwards-compatible zero-dependency entry point (deterministic energy+ZCR VAD). */
    fun detectSpeechSegments(
        pcm16kMono: ShortArray,
        minSpeechMs: Long = 240L,
        mergeSilenceGapMs: Long = 320L
    ): List<SpeechActivitySegment> = detectSpeechSegmentsEnergy(pcm16kMono, minSpeechMs, mergeSilenceGapMs)

    private fun detectSpeechSegmentsEnergy(
        pcm16kMono: ShortArray,
        minSpeechMs: Long,
        mergeSilenceGapMs: Long
    ): List<SpeechActivitySegment> {
        if (pcm16kMono.size < FRAME_SAMPLES) return emptyList()
        val frameCount = pcm16kMono.size / FRAME_SAMPLES
        val rmsArr = FloatArray(frameCount)
        val zcrArr = FloatArray(frameCount)

        for (f in 0 until frameCount) {
            val base = f * FRAME_SAMPLES
            var sumSq = 0.0
            var zc = 0
            var prev = pcm16kMono[base].toInt()
            for (i in 0 until FRAME_SAMPLES) {
                val v = pcm16kMono[base + i].toInt()
                val norm = v / 32768.0
                sumSq += norm * norm
                if ((v >= 0 && prev < 0) || (v < 0 && prev >= 0)) zc++
                prev = v
            }
            rmsArr[f] = sqrt(sumSq / FRAME_SAMPLES).toFloat()
            zcrArr[f] = zc.toFloat() / FRAME_SAMPLES
        }

        val sortedRms = rmsArr.sorted()
        val noiseFloor = sortedRms[(sortedRms.size * 0.20f).toInt().coerceIn(0, sortedRms.lastIndex)]
        val speechThreshold = maxOf(0.015f, noiseFloor * 2.8f)

        val activeFrames = BooleanArray(frameCount)
        for (f in 0 until frameCount) {
            val energyOk = rmsArr[f] >= speechThreshold
            val zcrSpeechLike = zcrArr[f] in 0.008f..0.42f
            activeFrames[f] = energyOk && zcrSpeechLike
        }

        val rawSegments = mutableListOf<SpeechActivitySegment>()
        var inSpeech = false
        var segStartFrame = 0
        var rmsSum = 0f
        var rmsCnt = 0

        for (f in 0 until frameCount) {
            if (activeFrames[f]) {
                if (!inSpeech) {
                    inSpeech = true
                    segStartFrame = f
                    rmsSum = 0f
                    rmsCnt = 0
                }
                rmsSum += rmsArr[f]
                rmsCnt++
            } else if (inSpeech) {
                val startMs = segStartFrame.toLong() * FRAME_MS
                val endMs = f.toLong() * FRAME_MS
                if (endMs - startMs >= FRAME_MS) {
                    rawSegments += SpeechActivitySegment(startMs, endMs, rmsSum / rmsCnt.coerceAtLeast(1))
                }
                inSpeech = false
            }
        }
        if (inSpeech) {
            val startMs = segStartFrame.toLong() * FRAME_MS
            val endMs = frameCount.toLong() * FRAME_MS
            rawSegments += SpeechActivitySegment(startMs, endMs, rmsSum / rmsCnt.coerceAtLeast(1))
        }
        return mergeSegments(rawSegments, minSpeechMs, mergeSilenceGapMs)
    }

    private fun mergeSegments(
        rawSegments: List<SpeechActivitySegment>,
        minSpeechMs: Long,
        mergeSilenceGapMs: Long
    ): List<SpeechActivitySegment> {
        if (rawSegments.isEmpty()) return emptyList()
        val merged = mutableListOf<SpeechActivitySegment>()
        var cur = rawSegments.first()
        for (i in 1 until rawSegments.size) {
            val next = rawSegments[i]
            if (next.startMs - cur.endMs <= mergeSilenceGapMs) {
                val totalDur = (cur.durationMs + next.durationMs).coerceAtLeast(1L)
                val weightedRms = (cur.avgRms * cur.durationMs + next.avgRms * next.durationMs) / totalDur
                cur = SpeechActivitySegment(cur.startMs, next.endMs, weightedRms)
            } else {
                if (cur.durationMs >= minSpeechMs) merged += cur
                cur = next
            }
        }
        if (cur.durationMs >= minSpeechMs) merged += cur
        return merged
    }

    /** Returns fraction `[0..1]` of the clip containing active human speech. */
    fun speechRatio(pcm16kMono: ShortArray, sileroModelFile: File? = null): Float {
        if (pcm16kMono.isEmpty()) return 0f
        val totalMs = (pcm16kMono.size.toLong() * 1000L) / SAMPLE_RATE_HZ
        if (totalMs <= 0L) return 0f
        val res = detectSpeechSegmentsWithEngine(pcm16kMono, sileroModelFile = sileroModelFile)
        val speechMs = res.segments.sumOf { it.durationMs }
        return (speechMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Pure JVM-testable merger that fuses neural Silero VAD speech segments onto an existing RMS envelope:
     * attenuates non-speech background music/noise bins (so subtitle onset alignment snaps tightly to
     * true human speech instead of intro music) and derives cleaner inter-speech pause timestamps!
     */
    fun refineAudioAnalysisWithVad(
        base: com.ravnex.clip.video.AudioAnalysisResult,
        vad: VadExecutionResult
    ): com.ravnex.clip.video.AudioAnalysisResult {
        if (!vad.usedOnnx || base.rmsEnvelope.isEmpty() || base.windowMs <= 0) return base
        val refinedRms = base.rmsEnvelope.copyOf()
        val speechMask = BooleanArray(refinedRms.size)
        for (seg in vad.segments) {
            val sBin = (seg.startMs / base.windowMs).toInt().coerceIn(0, refinedRms.lastIndex)
            val eBin = (seg.endMs / base.windowMs).toInt().coerceIn(sBin, refinedRms.lastIndex)
            for (b in sBin..eBin) speechMask[b] = true
        }
        // Only attenuate non-speech bins if Silero actually found speech (never wipe out quiet audio completely)
        if (vad.segments.isNotEmpty()) {
            for (i in refinedRms.indices) {
                if (!speechMask[i]) {
                    refinedRms[i] = (refinedRms[i] * 0.25f).coerceAtMost(0.14f)
                }
            }
        }
        val refinedPauses = mutableListOf<Long>()
        for (i in 0 until vad.segments.size - 1) {
            val gapStart = vad.segments[i].endMs
            val gapEnd = vad.segments[i + 1].startMs
            if (gapEnd - gapStart >= 180L) {
                refinedPauses += (gapStart + gapEnd) / 2L
            }
        }
        val finalPauses = if (refinedPauses.isNotEmpty()) refinedPauses else base.pauseTimestampsMs
        return base.copy(
            rmsEnvelope = refinedRms,
            pauseTimestampsMs = finalPauses,
            hasSpeechEnergy = base.hasSpeechEnergy || vad.segments.isNotEmpty(),
            vadBackend = vad.backendTag
        )
    }

    /**
     * Pipeline hook: when `silero_vad_v5.1.2.onnx` is installed in Model Center, runs bounded chunked
     * 16 kHz PCM Silero VAD inference (max 15 min per source to keep RAM/latency crisp on phone) and
     * refines [base] for sharper subtitle onset alignment & natural pause cuts.
     */
    fun refineAudioFromSourceIfInstalled(
        sourcePath: String,
        durationMs: Long,
        base: com.ravnex.clip.video.AudioAnalysisResult,
        sileroModelFile: File?
    ): com.ravnex.clip.video.AudioAnalysisResult {
        if (sileroModelFile == null || !sileroModelFile.isFile || sileroModelFile.length() < 16_384L) return base
        val boundedMs = durationMs.coerceIn(0L, 15L * 60_000L)
        if (boundedMs < 1000L) return base
        return runCatching {
            val chunkMs = 60_000L
            val allSegments = mutableListOf<SpeechActivitySegment>()
            var totalOnnxFrames = 0
            var probSum = 0.0
            var usedAnyOnnx = false
            var posMs = 0L
            while (posMs < boundedMs) {
                val endMs = (posMs + chunkMs).coerceAtMost(boundedMs)
                val pcm = com.ravnex.clip.video.AudioExtractor.decodeIntervalTo16kMonoPcm(
                    sourcePath = sourcePath,
                    startMs = posMs,
                    endMs = endMs,
                    maxDurationMs = chunkMs
                )
                if (pcm != null && pcm.size >= FRAME_SAMPLES) {
                    val res = detectSpeechSegmentsWithEngine(pcm, sileroModelFile = sileroModelFile)
                    if (res.usedOnnx) {
                        usedAnyOnnx = true
                        totalOnnxFrames += res.onnxFramesEvaluated
                        probSum += res.meanSpeechProbability * res.onnxFramesEvaluated
                        allSegments += res.segments.map { s ->
                            s.copy(startMs = s.startMs + posMs, endMs = s.endMs + posMs)
                        }
                    }
                }
                posMs = endMs
            }
            if (!usedAnyOnnx) return@runCatching base
            val merged = mergeSegments(allSegments, minSpeechMs = 240L, mergeSilenceGapMs = 320L)
            refineAudioAnalysisWithVad(
                base = base,
                vad = VadExecutionResult(
                    segments = merged,
                    backendTag = BACKEND_SILERO_ONNX,
                    usedOnnx = true,
                    onnxFramesEvaluated = totalOnnxFrames,
                    meanSpeechProbability = if (totalOnnxFrames > 0) (probSum / totalOnnxFrames).toFloat() else 0f
                )
            )
        }.getOrDefault(base)
    }
}

package com.ravnex.clip.modelcenter

import kotlin.math.abs
import kotlin.math.sqrt

data class SpeechActivitySegment(
    val startMs: Long,
    val endMs: Long,
    val avgRms: Float
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Pure-Kotlin zero-dependency On-Device Voice Activity Detector (keyless local AI engine, §07).
 * Uses 30 ms framed RMS energy + adaptive noise floor + zero-crossing speech-band discrimination
 * to separate active human speech segments from silence/dead air 100% offline.
 */
object OnDeviceAudioVad {

    private const val SAMPLE_RATE_HZ = 16_000
    private const val FRAME_MS = 30
    private const val FRAME_SAMPLES = SAMPLE_RATE_HZ * FRAME_MS / 1000 // 480 samples

    fun detectSpeechSegments(
        pcm16kMono: ShortArray,
        minSpeechMs: Long = 240L,
        mergeSilenceGapMs: Long = 320L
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

        // Adaptive noise floor from the quietest 20% of frames
        val sortedRms = rmsArr.sorted()
        val noiseFloor = sortedRms[(sortedRms.size * 0.20f).toInt().coerceIn(0, sortedRms.lastIndex)]
        val speechThreshold = maxOf(0.015f, noiseFloor * 2.8f)

        val activeFrames = BooleanArray(frameCount)
        for (f in 0 until frameCount) {
            // Human speech has meaningful energy above floor and moderate zero-crossing rate (0.01..0.38)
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

        if (rawSegments.isEmpty()) return emptyList()

        // Merge short intra-sentence pauses & filter micro-clicks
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
    fun speechRatio(pcm16kMono: ShortArray): Float {
        if (pcm16kMono.isEmpty()) return 0f
        val totalMs = (pcm16kMono.size.toLong() * 1000L) / SAMPLE_RATE_HZ
        if (totalMs <= 0L) return 0f
        val speechMs = detectSpeechSegments(pcm16kMono).sumOf { it.durationMs }
        return (speechMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    }
}

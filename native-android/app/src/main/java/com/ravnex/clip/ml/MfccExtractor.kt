package com.ravnex.clip.ml

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin 16 kHz PCM -> 13-dim MFCC extractor matching `python_speech_features.mfcc`
 * (`winlen=0.025, winstep=0.010, numcep=13, nfilt=26, nfft=512, preemph=0.97, ceplifter=22, appendEnergy=True`)
 * required by the MIT-licensed LR-ASD (IJCV 2025) ONNX active speaker model.
 *
 * Output rate: 100 MFCC frames per second (4 MFCC frames per 25 fps video frame).
 * Input PCM samples are expected in signed 16-bit integer scale (`ShortArray` or `[-32768, 32767]`),
 * matching `scipy.io.wavfile.read` used during LR-ASD training & evaluation.
 */
object MfccExtractor {

    const val SAMPLE_RATE = 16_000
    const val FRAME_LEN = 400          // 0.025s * 16000
    const val FRAME_STEP = 160         // 0.010s * 16000 (100 fps)
    const val N_FFT = 512
    const val N_BINS = N_FFT / 2 + 1   // 257
    const val N_FILT = 26
    const val NUM_CEP = 13
    private const val PREEMPH = 0.97
    private const val CEPLIFTER = 22.0
    private const val EPS = 2.220446049250313e-16

    // Precomputed Mel filterbank [N_FILT][N_BINS]
    private val melBank: Array<DoubleArray> by lazy { buildMelFilterbank() }

    // Precomputed orthogonal DCT-II matrix [NUM_CEP][N_FILT]
    private val dctMatrix: Array<DoubleArray> by lazy { buildOrthoDctMatrix() }

    // Precomputed cepstral lifter [NUM_CEP]
    private val lifterWeights: DoubleArray by lazy {
        DoubleArray(NUM_CEP) { n -> 1.0 + (CEPLIFTER / 2.0) * sin(PI * n / CEPLIFTER) }
    }

    // Precomputed twiddle factors for 512-point radix-2 FFT
    private val cosTable: DoubleArray by lazy { DoubleArray(N_FFT / 2) { k -> cos(-2.0 * PI * k / N_FFT) } }
    private val sinTable: DoubleArray by lazy { DoubleArray(N_FFT / 2) { k -> sin(-2.0 * PI * k / N_FFT) } }
    private val bitRevTable: IntArray by lazy {
        IntArray(N_FFT) { i ->
            var x = i
            var r = 0
            for (b in 0 until 9) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            r
        }
    }

    /**
     * Extracts `[numFrames][13]` float MFCC matrix from 16 kHz mono signed 16-bit PCM.
     * Also returns flattened row-major `FloatArray(numFrames * 13)` via [extractFlat].
     */
    fun extract(pcm16kMono: ShortArray): Array<FloatArray> {
        val slen = pcm16kMono.size
        if (slen == 0) return emptyArray()

        // 1. Preemphasis in int16 scale (matches scipy.io.wavfile.read + python_speech_features.preemphasis)
        val pre = DoubleArray(slen)
        pre[0] = pcm16kMono[0].toDouble()
        for (i in 1 until slen) {
            pre[i] = pcm16kMono[i].toDouble() - PREEMPH * pcm16kMono[i - 1].toDouble()
        }

        // 2. Framing (rectangular window, zero-padded tail)
        val numFrames = if (slen <= FRAME_LEN) 1 else 1 + ceil((slen - FRAME_LEN).toDouble() / FRAME_STEP).toInt()
        val out = Array(numFrames) { FloatArray(NUM_CEP) }

        val fftRe = DoubleArray(N_FFT)
        val fftIm = DoubleArray(N_FFT)
        val powSpec = DoubleArray(N_BINS)
        val logMel = DoubleArray(N_FILT)
        val fbank = melBank
        val dct = dctMatrix
        val lift = lifterWeights

        for (f in 0 until numFrames) {
            val start = f * FRAME_STEP
            for (i in 0 until N_FFT) {
                fftRe[i] = if (i < FRAME_LEN && start + i < slen) pre[start + i] else 0.0
                fftIm[i] = 0.0
            }

            fft512InPlace(fftRe, fftIm)

            var energy = 0.0
            for (k in 0 until N_BINS) {
                val p = (fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]) / N_FFT.toDouble()
                powSpec[k] = p
                energy += p
            }
            if (energy <= 0.0) energy = EPS

            for (j in 0 until N_FILT) {
                val filter = fbank[j]
                var acc = 0.0
                for (k in 0 until N_BINS) {
                    val w = filter[k]
                    if (w != 0.0) acc += powSpec[k] * w
                }
                logMel[j] = ln(if (acc <= 0.0) EPS else acc)
            }

            val row = out[f]
            for (c in 0 until NUM_CEP) {
                val dRow = dct[c]
                var sum = 0.0
                for (j in 0 until N_FILT) {
                    sum += logMel[j] * dRow[j]
                }
                row[c] = (sum * lift[c]).toFloat()
            }
            // appendEnergy = True replaces c0 with log(frameEnergy)
            row[0] = ln(energy).toFloat()
        }
        return out
    }

    /**
     * Extracts exact `[4 * targetVideoFrames, 13]` flat float tensor for LR-ASD audio input.
     * Pads with last frame or zeros cleanly when clip tail is slightly shorter.
     */
    fun extractAlignedFlat(pcm16kMono: ShortArray, targetVideoFrames: Int): FloatArray {
        val targetMfccFrames = (targetVideoFrames * 4).coerceAtLeast(4)
        val mfcc = extract(pcm16kMono)
        val flat = FloatArray(targetMfccFrames * NUM_CEP)
        if (mfcc.isEmpty()) return flat
        for (t in 0 until targetMfccFrames) {
            val src = mfcc[t.coerceAtMost(mfcc.lastIndex)]
            System.arraycopy(src, 0, flat, t * NUM_CEP, NUM_CEP)
        }
        return flat
    }

    /**
     * Computes speech-band spectral energy ratio (`300..3400 Hz` vs total energy) + RMS per 25 Hz video frame.
     * Used alongside LR-ASD to reject broadband game explosions, bass-heavy EDM music, and high-frequency hiss
     * from masquerading as human vocal activity!
     */
    fun computeSpeechBandRatio(pcm16kMono: ShortArray, centerSample: Int): Float {
        if (pcm16kMono.isEmpty()) return 0f
        val start = (centerSample - FRAME_LEN / 2).coerceIn(0, (pcm16kMono.size - 1).coerceAtLeast(0))
        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        for (i in 0 until FRAME_LEN) {
            if (start + i < pcm16kMono.size) {
                // Hann window for clean spectral band ratio
                val w = 0.5 * (1.0 - cos(2.0 * PI * i / (FRAME_LEN - 1)))
                re[i] = (pcm16kMono[start + i].toDouble() / 32768.0) * w
            }
        }
        fft512InPlace(re, im)
        // Bin frequency = k * 16000 / 512 = k * 31.25 Hz -> 300..3400 Hz is bins 10..109
        var speechEnergy = 0.0
        var totalEnergy = 0.0
        for (k in 1 until N_BINS) {
            val p = re[k] * re[k] + im[k] * im[k]
            totalEnergy += p
            if (k in 10..109) speechEnergy += p
        }
        return if (totalEnergy > 1e-9) (speechEnergy / totalEnergy).toFloat().coerceIn(0f, 1f) else 0f
    }

    /** Linearly resamples mono PCM from any source sample rate (e.g. 44.1/48 kHz) to 16 kHz. */
    fun resampleTo16k(pcmMono: ShortArray, srcSampleRate: Int): ShortArray {
        if (pcmMono.isEmpty() || srcSampleRate <= 0 || srcSampleRate == SAMPLE_RATE) return pcmMono
        val ratio = srcSampleRate.toDouble() / SAMPLE_RATE.toDouble()
        val outLen = (pcmMono.size / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        val lastIdx = pcmMono.size - 1
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = pos - idx0
            val v = pcmMono[idx0] * (1.0 - frac) + pcmMono[idx1] * frac
            out[i] = v.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun buildMelFilterbank(): Array<DoubleArray> {
        val lowMel = hzToMel(0.0)
        val highMel = hzToMel(SAMPLE_RATE / 2.0)
        val bins = IntArray(N_FILT + 2) { i ->
            val mel = lowMel + (highMel - lowMel) * i / (N_FILT + 1)
            floor((N_FFT + 1) * melToHz(mel) / SAMPLE_RATE.toDouble()).toInt().coerceIn(0, N_BINS - 1)
        }
        return Array(N_FILT) { j ->
            val row = DoubleArray(N_BINS)
            val bLeft = bins[j]
            val bMid = bins[j + 1]
            val bRight = bins[j + 2]
            if (bMid > bLeft) {
                for (k in bLeft until bMid) {
                    row[k] = (k - bLeft).toDouble() / (bMid - bLeft).toDouble()
                }
            }
            if (bRight > bMid) {
                for (k in bMid until bRight) {
                    row[k] = (bRight - k).toDouble() / (bRight - bMid).toDouble()
                }
            }
            row
        }
    }

    private fun buildOrthoDctMatrix(): Array<DoubleArray> {
        val invN = 1.0 / N_FILT.toDouble()
        val s0 = sqrt(invN)
        val sK = sqrt(2.0 * invN)
        return Array(NUM_CEP) { k ->
            val scale = if (k == 0) s0 else sK
            DoubleArray(N_FILT) { n ->
                scale * cos(PI * k * (2.0 * n + 1.0) / (2.0 * N_FILT))
            }
        }
    }

    /** Iterative Cooley-Tukey radix-2 FFT for N = 512. */
    private fun fft512InPlace(re: DoubleArray, im: DoubleArray) {
        val rev = bitRevTable
        for (i in 0 until N_FFT) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        val ct = cosTable
        val st = sinTable
        var size = 2
        while (size <= N_FFT) {
            val half = size ushr 1
            val step = N_FFT / size
            var i = 0
            while (i < N_FFT) {
                var k = 0
                for (j in 0 until half) {
                    val wr = ct[k]
                    val wi = st[k]
                    val idx1 = i + j
                    val idx2 = idx1 + half
                    val tr = wr * re[idx2] - wi * im[idx2]
                    val ti = wr * im[idx2] + wi * re[idx2]
                    re[idx2] = re[idx1] - tr
                    im[idx2] = im[idx1] - ti
                    re[idx1] += tr
                    im[idx1] += ti
                    k += step
                }
                i += size
            }
            size = size shl 1
        }
    }
}

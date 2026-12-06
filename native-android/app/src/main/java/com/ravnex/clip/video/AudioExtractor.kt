package com.ravnex.clip.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class AudioChunk(
    val file: File,
    val offsetMs: Long,
    val durationMs: Long,
    /** Exact source-timeline ms of sample 0 inside [file] (equals offsetMs unless source audio started later). */
    val actualAudioOriginMs: Long = offsetMs
)

data class AudioAnalysisResult(
    val windowMs: Int,
    /** Normalized RMS energy [0..1] per window. */
    val rmsEnvelope: FloatArray,
    /** Timestamps (ms) of natural speech pauses / quiet boundaries suitable for clean cuts. */
    val pauseTimestampsMs: List<Long>,
    val hasSpeechEnergy: Boolean,
    /** Honest VAD backend used to derive pauses/onset refinement (Silero-VAD-v5-ONNX vs Deterministic-Energy-VAD). */
    val vadBackend: String = "Deterministic-Energy-VAD"
)

/**
 * Extracts compact M4A audio chunks for Groq/OpenAI/Gemini transcription (respecting the 20MB upload cap
 * so long videos never fail HTTP 413), and computes fast on-device PCM energy + pause detection
 * for offline highlight segmentation.
 */
object AudioExtractor {

    private const val TAG = "AudioExtractor"
    private const val TIMEOUT_US = 10_000L

    /**
     * Pure JVM-testable leading silence frame calculation when first accepted audio PTS starts after [windowStartUs].
     * Prevents audio from shifting earlier relative to video/subtitle clock when source audio has a non-zero PTS start!
     */
    fun computeLeadingSilenceFrames(
        firstAudioPtsUs: Long,
        windowStartUs: Long,
        sampleRate: Int,
        maxPadMs: Long = 10_000L
    ): Int {
        val gapUs = (firstAudioPtsUs - windowStartUs).coerceIn(0L, maxPadMs * 1000L)
        if (gapUs < 15_000L || sampleRate <= 0) return 0
        return ((gapUs.toDouble() * sampleRate) / 1_000_000.0).toInt().coerceAtLeast(0)
    }

    /**
     * Extracts audio track(s) from [sourcePath] into one or more compact M4A files (< maxChunkDurationMs each).
     * Automatically transcodes non-AAC or oversized tracks into compact 48kbps mono AAC so transcription
     * uploads are fast and stay well under Groq's 25MB / Gemini's 20MB inline limits.
     */
    fun extractAudioChunksForAsr(
        sourcePath: String,
        outDir: File,
        durationMs: Long,
        maxChunkDurationMs: Long = 6 * 60_000L,
        chunkOverlapMs: Long = 4_000L
    ): List<AudioChunk> {
        outDir.mkdirs()
        val extractor = MediaExtractor()
        var audioTrack = -1
        var audioFormat: MediaFormat? = null
        try {
            extractor.setDataSource(sourcePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i
                    audioFormat = fmt
                    break
                }
            }
        } finally {
            runCatching { extractor.release() }
        }
        if (audioTrack < 0 || audioFormat == null) return emptyList()

        val mime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty()
        val isAac = mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)
        val totalDur = durationMs.coerceAtLeast(1000L)
        val safeOverlap = chunkOverlapMs.coerceIn(0L, (maxChunkDurationMs / 4L).coerceAtMost(10_000L))
        val chunks = mutableListOf<AudioChunk>()
        var offset = 0L
        var idx = 0

        while (offset < totalDur) {
            val end = (offset + maxChunkDurationMs).coerceAtMost(totalDur)
            val chunkFile = File(outDir, "asr_chunk_${System.currentTimeMillis()}_${idx}.m4a")
            var originMs = offset
            val ok = if (isAac) {
                val firstAbsUs = copyAacSegmentToM4a(sourcePath, audioTrack, offset * 1000L, end * 1000L, chunkFile)
                if (firstAbsUs >= 0L) {
                    originMs = (firstAbsUs / 1000L).coerceAtLeast(offset)
                    true
                } else false
            } else {
                transcodeSegmentToAacM4a(sourcePath, audioTrack, offset * 1000L, end * 1000L, chunkFile, 48_000)
            }
            if (ok && chunkFile.exists() && chunkFile.length() > 512L) {
                // If AAC passthrough exceeded 18 MB (e.g. high-bitrate audio), re-encode compactly.
                if (chunkFile.length() > 18_000_000L) {
                    val compact = File(outDir, "asr_compact_${System.currentTimeMillis()}_${idx}.m4a")
                    if (transcodeSegmentToAacM4a(sourcePath, audioTrack, offset * 1000L, end * 1000L, compact, 48_000)) {
                        chunkFile.delete()
                        chunks += AudioChunk(compact, offset, end - offset, actualAudioOriginMs = offset)
                    } else {
                        chunks += AudioChunk(chunkFile, offset, end - offset, actualAudioOriginMs = originMs)
                    }
                } else {
                    chunks += AudioChunk(chunkFile, offset, end - offset, actualAudioOriginMs = originMs)
                }
            } else {
                chunkFile.delete()
            }
            if (end >= totalDur) break
            val nextOffset = (end - safeOverlap).coerceAtLeast(offset + 10_000L)
            offset = nextOffset
            idx++
        }
        return chunks
    }

    /**
     * V4.9 Single-clip audio extractor for targeted per-clip subtitle regeneration / re-transcription (§02e / §03).
     * Extracts ONLY `[startMs, endMs]` into a compact M4A chunk anchored strictly at `actualAudioOriginMs`
     * so single-clip ASR NEVER wastes quota re-transcribing the entire source video!
     */
    fun extractSingleRangeAudioForAsr(
        sourcePath: String,
        outDir: File,
        startMs: Long,
        endMs: Long
    ): AudioChunk? {
        val safeStart = startMs.coerceAtLeast(0L)
        val safeEnd = endMs.coerceAtLeast(safeStart + 500L)
        outDir.mkdirs()
        val extractor = MediaExtractor()
        var audioTrack = -1
        var audioFormat: MediaFormat? = null
        try {
            extractor.setDataSource(sourcePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i
                    audioFormat = fmt
                    break
                }
            }
        } finally {
            runCatching { extractor.release() }
        }
        if (audioTrack < 0 || audioFormat == null) return null

        val mime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty()
        val isAac = mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)
        val chunkFile = File(outDir, "asr_clip_${System.currentTimeMillis()}_${safeStart}_${safeEnd}.m4a")
        var originMs = safeStart
        val ok = if (isAac) {
            val firstAbsUs = copyAacSegmentToM4a(sourcePath, audioTrack, safeStart * 1000L, safeEnd * 1000L, chunkFile)
            if (firstAbsUs >= 0L) {
                originMs = (firstAbsUs / 1000L).coerceAtLeast(safeStart)
                true
            } else false
        } else {
            transcodeSegmentToAacM4a(sourcePath, audioTrack, safeStart * 1000L, safeEnd * 1000L, chunkFile, 48_000)
        }
        if (!ok || !chunkFile.exists() || chunkFile.length() <= 512L) {
            runCatching { chunkFile.delete() }
            return null
        }
        if (chunkFile.length() > 18_000_000L) {
            val compact = File(outDir, "asr_clip_compact_${System.currentTimeMillis()}.m4a")
            if (transcodeSegmentToAacM4a(sourcePath, audioTrack, safeStart * 1000L, safeEnd * 1000L, compact, 48_000)) {
                runCatching { chunkFile.delete() }
                return AudioChunk(compact, safeStart, safeEnd - safeStart, actualAudioOriginMs = safeStart)
            }
        }
        return AudioChunk(chunkFile, safeStart, safeEnd - safeStart, actualAudioOriginMs = originMs)
    }

    /**
     * Copies raw AAC frames in `[startUs, endUs]` into an M4A starting at PTS 0, returning the exact
     * source-timeline microsecond timestamp of the first written audio sample (or `-1L` on failure)
     * so Whisper/Gemini ASR timestamps anchor 1:1 to the source video even with non-zero audio PTS starts!
     */
    private fun copyAacSegmentToM4a(
        sourcePath: String,
        audioTrack: Int,
        startUs: Long,
        endUs: Long,
        outFile: File
    ): Long {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            extractor.setDataSource(sourcePath)
            val fmt = extractor.getTrackFormat(audioTrack)
            extractor.selectTrack(audioTrack)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxTrack = muxer.addTrack(fmt)
            muxer.start()
            muxerStarted = true

            val buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var firstWrittenAbsPtsUs = -1L
            var lastPts = -1L
            var count = 0
            while (true) {
                val size = extractor.readSampleData(buf, 0)
                val ts = extractor.sampleTime
                if (size < 0 || ts < 0 || ts > endUs) break
                if (ts >= startUs) {
                    if (firstWrittenAbsPtsUs < 0L) firstWrittenAbsPtsUs = ts
                    val shifted = (ts - firstWrittenAbsPtsUs).coerceAtLeast(if (lastPts >= 0) lastPts + 1 else 0L)
                    info.set(0, size, shifted, 0)
                    muxer.writeSampleData(muxTrack, buf, info)
                    lastPts = shifted
                    count++
                }
                if (!extractor.advance()) break
            }
            muxer.stop()
            muxerStarted = false
            if (count > 0) firstWrittenAbsPtsUs else -1L
        } catch (e: Exception) {
            Log.w(TAG, "AAC copy failed: ${e.message}")
            -1L
        } finally {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes any Android-supported audio track and re-encodes cleanly to AAC-LC inside an MP4/M4A file.
     * Used both for ASR audio preparation and for transcoding non-AAC clip audio tracks cleanly.
     */
    fun transcodeSegmentToAacM4a(
        sourcePath: String,
        audioTrack: Int,
        startUs: Long,
        endUs: Long,
        outFile: File,
        bitrateBps: Int = 128_000,
        forceMono: Boolean = true,
        applySoftLimiter: Boolean = true,
        clarityDenoise: Boolean = false,
        audioProcessMode: com.ravnex.clip.model.AudioProcessMode? = null,
        audioGainDb: Float = 0.0f,
        isCancelled: () -> Boolean = { false },
        stallTimeoutMs: Long = 20_000L
    ): Boolean {
        val effectiveMode = audioProcessMode ?: when {
            clarityDenoise -> com.ravnex.clip.model.AudioProcessMode.SPEECH_CLARITY_DENOISE
            applySoftLimiter -> com.ravnex.clip.model.AudioProcessMode.SPEECH_NORMALIZE_LIMITER
            else -> com.ravnex.clip.model.AudioProcessMode.ORIGINAL_PASSTHROUGH
        }
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var aborted = false
        return try {
            extractor.setDataSource(sourcePath)
            val inFmt = extractor.getTrackFormat(audioTrack)
            val inMime = inFmt.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = if (inFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val inChannels = if (inFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            val outChannels = if (forceMono) 1 else inChannels.coerceIn(1, 2)

            decoder = MediaCodec.createDecoderByType(inMime)
            decoder.configure(inFmt, null, null, 0)
            decoder.start()

            val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, outChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxTrack = -1

            extractor.selectTrack(audioTrack)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderEosQueued = false
            var encoderDone = false
            var pcmSamplesWritten = 0L
            var hasPaddedLeadingGap = false
            var lastMuxPts = -1L
            var lastProgressMs = System.currentTimeMillis()
            var decEmptyAfterInputTicks = 0

            while (!encoderDone) {
                if (isCancelled()) {
                    aborted = true
                    break
                }
                if (System.currentTimeMillis() - lastProgressMs > stallTimeoutMs) {
                    Log.w(TAG, "Audio AAC transcode stalled > ${stallTimeoutMs}ms — aborting cleanly")
                    aborted = true
                    break
                }

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        val ts = extractor.sampleTime
                        if (size < 0 || ts < 0 || ts > endUs) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, ts, 0)
                            extractor.advance()
                        }
                        lastProgressMs = System.currentTimeMillis()
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    if (outIdx >= 0) {
                        decEmptyAfterInputTicks = 0
                        lastProgressMs = System.currentTimeMillis()
                        val eos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val decBuf = decoder.getOutputBuffer(outIdx)
                        if (decBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= startUs) {
                            // V4.8 P0: Preserve exact A/V/subtitle origin when source audio starts after startUs!
                            if (!hasPaddedLeadingGap) {
                                hasPaddedLeadingGap = true
                                val padFrames = computeLeadingSilenceFrames(decInfo.presentationTimeUs, startUs, sampleRate)
                                if (padFrames > 0) {
                                    var remainingPadBytes = padFrames * outChannels * 2
                                    val zeroBlock = ByteArray(minOf(remainingPadBytes, 4096))
                                    while (remainingPadBytes > 0 && !aborted) {
                                        if (isCancelled() || System.currentTimeMillis() - lastProgressMs > stallTimeoutMs) {
                                            aborted = true
                                            break
                                        }
                                        val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                                        if (encInIdx >= 0) {
                                            val encInBuf = encoder.getInputBuffer(encInIdx)!!
                                            encInBuf.clear()
                                            val chunk = minOf(encInBuf.remaining(), minOf(zeroBlock.size, remainingPadBytes))
                                            encInBuf.put(zeroBlock, 0, chunk)
                                            val ptsUs = (pcmSamplesWritten * 1_000_000L) / sampleRate
                                            encoder.queueInputBuffer(encInIdx, 0, chunk, ptsUs, 0)
                                            pcmSamplesWritten += chunk / (2 * outChannels)
                                            remainingPadBytes -= chunk
                                            lastProgressMs = System.currentTimeMillis()
                                        }
                                        val drained = drainAacEncoder(encoder, encInfo, muxer, { fmt ->
                                            muxTrack = muxer.addTrack(fmt); muxer.start(); muxerStarted = true
                                        }, { muxTrack }, { muxerStarted }, { p -> lastMuxPts = p }, { lastMuxPts }, { encoderDone = true })
                                        if (drained) lastProgressMs = System.currentTimeMillis()
                                    }
                                }
                            }

                            decBuf.position(decInfo.offset)
                            decBuf.limit(decInfo.offset + decInfo.size)
                            val pcm = ByteArray(decInfo.size)
                            decBuf.get(pcm)
                            val monoOrStereo = if (forceMono && inChannels > 1) downmixToMono(pcm, inChannels) else pcm
                            applyAudioDspInPlace(monoOrStereo, mode = effectiveMode, gainDb = audioGainDb)

                            var pos = 0
                            while (pos < monoOrStereo.size && !aborted) {
                                if (isCancelled() || System.currentTimeMillis() - lastProgressMs > stallTimeoutMs) {
                                    aborted = true
                                    break
                                }
                                val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                                if (encInIdx >= 0) {
                                    val encInBuf = encoder.getInputBuffer(encInIdx)!!
                                    encInBuf.clear()
                                    val chunk = minOf(encInBuf.remaining(), monoOrStereo.size - pos)
                                    encInBuf.put(monoOrStereo, pos, chunk)
                                    val ptsUs = (pcmSamplesWritten * 1_000_000L) / sampleRate
                                    encoder.queueInputBuffer(encInIdx, 0, chunk, ptsUs, 0)
                                    pcmSamplesWritten += chunk / (2 * outChannels)
                                    pos += chunk
                                    lastProgressMs = System.currentTimeMillis()
                                }
                                val drained = drainAacEncoder(encoder, encInfo, muxer, { fmt ->
                                    muxTrack = muxer.addTrack(fmt); muxer.start(); muxerStarted = true
                                }, { muxTrack }, { muxerStarted }, { p -> lastMuxPts = p }, { lastMuxPts }, { encoderDone = true })
                                if (drained) lastProgressMs = System.currentTimeMillis()
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (eos) {
                            decoderDone = true
                        }
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                        if (++decEmptyAfterInputTicks > 180) {
                            decoderDone = true
                        }
                    }
                }

                // V4.7 CRITICAL DEADLOCK FIX: Keep retrying encoder EOS queuing while draining outputs
                // so a temporarily full AAC encoder input queue NEVER hangs at %79!
                if (decoderDone && !encoderEosQueued && !aborted) {
                    val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (encInIdx >= 0) {
                        val ptsUs = (pcmSamplesWritten * 1_000_000L) / sampleRate
                        encoder.queueInputBuffer(encInIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderEosQueued = true
                        lastProgressMs = System.currentTimeMillis()
                    }
                }

                val drained = drainAacEncoder(encoder, encInfo, muxer, { fmt ->
                    muxTrack = muxer.addTrack(fmt); muxer.start(); muxerStarted = true
                }, { muxTrack }, { muxerStarted }, { p -> lastMuxPts = p }, { lastMuxPts }, { encoderDone = true })
                if (drained) lastProgressMs = System.currentTimeMillis()
            }

            if (muxerStarted) {
                runCatching { muxer.stop() }
                muxerStarted = false
            }
            if (aborted) {
                outFile.delete()
                false
            } else {
                outFile.exists() && outFile.length() > 512L
            }
        } catch (e: Exception) {
            Log.w(TAG, "Audio transcode failed: ${e.message}")
            runCatching { outFile.delete() }
            false
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun drainAacEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        muxer: MediaMuxer,
        onFormat: (MediaFormat) -> Unit,
        getTrack: () -> Int,
        isStarted: () -> Boolean,
        setLastPts: (Long) -> Unit,
        getLastPts: () -> Long,
        onEos: () -> Unit
    ): Boolean {
        var didWork = false
        while (true) {
            val outIdx = encoder.dequeueOutputBuffer(info, 0L)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!isStarted()) onFormat(encoder.outputFormat)
                didWork = true
            } else if (outIdx >= 0) {
                didWork = true
                val buf = encoder.getOutputBuffer(outIdx)
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (!isConfig && info.size > 0 && buf != null && isStarted()) {
                    val last = getLastPts()
                    val pts = if (last >= 0 && info.presentationTimeUs <= last) last + 1 else info.presentationTimeUs
                    info.presentationTimeUs = pts
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    muxer.writeSampleData(getTrack(), buf, info)
                    setLastPts(pts)
                }
                encoder.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    onEos()
                    break
                }
            } else {
                break
            }
        }
        return didWork
    }

    private fun downmixToMono(pcm: ByteArray, channels: Int): ByteArray {
        val frameBytes = channels * 2
        val frames = pcm.size / frameBytes
        val out = ByteArray(frames * 2)
        val inBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            var acc = 0
            for (c in 0 until channels) acc += inBuf.short.toInt()
            outBuf.putShort((acc / channels).coerceIn(-32768, 32767).toShort())
        }
        return out
    }

    /**
     * Local PCM Speech-Safe Audio Cleaner, Broadcast Leveler & Soft-Knee Limiter (V4.8 P1):
     *  - `ORIGINAL_PASSTHROUGH` at 0 dB is strictly bit-identical (zero alteration!).
     *  - Strict silence noise-floor gate (`rms < 0.012`) NEVER artificially amplifies quiet room noise/hiss.
     *  - Smooth sub-block envelope leveling in `BALANCED_BROADCAST` keeps peak strictly `<= 0.95` with zero pumping.
     */
    internal fun applyAudioDspInPlace(
        pcm: ByteArray,
        mode: com.ravnex.clip.model.AudioProcessMode = com.ravnex.clip.model.AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
        gainDb: Float = 0.0f
    ) {
        val clampedGainDb = gainDb.coerceIn(-6.0f, 6.0f)
        if (mode == com.ravnex.clip.model.AudioProcessMode.ORIGINAL_PASSTHROUGH && kotlin.math.abs(clampedGainDb) < 0.05f) {
            return
        }
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val count = pcm.size / 2
        if (count < 4) return

        val userGain = Math.pow(10.0, clampedGainDb / 20.0)
        if (mode == com.ravnex.clip.model.AudioProcessMode.ORIGINAL_PASSTHROUGH) {
            val knee = 0.86
            val ceiling = 0.96
            val head = ceiling - knee
            for (i in 0 until count) {
                val scaled = (buf.getShort(i * 2) / 32768.0) * userGain
                val absN = kotlin.math.abs(scaled)
                val finalNorm = if (absN > knee) {
                    val limited = knee + head * kotlin.math.tanh((absN - knee) / head)
                    if (scaled < 0.0) -limited else limited
                } else scaled
                buf.putShort(i * 2, (finalNorm * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            }
            return
        }

        var sum = 0.0
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = buf.getShort(i * 2) / 32768.0
            sum += v
            sumSq += v * v
        }
        val dc = sum / count
        val rms = sqrt((sumSq / count - dc * dc).coerceAtLeast(0.0))

        val isClarity = mode == com.ravnex.clip.model.AudioProcessMode.SPEECH_CLARITY_DENOISE
        val isBroadcast = mode == com.ravnex.clip.model.AudioProcessMode.BALANCED_BROADCAST

        // Strict silence noise-floor guard: NEVER boost silent/near-silent hiss (< 0.012 RMS)!
        val targetAutoGain = when {
            rms < 0.012 -> if (isClarity) 0.55 else if (isBroadcast) 0.72 else 1.0
            isClarity && rms < 0.018 -> 0.58
            isBroadcast && rms >= 0.015 -> (0.158 / rms).coerceIn(0.85, 1.85)
            rms in 0.025..0.15 -> (0.16 / rms).coerceIn(1.0, 1.65)
            else -> 1.0
        }

        val knee = if (isBroadcast) 0.78 else 0.82
        val ceiling = if (isBroadcast) 0.95 else 0.96
        val head = ceiling - knee
        var hpPrevIn = 0.0
        var hpPrevOut = 0.0
        var presencePrev = 0.0
        val hpAlpha = if (isBroadcast) 0.990 else 0.985
        var smoothedGain = targetAutoGain * userGain
        val smoothAlpha = 0.008 // gentle attack/release avoiding abrupt transitions inside mixed silence/speech blocks

        for (i in 0 until count) {
            val s = (buf.getShort(i * 2) / 32768.0) - dc
            val filtered = if (isClarity || isBroadcast) {
                val y = hpAlpha * (hpPrevOut + s - hpPrevIn)
                hpPrevIn = s
                hpPrevOut = y
                if (isBroadcast) {
                    val hiDelta = y - presencePrev
                    presencePrev = y
                    y + hiDelta * 0.10
                } else y
            } else s
            if (isBroadcast && (i and 255) == 0) {
                val blkEnd = minOf(count, i + 256)
                var blkSq = 0.0
                for (k in i until blkEnd) {
                    val bv = (buf.getShort(k * 2) / 32768.0) - dc
                    blkSq += bv * bv
                }
                val blkRms = sqrt(blkSq / (blkEnd - i).coerceAtLeast(1))
                val blkAuto = if (blkRms < 0.012) 0.72 else targetAutoGain
                smoothedGain = smoothedGain * (1.0 - smoothAlpha * 16.0) + (blkAuto * userGain) * (smoothAlpha * 16.0)
            }
            val centered = filtered * smoothedGain
            val absN = kotlin.math.abs(centered)
            val finalNorm = if (absN > knee) {
                val excess = (absN - knee) / head
                val limited = knee + head * kotlin.math.tanh(excess)
                if (centered < 0.0) -limited else limited
            } else {
                centered
            }
            buf.putShort(i * 2, (finalNorm * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
        }
    }

    /**
     * Fast on-device 50 ms PCM RMS envelope + pause boundary detector for BOTH highlight cutting
     * AND V4.8 P0 acoustic subtitle speech-onset alignment (zero extra decode pass!).
     */
    fun analyzeAudioEnergy(
        sourcePath: String,
        durationMs: Long,
        windowMs: Int = 50,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        stallTimeoutMs: Long = 25_000L
    ): AudioAnalysisResult {
        val safeWinMs = windowMs.coerceIn(20, 500)
        val totalWindows = ((durationMs / safeWinMs).toInt() + 1).coerceIn(1, 160_000)
        val sumSq = DoubleArray(totalWindows)
        val counts = IntArray(totalWindows)
        val durUs = (durationMs * 1000L).coerceAtLeast(1_000L)

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(sourcePath)
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i; break
                }
            }
            if (audioTrack < 0) {
                onProgress(1f)
                return AudioAnalysisResult(safeWinMs, FloatArray(totalWindows), emptyList(), false)
            }
            val fmt = extractor.getTrackFormat(audioTrack)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000) else 44100
            val channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8) else 1
            val samplesPerMs = (sampleRate * channels) / 1000.0
            extractor.selectTrack(audioTrack)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(fmt, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var steps = 0
            val maxSteps = 220_000
            var lastProgressMs = System.currentTimeMillis()
            var lastReportedFrac = 0f

            while (!outputDone && steps < maxSteps) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("Audio energy analysis cancelled")
                if (System.currentTimeMillis() - lastProgressMs > stallTimeoutMs) {
                    Log.w(TAG, "Audio energy analysis stalled > ${stallTimeoutMs}ms — returning partial envelope")
                    break
                }
                steps++
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        val ts = extractor.sampleTime
                        if (size < 0 || ts < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, ts, 0)
                            extractor.advance()
                        }
                        lastProgressMs = System.currentTimeMillis()
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIdx >= 0) {
                    lastProgressMs = System.currentTimeMillis()
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val buf = decoder.getOutputBuffer(outIdx)
                    if (buf != null && info.size >= 2) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val baseMs = info.presentationTimeUs / 1000.0
                        val shortBuf = buf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val sampleCount = shortBuf.remaining()
                        var s = 0
                        while (s < sampleCount) {
                            val v = shortBuf.get(s) / 32768.0
                            val sampleMs = baseMs + (s / samplesPerMs)
                            val wIdx = (sampleMs / safeWinMs).toInt().coerceIn(0, totalWindows - 1)
                            sumSq[wIdx] += v * v
                            counts[wIdx] += 1
                            s += 4
                        }
                        val frac = (info.presentationTimeUs.toFloat() / durUs.toFloat()).coerceIn(0f, 0.99f)
                        if (frac - lastReportedFrac >= 0.03f) {
                            lastReportedFrac = frac
                            onProgress(frac)
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (eos) outputDone = true
                }
            }
            onProgress(1f)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Audio energy analysis failed: ${e.message}")
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }

        val rms = FloatArray(totalWindows)
        var maxRms = 0f
        for (i in 0 until totalWindows) {
            if (counts[i] > 0) {
                val r = sqrt(sumSq[i] / counts[i]).toFloat()
                rms[i] = r
                if (r > maxRms) maxRms = r
            }
        }
        val hasEnergy = maxRms > 0.005f
        if (maxRms > 0f) {
            for (i in rms.indices) rms[i] = (rms[i] / maxRms).coerceIn(0f, 1f)
        }

        val pauses = mutableListOf<Long>()
        val minPauseBins = (150 / safeWinMs).coerceAtLeast(1)
        var inPause = false
        var pauseStartIdx = 0
        for (i in rms.indices) {
            if (rms[i] < 0.22f) {
                if (!inPause) { inPause = true; pauseStartIdx = i }
            } else if (inPause) {
                if (i - pauseStartIdx >= minPauseBins) {
                    val mid = ((pauseStartIdx + i) / 2) * safeWinMs.toLong()
                    pauses += mid
                }
                inPause = false
            }
        }
        return AudioAnalysisResult(safeWinMs, rms, pauses, hasEnergy)
    }

    /**
     * V4.7 Pure-Kotlin exact PTS-aligned PCM window assembler (100% JVM unit-testable):
     * Places each decoded `(ptsUs, monoSamples)` chunk into the exact sample offset relative to
     * `[windowStartUs, windowEndUs)` — trimming pre-window samples (eliminating ±40-80ms AAC pre-roll drift!)
     * and zero-padding late-start gaps so MFCC-13 frames align tightly with 25 Hz face crops!
     */
    fun alignPcmSegmentToWindow(
        chunks: List<Pair<Long, ShortArray>>,
        windowStartUs: Long,
        windowEndUs: Long,
        sampleRate: Int
    ): ShortArray {
        val sr = sampleRate.coerceAtLeast(8000)
        val durUs = (windowEndUs - windowStartUs).coerceAtLeast(1_000L)
        val totalSamples = ((durUs.toDouble() * sr) / 1_000_000.0).toInt().coerceIn(1, 16_000_000)
        val out = ShortArray(totalSamples)
        for ((chunkPtsUs, samples) in chunks) {
            if (samples.isEmpty()) continue
            val deltaUs = chunkPtsUs - windowStartUs
            val dstStart = kotlin.math.round((deltaUs.toDouble() * sr) / 1_000_000.0).toInt()
            val srcStart = if (dstStart < 0) -dstStart else 0
            val writeStart = dstStart.coerceAtLeast(0)
            if (srcStart >= samples.size || writeStart >= totalSamples) continue
            val copyLen = minOf(samples.size - srcStart, totalSamples - writeStart)
            if (copyLen > 0) {
                System.arraycopy(samples, srcStart, out, writeStart, copyLen)
            }
        }
        return out
    }

    /**
     * Decodes a clip interval `[startMs..endMs]` into exact PTS-aligned 16 kHz mono signed 16-bit PCM (`ShortArray`)
     * for exact MFCC-13 extraction (`MfccExtractor`) and on-device MIT LR-ASD ONNX active speaker inference.
     */
    fun decodeIntervalTo16kMonoPcm(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        maxDurationMs: Long = 180_000L,
        isCancelled: () -> Boolean = { false }
    ): ShortArray? {
        val safeStartMs = startMs.coerceAtLeast(0L)
        val safeEndMs = endMs.coerceAtMost(safeStartMs + maxDurationMs)
        val durMs = safeEndMs - safeStartMs
        if (durMs < 200L) return null
        val startUs = safeStartMs * 1000L
        val endUs = safeEndMs * 1000L

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        return try {
            extractor.setDataSource(sourcePath)
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i
                    break
                }
            }
            if (audioTrack < 0) return null

            val fmt = extractor.getTrackFormat(audioTrack)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1

            extractor.selectTrack(audioTrack)
            extractor.seekTo((startUs - 80_000L).coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(fmt, null, null, 0)
            decoder.start()

            val chunks = ArrayList<Pair<Long, ShortArray>>(256)
            var totalDecodedSamples = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var steps = 0

            while (!outputDone && steps < 120_000) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("16kHz PCM decode cancelled")
                steps++
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        val ts = extractor.sampleTime
                        if (size < 0 || ts < 0 || ts > endUs + 80_000L) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, ts, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = decoder.outputFormat
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                } else if (outIdx >= 0) {
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val buf = decoder.getOutputBuffer(outIdx)
                    if (buf != null && info.size >= 2 && info.presentationTimeUs >= startUs - 120_000L && info.presentationTimeUs <= endUs + 60_000L) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val sBuf = buf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = sBuf.remaining() / channels.coerceAtLeast(1)
                        if (frames > 0) {
                            val monoChunk = ShortArray(frames)
                            if (channels <= 1) {
                                sBuf.get(monoChunk, 0, frames)
                            } else {
                                for (f in 0 until frames) {
                                    var acc = 0
                                    for (c in 0 until channels) acc += sBuf.get().toInt()
                                    monoChunk[f] = (acc / channels).coerceIn(-32768, 32767).toShort()
                                }
                            }
                            chunks += info.presentationTimeUs to monoChunk
                            totalDecodedSamples += frames
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (eos) outputDone = true
                }
            }
            if (totalDecodedSamples < 160) return null
            val aligned = alignPcmSegmentToWindow(chunks, startUs, endUs, sampleRate)
            com.ravnex.clip.ml.MfccExtractor.resampleTo16k(aligned, sampleRate)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "16kHz PCM interval decode failed: ${e.message}")
            null
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }
}

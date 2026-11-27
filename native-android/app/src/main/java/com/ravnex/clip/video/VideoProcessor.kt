package com.ravnex.clip.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * MediaCodec + MediaMuxer clip extractor. Video is decoded and re-encoded (H.264) via a Surface so the
 * cut is frame-accurate to the start; audio is copied (passthrough) for the same time range.
 * Every clip is isolated: a failure in one clip never stops the others.
 * Note: 9:16 crop/reframe is done by the Media3 path (LocalClipExporter); this engine keeps source geometry.
 */
class VideoProcessor {

    companion object {
        private const val TAG = "VideoProcessor"
        private const val MIN_CLIP_SIZE_BYTES = 50_000L
        private const val TIMEOUT_US = 10_000L
    }

    data class ClipRequest(val startMs: Long, val endMs: Long, val outputFile: File, val targetFps: Int = 30)
    data class ClipResult(val request: ClipRequest, val success: Boolean, val outputFile: File?,
                          val errorMessage: String? = null, val durationMs: Long = 0L)

    fun processClips(source: File, clips: List<ClipRequest>, onProgress: (Int, Float) -> Unit): List<ClipResult> =
        clips.mapIndexed { i, c ->
            try { extract(source, c) { onProgress(i, it) } } catch (e: Exception) {
                Log.e(TAG, "clip $i failed", e); c.outputFile.delete()
                ClipResult(c, false, null, "İşleme hatası: ${e.message}")
            }
        }

    private fun extract(source: File, req: ClipRequest, onProgress: (Float) -> Unit): ClipResult {
        require(req.endMs > req.startMs) { "Geçersiz klip aralığı" }
        val startUs = req.startMs * 1000L
        val endUs = req.endMs * 1000L
        val ex = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            ex.setDataSource(source.absolutePath)
            val vTrack = findTrack(ex, "video/")
            if (vTrack < 0) return ClipResult(req, false, null, "Video track bulunamadı")
            val aTrack = findTrack(ex, "audio/")
            val vFormat = ex.getTrackFormat(vTrack)
            var w = vFormat.getInteger(MediaFormat.KEY_WIDTH)
            var h = vFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (vFormat.containsKey("rotation-degrees")) vFormat.getInteger("rotation-degrees") else 0
            w -= w % 2; h -= h % 2

            req.outputFile.parentFile?.mkdirs()
            muxer = MediaMuxer(req.outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)

            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, (w.toLong() * h * req.targetFps / 8).coerceIn(2_000_000, 16_000_000).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, req.targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            }
            encoder = createEncoder(MediaFormat.MIMETYPE_VIDEO_AVC, encFormat)
            val surface = encoder.createInputSurface()
            encoder.start()
            decoder = MediaCodec.createDecoderByType(vFormat.getString(MediaFormat.KEY_MIME)!!)
            decoder.configure(vFormat, surface, null, 0)
            decoder.start()

            // Audio passthrough track is added before muxer start.
            var muxAudio = -1
            val aFormat = if (aTrack >= 0) ex.getTrackFormat(aTrack) else null
            var muxVideo = -1

            ex.selectTrack(vTrack)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val info = MediaCodec.BufferInfo()
            val durUs = (endUs - startUs).toFloat()
            var inputDone = false; var decoderDone = false; var encoderDone = false

            while (!encoderDone) {
                if (!inputDone) {
                    val idx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (idx >= 0) {
                        val size = ex.readSampleData(decoder.getInputBuffer(idx)!!, 0)
                        val t = ex.sampleTime
                        if (size < 0 || t > endUs) {
                            decoder.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                        } else {
                            decoder.queueInputBuffer(idx, 0, size, t, 0); ex.advance()
                        }
                    }
                }
                if (!decoderDone) {
                    val idx = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (idx >= 0) {
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val render = info.size > 0 && info.presentationTimeUs >= startUs
                        if (render) {
                            // Frames before startUs (from previous sync) are decoded but dropped.
                            decoder.releaseOutputBuffer(idx, (info.presentationTimeUs - startUs) * 1000L)
                        } else decoder.releaseOutputBuffer(idx, false)
                        if (eos) { encoder.signalEndOfInputStream(); decoderDone = true }
                    }
                }
                val out = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    muxVideo = muxer.addTrack(encoder.outputFormat)
                    if (aFormat != null) muxAudio = muxer.addTrack(aFormat)
                    muxer.start(); muxerStarted = true
                } else if (out >= 0) {
                    val buf = encoder.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxerStarted) {
                        muxer.writeSampleData(muxVideo, buf, info)
                        onProgress((info.presentationTimeUs / durUs).coerceIn(0f, 1f))
                    }
                    encoder.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encoderDone = true
                }
            }

            if (muxAudio >= 0) copyAudio(source, aTrack, startUs, endUs, muxer, muxAudio)
            muxer.stop(); muxerStarted = false
            muxer.release(); muxer = null

            val size = req.outputFile.length()
            if (size < MIN_CLIP_SIZE_BYTES) { req.outputFile.delete(); return ClipResult(req, false, null, "Çıktı dosyası çok küçük: $size bayt") }
            if (!verifyPlayable(req.outputFile)) { req.outputFile.delete(); return ClipResult(req, false, null, "Çıktı video oynatılamıyor") }
            onProgress(1f)
            return ClipResult(req, true, req.outputFile, durationMs = req.endMs - req.startMs)
        } catch (e: Exception) {
            Log.e(TAG, "extract failed", e)
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }; muxer = null
            req.outputFile.delete()
            return ClipResult(req, false, null, "Hata: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { ex.release() }
        }
    }

    private fun copyAudio(source: File, track: Int, startUs: Long, endUs: Long, muxer: MediaMuxer, muxTrack: Int) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(source.absolutePath)
            ex.selectTrack(track)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buf = ByteBuffer.allocate(1 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = ex.readSampleData(buf, 0)
                val t = ex.sampleTime
                if (size < 0 || t > endUs) break
                if (t >= startUs) {
                    info.set(0, size, t - startUs, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(muxTrack, buf, info)
                }
                ex.advance()
            }
        } finally { ex.release() }
    }

    private fun findTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true) return i
        return -1
    }

    /** Prefers a hardware encoder that accepts the format; falls back to the default encoder. */
    private fun createEncoder(mime: String, format: MediaFormat): MediaCodec {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val name = list.findEncoderForFormat(format)
        val codec = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(mime)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        return codec
    }

    private fun verifyPlayable(file: File): Boolean = try {
        val r = MediaMetadataRetriever()
        try { (r.apply { setDataSource(file.absolutePath) }.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) > 500L }
        finally { r.release() }
    } catch (e: Exception) { Log.e(TAG, "verify failed", e); false }
}

package com.ravnex.clip.video

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * V4.5+ lossless stream-copy remuxer (MediaExtractor → MediaMuxer, NO re-encode) used to cut compact
 * candidate MP4 segments for optional Gemini Video Input. Starts at the sync frame at/before [startMs]
 * so the segment always decodes; returns null on any failure so callers fall back to frame strips.
 */
object VideoSegmentRemuxer {

    private const val TAG = "VideoSegmentRemuxer"

    data class RemuxResult(val file: File, val actualStartMs: Long, val actualEndMs: Long, val bytes: Long)

    fun remuxSegment(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        outFile: File,
        includeAudio: Boolean = true,
        maxBytes: Long = 400L * 1024L * 1024L
    ): RemuxResult? {
        if (endMs <= startMs) return null
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            extractor.setDataSource(sourcePath)
            val trackMap = HashMap<Int, Int>()
            var videoTrack = -1
            var rotation = 0
            outFile.parentFile?.mkdirs()
            if (outFile.exists()) outFile.delete()
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var maxInput = 1 shl 20
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                val isVideo = mime.startsWith("video/")
                val isAudio = mime.startsWith("audio/")
                if (!isVideo && !(isAudio && includeAudio)) continue
                if (isVideo && videoTrack >= 0) continue
                if (isVideo) {
                    videoTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                }
                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    maxInput = maxOf(maxInput, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                }
                trackMap[i] = muxer.addTrack(fmt)
                extractor.selectTrack(i)
            }
            if (videoTrack < 0 || trackMap.isEmpty()) return null
            if (rotation != 0) muxer.setOrientationHint(rotation)
            muxer.start()
            started = true

            extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocate(maxInput)
            val info = MediaCodec.BufferInfo()
            var firstPtsUs = -1L
            var lastPtsUs = -1L
            var written = 0L
            val endUs = endMs * 1000L
            while (true) {
                val track = extractor.sampleTrackIndex
                if (track < 0) break
                val pts = extractor.sampleTime
                if (pts > endUs) break
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                if (firstPtsUs < 0) firstPtsUs = pts
                val outTrack = trackMap[track]
                if (outTrack != null) {
                    info.set(0, size, (pts - firstPtsUs).coerceAtLeast(0L),
                        if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(outTrack, buf, info)
                    written += size
                    lastPtsUs = pts
                    if (written > maxBytes) break
                }
                if (!extractor.advance()) break
            }
            muxer.stop()
            started = false
            if (firstPtsUs < 0 || lastPtsUs <= firstPtsUs) return null
            return RemuxResult(outFile, firstPtsUs / 1000L, lastPtsUs / 1000L, outFile.length())
        } catch (e: Exception) {
            Log.w(TAG, "Segment remux failed: ${e.message}")
            runCatching { outFile.delete() }
            return null
        } finally {
            if (started) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }
}

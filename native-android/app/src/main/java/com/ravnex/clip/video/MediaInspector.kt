package com.ravnex.clip.video

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.ravnex.clip.model.ExportedVideoInfo
import com.ravnex.clip.model.VideoMetadata
import java.io.File
import java.io.FileOutputStream

/**
 * Inspects source and exported videos truthfully via MediaExtractor + MediaMetadataRetriever,
 * and caches gallery content:// URIs into a readable local workspace file so multi-pass
 * MediaExtractor / MediaMetadataRetriever operations never fail on scoped-storage permissions.
 */
object MediaInspector {

    fun stageAndInspect(context: Context, uri: Uri): VideoMetadata {
        val displayName = queryDisplayName(context, uri) ?: "video.mp4"
        val localFile = stageUriToLocalFile(context, uri, displayName)
        return inspectFile(uri, displayName, localFile)
    }

    fun inspectFile(uri: Uri, displayName: String, file: File): VideoMetadata {
        require(file.exists() && file.length() > 1024L) { "Video dosyası okunamıyor veya boş." }
        var codedW = 0
        var codedH = 0
        var rotation = 0
        var durationMs = 0L
        var fps = 30f
        var hasAudio = false
        var audioMime: String? = null
        var audioSampleRate = 48000
        var audioChannels = 2
        var bitrateBps = 0L

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            codedW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            codedH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && durationMs > 0) {
                val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
                if (frameCount != null && frameCount > 1) {
                    fps = (frameCount * 1000f / durationMs).coerceIn(5f, 240f)
                }
            }
        } finally {
            runCatching { retriever.release() }
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    if (codedW == 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) codedW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    if (codedH == 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) codedH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                    if (durationMs == 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        val f = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse { runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrDefault(0f) }
                        if (f > 1f) fps = f
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    audioMime = mime
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) audioSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) audioChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        } finally {
            runCatching { extractor.release() }
        }

        require(codedW > 0 && codedH > 0) { "Geçerli video akışı bulunamadı." }
        require(durationMs >= 1000L) { "Video süresi çok kısa (< 1 saniye)." }

        return VideoMetadata(
            uri = uri,
            displayName = displayName,
            localFilePath = file.absolutePath,
            codedWidth = codedW,
            codedHeight = codedH,
            rotationDegrees = ((rotation % 360) + 360) % 360,
            durationMs = durationMs,
            fps = fps,
            hasAudio = hasAudio,
            audioMime = audioMime,
            audioSampleRate = audioSampleRate,
            audioChannels = audioChannels,
            bitrateBps = bitrateBps,
            fileSizeBytes = file.length()
        )
    }

    /** Verifies a finished MP4 file on disk and extracts real encoded stream metrics. */
    fun verifyExportedMp4(file: File, encoderUsed: String): ExportedVideoInfo? {
        if (!file.exists() || file.length() < 16_384L) return null
        val extractor = MediaExtractor()
        var width = 0
        var height = 0
        var durationMs = 0L
        var videoCodec = "unknown"
        var hasAudio = false
        var measuredFps = 0f

        try {
            extractor.setDataSource(file.absolutePath)
            var videoTrack = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i
                    videoCodec = mime.removePrefix("video/")
                    width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        measuredFps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse { runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrDefault(0f) }
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }
            if (videoTrack < 0 || width <= 0 || height <= 0) return null

            // Measure actual average FPS directly from sample timestamps in the MP4 container!
            extractor.selectTrack(videoTrack)
            var count = 0
            var firstTs = -1L
            var lastTs = -1L
            while (true) {
                val ts = extractor.sampleTime
                if (ts < 0) break
                if (firstTs < 0) firstTs = ts
                lastTs = ts
                count++
                if (!extractor.advance()) break
            }
            if (count > 2 && lastTs > firstTs) {
                measuredFps = ((count - 1) * 1_000_000.0 / (lastTs - firstTs)).toFloat()
            }
            if (durationMs <= 0L && lastTs > firstTs) {
                durationMs = (lastTs - firstTs) / 1000L
            }
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { extractor.release() }
        }

        if (durationMs < 400L) return null
        val bitrateKbps = if (durationMs > 0) ((file.length() * 8L) / durationMs).toInt() else 0
        return ExportedVideoInfo(
            width = width,
            height = height,
            fps = measuredFps,
            durationMs = durationMs,
            fileSizeBytes = file.length(),
            bitrateKbps = bitrateKbps,
            hasAudio = hasAudio,
            videoCodec = videoCodec,
            encoderUsed = encoderUsed
        )
    }

    private fun stageUriToLocalFile(context: Context, uri: Uri, displayName: String): File {
        if (uri.scheme == "file" && uri.path != null) {
            val f = File(uri.path!!)
            if (f.exists() && f.canRead()) return f
        }
        val stageDir = File(context.cacheDir, "staged_sources").apply { mkdirs() }
        // Clean stale staged sources older than 2 hours to preserve device storage.
        stageDir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 2 * 3_600_000L }
            ?.forEach { runCatching { it.delete() } }

        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(48)
        val dest = File(stageDir, "src_${System.currentTimeMillis()}_$safeName")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(1 shl 18) // 256 KB buffer
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    output.write(buf, 0, n)
                }
            }
        } ?: throw IllegalStateException("Galeri videosuna erişilemedi.")
        return dest
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}

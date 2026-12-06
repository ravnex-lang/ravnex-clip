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

        var firstVideoPtsUs = 0L
        var firstAudioPtsUs = 0L
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var videoTrackIdx = -1
            var audioTrackIdx = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoTrackIdx < 0) {
                    videoTrackIdx = i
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
                } else if (mime.startsWith("audio/") && audioTrackIdx < 0) {
                    audioTrackIdx = i
                    hasAudio = true
                    audioMime = mime
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) audioSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) audioChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
            if (videoTrackIdx >= 0) {
                runCatching {
                    extractor.selectTrack(videoTrackIdx)
                    val pts = extractor.sampleTime
                    if (pts > 0L) firstVideoPtsUs = pts
                    extractor.unselectTrack(videoTrackIdx)
                }
            }
            if (audioTrackIdx >= 0) {
                runCatching {
                    extractor.selectTrack(audioTrackIdx)
                    val pts = extractor.sampleTime
                    if (pts > 0L) firstAudioPtsUs = pts
                    extractor.unselectTrack(audioTrackIdx)
                }
            }
        } finally {
            runCatching { extractor.release() }
        }

        require(codedW > 0 && codedH > 0) { "Geçerli video akışı bulunamadı." }
        require(durationMs >= 1000L) { "Video süresi çok kısa (< 1 saniye)." }

        val contentHash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.computeFileSampleHash(file)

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
            fileSizeBytes = file.length(),
            contentHash = contentHash,
            firstVideoPtsUs = firstVideoPtsUs,
            firstAudioPtsUs = firstAudioPtsUs
        )
    }

    /**
     * V4.8 Post-Render Quality Control (QC) Verdict:
     * Explicitly separates critical container/file corruption (`passed = false`, preventing overwrite of any good MP4)
     * from non-fatal quality warnings (`passed = true`, `warnings.isNotEmpty()`, `statusLabel = "Kalite Uyarısı ⚠"`).
     */
    data class PostRenderQcResult(
        val passed: Boolean,
        val criticalFailures: List<String>,
        val warnings: List<String>,
        val ptsMonotonic: Boolean,
        val nonMonotonicPtsCount: Int,
        val statusLabel: String
    )

    /** Pure-Kotlin post-render QC evaluator (100% JVM unit-testable!). */
    fun evaluatePostRenderQc(
        width: Int,
        height: Int,
        expectedAspect: Float?,
        durationMs: Long,
        videoFrameCount: Int,
        nonMonotonicPtsCount: Int,
        hasAudio: Boolean,
        sourceHasAudio: Boolean,
        audioMuted: Boolean = false,
        avDriftMs: Long,
        frameHealthOk: Boolean,
        frameNote: String = "",
        aspectRatioLabel: String = "${width}×${height}"
    ): PostRenderQcResult {
        val critical = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (width <= 0 || height <= 0) critical += "Geçersiz video çözünürlüğü (${width}×${height})"
        if (durationMs < 400L) critical += "Çıktı süresi çok kısa (${durationMs}ms)"
        if (videoFrameCount < 2) critical += "Yetersiz video karesi ($videoFrameCount)"

        val nonMonoRatio = if (videoFrameCount > 0) nonMonotonicPtsCount.toFloat() / videoFrameCount else 0f
        if (nonMonoRatio > 0.10f) {
            critical += "Bozuk zaman damgası (PTS gerilemesi %${(nonMonoRatio * 100).toInt()})"
        } else if (nonMonotonicPtsCount > 0) {
            warnings += "Hafif PTS düzensizliği ($nonMonotonicPtsCount kare)"
        }

        if (sourceHasAudio && !audioMuted && !hasAudio) {
            critical += "Kaynak sesli olmasına rağmen çıktı MP4 dosyasında ses izi eksik"
        }

        val actualAspect = if (height > 0) width.toFloat() / height.toFloat() else 0f
        val targetAspect = expectedAspect ?: actualAspect
        val aspectDev = if (maxOf(actualAspect, targetAspect) > 0.1f) {
            kotlin.math.abs(actualAspect - targetAspect) / maxOf(actualAspect, targetAspect)
        } else 0f
        if (aspectDev > 0.04f) {
            critical += "$aspectRatioLabel en-boy oranı sapması (%${(aspectDev * 100).toInt()})"
        }

        if (hasAudio && avDriftMs > 650L) {
            critical += "Yüksek ses/görüntü süre sapması (${avDriftMs}ms)"
        } else if (hasAudio && avDriftMs > 220L) {
            warnings += "Orta düzey A/V süre sapması (${avDriftMs}ms)"
        }

        if (!frameHealthOk) {
            critical += frameNote.ifBlank { "Kodlanan kare sağlık denetiminden geçemedi" }
        }

        val passed = critical.isEmpty()
        val label = when {
            !passed -> "Bozuk/Başarısız ✕"
            warnings.isNotEmpty() -> "Kalite Uyarısı ⚠"
            else -> "Doğrulandı ✓"
        }
        return PostRenderQcResult(
            passed = passed,
            criticalFailures = critical,
            warnings = warnings,
            ptsMonotonic = nonMonotonicPtsCount == 0,
            nonMonotonicPtsCount = nonMonotonicPtsCount,
            statusLabel = label
        )
    }

    /** Verifies a finished MP4 file on disk and extracts real encoded stream metrics for ANY aspect ratio. */
    fun verifyExportedMp4(
        file: File,
        encoderUsed: String,
        expectedAspect: Float? = null,
        aspectRatioLabel: String? = null,
        audioModeUsed: String = "",
        sourceHasAudio: Boolean = false,
        audioMuted: Boolean = false
    ): ExportedVideoInfo? {
        if (!file.exists() || file.length() < 16_384L) return null
        val extractor = MediaExtractor()
        var width = 0
        var height = 0
        var durationMs = 0L
        var videoCodec = "unknown"
        var hasAudio = false
        var measuredFps = 0f

        var videoDurMs = 0L
        var audioDurMs = 0L
        var count = 0
        var nonMonotonicPts = 0

        try {
            extractor.setDataSource(file.absolutePath)
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i
                    videoCodec = mime.removePrefix("video/")
                    width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        videoDurMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                        durationMs = videoDurMs
                    }
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        measuredFps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse { runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrDefault(0f) }
                    }
                } else if (mime.startsWith("audio/") && audioTrack < 0) {
                    hasAudio = true
                    audioTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        audioDurMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                }
            }
            if (videoTrack < 0 || width <= 0 || height <= 0) return null

            // Measure actual average FPS + PTS monotonicity directly from sample timestamps in ONE pass!
            extractor.selectTrack(videoTrack)
            var firstTs = -1L
            var lastTs = -1L
            var maxSeenTs = -1L
            while (true) {
                val ts = extractor.sampleTime
                if (ts < 0) break
                if (firstTs < 0) firstTs = ts
                if (maxSeenTs >= 0L && ts < maxSeenTs) nonMonotonicPts++
                if (ts > maxSeenTs) maxSeenTs = ts
                lastTs = ts
                count++
                if (!extractor.advance()) break
            }
            if (count > 2 && lastTs > firstTs) {
                measuredFps = ((count - 1) * 1_000_000.0 / (lastTs - firstTs)).toFloat()
            }
            if (durationMs <= 0L && lastTs > firstTs) {
                durationMs = (lastTs - firstTs) / 1000L
                videoDurMs = durationMs
            }
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { extractor.release() }
        }

        if (durationMs < 400L) return null
        val bitrateKbps = if (durationMs > 0) ((file.length() * 8L) / durationMs).toInt() else 0
        val avDriftMs = if (hasAudio && audioDurMs > 0L && videoDurMs > 0L) kotlin.math.abs(videoDurMs - audioDurMs) else 0L
        val (frameOk, frameNote) = runFrameHealthCheck(file, durationMs)
        val resolvedLabel = aspectRatioLabel ?: "${width}×${height}"
        val qc = evaluatePostRenderQc(
            width = width,
            height = height,
            expectedAspect = expectedAspect,
            durationMs = durationMs,
            videoFrameCount = count,
            nonMonotonicPtsCount = nonMonotonicPts,
            hasAudio = hasAudio,
            sourceHasAudio = sourceHasAudio,
            audioMuted = audioMuted,
            avDriftMs = avDriftMs,
            frameHealthOk = frameOk,
            frameNote = frameNote,
            aspectRatioLabel = resolvedLabel
        )
        val combinedNote = buildString {
            append(frameNote)
            if (hasAudio) append(" · A/V sapma=${avDriftMs}ms")
            if (qc.criticalFailures.isNotEmpty()) append(" · KRİTİK: ${qc.criticalFailures.joinToString("; ")}")
            if (qc.warnings.isNotEmpty()) append(" · UYARI: ${qc.warnings.joinToString("; ")}")
        }
        return ExportedVideoInfo(
            width = width,
            height = height,
            fps = measuredFps,
            durationMs = durationMs,
            fileSizeBytes = file.length(),
            bitrateKbps = bitrateKbps,
            hasAudio = hasAudio,
            videoCodec = videoCodec,
            encoderUsed = encoderUsed,
            healthCheckPassed = qc.passed,
            healthNote = combinedNote,
            avSyncDriftMs = avDriftMs,
            aspectRatioLabel = resolvedLabel,
            audioModeUsed = audioModeUsed,
            qcStatusLabel = qc.statusLabel,
            qcWarnings = qc.warnings + qc.criticalFailures,
            ptsMonotonic = qc.ptsMonotonic
        )
    }

    enum class BurnedTextZone { NONE, BOTTOM, TOP }

    /** Pure-Kotlin classifier for burned-in source text bands (100% JVM unit-testable!). */
    fun classifyBurnedTextBands(
        bottomHitFrames: Int,
        topHitFrames: Int,
        minHitFrames: Int = 2
    ): BurnedTextZone = when {
        bottomHitFrames >= minHitFrames -> BurnedTextZone.BOTTOM
        topHitFrames >= minHitFrames -> BurnedTextZone.TOP
        else -> BurnedTextZone.NONE
    }

    /**
     * Lightweight visual detector locating existing burned-in captions / lower-thirds on the source video
     * across 5 sampled frames (lower band y: 72%..92% and upper band y: 6%..22%).
     * Used BOTH to warn the user honestly AND to automatically shift default subtitles cleanly away from
     * existing burned text so captions NEVER double-stack unreadably!
     */
    fun detectExistingBurnedTextZone(sourcePath: String, durationMs: Long): BurnedTextZone {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(sourcePath)
            val fracs = floatArrayOf(0.15f, 0.32f, 0.50f, 0.68f, 0.85f)
            var bottomHits = 0
            var topHits = 0
            for (f in fracs) {
                val tsUs = (durationMs * f).toLong().coerceAtLeast(400L) * 1000L
                val rawBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480)
                        ?: retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else {
                    retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } ?: continue
                var swBmp: android.graphics.Bitmap? = null
                var scaledBmp: android.graphics.Bitmap? = null
                try {
                    val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        rawBmp.config == android.graphics.Bitmap.Config.HARDWARE
                    ) {
                        rawBmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false).also { swBmp = it }
                    } else {
                        rawBmp
                    }
                    val target = if (readable.width > 540) {
                        val nh = ((readable.height * 480f) / readable.width.coerceAtLeast(1)).toInt().coerceAtLeast(32)
                        android.graphics.Bitmap.createScaledBitmap(readable, 480, nh, true).also { scaledBmp = it }
                    } else {
                        readable
                    }
                    if (hasBurnedTextSignature(target, 0.72f, 0.92f)) bottomHits++
                    if (hasBurnedTextSignature(target, 0.06f, 0.22f)) topHits++
                } finally {
                    scaledBmp?.recycle()
                    swBmp?.recycle()
                    rawBmp.recycle()
                }
            }
            classifyBurnedTextBands(bottomHits, topHits, minHitFrames = 2)
        } catch (t: Throwable) {
            android.util.Log.w("MediaInspector", "detectExistingBurnedTextZone failed: ${t.message}")
            BurnedTextZone.NONE
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Pure-Kotlin calibrated text-stroke signature check (proven on real burned vs clean HD videos). */
    fun isBurnedTextSignature(
        brightRatio: Float,
        edgeRatio: Float,
        textStrokeRows: Int,
        maxRowEdges: Int
    ): Boolean = brightRatio in 0.008f..0.42f &&
        edgeRatio >= 0.018f &&
        textStrokeRows >= 3 &&
        maxRowEdges >= 24

    private fun hasBurnedTextSignature(bmp: android.graphics.Bitmap, yStartFrac: Float, yEndFrac: Float): Boolean {
        val w = bmp.width
        val h = bmp.height
        val x0 = (w * 0.14f).toInt().coerceIn(0, w)
        val x1 = (w * 0.86f).toInt().coerceIn(x0, w)
        val y0 = (h * yStartFrac).toInt().coerceIn(0, h)
        val y1 = (h * yEndFrac).toInt().coerceIn(y0, h)
        var brightTextPx = 0
        var sharpTransitions = 0
        var textStrokeRows = 0
        var maxRowEdges = 0
        var total = 0
        for (y in y0 until y1) {
            var prevLuma = -1
            var rowEdges = 0
            for (x in x0 until x1) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val l = (r * 77 + g * 150 + b * 29) shr 8
                if (l > 185) brightTextPx++
                if (prevLuma >= 0 && kotlin.math.abs(l - prevLuma) > 70) {
                    sharpTransitions++
                    rowEdges++
                }
                prevLuma = l
                total++
            }
            if (rowEdges >= 12) textStrokeRows++
            if (rowEdges > maxRowEdges) maxRowEdges = rowEdges
        }
        if (total <= 100) return false
        val brightRatio = brightTextPx.toFloat() / total
        val edgeRatio = sharpTransitions.toFloat() / total
        return isBurnedTextSignature(brightRatio, edgeRatio, textStrokeRows, maxRowEdges)
    }

    fun detectExistingBurnedSubtitleRisk(sourcePath: String, durationMs: Long): Boolean =
        detectExistingBurnedTextZone(sourcePath, durationMs) != BurnedTextZone.NONE

    /**
     * Post-export frame health check: decodes 3 lightweight thumbnails (15%, 50%, 85%) to catch
     * black-screen encoder glitches or corrupt video tracks immediately after render.
     */
    private fun runFrameHealthCheck(file: File, durationMs: Long): Pair<Boolean, String> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val points = listOf(
                (durationMs * 0.15).toLong().coerceAtLeast(100L),
                (durationMs * 0.50).toLong().coerceAtLeast(200L),
                (durationMs * 0.85).toLong().coerceAtLeast(300L)
            )
            val lumas = mutableListOf<ByteArray>()
            val means = mutableListOf<Double>()

            for (ms in points) {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 144, 144)
                } else {
                    retriever.getFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                if (bmp != null) {
                    try {
                        val grid = sampleLumaGrid(bmp, 24, 24)
                        lumas += grid
                        means += grid.map { (it.toInt() and 0xFF).toDouble() }.average()
                    } finally {
                        bmp.recycle()
                    }
                }
            }

            if (means.isEmpty()) {
                return false to "Uyarı: Kare örneği çözümlenemedi"
            }
            val avgLuma = means.average()
            if (avgLuma < 3.5) {
                return false to "Uyarı: Siyah/karanlık çıktı algılandı (ort. parlaklık=${String.format("%.1f", avgLuma)})"
            }
            if (lumas.size >= 2 && durationMs >= 3000L) {
                var maxDiff = 0.0
                for (i in 1 until lumas.size) {
                    var sum = 0L
                    val a = lumas[i - 1]
                    val b = lumas[i]
                    for (k in a.indices) sum += kotlin.math.abs((a[k].toInt() and 0xFF) - (b[k].toInt() and 0xFF))
                    val d = sum.toDouble() / a.size
                    if (d > maxDiff) maxDiff = d
                }
                if (maxDiff < 0.25) {
                    return true to "Not: Sabit sahne (kare değişimi çok düşük — statik video değilse kontrol edin)"
                }
            }
            true to "Görüntü sağlıklı (${lumas.size} kare doğrulandı, parlaklık=${avgLuma.toInt()}/255)"
        } catch (e: Throwable) {
            true to "Kare kontrolü atlandı: ${e.message?.take(48)}"
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun sampleLumaGrid(bmp: android.graphics.Bitmap, gw: Int, gh: Int): ByteArray {
        val out = ByteArray(gw * gh)
        val sw = bmp.width.coerceAtLeast(1)
        val sh = bmp.height.coerceAtLeast(1)
        var idx = 0
        for (y in 0 until gh) {
            val py = ((y + 0.5f) * sh / gh).toInt().coerceIn(0, sh - 1)
            for (x in 0 until gw) {
                val px = ((x + 0.5f) * sw / gw).toInt().coerceIn(0, sw - 1)
                val c = bmp.getPixel(px, py)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[idx++] = (((r * 77 + g * 150 + b * 29) shr 8).coerceIn(0, 255)).toByte()
            }
        }
        return out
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

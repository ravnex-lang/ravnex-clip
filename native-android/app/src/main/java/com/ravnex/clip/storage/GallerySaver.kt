package com.ravnex.clip.storage

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.ravnex.clip.ai.EditorAppIntegration
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.ai.OAuthPkceManager
import com.ravnex.clip.ai.SubscriptionService
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.subtitle.SubtitleParser
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class InstalledAppStatus(
    val installed: Boolean,
    val packageName: String?,
    val versionName: String?
)

data class ServiceReachabilityResult(
    val ok: Boolean,
    val httpCode: Int,
    val latencyMs: Long,
    val appStatus: InstalledAppStatus,
    val message: String
)

/**
 * Handles saving MP4 clips directly to Android Gallery (MediaStore Movies/RAVNEX Clip),
 * batch saving all clips, ZIP bundling (MP4 + SRT), Android ShareSheet, and real integration
 * with CapCut, Alight Motion, and consumer AI subscription apps.
 */
object GallerySaver {

    fun saveVideoToGallery(context: Context, videoFile: File, displayName: String): Uri {
        require(videoFile.exists() && videoFile.length() > 1024L) { "Kaydedilecek MP4 dosyası bulunamadı." }
        val cleanName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".mp4", ignoreCase = true)) it else "$it.mp4" }

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, cleanName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/RAVNEX Clip")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Galeri kaydı oluşturulamadı.")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(videoFile).use { input -> input.copyTo(out, 1 shl 17) }
            } ?: throw IllegalStateException("Galeri çıkış akışı açılamadı.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun saveImageToGallery(context: Context, imageFile: File, displayName: String): Uri {
        require(imageFile.exists() && imageFile.length() > 512L) { "Kaydedilecek kapak görseli bulunamadı." }
        val cleanName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".jpg", ignoreCase = true)) it else "$it.jpg" }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, cleanName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/RAVNEX Clip")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Kapak galeri kaydı oluşturulamadı.")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(imageFile).use { input -> input.copyTo(out, 1 shl 16) }
            } ?: throw IllegalStateException("Galeri çıkış akışı açılamadı.")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /**
     * V4.6 Consistent clip base file name (§6.A):
     * Uses `ravnex_part01_9x16` when Part numbering is enabled, otherwise preserves exact V4.5.2 `ravnex_clip_1_9x16`.
     */
    fun clipBaseFileName(clip: ClipCandidate): String {
        val part = clip.partNumber
        return if (part != null && part > 0) {
            "ravnex_part%02d_%s".format(part, clip.aspectRatio.fileTag)
        } else {
            "ravnex_clip_${clip.index}_${clip.aspectRatio.fileTag}"
        }
    }

    fun saveAllToGallery(context: Context, clips: List<ClipCandidate>): Int {
        var saved = 0
        val stamp = System.currentTimeMillis()
        for (clip in clips) {
            val f = clip.outputFile ?: continue
            if (!f.exists()) continue
            saveVideoToGallery(context, f, "${clipBaseFileName(clip)}_${stamp}.mp4")
            saved++
        }
        return saved
    }

    fun createBundleZip(context: Context, clips: List<ClipCandidate>): File {
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val zipFile = File(outDir, "ravnex_clips_${System.currentTimeMillis()}.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            val usedNames = mutableSetOf<String>()
            for (clip in clips) {
                val f = clip.outputFile ?: continue
                if (!f.exists()) continue
                var baseName = clipBaseFileName(clip)
                if (!usedNames.add(baseName)) {
                    baseName = "${baseName}_${clip.id.take(6)}"
                }
                zos.putNextEntry(ZipEntry("$baseName.mp4"))
                FileInputStream(f).use { it.copyTo(zos, 1 shl 16) }
                zos.closeEntry()

                // V4.6 §7.A: Subtitle OFF MUST NOT auto-export subtitle sidecar files; active modes honor TranslationDisplayMode!
                if (clip.subtitleStyle.enabled && clip.subtitles.isNotEmpty()) {
                    val srt = SubtitleParser.toSrtForMode(
                        cues = clip.subtitles,
                        mode = clip.subtitleStyle.translationMode,
                        allowOriginalFallbackOnMissingTranslation = false
                    )
                    if (srt.isNotBlank()) {
                        zos.putNextEntry(ZipEntry("$baseName.srt"))
                        zos.write(srt.toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    }

                    val vtt = SubtitleParser.toVttForMode(
                        cues = clip.subtitles,
                        mode = clip.subtitleStyle.translationMode,
                        allowOriginalFallbackOnMissingTranslation = false
                    )
                    if (vtt.trim() != "WEBVTT") {
                        zos.putNextEntry(ZipEntry("$baseName.vtt"))
                        zos.write(vtt.toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    }
                }
                clip.coverImageFile?.takeIf { it.exists() }?.let { cov ->
                    zos.putNextEntry(ZipEntry("${baseName}_cover.jpg"))
                    FileInputStream(cov).use { it.copyTo(zos, 1 shl 16) }
                    zos.closeEntry()
                }
                clip.seo?.let { seo ->
                    val txt = buildString {
                        clip.resolvedPartLabel?.let { appendLine("Bölüm: $it") }
                        appendLine("Format: ${clip.aspectRatio.labelTr} (${clip.outputWidth}×${clip.outputHeight})")
                        appendLine("Platform: ${seo.platform.labelTr}")
                        appendLine("Ana Başlık: ${seo.primaryTitle}")
                        appendLine("Alternatifler: ${seo.alternativeTitles.joinToString(" | ")}")
                        appendLine("Açıklama:\n${seo.description}")
                        appendLine("Hashtagler: ${seo.hashtags.joinToString(" ")}")
                        appendLine("YouTube Etiketleri: ${seo.youtubeTags.joinToString(", ")}")
                        appendLine("Kapak Metni: ${seo.coverHeadline}")
                        appendLine("Tahmini İzlenme Tutma: ${seo.estimatedRetentionLabel}")
                        appendLine("Kaynak: ${seo.generatedBy}")
                    }
                    zos.putNextEntry(ZipEntry("${baseName}_seo.txt"))
                    zos.write(txt.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
        return zipFile
    }

    fun writeClipSrt(context: Context, clip: ClipCandidate): File {
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val srtFile = File(outDir, "${clipBaseFileName(clip)}.srt")
        val content = SubtitleParser.toSrtForMode(
            cues = clip.subtitles,
            mode = clip.subtitleStyle.translationMode,
            allowOriginalFallbackOnMissingTranslation = false
        )
        srtFile.writeText(content, Charsets.UTF_8)
        return srtFile
    }

    fun writeClipVtt(context: Context, clip: ClipCandidate): File {
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val vttFile = File(outDir, "${clipBaseFileName(clip)}.vtt")
        val content = SubtitleParser.toVttForMode(
            cues = clip.subtitles,
            mode = clip.subtitleStyle.translationMode,
            allowOriginalFallbackOnMissingTranslation = false
        )
        vttFile.writeText(content, Charsets.UTF_8)
        return vttFile
    }

    fun contentUriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun shareFile(context: Context, file: File, mime: String, chooserTitle: String) {
        val uri = contentUriFor(context, file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(chooserTitle, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun detectInstalledApp(context: Context, packages: List<String>): InstalledAppStatus {
        val pm = context.packageManager
        for (pkg in packages) {
            try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                return InstalledAppStatus(true, pkg, info.versionName)
            } catch (_: PackageManager.NameNotFoundException) {
            }
        }
        return InstalledAppStatus(false, null, null)
    }

    /** Backwards-compatible wrapper routing through V2 ExternalIntegrations verified transfer. */
    fun sendClipToEditorApp(context: Context, editor: EditorAppIntegration, videoFile: File): Boolean {
        val res = com.ravnex.clip.integrations.ExternalIntegrations.transferClipToEditor(context, editor, videoFile)
        if (res.status == com.ravnex.clip.integrations.TransferStatus.APP_NOT_INSTALLED) {
            com.ravnex.clip.integrations.ExternalIntegrations.openPlayStoreOrWeb(context, editor)
            return false
        }
        return res.status == com.ravnex.clip.integrations.TransferStatus.TRANSFERRED_DIRECT
    }

    /** Real network + local app test for consumer subscription bridges (Google AI Pro, ChatGPT Plus, Claude Web, Flow). */
    fun testSubscriptionService(context: Context, service: SubscriptionService): ServiceReachabilityResult {
        val appStatus = detectInstalledApp(context, service.androidPackages)
        val started = System.currentTimeMillis()
        return try {
            val req = Request.Builder()
                .url(service.webUrl)
                .head()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36")
                .build()
            ModelCatalog.defaultClient().newCall(req).execute().use { resp ->
                val ms = System.currentTimeMillis() - started
                val ok = resp.code in 200..403 // 403/302 on HEAD confirms live TLS endpoint reachable
                val appNote = if (appStatus.installed) "Uygulama yüklü (v${appStatus.versionName ?: "?"})" else "Web tarayıcı üzerinden açılır"
                ServiceReachabilityResult(
                    ok = ok,
                    httpCode = resp.code,
                    latencyMs = ms,
                    appStatus = appStatus,
                    message = "Erişilebilir (HTTP ${resp.code}, ${ms} ms) · $appNote"
                )
            }
        } catch (e: Exception) {
            ServiceReachabilityResult(
                ok = false,
                httpCode = 0,
                latencyMs = System.currentTimeMillis() - started,
                appStatus = appStatus,
                message = "Ağ erişim hatası: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /** Copies prompt to clipboard and opens the consumer subscription app or Chrome Custom Tab. */
    fun openSubscriptionBridge(
        context: Context,
        service: SubscriptionService,
        promptToCopy: String?,
        pkceManager: OAuthPkceManager
    ) {
        if (!promptToCopy.isNullOrBlank()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("RAVNEX Clip Prompt", promptToCopy))
        }
        val appStatus = detectInstalledApp(context, service.androidPackages)
        if (appStatus.installed && appStatus.packageName != null) {
            val launch = context.packageManager.getLaunchIntentForPackage(appStatus.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(launch); return }
            }
        }
        pkceManager.openUrl(context, service.webUrl)
    }
}

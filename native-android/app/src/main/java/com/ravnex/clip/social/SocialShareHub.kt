package com.ravnex.clip.social

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.storage.GallerySaver
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PlatformPublishSpec(
    val platform: TargetPlatform,
    val directApiStatusTr: String,
    val officialRequirementsTr: String,
    val supportsOptionalDirectUpload: Boolean
)

data class SharePackageResult(
    val ok: Boolean,
    val usedDirectApp: Boolean,
    val clipboardCopied: Boolean,
    val galleryUri: Uri?,
    val messageTr: String
)

data class YouTubeUploadResult(
    val ok: Boolean,
    val videoId: String? = null,
    val watchUrl: String? = null,
    val httpCode: Int = 0,
    val messageTr: String,
    val thumbnailUploaded: Boolean = false,
    val uploadSessionUrl: String? = null,
    val networkDroppedMidUpload: Boolean = false
)

/**
 * Social Media Publishing Hub (Section 8):
 *  - Honest disclosure of official 2026 API / review / account / pricing requirements for
 *    YouTube Shorts, TikTok, Instagram Reels, Facebook Reels, and X.
 *  - 1-tap Share Package for EVERY platform: formats SEO Title + Description + Hashtags into
 *    clipboard, guarantees MediaStore Gallery URI, and opens the platform app with verified
 *    video Intent + ClipData + URI read grant (never claims fake direct auto-publish!).
 *  - Optional REAL YouTube Data API v3 Resumable Upload (only when user supplies an OAuth
 *    access token with youtube.upload scope AND explicitly confirms publishing).
 */
object SocialShareHub {

    val platformSpecs: List<PlatformPublishSpec> = listOf(
        PlatformPublishSpec(
            platform = TargetPlatform.YOUTUBE_SHORTS,
            directApiStatusTr = "Resmi Data API v3 (OAuth youtube.upload) + Tek Dokunuş Paylaşım Paketi",
            officialRequirementsTr = "Doğrudan API yüklemesi Google OAuth erişim belirteci gerektirir; doğrulanmamış uygulamalarda yüklenen videolar Google politikası gereği 'Gizli (Private)' başlar. Hesap bağlamadan da Tek Dokunuş Paylaşım Paketi ile YouTube uygulamasına anında aktarabilirsiniz.",
            supportsOptionalDirectUpload = true
        ),
        PlatformPublishSpec(
            platform = TargetPlatform.TIKTOK,
            directApiStatusTr = "Tek Dokunuş Paylaşım Paketi (Doğrudan API Geliştirici Onayı Gerektirir)",
            officialRequirementsTr = "TikTok Content Posting API (video.publish) kurumsal geliştirici uygulaması ve TikTok inceleme/onay süreci gerektirir; onaysız uygulamalar yalnızca taslak/özel modda kısıtlanır. Paylaşım Paketi başlık/etiketleri kopyalayıp videoyu doğrudan TikTok'a açar.",
            supportsOptionalDirectUpload = false
        ),
        PlatformPublishSpec(
            platform = TargetPlatform.INSTAGRAM_REELS,
            directApiStatusTr = "Tek Dokunuş Paylaşım Paketi (Graph API İşletme Hesabı + Sunucu URL Gerektirir)",
            officialRequirementsTr = "Instagram Graph API Reels yayını İşletme/İçerik Üretici hesabı, bağlı Facebook Sayfası, Meta App Review ve videonun herkese açık HTTPS sunucuda barındırılmasını şart koşar. Paylaşım Paketi ek sunucu olmadan videoyu ve açıklamayı anında Instagram'a aktarır.",
            supportsOptionalDirectUpload = false
        ),
        PlatformPublishSpec(
            platform = TargetPlatform.INSTAGRAM_FEED,
            directApiStatusTr = "Tek Dokunuş Paylaşım Paketi (4:5 veya 1:1 Akış Biçimi)",
            officialRequirementsTr = "Instagram akış videoları (4:5 1080×1350 veya 1:1 1080×1080) resmi uygulama üzerinden doğrudan paylaşılır; Graph API doğrudan yayını İşletme hesabı ve sunucu URL şartı arar.",
            supportsOptionalDirectUpload = false
        ),
        PlatformPublishSpec(
            platform = TargetPlatform.YOUTUBE_LANDSCAPE,
            directApiStatusTr = "Resmi Data API v3 (OAuth youtube.upload) + Tek Dokunuş Paylaşım Paketi",
            officialRequirementsTr = "Standart yatay 16:9 YouTube videoları için 1920×1080 ve üzeri önerilir. Google OAuth belirteci eklenirse onaylı doğrudan yükleme, aksi halde Tek Dokunuş Paylaşım Paketi çalışır.",
            supportsOptionalDirectUpload = true
        ),
        PlatformPublishSpec(
            platform = TargetPlatform.FACEBOOK_REELS,
            directApiStatusTr = "Tek Dokunuş Paylaşım Paketi (Meta Graph API Sayfa İzni Gerektirir)",
            officialRequirementsTr = "Facebook Reels API kişisel profiller yerine yönetilen Sayfalar + Meta App Review gerektirir. Paylaşım Paketi videoyu ve SEO metnini doğrudan Facebook uygulamasına hazırlar.",
            supportsOptionalDirectUpload = false
        ),
        PlatformPublishSpec(
            platform = TargetPlatform.X_VIDEO,
            directApiStatusTr = "Tek Dokunuş Paylaşım Paketi (X Medya API Ücretli Katman Gerektirir)",
            officialRequirementsTr = "X (Twitter) v2 medya yükleme API'si ücretsiz katmanda çok kısıtlıdır veya ücretli geliştirici paketi ister. Paylaşım Paketi ücret gerektirmeden videoyu ve metni doğrudan X uygulamasına aktarır.",
            supportsOptionalDirectUpload = false
        )
    )

    fun buildFormattedCaption(clip: ClipCandidate, platform: TargetPlatform): String {
        val seo = clip.seo
        return if (seo != null) {
            buildString {
                append(seo.primaryTitle)
                if (seo.description.isNotBlank()) {
                    append("\n\n")
                    append(seo.description)
                }
                val tagsLine = seo.hashtags.joinToString(" ")
                if (tagsLine.isNotBlank() && tagsLine !in seo.description) {
                    append("\n\n")
                    append(tagsLine)
                }
            }.trim()
        } else {
            val tag = when (platform) {
                TargetPlatform.YOUTUBE_SHORTS -> "#Shorts"
                TargetPlatform.YOUTUBE_LANDSCAPE -> "#YouTube"
                TargetPlatform.TIKTOK -> "#TikTok"
                TargetPlatform.INSTAGRAM_REELS -> "#Reels"
                TargetPlatform.INSTAGRAM_FEED -> "#Instagram"
                TargetPlatform.FACEBOOK_REELS -> "#FacebookReels"
                TargetPlatform.X_VIDEO -> "#Video"
            }
            "${clip.title}\n\n$tag"
        }
    }

    /**
     * Copies formatted SEO title/description/hashtags to clipboard, ensures MediaStore Gallery URI,
     * and launches the target social platform app (or Android ShareSheet fallback).
     */
    fun launchSharePackage(
        context: Context,
        platform: TargetPlatform,
        clip: ClipCandidate
    ): SharePackageResult {
        val videoFile = clip.outputFile
        if (videoFile == null || !videoFile.exists()) {
            return SharePackageResult(false, false, false, null, "Paylaşılacak MP4 klibi henüz hazır değil.")
        }

        val caption = buildFormattedCaption(clip, platform)
        val copied = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("${platform.labelTr} Açıklama", caption))
            true
        }.getOrDefault(false)

        val mediaUri = clip.exportInfo?.savedGalleryUri
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: runCatching {
                GallerySaver.saveVideoToGallery(context, videoFile, "ravnex_${platform.id}_clip${clip.index}_${System.currentTimeMillis()}.mp4")
            }.getOrElse {
                GallerySaver.contentUriFor(context, videoFile)
            }

        val installed = GallerySaver.detectInstalledApp(context, platform.androidPackages)
        if (installed.installed && installed.packageName != null) {
            val pkg = installed.packageName
            val directIntent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                `package` = pkg
                putExtra(Intent.EXTRA_STREAM, mediaUri)
                putExtra(Intent.EXTRA_TEXT, caption)
                putExtra(Intent.EXTRA_SUBJECT, clip.seo?.primaryTitle ?: clip.title)
                clipData = ClipData.newRawUri("RAVNEX Clip", mediaUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pm = context.packageManager
            val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(directIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(directIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            val target = matches.firstOrNull { it.activityInfo?.exported != false }
            if (target?.activityInfo != null) {
                directIntent.component = ComponentName(target.activityInfo.packageName, target.activityInfo.name)
                runCatching { context.grantUriPermission(pkg, mediaUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val started = runCatching { context.startActivity(directIntent); true }.getOrDefault(false)
                if (started) {
                    return SharePackageResult(
                        ok = true,
                        usedDirectApp = true,
                        clipboardCopied = copied,
                        galleryUri = mediaUri,
                        messageTr = "${platform.labelTr} uygulaması video ile açıldı ✓ Başlık + açıklama + etiketler panoya kopyalandı."
                    )
                }
            }
        }

        // Fallback to Android system chooser with MediaStore URI + prefilled caption text
        val chooser = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, mediaUri)
            putExtra(Intent.EXTRA_TEXT, caption)
            putExtra(Intent.EXTRA_SUBJECT, clip.seo?.primaryTitle ?: clip.title)
            clipData = ClipData.newRawUri("RAVNEX Clip", mediaUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(chooser, "${platform.labelTr} ile Paylaş").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SharePackageResult(
                ok = true,
                usedDirectApp = false,
                clipboardCopied = copied,
                galleryUri = mediaUri,
                messageTr = "Paylaşım menüsü açıldı (başlık ve etiketler panoya kopyalandı, video Galeri > Movies/RAVNEX Clip'e kaydedildi)."
            )
        }.getOrElse {
            SharePackageResult(false, false, copied, mediaUri, "Paylaşım başlatılamadı: ${it.message}")
        }
    }

    /**
     * Real YouTube Data API v3 Resumable Video Upload.
     * ONLY called after explicit user confirmation dialog. NEVER fabricates upload success!
     */
    fun uploadToYouTubeShorts(
        accessToken: String,
        videoFile: File,
        title: String,
        description: String,
        tags: List<String>,
        privacyStatus: String = "private",
        publishAtIsoUtc: String? = null,
        coverImageFile: File? = null,
        uploadBaseUrl: String = "https://www.googleapis.com/upload/youtube/v3",
        httpClient: okhttp3.OkHttpClient = ModelCatalog.defaultClient(),
        onProgress: (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): YouTubeUploadResult {
        if (accessToken.isBlank()) {
            return YouTubeUploadResult(false, messageTr = "YouTube OAuth erişim belirteci girilmedi.")
        }
        if (!videoFile.exists() || videoFile.length() < 4096L) {
            return YouTubeUploadResult(false, messageTr = "Yüklenecek MP4 dosyası bulunamadı.")
        }
        val cleanPublishAt = publishAtIsoUtc?.trim()?.takeIf { it.isNotBlank() }
        // YouTube Data API v3 requires privacyStatus = "private" whenever status.publishAt is supplied!
        val safePrivacy = if (cleanPublishAt != null) "private"
        else privacyStatus.lowercase().takeIf { it in setOf("private", "unlisted", "public") } ?: "private"
        val cleanTitle = title.trim().ifBlank { "RAVNEX Clip Short" }.take(100)
        val cleanDesc = if ("#Shorts" in description) description else "$description\n\n#Shorts".trim()

        val statusObj = JSONObject()
            .put("privacyStatus", safePrivacy)
            .put("selfDeclaredMadeForKids", false)
        if (cleanPublishAt != null) {
            statusObj.put("publishAt", cleanPublishAt)
        }

        val metadata = JSONObject()
            .put("snippet", JSONObject()
                .put("title", cleanTitle)
                .put("description", cleanDesc.take(4900))
                .put("tags", JSONArray(tags.take(15)))
                .put("categoryId", "22"))
            .put("status", statusObj)

        val baseClean = uploadBaseUrl.trimEnd('/')
        var capturedSessionUrl: String? = null
        return try {
            // Step 1: Initiate resumable upload session
            val initReq = Request.Builder()
                .url("$baseClean/videos?uploadType=resumable&part=snippet,status")
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .header("X-Upload-Content-Length", videoFile.length().toString())
                .header("X-Upload-Content-Type", "video/mp4")
                .post(metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()

            val uploadUrl = httpClient.newCall(initReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty().take(240)
                    return YouTubeUploadResult(
                        ok = false,
                        httpCode = resp.code,
                        messageTr = "YouTube yükleme oturumu reddedildi (HTTP ${resp.code}): $body"
                    )
                }
                resp.header("Location")
            } ?: return YouTubeUploadResult(false, messageTr = "YouTube resumable upload URL'si alınamadı.")
            capturedSessionUrl = uploadUrl

            // Step 2: Stream MP4 bytes directly to the resumable upload URL with real progress callback!
            val totalLen = videoFile.length()
            val progressBody = object : okhttp3.RequestBody() {
                override fun contentType() = "video/mp4".toMediaType()
                override fun contentLength(): Long = totalLen
                override fun writeTo(sink: okio.BufferedSink) {
                    val buf = ByteArray(64 * 1024)
                    var uploaded = 0L
                    videoFile.inputStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            sink.write(buf, 0, read)
                            uploaded += read
                            onProgress(uploaded, totalLen)
                        }
                    }
                }
            }
            val putReq = Request.Builder()
                .url(uploadUrl)
                .header("Content-Type", "video/mp4")
                .put(progressBody)
                .build()

            val videoId: String = httpClient.newCall(putReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return YouTubeUploadResult(
                        ok = false,
                        httpCode = resp.code,
                        uploadSessionUrl = uploadUrl,
                        messageTr = "YouTube video yüklemesi başarısız (HTTP ${resp.code}): ${raw.take(240)}"
                    )
                }
                val parsedId = runCatching { JSONObject(raw).optString("id", "") }.getOrDefault("")
                if (parsedId.isBlank()) {
                    return YouTubeUploadResult(false, httpCode = resp.code, uploadSessionUrl = uploadUrl, messageTr = "YouTube yanıtında video kimliği doğrulanamadı.")
                }
                parsedId
            }

            // Step 3 (Optional): Upload custom cover thumbnail via official thumbnails.set endpoint
            var thumbOk = false
            if (coverImageFile != null && coverImageFile.isFile && coverImageFile.length() in 1024L..(2L * 1024L * 1024L)) {
                val thumbMime = if (coverImageFile.name.endsWith(".png", ignoreCase = true)) "image/png" else "image/jpeg"
                val thumbReq = Request.Builder()
                    .url("$baseClean/thumbnails/set?videoId=$videoId&uploadType=media")
                    .header("Authorization", "Bearer ${accessToken.trim()}")
                    .header("Content-Type", thumbMime)
                    .post(coverImageFile.asRequestBody(thumbMime.toMediaType()))
                    .build()
                thumbOk = runCatching {
                    httpClient.newCall(thumbReq).execute().use { it.isSuccessful }
                }.getOrDefault(false)
            }

            val url = "https://youtube.com/shorts/$videoId"
            val schedNote = if (cleanPublishAt != null) " · Zamanlandı: $cleanPublishAt" else ""
            val thumbNote = if (thumbOk) " · Kapak yüklendi" else ""
            YouTubeUploadResult(
                ok = true,
                videoId = videoId,
                watchUrl = url,
                httpCode = 200,
                thumbnailUploaded = thumbOk,
                uploadSessionUrl = uploadUrl,
                messageTr = "YouTube'a yüklendi ($safePrivacy$schedNote$thumbNote) ✓ ID: $videoId"
            )
        } catch (e: Exception) {
            YouTubeUploadResult(
                ok = false,
                uploadSessionUrl = capturedSessionUrl,
                networkDroppedMidUpload = capturedSessionUrl != null,
                messageTr = "YouTube yükleme ağ hatası: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }
}

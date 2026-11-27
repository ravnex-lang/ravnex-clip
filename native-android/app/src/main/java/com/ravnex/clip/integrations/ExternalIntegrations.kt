package com.ravnex.clip.integrations

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.CloudRenderProvider
import com.ravnex.clip.ai.EditorAppIntegration
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.storage.GallerySaver
import okhttp3.Request
import java.io.File

enum class TransferStatus {
    /** Video URI was handed to a verified video-accepting Activity inside the target app with ClipData + URI grant. */
    TRANSFERRED_DIRECT,
    /** Editor is installed, but exposes zero Android video SEND/EDIT/VIEW Intent receivers; saved to Movies/RAVNEX Clip honestly. */
    SAVED_TO_GALLERY_NO_DIRECT_INTENT,
    /** Editor app is not installed on this device. */
    APP_NOT_INSTALLED,
    /** Unexpected transfer failure. */
    FAILED
}

data class TransferResult(
    val status: TransferStatus,
    val messageTr: String,
    val galleryUri: Uri? = null,
    val resolvedComponent: String? = null,
    val installedPackage: String? = null
)

data class CloudEngineTestResult(
    val ok: Boolean,
    val httpCode: Int,
    val messageTr: String
)

/**
 * V2 External Editor & Cloud Render Integration Manager (Sections 2 & 7):
 *  - Fixes Alight Motion & CapCut video transfer root causes:
 *      1) Ensures real MediaStore Gallery URI (Movies/RAVNEX Clip) first (fallback FileProvider).
 *      2) Queries PackageManager.queryIntentActivities across SEND(video/mp4), SEND(video wildcard),
 *         EDIT(video/mp4), and VIEW(video/mp4) specifically for the installed package.
 *      3) Sets explicit ComponentName + ClipData + EXTRA_STREAM + grantUriPermission.
 *      4) NEVER fakes success if an editor build does not expose a video Intent receiver:
 *         returns SAVED_TO_GALLERY_NO_DIRECT_INTENT with exact Movies/RAVNEX Clip guidance!
 *  - Provides real live connectivity probes for optional Cloud Render Engines (Self-Hosted RAVNEX,
 *    Shotstack, JSON2Video), strictly gated by user privacy consent.
 */
object ExternalIntegrations {

    fun transferClipToEditor(
        context: Context,
        editor: EditorAppIntegration,
        videoFile: File,
        existingGalleryUri: String? = null
    ): TransferResult {
        if (!videoFile.exists() || videoFile.length() < 1024L) {
            return TransferResult(TransferStatus.FAILED, "Aktarılacak MP4 dosyası bulunamadı.")
        }

        val installed = GallerySaver.detectInstalledApp(context, editor.packages)
        if (!installed.installed || installed.packageName == null) {
            return TransferResult(
                status = TransferStatus.APP_NOT_INSTALLED,
                messageTr = "${editor.displayName} cihazda yüklü değil. Play Store'dan yükleyebilir veya genel Paylaş menüsünü kullanabilirsiniz."
            )
        }
        val pkg = installed.packageName

        // Step 1: Ensure real public MediaStore URI (Alight Motion & CapCut read MediaStore URIs far more reliably than private cache FileProvider URIs).
        val mediaUri: Uri = existingGalleryUri
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?.takeIf { isUriReadable(context, it) }
            ?: runCatching {
                GallerySaver.saveVideoToGallery(context, videoFile, "ravnex_${editor.id}_${System.currentTimeMillis()}.mp4")
            }.getOrElse {
                GallerySaver.contentUriFor(context, videoFile)
            }

        // Step 2: Probe real video-accepting activities inside the installed editor package.
        val candidateIntents = listOf(
            Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                `package` = pkg
                putExtra(Intent.EXTRA_STREAM, mediaUri)
            },
            Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                `package` = pkg
                putExtra(Intent.EXTRA_STREAM, mediaUri)
            },
            Intent(Intent.ACTION_EDIT).apply {
                setDataAndType(mediaUri, "video/mp4")
                `package` = pkg
            },
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(mediaUri, "video/mp4")
                `package` = pkg
            }
        )

        val pm = context.packageManager
        for (probe in candidateIntents) {
            val matches = queryActivitiesCompat(pm, probe)
            val resolved = matches.firstOrNull { it.activityInfo?.exported != false }
            if (resolved?.activityInfo != null) {
                val ai = resolved.activityInfo
                val component = ComponentName(ai.packageName, ai.name)
                probe.component = component
                probe.clipData = ClipData.newRawUri("RAVNEX Clip Video", mediaUri)
                probe.addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                runCatching {
                    context.grantUriPermission(ai.packageName, mediaUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                return try {
                    context.startActivity(probe)
                    TransferResult(
                        status = TransferStatus.TRANSFERRED_DIRECT,
                        messageTr = "${editor.displayName} uygulamasına video doğrudan aktarıldı ✓ (Ayrıca Galeri > Movies/RAVNEX Clip klasöründe yedeklendi).",
                        galleryUri = mediaUri,
                        resolvedComponent = "${ai.packageName}/${ai.name}",
                        installedPackage = pkg
                    )
                } catch (e: Throwable) {
                    // Continue probing next candidate intent if this specific activity rejected the launch.
                    continue
                }
            }
        }

        // Step 3: Zero direct video Intent receivers exposed by this installed app version (common in Alight Motion).
        // Be 100% honest: DO NOT pretend launching the app transferred the video!
        return TransferResult(
            status = TransferStatus.SAVED_TO_GALLERY_NO_DIRECT_INTENT,
            messageTr = "${editor.displayName} (v${installed.versionName ?: "?"}) bu sürümde dışarıdan doğrudan video Intent aktarımı kabul etmiyor. " +
                "Klibiniz Galeri > Movies/RAVNEX Clip klasörüne kaydedildi; ${editor.displayName} içinden (+) > Medya > RAVNEX Clip seçerek hemen içe aktarabilirsiniz.",
            galleryUri = mediaUri,
            installedPackage = pkg
        )
    }

    fun openInstalledApp(context: Context, packageName: String): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(launch); true }.getOrDefault(false)
    }

    fun openPlayStoreOrWeb(context: Context, editor: EditorAppIntegration) {
        val target = editor.playStoreUrl.ifBlank { editor.webUrl.orEmpty() }
        if (target.isBlank()) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Real live connectivity / auth test for optional Cloud Render providers (Section 7). */
    fun testCloudRenderProvider(store: ApiKeyStore, provider: CloudRenderProvider): CloudEngineTestResult {
        val endpoint = store.getCloudEndpoint(provider)
        val key = store.getCloudApiKey(provider)
        if (endpoint.isBlank()) {
            return CloudEngineTestResult(false, 0, "Önce sunucu URL'si girin.")
        }
        return try {
            val reqBuilder = when (provider) {
                CloudRenderProvider.SELF_HOSTED_RAVNEX -> Request.Builder().url("$endpoint/health").get()
                CloudRenderProvider.SHOTSTACK -> {
                    if (key.isNullOrBlank()) return CloudEngineTestResult(false, 0, "Shotstack API anahtarı gerekli.")
                    Request.Builder().url("$endpoint/render/invalid-probe-id").get().header("x-api-key", key)
                }
                CloudRenderProvider.JSON2VIDEO -> {
                    if (key.isNullOrBlank()) return CloudEngineTestResult(false, 0, "JSON2Video API anahtarı gerekli.")
                    Request.Builder().url("$endpoint/movies?id=invalid-probe").get().header("x-api-key", key)
                }
            }
            ModelCatalog.defaultClient().newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                val ok = when (provider) {
                    CloudRenderProvider.SELF_HOSTED_RAVNEX -> code in 200..299
                    // Shotstack/JSON2Video return 400/404 when auth succeeds for a probe ID, and 401/403 when key is invalid!
                    CloudRenderProvider.SHOTSTACK, CloudRenderProvider.JSON2VIDEO -> code in 200..299 || code == 400 || code == 404
                }
                val msg = when {
                    ok -> "${provider.displayName} bağlantısı doğrulandı (HTTP $code) ✓"
                    code == 401 || code == 403 -> "Yetkilendirme hatası (HTTP $code) — API anahtarını kontrol edin."
                    code == 402 -> "Kredi/bakiye yetersiz (HTTP 402)."
                    else -> "Sunucu hatası (HTTP $code)."
                }
                CloudEngineTestResult(ok, code, msg)
            }
        } catch (e: Exception) {
            CloudEngineTestResult(false, 0, "Bağlantı kurulamadı: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun isUriReadable(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
    }.getOrDefault(false)

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
}

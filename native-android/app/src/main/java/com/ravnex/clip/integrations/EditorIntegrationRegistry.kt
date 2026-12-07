package com.ravnex.clip.integrations

import android.content.ClipData
import android.content.Context
import android.content.Intent
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.storage.GallerySaver
import com.ravnex.clip.subtitle.SubtitleStyleStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Strict L1 / L2 / L3 honest integration classification (§14). */
enum class IntegrationLevel(val code: String, val labelTr: String) {
    L1_WORKING_TRANSFER("L1", "L1 · Doğrulanmış Dosya & Intent Aktarımı"),
    L2_RAVNEX_MANIFEST("L2", "L2 · Açık RAVNEX Proje Manifestosu (.json)"),
    L3_OFFICIAL_API_CONTRACT("L3", "L3 · Resmi Bulut API Sözleşmesi (Opsiyonel / Yapılandırma Gerekli)")
}

enum class ContractStatus(val labelTr: String) {
    NOT_CONFIGURED("Yapılandırılmadı (OAuth / İstemci Anahtarı Yok)"),
    PLAN_REQUIRED("Ücretli / Pro / Kurumsal Plan Gerekli"),
    BACKEND_REQUIRED("Güvenli OAuth Aracı Sunucusu Gerekli"),
    UNSUPPORTED_PROPRIETARY_FORMAT("Kapalı/Özel Proje Formatı (Sahte XML/Proje Üretilmez)")
}

data class ThirdPartyEditorProfile(
    val id: String,
    val displayName: String,
    val packages: List<String>,
    val supportedAssetMimes: List<String>,
    val level: IntegrationLevel,
    val proprietaryProjectStatus: ContractStatus?,
    val playStoreUrl: String,
    val webUrl: String?,
    val honestStatusTr: String
)

data class ContractProbeResult(
    val providerId: String,
    val status: ContractStatus,
    val messageTr: String
)

/**
 * Complete L1 / L2 / L3 Third-Party Video Editor & Design Tool Integration Registry (§14).
 * Adds VN Video Editor, Node Video, and Photoshop Express alongside CapCut, Alight Motion, Adobe Express & Canva,
 * while strictly separating real L1 transfer, open L2 JSON project manifest, and unconfigured L3 cloud APIs!
 */
object EditorIntegrationRegistry {

    val allApps: List<ThirdPartyEditorProfile> = listOf(
        ThirdPartyEditorProfile(
            id = "capcut",
            displayName = "CapCut",
            packages = listOf("com.lemon.lvoverseas", "com.lemon.lv"),
            supportedAssetMimes = listOf("video/mp4", "image/jpeg", "image/png", "application/x-subrip"),
            level = IntegrationLevel.L1_WORKING_TRANSFER,
            proprietaryProjectStatus = ContractStatus.UNSUPPORTED_PROPRIETARY_FORMAT,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.lemon.lvoverseas",
            webUrl = "https://www.capcut.com",
            honestStatusTr = "L1: MediaStore/FileProvider MP4 + SRT aktarımı çalışır. CapCut özel proje formatı (.draft) kapalıdır; sahte proje dosyası uydurulmaz."
        ),
        ThirdPartyEditorProfile(
            id = "alight_motion",
            displayName = "Alight Motion",
            packages = listOf("com.alightcreative.motion"),
            supportedAssetMimes = listOf("video/mp4", "image/png", "image/jpeg"),
            level = IntegrationLevel.L1_WORKING_TRANSFER,
            proprietaryProjectStatus = ContractStatus.UNSUPPORTED_PROPRIETARY_FORMAT,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.alightcreative.motion",
            webUrl = null,
            honestStatusTr = "L1: Gerçek video Intent denetimi + Movies/RAVNEX Clip güvenli aktarım. Kapalı/özel Alight Motion XML/proje paketi uydurulmaz."
        ),
        ThirdPartyEditorProfile(
            id = "vn_editor",
            displayName = "VN Video Editor",
            packages = listOf("com.frontrow.vlog"),
            supportedAssetMimes = listOf("video/mp4", "image/jpeg", "image/png", "application/x-subrip"),
            level = IntegrationLevel.L1_WORKING_TRANSFER,
            proprietaryProjectStatus = ContractStatus.UNSUPPORTED_PROPRIETARY_FORMAT,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.frontrow.vlog",
            webUrl = "https://www.vlognow.me",
            honestStatusTr = "L1: MP4 + SRT + kapak görseli doğrulanmış URI & Paylaşım ile aktarılır; özel VN proje dosyası kapalıdır."
        ),
        ThirdPartyEditorProfile(
            id = "node_video",
            displayName = "Node Video",
            packages = listOf("com.shallwaystudio.nodevideo"),
            supportedAssetMimes = listOf("video/mp4", "image/png", "image/jpeg"),
            level = IntegrationLevel.L1_WORKING_TRANSFER,
            proprietaryProjectStatus = ContractStatus.UNSUPPORTED_PROPRIETARY_FORMAT,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.shallwaystudio.nodevideo",
            webUrl = null,
            honestStatusTr = "L1: MP4 + şeffaf kapak/PNG öğeleri güvenli Android URI/Galeri ile aktarılır."
        ),
        ThirdPartyEditorProfile(
            id = "photoshop_express",
            displayName = "Adobe Photoshop Express",
            packages = listOf("com.adobe.psmobile"),
            supportedAssetMimes = listOf("image/jpeg", "image/png"),
            level = IntegrationLevel.L1_WORKING_TRANSFER,
            proprietaryProjectStatus = null,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.adobe.psmobile",
            webUrl = "https://www.adobe.com/products/photoshop-express.html",
            honestStatusTr = "L1: Üretilen kapak görseli (JPG/PNG) doğrudan Photoshop Express'e veya Android Paylaşım menüsüne gönderilir."
        ),
        ThirdPartyEditorProfile(
            id = "canva",
            displayName = "Canva",
            packages = listOf("com.canva.editor"),
            supportedAssetMimes = listOf("video/mp4", "image/jpeg", "image/png"),
            level = IntegrationLevel.L3_OFFICIAL_API_CONTRACT,
            proprietaryProjectStatus = null,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.canva.editor",
            webUrl = "https://www.canva.com",
            honestStatusTr = "L1: MP4 & kapak aktarımı hazır. L3 Canva Connect API: OAuth istemci + Pro Autofill + aracı sunucu gerekir (yapılandırılmadı)."
        ),
        ThirdPartyEditorProfile(
            id = "adobe_express_firefly",
            displayName = "Adobe Express / Firefly",
            packages = listOf("com.adobe.spark.post"),
            supportedAssetMimes = listOf("video/mp4", "image/jpeg", "image/png"),
            level = IntegrationLevel.L3_OFFICIAL_API_CONTRACT,
            proprietaryProjectStatus = null,
            playStoreUrl = "https://play.google.com/store/apps/details?id=com.adobe.spark.post",
            webUrl = "https://new.express.adobe.com",
            honestStatusTr = "L1: MP4 & kapak aktarımı hazır. L3 Adobe Firefly / Express Embed API kurumsal kredi & web SDK gerektirir (yapılandırılmadı)."
        )
    )

    /** Generic L1 safe file transfer via FileProvider URI + MIME + READ grant + ShareSheet fallback. */
    fun shareAssetToAppOrChooser(
        context: Context,
        file: File,
        mimeType: String,
        targetPackages: List<String> = emptyList(),
        chooserTitle: String = "RAVNEX Clip Dosya Aktarımı"
    ): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        val uri = runCatching { GallerySaver.contentUriFor(context, file) }.getOrNull() ?: return false
        val installedPkg = if (targetPackages.isNotEmpty()) {
            GallerySaver.detectInstalledApp(context, targetPackages).takeIf { it.installed }?.packageName
        } else null

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("RAVNEX Asset", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (installedPkg != null) `package` = installedPkg
        }
        return runCatching {
            if (installedPkg != null) {
                context.grantUriPermission(installedPkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(intent)
            } else {
                context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            true
        }.getOrElse {
            runCatching {
                intent.`package` = null
                context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
    }
}

/**
 * L2 Open RAVNEX Editable Project Manifest Exporter (§14).
 * Exports clip ranges, crop keyframes, subtitles, watermark, audio settings, and asset paths into an open
 * versioned JSON manifest (`ravnex_project_manifest.json`) without fabricating closed proprietary project binaries!
 */
object RavnexProjectManifestExporter {

    const val SCHEMA_VERSION = 1

    fun buildManifestJson(clip: ClipCandidate): String = JSONObject().apply {
        put("format", "ravnex-clip-project-manifest")
        put("schemaVersion", SCHEMA_VERSION)
        put("exportedAtMs", System.currentTimeMillis())
        put("clipId", clip.id)
        put("title", clip.title)
        put("sourceDisplayName", clip.sourceDisplayName)
        put("sourceFingerprint", clip.sourceFingerprint)
        put("range", JSONObject().apply {
            put("startMs", clip.startMs)
            put("endMs", clip.endMs)
            put("durationMs", clip.durationMs)
        })
        put("framing", JSONObject().apply {
            put("requestedMode", clip.cropMode.name)
            put("resolvedMode", clip.resolvedCropMode.name)
            put("aspectRatio", clip.aspectRatio.name)
            put("outputWidth", clip.outputWidth)
            put("outputHeight", clip.outputHeight)
            put("keyframeCount", clip.cropTrack.size)
            put("keyframes", JSONArray().apply {
                clip.cropTrack.take(240).forEach { kf ->
                    put(JSONObject().apply {
                        put("timeMs", kf.timeMs)
                        put("centerX", kf.centerX.toDouble())
                        put("centerY", kf.centerY.toDouble())
                        put("zoom", kf.zoom.toDouble())
                        put("activeMode", (kf.activeMode ?: clip.resolvedCropMode).name)
                        put("interpolation", kf.interpolation.name)
                    })
                }
            })
        })
        put("subtitles", JSONObject().apply {
            put("timingOffsetMs", clip.subtitleTimingOffsetMs)
            put("style", SubtitleStyleStore.toJson(clip.subtitleStyle))
            put("cues", JSONArray().apply {
                clip.subtitles.forEach { c ->
                    put(JSONObject().apply {
                        put("id", c.id)
                        put("startMs", c.startMs)
                        put("endMs", c.endMs)
                        put("text", c.text)
                        c.translatedText?.let { put("translatedText", it) }
                    })
                }
            })
        })
        put("assets", JSONObject().apply {
            clip.outputFile?.let { mp4 ->
                put("videoPath", mp4.absolutePath)
                val srt = File(mp4.parentFile, "${mp4.nameWithoutExtension}.srt")
                if (srt.isFile) put("srtPath", srt.absolutePath)
                val vtt = File(mp4.parentFile, "${mp4.nameWithoutExtension}.vtt")
                if (vtt.isFile) put("vttPath", vtt.absolutePath)
            }
            clip.coverImageFile?.let { put("coverImagePath", it.absolutePath) }
        })
        put("proprietaryExportNote", "CapCut / Alight Motion / VN kapalı proje formatları desteklenmez; açık RAVNEX JSON manifestosu + MP4/SRT/PNG varlıkları sağlanır.")
    }.toString(2)

    fun exportManifestFile(clip: ClipCandidate, destFile: File): File {
        destFile.parentFile?.mkdirs()
        destFile.writeText(buildManifestJson(clip), Charsets.UTF_8)
        return destFile
    }

    data class ParsedRavnexManifest(
        val schemaVersion: Int,
        val clipId: String,
        val title: String,
        val sourceDisplayName: String,
        val startMs: Long,
        val endMs: Long,
        val aspectRatioName: String,
        val outputWidth: Int,
        val outputHeight: Int,
        val keyframeCount: Int,
        val subtitleCueCount: Int,
        val timingOffsetMs: Long,
        val videoPath: String?,
        val coverImagePath: String?
    )

    /** L2 Open Project Manifest Round-Trip Importer / Validator (A10). */
    fun importManifestJson(raw: String): ParsedRavnexManifest? = runCatching {
        val root = JSONObject(raw)
        if (root.optString("format", "") != "ravnex-clip-project-manifest") return@runCatching null
        val range = root.optJSONObject("range")
        val framing = root.optJSONObject("framing")
        val subs = root.optJSONObject("subtitles")
        val assets = root.optJSONObject("assets")
        val cuesArr = subs?.optJSONArray("cues")
        val kfArr = framing?.optJSONArray("keyframes")
        ParsedRavnexManifest(
            schemaVersion = root.optInt("schemaVersion", 1),
            clipId = root.optString("clipId", ""),
            title = root.optString("title", ""),
            sourceDisplayName = root.optString("sourceDisplayName", ""),
            startMs = range?.optLong("startMs", 0L) ?: 0L,
            endMs = range?.optLong("endMs", 0L) ?: 0L,
            aspectRatioName = framing?.optString("aspectRatio", "RATIO_9_16").orEmpty(),
            outputWidth = framing?.optInt("outputWidth", 1080) ?: 1080,
            outputHeight = framing?.optInt("outputHeight", 1920) ?: 1920,
            keyframeCount = kfArr?.length() ?: framing?.optInt("keyframeCount", 0) ?: 0,
            subtitleCueCount = cuesArr?.length() ?: 0,
            timingOffsetMs = subs?.optLong("timingOffsetMs", 0L) ?: 0L,
            videoPath = assets?.optString("videoPath", "")?.takeIf { it.isNotBlank() },
            coverImagePath = assets?.optString("coverImagePath", "")?.takeIf { it.isNotBlank() }
        )
    }.getOrNull()

    // --- V5 Clip -> Edit Open Project Manifest v2 (Multi-Clip Ecosystem Contract, Zero Secrets!) ---

    const val SCHEMA_VERSION_V2 = 2

    data class ParsedEcosystemManifestV2(
        val schemaVersion: Int,
        val projectId: String,
        val sourceAppId: String,
        val targetAppId: String,
        val sourceDisplayName: String,
        val sourceFingerprint: String,
        val clipCount: Int,
        val clipIds: List<String>,
        val audioProfile: String?,
        val watermarkText: String?,
        val containsSecrets: Boolean
    )

    fun buildEcosystemManifestV2Json(
        projectId: String,
        clips: List<ClipCandidate>,
        sourceDisplayName: String,
        sourceFingerprint: String,
        sourceAppId: String = "ravnex-clip",
        targetAppId: String = "ravnex-edit",
        audioProfile: String? = null,
        watermarkText: String? = null
    ): String = JSONObject().apply {
        put("format", "ravnex-ecosystem-project-manifest")
        put("schemaVersion", SCHEMA_VERSION_V2)
        put("exportedAtMs", System.currentTimeMillis())
        put("containsSecrets", false)
        put("projectId", projectId)
        put("sourceAppId", sourceAppId)
        put("targetAppId", targetAppId)
        put("source", JSONObject().apply {
            put("displayName", sourceDisplayName)
            put("sourceFingerprint", sourceFingerprint)
            put("relinkRequiredOnOtherDevice", true)
        })
        if (!audioProfile.isNullOrBlank()) put("audioProfile", audioProfile)
        if (!watermarkText.isNullOrBlank()) put("watermarkText", watermarkText)
        put("clips", JSONArray().apply {
            clips.forEachIndexed { idx, clip ->
                put(JSONObject().apply {
                    put("clipId", clip.id)
                    put("orderIndex", idx)
                    put("title", clip.title)
                    put("startMs", clip.startMs)
                    put("endMs", clip.endMs)
                    put("durationMs", clip.durationMs)
                    put("partNumber", clip.partNumber)
                    clip.resolvedPartLabel?.let { put("partLabel", it) }
                    clip.seriesId?.let { put("seriesId", it) }
                    put("aspectRatio", clip.aspectRatio.name)
                    put("outputWidth", clip.outputWidth)
                    put("outputHeight", clip.outputHeight)
                    put("requestedCropMode", clip.cropMode.name)
                    put("resolvedCropMode", clip.resolvedCropMode.name)
                    put("subtitleTimingOffsetMs", clip.subtitleTimingOffsetMs)
                    put("subtitleStyle", SubtitleStyleStore.toJson(clip.subtitleStyle))
                    put("subtitleCueCount", clip.subtitles.size)
                    put("keyframeCount", clip.cropTrack.size)
                })
            }
        })
    }.toString(2)

    fun importEcosystemManifestV2Json(raw: String): ParsedEcosystemManifestV2? = runCatching {
        val root = JSONObject(raw)
        if (root.optString("format", "") != "ravnex-ecosystem-project-manifest") return@runCatching null
        val src = root.optJSONObject("source")
        val clipsArr = root.optJSONArray("clips") ?: JSONArray()
        val ids = (0 until clipsArr.length()).mapNotNull { i ->
            clipsArr.optJSONObject(i)?.optString("clipId", "")?.takeIf { it.isNotBlank() }
        }
        ParsedEcosystemManifestV2(
            schemaVersion = root.optInt("schemaVersion", SCHEMA_VERSION_V2),
            projectId = root.optString("projectId", ""),
            sourceAppId = root.optString("sourceAppId", "ravnex-clip"),
            targetAppId = root.optString("targetAppId", "ravnex-edit"),
            sourceDisplayName = src?.optString("displayName", "").orEmpty(),
            sourceFingerprint = src?.optString("sourceFingerprint", "").orEmpty(),
            clipCount = clipsArr.length(),
            clipIds = ids,
            audioProfile = root.optString("audioProfile", "").takeIf { it.isNotBlank() },
            watermarkText = root.optString("watermarkText", "").takeIf { it.isNotBlank() },
            containsSecrets = root.optBoolean("containsSecrets", false)
        )
    }.getOrNull()
}

/** L3 Official Cloud Design API Contract Adapters (strictly truthful, ZERO hardcoded keys or fake automation!). */
object CanvaConnectContractAdapter {
    fun probeContract(clientId: String?, accessToken: String?, hasBackendBroker: Boolean): ContractProbeResult = when {
        !hasBackendBroker -> ContractProbeResult(
            "canva_connect",
            ContractStatus.BACKEND_REQUIRED,
            "Canva Connect API OAuth 2.0 istemci sırrı ve yönlendirme aracı sunucusu gerektirir (cihaz içinde gömülü sır kullanılmaz)."
        )
        clientId.isNullOrBlank() || accessToken.isNullOrBlank() -> ContractProbeResult(
            "canva_connect",
            ContractStatus.NOT_CONFIGURED,
            "Canva Connect istemci/OAuth bilgisi girilmedi. L1 Android dosya aktarımı hemen kullanılabilir."
        )
        else -> ContractProbeResult(
            "canva_connect",
            ContractStatus.PLAN_REQUIRED,
            "Canva Autofill şablon otomasyonu Canva Enterprise/Pro planı gerektirir; canlı uç nokta cihazda doğrulanmalıdır."
        )
    }
}

object AdobeFireflyContractAdapter {
    fun probeContract(clientId: String?, accessToken: String?): ContractProbeResult = when {
        clientId.isNullOrBlank() || accessToken.isNullOrBlank() -> ContractProbeResult(
            "adobe_firefly",
            ContractStatus.NOT_CONFIGURED,
            "Adobe Firefly / Creative Cloud geliştirici kimliği yapılandırılmadı (sıfır gömülü anahtar)."
        )
        else -> ContractProbeResult(
            "adobe_firefly",
            ContractStatus.PLAN_REQUIRED,
            "Adobe Firefly Video/Image API ücretli kurumsal kredi planı gerektirir; otomatik çağrı kullanıcı onayı olmadan yapılmaz."
        )
    }
}

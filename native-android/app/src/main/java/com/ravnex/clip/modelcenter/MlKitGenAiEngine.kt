package com.ravnex.clip.modelcenter

import android.content.Context
import android.os.Build
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.rewriting.RewriterOptions
import com.google.mlkit.genai.rewriting.Rewriting
import com.google.mlkit.genai.rewriting.RewritingRequest
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.SummarizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

enum class MlKitGenAiFeatureState(val labelTr: String) {
    AVAILABLE("Hazır (Cihaz İçi Çıkarım Aktif)"),
    DOWNLOADABLE("İndirilebilir (Sistem / AICore Destekli)"),
    DOWNLOADING("İndiriliyor…"),
    UNAVAILABLE("Bu Cihazda Desteklenmiyor")
}

data class MlKitGenAiProbeResult(
    val promptStatus: MlKitGenAiFeatureState,
    val summarizationStatus: MlKitGenAiFeatureState,
    val rewritingStatus: MlKitGenAiFeatureState,
    val baseModelName: String?,
    val summaryTr: String,
    val detailTr: String
) {
    val anyAvailable: Boolean
        get() = promptStatus == MlKitGenAiFeatureState.AVAILABLE ||
            summarizationStatus == MlKitGenAiFeatureState.AVAILABLE ||
            rewritingStatus == MlKitGenAiFeatureState.AVAILABLE

    val anyDownloadable: Boolean
        get() = promptStatus == MlKitGenAiFeatureState.DOWNLOADABLE ||
            summarizationStatus == MlKitGenAiFeatureState.DOWNLOADABLE ||
            rewritingStatus == MlKitGenAiFeatureState.DOWNLOADABLE
}

data class MlKitGenAiInferenceOutcome(
    val ok: Boolean,
    val text: String,
    val modelName: String,
    val errorDetail: String? = null
)

/**
 * REAL Official Google ML Kit GenAI On-Device Engine (A05):
 * Uses official Maven SDKs (`com.google.mlkit:genai-prompt:1.0.0-beta4`,
 * `com.google.mlkit:genai-summarization:1.0.0-beta1`, `com.google.mlkit:genai-rewriting:1.0.0-beta1`).
 *
 * Strictly truthful: runs REAL `checkStatus()` / `checkFeatureStatus()` against Android AICore / Gemini Nano.
 * On unsupported devices (or POCO/Xiaomi devices without AICore), reports UNAVAILABLE honestly without
 * fabricating fake offline LLM responses!
 */
object MlKitGenAiEngine {

    fun mapFeatureStatus(code: Int): MlKitGenAiFeatureState = when (code) {
        FeatureStatus.AVAILABLE -> MlKitGenAiFeatureState.AVAILABLE
        FeatureStatus.DOWNLOADABLE -> MlKitGenAiFeatureState.DOWNLOADABLE
        FeatureStatus.DOWNLOADING -> MlKitGenAiFeatureState.DOWNLOADING
        else -> MlKitGenAiFeatureState.UNAVAILABLE
    }

    suspend fun probeCapabilities(context: Context): MlKitGenAiProbeResult = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 34) {
            return@withContext MlKitGenAiProbeResult(
                promptStatus = MlKitGenAiFeatureState.UNAVAILABLE,
                summarizationStatus = MlKitGenAiFeatureState.UNAVAILABLE,
                rewritingStatus = MlKitGenAiFeatureState.UNAVAILABLE,
                baseModelName = null,
                summaryTr = "Android 14+ (API 34) gerekli",
                detailTr = "Bu cihaz API ${Build.VERSION.SDK_INT} çalıştırıyor; ML Kit GenAI / AICore en az Android 14 ister."
            )
        }

        var promptState = MlKitGenAiFeatureState.UNAVAILABLE
        var sumState = MlKitGenAiFeatureState.UNAVAILABLE
        var rewState = MlKitGenAiFeatureState.UNAVAILABLE
        var baseModel: String? = null
        val notes = mutableListOf<String>()

        // 1. Prompt API real status check
        runCatching {
            val client = Generation.getClient()
            try {
                promptState = mapFeatureStatus(client.checkStatus())
                if (promptState == MlKitGenAiFeatureState.AVAILABLE || promptState == MlKitGenAiFeatureState.DOWNLOADABLE) {
                    baseModel = runCatching { client.getBaseModelName() }.getOrNull()?.takeIf { it.isNotBlank() }
                }
            } finally {
                runCatching { client.close() }
            }
        }.onFailure { e -> notes += "Prompt: ${e.javaClass.simpleName}" }

        // 2. Summarization API real status check
        runCatching {
            val opts = SummarizerOptions.builder(context.applicationContext).build()
            val summarizer = Summarization.getClient(opts)
            try {
                sumState = mapFeatureStatus(summarizer.checkFeatureStatus().get())
                if (baseModel.isNullOrBlank() && sumState != MlKitGenAiFeatureState.UNAVAILABLE) {
                    baseModel = runCatching { summarizer.baseModelName.get() }.getOrNull()?.takeIf { it.isNotBlank() }
                }
            } finally {
                runCatching { summarizer.close() }
            }
        }.onFailure { e -> notes += "Özetleme: ${e.javaClass.simpleName}" }

        // 3. Rewriting API real status check
        runCatching {
            val opts = RewriterOptions.builder(context.applicationContext).build()
            val rewriter = Rewriting.getClient(opts)
            try {
                rewState = mapFeatureStatus(rewriter.checkFeatureStatus().get())
            } finally {
                runCatching { rewriter.close() }
            }
        }.onFailure { e -> notes += "Yeniden Yazım: ${e.javaClass.simpleName}" }

        val summary = when {
            promptState == MlKitGenAiFeatureState.AVAILABLE || sumState == MlKitGenAiFeatureState.AVAILABLE || rewState == MlKitGenAiFeatureState.AVAILABLE ->
                "ML Kit GenAI Hazır (${baseModel ?: "Gemini Nano"}) ✓"
            promptState == MlKitGenAiFeatureState.DOWNLOADABLE || sumState == MlKitGenAiFeatureState.DOWNLOADABLE || rewState == MlKitGenAiFeatureState.DOWNLOADABLE ->
                "ML Kit GenAI İndirilebilir (Cihaz Destekliyor)"
            promptState == MlKitGenAiFeatureState.DOWNLOADING || sumState == MlKitGenAiFeatureState.DOWNLOADING ->
                "ML Kit GenAI Modeli İndiriliyor…"
            else ->
                "Bu Cihazda ML Kit GenAI / AICore Desteklenmiyor"
        }
        val detail = buildString {
            append("Prompt: ${promptState.labelTr} · Özetleme: ${sumState.labelTr} · Yeniden Yazım: ${rewState.labelTr}")
            if (!baseModel.isNullOrBlank()) append(" · Model: $baseModel")
            if (notes.isNotEmpty()) append(" (${notes.joinToString(", ")})")
        }
        MlKitGenAiProbeResult(
            promptStatus = promptState,
            summarizationStatus = sumState,
            rewritingStatus = rewState,
            baseModelName = baseModel,
            summaryTr = summary,
            detailTr = detail
        )
    }

    /** Triggers official on-device ML Kit GenAI Prompt model download via AICore when feature is DOWNLOADABLE. */
    suspend fun downloadPromptModel(
        onStatus: (String) -> Unit = {}
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = Generation.getClient()
            try {
                val st = mapFeatureStatus(client.checkStatus())
                if (st == MlKitGenAiFeatureState.AVAILABLE) {
                    return@withContext true to "ML Kit GenAI Prompt modeli cihazda zaten hazır ✓"
                }
                if (st == MlKitGenAiFeatureState.UNAVAILABLE) {
                    return@withContext false to "Bu cihazda AICore / ML Kit GenAI Prompt desteklenmiyor."
                }
                var finishedOk = false
                var errMsg: String? = null
                client.download().collect { ds ->
                    when (ds) {
                        is DownloadStatus.DownloadStarted -> onStatus("ML Kit GenAI indiriliyor (${ds.bytesToDownload / (1024 * 1024)} MB)…")
                        is DownloadStatus.DownloadProgress -> onStatus("ML Kit GenAI indiriliyor (${ds.totalBytesDownloaded / (1024 * 1024)} MB)…")
                        is DownloadStatus.DownloadCompleted -> {
                            finishedOk = true
                            onStatus("ML Kit GenAI indirildi ✓")
                        }
                        is DownloadStatus.DownloadFailed -> {
                            errMsg = ds.e.message ?: "İndirme hatası"
                        }
                    }
                }
                if (finishedOk) true to "ML Kit GenAI modeli indirildi ve kullanıma hazır ✓"
                else false to "ML Kit GenAI indirilemedi: ${errMsg ?: "Bilinmeyen hata"}"
            } finally {
                runCatching { client.close() }
            }
        }.getOrElse { e ->
            false to "ML Kit GenAI indirme hatası: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Runs real on-device ML Kit GenAI Prompt inference if AVAILABLE on this device. */
    suspend fun runOnDevicePrompt(promptText: String): MlKitGenAiInferenceOutcome = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 34) {
            return@withContext MlKitGenAiInferenceOutcome(false, "", "ML Kit GenAI", "Android 14+ gerekli")
        }
        runCatching {
            val client = Generation.getClient()
            try {
                val st = mapFeatureStatus(client.checkStatus())
                if (st != MlKitGenAiFeatureState.AVAILABLE) {
                    return@withContext MlKitGenAiInferenceOutcome(
                        ok = false,
                        text = "",
                        modelName = "ML Kit GenAI",
                        errorDetail = "ML Kit GenAI Prompt hazır değil (${st.labelTr})."
                    )
                }
                val modelName = runCatching { client.getBaseModelName() }.getOrNull().orEmpty().ifBlank { "Gemini Nano (ML Kit)" }
                val resp = client.generateContent(promptText)
                val out = resp.candidates.firstOrNull()?.text?.trim().orEmpty()
                if (out.isBlank()) {
                    MlKitGenAiInferenceOutcome(false, "", modelName, "Cihaz içi model boş yanıt döndü.")
                } else {
                    MlKitGenAiInferenceOutcome(true, out, modelName)
                }
            } finally {
                runCatching { client.close() }
            }
        }.getOrElse { e ->
            MlKitGenAiInferenceOutcome(false, "", "ML Kit GenAI", e.message ?: e.javaClass.simpleName)
        }
    }

    /** Runs real on-device ML Kit GenAI Summarization inference if AVAILABLE on this device. */
    suspend fun runOnDeviceSummarization(context: Context, text: String): MlKitGenAiInferenceOutcome = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 34 || text.isBlank()) {
            return@withContext MlKitGenAiInferenceOutcome(false, "", "ML Kit Özetleme", "Android 14+ ve dolu metin gerekli")
        }
        runCatching {
            val opts = SummarizerOptions.builder(context.applicationContext).build()
            val summarizer = Summarization.getClient(opts)
            try {
                val st = mapFeatureStatus(summarizer.checkFeatureStatus().get())
                if (st != MlKitGenAiFeatureState.AVAILABLE) {
                    return@withContext MlKitGenAiInferenceOutcome(false, "", "ML Kit Özetleme", "Hazır değil: ${st.labelTr}")
                }
                val req = SummarizationRequest.builder(text.take(4000)).build()
                val res = summarizer.runInference(req).get()
                val summary = res.summary.trim()
                if (summary.isBlank()) MlKitGenAiInferenceOutcome(false, "", "ML Kit Özetleme", "Boş özet")
                else MlKitGenAiInferenceOutcome(true, summary, "ML Kit Summarizer (Gemini Nano)")
            } finally {
                runCatching { summarizer.close() }
            }
        }.getOrElse { e ->
            MlKitGenAiInferenceOutcome(false, "", "ML Kit Özetleme", e.message ?: e.javaClass.simpleName)
        }
    }

    /** Runs real on-device ML Kit GenAI Rewriting inference if AVAILABLE on this device. */
    suspend fun runOnDeviceRewrite(context: Context, text: String): MlKitGenAiInferenceOutcome = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 34 || text.isBlank()) {
            return@withContext MlKitGenAiInferenceOutcome(false, "", "ML Kit Yeniden Yazım", "Android 14+ ve dolu metin gerekli")
        }
        runCatching {
            val opts = RewriterOptions.builder(context.applicationContext).build()
            val rewriter = Rewriting.getClient(opts)
            try {
                val st = mapFeatureStatus(rewriter.checkFeatureStatus().get())
                if (st != MlKitGenAiFeatureState.AVAILABLE) {
                    return@withContext MlKitGenAiInferenceOutcome(false, "", "ML Kit Yeniden Yazım", "Hazır değil: ${st.labelTr}")
                }
                val req = RewritingRequest.builder(text.take(2500)).build()
                val res = rewriter.runInference(req).get()
                val out = res.results.firstOrNull()?.text?.trim().orEmpty()
                if (out.isBlank()) MlKitGenAiInferenceOutcome(false, "", "ML Kit Yeniden Yazım", "Boş sonuç")
                else MlKitGenAiInferenceOutcome(true, out, "ML Kit Rewriter (Gemini Nano)")
            } finally {
                runCatching { rewriter.close() }
            }
        }.getOrElse { e ->
            MlKitGenAiInferenceOutcome(false, "", "ML Kit Yeniden Yazım", e.message ?: e.javaClass.simpleName)
        }
    }

    /** Helper to download Summarizer feature via DownloadCallback when DOWNLOADABLE. */
    suspend fun downloadSummarizer(context: Context, onStatus: (String) -> Unit = {}): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        runCatching {
            val opts = SummarizerOptions.builder(context.applicationContext).build()
            val summarizer = Summarization.getClient(opts)
            try {
                val st = mapFeatureStatus(summarizer.checkFeatureStatus().get())
                if (st == MlKitGenAiFeatureState.AVAILABLE) return@withContext true to "Hazır ✓"
                if (st == MlKitGenAiFeatureState.UNAVAILABLE) return@withContext false to "Bu cihazda desteklenmiyor."
                var errMsg: String? = null
                summarizer.downloadFeature(object : DownloadCallback {
                    override fun onDownloadStarted(bytesToDownload: Long) {
                        onStatus("Özetleyici indiriliyor (${bytesToDownload / (1024 * 1024)} MB)…")
                    }
                    override fun onDownloadProgress(totalBytesDownloaded: Long) {
                        onStatus("Özetleyici indiriliyor (${totalBytesDownloaded / (1024 * 1024)} MB)…")
                    }
                    override fun onDownloadCompleted() {
                        onStatus("Özetleyici indirildi ✓")
                    }
                    override fun onDownloadFailed(e: GenAiException) {
                        errMsg = e.message
                    }
                }).get()
                if (errMsg == null) true to "ML Kit Özetleyici indirildi ✓" else false to "İndirme hatası: $errMsg"
            } finally {
                runCatching { summarizer.close() }
            }
        }.getOrElse { e -> false to "İndirme hatası: ${e.message ?: e.javaClass.simpleName}" }
    }
}

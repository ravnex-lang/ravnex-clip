package com.ravnex.clip.ai

import android.util.Log
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioExtractor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class AsrRunResult(
    val success: Boolean,
    val cues: List<SubtitleCue>,
    val providerName: String?,
    val modelName: String?,
    val detectedLanguage: String,
    val succeededChunks: Int,
    val totalChunks: Int,
    val errorDetail: String? = null
)

/**
 * Resilient, checkpointed, chunked ASR pipeline (Section 4):
 *  - Splits long audio into compact 6-minute mono AAC chunks (< 20 MB each).
 *  - Maps every chunk's timestamps accurately back to source video timeline.
 *  - Persists every succeeded chunk to [checkpointDir] keyed by [sourceFingerprint] so resume / retry
 *    never wastes quota re-transcribing completed chunks and NEVER leaks across different videos.
 *  - Retries failed chunks up to 2 times.
 *  - NEVER treats an empty transcript from a video with speech/audio as silent ASR success!
 */
class AsrPipeline(private val orchestrator: AIOrchestrator) {

    companion object {
        private const val TAG = "AsrPipeline"
        private const val CHUNK_DURATION_MS = 6 * 60_000L // 6 minutes -> ~2.2 MB @ 48kbps mono
        private const val MAX_RETRIES_PER_CHUNK = 2
    }

    fun transcribeWithCheckpoints(
        sourcePath: String,
        sourceFingerprint: String,
        durationMs: Long,
        language: String,
        checkpointDir: File,
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): AsrRunResult {
        if (!orchestrator.hasAnyProviderFor(Task.TRANSCRIPTION)) {
            return AsrRunResult(
                success = false,
                cues = emptyList(),
                providerName = null,
                modelName = null,
                detectedLanguage = language,
                succeededChunks = 0,
                totalChunks = 0,
                errorDetail = "Ücretsiz modda etkin ASR sağlayıcısı yok (Hesaplar'dan Groq veya Gemini API anahtarı ekleyin)."
            )
        }

        val safeFingerprint = sourceFingerprint.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64)
        val fpDir = File(checkpointDir, safeFingerprint).apply { mkdirs() }
        val audioDir = File(fpDir, "audio").apply { mkdirs() }

        onProgress("Ses parçalara ayrılıyor (6 dk'lık kompakt parçalar)…", 0.05f)
        val chunks = AudioExtractor.extractAudioChunksForAsr(
            sourcePath = sourcePath,
            outDir = audioDir,
            durationMs = durationMs,
            maxChunkDurationMs = CHUNK_DURATION_MS
        )
        if (chunks.isEmpty()) {
            return AsrRunResult(
                success = false,
                cues = emptyList(),
                providerName = null,
                modelName = null,
                detectedLanguage = language,
                succeededChunks = 0,
                totalChunks = 0,
                errorDetail = "Videodan ses parçası çıkarılamadı (ses akışı yok veya okunamadı)."
            )
        }

        val allCues = mutableListOf<SubtitleCue>()
        var succeeded = 0
        var lastProvider: String? = null
        var lastModel: String? = null
        var detectedLang = if (language == "auto") "tr" else language
        val chunkErrors = mutableListOf<String>()

        try {
            chunks.forEachIndexed { idx, chunk ->
                val cacheFile = File(fpDir, "chunk_${idx}_${chunk.offsetMs}.json")
                val cached = loadChunkCheckpoint(cacheFile)
                if (cached != null) {
                    allCues += cached.first
                    detectedLang = cached.second.ifBlank { detectedLang }
                    lastProvider = cached.third.first.ifBlank { lastProvider }
                    lastModel = cached.third.second.ifBlank { lastModel }
                    succeeded++
                    onProgress("Ses parçası ${idx + 1}/${chunks.size} kontrol noktasından yüklendi ✓", (idx + 1f) / chunks.size)
                    return@forEachIndexed
                }

                var chunkOk = false
                var lastErr: String? = null
                for (attempt in 0..MAX_RETRIES_PER_CHUNK) {
                    try {
                        val retryTag = if (attempt == 0) "" else " (tekrar ${attempt}/$MAX_RETRIES_PER_CHUNK)"
                        onProgress("Ses transkripsiyonu (${idx + 1}/${chunks.size})$retryTag…", (idx + 0.3f) / chunks.size)
                        val res = orchestrator.transcribeSingleChunk(chunk, language)
                        allCues += res.cues
                        detectedLang = res.detectedLanguage
                        lastProvider = res.provider.displayName
                        lastModel = res.model
                        saveChunkCheckpoint(cacheFile, res.cues, detectedLang, lastProvider.orEmpty(), lastModel.orEmpty())
                        succeeded++
                        chunkOk = true
                        break
                    } catch (e: Exception) {
                        lastErr = e.message ?: e.javaClass.simpleName
                        Log.w(TAG, "Chunk $idx attempt $attempt failed: $lastErr")
                        if (attempt < MAX_RETRIES_PER_CHUNK) {
                            runCatching { Thread.sleep(1200L * (attempt + 1)) }
                        }
                    }
                }
                if (!chunkOk) {
                    chunkErrors += "Parça ${idx + 1}: ${lastErr ?: "bilinmeyen hata"}"
                }
            }
        } finally {
            // Delete extracted temporary M4A files immediately to preserve storage, keeping compact JSON checkpoints!
            chunks.forEach { runCatching { it.file.delete() } }
        }

        val cleaned = SubtitleParser.filterHallucinations(allCues.sortedBy { it.startMs })

        // Empty transcript is NOT silent ASR success!
        if (cleaned.isEmpty()) {
            val detail = if (chunkErrors.isNotEmpty()) {
                "ASR başarısız (${succeeded}/${chunks.size} parça): ${chunkErrors.joinToString("; ")}"
            } else {
                "ASR yanıt verdi ancak konuşma metni boş döndü (ses çok kısık, müzik ağırlıklı veya konuşma algılanamadı)."
            }
            return AsrRunResult(
                success = false,
                cues = emptyList(),
                providerName = lastProvider,
                modelName = lastModel,
                detectedLanguage = detectedLang,
                succeededChunks = succeeded,
                totalChunks = chunks.size,
                errorDetail = detail
            )
        }

        val partialNote = if (chunkErrors.isNotEmpty()) {
            "Kısmi başarı (${succeeded}/${chunks.size} parça): ${chunkErrors.joinToString("; ")}"
        } else null

        return AsrRunResult(
            success = true,
            cues = cleaned,
            providerName = lastProvider,
            modelName = lastModel,
            detectedLanguage = detectedLang,
            succeededChunks = succeeded,
            totalChunks = chunks.size,
            errorDetail = partialNote
        )
    }

    private fun saveChunkCheckpoint(
        file: File,
        cues: List<SubtitleCue>,
        language: String,
        provider: String,
        model: String
    ) {
        val arr = JSONArray()
        for (c in cues) {
            val wArr = JSONArray()
            for (w in c.words) {
                wArr.put(JSONObject().put("t", w.text).put("s", w.startMs).put("e", w.endMs))
            }
            arr.put(JSONObject()
                .put("s", c.startMs)
                .put("e", c.endMs)
                .put("t", c.text)
                .put("sp", c.speakerLabel ?: "")
                .put("w", wArr))
        }
        val root = JSONObject()
            .put("lang", language)
            .put("provider", provider)
            .put("model", model)
            .put("cues", arr)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        tmp.renameTo(file)
    }

    private fun loadChunkCheckpoint(file: File): Triple<List<SubtitleCue>, String, Pair<String, String>>? {
        if (!file.exists() || file.length() < 10L) return null
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val arr = root.getJSONArray("cues")
            val cues = mutableListOf<SubtitleCue>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val wArr = o.optJSONArray("w")
                val words = mutableListOf<SubtitleWord>()
                if (wArr != null) {
                    for (k in 0 until wArr.length()) {
                        val wo = wArr.getJSONObject(k)
                        words += SubtitleWord(wo.getString("t"), wo.getLong("s"), wo.getLong("e"))
                    }
                }
                cues += SubtitleCue(
                    startMs = o.getLong("s"),
                    endMs = o.getLong("e"),
                    text = o.getString("t"),
                    speakerLabel = o.optString("sp", "").ifBlank { null },
                    words = words
                )
            }
            Triple(cues, root.optString("lang", "tr"), root.optString("provider", "") to root.optString("model", ""))
        }.getOrNull()
    }
}

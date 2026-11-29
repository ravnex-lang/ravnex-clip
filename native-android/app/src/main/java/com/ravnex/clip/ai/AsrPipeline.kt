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
    val hasRealWordTimestamps: Boolean = false,
    val failedChunkRangesTr: List<String> = emptyList(),
    val errorDetail: String? = null
)

/**
 * V3 Resilient, Overlapped, Checkpointed Chunked ASR Pipeline (Section 6):
 *  - Splits long audio into compact 6-minute mono AAC chunks with 4-second overlap so words at chunk
 *    boundaries are NEVER clipped in half!
 *  - Deduplicates overlap seam cues (`SubtitleParser.deduplicateOverlapCues`) preserving exact absolute timeline.
 *  - Persists every succeeded chunk keyed by `sourceFingerprint` so resume/retry never wastes quota
 *    and NEVER leaks across videos.
 *  - Retries failed chunks (2 retries with exponential backoff) and preserves all succeeded chunks
 *    even when 1 chunk fails — explicitly reporting failed chunk time ranges!
 *  - NEVER treats an empty transcript as silent ASR success!
 */
class AsrPipeline(private val orchestrator: AIOrchestrator) {

    companion object {
        private const val TAG = "AsrPipeline"
        private const val CHUNK_DURATION_MS = 6 * 60_000L // 6 min -> ~2.2 MB @ 48kbps mono (well under Groq 25MB cap)
        private const val CHUNK_OVERLAP_MS = 4_000L       // 4 sec seam overlap prevents mid-word boundary cuts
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

        val safeFingerprint = sourceFingerprint.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(56)
        val cacheSig = orchestrator.resolveCacheSignatureForAsr(language)
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .take(40)
        val fpDir = File(checkpointDir, "v45_${safeFingerprint}_${cacheSig}").apply { mkdirs() }
        val audioDir = File(fpDir, "audio").apply { mkdirs() }
        val startedMs = System.currentTimeMillis()

        onProgress("Ses örtüşmeli parçalara ayrılıyor (6 dk + 4 sn sınır örtüşmesi)…", 0.05f)
        val chunks = AudioExtractor.extractAudioChunksForAsr(
            sourcePath = sourcePath,
            outDir = audioDir,
            durationMs = durationMs,
            maxChunkDurationMs = CHUNK_DURATION_MS,
            chunkOverlapMs = CHUNK_OVERLAP_MS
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
        val failedRanges = mutableListOf<String>()

        try {
            chunks.forEachIndexed { idx, chunk ->
                if (orchestrator.isCancelled()) {
                    throw java.util.concurrent.CancellationException("ASR kullanıcı tarafından iptal edildi.")
                }
                val cacheFile = File(fpDir, "chunk_${idx}_${chunk.offsetMs}.json")
                val cached = loadChunkCheckpoint(cacheFile)
                if (cached != null) {
                    allCues += cached.first
                    detectedLang = cached.second.ifBlank { detectedLang }
                    lastProvider = cached.third.first.ifBlank { lastProvider }
                    lastModel = cached.third.second.ifBlank { lastModel }
                    succeeded++
                    onProgress(
                        "Ses parçası ${idx + 1}/${chunks.size} önbellekten yüklendi ✓ (${cached.first.size} satır)",
                        (idx + 1f) / chunks.size
                    )
                    return@forEachIndexed
                }

                var chunkOk = false
                var lastErr: String? = null
                for (attempt in 0..MAX_RETRIES_PER_CHUNK) {
                    if (orchestrator.isCancelled()) {
                        throw java.util.concurrent.CancellationException("ASR kullanıcı tarafından iptal edildi.")
                    }
                    try {
                        val elapsedSec = ((System.currentTimeMillis() - startedMs) / 1000L).coerceAtLeast(0L)
                        val retryTag = if (attempt == 0) "" else " · tekrar ${attempt}/$MAX_RETRIES_PER_CHUNK"
                        onProgress(
                            "Ses transkripsiyonu (${idx + 1}/${chunks.size}$retryTag · ${elapsedSec} sn)…",
                            (idx + 0.3f) / chunks.size
                        )
                        val res = orchestrator.transcribeSingleChunk(chunk, language)
                        allCues += res.cues
                        detectedLang = res.detectedLanguage
                        lastProvider = res.provider.displayName
                        lastModel = res.model
                        saveChunkCheckpoint(cacheFile, res.cues, detectedLang, lastProvider.orEmpty(), lastModel.orEmpty())
                        succeeded++
                        chunkOk = true
                        onProgress(
                            "Ses parçası ${idx + 1}/${chunks.size} tamamlandı (${res.model} · ${allCues.size} satır)",
                            (idx + 1f) / chunks.size
                        )
                        break
                    } catch (e: java.util.concurrent.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastErr = ModelCatalogParser.redactSecrets(e.message ?: e.javaClass.simpleName)
                        Log.w(TAG, "Chunk $idx attempt $attempt failed: $lastErr")
                        if (attempt < MAX_RETRIES_PER_CHUNK && !orchestrator.isCancelled()) {
                            runCatching { Thread.sleep(1300L * (attempt + 1)) }
                        }
                    }
                }
                if (!chunkOk) {
                    val rangeLabel = "${formatTime(chunk.offsetMs)}–${formatTime(chunk.offsetMs + chunk.durationMs)}"
                    failedRanges += rangeLabel
                    chunkErrors += "Parça ${idx + 1} ($rangeLabel): ${lastErr ?: "bilinmeyen hata"}"
                }
            }
        } finally {
            chunks.forEach { runCatching { it.file.delete() } }
        }

        // Deduplicate 4s chunk-boundary overlaps, then filter Whisper silent-interval hallucinations
        val deduped = SubtitleParser.deduplicateOverlapCues(allCues)
        val cleaned = SubtitleParser.filterHallucinations(deduped)
        val hasRealWords = cleaned.any { it.hasRealWordTimestamps && it.words.isNotEmpty() }

        if (cleaned.isEmpty()) {
            val detail = if (chunkErrors.isNotEmpty()) {
                "ASR başarısız ($succeeded/${chunks.size} parça): ${chunkErrors.joinToString("; ")}"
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
                hasRealWordTimestamps = false,
                failedChunkRangesTr = failedRanges,
                errorDetail = detail
            )
        }

        val partialNote = if (chunkErrors.isNotEmpty()) {
            "Kısmi başarı ($succeeded/${chunks.size} parça; eksik aralıklar: ${failedRanges.joinToString(", ")}): ${chunkErrors.joinToString("; ")}"
        } else null

        return AsrRunResult(
            success = true,
            cues = cleaned,
            providerName = lastProvider,
            modelName = lastModel,
            detectedLanguage = detectedLang,
            succeededChunks = succeeded,
            totalChunks = chunks.size,
            hasRealWordTimestamps = hasRealWords,
            failedChunkRangesTr = failedRanges,
            errorDetail = partialNote
        )
    }

    private fun formatTime(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(sec / 60L, sec % 60L)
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
            arr.put(
                JSONObject()
                    .put("s", c.startMs)
                    .put("e", c.endMs)
                    .put("t", c.text)
                    .put("sp", c.speakerLabel ?: "")
                    .put("rw", c.hasRealWordTimestamps)
                    .put("w", wArr)
            )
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
                    words = words,
                    hasRealWordTimestamps = o.optBoolean("rw", words.isNotEmpty())
                )
            }
            Triple(cues, root.optString("lang", "tr"), root.optString("provider", "") to root.optString("model", ""))
        }.getOrNull()
    }
}

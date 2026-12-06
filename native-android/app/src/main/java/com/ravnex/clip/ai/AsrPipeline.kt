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
class AsrPipeline(
    private val orchestrator: AIOrchestrator,
    private val localModelDir: File? = null
) {

    companion object {
        private const val TAG = "AsrPipeline"
        private const val CHUNK_DURATION_MS = 6 * 60_000L // 6 min -> ~2.2 MB @ 48kbps mono (well under Groq 25MB cap)
        private const val CHUNK_OVERLAP_MS = 4_000L       // 4 sec seam overlap prevents mid-word boundary cuts
        private const val MAX_RETRIES_PER_CHUNK = 2

        internal fun saveChunkCheckpointStatic(
            file: File,
            sourceFingerprint: String,
            chunkOffsetMs: Long,
            chunkDurationMs: Long,
            actualAudioOriginMs: Long,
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
                        .put("id", c.id)
                        .put("oid", c.originCueId.ifBlank { c.id })
                        .put("sfp", c.sourceFingerprint.ifBlank { sourceFingerprint })
                        .put("s", c.startMs)
                        .put("e", c.endMs)
                        .put("t", c.text)
                        .put("sp", c.speakerLabel ?: "")
                        .put("rw", c.hasRealWordTimestamps)
                        .put("w", wArr)
                )
            }
            val cuesHash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildBatchContentFingerprint(cues)
            val root = JSONObject()
                .put("schemaVersion", com.ravnex.clip.subtitle.SubtitleProvenanceEngine.CACHE_SCHEMA_VERSION)
                .put("sourceFingerprint", sourceFingerprint)
                .put("chunkOffsetMs", chunkOffsetMs)
                .put("chunkDurationMs", chunkDurationMs)
                .put("actualAudioOriginMs", actualAudioOriginMs)
                .put("cuesHash", cuesHash)
                .put("lang", language)
                .put("provider", provider)
                .put("model", model)
                .put("cues", arr)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }

        internal fun loadChunkCheckpointStatic(
            file: File,
            expectedSourceFingerprint: String,
            expectedChunkOffsetMs: Long,
            expectedChunkDurationMs: Long,
            expectedAudioOriginMs: Long
        ): Triple<List<SubtitleCue>, String, Pair<String, String>>? {
            if (!file.exists() || file.length() < 10L) return null
            return runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                val schema = root.optInt("schemaVersion", -1)
                if (schema != com.ravnex.clip.subtitle.SubtitleProvenanceEngine.CACHE_SCHEMA_VERSION) return null
                if (root.optString("sourceFingerprint", "") != expectedSourceFingerprint) return null
                if (root.optLong("chunkOffsetMs", -1L) != expectedChunkOffsetMs) return null
                if (root.optLong("chunkDurationMs", -1L) != expectedChunkDurationMs) return null
                if (kotlin.math.abs(root.optLong("actualAudioOriginMs", -1L) - expectedAudioOriginMs) > 250L) return null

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
                    val cid = o.optString("id", "").ifBlank { java.util.UUID.randomUUID().toString() }
                    cues += SubtitleCue(
                        id = cid,
                        startMs = o.getLong("s"),
                        endMs = o.getLong("e"),
                        text = o.getString("t"),
                        speakerLabel = o.optString("sp", "").ifBlank { null },
                        words = words,
                        hasRealWordTimestamps = o.optBoolean("rw", words.isNotEmpty()),
                        sourceFingerprint = o.optString("sfp", expectedSourceFingerprint).ifBlank { expectedSourceFingerprint },
                        originCueId = o.optString("oid", cid).ifBlank { cid }
                    )
                }
                val expectedHash = root.optString("cuesHash", "")
                val actualHash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildBatchContentFingerprint(cues)
                if (expectedHash.isNotBlank() && expectedHash != actualHash) return null
                Triple(cues, root.optString("lang", "tr"), root.optString("provider", "") to root.optString("model", ""))
            }.getOrNull()
        }
    }

    private fun canRunLocalWhisper(): Boolean {
        val dir = localModelDir ?: return false
        return com.ravnex.clip.modelcenter.LocalWhisperNative.isAvailable() &&
            com.ravnex.clip.modelcenter.LocalWhisperEngine.findBestInstalledModel(dir) != null
    }

    private fun runLocalWhisperFullVideo(
        sourcePath: String,
        sourceFingerprint: String,
        durationMs: Long,
        language: String,
        onProgress: (String, Float) -> Unit
    ): AsrRunResult {
        val dir = localModelDir ?: return AsrRunResult(false, emptyList(), null, null, language, 0, 0, errorDetail = "Yerel model dizini yok.")
        val startedMs = System.currentTimeMillis()
        val chunkMs = 120_000L // 2-minute 16 kHz mono PCM windows (~3.8 MB RAM per window)
        val overlapMs = 3_000L
        val stepMs = chunkMs - overlapMs
        val totalChunks = (((durationMs.coerceAtLeast(1000L) - 1L) / stepMs) + 1L).toInt().coerceAtLeast(1)
        val allCues = mutableListOf<SubtitleCue>()
        var succeeded = 0
        var lastModelName: String? = null
        var detectedLang = if (language == "auto") "tr" else language
        var anyWords = false
        var lastErr: String? = null

        var cursorMs = 0L
        var idx = 0
        while (cursorMs < durationMs) {
            if (orchestrator.isCancelled()) {
                com.ravnex.clip.modelcenter.LocalWhisperEngine.requestAbort()
                throw java.util.concurrent.CancellationException("Yerel Whisper ASR iptal edildi.")
            }
            val endMs = (cursorMs + chunkMs).coerceAtMost(durationMs)
            onProgress("Çevrimdışı Whisper ses çıkarımı (${idx + 1}/$totalChunks)…", (idx.toFloat() / totalChunks) * 0.9f)
            val pcm = AudioExtractor.decodeIntervalTo16kMonoPcm(
                sourcePath = sourcePath,
                startMs = cursorMs,
                endMs = endMs,
                maxDurationMs = chunkMs + 1000L,
                isCancelled = { orchestrator.isCancelled() }
            )
            if (pcm != null && pcm.size >= 1600) {
                val res = com.ravnex.clip.modelcenter.LocalWhisperEngine.transcribePcm16kMono(
                    storageDir = dir,
                    pcm16kMono = pcm,
                    language = language,
                    sourceFingerprint = sourceFingerprint,
                    baseOffsetMs = cursorMs,
                    isCancelled = { orchestrator.isCancelled() }
                ) { msg, p ->
                    val frac = ((idx + p) / totalChunks).coerceIn(0f, 1f)
                    onProgress(msg, frac)
                }
                lastModelName = res.modelSpec?.name ?: lastModelName
                if (res.success && res.cues.isNotEmpty()) {
                    allCues += res.cues
                    detectedLang = res.detectedLanguage
                    if (res.hasRealWordTimestamps) anyWords = true
                    succeeded++
                } else {
                    lastErr = res.errorDetail
                }
            }
            if (endMs >= durationMs) break
            cursorMs += stepMs
            idx++
        }

        val deduped = SubtitleParser.deduplicateOverlapCues(allCues)
        val cleaned = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
            cues = SubtitleParser.filterHallucinations(deduped),
            sourceFingerprint = sourceFingerprint,
            chunkIndex = 0
        )
        com.ravnex.clip.ai.hub.AiHubRouter.recordTelemetry(
            com.ravnex.clip.ai.hub.AiRouteTelemetryRecord(
                timestampMs = System.currentTimeMillis(),
                task = Task.TRANSCRIPTION,
                mode = com.ravnex.clip.ai.hub.RouteExecutionMode.LOCAL_ON_DEVICE,
                providerId = "whisper_cpp_jni",
                model = lastModelName ?: "ggml-whisper",
                success = cleaned.isNotEmpty(),
                latencyMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                dataUploadedTr = "0 bayt (tamamen cihaz içi whisper.cpp)",
                reasonTr = if (cleaned.isNotEmpty()) "Çevrimdışı whisper.cpp (${cleaned.size} satır)" else (lastErr ?: "Konuşma algılanamadı")
            )
        )
        return AsrRunResult(
            success = cleaned.isNotEmpty(),
            cues = cleaned,
            providerName = "Cihaz İçi whisper.cpp",
            modelName = lastModelName ?: "whisper.cpp v1.9.6",
            detectedLanguage = detectedLang,
            succeededChunks = succeeded,
            totalChunks = totalChunks,
            hasRealWordTimestamps = anyWords,
            errorDetail = if (cleaned.isEmpty()) (lastErr ?: "Yerel Whisper konuşma metni çıkaramadı.") else null
        )
    }

    fun transcribeWithCheckpoints(
        sourcePath: String,
        sourceFingerprint: String,
        durationMs: Long,
        language: String,
        checkpointDir: File,
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): AsrRunResult {
        val policy = orchestrator.currentExecutionPolicy()
        val consent = orchestrator.currentUploadConsent()
        val cloudPermitted = policy != com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY &&
            consent.isPermittedFor(Task.TRANSCRIPTION, includesVideoMedia = false) &&
            orchestrator.hasAnyProviderFor(Task.TRANSCRIPTION)

        if (!cloudPermitted) {
            if (canRunLocalWhisper()) {
                return runLocalWhisperFullVideo(sourcePath, sourceFingerprint, durationMs, language, onProgress)
            }
            val msg = when {
                policy == com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY ->
                    "Sadece Yerel mod açık ve indirilmiş Whisper GGML modeli yok. AI Merkezi > Model Merkezi'nden Whisper Tiny/Base indirin."
                !consent.isPermittedFor(Task.TRANSCRIPTION, includesVideoMedia = false) ->
                    "Bulut ASR ses yükleme izni kapalı ve yerel Whisper modeli indirilmemiş. Model Merkezi'nden Whisper indirin veya izni açın."
                else ->
                    "Etkin bulut ASR anahtarı veya indirilmiş yerel Whisper modeli yok (AI Merkezi'nden Whisper indirin ya da ücretsiz Groq/Gemini anahtarı ekleyin)."
            }
            return AsrRunResult(
                success = false,
                cues = emptyList(),
                providerName = null,
                modelName = null,
                detectedLanguage = language,
                succeededChunks = 0,
                totalChunks = 0,
                errorDetail = msg
            )
        }

        val cacheSig = orchestrator.resolveCacheSignatureForAsr(language)
        val cacheDirName = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildAsrCacheDirName(
            sourceFingerprint = sourceFingerprint,
            language = language,
            providerSig = cacheSig
        )
        val fpDir = File(checkpointDir, cacheDirName).apply { mkdirs() }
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
                val cacheFile = File(fpDir, "chunk_v49_${idx}_${chunk.offsetMs}_${chunk.durationMs}.json")
                val cached = loadChunkCheckpoint(
                    file = cacheFile,
                    expectedSourceFingerprint = sourceFingerprint,
                    expectedChunkOffsetMs = chunk.offsetMs,
                    expectedChunkDurationMs = chunk.durationMs,
                    expectedAudioOriginMs = chunk.actualAudioOriginMs
                )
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
                        val taggedCues = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                            cues = res.cues,
                            sourceFingerprint = sourceFingerprint,
                            chunkIndex = idx
                        )
                        allCues += taggedCues
                        detectedLang = res.detectedLanguage
                        lastProvider = res.provider.displayName
                        lastModel = res.model
                        saveChunkCheckpoint(
                            file = cacheFile,
                            sourceFingerprint = sourceFingerprint,
                            chunkOffsetMs = chunk.offsetMs,
                            chunkDurationMs = chunk.durationMs,
                            actualAudioOriginMs = chunk.actualAudioOriginMs,
                            cues = taggedCues,
                            language = detectedLang,
                            provider = lastProvider.orEmpty(),
                            model = lastModel.orEmpty()
                        )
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
        val cleaned = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
            cues = SubtitleParser.filterHallucinations(deduped),
            sourceFingerprint = sourceFingerprint,
            chunkIndex = 0
        )
        val hasRealWords = cleaned.any { it.hasRealWordTimestamps && it.words.isNotEmpty() }

        if (cleaned.isEmpty()) {
            // Automatic fallback to downloaded local whisper.cpp when cloud ASR fails completely!
            if (canRunLocalWhisper() && !orchestrator.isCancelled()) {
                onProgress("Bulut ASR başarısız — çevrimdışı yerel Whisper yedeğine geçiliyor…", 0.55f)
                val localFallback = runLocalWhisperFullVideo(sourcePath, sourceFingerprint, durationMs, language, onProgress)
                if (localFallback.success) return localFallback
            }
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

    /**
     * V4.9 / V4.9.2 Single-clip targeted ASR re-transcription (supports both cloud ASR AND keyless local whisper.cpp!).
     */
    fun transcribeSingleClipRange(
        sourcePath: String,
        sourceFingerprint: String,
        clipStartMs: Long,
        clipEndMs: Long,
        language: String,
        workDir: File,
        onProgress: (String) -> Unit = {}
    ): AsrRunResult {
        val policy = orchestrator.currentExecutionPolicy()
        val consent = orchestrator.currentUploadConsent()
        val cloudPermitted = policy != com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY &&
            consent.isPermittedFor(Task.TRANSCRIPTION, includesVideoMedia = false) &&
            orchestrator.hasAnyProviderFor(Task.TRANSCRIPTION)

        if (!cloudPermitted) {
            val dir = localModelDir
            if (dir != null && canRunLocalWhisper()) {
                onProgress("Yalnızca bu klibin sesi çevrimdışı Whisper ile çözülüyor…")
                val pcm = AudioExtractor.decodeIntervalTo16kMonoPcm(
                    sourcePath = sourcePath,
                    startMs = clipStartMs,
                    endMs = clipEndMs,
                    maxDurationMs = (clipEndMs - clipStartMs + 2_000L).coerceAtLeast(5_000L),
                    isCancelled = { orchestrator.isCancelled() }
                ) ?: return AsrRunResult(false, emptyList(), null, null, language, 0, 1, errorDetail = "Klip aralığından 16 kHz PCM çıkarılamadı.")
                val localRes = com.ravnex.clip.modelcenter.LocalWhisperEngine.transcribePcm16kMono(
                    storageDir = dir,
                    pcm16kMono = pcm,
                    language = language,
                    sourceFingerprint = sourceFingerprint,
                    baseOffsetMs = 0L,
                    isCancelled = { orchestrator.isCancelled() }
                ) { m, _ -> onProgress(m) }
                val tagged = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                    cues = SubtitleParser.filterHallucinations(localRes.cues),
                    sourceFingerprint = sourceFingerprint,
                    chunkIndex = 99
                )
                return AsrRunResult(
                    success = tagged.isNotEmpty(),
                    cues = tagged,
                    providerName = "Cihaz İçi whisper.cpp",
                    modelName = localRes.modelSpec?.name ?: "whisper.cpp v1.9.6",
                    detectedLanguage = localRes.detectedLanguage,
                    succeededChunks = if (tagged.isNotEmpty()) 1 else 0,
                    totalChunks = 1,
                    hasRealWordTimestamps = localRes.hasRealWordTimestamps,
                    errorDetail = if (tagged.isEmpty()) (localRes.errorDetail ?: "Bu klip aralığında konuşma metni algılanamadı.") else null
                )
            }
            return AsrRunResult(
                success = false,
                cues = emptyList(),
                providerName = null,
                modelName = null,
                detectedLanguage = language,
                succeededChunks = 0,
                totalChunks = 0,
                errorDetail = "Etkin ASR sağlayıcısı veya indirilmiş yerel Whisper modeli yok (AI Merkezi'nden Whisper indirin veya Groq/Gemini ekleyin)."
            )
        }
        onProgress("Yalnızca bu klibin sesi çıkarılıyor…")
        val tmpAudioDir = File(workDir, "single_clip_asr").apply { mkdirs() }
        val chunk = AudioExtractor.extractSingleRangeAudioForAsr(
            sourcePath = sourcePath,
            outDir = tmpAudioDir,
            startMs = clipStartMs,
            endMs = clipEndMs
        ) ?: return AsrRunResult(
            success = false,
            cues = emptyList(),
            providerName = null,
            modelName = null,
            detectedLanguage = language,
            succeededChunks = 0,
            totalChunks = 0,
            errorDetail = "Klip aralığından ses çıkarılamadı."
        )

        return try {
            onProgress("Klip sesi yeniden yazıya dökülüyor…")
            val res = orchestrator.transcribeSingleChunk(chunk, language)
            val taggedAbs = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                cues = SubtitleParser.filterHallucinations(res.cues),
                sourceFingerprint = sourceFingerprint,
                chunkIndex = 99
            )
            val sliced = SubtitleParser.sliceForClip(taggedAbs, clipStartMs, clipEndMs)
            AsrRunResult(
                success = sliced.isNotEmpty(),
                cues = sliced,
                providerName = res.provider.displayName,
                modelName = res.model,
                detectedLanguage = res.detectedLanguage,
                succeededChunks = 1,
                totalChunks = 1,
                hasRealWordTimestamps = sliced.any { it.hasRealWordTimestamps && it.words.isNotEmpty() },
                errorDetail = if (sliced.isEmpty()) "Bu klip aralığında konuşma metni algılanamadı." else null
            )
        } catch (e: Exception) {
            AsrRunResult(
                success = false,
                cues = emptyList(),
                providerName = null,
                modelName = null,
                detectedLanguage = language,
                succeededChunks = 0,
                totalChunks = 1,
                errorDetail = ModelCatalogParser.redactSecrets(e.message ?: e.javaClass.simpleName)
            )
        } finally {
            runCatching { chunk.file.delete() }
        }
    }

    private fun formatTime(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(sec / 60L, sec % 60L)
    }

    internal fun saveChunkCheckpoint(
        file: File,
        sourceFingerprint: String,
        chunkOffsetMs: Long,
        chunkDurationMs: Long,
        actualAudioOriginMs: Long,
        cues: List<SubtitleCue>,
        language: String,
        provider: String,
        model: String
    ) = saveChunkCheckpointStatic(
        file, sourceFingerprint, chunkOffsetMs, chunkDurationMs, actualAudioOriginMs, cues, language, provider, model
    )

    internal fun loadChunkCheckpoint(
        file: File,
        expectedSourceFingerprint: String,
        expectedChunkOffsetMs: Long,
        expectedChunkDurationMs: Long,
        expectedAudioOriginMs: Long
    ): Triple<List<SubtitleCue>, String, Pair<String, String>>? = loadChunkCheckpointStatic(
        file, expectedSourceFingerprint, expectedChunkOffsetMs, expectedChunkDurationMs, expectedAudioOriginMs
    )
}

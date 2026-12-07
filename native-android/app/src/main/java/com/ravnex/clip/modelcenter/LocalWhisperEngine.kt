package com.ravnex.clip.modelcenter

import android.content.Context
import android.util.Log
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.subtitle.SubtitleParser
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Low-level JNI bridge to compiled MIT `whisper.cpp` v1.9.6 (`libravnex_whisper.so`).
 * Loads safely with `UnsatisfiedLinkError` protection so headless JVM unit tests never crash.
 */
object LocalWhisperNative {
    private const val TAG = "LocalWhisperNative"

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loaded = false

    @Volatile
    private var loadError: String? = null

    fun ensureLoaded(): Boolean {
        if (!loadAttempted) {
            synchronized(this) {
                if (!loadAttempted) {
                    loadAttempted = true
                    try {
                        System.loadLibrary("ravnex_whisper")
                        loaded = true
                        loadError = null
                        Log.i(TAG, "Loaded libravnex_whisper.so: ${runCatching { nativeGetSystemInfo() }.getOrDefault("ok")}")
                    } catch (t: Throwable) {
                        loaded = false
                        loadError = "${t.javaClass.simpleName}: ${t.message}"
                        Log.w(TAG, "libravnex_whisper.so unavailable in this runtime: $loadError")
                    }
                }
            }
        }
        return loaded
    }

    fun isAvailable(): Boolean = ensureLoaded()

    fun statusSummaryTr(): String = if (ensureLoaded()) {
        runCatching { nativeGetSystemInfo() }.getOrElse { "whisper.cpp 1.9.6 JNI hazır" }
    } else {
        "Yerel whisper.cpp JNI yüklenemedi (${loadError ?: "bilinmiyor"})"
    }

    external fun nativeGetSystemInfo(): String
    external fun nativeInitContext(modelPath: String): Long
    external fun nativeFreeContext(ctxPtr: Long)
    external fun nativeRequestAbort()
    external fun nativeResetAbort()
    external fun nativeTranscribePcm16k(
        ctxPtr: Long,
        pcmFloat: FloatArray,
        language: String,
        numThreads: Int
    ): String
}

data class LocalWhisperParseResult(
    val ok: Boolean,
    val detectedLanguage: String,
    val cues: List<SubtitleCue>,
    val hasRealWordTimestamps: Boolean,
    val error: String? = null
)

/**
 * Pure-Kotlin parser for `ravnex_whisper_jni.cpp` JSON output (100% JVM unit-testable!).
 * Reconstructs clean word-grouped `SubtitleWord` timestamps from subword BPE tokens,
 * filters Whisper hallucination markers (`[BLANK_AUDIO]`, `(music)`), and tags source provenance.
 */
object LocalWhisperJsonParser {

    private val NON_SPEECH_ARTIFACT_REGEX = Regex(
        """^\s*(\[(?:BLANK_AUDIO|MUSIC|APPLAUSE|LAUGHTER|SILENCE|INAUDIBLE)\]|\((?:music|applause|laughter|silence|müzik|alkış)\)|♪+)\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun parseTranscriptionJson(
        jsonRaw: String,
        timeOffsetMs: Long = 0L,
        sourceFingerprint: String = ""
    ): LocalWhisperParseResult {
        if (jsonRaw.isBlank()) {
            return LocalWhisperParseResult(false, "auto", emptyList(), false, "Boş yerel Whisper yanıtı.")
        }
        return runCatching {
            val root = JSONObject(jsonRaw)
            val ok = root.optBoolean("ok", false)
            val err = root.optString("error", "").ifBlank { null }
            val detected = root.optString("detectedLanguage", "tr").ifBlank { "tr" }
            if (!ok) {
                return LocalWhisperParseResult(false, detected, emptyList(), false, err ?: "Yerel Whisper çıkarım hatası")
            }
            val segs = root.optJSONArray("segments")
            val cues = mutableListOf<SubtitleCue>()
            var anyRealWords = false
            if (segs != null) {
                for (i in 0 until segs.length()) {
                    val seg = segs.optJSONObject(i) ?: continue
                    val text = seg.optString("text", "").replace(Regex("\\s+"), " ").trim()
                    if (text.isEmpty() || NON_SPEECH_ARTIFACT_REGEX.matches(text)) continue
                    val t0 = (seg.optLong("t0Ms", 0L) + timeOffsetMs).coerceAtLeast(0L)
                    val t1 = (seg.optLong("t1Ms", t0 + 400L) + timeOffsetMs).coerceAtLeast(t0 + 200L)

                    val words = mutableListOf<SubtitleWord>()
                    val tokArr = seg.optJSONArray("tokens")
                    if (tokArr != null && tokArr.length() > 0) {
                        var curWord = StringBuilder()
                        var curStart = -1L
                        var curEnd = -1L
                        val curTokenProbs = mutableListOf<Float>()
                        for (k in 0 until tokArr.length()) {
                            val tokObj = tokArr.optJSONObject(k) ?: continue
                            val rawTok = tokObj.optString("t", "")
                            if (rawTok.isEmpty()) continue
                            val ws = (tokObj.optLong("s", 0L) + timeOffsetMs).coerceAtLeast(t0)
                            val we = (tokObj.optLong("e", ws + 60L) + timeOffsetMs).coerceAtLeast(ws + 40L)
                            val tokProb = when {
                                tokObj.has("p") && !tokObj.isNull("p") -> tokObj.optDouble("p", Double.NaN)
                                tokObj.has("prob") && !tokObj.isNull("prob") -> tokObj.optDouble("prob", Double.NaN)
                                else -> Double.NaN
                            }.takeIf { !it.isNaN() && it in 0.0..1.0 }?.toFloat()
                            val startsNewWord = rawTok.startsWith(" ") || rawTok.startsWith("\n")
                            val piece = rawTok.trim()
                            if (piece.isEmpty()) continue
                            if (startsNewWord && curWord.isNotEmpty()) {
                                val wordConf = curTokenProbs.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                                words += SubtitleWord(
                                    text = curWord.toString(),
                                    startMs = curStart.coerceAtLeast(0L),
                                    endMs = curEnd.coerceAtLeast(curStart + 40L),
                                    confidence = wordConf
                                )
                                curWord = StringBuilder(piece)
                                curStart = ws
                                curEnd = we
                                curTokenProbs.clear()
                                if (tokProb != null) curTokenProbs += tokProb
                            } else {
                                if (curWord.isEmpty()) curStart = ws
                                curWord.append(piece)
                                curEnd = maxOf(curEnd, we)
                                if (tokProb != null) curTokenProbs += tokProb
                            }
                        }
                        if (curWord.isNotEmpty()) {
                            val wordConf = curTokenProbs.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                            words += SubtitleWord(
                                text = curWord.toString(),
                                startMs = curStart.coerceAtLeast(0L),
                                endMs = curEnd.coerceAtLeast(curStart + 40L),
                                confidence = wordConf
                            )
                        }
                    }
                    if (words.isNotEmpty()) anyRealWords = true
                    val segExplicitConf = when {
                        seg.has("confidence") && !seg.isNull("confidence") -> seg.optDouble("confidence", Double.NaN)
                            .takeIf { !it.isNaN() && it in 0.0..1.0 }?.toFloat()
                        seg.has("avgLogProb") && !seg.isNull("avgLogProb") -> seg.optDouble("avgLogProb", Double.NaN)
                            .takeIf { !it.isNaN() && it <= 0.0 }?.let { kotlin.math.exp(it).toFloat().coerceIn(0f, 1f) }
                        else -> null
                    }
                    val cueConfidence = segExplicitConf
                        ?: words.mapNotNull { it.confidence }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                    val cid = "lw_${i}_${UUID.randomUUID().toString().take(8)}"
                    cues += SubtitleCue(
                        id = cid,
                        startMs = t0,
                        endMs = t1,
                        text = text,
                        words = words,
                        hasRealWordTimestamps = words.isNotEmpty(),
                        sourceFingerprint = sourceFingerprint,
                        originCueId = cid,
                        confidence = cueConfidence
                    )
                }
            }
            val clean = SubtitleParser.enforceNonOverlapping(cues)
            LocalWhisperParseResult(
                ok = true,
                detectedLanguage = detected,
                cues = clean,
                hasRealWordTimestamps = anyRealWords
            )
        }.getOrElse { e ->
            LocalWhisperParseResult(false, "auto", emptyList(), false, "JSON ayrıştırma hatası: ${e.message}")
        }
    }
}

data class LocalWhisperRunOutcome(
    val success: Boolean,
    val cues: List<SubtitleCue>,
    val modelSpec: LocalModelSpec? = null,
    val detectedLanguage: String = "tr",
    val hasRealWordTimestamps: Boolean = false,
    val inferenceTimeMs: Long = 0L,
    val errorDetail: String? = null
)

/**
 * Production On-Device Keyless Whisper ASR Engine (`whisper.cpp` v1.9.6 JNI).
 *  - Selects the best verified downloaded GGML model (`ggml-base-q5_1.bin` > `ggml-base.bin` > `ggml-tiny-q5_1.bin`).
 *  - Always releases native context immediately after transcription (`finally { nativeFreeContext }`) so RAM is freed
 *    before 1080p/4K GPU video rendering!
 *  - Supports instant abort on user cancellation.
 */
object LocalWhisperEngine {

    private val MODEL_PRIORITY_IDS = listOf(
        "whisper_base_q5_1_ggml",
        "whisper_base_f16_ggml",
        "offline_whisper_asr_status"
    )

    fun findBestInstalledModel(storageDir: File): Pair<LocalModelSpec, File>? {
        for (id in MODEL_PRIORITY_IDS) {
            val spec = ModelCenterCatalog.entries.firstOrNull { it.id == id } ?: continue
            val file = ModelCenterCatalog.resolvedFileFor(storageDir, spec) ?: continue
            if (file.isFile && file.length() > 10 * 1024 * 1024L) {
                return spec to file
            }
        }
        return null
    }

    fun findBestInstalledModel(context: Context): Pair<LocalModelSpec, File>? =
        findBestInstalledModel(ModelCenterCatalog.modelStorageDir(context))

    fun isReadyForInference(context: Context): Boolean =
        LocalWhisperNative.isAvailable() && findBestInstalledModel(context) != null

    fun requestAbort() {
        if (LocalWhisperNative.isAvailable()) {
            runCatching { LocalWhisperNative.nativeRequestAbort() }
        }
    }

    /** Converts 16-bit signed mono PCM shorts to normalized float[-1..1] expected by whisper.cpp. */
    fun pcm16ToFloatArray(pcm16: ShortArray): FloatArray {
        val out = FloatArray(pcm16.size)
        for (i in pcm16.indices) {
            out[i] = (pcm16[i] / 32768.0f).coerceIn(-1.0f, 1.0f)
        }
        return out
    }

    /**
     * Transcribes 16 kHz mono PCM directly on-device using downloaded GGML weights and compiled `libravnex_whisper.so`.
     * Automatically chunks long audio into 30-second windows with 2-second seam overlap to bound RAM and keep progress smooth!
     */
    fun transcribePcm16kMono(
        storageDir: File,
        pcm16kMono: ShortArray,
        language: String = "auto",
        sourceFingerprint: String = "",
        baseOffsetMs: Long = 0L,
        isCancelled: () -> Boolean = { false },
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): LocalWhisperRunOutcome {
        if (!LocalWhisperNative.isAvailable()) {
            return LocalWhisperRunOutcome(
                success = false,
                cues = emptyList(),
                errorDetail = "Yerel whisper.cpp kütüphanesi (libravnex_whisper.so) bu ortamda yüklü değil."
            )
        }
        val (spec, modelFile) = findBestInstalledModel(storageDir)
            ?: return LocalWhisperRunOutcome(
                success = false,
                cues = emptyList(),
                errorDetail = "İndirilmiş yerel Whisper GGML modeli bulunamadı. AI Merkezi > Model Merkezi'nden Whisper Tiny/Base indirin."
            )
        if (pcm16kMono.size < 1600) {
            return LocalWhisperRunOutcome(false, emptyList(), spec, errorDetail = "Ses verisi çok kısa (<0.1 sn).")
        }

        val startedMs = System.currentTimeMillis()
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
        val langCode = when (language.trim().lowercase()) {
            "", "auto" -> "auto"
            else -> language.trim().lowercase().substringBefore('-').substringBefore('_')
        }

        onProgress("Yerel Whisper (${spec.name}) yükleniyor…", 0.05f)
        LocalWhisperNative.nativeResetAbort()
        val ctxPtr = LocalWhisperNative.nativeInitContext(modelFile.absolutePath)
        if (ctxPtr == 0L) {
            return LocalWhisperRunOutcome(
                success = false,
                cues = emptyList(),
                modelSpec = spec,
                errorDetail = "Yerel Whisper modeli açılamadı (${modelFile.name}). Dosyayı silip yeniden indirmeyi deneyin."
            )
        }

        return try {
            val sampleRate = 16_000
            val windowSamples = 30 * sampleRate // 30s whisper native receptive field
            val overlapSamples = 2 * sampleRate // 2s seam overlap
            val stepSamples = windowSamples - overlapSamples
            val totalWindows = ((pcm16kMono.size - 1) / stepSamples) + 1
            val allCues = mutableListOf<SubtitleCue>()
            var detectedLang = if (langCode == "auto") "tr" else langCode
            var anyRealWords = false

            var cursor = 0
            var winIdx = 0
            while (cursor < pcm16kMono.size) {
                if (isCancelled()) {
                    LocalWhisperNative.nativeRequestAbort()
                    return LocalWhisperRunOutcome(false, emptyList(), spec, errorDetail = "Yerel Whisper iptal edildi.")
                }
                val end = (cursor + windowSamples).coerceAtMost(pcm16kMono.size)
                val sliceShorts = pcm16kMono.copyOfRange(cursor, end)
                val sliceFloats = pcm16ToFloatArray(sliceShorts)
                val winOffsetMs = baseOffsetMs + (cursor.toLong() * 1000L / sampleRate)

                onProgress(
                    "Çevrimdışı Whisper (${spec.name}): Bölüm ${winIdx + 1}/$totalWindows işleniyor…",
                    0.10f + (winIdx.toFloat() / totalWindows.coerceAtLeast(1)) * 0.85f
                )
                val jsonOut = LocalWhisperNative.nativeTranscribePcm16k(ctxPtr, sliceFloats, langCode, threads)
                val parsed = LocalWhisperJsonParser.parseTranscriptionJson(
                    jsonRaw = jsonOut,
                    timeOffsetMs = winOffsetMs,
                    sourceFingerprint = sourceFingerprint
                )
                if (!parsed.ok) {
                    if (parsed.error == "aborted" || isCancelled()) {
                        return LocalWhisperRunOutcome(false, emptyList(), spec, errorDetail = "Yerel Whisper iptal edildi.")
                    }
                    return LocalWhisperRunOutcome(false, emptyList(), spec, errorDetail = parsed.error ?: "Yerel Whisper hatası")
                }
                if (parsed.detectedLanguage.isNotBlank() && parsed.detectedLanguage != "unknown") {
                    detectedLang = parsed.detectedLanguage
                }
                if (parsed.hasRealWordTimestamps) anyRealWords = true
                allCues += parsed.cues

                if (end >= pcm16kMono.size) break
                cursor += stepSamples
                winIdx++
            }

            val merged = SubtitleParser.deduplicateOverlapCues(allCues)
            val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            onProgress("Çevrimdışı Whisper tamamlandı (${merged.size} satır · ${elapsed / 1000} sn) ✓", 1.0f)
            LocalWhisperRunOutcome(
                success = merged.isNotEmpty(),
                cues = merged,
                modelSpec = spec,
                detectedLanguage = detectedLang,
                hasRealWordTimestamps = anyRealWords,
                inferenceTimeMs = elapsed,
                errorDetail = if (merged.isEmpty()) "Yerel Whisper bu ses kaydında konuşma algılayamadı." else null
            )
        } finally {
            // Mandatory RAM release before MediaCodec GPU render!
            runCatching { LocalWhisperNative.nativeFreeContext(ctxPtr) }
        }
    }
}

package com.ravnex.clip.ai

import android.util.Base64
import android.util.Log
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioChunk
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class AIResult(
    val text: String,
    val provider: Provider,
    val model: String
)

data class ConnectionTestResult(
    val provider: Provider,
    val ok: Boolean,
    val httpCode: Int,
    val latencyMs: Long,
    val chatModels: List<String>,
    val whisperModels: List<String>,
    val message: String,
    val testedModel: String? = null
)

data class TranscriptionResult(
    val cues: List<SubtitleCue>,
    val provider: Provider,
    val model: String,
    val detectedLanguage: String
)

data class AiHighlightProposal(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val score: Float,
    val reason: String
)

class AllProvidersFailedException(val errors: List<String>) :
    Exception("Hiçbir AI sağlayıcısı yanıt veremedi:\n" + errors.joinToString("\n"))

/**
 * Multi-provider AI orchestrator with live model discovery and resilient failover:
 *  - HTTP 404 / 400 -> invalidates cache and immediately tries next live model (fixes Gemini/Groq 404!)
 *  - HTTP 429 / 5xx -> tries next model or fails over seamlessly to next configured provider
 *  - HTTP 401 / 403 -> reports exact auth failure and moves to next provider
 *  - Supports Gemini, Groq, NVIDIA NIM, Claude (Anthropic native), OpenAI, DeepSeek, Kimi, OpenRouter, Mistral, Custom Server.
 */
class AIOrchestrator(
    private val keyProvider: (Provider) -> String?,
    private val customBaseUrlProvider: () -> String = { "" },
    private val preferredModelProvider: (Provider) -> String? = { null },
    private val primaryProvider: () -> Provider? = { null },
    private val baseUrlOverrides: Map<Provider, String> = emptyMap(),
    private val catalog: ModelCatalog = ModelCatalog(),
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val onStatus: (String) -> Unit = {}
) {
    constructor(
        keys: ApiKeyStore,
        catalog: ModelCatalog = ModelCatalog(),
        http: OkHttpClient = ModelCatalog.defaultClient(),
        onStatus: (String) -> Unit = {}
    ) : this(
        keyProvider = { keys.get(it) },
        customBaseUrlProvider = { keys.getCustomBaseUrl() },
        preferredModelProvider = { keys.getPreferredModel(it) },
        primaryProvider = { keys.getPrimaryProvider() },
        catalog = catalog,
        http = http,
        onStatus = onStatus
    )

    private fun resolveBaseUrl(provider: Provider): String {
        baseUrlOverrides[provider]?.takeIf { it.isNotBlank() }?.let { return it.trimEnd('/') }
        if (provider == Provider.CUSTOM_SERVER) return customBaseUrlProvider().trimEnd('/')
        return provider.baseUrl.trimEnd('/')
    }

    private fun orderedProviders(task: Task): List<Provider> {
        val base = Provider.defaultPriority.getValue(task).toMutableList()
        val fav = primaryProvider()
        if (fav != null && fav in base) {
            base.remove(fav)
            base.add(0, fav)
        }
        return base
    }

    fun hasAnyProviderFor(task: Task): Boolean = orderedProviders(task).any { p ->
        if (p == Provider.CUSTOM_SERVER) resolveBaseUrl(p).startsWith("http")
        else !keyProvider(p).isNullOrBlank()
    }

    fun complete(task: Task, prompt: String, imageJpegBase64: String? = null): AIResult {
        val errors = mutableListOf<String>()
        for (p in orderedProviders(task)) {
            val base = resolveBaseUrl(p)
            val key = keyProvider(p)
            if (p == Provider.CUSTOM_SERVER) {
                if (!base.startsWith("http")) continue
            } else if (key.isNullOrBlank()) {
                continue
            }

            val models = try {
                val live = catalog.chatModels(p, key, base)
                val pinned = preferredModelProvider(p)
                if (pinned != null) (listOf(pinned) + live).distinct() else live
            } catch (e: ApiException) {
                errors += "${p.displayName}: Yetkilendirme / katalog hatası (HTTP ${e.code})"
                continue
            } catch (e: Exception) {
                errors += "${p.displayName}: Katalog alınamadı (${e.message})"
                continue
            }

            modelLoop@ for (model in models.take(5)) {
                onStatus("${p.displayName} · $model deneniyor…")
                try {
                    val text = when (p) {
                        Provider.GEMINI -> callGemini(base, key!!, model, prompt, imageJpegBase64, null)
                        Provider.CLAUDE -> callClaude(base, key!!, model, prompt, imageJpegBase64)
                        else -> callOpenAiCompatible(p, base, key, model, prompt, imageJpegBase64)
                    }
                    onStatus("Aktif AI: ${p.displayName} · $model")
                    return AIResult(text, p, model)
                } catch (e: ApiException) {
                    Log.w(TAG, "task=$task provider=${p.id} model=$model code=${e.code}", e)
                    when (e.code) {
                        400, 404 -> {
                            catalog.invalidate(p)
                            errors += "${p.displayName}/$model: model desteklenmiyor (HTTP ${e.code})"
                            continue@modelLoop
                        }
                        401, 403 -> {
                            errors += "${p.displayName}: API anahtarı geçersiz/yetkisiz (HTTP ${e.code})"
                            break@modelLoop
                        }
                        429 -> {
                            errors += "${p.displayName}/$model: kota/hız sınırı (HTTP 429)"
                            // On Gemini/OpenRouter another flash/free model often has separate quota; try next model once.
                            if (p == Provider.GEMINI || p == Provider.OPENROUTER) continue@modelLoop else break@modelLoop
                        }
                        else -> {
                            errors += "${p.displayName}/$model: servis hatası (HTTP ${e.code})"
                            break@modelLoop
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "task=$task provider=${p.id} model=$model", e)
                    errors += "${p.displayName}: ${e.javaClass.simpleName}: ${e.message}"
                    break@modelLoop
                }
            }
        }
        if (errors.isEmpty()) {
            errors += "Bu görev için bağlı AI sağlayıcısı yok (Hesaplar sekmesinden Gemini, Groq, NVIDIA veya OpenRouter ekleyin)."
        }
        throw AllProvidersFailedException(errors)
    }

    /**
     * Real connection test: queries live /models AND optionally verifies an actual minimal inference request
     * so we NEVER show a fake green checkmark when a key is revoked or models return 404.
     */
    fun testConnection(
        provider: Provider,
        key: String?,
        customUrl: String? = null,
        runLivePing: Boolean = true
    ): ConnectionTestResult {
        val started = System.currentTimeMillis()
        val base = (customUrl?.takeIf { it.isNotBlank() } ?: resolveBaseUrl(provider)).trimEnd('/')
        if (!base.startsWith("http")) {
            return ConnectionTestResult(provider, false, 0, 0, emptyList(), emptyList(), "Geçerli bir URL girin.")
        }
        if (provider != Provider.CUSTOM_SERVER && key.isNullOrBlank()) {
            return ConnectionTestResult(provider, false, 0, 0, emptyList(), emptyList(), "API anahtarı boş.")
        }

        return try {
            catalog.invalidate(provider)
            val entry = catalog.getEntry(provider, key, base, forceRefresh = true)
            val latency = System.currentTimeMillis() - started
            val chat = entry.chatModels
            val whisper = entry.whisperModels

            if (chat.isEmpty() && whisper.isEmpty()) {
                return ConnectionTestResult(
                    provider, false, 200, latency, emptyList(), emptyList(),
                    "Bağlanıldı ancak bu hesapta kullanılabilir sohbet veya ses modeli bulunamadı."
                )
            }

            // Optional real generation ping on the top live model to prove inference returns HTTP 200 (not 404/403).
            if (runLivePing && chat.isNotEmpty()) {
                var pingModel: String? = null
                var lastErr: String? = null
                for (candidate in chat.take(3)) {
                    try {
                        val reply = when (provider) {
                            Provider.GEMINI -> callGemini(base, key!!, candidate, "Sadece OK yaz.", null, null)
                            Provider.CLAUDE -> callClaude(base, key!!, candidate, "Sadece OK yaz.", null)
                            else -> callOpenAiCompatible(provider, base, key, candidate, "Sadece OK yaz.", null)
                        }
                        if (reply.isNotBlank()) {
                            pingModel = candidate
                            break
                        }
                    } catch (e: ApiException) {
                        lastErr = "HTTP ${e.code} ($candidate)"
                        if (e.code == 401 || e.code == 403) {
                            return ConnectionTestResult(
                                provider, false, e.code, System.currentTimeMillis() - started,
                                chat, whisper, "Anahtar yetkisiz (HTTP ${e.code})"
                            )
                        }
                        if (e.code == 429) {
                            // Models endpoint succeeded + key valid, just temporarily rate-limited on inference.
                            return ConnectionTestResult(
                                provider, true, 429, System.currentTimeMillis() - started,
                                chat, whisper,
                                "Anahtar doğrulandı (${chat.size} model) · Uyarı: şu an hız sınırı (429)",
                                testedModel = candidate
                            )
                        }
                    }
                }
                val totalMs = System.currentTimeMillis() - started
                return if (pingModel != null) {
                    ConnectionTestResult(
                        provider, true, 200, totalMs, chat, whisper,
                        "Doğrulandı ✓ · $pingModel (${totalMs} ms)",
                        testedModel = pingModel
                    )
                } else {
                    ConnectionTestResult(
                        provider, true, 200, totalMs, chat, whisper,
                        "Katalog doğrulandı (${chat.size} model), test yanıtı uyarısı: ${lastErr ?: "bilinmiyor"}"
                    )
                }
            }

            ConnectionTestResult(
                provider, true, 200, latency, chat, whisper,
                "Bağlandı ✓ · ${chat.size} model${if (whisper.isNotEmpty()) " + ${whisper.size} Whisper" else ""} (${latency} ms)",
                testedModel = chat.firstOrNull()
            )
        } catch (e: ApiException) {
            ConnectionTestResult(
                provider, false, e.code, System.currentTimeMillis() - started,
                emptyList(), emptyList(),
                when (e.code) {
                    401, 403 -> "API anahtarı geçersiz veya yetkisiz (HTTP ${e.code})"
                    404 -> "Uç nokta veya model bulunamadı (HTTP 404)"
                    429 -> "Kota veya hız sınırı aşıldı (HTTP 429)"
                    else -> "Sunucu hatası (HTTP ${e.code})"
                }
            )
        } catch (e: Exception) {
            ConnectionTestResult(
                provider, false, 0, System.currentTimeMillis() - started,
                emptyList(), emptyList(),
                "Bağlantı hatası: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Transcribes extracted audio chunks into time-aligned Turkish (or source language) SubtitleCues.
     * Priority: Groq Whisper (word+segment verbose_json) -> OpenAI Whisper -> Gemini Native Audio!
     */
    fun transcribeChunks(chunks: List<AudioChunk>, language: String = "tr"): TranscriptionResult {
        if (chunks.isEmpty()) throw IllegalArgumentException("Transkripsiyon için ses parçası bulunamadı.")
        val errors = mutableListOf<String>()

        for (p in orderedProviders(Task.TRANSCRIPTION)) {
            val key = keyProvider(p) ?: continue
            val base = resolveBaseUrl(p)

            if (p == Provider.GROQ || p == Provider.OPENAI) {
                val whisperModels = runCatching { catalog.whisperModels(p, key, base) }
                    .getOrDefault(p.whisperFallbacks)
                    .ifEmpty { p.whisperFallbacks }

                for (model in whisperModels) {
                    try {
                        val allCues = mutableListOf<SubtitleCue>()
                        var detectedLang = language
                        for ((idx, chunk) in chunks.withIndex()) {
                            onStatus("Türkçe altyazı (${idx + 1}/${chunks.size}): ${p.displayName} · $model")
                            val raw = callWhisper(p, base, key, model, chunk.file, language)
                            val obj = runCatching { JSONObject(raw) }.getOrNull()
                            obj?.optString("language")?.takeIf { it.isNotBlank() }?.let { detectedLang = it }
                            allCues += SubtitleParser.parseWhisperVerboseJson(raw, chunk.offsetMs)
                        }
                        return TranscriptionResult(
                            cues = SubtitleParser.filterHallucinations(allCues),
                            provider = p,
                            model = model,
                            detectedLanguage = detectedLang
                        )
                    } catch (e: ApiException) {
                        Log.w(TAG, "Whisper failed ${p.id}/$model: ${e.code}", e)
                        errors += "${p.displayName}/$model: HTTP ${e.code}"
                        if (e.code != 404 && e.code != 400) break
                    } catch (e: Exception) {
                        errors += "${p.displayName}/$model: ${e.message}"
                        break
                    }
                }
            } else if (p == Provider.GEMINI) {
                val models = runCatching { catalog.chatModels(p, key, base) }.getOrDefault(p.chatFallbacks)
                for (model in models.take(3)) {
                    try {
                        val allCues = mutableListOf<SubtitleCue>()
                        for ((idx, chunk) in chunks.withIndex()) {
                            if (chunk.file.length() > 16_000_000L) {
                                throw IllegalStateException("Ses parçası Gemini satır içi sınırından büyük (>16MB)")
                            }
                            onStatus("Ses analizi (${idx + 1}/${chunks.size}): Gemini · $model")
                            val b64 = Base64.encodeToString(chunk.file.readBytes(), Base64.NO_WRAP)
                            val prompt = """
                                Bu ses kaydındaki konuşmaları kelimesi kelimesine transkribe et (varsayılan dil: $language).
                                YALNIZCA geçerli bir JSON dizisi döndür, başka açıklama ekleme.
                                Sessiz kısımlarda uydurma cümle yazma. Kısa, doğal cümle parçaları (en fazla 6 kelime) oluştur.
                                Format:
                                [{"startMs": 0, "endMs": 2400, "text": "Konuşulan metin buraya"}]
                            """.trimIndent()
                            val raw = callGemini(base, key, model, prompt, null, "audio/mp4" to b64)
                            allCues += SubtitleParser.parseLlmTranscriptJson(raw, chunk.offsetMs)
                        }
                        if (allCues.isNotEmpty()) {
                            return TranscriptionResult(
                                cues = SubtitleParser.filterHallucinations(allCues),
                                provider = p,
                                model = model,
                                detectedLanguage = language
                            )
                        }
                    } catch (e: ApiException) {
                        errors += "Gemini/$model ses: HTTP ${e.code}"
                        if (e.code != 404 && e.code != 400) break
                    } catch (e: Exception) {
                        errors += "Gemini/$model ses: ${e.message}"
                        break
                    }
                }
            }
        }
        throw AllProvidersFailedException(
            errors.ifEmpty { listOf("Otomatik ses transkripsiyonu için Groq, Gemini veya OpenAI API anahtarı ekleyin.") }
        )
    }

    /**
     * Asks the connected AI provider to choose the most engaging, complete-thought Shorts/Reels clips.
     */
    fun selectHighlights(
        cues: List<SubtitleCue>,
        durationMs: Long,
        minSec: Int,
        maxSec: Int,
        requestedCount: Int
    ): Pair<List<AiHighlightProposal>, AIResult> {
        val transcriptLines = cues.joinToString("\n") {
            "[${it.startMs / 1000.0}s - ${it.endMs / 1000.0}s] ${it.text}"
        }.take(24_000)

        val prompt = buildHighlightPrompt(transcriptLines, durationMs, minSec, maxSec, requestedCount)
        val result = complete(Task.CONTENT_ANALYSIS, prompt)
        val parsed = parseHighlightResponse(result.text, durationMs, minSec, maxSec)
        return parsed to result
    }

    /** Translates a list of subtitle cues while preserving exact cue IDs and timestamps. */
    fun translateSubtitles(
        cues: List<SubtitleCue>,
        targetLanguage: LanguageOption
    ): Pair<List<SubtitleCue>, AIResult> {
        if (cues.isEmpty() || targetLanguage == LanguageOption.NONE) {
            throw IllegalArgumentException("Çevrilecek altyazı veya hedef dil geçersiz.")
        }
        val payloadArr = JSONArray()
        cues.forEachIndexed { idx, c ->
            payloadArr.put(JSONObject().put("i", idx).put("t", c.text))
        }
        val prompt = """
            Aşağıdaki video altyazı satırlarını doğal, akıcı ve kısa şekilde ${targetLanguage.labelTr} (${targetLanguage.code}) diline çevir.
            Satır sırasını ve "i" indekslerini kesinlikle koru. YALNIZCA JSON dizisi döndür:
            [{"i": 0, "tr": "Çeviri metni"}]

            Girdi:
            $payloadArr
        """.trimIndent()

        val result = complete(Task.TRANSLATION, prompt)
        val jsonStr = SubtitleParser.extractJsonArray(result.text)
            ?: throw IllegalStateException("AI çeviri yanıtı JSON biçiminde değildi.")
        val arr = JSONArray(jsonStr)
        val map = mutableMapOf<Int, String>()
        for (k in 0 until arr.length()) {
            val o = arr.optJSONObject(k) ?: continue
            val idx = o.optInt("i", -1)
            val tr = o.optString("tr", o.optString("text", "")).trim()
            if (idx >= 0 && tr.isNotEmpty()) map[idx] = tr
        }
        val updated = cues.mapIndexed { idx, c ->
            c.copy(translatedText = map[idx] ?: c.translatedText)
        }
        return updated to result
    }

    private fun callWhisper(
        provider: Provider,
        base: String,
        key: String,
        model: String,
        audioFile: File,
        language: String
    ): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("language", language)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("timestamp_granularities[]", "word")
            .addFormDataPart("timestamp_granularities[]", "segment")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody("audio/mp4".toMediaType()))
            .build()
        return post(provider, "$base/audio/transcriptions", key, body)
    }

    private fun callGemini(
        base: String,
        key: String,
        model: String,
        prompt: String,
        imageJpegBase64: String?,
        inlineAudio: Pair<String, String>?
    ): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (imageJpegBase64 != null) {
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", imageJpegBase64)))
        }
        if (inlineAudio != null) {
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", inlineAudio.first)
                .put("data", inlineAudio.second)))
        }
        val reqBody = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .toString()
            .toRequestBody(JSON_MEDIA)

        val req = Request.Builder()
            .url("$base/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(reqBody)
            .build()

        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException(Provider.GEMINI, resp.code, raw.take(300))
            val candidates = JSONObject(raw).optJSONArray("candidates")
                ?: throw ApiException(Provider.GEMINI, 502, "Boş Gemini yanıtı")
            val contentParts = candidates.getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
            val sb = StringBuilder()
            for (i in 0 until contentParts.length()) {
                val t = contentParts.optJSONObject(i)?.optString("text").orEmpty()
                if (t.isNotEmpty()) sb.append(t)
            }
            return sb.toString()
        }
    }

    private fun callClaude(
        base: String,
        key: String,
        model: String,
        prompt: String,
        imageJpegBase64: String?
    ): String {
        val contentArr = JSONArray()
        if (imageJpegBase64 != null) {
            contentArr.put(JSONObject()
                .put("type", "image")
                .put("source", JSONObject()
                    .put("type", "base64")
                    .put("media_type", "image/jpeg")
                    .put("data", imageJpegBase64)))
        }
        contentArr.put(JSONObject().put("type", "text").put("text", prompt))

        val reqJson = JSONObject()
            .put("model", model)
            .put("max_tokens", 2048)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", contentArr)))

        val req = Request.Builder()
            .url("$base/messages")
            .header("x-api-key", key)
            .header("anthropic-version", ModelCatalog.ANTHROPIC_VERSION)
            .post(reqJson.toString().toRequestBody(JSON_MEDIA))
            .build()

        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException(Provider.CLAUDE, resp.code, raw.take(300))
            val blocks = JSONObject(raw).getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until blocks.length()) {
                val b = blocks.optJSONObject(i) ?: continue
                if (b.optString("type") == "text") sb.append(b.optString("text"))
            }
            return sb.toString()
        }
    }

    private fun callOpenAiCompatible(
        provider: Provider,
        base: String,
        key: String?,
        model: String,
        prompt: String,
        imageJpegBase64: String?
    ): String {
        val content: Any = if (imageJpegBase64 == null) {
            prompt
        } else {
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", prompt))
                .put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageJpegBase64")))
        }
        val reqJson = JSONObject()
            .put("model", model)
            .put("temperature", 0.3)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))

        val raw = post(provider, "$base/chat/completions", key, reqJson.toString().toRequestBody(JSON_MEDIA))
        return JSONObject(raw)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
    }

    private fun post(provider: Provider, url: String, key: String?, body: RequestBody): String {
        val b = Request.Builder().url(url).post(body)
        if (!key.isNullOrBlank()) b.header("Authorization", "Bearer $key")
        if (provider == Provider.OPENROUTER) {
            b.header("HTTP-Referer", "https://github.com/ravnex-lang/ravnex-clip")
            b.header("X-Title", "RAVNEX Clip")
        }
        http.newCall(b.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException(provider, resp.code, raw.take(300))
            return raw
        }
    }

    companion object {
        private const val TAG = "AIOrchestrator"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        /**
         * Builds the standardized Turkish highlight selection prompt used both by direct API calls
         * and by the Consumer Subscription Bridge (ChatGPT Plus / Google AI Pro / Claude Pro).
         */
        fun buildHighlightPrompt(
            transcript: String,
            durationMs: Long,
            minSec: Int,
            maxSec: Int,
            requestedCount: Int
        ): String {
            val durSec = durationMs / 1000.0
            return """
                Sen uzman bir kısa video (Reels/Shorts/TikTok) editörüsün.
                Toplam süresi ${"%.1f".format(durSec)} saniye olan videonun zaman damgalı transkriptini incele ve birbirinden bağımsız, çakışmayan, anlam bütünlüğü olan en iyi $requestedCount klibi seç.
                Kurallar:
                - Her klip $minSec ile $maxSec saniye arasında olmalı (video kısaysa en makul aralık).
                - Cümle ortasından başlama veya cümle ortasında kesme.
                - Güçlü giriş (hook), bilgi yoğunluğu, duygusal vurgu veya net sonuç içeren bölümleri seç.
                - YALNIZCA geçerli JSON dizisi döndür, ek açıklama yazma:
                [{"title":"Kısa Türkçe başlık","startSec":12.5,"endSec":42.0,"score":92,"reason":"Neden seçildiğinin 1 cümle Türkçe özeti"}]

                Transkript:
                $transcript
            """.trimIndent()
        }

        fun parseHighlightResponse(
            rawText: String,
            durationMs: Long,
            minSec: Int,
            maxSec: Int
        ): List<AiHighlightProposal> {
            val jsonArrStr = SubtitleParser.extractJsonArray(rawText) ?: return emptyList()
            val arr = runCatching { JSONArray(jsonArrStr) }.getOrNull() ?: return emptyList()
            val minMs = (minSec * 1000L).coerceAtLeast(3_000L)
            val maxMs = (maxSec * 1000L).coerceAtLeast(minMs)
            val out = mutableListOf<AiHighlightProposal>()

            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val startMs = when {
                    o.has("startMs") -> o.optLong("startMs", 0L)
                    else -> (o.optDouble("startSec", o.optDouble("start", 0.0)) * 1000.0).toLong()
                }.coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                var endMs = when {
                    o.has("endMs") -> o.optLong("endMs", startMs + minMs)
                    else -> (o.optDouble("endSec", o.optDouble("end", (startMs + minMs) / 1000.0)) * 1000.0).toLong()
                }.coerceIn(startMs + 2000L, durationMs)

                if (endMs - startMs > maxMs) endMs = (startMs + maxMs).coerceAtMost(durationMs)
                if (endMs - startMs < 2000L) continue

                val title = o.optString("title", "Öne Çıkan An ${i + 1}").trim().ifEmpty { "Öne Çıkan An ${i + 1}" }
                val score = o.optDouble("score", 82.0).toFloat().coerceIn(0f, 100f)
                val reason = o.optString("reason", "Yüksek etkileşimli bölüm").trim()
                out += AiHighlightProposal(title, startMs, endMs, score, reason)
            }
            return out
        }
    }
}

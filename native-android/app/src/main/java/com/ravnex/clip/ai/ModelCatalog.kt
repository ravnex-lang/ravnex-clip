package com.ravnex.clip.ai

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ApiException(
    val provider: Provider,
    val code: Int,
    message: String
) : Exception("${provider.displayName}: HTTP $code — $message")

data class ModelCatalogEntry(
    val chatModels: List<String>,
    val whisperModels: List<String>,
    val fetchedAtMs: Long,
    val isLive: Boolean
)

/**
 * Pure JSON parser & smart ranker for live /models responses from every provider.
 * Permanently eliminates HTTP 404/400 caused by retired model IDs (Gemini 1.5, Groq mixtral/llama-3.1-70b,
 * TTS/Orpheus/Guard/Embedding/Imagen models returned inside /models).
 */
object ModelCatalogParser {

    fun parseModels(provider: Provider, jsonBody: String): Pair<List<String>, List<String>> {
        val json = JSONObject(jsonBody)
        return when (provider) {
            Provider.GEMINI -> parseGemini(json)
            Provider.CLAUDE -> parseClaude(json)
            else -> parseOpenAiCompatible(provider, json)
        }
    }

    private fun parseGemini(json: JSONObject): Pair<List<String>, List<String>> {
        val arr = json.optJSONArray("models") ?: return emptyList<String>() to emptyList()
        val chat = mutableListOf<String>()
        val blockedFragments = listOf(
            "embedding", "imagen", "veo", "lyria", "tts", "audio", "live",
            "robotics", "computer-use", "aqa", "bison", "gecko", "-image",
            "gemini-1.0", "gemini-1.5", "gemini-pro-vision", "learnlm"
        )
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
            if ("generateContent" !in methods) continue
            val id = m.optString("name", "").removePrefix("models/").trim()
            if (id.isEmpty()) continue
            val lower = id.lowercase()
            if (!lower.startsWith("gemini-")) continue
            if (blockedFragments.any { it in lower }) continue
            chat += id
        }
        chat.sortWith(compareBy(
            { geminiRank(it) },
            { it.contains("preview") || it.contains("exp") },
            { it }
        ))
        return chat.distinct() to emptyList()
    }

    private fun geminiRank(id: String): Int {
        val l = id.lowercase()
        return when {
            l.contains("flash-lite") && (l.contains("3.") || l.contains("2.5")) -> 0
            l.contains("flash") && !l.contains("thinking") && (l.contains("3.") || l.contains("2.5")) -> 1
            l.contains("2.0-flash") -> 2
            l.contains("pro") && (l.contains("3.") || l.contains("2.5")) -> 3
            l.contains("flash") -> 4
            l.contains("pro") -> 5
            else -> 10
        }
    }

    private fun parseClaude(json: JSONObject): Pair<List<String>, List<String>> {
        val arr = json.optJSONArray("data") ?: return emptyList<String>() to emptyList()
        val chat = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val id = m.optString("id", "").trim()
            if (id.startsWith("claude-")) chat += id
        }
        chat.sortWith(compareBy(
            {
                val l = it.lowercase()
                when {
                    "sonnet" in l -> 0
                    "haiku" in l -> 1
                    "opus" in l -> 2
                    else -> 5
                }
            },
            { -it.length } // prefer dated/latest cleanly
        ))
        return chat.distinct() to emptyList()
    }

    private fun parseOpenAiCompatible(provider: Provider, json: JSONObject): Pair<List<String>, List<String>> {
        val arr = json.optJSONArray("data") ?: return emptyList<String>() to emptyList()
        val chat = mutableListOf<String>()
        val whisper = mutableListOf<String>()

        val genericBlocked = listOf(
            "embed", "rerank", "tts", "dall-e", "moderation", "guard", "safeguard",
            "orpheus", "compound", "babbage", "davinci", "realtime", "audio-preview",
            "sdxl", "stable-diffusion", "flux", "cosmos", "riva", "bionemo",
            "nemoretriever", "reward", "parse", "deplot", "kosmos", "paligemma",
            "mixtral-8x7b-32768", "llama-3.1-70b-versatile", "distil-whisper"
        )

        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            if (m.has("active") && !m.optBoolean("active", true)) continue
            val id = m.optString("id", "").trim()
            if (id.isEmpty()) continue
            val lower = id.lowercase()
            when {
                "whisper" in lower && "distil" !in lower -> whisper += id
                genericBlocked.any { it in lower } -> { /* skip non-chat / deprecated models */ }
                else -> chat += id
            }
        }

        // Order whisper models: turbo first (fastest & cheapest/free on Groq), then large-v3, then whisper-1.
        whisper.sortWith(compareBy(
            { !it.contains("turbo") },
            { !it.contains("large-v3") },
            { it }
        ))

        when (provider) {
            Provider.GROQ -> chat.sortWith(compareBy(
                { groqRank(it) },
                { it }
            ))
            Provider.NVIDIA -> chat.sortWith(compareBy(
                { nvidiaRank(it) },
                { it }
            ))
            Provider.OPENROUTER -> chat.sortWith(compareBy(
                { !it.endsWith(":free") },
                { !it.contains("llama-3.3") && !it.contains("gemini") && !it.contains("deepseek") },
                { it }
            ))
            Provider.OPENAI -> chat.sortWith(compareBy(
                {
                    when {
                        it == "gpt-4o-mini" -> 0
                        it.startsWith("gpt-4.1-mini") -> 1
                        it == "gpt-4o" -> 2
                        it.startsWith("gpt-5") -> 3
                        else -> 10
                    }
                },
                { it }
            ))
            else -> {}
        }

        return chat.distinct() to whisper.distinct()
    }

    private fun groqRank(id: String): Int {
        val l = id.lowercase()
        return when {
            l == "llama-3.3-70b-versatile" -> 0
            l == "openai/gpt-oss-120b" -> 1
            l == "llama-3.1-8b-instant" -> 2
            l == "openai/gpt-oss-20b" -> 3
            l.contains("qwen") -> 4
            l.contains("llama") -> 5
            else -> 10
        }
    }

    private fun nvidiaRank(id: String): Int {
        val l = id.lowercase()
        return when {
            l == "meta/llama-3.3-70b-instruct" -> 0
            l.contains("qwen2.5-72b") || l.contains("qwen3") -> 1
            l == "meta/llama-3.1-70b-instruct" -> 2
            l.contains("deepseek") && !l.contains("coder") -> 3
            l.contains("llama-3.1-nemotron") -> 4
            l.contains("mistral") && l.contains("instruct") -> 5
            l.contains("instruct") || l.contains("chat") -> 6
            else -> 12
        }
    }
}

/**
 * Fetches live model catalogs from every provider, caches for 20 minutes, and refreshes automatically on HTTP 404.
 */
class ModelCatalog(private val http: OkHttpClient = defaultClient()) {

    private val cache = ConcurrentHashMap<Provider, ModelCatalogEntry>()

    fun invalidate(provider: Provider) {
        cache.remove(provider)
    }

    fun getEntry(
        provider: Provider,
        key: String?,
        baseUrlOverride: String? = null,
        forceRefresh: Boolean = false
    ): ModelCatalogEntry {
        if (!forceRefresh) {
            cache[provider]?.takeIf { System.currentTimeMillis() - it.fetchedAtMs < 20 * 60_000L }?.let { return it }
        }
        val live = runCatching { fetchLive(provider, key, baseUrlOverride) }.getOrElse { e ->
            if (e is ApiException && e.code in listOf(401, 403)) throw e
            if (forceRefresh) throw e
            null
        }
        val entry = if (live != null) {
            val (chat, whisper) = live
            ModelCatalogEntry(
                chatModels = chat.ifEmpty { provider.chatFallbacks },
                whisperModels = whisper.ifEmpty { provider.whisperFallbacks },
                fetchedAtMs = System.currentTimeMillis(),
                isLive = true
            )
        } else {
            ModelCatalogEntry(
                chatModels = provider.chatFallbacks,
                whisperModels = provider.whisperFallbacks,
                fetchedAtMs = System.currentTimeMillis(),
                isLive = false
            )
        }
        cache[provider] = entry
        return entry
    }

    fun chatModels(provider: Provider, key: String?, baseUrlOverride: String? = null): List<String> =
        getEntry(provider, key, baseUrlOverride).chatModels

    fun whisperModels(provider: Provider, key: String?, baseUrlOverride: String? = null): List<String> =
        getEntry(provider, key, baseUrlOverride).whisperModels

    private fun fetchLive(
        provider: Provider,
        key: String?,
        baseUrlOverride: String?
    ): Pair<List<String>, List<String>> {
        val base = (baseUrlOverride?.takeIf { it.isNotBlank() } ?: provider.baseUrl).trimEnd('/')
        require(base.startsWith("http")) { "Geçerli sunucu adresi gerekli." }

        val reqBuilder = when (provider) {
            Provider.GEMINI -> Request.Builder()
                .url("$base/models?pageSize=200")
                .header("x-goog-api-key", key.orEmpty())
            Provider.CLAUDE -> Request.Builder()
                .url("$base/models?limit=100")
                .header("x-api-key", key.orEmpty())
                .header("anthropic-version", ANTHROPIC_VERSION)
            else -> Request.Builder()
                .url("$base/models")
                .apply {
                    if (!key.isNullOrBlank()) header("Authorization", "Bearer $key")
                    if (provider == Provider.OPENROUTER) {
                        header("HTTP-Referer", "https://github.com/ravnex-lang/ravnex-clip")
                        header("X-Title", "RAVNEX Clip")
                    }
                }
        }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiException(provider, resp.code, body.take(300))
            }
            return ModelCatalogParser.parseModels(provider, body)
        }
    }

    companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}

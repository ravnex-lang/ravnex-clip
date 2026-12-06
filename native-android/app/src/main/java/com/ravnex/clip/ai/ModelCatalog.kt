package com.ravnex.clip.ai

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ApiException(
    val provider: Provider,
    val code: Int,
    message: String,
    val retryAfterSec: Int? = null
) : Exception("${provider.displayName}: HTTP $code — ${ModelCatalogParser.redactSecrets(message)}")

data class ModelCatalogEntry(
    val chatModels: List<String>,
    val freeChatModels: List<String>,
    val whisperModels: List<String>,
    val fetchedAtMs: Long,
    val isLive: Boolean
)

/** V4.5+ capability flags inferred per live `/models` id (never assumed from provider alone). */
data class ModelCapabilities(
    val supportsText: Boolean,
    val supportsVision: Boolean,
    val supportsVideo: Boolean,
    val supportsAudio: Boolean,
    val supportsAsr: Boolean,
    val supportsJsonSchema: Boolean
)

/**
 * Pure JSON parser & smart ranker for live /models responses from every provider.
 *  - Eliminates HTTP 404/400 from retired models (Gemini 1.5, Groq mixtral/llama-3.1-70b, orpheus/guard/tts/embed).
 *  - Strictly extracts OpenRouter verified-free models (`pricing.prompt == 0 && pricing.completion == 0` OR `:free` OR `openrouter/free`)
 *    so Free-Only Mode NEVER calls a paid OpenRouter model!
 *  - V3: Provider-aware HTTP 400/402/429 root-cause diagnostics & strict secret redaction for logs/UI.
 */
object ModelCatalogParser {

    private val SECRET_REGEX = Regex(
        """(?i)(Bearer\s+[A-Za-z0-9._\-+/=]{8,}|(?:sk-ant-|sk-or-v1-|sk-proj-|sk-|gsk_|nvapi-|AIza)[A-Za-z0-9_\-]{8,})"""
    )

    data class ParsedCatalog(
        val allChat: List<String>,
        val verifiedFreeChat: List<String>,
        val whisper: List<String>
    )

    /** Masks API keys and Bearer tokens so secrets can NEVER leak into logs, diagnostics, or UI audit trails. */
    fun redactSecrets(text: String): String {
        if (text.isBlank()) return text
        return SECRET_REGEX.replace(text) { match ->
            val raw = match.value
            when {
                raw.startsWith("Bearer ", ignoreCase = true) -> "Bearer [GİZLİ]"
                raw.length > 8 -> "${raw.take(4)}…[GİZLİ]"
                else -> "[GİZLİ]"
            }
        }
    }

    /**
     * Infers native input capabilities for a provider/model id. Video input is ONLY claimed for Gemini
     * 2.0+ Flash/Flash-Lite/Pro generateContent models (Files API + inline video documented by Google);
     * every other provider is treated as text(+image) only so RAVNEX never pretends a model "watched" a video.
     */
    fun inferCapabilities(provider: Provider, modelId: String): ModelCapabilities {
        val l = modelId.lowercase()
        val isWhisper = "whisper" in l || "transcribe" in l
        return when (provider) {
            Provider.GEMINI -> {
                val ver = Regex("""gemini-(\d+(?:\.\d+)?)""").find(l)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                val modernMultimodal = ver >= 2.0 && ("flash" in l || "pro" in l)
                ModelCapabilities(
                    supportsText = true,
                    supportsVision = modernMultimodal,
                    supportsVideo = modernMultimodal,
                    supportsAudio = modernMultimodal,
                    supportsAsr = modernMultimodal,
                    supportsJsonSchema = ver >= 2.0
                )
            }
            Provider.CLAUDE -> ModelCapabilities(true, "claude-3" in l || "sonnet" in l || "opus" in l || "haiku" in l, false, false, false, false)
            Provider.OPENAI -> ModelCapabilities(
                supportsText = !isWhisper,
                supportsVision = l.startsWith("gpt-4o") || l.startsWith("gpt-4.1") || l.startsWith("gpt-5"),
                supportsVideo = false,
                supportsAudio = "audio" in l,
                supportsAsr = isWhisper,
                supportsJsonSchema = l.startsWith("gpt-4o") || l.startsWith("gpt-4.1") || l.startsWith("gpt-5")
            )
            else -> ModelCapabilities(
                supportsText = !isWhisper,
                supportsVision = "vision" in l || "-vl" in l || "llava" in l || "scout" in l || "maverick" in l || "gemini" in l,
                supportsVideo = false,
                supportsAudio = false,
                supportsAsr = isWhisper,
                supportsJsonSchema = false
            )
        }
    }

    fun parseModelsDetailed(provider: Provider, jsonBody: String): ParsedCatalog {
        val json = JSONObject(jsonBody)
        return when (provider) {
            Provider.GEMINI -> {
                val (chat, w) = parseGemini(json)
                ParsedCatalog(chat, chat, w)
            }
            Provider.CLAUDE -> {
                val (chat, w) = parseClaude(json)
                ParsedCatalog(chat, emptyList(), w)
            }
            else -> parseOpenAiCompatible(provider, json)
        }
    }

    /** Backwards-compatible helper returning (chatModels, whisperModels). */
    fun parseModels(provider: Provider, jsonBody: String, freeOnly: Boolean = false): Pair<List<String>, List<String>> {
        val d = parseModelsDetailed(provider, jsonBody)
        val chat = if (freeOnly && provider == Provider.OPENROUTER) d.verifiedFreeChat else d.allChat
        return chat to d.whisper
    }

    /**
     * V3 provider-aware HTTP error diagnosis (400 Claude credit vs bad request, 402 DeepSeek/Mistral balance,
     * 429 OpenRouter/Kimi/Groq/Gemini rate limit vs quota with Retry-After). Always redacts secrets.
     */
    fun diagnoseHttpErrorTr(
        provider: Provider?,
        httpCode: Int,
        rawBody: String,
        retryAfterSec: Int? = null
    ): String {
        val parsed = runCatching {
            val root = JSONObject(rawBody)
            val errObj = root.optJSONObject("error")
            when {
                errObj != null -> errObj.optString("message", "").ifBlank { errObj.optString("type", "") }
                root.has("message") -> root.optString("message", "")
                root.has("detail") -> root.optString("detail", "")
                else -> ""
            }
        }.getOrDefault("").trim()
        val detail = redactSecrets(parsed.ifEmpty { rawBody.replace(Regex("\\s+"), " ").trim().take(160) })
        val lower = detail.lowercase()
        val waitNote = if (retryAfterSec != null && retryAfterSec > 0) " (${retryAfterSec} sn bekle)" else ""
        val provPrefix = provider?.displayName?.let { "$it · " }.orEmpty()

        val diagnosed = when (httpCode) {
            400 -> when {
                "credit" in lower || "balance" in lower || "billing" in lower || "too low" in lower ->
                    "${provPrefix}API kredi bakiyesi yetersiz (HTTP 400): $detail"
                "decommissioned" in lower || "deprecated" in lower || "model" in lower && "not" in lower ->
                    "${provPrefix}Model artık desteklenmiyor veya adı uyumsuz (HTTP 400): $detail"
                else -> "${provPrefix}Geçersiz istek/parametre (HTTP 400): $detail"
            }
            401 -> "${provPrefix}API anahtarı geçersiz (HTTP 401): $detail"
            402 -> "${provPrefix}Hesap bakiyesi yetersiz — ödeme/kredi gerekiyor (HTTP 402): $detail"
            403 -> "${provPrefix}Erişim yetkisi veya bölge izni yok (HTTP 403): $detail"
            404 -> "${provPrefix}Model veya uç nokta bulunamadı (HTTP 404): $detail"
            429 -> when {
                provider == Provider.OPENROUTER && ("upstream" in lower || "provider" in lower || "temporarily" in lower) ->
                    "OpenRouter ücretsiz model havuzu geçici yoğun (HTTP 429)$waitNote: $detail"
                "daily" in lower || "day" in lower || "rpd" in lower || "quota" in lower || "exhausted" in lower ->
                    "${provPrefix}Günlük/hesap kotası doldu (HTTP 429)$waitNote: $detail"
                else ->
                    "${provPrefix}Dakikalık hız sınırı aşıldı (HTTP 429)$waitNote: $detail"
            }
            in 500..599 -> "${provPrefix}Sağlayıcı sunucusu geçici hata verdi (HTTP $httpCode): $detail"
            else -> detail.ifEmpty { "${provPrefix}HTTP $httpCode" }
        }
        return redactSecrets(diagnosed).take(240)
    }

    /** Backwards-compatible wrapper for concise error extraction. */
    fun extractReadableError(rawBody: String, httpCode: Int): String =
        diagnoseHttpErrorTr(null, httpCode, rawBody, null)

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
                    "haiku" in l -> 0
                    "sonnet" in l -> 1
                    "opus" in l -> 2
                    else -> 5
                }
            },
            { -it.length }
        ))
        return chat.distinct() to emptyList()
    }

    private fun parseOpenAiCompatible(provider: Provider, json: JSONObject): ParsedCatalog {
        val arr = json.optJSONArray("data") ?: return ParsedCatalog(emptyList(), emptyList(), emptyList())
        val chat = mutableListOf<String>()
        val verifiedFree = mutableListOf<String>()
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
                genericBlocked.any { it in lower } -> { /* skip non-chat / deprecated */ }
                else -> {
                    chat += id
                    if (provider == Provider.OPENROUTER) {
                        if (isOpenRouterModelVerifiedFree(id, m.optJSONObject("pricing"))) {
                            verifiedFree += id
                        }
                    } else if (provider.costTier.safeInFreeMode) {
                        verifiedFree += id
                    }
                }
            }
        }

        whisper.sortWith(compareBy({ !it.contains("turbo") }, { !it.contains("large-v3") }, { it }))

        fun sortList(list: MutableList<String>) {
            when (provider) {
                Provider.GROQ -> list.sortWith(compareBy({ groqRank(it) }, { it }))
                Provider.NVIDIA -> list.sortWith(compareBy({ nvidiaRank(it) }, { it }))
                Provider.OPENROUTER -> list.sortWith(compareBy(
                    { it != "openrouter/free" },
                    { !it.endsWith(":free") },
                    { !it.contains("llama-3.3") && !it.contains("gemini") && !it.contains("deepseek") && !it.contains("qwen") },
                    { it }
                ))
                Provider.OPENAI -> list.sortWith(compareBy({
                    when {
                        it == "gpt-4o-mini" -> 0
                        it.startsWith("gpt-4.1-mini") -> 1
                        it == "gpt-4o" -> 2
                        else -> 10
                    }
                }, { it }))
                Provider.QWEN_DASHSCOPE -> list.sortWith(compareBy({
                    when {
                        it == "qwen-plus" || it.startsWith("qwen-plus-") -> 0
                        it == "qwen-turbo" || it.startsWith("qwen-turbo-") -> 1
                        it.contains("qwen2.5-72b") || it.contains("qwen3") -> 2
                        it.contains("-vl") -> 3
                        else -> 8
                    }
                }, { it }))
                Provider.HUGGINGFACE -> list.sortWith(compareBy({
                    when {
                        it.contains("Qwen2.5-72B", ignoreCase = true) || it.contains("Llama-3.3-70B", ignoreCase = true) -> 0
                        it.contains("Instruct", ignoreCase = true) -> 2
                        else -> 8
                    }
                }, { it }))
                else -> {}
            }
        }
        sortList(chat)
        sortList(verifiedFree)

        return ParsedCatalog(chat.distinct(), verifiedFree.distinct(), whisper.distinct())
    }

    /** Strictly verifies an OpenRouter model has zero prompt & completion cost or explicit :free / free-router ID. */
    fun isOpenRouterModelVerifiedFree(id: String, pricing: JSONObject?): Boolean {
        val lower = id.lowercase()
        if (lower == "openrouter/free" || lower.endsWith(":free")) return true
        if (pricing != null) {
            val promptCost = pricing.optString("prompt", "").toDoubleOrNull()
            val compCost = pricing.optString("completion", "").toDoubleOrNull()
            if (promptCost != null && compCost != null && promptCost == 0.0 && compCost == 0.0) {
                return true
            }
        }
        return false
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

    /**
     * V4.5 Dynamic Task- & Profile-Based Live Model Router (Section 6):
     * Ranks models returned from live `/models` according to [profile] (`FAST`/`BALANCED`/`MAX_QUALITY`)
     * and [task] so heavy reasoning/translation/SEO is NEVER trapped on `gemini-3.1-flash-lite` while
     * high-throughput subtitle polish still gets fast low-latency models!
     */
    fun rankModelsFor(
        provider: Provider,
        models: List<String>,
        profile: AiQualityProfile,
        task: Task
    ): List<String> {
        if (models.size <= 1) return models
        val isLightTask = task == Task.SUBTITLE_POLISH
        return when (provider) {
            Provider.GEMINI -> models.sortedWith(compareBy(
                { geminiProfileRank(it, profile, isLightTask) },
                { it.contains("preview") || it.contains("exp") },
                { -extractGeminiVersionNumber(it) },
                { it }
            ))
            Provider.GROQ -> models.sortedWith(compareBy(
                { groqProfileRank(it, profile, isLightTask) },
                { it }
            ))
            Provider.NVIDIA -> models.sortedWith(compareBy(
                { nvidiaProfileRank(it, profile, isLightTask) },
                { it }
            ))
            Provider.CLAUDE -> models.sortedWith(compareBy(
                { claudeProfileRank(it, profile, isLightTask) },
                { -it.length }
            ))
            Provider.OPENAI -> models.sortedWith(compareBy(
                { openAiProfileRank(it, profile, isLightTask) },
                { it }
            ))
            Provider.OPENROUTER -> models.sortedWith(compareBy(
                { openRouterProfileRank(it, profile, isLightTask) },
                { it }
            ))
            else -> models
        }.distinct()
    }

    private fun extractGeminiVersionNumber(id: String): Double {
        val m = Regex("""gemini-(\d+(?:\.\d+)?)""").find(id.lowercase()) ?: return 0.0
        return m.groupValues[1].toDoubleOrNull() ?: 0.0
    }

    private fun geminiProfileRank(id: String, profile: AiQualityProfile, isLightTask: Boolean): Int {
        val l = id.lowercase()
        val isLite = l.contains("flash-lite")
        val isFlash = l.contains("flash") && !isLite && !l.contains("thinking")
        val isPro = l.contains("pro")
        val ver = extractGeminiVersionNumber(l)
        val isModern = ver >= 2.5

        return when {
            profile == AiQualityProfile.FAST || (profile == AiQualityProfile.BALANCED && isLightTask) -> when {
                isLite && ver >= 3.0 -> 0
                isLite && isModern -> 1
                isFlash && ver >= 3.0 -> 2
                isFlash && isModern -> 3
                l.contains("2.0-flash") -> 4
                isPro && isModern -> 5
                else -> 10
            }
            profile == AiQualityProfile.BALANCED -> when {
                isFlash && ver >= 3.0 -> 0
                isFlash && isModern -> 1
                isPro && ver >= 3.0 -> 2
                isLite && ver >= 3.0 -> 3
                isLite && isModern -> 4
                isPro && isModern -> 5
                l.contains("2.0-flash") -> 6
                else -> 10
            }
            else -> when { // MAX_QUALITY
                isPro && ver >= 3.0 -> 0
                isPro && isModern -> 1
                isFlash && ver >= 3.0 -> 2
                isFlash && isModern -> 3
                isLite && ver >= 3.0 -> 4
                isLite && isModern -> 5
                else -> 10
            }
        }
    }

    private fun groqProfileRank(id: String, profile: AiQualityProfile, isLightTask: Boolean): Int {
        val l = id.lowercase()
        return when {
            profile == AiQualityProfile.FAST || (profile == AiQualityProfile.BALANCED && isLightTask) -> when {
                l == "llama-3.1-8b-instant" -> 0
                l == "openai/gpt-oss-20b" -> 1
                l == "llama-3.3-70b-versatile" -> 2
                l == "openai/gpt-oss-120b" -> 3
                else -> groqRank(id) + 4
            }
            profile == AiQualityProfile.MAX_QUALITY -> when {
                l == "openai/gpt-oss-120b" -> 0
                l == "llama-3.3-70b-versatile" -> 1
                l.contains("qwen") && l.contains("32b") -> 2
                l == "openai/gpt-oss-20b" -> 3
                l == "llama-3.1-8b-instant" -> 4
                else -> groqRank(id) + 5
            }
            else -> groqRank(id)
        }
    }

    private fun nvidiaProfileRank(id: String, profile: AiQualityProfile, isLightTask: Boolean): Int {
        val l = id.lowercase()
        return when {
            profile == AiQualityProfile.FAST || (profile == AiQualityProfile.BALANCED && isLightTask) -> when {
                l.contains("8b") || l.contains("mini") || l.contains("small") -> 0
                l == "meta/llama-3.3-70b-instruct" -> 1
                else -> nvidiaRank(id) + 2
            }
            profile == AiQualityProfile.MAX_QUALITY -> when {
                l.contains("qwen3") || l.contains("qwen2.5-72b") -> 0
                l == "meta/llama-3.3-70b-instruct" -> 1
                l.contains("deepseek-r1") || l.contains("deepseek-v3") -> 2
                else -> nvidiaRank(id) + 3
            }
            else -> nvidiaRank(id)
        }
    }

    private fun claudeProfileRank(id: String, profile: AiQualityProfile, isLightTask: Boolean): Int {
        val l = id.lowercase()
        return when {
            profile == AiQualityProfile.FAST || (profile == AiQualityProfile.BALANCED && isLightTask) -> when {
                "haiku" in l -> 0; "sonnet" in l -> 1; "opus" in l -> 2; else -> 5
            }
            profile == AiQualityProfile.MAX_QUALITY -> when {
                "opus" in l -> 0; "sonnet" in l -> 1; "haiku" in l -> 2; else -> 5
            }
            else -> when {
                "sonnet" in l -> 0; "haiku" in l -> 1; "opus" in l -> 2; else -> 5
            }
        }
    }

    private fun openAiProfileRank(id: String, profile: AiQualityProfile, isLightTask: Boolean): Int {
        val l = id.lowercase()
        return when {
            profile == AiQualityProfile.FAST || (profile == AiQualityProfile.BALANCED && isLightTask) -> when {
                l.startsWith("gpt-4.1-nano") || l == "gpt-4o-mini" -> 0
                l.startsWith("gpt-4.1-mini") -> 1
                l == "gpt-4o" -> 2
                else -> 10
            }
            profile == AiQualityProfile.MAX_QUALITY -> when {
                l.startsWith("gpt-4.1") && !l.contains("mini") && !l.contains("nano") -> 0
                l == "gpt-4o" -> 1
                l.startsWith("gpt-4.1-mini") -> 2
                l == "gpt-4o-mini" -> 3
                else -> 10
            }
            else -> when {
                l.startsWith("gpt-4.1-mini") -> 0
                l == "gpt-4o-mini" -> 1
                l == "gpt-4o" -> 2
                else -> 10
            }
        }
    }

    private fun openRouterProfileRank(id: String, profile: AiQualityProfile, isLightTask: Boolean): Int {
        val l = id.lowercase()
        return when {
            profile == AiQualityProfile.FAST || (profile == AiQualityProfile.BALANCED && isLightTask) -> when {
                l == "openrouter/free" -> 0
                l.contains("flash") || l.contains("8b") || l.contains("mini") -> 1
                l.endsWith(":free") -> 2
                else -> 5
            }
            profile == AiQualityProfile.MAX_QUALITY -> when {
                l.contains("70b") || l.contains("72b") || l.contains("deepseek") || l.contains("pro") || l.contains("qwen") -> 0
                l == "openrouter/free" -> 1
                l.endsWith(":free") -> 2
                else -> 5
            }
            else -> when {
                l == "openrouter/free" -> 0
                l.contains("llama-3.3") || l.contains("gemini") || l.contains("deepseek") || l.contains("qwen") -> 1
                l.endsWith(":free") -> 2
                else -> 5
            }
        }
    }
}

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
            if (e is ApiException && e.code in listOf(401, 402, 403)) throw e
            if (forceRefresh) throw e
            null
        }
        val entry = if (live != null) {
            val freeFallbacks = if (provider == Provider.OPENROUTER) {
                provider.chatFallbacks.filter { it.endsWith(":free") || it == "openrouter/free" }
            } else if (provider.costTier.safeInFreeMode) provider.chatFallbacks else emptyList()

            ModelCatalogEntry(
                chatModels = live.allChat.ifEmpty { provider.chatFallbacks },
                freeChatModels = live.verifiedFreeChat.ifEmpty { freeFallbacks },
                whisperModels = live.whisper.ifEmpty { provider.whisperFallbacks },
                fetchedAtMs = System.currentTimeMillis(),
                isLive = true
            )
        } else {
            val freeFallbacks = if (provider == Provider.OPENROUTER) {
                provider.chatFallbacks.filter { it.endsWith(":free") || it == "openrouter/free" }
            } else if (provider.costTier.safeInFreeMode) provider.chatFallbacks else emptyList()

            ModelCatalogEntry(
                chatModels = provider.chatFallbacks,
                freeChatModels = freeFallbacks,
                whisperModels = provider.whisperFallbacks,
                fetchedAtMs = System.currentTimeMillis(),
                isLive = false
            )
        }
        cache[provider] = entry
        return entry
    }

    fun chatModels(
        provider: Provider,
        key: String?,
        baseUrlOverride: String? = null,
        freeOnly: Boolean = true,
        profile: AiQualityProfile = AiQualityProfile.FAST,
        task: Task = Task.CONTENT_ANALYSIS
    ): List<String> {
        val entry = getEntry(provider, key, baseUrlOverride)
        val raw = if (freeOnly && provider == Provider.OPENROUTER) entry.freeChatModels else entry.chatModels
        return ModelCatalogParser.rankModelsFor(provider, raw, profile, task)
    }

    fun whisperModels(provider: Provider, key: String?, baseUrlOverride: String? = null): List<String> =
        getEntry(provider, key, baseUrlOverride).whisperModels

    /** Live `/models`-backed list filtered to ids with genuine native video input capability. */
    fun videoModels(
        provider: Provider,
        key: String?,
        baseUrlOverride: String? = null,
        profile: AiQualityProfile = AiQualityProfile.BALANCED
    ): List<String> = chatModels(provider, key, baseUrlOverride, freeOnly = true, profile = profile, task = Task.VISION)
        .filter { ModelCatalogParser.inferCapabilities(provider, it).supportsVideo }

    private fun fetchLive(
        provider: Provider,
        key: String?,
        baseUrlOverride: String?
    ): ModelCatalogParser.ParsedCatalog {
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
                val retryAfter = resp.header("Retry-After")?.trim()?.toIntOrNull()
                throw ApiException(
                    provider,
                    resp.code,
                    ModelCatalogParser.diagnoseHttpErrorTr(provider, resp.code, body, retryAfter),
                    retryAfter
                )
            }
            return ModelCatalogParser.parseModelsDetailed(provider, body)
        }
    }

    companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}

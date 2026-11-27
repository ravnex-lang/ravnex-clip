package com.ravnex.clip.ai

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ApiException(val provider: Provider, val code: Int, message: String) : Exception("${provider.displayName}: HTTP $code $message")

/** Fetches live model lists from each provider and caches them for 30 minutes. */
class ModelCatalog(private val http: OkHttpClient = defaultClient()) {
    private data class Entry(val chat: List<String>, val whisper: List<String>, val at: Long)
    private val cache = ConcurrentHashMap<Provider, Entry>()

    fun invalidate(p: Provider) { cache.remove(p) }

    /** Returns usable chat models (live list first, then documented fallbacks that are present or unknown). */
    fun chatModels(p: Provider, key: String): List<String> = load(p, key).chat
    fun whisperModels(p: Provider, key: String): List<String> = load(p, key).whisper

    private fun load(p: Provider, key: String): Entry {
        cache[p]?.takeIf { System.currentTimeMillis() - it.at < 30 * 60_000 }?.let { return it }
        val live = runCatching { fetch(p, key) }.getOrElse { e -> if (e is ApiException && e.code in listOf(401, 403)) throw e; null }
        val entry = if (live == null) Entry(p.chatFallbacks, p.whisperFallbacks, System.currentTimeMillis()) else {
            val (chat, whisper) = live
            // Order: preferred fallbacks that exist live first, then remaining live models.
            fun order(pref: List<String>, all: List<String>) = pref.filter { it in all } + all.filter { it !in pref }
            Entry(order(p.chatFallbacks, chat).ifEmpty { p.chatFallbacks }, order(p.whisperFallbacks, whisper).ifEmpty { p.whisperFallbacks }, System.currentTimeMillis())
        }
        cache[p] = entry
        return entry
    }

    private fun fetch(p: Provider, key: String): Pair<List<String>, List<String>> {
        val req = if (p == Provider.GEMINI) Request.Builder().url("${p.baseUrl}/models?key=$key&pageSize=200")
        else Request.Builder().url("${p.baseUrl}/models").header("Authorization", "Bearer $key")
        http.newCall(req.build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException(p, r.code, body.take(300))
            val json = JSONObject(body)
            val chat = mutableListOf<String>(); val whisper = mutableListOf<String>()
            if (p == Provider.GEMINI) {
                val arr = json.optJSONArray("models") ?: return chat to whisper
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    if ("generateContent" in methods) chat += m.getString("name").removePrefix("models/")
                }
                // Prefer flash models (fast/cheap), then pro, then others; skip embedding/imagen-only names.
                chat.sortWith(compareBy({ !it.contains("flash") }, { !it.contains("pro") }))
            } else {
                val arr = json.optJSONArray("data") ?: return chat to whisper
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    if (m.has("active") && !m.optBoolean("active", true)) continue
                    val id = m.getString("id")
                    when {
                        id.contains("whisper") -> whisper += id
                        id.contains("embed") || id.contains("tts") || id.contains("guard") || id.contains("dall-e") -> {}
                        else -> chat += id
                    }
                }
                if (p == Provider.OPENROUTER) chat.sortBy { !it.endsWith(":free") }
            }
            return chat to whisper
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    }
}

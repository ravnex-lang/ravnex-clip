package com.ravnex.clip.ai

import java.util.concurrent.ConcurrentHashMap

/**
 * Per-(provider, model, task) health state & circuit breaker preventing repeated 404/429 retry loops (V4.9+ §02F, §06).
 *
 * Guarantees:
 *  - HTTP 404 (retired / nonexistent model) blacklists `(provider, model, task)` for [BLACKLIST_404_TTL_MS] (30 min)
 *    so subsequent pipeline steps NEVER hit the same dead model again.
 *  - HTTP 401/403 marks the provider's auth invalid until user updates the key or triggers manual retest.
 *  - HTTP 402 marks provider balance/credit exhausted (zero wasted calls).
 *  - HTTP 429 parses `Retry-After` and distinguishes transient RPM rate-limit vs daily RPD/shared quota exhaustion,
 *    putting the model (or shared quota group) on deterministic cooldown and routing immediately to healthy fallbacks.
 *  - HTTP 5xx applies short escalating cooldown on repeated failures without permanently killing a healthy provider.
 */
enum class ModelHealthState(val labelTr: String) {
    HEALTHY("Sağlıklı"),
    BLACKLISTED_404("Model Yok / Emekli (404)"),
    AUTH_INVALID("Anahtar / Yetki Hatası (401/403)"),
    NO_BALANCE("Bakiye / Kredi Gerekli (402)"),
    RATE_LIMITED_429("Hız Sınırı Beklemede (429)"),
    QUOTA_EXHAUSTED_429("Günlük Kota Doldu (429)"),
    TRANSIENT_5XX("Sunucu Geçici Hata (5xx)")
}

data class ModelHealthRecord(
    val provider: Provider,
    val model: String,
    val task: Task?,
    val state: ModelHealthState,
    val httpCode: Int,
    val cooldownUntilMs: Long,
    val consecutiveFailures: Int,
    val lastErrorSummary: String,
    val updatedAtMs: Long
)

data class SkipDecision(
    val shouldSkip: Boolean,
    val reason: String = "",
    val state: ModelHealthState = ModelHealthState.HEALTHY,
    val remainingCooldownMs: Long = 0L
)

class ModelHealthRegistry(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val BLACKLIST_404_TTL_MS = 30L * 60L * 1000L          // 30 minutes
        const val DAILY_QUOTA_COOLDOWN_MS = 15L * 60L * 1000L       // 15 minutes
        const val MIN_RPM_COOLDOWN_MS = 15_000L                      // 15 seconds
        const val MAX_RPM_COOLDOWN_MS = 90_000L                      // 90 seconds
        const val TRANSIENT_5XX_COOLDOWN_MS = 30_000L               // 30 seconds
        const val AUTH_ERROR_TTL_MS = 10L * 60L * 1000L             // 10 minutes (cleared immediately on key edit)

        /** Shared app-wide health registry across AIOrchestrator calls within a session. */
        val global: ModelHealthRegistry = ModelHealthRegistry()
    }

    private data class ModelTaskKey(val provider: Provider, val model: String, val task: Task)
    private data class ProviderGroupKey(val provider: Provider, val group: String)

    private val modelTaskRecords = ConcurrentHashMap<ModelTaskKey, ModelHealthRecord>()
    private val providerWideRecords = ConcurrentHashMap<Provider, ModelHealthRecord>()
    private val quotaGroupRecords = ConcurrentHashMap<ProviderGroupKey, ModelHealthRecord>()

    /** Checks if `(provider, model, task)` should be skipped right now without issuing any HTTP call! */
    fun checkSkip(provider: Provider, model: String, task: Task): SkipDecision {
        val now = clockMs()

        // 1. Provider-wide auth / balance / shared-quota block
        providerWideRecords[provider]?.let { rec ->
            if (rec.cooldownUntilMs > now) {
                return SkipDecision(
                    shouldSkip = true,
                    reason = "${provider.displayName}: ${rec.state.labelTr} (${rec.lastErrorSummary.take(80)})",
                    state = rec.state,
                    remainingCooldownMs = rec.cooldownUntilMs - now
                )
            } else {
                providerWideRecords.remove(provider, rec)
            }
        }

        // 2. Shared quota group (e.g., Gemini free-tier daily quota across same model family)
        val group = resolveQuotaGroup(provider, model)
        if (group != null) {
            quotaGroupRecords[ProviderGroupKey(provider, group)]?.let { rec ->
                if (rec.cooldownUntilMs > now) {
                    return SkipDecision(
                        shouldSkip = true,
                        reason = "${provider.displayName} [$group]: ${rec.state.labelTr} (${(rec.cooldownUntilMs - now) / 1000}s)",
                        state = rec.state,
                        remainingCooldownMs = rec.cooldownUntilMs - now
                    )
                } else {
                    quotaGroupRecords.remove(ProviderGroupKey(provider, group), rec)
                }
            }
        }

        // 3. Exact `(provider, model, task)` record (404 blacklist, RPM 429 cooldown, repeated 5xx)
        val key = ModelTaskKey(provider, model, task)
        modelTaskRecords[key]?.let { rec ->
            if (rec.cooldownUntilMs > now) {
                return SkipDecision(
                    shouldSkip = true,
                    reason = "${provider.displayName} · $model: ${rec.state.labelTr} (${(rec.cooldownUntilMs - now) / 1000}s)",
                    state = rec.state,
                    remainingCooldownMs = rec.cooldownUntilMs - now
                )
            } else {
                modelTaskRecords.remove(key, rec)
            }
        }
        return SkipDecision(shouldSkip = false)
    }

    /** Records a verified successful inference response — restores full health immediately. */
    fun recordSuccess(provider: Provider, model: String, task: Task) {
        modelTaskRecords.remove(ModelTaskKey(provider, model, task))
        providerWideRecords.remove(provider)
    }

    /** Records an HTTP error and updates circuit breaker / cooldown state deterministically. */
    fun recordHttpError(
        provider: Provider,
        model: String,
        task: Task,
        httpCode: Int,
        message: String,
        retryAfterSec: Int? = null
    ): ModelHealthRecord {
        val now = clockMs()
        val msgLower = message.lowercase()
        val key = ModelTaskKey(provider, model, task)
        val prevFailures = (modelTaskRecords[key]?.consecutiveFailures ?: 0) + 1
        val safeMsg = ModelCatalogParser.redactSecrets(message).take(140)

        return when (httpCode) {
            404 -> {
                val rec = ModelHealthRecord(
                    provider = provider, model = model, task = task,
                    state = ModelHealthState.BLACKLISTED_404,
                    httpCode = 404,
                    cooldownUntilMs = now + BLACKLIST_404_TTL_MS,
                    consecutiveFailures = prevFailures,
                    lastErrorSummary = safeMsg,
                    updatedAtMs = now
                )
                modelTaskRecords[key] = rec
                // Also blacklist this dead model across ALL chat tasks for the same provider!
                if (task != Task.TRANSCRIPTION) {
                    for (t in listOf(Task.CONTENT_ANALYSIS, Task.SUBTITLE_POLISH, Task.VISION, Task.TRANSLATION, Task.SEO)) {
                        modelTaskRecords[ModelTaskKey(provider, model, t)] = rec.copy(task = t)
                    }
                }
                rec
            }
            401, 403 -> {
                val rec = ModelHealthRecord(
                    provider = provider, model = model, task = task,
                    state = ModelHealthState.AUTH_INVALID,
                    httpCode = httpCode,
                    cooldownUntilMs = now + AUTH_ERROR_TTL_MS,
                    consecutiveFailures = prevFailures,
                    lastErrorSummary = safeMsg,
                    updatedAtMs = now
                )
                providerWideRecords[provider] = rec
                rec
            }
            402 -> {
                val rec = ModelHealthRecord(
                    provider = provider, model = model, task = task,
                    state = ModelHealthState.NO_BALANCE,
                    httpCode = 402,
                    cooldownUntilMs = now + DAILY_QUOTA_COOLDOWN_MS,
                    consecutiveFailures = prevFailures,
                    lastErrorSummary = safeMsg,
                    updatedAtMs = now
                )
                providerWideRecords[provider] = rec
                rec
            }
            429 -> {
                val isDaily = isDailyQuotaExhausted(msgLower)
                val cooldownMs = if (isDaily) {
                    DAILY_QUOTA_COOLDOWN_MS
                } else {
                    val headerMs = (retryAfterSec?.coerceIn(5, 90) ?: 0) * 1000L
                    val escalatedMs = (MIN_RPM_COOLDOWN_MS * (1L shl (prevFailures - 1).coerceAtMost(3)))
                        .coerceAtMost(MAX_RPM_COOLDOWN_MS)
                    maxOf(headerMs, escalatedMs)
                }
                val state = if (isDaily) ModelHealthState.QUOTA_EXHAUSTED_429 else ModelHealthState.RATE_LIMITED_429
                val rec = ModelHealthRecord(
                    provider = provider, model = model, task = task,
                    state = state,
                    httpCode = 429,
                    cooldownUntilMs = now + cooldownMs,
                    consecutiveFailures = prevFailures,
                    lastErrorSummary = safeMsg,
                    updatedAtMs = now
                )
                modelTaskRecords[key] = rec
                // If daily quota exhausted on shared project quota (e.g., OpenRouter :free 50/day or Gemini daily project limit)
                if (isDaily) {
                    val group = resolveQuotaGroup(provider, model)
                    if (group != null) {
                        quotaGroupRecords[ProviderGroupKey(provider, group)] = rec
                    }
                }
                rec
            }
            in 500..599 -> {
                val cooldownMs = if (prevFailures >= 2) TRANSIENT_5XX_COOLDOWN_MS * prevFailures.coerceAtMost(3) else 0L
                val rec = ModelHealthRecord(
                    provider = provider, model = model, task = task,
                    state = ModelHealthState.TRANSIENT_5XX,
                    httpCode = httpCode,
                    cooldownUntilMs = now + cooldownMs,
                    consecutiveFailures = prevFailures,
                    lastErrorSummary = safeMsg,
                    updatedAtMs = now
                )
                if (cooldownMs > 0L) modelTaskRecords[key] = rec
                rec
            }
            else -> {
                ModelHealthRecord(
                    provider = provider, model = model, task = task,
                    state = ModelHealthState.HEALTHY,
                    httpCode = httpCode,
                    cooldownUntilMs = now,
                    consecutiveFailures = prevFailures,
                    lastErrorSummary = safeMsg,
                    updatedAtMs = now
                )
            }
        }
    }

    /** Clears all cached errors/cooldowns for a provider (call when user saves a new key or runs manual test!). */
    fun clearProvider(provider: Provider) {
        providerWideRecords.remove(provider)
        modelTaskRecords.keys.removeIf { it.provider == provider }
        quotaGroupRecords.keys.removeIf { it.provider == provider }
    }

    fun clearAll() {
        modelTaskRecords.clear()
        providerWideRecords.clear()
        quotaGroupRecords.clear()
    }

    /** Returns active non-expired circuit-breaker records for honest UI diagnostics. */
    fun activeIncidents(): List<ModelHealthRecord> {
        val now = clockMs()
        val out = mutableListOf<ModelHealthRecord>()
        providerWideRecords.values.filter { it.cooldownUntilMs > now }.forEach { out += it }
        quotaGroupRecords.values.filter { it.cooldownUntilMs > now }.forEach { out += it }
        modelTaskRecords.values.filter { it.cooldownUntilMs > now }.forEach { out += it }
        return out.distinctBy { Triple(it.provider, it.model, it.state) }.sortedByDescending { it.updatedAtMs }
    }

    fun isDailyQuotaExhausted(msgLower: String): Boolean =
        "günlük" in msgLower ||
            "daily" in msgLower ||
            "rpd" in msgLower ||
            "per day" in msgLower ||
            "per_day" in msgLower ||
            "free-models-per-day" in msgLower ||
            ("quota" in msgLower && ("exhausted" in msgLower || "exceeded" in msgLower || "limit: 0" in msgLower))

    private fun resolveQuotaGroup(provider: Provider, model: String): String? = when (provider) {
        Provider.OPENROUTER -> if (model.endsWith(":free", ignoreCase = true) || model == "openrouter/free") "openrouter_free_daily" else null
        Provider.GEMINI -> {
            val m = model.lowercase()
            when {
                "flash-lite" in m -> "gemini_flash_lite_daily"
                "flash" in m -> "gemini_flash_daily"
                "pro" in m -> "gemini_pro_daily"
                else -> null
            }
        }
        Provider.GROQ -> if ("whisper" in model.lowercase()) "groq_whisper_daily" else null
        else -> null
    }
}

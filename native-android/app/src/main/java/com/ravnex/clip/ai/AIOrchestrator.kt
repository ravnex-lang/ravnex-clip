package com.ravnex.clip.ai

import android.util.Base64
import android.util.Log
import com.ravnex.clip.model.AiUsageEvent
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioChunk
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sin
import kotlin.random.Random

data class AIResult(
    val text: String,
    val provider: Provider,
    val model: String,
    val qualityProfile: AiQualityProfile = AiQualityProfile.BALANCED,
    val primaryAttemptedModel: String = model,
    val wasFallback: Boolean = false,
    val fallbackReason: String? = null
)

data class SubtitleBatchProgress(
    val completedBatches: Int,
    val totalBatches: Int,
    val completedCues: Int,
    val totalCues: Int,
    val activeModel: String? = null,
    val waitReason: String? = null,
    val elapsedMs: Long = 0L
)

data class SubtitlePolishOutcome(
    val cues: List<SubtitleCue>,
    val result: AIResult?,
    val polishedBatchCount: Int,
    val totalBatchCount: Int,
    val skippedReason: String? = null,
    val cachedBatchCount: Int = 0
)

enum class StageState(val labelTr: String, val isSuccess: Boolean) {
    PASSED("Başarılı ✓", true),
    FAILED("Başarısız ✕", false),
    RATE_LIMITED("Kota/Hız Sınırı (429)", false),
    NO_BALANCE("Bakiye/Ödeme Gerekli (402)", false),
    PAID_BLOCKED("Ücretsiz Modda Kilitli", false),
    NOT_SUPPORTED("Bu Sağlayıcıda Yok", false),
    NOT_TESTED("Test Edilmedi", false)
}

data class StageCheck(
    val state: StageState,
    val httpCode: Int = 0,
    val detail: String = ""
)

/**
 * Honest 4-stage connection test result (Section 11):
 *  1. Key saved
 *  2. Live /models catalog access
 *  3. Real minimal chat inference response
 *  4. Real ASR audio transcription test (for ASR-capable providers)
 * NEVER marks HTTP 402, 429, 400, 401, 403, or 404 as green/passed!
 */
data class ConnectionTestResult(
    val provider: Provider,
    val keySaved: Boolean,
    val catalog: StageCheck,
    val chat: StageCheck,
    val asr: StageCheck,
    val latencyMs: Long,
    val chatModels: List<String>,
    val freeChatModels: List<String>,
    val whisperModels: List<String>,
    val testedModel: String? = null
) {
    /** Overall ok ONLY when catalog AND at least one real inference stage (chat or asr) genuinely PASSED! */
    val ok: Boolean get() = catalog.state.isSuccess && (chat.state.isSuccess || asr.state.isSuccess)
    val httpCode: Int get() = when {
        chat.httpCode > 0 && !chat.state.isSuccess -> chat.httpCode
        catalog.httpCode > 0 -> catalog.httpCode
        else -> asr.httpCode
    }
    val message: String get() = buildString {
        append("Katalog: ${catalog.state.labelTr}")
        if (catalog.detail.isNotBlank()) append(" (${catalog.detail})")
        append(" · Sohbet: ${chat.state.labelTr}")
        if (chat.detail.isNotBlank()) append(" (${chat.detail})")
        if (provider.supportsAudioAsr) {
            append(" · Ses/ASR: ${asr.state.labelTr}")
            if (asr.detail.isNotBlank()) append(" (${asr.detail})")
        }
    }
}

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
    val reason: String,
    val hookType: String = ""
)

/** One compact MP4 segment (or a whole small file + offsets) sent to a Gemini video-capable model. */
data class VideoSegmentInput(
    val file: File,
    val mimeType: String = "video/mp4",
    val startOffsetSec: Double? = null,
    val endOffsetSec: Double? = null,
    val fps: Double? = null,
    val label: String = ""
)

/** Honest audit of a Gemini video call: transport used + every uploaded and deleted Files API resource. */
data class VideoCompletionResult(
    val ai: AIResult,
    val transport: String,
    val totalBytes: Long,
    val uploadedFileNames: List<String>,
    val deletedFileNames: List<String>
)

class AllProvidersFailedException(val errors: List<String>) :
    Exception("Hiçbir uygun AI sağlayıcısı yanıt veremedi:\n" + errors.joinToString("\n"))

/**
 * V4.5 Multi-provider AI Orchestrator with live-catalog Quality Profiles, active HTTP cancellation,
 * bounded dynamic subtitle polish/translation batching, and strict Zero-Cost governance:
 *  - Free-Only Mode (default ON): NEVER calls PAID_API providers without explicit per-provider opt-in,
 *    and NEVER calls paid models on OpenRouter (strictly :free / pricing == 0 only!).
 *  - Dynamic AiQualityProfile (FAST / BALANCED / MAX_QUALITY) + task-based model routing (not trapped on flash-lite!).
 *  - Real active OkHttp Call cancellation (`cancelActiveCalls()`) + jittered Retry-After + transparent fallback disclosure.
 *  - Separate 4-stage real testing (Key -> Catalog -> Real Chat -> Real WAV ASR).
 */
class AIOrchestrator(
    private val keyProvider: (Provider) -> String?,
    private val customBaseUrlProvider: () -> String = { "" },
    private val preferredModelProvider: (Provider) -> String? = { null },
    private val primaryProvider: () -> Provider? = { null },
    private val freeOnlyModeProvider: () -> Boolean = { true },
    private val providerEnabledProvider: (Provider) -> Boolean = { true },
    private val paidAllowedProvider: (Provider) -> Boolean = { it.costTier.safeInFreeMode },
    private val qualityProfileProvider: () -> AiQualityProfile = { AiQualityProfile.FAST },
    private val baseUrlOverrides: Map<Provider, String> = emptyMap(),
    private val catalog: ModelCatalog = ModelCatalog(),
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val retryBackoffBaseMs: Long = 1_200L,
    private val healthRegistry: ModelHealthRegistry = if (baseUrlOverrides.isNotEmpty()) ModelHealthRegistry() else ModelHealthRegistry.global,
    private val executionPolicyProvider: () -> com.ravnex.clip.ai.hub.AiExecutionPolicy = { com.ravnex.clip.ai.hub.AiExecutionPolicy.HYBRID },
    private val uploadConsentProvider: () -> com.ravnex.clip.ai.hub.DataUploadConsentMatrix = { com.ravnex.clip.ai.hub.DataUploadConsentMatrix() },
    private val onStatus: (String) -> Unit = {},
    private val onRetryWait: (String?) -> Unit = {},
    private val onUsageEvent: (AiUsageEvent) -> Unit = {}
) {
    private val activeCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap())

    @Volatile
    private var cancelled = false

    constructor(
        keys: ApiKeyStore,
        catalog: ModelCatalog = ModelCatalog(),
        http: OkHttpClient = ModelCatalog.defaultClient(),
        qualityProfileOverride: (() -> AiQualityProfile)? = null,
        healthRegistry: ModelHealthRegistry = ModelHealthRegistry.global,
        onStatus: (String) -> Unit = {},
        onRetryWait: (String?) -> Unit = {},
        onUsageEvent: (AiUsageEvent) -> Unit = {}
    ) : this(
        keyProvider = { keys.get(it) },
        customBaseUrlProvider = { keys.getCustomBaseUrl() },
        preferredModelProvider = { keys.getPreferredModel(it) },
        primaryProvider = { keys.getPrimaryProvider() },
        freeOnlyModeProvider = { keys.isFreeOnlyMode() },
        providerEnabledProvider = { keys.isProviderEnabled(it) },
        paidAllowedProvider = { keys.isPaidProviderAllowed(it) },
        qualityProfileProvider = qualityProfileOverride ?: { keys.getAiQualityProfile() },
        catalog = catalog,
        http = http,
        healthRegistry = healthRegistry,
        executionPolicyProvider = { keys.getAiExecutionPolicy() },
        uploadConsentProvider = { keys.getDataUploadConsent() },
        onStatus = onStatus,
        onRetryWait = onRetryWait,
        onUsageEvent = onUsageEvent
    )

    fun isCancelled(): Boolean = cancelled || Thread.currentThread().isInterrupted

    fun resetCancellation() {
        cancelled = false
    }

    /** Immediately aborts all in-flight HTTP calls and prevents new retries/batches. */
    fun cancelActiveCalls() {
        cancelled = true
        onRetryWait(null)
        val snapshot = activeCalls.toList()
        snapshot.forEach { call -> runCatching { call.cancel() } }
        activeCalls.clear()
    }

    private fun checkNotCancelled() {
        if (isCancelled()) throw CancellationException("AI işlemi kullanıcı tarafından iptal edildi.")
    }

    private fun sleepInterruptibly(ms: Long) {
        if (ms <= 0L) return
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            checkNotCancelled()
            val rem = (end - System.currentTimeMillis()).coerceAtMost(100L)
            if (rem > 0L) {
                try {
                    Thread.sleep(rem)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException("AI bekleme iptal edildi.")
                }
            }
        }
    }

    private fun <T> executeRegisteredCall(req: Request, parse: (okhttp3.Response) -> T): T {
        checkNotCancelled()
        val call = http.newCall(req)
        activeCalls.add(call)
        return try {
            call.execute().use { resp ->
                checkNotCancelled()
                parse(resp)
            }
        } catch (e: IOException) {
            if (cancelled || call.isCanceled()) {
                throw CancellationException("AI ağ isteği iptal edildi.")
            }
            throw e
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun resolveBaseUrl(provider: Provider): String {
        baseUrlOverrides[provider]?.takeIf { it.isNotBlank() }?.let { return it.trimEnd('/') }
        if (provider == Provider.CUSTOM_SERVER) return customBaseUrlProvider().trimEnd('/')
        return provider.baseUrl.trimEnd('/')
    }

    fun isProviderPermitted(provider: Provider): Boolean {
        if (!providerEnabledProvider(provider)) return false
        val base = resolveBaseUrl(provider)
        val hasCred = if (provider == Provider.CUSTOM_SERVER) base.startsWith("http") else !keyProvider(provider).isNullOrBlank()
        if (!hasCred) return false
        if (freeOnlyModeProvider() && !provider.costTier.safeInFreeMode && !paidAllowedProvider(provider)) {
            return false
        }
        return true
    }

    fun orderedPermittedProviders(task: Task, excludeProviders: Set<Provider> = emptySet()): List<Provider> {
        val base = Provider.defaultPriority.getValue(task).toMutableList()
        val fav = primaryProvider()
        if (fav != null && fav in base) {
            base.remove(fav)
            base.add(0, fav)
        }
        return base.filter { it !in excludeProviders && isProviderPermitted(it) }
    }

    fun hasAnyProviderFor(task: Task): Boolean = orderedPermittedProviders(task).isNotEmpty()

    fun currentExecutionPolicy(): com.ravnex.clip.ai.hub.AiExecutionPolicy = executionPolicyProvider()

    fun currentUploadConsent(): com.ravnex.clip.ai.hub.DataUploadConsentMatrix = uploadConsentProvider()

    fun resolveCacheSignatureForAsr(language: String): String {
        val top = orderedPermittedProviders(Task.TRANSCRIPTION).firstOrNull()
        val provId = top?.id ?: "none"
        val pref = top?.let { preferredModelProvider(it) } ?: "auto"
        return "${provId}_${pref}_${language}_v45"
    }

    fun complete(
        task: Task,
        prompt: String,
        imagesJpegBase64: List<String> = emptyList(),
        excludeProviders: Set<Provider> = emptySet(),
        profileOverride: AiQualityProfile? = null
    ): AIResult {
        checkNotCancelled()
        val policy = executionPolicyProvider()
        val consent = uploadConsentProvider()
        if (policy == com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY) {
            val msg = "AI Hub 'Sadece Yerel (Çevrimdışı)' modunda — bulut AI isteği yapılmadı ($task)."
            com.ravnex.clip.ai.hub.AiHubRouter.recordTelemetry(
                com.ravnex.clip.ai.hub.AiRouteTelemetryRecord(
                    System.currentTimeMillis(), task, com.ravnex.clip.ai.hub.RouteExecutionMode.LOCAL_ON_DEVICE,
                    "local", "on-device", false, 0L, "Bulut çıkışı engellendi", msg
                )
            )
            throw AllProvidersFailedException(listOf(msg))
        }
        if (!consent.isPermittedFor(task, includesVideoMedia = imagesJpegBase64.isNotEmpty())) {
            val msg = consent.blockedReasonTr(task, includesVideoMedia = imagesJpegBase64.isNotEmpty())
            com.ravnex.clip.ai.hub.AiHubRouter.recordTelemetry(
                com.ravnex.clip.ai.hub.AiRouteTelemetryRecord(
                    System.currentTimeMillis(), task, com.ravnex.clip.ai.hub.RouteExecutionMode.BLOCKED_BY_POLICY,
                    "blocked", "-", false, 0L, "İzin kapalı", msg
                )
            )
            throw AllProvidersFailedException(listOf(msg))
        }
        val startedAtMs = System.currentTimeMillis()
        val errors = mutableListOf<String>()
        val freeOnly = freeOnlyModeProvider()
        val effectiveProfile = profileOverride ?: qualityProfileProvider()
        val candidates = orderedPermittedProviders(task, excludeProviders)
        val routePlan = com.ravnex.clip.ai.hub.AiHubRouter.planRoute(
            task = task,
            policy = policy,
            consent = consent,
            qualityProfile = effectiveProfile,
            permittedCloudProviders = candidates,
            includesVideoMedia = imagesJpegBase64.isNotEmpty(),
            freeOnlyMode = freeOnly,
            healthRegistry = healthRegistry
        )
        if (routePlan.mode == com.ravnex.clip.ai.hub.RouteExecutionMode.BLOCKED_BY_POLICY) {
            throw AllProvidersFailedException(listOf(routePlan.reasonTr))
        }
        val safePrompt = com.ravnex.clip.ai.hub.PromptInjectionGuard.redactSecrets(prompt)
        val requiresVision = task == Task.VISION || imagesJpegBase64.isNotEmpty()
        var firstAttemptedModel: String? = null
        var firstFailureReason: String? = null

        for (p in candidates) {
            checkNotCancelled()
            if (requiresVision && !p.supportsVision) {
                errors += "${p.displayName}: Görsel (Vision) desteklemiyor — atlandı."
                continue
            }
            val base = resolveBaseUrl(p)
            val key = keyProvider(p)

            val models = try {
                val live = catalog.chatModels(p, key, base, freeOnly = freeOnly, profile = effectiveProfile, task = task)
                val pinned = preferredModelProvider(p)?.takeIf { pinnedId ->
                    // Never allow a paid pinned OpenRouter model in strict free-only mode
                    !(freeOnly && p == Provider.OPENROUTER && !ModelCatalogParser.isOpenRouterModelVerifiedFree(pinnedId, null))
                }
                val combined = if (pinned != null) (listOf(pinned) + live).distinct() else live
                if (requiresVision) {
                    val visionCapable = combined.filter { m -> ModelCatalogParser.inferCapabilities(p, m).supportsVision }
                    if (visionCapable.isNotEmpty()) visionCapable else emptyList()
                } else {
                    combined
                }
            } catch (e: ApiException) {
                recordUsage(task, p, "catalog", false, "HTTP ${e.code}: ${e.message}")
                val reason = "${p.displayName}: Katalog hatası (HTTP ${e.code})"
                errors += reason
                if (firstFailureReason == null) firstFailureReason = reason
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordUsage(task, p, "catalog", false, e.message ?: "ağ hatası")
                val reason = "${p.displayName}: Katalog alınamadı (${ModelCatalogParser.redactSecrets(e.message.orEmpty())})"
                errors += reason
                if (firstFailureReason == null) firstFailureReason = reason
                continue
            }

            if (models.isEmpty()) {
                errors += if (requiresVision) "${p.displayName}: Görsel (Vision) destekli uygun model yok"
                else "${p.displayName}: Ücretsiz modda kullanılabilir model yok"
                continue
            }

            modelLoop@ for (model in models.take(4)) {
                checkNotCancelled()
                val skip = healthRegistry.checkSkip(p, model, task)
                if (skip.shouldSkip) {
                    if (firstAttemptedModel == null) firstAttemptedModel = "${p.displayName} · $model"
                    if (firstFailureReason == null) firstFailureReason = skip.reason
                    errors += skip.reason
                    if (skip.state == ModelHealthState.AUTH_INVALID || skip.state == ModelHealthState.NO_BALANCE) {
                        break@modelLoop
                    }
                    continue@modelLoop
                }
                if (firstAttemptedModel == null) firstAttemptedModel = "${p.displayName} · $model"
                onStatus("${p.displayName} · $model (${effectiveProfile.labelTr}) çalışıyor…")
                try {
                    val text = executeWithTransientRetry(p, model) {
                        when (p) {
                            Provider.GEMINI -> callGemini(base, key!!, model, safePrompt, imagesJpegBase64, null)
                            Provider.CLAUDE -> callClaude(base, key!!, model, safePrompt, imagesJpegBase64)
                            else -> callOpenAiCompatible(p, base, key, model, safePrompt, imagesJpegBase64)
                        }
                    }
                    if (text.isBlank()) throw ApiException(p, 502, "Boş model yanıtı")
                    healthRegistry.recordSuccess(p, model, task)
                    onRetryWait(null)
                    val curLabel = "${p.displayName} · $model"
                    val wasFallback = firstAttemptedModel != curLabel
                    val statusTag = if (wasFallback) "Yedek AI aktif: $curLabel (önceki: ${firstFailureReason?.take(55) ?: firstAttemptedModel})" else "Aktif AI: $curLabel"
                    onStatus(statusTag)
                    recordUsage(task, p, model, true, if (wasFallback) "OK (fallback: ${effectiveProfile.id})" else "OK (${effectiveProfile.id})")
                    com.ravnex.clip.ai.hub.AiHubRouter.recordTelemetry(
                        com.ravnex.clip.ai.hub.AiRouteTelemetryRecord(
                            timestampMs = System.currentTimeMillis(),
                            task = task,
                            mode = if (p.costTier.safeInFreeMode) com.ravnex.clip.ai.hub.RouteExecutionMode.FREE_CLOUD else com.ravnex.clip.ai.hub.RouteExecutionMode.PAID_OPT_IN,
                            providerId = p.id,
                            model = model,
                            success = true,
                            latencyMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                            dataUploadedTr = if (imagesJpegBase64.isNotEmpty()) "Örneklenmiş kare + metin" else "Metin / transkript özeti",
                            reasonTr = if (wasFallback) "Yedek: ${firstFailureReason ?: effectiveProfile.labelTr}" else "${policy.labelTr} · ${effectiveProfile.labelTr}"
                        )
                    )
                    return AIResult(
                        text = text,
                        provider = p,
                        model = model,
                        qualityProfile = effectiveProfile,
                        primaryAttemptedModel = firstAttemptedModel ?: model,
                        wasFallback = wasFallback,
                        fallbackReason = if (wasFallback) firstFailureReason else null
                    )
                } catch (e: CancellationException) {
                    onRetryWait(null)
                    throw e
                } catch (e: ApiException) {
                    val safeMsg = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                    Log.w(TAG, "task=$task provider=${p.id} model=$model code=${e.code} detail=$safeMsg")
                    recordUsage(task, p, model, false, safeMsg.take(120))
                    val healthRec = healthRegistry.recordHttpError(p, model, task, e.code, safeMsg, e.retryAfterSec)
                    if (firstFailureReason == null) firstFailureReason = "$model HTTP ${e.code}"
                    when (e.code) {
                        400, 404 -> {
                            catalog.invalidate(p)
                            errors += safeMsg
                            if (e.code == 400 && (p == Provider.CLAUDE || "bakiye" in safeMsg.lowercase() || "kredi" in safeMsg.lowercase())) {
                                break@modelLoop
                            }
                            continue@modelLoop
                        }
                        401, 402, 403 -> {
                            errors += safeMsg
                            break@modelLoop
                        }
                        429 -> {
                            errors += safeMsg
                            val hitDailyShared = healthRec.state == ModelHealthState.QUOTA_EXHAUSTED_429 && p == Provider.OPENROUTER
                            if (!hitDailyShared && (p == Provider.GEMINI || p == Provider.OPENROUTER)) continue@modelLoop else break@modelLoop
                        }
                        else -> {
                            errors += safeMsg
                            break@modelLoop
                        }
                    }
                } catch (e: Exception) {
                    val safeMsg = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                    Log.e(TAG, "task=$task provider=${p.id} model=$model err=${e.javaClass.simpleName}: $safeMsg")
                    recordUsage(task, p, model, false, "${e.javaClass.simpleName}: $safeMsg")
                    if (firstFailureReason == null) firstFailureReason = "${e.javaClass.simpleName}: ${safeMsg.take(60)}"
                    errors += "${p.displayName}: ${e.javaClass.simpleName}: $safeMsg"
                    break@modelLoop
                }
            }
        }
        onRetryWait(null)
        if (errors.isEmpty()) {
            val hint = if (freeOnly) {
                "Ücretsiz modda kullanılabilir AI sağlayıcısı yok (Gemini, Groq, NVIDIA veya OpenRouter :free bağlayın; ücretli API'ler harcama korumasıyla kilitlidir)."
            } else {
                "Bu görev için bağlı ve etkin AI sağlayıcısı yok."
            }
            errors += hint
        }
        throw AllProvidersFailedException(errors)
    }

    /**
     * Bounded jittered exponential backoff retry ONLY for transient 429 (non-daily RPM/upstream bursts),
     * 5xx server glitches, or IOExceptions. Respects Retry-After (up to 12s), reports live wait reason,
     * checks cancellation continuously, and NEVER retries 400/401/402/403/404 or exhausted daily quota.
     */
    private fun <T> executeWithTransientRetry(
        provider: Provider,
        model: String,
        maxRetries: Int = 2,
        block: () -> T
    ): T {
        var attempt = 0
        var lastError: Throwable? = null
        while (attempt <= maxRetries) {
            checkNotCancelled()
            try {
                return block()
            } catch (e: CancellationException) {
                onRetryWait(null)
                throw e
            } catch (e: ApiException) {
                lastError = e
                val msgLower = e.message.orEmpty().lowercase()
                val isDailyQuotaExhausted = e.code == 429 &&
                    ("günlük" in msgLower || "daily" in msgLower || "rpd" in msgLower || "exhausted" in msgLower)
                val isRetryable = !isDailyQuotaExhausted && (e.code == 429 || e.code in 500..599)
                if (!isRetryable || attempt >= maxRetries) {
                    onRetryWait(null)
                    throw e
                }
                val baseWaitMs = when {
                    e.retryAfterSec != null && e.retryAfterSec in 1..12 -> e.retryAfterSec * 1000L
                    retryBackoffBaseMs <= 0L -> 0L
                    else -> (retryBackoffBaseMs * (1L shl attempt)).coerceAtMost(5_000L)
                }
                val jitteredMs = if (baseWaitMs > 0L) {
                    (baseWaitMs * (0.85 + Random.nextDouble() * 0.30)).toLong().coerceAtLeast(100L)
                } else 0L
                val waitSec = ((jitteredMs + 500L) / 1000L).coerceAtLeast(1L)
                val waitReason = "${provider.displayName} · $model hız sınırı (HTTP ${e.code}) — ${waitSec} sn bekleniyor (deneme ${attempt + 1}/$maxRetries)"
                onRetryWait(waitReason)
                onStatus(waitReason)
                if (jitteredMs > 0L) sleepInterruptibly(jitteredMs)
                onRetryWait(null)
            } catch (e: IOException) {
                lastError = e
                if (attempt >= maxRetries) {
                    onRetryWait(null)
                    throw e
                }
                val waitMs = if (retryBackoffBaseMs <= 0L) 0L else (retryBackoffBaseMs * (1L shl attempt)).coerceAtMost(3_000L)
                if (waitMs > 0L) {
                    val waitReason = "${provider.displayName} · $model bağlantı gecikmesi — kısa bekleme (${attempt + 1}/$maxRetries)"
                    onRetryWait(waitReason)
                    sleepInterruptibly(waitMs)
                    onRetryWait(null)
                }
            }
            attempt++
        }
        onRetryWait(null)
        throw lastError ?: IllegalStateException("Beklenmeyen tekrar deneme hatası")
    }

    /**
     * Real 4-stage connection & inference test (Key -> Live Catalog -> Real Chat -> Real WAV ASR).
     * Strictly NEVER reports HTTP 402, 429, 400, 401, 403, or 404 as green/passed!
     */
    fun testConnection(
        provider: Provider,
        key: String?,
        customUrl: String? = null,
        runLiveChatPing: Boolean = true,
        runLiveAsrTest: Boolean = false,
        allowPaidForTest: Boolean = false
    ): ConnectionTestResult {
        val started = System.currentTimeMillis()
        val base = (customUrl?.takeIf { it.isNotBlank() } ?: resolveBaseUrl(provider)).trimEnd('/')
        val hasCred = if (provider == Provider.CUSTOM_SERVER) base.startsWith("http") else !key.isNullOrBlank()
        if (!hasCred) {
            return ConnectionTestResult(
                provider = provider,
                keySaved = false,
                catalog = StageCheck(StageState.FAILED, 0, "Anahtar veya URL eksik"),
                chat = StageCheck(StageState.NOT_TESTED),
                asr = StageCheck(if (provider.supportsAudioAsr) StageState.NOT_TESTED else StageState.NOT_SUPPORTED),
                latencyMs = 0,
                chatModels = emptyList(),
                freeChatModels = emptyList(),
                whisperModels = emptyList()
            )
        }

        // Stage 1: Live /models catalog check (read-only, zero inference cost!)
        healthRegistry.clearProvider(provider)
        val entry = try {
            catalog.invalidate(provider)
            catalog.getEntry(provider, key, base, forceRefresh = true)
        } catch (e: ApiException) {
            val st = mapHttpToStageState(e.code)
            return ConnectionTestResult(
                provider = provider,
                keySaved = true,
                catalog = StageCheck(st, e.code, e.message.orEmpty().take(120)),
                chat = StageCheck(StageState.NOT_TESTED),
                asr = StageCheck(if (provider.supportsAudioAsr) StageState.NOT_TESTED else StageState.NOT_SUPPORTED),
                latencyMs = System.currentTimeMillis() - started,
                chatModels = emptyList(),
                freeChatModels = emptyList(),
                whisperModels = emptyList()
            )
        } catch (e: Exception) {
            return ConnectionTestResult(
                provider = provider,
                keySaved = true,
                catalog = StageCheck(StageState.FAILED, 0, e.message ?: e.javaClass.simpleName),
                chat = StageCheck(StageState.NOT_TESTED),
                asr = StageCheck(if (provider.supportsAudioAsr) StageState.NOT_TESTED else StageState.NOT_SUPPORTED),
                latencyMs = System.currentTimeMillis() - started,
                chatModels = emptyList(),
                freeChatModels = emptyList(),
                whisperModels = emptyList()
            )
        }

        val freeOnly = freeOnlyModeProvider()
        val usableChat = if (freeOnly && provider == Provider.OPENROUTER) entry.freeChatModels else entry.chatModels
        val catalogStage = if (usableChat.isNotEmpty() || entry.whisperModels.isNotEmpty()) {
            val freeNote = if (provider == Provider.OPENROUTER) "${entry.freeChatModels.size} ücretsiz / ${entry.chatModels.size} toplam" else "${usableChat.size} model"
            StageCheck(StageState.PASSED, 200, freeNote)
        } else {
            StageCheck(StageState.FAILED, 200, "Ücretsiz/uygun model bulunamadı")
        }

        // Spending guard: block paid inference pings unless explicitly permitted!
        val blockedByFreeGuard = freeOnly && !provider.costTier.safeInFreeMode && !paidAllowedProvider(provider) && !allowPaidForTest

        // Stage 2: Real minimal chat inference check
        var testedModel: String? = null
        val chatStage = when {
            blockedByFreeGuard -> StageCheck(StageState.PAID_BLOCKED, 0, "Ücretli API — harcama koruması nedeniyle çağrılmadı")
            !runLiveChatPing -> StageCheck(StageState.NOT_TESTED)
            usableChat.isEmpty() -> StageCheck(StageState.FAILED, 0, "Sohbet modeli yok")
            else -> runChatPing(provider, base, key, usableChat.take(3)).also { testedModel = it.second }.first
        }

        // Stage 3: Real ASR audio transcription check (using embedded 0.6s 16kHz PCM WAV probe!)
        val asrStage = when {
            !provider.supportsAudioAsr -> StageCheck(StageState.NOT_SUPPORTED)
            blockedByFreeGuard -> StageCheck(StageState.PAID_BLOCKED, 0, "Ücretli ASR — harcama korumasıyla kilitli")
            !runLiveAsrTest -> StageCheck(StageState.NOT_TESTED, 0, "ASR testi için 'Ses/ASR Testi' kullanın")
            else -> runAsrProbe(provider, base, key!!, entry)
        }

        return ConnectionTestResult(
            provider = provider,
            keySaved = true,
            catalog = catalogStage,
            chat = chatStage,
            asr = asrStage,
            latencyMs = System.currentTimeMillis() - started,
            chatModels = entry.chatModels,
            freeChatModels = entry.freeChatModels,
            whisperModels = entry.whisperModels,
            testedModel = testedModel ?: usableChat.firstOrNull()
        )
    }

    private fun runChatPing(
        provider: Provider,
        base: String,
        key: String?,
        models: List<String>
    ): Pair<StageCheck, String?> {
        var lastState = StageState.FAILED
        var lastCode = 0
        var lastDetail = ""
        for (model in models) {
            try {
                val reply = when (provider) {
                    Provider.GEMINI -> callGemini(base, key!!, model, "Sadece OK yaz.", emptyList(), null)
                    Provider.CLAUDE -> callClaude(base, key!!, model, "Sadece OK yaz.", emptyList())
                    else -> callOpenAiCompatible(provider, base, key, model, "Sadece OK yaz.", emptyList())
                }
                if (reply.isNotBlank()) {
                    return StageCheck(StageState.PASSED, 200, "$model yanıt verdi") to model
                }
            } catch (e: ApiException) {
                lastCode = e.code
                lastState = mapHttpToStageState(e.code)
                lastDetail = "$model → HTTP ${e.code}: ${e.message?.substringAfter("— ")?.take(90) ?: ""}"
                // 401/402/403 or Claude 400 balance stop immediately — NEVER pretend success!
                if (e.code in listOf(401, 402, 403) || (e.code == 400 && provider == Provider.CLAUDE)) {
                    return StageCheck(lastState, lastCode, lastDetail) to model
                }
            } catch (e: Exception) {
                lastDetail = "$model → ${e.javaClass.simpleName}: ${e.message}"
                return StageCheck(StageState.FAILED, 0, lastDetail) to model
            }
        }
        return StageCheck(lastState, lastCode, lastDetail) to models.firstOrNull()
    }

    /** Sends a real compact 0.6-second 16kHz mono PCM WAV probe to verify live Whisper / Gemini ASR endpoint! */
    private fun runAsrProbe(provider: Provider, base: String, key: String, entry: ModelCatalogEntry): StageCheck {
        val wavFile = File.createTempFile("ravnex_asr_probe", ".wav")
        return try {
            wavFile.writeBytes(generateProbeWavBytes())
            when (provider) {
                Provider.GROQ, Provider.OPENAI -> {
                    val m = entry.whisperModels.firstOrNull() ?: provider.whisperFallbacks.firstOrNull()
                        ?: return StageCheck(StageState.FAILED, 0, "Whisper modeli bulunamadı")
                    callWhisper(provider, base, key, m, wavFile, "tr", "audio/wav")
                    StageCheck(StageState.PASSED, 200, "$m uç noktası doğrulandı")
                }
                Provider.GEMINI -> {
                    val m = entry.chatModels.firstOrNull() ?: provider.chatFallbacks.first()
                    val b64 = Base64.encodeToString(wavFile.readBytes(), Base64.NO_WRAP)
                    callGemini(base, key, m, "Bu ses kaydını duyduysan sadece OK yaz.", emptyList(), "audio/wav" to b64)
                    StageCheck(StageState.PASSED, 200, "$m ses girişi doğrulandı")
                }
                else -> StageCheck(StageState.NOT_SUPPORTED)
            }
        } catch (e: ApiException) {
            StageCheck(mapHttpToStageState(e.code), e.code, e.message.orEmpty().take(100))
        } catch (e: Exception) {
            StageCheck(StageState.FAILED, 0, e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { wavFile.delete() }
        }
    }

    /** Transcribes a SINGLE audio chunk via permitted ASR providers (Groq Whisper -> Gemini Audio -> OpenAI if paid-allowed). */
    fun transcribeSingleChunk(chunk: AudioChunk, language: String = "auto"): TranscriptionResult {
        val policy = executionPolicyProvider()
        val consent = uploadConsentProvider()
        if (policy == com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY) {
            throw AllProvidersFailedException(listOf("AI Hub 'Sadece Yerel (Çevrimdışı)' modunda — bulut ses tanıma (ASR) çağrılmadı."))
        }
        if (!consent.isPermittedFor(Task.TRANSCRIPTION)) {
            throw AllProvidersFailedException(listOf(consent.blockedReasonTr(Task.TRANSCRIPTION)))
        }
        val errors = mutableListOf<String>()
        val providers = orderedPermittedProviders(Task.TRANSCRIPTION)

        for (p in providers) {
            val key = keyProvider(p) ?: continue
            val base = resolveBaseUrl(p)
            val mime = if (chunk.file.name.endsWith(".wav", ignoreCase = true)) "audio/wav" else "audio/mp4"

            if (p == Provider.GROQ || p == Provider.OPENAI) {
                val whisperModels = runCatching { catalog.whisperModels(p, key, base) }
                    .getOrDefault(p.whisperFallbacks)
                    .ifEmpty { p.whisperFallbacks }

                for (model in whisperModels) {
                    val skip = healthRegistry.checkSkip(p, model, Task.TRANSCRIPTION)
                    if (skip.shouldSkip) {
                        errors += skip.reason
                        if (skip.state == ModelHealthState.AUTH_INVALID || skip.state == ModelHealthState.NO_BALANCE) break
                        continue
                    }
                    try {
                        onStatus("ASR: ${p.displayName} · $model")
                        val raw = executeWithTransientRetry(p, model) {
                            callWhisper(p, base, key, model, chunk.file, language, mime)
                        }
                        healthRegistry.recordSuccess(p, model, Task.TRANSCRIPTION)
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        val detectedLang = obj?.optString("language")?.takeIf { it.isNotBlank() }
                            ?: if (language == "auto") "tr" else language
                        val cues = SubtitleParser.parseWhisperVerboseJson(raw, chunk.actualAudioOriginMs)
                        recordUsage(Task.TRANSCRIPTION, p, model, true, "${cues.size} satır ($detectedLang)")
                        return TranscriptionResult(cues, p, model, detectedLang)
                    } catch (e: ApiException) {
                        val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                        recordUsage(Task.TRANSCRIPTION, p, model, false, safe.take(120))
                        healthRegistry.recordHttpError(p, model, Task.TRANSCRIPTION, e.code, safe, e.retryAfterSec)
                        errors += safe
                        if (e.code != 404 && e.code != 400) break
                    } catch (e: Exception) {
                        val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                        recordUsage(Task.TRANSCRIPTION, p, model, false, "${e.javaClass.simpleName}: $safe")
                        errors += "${p.displayName}/$model: $safe"
                        break
                    }
                }
            } else if (p == Provider.GEMINI) {
                val models = runCatching { catalog.chatModels(p, key, base, freeOnly = freeOnlyModeProvider()) }
                    .getOrDefault(p.chatFallbacks)
                for (model in models.take(3)) {
                    val skip = healthRegistry.checkSkip(p, model, Task.TRANSCRIPTION)
                    if (skip.shouldSkip) {
                        errors += skip.reason
                        if (skip.state == ModelHealthState.AUTH_INVALID || skip.state == ModelHealthState.NO_BALANCE) break
                        continue
                    }
                    try {
                        if (chunk.file.length() > 16_000_000L) {
                            throw IllegalStateException("Ses parçası Gemini satır içi sınırından büyük (>16MB)")
                        }
                        onStatus("Ses ASR: Gemini · $model")
                        val b64 = Base64.encodeToString(chunk.file.readBytes(), Base64.NO_WRAP)
                        val langHint = if (language == "auto") "Konuşulan dili otomatik algıla ve orijinal dilinde (Türkçe ise Türkçe imla ve noktalama ile) yaz."
                        else "Varsayılan konuşma dili: $language."
                        val prompt = """
                            Bu ses kaydındaki gerçek insan konuşmalarını doğru noktalama ve zaman damgalarıyla transkribe et.
                            $langHint
                            Kurallar:
                            - Sessizlik, müzik veya gürültüde uydurma cümle yazma; konuşma yoksa boş dizi [] döndür.
                            - Her satır kısa ve doğal (en fazla 6-8 kelime) olsun.
                            - Konuşmacı değişiyorsa "speaker" alanına "K1", "K2" yaz.
                            - YALNIZCA geçerli JSON dizisi döndür:
                            [{"startMs": 0, "endMs": 2400, "speaker": "K1", "text": "Konuşulan metin"}]
                        """.trimIndent()
                        val raw = executeWithTransientRetry(p, model) {
                            callGemini(base, key, model, prompt, emptyList(), mime to b64)
                        }
                        healthRegistry.recordSuccess(p, model, Task.TRANSCRIPTION)
                        val cues = SubtitleParser.parseLlmTranscriptJson(raw, chunk.actualAudioOriginMs)
                        recordUsage(Task.TRANSCRIPTION, p, model, true, "${cues.size} satır")
                        return TranscriptionResult(cues, p, model, if (language == "auto") "tr" else language)
                    } catch (e: ApiException) {
                        val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                        recordUsage(Task.TRANSCRIPTION, p, model, false, safe.take(120))
                        healthRegistry.recordHttpError(p, model, Task.TRANSCRIPTION, e.code, safe, e.retryAfterSec)
                        errors += safe
                        if (e.code != 404 && e.code != 400) break
                    } catch (e: Exception) {
                        val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                        recordUsage(Task.TRANSCRIPTION, p, model, false, "${e.javaClass.simpleName}: $safe")
                        errors += "Gemini/$model ses: $safe"
                        break
                    }
                }
            }
        }
        throw AllProvidersFailedException(
            errors.ifEmpty { listOf("Aktif ASR sağlayıcısı yok (Ücretsiz modda Groq veya Gemini API anahtarı ekleyin).") }
        )
    }

    /** Convenience wrapper transcribing multiple chunks sequentially (kept for compatibility). */
    fun transcribeChunks(chunks: List<AudioChunk>, language: String = "auto"): TranscriptionResult {
        if (chunks.isEmpty()) throw IllegalArgumentException("Transkripsiyon için ses parçası bulunamadı.")
        val allCues = mutableListOf<SubtitleCue>()
        var lastProvider = Provider.GROQ
        var lastModel = ""
        var lang = language
        for (chunk in chunks) {
            val r = transcribeSingleChunk(chunk, language)
            allCues += r.cues
            lastProvider = r.provider
            lastModel = r.model
            lang = r.detectedLanguage
        }
        return TranscriptionResult(SubtitleParser.filterHallucinations(allCues), lastProvider, lastModel, lang)
    }

    /**
     * Backwards-compatible wrapper for safe Turkish spelling/punctuation polish.
     */
    fun polishTurkishSubtitles(cues: List<SubtitleCue>): Pair<List<SubtitleCue>, AIResult?> {
        val out = polishTurkishSubtitlesResilient(cues)
        return out.cues to out.result
    }

    /**
     * V4.5 Resilient Dynamic-Batched Turkish Subtitle Polish (fixes 4_2A0F0A 19% stall!):
     *  - Dynamic char/cue batching (up to 110 cues or 6,200 chars per call -> ~70-85% fewer calls!).
     *  - Controlled concurrency (max 2 parallel batches) respecting provider RPM.
     *  - Strict wall-clock budget (`maxTotalBudgetMs = 45_000L`) so optional polish can NEVER stall the pipeline.
     *  - Per-batch atomic disk checkpointing (`checkpointDir` + `cacheKey`) so retries/resumes skip done batches.
     *  - Real cancellation + partial recovery: preserves every succeeded batch AND keeps original ASR cues untouched
     *    on any failed, malformed, or budget-exceeded batch. Never invents words or alters timestamps!
     */
    fun polishTurkishSubtitlesResilient(
        cues: List<SubtitleCue>,
        checkpointDir: File? = null,
        cacheKey: String? = null,
        maxTotalBudgetMs: Long = 45_000L,
        maxConcurrency: Int = 2,
        customGlossaryText: String = "",
        ocrTerms: List<String> = emptyList(),
        onBatchProgress: (SubtitleBatchProgress) -> Unit = {}
    ): SubtitlePolishOutcome {
        if (cues.isEmpty() || !hasAnyProviderFor(Task.SUBTITLE_POLISH)) {
            return SubtitlePolishOutcome(cues, null, 0, 0, skippedReason = "İmla sağlayıcısı yok")
        }
        checkNotCancelled()
        val glossaryNote = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.buildPromptGlossaryNote(
            com.ravnex.clip.subtitle.SubtitleContextDisambiguator.parseCustomGlossary(customGlossaryText),
            ocrTerms
        )

        val batches = buildDynamicCueBatches(cues, maxCuesPerBatch = 110, maxCharsPerBatch = 6_200)
        val totalBatches = batches.size
        val startedMs = System.currentTimeMillis()
        val deadlineMs = if (maxTotalBudgetMs > 0L) startedMs + maxTotalBudgetMs else Long.MAX_VALUE
        val providerSig = resolveCacheSignatureForAsr("polish")
        val cpDir = if (checkpointDir != null && !cacheKey.isNullOrBlank()) {
            val dirName = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildPolishCacheDirName(
                sourceFingerprint = cacheKey,
                cues = cues,
                language = "tr",
                providerSig = providerSig,
                customGlossaryText = customGlossaryText,
                ocrTerms = ocrTerms
            )
            File(checkpointDir, dirName).apply { mkdirs() }
        } else null

        val polishedById = ConcurrentHashMap<String, String>()
        val completedBatches = AtomicInteger(0)
        val completedCues = AtomicInteger(0)
        val cachedBatches = AtomicInteger(0)
        val succeededBatches = AtomicInteger(0)
        val lastRes = AtomicReference<AIResult?>(null)
        val lastActiveModel = AtomicReference<String?>(null)
        val budgetOrErrorNote = AtomicReference<String?>(null)

        val pendingBatches = mutableListOf<Triple<Int, IntRange, String>>()
        for ((bIdx, range) in batches.withIndex()) {
            val batchCues = cues.subList(range.first, range.last + 1)
            val batchFp = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildBatchContentFingerprint(batchCues)
            val batchIds = batchCues.map { it.id }.toSet()
            val cpFile = cpDir?.let { File(it, "batch_v49_${bIdx}_${batchFp.take(16)}.json") }
            val loaded = cpFile?.let { loadPolishBatchCheckpoint(it, batchFp, batchIds) }
            if (loaded != null) {
                polishedById.putAll(loaded)
                cachedBatches.incrementAndGet()
                succeededBatches.incrementAndGet()
                val doneB = completedBatches.incrementAndGet()
                val doneC = completedCues.addAndGet(range.last - range.first + 1)
                onBatchProgress(
                    SubtitleBatchProgress(
                        completedBatches = doneB,
                        totalBatches = totalBatches,
                        completedCues = doneC,
                        totalCues = cues.size,
                        activeModel = "Önbellek ✓",
                        elapsedMs = System.currentTimeMillis() - startedMs
                    )
                )
            } else {
                pendingBatches += Triple(bIdx, range, batchFp)
            }
        }

        fun runOneBatch(bIdx: Int, range: IntRange, batchFp: String) {
            if (isCancelled()) return
            if (System.currentTimeMillis() >= deadlineMs) {
                budgetOrErrorNote.compareAndSet(
                    null,
                    "Opsiyonel imla süre bütçesi (${maxTotalBudgetMs / 1000} sn) doldu — kalan satırlar ham ASR ile korundu."
                )
                return
            }
            val batchCues = cues.subList(range.first, range.last + 1)
            val batchIds = batchCues.map { it.id }.toSet()
            val payloadArr = JSONArray()
            for (idx in range) {
                payloadArr.put(
                    JSONObject()
                        .put("id", cues[idx].id)
                        .put("t", cues[idx].text)
                )
            }
            val contextBlock = if (glossaryNote.isNotBlank()) {
                "\n- Bağlama göre terim seçimi yap (ör. VPN/gizlilik bağlamında \"Tor\", asla \"Thor\").\n- $glossaryNote"
            } else ""
            val sampleId = batchCues.firstOrNull()?.id ?: "c_0"
            val prompt = """
                Aşağıdaki Türkçe video altyazı satırlarında YALNIZCA açık yazım, Türkçe harf (ç, ğ, ı, İ, ö, ş, ü), özel isim ve noktalama hatalarını düzelt.
                KESİN KURALLAR:
                - Konuşulmayan yeni kelime veya cümle KESİNLİKLE ekleme; anlamı veya dili değiştirme.
                - Her satırın "id" değerini BİREBİR koru; satır sırasını kaydırma, birleştirme veya bölme yapma.{{RAVNEX_CTX}}
                - YALNIZCA geçerli JSON dizisi döndür:
                [{"id": "$sampleId", "t": "Düzeltilmiş metin"}]

                Girdi:
                $payloadArr
            """.trimIndent().replace("{{RAVNEX_CTX}}", contextBlock)

            try {
                val res = complete(Task.SUBTITLE_POLISH, prompt)
                lastRes.set(res)
                lastActiveModel.set("${res.provider.displayName} · ${res.model}")
                val jsonStr = SubtitleParser.extractJsonArray(res.text)
                if (jsonStr != null) {
                    val arr = JSONArray(jsonStr)
                    val rawPairs = mutableListOf<Pair<String, String>>()
                    for (k in 0 until arr.length()) {
                        val o = arr.optJSONObject(k) ?: continue
                        val fixed = o.optString("t", "").trim()
                        if (fixed.isEmpty()) continue
                        val explicitId = o.optString("id", "").trim()
                        val resolvedId = when {
                            explicitId.isNotEmpty() -> explicitId
                            o.has("i") -> {
                                val legacyIdx = o.optInt("i", -1)
                                if (legacyIdx in range) cues[legacyIdx].id else ""
                            }
                            else -> ""
                        }
                        if (resolvedId.isNotEmpty()) {
                            rawPairs += resolvedId to fixed
                        }
                    }
                    val mergeCheck = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.mergePolishByCueId(
                        baseCues = batchCues,
                        returnedEntries = rawPairs,
                        allowedBatchIds = batchIds
                    )
                    if (mergeCheck.preservedTimestampsAndIds) {
                        val batchAccepted = LinkedHashMap<String, String>()
                        for (j in batchCues.indices) {
                            val orig = batchCues[j]
                            val merged = mergeCheck.cues[j]
                            if (merged.text != orig.text) {
                                batchAccepted[orig.id] = merged.text
                            }
                        }
                        if (batchAccepted.isNotEmpty()) {
                            polishedById.putAll(batchAccepted)
                            succeededBatches.incrementAndGet()
                            cpDir?.let {
                                savePolishBatchCheckpoint(
                                    file = File(it, "batch_v49_${bIdx}_${batchFp.take(16)}.json"),
                                    batchFingerprint = batchFp,
                                    map = batchAccepted
                                )
                            }
                        } else if (mergeCheck.unknownIdCount > 0 || mergeCheck.duplicateIdCount > 0) {
                            Log.w(TAG, "Polish batch $bIdx rejected mismatched IDs: ${mergeCheck.diagnostics}")
                        }
                    }
                } else {
                    budgetOrErrorNote.compareAndSet(null, "Bazı imla paketleri JSON döndürmedi — orijinal ASR korundu.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val safeErr = ModelCatalogParser.redactSecrets(e.message.orEmpty()).take(120)
                Log.w(TAG, "Optional Turkish polish batch $bIdx skipped safely: $safeErr")
                budgetOrErrorNote.compareAndSet(null, "Bazı imla paketleri atlandı ($safeErr) — orijinal ASR korundu.")
            } finally {
                val doneB = completedBatches.incrementAndGet()
                val doneC = completedCues.addAndGet(range.last - range.first + 1)
                onBatchProgress(
                    SubtitleBatchProgress(
                        completedBatches = doneB,
                        totalBatches = totalBatches,
                        completedCues = doneC,
                        totalCues = cues.size,
                        activeModel = lastActiveModel.get(),
                        elapsedMs = System.currentTimeMillis() - startedMs
                    )
                )
            }
        }

        if (pendingBatches.isNotEmpty()) {
            val workerCount = maxConcurrency.coerceIn(1, 2).coerceAtMost(pendingBatches.size)
            if (workerCount == 1) {
                for ((bIdx, range, batchFp) in pendingBatches) {
                    checkNotCancelled()
                    runOneBatch(bIdx, range, batchFp)
                }
            } else {
                val pool = Executors.newFixedThreadPool(workerCount)
                try {
                    val futures = pendingBatches.map { (bIdx, range, batchFp) ->
                        pool.submit { runOneBatch(bIdx, range, batchFp) }
                    }
                    for (f in futures) {
                        checkNotCancelled()
                        runCatching { f.get() }.onFailure { err ->
                            val cause = err.cause ?: err
                            if (cause is CancellationException) throw cause
                        }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }
        }

        val finalMerge = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.mergePolishByCueId(
            baseCues = cues,
            returnedEntries = polishedById.entries.map { it.key to it.value }
        )
        return SubtitlePolishOutcome(
            cues = finalMerge.cues,
            result = lastRes.get(),
            polishedBatchCount = succeededBatches.get(),
            totalBatchCount = totalBatches,
            skippedReason = budgetOrErrorNote.get(),
            cachedBatchCount = cachedBatches.get()
        )
    }

    /** Translates subtitle cues dynamically in batches preserving exact cue IDs, timestamps, and proper nouns (all 12 languages!). */
    fun translateSubtitles(
        cues: List<SubtitleCue>,
        targetLanguage: LanguageOption,
        customGlossaryText: String = "",
        ocrTerms: List<String> = emptyList(),
        onBatchProgress: (SubtitleBatchProgress) -> Unit = {}
    ): Pair<List<SubtitleCue>, AIResult> {
        if (cues.isEmpty() || targetLanguage == LanguageOption.NONE) {
            throw IllegalArgumentException("Çevrilecek altyazı veya hedef dil geçersiz.")
        }
        checkNotCancelled()

        val customGlossary = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.parseCustomGlossary(customGlossaryText)
        val detectedNames = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.detectLikelyProperNouns(cues)
        val properNounNote = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.buildTranslationProperNounPromptNote(
            customGlossary = customGlossary,
            ocrTerms = ocrTerms,
            detectedNames = detectedNames
        )

        val batches = buildDynamicCueBatches(cues, maxCuesPerBatch = 90, maxCharsPerBatch = 5_200)
        val startedMs = System.currentTimeMillis()
        val translatedById = LinkedHashMap<String, String>()
        var lastRes: AIResult? = null
        var completedCues = 0

        val dialectNote = when (targetLanguage) {
            LanguageOption.ENGLISH_GB -> "KESİNLİKLE Birleşik Krallık İngilizcesi (en-GB) yazım ve deyimlerini kullan (colour, centre, organise, programme, favourite)."
            LanguageOption.ENGLISH -> "ABD İngilizcesi (en-US) doğal günlük yazım kullan (color, center, organize, program, favorite)."
            LanguageOption.CHINESE_SIMPLIFIED -> "Yalnızca Basitleştirilmiş Çince (简体中文, zh-CN) karakterlerini kullan; kısa ve doğal altyazı cümleleri yaz."
            LanguageOption.JAPANESE -> "Doğal akıcı Japonca (日本語) kullan; kısa altyazı satırları yaz."
            LanguageOption.KOREAN -> "Doğal akıcı Korece (한국어) kullan; kısa altyazı satırları yaz."
            LanguageOption.ARABIC -> "Doğal, anlaşılır modern Arapça (العربية) kullan; doğru sağdan sola yazım ve noktalama koru."
            else -> "Hedef dilin (${targetLanguage.nativeLabel} / ${targetLanguage.code}) doğal günlük altyazı üslubunu kullan."
        }

        batches.forEachIndexed { bIdx, range ->
            checkNotCancelled()
            val batchCues = cues.subList(range.first, range.last + 1)
            val batchIds = batchCues.map { it.id }.toSet()
            val payloadArr = JSONArray()
            for (idx in range) {
                payloadArr.put(
                    JSONObject()
                        .put("id", cues[idx].id)
                        .put("t", cues[idx].text)
                )
            }
            val sampleId = batchCues.firstOrNull()?.id ?: "c_0"
            val prompt = """
                Aşağıdaki video altyazı satırlarını doğal, akıcı, kısa ve doğru noktalama ile ${targetLanguage.labelTr} (${targetLanguage.code}) diline çevir.
                $dialectNote
                $properNounNote
                Her satırın "id" değerini KESİNLİKLE birebir koru; satır ekleme, silme, birleştirme veya kaydırma yapma; konuşulmayan yeni kelime uydurma.
                YALNIZCA geçerli JSON dizisi döndür:
                [{"id": "$sampleId", "tr": "Çeviri metni"}]

                Girdi:
                $payloadArr
            """.trimIndent()

            val result = complete(Task.TRANSLATION, prompt)
            lastRes = result
            val jsonStr = SubtitleParser.extractJsonArray(result.text)
                ?: throw IllegalStateException("AI çeviri yanıtı JSON biçiminde değildi.")
            val arr = JSONArray(jsonStr)
            val rawPairs = mutableListOf<Pair<String, String>>()
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                val tr = o.optString("tr", o.optString("text", "")).trim()
                if (tr.isEmpty()) continue
                val explicitId = o.optString("id", "").trim()
                val resolvedId = when {
                    explicitId.isNotEmpty() -> explicitId
                    o.has("i") -> {
                        val legacyIdx = o.optInt("i", -1)
                        if (legacyIdx in range) cues[legacyIdx].id else ""
                    }
                    else -> ""
                }
                if (resolvedId.isNotEmpty()) {
                    rawPairs += resolvedId to tr
                }
            }
            val batchMerge = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.mergeTranslationByCueId(
                baseCues = batchCues,
                returnedEntries = rawPairs,
                allowedBatchIds = batchIds
            )
            if (batchMerge.preservedTimestampsAndIds) {
                for (c in batchMerge.cues) {
                    c.translatedText?.takeIf { it.isNotBlank() }?.let { translatedById[c.id] = it }
                }
            }
            completedCues += (range.last - range.first + 1)
            onBatchProgress(
                SubtitleBatchProgress(
                    completedBatches = bIdx + 1,
                    totalBatches = batches.size,
                    completedCues = completedCues,
                    totalCues = cues.size,
                    activeModel = "${result.provider.displayName} · ${result.model}",
                    elapsedMs = System.currentTimeMillis() - startedMs
                )
            )
        }
        val finalMerge = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.mergeTranslationByCueId(
            baseCues = cues,
            returnedEntries = translatedById.entries.map { it.key to it.value }
        )
        return finalMerge.cues to lastRes!!
    }

    /** Packs cues dynamically by both count and character budget to cut total HTTP calls by 60–85%. */
    internal fun buildDynamicCueBatches(
        cues: List<SubtitleCue>,
        maxCuesPerBatch: Int,
        maxCharsPerBatch: Int
    ): List<IntRange> {
        if (cues.isEmpty()) return emptyList()
        val batches = mutableListOf<IntRange>()
        var start = 0
        var charAcc = 0
        for (i in cues.indices) {
            val lineCost = cues[i].text.length + 18
            val countInBatch = i - start
            if (countInBatch > 0 && (countInBatch >= maxCuesPerBatch || charAcc + lineCost > maxCharsPerBatch)) {
                batches += start until i
                start = i
                charAcc = 0
            }
            charAcc += lineCost
        }
        if (start < cues.size) {
            batches += start..cues.lastIndex
        }
        return batches
    }

    internal fun savePolishBatchCheckpoint(file: File, batchFingerprint: String, map: Map<String, String>) =
        savePolishBatchCheckpointStatic(file, batchFingerprint, map)

    internal fun loadPolishBatchCheckpoint(
        file: File,
        expectedBatchFingerprint: String,
        expectedCueIds: Set<String>
    ): Map<String, String>? = loadPolishBatchCheckpointStatic(file, expectedBatchFingerprint, expectedCueIds)

    private fun callWhisper(
        provider: Provider,
        base: String,
        key: String,
        model: String,
        audioFile: File,
        language: String,
        mimeType: String
    ): String {
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("timestamp_granularities[]", "word")
            .addFormDataPart("timestamp_granularities[]", "segment")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody(mimeType.toMediaType()))
        if (language.isNotBlank() && language != "auto") {
            builder.addFormDataPart("language", language)
        }
        return post(provider, "$base/audio/transcriptions", key, builder.build())
    }

    private fun callGemini(
        base: String,
        key: String,
        model: String,
        prompt: String,
        imagesJpegBase64: List<String>,
        inlineAudio: Pair<String, String>?
    ): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        for (img in imagesJpegBase64) {
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", img)))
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

        return executeRegisteredCall(req) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val retryAfter = resp.header("Retry-After")?.trim()?.toIntOrNull()
                throw ApiException(
                    Provider.GEMINI,
                    resp.code,
                    ModelCatalogParser.diagnoseHttpErrorTr(Provider.GEMINI, resp.code, raw, retryAfter),
                    retryAfter
                )
            }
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
            sb.toString()
        }
    }

    /**
     * V4.5+ Gemini native VIDEO input (§7 multimodal clip selection). STRICTLY opt-in:
     * throws unless [userConsentedCloudVideoUpload] is true (`ExportConfig.allowCloudVideoUpload`).
     *  - total <= [inlineLimitBytes] (18 MB): inline base64 `inlineData` parts.
     *  - otherwise: resumable Gemini Files API upload (start → upload,finalize) → poll until `state == ACTIVE`
     *    → `generateContent` with `fileData` + `videoMetadata {startOffset,endOffset,fps}` → guaranteed
     *    `DELETE /files/{name}` in `finally` (also on failure/cancellation).
     * Only live-catalog models with genuine video capability (`ModelCatalogParser.inferCapabilities`) are used.
     */
    fun completeWithVideo(
        prompt: String,
        segments: List<VideoSegmentInput>,
        userConsentedCloudVideoUpload: Boolean,
        inlineLimitBytes: Long = 18L * 1024L * 1024L,
        maxTotalUploadBytes: Long = 1_500L * 1024L * 1024L,
        activePollTimeoutMs: Long = 180_000L,
        activePollIntervalMs: Long = 2_000L,
        profileOverride: AiQualityProfile? = null
    ): VideoCompletionResult {
        require(userConsentedCloudVideoUpload) { "Buluta video yükleme izni verilmedi (varsayılan KAPALI)." }
        require(segments.isNotEmpty()) { "Video segmenti yok." }
        checkNotCancelled()
        if (executionPolicyProvider() == com.ravnex.clip.ai.hub.AiExecutionPolicy.LOCAL_ONLY) {
            throw AllProvidersFailedException(listOf("AI Hub 'Sadece Yerel (Çevrimdışı)' modunda — bulut video analizi yapılmadı."))
        }
        val consent = uploadConsentProvider()
        if (!consent.isPermittedFor(Task.VISION, includesVideoMedia = true)) {
            throw AllProvidersFailedException(listOf(consent.blockedReasonTr(Task.VISION, includesVideoMedia = true)))
        }
        if (!isProviderPermitted(Provider.GEMINI)) {
            throw AllProvidersFailedException(listOf("Gemini Video Input için etkin Gemini anahtarı yok."))
        }
        val totalBytes = segments.sumOf { it.file.length() }
        if (totalBytes <= 0L || totalBytes > maxTotalUploadBytes) {
            throw AllProvidersFailedException(listOf("Video segment boyutu sınır dışında (${totalBytes / (1024 * 1024)} MB)."))
        }
        val base = resolveBaseUrl(Provider.GEMINI)
        val key = keyProvider(Provider.GEMINI)!!
        val profile = profileOverride ?: qualityProfileProvider()
        val pinned = preferredModelProvider(Provider.GEMINI)
            ?.takeIf { ModelCatalogParser.inferCapabilities(Provider.GEMINI, it).supportsVideo }
        val models = (listOfNotNull(pinned) + catalog.videoModels(Provider.GEMINI, key, base, profile)).distinct()
        if (models.isEmpty()) {
            throw AllProvidersFailedException(listOf("Canlı Gemini kataloğunda video destekli model bulunamadı."))
        }

        val useInline = totalBytes <= inlineLimitBytes
        val uploaded = mutableListOf<Pair<String, String>>() // (files/name, uri)
        val deleted = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            if (!useInline) {
                for ((i, seg) in segments.withIndex()) {
                    checkNotCancelled()
                    onStatus("Gemini Files API: video segmenti yükleniyor (${i + 1}/${segments.size})…")
                    val (name, uri) = geminiFilesUpload(base, key, seg)
                    uploaded += name to uri
                    geminiWaitActive(base, key, name, activePollTimeoutMs, activePollIntervalMs)
                }
            }
            for (model in models.take(3)) {
                checkNotCancelled()
                val skip = healthRegistry.checkSkip(Provider.GEMINI, model, Task.VISION)
                if (skip.shouldSkip) {
                    errors += skip.reason
                    if (skip.state == ModelHealthState.AUTH_INVALID || skip.state == ModelHealthState.NO_BALANCE) break
                    continue
                }
                onStatus("Gemini Video Input · $model (${if (useInline) "inline" else "Files API"})…")
                try {
                    val text = executeWithTransientRetry(Provider.GEMINI, model) {
                        callGeminiWithVideo(base, key, model, prompt, segments, if (useInline) null else uploaded.map { it.second })
                    }
                    if (text.isBlank()) throw ApiException(Provider.GEMINI, 502, "Boş model yanıtı")
                    healthRegistry.recordSuccess(Provider.GEMINI, model, Task.VISION)
                    recordUsage(Task.VISION, Provider.GEMINI, model, true, "OK video ${if (useInline) "inline" else "files_api"}")
                    return VideoCompletionResult(
                        ai = AIResult(text = text, provider = Provider.GEMINI, model = model, qualityProfile = profile),
                        transport = if (useInline) "inline" else "files_api",
                        totalBytes = totalBytes,
                        uploadedFileNames = uploaded.map { it.first },
                        deletedFileNames = deleted // filled in finally; caller sees final list via same reference
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                    recordUsage(Task.VISION, Provider.GEMINI, model, false, safe.take(120))
                    healthRegistry.recordHttpError(Provider.GEMINI, model, Task.VISION, e.code, safe, e.retryAfterSec)
                    errors += safe
                    if (e.code in listOf(401, 402, 403)) break
                }
            }
            throw AllProvidersFailedException(errors.ifEmpty { listOf("Gemini Video Input yanıt vermedi.") })
        } finally {
            for ((name, _) in uploaded) {
                val ok = runCatching { geminiFilesDelete(base, key, name) }.getOrDefault(false)
                if (ok) deleted += name else Log.w(TAG, "Gemini file cleanup failed for $name (auto-expires in 48h)")
            }
        }
    }

    private fun geminiUploadBase(base: String): String =
        if (base.endsWith("/v1beta")) base.removeSuffix("/v1beta") + "/upload/v1beta" else "$base/upload"

    private fun geminiFilesUpload(base: String, key: String, seg: VideoSegmentInput): Pair<String, String> {
        val size = seg.file.length()
        val startReq = Request.Builder()
            .url("${geminiUploadBase(base)}/files")
            .header("x-goog-api-key", key)
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", size.toString())
            .header("X-Goog-Upload-Header-Content-Type", seg.mimeType)
            .post(JSONObject().put("file", JSONObject().put("display_name", seg.label.ifBlank { seg.file.name }.take(60)))
                .toString().toRequestBody(JSON_MEDIA))
            .build()
        val uploadUrl = executeRegisteredCall(startReq) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiException(Provider.GEMINI, resp.code, ModelCatalogParser.diagnoseHttpErrorTr(Provider.GEMINI, resp.code, raw, null))
            }
            resp.header("X-Goog-Upload-URL") ?: resp.header("x-goog-upload-url")
                ?: throw ApiException(Provider.GEMINI, 502, "Files API yükleme adresi dönmedi")
        }
        val upReq = Request.Builder()
            .url(uploadUrl)
            .header("X-Goog-Upload-Offset", "0")
            .header("X-Goog-Upload-Command", "upload, finalize")
            .post(seg.file.asRequestBody(seg.mimeType.toMediaType()))
            .build()
        return executeRegisteredCall(upReq) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiException(Provider.GEMINI, resp.code, ModelCatalogParser.diagnoseHttpErrorTr(Provider.GEMINI, resp.code, raw, null))
            }
            val f = JSONObject(raw).optJSONObject("file") ?: throw ApiException(Provider.GEMINI, 502, "Files API yanıtı geçersiz")
            val name = f.optString("name")
            val uri = f.optString("uri")
            if (name.isBlank() || uri.isBlank()) throw ApiException(Provider.GEMINI, 502, "Files API dosya adı/uri yok")
            name to uri
        }
    }

    private fun geminiWaitActive(base: String, key: String, name: String, timeoutMs: Long, intervalMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            checkNotCancelled()
            val req = Request.Builder().url("$base/$name").header("x-goog-api-key", key).get().build()
            val state = executeRegisteredCall(req) { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw ApiException(Provider.GEMINI, resp.code, ModelCatalogParser.diagnoseHttpErrorTr(Provider.GEMINI, resp.code, raw, null))
                }
                val root = JSONObject(raw)
                (root.optJSONObject("file") ?: root).optString("state", "STATE_UNSPECIFIED")
            }
            when (state) {
                "ACTIVE" -> return
                "FAILED" -> throw ApiException(Provider.GEMINI, 422, "Gemini video işleme başarısız (state=FAILED)")
            }
            if (System.currentTimeMillis() >= deadline) {
                throw ApiException(Provider.GEMINI, 504, "Gemini video işleme zaman aşımı (state=$state)")
            }
            sleepInterruptibly(intervalMs)
        }
    }

    private fun geminiFilesDelete(base: String, key: String, name: String): Boolean {
        val req = Request.Builder().url("$base/$name").header("x-goog-api-key", key).delete().build()
        // Use the raw client (not registered) so cleanup still runs after a user cancellation.
        return http.newCall(req).execute().use { it.isSuccessful || it.code == 404 }
    }

    private fun formatOffset(sec: Double): String = String.format(java.util.Locale.US, "%.3fs", sec.coerceAtLeast(0.0))

    private fun callGeminiWithVideo(
        base: String,
        key: String,
        model: String,
        prompt: String,
        segments: List<VideoSegmentInput>,
        uploadedUris: List<String>?
    ): String {
        val parts = JSONArray()
        segments.forEachIndexed { i, seg ->
            val meta = JSONObject()
            seg.startOffsetSec?.let { meta.put("startOffset", formatOffset(it)) }
            seg.endOffsetSec?.let { meta.put("endOffset", formatOffset(it)) }
            seg.fps?.let { meta.put("fps", it) }
            if (seg.label.isNotBlank()) parts.put(JSONObject().put("text", seg.label))
            val part = if (uploadedUris != null) {
                JSONObject().put("fileData", JSONObject().put("mimeType", seg.mimeType).put("fileUri", uploadedUris[i]))
            } else {
                JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", seg.mimeType)
                    .put("data", Base64.encodeToString(seg.file.readBytes(), Base64.NO_WRAP)))
            }
            if (meta.length() > 0) part.put("videoMetadata", meta)
            parts.put(part)
        }
        parts.put(JSONObject().put("text", prompt))
        val reqBody = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .toString()
            .toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$base/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(reqBody)
            .build()
        return executeRegisteredCall(req) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val retryAfter = resp.header("Retry-After")?.trim()?.toIntOrNull()
                throw ApiException(Provider.GEMINI, resp.code, ModelCatalogParser.diagnoseHttpErrorTr(Provider.GEMINI, resp.code, raw, retryAfter), retryAfter)
            }
            val candidates = JSONObject(raw).optJSONArray("candidates")
                ?: throw ApiException(Provider.GEMINI, 502, "Boş Gemini yanıtı")
            val contentParts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            val sb = StringBuilder()
            for (i in 0 until contentParts.length()) {
                val t = contentParts.optJSONObject(i)?.optString("text").orEmpty()
                if (t.isNotEmpty()) sb.append(t)
            }
            sb.toString()
        }
    }

    private fun callClaude(
        base: String,
        key: String,
        model: String,
        prompt: String,
        imagesJpegBase64: List<String>
    ): String {
        val contentArr = JSONArray()
        for (img in imagesJpegBase64) {
            contentArr.put(JSONObject()
                .put("type", "image")
                .put("source", JSONObject()
                    .put("type", "base64")
                    .put("media_type", "image/jpeg")
                    .put("data", img)))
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

        return executeRegisteredCall(req) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val retryAfter = resp.header("Retry-After")?.trim()?.toIntOrNull()
                throw ApiException(
                    Provider.CLAUDE,
                    resp.code,
                    ModelCatalogParser.diagnoseHttpErrorTr(Provider.CLAUDE, resp.code, raw, retryAfter),
                    retryAfter
                )
            }
            val blocks = JSONObject(raw).getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until blocks.length()) {
                val b = blocks.optJSONObject(i) ?: continue
                if (b.optString("type") == "text") sb.append(b.optString("text"))
            }
            sb.toString()
        }
    }

    private fun callOpenAiCompatible(
        provider: Provider,
        base: String,
        key: String?,
        model: String,
        prompt: String,
        imagesJpegBase64: List<String>
    ): String {
        val content: Any = if (imagesJpegBase64.isEmpty()) {
            prompt
        } else {
            val arr = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
            for (img in imagesJpegBase64) {
                arr.put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$img")))
            }
            arr
        }
        val reqJson = JSONObject()
            .put("model", model)
            .put("temperature", 0.25)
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
        return executeRegisteredCall(b.build()) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val retryAfter = resp.header("Retry-After")?.trim()?.toIntOrNull()
                throw ApiException(
                    provider,
                    resp.code,
                    ModelCatalogParser.diagnoseHttpErrorTr(provider, resp.code, raw, retryAfter),
                    retryAfter
                )
            }
            raw
        }
    }

    private fun recordUsage(task: Task, provider: Provider, model: String, success: Boolean, detail: String) {
        onUsageEvent(
            AiUsageEvent(
                taskLabel = task.name,
                providerName = provider.displayName,
                model = model,
                costTier = provider.costTier.labelTr,
                success = success,
                detail = ModelCatalogParser.redactSecrets(detail).take(120)
            )
        )
    }

    private fun mapHttpToStageState(code: Int): StageState = when (code) {
        402 -> StageState.NO_BALANCE
        429 -> StageState.RATE_LIMITED
        else -> StageState.FAILED
    }

    companion object {
        private const val TAG = "AIOrchestrator"

        internal fun savePolishBatchCheckpointStatic(file: File, batchFingerprint: String, map: Map<String, String>) {
            runCatching {
                val entriesObj = JSONObject()
                map.forEach { (k, v) -> entriesObj.put(k, v) }
                val root = JSONObject()
                    .put("schemaVersion", com.ravnex.clip.subtitle.SubtitleProvenanceEngine.CACHE_SCHEMA_VERSION)
                    .put("batchFingerprint", batchFingerprint)
                    .put("entries", entriesObj)
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }

        internal fun loadPolishBatchCheckpointStatic(
            file: File,
            expectedBatchFingerprint: String,
            expectedCueIds: Set<String>
        ): Map<String, String>? {
            if (!file.exists() || file.length() < 10L) return null
            return runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                if (root.optInt("schemaVersion", -1) != com.ravnex.clip.subtitle.SubtitleProvenanceEngine.CACHE_SCHEMA_VERSION) {
                    return null
                }
                if (root.optString("batchFingerprint", "") != expectedBatchFingerprint) {
                    return null
                }
                val entriesObj = root.optJSONObject("entries") ?: return null
                val out = LinkedHashMap<String, String>()
                val keys = entriesObj.keys()
                while (keys.hasNext()) {
                    val cueId = keys.next()
                    val text = entriesObj.optString(cueId, "").trim()
                    if (cueId in expectedCueIds && text.isNotEmpty()) {
                        out[cueId] = text
                    }
                }
                out.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        /** Generates a tiny valid 0.6s 16kHz 16-bit mono WAV (~19 KB) for real live ASR endpoint probing. */
        fun generateProbeWavBytes(): ByteArray {
            val sampleRate = 16000
            val numSamples = (sampleRate * 0.6).toInt()
            val dataSize = numSamples * 2
            val out = ByteArrayOutputStream(44 + dataSize)
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataSize)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // PCM
                putShort(1) // mono
                putInt(sampleRate)
                putInt(sampleRate * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize)
            }
            out.write(hdr.array())
            val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until numSamples) {
                val s = (sin(2.0 * Math.PI * 300.0 * i / sampleRate) * 1200.0).toInt().toShort()
                pcm.putShort(s)
            }
            out.write(pcm.array())
            return out.toByteArray()
        }

        fun buildHighlightPrompt(
            transcript: String,
            durationMs: Long,
            minSec: Int,
            maxSec: Int,
            requestedCount: Int,
            excludedRanges: List<Pair<Long, Long>> = emptyList(),
            contentType: VideoContentType = VideoContentType.AUTO
        ): String {
            val durSec = durationMs / 1000.0
            val excludeNote = if (excludedRanges.isEmpty()) "" else {
                val formatted = excludedRanges.joinToString(", ") {
                    "${"%.1f".format(it.first / 1000.0)}s-${"%.1f".format(it.second / 1000.0)}s"
                }
                "\n- ÖNEMLİ: Daha önce seçilen şu zaman aralıklarını KESİNLİKLE tekrar seçme: [$formatted]"
            }
            val typeGuidance = when (contentType) {
                VideoContentType.PODCAST_INTERVIEW ->
                    "İçerik Türü: Podcast/Röportaj — Güçlü soru-cevap, fikir çatışması, şaşırtıcı itiraf veya net bir ders içeren eksiksiz diyalog bloklarını seç."
                VideoContentType.ENTERTAINMENT_MULTI ->
                    "İçerik Türü: Eğlence/Çok Kişili — Kurulum + espri/şaka patlaması + tepki (punchline) zincirini tam yakala; şakanın ortasında kesme."
                VideoContentType.GAMING ->
                    "İçerik Türü: Oyun/Yayın — Gerilimin yükseldiği, sürpriz hamle, komik hata veya zafer anının tamamını seç."
                VideoContentType.VLOG ->
                    "İçerik Türü: Vlog/Günlük — Net bir olay başlangıcı, duygusal doruk veya pratik deneyim paylaşımı içeren tek başına anlaşılır anları seç."
                VideoContentType.EDUCATION ->
                    "İçerik Türü: Eğitim/Bilgi — Net bir problem/soru ile başlayıp somut çözüm veya şaşırtıcı bilgi ile kapanan yoğun bilgi parçalarını seç."
                VideoContentType.AUTO ->
                    "İçerik Türü: Otomatik — Videonun türüne göre güçlü hook, merak, espri, tartışma, bilgi veya duygu zirvesi taşıyan en bağımsız bölümleri seç."
            }
            return """
                Sen yayın kalitesinde kısa video (Shorts/Reels/TikTok) yönetmeni ve anlatı kurgu editörüsün.
                Toplam süresi ${"%.1f".format(durSec)} saniye olan videonun zaman damgalı transkriptini analiz et ve birbirinden bağımsız, çakışmayan, tek başına izlendiğinde tam anlaşılan en iyi $requestedCount klibi seç.
                $typeGuidance
                Kesin Kurallar:
                - Her klip $minSec ile $maxSec saniye arasında olmalı; TÜM klipleri aynı süreye sabitleme, her klip kendi hikayesinin doğal akışına göre farklı uzunlukta olabilir.
                - Sadece yüksek ses veya rastgele selamlama/geçiş cümlelerini seçme; gerçek kanca (ilk 2-3 sn hook) + gelişme + tatmin edici kapanış/çözüm (payoff) ara.
                - Baştaki ve sondaki gereksiz sessizliği/dolgu ifadeleri alma; başlangıç ve bitiş cümle ortasında olmasın.
                - Aynı sahneyi veya benzer konunun tekrarını iki kez seçme.$excludeNote
                - YALNIZCA geçerli JSON dizisi döndür, ek açıklama yazma:
                [{"title":"Kısa Türkçe başlık","startSec":12.5,"endSec":38.2,"score":92,"hookType":"Merak/Bilgi/Mizah/Tartışma/Çözüm","reason":"Neden seçildiğinin 1 cümle Türkçe özeti"}]

                Transkript:
                $transcript
            """.trimIndent()
        }

        fun parseHighlightResponse(
            rawText: String,
            durationMs: Long,
            minSec: Int,
            maxSec: Int,
            allowOutOfRangeShortSource: Boolean = false
        ): List<AiHighlightProposal> {
            val jsonArrStr = SubtitleParser.extractJsonArray(rawText) ?: return emptyList()
            val arr = runCatching { JSONArray(jsonArrStr) }.getOrNull() ?: return emptyList()
            val out = mutableListOf<AiHighlightProposal>()

            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val startMs: Long = when {
                    o.has("startMs") && !o.isNull("startMs") -> {
                        val raw = o.optDouble("startMs", Double.NaN)
                        if (!raw.isFinite() || raw < 0.0) continue else raw.toLong()
                    }
                    o.has("startSec") && !o.isNull("startSec") -> {
                        com.ravnex.clip.director.ClipBoundaryValidator.parseFiniteSecondsToMs(
                            o.optDouble("startSec", Double.NaN), durationMs
                        ) ?: continue
                    }
                    o.has("start") && !o.isNull("start") -> {
                        com.ravnex.clip.director.ClipBoundaryValidator.parseFiniteSecondsToMs(
                            o.optDouble("start", Double.NaN), durationMs
                        ) ?: continue
                    }
                    else -> continue
                }

                val endMs: Long = when {
                    o.has("endMs") && !o.isNull("endMs") -> {
                        val raw = o.optDouble("endMs", Double.NaN)
                        if (!raw.isFinite() || raw <= startMs) continue else raw.toLong()
                    }
                    o.has("endSec") && !o.isNull("endSec") -> {
                        com.ravnex.clip.director.ClipBoundaryValidator.parseFiniteSecondsToMs(
                            o.optDouble("endSec", Double.NaN), durationMs
                        ) ?: continue
                    }
                    o.has("end") && !o.isNull("end") -> {
                        com.ravnex.clip.director.ClipBoundaryValidator.parseFiniteSecondsToMs(
                            o.optDouble("end", Double.NaN), durationMs
                        ) ?: continue
                    }
                    else -> continue
                }

                val (validRange, _) = com.ravnex.clip.director.ClipBoundaryValidator.validateSingle(
                    startMs = startMs,
                    endMs = endMs,
                    sourceDurationMs = durationMs,
                    minSec = minSec,
                    maxSec = maxSec,
                    allowOutOfRangeShortSource = allowOutOfRangeShortSource
                )
                if (validRange == null) continue

                val rawScore = o.optDouble("score", 82.0)
                val score = if (rawScore.isFinite()) rawScore.toFloat().coerceIn(0f, 100f) else 75f
                val title = o.optString("title", "Öne Çıkan Bölüm ${i + 1}").trim().ifEmpty { "Öne Çıkan Bölüm ${i + 1}" }
                val hookType = o.optString("hookType", "").trim()
                val reason = o.optString("reason", "Yüksek etkileşimli anlamlı bölüm").trim()
                out += AiHighlightProposal(title, validRange.first, validRange.second, score, reason, hookType)
            }
            return out
        }
    }
}

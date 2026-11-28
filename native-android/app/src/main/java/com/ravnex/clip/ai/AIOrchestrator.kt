package com.ravnex.clip.ai

import android.util.Base64
import android.util.Log
import com.ravnex.clip.model.AiUsageEvent
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.VideoContentType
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

data class AIResult(
    val text: String,
    val provider: Provider,
    val model: String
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

class AllProvidersFailedException(val errors: List<String>) :
    Exception("Hiçbir uygun AI sağlayıcısı yanıt veremedi:\n" + errors.joinToString("\n"))

/**
 * V3 Multi-provider AI Orchestrator with strict Zero-Cost governance:
 *  - Free-Only Mode (default ON): NEVER calls PAID_API providers without explicit per-provider opt-in,
 *    and NEVER calls paid models on OpenRouter (strictly :free / pricing == 0 only!).
 *  - Provider-aware HTTP 400/401/402/403/404/429/5xx diagnostics + bounded transient backoff retry + secret redaction.
 *  - Separate 4-stage real testing (Key -> Catalog -> Real Chat -> Real WAV ASR).
 *  - Live AiUsageEvent audit trail showing exactly which provider & model ran each task.
 */
class AIOrchestrator(
    private val keyProvider: (Provider) -> String?,
    private val customBaseUrlProvider: () -> String = { "" },
    private val preferredModelProvider: (Provider) -> String? = { null },
    private val primaryProvider: () -> Provider? = { null },
    private val freeOnlyModeProvider: () -> Boolean = { true },
    private val providerEnabledProvider: (Provider) -> Boolean = { true },
    private val paidAllowedProvider: (Provider) -> Boolean = { it.costTier.safeInFreeMode },
    private val baseUrlOverrides: Map<Provider, String> = emptyMap(),
    private val catalog: ModelCatalog = ModelCatalog(),
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val retryBackoffBaseMs: Long = 1_200L,
    private val onStatus: (String) -> Unit = {},
    private val onUsageEvent: (AiUsageEvent) -> Unit = {}
) {
    constructor(
        keys: ApiKeyStore,
        catalog: ModelCatalog = ModelCatalog(),
        http: OkHttpClient = ModelCatalog.defaultClient(),
        onStatus: (String) -> Unit = {},
        onUsageEvent: (AiUsageEvent) -> Unit = {}
    ) : this(
        keyProvider = { keys.get(it) },
        customBaseUrlProvider = { keys.getCustomBaseUrl() },
        preferredModelProvider = { keys.getPreferredModel(it) },
        primaryProvider = { keys.getPrimaryProvider() },
        freeOnlyModeProvider = { keys.isFreeOnlyMode() },
        providerEnabledProvider = { keys.isProviderEnabled(it) },
        paidAllowedProvider = { keys.isPaidProviderAllowed(it) },
        catalog = catalog,
        http = http,
        onStatus = onStatus,
        onUsageEvent = onUsageEvent
    )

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

    fun complete(
        task: Task,
        prompt: String,
        imagesJpegBase64: List<String> = emptyList(),
        excludeProviders: Set<Provider> = emptySet()
    ): AIResult {
        val errors = mutableListOf<String>()
        val freeOnly = freeOnlyModeProvider()
        val candidates = orderedPermittedProviders(task, excludeProviders)

        for (p in candidates) {
            val base = resolveBaseUrl(p)
            val key = keyProvider(p)

            val models = try {
                val live = catalog.chatModels(p, key, base, freeOnly = freeOnly)
                val pinned = preferredModelProvider(p)?.takeIf { pinnedId ->
                    // Never allow a paid pinned OpenRouter model in strict free-only mode
                    !(freeOnly && p == Provider.OPENROUTER && !ModelCatalogParser.isOpenRouterModelVerifiedFree(pinnedId, null))
                }
                if (pinned != null) (listOf(pinned) + live).distinct() else live
            } catch (e: ApiException) {
                recordUsage(task, p, "catalog", false, "HTTP ${e.code}: ${e.message}")
                errors += "${p.displayName}: Katalog hatası (HTTP ${e.code})"
                continue
            } catch (e: Exception) {
                recordUsage(task, p, "catalog", false, e.message ?: "ağ hatası")
                errors += "${p.displayName}: Katalog alınamadı (${ModelCatalogParser.redactSecrets(e.message.orEmpty())})"
                continue
            }

            if (models.isEmpty()) {
                errors += "${p.displayName}: Ücretsiz modda kullanılabilir model yok"
                continue
            }

            modelLoop@ for (model in models.take(4)) {
                onStatus("${p.displayName} · $model çalışıyor…")
                try {
                    val text = executeWithTransientRetry(p, model) {
                        when (p) {
                            Provider.GEMINI -> callGemini(base, key!!, model, prompt, imagesJpegBase64, null)
                            Provider.CLAUDE -> callClaude(base, key!!, model, prompt, imagesJpegBase64)
                            else -> callOpenAiCompatible(p, base, key, model, prompt, imagesJpegBase64)
                        }
                    }
                    if (text.isBlank()) throw ApiException(p, 502, "Boş model yanıtı")
                    onStatus("Aktif AI: ${p.displayName} · $model")
                    recordUsage(task, p, model, true, "OK")
                    return AIResult(text, p, model)
                } catch (e: ApiException) {
                    val safeMsg = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                    Log.w(TAG, "task=$task provider=${p.id} model=$model code=${e.code} detail=$safeMsg")
                    recordUsage(task, p, model, false, safeMsg.take(120))
                    when (e.code) {
                        400, 404 -> {
                            catalog.invalidate(p)
                            errors += safeMsg
                            // Credit/balance 400 on Claude shouldn't loop all models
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
                            if (p == Provider.GEMINI || p == Provider.OPENROUTER) continue@modelLoop else break@modelLoop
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
                    errors += "${p.displayName}: ${e.javaClass.simpleName}: $safeMsg"
                    break@modelLoop
                }
            }
        }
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
     * Bounded exponential backoff retry ONLY for transient 429 (non-daily RPM/upstream bursts),
     * 5xx server glitches, or IOExceptions. Never retries 400/401/402/403/404 or exhausted daily quota.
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
            try {
                return block()
            } catch (e: ApiException) {
                lastError = e
                val msgLower = e.message.orEmpty().lowercase()
                val isDailyQuotaExhausted = e.code == 429 &&
                    ("günlük" in msgLower || "daily" in msgLower || "rpd" in msgLower || "exhausted" in msgLower)
                val isRetryable = !isDailyQuotaExhausted && (e.code == 429 || e.code in 500..599)
                if (!isRetryable || attempt >= maxRetries) throw e
                val waitMs = when {
                    e.retryAfterSec != null && e.retryAfterSec in 1..5 -> e.retryAfterSec * 1000L
                    retryBackoffBaseMs <= 0L -> 0L
                    else -> (retryBackoffBaseMs * (1L shl attempt)).coerceAtMost(4_000L)
                }
                onStatus("${provider.displayName} · $model yoğun (HTTP ${e.code}), kısa bekleme sonrası tekrar deneniyor…")
                if (waitMs > 0L) Thread.sleep(waitMs)
            } catch (e: IOException) {
                lastError = e
                if (attempt >= maxRetries) throw e
                val waitMs = if (retryBackoffBaseMs <= 0L) 0L else (retryBackoffBaseMs * (1L shl attempt)).coerceAtMost(3_000L)
                if (waitMs > 0L) Thread.sleep(waitMs)
            }
            attempt++
        }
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
                    try {
                        onStatus("ASR: ${p.displayName} · $model")
                        val raw = executeWithTransientRetry(p, model) {
                            callWhisper(p, base, key, model, chunk.file, language, mime)
                        }
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        val detectedLang = obj?.optString("language")?.takeIf { it.isNotBlank() }
                            ?: if (language == "auto") "tr" else language
                        val cues = SubtitleParser.parseWhisperVerboseJson(raw, chunk.offsetMs)
                        recordUsage(Task.TRANSCRIPTION, p, model, true, "${cues.size} satır ($detectedLang)")
                        return TranscriptionResult(cues, p, model, detectedLang)
                    } catch (e: ApiException) {
                        val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                        recordUsage(Task.TRANSCRIPTION, p, model, false, safe.take(120))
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
                        val cues = SubtitleParser.parseLlmTranscriptJson(raw, chunk.offsetMs)
                        recordUsage(Task.TRANSCRIPTION, p, model, true, "${cues.size} satır")
                        return TranscriptionResult(cues, p, model, if (language == "auto") "tr" else language)
                    } catch (e: ApiException) {
                        val safe = ModelCatalogParser.redactSecrets(e.message.orEmpty())
                        recordUsage(Task.TRANSCRIPTION, p, model, false, safe.take(120))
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
     * V3 Optional Safe Turkish Spelling & Punctuation Polish:
     * Fixes obvious Turkish diacritics (ç,ğ,ı,İ,ö,ş,ü), punctuation, and proper nouns ONLY.
     * Strictly preserves cue count, exact timestamps, word timings, and rejects hallucinated expansions!
     */
    fun polishTurkishSubtitles(cues: List<SubtitleCue>): Pair<List<SubtitleCue>, AIResult?> {
        if (cues.isEmpty() || !hasAnyProviderFor(Task.TRANSLATION)) return cues to null
        val polishedMap = mutableMapOf<Int, String>()
        var lastRes: AIResult? = null
        val batchSize = 40
        var offset = 0
        try {
            while (offset < cues.size) {
                val end = minOf(offset + batchSize, cues.size)
                val payloadArr = JSONArray()
                for (idx in offset until end) {
                    payloadArr.put(JSONObject().put("i", idx).put("t", cues[idx].text))
                }
                val prompt = """
                    Aşağıdaki Türkçe video altyazı satırlarında YALNIZCA açık yazım, Türkçe harf (ç, ğ, ı, İ, ö, ş, ü), özel isim ve noktalama hatalarını düzelt.
                    KESİN KURALLAR:
                    - Konuşulmayan yeni kelime veya cümle KESİNLİKLE ekleme; anlamı değiştirme.
                    - Satır sırasını ve "i" indekslerini birebir koru.
                    - YALNIZCA geçerli JSON dizisi döndür:
                    [{"i": 0, "t": "Düzeltilmiş metin"}]

                    Girdi:
                    $payloadArr
                """.trimIndent()
                val res = complete(Task.TRANSLATION, prompt)
                lastRes = res
                val jsonStr = SubtitleParser.extractJsonArray(res.text) ?: return cues to null
                val arr = JSONArray(jsonStr)
                for (k in 0 until arr.length()) {
                    val o = arr.optJSONObject(k) ?: continue
                    val idx = o.optInt("i", -1)
                    val fixed = o.optString("t", "").trim()
                    if (idx in cues.indices && fixed.isNotEmpty()) {
                        val origLen = cues[idx].text.length
                        // Guard against LLM hallucinations or merged sentences
                        if (fixed.length <= (origLen * 1.45 + 12).toInt() && fixed.length >= (origLen * 0.55).toInt()) {
                            polishedMap[idx] = fixed
                        }
                    }
                }
                offset = end
            }
        } catch (e: Exception) {
            Log.w(TAG, "Optional Turkish subtitle polish skipped safely: ${ModelCatalogParser.redactSecrets(e.message.orEmpty())}")
            return cues to null
        }

        val updated = cues.mapIndexed { idx, c ->
            val fixed = polishedMap[idx]
            if (fixed.isNullOrBlank() || fixed == c.text) c else {
                // Keep exact timestamps; if word count matches, update word display tokens while keeping real Whisper timings!
                val fixedTokens = fixed.split(Regex("\\s+")).filter { it.isNotBlank() }
                val updatedWords = if (c.words.size == fixedTokens.size) {
                    c.words.mapIndexed { wi, w -> w.copy(text = fixedTokens[wi]) }
                } else {
                    c.words
                }
                c.copy(text = fixed, words = updatedWords)
            }
        }
        return updated to lastRes
    }

    /** Translates subtitle cues in batches preserving exact cue indices & timestamps. */
    fun translateSubtitles(
        cues: List<SubtitleCue>,
        targetLanguage: LanguageOption
    ): Pair<List<SubtitleCue>, AIResult> {
        if (cues.isEmpty() || targetLanguage == LanguageOption.NONE) {
            throw IllegalArgumentException("Çevrilecek altyazı veya hedef dil geçersiz.")
        }
        val translatedMap = mutableMapOf<Int, String>()
        var lastRes: AIResult? = null
        // Batch in chunks of 45 cues so even long 60-minute videos translate completely without token truncation!
        val batchSize = 45
        var offset = 0
        while (offset < cues.size) {
            val end = minOf(offset + batchSize, cues.size)
            val payloadArr = JSONArray()
            for (idx in offset until end) {
                payloadArr.put(JSONObject().put("i", idx).put("t", cues[idx].text))
            }
            val prompt = """
                Aşağıdaki video altyazı satırlarını doğal, akıcı, kısa ve doğru noktalama ile ${targetLanguage.labelTr} (${targetLanguage.code}) diline çevir.
                Satır sırasını ve "i" indekslerini kesinlikle koru. YALNIZCA geçerli JSON dizisi döndür:
                [{"i": 0, "tr": "Çeviri metni"}]

                Girdi:
                $payloadArr
            """.trimIndent()
            val result = complete(Task.TRANSLATION, prompt)
            lastRes = result
            val jsonStr = SubtitleParser.extractJsonArray(result.text)
                ?: throw IllegalStateException("AI çeviri yanıtı JSON biçiminde değildi.")
            val arr = JSONArray(jsonStr)
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                val idx = o.optInt("i", -1)
                val tr = o.optString("tr", o.optString("text", "")).trim()
                if (idx >= 0 && tr.isNotEmpty()) translatedMap[idx] = tr
            }
            offset = end
        }
        val updated = cues.mapIndexed { idx, c ->
            c.copy(translatedText = translatedMap[idx] ?: c.translatedText)
        }
        return updated to lastRes!!
    }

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

        http.newCall(req).execute().use { resp ->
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
            return sb.toString()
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

        http.newCall(req).execute().use { resp ->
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
            return sb.toString()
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
        http.newCall(b.build()).execute().use { resp ->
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
            return raw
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

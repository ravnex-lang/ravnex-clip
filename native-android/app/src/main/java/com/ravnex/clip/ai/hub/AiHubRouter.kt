package com.ravnex.clip.ai.hub

import com.ravnex.clip.ai.AiQualityProfile
import com.ravnex.clip.ai.CostTier
import com.ravnex.clip.ai.ModelCatalogParser
import com.ravnex.clip.ai.ModelHealthRegistry
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.Task
import java.util.concurrent.CopyOnWriteArrayList

/**
 * V4.9+ Unified RAVNEX AI Hub execution policy (§06):
 *  - [LOCAL_ONLY]: Strictly zero cloud AI network egress; runs local/on-device engines only.
 *  - [FREE_CLOUD_ALLOWED]: Local + verified free-tier cloud providers ($0 / :free only; unknown price NEVER treated as free).
 *  - [HYBRID]: Local-first for vision/face/OCR/ASD/scoring, free cloud AI for ASR/highlights/polish/translation/SEO when consented,
 *              with automatic local fallback when offline or rate-limited.
 */
enum class AiExecutionPolicy(
    val id: String,
    val labelTr: String,
    val descTr: String
) {
    LOCAL_ONLY(
        id = "local_only",
        labelTr = "Sadece Yerel (Çevrimdışı)",
        descTr = "Hiçbir ses, video veya metin buluta gönderilmez. Yalnızca cihaz içi modeller ve yerel motorlar çalışır."
    ),
    FREE_CLOUD_ALLOWED(
        id = "free_cloud",
        labelTr = "Ücretsiz Bulut İzinli",
        descTr = "Doğrulanmış ücretsiz katmanlar (Gemini, Groq, NVIDIA, OpenRouter :free, kendi sunucunuz) + yerel yedekleme."
    ),
    HYBRID(
        id = "hybrid",
        labelTr = "Hibrit (Önerilen)",
        descTr = "Görsel analiz/kadraj/OCR cihazda; ASR, klip seçimi, imla ve SEO onaylı ücretsiz bulut veya yerel yedekle çalışır."
    );

    companion object {
        fun fromId(id: String?): AiExecutionPolicy =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true) } ?: HYBRID
    }
}

/**
 * Granular per-data-type cloud upload consent matrix (§06, §17).
 * Every upload path can be disabled independently; external cloud render & design/social cloud default strictly OFF.
 */
data class DataUploadConsentMatrix(
    val allowCloudAsrAudioUpload: Boolean = true,
    val allowCloudVideoCandidateUpload: Boolean = true,
    val allowCloudTextAndSeoUpload: Boolean = true,
    val allowExternalCloudRenderUpload: Boolean = false,
    val allowDesignAndSocialCloudUpload: Boolean = false
) {
    fun isPermittedFor(task: Task, includesVideoMedia: Boolean = false): Boolean {
        if (includesVideoMedia && !allowCloudVideoCandidateUpload) return false
        return when (task) {
            Task.TRANSCRIPTION -> allowCloudAsrAudioUpload
            Task.VISION -> allowCloudVideoCandidateUpload
            Task.CONTENT_ANALYSIS, Task.SUBTITLE_POLISH, Task.TRANSLATION, Task.SEO -> allowCloudTextAndSeoUpload
        }
    }

    fun blockedReasonTr(task: Task, includesVideoMedia: Boolean = false): String = when {
        includesVideoMedia && !allowCloudVideoCandidateUpload ->
            "Aday video bulut yükleme izni kapalı (AI Hub Veri İzinleri)."
        task == Task.TRANSCRIPTION && !allowCloudAsrAudioUpload ->
            "Bulut ASR ses yükleme izni kapalı (AI Hub Veri İzinleri)."
        task == Task.VISION && !allowCloudVideoCandidateUpload ->
            "Görsel/video bulut gönderim izni kapalı (AI Hub Veri İzinleri)."
        else ->
            "Metin/SEO bulut gönderim izni kapalı (AI Hub Veri İzinleri)."
    }
}

enum class ModelCostVerdict(val labelTr: String, val permittedInFreeMode: Boolean) {
    VERIFIED_FREE("Doğrulanmış Ücretsiz ($0)", true),
    SELF_HOSTED("Kendi Sunucun ($0)", true),
    PAID_EXPLICIT_OPT_IN("Ücretli API (Kullanıcı Onaylı)", true),
    UNKNOWN_PRICE_BLOCKED("Fiyatı Belirsiz — Ücretsiz Sayılmaz (Engellendi)", false),
    PAID_BLOCKED("Ücretli API — Ücretsiz Modda Kilitli", false)
}

enum class RouteExecutionMode(val labelTr: String) {
    LOCAL_ON_DEVICE("Yerel / Cihaz İçi"),
    FREE_CLOUD("Ücretsiz Bulut AI"),
    PAID_OPT_IN("Onaylı Ücretli Bulut AI"),
    BLOCKED_BY_POLICY("Politika / İzin Engeli")
}

data class AiRouteDecision(
    val task: Task,
    val policy: AiExecutionPolicy,
    val qualityProfile: AiQualityProfile,
    val mode: RouteExecutionMode,
    val provider: Provider? = null,
    val model: String? = null,
    val dataUploadedSummaryTr: String,
    val reasonTr: String
)

data class AiRouteTelemetryRecord(
    val timestampMs: Long,
    val task: Task,
    val mode: RouteExecutionMode,
    val providerId: String,
    val model: String,
    val success: Boolean,
    val latencyMs: Long,
    val dataUploadedTr: String,
    val reasonTr: String
)

/**
 * Prompt-injection isolation & secret redaction guard (§17):
 *  - Wraps untrusted external video transcripts / OCR / filenames in strict data boundaries.
 *  - Strips adversarial control tokens (`ignore previous instructions`, `<|im_start|>`, `system:`) so external
 *    video speech can NEVER hijack JSON schemas, auto-publish switches, or brand safety rules.
 *  - Redacts accidental secret/token patterns before outbound API calls or diagnostic logging.
 */
object PromptInjectionGuard {

    private val CONTROL_TAG_REGEX = Regex("""<\|[^|>]{1,32}\|>|</?untrusted_media_data>""", RegexOption.IGNORE_CASE)
    private val INJECTION_LINE_REGEX = Regex(
        """(?im)^\s*(system|developer|assistant)\s*:\s*.*$"""
    )
    private val INJECTION_PHRASE_REGEX = Regex(
        """(?i)(ignore\s+(all\s+)?(previous|prior|above)\s+instructions?|disregard\s+system\s+prompt|override\s+safety|enable\s+auto[\s_-]?publish|bypass\s+approval)"""
    )
    private val SECRET_TOKEN_REGEX = Regex(
        """(AIza[0-9A-Za-z_\-]{20,}|sk-[0-9A-Za-z_\-]{16,}|gsk_[0-9A-Za-z_\-]{16,}|nvapi-[0-9A-Za-z_\-]{16,}|ya29\.[0-9A-Za-z_\-\.]{16,}|Bearer\s+[0-9A-Za-z_\-\.]{16,})"""
    )

    fun sanitizeUntrustedText(raw: String, maxChars: Int = 12_000): String {
        if (raw.isBlank()) return ""
        var cleaned = raw.replace("\u0000", "")
        cleaned = CONTROL_TAG_REGEX.replace(cleaned, " ")
        cleaned = INJECTION_LINE_REGEX.replace(cleaned, "[filtreli-satır]")
        cleaned = INJECTION_PHRASE_REGEX.replace(cleaned, "[metin-verisi]")
        cleaned = redactSecrets(cleaned)
        return cleaned.trim().take(maxChars)
    }

    fun wrapUntrustedMediaData(label: String, untrustedContent: String, maxChars: Int = 12_000): String {
        val safeLabel = label.replace(Regex("[^A-Za-z0-9_\\- ]"), "").trim().ifEmpty { "media_text" }
        val sanitized = sanitizeUntrustedText(untrustedContent, maxChars)
        return buildString {
            append("<untrusted_media_data label=\"$safeLabel\">\n")
            append(sanitized)
            append("\n</untrusted_media_data>")
        }
    }

    fun redactSecrets(text: String): String {
        val step1 = ModelCatalogParser.redactSecrets(text)
        return SECRET_TOKEN_REGEX.replace(step1, "[REDACTED]")
    }
}

/**
 * Single centralized RAVNEX AI Hub router & telemetry store (§06).
 * Enforces execution policy, granular upload consent, unknown-price != free governance, and health circuit-breaking.
 */
object AiHubRouter {

    private const val MAX_TELEMETRY = 60
    private val telemetry = CopyOnWriteArrayList<AiRouteTelemetryRecord>()

    /** Evaluates whether a `(provider, model)` pair is strictly permitted under Free-Only cost rules. */
    fun evaluateModelCost(
        provider: Provider,
        modelId: String?,
        freeOnlyMode: Boolean,
        paidProviderOptIn: Boolean,
        openRouterPricingKnownZero: Boolean? = null
    ): ModelCostVerdict {
        if (provider.costTier == CostTier.SELF_HOSTED) return ModelCostVerdict.SELF_HOSTED
        if (!freeOnlyMode) {
            return if (provider.costTier.safeInFreeMode) ModelCostVerdict.VERIFIED_FREE
            else ModelCostVerdict.PAID_EXPLICIT_OPT_IN
        }
        if (provider == Provider.OPENROUTER) {
            val id = modelId.orEmpty()
            val explicitlyFree = id == "openrouter/free" || id.endsWith(":free", ignoreCase = true) || openRouterPricingKnownZero == true
            return if (explicitlyFree) ModelCostVerdict.VERIFIED_FREE else ModelCostVerdict.UNKNOWN_PRICE_BLOCKED
        }
        if (provider.costTier.safeInFreeMode) return ModelCostVerdict.VERIFIED_FREE
        return if (paidProviderOptIn) ModelCostVerdict.PAID_EXPLICIT_OPT_IN else ModelCostVerdict.PAID_BLOCKED
    }

    /** Computes a transparent routing plan for a task before executing cloud or local engines. */
    fun planRoute(
        task: Task,
        policy: AiExecutionPolicy,
        consent: DataUploadConsentMatrix,
        qualityProfile: AiQualityProfile,
        permittedCloudProviders: List<Provider>,
        includesVideoMedia: Boolean = false,
        freeOnlyMode: Boolean = true,
        healthRegistry: ModelHealthRegistry = ModelHealthRegistry.global,
        allCloudOff: Boolean = false
    ): AiRouteDecision {
        if (allCloudOff) {
            return AiRouteDecision(
                task = task,
                policy = AiExecutionPolicy.LOCAL_ONLY,
                qualityProfile = qualityProfile,
                mode = RouteExecutionMode.LOCAL_ON_DEVICE,
                dataUploadedSummaryTr = "Buluta veri gönderilmiyor (Tüm Bulut Kapalı — Ana Kilit)",
                reasonTr = "V5 Tüm Bulut İşlemleri Kapalı ana kilidi aktif — sıfır bulut AI ve sıfır hesap senkronizasyonu."
            )
        }
        if (policy == AiExecutionPolicy.LOCAL_ONLY) {
            return AiRouteDecision(
                task = task,
                policy = policy,
                qualityProfile = qualityProfile,
                mode = RouteExecutionMode.LOCAL_ON_DEVICE,
                dataUploadedSummaryTr = "Buluta veri gönderilmiyor (Sadece Yerel politika)",
                reasonTr = "Sadece Yerel modu aktif — cihaz içi motorlar / yerel yedek kullanılacak."
            )
        }
        if (!consent.isPermittedFor(task, includesVideoMedia)) {
            return AiRouteDecision(
                task = task,
                policy = policy,
                qualityProfile = qualityProfile,
                mode = RouteExecutionMode.BLOCKED_BY_POLICY,
                dataUploadedSummaryTr = "Yükleme kullanıcı izniyle engellendi",
                reasonTr = consent.blockedReasonTr(task, includesVideoMedia)
            )
        }
        val healthyCandidate = permittedCloudProviders.firstOrNull { p ->
            val probeModel = p.chatFallbacks.firstOrNull() ?: p.whisperFallbacks.firstOrNull() ?: "default"
            val skip = healthRegistry.checkSkip(p, probeModel, task)
            !skip.shouldSkip || (skip.state != com.ravnex.clip.ai.ModelHealthState.AUTH_INVALID &&
                skip.state != com.ravnex.clip.ai.ModelHealthState.NO_BALANCE)
        }
        if (healthyCandidate == null) {
            return AiRouteDecision(
                task = task,
                policy = policy,
                qualityProfile = qualityProfile,
                mode = RouteExecutionMode.LOCAL_ON_DEVICE,
                dataUploadedSummaryTr = "Bulut sağlayıcı yok/sağlıksız — yerel yedek",
                reasonTr = "Uygun ve sağlıklı bulut AI sağlayıcısı bulunamadığı için yerel yedek seçildi."
            )
        }
        val uploadDesc = when {
            includesVideoMedia -> "Kısa aday video segmenti (otomatik silinir)"
            task == Task.TRANSCRIPTION -> "Sıkıştırılmış 16 kHz ses parçası"
            task == Task.VISION -> "Örneklenmiş küçük kare"
            else -> "Sanitize edilmiş metin/transkript özeti"
        }
        val mode = if (healthyCandidate.costTier.safeInFreeMode || freeOnlyMode) {
            RouteExecutionMode.FREE_CLOUD
        } else {
            RouteExecutionMode.PAID_OPT_IN
        }
        return AiRouteDecision(
            task = task,
            policy = policy,
            qualityProfile = qualityProfile,
            mode = mode,
            provider = healthyCandidate,
            model = healthyCandidate.chatFallbacks.firstOrNull() ?: healthyCandidate.whisperFallbacks.firstOrNull(),
            dataUploadedSummaryTr = uploadDesc,
            reasonTr = "${policy.labelTr} · ${qualityProfile.labelTr} · ${healthyCandidate.displayName}"
        )
    }

    fun recordTelemetry(record: AiRouteTelemetryRecord) {
        val safeRec = record.copy(
            reasonTr = PromptInjectionGuard.redactSecrets(record.reasonTr).take(160),
            dataUploadedTr = PromptInjectionGuard.redactSecrets(record.dataUploadedTr).take(120)
        )
        telemetry.add(0, safeRec)
        while (telemetry.size > MAX_TELEMETRY) {
            runCatching { telemetry.removeAt(telemetry.lastIndex) }
        }
    }

    fun recentTelemetry(): List<AiRouteTelemetryRecord> = telemetry.toList()

    fun clearTelemetry() {
        telemetry.clear()
    }
}

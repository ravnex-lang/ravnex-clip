package com.ravnex.clip.ai

enum class Task {
    TRANSCRIPTION,
    CONTENT_ANALYSIS,
    SUBTITLE_POLISH,
    VISION,
    TRANSLATION,
    SEO
}

/**
 * V4.5 Live-Catalog-Backed AI Quality Profile (Section 6):
 *  - FAST: Lowest latency & highest free RPM (Flash-Lite / 8B Instant / Haiku).
 *  - BALANCED (default): Smart task-based routing — Flash-Lite for high-volume subtitle polish,
 *    full Flash / 70B models for clip selection, translation, vision, and SEO!
 *  - MAX_QUALITY: Highest permitted reasoning/translation model within user's Free-Only & provider settings.
 */
enum class AiQualityProfile(val id: String, val labelTr: String, val descTr: String) {
    FAST("fast", "Hızlı", "En hızlı ve yüksek kotalı modeller (Flash-Lite / 8B Instant)"),
    BALANCED("balanced", "Dengeli (Önerilen)", "Görev bazlı akıllı seçim: hızlı imla, güçlü klip analizi & çeviri"),
    MAX_QUALITY("max_quality", "Maksimum Kalite", "Ücretsiz mod ve izinler içinde en güçlü modeller (Pro / 3.8-Flash / 70B–120B)");

    companion object {
        fun fromIdOrName(value: String?): AiQualityProfile {
            if (value.isNullOrBlank()) return BALANCED
            return entries.firstOrNull { it.id.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
                ?: BALANCED
        }
    }
}

enum class AuthMode(val labelTr: String) {
    API_KEY("API Anahtarı"),
    OAUTH_PKCE_AND_KEY("Hesapla Giriş (OAuth PKCE) + API Anahtarı"),
    CUSTOM_ENDPOINT("Özel Sunucu URL + İsteğe Bağlı Anahtar")
}

enum class CostTier(val labelTr: String, val safeInFreeMode: Boolean) {
    FREE_TIER("Ücretsiz Katman", true),
    FREE_FILTERED("Yalnızca :free Modeller", true),
    SELF_HOSTED("Yerel / Kendi Sunucun ($0)", true),
    PAID_API("Ücretli API (Onay Gerekir)", false)
}

/**
 * Direct programmatic AI providers with REAL live /models discovery and 4-stage testing.
 * Strict Free Mode (enabled by default) NEVER calls PAID_API providers without explicit user opt-in,
 * and strictly filters OpenRouter to verified free ($0 / :free) models.
 */
enum class Provider(
    val id: String,
    val displayName: String,
    val subtitleTr: String,
    val baseUrl: String,
    val consoleUrl: String,
    val authMode: AuthMode,
    val costTier: CostTier,
    val freeTierNoteTr: String,
    val supportsAudioAsr: Boolean,
    val supportsVision: Boolean,
    val chatFallbacks: List<String>,
    val whisperFallbacks: List<String> = emptyList()
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        subtitleTr = "Google AI Studio · Metin, Görsel, Çeviri, SEO & Ses ASR",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        consoleUrl = "https://aistudio.google.com/apikey",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.FREE_TIER,
        freeTierNoteTr = "Ücretsiz AI Studio katmanı · Ücretsiz modda aktif",
        supportsAudioAsr = true,
        supportsVision = true,
        chatFallbacks = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemini-2.5-flash-lite",
            "gemini-3.1-flash-lite"
        )
    ),
    GROQ(
        id = "groq",
        displayName = "Groq Cloud",
        subtitleTr = "Ultra Hızlı Türkçe Whisper Altyazı + Ücretsiz LLM",
        baseUrl = "https://api.groq.com/openai/v1",
        consoleUrl = "https://console.groq.com/keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.FREE_TIER,
        freeTierNoteTr = "Ücretsiz Whisper + LLM kotası · Ücretsiz modda aktif",
        supportsAudioAsr = true,
        supportsVision = false,
        chatFallbacks = listOf(
            "llama-3.3-70b-versatile",
            "openai/gpt-oss-120b",
            "llama-3.1-8b-instant",
            "openai/gpt-oss-20b"
        ),
        whisperFallbacks = listOf("whisper-large-v3-turbo", "whisper-large-v3")
    ),
    NVIDIA(
        id = "nvidia",
        displayName = "NVIDIA NIM",
        subtitleTr = "NVIDIA Build API · Ücretsiz Geliştirici Kredisi ile Açık Modeller",
        baseUrl = "https://integrate.api.nvidia.com/v1",
        consoleUrl = "https://build.nvidia.com/settings/api-keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.FREE_TIER,
        freeTierNoteTr = "Ücretsiz geliştirici katmanı · Ücretsiz modda aktif",
        supportsAudioAsr = false,
        supportsVision = true,
        chatFallbacks = listOf(
            "meta/llama-3.3-70b-instruct",
            "qwen/qwen2.5-72b-instruct",
            "meta/llama-3.1-70b-instruct",
            "deepseek-ai/deepseek-r1"
        )
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        subtitleTr = "Tek Tıkla Hesapla Giriş (OAuth PKCE) · Yalnızca :free / $0 Modeller",
        baseUrl = "https://openrouter.ai/api/v1",
        consoleUrl = "https://openrouter.ai/keys",
        authMode = AuthMode.OAUTH_PKCE_AND_KEY,
        costTier = CostTier.FREE_FILTERED,
        freeTierNoteTr = "Ücretsiz modda YALNIZCA pricing=0 ve :free modeller çağrılır (kota: 50/gün)",
        supportsAudioAsr = false,
        supportsVision = true,
        chatFallbacks = listOf(
            "openrouter/free",
            "meta-llama/llama-3.3-70b-instruct:free",
            "google/gemini-2.0-flash-exp:free",
            "deepseek/deepseek-chat-v3-0324:free"
        )
    ),
    MISTRAL(
        id = "mistral",
        displayName = "Mistral AI",
        subtitleTr = "Mistral Deneysel Katman · HTTP 402 durumunda otomatik atlanır",
        baseUrl = "https://api.mistral.ai/v1",
        consoleUrl = "https://console.mistral.ai/api-keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.FREE_TIER,
        freeTierNoteTr = "Ücretsiz deneysel katman (bakiye/402 hatasında ücretli çağrı yapılmaz)",
        supportsAudioAsr = false,
        supportsVision = false,
        chatFallbacks = listOf("mistral-small-latest", "open-mistral-nemo")
    ),
    CUSTOM_SERVER(
        id = "custom_server",
        displayName = "Kendi Sunucun / Ollama / LM Studio",
        subtitleTr = "OpenAI-uyumlu yerel PC/VPS sunucu veya RAVNEX Backend",
        baseUrl = "",
        consoleUrl = "",
        authMode = AuthMode.CUSTOM_ENDPOINT,
        costTier = CostTier.SELF_HOSTED,
        freeTierNoteTr = "Sıfır API ücreti · Kendi bilgisayarınız veya sunucunuz",
        supportsAudioAsr = false,
        supportsVision = false,
        chatFallbacks = emptyList()
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI API (Ücretli)",
        subtitleTr = "GPT + Whisper API · Kullanım başına ücret oluşturabilir",
        baseUrl = "https://api.openai.com/v1",
        consoleUrl = "https://platform.openai.com/api-keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.PAID_API,
        freeTierNoteTr = "Ücretli API — Varsayılan Ücretsiz Modda kapalıdır; yalnızca izninizle açılır",
        supportsAudioAsr = true,
        supportsVision = true,
        chatFallbacks = listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o"),
        whisperFallbacks = listOf("whisper-1")
    ),
    CLAUDE(
        id = "claude",
        displayName = "Claude / Anthropic (Ücretli)",
        subtitleTr = "Anthropic API · Kredi bakiyesi gerektirir",
        baseUrl = "https://api.anthropic.com/v1",
        consoleUrl = "https://console.anthropic.com/settings/keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.PAID_API,
        freeTierNoteTr = "Ücretli API — Varsayılan Ücretsiz Modda kapalıdır; bakiye yoksa 400 döner",
        supportsAudioAsr = false,
        supportsVision = true,
        chatFallbacks = listOf("claude-sonnet-4-5", "claude-haiku-4-5", "claude-3-7-sonnet-latest")
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek API (Ücretli)",
        subtitleTr = "DeepSeek Chat & Reasoner · Bakiye gerektirir (yoksa HTTP 402)",
        baseUrl = "https://api.deepseek.com/v1",
        consoleUrl = "https://platform.deepseek.com/api_keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.PAID_API,
        freeTierNoteTr = "Ücretli API — Varsayılan Ücretsiz Modda kapalıdır",
        supportsAudioAsr = false,
        supportsVision = false,
        chatFallbacks = listOf("deepseek-chat", "deepseek-reasoner")
    ),
    HUGGINGFACE(
        id = "huggingface",
        displayName = "Hugging Face Router",
        subtitleTr = "Hugging Face Inference Router · Açık Modeller (Ücretsiz Aylık Kota / Token)",
        baseUrl = "https://router.huggingface.co/v1",
        consoleUrl = "https://huggingface.co/settings/tokens",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.FREE_TIER,
        freeTierNoteTr = "Ücretsiz aylık çıkarım kotası (kota dolunca 402/429 ile güvenli atlanır)",
        supportsAudioAsr = false,
        supportsVision = false,
        chatFallbacks = listOf(
            "Qwen/Qwen2.5-72B-Instruct",
            "meta-llama/Llama-3.3-70B-Instruct",
            "mistralai/Mistral-Small-24B-Instruct-2501"
        )
    ),
    QWEN_DASHSCOPE(
        id = "qwen_dashscope",
        displayName = "Qwen / Alibaba DashScope (Ücretli / Kota)",
        subtitleTr = "Alibaba Cloud Model Studio (OpenAI-Uyumlu) · Qwen Metin & VL",
        baseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
        consoleUrl = "https://dashscope.console.aliyun.com/apiKey",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.PAID_API,
        freeTierNoteTr = "Fiyat/kota hesaba bağlı olduğundan Ücretsiz Modda kilitlidir; izninizle açılır",
        supportsAudioAsr = false,
        supportsVision = true,
        chatFallbacks = listOf("qwen-plus", "qwen-turbo", "qwen2.5-72b-instruct", "qwen-vl-plus")
    ),
    MOONSHOT(
        id = "moonshot",
        displayName = "Kimi / Moonshot AI (Ücretli / Kotalı)",
        subtitleTr = "Moonshot Uzun Bağlam API · Sık 429 hız sınırı veya bakiye gerektirebilir",
        baseUrl = "https://api.moonshot.ai/v1",
        consoleUrl = "https://platform.moonshot.ai/console/api-keys",
        authMode = AuthMode.API_KEY,
        costTier = CostTier.PAID_API,
        freeTierNoteTr = "Varsayılan Ücretsiz Modda kapalıdır; yalnızca izninizle çağrılır",
        supportsAudioAsr = false,
        supportsVision = false,
        chatFallbacks = listOf("kimi-k2-0711-preview", "moonshot-v1-32k", "moonshot-v1-8k")
    );

    companion object {
        val defaultPriority: Map<Task, List<Provider>> = mapOf(
            Task.TRANSCRIPTION to listOf(GROQ, GEMINI, OPENAI),
            Task.CONTENT_ANALYSIS to listOf(GEMINI, GROQ, NVIDIA, OPENROUTER, HUGGINGFACE, MISTRAL, CUSTOM_SERVER, OPENAI, CLAUDE, DEEPSEEK, QWEN_DASHSCOPE, MOONSHOT),
            Task.SUBTITLE_POLISH to listOf(GEMINI, GROQ, NVIDIA, OPENROUTER, HUGGINGFACE, MISTRAL, CUSTOM_SERVER, DEEPSEEK, QWEN_DASHSCOPE, OPENAI, CLAUDE, MOONSHOT),
            Task.VISION to listOf(GEMINI, NVIDIA, OPENROUTER, QWEN_DASHSCOPE, OPENAI, CLAUDE),
            Task.TRANSLATION to listOf(GEMINI, NVIDIA, GROQ, OPENROUTER, HUGGINGFACE, MISTRAL, CUSTOM_SERVER, DEEPSEEK, QWEN_DASHSCOPE, OPENAI, CLAUDE, MOONSHOT),
            Task.SEO to listOf(GEMINI, GROQ, NVIDIA, OPENROUTER, HUGGINGFACE, MISTRAL, CUSTOM_SERVER, QWEN_DASHSCOPE, OPENAI, CLAUDE, DEEPSEEK, MOONSHOT)
        )
    }
}

/**
 * Consumer subscription & web accounts (Google AI Pro, ChatGPT Plus, Claude Pro, Google Flow).
 * NEVER hidden, NEVER misrepresented as automatic direct API connections.
 */
enum class SubscriptionService(
    val id: String,
    val displayName: String,
    val webUrl: String,
    val androidPackages: List<String>,
    val statusBadgeTr: String,
    val honestExplanationTr: String
) {
    GOOGLE_AI_PRO(
        id = "google_ai_pro",
        displayName = "Google AI Pro (Gemini Web/Uygulama)",
        webUrl = "https://gemini.google.com/app",
        androidPackages = listOf("com.google.android.apps.bard"),
        statusBadgeTr = "Manuel Abonelik Köprüsü · Resmi Tüketici OAuth Yok",
        honestExplanationTr = "Google, tüketici AI Pro aboneliklerini 3. parti uygulamalara doğrudan API olarak açmamaktadır. Otomatik analiz için ücretsiz AI Studio Gemini API anahtarınızı kullanın; AI Pro aboneliğinizi ise bu manuel köprüyle zaman damgalı transkripti aktarıp JSON klip planını geri yükleyerek kullanabilirsiniz."
    ),
    CHATGPT_PLUS(
        id = "chatgpt_plus",
        displayName = "ChatGPT Plus",
        webUrl = "https://chatgpt.com",
        androidPackages = listOf("com.openai.chatgpt"),
        statusBadgeTr = "Manuel Abonelik Köprüsü · Plus Aboneliği API'dan Ayrıdır",
        honestExplanationTr = "OpenAI, ChatGPT Plus web/uygulama aboneliğini API anahtarına dönüştürmez. Manuel köprü, gerçek zaman damgalı transkriptinizi kopyalayıp ChatGPT'yi açar ve dönen JSON klip/SEO planını doğrulayarak içe aktarır."
    ),
    CLAUDE_WEB(
        id = "claude_web",
        displayName = "Claude Pro / Web",
        webUrl = "https://claude.ai/new",
        androidPackages = listOf("com.anthropic.claude"),
        statusBadgeTr = "Manuel Abonelik Köprüsü · Web Aboneliği API'dan Ayrıdır",
        honestExplanationTr = "Anthropic, Claude.ai web aboneliği için 3. parti OAuth API sunmaz. Ek ücret ödemeden mevcut Claude Pro aboneliğinizi manuel transkript+JSON köprüsüyle kullanabilirsiniz."
    ),
    GOOGLE_FLOW(
        id = "google_flow",
        displayName = "Google Flow (VideoFX / Labs)",
        webUrl = "https://labs.google/fx/tools/flow",
        androidPackages = emptyList(),
        statusBadgeTr = "Web Stüdyo Köprüsü · Resmi Android/REST API Yok",
        honestExplanationTr = "Google Flow henüz herkese açık bir geliştirici/Android API sunmamaktadır. Klip sahne ve B-roll istemlerini tek dokunuşla kopyalayıp Flow oturumunuzda açabilirsiniz."
    )
}

/**
 * External video editors & cloud render services — transparent official status (Section 7).
 */
enum class EditorAppIntegration(
    val id: String,
    val displayName: String,
    val packages: List<String>,
    val playStoreUrl: String,
    val webUrl: String?,
    val officialSupportNoteTr: String,
    val descriptionTr: String
) {
    CAPCUT(
        id = "capcut",
        displayName = "CapCut",
        packages = listOf("com.lemon.lvoverseas", "com.lemon.lv"),
        playStoreUrl = "https://play.google.com/store/apps/details?id=com.lemon.lvoverseas",
        webUrl = "https://www.capcut.com",
        officialSupportNoteTr = "Android MediaStore + Intent aktarımı (genel bulut API yok)",
        descriptionTr = "MP4 klibi Galeriye kaydedip doğrulanmış MediaStore URI + Intent ile doğrudan CapCut'a aktarır; SRT altyazı ayrıca paylaşılabilir."
    ),
    ALIGHT_MOTION(
        id = "alight_motion",
        displayName = "Alight Motion",
        packages = listOf("com.alightcreative.motion"),
        playStoreUrl = "https://play.google.com/store/apps/details?id=com.alightcreative.motion",
        webUrl = null,
        officialSupportNoteTr = "Android Intent denetimli + Galeri MediaStore aktarımı (resmi SDK/API yok)",
        descriptionTr = "Önce cihazda Alight Motion'ın kabul ettiği gerçek video Intent alıcılarını sorgular (SEND/EDIT/VIEW + ClipData + URI izni); sürüm doğrudan Intent kabul etmiyorsa videoyu Galeri > Movies/RAVNEX Clip'e kaydedip dürüst yönlendirme sunar."
    ),
    ADOBE_EXPRESS(
        id = "adobe_express",
        displayName = "Adobe Express / Firefly / Premiere",
        packages = listOf("com.adobe.spark.post"),
        playStoreUrl = "https://play.google.com/store/apps/details?id=com.adobe.spark.post",
        webUrl = "https://new.express.adobe.com",
        officialSupportNoteTr = "Firefly Video API ücretli/kurumsal; Express Embed SDK web tabanlıdır. Android'de doğrudan ücretsiz render API yoktur.",
        descriptionTr = "Üretilen 1080p MP4 klibi Android paylaşımı veya web stüdyo üzerinden Adobe Express'e aktarabilirsiniz."
    ),
    CANVA(
        id = "canva",
        displayName = "Canva",
        packages = listOf("com.canva.editor"),
        playStoreUrl = "https://play.google.com/store/apps/details?id=com.canva.editor",
        webUrl = "https://www.canva.com",
        officialSupportNoteTr = "Canva Connect API OAuth + Pro Autofill gerektirir (statik ücretsiz API anahtarı yok).",
        descriptionTr = "Üretilen klip ve kapak görselini yüklü Canva Android uygulamasına veya web hesabınıza aktarabilirsiniz."
    )
}

enum class CloudRenderProvider(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val pricingDisclosureTr: String
) {
    SELF_HOSTED_RAVNEX(
        id = "ravnex_backend",
        displayName = "Kendi RAVNEX FFmpeg/Whisper Sunucun",
        baseUrl = "",
        pricingDisclosureTr = "Ücretsiz (kendi PC/VPS sunucunuz). Video yalnızca sizin belirttiğiniz sunucuya gönderilir."
    ),
    SHOTSTACK(
        id = "shotstack",
        displayName = "Shotstack Cloud API (Opsiyonel)",
        baseUrl = "https://api.shotstack.io/stage",
        pricingDisclosureTr = "10 deneme kredisi (30 gün); sandbox çıktıları FİLİGRANLIDIR, filigransız render ücretlidir."
    ),
    JSON2VIDEO(
        id = "json2video",
        displayName = "JSON2Video Cloud API (Opsiyonel)",
        baseUrl = "https://api.json2video.com/v2",
        pricingDisclosureTr = "Sınırlı ücretsiz deneme; sürekli kullanım ücretli kredi paketi gerektirir."
    )
}

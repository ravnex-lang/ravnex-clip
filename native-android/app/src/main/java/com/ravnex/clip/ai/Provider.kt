package com.ravnex.clip.ai

enum class Task {
    TRANSCRIPTION,
    CONTENT_ANALYSIS,
    VISION,
    TRANSLATION
}

enum class AuthMode(val labelTr: String) {
    API_KEY("API Anahtarı"),
    OAUTH_PKCE_AND_KEY("Hesapla Giriş (OAuth PKCE) + API Anahtarı"),
    CUSTOM_ENDPOINT("Özel Sunucu URL + İsteğe Bağlı Anahtar")
}

/**
 * Direct programmatic AI providers supported with REAL live /models discovery and connection testing.
 * Live /models discovery is ALWAYS preferred over fallback lists to prevent HTTP 404 on retired models.
 */
enum class Provider(
    val id: String,
    val displayName: String,
    val subtitleTr: String,
    val baseUrl: String,
    val consoleUrl: String,
    val authMode: AuthMode,
    val freeTierNoteTr: String,
    val supportsAudioAsr: Boolean,
    val chatFallbacks: List<String>,
    val whisperFallbacks: List<String> = emptyList()
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        subtitleTr = "Google AI Studio · Metin, Görsel, Çeviri & Ses Transkripsiyonu",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        consoleUrl = "https://aistudio.google.com/apikey",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Ücretsiz katman mevcut · Anahtarınız hazır",
        supportsAudioAsr = true,
        chatFallbacks = listOf(
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash"
        )
    ),
    GROQ(
        id = "groq",
        displayName = "Groq Cloud",
        subtitleTr = "Ultra Hızlı Türkçe Whisper Altyazı + LLM Analiz",
        baseUrl = "https://api.groq.com/openai/v1",
        consoleUrl = "https://console.groq.com/keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Ücretsiz Whisper + LLM kotası · Anahtarınız hazır",
        supportsAudioAsr = true,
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
        subtitleTr = "NVIDIA Build API · Yüksek Kaliteli Açık Modeller",
        baseUrl = "https://integrate.api.nvidia.com/v1",
        consoleUrl = "https://build.nvidia.com/settings/api-keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Ücretsiz geliştirici kredisi · Anahtarınız hazır",
        supportsAudioAsr = false,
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
        subtitleTr = "Tek Tıkla Hesapla Giriş (OAuth PKCE) · Ücretsiz + Çoklu Model",
        baseUrl = "https://openrouter.ai/api/v1",
        consoleUrl = "https://openrouter.ai/keys",
        authMode = AuthMode.OAUTH_PKCE_AND_KEY,
        freeTierNoteTr = "Hesabınızla tek tıkla bağlanın · :free modeller öncelikli",
        supportsAudioAsr = false,
        chatFallbacks = listOf(
            "meta-llama/llama-3.3-70b-instruct:free",
            "google/gemini-2.0-flash-exp:free",
            "deepseek/deepseek-chat-v3-0324:free"
        )
    ),
    CLAUDE(
        id = "claude",
        displayName = "Claude (Anthropic)",
        subtitleTr = "Anthropic API · Doğal Türkçe Analiz & Çeviri",
        baseUrl = "https://api.anthropic.com/v1",
        consoleUrl = "https://console.anthropic.com/settings/keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Anthropic Console API anahtarı ile doğrudan bağlantı",
        supportsAudioAsr = false,
        chatFallbacks = listOf(
            "claude-sonnet-4-5",
            "claude-haiku-4-5",
            "claude-3-7-sonnet-latest",
            "claude-3-5-haiku-latest"
        )
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI API",
        subtitleTr = "GPT + Whisper API · Analiz, Çeviri & Transkripsiyon",
        baseUrl = "https://api.openai.com/v1",
        consoleUrl = "https://platform.openai.com/api-keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "OpenAI API hesabı (ChatGPT Plus aboneliğinden ayrıdır)",
        supportsAudioAsr = true,
        chatFallbacks = listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini"),
        whisperFallbacks = listOf("whisper-1")
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        subtitleTr = "DeepSeek Chat & Reasoner API",
        baseUrl = "https://api.deepseek.com/v1",
        consoleUrl = "https://platform.deepseek.com/api_keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Düşük maliyetli analiz ve çeviri",
        supportsAudioAsr = false,
        chatFallbacks = listOf("deepseek-chat", "deepseek-reasoner")
    ),
    MOONSHOT(
        id = "moonshot",
        displayName = "Kimi (Moonshot AI)",
        subtitleTr = "Kimi / Moonshot Uzun Bağlam API",
        baseUrl = "https://api.moonshot.ai/v1",
        consoleUrl = "https://platform.moonshot.ai/console/api-keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Uzun video transkriptleri için geniş bağlam penceresi",
        supportsAudioAsr = false,
        chatFallbacks = listOf("kimi-k2-0711-preview", "moonshot-v1-32k", "moonshot-v1-8k")
    ),
    MISTRAL(
        id = "mistral",
        displayName = "Mistral AI",
        subtitleTr = "Mistral Small / Large API",
        baseUrl = "https://api.mistral.ai/v1",
        consoleUrl = "https://console.mistral.ai/api-keys",
        authMode = AuthMode.API_KEY,
        freeTierNoteTr = "Ücretsiz deneysel katman mevcut",
        supportsAudioAsr = false,
        chatFallbacks = listOf("mistral-small-latest", "mistral-large-latest")
    ),
    CUSTOM_SERVER(
        id = "custom_server",
        displayName = "Kendi Sunucun / Ollama / RAVNEX",
        subtitleTr = "OpenAI-uyumlu yerel PC/VPS sunucu veya özel RAVNEX motoru",
        baseUrl = "",
        consoleUrl = "",
        authMode = AuthMode.CUSTOM_ENDPOINT,
        freeTierNoteTr = "Sıfır API ücreti · Kendi bilgisayarınız veya sunucunuz",
        supportsAudioAsr = false,
        chatFallbacks = emptyList()
    );

    companion object {
        val defaultPriority: Map<Task, List<Provider>> = mapOf(
            Task.TRANSCRIPTION to listOf(GROQ, OPENAI, GEMINI),
            Task.CONTENT_ANALYSIS to listOf(GEMINI, GROQ, NVIDIA, CLAUDE, OPENAI, DEEPSEEK, MOONSHOT, OPENROUTER, MISTRAL, CUSTOM_SERVER),
            Task.VISION to listOf(GEMINI, CLAUDE, OPENAI, NVIDIA, OPENROUTER),
            Task.TRANSLATION to listOf(GEMINI, NVIDIA, GROQ, CLAUDE, DEEPSEEK, OPENAI, MOONSHOT, OPENROUTER, MISTRAL, CUSTOM_SERVER)
        )
    }
}

/**
 * Consumer subscription & web accounts that do NOT provide an official third-party OAuth API
 * for consuming consumer plans. NEVER hidden: transparently shown with real reachability/app
 * detection and a safe, ToS-compliant Clipboard + App/Custom-Tab Bridge + JSON Import!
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
        displayName = "Google AI Pro (Gemini Hesabı)",
        webUrl = "https://gemini.google.com/app",
        androidPackages = listOf("com.google.android.apps.bard"),
        statusBadgeTr = "Hesap Köprüsü · Doğrudan Tüketici OAuth Yok",
        honestExplanationTr = "Google, tüketici AI Pro abonelikleri için 3. parti API/OAuth erişimini kapattı. Otomatik işlem için Google AI Studio Gemini API anahtarınızı kullanın; AI Pro aboneliğinizi ise 'Abonelik Köprüsü' ile transkript aktarıp yanıtı geri yükleyerek kullanabilirsiniz."
    ),
    CHATGPT_PLUS(
        id = "chatgpt_plus",
        displayName = "ChatGPT Plus",
        webUrl = "https://chatgpt.com",
        androidPackages = listOf("com.openai.chatgpt"),
        statusBadgeTr = "Hesap Köprüsü · Plus Aboneliği API'dan Ayrıdır",
        honestExplanationTr = "OpenAI, ChatGPT Plus aboneliğini harici uygulamalara API olarak açmaz. 'Abonelik Köprüsü' ile video transkripti tek tıkla kopyalanıp ChatGPT uygulamanızda açılır ve dönen klip planı RAVNEX Clip'e doğrudan içe aktarılır."
    ),
    CLAUDE_WEB(
        id = "claude_web",
        displayName = "Claude Pro / Web",
        webUrl = "https://claude.ai/new",
        androidPackages = listOf("com.anthropic.claude"),
        statusBadgeTr = "Hesap Köprüsü · Web Aboneliği API'dan Ayrıdır",
        honestExplanationTr = "Anthropic, Claude.ai web aboneliğini 3. parti OAuth API olarak sunmaz. Otomatik orkestrasyon için Claude API anahtarı ekleyebilir veya mevcut Claude Pro hesabınızı 'Abonelik Köprüsü' ile ek ücret ödemeden kullanabilirsiniz."
    ),
    GOOGLE_FLOW(
        id = "google_flow",
        displayName = "Google Flow (VideoFX / Labs)",
        webUrl = "https://labs.google/fx/tools/flow",
        androidPackages = emptyList(),
        statusBadgeTr = "Web Stüdyo Köprüsü · Genel API Yok",
        honestExplanationTr = "Google Flow henüz herkese açık bir Android/REST API sunmamaktadır. Buradan doğrudan oturumunuza erişip klip sahne fikirlerini ve B-roll istemlerini tek tıkla Flow'a aktarabilirsiniz."
    )
}

/**
 * Third-party mobile video editors integrated via real Android PackageManager detection
 * and secure FileProvider MP4 + SRT direct handoff (zero fake cloud API claims).
 */
enum class EditorAppIntegration(
    val id: String,
    val displayName: String,
    val packages: List<String>,
    val playStoreUrl: String,
    val descriptionTr: String
) {
    CAPCUT(
        id = "capcut",
        displayName = "CapCut",
        packages = listOf("com.lemon.lvoverseas", "com.lemon.lv"),
        playStoreUrl = "https://play.google.com/store/apps/details?id=com.lemon.lvoverseas",
        descriptionTr = "Üretilen 1080p 9:16 MP4 klibi ve Türkçe SRT altyazıyı tek tıkla doğrudan CapCut'a aktarır."
    ),
    ALIGHT_MOTION(
        id = "alight_motion",
        displayName = "Alight Motion",
        packages = listOf("com.alightcreative.motion"),
        playStoreUrl = "https://play.google.com/store/apps/details?id=com.alightcreative.motion",
        descriptionTr = "Üretilen 1080p 9:16 MP4 klibi hareketli grafik ve ileri efektler için doğrudan Alight Motion'da açar."
    )
}

package com.ravnex.clip.ai

enum class Task { TRANSCRIPTION, CONTENT_ANALYSIS, VISION, TRANSLATION }

/**
 * Provider definitions. Fallback lists are used ONLY when the live /models listing cannot be fetched;
 * the live list is always preferred so retired model names (e.g. HTTP 404) are not hardcoded.
 */
enum class Provider(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val openAiCompatible: Boolean,
    val chatFallbacks: List<String>,
    val whisperFallbacks: List<String> = emptyList()
) {
    GEMINI("gemini", "Gemini (Google AI)", "https://generativelanguage.googleapis.com/v1beta", false,
        listOf("gemini-1.5-flash", "gemini-1.5-pro", "gemini-pro")),
    GROQ("groq", "Groq", "https://api.groq.com/openai/v1", true,
        listOf("llama-3.1-70b-versatile", "llama-3.1-8b-instant", "mixtral-8x7b-32768"),
        listOf("whisper-large-v3", "whisper-large-v3-turbo")),
    OPENAI("openai", "OpenAI", "https://api.openai.com/v1", true,
        listOf("gpt-4o", "gpt-4o-mini", "gpt-3.5-turbo"), listOf("whisper-1")),
    DEEPSEEK("deepseek", "DeepSeek", "https://api.deepseek.com/v1", true,
        listOf("deepseek-chat", "deepseek-reasoner")),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", true, emptyList()),
    NVIDIA("nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1", true, emptyList()),
    MISTRAL("mistral", "Mistral AI", "https://api.mistral.ai/v1", true, listOf("mistral-small-latest")),
    MOONSHOT("moonshot", "Kimi / Moonshot", "https://api.moonshot.ai/v1", true, listOf("moonshot-v1-8k"));

    companion object {
        val priority: Map<Task, List<Provider>> = mapOf(
            Task.TRANSCRIPTION to listOf(GROQ, OPENAI),
            Task.CONTENT_ANALYSIS to listOf(GEMINI, OPENAI, DEEPSEEK, OPENROUTER, GROQ, MISTRAL, MOONSHOT, NVIDIA),
            Task.VISION to listOf(GEMINI, OPENAI, OPENROUTER),
            Task.TRANSLATION to listOf(GEMINI, OPENAI, DEEPSEEK)
        )
    }
}

package com.ravnex.clip.seo

import java.util.Locale

/**
 * V4.9+ Natural Turkish & English Casing Normalizer & Acronym Guard (fixes field bug: "Sadece" -> "SADECE").
 *
 * Guarantees:
 *  - Proper Turkish locale rules (`İ/i`, `I/ı`, `Ç/ç`, `Ğ/ğ`, `Ö/ö`, `Ş/ş`, `Ü/ü`).
 *  - Common Turkish & English dictionary words (like "sadece", "hemen", "şimdi", "only", "just") are NEVER
 *    erroneously turned into ALL-CAPS by OCR glossaries, SEO generators, or cover headline defaults.
 *  - Genuine technical acronyms (VPN, FPS, AI, GPU, 4K, OBS, RAVNEX) and mixed-case brand names (YouTube, ChatGPT,
 *    Valorant, POCO) retain their canonical casing.
 */
object TurkishCasing {

    val TR_LOCALE: Locale = Locale.forLanguageTag("tr-TR")

    /** Common Turkish & English non-acronym words that frequently appear in ALL-CAPS on title cards/banners. */
    val COMMON_NON_ACRONYM_WORDS: Set<String> = setOf(
        // Turkish common adverbs, conjunctions, adjectives, pronouns, verbs & emphasis words
        "sadece", "hemen", "şimdi", "simdi", "burada", "orada", "neden", "nasıl", "nasil", "asla",
        "artık", "artik", "daha", "çok", "cok", "her", "tüm", "tum", "bütün", "butun", "evet",
        "hayır", "hayir", "bakın", "bakin", "dinle", "dur", "durun", "gerçek", "gercek", "büyük",
        "buyuk", "küçük", "kucuk", "yeni", "son", "ilk", "tek", "ama", "fakat", "ancak", "çünkü",
        "cunku", "eğer", "eger", "öyle", "oyle", "böyle", "boyle", "şöyle", "soyle", "işte", "iste",
        "yani", "zaten", "belki", "kesin", "dikkat", "önemli", "onemli", "harika", "güzel", "guzel",
        "süper", "super", "tamam", "merhaba", "selam", "bir", "iki", "üç", "dört", "beş", "ve",
        "ile", "için", "icin", "gibi", "kadar", "olan", "oldu", "olur", "olmaz", "var", "yok",
        "ben", "sen", "biz", "siz", "onlar", "bunu", "şunu", "buna", "şuna", "hiç", "hic", "hep",
        "en", "ne", "kim", "nerede", "hangi", "kaç", "kac", "neler", "bölüm", "bolum", "kısa",
        "kisa", "uzun", "izle", "abone", "beğen", "begen", "yorum", "paylaş", "paylas", "sakın",
        "sakin", "hata", "sır", "sir", "fark", "kural", "anlat", "göster", "goster", "bak", "gel",
        "git", "yap", "yapma", "bilgi", "özet", "ozet", "detay", "sonuç", "sonuc", "başla", "basla",
        "bitir", "devam", "önce", "once", "sonra", "bugün", "bugun", "yarın", "yarin", "dün", "dun",
        // English common emphasis / clickbait banner words
        "only", "just", "never", "always", "now", "here", "there", "why", "how", "stop", "wait",
        "watch", "best", "worst", "new", "free", "real", "fake", "very", "more", "most", "all",
        "this", "that", "what", "when", "where", "who", "yes", "no", "not", "the", "and", "for",
        "with", "from", "part", "clip", "video", "live", "shorts", "reels", "look", "listen",
        "secret", "truth", "huge", "crazy", "insane", "top", "big", "end", "start", "win", "lose"
    )

    /** Genuine uppercase acronyms/abbreviations preserved cleanly across Turkish & English text. */
    val VERIFIED_ACRONYMS: Set<String> = setOf(
        "AI", "API", "ASR", "CPU", "GPU", "RAM", "ROM", "SSD", "HDD", "USB", "HDMI", "HDR", "SDR",
        "FPS", "VPN", "DNS", "HTTP", "HTTPS", "SSH", "URL", "URI", "IP", "TCP", "UDP", "SQL",
        "UI", "UX", "OCR", "SEO", "RGB", "RPG", "MMO", "NPC", "HUD", "PVP", "PVE", "KDA", "MVP",
        "MP4", "MKV", "MOV", "SRT", "VTT", "JPG", "JPEG", "PNG", "PDF", "ZIP", "JSON", "XML",
        "TV", "PC", "OS", "IOS", "SDK", "NDK", "APK", "AAB", "OBS", "PRO", "MAX", "VIP", "FAQ",
        "CTA", "ROI", "RPM", "RPD", "TPM", "LLM", "NLP", "TTS", "STT", "VAD", "ONNX", "ML",
        "2K", "4K", "8K", "3D", "2D", "5G", "6G", "PS4", "PS5", "CS2", "GTA", "LOL", "PUBG",
        "RAVNEX", "POCO", "USA", "UK", "EU", "TR", "TL", "USD", "EUR", "NASA", "NATO", "UEFA", "FIFA"
    )

    /** Canonical casing for well-known mixed-case brands/products. */
    private val CANONICAL_BRANDS: Map<String, String> = mapOf(
        "youtube" to "YouTube",
        "instagram" to "Instagram",
        "tiktok" to "TikTok",
        "facebook" to "Facebook",
        "whatsapp" to "WhatsApp",
        "chatgpt" to "ChatGPT",
        "openai" to "OpenAI",
        "gemini" to "Gemini",
        "claude" to "Claude",
        "groq" to "Groq",
        "nvidia" to "NVIDIA",
        "openrouter" to "OpenRouter",
        "android" to "Android",
        "iphone" to "iPhone",
        "ipad" to "iPad",
        "macos" to "macOS",
        "github" to "GitHub",
        "valorant" to "Valorant",
        "minecraft" to "Minecraft",
        "fortnite" to "Fortnite",
        "discord" to "Discord",
        "spotify" to "Spotify",
        "capcut" to "CapCut",
        "canva" to "Canva",
        "photoshop" to "Photoshop",
        "premiere" to "Premiere",
        "ravnex" to "RAVNEX",
        "tor" to "Tor",
        "poco" to "POCO",
        "xiaomi" to "Xiaomi"
    )

    fun isCommonDictionaryWord(word: String): Boolean {
        val clean = word.trim().trim('.', ',', '!', '?', ':', ';', '"', '\'', '’', '(', ')', '[', ']')
        if (clean.isEmpty()) return false
        return clean.lowercase(TR_LOCALE) in COMMON_NON_ACRONYM_WORDS ||
            clean.lowercase(Locale.US) in COMMON_NON_ACRONYM_WORDS
    }

    /** True ONLY when an all-caps token is a legitimate acronym/brand/code (NEVER "SADECE" or "HEMEN"!). */
    fun isLegitimateAllCapsToken(token: String): Boolean {
        val clean = token.trim().trim('.', ',', '!', '?', ':', ';', '"', '\'', '’', '(', ')', '[', ']')
        if (clean.length < 2) return false
        if (isCommonDictionaryWord(clean)) return false
        val upperEn = clean.uppercase(Locale.US)
        val upperTr = clean.uppercase(TR_LOCALE)
        if (upperEn in VERIFIED_ACRONYMS || upperTr in VERIFIED_ACRONYMS) return true
        // Tokens with digits + uppercase letters (e.g. PS5, CS2, H265, V4, RTX4090) are genuine technical codes
        if (clean.any { it.isDigit() } && clean.any { it.isLetter() } && clean.length <= 10) return true
        // Very short 2-3 letter non-dictionary consonant-heavy acronyms (e.g. "KFC", "TRT", "BBC", "BMW")
        val lettersOnly = clean.filter { it.isLetter() }
        if (lettersOnly.length in 2..3 && lettersOnly.all { it.isUpperCase() } && !isCommonDictionaryWord(lettersOnly)) {
            val vowels = setOf('A', 'E', 'I', 'İ', 'O', 'Ö', 'U', 'Ü')
            val vowelCount = lettersOnly.count { it in vowels }
            if (vowelCount == 0) return true
        }
        return false
    }

    /**
     * Normalizes accidental ALL-CAPS shouting in Turkish/English titles, subtitles, or cover headlines
     * into clean natural sentence casing while preserving verified acronyms and proper brands.
     * Example: `"SADECE bu ayarı değiştirin"` -> `"Sadece bu ayarı değiştirin"`,
     *          `"SADECE İKİ DAKİKADA VPN KURULUMU"` -> `"Sadece iki dakikada VPN kurulumu"`.
     */
    fun normalizeNaturalSentenceCase(
        raw: String,
        locale: Locale = TR_LOCALE,
        capitalizeFirst: Boolean = true
    ): String {
        val trimmed = raw.replace(Regex("\\s+"), " ").trim()
        if (trimmed.isEmpty()) return ""
        val tokens = trimmed.split(' ')
        val out = tokens.mapIndexed { idx, tok ->
            normalizeToken(tok, isSentenceStart = capitalizeFirst && (idx == 0 || endsSentence(tokens[idx - 1])), locale = locale)
        }
        return out.joinToString(" ")
    }

    /**
     * Fixes isolated stray ALL-CAPS common words (e.g. `"Bu SADECE bir test"` -> `"Bu sadece bir test"`)
     * while leaving intentional mixed-case text & verified acronyms untouched!
     */
    fun fixStrayAllCapsCommonWords(raw: String, locale: Locale = TR_LOCALE): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val tokens = trimmed.split(' ')
        var anyChanged = false
        val out = tokens.mapIndexed { idx, tok ->
            val core = tok.trim('.', ',', '!', '?', ':', ';', '"', '\'', '’', '(', ')', '[', ']')
            val letters = core.filter { it.isLetter() }
            val isAllUpper = letters.length >= 2 && letters.all { it.isUpperCase() }
            if (isAllUpper && isCommonDictionaryWord(core)) {
                anyChanged = true
                val sentenceStart = idx == 0 || endsSentence(tokens[idx - 1])
                normalizeToken(tok, isSentenceStart = sentenceStart, locale = locale)
            } else {
                tok
            }
        }
        return if (anyChanged) out.joinToString(" ") else raw
    }

    /**
     * Produces a crisp, natural-cased cover headline (2–4 words) WITHOUT forcing ALL-CAPS.
     * Uppercase is applied ONLY when the user explicitly selects uppercase cover visual styling!
     */
    fun formatCoverHeadline(
        raw: String,
        locale: Locale = TR_LOCALE,
        forceUppercaseVisualStyle: Boolean = false,
        maxChars: Int = 36
    ): String {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return ""
        val natural = normalizeNaturalSentenceCase(cleaned, locale = locale, capitalizeFirst = true)
        val result = if (forceUppercaseVisualStyle) natural.uppercase(locale) else natural
        return result.take(maxChars).trim()
    }

    private fun endsSentence(prevToken: String): Boolean {
        val last = prevToken.trimEnd('"', '\'', '’', ')', ']').lastOrNull() ?: return false
        return last == '.' || last == '!' || last == '?' || last == '…'
    }

    private fun normalizeToken(token: String, isSentenceStart: Boolean, locale: Locale): String {
        if (token.isBlank()) return token
        // Preserve hashtags and @handles cleanly
        if (token.startsWith("#") || token.startsWith("@")) return token

        // Split leading/trailing punctuation so we preserve it verbatim
        val leadLen = token.indexOfFirst { it.isLetterOrDigit() }.let { if (it < 0) return token else it }
        val trailStart = token.indexOfLast { it.isLetterOrDigit() } + 1
        val lead = token.substring(0, leadLen)
        val core = token.substring(leadLen, trailStart)
        val trail = token.substring(trailStart)

        // Handle Turkish apostrophe suffix (e.g. "TOR'DA" -> "Tor'da", "SADECE'DEN" -> "sadece'den")
        val apoIdx = core.indexOfFirst { it == '\'' || it == '’' }
        if (apoIdx in 1 until core.lastIndex) {
            val stem = core.substring(0, apoIdx)
            val apo = core[apoIdx]
            val suffix = core.substring(apoIdx + 1)
            val normStem = normalizeCoreWord(stem, isSentenceStart, locale)
            val normSuffix = suffix.lowercase(locale)
            return "$lead$normStem$apo$normSuffix$trail"
        }
        return "$lead${normalizeCoreWord(core, isSentenceStart, locale)}$trail"
    }

    private fun normalizeCoreWord(core: String, isSentenceStart: Boolean, locale: Locale): String {
        val lower = core.lowercase(locale)
        CANONICAL_BRANDS[lower]?.let { return it }
        if (isLegitimateAllCapsToken(core)) {
            return core.uppercase(if (locale.language == "tr") TR_LOCALE else Locale.US)
        }
        val letters = core.filter { it.isLetter() }
        val isAllUpper = letters.length >= 2 && letters.all { it.isUpperCase() }
        if (isAllUpper) {
            return if (isSentenceStart) capitalizeFirst(lower, locale) else lower
        }
        // Preserve intentional camelCase / TitleCase proper nouns (e.g. "YouTube", "İstanbul")
        if (isSentenceStart && core.firstOrNull()?.isLowerCase() == true) {
            return capitalizeFirst(core, locale)
        }
        return core
    }

    fun capitalizeFirst(word: String, locale: Locale = TR_LOCALE): String {
        if (word.isEmpty()) return word
        val first = word.substring(0, 1).uppercase(locale)
        return first + word.substring(1)
    }
}

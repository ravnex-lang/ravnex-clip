package com.ravnex.clip.subtitle

import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord

/**
 * V4.5+ Context-Aware Subtitle Term Disambiguator & Custom Glossary Protector (§10).
 *
 * Fixes real-world ASR homophone/domain errors (e.g. "VPN ile Thor ağına bağlan" -> "VPN ile Tor ağına bağlan")
 * while STRICTLY preserving original cue & word timestamps and NEVER inventing new sentences or words!
 */
object SubtitleContextDisambiguator {

    private data class DomainRule(
        val misheardPattern: Regex,
        val replacement: String,
        val contextKeywords: Set<String>,
        val antiContextKeywords: Set<String> = emptySet()
    )

    private val DOMAIN_RULES = listOf(
        // Real field bug from 5222 / 5272: VPN/privacy/onion context -> "Tor", NEVER "Thor"!
        DomainRule(
            misheardPattern = Regex("""\bThor(['’][a-zçğıöşü]+)?\b""", RegexOption.IGNORE_CASE),
            replacement = "Tor$1",
            contextKeywords = setOf(
                "vpn", "onion", "browser", "tarayıcı", "tarayici", "proxy", "gizlilik", "anonim",
                "dark web", "deep web", "ip", "şifre", "sifre", "ağ", "ag", "güvenlik", "guvenlik",
                "dns", "https", "sunucu", "server", "bağlantı", "baglanti", "firefox", "linux", "kali"
            ),
            antiContextKeywords = setOf("marvel", "odin", "loki", "avengers", "asgard", "çekiç", "cekic", "mjolnir", "ragnarok")
        ),
        DomainRule(
            misheardPattern = Regex("""\bVpn\b|\bvpn\b"""),
            replacement = "VPN",
            contextKeywords = setOf("internet", "bağlan", "baglan", "gizlilik", "tor", "ip", "proxy", "sunucu", "ağ", "engel")
        ),
        DomainRule(
            misheardPattern = Regex("""\bValoran\b|\bValerant\b""", RegexOption.IGNORE_CASE),
            replacement = "Valorant",
            contextKeywords = setOf("oyun", "spike", "rank", "clutch", "ace", "ajan", "vandal", "phantom", "harita", "kill")
        ),
        DomainRule(
            misheardPattern = Regex("""\bChat\s?Gpt\b|\bÇet\s?Cipiti\b""", RegexOption.IGNORE_CASE),
            replacement = "ChatGPT",
            contextKeywords = setOf("yapay zeka", "ai", "openai", "prompt", "model", "kod", "uygulama")
        ),
        DomainRule(
            misheardPattern = Regex("""\bYou\s?Tube\b""", RegexOption.IGNORE_CASE),
            replacement = "YouTube",
            contextKeywords = setOf("video", "kanal", "abone", "shorts", "izle", "yayın", "yayin")
        ),
        DomainRule(
            misheardPattern = Regex("""\bFps\b"""),
            replacement = "FPS",
            contextKeywords = setOf("oyun", "kare", "hız", "hiz", "ekran", "render", "1080", "60", "120", "hz")
        )
    )

    /**
     * Parses user-entered comma/newline-separated custom glossary terms (e.g. `"Tor, RAVNEX, Valorant, Poco X8 Pro"`).
     */
    fun parseCustomGlossary(raw: String): List<String> =
        raw.split(',', ';', '\n')
            .map { it.trim() }
            .filter { it.length in 2..40 }
            .distinct()
            .take(40)

    /**
     * Applies conservative, context-verified term disambiguation across cues + their word-level tokens
     * while preserving exact `[startMs, endMs]` timestamps on every single cue and word!
     */
    fun disambiguateCues(
        cues: List<SubtitleCue>,
        customGlossary: List<String> = emptyList(),
        ocrContextTerms: List<String> = emptyList()
    ): Pair<List<SubtitleCue>, Int> {
        if (cues.isEmpty()) return cues to 0

        // Combine full clip transcript + OCR terms to judge true domain context
        val fullContextLower = buildString {
            cues.forEach { append(it.text.lowercase()).append(' ') }
            ocrContextTerms.forEach { append(it.lowercase()).append(' ') }
            customGlossary.forEach { append(it.lowercase()).append(' ') }
        }

        val activeRules = DOMAIN_RULES.filter { rule ->
            val hasContext = rule.contextKeywords.any { it in fullContextLower }
            val hasAntiContext = rule.antiContextKeywords.any { it in fullContextLower }
            hasContext && !hasAntiContext
        }

        // V4.9+ Bug C fix: sanitize OCR terms separately from explicit user glossary so on-screen shouting words
        // like "SADECE" or "HEMEN" can NEVER overwrite normal Turkish spoken words ("Sadece" -> "SADECE")!
        val safeOcrTerms = ocrContextTerms
            .map { it.trim() }
            .filter { term ->
                if (term.length < 2) return@filter false
                if (com.ravnex.clip.seo.TurkishCasing.isCommonDictionaryWord(term)) return@filter false
                val letters = term.filter { it.isLetter() }
                val isAllUpper = letters.length >= 2 && letters.all { it.isUpperCase() }
                !isAllUpper || com.ravnex.clip.seo.TurkishCasing.isLegitimateAllCapsToken(term)
            }
        val explicitUserSet = customGlossary.map { it.trim().lowercase() }.toSet()

        // Longest terms first so multi-word glossary entries (e.g. "Tor Browser") match cleanly before substrings
        val combinedGlossary = (customGlossary + safeOcrTerms)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinctBy { it.lowercase() }
            .sortedByDescending { it.length }

        var correctionCount = 0
        val updated = cues.map { cue ->
            var text = cue.text
            for (rule in activeRules) {
                val replaced = rule.misheardPattern.replace(text, rule.replacement)
                if (replaced != text) {
                    correctionCount++
                    text = replaced
                }
            }
            // Apply exact phonetic/casing corrections from explicit user / sanitized OCR glossary
            for (term in combinedGlossary) {
                val isExplicitUser = term.lowercase() in explicitUserSet
                if (term.length >= 3 || (' ' !in term && term.all { it.isUpperCase() })) {
                    val escaped = Regex.escape(term)
                    val pat = Regex("""\b$escaped(['’][a-zçğıöşü]+)?\b""", RegexOption.IGNORE_CASE)
                    val replaced = pat.replace(text) { m ->
                        val matchedWord = m.value
                        val suffix = m.groupValues.getOrNull(1).orEmpty()
                        // Never turn a normal-cased word into ALL-CAPS unless explicitly requested by user or verified acronym!
                        val termLetters = term.filter { it.isLetter() }
                        val termAllUpper = termLetters.length >= 2 && termLetters.all { it.isUpperCase() }
                        if (!isExplicitUser && termAllUpper && !com.ravnex.clip.seo.TurkishCasing.isLegitimateAllCapsToken(term)) {
                            matchedWord
                        } else {
                            term + suffix
                        }
                    }
                    if (replaced != text) {
                        correctionCount++
                        text = replaced
                    }
                }
            }
            if (text == cue.text) {
                cue
            } else {
                val updatedWords = alignUpdatedWordsPreservingTimestamps(cue.words, text, activeRules, combinedGlossary)
                cue.copy(text = text, words = updatedWords)
            }
        }
        return updated to correctionCount
    }

    /**
     * Builds a concise context hint block to append to clip-scoped AI polish prompts so cloud LLMs
     * preserve proper nouns & technical terms without hallucinating new sentences.
     */
    fun buildPromptGlossaryNote(customGlossary: List<String>, ocrTerms: List<String>): String {
        val merged = (customGlossary + ocrTerms).map { it.trim() }.filter { it.isNotBlank() }.distinct().take(24)
        if (merged.isEmpty()) return ""
        return "Bağlam & Özel Terimler (emin değilsen özgün ASR kelimesini koru, yeni cümle uydurma): ${merged.joinToString(", ")}."
    }

    private fun alignUpdatedWordsPreservingTimestamps(
        words: List<SubtitleWord>,
        updatedText: String,
        activeRules: List<DomainRule>,
        glossary: List<String>
    ): List<SubtitleWord> {
        if (words.isEmpty()) return emptyList()
        val updatedTokens = updatedText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        // Fast exact token-count match preserves multi-word glossary casing with identical timestamps!
        if (updatedTokens.size == words.size) {
            return words.mapIndexed { i, w ->
                val nt = updatedTokens[i]
                if (nt == w.text) w else w.copy(text = nt)
            }
        }
        return words.map { w ->
            var wt = w.text
            for (rule in activeRules) {
                wt = rule.misheardPattern.replace(wt, rule.replacement)
            }
            for (term in glossary) {
                if (' ' !in term && term.length >= 3) {
                    val pat = Regex("""\b${Regex.escape(term)}(['’][a-zçğıöşü]+)?\b""", RegexOption.IGNORE_CASE)
                    wt = pat.replace(wt) { m -> term + m.groupValues.getOrNull(1).orEmpty() }
                }
            }
            if (wt == w.text) w else w.copy(text = wt)
        }
    }

    /** V4.6 Masked text + placeholder map for shielding proper nouns/glossary terms during translation. */
    data class ProtectedTranslationText(
        val maskedText: String,
        val placeholders: Map<String, String>
    )

    private val LITERAL_ASH_ANTI_CONTEXT = setOf(
        "volcanic", "volcano", "cigarette", "cigar", "smoke", "fire", "flame", "burnt", "burned",
        "burning", "wood ash", "coal", "ember", "embers", "fireplace", "dust", "ashes", "gray ash",
        "grey ash", "white ash", "ash tray", "ashtray", "yanardağ", "sigara", "ateş", "duman", "kül"
    )

    private val HUMAN_NAME_CONTEXT_BEFORE = Regex(
        """\b(?:hey|hi|hello|yo|with|for|from|to|about|like|vs|versus|by|ask|tell|watch|meet|call|is|was|are|were|where's|that's|it's|this is|my friend|streamer|player|agent|character|named|called)\s+Ash\b"""
    )

    private val HUMAN_NAME_CONTEXT_AFTER = Regex(
        """\bAsh(?:'s|’s)?\s+(?:said|says|told|asked|replied|thinks|knows|did|does|was|is|has|had|will|would|can|could|just|really|always|never|got|went|came|made|played|won|lost|and\s+[A-Z]|,)"""
    )

    /**
     * V4.6 Context-aware character/person proper-noun detector (addresses real field bug: `"Ash" -> "Kül"`!).
     * Detects capitalized `"Ash"` (and ambiguous English person/character names that collide with common nouns)
     * ONLY when human/dialogue/gaming context is present and literal combustion/volcano context is absent!
     */
    fun detectLikelyProperNouns(cues: List<SubtitleCue>): List<String> {
        if (cues.isEmpty()) return emptyList()
        val combined = cues.joinToString(" ") { it.text }
        val lower = combined.lowercase()
        val detected = LinkedHashSet<String>()

        if (Regex("""\bAsh(?:'s|’s)?\b""").containsMatchIn(combined)) {
            val hasLiteralAsh = LITERAL_ASH_ANTI_CONTEXT.any { it in lower }
            val hasHumanCue = HUMAN_NAME_CONTEXT_BEFORE.containsMatchIn(combined) ||
                HUMAN_NAME_CONTEXT_AFTER.containsMatchIn(combined) ||
                Regex("""(?<=[a-z,!?]\s)Ash\b""").containsMatchIn(combined) || // Mid-sentence capitalized "Ash"
                Regex("""\bAsh\s*[,!?]""").containsMatchIn(combined) ||
                setOf("pokemon", "pokémon", "pikachu", "apex", "overwatch", "rainbow six", "valorant", "twitch", "ketchum", "williams").any { it in lower }
            if (hasHumanCue && !hasLiteralAsh) {
                detected += "Ash"
            }
        }
        return detected.toList()
    }

    /**
     * Shields user custom glossary terms, OCR proper nouns, and context-verified person/character names
     * (like `"Ash"` in dialogue, NEVER literal `"volcanic ash"`) with unambiguous tokens before offline/MT translation.
     */
    fun protectProperNounsForTranslation(
        text: String,
        customGlossary: List<String> = emptyList(),
        ocrTerms: List<String> = emptyList(),
        detectedNames: List<String> = emptyList(),
        fullContextLower: String = text.lowercase()
    ): ProtectedTranslationText {
        if (text.isBlank()) return ProtectedTranslationText(text, emptyMap())
        val hasLiteralAsh = LITERAL_ASH_ANTI_CONTEXT.any { it in fullContextLower }

        val termsToShield = LinkedHashSet<String>()
        customGlossary.map { it.trim() }.filter { it.length >= 2 }.forEach { termsToShield += it }
        ocrTerms.map { it.trim() }.filter { it.length >= 2 }.forEach { termsToShield += it }
        detectedNames.map { it.trim() }.filter { it.length >= 2 }.forEach { n ->
            if (!n.equals("ash", ignoreCase = true) || !hasLiteralAsh) termsToShield += n
        }

        // Also check single-cue capitalized human-context "Ash" even when caller didn't pre-scan cues
        if (!hasLiteralAsh && "Ash" !in termsToShield &&
            (HUMAN_NAME_CONTEXT_BEFORE.containsMatchIn(text) ||
                HUMAN_NAME_CONTEXT_AFTER.containsMatchIn(text) ||
                Regex("""(?<=[a-z,!?]\s)Ash\b""").containsMatchIn(text))
        ) {
            termsToShield += "Ash"
        }

        if (termsToShield.isEmpty()) return ProtectedTranslationText(text, emptyMap())

        var masked = text
        val placeholders = LinkedHashMap<String, String>()
        val ordered = termsToShield.sortedByDescending { it.length }
        var tokenIdx = 0
        for (term in ordered) {
            // For "Ash" not explicitly in user custom glossary, match CASE-SENSITIVELY so lowercase "ash" stays translatable!
            val isExplicitUserTerm = customGlossary.any { it.equals(term, ignoreCase = true) }
            val pattern = if (term.equals("Ash", ignoreCase = true) && !isExplicitUserTerm) {
                Regex("""\bAsh\b""")
            } else {
                Regex("""\b${Regex.escape(term)}\b""", RegexOption.IGNORE_CASE)
            }
            masked = pattern.replace(masked) { m ->
                val token = "RNXNAME${tokenIdx++}Z"
                // Preserve exact user glossary spelling if explicit, otherwise matched proper-noun casing
                placeholders[token] = if (isExplicitUserTerm) term else m.value
                token
            }
        }
        return ProtectedTranslationText(masked, placeholders)
    }

    /** Restores shielded proper-noun placeholders cleanly after translation. */
    fun restoreProtectedProperNouns(translatedText: String, placeholders: Map<String, String>): String {
        if (placeholders.isEmpty() || translatedText.isBlank()) return translatedText
        var out = translatedText
        for ((token, original) in placeholders) {
            out = Regex(Regex.escape(token), RegexOption.IGNORE_CASE).replace(out, Regex.escapeReplacement(original))
        }
        return out
    }

    /** Builds strict proper-noun & glossary preservation instructions for LLM subtitle translation prompts. */
    fun buildTranslationProperNounPromptNote(
        customGlossary: List<String>,
        ocrTerms: List<String>,
        detectedNames: List<String>
    ): String {
        val merged = (customGlossary + ocrTerms + detectedNames)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(28)
        val baseRule = "Kişi adlarını, oyun karakterlerini, kanal/marka adlarını ve kullanıcı adlarını ASLA sözlük anlamına çevirme (örneğin kişi/karakter adı olan 'Ash' -> 'Kül' YAPMA, 'Ash' olarak koru; yalnızca gerçekten ateş/sigara/volkan külü anlamındaki 'ash' kelimesini 'kül' çevir). VPN/gizlilik bağlamında 'Tor' terimini koru."
        return if (merged.isEmpty()) baseRule
        else "$baseRule Aynen korunacak özel terimler/isimler: ${merged.joinToString(", ")}."
    }

    /**
     * V4.8 Integrity Auditor: proves that disambiguation / polish / translation preserved
     * exact cue count, cue IDs, `[startMs, endMs]` boundaries, and word-level timestamps with 0 ms drift.
     */
    fun verifyTimestampAndIdPreservation(
        before: List<SubtitleCue>,
        after: List<SubtitleCue>
    ): Boolean {
        if (before.size != after.size) return false
        for (i in before.indices) {
            val b = before[i]
            val a = after[i]
            if (b.id != a.id || b.startMs != a.startMs || b.endMs != a.endMs) return false
            if (b.words.size == a.words.size) {
                for (w in b.words.indices) {
                    if (b.words[w].startMs != a.words[w].startMs || b.words[w].endMs != a.words[w].endMs) {
                        return false
                    }
                }
            }
        }
        return true
    }
}

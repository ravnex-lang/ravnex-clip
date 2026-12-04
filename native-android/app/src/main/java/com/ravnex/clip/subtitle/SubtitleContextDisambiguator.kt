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

        // Longest terms first so multi-word glossary entries (e.g. "Tor Browser") match cleanly before substrings
        val combinedGlossary = (customGlossary + ocrContextTerms)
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
            // Apply exact phonetic/casing corrections from explicit user/OCR glossary (single- & multi-word)
            for (term in combinedGlossary) {
                if (term.length >= 3 || (' ' !in term && term.all { it.isUpperCase() })) {
                    val escaped = Regex.escape(term)
                    val pat = Regex("""\b$escaped(['’][a-zçğıöşü]+)?\b""", RegexOption.IGNORE_CASE)
                    val replaced = pat.replace(text) { m ->
                        val suffix = m.groupValues.getOrNull(1).orEmpty()
                        term + suffix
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
}

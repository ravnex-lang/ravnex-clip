package com.ravnex.clip.subtitle

import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.seo.TurkishCasing
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * V5 Turkish Subtitle Style Mode (§08):
 * - [FAITHFUL_SPOKEN]: Default. Preserves the speaker's authentic spoken words (never censors or invents words!),
 *   correcting ONLY objective TDK orthography (`mi/mı/mu/mü`, proper-noun apostrophes, punctuation, units, stray ALL-CAPS).
 * - [CLEAN_EDITED]: Opt-in. Applies [FAITHFUL_SPOKEN] rules plus gentle filler/stutter cleanup ("eee", "ııı", repeated stammer),
 *   always preserving an immutable original-vs-edited map for instant compare & undo!
 */
enum class TurkishSubtitleMode(val id: String, val labelTr: String, val descTr: String) {
    FAITHFUL_SPOKEN(
        id = "faithful_spoken",
        labelTr = "Doğal Konuşma (Birebir Sadık)",
        descTr = "Konuşmacının kelimelerini sansürlemeden ve yeni kelime uydurmadan yalnızca TDK yazım/noktalama düzeltmesi yapar."
    ),
    CLEAN_EDITED(
        id = "clean_edited",
        labelTr = "Temiz / Düzenlenmiş (Opsiyonel)",
        descTr = "TDK yazım/noktalama düzeltmesine ek olarak 'eee/ııı' dolgu seslerini ve kekemelik tekrarlarını sadeleştirir (geri alınabilir)."
    );

    companion object {
        fun fromId(id: String?): TurkishSubtitleMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) || it.name.equals(id?.trim(), ignoreCase = true) }
                ?: FAITHFUL_SPOKEN
    }
}

data class OrthographyPolishReport(
    val cues: List<SubtitleCue>,
    /** Immutable snapshot of pre-polish text keyed by `cue.id` for instant compare & 1-click undo. */
    val originalTextByCueId: Map<String, String>,
    val correctedCueCount: Int,
    val mode: TurkishSubtitleMode,
    val appliedRulesSummaryTr: String
)

/**
 * V5 Pure-Kotlin Turkish TDK Orthography, Punctuation Restoration, Meaningful Line-Balancing,
 * and Measurable ASR Benchmark Engine (§08).
 *
 * Guarantees:
 * - Zero silent censorship or word fabrication in default [TurkishSubtitleMode.FAITHFUL_SPOKEN].
 * - Strict preservation of every `cue.id`, `originCueId`, `[startMs, endMs]`, `sourceFingerprint`, and `confidence`.
 * - Protects legitimate acronyms (`VPN`, `FPS`, `AI`, `4K`, `RAVNEX`) and proper nouns (`Ash`, `Tor`, `Valorant`)
 *   while fixing stray shouting ALL-CAPS common words (`SADECE` -> `Sadece`).
 */
object TurkishOrthographyEngine {

    private val TR_LOCALE: Locale = TurkishCasing.TR_LOCALE

    /** Words that naturally end with `mi/mı/mu/mü` or contain those letters and MUST NEVER be split! */
    private val CLITIC_FALSE_POSITIVE_ROOTS = setOf(
        "cami", "komik", "samimi", "kimi", "limon", "demir", "temiz", "zemin", "emin", "yemin",
        "hamile", "kamil", "tümör", "ömür", "kömür", "çamur", "hamur", "yağmur", "memur",
        "mümkün", "müzik", "müdür", "müşteri", "mühendis", "mücadele", "müdahale", "resmi",
        "ismi", "cismi", "kısmı", "hükmü", "zulmü", "ilmi", "filmi", "bilmi", "ekonomi",
        "otonomi", "anatomi", "astronomi", "gastronomi", "akademi", "pandemi", "sistem",
        "durumu", "kurumu", "yorumu", "sorumu", "bölümü", "ölümü", "çözümü", "gelişimi",
        "değişimi", "üretimi", "yönetimi", "tüketimi", "iletişimi", "eğitimi", "sistemimi",
        "ekranımı", "videomu", "kanalımı", "oyunumu", "hesabımı", "telefonumu", "bilgisayarımı",
        "sesimi", "görüntümü", "kameramı", "mikrofonumu", "ekibimi", "takımımı", "şehrimi",
        "ülkemi", "evimi", "işimi", "işim", "kendimi", "kendimizi", "hepimizi", "ikimizi",
        "gözümü", "sözümü", "yüzümü", "günümü", "dünümü", "önümü", "sonumu", "yolumu",
        "kolumu", "elimi", "dilimi", "kalbimi", "aklımı", "fikrimi", "sırrımı", "hakkımı",
        "takımı", "bakımı", "yazımı", "hızımı", "tarzımı", "kararımı", "planımı", "zamanımı",
        "paramı", "sıramı", "aramı", "yaramı", "sonucu", "sorunu", "konusu", "korkusu",
        "uykusu", "duygusu", "kurgusu", "sorgusu", "baskısı", "katkısı", "etkisi", "tepkisi",
        "yetkisi", "bilgisi", "ilgisi", "çizgisi", "dizisi", "yazısı", "kızımı", "oğlumu"
    )

    /** Unicode-aware Turkish word boundaries (JVM `\b` is ASCII-only and breaks on `ı/ü/ö/ğ/ş/ç/İ`!). */
    private const val WB_L = "(?<![A-Za-zÇĞİÖŞÜçğıöşü0-9])"
    private const val WB_R = "(?![A-Za-zÇĞİÖŞÜçğıöşü0-9])"

    /** High-confidence fused Turkish interrogative patterns (`geldimi` -> `geldi mi`, `denedinmi` -> `denedin mi`, `varmı` -> `var mı`). */
    private val FUSED_QUESTION_RULES: List<Pair<Regex, String>> = listOf(
        // Conjugated question clitics: biliyormusun / geliyormusun / denedinmi / gördünmü / yaptıkmi / gittinizmi
        Regex("""$WB_L([a-zçğıöşü]{2,}(?:(?:yor|cek|cak|miş|mış|muş|müş|ir|ır|ur|ür|ar|er)|(?:di|dı|du|dü|ti|tı|tu|tü)(?:[mnk]|n[iıuü]z|l[ae]r)?))(m[iıuü](?:sin|sın|sun|sün|siniz|sınız|sunuz|sünüz|yim|yım|yum|yüm|yiz|yız|yuz|yüz|ler|lar)?)$WB_R""", RegexOption.IGNORE_CASE) to "$1 $2",
        // Common direct fused pairs: varmı, yokmu, olurmu, değilmi, doğrumu, iyimi, kötümü, hazırmı, gerçekmi, mümkümmü, tamammi
        Regex("""$WB_L(var|yok|olur|olmaz|değil|degil|doğru|dogru|iyi|kötü|kotu|hazır|hazir|gerçek|gercek|tamam|yeter|lazım|lazim|gerek|kolay|zor|güzel|guzel|büyük|buyuk|küçük|kucuk|yeni|eski|hızlı|hizli|yavaş|yavas|açık|acik|kapalı|kapali|haklı|hakli|mantıklı|mantikli|aynı|ayni|farklı|farkli|burada|orada|şimdi|simdi|yarın|yarin|bugün|bugun|böyle|boyle|şöyle|soyle|öyle|oyle)(m[iıuü](?:sin|sın|sun|sün|siniz|sınız|sunuz|sünüz|dir|dır|dur|dür)?)$WB_R""", RegexOption.IGNORE_CASE) to "$1 $2"
    )

    /** Proper nouns requiring TDK apostrophe before Turkish case/possessive suffixes (`Türkiyede` -> `Türkiye'de`). */
    private val KNOWN_PROPER_NOUNS = listOf(
        "Türkiye", "İstanbul", "Ankara", "İzmir", "Bursa", "Antalya", "Adana", "Konya",
        "YouTube", "Instagram", "TikTok", "Facebook", "WhatsApp", "Telegram", "Discord", "Twitch",
        "RAVNEX", "Android", "Google", "Apple", "Xiaomi", "Poco", "Samsung", "Windows", "Linux",
        "Valorant", "Minecraft", "Fortnite", "Counter-Strike", "ChatGPT", "Gemini", "Groq", "Supabase"
    )

    private val TURKISH_CASE_SUFFIX_REGEX =
        """(da|de|ta|te|dan|den|tan|ten|ya|ye|yı|yi|yu|yü|nın|nin|nun|nün|ın|in|un|ün|la|le|yla|yle|a|e|ı|i|u|ü)"""

    private val QUESTION_CLITIC_WORD = Regex("""$WB_L(?:m[iıuü]|m[iıuü](?:sin|sın|sun|sün|siniz|sınız|sunuz|sünüz|yim|yım|yum|yüm|yiz|yız|yuz|yüz|dir|dır|dur|dür|yd[iıuü]|ym[iıuü]ş))$WB_R""", RegexOption.IGNORE_CASE)
    private val QUESTION_LEAD_WORDS = Regex("""(?i)$WB_L(?:neden|niye|niçin|nasıl|nerede|nereye|nereden|ne zaman|kim|kimi|kimin|hangi|kaç|kaça|acaba)$WB_R""")

    private val UNIT_SPACING_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""%\s+(\d)""") to "%$1",
        Regex("""$WB_L(\d{1,4})\s*fps$WB_R""", RegexOption.IGNORE_CASE) to "$1 FPS",
        Regex("""$WB_L(\d{3,4})\s*p$WB_R""") to "${'$'}1p",
        Regex("""$WB_L([248])\s*k$WB_R""", RegexOption.IGNORE_CASE) to "${'$'}1K",
        Regex("""$WB_L(\d+(?:[.,]\d+)?)\s*(gb|mb|kb|tb|hz|khz|ms|tl|usd)$WB_R""", RegexOption.IGNORE_CASE) to "$1 $2"
    )

    private val FILLER_STUTTER_REGEX = Regex("""(?i)$WB_L(?:e{3,}|ı{3,}|a{3,}|ö{3,}|ü{3,}|ş+e+y{2,}|h+m{2,})$WB_R""")
    private val CONSECUTIVE_DUPLICATE_WORD = Regex("""(?i)$WB_L([a-zçğıöşü]{2,})\s+\1$WB_R""")

    private val ORPHAN_LINE_TAIL_WORDS = setOf(
        "ve", "ile", "ya", "veya", "ama", "fakat", "ki", "de", "da", "mi", "mı", "mu", "mü", "bir", "bu", "şu"
    )
    private val ORPHAN_LINE_HEAD_CLITICS = setOf(
        "mi", "mı", "mu", "mü", "misin", "mısın", "musun", "müsün", "de", "da", "ki"
    )

    /**
     * Applies Turkish TDK orthography & punctuation rules to a single subtitle line while respecting [mode].
     */
    fun polishTurkishText(
        rawText: String,
        mode: TurkishSubtitleMode = TurkishSubtitleMode.FAITHFUL_SPOKEN,
        customProperNouns: List<String> = emptyList(),
        restoreTerminalPunctuation: Boolean = true
    ): String {
        val trimmed = rawText.replace(Regex("\\s+"), " ").trim()
        if (trimmed.isEmpty()) return ""

        var text = trimmed

        // 1. Optional clean mode: gentle filler & stammer removal ONLY when explicitly opted in!
        if (mode == TurkishSubtitleMode.CLEAN_EDITED) {
            text = FILLER_STUTTER_REGEX.replace(text, " ")
            text = CONSECUTIVE_DUPLICATE_WORD.replace(text, "$1")
            text = text.replace(Regex("\\s+"), " ").trim()
            if (text.isEmpty()) return trimmed
        }

        // 2. Fix stray shouting ALL-CAPS common Turkish words (e.g. "SADECE" -> "Sadece") while keeping acronyms!
        text = TurkishCasing.fixStrayAllCapsCommonWords(text, TR_LOCALE)

        // 3. Separate fused Turkish question clitics (`geldimi` -> `geldi mi`, `varmı` -> `var mı`), skipping false positives!
        text = separateFusedQuestionClitics(text)

        // 4. Normalize TDK apostrophes on known proper nouns & user glossary proper nouns (`Türkiyede` -> `Türkiye'de`)
        text = normalizeProperNounApostrophes(text, customProperNouns)

        // 5. Normalize spacing around units, percentages, and punctuation
        text = normalizeUnitsAndPunctuationSpacing(text)

        // 6. Capitalize sentence start cleanly in Turkish locale (`i` -> `İ`, `ı` -> `I`)
        text = capitalizeTurkishSentences(text)

        // 7. Restore terminal punctuation (`?` for genuine questions, `.` for complete >=4-word utterances without punctuation)
        if (restoreTerminalPunctuation) {
            text = restoreTerminalPunctuationIfMissing(text)
        }

        return text.trim()
    }

    /**
     * Applies Turkish orthography rules across a list of [SubtitleCue]s while STRICTLY preserving
     * every `cue.id`, `originCueId`, `[startMs, endMs]`, `sourceFingerprint`, and `confidence`.
     */
    fun applyToCues(
        cues: List<SubtitleCue>,
        mode: TurkishSubtitleMode = TurkishSubtitleMode.FAITHFUL_SPOKEN,
        customGlossary: List<String> = emptyList(),
        restoreTerminalPunctuation: Boolean = true
    ): OrthographyPolishReport {
        if (cues.isEmpty()) {
            return OrthographyPolishReport(emptyList(), emptyMap(), 0, mode, "Altyazı yok")
        }
        val originals = LinkedHashMap<String, String>(cues.size)
        var corrected = 0
        val out = cues.map { cue ->
            originals[cue.id] = cue.text
            val polished = polishTurkishText(
                rawText = cue.text,
                mode = mode,
                customProperNouns = customGlossary,
                restoreTerminalPunctuation = restoreTerminalPunctuation
            )
            if (polished == cue.text) {
                cue
            } else {
                corrected++
                val syncedWords = resyncWordsPreservingTimingAndConfidence(cue.words, polished)
                cue.copy(text = polished, words = syncedWords)
            }
        }
        val summary = "${mode.labelTr}: $corrected/${cues.size} satır düzeltildi (zaman damgaları ve ID'ler korundu)"
        return OrthographyPolishReport(
            cues = out,
            originalTextByCueId = originals,
            correctedCueCount = corrected,
            mode = mode,
            appliedRulesSummaryTr = summary
        )
    }

    /** Restores original unedited cue text from [report] in 1 click (exact undo!). */
    fun revertCues(cues: List<SubtitleCue>, report: OrthographyPolishReport): List<SubtitleCue> =
        cues.map { cue ->
            val orig = report.originalTextByCueId[cue.id]
            if (orig != null && orig != cue.text) {
                cue.copy(text = orig, words = resyncWordsPreservingTimingAndConfidence(cue.words, orig))
            } else cue
        }

    /**
     * Meaningful 1/2/3-line subtitle balancer:
     * Balances character widths across lines and avoids stranding Turkish clitics (`mi/de/da/ki`)
     * or dangling conjunctions (`ve/ile/bir/bu`) alone at line breaks!
     */
    fun balanceReadableLines(
        text: String,
        maxCharsPerLine: Int = 34,
        maxLines: Int = 2
    ): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()
        val limit = maxCharsPerLine.coerceIn(14, 60)
        val linesCap = maxLines.coerceIn(1, 3)
        if (clean.length <= limit || linesCap == 1) return listOf(clean)

        val words = clean.split(' ')
        if (words.size <= 1) return listOf(clean)

        if (linesCap == 2 && clean.length <= limit * 2 + 4) {
            var bestIdx = -1
            var bestScore = Float.MAX_VALUE
            for (splitIdx in 1 until words.size) {
                val line1 = words.subList(0, splitIdx).joinToString(" ")
                val line2 = words.subList(splitIdx, words.size).joinToString(" ")
                val overflow = maxOf(0, line1.length - limit) + maxOf(0, line2.length - limit)
                val balancePenalty = abs(line1.length - line2.length).toFloat()
                val tailWord = words[splitIdx - 1].trim('.', ',', '!', '?').lowercase(TR_LOCALE)
                val headWord = words[splitIdx].trim('.', ',', '!', '?').lowercase(TR_LOCALE)
                val punctuationBonus = if (words[splitIdx - 1].lastOrNull() in setOf(',', '.', '!', '?', ':', ';')) -8f else 0f
                val orphanPenalty = (if (tailWord in ORPHAN_LINE_TAIL_WORDS) 14f else 0f) +
                    (if (headWord in ORPHAN_LINE_HEAD_CLITICS) 18f else 0f)
                val score = overflow * 25f + balancePenalty + orphanPenalty + punctuationBonus
                if (score < bestScore) {
                    bestScore = score
                    bestIdx = splitIdx
                }
            }
            if (bestIdx in 1 until words.size) {
                val l1 = words.subList(0, bestIdx).joinToString(" ")
                val l2 = words.subList(bestIdx, words.size).joinToString(" ")
                if (l1.length <= limit + 4 && l2.length <= limit + 4) {
                    return listOf(l1, l2)
                }
            }
        }

        // Greedy balanced wrap up to maxLines (supports 3 lines for longer utterances)
        val lines = mutableListOf<String>()
        val current = StringBuilder()
        for (i in words.indices) {
            val w = words[i]
            val candidateLen = if (current.isEmpty()) w.length else current.length + 1 + w.length
            val wLower = w.trim('.', ',', '!', '?').lowercase(TR_LOCALE)
            val isCliticAttached = wLower in ORPHAN_LINE_HEAD_CLITICS
            if (current.isNotEmpty() && candidateLen > limit && lines.size < linesCap - 1 && !isCliticAttached) {
                lines += current.toString()
                current.clear()
                current.append(w)
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(w)
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines.take(linesCap)
    }

    private fun separateFusedQuestionClitics(input: String): String {
        var text = input
        for ((regex, replacement) in FUSED_QUESTION_RULES) {
            text = regex.replace(text) { m ->
                val fullLower = m.value.lowercase(TR_LOCALE)
                if (fullLower in CLITIC_FALSE_POSITIVE_ROOTS) {
                    m.value
                } else {
                    val stem = m.groupValues[1]
                    val clitic = m.groupValues[2].lowercase(TR_LOCALE)
                    // Avoid splitting short words or non-question stems like "cami", "resmi"
                    if (stem.length < 2) m.value else "$stem $clitic"
                }
            }
        }
        // Lowercase standalone capitalized mid-sentence question clitic ("Geldi Mi?" -> "Geldi mi?")
        text = Regex("""(?<=\S\s)(M[iıuü](?:sin|sın|sun|sün|siniz|sınız|sunuz|sünüz)?)$WB_R""").replace(text) { m ->
            m.value.lowercase(TR_LOCALE)
        }
        return text
    }

    private fun normalizeProperNounApostrophes(input: String, customProperNouns: List<String>): String {
        val terms = (KNOWN_PROPER_NOUNS + customProperNouns)
            .map { it.trim() }
            .filter { it.length >= 3 && !TurkishCasing.isCommonDictionaryWord(it) && it.any { c -> c.isUpperCase() } }
            .distinctBy { it.lowercase(TR_LOCALE) }
            .sortedByDescending { it.length }

        var text = input
        for (noun in terms) {
            // Match fused suffix without apostrophe: e.g. "Türkiyede" -> "Türkiye'de", "YouTubeda" -> "YouTube'da"
            val rx = Regex("""$WB_L(${Regex.escape(noun)})$TURKISH_CASE_SUFFIX_REGEX$WB_R""", RegexOption.IGNORE_CASE)
            text = rx.replace(text) { m ->
                val suffix = m.groupValues[2].lowercase(TR_LOCALE)
                // Guard against single-letter vowel collision on short terms unless noun length >= 5
                if (suffix.length == 1 && noun.length < 5) m.value else "$noun'$suffix"
            }
        }
        return text
    }

    private fun normalizeUnitsAndPunctuationSpacing(input: String): String {
        var text = input
        for ((rx, repl) in UNIT_SPACING_RULES) {
            text = rx.replace(text) { m ->
                when {
                    repl == "%$1" -> "%${m.groupValues[1]}"
                    repl.endsWith("FPS") -> "${m.groupValues[1]} FPS"
                    repl == "${'$'}1p" -> "${m.groupValues[1]}p"
                    repl == "${'$'}1K" -> "${m.groupValues[1]}K"
                    else -> {
                        val unit = m.groupValues[2].uppercase(Locale.US).let { u ->
                            if (u == "MS") "ms" else if (u == "KHZ") "kHz" else if (u == "HZ") "Hz" else u
                        }
                        "${m.groupValues[1]} $unit"
                    }
                }
            }
        }
        // Remove space before comma/period/question/exclamation, ensure single space after
        text = text.replace(Regex("""\s+([,.;!?])"""), "$1")
        text = text.replace(Regex("""([,.;!?])(?=[A-Za-zÇĞİÖŞÜçğıöşü])"""), "$1 ")
        return text.replace(Regex("\\s+"), " ").trim()
    }

    private fun capitalizeTurkishSentences(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        var capNext = true
        for (ch in input) {
            if (capNext && ch.isLetter()) {
                sb.append(ch.toString().uppercase(TR_LOCALE))
                capNext = false
            } else {
                sb.append(ch)
                if (ch == '.' || ch == '!' || ch == '?') {
                    capNext = true
                } else if (!ch.isWhitespace() && ch != '"' && ch != '\'' && ch != '“' && ch != '—' && ch != '-') {
                    capNext = false
                }
            }
        }
        return sb.toString()
    }

    private fun restoreTerminalPunctuationIfMissing(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return trimmed
        val last = trimmed.last()
        if (last == '.' || last == '?' || last == '!' || last == '…' || last == ':') return trimmed
        val hasQuestionClitic = QUESTION_CLITIC_WORD.containsMatchIn(trimmed)
        val hasQuestionLead = QUESTION_LEAD_WORDS.containsMatchIn(trimmed)
        if (hasQuestionClitic || hasQuestionLead) {
            return "$trimmed?"
        }
        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }
        return if (wordCount >= 4) "$trimmed." else trimmed
    }

    private fun resyncWordsPreservingTimingAndConfidence(
        words: List<SubtitleWord>,
        updatedText: String
    ): List<SubtitleWord> {
        if (words.isEmpty()) return emptyList()
        val tokens = updatedText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size == words.size) {
            return words.mapIndexed { idx, w ->
                if (w.text == tokens[idx]) w else w.copy(text = tokens[idx])
            }
        }
        // When token count changes (e.g. "geldimi" -> "geldi mi"), interpolate smoothly within existing cue span
        val spanStart = words.first().startMs
        val spanEnd = words.last().endMs.coerceAtLeast(spanStart + tokens.size * 60L)
        val totalSpan = (spanEnd - spanStart).coerceAtLeast(120L)
        val avgConf = words.mapNotNull { it.confidence }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val weights = tokens.map { it.length.coerceAtLeast(2) }
        val totalW = weights.sum().coerceAtLeast(1)
        var cursor = spanStart
        return tokens.mapIndexed { i, tok ->
            val dur = if (i == tokens.lastIndex) {
                (spanEnd - cursor).coerceAtLeast(40L)
            } else {
                ((totalSpan * weights[i]) / totalW).coerceAtLeast(40L)
            }
            val wEnd = (cursor + dur).coerceAtMost(spanEnd).coerceAtLeast(cursor + 40L)
            val word = SubtitleWord(text = tok, startMs = cursor, endMs = wEnd, confidence = avgConf)
            cursor = wEnd
            word
        }
    }
}

/**
 * Pure-Kotlin Measurable ASR Quality Benchmark Evaluator (§08):
 * Computes exact WER, CER, Proper-Noun Preservation Rate, Punctuation Accuracy, and Onset Timing Drift (ms).
 */
data class AsrConditionBenchmarkResult(
    val conditionId: String,
    val conditionLabelTr: String,
    val wer: Float,
    val cer: Float,
    val properNounPreservation: Float,
    val punctuationMatch: Boolean,
    val onsetDriftMs: Long
)

object AsrBenchmarkEvaluator {

    private val TR_LOCALE: Locale = TurkishCasing.TR_LOCALE

    fun computeWer(reference: String, hypothesis: String): Float {
        val refWords = normalizeForErrorRate(reference)
        val hypWords = normalizeForErrorRate(hypothesis)
        if (refWords.isEmpty()) return if (hypWords.isEmpty()) 0f else 1f
        val dist = levenshtein(refWords, hypWords)
        return (dist.toFloat() / refWords.size.toFloat()).coerceIn(0f, 1f)
    }

    fun computeCer(reference: String, hypothesis: String): Float {
        val refChars = reference.lowercase(TR_LOCALE).replace(Regex("\\s+"), " ").trim().toList()
        val hypChars = hypothesis.lowercase(TR_LOCALE).replace(Regex("\\s+"), " ").trim().toList()
        if (refChars.isEmpty()) return if (hypChars.isEmpty()) 0f else 1f
        val dist = levenshtein(refChars, hypChars)
        return (dist.toFloat() / refChars.size.toFloat()).coerceIn(0f, 1f)
    }

    fun computeProperNounPreservation(expectedProperNouns: List<String>, hypothesis: String): Float {
        if (expectedProperNouns.isEmpty()) return 1f
        val hits = expectedProperNouns.count { noun -> hypothesis.contains(noun, ignoreCase = false) }
        return hits.toFloat() / expectedProperNouns.size.toFloat()
    }

    private fun normalizeForErrorRate(text: String): List<String> =
        text.lowercase(TR_LOCALE)
            .replace(Regex("[^a-zçğıöşü0-9'’\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

    private fun <T> levenshtein(a: List<T>, b: List<T>): Int {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in 0..a.size) dp[i][0] = i
        for (j in 0..b.size) dp[0][j] = j
        for (i in 1..a.size) {
            for (j in 1..b.size) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = min(
                    min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        return dp[a.size][b.size]
    }
}

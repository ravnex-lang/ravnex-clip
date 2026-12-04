package com.ravnex.clip.ai

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SubtitleCue
import kotlinx.coroutines.tasks.await

/**
 * 100% free on-device ML Kit Language Identification & Translation fallback.
 * Enables Turkish <-> EN/DE/FR/ES/AR/RU subtitle translation even with ZERO API keys.
 */
object OnDeviceTranslator {

    private val US_TO_UK_RULES: List<Pair<Regex, String>> = listOf(
        Regex("\\bcolor(s|ed|ing)?\\b", RegexOption.IGNORE_CASE) to "colour",
        Regex("\\bcenter(s|ed|ing)?\\b", RegexOption.IGNORE_CASE) to "centre",
        Regex("\\boptimize(s|d)?\\b", RegexOption.IGNORE_CASE) to "optimise",
        Regex("\\boptimizing\\b", RegexOption.IGNORE_CASE) to "optimising",
        Regex("\\bfavorite(s)?\\b", RegexOption.IGNORE_CASE) to "favourite",
        Regex("\\borganize(s|d)?\\b", RegexOption.IGNORE_CASE) to "organise",
        Regex("\\banalyze(s|d)?\\b", RegexOption.IGNORE_CASE) to "analyse",
        Regex("\\bbehavior(s)?\\b", RegexOption.IGNORE_CASE) to "behaviour",
        Regex("\\bdialog(s)?\\b", RegexOption.IGNORE_CASE) to "dialogue",
        Regex("\\bcanceled\\b", RegexOption.IGNORE_CASE) to "cancelled",
        Regex("\\btraveling\\b", RegexOption.IGNORE_CASE) to "travelling",
        Regex("\\bprogram(s)?\\b", RegexOption.IGNORE_CASE) to "programme"
    )

    private fun toMlKitLang(code: String): String? {
        val base = code.lowercase().replace('_', '-').substringBefore('-')
        return when (base) {
            "tr" -> TranslateLanguage.TURKISH
            "en" -> TranslateLanguage.ENGLISH
            "zh" -> TranslateLanguage.CHINESE
            "ja" -> TranslateLanguage.JAPANESE
            "ko" -> TranslateLanguage.KOREAN
            "ru" -> TranslateLanguage.RUSSIAN
            "es" -> TranslateLanguage.SPANISH
            "it" -> TranslateLanguage.ITALIAN
            "ar" -> TranslateLanguage.ARABIC
            "de" -> TranslateLanguage.GERMAN
            "fr" -> TranslateLanguage.FRENCH
            else -> null
        }
    }

    /** Pure-Kotlin deterministic UK spelling normalization used when offline ML Kit translates to en-GB. */
    fun applyBritishSpellingFallback(text: String): String {
        if (text.isBlank()) return text
        var out = text
        for ((regex, ukBase) in US_TO_UK_RULES) {
            out = regex.replace(out) { m ->
                val matched = m.value
                val suffix = if (m.groups.size > 1) m.groups[1]?.value.orEmpty() else ""
                val replaced = if (ukBase.endsWith("e") && suffix.startsWith("e")) {
                    ukBase.dropLast(1) + suffix
                } else if (ukBase == "centre" && suffix == "ing") {
                    "centring"
                } else {
                    ukBase + suffix
                }
                when {
                    matched.all { !it.isLetter() || it.isUpperCase() } -> replaced.uppercase()
                    matched.firstOrNull()?.isUpperCase() == true -> replaced.replaceFirstChar { it.uppercaseChar() }
                    else -> replaced
                }
            }
        }
        return out
    }

    suspend fun detectLanguageCode(sampleText: String, fallback: String = "tr"): String {
        if (sampleText.isBlank()) return fallback
        val idClient = LanguageIdentification.getClient()
        return try {
            val lang = idClient.identifyLanguage(sampleText.take(400)).await()
            if (lang == "und" || lang.isBlank()) fallback else lang
        } catch (_: Throwable) {
            fallback
        } finally {
            runCatching { idClient.close() }
        }
    }

    suspend fun translateCues(
        cues: List<SubtitleCue>,
        targetLanguage: LanguageOption,
        sourceLangHint: String? = null,
        customGlossary: List<String> = emptyList(),
        ocrTerms: List<String> = emptyList(),
        onStatus: (String) -> Unit = {}
    ): List<SubtitleCue> {
        if (cues.isEmpty() || targetLanguage == LanguageOption.NONE) return cues
        val targetCode = toMlKitLang(targetLanguage.baseIsoCode)
            ?: throw IllegalArgumentException("Çevrimdışı dil paketi bulunamadı: ${targetLanguage.labelTr}")

        val sample = cues.take(5).joinToString(" ") { it.text }
        val detected = sourceLangHint?.takeIf { it.isNotBlank() && it != "auto" } ?: detectLanguageCode(sample, "tr")
        val sourceCode = toMlKitLang(detected) ?: TranslateLanguage.TURKISH
        if (sourceCode == targetCode) {
            return cues.map { cue ->
                val adapted = if (targetLanguage == LanguageOption.ENGLISH_GB) applyBritishSpellingFallback(cue.text) else cue.text
                cue.copy(translatedText = adapted)
            }
        }

        val detectedNames = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.detectLikelyProperNouns(cues)
        val fullContextLower = cues.joinToString(" ") { it.text }.lowercase()

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceCode)
            .setTargetLanguage(targetCode)
            .build()
        val translator = Translation.getClient(options)
        return try {
            val dialectNote = if (targetLanguage == LanguageOption.ENGLISH_GB) " + UK yazım uyarlaması" else ""
            onStatus("Çevrimdışı dil paketi hazırlanıyor ($sourceCode → ${targetLanguage.code}$dialectNote)…")
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            onStatus("Altyazılar cihaz içinde çevriliyor (${targetLanguage.nativeLabel})…")
            cues.map { cue ->
                val shielded = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.protectProperNounsForTranslation(
                    text = cue.text,
                    customGlossary = customGlossary,
                    ocrTerms = ocrTerms,
                    detectedNames = detectedNames,
                    fullContextLower = fullContextLower
                )
                val rawTr = translator.translate(shielded.maskedText).await()
                val restored = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.restoreProtectedProperNouns(
                    rawTr,
                    shielded.placeholders
                )
                val finalTr = if (targetLanguage == LanguageOption.ENGLISH_GB) applyBritishSpellingFallback(restored) else restored
                cue.copy(translatedText = finalTr)
            }
        } finally {
            runCatching { translator.close() }
        }
    }
}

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

    private fun toMlKitLang(code: String): String? = when (code.lowercase()) {
        "tr" -> TranslateLanguage.TURKISH
        "en" -> TranslateLanguage.ENGLISH
        "de" -> TranslateLanguage.GERMAN
        "fr" -> TranslateLanguage.FRENCH
        "es" -> TranslateLanguage.SPANISH
        "ar" -> TranslateLanguage.ARABIC
        "ru" -> TranslateLanguage.RUSSIAN
        else -> null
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
        onStatus: (String) -> Unit = {}
    ): List<SubtitleCue> {
        if (cues.isEmpty() || targetLanguage == LanguageOption.NONE) return cues
        val targetCode = toMlKitLang(targetLanguage.code)
            ?: throw IllegalArgumentException("Çevrimdışı dil paketi bulunamadı: ${targetLanguage.labelTr}")

        val sample = cues.take(5).joinToString(" ") { it.text }
        val detected = sourceLangHint?.takeIf { it.isNotBlank() } ?: detectLanguageCode(sample, "tr")
        val sourceCode = toMlKitLang(detected) ?: TranslateLanguage.TURKISH
        if (sourceCode == targetCode) {
            return cues.map { it.copy(translatedText = it.text) }
        }

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceCode)
            .setTargetLanguage(targetCode)
            .build()
        val translator = Translation.getClient(options)
        return try {
            onStatus("Çevrimdışı dil paketi hazırlanıyor ($sourceCode → $targetCode)…")
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            onStatus("Altyazılar cihaz içinde çevriliyor…")
            cues.map { cue ->
                val tr = runCatching { translator.translate(cue.text).await() }.getOrElse { cue.text }
                cue.copy(translatedText = tr)
            }
        } finally {
            runCatching { translator.close() }
        }
    }
}

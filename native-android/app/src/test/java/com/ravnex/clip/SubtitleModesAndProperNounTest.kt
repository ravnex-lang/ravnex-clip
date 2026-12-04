package com.ravnex.clip

import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.ClipSelectionStrategy
import com.ravnex.clip.model.EnhancementConfig
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleOutputMode
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TrackingProfile
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoColorProfile
import com.ravnex.clip.storage.GallerySaver
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.subtitle.SubtitleContextDisambiguator
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V4.6 Milestone 1 Verification:
 *  - Four explicit SubtitleOutputModes (OFF / ORIGINAL_ONLY / TARGET_ONLY / DUAL_BILINGUAL)
 *  - Zero original-language leakage & zero silent fallback in TARGET_ONLY mode
 *  - Proper-noun protection ("Ash" -> "Ash", NOT "Kül") with literal-context preservation ("volcanic ash" -> translatable)
 *  - Mode-aware SRT/VTT sidecar formatting & Part-aware filenames
 *  - StudioPreferencesStore v5/v6 -> v7 lossless migration & JobHistoryStore V4.6 round-trip
 */
class SubtitleModesAndProperNounTest {

    private val bilingualCue = SubtitleCue(
        id = "c1",
        startMs = 0L,
        endMs = 3000L,
        text = "Welcome back everyone, Ash is leading the push!",
        translatedText = "Tekrar hoş geldiniz, Ash saldırıya öncülük ediyor!"
    )

    private val missingTranslationCue = SubtitleCue(
        id = "c2",
        startMs = 3100L,
        endMs = 6000L,
        text = "Untranslated English line should never leak in TARGET_ONLY.",
        translatedText = null
    )

    @Test
    fun subtitleOutputModeSingleSourceOfTruthRoundTrip() {
        val base = SubtitleStyle()
        assertEquals(SubtitleOutputMode.ORIGINAL_ONLY, base.outputMode)

        val off = base.withOutputMode(SubtitleOutputMode.OFF)
        assertFalse(off.enabled)
        assertEquals(SubtitleOutputMode.OFF, off.outputMode)

        val targetOnly = off.withOutputMode(SubtitleOutputMode.TARGET_ONLY)
        assertTrue(targetOnly.enabled)
        assertEquals(TranslationDisplayMode.TRANSLATED_ONLY, targetOnly.translationMode)
        assertEquals(SubtitleOutputMode.TARGET_ONLY, targetOnly.outputMode)

        val dual = targetOnly.withOutputMode(SubtitleOutputMode.DUAL_BILINGUAL)
        assertTrue(dual.enabled)
        assertEquals(TranslationDisplayMode.DUAL_BILINGUAL, dual.translationMode)
        assertEquals(SubtitleOutputMode.DUAL_BILINGUAL, dual.outputMode)

        val orig = dual.withOutputMode(SubtitleOutputMode.ORIGINAL_ONLY)
        assertTrue(orig.enabled)
        assertEquals(TranslationDisplayMode.ORIGINAL_ONLY, orig.translationMode)
        assertEquals(SubtitleOutputMode.ORIGINAL_ONLY, orig.outputMode)
    }

    @Test
    fun resolveDisplayTextsEnforcesAllFourModesWithZeroSilentFallback() {
        val offStyle = SubtitleStyle().withOutputMode(SubtitleOutputMode.OFF)
        assertEquals("" to "", SubtitleLayoutMath.resolveDisplayTexts(bilingualCue, offStyle))

        val origStyle = SubtitleStyle().withOutputMode(SubtitleOutputMode.ORIGINAL_ONLY)
        val (origPrimary, origSecondary) = SubtitleLayoutMath.resolveDisplayTexts(bilingualCue, origStyle)
        assertEquals(bilingualCue.text, origPrimary)
        assertEquals("", origSecondary)

        val targetStyle = SubtitleStyle().withOutputMode(SubtitleOutputMode.TARGET_ONLY)
        val (trPrimary, trSecondary) = SubtitleLayoutMath.resolveDisplayTexts(bilingualCue, targetStyle)
        assertEquals(bilingualCue.translatedText, trPrimary)
        assertEquals("", trSecondary)
        assertFalse("English original MUST NOT appear in TARGET_ONLY", trPrimary.contains("Welcome back"))

        // Critical §7.A invariant: missing translation in TARGET_ONLY MUST NOT silently fall back to original!
        assertEquals(
            "" to "",
            SubtitleLayoutMath.resolveDisplayTexts(missingTranslationCue, targetStyle)
        )

        val dualStyle = SubtitleStyle().withOutputMode(SubtitleOutputMode.DUAL_BILINGUAL)
        val (dualPrimary, dualSecondary) = SubtitleLayoutMath.resolveDisplayTexts(bilingualCue, dualStyle)
        assertEquals(bilingualCue.text, dualPrimary)
        assertEquals(bilingualCue.translatedText, dualSecondary)

        // Same-language deduplication in DUAL_BILINGUAL
        val sameLangCue = SubtitleCue(
            id = "same",
            startMs = 0L,
            endMs = 2000L,
            text = "Merhaba dünya",
            translatedText = "Merhaba dünya"
        )
        assertEquals("Merhaba dünya" to "", SubtitleLayoutMath.resolveDisplayTexts(sameLangCue, dualStyle))
    }

    @Test
    fun paginationInTargetOnlyPaginatesTranslatedTextAndSkipsMissing() {
        val longCue = SubtitleCue(
            id = "long_tr",
            startMs = 0L,
            endMs = 6000L,
            text = "Short EN",
            translatedText = "Bu çok uzun bir Türkçe çeviri cümlesidir ve küçük dikey ekranda iki ayrı zamanlı sayfaya doğal biçimde bölünmelidir."
        )
        val pages = SubtitleLayoutMath.paginateCuesByPixelWidth(
            cues = listOf(longCue, missingTranslationCue),
            safeWidth = 300f,
            maxLines = 2,
            translationMode = TranslationDisplayMode.TRANSLATED_ONLY,
            measureWidth = { s -> s.length * 16f }
        )
        assertTrue("Long Turkish translation should paginate into multiple pages", pages.size >= 2)
        assertTrue(
            "Every page in TARGET_ONLY must carry only Turkish translation and never leak untranslated English",
            pages.all { p ->
                !p.translatedText.isNullOrBlank() &&
                    !p.translatedText!!.contains("Untranslated English") &&
                    !p.text.contains("Untranslated English")
            }
        )
    }

    @Test
    fun modeAwareSrtAndVttNeverLeakOriginalInTargetOnly() {
        val cues = listOf(bilingualCue, missingTranslationCue)
        val srtTarget = SubtitleParser.toSrtForMode(cues, TranslationDisplayMode.TRANSLATED_ONLY, allowOriginalFallbackOnMissingTranslation = false)
        assertTrue(srtTarget.contains("Tekrar hoş geldiniz, Ash"))
        assertFalse(srtTarget.contains("Welcome back"))
        assertFalse(srtTarget.contains("Untranslated English"))

        val vttTarget = SubtitleParser.toVttForMode(cues, TranslationDisplayMode.TRANSLATED_ONLY, allowOriginalFallbackOnMissingTranslation = false)
        assertTrue(vttTarget.startsWith("WEBVTT"))
        assertTrue(vttTarget.contains("Tekrar hoş geldiniz, Ash"))
        assertFalse(vttTarget.contains("Welcome back"))

        val srtDualSame = SubtitleParser.toSrtForMode(
            listOf(SubtitleCue(startMs = 0, endMs = 1500, text = "Aynı satır", translatedText = "Aynı satır")),
            TranslationDisplayMode.DUAL_BILINGUAL
        )
        val occurrences = Regex("Aynı satır").findAll(srtDualSame).count()
        assertEquals("Identical lines in DUAL_BILINGUAL SRT must be deduplicated", 1, occurrences)
    }

    @Test
    fun properNounProtectionPreservesAshCharacterNameWhileAllowingLiteralVolcanicAsh() {
        val characterCues = listOf(
            SubtitleCue(startMs = 0L, endMs = 2000L, text = "Hey Ash, rotate to B site right now!"),
            SubtitleCue(startMs = 2100L, endMs = 4000L, text = "Ash said the team is ready.")
        )
        val detected = SubtitleContextDisambiguator.detectLikelyProperNouns(characterCues)
        assertTrue("Capitalized dialogue/character name 'Ash' must be detected as proper noun", detected.contains("Ash"))

        val protected = SubtitleContextDisambiguator.protectProperNounsForTranslation(
            text = "Hey Ash, rotate to B site right now!",
            detectedNames = detected
        )
        assertTrue(protected.placeholders.isNotEmpty())
        assertFalse("Protected text must replace Ash with placeholder before ML Kit translation", protected.maskedText.contains("Ash"))

        // Simulate translator translating surrounding English into Turkish while keeping placeholder intact
        val simulatedTr = protected.maskedText
            .replace("Hey", "Hey")
            .replace("rotate to B site right now!", "hemen B bölgesine dön!")
        val restored = SubtitleContextDisambiguator.restoreProtectedProperNouns(simulatedTr, protected.placeholders)
        assertTrue("Restored Turkish translation must preserve 'Ash'", restored.contains("Ash"))
        assertFalse("Restored Turkish translation must NEVER turn character Ash into 'Kül'", restored.contains("Kül", ignoreCase = true))

        // Anti-context check: literal volcanic/cigarette ash MUST NOT be shielded!
        val literalCues = listOf(
            SubtitleCue(startMs = 0L, endMs = 3000L, text = "Ash from the volcano covered the smoke and fire.")
        )
        val literalDetected = SubtitleContextDisambiguator.detectLikelyProperNouns(literalCues)
        assertFalse("Literal volcanic ash must NOT be shielded as a proper noun", literalDetected.contains("Ash"))

        // Prompt note check for cloud LLM translation
        val note = SubtitleContextDisambiguator.buildTranslationProperNounPromptNote(
            customGlossary = listOf("Ravnex"),
            ocrTerms = listOf("Tor"),
            detectedNames = detected
        )
        assertTrue(note.contains("Ash"))
        assertTrue(note.contains("Ravnex"))
        assertTrue(note.contains("Tor"))
    }

    @Test
    fun torVsThorContextProtectionRemainsIntact() {
        val vpnCues = listOf(SubtitleCue(startMs = 0L, endMs = 3000L, text = "Gizlilik için VPN ve Thor ağı kullanıyorum."))
        val (fixedVpn, countVpn) = SubtitleContextDisambiguator.disambiguateCues(vpnCues)
        assertEquals(1, countVpn)
        assertTrue(fixedVpn.first().text.contains("Tor"))

        val marvelCues = listOf(SubtitleCue(startMs = 0L, endMs = 3000L, text = "Marvel filminde Thor çekicini Asgard'da fırlattı."))
        val (fixedMarvel, countMarvel) = SubtitleContextDisambiguator.disambiguateCues(marvelCues)
        assertEquals(0, countMarvel)
        assertTrue(fixedMarvel.first().text.contains("Thor"))
    }

    @Test
    fun studioPreferencesV6ToV7MigrationAndV46RoundTrip() {
        // Legacy V4.5.2 (schemaVersion = 6) JSON without any V4.6 keys must deserialize with exact V4.5.2 defaults!
        val legacyV6 = JSONObject(
            """
            {
              "schemaVersion": 6,
              "resolution": "1080p",
              "fps": 60,
              "clipCount": 4,
              "speechLanguage": "tr",
              "translateTo": "en-US",
              "cropSettings": { "trackingSpeed": 1.1, "splitPreference": "disabled" },
              "subtitleStyle": { "enabled": true, "trMode": "ORIGINAL_ONLY" }
            }
            """.trimIndent()
        )
        val migrated = StudioPreferencesStore.fromJson(legacyV6)
        assertEquals(60, migrated.fps.fps)
        assertEquals(4, migrated.clipCount)
        assertEquals(LanguageOption.ENGLISH, migrated.translateTo)
        assertEquals(ClipOrderMode.RECOMMENDED, migrated.clipOrderMode)
        assertEquals(ClipSelectionStrategy.CLASSIC_BALANCED, migrated.clipSelectionStrategy)
        assertEquals(TrackingProfile.CLASSIC_SAFE, migrated.cropSettings.trackingProfile)
        assertFalse(migrated.seriesPartNumberingEnabled)
        assertFalse(migrated.burnPartBadgeOnVideo)
        assertEquals(0.0f, migrated.audioGainDb, 0.001f)
        assertEquals(VideoColorProfile.ORIGINAL, migrated.enhancement.colorProfile)

        // Full V4.6 round-trip
        val v46 = ExportConfig(
            audioProcessMode = AudioProcessMode.BALANCED_BROADCAST,
            audioGainDb = 2.5f,
            cropSettings = SmartCropSettings().withProfile(TrackingProfile.CINEMA_CALM).copy(webcamScaleFraction = 0.36f),
            subtitleStyle = SubtitleStyle().withOutputMode(SubtitleOutputMode.TARGET_ONLY),
            translateTo = LanguageOption.TURKISH,
            enhancement = EnhancementConfig().withColorProfile(VideoColorProfile.WARM_CINEMA),
            clipOrderMode = ClipOrderMode.CHRONOLOGICAL,
            clipSelectionStrategy = ClipSelectionStrategy.CHRONOLOGICAL_SERIES,
            seriesPartNumberingEnabled = true,
            burnPartBadgeOnVideo = true,
            reviewCandidatesBeforeRender = true
        )
        val json = StudioPreferencesStore.toJson(v46)
        assertEquals(7, json.getInt("schemaVersion"))
        assertFalse("Preferences JSON must never contain API keys", json.toString().contains("apiKey", ignoreCase = true))

        val restored = StudioPreferencesStore.fromJson(json)
        assertEquals(AudioProcessMode.BALANCED_BROADCAST, restored.audioProcessMode)
        assertEquals(2.5f, restored.audioGainDb, 0.01f)
        assertEquals(TrackingProfile.CINEMA_CALM, restored.cropSettings.trackingProfile)
        assertEquals(0.36f, restored.cropSettings.webcamScaleFraction, 0.01f)
        assertEquals(SubtitleOutputMode.TARGET_ONLY, restored.subtitleOutputMode)
        assertEquals(VideoColorProfile.WARM_CINEMA, restored.enhancement.colorProfile)
        assertEquals(ClipOrderMode.CHRONOLOGICAL, restored.clipOrderMode)
        assertEquals(ClipSelectionStrategy.CHRONOLOGICAL_SERIES, restored.clipSelectionStrategy)
        assertTrue(restored.seriesPartNumberingEnabled)
        assertTrue(restored.burnPartBadgeOnVideo)
        assertTrue(restored.reviewCandidatesBeforeRender)
    }

    @Test
    fun partAwareFilenameAndJobHistoryRoundTrip() {
        val standardClip = ClipCandidate(
            index = 2,
            title = "Highlight",
            startMs = 0,
            endMs = 15_000,
            score = 80f,
            reason = "test",
            selectionSource = "test",
            aspectRatio = VideoAspectRatio.VERTICAL_9_16
        )
        assertEquals("ravnex_clip_2_9x16", GallerySaver.clipBaseFileName(standardClip))
        assertNull(standardClip.resolvedPartLabel)

        val partClip = standardClip.copy(
            partNumber = 3,
            seriesId = "series_abc",
            customPartLabel = "Bölüm 3",
            burnPartBadgeOnVideo = true
        )
        assertEquals("ravnex_part03_9x16", GallerySaver.clipBaseFileName(partClip))
        assertEquals("Bölüm 3", partClip.resolvedPartLabel)

        val restored = JobHistoryStore.clipFromJson(JobHistoryStore.clipToJson(partClip))
        assertEquals(3, restored.partNumber)
        assertEquals("series_abc", restored.seriesId)
        assertEquals("Bölüm 3", restored.customPartLabel)
        assertTrue(restored.burnPartBadgeOnVideo)
    }
}

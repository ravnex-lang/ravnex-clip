package com.ravnex.clip

import com.ravnex.clip.ai.ClipOrderingEngine
import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.ai.RawHighlightSegment
import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.director.LayoutPolicy
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.FramingDecisionTrace
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.modelcenter.LocalWhisperJsonParser
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.seo.SeoStudioEngine
import com.ravnex.clip.subtitle.AsrBenchmarkEvaluator
import com.ravnex.clip.subtitle.AsrConditionBenchmarkResult
import com.ravnex.clip.subtitle.SubtitleContextDisambiguator
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleProvenanceEngine
import com.ravnex.clip.subtitle.SubtitleTimingEngine
import com.ravnex.clip.subtitle.TurkishOrthographyEngine
import com.ravnex.clip.subtitle.TurkishSubtitleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class V5TurkishSubtitleQualityAndAsrTest {

    @Test
    fun `TDK orthography separates fused question clitics, protects false positives, fixes apostrophes, units, and SADECE`() {
        // Question clitics separated & lowercase + question mark restored
        assertEquals(
            "Bu ayarı gerçekten denedin mi?",
            TurkishOrthographyEngine.polishTurkishText("bu ayarı gerçekten denedinmi")
        )
        assertEquals(
            "Videoda sorun var mı?",
            TurkishOrthographyEngine.polishTurkishText("videoda sorun varmı")
        )
        assertEquals(
            "Bunu biliyor musun?",
            TurkishOrthographyEngine.polishTurkishText("bunu biliyormusun")
        )

        // False-positive shield: real Turkish words containing mi/mı/mu/mü MUST NEVER be split!
        val falsePositives = listOf(
            "Cami önünde buluştuk.",
            "Çok komik ve samimi bir durum.",
            "Demir gibi temiz zemin hazırladık.",
            "Yağmur altında videomu çektim."
        )
        falsePositives.forEach { sentence ->
            val out = TurkishOrthographyEngine.polishTurkishText(sentence)
            assertEquals("False positive MUST NOT be split: $sentence", sentence, out)
        }

        // Proper-noun apostrophes & units/percentages
        assertEquals(
            "Türkiye'de YouTube'da %50 daha hızlı 60 FPS ve 4K render aldık.",
            TurkishOrthographyEngine.polishTurkishText("Türkiyede YouTubeda % 50 daha hızlı 60fps ve 4 k render aldık")
        )

        // Zero shouting ALL-CAPS common words ("SADECE"), while preserving acronyms (VPN/FPS/AI) and proper noun Ash
        val fixedCaps = TurkishOrthographyEngine.polishTurkishText("SADECE VPN ve Ash ile 1080 p video ürettik")
        assertFalse("Stray ALL-CAPS SADECE MUST be fixed!", fixedCaps.contains("SADECE"))
        assertTrue("VPN acronym MUST stay uppercase!", fixedCaps.contains("VPN"))
        assertTrue("Proper noun Ash MUST stay intact!", fixedCaps.contains("Ash"))
        assertTrue("1080p unit spacing normalized!", fixedCaps.contains("1080p"))
    }

    @Test
    fun `FAITHFUL_SPOKEN preserves spoken wording while CLEAN_EDITED cleans fillers with exact 1-click undo and ID lock`() {
        val rawCue = SubtitleCue(
            id = "cue_v5_keep_1",
            originCueId = "orig_v5_1",
            startMs = 5_000L,
            endMs = 8_200L,
            text = "eee ben ben bu ayarı SADECE Türkiyede denedim varmı sorun",
            words = listOf(
                SubtitleWord("eee", 5_000L, 5_300L, confidence = 0.72f),
                SubtitleWord("ben", 5_300L, 5_600L, confidence = 0.91f),
                SubtitleWord("ben", 5_600L, 5_900L, confidence = 0.88f)
            ),
            confidence = 0.84f,
            sourceFingerprint = "fp_src_1"
        )

        // Default FAITHFUL_SPOKEN preserves speaker's words ("eee", "ben ben") without silent censorship!
        val faithful = TurkishOrthographyEngine.applyToCues(listOf(rawCue), TurkishSubtitleMode.FAITHFUL_SPOKEN)
        val fCue = faithful.cues.single()
        assertEquals("cue_v5_keep_1", fCue.id)
        assertEquals("orig_v5_1", fCue.originCueId)
        assertEquals(5_000L, fCue.startMs)
        assertEquals(8_200L, fCue.endMs)
        assertEquals(0.84f, fCue.confidence)
        assertTrue("FAITHFUL_SPOKEN MUST keep speaker's spoken filler!", fCue.text.lowercase().contains("eee"))
        assertTrue(fCue.text.contains("Türkiye'de"))
        assertTrue(fCue.text.contains("var mı"))
        assertTrue(fCue.text.endsWith("?"))

        // Opt-in CLEAN_EDITED removes filler/stammer and supports exact 1-click undo!
        val clean = TurkishOrthographyEngine.applyToCues(listOf(rawCue), TurkishSubtitleMode.CLEAN_EDITED)
        val cCue = clean.cues.single()
        assertFalse("CLEAN_EDITED removes isolated 'eee'", cCue.text.lowercase().startsWith("eee"))
        assertFalse("CLEAN_EDITED collapses duplicate 'ben ben'", cCue.text.lowercase().contains("ben ben"))
        assertEquals(rawCue.id, cCue.id)
        assertEquals(rawCue.startMs, cCue.startMs)
        assertEquals(rawCue.endMs, cCue.endMs)

        val reverted = TurkishOrthographyEngine.revertCues(clean.cues, clean)
        assertEquals("1-click revert MUST restore exact original ASR text!", rawCue.text, reverted.single().text)
    }

    @Test
    fun `meaningful 1-2-3 line balancing avoids orphan Turkish clitics and confidence stays null when unprovided`() {
        val balanced = TurkishOrthographyEngine.balanceReadableLines(
            "Bu videoda yeni RAVNEX ayarını gerçekten denedin mi?",
            maxCharsPerLine = 32,
            maxLines = 2
        )
        assertEquals(2, balanced.size)
        assertFalse("Second line MUST NOT start with stranded clitic 'mi'!", balanced[1].lowercase().startsWith("mi"))

        // Real confidence populated ONLY when Whisper JSON provides token/segment prob; strictly null when omitted!
        val jsonWithoutProb = """{"ok":true,"detectedLanguage":"tr","segments":[{"t0Ms":0,"t1Ms":1800,"text":"Merhaba dünya","tokens":[{"t":"Merhaba","s":0,"e":900},{"t":" dünya","s":900,"e":1800}]}]}"""
        val parsedNoProb = LocalWhisperJsonParser.parseTranscriptionJson(jsonWithoutProb)
        assertTrue(parsedNoProb.ok)
        assertNull("Cue confidence MUST remain null when engine gives no prob (no fake certainty!)", parsedNoProb.cues.first().confidence)
        assertNull("Word confidence MUST remain null when engine gives no prob!", parsedNoProb.cues.first().words.first().confidence)

        val jsonWithProb = """{"ok":true,"detectedLanguage":"tr","segments":[{"t0Ms":0,"t1Ms":1800,"text":"Merhaba dünya","tokens":[{"t":"Merhaba","s":0,"e":900,"p":0.92},{"t":" dünya","s":900,"e":1800,"p":0.84}]}]}"""
        val parsedWithProb = LocalWhisperJsonParser.parseTranscriptionJson(jsonWithProb)
        assertTrue(parsedWithProb.ok)
        assertNotNull(parsedWithProb.cues.first().confidence)
        assertEquals(0.88f, parsedWithProb.cues.first().confidence!!, 0.01f)
        assertEquals(0.92f, parsedWithProb.cues.first().words[0].confidence!!, 0.01f)
    }

    @Test
    fun `10-condition measurable Turkish ASR benchmark (WER, CER, proper nouns, punctuation, 2s-text vs 5s-audio onset)`() {
        data class ConditionCase(
            val id: String,
            val label: String,
            val rawAsr: String,
            val reference: String,
            val properNouns: List<String>,
            val customGlossary: List<String> = emptyList(),
            val ocrTerms: List<String> = emptyList(),
            val mode: TurkishSubtitleMode = TurkishSubtitleMode.FAITHFUL_SPOKEN,
            val rawStartMs: Long = 1_000L,
            val rawEndMs: Long = 3_500L,
            val trueSpeechOnsetMs: Long = 1_000L
        )

        val cases = listOf(
            ConditionCase("C01", "Temiz Stüdyo", "bugün yeni klip motorunu test ediyoruz", "Bugün yeni klip motorunu test ediyoruz.", emptyList()),
            ConditionCase("C02", "Hızlı Konuşma + Soru", "bunu daha önce denedinmi gerçekten çok hızlı", "Bunu daha önce denedin mi gerçekten çok hızlı?", emptyList()),
            ConditionCase("C03", "Örtüşen Konuşma", "hayır hayır bekle şimdi başlıyoruz", "Hayır bekle şimdi başlıyoruz.", emptyList(), mode = TurkishSubtitleMode.CLEAN_EDITED),
            ConditionCase("C04", "Oyun Odası + Gürültü", "Valorantta 120fps alıyormusun", "Valorant'ta 120 FPS alıyor musun?", listOf("Valorant", "FPS")),
            ConditionCase("C05", "Müzik Altlı Anlatım", "Türkiyede içerik üretimi hızla büyüyor", "Türkiye'de içerik üretimi hızla büyüyor.", listOf("Türkiye")),
            ConditionCase("C06", "Kısık Ses + Dolgu", "eee burada dikkat etmen gereken tek nokta bu", "Burada dikkat etmen gereken tek nokta bu.", emptyList(), mode = TurkishSubtitleMode.CLEAN_EDITED),
            ConditionCase("C07", "TR+EN Teknik Jargon", "vpn ile Thor ağına bağlanmak güvenli mi", "VPN ile Tor ağına bağlanmak güvenli mi?", listOf("VPN", "Tor")),
            ConditionCase("C08", "Özel İsim + SADECE Koruması", "SADECE Ash ve RAVNEX ekibi burada", "Sadece Ash ve RAVNEX ekibi burada.", listOf("Ash", "RAVNEX"), ocrTerms = listOf("SADECE", "RAVNEX")),
            ConditionCase(
                "C09", "2s Metin / 5s Ses Erken Başlangıç",
                "merhaba arkadaşlar yayına hoş geldiniz",
                "Merhaba arkadaşlar yayına hoş geldiniz.",
                emptyList(),
                rawStartMs = 2_000L,
                rawEndMs = 7_500L,
                trueSpeechOnsetMs = 5_000L
            ),
            ConditionCase("C10", "Sayı / Yüzde / Birim", "YouTubeda % 85 izlenme ve 4 k kalite hedefi var", "YouTube'da %85 izlenme ve 4K kalite hedefi var.", listOf("YouTube", "4K"))
        )

        val results = mutableListOf<AsrConditionBenchmarkResult>()
        for (c in cases) {
            var cue = SubtitleCue(
                id = "bench_${c.id}",
                originCueId = "bench_${c.id}",
                startMs = c.rawStartMs,
                endMs = c.rawEndMs,
                text = c.rawAsr
            )
            // Step 1: Context disambiguation (Tor vs Thor, SADECE OCR filter, etc.)
            cue = SubtitleContextDisambiguator.disambiguateCues(
                cues = listOf(cue),
                customGlossary = c.customGlossary,
                ocrContextTerms = c.ocrTerms
            ).first.single()
            // Step 2: V5 Turkish TDK Orthography
            cue = TurkishOrthographyEngine.applyToCues(listOf(cue), mode = c.mode, customGlossary = c.customGlossary).cues.single()
            // Step 3: Acoustic onset alignment (specifically proves C09: 2s ASR text vs 5s true audio speech onset!)
            if (c.trueSpeechOnsetMs > c.rawStartMs) {
                val windowMs = 50
                val totalBins = 200 // 10 seconds
                val rms = FloatArray(totalBins) { bin ->
                    val tMs = bin * windowMs.toLong()
                    if (tMs in c.trueSpeechOnsetMs..c.rawEndMs) 0.55f else 0.01f
                }
                val aligned = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(
                    cues = listOf(cue),
                    rmsEnvelope = rms,
                    windowMs = windowMs,
                    maxTimelineMs = 10_000L
                )
                cue = aligned.cues.single()
            }

            val wer = AsrBenchmarkEvaluator.computeWer(c.reference, cue.text)
            val cer = AsrBenchmarkEvaluator.computeCer(c.reference, cue.text)
            val properNounRate = AsrBenchmarkEvaluator.computeProperNounPreservation(c.properNouns, cue.text)
            val punctMatch = c.reference.last() == cue.text.last()
            val onsetDrift = abs(cue.startMs - c.trueSpeechOnsetMs)

            results += AsrConditionBenchmarkResult(c.id, c.label, wer, cer, properNounRate, punctMatch, onsetDrift)
            assertTrue("${c.id} (${c.label}) WER too high: $wer ('${cue.text}')", wer <= 0.10f)
            assertTrue("${c.id} (${c.label}) CER too high: $cer ('${cue.text}')", cer <= 0.08f)
            assertEquals("${c.id} proper noun preservation must be 1.0 ('${cue.text}')", 1.0f, properNounRate, 0.001f)
            assertTrue("${c.id} terminal punctuation mismatch: expected '${c.reference.last()}' got '${cue.text.last()}'", punctMatch)
            assertTrue("${c.id} onset drift too high: ${onsetDrift}ms (cue.startMs=${cue.startMs})", onsetDrift <= 220L)
        }
        assertEquals(10, results.size)
    }

    @Test
    fun `10 clips x 3 orderings x 2 aspects maintain zero cross-clip subtitle contamination`() {
        val fp = "fp_v5_10clip_matrix_abcdef123456"
        val rawSourceCues = SubtitleProvenanceEngine.assignStableCueIds(
            cues = (0 until 10).map { i ->
                val st = i * 30_000L + 1_000L
                val en = st + 18_000L
                SubtitleCue(startMs = st, endMs = en, text = "Klip ${i + 1} özgün konuşma metni burada yer alıyor.")
            },
            sourceFingerprint = fp
        )

        val baseClips = (0 until 10).map { i ->
            val st = i * 30_000L
            val en = st + 25_000L
            ClipCandidate(
                id = "clip_$i",
                sourceFingerprint = fp,
                index = i + 1,
                title = "Klip ${i + 1}",
                startMs = st,
                endMs = en,
                score = (95 - i * 3).toFloat(),
                reason = "Test",
                selectionSource = "AI"
            )
        }

        val orderModes = listOf(ClipOrderMode.RECOMMENDED, ClipOrderMode.CHRONOLOGICAL, ClipOrderMode.SHUFFLED)
        val aspects = listOf(VideoAspectRatio.VERTICAL_9_16, VideoAspectRatio.LANDSCAPE_16_9)

        for ((idx, orderMode) in orderModes.withIndex()) {
            val partMode = idx == 1
            val ordered = ClipOrderingEngine.applyOrderAndPartNumbers(
                clips = baseClips,
                orderMode = orderMode,
                enablePartNumbering = partMode,
                orderSeed = 12345L,
                seriesId = if (partMode) "series_10" else null
            )
            for (aspect in aspects) {
                for (clip in ordered) {
                    val sliced = SubtitleParser.sliceForClip(
                        globalCues = rawSourceCues,
                        clipStartMs = clip.startMs,
                        clipEndMs = clip.endMs
                    )
                    val verdict = SubtitleProvenanceEngine.validateClipSubtitleProvenance(
                        clip = clip.copy(aspectRatio = aspect, subtitles = sliced),
                        rawGlobalCues = rawSourceCues,
                        expectedSourceFingerprint = fp
                    )
                    assertTrue("Order=$orderMode part=$partMode aspect=$aspect clip=${clip.id} failed provenance: ${verdict.failureReason}", verdict.passed)
                    assertEquals(0, verdict.foreignCueCount)
                    assertEquals(1, sliced.size)
                    val origClipNum = clip.id.removePrefix("clip_").toInt() + 1
                    assertTrue(
                        "Expected cue for original Klip $origClipNum, got '${sliced.single().text}'",
                        sliced.single().text.contains("Klip $origClipNum ")
                    )
                }
            }
        }
    }

    @Test
    fun `strict maxSec merge boundary (20+25s merges under max60, NEVER under max30), framing trace, and 5 SEO angles per platform`() {
        // 1. Merge boundary proof: 20s + 25s = 45s (+1s gap = 46s)
        val seg1 = RawHighlightSegment("Giriş", 10_000L, 30_000L, 84f, "Konu başlangıcı", "AI")
        val seg2 = RawHighlightSegment("Sonuç", 31_000L, 56_000L, 88f, "Konu kapanışı", "AI")
        val cues = listOf(
            SubtitleCue(startMs = 10_000L, endMs = 30_000L, text = "Bugün yeni kamera ayarlarını adım adım anlatıyorum."),
            SubtitleCue(startMs = 31_000L, endMs = 56_000L, text = "Sonuç olarak bu kamera ayarlarıyla çok daha net görüntü alıyoruz.")
        )

        val mergedUnder60 = HighlightSelectionMath.mergeAdjacentRelatedSegments(
            segments = listOf(seg1, seg2),
            cues = cues,
            minSec = 10,
            maxSec = 60,
            sourceDurationMs = 120_000L
        )
        assertEquals("20s + 25s related segments MUST merge into 1 clip under maxSec=60!", 1, mergedUnder60.size)
        assertTrue(mergedUnder60.single().endMs - mergedUnder60.single().startMs in 44_000L..60_000L)

        val notMergedUnder30 = HighlightSelectionMath.mergeAdjacentRelatedSegments(
            segments = listOf(seg1, seg2),
            cues = cues,
            minSec = 10,
            maxSec = 30,
            sourceDurationMs = 120_000L
        )
        assertEquals("20s + 25s MUST NOT merge when maxSec=30!", 2, notMergedUnder30.size)

        // 2. FramingDecisionTrace + Split OFF / Webcam OFF / GAME_ONLY / Blur OFF policy preservation
        val policyAllOff = LayoutPolicy.resolve(
            SmartCropSettings(
                splitPreference = SplitPreference.DISABLED,
                gamingWebcamPreference = GamingWebcamPreference.OFF,
                gamingPanelStyle = GamingPanelStyle.GAME_ONLY,
                blurPolicy = BlurPolicy.DISABLED
            )
        )
        assertFalse("Split OFF MUST be honored!", policyAllOff.allowMultiPanel)
        assertFalse("GAME_ONLY / Webcam OFF MUST disable webcam panel!", policyAllOff.allowGamingWebcamPanel)
        assertFalse("Blur OFF MUST be honored!", policyAllOff.allowBlurBackground)

        val trace = FramingDecisionTrace(
            requestedMode = CropMode.SMART_AUTO,
            effectiveMode = CropMode.GAMING_FACECAM,
            actualRenderedMode = CropMode.FACE_TRACK,
            fallbackReason = "GAME_ONLY seçili olduğu için webcam paneli kapatıldı",
            roiConfidence = 0.87f,
            roiSource = "AUTO"
        )
        val summary = trace.toSummaryTr()
        assertTrue(summary.contains("İstenen:") && summary.contains("Etkin:") && summary.contains("Render:"))
        assertTrue(summary.contains("%87"))

        // 3. SEO >= 5 genuinely distinct grounded angles across ALL 7 TargetPlatform values in TR & EN!
        val richClip = ClipCandidate(
            id = "seo_v5_all_platforms",
            index = 1,
            title = "POCO X8 Pro 60 FPS Klip Ayarı",
            startMs = 0L,
            endMs = 42_000L,
            score = 89f,
            reason = "Net anlatım ve somut ayar",
            selectionSource = "AI",
            subtitles = listOf(
                SubtitleCue(startMs = 0L, endMs = 18_000L, text = "Telefon üzerinden 1080p 60 FPS klip üretmek için doğru bitrate seçimi çok önemlidir."),
                SubtitleCue(startMs = 18_500L, endMs = 40_000L, text = "İkinci adımda altyazı zamanlamasını sese kilitleyerek akıcı sonuç alırsınız.")
            )
        )
        for (platform in TargetPlatform.entries) {
            for (lang in listOf(LanguageOption.TURKISH, LanguageOption.ENGLISH)) {
                val pkg = SeoGenerator.buildLocalFallback(richClip, platform, lang, maxAlternatives = 5)
                assertEquals(
                    "Platform ${platform.id} ($lang) MUST produce 5 distinct natural alternative titles (got ${pkg.alternativeTitles})",
                    5,
                    pkg.alternativeTitles.size
                )
                assertEquals(5, pkg.alternativeTitles.map { it.lowercase() }.distinct().size)
                val qc = SeoStudioEngine.validateSeoPackage(pkg, richClip)
                assertTrue("SEO QC failed for ${platform.id} ($lang): ${qc.issues}", qc.passed)
            }
        }
    }
}

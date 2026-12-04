package com.ravnex.clip

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.AiHighlightProposal
import com.ravnex.clip.ai.HighlightEvidenceBuilder
import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.ai.ModelCatalogParser
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.VideoSegmentInput
import com.ravnex.clip.ml.OcrTimelineEvent
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.subtitle.SubtitleContextDisambiguator
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.DeviceCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * V4.5.2 Step 5 Regression Suite (§7, §8, §9):
 *  - >= 3 distinct non-overlapping 10–60s clips with sentence-boundary snapping & OCR/motion silent-gaming boost
 *  - HighlightEvidenceBuilder 3-frame strip times & OCR/motion evidence JSON
 *  - ModelCatalogParser video capabilities & strict opt-in cloud video upload consent guard
 *  - Tor/VPN & multi-word custom glossary disambiguation with Marvel/Thor anti-context + zero timestamp shift
 *  - 922+ cues & 44600/44680 tail-boundary slicing stability
 *  - Honest CFR frame-duplication warning + 26 presets + 12 languages + 13 strings.xml locale key parity
 */
class ClipSelectionAndSubtitleRegressionTest {

    @Test
    fun offlineHighlights_selectsThreeDistinctNonOverlappingClips_withOcrMotionBoostAndSentenceSnap() {
        val durationMs = 240_000L // 4 minutes
        val windowMs = 250
        val numBins = (durationMs / windowMs).toInt()
        val rms = FloatArray(numBins) { i ->
            val sec = i * 0.25f
            when {
                sec in 18f..45f -> 0.55f + (i % 4) * 0.08f   // Topic 1: strong speech
                sec in 95f..125f -> 0.08f                    // Topic 2: silent gaming victory burst (OCR + motion!)
                sec in 165f..205f -> 0.52f + (i % 5) * 0.07f // Topic 3: strong debate payoff
                else -> 0.06f
            }
        }
        val pauses = listOf(17_800L, 45_200L, 94_800L, 125_200L, 164_800L, 205_200L)
        val cuts = listOf(18_000L, 45_500L, 95_000L, 125_500L, 165_000L, 205_500L)

        // Silent gaming victory/ace OCR events + high visual motion in 95s..125s!
        val ocrEvents = listOf(
            OcrTimelineEvent(ptsUs = 98_000_000L, eventType = "kill_feed", label = "TRIPLE KILL", weight = 0.85f),
            OcrTimelineEvent(ptsUs = 118_000_000L, eventType = "victory", label = "VICTORY", weight = 0.95f)
        )
        val motionScores = (0 until 240).map { s ->
            val tMs = s * 1000L
            val m = if (s in 96..123) 0.42f else 0.04f
            tMs to m
        }

        // Complete Turkish sentences aligned around Topic 1 and Topic 3
        val cues = listOf(
            SubtitleCue(startMs = 14_000L, endMs = 17_600L, text = "Önceki konu burada bitti."),
            SubtitleCue(startMs = 18_200L, endMs = 25_000L, text = "Şimdi en önemli taktiği anlatıyorum."),
            SubtitleCue(startMs = 25_200L, endMs = 35_000L, text = "İkinci aşamada rakibi şaşırtmak gerekiyor."),
            SubtitleCue(startMs = 35_200L, endMs = 44_800L, text = "Böylece tüm turu tek hamlede kazanıyoruz."),
            SubtitleCue(startMs = 45_400L, endMs = 50_000L, text = "Ve bir sonraki konuya geçelim."),
            SubtitleCue(startMs = 165_200L, endMs = 178_000L, text = "Bu büyük hatayı herkes en başta yapıyor."),
            SubtitleCue(startMs = 178_400L, endMs = 192_000L, text = "Oysa doğru ayarla hız iki katına çıkıyor."),
            SubtitleCue(startMs = 192_400L, endMs = 204_800L, text = "Sonuç gerçekten inanılmaz oldu!")
        )

        val selected = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durationMs,
            minSec = 15,
            maxSec = 55,
            requestedCount = 3,
            rmsEnvelope = rms,
            windowMs = windowMs,
            pauseTimestampsMs = pauses,
            sceneCutTimestampsMs = cuts,
            contentType = VideoContentType.GAMING,
            ocrEvents = ocrEvents,
            motionScoresByMs = motionScores,
            cues = cues
        )

        assertEquals("Must produce exactly 3 distinct clips on 4-minute source", 3, selected.size)
        for (seg in selected) {
            val durSec = (seg.endMs - seg.startMs) / 1000.0
            assertTrue("Clip duration must be in [15..55]s (got $durSec)", durSec in 15.0..55.0)
        }
        // Strictly non-overlapping
        for (i in 0 until selected.lastIndex) {
            assertTrue(
                "Clips must not overlap (${selected[i].endMs} vs ${selected[i + 1].startMs})",
                selected[i + 1].startMs >= selected[i].endMs - 100L
            )
        }
        // Silent gaming OCR+motion burst (95s..125s) MUST be discovered among the top 3!
        assertTrue(
            "Silent high-action OCR+motion gaming burst (95-125s) must be selected (got ${selected.map { "${it.startMs / 1000}..${it.endMs / 1000}" }})",
            selected.any { it.startMs <= 105_000L && it.endMs >= 115_000L }
        )

        // Direct visualEventFactor check: OCR+motion window beats static window cleanly
        val evtActive = HighlightSelectionMath.visualEventFactor(95_000L, 125_000L, ocrEvents, motionScores)
        val evtStatic = HighlightSelectionMath.visualEventFactor(50_000L, 80_000L, ocrEvents, motionScores)
        assertTrue("OCR+motion window ($evtActive) must strongly outscore static window ($evtStatic)", evtActive > evtStatic + 45f)
    }

    @Test
    fun evidenceBuilder_modelCapabilities_andCloudVideoConsentGate_workHonestAndStrict() {
        val times = HighlightEvidenceBuilder.stripSampleTimesMs(10_000L, 40_000L)
        assertEquals(3, times.size)
        assertTrue(times[0] < times[1] && times[1] < times[2])
        assertTrue(times.all { it in 10_000L..40_000L })

        val cand = AiHighlightProposal("Büyük Zafer", 10_000L, 40_000L, 91f, "Güçlü final", "hook")
        val json = HighlightEvidenceBuilder.buildCandidateEvidenceJson(
            candidates = listOf(cand),
            ocrEvents = listOf(OcrTimelineEvent(35_000_000L, "victory", "VICTORY", 0.9f)),
            motionScoresByMs = listOf(10_000L to 0.05f, 25_000L to 0.35f, 50_000L to 0.04f, 70_000L to 0.05f)
        )
        assertEquals(1, json.length())
        val obj = json.getJSONObject(0)
        assertEquals(1, obj.getInt("id"))
        assertEquals("yüksek", obj.getString("motion"))
        assertEquals(1, obj.getJSONArray("screenEvents").length())

        // Model capabilities honesty: ONLY Gemini 2.0+ Flash/Pro claim native video input!
        assertTrue(ModelCatalogParser.inferCapabilities(Provider.GEMINI, "gemini-2.5-flash").supportsVideo)
        assertTrue(ModelCatalogParser.inferCapabilities(Provider.GEMINI, "gemini-2.0-pro-exp").supportsVideo)
        assertFalse(ModelCatalogParser.inferCapabilities(Provider.GEMINI, "gemini-1.5-flash").supportsVideo)
        assertFalse(ModelCatalogParser.inferCapabilities(Provider.OPENAI, "gpt-4o").supportsVideo)
        assertFalse(ModelCatalogParser.inferCapabilities(Provider.CLAUDE, "claude-3-7-sonnet").supportsVideo)
        assertFalse(ModelCatalogParser.inferCapabilities(Provider.GROQ, "llama-3.3-70b-versatile").supportsVideo)

        // Cloud video upload consent gate: default OFF MUST throw IllegalArgumentException!
        val orch = AIOrchestrator(keyProvider = { null })
        var threwConsentError = false
        try {
            orch.completeWithVideo(
                prompt = "test",
                segments = listOf(VideoSegmentInput(File("dummy.mp4"))),
                userConsentedCloudVideoUpload = false
            )
        } catch (e: IllegalArgumentException) {
            threwConsentError = true
        }
        assertTrue("completeWithVideo MUST refuse execution when userConsentedCloudVideoUpload == false", threwConsentError)
    }

    @Test
    fun subtitleContextDisambiguator_fixesTorVpnAndMultiWordGlossary_preservesMarvelThorAndExactTimestamps() {
        val w1 = listOf(
            SubtitleWord("VPN", 1000L, 1400L),
            SubtitleWord("ile", 1410L, 1700L),
            SubtitleWord("Thor", 1710L, 2100L),
            SubtitleWord("ağına", 2110L, 2600L),
            SubtitleWord("ve", 2610L, 2800L),
            SubtitleWord("thor'un", 2810L, 3300L),
            SubtitleWord("gizliliğine", 3310L, 4000L),
            SubtitleWord("baktık.", 4010L, 4500L)
        )
        val vpnCues = listOf(
            SubtitleCue(startMs = 1000L, endMs = 4500L, text = "VPN ile Thor ağına ve thor'un gizliliğine baktık.", words = w1, hasRealWordTimestamps = true),
            SubtitleCue(startMs = 4600L, endMs = 8000L, text = "tor browser'ı poco x8 pro'da ravnex ile denedik.")
        )
        val glossary = SubtitleContextDisambiguator.parseCustomGlossary("Tor Browser, POCO X8 Pro, RAVNEX")
        val (fixed, count) = SubtitleContextDisambiguator.disambiguateCues(vpnCues, customGlossary = glossary)
        assertTrue("Expected >= 3 fixes (got $count)", count >= 3)
        assertEquals("VPN ile Tor ağına ve Tor'un gizliliğine baktık.", fixed[0].text)
        assertEquals("Tor Browser'ı POCO X8 Pro'da RAVNEX ile denedik.", fixed[1].text)
        // Exact timestamp preservation on cue and every single word!
        assertEquals(1000L, fixed[0].startMs)
        assertEquals(4500L, fixed[0].endMs)
        assertEquals(w1.size, fixed[0].words.size)
        fixed[0].words.forEachIndexed { idx, fw ->
            assertEquals(w1[idx].startMs, fw.startMs)
            assertEquals(w1[idx].endMs, fw.endMs)
        }
        assertEquals("Tor", fixed[0].words[2].text)
        assertEquals("Tor'un", fixed[0].words[5].text)

        // Anti-context protection: Marvel / Odin / çekiç MUST keep "Thor" untouched!
        val marvelCues = listOf(
            SubtitleCue(startMs = 1000L, endMs = 4000L, text = "Marvel evreninde Thor çekicini salladı ve Odin izledi."),
            SubtitleCue(startMs = 4100L, endMs = 7000L, text = "Asgard ağında güvenlik konuşulsa bile Thor aynı kaldı.")
        )
        val (marvelOut, marvelFixes) = SubtitleContextDisambiguator.disambiguateCues(marvelCues)
        assertEquals("Marvel/Odin anti-context must NEVER replace Thor with Tor!", 0, marvelFixes)
        assertTrue(marvelOut[0].text.contains("Thor"))
        assertTrue(marvelOut[1].text.contains("Thor"))
    }

    @Test
    fun subtitle922PlusCues_and44600TailCrashBoundary_areFastAndCrashFree() {
        // 1000 cues spanning ~35 minutes + exact 44600/44680 tail edge condition
        val cues = (0 until 1000).map { i ->
            val st = i * 2000L
            val en = st + 1800L
            SubtitleCue(startMs = st, endMs = en, text = "VPN gizlilik satırı $i: Thor bağlantısı test edildi.")
        } + SubtitleCue(startMs = 44_520L, endMs = 44_680L, text = "Son milisaniye taşma testi.")

        val t0 = System.nanoTime()
        val sliced = SubtitleParser.sliceForClip(cues, 0L, 44_600L)
        val (disambig, _) = SubtitleContextDisambiguator.disambiguateCues(sliced)
        val safe = SubtitleParser.enforceNonOverlapping(disambig)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertTrue("Expected sliced cues non-empty", safe.isNotEmpty())
        assertTrue("Clip-scoped disambiguation + overlap guard must complete fast (< 500ms, took ${elapsedMs}ms)", elapsedMs < 500L)
        for (i in safe.indices) {
            val c = safe[i]
            assertTrue("Cue must satisfy 0 <= start < end <= 44600 (got ${c.startMs}..${c.endMs})", c.startMs >= 0L && c.endMs > c.startMs && c.endMs <= 44_600L)
            assertFalse("Thor in VPN context must be corrected to Tor", c.text.contains("Thor"))
            if (i > 0) {
                assertTrue("No overlapping cues permitted", c.startMs >= safe[i - 1].endMs)
            }
        }
    }

    @Test
    fun renderHonesty_cfrDuplicationWarning_26Presets_12Languages_and13LocaleParity() {
        // 1. CFR frame-duplication honesty when target FPS > source FPS (no fake interpolation!)
        val warns = DeviceCapabilities.qualityWarningsForFormat(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 30f,
            aspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16),
            targetRes = ResolutionPreset.FHD_1080P,
            targetFps = FpsOption.FPS_60
        )
        assertTrue(
            "30 FPS -> 60 FPS must warn honestly about CFR frame duplication (got $warns)",
            warns.any { it.contains("CFR") && it.contains("kare tekrarıyla") && it.contains("interpolasyon") }
        )

        // 2. Preserve all 26 subtitle presets & 12 target languages (+ NONE = 13 entries)
        assertEquals("Must preserve all 26 subtitle style presets", 26, SubtitlePreset.entries.size)
        val activeLangs = LanguageOption.entries.filter { it != LanguageOption.NONE }
        assertEquals("Must preserve all 12 languages", 12, activeLangs.size)
        assertTrue("Arabic RTL preserved", activeLangs.any { it.code == "ar" && it.isRtl })
        assertTrue("CJK (zh, ja, ko) preserved", activeLangs.count { it.isCjk } == 3)

        // 3. Verify all 13 strings.xml resource files exist and share full key parity with default values/strings.xml
        val resRoot = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("native-android/app/src/main/res")
        ).first { it.isDirectory }
        val stringFiles = resRoot.listFiles { f -> f.isDirectory && f.name.startsWith("values") }
            .orEmpty()
            .mapNotNull { dir -> File(dir, "strings.xml").takeIf { it.isFile } }
            .sortedBy { it.parentFile.name }
        assertTrue("Expected >= 13 strings.xml locale packs (found ${stringFiles.size})", stringFiles.size >= 13)

        fun parseKeys(xml: File): Set<String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
            val nodes = doc.getElementsByTagName("string")
            return (0 until nodes.length).map { nodes.item(it).attributes.getNamedItem("name").nodeValue }.toSet()
        }
        val baseKeys = parseKeys(File(resRoot, "values/strings.xml"))
        assertTrue("Base strings.xml must have keys", baseKeys.size >= 20)
        for (sf in stringFiles) {
            val keys = parseKeys(sf)
            val missing = baseKeys - keys
            assertTrue("Locale ${sf.parentFile.name}/strings.xml missing keys: $missing", missing.isEmpty())
        }
    }
}

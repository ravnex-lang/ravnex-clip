package com.ravnex.clip

import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleOutputMode
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.subtitle.SubtitleContextDisambiguator
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleTimingEngine
import com.ravnex.clip.subtitle.TimelineClockMapper
import com.ravnex.clip.video.AudioExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * V4.8 P0 Subtitle Timing, Acoustic Onset Alignment, Multi-FPS/VFR Sync, Audio PTS/DSP & Real FFmpeg Pixel Verification.
 *
 * Directly targets and quantitatively measures the V4.7 field bug:
 *  - Speech starts at ~5.0s, but ASR emits early first cue/word at ~2.0s that hangs silently until speech begins.
 */
class V48SubtitleTimingAndSyncTest {

    private fun resolveFixture(name: String): File {
        val candidates = listOf(
            File("../verification/fixtures/$name"),
            File("../../verification/fixtures/$name"),
            File("verification/fixtures/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Fixture $name not found (cwd=${File(".").absolutePath})")
    }

    /**
     * Builds the exact required 18-second acoustic RMS envelope (50 ms bins = 360 bins):
     *  - 0.0–5.0s: quiet room noise floor (~0.015)
     *  - 5.0–8.0s: active speech (~0.62..0.82)
     *  - 8.0–12.0s: silence (~0.015)
     *  - 12.0–15.0s: active speech (~0.58..0.78)
     *  - 15.0–18.0s: silent outro (~0.014)
     */
    private fun buildExactFieldScenarioEnvelope(windowMs: Int = 50): FloatArray {
        val totalBins = 18_000 / windowMs
        return FloatArray(totalBins) { i ->
            val tMs = i * windowMs
            when {
                tMs in 5_000 until 8_000 -> 0.65f + ((i % 4) * 0.04f)
                tMs in 12_000 until 15_000 -> 0.60f + ((i % 3) * 0.05f)
                else -> 0.014f + ((i % 2) * 0.002f)
            }
        }
    }

    @Test
    fun v48FixesEarlyFirstWordStretchAndPreOnsetGhostWhileKeepingZeroDriftAfterSpeechStarts() {
        val windowMs = 50
        val envelope = buildExactFieldScenarioEnvelope(windowMs)

        // Scenario A: Whisper DTW stretched-first-word artifact (w0 = 2.0s..5.35s while speech actually starts at 5.0s!)
        // PLUS second cue with trailing silence hold extending into 15–18s silent outro + deep-silence ghost at 9.5s.
        val rawCuesStretched = listOf(
            SubtitleCue(
                id = "c1",
                startMs = 2_000L,
                endMs = 8_000L,
                text = "Merhaba bugün harika bir şey deniyoruz",
                words = listOf(
                    SubtitleWord("Merhaba", 2_000L, 5_350L),
                    SubtitleWord("bugün", 5_400L, 5_850L),
                    SubtitleWord("harika", 5_900L, 6_400L),
                    SubtitleWord("bir", 6_450L, 6_700L),
                    SubtitleWord("şey", 6_750L, 7_150L),
                    SubtitleWord("deniyoruz", 7_200L, 7_950L)
                ),
                hasRealWordTimestamps = true
            ),
            SubtitleCue(
                id = "ghost_mid",
                startMs = 9_400L,
                endMs = 10_200L,
                text = "Altyazı",
                words = listOf(SubtitleWord("Altyazı", 9_400L, 10_200L)),
                hasRealWordTimestamps = true
            ),
            SubtitleCue(
                id = "c2",
                startMs = 12_000L,
                endMs = 17_200L, // trailing 2.2s silent hold into outro!
                text = "Sonuç gerçekten çok net görünüyor",
                words = listOf(
                    SubtitleWord("Sonuç", 12_020L, 12_550L),
                    SubtitleWord("gerçekten", 12_600L, 13_300L),
                    SubtitleWord("çok", 13_350L, 13_650L),
                    SubtitleWord("net", 13_700L, 14_100L),
                    SubtitleWord("görünüyor", 14_150L, 14_950L)
                ),
                hasRealWordTimestamps = true
            )
        )

        // BEFORE (V4.7 raw): ghost cue visible at t=2.0s with ~3000 ms early onset error!
        val v47EarlyErrorMs = 5_000L - rawCuesStretched.first().startMs
        assertNotNull("V4.7 raw baseline reproduces ghost subtitle at 2.0s", SubtitleLayoutMath.findActiveCue(rawCuesStretched, 2_000L))

        val report = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(
            cues = rawCuesStretched,
            rmsEnvelope = envelope,
            windowMs = windowMs,
            maxTimelineMs = 18_000L,
            hasAudioSpeechEnergy = true
        )

        val aligned = report.cues
        assertEquals("Deep-silence ghost cue at 9.5s must be removed cleanly", 2, aligned.size)
        assertEquals(1, report.ghostCuesRemoved)
        assertTrue("Stretched first word must be fixed", report.stretchedFirstWordsFixed >= 1)
        assertTrue("Trailing silent hold in outro must be trimmed", report.trailingSilenceHoldsTrimmed >= 1)

        val c1 = aligned[0]
        val c2 = aligned[1]
        val v48OnsetErrorMs = abs(c1.startMs - 5_000L)
        println(
            "[V4.8 BENCHMARK subtitle_onset] v47EarlyError=${v47EarlyErrorMs}ms -> v48Error=${v48OnsetErrorMs}ms " +
                "(c1.start=${c1.startMs}ms, c2.end=${c2.endMs}ms, ghostRemoved=${report.ghostCuesRemoved})"
        )

        // Strict P0 acceptance criteria:
        assertNull("ZERO subtitle visible during 0–4.5s silence (t=2.0s)", SubtitleLayoutMath.findActiveCue(aligned, 2_000L))
        assertNull("ZERO subtitle visible at t=4.2s", SubtitleLayoutMath.findActiveCue(aligned, 4_200L))
        assertTrue("Aligned first onset (${c1.startMs}ms) must be within [-200ms, +250ms] of 5000ms", c1.startMs in 4_800L..5_250L)
        assertEquals("Cue startMs must match word[0].startMs exactly", c1.words.first().startMs, c1.startMs)
        val wordHighlightStyle = SubtitleStyle(wordHighlightAnimation = true)
        assertEquals("Zero highlight before word[0].startMs", -1, SubtitleLayoutMath.resolveActiveWordIndex(c1, wordHighlightStyle, 2_000L))
        assertEquals("Word 0 active immediately at speech onset 5.05s", 0, SubtitleLayoutMath.resolveActiveWordIndex(c1, wordHighlightStyle, 5_050L))

        // Post-onset words (w1..w5) MUST have 0 ms drift!
        for (k in 1 until c1.words.size) {
            assertEquals("Post-onset word #$k startMs must have 0ms drift", rawCuesStretched[0].words[k].startMs, c1.words[k].startMs)
            assertEquals("Post-onset word #$k endMs must have 0ms drift", rawCuesStretched[0].words[k].endMs, c1.words[k].endMs)
        }

        // Silence 8–12s and silent outro 15–18s must have ZERO ghost captions
        assertNull("ZERO subtitle during 8–12s silence (t=9.8s)", SubtitleLayoutMath.findActiveCue(aligned, 9_800L))
        assertNotNull("Second segment visible at t=12.5s", SubtitleLayoutMath.findActiveCue(aligned, 12_500L))
        assertTrue("Trailing silent hold trimmed cleanly near 15.0s (got ${c2.endMs}ms)", c2.endMs <= 15_450L)
        assertNull("ZERO subtitle during 15–18s silent outro (t=16.5s)", SubtitleLayoutMath.findActiveCue(aligned, 16_500L))
    }

    @Test
    fun v48FixesPreOnsetEarlyWordAndSegmentOnlyEarlyStart() {
        val windowMs = 50
        val envelope = buildExactFieldScenarioEnvelope(windowMs)

        // Scenario B: Word 0 placed completely BEFORE speech onset (2.0s..2.5s) while w1..w3 sit at 5.05s..7.8s!
        val preOnsetWordCue = listOf(
            SubtitleCue(
                id = "pre_w0",
                startMs = 2_000L,
                endMs = 7_800L,
                text = "Şimdi önemli noktaya geçelim",
                words = listOf(
                    SubtitleWord("Şimdi", 2_000L, 2_500L),
                    SubtitleWord("önemli", 5_150L, 5_900L),
                    SubtitleWord("noktaya", 5_950L, 6_800L),
                    SubtitleWord("geçelim", 6_850L, 7_800L)
                ),
                hasRealWordTimestamps = true
            )
        )
        val repB = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(preOnsetWordCue, envelope, windowMs, 18_000L, true)
        val fixedB = repB.cues.single()
        assertNull("No ghost cue at 2.0s for Case 2B", SubtitleLayoutMath.findActiveCue(repB.cues, 2_000L))
        assertTrue("Case 2B aligned near 5.0s (got ${fixedB.startMs}ms)", fixedB.startMs in 4_800L..5_250L)
        assertEquals("Word 1 untouched (0ms drift)", 5_150L, fixedB.words[1].startMs)
        assertEquals("Word 2 untouched (0ms drift)", 5_950L, fixedB.words[2].startMs)

        // Scenario C: Segment-only ASR cue (hasRealWordTimestamps=false, e.g. Gemini or SRT) starting at 2.0s..7.9s
        val segOnly = listOf(
            SubtitleCue(
                id = "seg_only",
                startMs = 2_000L,
                endMs = 7_900L,
                text = "Segment düzeyinde erken başlayan satır",
                words = emptyList(),
                hasRealWordTimestamps = false
            )
        )
        val repC = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(segOnly, envelope, windowMs, 18_000L, true)
        val fixedC = repC.cues.single()
        assertEquals(1, repC.earlySegmentOnsetsFixed)
        assertNull("No ghost cue at 2.0s for segment-only cue", SubtitleLayoutMath.findActiveCue(repC.cues, 2_000L))
        assertTrue("Segment-only onset aligned near 5.0s (got ${fixedC.startMs}ms)", fixedC.startMs in 4_800L..5_250L)
    }

    @Test
    fun timelineClockMapperAndSliceForClipKeepNonZeroOffsetAndPageZeroStrictlySynced() {
        val mapper = TimelineClockMapper(clipStartMs = 42_000L, clipEndMs = 60_000L, sourcePtsOriginMs = 150L)
        assertEquals(42_000L, mapper.rawContainerPtsUsToSourceMs(42_150_000L))
        assertEquals(0L, mapper.sourceToClipMs(mapper.rawContainerPtsUsToSourceMs(42_150_000L)))
        assertEquals(5_000L, mapper.sourceToClipMs(47_000L))
        assertEquals(47_000L, mapper.clipToSourceMs(5_000L))

        // Cue inside [42s..60s] whose cue.startMs was erroneously 44s while word[0].startMs is 47s
        val globalCues = listOf(
            SubtitleCue(
                id = "offset_cue",
                startMs = 44_000L,
                endMs = 50_000L,
                text = "Kırk ikinci saniyeden sonra başlayan konuşma",
                words = listOf(
                    SubtitleWord("Kırk", 47_000L, 47_500L),
                    SubtitleWord("ikinci", 47_550L, 48_100L),
                    SubtitleWord("saniyeden", 48_150L, 48_800L),
                    SubtitleWord("sonra", 48_850L, 49_300L),
                    SubtitleWord("başlayan", 49_350L, 49_650L),
                    SubtitleWord("konuşma", 49_700L, 50_000L)
                ),
                hasRealWordTimestamps = true
            )
        )
        val sliced = SubtitleParser.sliceForClip(globalCues, clipStartMs = 42_000L, clipEndMs = 60_000L)
        assertEquals(1, sliced.size)
        // Even though the cue wasn't partially clipped, sliceForClip MUST sync startMs to word[0].startMs (5000ms, NOT 2000ms)!
        assertEquals(5_000L, sliced[0].startMs)
        assertNull("Zero ghost cue at clip t=2.0s after sliceForClip", SubtitleLayoutMath.findActiveCue(sliced, 2_000L))
        assertNotNull("Cue active at clip t=5.1s", SubtitleLayoutMath.findActiveCue(sliced, 5_100L))

        // Pagination page 0 MUST also anchor on pageWords.first().startMs!
        val paginated = SubtitleLayoutMath.paginateCuesByPixelWidth(
            cues = sliced,
            safeWidth = 420f,
            maxLines = 1,
            measureWidth = { it.length * 22f }
        )
        assertTrue(paginated.isNotEmpty())
        assertEquals(5_000L, paginated.first().startMs)
    }

    @Test
    fun multiFpsVfrAndAllFourModesAndAllTwentySixPresetsKeepExactTimelineParity() {
        val cues = listOf(
            SubtitleCue(
                id = "m1",
                startMs = 5_000L,
                endMs = 8_000L,
                text = "Bugün hızlı test yapıyoruz",
                translatedText = "Today we run a fast test",
                words = listOf(
                    SubtitleWord("Bugün", 5_000L, 5_700L),
                    SubtitleWord("hızlı", 5_750L, 6_400L),
                    SubtitleWord("test", 6_450L, 7_100L),
                    SubtitleWord("yapıyoruz", 7_150L, 8_000L)
                ),
                hasRealWordTimestamps = true
            ),
            SubtitleCue(
                id = "m2",
                startMs = 12_000L,
                endMs = 15_000L,
                text = "İkinci bölüm de senkron",
                translatedText = "The second part is synced too",
                words = listOf(
                    SubtitleWord("İkinci", 12_000L, 12_700L),
                    SubtitleWord("bölüm", 12_750L, 13_400L),
                    SubtitleWord("de", 13_450L, 13_900L),
                    SubtitleWord("senkron", 13_950L, 15_000L)
                ),
                hasRealWordTimestamps = true
            )
        )

        // SRT & VTT roundtrip exact timestamp parity with findActiveCue across 24/30/45/60/120 FPS + VFR
        val srt = SubtitleParser.toSrt(cues)
        val parsedBack = SubtitleParser.parseSrt(srt)
        assertEquals(cues.size, parsedBack.size)
        for (i in cues.indices) {
            assertEquals(cues[i].startMs, parsedBack[i].startMs)
            assertEquals(cues[i].endMs, parsedBack[i].endMs)
        }
        val fpsList = listOf(24.0, 30.0, 45.0, 60.0, 120.0)
        for (fps in fpsList) {
            val stepMs = 1000.0 / fps
            var t = 0.0
            while (t <= 18_000.0) {
                val tMs = t.toLong()
                val activeOrig = SubtitleLayoutMath.findActiveCue(cues, tMs)?.id
                val activeSrt = SubtitleLayoutMath.findActiveCue(parsedBack, tMs)?.id
                assertEquals("SRT vs render active cue mismatch at fps=$fps t=${tMs}ms", activeOrig != null, activeSrt != null)
                t += stepMs
            }
        }
        // VFR uneven timestamps
        val vfrTimes = longArrayOf(0L, 1983L, 4960L, 5012L, 6103L, 8044L, 11990L, 12051L, 14950L, 15100L, 17900L)
        for (tMs in vfrTimes) {
            assertEquals(
                SubtitleLayoutMath.findActiveCue(cues, tMs) != null,
                SubtitleLayoutMath.findActiveCue(parsedBack, tMs) != null
            )
        }

        // All 4 SubtitleOutputModes + all 26 SubtitlePresets
        assertEquals(26, SubtitlePreset.entries.size)
        val targetOnlyStyle = SubtitleStyle().withOutputMode(SubtitleOutputMode.TARGET_ONLY)
        assertEquals(
            "Word highlight MUST be disabled in TARGET_ONLY translated mode",
            -1,
            SubtitleLayoutMath.resolveActiveWordIndex(cues[0], targetOnlyStyle, 5_500L)
        )
        for (mode in SubtitleOutputMode.entries) {
            val st = SubtitleStyle().withOutputMode(mode)
            assertEquals(mode, st.outputMode)
        }
        for (preset in SubtitlePreset.entries) {
            val st = SubtitleStyle().withPreset(preset)
            assertEquals(preset, st.preset)
            assertEquals(-1, SubtitleLayoutMath.resolveActiveWordIndex(cues[0], st, 2_000L))
        }
    }

    @Test
    fun preservesQuietLowVadSpeechAndShortPausesWithoutDeletingValidSubtitles() {
        val windowMs = 50
        // Very quiet speech (0.018) across 0..10s: uncertain low-VAD must NOT delete longer ASR cues!
        val quietEnvelope = FloatArray(200) { 0.016f }
        val longQuietCue = listOf(
            SubtitleCue(
                id = "quiet_long",
                startMs = 1_000L,
                endMs = 5_800L,
                text = "Çok kısık sesle konuşulan önemli bir açıklama cümlesi",
                words = listOf(
                    SubtitleWord("Çok", 1_000L, 1_500L),
                    SubtitleWord("kısık", 1_550L, 2_100L),
                    SubtitleWord("sesle", 2_150L, 2_800L),
                    SubtitleWord("konuşulan", 2_850L, 3_600L),
                    SubtitleWord("önemli", 3_650L, 4_200L),
                    SubtitleWord("bir", 4_250L, 4_550L),
                    SubtitleWord("açıklama", 4_600L, 5_200L),
                    SubtitleWord("cümlesi", 5_250L, 5_800L)
                ),
                hasRealWordTimestamps = true
            )
        )
        val repQuiet = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(longQuietCue, quietEnvelope, windowMs, 10_000L, true)
        assertEquals("Long quiet ASR cue MUST be preserved, never deleted!", 1, repQuiet.cues.size)
        assertEquals(1, repQuiet.uncertainLowVadCuesPreserved)

        // Short 220ms natural pause inside continuous speech -> zero flicker/drop
        val continuousEnv = FloatArray(200) { i ->
            val tMs = i * windowMs
            if (tMs in 2_400 until 2_620) 0.02f else 0.65f
        }
        val twoNaturalCues = listOf(
            SubtitleCue("n1", 500L, 2_400L, "İlk cümle doğal akıyor", hasRealWordTimestamps = false),
            SubtitleCue("n2", 2_620L, 4_500L, "İkinci cümle kısa duraklamadan sonra", hasRealWordTimestamps = false)
        )
        val repPause = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(twoNaturalCues, continuousEnv, windowMs, 10_000L, true)
        assertEquals(2, repPause.cues.size)
        assertEquals(500L, repPause.cues[0].startMs)
        assertEquals(2_620L, repPause.cues[1].startMs)
    }

    @Test
    fun audioLeadingSilenceFramesAndNoiseSafeDspAndDisambiguatorIntegrity() {
        // Leading silence padding math for transcoded audio PTS parity
        assertEquals(0, AudioExtractor.computeLeadingSilenceFrames(10_000L, 0L, 48_000)) // 10ms <= 15ms threshold
        assertEquals(24_000, AudioExtractor.computeLeadingSilenceFrames(500_000L, 0L, 48_000)) // exact 0.5s
        assertEquals(96_000, AudioExtractor.computeLeadingSilenceFrames(44_000_000L, 42_000_000L, 48_000)) // exact 2.0s

        fun shortsToPcm16Bytes(samples: ShortArray): ByteArray {
            val out = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val v = samples[i].toInt()
                out[i * 2] = (v and 0xFF).toByte()
                out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            return out
        }

        fun peakAbsPcm16(bytes: ByteArray): Int {
            var peak = 0
            var i = 0
            while (i + 1 < bytes.size) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt() shl 8
                val s = (hi or lo).toShort().toInt()
                peak = max(peak, abs(s))
                i += 2
            }
            return peak
        }

        // DSP 1: ORIGINAL_PASSTHROUGH at 0 dB must be BIT-IDENTICAL
        val original = shortsToPcm16Bytes(ShortArray(2048) { i -> (sin(2.0 * PI * 440.0 * i / 48000.0) * 14_000.0).toInt().toShort() })
        val passCopy = original.copyOf()
        AudioExtractor.applyAudioDspInPlace(passCopy, AudioProcessMode.ORIGINAL_PASSTHROUGH, 0f)
        assertTrue("ORIGINAL_PASSTHROUGH 0dB must be bit-identical", original.contentEquals(passCopy))

        // DSP 2: Silence noise-floor guard MUST NOT amplify quiet room hiss (rms < 0.012)!
        val quietHiss = shortsToPcm16Bytes(ShortArray(2048) { i -> if (i % 2 == 0) 90 else -90 }) // rms ~0.0027
        val hissBeforePeak = peakAbsPcm16(quietHiss)
        AudioExtractor.applyAudioDspInPlace(quietHiss, AudioProcessMode.SPEECH_NORMALIZE_LIMITER, 0f)
        val hissAfterPeak = peakAbsPcm16(quietHiss)
        assertTrue("Silence hiss must NOT be amplified (before=$hissBeforePeak, after=$hissAfterPeak)", hissAfterPeak <= hissBeforePeak + 5)

        // DSP 3: BALANCED_BROADCAST smooth envelope leveling caps peak <= 0.95 (31_500)
        val hotSpeech = shortsToPcm16Bytes(ShortArray(4096) { i -> (sin(2.0 * PI * 300.0 * i / 48000.0) * 28_000.0).toInt().toShort() })
        AudioExtractor.applyAudioDspInPlace(hotSpeech, AudioProcessMode.BALANCED_BROADCAST, 3.0f)
        val maxAbs = peakAbsPcm16(hotSpeech)
        assertTrue("BALANCED_BROADCAST limiter must keep peak <= 31500 (got $maxAbs)", maxAbs <= 31_500)

        // Disambiguator timestamp & ID preservation audit
        val beforeDisambig = listOf(
            SubtitleCue(
                id = "d1",
                startMs = 5_000L,
                endMs = 7_500L,
                text = "VPN ile Thor ağına güvenli bağlan",
                words = listOf(
                    SubtitleWord("VPN", 5_000L, 5_400L),
                    SubtitleWord("ile", 5_450L, 5_750L),
                    SubtitleWord("Thor", 5_800L, 6_200L),
                    SubtitleWord("ağına", 6_250L, 6_700L),
                    SubtitleWord("güvenli", 6_750L, 7_100L),
                    SubtitleWord("bağlan", 7_150L, 7_500L)
                ),
                hasRealWordTimestamps = true
            )
        )
        val (afterDisambig, fixCount) = SubtitleContextDisambiguator.disambiguateCues(beforeDisambig)
        assertTrue(fixCount >= 1)
        assertTrue(afterDisambig[0].text.contains("Tor"))
        assertTrue(
            "Disambiguator must preserve 100% cue IDs and word timestamps",
            SubtitleContextDisambiguator.verifyTimestampAndIdPreservation(beforeDisambig, afterDisambig)
        )
    }

    @Test
    fun realFfmpegPixelOnsetAndMultiFpsContainerVerification() {
        // NOTE: Honest desktop FFmpeg/ffprobe pixel-level timeline & container check (NOT Android MediaCodec GPU proof).
        val bg = resolveFixture("test_studio_bg.jpg")
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "ravnex_v48_ffmpeg_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            // 1. Align the exact 0–5s silence / 5–8s speech / 8–12s silence / 12–15s speech / 15–18s outro scenario
            val envelope = buildExactFieldScenarioEnvelope(50)
            val earlyRaw = listOf(
                SubtitleCue(
                    id = "ff1",
                    startMs = 2_000L,
                    endMs = 8_000L,
                    text = "MERHABA BURASI BESINCI SANIYE",
                    words = listOf(
                        SubtitleWord("MERHABA", 2_000L, 5_350L),
                        SubtitleWord("BURASI", 5_400L, 6_200L),
                        SubtitleWord("BESINCI", 6_250L, 7_100L),
                        SubtitleWord("SANIYE", 7_150L, 7_950L)
                    ),
                    hasRealWordTimestamps = true
                ),
                SubtitleCue(
                    id = "ff2",
                    startMs = 12_000L,
                    endMs = 17_000L,
                    text = "IKINCI BOLUM BURADA BASLAR",
                    words = listOf(
                        SubtitleWord("IKINCI", 12_000L, 12_700L),
                        SubtitleWord("BOLUM", 12_750L, 13_400L),
                        SubtitleWord("BURADA", 13_450L, 14_200L),
                        SubtitleWord("BASLAR", 14_250L, 14_950L)
                    ),
                    hasRealWordTimestamps = true
                )
            )
            val aligned = SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(earlyRaw, envelope, 50, 18_000L, true).cues
            assertEquals(2, aligned.size)

            // Build exact drawtext intervals directly from V4.8 aligned cues onto a dark 9:16 photo canvas
            val c1StartSec = aligned[0].startMs / 1000.0
            val c1EndSec = aligned[0].endMs / 1000.0
            val c2StartSec = aligned[1].startMs / 1000.0
            val c2EndSec = aligned[1].endMs / 1000.0
            val outMp4 = File(tmpDir, "v48_onset_1080x1920_30fps.mp4")

            // Synthesize real 18s 1080x1920 30fps H.264/AAC MP4 with quiet background + bright white subtitle box ONLY during aligned cue windows
            val vf = "scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920,eq=brightness=-0.55," +
                "drawbox=x=120:y=1420:w=840:h=160:color=white@1.0:t=fill:enable='between(t,$c1StartSec,$c1EndSec)+between(t,$c2StartSec,$c2EndSec)'"
            val aExpr = "aevalsrc='if(between(t,5,8)+between(t,12,15),0.6*sin(2*PI*440*t),0.0)':s=48000:d=18"
            val encProc = ProcessBuilder(
                "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                "-loop", "1", "-framerate", "30", "-t", "18", "-i", bg.absolutePath,
                "-f", "lavfi", "-i", aExpr,
                "-vf", vf,
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-r", "30",
                "-c:a", "aac", "-b:a", "128k", "-shortest",
                outMp4.absolutePath
            ).start()
            val encErr = encProc.errorStream.bufferedReader().readText()
            val encRc = encProc.waitFor()
            assertEquals("FFmpeg 18s MP4 encode failed: $encErr", 0, encRc)
            assertTrue("Rendered MP4 exists and > 32KB", outMp4.length() > 32_768L)

            // Decode actual RGB pixels in the caption band (y=1450..1550, x=200..880) at 5 exact timestamps!
            fun measureCaptionBandMeanLuma(timeSec: Double): Double {
                val p = ProcessBuilder(
                    "ffmpeg", "-hide_banner", "-loglevel", "error",
                    "-ss", "%.2f".format(java.util.Locale.US, timeSec),
                    "-i", outMp4.absolutePath,
                    "-vframes", "1",
                    "-vf", "crop=680:100:200:1450",
                    "-f", "rawvideo", "-pix_fmt", "gray", "-"
                ).start()
                val raw = p.inputStream.readBytes()
                assertEquals(0, p.waitFor())
                assertTrue("Decoded caption band pixels non-empty at t=$timeSec", raw.isNotEmpty())
                var sum = 0L
                for (b in raw) sum += (b.toInt() and 0xFF)
                return sum.toDouble() / raw.size
            }

            val luma2s = measureCaptionBandMeanLuma(2.0)
            val luma5s2 = measureCaptionBandMeanLuma(5.2)
            val luma10s = measureCaptionBandMeanLuma(10.0)
            val luma12s3 = measureCaptionBandMeanLuma(12.3)
            val luma16s5 = measureCaptionBandMeanLuma(16.5)
            println(
                "[V4.8 DESKTOP FFMPEG PIXEL VERIFICATION] " +
                    "t=2.0s luma=${"%.1f".format(luma2s)} (expect dark/no-sub), " +
                    "t=5.2s luma=${"%.1f".format(luma5s2)} (expect bright/sub), " +
                    "t=10.0s luma=${"%.1f".format(luma10s)} (expect dark/no-sub), " +
                    "t=12.3s luma=${"%.1f".format(luma12s3)} (expect bright/sub), " +
                    "t=16.5s luma=${"%.1f".format(luma16s5)} (expect dark/no-sub)"
            )
            assertTrue("t=2.0s silence MUST have ZERO caption pixels (luma=$luma2s)", luma2s < 85.0)
            assertTrue("t=5.2s speech MUST show caption pixels (luma=$luma5s2)", luma5s2 > 220.0)
            assertTrue("t=10.0s silence MUST have ZERO caption pixels (luma=$luma10s)", luma10s < 85.0)
            assertTrue("t=12.3s speech MUST show caption pixels (luma=$luma12s3)", luma12s3 > 220.0)
            assertTrue("t=16.5s outro MUST have ZERO caption pixels (luma=$luma16s5)", luma16s5 < 85.0)

            // 2. Verify 1080x1920 MP4 container streams at 24 / 30 / 45 / 60 FPS via ffprobe
            for (fps in listOf(24, 30, 45, 60)) {
                val fpsFile = if (fps == 30) outMp4 else {
                    val f = File(tmpDir, "v48_container_${fps}fps.mp4")
                    val p = ProcessBuilder(
                        "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                        "-loop", "1", "-framerate", "$fps", "-t", "2", "-i", bg.absolutePath,
                        "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                        "-vf", "scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920",
                        "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-r", "$fps",
                        "-c:a", "aac", "-b:a", "96k", "-shortest",
                        f.absolutePath
                    ).start()
                    assertEquals(0, p.waitFor())
                    f
                }
                val probe = ProcessBuilder(
                    "ffprobe", "-v", "error",
                    "-show_entries", "stream=codec_type,codec_name,width,height,avg_frame_rate,duration",
                    "-of", "default=noprint_wrappers=1",
                    fpsFile.absolutePath
                ).start()
                val probeOut = probe.inputStream.bufferedReader().readText()
                assertEquals(0, probe.waitFor())
                assertTrue("width=1080 for ${fps}fps: $probeOut", probeOut.contains("width=1080"))
                assertTrue("height=1920 for ${fps}fps: $probeOut", probeOut.contains("height=1920"))
                assertTrue("h264 video for ${fps}fps: $probeOut", probeOut.contains("codec_name=h264"))
                assertTrue("aac audio for ${fps}fps: $probeOut", probeOut.contains("codec_name=aac"))
                assertTrue("exact avg_frame_rate=$fps/1: $probeOut", probeOut.contains("avg_frame_rate=$fps/1"))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}

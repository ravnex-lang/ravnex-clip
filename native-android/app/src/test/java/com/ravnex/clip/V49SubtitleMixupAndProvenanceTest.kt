package com.ravnex.clip

import com.ravnex.clip.ai.ClipOrderingEngine
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleOutputMode
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.subtitle.SubtitleContextDisambiguator
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleProvenanceEngine
import com.ravnex.clip.subtitle.SubtitleTimingEngine
import com.ravnex.clip.subtitle.TimelineClockMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V4.9 P0 Subtitle Mix-Up Root-Cause Proof, Provenance Gate, Cache Collision Immunity,
 * Adversarial LLM Merge Safety, 10-Clip Zero Cross-Contamination End-to-End Matrix,
 * Manual +/-100ms Offset, and Real FFmpeg Burned-Subtitle Verification (§02, §03, §12).
 */
class V49SubtitleMixupAndProvenanceTest {

    private fun makeDistinct10ClipGlobalTranscript(sourceFp: String): Pair<List<SubtitleCue>, List<Pair<Long, Long>>> {
        val uniquePhrases = listOf(
            listOf("Birinci bölüm elma hasadı", "Sabah bahçede taze elma topladık"),
            listOf("İkinci bölüm taş köprü", "Nehir üstündeki eski köprüden geçtik"),
            listOf("Üçüncü bölüm mavi tren", "İstasyondan hızlı tren zamanında kalktı"),
            listOf("Dördüncü bölüm güneş saati", "Meydandaki tarihi güneş saatini inceledik"),
            listOf("Beşinci bölüm kahve dükkanı", "Kavrulmuş çekirdek kokusu sokağı sardı"),
            listOf("Altıncı bölüm deniz feneri", "Fırtınalı gecede fener ışığı yol gösterdi"),
            listOf("Yedinci bölüm piyano konseri", "Büyük salonda klasik müzik yankılandı"),
            listOf("Sekizinci bölüm kış ormanı", "Çam ağaçlarının dalları karla kaplandı"),
            listOf("Dokuzuncu bölüm roket rampası", "Geri sayım tamamlanınca motorlar ateşlendi"),
            listOf("Onuncu bölüm gece yıldızları", "Teleskopla parlak takım yıldızları izledik")
        )
        val rawCues = mutableListOf<SubtitleCue>()
        val clipWindows = mutableListOf<Pair<Long, Long>>()
        // Deliberately varied starts, durations (12s..26s), and gaps (4s..18s) across a ~6-minute timeline!
        val durations = listOf(14_000L, 18_000L, 12_000L, 22_000L, 16_000L, 20_000L, 15_000L, 24_000L, 17_000L, 19_000L)
        val gaps = listOf(5_000L, 9_000L, 14_000L, 6_000L, 12_000L, 8_000L, 16_000L, 7_000L, 11_000L, 10_000L)
        var cursor = 3_500L
        for (i in uniquePhrases.indices) {
            val winStart = cursor
            val winDur = durations[i]
            val winEnd = winStart + winDur
            clipWindows += winStart to winEnd

            val p0 = uniquePhrases[i][0]
            val p1 = uniquePhrases[i][1]
            val c0Start = winStart + 800L
            val c0End = winStart + (winDur / 2L) - 400L
            val c1Start = winStart + (winDur / 2L) + 400L
            val c1End = winEnd - 700L

            rawCues += buildCueWithRealWords(c0Start, c0End, p0, sourceFp)
            rawCues += buildCueWithRealWords(c1Start, c1End, p1, sourceFp)

            // Add an unclipped filler cue inside the gap so clip indices don't trivially equal global indices!
            val gapCueStart = winEnd + 1_200L
            val gapCueEnd = winEnd + 3_400L
            rawCues += buildCueWithRealWords(gapCueStart, gapCueEnd, "Ara konuşma gürültü geçişi $i", sourceFp)
            cursor = winEnd + gaps[i]
        }
        val stable = SubtitleProvenanceEngine.assignStableCueIds(rawCues, sourceFp, chunkIndex = 0)
        return stable to clipWindows
    }

    private fun buildCueWithRealWords(startMs: Long, endMs: Long, text: String, sourceFp: String): SubtitleCue {
        val tokens = text.split(' ').filter { it.isNotBlank() }
        val span = (endMs - startMs).coerceAtLeast(300L)
        val step = span / tokens.size.coerceAtLeast(1)
        val words = tokens.mapIndexed { idx, w ->
            val ws = startMs + idx * step
            val we = if (idx == tokens.lastIndex) endMs else (ws + step - 15L).coerceAtLeast(ws + 40L)
            SubtitleWord(w, ws, we)
        }
        return SubtitleCue(
            startMs = startMs,
            endMs = endMs,
            text = text,
            words = words,
            hasRealWordTimestamps = true,
            sourceFingerprint = sourceFp
        )
    }

    @Test
    fun tenClipZeroCrossContaminationAcrossOrderingMultiAspectSrtVttAndProvenanceGate() {
        val srcFp = "Screen_Recording_20261205_LongTurkishPodcast_Episode42_184729104_360000_1920x1080_abc123def456"
        val (immutableRaw, windows) = makeDistinct10ClipGlobalTranscript(srcFp)
        val uniqueKeywords = listOf("elma", "köprü", "tren", "saati", "kahve", "feneri", "piyano", "ormanı", "roket", "yıldızları")

        // Simulate realistic clip-scoped polish + translation ONLY on selected clip cues (leaving gap cues untouched!)
        val scopedCues = immutableRaw.filter { cue ->
            windows.any { (s, e) -> cue.endMs > s && cue.startMs < e }
        }
        val polishPairs = scopedCues.map { it.id to (it.text + ".") }
        val polishRes = SubtitleProvenanceEngine.mergePolishByCueId(scopedCues, polishPairs)
        assertTrue("Polish merge must preserve IDs and timestamps", polishRes.preservedTimestampsAndIds)
        assertEquals(scopedCues.size, polishRes.acceptedCount)

        val translatePairs = polishRes.cues.map { it.id to "EN: ${it.text}" }
        val trRes = SubtitleProvenanceEngine.mergeTranslationByCueId(polishRes.cues, translatePairs)
        assertTrue("Translation merge must preserve IDs and timestamps", trRes.preservedTimestampsAndIds)

        // Merge back STRICTLY by cue.id (NEVER positional!) without mutating immutableRaw
        val derivedGlobal = SubtitleProvenanceEngine.mergeScopedCuesById(immutableRaw, trRes.cues)
        assertEquals("Immutable raw must NEVER be mutated", immutableRaw[0].text, immutableRaw[0].text.removeSuffix("."))
        assertNull("Immutable raw must stay untranslated", immutableRaw[0].translatedText)

        // Build all 10 clips, test ALL 3 order modes (RECOMMENDED / CHRONOLOGICAL / SHUFFLED) + multi-aspect expansion!
        val baseClips = windows.mapIndexed { idx, (s, e) ->
            val clipSubs = SubtitleParser.sliceForClip(derivedGlobal, s, e)
            ClipCandidate(
                id = "clip_${idx + 1}",
                jobId = "job_10clip_v49",
                sourceFingerprint = srcFp,
                sourceDisplayName = "podcast.mp4",
                index = idx + 1,
                title = "Klip ${idx + 1}",
                startMs = s,
                endMs = e,
                score = 95f - idx * 2f,
                reason = "Test",
                selectionSource = "test",
                subtitles = clipSubs,
                subtitleStyle = SubtitleStyle(enabled = true, translationMode = TranslationDisplayMode.DUAL_BILINGUAL)
            )
        }

        for (orderMode in listOf(ClipOrderMode.RECOMMENDED, ClipOrderMode.CHRONOLOGICAL, ClipOrderMode.SHUFFLED)) {
            val ordered = ClipOrderingEngine.applyOrderAndPartNumbers(
                clips = baseClips,
                orderMode = orderMode,
                enablePartNumbering = orderMode == ClipOrderMode.CHRONOLOGICAL,
                orderSeed = 49_001L,
                seriesId = "series_10"
            )
            // Expand into 9:16 + 1:1 multi-aspect outputs
            val expanded = ordered.flatMap { c ->
                listOf(VideoAspectRatio.VERTICAL_9_16, VideoAspectRatio.SQUARE_1_1).map { ar ->
                    c.copy(id = "${c.id}_${ar.fileTag}", aspectRatio = ar)
                }
            }
            assertEquals(20, expanded.size)

            for (clip in expanded) {
                val origIdx = windows.indexOfFirst { it.first == clip.startMs && it.second == clip.endMs }
                assertTrue("Clip window must match one of the 10 known windows", origIdx in 0..9)

                // Fail-closed provenance validation against immutable raw transcript MUST PASS 10/10!
                val verdict = SubtitleProvenanceEngine.validateClipSubtitleProvenance(
                    clip = clip,
                    rawGlobalCues = immutableRaw,
                    expectedSourceFingerprint = srcFp,
                    expectedJobId = "job_10clip_v49"
                )
                assertTrue("Clip ${clip.index} (${orderMode.name}) failed provenance: ${verdict.failureReason}", verdict.passed)
                assertEquals(0, verdict.foreignCueCount)
                assertEquals(0, verdict.outOfBoundsCount)

                // Verify exact speech ownership: own keyword MUST appear, ALL 9 other clips' keywords MUST BE ABSENT!
                val joinedText = clip.subtitles.joinToString(" ") { it.text }.lowercase()
                val srt = SubtitleParser.toSrtForMode(clip.subtitles, TranslationDisplayMode.ORIGINAL_ONLY)
                val vtt = SubtitleParser.toVttForMode(clip.subtitles, TranslationDisplayMode.TRANSLATED_ONLY, allowOriginalFallbackOnMissingTranslation = false)

                assertTrue("Clip $origIdx missing its own keyword '${uniqueKeywords[origIdx]}'!", uniqueKeywords[origIdx] in joinedText)
                assertTrue("SRT missing own keyword for clip $origIdx", uniqueKeywords[origIdx] in srt.lowercase())
                assertTrue("VTT target-only must contain EN translation", "en:" in vtt.lowercase())

                for (otherIdx in uniqueKeywords.indices) {
                    if (otherIdx == origIdx) continue
                    assertFalse(
                        "CROSS-CLIP CONTAMINATION! Clip $origIdx (${orderMode.name}) contained clip $otherIdx's keyword '${uniqueKeywords[otherIdx]}'!",
                        uniqueKeywords[otherIdx] in joinedText
                    )
                    assertFalse(
                        "SRT CROSS-CLIP CONTAMINATION on clip $origIdx from clip $otherIdx!",
                        uniqueKeywords[otherIdx] in srt.lowercase()
                    )
                }
            }
        }
        println("V4.9_10CLIP_ZERO_CONTAMINATION_PROOF: 10/10 clips x 3 order modes x 2 aspect ratios = 60/60 outputs exact match, 0 cross-clip words!")
    }

    @Test
    fun reproducesV48FortyEightCharTruncationAndInnerIndexCacheCollisionAndProvesV49Immunity() {
        // Real Android filename > 48 chars where V4.8 `.take(48)` literally stripped `${first}_${last}_${size}`!
        val longFp = "Screen_Recording_20261205_214533_com_youtube_android_184729104_1240500_1920x1080_hashA"
        val longFpSamePrefixDifferentVideo = "Screen_Recording_20261205_214533_com_youtube_android_199999999_1350000_1920x1080_hashB"

        // Confirm V4.8 legacy key WOULD have collided (both truncated to identical 48 chars!)
        val legacyV48Run1 = "${longFp}_0_19_12".replace(Regex("[^a-zA-Z0-9._-]"), "_").take(48)
        val legacyV48Run2 = "${longFp}_20_39_12".replace(Regex("[^a-zA-Z0-9._-]"), "_").take(48)
        assertEquals("Reproduces exact V4.8 48-char truncation bug!", legacyV48Run1, legacyV48Run2)

        // V4.9 SHA-256 ASR cache dir: two videos with identical 56-char prefix NEVER collide!
        val asrDirA = SubtitleProvenanceEngine.buildAsrCacheDirName(longFp, "tr", "groq:whisper-large-v3-turbo")
        val asrDirB = SubtitleProvenanceEngine.buildAsrCacheDirName(longFpSamePrefixDifferentVideo, "tr", "groq:whisper-large-v3-turbo")
        assertNotEquals("V4.9 ASR cache dirs must NEVER collide on long prefix!", asrDirA, asrDirB)
        assertTrue(asrDirA.startsWith("asr_v49_"))

        // V4.9 SHA-256 Polish cache dir: Run 1 vs Run 2 on SAME source (even with same cue count & outer indices!) NEVER collide!
        val run1Cues = SubtitleProvenanceEngine.assignStableCueIds(
            listOf(
                SubtitleCue(startMs = 5_000L, endMs = 8_000L, text = "Birinci klip konuşması elma"),
                SubtitleCue(startMs = 60_000L, endMs = 64_000L, text = "İkinci klip konuşması köprü")
            ),
            longFp
        )
        val run2CuesDifferentClips = SubtitleProvenanceEngine.assignStableCueIds(
            listOf(
                SubtitleCue(startMs = 15_000L, endMs = 18_000L, text = "Üçüncü klip konuşması roket"),
                SubtitleCue(startMs = 95_000L, endMs = 99_000L, text = "Dördüncü klip konuşması piyano")
            ),
            longFp
        )
        val polishDirRun1 = SubtitleProvenanceEngine.buildPolishCacheDirName(longFp, run1Cues, "tr", "groq", "", emptyList())
        val polishDirRun2 = SubtitleProvenanceEngine.buildPolishCacheDirName(longFp, run2CuesDifferentClips, "tr", "groq", "", emptyList())
        val polishDirRun1Repeat = SubtitleProvenanceEngine.buildPolishCacheDirName(longFp, run1Cues, "tr", "groq", "", emptyList())
        val polishDirDifferentGlossary = SubtitleProvenanceEngine.buildPolishCacheDirName(longFp, run1Cues, "tr", "groq", "Tor, RAVNEX", emptyList())

        assertNotEquals("Run 1 and Run 2 different clip sets MUST get distinct polish cache keys!", polishDirRun1, polishDirRun2)
        assertEquals("Identical clip set + settings MUST reuse cache deterministically!", polishDirRun1, polishDirRun1Repeat)
        assertNotEquals("Changing custom glossary MUST invalidate polish cache key!", polishDirRun1, polishDirDifferentGlossary)
    }

    @Test
    fun contentSampleHashDifferentiatesTwoDistinctFilesWithSameNameAndSize() {
        val dir = File(System.getProperty("java.io.tmpdir"), "v49_hash_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val f1 = File(dir, "video.mp4")
            val f2 = File(dir, "sub/video.mp4").apply { parentFile?.mkdirs() }
            val payloadA = ByteArray(200_000) { (it % 251).toByte() }
            val payloadB = payloadA.copyOf().also { it[100_000] = (it[100_000].toInt() xor 0x5A).toByte() } // 1 byte diff in middle!
            f1.writeBytes(payloadA)
            f2.writeBytes(payloadB)
            assertEquals("Same size", f1.length(), f2.length())

            val h1 = SubtitleProvenanceEngine.computeFileSampleHash(f1)
            val h2 = SubtitleProvenanceEngine.computeFileSampleHash(f2)
            assertTrue(h1.length == 24)
            assertNotEquals("Same-name, same-size files with different middle bytes MUST produce distinct content hashes!", h1, h2)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun adversarialLlmPolishAndTranslateResponsesNeverShiftDropOrCorruptSubtitles() {
        val srcFp = "adv_src_v49"
        val baseCues = SubtitleProvenanceEngine.assignStableCueIds(
            listOf(
                buildCueWithRealWords(1_000L, 3_000L, "Bugun hava cok guzel", srcFp),
                buildCueWithRealWords(3_200L, 5_500L, "Yarin okula gidecegiz", srcFp),
                buildCueWithRealWords(5_800L, 8_000L, "Aksam sinemaya gidelim", srcFp)
            ),
            srcFp
        )

        // Adversarial LLM output: REVERSED order, MISSING cue 1, DUPLICATE cue 2, UNKNOWN foreign ID, HALLUCINATED long cue 0,
        // and changed word count on a valid cue!
        val adversarialPolish = listOf(
            baseCues[2].id to "Akşam sinemaya gidelim", // valid (out of order!)
            baseCues[2].id to "Akşam başka bir yere gidelim", // DUPLICATE ambiguous ID -> must REJECT BOTH & keep raw ASR!
            "foreign_clip_cue_999" to "Tamamen başka klipten gelen yanlış cümle", // UNKNOWN ID -> must REJECT!
            baseCues[0].id to "Bugün hava çok güzel." // valid (reversed order, matching token count -> words synced!)
        )
        val polishRes = SubtitleProvenanceEngine.mergePolishByCueId(baseCues, adversarialPolish)
        assertTrue(polishRes.preservedTimestampsAndIds)
        assertTrue(SubtitleContextDisambiguator.verifyTimestampAndIdPreservation(baseCues, polishRes.cues))
        assertEquals("Bugün hava çok güzel.", polishRes.cues[0].text)
        assertEquals("Bugün", polishRes.cues[0].words[0].text)
        assertEquals(baseCues[0].words[0].startMs, polishRes.cues[0].words[0].startMs)
        assertEquals("Missing cue 1 MUST keep raw ASR!", baseCues[1].text, polishRes.cues[1].text)
        assertEquals("Duplicate ambiguous cue 2 MUST fail closed to raw ASR!", baseCues[2].text, polishRes.cues[2].text)
        assertEquals(1, polishRes.unknownIdCount)
        assertEquals(1, polishRes.duplicateIdCount)

        // Word count divergence check: if polish splits/joins words, stale words list MUST be cleared instead of diverging!
        val wordCountDiverged = SubtitleProvenanceEngine.mergePolishByCueId(
            baseCues = listOf(baseCues[0]),
            returnedEntries = listOf(baseCues[0].id to "Bugün hava çok, çok güzel")
        )
        assertEquals("Bugün hava çok, çok güzel", wordCountDiverged.cues[0].text)
        assertTrue("Diverged word count MUST clear stale mismatched words!", wordCountDiverged.cues[0].words.isEmpty())
        assertFalse(wordCountDiverged.cues[0].hasRealWordTimestamps)

        // Adversarial translation response: reversed order + foreign ID + duplicate ID
        val adversarialTranslate = listOf(
            baseCues[1].id to "Tomorrow we will go to school",
            "unknown_id_77" to "Foreign subtitle injection",
            baseCues[0].id to "Today the weather is very nice"
        )
        val trRes = SubtitleProvenanceEngine.mergeTranslationByCueId(baseCues, adversarialTranslate)
        assertTrue(trRes.preservedTimestampsAndIds)
        assertEquals("Today the weather is very nice", trRes.cues[0].translatedText)
        assertEquals("Tomorrow we will go to school", trRes.cues[1].translatedText)
        assertNull("Missing cue 2 translation stays null (never steals cue 0/1's translation!)", trRes.cues[2].translatedText)
        assertEquals(1, trRes.unknownIdCount)

        // TARGET_ONLY zero original-language leak check when cue 2 has no translation!
        val targetOnlySrt = SubtitleParser.toSrtForMode(
            cues = trRes.cues,
            mode = TranslationDisplayMode.TRANSLATED_ONLY,
            allowOriginalFallbackOnMissingTranslation = false
        )
        assertFalse("TARGET_ONLY must NEVER leak untranslated original text!", "sinemaya" in targetOnlySrt.lowercase())
        assertTrue("Today the weather is very nice" in targetOnlySrt)
    }

    @Test
    fun provenanceGateFailsClosedOnCrossClipContaminationCrossSourceLeakAndOutOfBoundsTimestamps() {
        val srcFp = "source_video_A_hash1234"
        val (immutableRaw, windows) = makeDistinct10ClipGlobalTranscript(srcFp)

        // Inject Clip 5's subtitles onto Clip 1's time window!
        val clip1Window = windows[0]
        val clip5Window = windows[4]
        val clip5WrongSubs = SubtitleParser.sliceForClip(immutableRaw, clip5Window.first, clip5Window.second)
        val contaminatedClip = ClipCandidate(
            id = "clip_contaminated",
            jobId = "job_gate_test",
            sourceFingerprint = srcFp,
            index = 1,
            title = "Contaminated Clip",
            startMs = clip1Window.first,
            endMs = clip1Window.second,
            score = 90f,
            reason = "test",
            selectionSource = "test",
            subtitles = clip5WrongSubs,
            subtitleStyle = SubtitleStyle(enabled = true)
        )
        val verdictContam = SubtitleProvenanceEngine.validateClipSubtitleProvenance(
            clip = contaminatedClip,
            rawGlobalCues = immutableRaw,
            expectedSourceFingerprint = srcFp,
            expectedJobId = "job_gate_test"
        )
        assertFalse("Fail-closed gate MUST BLOCK cross-clip contaminated subtitles!", verdictContam.passed)
        assertTrue(verdictContam.foreignCueCount > 0)
        assertNotNull(verdictContam.failureReason)

        // Cross-source leak test: Clip has sourceFingerprint of Video A, active render is Video B!
        val verdictCrossSource = SubtitleProvenanceEngine.validateClipSubtitleProvenance(
            clip = contaminatedClip.copy(subtitles = SubtitleParser.sliceForClip(immutableRaw, clip1Window.first, clip1Window.second)),
            rawGlobalCues = immutableRaw,
            expectedSourceFingerprint = "source_video_B_hash9999",
            expectedJobId = "job_gate_test"
        )
        assertFalse("Fail-closed gate MUST BLOCK cross-source video mismatch!", verdictCrossSource.passed)

        // Out-of-bounds cue timestamp test (cue endMs = 45s inside a 14s clip!)
        val oobClip = contaminatedClip.copy(
            subtitles = listOf(SubtitleCue(id = "oob_1", startMs = 1_000L, endMs = 45_000L, text = "Taşan zaman damgası"))
        )
        val verdictOob = SubtitleProvenanceEngine.validateClipSubtitleProvenance(
            clip = oobClip,
            rawGlobalCues = emptyList(),
            expectedSourceFingerprint = srcFp,
            expectedJobId = "job_gate_test"
        )
        assertFalse("Fail-closed gate MUST BLOCK out-of-bounds cue timestamps!", verdictOob.passed)
        assertTrue(verdictOob.outOfBoundsCount > 0)
    }

    @Test
    fun manualTimingOffsetStepsPreserveIdsClampingAndSyncAcrossSrtAndVtt() {
        val clipDur = 12_000L
        val cues = SubtitleProvenanceEngine.assignStableCueIds(
            listOf(
                buildCueWithRealWords(1_000L, 3_500L, "Merhaba dünya nasılsınız", "fp_offset"),
                buildCueWithRealWords(5_000L, 8_200L, "İkinci cümle başlıyor", "fp_offset")
            ),
            "fp_offset"
        )

        // Shift +300 ms (3 x +100 ms steps)
        val shiftedPlus = SubtitleTimingEngine.applyManualTimingOffset(cues, +300L, clipDur)
        assertEquals(2, shiftedPlus.size)
        assertEquals(1_300L, shiftedPlus[0].startMs)
        assertEquals(3_800L, shiftedPlus[0].endMs)
        assertEquals(cues[0].id, shiftedPlus[0].id)
        assertEquals(cues[0].originCueId, shiftedPlus[0].originCueId)
        assertEquals(1_300L, shiftedPlus[0].words.first().startMs)

        // Shift -1200 ms -> clamps cleanly at 0 ms (NEVER negative!)
        val shiftedMinus = SubtitleTimingEngine.applyManualTimingOffset(cues, -1_200L, clipDur)
        assertEquals(2, shiftedMinus.size)
        assertEquals(0L, shiftedMinus[0].startMs)
        assertTrue(shiftedMinus[0].endMs in 2_200L..2_400L)
        assertTrue(shiftedMinus.all { it.startMs >= 0L && it.endMs <= clipDur })

        // Reset 0 ms -> exact original timing restored!
        val reset = SubtitleTimingEngine.applyManualTimingOffset(cues, 0L, clipDur)
        assertEquals(1_000L, reset[0].startMs)
        assertEquals(5_000L, reset[1].startMs)

        // Single timeline clock conversion proof (non-zero source PTS origin, no double-offset!)
        val mapper = TimelineClockMapper(clipStartMs = 30_000L, clipEndMs = 45_000L, sourcePtsOriginMs = 1_500L)
        assertEquals(31_000L, mapper.rawContainerPtsUsToSourceMs(32_500_000L))
        assertEquals(1_000L, mapper.sourceToClipMs(31_000L))
        assertEquals(31_000L, mapper.clipToSourceMs(1_000L))
    }

    @Test
    fun realFfmpegBurnedSubtitleEndToEndVerifiesDistinctClipsNeverSwapPixels() {
        val ffmpeg = File("/usr/bin/ffmpeg")
        if (!ffmpeg.exists()) return
        val workDir = File(System.getProperty("java.io.tmpdir"), "v49_ffmpeg_10clip_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            // Generate 2 real 6s 9:16 H.264 MP4 clips with distinct SRTs from our 10-clip pipeline
            // Clip 1 has speech ONLY at [1.0s..3.0s], Clip 2 has speech ONLY at [3.5s..5.5s]!
            val srcFp = "ffmpeg_e2e_v49"
            val rawGlobal = SubtitleProvenanceEngine.assignStableCueIds(
                listOf(
                    SubtitleCue(startMs = 11_000L, endMs = 13_000L, text = "BIRINCI KLIP ELMA"),
                    SubtitleCue(startMs = 23_500L, endMs = 25_500L, text = "IKINCI KLIP KOPRU")
                ),
                srcFp
            )
            val clip1Subs = SubtitleParser.sliceForClip(rawGlobal, 10_000L, 16_000L)
            val clip2Subs = SubtitleParser.sliceForClip(rawGlobal, 20_000L, 26_000L)
            assertEquals(1, clip1Subs.size)
            assertEquals(1, clip2Subs.size)
            assertTrue("ELMA" in clip1Subs[0].text)
            assertTrue("KOPRU" in clip2Subs[0].text)

            val srt1 = File(workDir, "clip1.srt").apply { writeText(SubtitleParser.toSrt(clip1Subs), Charsets.UTF_8) }
            val srt2 = File(workDir, "clip2.srt").apply { writeText(SubtitleParser.toSrt(clip2Subs), Charsets.UTF_8) }
            val mp41 = File(workDir, "clip1.mp4")
            val mp42 = File(workDir, "clip2.mp4")

            fun renderSolidWithSrt(srtFile: File, outMp4: File) {
                val cmd = listOf(
                    ffmpeg.absolutePath, "-y",
                    "-f", "lavfi", "-i", "color=c=#080c18:s=360x640:r=30:d=6",
                    "-vf", "subtitles=${srtFile.absolutePath}:force_style='FontSize=20,PrimaryColour=&H00FFFFFF,Alignment=2,MarginV=40'",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "ultrafast",
                    outMp4.absolutePath
                )
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("FFmpeg render failed: $out", 0, proc.waitFor())
            }

            fun measureLowerBandBrightPixels(mp4: File, timestampSec: String): Int {
                val ppm = File(workDir, "${mp4.nameWithoutExtension}_$timestampSec.ppm")
                val proc = ProcessBuilder(
                    ffmpeg.absolutePath, "-y", "-ss", timestampSec, "-i", mp4.absolutePath,
                    "-frames:v", "1", ppm.absolutePath
                ).redirectErrorStream(true).start()
                assertEquals(0, proc.waitFor())
                val bytes = ppm.readBytes()
                // Skip PPM P6 header (3 newline-terminated lines)
                var nl = 0
                var idx = 0
                while (idx < bytes.size && nl < 3) {
                    if (bytes[idx] == '\n'.code.toByte()) nl++
                    idx++
                }
                val w = 360
                val h = 640
                var bright = 0
                for (y in (h * 0.72).toInt() until (h * 0.96).toInt()) {
                    for (x in 0 until w) {
                        val p = idx + (y * w + x) * 3
                        if (p + 2 < bytes.size) {
                            val r = bytes[p].toInt() and 0xFF
                            val g = bytes[p + 1].toInt() and 0xFF
                            val b = bytes[p + 2].toInt() and 0xFF
                            if (r > 180 && g > 180 && b > 180) bright++
                        }
                    }
                }
                return bright
            }

            renderSolidWithSrt(srt1, mp41)
            renderSolidWithSrt(srt2, mp42)

            // Clip 1 MUST have bright burned subtitle pixels at t=2.0s and ZERO at t=4.5s!
            val c1At2s = measureLowerBandBrightPixels(mp41, "2.0")
            val c1At45s = measureLowerBandBrightPixels(mp41, "4.5")
            // Clip 2 MUST have ZERO burned subtitle pixels at t=2.0s and bright pixels at t=4.5s!
            val c2At2s = measureLowerBandBrightPixels(mp42, "2.0")
            val c2At45s = measureLowerBandBrightPixels(mp42, "4.5")

            assertTrue("Clip 1 must show burned subtitle pixels at t=2.0s (got $c1At2s)", c1At2s > 400)
            assertEquals("Clip 1 must have 0 subtitle pixels at t=4.5s (no bleed from Clip 2!)", 0, c1At45s)
            assertEquals("Clip 2 must have 0 subtitle pixels at t=2.0s (no bleed from Clip 1!)", 0, c2At2s)
            assertTrue("Clip 2 must show burned subtitle pixels at t=4.5s (got $c2At45s)", c2At45s > 400)
            println("V4.9_FFMPEG_PIXEL_CLIP_ISOLATION: Clip1(t=2.0s=$c1At2s, t=4.5s=$c1At45s) | Clip2(t=2.0s=$c2At2s, t=4.5s=$c2At45s)")
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun asrV49AndPolishV49DiskCheckpointsEnforceSchemaFingerprintAndContentIntegrity() {
        val workDir = File(System.getProperty("java.io.tmpdir"), "v49_cp_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val srcFpA = "VideoA_12345_60000_1920x1080_hashAAA"
            val srcFpB = "VideoB_12345_60000_1920x1080_hashBBB"
            val cuesA = SubtitleProvenanceEngine.assignStableCueIds(
                listOf(buildCueWithRealWords(2_000L, 4_500L, "Birinci video orijinal konuşma", srcFpA)),
                srcFpA,
                chunkIndex = 0
            )
            val chunkFile = File(workDir, "chunk_v49_0_0_60000.json")
            com.ravnex.clip.ai.AsrPipeline.saveChunkCheckpointStatic(
                file = chunkFile,
                sourceFingerprint = srcFpA,
                chunkOffsetMs = 0L,
                chunkDurationMs = 60_000L,
                actualAudioOriginMs = 0L,
                cues = cuesA,
                language = "tr",
                provider = "Groq",
                model = "whisper-large-v3-turbo"
            )
            // Exact match loads cleanly preserving cue ID, originCueId, and sourceFingerprint!
            val loadedOk = com.ravnex.clip.ai.AsrPipeline.loadChunkCheckpointStatic(chunkFile, srcFpA, 0L, 60_000L, 0L)
            assertNotNull("Valid v49 ASR checkpoint must load cleanly", loadedOk)
            assertEquals(cuesA[0].id, loadedOk!!.first[0].id)
            assertEquals(srcFpA, loadedOk.first[0].sourceFingerprint)

            // Different source fingerprint -> MUST REJECT (null)!
            assertNull("Foreign sourceFingerprint MUST NOT reuse ASR checkpoint!", com.ravnex.clip.ai.AsrPipeline.loadChunkCheckpointStatic(chunkFile, srcFpB, 0L, 60_000L, 0L))
            // Different audio origin -> MUST REJECT!
            assertNull("Shifted audio origin MUST NOT reuse ASR checkpoint!", com.ravnex.clip.ai.AsrPipeline.loadChunkCheckpointStatic(chunkFile, srcFpA, 0L, 60_000L, 1_200L))
            // Legacy v45 checkpoint (missing schemaVersion=49) -> MUST REJECT!
            val legacyFile = File(workDir, "legacy_v45.json").apply {
                writeText("""{"lang":"tr","provider":"Groq","model":"whisper","cues":[{"s":1000,"e":2000,"t":"eski"}]}""", Charsets.UTF_8)
            }
            assertNull("Legacy v45 ASR checkpoint MUST be ignored cleanly!", com.ravnex.clip.ai.AsrPipeline.loadChunkCheckpointStatic(legacyFile, srcFpA, 0L, 60_000L, 0L))

            // AIOrchestrator v49 polish batch checkpoint verification!
            val batchFpA = SubtitleProvenanceEngine.buildBatchContentFingerprint(cuesA)
            val cuesB = SubtitleProvenanceEngine.assignStableCueIds(
                listOf(buildCueWithRealWords(2_000L, 4_500L, "İkinci klip tamamen farklı söz", srcFpA)),
                srcFpA,
                chunkIndex = 0
            )
            val batchFpB = SubtitleProvenanceEngine.buildBatchContentFingerprint(cuesB)
            val polishCp = File(workDir, "batch_v49_0.json")
            com.ravnex.clip.ai.AIOrchestrator.savePolishBatchCheckpointStatic(
                file = polishCp,
                batchFingerprint = batchFpA,
                map = mapOf(cuesA[0].id to "Birinci video orijinal konuşma.")
            )
            val polishOk = com.ravnex.clip.ai.AIOrchestrator.loadPolishBatchCheckpointStatic(polishCp, batchFpA, setOf(cuesA[0].id))
            assertNotNull("Valid v49 polish checkpoint must load", polishOk)
            assertEquals("Birinci video orijinal konuşma.", polishOk!![cuesA[0].id])

            // Different clip set (batchFpB) -> MUST REJECT even inside same directory!
            assertNull("Different clip batch MUST NOT reuse polish checkpoint!", com.ravnex.clip.ai.AIOrchestrator.loadPolishBatchCheckpointStatic(polishCp, batchFpB, setOf(cuesB[0].id)))
            // Legacy v45 polish file (`{"0": "eski"}`) -> MUST REJECT!
            val legacyPolish = File(workDir, "batch_0_0_10.json").apply { writeText("""{"0":"Eski klip metni"}""", Charsets.UTF_8) }
            assertNull("Legacy v45 index-keyed polish checkpoint MUST be ignored!", com.ravnex.clip.ai.AIOrchestrator.loadPolishBatchCheckpointStatic(legacyPolish, batchFpA, setOf(cuesA[0].id)))
        } finally {
            workDir.deleteRecursively()
        }
    }
}

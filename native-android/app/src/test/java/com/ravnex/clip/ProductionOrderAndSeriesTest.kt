package com.ravnex.clip

import com.ravnex.clip.ai.ClipOrderingEngine
import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.ClipSelectionStrategy
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.storage.GallerySaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V4.6 Milestone 2 Verification (§6.A & §6.B):
 *  - Decoupled Production Order: RECOMMENDED / CHRONOLOGICAL / SHUFFLED (deterministic seed)
 *  - Optional Part 1/2/3 numbering across card titles, filenames, and SEO without forced video overlay
 *  - Missing/FAILED Part gap detection WITHOUT silently renumbering surviving clips
 *  - Source-scoped series isolation (separate source videos never mix Part series)
 *  - Contiguous CHRONOLOGICAL_SERIES chapter partitioning & short-source honesty
 */
class ProductionOrderAndSeriesTest {

    private fun makeClip(id: String, startSec: Long, endSec: Long, score: Float, fp: String = "src_A"): ClipCandidate =
        ClipCandidate(
            id = id,
            jobId = "job_test",
            sourceFingerprint = fp,
            sourceDisplayName = "$fp.mp4",
            index = 1,
            title = "Highlight $id",
            startMs = startSec * 1000L,
            endMs = endSec * 1000L,
            score = score,
            reason = "test",
            selectionSource = "test",
            aspectRatio = VideoAspectRatio.VERTICAL_9_16
        )

    @Test
    fun recommendedChronologicalAndShuffledOrderModesWorkDeterministically() {
        // Unsorted source timestamps ranked by descending score: 02:30 (95), 00:10 (88), 01:00 (82), 04:00 (79), 00:35 (75)
        val input = listOf(
            makeClip("c_150", 150, 180, 95f),
            makeClip("c_010", 10, 30, 88f),
            makeClip("c_060", 60, 90, 82f),
            makeClip("c_240", 240, 270, 79f),
            makeClip("c_035", 35, 55, 75f)
        )

        // 1. RECOMMENDED preserves ranking order and assigns NO partNumber when disabled
        val rec = ClipOrderingEngine.applyOrderAndPartNumbers(
            clips = input,
            orderMode = ClipOrderMode.RECOMMENDED,
            enablePartNumbering = false,
            orderSeed = 12345L,
            seriesId = null
        )
        assertEquals(listOf("c_150", "c_010", "c_060", "c_240", "c_035"), rec.map { it.id })
        assertTrue(rec.all { it.partNumber == null && !it.burnPartBadgeOnVideo })

        // 2. CHRONOLOGICAL strictly sorts 00:10 -> 00:35 -> 01:00 -> 02:30 -> 04:00
        val chrono = ClipOrderingEngine.applyOrderAndPartNumbers(
            clips = input,
            orderMode = ClipOrderMode.CHRONOLOGICAL,
            enablePartNumbering = true,
            orderSeed = 12345L,
            seriesId = "series_a_01",
            burnPartBadge = false
        )
        assertEquals(listOf(10_000L, 35_000L, 60_000L, 150_000L, 240_000L), chrono.map { it.startMs })
        assertEquals(listOf(1, 2, 3, 4, 5), chrono.map { it.partNumber })
        assertEquals("Part 1 · Highlight c_010", chrono[0].title)
        assertEquals("ravnex_part01_9x16", GallerySaver.clipBaseFileName(chrono[0]))
        assertFalse("burnPartBadgeOnVideo must remain false unless explicitly enabled", chrono[0].burnPartBadgeOnVideo)

        // 3. SHUFFLED preserves exact same clip set (zero loss/dups) & is 100% deterministic for same seed!
        val shuf1 = ClipOrderingEngine.applyOrderAndPartNumbers(
            clips = input,
            orderMode = ClipOrderMode.SHUFFLED,
            enablePartNumbering = false,
            orderSeed = 987654321L,
            seriesId = null
        )
        val shuf2 = ClipOrderingEngine.applyOrderAndPartNumbers(
            clips = input.reversed(), // even if input arrives in a different order on retry!
            orderMode = ClipOrderMode.SHUFFLED,
            enablePartNumbering = false,
            orderSeed = 987654321L,
            seriesId = null
        )
        assertEquals(input.map { it.id }.toSet(), shuf1.map { it.id }.toSet())
        assertEquals("Same seed MUST produce identical shuffled order on retry/resume", shuf1.map { it.id }, shuf2.map { it.id })

        // Different seed produces a different permutation on 5 elements
        val shufOther = ClipOrderingEngine.applyOrderAndPartNumbers(
            clips = input,
            orderMode = ClipOrderMode.SHUFFLED,
            enablePartNumbering = false,
            orderSeed = 111222333L,
            seriesId = null
        )
        assertNotEquals(shuf1.map { it.id }, shufOther.map { it.id })
    }

    @Test
    fun missingPartDetectionFlagsDeletedAndFailedGapsWithoutRenumbering() {
        val clips = ClipOrderingEngine.applyOrderAndPartNumbers(
            clips = listOf(makeClip("a", 0, 20, 80f), makeClip("b", 20, 40, 80f), makeClip("c", 40, 60, 80f), makeClip("d", 60, 80, 80f)),
            orderMode = ClipOrderMode.CHRONOLOGICAL,
            enablePartNumbering = true,
            orderSeed = 7L,
            seriesId = "series_alpha"
        ).map { it.copy(status = ClipStatus.READY) }

        // Delete Part 2 -> Part 3 & Part 4 MUST keep their original numbers, gap [2] detected!
        val afterDelete = clips.filterNot { it.partNumber == 2 }
        assertEquals(listOf(1, 3, 4), afterDelete.map { it.partNumber })
        assertEquals(listOf(2), ClipOrderingEngine.detectMissingPartNumbers(afterDelete))

        // Mark Part 3 as FAILED -> both deleted Part 2 and failed Part 3 flagged!
        val withFailed = afterDelete.map { if (it.partNumber == 3) it.copy(status = ClipStatus.FAILED) else it }
        assertEquals(listOf(2, 3), ClipOrderingEngine.detectMissingPartNumbers(withFailed))

        // Cross-source isolation: separate source videos produce distinct seriesIds & do not mix!
        val sA = ClipOrderingEngine.buildSourceSeriesId("video_A_fp", "job_1")
        val sB = ClipOrderingEngine.buildSourceSeriesId("video_B_fp", "job_2")
        assertNotEquals(sA, sB)

        val videoBClip = makeClip("x", 0, 20, 80f, fp = "src_B").copy(partNumber = 2, seriesId = sB, status = ClipStatus.READY)
        val combined = afterDelete + videoBClip
        // When scoped to series_alpha, Part 2 from video_B MUST NOT mask missing Part 2 in series_alpha!
        assertEquals(listOf(2), ClipOrderingEngine.detectMissingPartNumbers(combined, seriesIdFilter = "series_alpha"))
    }

    @Test
    fun partLabelIntegratesCleanlyIntoSeoWithoutDoubling() {
        val seo = SeoPackage(
            platform = TargetPlatform.YOUTUBE_SHORTS,
            primaryTitle = "Efsane Maç Anı",
            alternativeTitles = emptyList(),
            description = "Açıklama",
            keywords = emptyList(),
            hashtags = listOf("#shorts"),
            youtubeTags = emptyList(),
            coverHeadline = "EFSANE AN",
            summary = "Özet",
            targetAudience = "Genel",
            hookSuggestion = "Kanca",
            estimatedRetentionLabel = "Tahmini",
            generatedBy = "Yerel"
        )
        val withPart = ClipOrderingEngine.applyPartToSeo(seo, "Part 1")
        assertEquals("Part 1 · Efsane Maç Anı", withPart.primaryTitle)
        assertEquals("Part 1 · EFSANE AN", withPart.coverHeadline)

        // Calling again must NOT double "Part 1 · Part 1 · ..."
        val idempotent = ClipOrderingEngine.applyPartToSeo(withPart, "Part 1")
        assertEquals("Part 1 · Efsane Maç Anı", idempotent.primaryTitle)

        // Null part label leaves SEO untouched
        assertEquals(seo, ClipOrderingEngine.applyPartToSeo(seo, null))
    }

    @Test
    fun contiguousChronologicalSeriesPartitionsSequentiallyWithoutOverlapAndRespectsShortSource() {
        // 150s source video with clean sentence endings every 15s
        val cues = (0 until 10).map { i ->
            SubtitleCue(
                startMs = i * 15_000L + 200L,
                endMs = (i + 1) * 15_000L - 300L,
                text = "Bu ${i + 1}. cümlenin tam sonudur."
            )
        }
        val chapters = HighlightSelectionMath.selectContiguousChronologicalSeries(
            durationMs = 150_000L,
            minSec = 20,
            maxSec = 45,
            requestedCount = 5,
            cues = cues
        )
        assertEquals(5, chapters.size)
        for (i in chapters.indices) {
            val durSec = (chapters[i].endMs - chapters[i].startMs) / 1000.0
            assertTrue("Chapter ${i + 1} duration $durSec must stay inside [20..45]s", durSec in 19.9..45.1)
            if (i > 0) {
                assertTrue(
                    "Chapters must be strictly chronological and non-overlapping",
                    chapters[i].startMs >= chapters[i - 1].endMs - 100L
                )
            }
        }

        // Short source honesty: 45s source requesting 5 × 20s chapters can produce AT MOST 2 valid chapters!
        val shortChapters = HighlightSelectionMath.selectContiguousChronologicalSeries(
            durationMs = 45_000L,
            minSec = 20,
            maxSec = 45,
            requestedCount = 5
        )
        assertEquals(2, shortChapters.size)

        // Ultra-short source (< minSec) without approval returns empty (zero fake duration)
        val tooShort = HighlightSelectionMath.selectContiguousChronologicalSeries(
            durationMs = 8_000L,
            minSec = 20,
            maxSec = 45,
            requestedCount = 3,
            allowOutOfRangeShortSource = false
        )
        assertTrue(tooShort.isEmpty())
    }

    @Test
    fun allSelectionStrategiesProduceValidBoundedClips() {
        val rms = FloatArray(480) { idx -> if (idx % 40 in 5..30) 0.45f else 0.05f } // 120s @ 250ms
        val pauses = (1..11).map { it * 10_000L }
        for (strategy in ClipSelectionStrategy.entries) {
            val segs = HighlightSelectionMath.selectOfflineHighlights(
                durationMs = 120_000L,
                minSec = 15,
                maxSec = 40,
                requestedCount = 3,
                rmsEnvelope = rms,
                windowMs = 250,
                pauseTimestampsMs = pauses,
                sceneCutTimestampsMs = listOf(30_000L, 70_000L),
                selectionStrategy = strategy
            )
            assertEquals("Strategy $strategy must return 3 valid clips on 120s source", 3, segs.size)
            assertTrue(segs.all { (it.endMs - it.startMs) in 14_900L..40_100L })
        }
    }
}

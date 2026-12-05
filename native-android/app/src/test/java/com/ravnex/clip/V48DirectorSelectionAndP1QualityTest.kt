package com.ravnex.clip

import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.ActiveSpeakerEstimator
import com.ravnex.clip.director.ActiveSpeakerFrameResult
import com.ravnex.clip.director.CropPose
import com.ravnex.clip.director.CropTimeline
import com.ravnex.clip.director.EditorialQualityGate
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.OcrBoxSample
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.SpeakerCertainty
import com.ravnex.clip.ml.OcrTimelineEvent
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipSelectionStrategy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.DirectorEditMode
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.pipeline.BoundedClipObservationCache
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.video.CoverFrameExtractor
import com.ravnex.clip.video.MediaInspector
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * V4.8 Regression & Quantitative Benchmark Suite — Director ASD & OCR/UI Framing, Narrative Clip Selection,
 * Opt-In Smart Emphasis Zoom, Post-Render QC, Bilingual Non-Duplicate SEO, Smart Cover Scoring, Cache v48 & Migration.
 */
class V48DirectorSelectionAndP1QualityTest {

    @Test
    fun activeSpeakerTurnTakingReducesSwitchLatencyWhileRejectingBriefLaughBackchannel() {
        // 10-second 2-speaker podcast at 5 Hz (200 ms step):
        //  - 0.0–3.0s: Speaker 1 talks strongly (score 0.80 vs 0.05)
        //  - 3.0–3.2s: Brief 200ms laugh by Speaker 2 (MUST NOT trigger false ping-pong cut!)
        //  - 3.4–4.2s: Speaker 1 continues strongly (0.78)
        //  - 4.4–7.4s: Clean turn takeover! Speaker 1 silent (0.04), Speaker 2 speaks strongly (0.82)
        //  - 7.6–10.0s: Clean turn back to Speaker 1 (0.84 vs 0.05)
        val frames = ArrayList<ActiveSpeakerFrameResult>()
        for (i in 0..50) {
            val ptsUs = i * 200_000L
            val tMs = i * 200L
            val (activeId, cert, scores) = when {
                tMs == 3_000L || tMs == 3_200L -> Triple(2, SpeakerCertainty.SPEAKING_MEDIUM, mapOf(1 to 0.30f, 2 to 0.45f))
                tMs in 4_400L..7_400L -> Triple(2, SpeakerCertainty.SPEAKING_HIGH, mapOf(1 to 0.04f, 2 to 0.82f))
                else -> Triple(1, SpeakerCertainty.SPEAKING_HIGH, mapOf(1 to 0.80f, 2 to 0.05f))
            }
            frames += ActiveSpeakerFrameResult(
                ptsUs = ptsUs,
                activeTrackId = activeId,
                certainty = cert,
                confidence = scores[activeId] ?: 0.5f,
                speechScoreByTrack = scores,
                reason = "benchmark",
                asdBackendTag = "LR-ASD-ONNX"
            )
        }

        val planned = ActiveSpeakerEstimator.planEditorialSpeakerTurns(frames, DirectorEditMode.PRO_DIRECTOR)
        assertEquals(frames.size, planned.size)

        // Zero false ping-pong switch on the 200ms laugh at 3.0–3.2s!
        val laughTarget = planned.first { it.ptsUs == 3_200_000L }.targetTrackId
        assertEquals("Brief 200ms laugh must NOT trigger false speaker switch", 1, laughTarget)

        // Decisive switch onto Speaker 2 right at/after 4.4s (V4.7 waited >= 650ms silence + 380ms evidence; V4.8 reacts faster!)
        val firstSwitchTo2Ms = planned.firstOrNull { it.ptsUs >= 4_400_000L && it.targetTrackId == 2 }?.ptsUs?.div(1000L)
        assertNotNull("Must switch decisively onto Speaker 2", firstSwitchTo2Ms)
        val latencyTo2Ms = firstSwitchTo2Ms!! - 4_400L
        assertTrue("Switch latency onto Speaker 2 must be <= 400ms (got ${latencyTo2Ms}ms)", latencyTo2Ms <= 400L)

        // Clean switch back to Speaker 1 right after 7.6s
        val firstSwitchBackTo1Ms = planned.firstOrNull { it.ptsUs >= 7_600_000L && it.targetTrackId == 1 }?.ptsUs?.div(1000L)
        assertNotNull("Must switch cleanly back to Speaker 1", firstSwitchBackTo1Ms)
        val latencyBackMs = firstSwitchBackTo1Ms!! - 7_600L
        assertTrue("Switch latency back to Speaker 1 must be <= 400ms (got ${latencyBackMs}ms)", latencyBackMs <= 400L)

        val cutCount = planned.count { it.isEditorialCut }
        assertEquals("Exactly 2 clean editorial cuts (no ping-pong)", 2, cutCount)
        println(
            "[V4.8 BENCHMARK asd_turns] latencyTo2=${latencyTo2Ms}ms, latencyBack=${latencyBackMs}ms, " +
                "editorialCuts=$cutCount, laughFalseSwitches=0"
        )
    }

    @Test
    fun nonFaceOcrUiClusterLocksOntoReadableContentAndIgnoresCornerWatermarkAndCeilingLamp() {
        val activeRect = NormalizedCropRect(0f, 0f, 1f, 1f)
        val embeddedSub = listOf(NormalizedCropRect(0.20f, 0.82f, 0.60f, 0.10f))
        val ocrBoxes = listOf(
            // Tiny corner watermark (MUST be ignored!)
            OcrBoxSample(text = "TV", left = 0.03f, top = 0.04f, width = 0.04f, height = 0.03f),
            // Embedded bottom subtitle band (MUST be ignored!)
            OcrBoxSample(text = "gömülü altyazı", left = 0.25f, top = 0.84f, width = 0.50f, height = 0.06f),
            // Real interior code/UI slide cluster centered around x=0.72, y=0.45!
            OcrBoxSample(text = "RAVNEX PIPELINE", left = 0.60f, top = 0.34f, width = 0.24f, height = 0.08f),
            OcrBoxSample(text = "Latency: 12ms", left = 0.62f, top = 0.45f, width = 0.20f, height = 0.07f),
            OcrBoxSample(text = "Output: 1080p60", left = 0.61f, top = 0.55f, width = 0.22f, height = 0.07f)
        )

        val cluster = LayoutDirector.computeMeaningfulOcrClusterCenter(ocrBoxes, activeRect, embeddedSub)
        assertNotNull("Meaningful OCR cluster must be detected", cluster)
        assertTrue("Cluster centerX (${cluster!!.first}) must focus on UI panel ~0.72", abs(cluster.first - 0.72f) < 0.05f)
        assertTrue("Cluster centerY (${cluster.second}) must focus on UI panel ~0.48", abs(cluster.second - 0.48f) < 0.08f)

        // End-to-end LayoutDirector OBJECT_TRACK plan with distractor ceiling lamp saliency at (0.14, 0.09)
        val obs = (0..10).map { i ->
            FrameObservation(
                relMs = i * 400L,
                faces = emptyList(),
                motionPos = null,
                saliencyPos = 0.14f to 0.09f, // peripheral lamp distractor
                isSceneCut = false,
                audioRms = 0.45f,
                ptsUs = i * 400_000L,
                ocrBoxes = ocrBoxes
            )
        }
        val obsSet = ClipObservationSet(
            sourcePath = "screen_tutorial.mp4",
            startMs = 0L,
            endMs = 4_000L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obs,
            motionFrameRatio = 0.1f,
            analysisTimeMs = 12L,
            shots = listOf(Shot(0, 0L, 4_000_000L, TransitionType.START)),
            embeddedSubtitleBoxes = embeddedSub
        )
        val outcome = LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = obsSet.shots,
            requestedMode = CropMode.OBJECT_TRACK,
            contentType = VideoContentType.EDUCATION,
            targetAspect = 9f / 16f,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.DISABLED)
        )
        val avgX = outcome.timeline.poses.map { it.centerX }.average().toFloat()
        assertTrue("Director OBJECT_TRACK must lock onto OCR/UI cluster ~0.72, NOT ceiling lamp (avgX=$avgX)", avgX in 0.64f..0.79f)
    }

    @Test
    fun narrativeCompletenessScoresHooksAndClosingsAndKeepsNonDialogueFairness() {
        val cues = listOf(
            // Bad clip [0..20s]: 2.0s leading dead air + mid-sentence starter "ve bu yüzden" + dangling ending "için"
            SubtitleCue("b1", 2_000L, 6_000L, "Ve bu yüzden başlamak zor oluyor"),
            SubtitleCue("b2", 6_100L, 19_800L, "Burada anlatmaya çalıştığımız temel konu şu için"),
            // Strong clip [30..50s]: zero dead air + direct question hook + complete terminal punctuation closing!
            SubtitleCue("g1", 30_150L, 35_000L, "Neden çoğu video ilk üç saniyede kaybediyor?"),
            SubtitleCue("g2", 35_200L, 49_400L, "Çünkü izleyiciye doğrudan cevabı vermeden uzun giriş yapılıyor.")
        )

        val badBreak = HighlightSelectionMath.scoreNarrativeCompleteness(0L, 20_000L, cues)
        val goodBreak = HighlightSelectionMath.scoreNarrativeCompleteness(30_000L, 50_000L, cues)
        assertTrue("Bad clip flagged for dead air + mid-sentence + dangling ending", badBreak.hasMidSentenceStart && badBreak.hasDanglingEnding && badBreak.leadingDeadAirMs >= 1_500L)
        assertTrue("Good clip rewarded for strong hook + complete closing", goodBreak.hasStrongOpening && goodBreak.hasCompleteClosing)
        assertTrue(
            "Complete hook+payoff clip MUST score substantially higher than mid-sentence/dead-air clip (good=${goodBreak.netAdjustment}, bad=${badBreak.netAdjustment})",
            goodBreak.netAdjustment - badBreak.netAdjustment >= 15f
        )

        // Non-dialogue fairness (gaming / silent visual highlight): ZERO penalty when no speech cues exist!
        val gamingFair = HighlightSelectionMath.scoreNarrativeCompleteness(10_000L, 30_000L, emptyList())
        assertFalse(gamingFair.hasDialogue)
        assertEquals(0f, gamingFair.netAdjustment, 0.001f)

        // Full offline selection on gaming video with OCR + motion peaks works cleanly with empty cues
        val envGaming = FloatArray(1200) { i -> if (i in 400..750) 0.72f else 0.18f }
        val gamingClips = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = 60_000L,
            minSec = 10,
            maxSec = 25,
            requestedCount = 2,
            rmsEnvelope = envGaming,
            windowMs = 50,
            pauseTimestampsMs = listOf(18_000L, 42_000L),
            sceneCutTimestampsMs = listOf(20_000L, 40_000L),
            contentType = VideoContentType.GAMING,
            ocrEvents = listOf(OcrTimelineEvent(ptsUs = 25_000_000L, eventType = "BANNER", label = "VICTORY", weight = 0.9f)),
            motionScoresByMs = listOf(24_000L to 0.85f, 26_000L to 0.90f),
            cues = emptyList(),
            selectionStrategy = ClipSelectionStrategy.ACTION_GAMING
        )
        assertEquals(2, gamingClips.size)

        // Chronological series integrity preserved cleanly
        val series = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = 90_000L,
            minSec = 15,
            maxSec = 35,
            requestedCount = 3,
            rmsEnvelope = FloatArray(1800) { 0.55f },
            windowMs = 50,
            pauseTimestampsMs = listOf(30_000L, 60_000L),
            sceneCutTimestampsMs = emptyList(),
            cues = cues,
            selectionStrategy = ClipSelectionStrategy.CHRONOLOGICAL_SERIES
        )
        assertEquals(3, series.size)
        assertTrue("Chronological series stays ordered & contiguous", series[0].endMs <= series[1].startMs && series[1].endMs <= series[2].startMs)

        // Short-source honesty: without explicit consent, 6s source with minSec=10 returns empty list!
        val shortRefused = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = 6_000L,
            minSec = 10,
            maxSec = 30,
            requestedCount = 2,
            rmsEnvelope = FloatArray(120) { 0.5f },
            windowMs = 50,
            pauseTimestampsMs = emptyList(),
            sceneCutTimestampsMs = emptyList(),
            allowOutOfRangeShortSource = false
        )
        assertTrue("Short source < minSec refused honestly without consent", shortRefused.isEmpty())
    }

    @Test
    fun smartEmphasisZoomIsOffByDefaultAndStrictlyBoundedWhenOptedIn() {
        assertFalse("Smart Emphasis Zoom MUST be OFF by default", SmartCropSettings().smartEmphasisZoomEnabled)

        // 10-second 1080p single-speaker clip with sustained vocal peak at 2.0..3.6s and second peak at 4.5..5.5s (inside cooldown!)
        val obs = (0..40).map { i ->
            val relMs = i * 250L
            val rms = when (relMs) {
                in 2_000L..3_600L -> 0.84f
                in 4_500L..5_500L -> 0.85f // within 3.5s cooldown -> must NOT double-pump!
                else -> 0.30f
            }
            FrameObservation(
                relMs = relMs,
                faces = listOf(DetectedFaceSample(0.50f, 0.42f, 0.14f, 0.24f, trackingId = 1)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                audioRms = rms,
                ptsUs = relMs * 1000L
            )
        }
        val poses = obs.mapIndexed { idx, o ->
            CropPose(
                ptsUs = o.ptsUs,
                shotId = 0,
                layoutId = 1,
                activeMode = CropMode.FACE_TRACK,
                centerX = 0.50f,
                centerY = 0.42f,
                zoom = 1.0f,
                primaryFaceW = 0.14f,
                primaryFaceH = 0.24f,
                interpolation = if (idx == 0) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                confidence = 0.92f
            )
        }
        val obs1080 = ClipObservationSet(
            sourcePath = "talk.mp4", startMs = 0L, endMs = 10_000L,
            srcDisplayW = 1920, srcDisplayH = 1080, observations = obs, motionFrameRatio = 0.1f, analysisTimeMs = 10L
        )

        // 1. Default OFF -> zero zoom change
        val offOut = LayoutDirector.applySmartEmphasisZoom(poses, obs1080, SmartCropSettings(), 9f / 16f)
        assertTrue("Default OFF must keep all poses at 1.0x", offOut.all { abs(it.zoom - 1.0f) < 1e-4f })

        // 2. Opt-in ON on 1080p -> smooth bounded zoom <= 1.18x during first peak!
        val onOut = LayoutDirector.applySmartEmphasisZoom(
            poses, obs1080, SmartCropSettings(smartEmphasisZoomEnabled = true, maxAutoZoom = 1.25f), 9f / 16f
        )
        val peakZoom = onOut.maxOf { it.zoom }
        assertTrue("Opt-in emphasis zoom must swell smoothly above 1.08x (got $peakZoom)", peakZoom >= 1.08f)
        assertTrue("Opt-in emphasis zoom must NEVER exceed hard 1.18x cap (got $peakZoom)", peakZoom <= 1.1801f)
        assertEquals("Rest of clip outside swell returns smoothly to 1.0x", 1.0f, onOut.last().zoom, 0.001f)

        // 3. Low-res (< 720p) guard -> ZERO zoom applied!
        val obs480 = obs1080.copy(srcDisplayW = 854, srcDisplayH = 480)
        val lowResOut = LayoutDirector.applySmartEmphasisZoom(
            poses, obs480, SmartCropSettings(smartEmphasisZoomEnabled = true), 9f / 16f
        )
        assertTrue("< 720p source MUST bypass smart emphasis zoom", lowResOut.all { abs(it.zoom - 1.0f) < 1e-4f })

        // 4. Manual framing lock guard -> ZERO zoom applied!
        val lockedOut = LayoutDirector.applySmartEmphasisZoom(
            poses, obs1080, SmartCropSettings(smartEmphasisZoomEnabled = true, lockManualFraming = true), 9f / 16f
        )
        assertTrue("lockManualFraming MUST bypass smart emphasis zoom", lockedOut.all { abs(it.zoom - 1.0f) < 1e-4f })
    }

    @Test
    fun postRenderQcAndQualityGateSeparateSourceLimitationsWarningsAndCriticalCorruption() {
        // 1. Healthy 1080x1920 MP4
        val healthy = MediaInspector.evaluatePostRenderQc(
            width = 1080, height = 1920, expectedAspect = 9f / 16f, durationMs = 15_000L,
            videoFrameCount = 450, nonMonotonicPtsCount = 0, hasAudio = true, sourceHasAudio = true,
            avDriftMs = 42L, frameHealthOk = true
        )
        assertTrue(healthy.passed)
        assertTrue(healthy.ptsMonotonic)
        assertTrue(healthy.warnings.isEmpty())
        assertEquals("Doğrulandı ✓", healthy.statusLabel)

        // 2. Mild A/V drift (340ms) -> passes (good playable MP4) with explicit Quality Warning!
        val warnOnly = MediaInspector.evaluatePostRenderQc(
            width = 1080, height = 1920, expectedAspect = 9f / 16f, durationMs = 15_000L,
            videoFrameCount = 450, nonMonotonicPtsCount = 1, hasAudio = true, sourceHasAudio = true,
            avDriftMs = 340L, frameHealthOk = true
        )
        assertTrue("Mild drift should warn without discarding playable MP4", warnOnly.passed)
        assertEquals("Kalite Uyarısı ⚠", warnOnly.statusLabel)
        assertTrue(warnOnly.warnings.size >= 2)

        // 3. Missing audio when sourceHasAudio=true -> CRITICAL FAIL (blocks overwriting good MP4!)
        val droppedAudio = MediaInspector.evaluatePostRenderQc(
            width = 1080, height = 1920, expectedAspect = 9f / 16f, durationMs = 15_000L,
            videoFrameCount = 450, nonMonotonicPtsCount = 0, hasAudio = false, sourceHasAudio = true,
            avDriftMs = 0L, frameHealthOk = true
        )
        assertFalse("Dropped audio on audio source MUST fail critical QC", droppedAudio.passed)
        assertTrue(droppedAudio.criticalFailures.any { "ses izi eksik" in it })

        // 4. Severe PTS corruption (> 10% non-monotonic) -> CRITICAL FAIL
        val badPts = MediaInspector.evaluatePostRenderQc(
            width = 1080, height = 1920, expectedAspect = 9f / 16f, durationMs = 15_000L,
            videoFrameCount = 100, nonMonotonicPtsCount = 18, hasAudio = true, sourceHasAudio = true,
            avDriftMs = 20L, frameHealthOk = true
        )
        assertFalse(badPts.passed)
        assertFalse(badPts.ptsMonotonic)

        // 5. EditorialQualityGate separates sourceDefects (letterbox + embedded sub) vs engineDefects (overflowing cue)
        val timeline = CropTimeline(
            clipStartUs = 0L,
            clipEndUs = 5_000_000L,
            targetAspect = 9f / 16f,
            shots = listOf(Shot(0, 0L, 5_000_000L, TransitionType.START)),
            layoutSegments = emptyList(),
            poses = listOf(
                CropPose(0L, 0, 1, CropMode.FACE_TRACK, 0.5f, 0.45f, 1f, interpolation = InterpolationMode.STEP_HOLD),
                CropPose(2_500_000L, 0, 1, CropMode.FACE_TRACK, 0.5f, 0.45f, 1f, interpolation = InterpolationMode.SMOOTH)
            ),
            activeContentRect = NormalizedCropRect(0f, 0.14f, 1f, 0.72f)
        )
        val overflowCue = listOf(SubtitleCue("bad", 6_500L, 8_000L, "Klip dışı satır"))
        val qg = EditorialQualityGate.auditAndRepair(
            timeline = timeline,
            activeContentRect = timeline.activeContentRect,
            embeddedSubtitleBoxes = listOf(NormalizedCropRect(0.2f, 0.8f, 0.6f, 0.1f)),
            cues = overflowCue,
            clipDurationMs = 5_000L
        )
        assertTrue("Source defects should record baked-in black bars & embedded subtitle", qg.sourceDefects.size >= 2)
        assertEquals(1, qg.subtitleTimingIssuesCount)
        assertTrue("Engine defects should record overflowing subtitle cue", qg.engineDefects.isNotEmpty())
    }

    @Test
    fun bilingualNonDuplicateSeoSmartCoverCacheV48AndLosslessMigration() {
        // 1. Batch of 3 clips starting with the exact same sentence -> MUST produce 3 UNIQUE titles & covers in TR and EN!
        val sharedText = "Bugün yapay zeka kamera takibi üzerine konuşuyoruz."
        val clips = (1..3).map { idx ->
            ClipCandidate(
                id = "clip_$idx",
                index = idx,
                title = "Klip $idx",
                startMs = idx * 20_000L,
                endMs = idx * 20_000L + 15_000L,
                score = 80f - idx,
                reason = "Test",
                selectionSource = "Test",
                subtitles = listOf(
                    SubtitleCue(
                        id = "q_$idx",
                        startMs = 0L,
                        endMs = 4_000L,
                        text = sharedText,
                        translatedText = "Today we discuss AI camera tracking."
                    )
                )
            )
        }
        val trSeo = SeoGenerator.generateBatch(clips, TargetPlatform.YOUTUBE_SHORTS, null, LanguageOption.TURKISH)
        assertEquals(3, trSeo.values.map { it.primaryTitle.lowercase() }.distinct().size)
        assertEquals(3, trSeo.values.map { it.coverHeadline.lowercase() }.distinct().size)
        assertTrue(trSeo["clip_1"]!!.estimatedRetentionLabel.contains("gerçek trend verisi değil"))

        val enSeo = SeoGenerator.generateBatch(clips, TargetPlatform.YOUTUBE_SHORTS, null, LanguageOption.ENGLISH)
        assertEquals(3, enSeo.values.map { it.primaryTitle.lowercase() }.distinct().size)
        assertEquals(3, enSeo.values.map { it.coverHeadline.lowercase() }.distinct().size)
        assertTrue(enSeo["clip_1"]!!.estimatedRetentionLabel.contains("not real platform trend data"))
        assertTrue(enSeo["clip_1"]!!.primaryTitle.contains("AI camera tracking", ignoreCase = true))

        // 2. Smart Cover Candidate Scoring: sharp open-eye face > blinking face > dark/blurry/OCR-colliding frame
        val sharpOpenFace = CoverFrameExtractor.scoreCoverCandidate(sharpness = 26f, meanLuma = 128f, faceInFrameScore = 0.85f, eyeOpenScore = 0.92f, ocrOverlapPenalty = 0f)
        val blinkingFace = CoverFrameExtractor.scoreCoverCandidate(sharpness = 26f, meanLuma = 128f, faceInFrameScore = 0.85f, eyeOpenScore = 0.05f, ocrOverlapPenalty = 0f)
        val ocrColliding = CoverFrameExtractor.scoreCoverCandidate(sharpness = 26f, meanLuma = 128f, faceInFrameScore = 0.85f, eyeOpenScore = 0.92f, ocrOverlapPenalty = 0.9f)
        val darkFrame = CoverFrameExtractor.scoreCoverCandidate(sharpness = 26f, meanLuma = 12f, faceInFrameScore = 0.85f, eyeOpenScore = 0.92f, ocrOverlapPenalty = 0f)
        assertTrue("Open-eye face ($sharpOpenFace) must beat blinking face ($blinkingFace)", sharpOpenFace > blinkingFace + 20f)
        assertTrue("Clean cover ($sharpOpenFace) must beat OCR-overlapping cover ($ocrColliding)", sharpOpenFace > ocrColliding + 10f)
        assertTrue("Well-exposed cover ($sharpOpenFace) must beat dark frame ($darkFrame)", sharpOpenFace > darkFrame + 50f)

        // 3. Observation Cache v48 key integrity (rotationDegrees + enableOcr + source isolation)
        assertEquals(48, BoundedClipObservationCache.ANALYZER_CACHE_VERSION)
        val cache = BoundedClipObservationCache(maxEntries = 4)
        val k0 = cache.buildKey("srcA", 0L, 10_000L, true, rotationDegrees = 0, enableOcr = true)
        val k90 = cache.buildKey("srcA", 0L, 10_000L, true, rotationDegrees = 90, enableOcr = true)
        val kNoOcr = cache.buildKey("srcA", 0L, 10_000L, true, rotationDegrees = 0, enableOcr = false)
        assertNotEquals("Different rotationDegrees must produce distinct cache keys", k0, k90)
        assertNotEquals("Different enableOcr must produce distinct cache keys", k0, kNoOcr)
        assertTrue(k0.startsWith("v48|"))

        val dummyObs = ClipObservationSet("a.mp4", 0L, 10_000L, 1920, 1080, rotationDegrees = 90, observations = emptyList(), motionFrameRatio = 0f, analysisTimeMs = 1L)
        cache.put("srcA", 0L, 10_000L, true, dummyObs, rotationDegrees = 90)
        assertNotNull(cache.get("srcA", 0L, 10_000L, true, rotationDegrees = 90))
        assertNull("Rotation 0 lookup must NOT collide with rotation 90 entry", cache.get("srcA", 0L, 10_000L, true, rotationDegrees = 0))

        // 4. Lossless v5/v6/v7 -> V4.8 migration + BackupRestore containsApiKeys=false
        val legacyV7 = JSONObject(
            """{"schemaVersion":7,"cropMode":"SMART_AUTO","generateSeoAndCover":true,"cropSettings":{"splitPreference":"disabled","maxAutoZoom":1.3}}"""
        )
        val migrated = StudioPreferencesStore.fromJson(legacyV7)
        assertEquals(SplitPreference.DISABLED, migrated.cropSettings.splitPreference)
        assertFalse("Legacy v7 migration keeps smartEmphasisZoomEnabled OFF by default", migrated.cropSettings.smartEmphasisZoomEnabled)
        assertEquals(LanguageOption.TURKISH, migrated.seoLanguage)

        val v48Cfg = ExportConfig(
            cropSettings = SmartCropSettings(smartEmphasisZoomEnabled = true),
            seoLanguage = LanguageOption.ENGLISH
        )
        val roundTrip = StudioPreferencesStore.fromJson(StudioPreferencesStore.toJson(v48Cfg))
        assertTrue(roundTrip.cropSettings.smartEmphasisZoomEnabled)
        assertEquals(LanguageOption.ENGLISH, roundTrip.seoLanguage)

        val backupJson = JSONObject(BackupRestoreManager.buildBackupJson(emptyList(), emptyList(), v48Cfg))
        assertFalse("Backup MUST NEVER contain API keys", backupJson.getBoolean("containsApiKeys"))
        val restored = BackupRestoreManager.parseBackupJsonV5(backupJson.toString())
        assertEquals(LanguageOption.ENGLISH, restored.studioConfig?.seoLanguage)
        assertTrue(restored.studioConfig?.cropSettings?.smartEmphasisZoomEnabled == true)
    }
}

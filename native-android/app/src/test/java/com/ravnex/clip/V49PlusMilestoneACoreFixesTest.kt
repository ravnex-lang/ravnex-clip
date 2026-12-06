package com.ravnex.clip

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.ai.ModelHealthRegistry
import com.ravnex.clip.ai.ModelHealthState
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.RawHighlightSegment
import com.ravnex.clip.ai.Task
import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.CropPose
import com.ravnex.clip.director.CropTimeline
import com.ravnex.clip.director.EditorialQualityGate
import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.LayoutSegment
import com.ravnex.clip.director.OcrBoxSample
import com.ravnex.clip.director.Shot
import com.ravnex.clip.ml.OnDeviceOcrEngine
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.ExportedVideoInfo
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.seo.TurkishCasing
import com.ravnex.clip.storage.ClipBatchOperations
import com.ravnex.clip.storage.ClipListFilter
import com.ravnex.clip.storage.ClipListSort
import com.ravnex.clip.subtitle.SubtitleContextDisambiguator
import com.ravnex.clip.ui.ManualRoiMath
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * V4.9+ Milestone A P0 Field-Bug Regression Test Suite (Bugs A, B, C, D, E, F):
 *  - Bug A: ManualRoiMath + strict sourceFingerprint isolation (ROI for Video A NEVER leaks to Video B)
 *  - Bug B: Unified active + past job-group multi-select, search/filter/sort, idempotent Gallery save, badge count
 *  - Bug C: Root-cause fix for "Sadece" -> "SADECE" across OCR glossary, SubtitleContextDisambiguator, SeoGenerator & TurkishCasing
 *  - Bug D: Adjacent related clip merge within maxSec (and strict refusal when > maxSec or excluded)
 *  - Bug E: Honest 0-face metrics (never 100% fake faceCoverage!), layout-switch churn penalty & inter-shot hysteresis
 *  - Bug F: ModelHealthRegistry circuit breaker + AIOrchestrator 404 blacklisting & 429 shared-quota cooldown (MockWebServer)
 */
class V49PlusMilestoneACoreFixesTest {

    // -------------------------------------------------------------------------
    // BUG C: "Sadece" -> "SADECE" Root-Cause Elimination & Natural Turkish Casing
    // -------------------------------------------------------------------------

    @Test
    fun bugC_turkishCasingOcrDisambiguatorAndSeoNeverCorruptSadeceToAllCaps() {
        // 1. TurkishCasing normalizes stray ALL-CAPS common words while preserving real acronyms & brands
        assertEquals(
            "Sadece bu ayarı değiştirin ve VPN açın.",
            TurkishCasing.fixStrayAllCapsCommonWords("SADECE bu ayarı değiştirin ve VPN açın.")
        )
        assertEquals(
            "4K 60 FPS kayıt için sadece OBS yeterlidir.",
            TurkishCasing.fixStrayAllCapsCommonWords("4K 60 FPS kayıt için SADECE OBS yeterlidir.")
        )
        assertFalse(TurkishCasing.isLegitimateAllCapsToken("SADECE"))
        assertFalse(TurkishCasing.isLegitimateAllCapsToken("HEMEN"))
        assertFalse(TurkishCasing.isLegitimateAllCapsToken("ONLY"))
        assertTrue(TurkishCasing.isLegitimateAllCapsToken("VPN"))
        assertTrue(TurkishCasing.isLegitimateAllCapsToken("FPS"))
        assertTrue(TurkishCasing.isLegitimateAllCapsToken("AI"))
        assertTrue(TurkishCasing.isLegitimateAllCapsToken("4K"))
        assertTrue(TurkishCasing.isLegitimateAllCapsToken("RAVNEX"))

        // 2. OCR engine MUST NOT pollute glossaryTerms with ALL-CAPS banner words like "SADECE" or "HEMEN"
        val ocrFrames = listOf(
            1_000_000L to listOf(
                OcrBoxSample("SADECE İKİ DAKİKADA", 0.2f, 0.4f, 0.5f, 0.08f),
                OcrBoxSample("HEMEN İZLE", 0.2f, 0.5f, 0.3f, 0.08f),
                OcrBoxSample("VPN Kurulumu", 0.1f, 0.2f, 0.4f, 0.06f),
                OcrBoxSample("OBS Studio", 0.1f, 0.3f, 0.3f, 0.06f)
            ),
            3_000_000L to listOf(
                OcrBoxSample("SADECE İKİ DAKİKADA", 0.2f, 0.4f, 0.5f, 0.08f),
                OcrBoxSample("VPN Kurulumu", 0.1f, 0.2f, 0.4f, 0.06f),
                OcrBoxSample("OBS Studio", 0.1f, 0.3f, 0.3f, 0.06f)
            )
        )
        val ocrSummary = OnDeviceOcrEngine.analyzeFrames(ocrFrames)
        assertFalse("OCR glossary MUST reject SADECE: ${ocrSummary.glossaryTerms}", ocrSummary.glossaryTerms.any { it.equals("SADECE", ignoreCase = true) })
        assertFalse("OCR glossary MUST reject HEMEN: ${ocrSummary.glossaryTerms}", ocrSummary.glossaryTerms.any { it.equals("HEMEN", ignoreCase = true) })
        assertTrue("OCR glossary keeps genuine technical/brand terms: ${ocrSummary.glossaryTerms}", ocrSummary.glossaryTerms.any { it.contains("VPN") || it.contains("OBS") })

        // 3. SubtitleContextDisambiguator MUST keep "Sadece" natural even if an upstream caller passes "SADECE" in ocrContextTerms!
        val inputCues = listOf(
            SubtitleCue(startMs = 0L, endMs = 3_000L, text = "Sadece bu ayarı açarak sadece 2 dakikada hızlanabilirsiniz.")
        )
        val (disambCues, _) = SubtitleContextDisambiguator.disambiguateCues(
            cues = inputCues,
            customGlossary = listOf("VPN"),
            ocrContextTerms = listOf("SADECE", "HEMEN", "VPN")
        )
        val outText = disambCues.single().text
        assertFalse("Subtitle MUST NEVER contain corrupted ALL-CAPS 'SADECE': $outText", outText.contains("SADECE"))
        assertTrue("Subtitle preserves natural 'Sadece': $outText", outText.startsWith("Sadece"))

        // 4. SeoGenerator natural casing, honest trend note, YouTube-only tags, and up to 5 distinct titles
        val clip = ClipCandidate(
            id = "clip-sadece-1",
            index = 1,
            title = "SADECE bir ayarla VPN hızlandırma",
            startMs = 0L,
            endMs = 28_000L,
            score = 86f,
            reason = "Net anlatım",
            selectionSource = "Test",
            subtitles = listOf(
                SubtitleCue(startMs = 0L, endMs = 5_000L, text = "Sadece tek bir ayarla VPN bağlantısını hızlandırabilirsiniz. Üstelik ücretsiz bir yöntem.")
            )
        )
        val igSeo = SeoGenerator.buildLocalFallback(clip, TargetPlatform.INSTAGRAM_REELS, LanguageOption.TURKISH, maxAlternatives = 5)
        assertFalse("IG primaryTitle must not contain SADECE: ${igSeo.primaryTitle}", igSeo.primaryTitle.contains("SADECE"))
        assertFalse("IG coverHeadline must not contain SADECE: ${igSeo.coverHeadline}", igSeo.coverHeadline.contains("SADECE"))
        assertTrue("IG youtubeTags MUST be empty on Instagram Reels", igSeo.youtubeTags.isEmpty())
        assertTrue("Trend disclaimer must be honest", igSeo.estimatedRetentionLabel.contains("trend araştırması yapılmadı"))
        assertTrue("Extended fallback produces 3..5 distinct alternatives", igSeo.alternativeTitles.size in 3..5)

        val aiSeoJson = """
            [{
              "id":"clip-sadece-1",
              "primaryTitle":"SADECE bu ayarı aç ve VPN hızını artır",
              "alternativeTitles":["Kısa Başlık","Açıklayıcı Başlık","Merak Odaklı Başlık","Olay Odaklı Başlık","Kitle Odaklı Başlık"],
              "description":"SADECE iki dakikada kurulum.",
              "keywords":["vpn","ayar"],
              "hashtags":["Reels","vpn"],
              "youtubeTags":["should_be_stripped_on_ig"],
              "coverHeadline":"SADECE BU AYAR",
              "summary":"Özet",
              "targetAudience":"Kullanıcılar",
              "hookSuggestion":"İlk 2 sn",
              "retentionEstimate":"Yüksek"
            }]
        """.trimIndent()
        val parsedIg = SeoGenerator.parseSeoBatchJson(aiSeoJson, listOf(clip), TargetPlatform.INSTAGRAM_REELS, "AI: Test")["clip-sadece-1"]!!
        assertFalse("AI SEO primaryTitle strips stray SADECE: ${parsedIg.primaryTitle}", parsedIg.primaryTitle.contains("SADECE"))
        assertTrue("AI SEO keeps real VPN acronym: ${parsedIg.primaryTitle}", parsedIg.primaryTitle.contains("VPN"))
        assertFalse("AI SEO coverHeadline strips stray SADECE: ${parsedIg.coverHeadline}", parsedIg.coverHeadline.contains("SADECE"))
        assertEquals("AI SEO supports up to 5 alternatives", 5, parsedIg.alternativeTitles.size)
        assertTrue("AI SEO strips youtubeTags on Instagram Reels", parsedIg.youtubeTags.isEmpty())
    }

    // -------------------------------------------------------------------------
    // BUG A: Manual ROI Math & Strict Source Fingerprint Isolation
    // -------------------------------------------------------------------------

    @Test
    fun bugA_manualRoiMathAndStrictSourceFingerprintIsolation() {
        // 1. ManualRoiMath clamping, translation, resize & corner presets stay cleanly inside [0..1]
        val br = ManualRoiMath.cornerPreset("bottom_right")
        val moved = ManualRoiMath.translate(br, dxNorm = 0.50f, dyNorm = 0.50f)
        assertEquals(1f, moved.left + moved.width, 0.001f)
        assertEquals(1f, moved.top + moved.height, 0.001f)

        val resized = ManualRoiMath.resize(br, dLeft = -0.10f, dTop = -0.05f, dRight = 0.25f, dBottom = 0.25f)
        assertTrue(resized.left >= 0f && resized.top >= 0f)
        assertTrue(resized.left + resized.width <= 1.0001f)
        assertTrue(resized.top + resized.height <= 1.0001f)

        val tiny = ManualRoiMath.resize(br, dLeft = 0.90f, dTop = 0.90f, minW = 0.10f, minH = 0.10f)
        assertTrue("Resize enforces min width", tiny.width >= 0.099f)
        assertTrue("Resize enforces min height", tiny.height >= 0.099f)

        // 2. Strict Source Fingerprint Isolation: Manual ROI saved for Video A MUST NEVER leak onto Video B!
        val manualCam = NormalizedCropRect(0.72f, 0.68f, 0.26f, 0.28f)
        val shot = Shot(0, 0L, 10_000_000L, TransitionType.START, 1f, 0f, "single")
        val obsList = listOf(
            FrameObservation(
                relMs = 1_000L,
                faces = listOf(DetectedFaceSample(normX = 0.50f, normY = 0.42f, normW = 0.18f, normH = 0.28f)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false
            ),
            FrameObservation(
                relMs = 5_000L,
                faces = listOf(DetectedFaceSample(normX = 0.51f, normY = 0.42f, normW = 0.18f, normH = 0.28f)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false
            )
        )
        val obsVideoB = ClipObservationSet(
            sourcePath = "/tmp/video_b.mp4",
            startMs = 0L,
            endMs = 10_000L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obsList,
            motionFrameRatio = 0.10f,
            analysisTimeMs = 10L,
            shots = listOf(shot),
            sourceFingerprint = "video_B_podcast_fp"
        )
        val settingsForVideoA = SmartCropSettings(
            gamingWebcamPreference = GamingWebcamPreference.ON,
            gamingPanelStyle = GamingPanelStyle.AUTO_TOP_CAM,
            manualWebcamRoi = manualCam,
            manualRoiSourceFingerprint = "video_A_gaming_fp"
        )
        val outcomeB = LayoutDirector.planTimeline(
            obsSet = obsVideoB,
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = CropTrackMath.TARGET_ASPECT,
            contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = settingsForVideoA
        )
        assertNotEquals(
            "Manual webcam ROI belonging to Video A must NEVER trigger GAMING_FACECAM on Video B!",
            CropMode.GAMING_FACECAM,
            outcomeB.cropPlan.resolvedMode
        )

        // Matching fingerprint MUST honor manual webcam ROI cleanly!
        val obsVideoA = obsVideoB.copy(sourcePath = "/tmp/video_a.mp4", sourceFingerprint = "video_A_gaming_fp")
        val outcomeA = LayoutDirector.planTimeline(
            obsSet = obsVideoA,
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = CropTrackMath.TARGET_ASPECT,
            contentType = VideoContentType.GAMING,
            cropSettings = settingsForVideoA
        )
        assertEquals(
            "Matching sourceFingerprint manual webcam ROI must activate GAMING_FACECAM",
            CropMode.GAMING_FACECAM,
            outcomeA.cropPlan.resolvedMode
        )
        assertNotNull("Detected panel camSourceRect must reflect manual ROI", outcomeA.timeline.poses.first().camSourceRect)
    }

    // -------------------------------------------------------------------------
    // BUG B: Unified Active + Past Job Batch Operations & Idempotent Gallery Save
    // -------------------------------------------------------------------------

    @Test
    fun bugB_unifiedPastJobGroupsSearchFilterSortAndIdempotentBatchSave() {
        val savedClip = ClipCandidate(
            id = "past-1",
            index = 1,
            sourceDisplayName = "OyunKaydi.mp4",
            title = "Boss Savaşı",
            startMs = 0L,
            endMs = 25_000L,
            score = 88f,
            reason = "Aksiyon",
            selectionSource = "AI",
            status = ClipStatus.READY,
            outputFile = File("/tmp/fake_past_1.mp4"),
            exportInfo = ExportedVideoInfo(
                width = 1080, height = 1920, fps = 60f, durationMs = 25_000L,
                fileSizeBytes = 12_000_000L, bitrateKbps = 8000, hasAudio = true,
                videoCodec = "video/avc", encoderUsed = "OMX.qcom",
                savedGalleryUri = "content://media/external/video/media/999"
            )
        )
        val unsavedClip = ClipCandidate(
            id = "past-2",
            index = 2,
            sourceDisplayName = "OyunKaydi.mp4",
            title = "Final Anı",
            startMs = 30_000L,
            endMs = 70_000L,
            score = 92f,
            reason = "Final",
            selectionSource = "AI",
            status = ClipStatus.READY,
            outputFile = File("/tmp/fake_past_2.mp4")
        )
        val failedClip = ClipCandidate(
            id = "past-3",
            index = 3,
            sourceDisplayName = "Podcast.mp4",
            title = "Bozuk Klip",
            startMs = 0L,
            endMs = 15_000L,
            score = 60f,
            reason = "Hata",
            selectionSource = "Yerel",
            status = ClipStatus.FAILED
        )
        val pastJobs = listOf(
            JobRecord("job-old", 1_000L, "fp1", "OyunKaydi.mp4", 300_000L, "1920x1080", 60f, TargetPlatform.YOUTUBE_SHORTS, listOf(savedClip, unsavedClip), completed = true),
            JobRecord("job-new", 2_000L, "fp2", "Podcast.mp4", 600_000L, "1920x1080", 30f, TargetPlatform.INSTAGRAM_REELS, listOf(failedClip), completed = true)
        )

        // Even when activeClips is EMPTY (e.g., after app restart!), past job groups work fully!
        val allGroups = ClipBatchOperations.buildJobGroups(
            activeJobId = "",
            activeClips = emptyList(),
            jobHistory = pastJobs,
            sort = ClipListSort.NEWEST
        )
        assertEquals(2, allGroups.size)
        assertEquals("job-new", allGroups[0].groupId)
        assertEquals("job-old", allGroups[1].groupId)

        // Filter UNSAVED returns ONLY past-2 (skips already saved past-1 & failed past-3)
        val unsavedGroups = ClipBatchOperations.buildJobGroups(
            activeJobId = "",
            activeClips = emptyList(),
            jobHistory = pastJobs,
            filter = ClipListFilter.UNSAVED
        )
        assertEquals(1, unsavedGroups.size)
        assertEquals(listOf("past-2"), unsavedGroups[0].clips.map { it.id })

        // Search query matches title/source across past jobs
        val searchGroups = ClipBatchOperations.buildJobGroups(
            activeJobId = "",
            activeClips = emptyList(),
            jobHistory = pastJobs,
            searchQuery = "boss"
        )
        assertEquals(listOf("past-1"), searchGroups.flatMap { it.clips }.map { it.id })

        // Idempotent Gallery batch save skips already saved clips & missing files
        val savePlan = ClipBatchOperations.planGalleryBatchSave(
            selectedClips = listOf(savedClip, unsavedClip, failedClip),
            skipAlreadySaved = true,
            fileExistsCheck = { it.status == ClipStatus.READY }
        )
        assertEquals(listOf("past-2"), savePlan.toSave.map { it.id })
        assertEquals(1, savePlan.alreadySavedCount)
        assertEquals(1, savePlan.missingFileCount)

        // Bottom-bar badge counts ALL distinct active + history clips without double counting
        assertEquals(3, ClipBatchOperations.totalDistinctClipCount(listOf(savedClip), pastJobs))
    }

    // -------------------------------------------------------------------------
    // BUG D: Adjacent Related Clip Merge & Hard Max-Duration Guard
    // -------------------------------------------------------------------------

    @Test
    fun bugD_adjacentRelatedSegmentsMergeWithinMaxSecAndNeverExceedMaxSec() {
        val cues = listOf(
            SubtitleCue(startMs = 0L, endMs = 10_000L, text = "Bugün yapay zeka kadraj sisteminin ilk adımını anlatıyorum."),
            SubtitleCue(startMs = 10_000L, endMs = 20_000L, text = "Yapay zeka kadraj sistemi yüzü ve konuşmacıyı takip eder."),
            SubtitleCue(startMs = 21_000L, endMs = 33_000L, text = "Ayrıca yapay zeka kadraj sistemi ikinci aşamada sahne geçişlerini korur."),
            SubtitleCue(startMs = 33_000L, endMs = 46_000L, text = "Sonuç olarak yapay zeka kadraj sistemi temiz Shorts çıktısı verir.")
        )
        val segs = listOf(
            RawHighlightSegment("Yapay Zeka Kadraj 1", 0L, 20_000L, 84f, "İlk kısım", source = "AI"),
            RawHighlightSegment("Yapay Zeka Kadraj 2", 21_000L, 46_000L, 86f, "Devam", source = "AI")
        )

        // Under maxSec = 60: 20s + 1s gap + 25s = 46s <= 60s -> MUST merge into 1 cohesive 46s clip!
        val merged60 = HighlightSelectionMath.mergeAdjacentRelatedSegments(
            segments = segs,
            cues = cues,
            minSec = 15,
            maxSec = 60,
            sourceDurationMs = 120_000L
        )
        assertEquals("Related adjacent 20s+25s segments must merge under max60", 1, merged60.size)
        assertEquals(0L, merged60[0].startMs)
        assertEquals(46_000L, merged60[0].endMs)

        // Under maxSec = 30: 46s > 30s -> MUST STRICTLY REFUSE merge!
        val kept30 = HighlightSelectionMath.mergeAdjacentRelatedSegments(
            segments = segs,
            cues = cues,
            minSec = 15,
            maxSec = 30,
            sourceDurationMs = 120_000L
        )
        assertEquals("Strict maxSec=30 must forbid merging into 46s clip", 2, kept30.size)

        // Excluded sponsor range sitting in between MUST also block merge!
        val blockedByExcluded = HighlightSelectionMath.mergeAdjacentRelatedSegments(
            segments = segs,
            cues = cues,
            minSec = 15,
            maxSec = 60,
            sourceDurationMs = 120_000L,
            excludedRanges = listOf(15_000L to 30_000L)
        )
        assertEquals("Excluded range overlap must prevent merge", 2, blockedByExcluded.size)
    }

    // -------------------------------------------------------------------------
    // BUG E: Honest 0-Face Metrics, Churn Penalty & Inter-Shot Hysteresis
    // -------------------------------------------------------------------------

    @Test
    fun bugE_honestZeroFaceMetricsChurnPenaltyAndInterShotHysteresis() {
        // 1. Inter-shot hysteresis eliminates < 1.35s sandwich flip-flop between identical surrounding layouts
        val segs = listOf(
            LayoutSegment(layoutId = 0, shotId = 0, startPtsUs = 0L, endPtsUs = 4_000_000L, layout = CropMode.FACE_TRACK, reason = "shot0"),
            LayoutSegment(layoutId = 1, shotId = 1, startPtsUs = 4_000_000L, endPtsUs = 4_900_000L, layout = CropMode.BLUR_BG, reason = "micro_flip"),
            LayoutSegment(layoutId = 2, shotId = 2, startPtsUs = 4_900_000L, endPtsUs = 10_000_000L, layout = CropMode.FACE_TRACK, reason = "shot2")
        )
        val poses = listOf(
            CropPose(ptsUs = 0L, shotId = 0, layoutId = 0, activeMode = CropMode.FACE_TRACK, centerX = 0.5f, centerY = 0.45f, zoom = 1.1f, interpolation = InterpolationMode.STEP_HOLD),
            CropPose(ptsUs = 4_000_000L, shotId = 1, layoutId = 1, activeMode = CropMode.BLUR_BG, centerX = 0.5f, centerY = 0.50f, zoom = 1.0f, interpolation = InterpolationMode.STEP_HOLD),
            CropPose(ptsUs = 4_900_000L, shotId = 2, layoutId = 2, activeMode = CropMode.FACE_TRACK, centerX = 0.5f, centerY = 0.45f, zoom = 1.1f, interpolation = InterpolationMode.STEP_HOLD)
        )
        val (stabilizedSegs, stabilizedPoses) = LayoutDirector.suppressRapidInterShotLayoutChurn(segs, poses)
        assertEquals("Sandwich <1.35s flip-flop must stabilize to surrounding FACE_TRACK", CropMode.FACE_TRACK, stabilizedSegs[1].layout)
        assertEquals(CropMode.FACE_TRACK, stabilizedPoses[1].activeMode)

        // 2. EditorialQualityGate with 0 faces & 10 rapid mode switches MUST NEVER report 100% fake faceCoverage!
        val churnPoses = (0..10).map { i ->
            CropPose(
                ptsUs = i * 1_500_000L,
                shotId = i,
                layoutId = i,
                activeMode = if (i % 2 == 0) CropMode.OBJECT_TRACK else CropMode.BLUR_BG,
                centerX = 0.5f,
                centerY = 0.5f,
                zoom = 1.0f,
                interpolation = InterpolationMode.STEP_HOLD,
                sharpAreaRatio = 0.85f
            )
        }
        val churnTimeline = CropTimeline(
            clipStartUs = 0L,
            clipEndUs = 15_000_000L,
            targetAspect = CropTrackMath.TARGET_ASPECT,
            shots = churnPoses.mapIndexed { idx, p -> Shot(idx, p.ptsUs, p.ptsUs + 1_500_000L, TransitionType.HARD_CUT, 0.8f, 0.5f, "cut") },
            layoutSegments = churnPoses.mapIndexed { idx, p ->
                LayoutSegment(idx, idx, p.ptsUs, p.ptsUs + 1_500_000L, p.activeMode)
            },
            poses = churnPoses
        )
        val zeroFaceObs = listOf(
            FrameObservation(relMs = 2_000L, faces = emptyList(), motionPos = null, saliencyPos = null, isSceneCut = false),
            FrameObservation(relMs = 8_000L, faces = emptyList(), motionPos = null, saliencyPos = null, isSceneCut = false)
        )
        val qa = EditorialQualityGate.auditAndRepair(
            timeline = churnTimeline,
            observations = zeroFaceObs,
            cues = emptyList(),
            clipDurationMs = 15_000L
        )
        assertFalse("0-face clip MUST set faceCoverageAvailable = false", qa.faceCoverageAvailable)
        assertEquals("0-face clip MUST NOT fabricate 100% faceCoverage", 0f, qa.faceCoverageRatio, 0.001f)
        assertTrue(
            "High layout churn + 0 faces must NOT produce inflated 100% score (got ${qa.framingQualityScore})",
            qa.framingQualityScore < 0.85f
        )
        assertTrue("Breakdown must explain N/A face coverage", qa.framingQualityBreakdownTr.contains("N/A"))
    }

    // -------------------------------------------------------------------------
    // BUG F: ModelHealthRegistry Circuit Breaker & 404/429 Anti-Loop (MockWebServer)
    // -------------------------------------------------------------------------

    @Test
    fun bugF_circuitBreakerStopsDuplicate404CallsAndHandles429SharedQuotaAnd401() {
        val fakeClock = AtomicLong(1_000_000L)
        val registry = ModelHealthRegistry(clockMs = { fakeClock.get() })

        // 1. Unit verification of 404 cross-task blacklist, 429 shared daily quota, 401 provider block & clearProvider
        registry.recordHttpError(Provider.GEMINI, "gemini-dead-1.0", Task.CONTENT_ANALYSIS, 404, "Model not found")
        assertTrue(registry.checkSkip(Provider.GEMINI, "gemini-dead-1.0", Task.CONTENT_ANALYSIS).shouldSkip)
        assertTrue("404 blacklists dead model across SEO task too", registry.checkSkip(Provider.GEMINI, "gemini-dead-1.0", Task.SEO).shouldSkip)
        assertFalse("Healthy sibling model stays usable", registry.checkSkip(Provider.GEMINI, "gemini-2.5-flash", Task.CONTENT_ANALYSIS).shouldSkip)

        registry.recordHttpError(
            Provider.OPENROUTER, "qwen/qwen3:free", Task.SEO, 429,
            "Rate limit exceeded: free-models-per-day"
        )
        val orSkip = registry.checkSkip(Provider.OPENROUTER, "meta-llama/llama-3.3:free", Task.SEO)
        assertTrue("Daily shared OpenRouter :free quota cools down sibling :free models immediately", orSkip.shouldSkip)
        assertEquals(ModelHealthState.QUOTA_EXHAUSTED_429, orSkip.state)

        registry.recordHttpError(Provider.GROQ, "llama-3.3-70b-versatile", Task.SEO, 401, "Invalid API key")
        assertEquals(ModelHealthState.AUTH_INVALID, registry.checkSkip(Provider.GROQ, "any-model", Task.SEO).state)
        registry.clearProvider(Provider.GROQ)
        assertFalse("Updating key / clearing provider restores health immediately", registry.checkSkip(Provider.GROQ, "any-model", Task.SEO).shouldSkip)

        // 2. End-to-end MockWebServer verification: 2nd AIOrchestrator call MUST skip 404 model with ZERO duplicate 404 HTTP requests!
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            val sharedRegistry = ModelHealthRegistry(clockMs = { fakeClock.get() })
            val catalogJson = """{"models":[
                {"name":"models/gemini-2.5-flash-lite","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}
            ]}"""

            // Call #1: /models -> 200, first model -> 404 (blacklisted!), second model -> 200 OK
            server.enqueue(MockResponse().setResponseCode(200).setBody(catalogJson))
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Model retired"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"candidates":[{"content":{"parts":[{"text":"Birinci yanıt"}]}}]}"""))

            // Call #2: /models -> 200 (after invalidation), MUST immediately skip dead model and call healthy model -> 200 OK!
            server.enqueue(MockResponse().setResponseCode(200).setBody(catalogJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"candidates":[{"content":{"parts":[{"text":"İkinci yanıt"}]}}]}"""))

            val orch = AIOrchestrator(
                keyProvider = { if (it == Provider.GEMINI) "test-key" else null },
                baseUrlOverrides = mapOf(Provider.GEMINI to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient(),
                retryBackoffBaseMs = 10L,
                healthRegistry = sharedRegistry
            )

            val r1 = orch.complete(Task.CONTENT_ANALYSIS, "İlk istek")
            assertEquals("Birinci yanıt", r1.text)
            assertTrue("First call transparently fell back after 404", r1.wasFallback)

            val r2 = orch.complete(Task.SEO, "İkinci istek")
            assertEquals("İkinci yanıt", r2.text)
            assertEquals("Second call used healthy model directly without hitting dead 404 model again", r1.model, r2.model)
            assertEquals(
                "Total HTTP requests MUST be exactly 5 (1 catalog + 1 404 + 1 ok + 1 catalog + 1 ok — ZERO duplicate 404!)",
                5,
                server.requestCount
            )
        } finally {
            server.shutdown()
        }
    }
}

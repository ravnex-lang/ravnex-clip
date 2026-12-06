package com.ravnex.clip

import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.CropPose
import com.ravnex.clip.director.CropTimeline
import com.ravnex.clip.director.EditorialQualityGate
import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.LayoutPolicy
import com.ravnex.clip.director.LayoutSegment
import com.ravnex.clip.director.Shot
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.ExportedVideoInfo
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.PersonalWatermarkConfig
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.SubtitleOutputMode
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.storage.ClipBatchOperations
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.storage.ProductionPresetStore
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleStyleStore
import com.ravnex.clip.video.MediaInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V4.9+ Completion (4.9.2) M1 Regression Suite:
 *  - A03 Alt 2 (`LOWER_BOTTOM`) exact pixel delta (1080p & 4K), explicitPositionLock immunity from heuristic shift,
 *    built-in preset preservation, visualConfigFingerprint, revisioned Gallery tracking & JobHistoryStore persistence.
 *  - A04 Manual Webcam & Game ROI real pixel wiring into LayoutDirector (`camSourceRect` + `gameSourceRect`),
 *    strict fingerprint isolation, and ExportConfig policy conflict detection + 1-tap resolution.
 */
class V492CoreAlt2WebcamAndDirectorTest {

    @Test
    fun alt2ExactPixelDeltaAndExplicitLockImmunityFromHeuristicShift() {
        // 1. Exact pixel delta verification on 1080x1920 and 2160x3840 (4K)
        val delta1080 = SubtitleLayoutMath.computeAlt2DeltaPx(1080f, 1920f)
        val delta4k = SubtitleLayoutMath.computeAlt2DeltaPx(2160f, 3840f)
        assertTrue("1080x1920 Alt 2 delta should be ~67..87 px (actual=$delta1080)", delta1080 in 67f..87f)
        assertTrue("2160x3840 Alt 2 delta should be ~134..174 px (actual=$delta4k)", delta4k in 134f..174f)
        assertEquals(delta1080 * 2f, delta4k, 0.25f)

        // 2. When user explicitly selects Alt 2 (explicitPositionLock = true), heuristic bottom-text detection MUST NOT drag it upward!
        val lockedAlt2 = SubtitleStyle(
            position = SubtitlePosition.LOWER_BOTTOM,
            avoidEmbeddedSubtitles = true,
            explicitPositionLock = true
        )
        val (resolvedBurned, burnedNote) = SubtitleLayoutMath.resolveBurnedTextSafeStyle(
            style = lockedAlt2,
            detectedZone = MediaInspector.BurnedTextZone.BOTTOM,
            embeddedSubtitleBoxes = listOf(NormalizedCropRect(0.15f, 0.78f, 0.70f, 0.12f))
        )
        assertNull("Locked Alt 2 must NOT be overridden with customVerticalY", resolvedBurned.customVerticalY)
        assertEquals(SubtitlePosition.LOWER_BOTTOM, resolvedBurned.position)
        assertNull(burnedNote)

        // 3. EditorialQualityGate MUST ALSO respect locked Alt 2 even with bottom HUD & embedded boxes!
        val dummyShot = Shot(0, 0L, 5_000_000L, TransitionType.START, 1f, 0f, "single")
        val dummyPose = CropPose(
            ptsUs = 0L,
            shotId = 0,
            layoutId = 0,
            activeMode = CropMode.GAMING_FACECAM,
            interpolation = InterpolationMode.SMOOTH,
            centerX = 0.5f,
            centerY = 0.5f,
            zoom = 1f,
            camSourceRect = NormalizedCropRect(0.74f, 0.68f, 0.24f, 0.28f),
            camDestRect = NormalizedCropRect(0f, 0f, 1f, 0.30f),
            gameSourceRect = NormalizedCropRect(0.1f, 0.05f, 0.8f, 0.9f),
            gameDestRect = NormalizedCropRect(0f, 0.30f, 1f, 0.70f)
        )
        val dummyTimeline = CropTimeline(
            clipStartUs = 0L,
            clipEndUs = 5_000_000L,
            targetAspect = CropTrackMath.TARGET_ASPECT,
            shots = listOf(dummyShot),
            layoutSegments = listOf(
                LayoutSegment(
                    layoutId = 0,
                    shotId = 0,
                    startPtsUs = 0L,
                    endPtsUs = 5_000_000L,
                    layout = CropMode.GAMING_FACECAM,
                    reason = "test"
                )
            ),
            poses = listOf(dummyPose)
        )
        val gateRes = EditorialQualityGate.auditAndRepair(
            timeline = dummyTimeline,
            subtitleStyle = lockedAlt2,
            hudProtectedRects = listOf(NormalizedCropRect(0.25f, 0.80f, 0.50f, 0.14f)),
            userLockedSubtitlePosition = false, // Even if caller didn't pass flag, explicitPositionLock protects it!
            layoutPolicy = LayoutPolicy.resolve(SmartCropSettings()),
            embeddedSubtitleBoxes = listOf(NormalizedCropRect(0.15f, 0.80f, 0.70f, 0.12f))
        )
        val effectiveGateStyle = gateRes.adjustedSubtitleStyle ?: lockedAlt2
        assertNull("EditorialQualityGate must NOT push locked Alt 2 upward!", effectiveGateStyle.customVerticalY)
        assertEquals(SubtitlePosition.LOWER_BOTTOM, effectiveGateStyle.position)

        // 4. Persistence round-trip for explicitPositionLock
        val restored = SubtitleStyleStore.fromJson(SubtitleStyleStore.toJson(lockedAlt2))
        assertTrue(restored.explicitPositionLock)
        assertEquals(SubtitlePosition.LOWER_BOTTOM, restored.position)
        assertTrue(restored.effectivePositionSummaryTr(1080f, 1920f).contains("86.5"))
    }

    @Test
    fun builtInPresetsPreserveAlt2WatermarkAndManualRoiWhileFingerprintsDetectStyleChanges() {
        val manualCam = NormalizedCropRect(0.72f, 0.68f, 0.25f, 0.28f)
        val userCfg = ExportConfig(
            subtitleStyle = SubtitleStyle(
                position = SubtitlePosition.LOWER_BOTTOM,
                explicitPositionLock = true,
                personalWatermark = PersonalWatermarkConfig(enabled = true, text = "@benimkanalim")
            ),
            speechLanguage = "tr",
            translateTo = LanguageOption.ENGLISH,
            seoLanguage = LanguageOption.ENGLISH,
            activeBrandProfileId = "brand_pro",
            aiExecutionPolicyId = "local_only",
            cropSettings = SmartCropSettings(
                manualWebcamRoi = manualCam,
                manualRoiSourceFingerprint = "fp_video_alpha"
            )
        )

        for (preset in ProductionPresetStore.builtInPresets()) {
            val applied = ProductionPresetStore.applyPresetPreservingUserStyle(userCfg, preset)
            assertEquals("Built-in preset '${preset.name}' wiped Alt 2!", SubtitlePosition.LOWER_BOTTOM, applied.subtitleStyle.position)
            assertTrue("Built-in preset '${preset.name}' wiped explicitPositionLock!", applied.subtitleStyle.explicitPositionLock)
            assertTrue("Built-in preset '${preset.name}' wiped Watermark!", applied.subtitleStyle.personalWatermark.enabled)
            assertEquals("@benimkanalim", applied.subtitleStyle.personalWatermark.text)
            assertEquals("brand_pro", applied.activeBrandProfileId)
            assertEquals("local_only", applied.aiExecutionPolicyId)
            assertEquals(manualCam, applied.cropSettings.manualWebcamRoi)
            assertEquals("fp_video_alpha", applied.cropSettings.manualRoiSourceFingerprint)
        }

        // Visual config fingerprint MUST change when switching BOTTOM -> LOWER_BOTTOM or toggling watermark
        val fpBottom = SubtitleStyle(position = SubtitlePosition.BOTTOM).visualConfigFingerprint()
        val fpAlt2 = SubtitleStyle(position = SubtitlePosition.LOWER_BOTTOM, explicitPositionLock = true).visualConfigFingerprint()
        val fpAlt2Wm = SubtitleStyle(
            position = SubtitlePosition.LOWER_BOTTOM,
            explicitPositionLock = true,
            personalWatermark = PersonalWatermarkConfig(enabled = true, text = "@kanal")
        ).visualConfigFingerprint()
        assertNotEquals(fpBottom, fpAlt2)
        assertNotEquals(fpAlt2, fpAlt2Wm)
    }

    @Test
    fun outputRevisionPersistenceAndGalleryRevisionInvalidationWorkCleanly() {
        val clipRev1 = ClipCandidate(
            id = "clip_rev_test",
            jobId = "job_rev_1",
            sourceFingerprint = "fp_same_source",
            index = 1,
            title = "Rev Test",
            startMs = 0L,
            endMs = 15_000L,
            score = 88f,
            reason = "test",
            selectionSource = "test",
            status = ClipStatus.READY,
            outputRevision = 1,
            savedGalleryRevision = 1,
            visualConfigFingerprint = "vfp_bottom_1",
            effectiveSubtitlePositionSummary = "Alt · Y=%82.0",
            framingTelemetrySummary = "İstenen: Akıllı → Render: Yüz Takibi",
            exportInfo = ExportedVideoInfo(
                width = 1080, height = 1920, fps = 30f, durationMs = 15_000L,
                fileSizeBytes = 2_000_000L, bitrateKbps = 5000, hasAudio = true,
                videoCodec = "avc", encoderUsed = "test", healthCheckPassed = true,
                savedGalleryUri = "content://media/external/video/media/101"
            )
        )
        assertTrue(clipRev1.isCurrentRevisionSavedToGallery)

        // When re-rendered as Rev #2 with Alt 2, stale Gallery URI must NOT mark Rev #2 as saved!
        val clipRev2 = clipRev1.copy(
            outputRevision = 2,
            savedGalleryRevision = 1,
            visualConfigFingerprint = "vfp_alt2_2",
            effectiveSubtitlePositionSummary = "Alt 2 · Y=%86.5 · Kilitli"
        )
        assertFalse(clipRev2.isCurrentRevisionSavedToGallery)
        val savePlan = ClipBatchOperations.planGalleryBatchSave(
            selectedClips = listOf(clipRev1, clipRev2),
            skipAlreadySaved = true,
            fileExistsCheck = { true }
        )
        assertEquals(1, savePlan.alreadySavedCount)
        assertEquals(listOf("clip_rev_test"), savePlan.toSave.map { it.id })
        assertEquals(2, savePlan.toSave.first().outputRevision)

        // JobHistoryStore JSON round-trip preserves all revision & telemetry fields
        val restored = JobHistoryStore.clipFromJson(JobHistoryStore.clipToJson(clipRev2))
        assertEquals(2, restored.outputRevision)
        assertEquals(1, restored.savedGalleryRevision)
        assertEquals("vfp_alt2_2", restored.visualConfigFingerprint)
        assertEquals("Alt 2 · Y=%86.5 · Kilitli", restored.effectiveSubtitlePositionSummary)
        assertEquals("İstenen: Akıllı → Render: Yüz Takibi", restored.framingTelemetrySummary)
    }

    @Test
    fun manualWebcamAndGameRoiWireDirectlyIntoLayoutDirectorPosesAndRespectSourceFingerprint() {
        val manualCam = NormalizedCropRect(0.74f, 0.68f, 0.22f, 0.26f)
        val manualGame = NormalizedCropRect(0.10f, 0.05f, 0.78f, 0.88f)
        val shot = Shot(0, 0L, 10_000_000L, TransitionType.START, 1f, 0f, "single")
        val obsList = listOf(
            FrameObservation(
                relMs = 1_000L,
                faces = listOf(DetectedFaceSample(normX = 0.84f, normY = 0.80f, normW = 0.09f, normH = 0.14f)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false
            ),
            FrameObservation(
                relMs = 5_000L,
                faces = listOf(DetectedFaceSample(normX = 0.85f, normY = 0.81f, normW = 0.09f, normH = 0.14f)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false
            )
        )
        val obsMatched = ClipObservationSet(
            sourcePath = "/tmp/game_match.mp4",
            startMs = 0L,
            endMs = 10_000L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obsList,
            motionFrameRatio = 0.75f,
            analysisTimeMs = 12L,
            shots = listOf(shot),
            sourceFingerprint = "fp_game_match"
        )
        val settings = SmartCropSettings(
            gamingWebcamPreference = GamingWebcamPreference.ON,
            gamingPanelStyle = GamingPanelStyle.AUTO_TOP_CAM,
            splitPreference = SplitPreference.AUTO,
            manualWebcamRoi = manualCam,
            manualGameRoi = manualGame,
            manualRoiSourceFingerprint = "fp_game_match"
        )
        val outcome = LayoutDirector.planTimeline(
            obsSet = obsMatched,
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = CropTrackMath.TARGET_ASPECT,
            contentType = VideoContentType.GAMING,
            cropSettings = settings
        )
        assertEquals(CropMode.GAMING_FACECAM, outcome.cropPlan.resolvedMode)
        val gamingPose = outcome.timeline.poses.firstOrNull { it.activeMode == CropMode.GAMING_FACECAM }
        assertNotNull("Expected concrete GAMING_FACECAM pose", gamingPose)
        assertNotNull("camSourceRect must be populated from manual ROI", gamingPose!!.camSourceRect)
        assertNotNull("camDestRect must be populated", gamingPose.camDestRect)
        assertNotNull("gameSourceRect must be populated", gamingPose.gameSourceRect)
        assertNotNull("gameDestRect must be populated", gamingPose.gameDestRect)
        val camSrc = gamingPose.camSourceRect!!
        assertTrue(
            "Manual webcam ROI center X should be in right half (actual=${camSrc.left + camSrc.width * 0.5f})",
            camSrc.left + camSrc.width * 0.5f > 0.65f
        )
        assertTrue(
            "Manual webcam ROI center Y should be in bottom half (actual=${camSrc.top + camSrc.height * 0.5f})",
            camSrc.top + camSrc.height * 0.5f > 0.60f
        )

        // Strict fingerprint isolation: unrelated podcast video MUST NOT inherit Video A's manual ROI!
        val obsOtherVideo = obsMatched.copy(
            sourcePath = "/tmp/other_video.mp4",
            sourceFingerprint = "fp_other_video_unrelated",
            observations = listOf(
                FrameObservation(
                    relMs = 1_000L,
                    faces = listOf(DetectedFaceSample(normX = 0.50f, normY = 0.42f, normW = 0.18f, normH = 0.28f)),
                    motionPos = null,
                    saliencyPos = null,
                    isSceneCut = false
                )
            )
        )
        val otherOutcome = LayoutDirector.planTimeline(
            obsSet = obsOtherVideo,
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = CropTrackMath.TARGET_ASPECT,
            contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = settings
        )
        assertNotEquals(
            "Manual ROI from fp_game_match must NEVER leak onto fp_other_video_unrelated!",
            CropMode.GAMING_FACECAM,
            otherOutcome.cropPlan.resolvedMode
        )
    }

    @Test
    fun conflictingConfigDetectorFlagsAllConflictsAndResolvesEachWithOneTapFix() {
        val conflicted = ExportConfig(
            cropMode = CropMode.GAMING_FACECAM,
            cropSettings = SmartCropSettings(
                gamingWebcamPreference = GamingWebcamPreference.OFF,
                splitPreference = SplitPreference.DISABLED
            ),
            subtitleStyle = SubtitleStyle(
                position = SubtitlePosition.LOWER_BOTTOM,
                avoidEmbeddedSubtitles = true,
                explicitPositionLock = false
            ).withOutputMode(SubtitleOutputMode.TARGET_ONLY),
            translateTo = LanguageOption.NONE
        )
        val conflicts = conflicted.detectConflictingSettings()
        val ids = conflicts.map { it.id }.toSet()
        assertTrue("gaming_webcam_off" in ids)
        assertTrue("multipanel_split_off" in ids)
        assertTrue("translation_mode_no_target" in ids)
        assertTrue("alt2_auto_shift_unlocked" in ids)

        var fixed = conflicted
        for (c in conflicts) {
            fixed = c.fix(fixed)
        }
        assertEquals(0, fixed.detectConflictingSettings().size)

        // Also test BLUR_BG + BlurPolicy.DISABLED conflict
        val blurConflictCfg = ExportConfig(
            cropMode = CropMode.BLUR_BG,
            cropSettings = SmartCropSettings(blurPolicy = BlurPolicy.DISABLED)
        )
        val blurConflicts = blurConflictCfg.detectConflictingSettings()
        assertEquals(listOf("blur_mode_policy_off"), blurConflicts.map { it.id })
        assertEquals(0, blurConflicts.first().fix(blurConflictCfg).detectConflictingSettings().size)
    }
}

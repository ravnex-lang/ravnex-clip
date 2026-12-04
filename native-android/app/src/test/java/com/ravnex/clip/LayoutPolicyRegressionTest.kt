package com.ravnex.clip

import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.LayoutPolicy
import com.ravnex.clip.director.OverlayMaskShape
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.WebcamAnchor
import com.ravnex.clip.director.WebcamOverlayRoi
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.video.ClipRenderEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V4.5.2 P0 Regression Suite (§3.F):
 * Proves ZERO app-created multi-panel layouts (`SPLIT_SCREEN` / `GAMING_FACECAM` / stale panel rects)
 * when `SplitPreference.DISABLED`, independent `GamingWebcamPreference.OFF`, `BlurPolicy.DISABLED`,
 * resume policy tightening, renderer last-line guard, and preference persistence.
 */
class LayoutPolicyRegressionTest {

    private fun buildDualSpeakerObs(durationMs: Long = 6_000L): ClipObservationSet {
        val frames = (0L..durationMs step 250L).map { ms ->
            FrameObservation(
                relMs = ms,
                faces = listOf(
                    DetectedFaceSample(normX = 0.22f, normY = 0.42f, normW = 0.14f, normH = 0.24f, trackingId = 1),
                    DetectedFaceSample(normX = 0.78f, normY = 0.42f, normW = 0.14f, normH = 0.24f, trackingId = 2)
                ),
                motionPos = 0.50f to 0.44f,
                saliencyPos = 0.50f to 0.44f,
                isSceneCut = ms == 0L,
                audioRms = 0.35f,
                ptsUs = ms * 1000L
            )
        }
        val shot = Shot(0, 0L, durationMs * 1000L, TransitionType.START, 1f, 0f, "dual_podcast")
        return ClipObservationSet(
            sourcePath = "test_dual.mp4",
            startMs = 0L,
            endMs = durationMs,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = frames,
            motionFrameRatio = 0.5f,
            analysisTimeMs = 12L,
            shots = listOf(shot)
        )
    }

    private fun buildWideThreePersonGroupObs(durationMs: Long = 5_000L): ClipObservationSet {
        val frames = (0L..durationMs step 250L).map { ms ->
            FrameObservation(
                relMs = ms,
                faces = listOf(
                    DetectedFaceSample(normX = 0.14f, normY = 0.42f, normW = 0.11f, normH = 0.20f, trackingId = 1),
                    DetectedFaceSample(normX = 0.50f, normY = 0.42f, normW = 0.11f, normH = 0.20f, trackingId = 2),
                    DetectedFaceSample(normX = 0.86f, normY = 0.42f, normW = 0.11f, normH = 0.20f, trackingId = 3)
                ),
                motionPos = 0.50f to 0.44f,
                saliencyPos = 0.50f to 0.44f,
                isSceneCut = ms == 0L,
                audioRms = 0.30f,
                ptsUs = ms * 1000L
            )
        }
        val shot = Shot(0, 0L, durationMs * 1000L, TransitionType.START, 1f, 0f, "wide_group")
        return ClipObservationSet(
            sourcePath = "test_group.mp4",
            startMs = 0L,
            endMs = durationMs,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = frames,
            motionFrameRatio = 0.4f,
            analysisTimeMs = 10L,
            shots = listOf(shot)
        )
    }

    private fun buildGamingWebcamObs(durationMs: Long = 5_000L): ClipObservationSet {
        val camRoi = WebcamOverlayRoi(
            rect = NormalizedCropRect(0.76f, 0.04f, 0.22f, 0.28f),
            faceCenterX = 0.87f,
            faceCenterY = 0.16f,
            faceW = 0.08f,
            faceH = 0.14f,
            shape = OverlayMaskShape.ROUNDED_RECT,
            anchor = WebcamAnchor.TOP_RIGHT,
            confidence = 0.90f,
            hasHardBorder = true,
            borderPersistence = 0.92f,
            exteriorMotionScore = 24f,
            presenceRatio = 1.0f,
            reason = "test_verified_webcam"
        )
        val frames = (0L..durationMs step 250L).map { ms ->
            FrameObservation(
                relMs = ms,
                faces = listOf(
                    DetectedFaceSample(normX = 0.87f, normY = 0.16f, normW = 0.08f, normH = 0.14f, trackingId = 7)
                ),
                motionPos = 0.45f to 0.55f,
                saliencyPos = 0.45f to 0.55f,
                isSceneCut = ms == 0L,
                audioRms = 0.40f,
                ptsUs = ms * 1000L
            )
        }
        val shot = Shot(0, 0L, durationMs * 1000L, TransitionType.START, 1f, 0f, "gaming_shot")
        return ClipObservationSet(
            sourcePath = "test_gaming.mp4",
            startMs = 0L,
            endMs = durationMs,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = frames,
            motionFrameRatio = 0.85f,
            analysisTimeMs = 15L,
            shots = listOf(shot),
            detectedWebcamRoi = camRoi
        )
    }

    @Test
    fun splitOff_forbidsAllMultiPanelAcrossModesAndScenarios_directorAndLegacy() {
        val settingsOff = SmartCropSettings(
            splitPreference = SplitPreference.DISABLED,
            gamingWebcamPreference = GamingWebcamPreference.ON // Must NOT override global Split OFF!
        )
        val policy = LayoutPolicy.resolve(settingsOff)
        assertFalse(policy.allowMultiPanel)
        assertFalse(policy.allowSplitScreen)
        assertFalse(policy.allowGamingWebcamPanel)

        val scenarios = listOf(
            "dual_podcast" to (buildDualSpeakerObs() to VideoContentType.PODCAST_INTERVIEW),
            "wide_group" to (buildWideThreePersonGroupObs() to VideoContentType.ENTERTAINMENT_MULTI),
            "gaming_webcam" to (buildGamingWebcamObs() to VideoContentType.GAMING)
        )
        val modes = listOf(
            CropMode.SMART_AUTO,
            CropMode.SPLIT_SCREEN,
            CropMode.GAMING_FACECAM,
            CropMode.FACE_TRACK,
            CropMode.OBJECT_TRACK
        )

        for ((name, pair) in scenarios) {
            val (obs, contentType) = pair
            for (mode in modes) {
                val directorOut = LayoutDirector.planTimeline(
                    obsSet = obs,
                    shots = obs.shots,
                    requestedMode = mode,
                    targetAspect = 9f / 16f,
                    contentType = contentType,
                    cropSettings = settingsOff
                )
                val audit = LayoutPolicy.auditPlanCompliance(directorOut.cropPlan, policy)
                assertTrue(
                    "Director violated Split OFF on $name / $mode: ${audit.violations}",
                    audit.isCompliant
                )
                assertEquals(0, audit.forbiddenKeyframeCount)
                assertEquals(0, audit.forbiddenSegmentCount)
                assertEquals(0, audit.stalePanelGeometryCount)
                assertNotEquals(CropMode.SPLIT_SCREEN, directorOut.cropPlan.resolvedMode)
                assertNotEquals(CropMode.GAMING_FACECAM, directorOut.cropPlan.resolvedMode)

                // Manual SPLIT_SCREEN or GAMING_FACECAM while Split OFF must emit explicit non-silent warning!
                if (mode == CropMode.SPLIT_SCREEN || mode == CropMode.GAMING_FACECAM) {
                    assertFalse(
                        "Expected visible conflict notice for $mode when Split OFF",
                        directorOut.cropPlan.fallbackWarningTr.isNullOrBlank()
                    )
                }

                // Legacy V4.1 planner must also strictly honor Split OFF!
                val legacyPlan = CropTrackMath.planPerSceneCrop(
                    obsSet = obs,
                    requestedMode = mode,
                    targetAspect = 9f / 16f,
                    contentType = contentType,
                    cropSettings = settingsOff
                )
                val legacyAudit = LayoutPolicy.auditPlanCompliance(legacyPlan, policy)
                assertTrue(
                    "Legacy planner violated Split OFF on $name / $mode: ${legacyAudit.violations}",
                    legacyAudit.isCompliant
                )
            }
        }
    }

    @Test
    fun splitOn_validDualPodcastStillSplitsWithoutDuplicatePanels() {
        val obs = buildDualSpeakerObs()
        val settingsOn = SmartCropSettings(splitPreference = SplitPreference.AUTO)
        val out = LayoutDirector.planTimeline(
            obsSet = obs,
            shots = obs.shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = settingsOn
        )
        assertEquals(CropMode.SPLIT_SCREEN, out.cropPlan.resolvedMode)
        assertTrue(out.cropPlan.track.isNotEmpty())
        val first = out.cropPlan.track.first()
        assertEquals(CropMode.SPLIT_SCREEN, first.activeMode)
        assertTrue(
            "Expected separated speakers in SPLIT_SCREEN (centerX=${first.centerX}, secondaryX=${first.secondaryX})",
            kotlin.math.abs(first.centerX - first.secondaryX) >= 0.30f
        )
    }

    @Test
    fun gamingWebcamPreferenceOff_blocksGamingPanelIndependentlyWhileGeneralSplitRemainsAllowed() {
        val gamingObs = buildGamingWebcamObs()
        val settingsGamingOff = SmartCropSettings(
            splitPreference = SplitPreference.AUTO,
            gamingWebcamPreference = GamingWebcamPreference.OFF
        )
        val policy = LayoutPolicy.resolve(settingsGamingOff)
        assertTrue(policy.allowSplitScreen)
        assertFalse(policy.allowGamingWebcamPanel)

        val gamingOut = LayoutDirector.planTimeline(
            obsSet = gamingObs,
            shots = gamingObs.shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            contentType = VideoContentType.GAMING,
            cropSettings = settingsGamingOff
        )
        assertTrue(LayoutPolicy.auditPlanCompliance(gamingOut.cropPlan, policy).isCompliant)
        assertNotEquals(CropMode.GAMING_FACECAM, gamingOut.cropPlan.resolvedMode)

        // General dual-speaker split still works when only Gaming Webcam Panel is OFF!
        val podcastObs = buildDualSpeakerObs()
        val podcastOut = LayoutDirector.planTimeline(
            obsSet = podcastObs,
            shots = podcastObs.shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = settingsGamingOff
        )
        assertEquals(CropMode.SPLIT_SCREEN, podcastOut.cropPlan.resolvedMode)
    }

    @Test
    fun blurDisabled_forbidsBlurBgAcrossAllFallbacksAndLegacy() {
        val settingsNoBlur = SmartCropSettings(
            splitPreference = SplitPreference.DISABLED,
            blurPolicy = BlurPolicy.DISABLED
        )
        val policy = LayoutPolicy.resolve(settingsNoBlur)
        assertFalse(policy.allowBlurBackground)

        // 1. Wide 3-person group in SMART_AUTO
        val groupObs = buildWideThreePersonGroupObs()
        val autoOut = LayoutDirector.planTimeline(
            obsSet = groupObs,
            shots = groupObs.shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            contentType = VideoContentType.ENTERTAINMENT_MULTI,
            cropSettings = settingsNoBlur
        )
        assertTrue(LayoutPolicy.auditPlanCompliance(autoOut.cropPlan, policy).isCompliant)
        assertTrue(autoOut.cropPlan.track.none { it.activeMode == CropMode.BLUR_BG })

        // 2. Explicit BLUR_BG request with blur disabled -> FIT + notice
        val explicitOut = LayoutDirector.planTimeline(
            obsSet = groupObs,
            shots = groupObs.shots,
            requestedMode = CropMode.BLUR_BG,
            targetAspect = 9f / 16f,
            cropSettings = settingsNoBlur
        )
        assertEquals(CropMode.FIT, explicitOut.cropPlan.resolvedMode)
        assertNotNull(explicitOut.cropPlan.fallbackWarningTr)

        // 3. Portrait source -> Landscape output with blur disabled -> FIT (never BLUR_BG)
        val portraitObs = ClipObservationSet(
            sourcePath = "test_portrait.mp4",
            startMs = 0L,
            endMs = 3_000L,
            srcDisplayW = 1080,
            srcDisplayH = 1920,
            observations = listOf(
                FrameObservation(
                    relMs = 0L,
                    faces = emptyList(),
                    motionPos = null,
                    saliencyPos = null,
                    isSceneCut = true,
                    audioRms = 0.1f,
                    ptsUs = 0L
                )
            ),
            motionFrameRatio = 0.1f,
            analysisTimeMs = 5L,
            shots = listOf(Shot(0, 0L, 3_000_000L, TransitionType.START))
        )
        val p2lOut = LayoutDirector.planTimeline(
            obsSet = portraitObs,
            shots = portraitObs.shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 16f / 9f,
            cropSettings = settingsNoBlur
        )
        assertEquals(CropMode.FIT, p2lOut.cropPlan.resolvedMode)
        assertTrue(LayoutPolicy.auditPlanCompliance(p2lOut.cropPlan, policy).isCompliant)

        // 4. Legacy planner with wide group and blur disabled
        val legacyOut = CropTrackMath.planPerSceneCrop(
            obsSet = groupObs,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            cropSettings = settingsNoBlur
        )
        assertTrue(LayoutPolicy.auditPlanCompliance(legacyOut, policy).isCompliant)
    }

    @Test
    fun rendererLastLineGuard_stripsForbiddenMultiPanelAndBlurGeometry() {
        val malformedGamingKf = CropKeyframe(
            timeMs = 1000L,
            centerX = 0.50f,
            centerY = 0.50f,
            zoom = 1.2f,
            activeMode = CropMode.GAMING_FACECAM,
            secondaryX = 0.85f,
            secondaryY = 0.18f,
            splitStackedVertical = true,
            camSourceRect = NormalizedCropRect(0.75f, 0.04f, 0.22f, 0.28f),
            camDestRect = NormalizedCropRect(0f, 0f, 1f, 0.30f),
            camMaskShape = OverlayMaskShape.ROUNDED_RECT,
            gameSourceRect = NormalizedCropRect(0.10f, 0.10f, 0.60f, 0.80f),
            gameDestRect = NormalizedCropRect(0f, 0.30f, 1f, 0.70f)
        )
        val (safeGaming, gamingRepaired) = ClipRenderEngine.resolveSafeRenderFrame(
            kf = malformedGamingKf,
            fallbackCropMode = CropMode.GAMING_FACECAM,
            allowMultiPanel = false,
            allowGamingWebcamPanel = false,
            allowBlurBackground = true
        )
        assertTrue(gamingRepaired)
        assertFalse(LayoutPolicy.isMultiPanelMode(safeGaming.activeMode!!))
        assertNull(safeGaming.camSourceRect)
        assertNull(safeGaming.camDestRect)
        assertNull(safeGaming.gameSourceRect)
        assertNull(safeGaming.gameDestRect)
        assertNull(safeGaming.splitStackedVertical)
        assertEquals(OverlayMaskShape.NONE, safeGaming.camMaskShape)
        // Must focus gameplay center (0.10 + 0.60/2 = 0.40, 0.10 + 0.80/2 = 0.50), NOT webcam corner!
        assertEquals(0.40f, safeGaming.centerX, 0.01f)
        assertEquals(0.50f, safeGaming.centerY, 0.01f)

        val malformedSplitKf = CropKeyframe(
            timeMs = 1500L,
            centerX = 0.25f,
            centerY = 0.42f,
            zoom = 1.15f,
            primaryFaceW = 0.14f,
            primaryFaceH = 0.24f,
            activeMode = CropMode.SPLIT_SCREEN,
            secondaryX = 0.75f,
            secondaryY = 0.42f,
            secondaryFaceW = 0.14f,
            secondaryFaceH = 0.24f,
            splitStackedVertical = true
        )
        val (safeSplit, splitRepaired) = ClipRenderEngine.resolveSafeRenderFrame(
            kf = malformedSplitKf,
            fallbackCropMode = CropMode.SPLIT_SCREEN,
            allowMultiPanel = false
        )
        assertTrue(splitRepaired)
        assertEquals(CropMode.FACE_TRACK, safeSplit.activeMode)
        assertNull(safeSplit.splitStackedVertical)
        assertEquals(0f, safeSplit.secondaryFaceW, 0.001f)

        val malformedBlurKf = CropKeyframe(
            timeMs = 2000L,
            centerX = 0.5f,
            centerY = 0.5f,
            activeMode = CropMode.BLUR_BG,
            fgLeft = 0.15f,
            fgWidth = 0.70f
        )
        val (safeBlur, blurRepaired) = ClipRenderEngine.resolveSafeRenderFrame(
            kf = malformedBlurKf,
            fallbackCropMode = CropMode.BLUR_BG,
            allowMultiPanel = true,
            allowBlurBackground = false
        )
        assertTrue(blurRepaired)
        assertEquals(CropMode.FIT, safeBlur.activeMode)
        assertEquals(0f, safeBlur.fgLeft, 0.001f)
        assertEquals(1f, safeBlur.fgWidth, 0.001f)
    }

    @Test
    fun resumePolicyMerge_tightensUnrenderedClipsWhenUserDisablesSplit() {
        val cpCfg = ExportConfig(
            cropMode = CropMode.SPLIT_SCREEN,
            cropSettings = SmartCropSettings(
                splitPreference = SplitPreference.AUTO,
                gamingWebcamPreference = GamingWebcamPreference.AUTO,
                blurPolicy = BlurPolicy.AUTO
            )
        )
        val currentCfg = ExportConfig(
            cropMode = CropMode.SMART_AUTO,
            cropSettings = SmartCropSettings(
                splitPreference = SplitPreference.DISABLED,
                gamingWebcamPreference = GamingWebcamPreference.OFF,
                blurPolicy = BlurPolicy.DISABLED
            )
        )
        val (merged, notice) = LayoutPolicy.mergePolicyForResume(cpCfg, currentCfg)
        assertNotNull(notice)
        assertEquals(SplitPreference.DISABLED, merged.cropSettings.splitPreference)
        assertEquals(GamingWebcamPreference.OFF, merged.cropSettings.gamingWebcamPreference)
        assertEquals(BlurPolicy.DISABLED, merged.cropSettings.blurPolicy)
        assertEquals(CropMode.SMART_AUTO, merged.cropMode)
    }

    @Test
    fun sourceEmbeddedPortraitSplit_staysSingleFrameFitWithoutCreatingAppSplit() {
        // Source is ALREADY 9:16 portrait (e.g. a pre-split video) with Split OFF:
        // App must preserve the single source frame as FIT without creating any new app SPLIT_SCREEN!
        val preSplitPortraitObs = ClipObservationSet(
            sourcePath = "test_presplit_portrait.mp4",
            startMs = 0L,
            endMs = 4_000L,
            srcDisplayW = 1080,
            srcDisplayH = 1920,
            observations = listOf(
                FrameObservation(
                    relMs = 0L,
                    faces = listOf(
                        DetectedFaceSample(0.50f, 0.25f, 0.28f, 0.16f, trackingId = 1),
                        DetectedFaceSample(0.50f, 0.72f, 0.28f, 0.16f, trackingId = 2)
                    ),
                    motionPos = 0.5f to 0.5f,
                    saliencyPos = 0.5f to 0.5f,
                    isSceneCut = true,
                    audioRms = 0.3f,
                    ptsUs = 0L
                )
            ),
            motionFrameRatio = 0.3f,
            analysisTimeMs = 4L,
            shots = listOf(Shot(0, 0L, 4_000_000L, TransitionType.START))
        )
        val settingsOff = SmartCropSettings(splitPreference = SplitPreference.DISABLED)
        val out = LayoutDirector.planTimeline(
            obsSet = preSplitPortraitObs,
            shots = preSplitPortraitObs.shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            cropSettings = settingsOff
        )
        assertEquals(CropMode.FIT, out.cropPlan.resolvedMode)
        assertTrue(LayoutPolicy.auditPlanCompliance(out.cropPlan, LayoutPolicy.resolve(settingsOff)).isCompliant)
    }

    @Test
    fun studioPreferencesStore_persistsV6LayoutPolicyAndBackCompatReadsV5() {
        val orig = ExportConfig(
            cropMode = CropMode.SMART_AUTO,
            cropSettings = SmartCropSettings(
                splitPreference = SplitPreference.DISABLED,
                gamingWebcamPreference = GamingWebcamPreference.OFF,
                gamingPanelStyle = GamingPanelStyle.PIP_OVERLAY,
                blurPolicy = BlurPolicy.DISABLED,
                manualWebcamRoi = NormalizedCropRect(0.70f, 0.05f, 0.25f, 0.28f),
                manualRoiSourceFingerprint = "fp_test_123"
            ),
            customGlossaryText = "Tor Browser, VPN"
        )
        val json = StudioPreferencesStore.toJson(orig)
        assertEquals(StudioPreferencesStore.CURRENT_SCHEMA_VERSION, json.getInt("schemaVersion"))
        assertEquals(LayoutPolicy.LAYOUT_POLICY_SCHEMA_VERSION, json.getInt("layoutPolicySchemaVersion"))
        assertTrue(json.getString("layoutPolicyFingerprint").contains("sp=disabled"))

        val parsed = StudioPreferencesStore.fromJson(json)
        assertEquals(SplitPreference.DISABLED, parsed.cropSettings.splitPreference)
        assertEquals(GamingWebcamPreference.OFF, parsed.cropSettings.gamingWebcamPreference)
        assertEquals(GamingPanelStyle.PIP_OVERLAY, parsed.cropSettings.gamingPanelStyle)
        assertEquals(BlurPolicy.DISABLED, parsed.cropSettings.blurPolicy)
        assertEquals("fp_test_123", parsed.cropSettings.manualRoiSourceFingerprint)
        assertNotNull(parsed.cropSettings.manualWebcamRoi)
        assertEquals("Tor Browser, VPN", parsed.customGlossaryText)

        // Backwards compatibility: v5 JSON without new fields deserializes cleanly with safe defaults
        val v5Json = JSONObject("""{"schemaVersion":5,"cropMode":"SMART_AUTO","cropSettings":{"splitPreference":"disabled","blurPolicy":"auto"}}""")
        val parsedV5 = StudioPreferencesStore.fromJson(v5Json)
        assertEquals(SplitPreference.DISABLED, parsedV5.cropSettings.splitPreference)
        assertEquals(GamingWebcamPreference.AUTO, parsedV5.cropSettings.gamingWebcamPreference)
        assertEquals(GamingPanelStyle.AUTO_TOP_CAM, parsedV5.cropSettings.gamingPanelStyle)
    }
}

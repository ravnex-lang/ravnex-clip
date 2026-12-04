package com.ravnex.clip

import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.ContentClassifier
import com.ravnex.clip.director.DecodedRgbFrame
import com.ravnex.clip.director.DetailedContentCategory
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.OcrBoxSample
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.VisualFrameSample
import com.ravnex.clip.director.WebcamAnchor
import com.ravnex.clip.director.WebcamOverlayDetector
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * V4.5.2 P0 Regression Suite (§4 — Real Webcam + Game Separation):
 * Measures webcam ROI IoU across corners & shapes, verifies ZERO false positives on
 * multi-person studio rooms, frozen corner mannequins, fullscreen streamers, and no-webcam games,
 * verifies hard-cut reset, gameplay panel visibility, and random/misleading filename AUTO classification.
 */
class WebcamAndContentRegressionTest {

    private val gw = 128
    private val gh = 72

    /** Synthesizes moving high-contrast gameplay pixels + optional sharp-bordered webcam box with living inner face motion. */
    private fun synthGamingFrames(
        frameCount: Int = 8,
        camBox: NormalizedCropRect? = null,
        circularCam: Boolean = false,
        movingFaceInsideCam: Boolean = true,
        hudBoxes: List<OcrBoxSample> = listOf(
            OcrBoxSample("HP 100", 0.04f, 0.88f, 0.12f, 0.06f),
            OcrBoxSample("KILL 14", 0.80f, 0.05f, 0.14f, 0.06f),
            OcrBoxSample("02:45", 0.45f, 0.03f, 0.10f, 0.05f)
        )
    ): List<VisualFrameSample> {
        val out = ArrayList<VisualFrameSample>(frameCount)
        for (fIdx in 0 until frameCount) {
            val rgb = ByteArray(gw * gh * 3)
            // Dynamic moving gameplay background (shifting checker/stripes so exterior motion is high!)
            val shift = fIdx * 7
            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    val idx = (y * gw + x) * 3
                    val cell = (((x + shift) / 8) + ((y + shift / 2) / 8)) and 1
                    val r = if (cell == 0) 24 else 210
                    val g = if (cell == 0) 140 else 48
                    val b = if (cell == 0) 40 else 220
                    rgb[idx] = r.toByte()
                    rgb[idx + 1] = g.toByte()
                    rgb[idx + 2] = b.toByte()
                }
            }

            val faces = mutableListOf<DetectedFaceSample>()
            if (camBox != null) {
                val x0 = (camBox.left * gw).toInt().coerceIn(0, gw - 1)
                val x1 = ((camBox.left + camBox.width) * gw).toInt().coerceIn(x0 + 2, gw)
                val y0 = (camBox.top * gh).toInt().coerceIn(0, gh - 1)
                val y1 = ((camBox.top + camBox.height) * gh).toInt().coerceIn(y0 + 2, gh)
                val cx = (x0 + x1) * 0.5f
                val cy = (y0 + y1) * 0.5f
                val rx = (x1 - x0) * 0.5f
                val ry = (y1 - y0) * 0.5f

                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        val normDist = if (circularCam) {
                            val dx = (x - cx) / rx.coerceAtLeast(1f)
                            val dy = (y - cy) / ry.coerceAtLeast(1f)
                            dx * dx + dy * dy
                        } else 0f
                        if (circularCam && normDist > 1.0f) continue

                        val onBorder = if (circularCam) {
                            normDist >= 0.78f
                        } else {
                            x <= x0 + 1 || x >= x1 - 2 || y <= y0 + 1 || y >= y1 - 2
                        }
                        val idx = (y * gw + x) * 3
                        if (onBorder) {
                            // High-contrast crisp static webcam overlay frame border
                            rgb[idx] = 250.toByte()
                            rgb[idx + 1] = 250.toByte()
                            rgb[idx + 2] = 250.toByte()
                        } else {
                            // Calm indoor webcam room background
                            val inFace = abs(x - cx) < rx * 0.38f && abs(y - cy) < ry * 0.44f
                            if (inFace) {
                                // Living face slight expression/luma modulation across frames
                                val mod = if (movingFaceInsideCam && (fIdx % 2 == 1)) 14 else 0
                                rgb[idx] = (195 + mod).coerceAtMost(255).toByte()
                                rgb[idx + 1] = (150 + mod / 2).coerceAtMost(255).toByte()
                                rgb[idx + 2] = (125 + mod / 2).coerceAtMost(255).toByte()
                            } else {
                                rgb[idx] = 42.toByte()
                                rgb[idx + 1] = 44.toByte()
                                rgb[idx + 2] = 54.toByte()
                            }
                        }
                    }
                }
                val jitterX = if (movingFaceInsideCam) ((fIdx % 3) - 1) * 0.004f else 0f
                val yaw = if (movingFaceInsideCam) ((fIdx % 3) - 1) * 3.5f else 0f
                faces += DetectedFaceSample(
                    normX = camBox.left + camBox.width * 0.5f + jitterX,
                    normY = camBox.top + camBox.height * 0.45f,
                    normW = camBox.width * 0.36f,
                    normH = camBox.height * 0.44f,
                    headYawDeg = yaw,
                    lipApertureNorm = if (movingFaceInsideCam && fIdx % 2 == 0) 0.045f else 0.012f,
                    trackingId = 1
                )
            }

            out += VisualFrameSample(
                ptsUs = fIdx * 333_333L,
                width = gw,
                height = gh,
                rgb = rgb,
                faces = faces,
                ocrBoxes = hudBoxes
            )
        }
        return out
    }

    @Test
    fun webcamDetector_achievesHighIoUAcrossMultipleCornersAndShapes_andValidPanelContract() {
        val cases = listOf(
            Triple("top_left", NormalizedCropRect(0.02f, 0.03f, 0.24f, 0.30f), WebcamAnchor.TOP_LEFT),
            Triple("top_right_inset", NormalizedCropRect(0.72f, 0.05f, 0.24f, 0.30f), WebcamAnchor.TOP_RIGHT),
            Triple("bottom_left", NormalizedCropRect(0.03f, 0.65f, 0.24f, 0.30f), WebcamAnchor.BOTTOM_LEFT)
        )
        for ((name, gtRect, expectedAnchor) in cases) {
            val frames = synthGamingFrames(frameCount = 8, camBox = gtRect, circularCam = false)
            val detected = WebcamOverlayDetector.detectWebcamOverlay(frames, hudEvidenceScore = 0.70f, explicitGamingHint = false)
            assertNotNull("Expected webcam detection for $name", detected)
            val roi = detected!!
            assertEquals("Anchor mismatch for $name", expectedAnchor, roi.anchor)
            val iou = WebcamOverlayDetector.iou(roi.rect, gtRect)
            assertTrue("Expected IoU >= 0.70 for $name, got $iou (detected=${roi.rect}, gt=$gtRect)", iou >= 0.70f)

            val contract = WebcamOverlayDetector.planPanelContract(
                camRoi = roi,
                srcDisplayW = 1920,
                srcDisplayH = 1080,
                targetAspect = 9f / 16f
            )
            assertTrue("Gameplay area must be >= 65%, got ${contract.gameplayAreaFraction}", contract.gameplayAreaFraction >= 0.65f)
            assertTrue("Double webcam overlap must stay <= 0.15, got ${contract.doubleWebcamOverlapRatio}", contract.doubleWebcamOverlapRatio <= 0.15f)
            // Webcam source crop must remain strictly inside detected webcam ROI (zero gameplay pixels inside cam panel!)
            assertTrue(contract.camSourceRect.left >= roi.rect.left - 0.01f)
            assertTrue(contract.camSourceRect.top >= roi.rect.top - 0.01f)
            assertTrue(contract.camSourceRect.left + contract.camSourceRect.width <= roi.rect.left + roi.rect.width + 0.01f)
            assertTrue(contract.camSourceRect.top + contract.camSourceRect.height <= roi.rect.top + roi.rect.height + 0.01f)
        }

        // Circular bottom-right webcam
        val circleGt = NormalizedCropRect(0.73f, 0.60f, 0.22f, 0.34f)
        val circleFrames = synthGamingFrames(frameCount = 8, camBox = circleGt, circularCam = true)
        val circleDet = WebcamOverlayDetector.detectWebcamOverlay(circleFrames, hudEvidenceScore = 0.70f, explicitGamingHint = false)
        assertNotNull("Expected circular webcam detection", circleDet)
        assertEquals(WebcamAnchor.BOTTOM_RIGHT, circleDet!!.anchor)
    }

    @Test
    fun webcamDetector_zeroFalsePositivesOnNegatives_studioMannequinFullscreenAndNoCamGame() {
        // Negative 1: Multi-person studio couch (3 people seated, one near right edge, NO PiP border, NO HUD)
        val studioFrames = (0 until 8).map { fIdx ->
            val rgb = ByteArray(gw * gh * 3) { 80.toByte() }
            VisualFrameSample(
                ptsUs = fIdx * 333_333L,
                width = gw,
                height = gh,
                rgb = rgb,
                faces = listOf(
                    DetectedFaceSample(0.24f, 0.44f, 0.09f, 0.15f, headYawDeg = 4f, trackingId = 1),
                    DetectedFaceSample(0.52f, 0.42f, 0.09f, 0.15f, headYawDeg = -2f, trackingId = 2),
                    DetectedFaceSample(0.84f, 0.24f, 0.08f, 0.14f, headYawDeg = -6f, trackingId = 3)
                )
            )
        }
        assertNull(
            "Multi-person studio room MUST NOT trigger webcam detection!",
            WebcamOverlayDetector.detectWebcamOverlay(studioFrames, hudEvidenceScore = 0f, explicitGamingHint = false)
        )

        // Negative 2: Decorative frozen mannequin head in top-right corner while room background has motion
        val mannequinFrames = (0 until 8).map { fIdx ->
            val rgb = ByteArray(gw * gh * 3)
            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    val idx = (y * gw + x) * 3
                    // Moving person on left half of room
                    val v = if (x < gw / 2) ((x + fIdx * 10) % 200 + 30) else 72
                    rgb[idx] = v.toByte(); rgb[idx + 1] = v.toByte(); rgb[idx + 2] = v.toByte()
                }
            }
            // Completely frozen mannequin face in top-right corner (zero luma diff, zero yaw/pos/lip change!)
            VisualFrameSample(
                ptsUs = fIdx * 333_333L,
                width = gw,
                height = gh,
                rgb = rgb,
                faces = listOf(
                    DetectedFaceSample(0.86f, 0.20f, 0.07f, 0.12f, headYawDeg = 0f, lipApertureNorm = 0f, trackingId = 9)
                )
            )
        }
        assertNull(
            "Frozen decorative mannequin in corner MUST NOT be detected as webcam!",
            WebcamOverlayDetector.detectWebcamOverlay(mannequinFrames, hudEvidenceScore = 0f, explicitGamingHint = false)
        )

        // Negative 3: Fullscreen streamer / solo vlogger (large center face)
        val fullscreenFrames = (0 until 8).map { fIdx ->
            val rgb = ByteArray(gw * gh * 3) { (90 + (fIdx % 3) * 15).toByte() }
            VisualFrameSample(
                ptsUs = fIdx * 333_333L,
                width = gw,
                height = gh,
                rgb = rgb,
                faces = listOf(DetectedFaceSample(0.50f, 0.42f, 0.30f, 0.46f, headYawDeg = 2f, trackingId = 1))
            )
        }
        assertNull(
            "Fullscreen streamer MUST NOT be detected as PiP webcam!",
            WebcamOverlayDetector.detectWebcamOverlay(fullscreenFrames, hudEvidenceScore = 0.2f, explicitGamingHint = true)
        )

        // Negative 4: Gameplay WITHOUT webcam (no facecam, high motion + HUD)
        val noCamGameFrames = synthGamingFrames(frameCount = 8, camBox = null)
        assertNull(
            "No-webcam gameplay MUST return null webcam ROI!",
            WebcamOverlayDetector.detectWebcamOverlay(noCamGameFrames, hudEvidenceScore = 0.85f, explicitGamingHint = true)
        )
    }

    @Test
    fun hardCutFromGamingWebcamToFullscreenRoom_resetsWebcamImmediately() {
        val camGt = NormalizedCropRect(0.73f, 0.04f, 0.24f, 0.30f)
        val shot0Visuals = synthGamingFrames(frameCount = 6, camBox = camGt)
        // Shot 1 after HARD_CUT: fullscreen solo speaker in center, NO webcam box at all!
        val shot1Visuals = (0 until 6).map { i ->
            val pts = 2_000_000L + i * 333_333L
            val rgb = ByteArray(gw * gh * 3) { 65.toByte() }
            VisualFrameSample(
                ptsUs = pts,
                width = gw,
                height = gh,
                rgb = rgb,
                faces = listOf(DetectedFaceSample(0.50f, 0.42f, 0.20f, 0.30f, headYawDeg = (i % 2) * 3f, trackingId = 5))
            )
        }
        val allVisuals = shot0Visuals + shot1Visuals
        val rgbMap = allVisuals.associate { it.ptsUs to DecodedRgbFrame(it.ptsUs, gw, gh, it.rgb) }
        val obsList = allVisuals.mapIndexed { idx, v ->
            FrameObservation(
                relMs = v.ptsUs / 1000L,
                faces = v.faces,
                motionPos = 0.45f to 0.50f,
                saliencyPos = 0.50f to 0.50f,
                isSceneCut = idx == 0 || idx == 6,
                audioRms = 0.35f,
                ptsUs = v.ptsUs,
                ocrBoxes = v.ocrBoxes
            )
        }
        val shots = listOf(
            Shot(0, 0L, 2_000_000L, TransitionType.START, 1f, 0f, "gaming_cam"),
            Shot(1, 2_000_000L, 4_000_000L, TransitionType.HARD_CUT, 1f, 0.9f, "cut_to_room")
        )
        val clipCamRoi = WebcamOverlayDetector.detectWebcamOverlay(shot0Visuals, hudEvidenceScore = 0.70f)
        assertNotNull(clipCamRoi)
        val obsSet = ClipObservationSet(
            sourcePath = "VID_9999.mp4",
            startMs = 0L,
            endMs = 4_000L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obsList,
            motionFrameRatio = 0.75f,
            analysisTimeMs = 10L,
            shots = shots,
            sampledRgbFrames = rgbMap.values.toList(),
            detectedWebcamRoi = clipCamRoi
        )

        val out = LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            contentType = VideoContentType.AUTO,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.AUTO),
            rgbByPtsUs = rgbMap
        )

        val shot0Poses = out.timeline.poses.filter { it.shotId == 0 }
        val shot1Poses = out.timeline.poses.filter { it.shotId == 1 }
        assertTrue("Shot 0 should use GAMING_FACECAM", shot0Poses.any { it.activeMode == CropMode.GAMING_FACECAM })
        assertTrue("Shot 1 after HARD_CUT MUST NOT carry over GAMING_FACECAM!", shot1Poses.none { it.activeMode == CropMode.GAMING_FACECAM })
        assertEquals(CropMode.FACE_TRACK, shot1Poses.first().activeMode)
    }

    @Test
    fun contentClassifier_ignoresRandomAndMisleadingFilenamesInAutoMode() {
        // Random filename "5268_xyz.mp4" with real gaming+webcam visuals -> GAMING_WITH_FACECAM!
        val gameCamFrames = synthGamingFrames(frameCount = 8, camBox = NormalizedCropRect(0.73f, 0.04f, 0.24f, 0.30f))
        val clsGameCam = ContentClassifier.classify(
            frames = gameCamFrames,
            shotCount = 2,
            durationMs = 15_000L,
            fileNameHint = "5268_xyz.mp4",
            explicitOverride = VideoContentType.AUTO
        )
        assertEquals(DetailedContentCategory.GAMING_WITH_FACECAM, clsGameCam.category)
        assertEquals(VideoContentType.GAMING, clsGameCam.resolvedUiContentType)
        assertNotNull(clsGameCam.webcamRoi)

        // Random filename "VID_20261204.mp4" with no-webcam gameplay -> GAMING (NOT GAMING_WITH_FACECAM!)
        val noCamFrames = synthGamingFrames(frameCount = 8, camBox = null)
        val clsGameOnly = ContentClassifier.classify(
            frames = noCamFrames,
            shotCount = 2,
            durationMs = 15_000L,
            fileNameHint = "VID_20261204.mp4",
            explicitOverride = VideoContentType.AUTO
        )
        assertEquals(DetailedContentCategory.GAMING, clsGameOnly.category)
        assertNull(clsGameOnly.webcamRoi)

        // Misleading gaming filename on a calm 2-person podcast -> PODCAST (NOT GAMING!)
        val podcastFrames = (0 until 8).map { i ->
            VisualFrameSample(
                ptsUs = i * 333_333L,
                width = gw,
                height = gh,
                rgb = ByteArray(gw * gh * 3) { 70.toByte() },
                faces = listOf(
                    DetectedFaceSample(0.26f, 0.44f, 0.14f, 0.22f, headYawDeg = 2f, trackingId = 1),
                    DetectedFaceSample(0.74f, 0.44f, 0.14f, 0.22f, headYawDeg = -2f, trackingId = 2)
                )
            )
        }
        val clsPodcast = ContentClassifier.classify(
            frames = podcastFrames,
            shotCount = 2,
            durationMs = 20_000L,
            fileNameHint = "valorant_twitch_facecam_gameplay.mp4",
            explicitOverride = VideoContentType.AUTO
        )
        assertEquals(DetailedContentCategory.PODCAST, clsPodcast.category)
        assertNotEquals(VideoContentType.GAMING, clsPodcast.resolvedUiContentType)
        assertNull(clsPodcast.webcamRoi)
    }
}

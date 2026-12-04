package com.ravnex.clip

import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.DecodedRgbFrame
import com.ravnex.clip.director.HighRateFaceCropSample
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.SubjectTrackingEngine
import com.ravnex.clip.ml.LrAsdOnnxEngine
import com.ravnex.clip.ml.MfccExtractor
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * V4.5.2 Step 4 Regression Suite:
 *  - Real bundled LR-ASD ONNX execution on 40-second (1000-frame) overlapping windows (no 750-frame cap!)
 *  - Strict temporal honesty gate: sparse 3 Hz samples NEVER pretend to run 25 Hz LR-ASD ONNX;
 *    genuine 25 Hz multi-face crops DO execute real ONNX windows and report exact counts
 *  - Living quiet listener preservation vs frozen mannequin/poster rejection (both solo & with real speaker)
 *  - Anti-floor/lamp/door & chaotic-flicker drift guard in face-free OBJECT_TRACK
 */
class AsdAndMannequinRegressionTest {

    private fun resolveBundledOnnxModel(): File {
        val candidates = listOf(
            File("src/main/assets/models/lr_asd_talkset.onnx"),
            File("app/src/main/assets/models/lr_asd_talkset.onnx"),
            File("native-android/app/src/main/assets/models/lr_asd_talkset.onnx")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Bundled LR-ASD ONNX model not found in expected relative paths (cwd=${File(".").absolutePath})")
    }

    private fun synthSpeechPcm(durationSec: Double, freqHz: Double = 220.0): ShortArray {
        val n = (durationSec * MfccExtractor.SAMPLE_RATE).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / MfccExtractor.SAMPLE_RATE
            val env = 0.5 + 0.5 * sin(2.0 * PI * 4.0 * t) // 4 Hz syllabic envelope
            val wave = sin(2.0 * PI * freqHz * t) + 0.4 * sin(2.0 * PI * (freqHz * 2.5) * t)
            (wave * env * 12000.0).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    private fun synthGrayCrop112(phase: Int, animated: Boolean): FloatArray {
        val out = FloatArray(112 * 112)
        val mouthOpen = if (animated) ((phase % 6) < 3) else false
        for (y in 0 until 112) {
            for (x in 0 until 112) {
                var v = 135f + ((x - 56) * 0.25f)
                if (y in 68..86 && x in 36..76) {
                    v = if (mouthOpen) 42f else 118f
                }
                out[y * 112 + x] = v.coerceIn(0f, 255f)
            }
        }
        return out
    }

    private fun synthGrayBytes112(phase: Int, animated: Boolean): ByteArray {
        val f = synthGrayCrop112(phase, animated)
        return ByteArray(f.size) { i -> f[i].toInt().coerceIn(0, 255).toByte() }
    }

    private fun synthRoomRgb(
        width: Int = 128,
        height: Int = 72,
        speakerCenterX: Float? = null,
        speakerCenterY: Float = 0.44f,
        speakerPhase: Int = 0,
        mannequinCenterX: Float? = null,
        mannequinCenterY: Float = 0.44f
    ): ByteArray {
        val rgb = ByteArray(width * height * 3)
        // Neutral constant background
        for (i in rgb.indices step 3) {
            rgb[i] = 44
            rgb[i + 1] = 48
            rgb[i + 2] = 56
        }
        fun paintFace(cxNorm: Float, cyNorm: Float, rBase: Int, mouthDark: Int, blinkDark: Boolean) {
            val x0 = ((cxNorm - 0.08f) * width).toInt().coerceIn(0, width - 1)
            val x1 = ((cxNorm + 0.08f) * width).toInt().coerceIn(x0 + 1, width)
            val y0 = ((cyNorm - 0.14f) * height).toInt().coerceIn(0, height - 1)
            val y1 = ((cyNorm + 0.14f) * height).toInt().coerceIn(y0 + 1, height)
            val eyeY = y0 + ((y1 - y0) * 0.35f).toInt()
            val mouthY0 = y0 + ((y1 - y0) * 0.65f).toInt()
            val mouthY1 = y0 + ((y1 - y0) * 0.85f).toInt()
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    val idx = (y * width + x) * 3
                    var r = rBase
                    var g = (rBase * 0.82f).toInt()
                    var b = (rBase * 0.70f).toInt()
                    if (y in mouthY0 until mouthY1 && x in (x0 + 3) until (x1 - 3)) {
                        r = mouthDark; g = mouthDark / 2; b = mouthDark / 2
                    }
                    if (blinkDark && abs(y - eyeY) <= 1) {
                        r = 28; g = 28; b = 28
                    }
                    rgb[idx] = r.coerceIn(0, 255).toByte()
                    rgb[idx + 1] = g.coerceIn(0, 255).toByte()
                    rgb[idx + 2] = b.coerceIn(0, 255).toByte()
                }
            }
        }
        if (speakerCenterX != null) {
            val mouthVal = if (speakerPhase % 2 == 0) 35 else 175
            val blink = (speakerPhase % 5 == 2)
            paintFace(speakerCenterX, speakerCenterY, 195, mouthVal, blink)
        }
        if (mannequinCenterX != null) {
            // Completely frozen mannequin pixels across every single frame!
            paintFace(mannequinCenterX, mannequinCenterY, 185, 130, false)
        }
        return rgb
    }

    @Test
    fun realOnnxLrAsd_runs40SecondOverlappingWindows_without750FrameTruncation_andHandlesEmptyAudio() {
        val modelFile = resolveBundledOnnxModel()
        val ok = LrAsdOnnxEngine.ensureInitializedFromFile(modelFile)
        assertTrue("Bundled LR-ASD ONNX model must load cleanly on JVM: ${LrAsdOnnxEngine.statusSummary()}", ok)
        assertEquals(LrAsdOnnxEngine.EXPECTED_SHA256, LrAsdOnnxEngine.getVerifiedSha256())

        // Verify window start schedule on 1000 frames (40.0 seconds at 25 Hz)
        val totalFrames = 1000
        val starts = LrAsdOnnxEngine.buildOverlappingWindowStarts(totalFrames)
        assertTrue("40s track must spawn >= 19 overlapping windows (got ${starts.size})", starts.size >= 19)
        assertEquals(0, starts.first())
        assertEquals(totalFrames - LrAsdOnnxEngine.WINDOW_FRAMES, starts.last())

        val crops40s = List(totalFrames) { idx -> synthGrayCrop112(idx, animated = true) }
        val pcm40s = synthSpeechPcm(40.0)
        val result = LrAsdOnnxEngine.inferTrackWindow(pcm40s, crops40s, effectiveVisualFps = 25f)
        assertNotNull("Real 40s LR-ASD ONNX inference must succeed", result)
        assertEquals("Must produce scores for ALL 1000 frames (zero 750-frame cap!)", totalFrames, result!!.speakingProbs.size)
        assertEquals(totalFrames, result.speakingLogits.size)
        assertEquals(starts.size, result.windowsAttempted)
        assertEquals(starts.size, result.windowsSucceeded)
        assertEquals(0, result.windowsFailed)
        assertTrue("All 1000 speaking probs must be finite in [0..1]", result.speakingProbs.all { it.isFinite() && it in 0f..1f })

        // Verify empty/short audio padding does not crash or emit NaN
        val shortCrops = List(16) { idx -> synthGrayCrop112(idx, animated = false) }
        val emptyAudioRes = LrAsdOnnxEngine.inferTrackWindow(ShortArray(0), shortCrops, effectiveVisualFps = 25f)
        assertNotNull("Empty PCM must be safely zero-padded without crashing", emptyAudioRes)
        assertEquals(16, emptyAudioRes!!.speakingProbs.size)
        assertTrue(emptyAudioRes.speakingProbs.all { it.isFinite() && it in 0f..1f })
    }

    @Test
    fun temporalHonestyGate_rejectsSparse3HzRepeats_andExecutesRealOnnxOnGenuine25HzCrops() {
        val modelFile = resolveBundledOnnxModel()
        assertTrue(LrAsdOnnxEngine.ensureInitializedFromFile(modelFile))

        val durMs = 4000L
        val durUs = durMs * 1000L
        val pcm = synthSpeechPcm(4.0)
        val shot = Shot(0, 0L, durUs, TransitionType.START, 1f, 0f, "two_person_shot")

        // Build 3 Hz observations (12 frames over 4s) for 2 living people
        val rgbMap = LinkedHashMap<Long, DecodedRgbFrame>()
        val obs = (0 until 12).map { i ->
            val ptsUs = i * 333_000L
            rgbMap[ptsUs] = DecodedRgbFrame(ptsUs, 128, 72, synthRoomRgb(speakerCenterX = 0.28f, speakerPhase = i, mannequinCenterX = null))
            FrameObservation(
                relMs = ptsUs / 1000L,
                faces = listOf(
                    DetectedFaceSample(
                        normX = 0.28f + (i % 2) * 0.004f, normY = 0.44f, normW = 0.14f, normH = 0.24f,
                        lipApertureNorm = if (i % 2 == 0) 0.09f else 0.02f,
                        mouthLumaPatch = ByteArray(96) { (if (i % 2 == 0) 50 else 150).toByte() },
                        leftEyeOpenProb = if (i % 4 == 0) 0.15f else 0.92f,
                        rightEyeOpenProb = if (i % 4 == 0) 0.15f else 0.92f
                    ),
                    DetectedFaceSample(
                        normX = 0.72f, normY = 0.44f, normW = 0.14f, normH = 0.24f,
                        lipApertureNorm = 0.01f,
                        leftEyeOpenProb = if (i % 5 == 0) 0.12f else 0.95f,
                        rightEyeOpenProb = if (i % 5 == 0) 0.12f else 0.95f
                    )
                ),
                motionPos = 0.28f to 0.44f,
                saliencyPos = 0.50f to 0.44f,
                salientBox = null,
                isSceneCut = false,
                audioRms = 0.42f,
                speechBandRatio = 0.65f,
                ptsUs = ptsUs
            )
        }

        // 1) Sparse 3 Hz ONLY (no highRateFaceCropsByShot) -> MUST NOT claim LR-ASD-ONNX!
        val sparseSet = ClipObservationSet(
            sourcePath = "test_sparse.mp4", startMs = 0L, endMs = durMs,
            srcDisplayW = 1920, srcDisplayH = 1080, observations = obs,
            motionFrameRatio = 0.6f, analysisTimeMs = 10L, pcm16kMono = pcm
        )
        val sparseOutcome = LayoutDirector.planTimeline(
            obsSet = sparseSet,
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.DISABLED),
            rgbByPtsUs = rgbMap
        )
        assertEquals("Sparse 3 Hz sequence must NOT report LR-ASD-ONNX!", "AV-Heuristic", sparseOutcome.cropPlan.metrics.asdBackendTag)
        assertEquals(0, sparseOutcome.cropPlan.metrics.asdWindowsAttempted)
        assertEquals(0, sparseOutcome.cropPlan.metrics.asdWindowsSucceeded)

        // 2) Genuine 25 Hz crops (100 frames over 4s for both faces) -> MUST execute real LR-ASD ONNX!
        val highRateSamples = ArrayList<HighRateFaceCropSample>(200)
        for (f in 0 until 100) {
            val tUs = f * 40_000L
            highRateSamples += HighRateFaceCropSample(tUs, 0.28f, 0.44f, synthGrayBytes112(f, animated = true))
            highRateSamples += HighRateFaceCropSample(tUs, 0.72f, 0.44f, synthGrayBytes112(f, animated = false))
        }
        val denseSet = sparseSet.copy(highRateFaceCropsByShot = mapOf(0 to highRateSamples))
        val denseOutcome = LayoutDirector.planTimeline(
            obsSet = denseSet,
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.DISABLED),
            rgbByPtsUs = rgbMap
        )
        assertEquals("Genuine 25 Hz multi-face shot must execute LR-ASD-ONNX", "LR-ASD-ONNX", denseOutcome.cropPlan.metrics.asdBackendTag)
        assertTrue("Expected real executed ONNX windows > 0", denseOutcome.cropPlan.metrics.asdWindowsSucceeded > 0)
        assertEquals(denseOutcome.cropPlan.metrics.asdWindowsAttempted, denseOutcome.cropPlan.metrics.asdWindowsSucceeded)
        assertTrue("Effective FPS must reflect ~25 Hz (got ${denseOutcome.cropPlan.metrics.asdEffectiveFps})", denseOutcome.cropPlan.metrics.asdEffectiveFps >= 20f)
        assertTrue("Director summary must include window count", denseOutcome.cropPlan.metrics.directorSummaryTr.contains("pencere"))
    }

    @Test
    fun frozenMannequinIsRejected_whileLivingQuietListenerIsPreserved() {
        val durUs = 3_600_000L
        val shot = Shot(0, 0L, durUs, TransitionType.START, 1f, 0f, "studio_with_mannequin")

        // Scenario A: Living speaker at x=0.30 + completely frozen mannequin/poster at x=0.78
        val rgbSpeakerAndMannequin = LinkedHashMap<Long, DecodedRgbFrame>()
        val obsSpeakerAndMannequin = (0 until 11).map { i ->
            val ptsUs = i * 333_000L
            rgbSpeakerAndMannequin[ptsUs] = DecodedRgbFrame(
                ptsUs, 128, 72,
                synthRoomRgb(speakerCenterX = 0.30f, speakerPhase = i, mannequinCenterX = 0.78f)
            )
            FrameObservation(
                relMs = ptsUs / 1000L,
                faces = listOf(
                    // Living speaker
                    DetectedFaceSample(
                        normX = 0.30f + (i % 3) * 0.005f, normY = 0.44f, normW = 0.14f, normH = 0.24f,
                        headYawDeg = -4f + (i % 3) * 3f,
                        lipApertureNorm = if (i % 2 == 0) 0.085f else 0.020f,
                        leftEyeOpenProb = if (i == 4) 0.10f else 0.94f,
                        rightEyeOpenProb = if (i == 4) 0.10f else 0.94f,
                        smilingProb = 0.25f + (i % 2) * 0.12f
                    ),
                    // Frozen mannequin: identical coords, pose, eyes, mouth, pixels!
                    DetectedFaceSample(
                        normX = 0.78f, normY = 0.44f, normW = 0.14f, normH = 0.24f,
                        headYawDeg = 0f, headPitchDeg = 0f, headRollDeg = 0f,
                        lipApertureNorm = 0.01f,
                        leftEyeOpenProb = 0.88f, rightEyeOpenProb = 0.88f, smilingProb = 0.15f
                    )
                ),
                motionPos = 0.30f to 0.44f,
                saliencyPos = 0.50f to 0.44f,
                salientBox = null,
                isSceneCut = false,
                audioRms = 0.40f,
                ptsUs = ptsUs
            )
        }

        val tracking = SubjectTrackingEngine.trackShotSubjects(
            shotId = 0,
            frameDetections = obsSpeakerAndMannequin.map { it.ptsUs to it.faces },
            rgbByPtsUs = rgbSpeakerAndMannequin
        )
        assertEquals(2, tracking.tracks.size)
        val speakerTrack = tracking.tracks.first { it.observations.first().faceCenterX < 0.5f }
        val mannequinTrack = tracking.tracks.first { it.observations.first().faceCenterX > 0.5f }
        assertFalse("Living speaker must NOT be flagged as static decor", speakerTrack.isLikelyStaticDecor)
        assertTrue("Frozen corner mannequin MUST be flagged as static decor", mannequinTrack.isLikelyStaticDecor)

        val outcomeA = LayoutDirector.planTimeline(
            obsSet = ClipObservationSet(
                sourcePath = "studio_mannequin.mp4", startMs = 0L, endMs = 3600L,
                srcDisplayW = 1920, srcDisplayH = 1080, observations = obsSpeakerAndMannequin,
                motionFrameRatio = 0.5f, analysisTimeMs = 10L
            ),
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.AUTO),
            rgbByPtsUs = rgbSpeakerAndMannequin
        )
        assertEquals(1, outcomeA.cropPlan.metrics.staticDecorTracksRejected)
        assertTrue("Must NEVER split-screen a speaker with a mannequin", outcomeA.timeline.poses.none { it.activeMode == CropMode.SPLIT_SCREEN })
        assertTrue(
            "Camera must frame the living speaker (~0.30), never drift to mannequin (0.78)",
            outcomeA.timeline.poses.all { abs(it.centerX - 0.30f) <= 0.10f }
        )

        // Scenario B: Solo frozen mannequin at corner x=0.82 (ZERO living humans) -> safe calm center (0.50, 0.44)
        val rgbSoloMannequin = LinkedHashMap<Long, DecodedRgbFrame>()
        val obsSoloMannequin = (0 until 11).map { i ->
            val ptsUs = i * 333_000L
            rgbSoloMannequin[ptsUs] = DecodedRgbFrame(
                ptsUs, 128, 72,
                synthRoomRgb(speakerCenterX = null, mannequinCenterX = 0.82f)
            )
            FrameObservation(
                relMs = ptsUs / 1000L,
                faces = listOf(
                    DetectedFaceSample(
                        normX = 0.82f, normY = 0.44f, normW = 0.13f, normH = 0.22f,
                        headYawDeg = 0f, headPitchDeg = 0f, headRollDeg = 0f,
                        lipApertureNorm = 0.01f,
                        leftEyeOpenProb = 0.90f, rightEyeOpenProb = 0.90f, smilingProb = 0.10f
                    )
                ),
                motionPos = null,
                saliencyPos = 0.82f to 0.44f,
                salientBox = null,
                isSceneCut = false,
                audioRms = 0.35f,
                ptsUs = ptsUs
            )
        }
        val outcomeB = LayoutDirector.planTimeline(
            obsSet = ClipObservationSet(
                sourcePath = "solo_mannequin.mp4", startMs = 0L, endMs = 3600L,
                srcDisplayW = 1920, srcDisplayH = 1080, observations = obsSoloMannequin,
                motionFrameRatio = 0.5f, analysisTimeMs = 10L
            ),
            shots = listOf(shot),
            requestedMode = CropMode.SMART_AUTO,
            cropSettings = SmartCropSettings(),
            rgbByPtsUs = rgbSoloMannequin
        )
        assertEquals(1, outcomeB.cropPlan.metrics.staticDecorTracksRejected)
        assertTrue(
            "Solo frozen mannequin must hold calm center (~0.50), NEVER zoom to 0.82 (got ${outcomeB.timeline.poses.map { it.centerX }})",
            outcomeB.timeline.poses.all { abs(it.centerX - 0.50f) <= 0.03f && abs(it.centerY - 0.44f) <= 0.03f }
        )

        // Scenario C: Quiet living listener (silent, stationary, BUT blinks naturally) -> MUST be preserved!
        val obsQuietListener = (0 until 10).map { i ->
            val ptsUs = i * 333_000L
            ptsUs to listOf(
                DetectedFaceSample(
                    normX = 0.65f, normY = 0.44f, normW = 0.14f, normH = 0.24f,
                    headYawDeg = 0f, headPitchDeg = 0f, headRollDeg = 0f,
                    lipApertureNorm = 0.01f,
                    leftEyeOpenProb = if (i == 3 || i == 7) 0.08f else 0.95f,
                    rightEyeOpenProb = if (i == 3 || i == 7) 0.08f else 0.95f,
                    smilingProb = 0.18f
                )
            )
        }
        val listenerTracking = SubjectTrackingEngine.trackShotSubjects(0, obsQuietListener)
        assertEquals(1, listenerTracking.tracks.size)
        assertFalse(
            "Living quiet listener who blinks must NOT be rejected as static decor!",
            listenerTracking.tracks.first().isLikelyStaticDecor
        )
    }

    @Test
    fun faceFreeObjectTrack_rejectsFloorLampDoorAndChaoticNoise_tracksCoherentMotion() {
        val shot = Shot(0, 0L, 4_000_000L, TransitionType.START, 1f, 0f, "face_free")

        // 1) Chaotic floor/lamp/door outliers + bouncing edge flicker -> rock-solid calm center (0.50, 0.44)
        val noisyObs = (0 until 12).map { i ->
            val ptsUs = i * 333_000L
            val chaoticMotion = when (i % 4) {
                0 -> 0.24f to 0.30f
                1 -> 0.76f to 0.58f
                2 -> 0.12f to 0.14f // ceiling lamp
                else -> 0.88f to 0.82f // floor corner
            }
            FrameObservation(
                relMs = ptsUs / 1000L,
                faces = emptyList(),
                motionPos = chaoticMotion,
                saliencyPos = if (i % 2 == 0) (0.10f to 0.15f) else (0.90f to 0.85f),
                salientBox = null,
                isSceneCut = false,
                ptsUs = ptsUs
            )
        }
        val noisyOutcome = LayoutDirector.planTimeline(
            obsSet = ClipObservationSet(
                sourcePath = "noisy_room.mp4", startMs = 0L, endMs = 4000L,
                srcDisplayW = 1920, srcDisplayH = 1080, observations = noisyObs,
                motionFrameRatio = 0.5f, analysisTimeMs = 10L
            ),
            shots = listOf(shot),
            requestedMode = CropMode.OBJECT_TRACK,
            cropSettings = SmartCropSettings()
        )
        assertTrue(
            "Chaotic lamp/floor/door motion must hold calm center (0.50, 0.44), got X=${noisyOutcome.timeline.poses.map { it.centerX }}",
            noisyOutcome.timeline.poses.all { abs(it.centerX - 0.50f) <= 0.02f && abs(it.centerY - 0.44f) <= 0.02f }
        )

        // 2) Coherent smooth interior subject moving 0.28 -> 0.70 -> smoothly tracked!
        val smoothObs = (0 until 12).map { i ->
            val ptsUs = i * 333_000L
            val x = 0.28f + (i / 11f) * 0.42f
            FrameObservation(
                relMs = ptsUs / 1000L,
                faces = emptyList(),
                motionPos = x to 0.46f,
                saliencyPos = x to 0.46f,
                salientBox = null,
                isSceneCut = false,
                ptsUs = ptsUs
            )
        }
        val smoothOutcome = LayoutDirector.planTimeline(
            obsSet = ClipObservationSet(
                sourcePath = "moving_subject.mp4", startMs = 0L, endMs = 4000L,
                srcDisplayW = 1920, srcDisplayH = 1080, observations = smoothObs,
                motionFrameRatio = 0.5f, analysisTimeMs = 10L
            ),
            shots = listOf(shot),
            requestedMode = CropMode.OBJECT_TRACK,
            cropSettings = SmartCropSettings()
        )
        val firstX = smoothOutcome.timeline.poses.first().centerX
        val lastX = smoothOutcome.timeline.poses.last().centerX
        assertTrue(
            "Coherent interior moving subject must be tracked smoothly (firstX=$firstX, lastX=$lastX)",
            lastX - firstX >= 0.22f
        )
    }
}

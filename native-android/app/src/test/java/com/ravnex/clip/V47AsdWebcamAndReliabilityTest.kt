package com.ravnex.clip

import android.graphics.Color
import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.ActiveSpeakerEstimator
import com.ravnex.clip.director.HighRateFaceCropSample
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.OcrBoxSample
import com.ravnex.clip.director.OverlayMaskShape
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.SpeakerCertainty
import com.ravnex.clip.director.SubjectObservation
import com.ravnex.clip.director.TimeBasedFrameGridSelector
import com.ravnex.clip.director.WebcamAnchor
import com.ravnex.clip.director.WebcamOverlayRoi
import com.ravnex.clip.ml.LrAsdOnnxEngine
import com.ravnex.clip.ml.MfccExtractor
import com.ravnex.clip.ml.OnDeviceOcrEngine
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.PartBadgePosition
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TrackingProfile
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.pipeline.BoundedClipObservationCache
import com.ravnex.clip.pipeline.PipelineProgressTracker
import com.ravnex.clip.pipeline.PipelineStage
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.subtitle.SavedSubtitlePreset
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleStyleStore
import com.ravnex.clip.video.AudioExtractor
import com.ravnex.clip.video.MediaInspector
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * V4.7 Regression & Quantitative Benchmark Suite — ASD 25Hz/PTS Sync, Webcam Policy, Pipeline Reliability,
 * Embedded-Subtitle Collision Guard, Customizable Part Badge & Lossless Migration.
 */
class V47AsdWebcamAndReliabilityTest {

    private fun resolveBundledOnnxModel(): File {
        val candidates = listOf(
            File("src/main/assets/models/lr_asd_talkset.onnx"),
            File("app/src/main/assets/models/lr_asd_talkset.onnx"),
            File("native-android/app/src/main/assets/models/lr_asd_talkset.onnx")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Bundled LR-ASD ONNX model not found (cwd=${File(".").absolutePath})")
    }

    private fun resolveFixture(name: String): File {
        val candidates = listOf(
            File("../verification/fixtures/$name"),
            File("../../verification/fixtures/$name"),
            File("verification/fixtures/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Fixture $name not found (cwd=${File(".").absolutePath})")
    }

    private fun loadPhotoGray112(file: File): FloatArray {
        val expected = 112 * 112
        val proc = ProcessBuilder(
            "ffmpeg", "-hide_banner", "-loglevel", "error",
            "-i", file.absolutePath,
            "-vf", "scale=112:112",
            "-f", "rawvideo", "-pix_fmt", "gray", "-"
        ).start()
        val bytes = proc.inputStream.readBytes()
        val rc = proc.waitFor()
        require(rc == 0 && bytes.size >= expected) {
            "ffmpeg failed decoding ${file.name} (rc=$rc, got=${bytes.size})"
        }
        return FloatArray(expected) { i -> (bytes[i].toInt() and 0xFF).toFloat() }
    }

    @Test
    fun timeBasedFrameGridSelectorFixes30FpsTo25HzAndHandles24And60FpsAndVfr() {
        fun simulateRate(fps: Double, durationSec: Double = 4.0): Double {
            val selector = TimeBasedFrameGridSelector(targetFps = 25f)
            val stepUs = (1_000_000.0 / fps).toLong()
            var count = 0
            var pts = 0L
            val endUs = (durationSec * 1_000_000.0).toLong()
            while (pts < endUs) {
                if (selector.shouldAccept(pts, stepUs)) count++
                pts += stepUs
            }
            return count / durationSec
        }

        val hz30 = simulateRate(30.0)
        val hz24 = simulateRate(24.0)
        val hz25 = simulateRate(25.0)
        val hz60 = simulateRate(60.0)
        println("[V4.7 BENCHMARK 25Hz_GRID] 30fps->${"%.2f".format(hz30)}Hz, 24fps->${"%.2f".format(hz24)}Hz, 25fps->${"%.2f".format(hz25)}Hz, 60fps->${"%.2f".format(hz60)}Hz")

        assertTrue("30 fps source MUST yield ~25 Hz (23..26.5 Hz, NOT 15 Hz! got $hz30)", hz30 in 23.0..26.5)
        assertTrue("24 fps source MUST keep ~24 Hz (got $hz24)", hz24 in 22.5..25.0)
        assertTrue("25 fps source MUST keep ~25 Hz (got $hz25)", hz25 in 24.0..26.0)
        assertTrue("60 fps source MUST yield ~25 Hz (got $hz60)", hz60 in 24.0..26.5)

        val vfrSel = TimeBasedFrameGridSelector(targetFps = 25f)
        val vfrPts = listOf(
            0L, 31_000L, 67_000L, 102_000L, 145_000L,
            325_000L, 360_000L, 398_000L, 440_000L, 478_000L
        )
        val accepted = vfrPts.filter { vfrSel.shouldAccept(it, 36_000L) }
        assertTrue("VFR stream must accept first frame and recover cleanly after 180ms gap", accepted.contains(0L) && accepted.contains(325_000L) && accepted.size >= 7)

        val fA = DetectedFaceSample(normX = 0.24f, normY = 0.42f, normW = 0.12f, normH = 0.20f, trackingId = 77)
        val fB = DetectedFaceSample(normX = 0.44f, normY = 0.46f, normW = 0.12f, normH = 0.20f, trackingId = 77)
        val interp = TimeBasedFrameGridSelector.interpolateFaceBoxesAtPts(
            sortedObs = listOf(0L to listOf(fA), 300_000L to listOf(fB)),
            relPtsUs = 150_000L
        )
        assertEquals(1, interp.size)
        assertEquals(77, interp.first().trackingId)
        assertEquals(0.34f, interp.first().normX, 0.005f)
        assertEquals(0.44f, interp.first().normY, 0.005f)
    }

    @Test
    fun alignPcmSegmentToWindowEliminatesPreRollDesyncAndPadsLateStart() {
        val sr = 16_000
        val preRollChunk = ShortArray(1600) { it.toShort() }
        val lateChunk = ShortArray(400) { 9999 }

        val aligned = AudioExtractor.alignPcmSegmentToWindow(
            chunks = listOf(950_000L to preRollChunk, 1_075_000L to lateChunk),
            windowStartUs = 1_000_000L,
            windowEndUs = 1_100_000L,
            sampleRate = sr
        )
        assertEquals(1600, aligned.size)
        assertEquals("Pre-roll sample 800 must land at index 0 with zero PTS offset", 800.toShort(), aligned[0])
        assertEquals("Pre-roll sample 1599 must land at index 799", 1599.toShort(), aligned[799])
        assertEquals("Unfilled gap between 800..1199 must stay zero-padded", 0.toShort(), aligned[1000])
        assertEquals("Late chunk must land exactly at index 1200", 9999.toShort(), aligned[1200])
        assertEquals("Late chunk end must land at index 1599", 9999.toShort(), aligned[1599])
    }

    @Test
    fun activeSpeakerEstimatorSeparatesCrosstalkFromOffscreenAndSkipsOnnxOnSilence() {
        fun makeObs(ptsUs: Long, id: Int, cx: Float, lipOpen: Float, mouthEnergy: Float) = SubjectObservation(
            ptsUs = ptsUs,
            shotId = 0,
            localTrackId = id,
            faceCenterX = cx,
            faceCenterY = 0.44f,
            faceW = 0.11f,
            faceH = 0.20f,
            frameCenterX = cx,
            frameCenterY = 0.44f,
            lipApertureNorm = lipOpen,
            lipMotionEnergy = mouthEnergy,
            mouthPatchEnergy = mouthEnergy,
            confidence = 0.9f
        )

        // Case A: True simultaneous speech (both living faces strongly oscillating during active audio) -> CROSSTALK_BOTH
        val crosstalkFrames = (0..11).map { i ->
            val pts = i * 333_000L
            val oscA = if (i % 2 == 0) 0.14f else 0.02f
            val oscB = if (i % 2 == 1) 0.14f else 0.02f
            pts to listOf(
                makeObs(pts, 1, 0.28f, oscA, 0.34f),
                makeObs(pts, 2, 0.72f, oscB, 0.33f)
            )
        }
        val audioActive = crosstalkFrames.associate { it.first to 0.55f }
        val crosstalkRes = ActiveSpeakerEstimator.estimateForShot(crosstalkFrames, audioActive)
        assertTrue(
            "Simultaneous two-person speech must emit CROSSTALK_BOTH (got ${crosstalkRes.map { it.certainty }.distinct()})",
            crosstalkRes.any { it.certainty == SpeakerCertainty.CROSSTALK_BOTH }
        )

        // Case B: Active audio but BOTH faces motionless -> UNCERTAIN_OFFSCREEN (NOT CROSSTALK_BOTH!)
        val offscreenFrames = (0..11).map { i ->
            val pts = i * 333_000L
            pts to listOf(
                makeObs(pts, 1, 0.28f, 0.01f, 0.002f),
                makeObs(pts, 2, 0.72f, 0.01f, 0.002f)
            )
        }
        val offscreenRes = ActiveSpeakerEstimator.estimateForShot(offscreenFrames, offscreenFrames.associate { it.first to 0.55f })
        assertTrue("Motionless faces with active voice must emit UNCERTAIN_OFFSCREEN", offscreenRes.any { it.certainty == SpeakerCertainty.UNCERTAIN_OFFSCREEN })
        assertFalse("Offscreen narration must NOT emit CROSSTALK_BOTH", offscreenRes.any { it.certainty == SpeakerCertainty.CROSSTALK_BOTH })

        // Case C: Silent multi-face shot must SKIP CPU ONNX windows (`asdWindowsAttempted == 0`)
        val silentObs = (0..11).map { i ->
            val ms = i * 333L
            FrameObservation(
                relMs = ms,
                faces = listOf(
                    DetectedFaceSample(normX = 0.28f, normY = 0.44f, normW = 0.11f, normH = 0.20f, trackingId = 1, leftEyeOpenProb = 0.85f, rightEyeOpenProb = 0.85f),
                    DetectedFaceSample(normX = 0.72f, normY = 0.44f, normW = 0.11f, normH = 0.20f, trackingId = 2, leftEyeOpenProb = 0.85f, rightEyeOpenProb = 0.85f)
                ),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                audioRms = 0.01f,
                ptsUs = ms * 1000L
            )
        }
        val dummyCrops = (0 until 100).flatMap { k ->
            val pts = k * 40_000L
            listOf(
                HighRateFaceCropSample(pts, 0.28f, 0.44f, ByteArray(112 * 112) { 120 }, trackId = 1),
                HighRateFaceCropSample(pts, 0.72f, 0.44f, ByteArray(112 * 112) { 120 }, trackId = 2)
            )
        }
        val silentSet = ClipObservationSet(
            sourcePath = "silent_two_faces.mp4",
            startMs = 0L,
            endMs = 4000L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = silentObs,
            motionFrameRatio = 0.1f,
            analysisTimeMs = 20L,
            pcm16kMono = ShortArray(16000 * 4),
            highRateFaceCropsByShot = mapOf(0 to dummyCrops)
        )
        val silentPlan = LayoutDirector.planTimeline(silentSet, listOf(Shot(0, 0L, 4_000_000L, TransitionType.START, 1f, 0f, "s0")))
        assertEquals("Silent multi-face shot must skip ONNX CPU windows", 0, silentPlan.cropPlan.metrics.asdWindowsAttempted)
    }

    @Test
    fun realFixtureOnnx40SecBenchmarkWithRealFacePhotos() {
        val modelFile = resolveBundledOnnxModel()
        assertTrue("LR-ASD ONNX model must load cleanly", LrAsdOnnxEngine.ensureInitializedFromFile(modelFile))

        val baseMan = loadPhotoGray112(resolveFixture("test_face_man.jpg"))
        val baseWoman = loadPhotoGray112(resolveFixture("test_face_woman.jpg"))
        val frames = 1000 // 40 seconds @ 25 Hz
        val speechPcm = ShortArray(40 * MfccExtractor.SAMPLE_RATE) { i ->
            val t = i.toDouble() / MfccExtractor.SAMPLE_RATE
            val env = 0.55 + 0.45 * sin(2.0 * PI * 4.2 * t)
            val wave = sin(2.0 * PI * 210.0 * t) + 0.35 * sin(2.0 * PI * 540.0 * t)
            (wave * env * 12500.0).toInt().coerceIn(-32767, 32767).toShort()
        }

        val speakingCrops = ArrayList<FloatArray>(frames)
        val silentCrops = ArrayList<FloatArray>(frames)
        for (f in 0 until frames) {
            val t = f / 25.0
            val openAmt = (0.5 + 0.5 * sin(2.0 * PI * 4.2 * t)).toFloat()
            val manFrame = baseMan.copyOf()
            for (y in 68..88) {
                for (x in 38..74) {
                    val idx = y * 112 + x
                    manFrame[idx] = (manFrame[idx] * (1f - 0.55f * openAmt)).coerceIn(0f, 255f)
                }
            }
            speakingCrops += manFrame
            silentCrops += baseWoman
        }

        val t0 = System.currentTimeMillis()
        val manRes = LrAsdOnnxEngine.inferTrackWindow(speechPcm, speakingCrops)
        val womanRes = LrAsdOnnxEngine.inferTrackWindow(speechPcm, silentCrops)
        val elapsedMs = System.currentTimeMillis() - t0

        assertNotNull("Real ONNX speaking result must not be null", manRes)
        assertNotNull("Real ONNX silent result must not be null", womanRes)
        val manScores = manRes!!.speakingProbs
        val womanScores = womanRes!!.speakingProbs
        assertEquals(frames, manScores.size)
        assertEquals(frames, womanScores.size)
        assertTrue("All ONNX scores must be finite in [0..1]", manScores.all { it.isFinite() && it in 0f..1f })
        assertTrue("All ONNX scores must be finite in [0..1]", womanScores.all { it.isFinite() && it in 0f..1f })
        println("[V4.7 BENCHMARK real_photo_onnx_40s] 2x1000 frames (40s) elapsed=${elapsedMs}ms, windows=${manRes.windowsSucceeded}/${manRes.windowsAttempted}, speakingMean=${"%.4f".format(manScores.average())}, silentMean=${"%.4f".format(womanScores.average())}")
        assertTrue("Total 2x40s ONNX benchmark should complete cleanly within 60s (got ${elapsedMs}ms)", elapsedMs < 60_000L)
    }

    @Test
    fun webcamBoundaryDropoutRecoveryAndStrictPolicyInvariants() {
        val camRoi = WebcamOverlayRoi(
            rect = NormalizedCropRect(0.74f, 0.04f, 0.22f, 0.24f),
            faceCenterX = 0.85f,
            faceCenterY = 0.16f,
            faceW = 0.08f,
            faceH = 0.12f,
            shape = OverlayMaskShape.ROUNDED_RECT,
            anchor = WebcamAnchor.TOP_RIGHT,
            confidence = 0.92f,
            hasHardBorder = true,
            borderPersistence = 0.95f,
            exteriorMotionScore = 0.72f,
            presenceRatio = 1.0f
        )
        val obs = (0..10).map { i ->
            val ms = i * 333L
            FrameObservation(
                relMs = ms,
                faces = listOf(DetectedFaceSample(normX = 0.85f, normY = 0.16f, normW = 0.08f, normH = 0.12f, trackingId = 1, leftEyeOpenProb = 0.85f, rightEyeOpenProb = 0.85f)),
                motionPos = 0.45f to 0.55f,
                saliencyPos = 0.45f to 0.55f,
                isSceneCut = false,
                audioRms = 0.40f,
                ptsUs = ms * 1000L
            )
        }
        val obsSet = ClipObservationSet(
            sourcePath = "gaming_cam.mp4",
            startMs = 0L,
            endMs = 3600L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obs,
            motionFrameRatio = 0.9f,
            analysisTimeMs = 30L,
            detectedWebcamRoi = camRoi
        )
        val shots = listOf(Shot(0, 0L, 3_600_000L, TransitionType.START, 1f, 0f, "s0"))

        val splitOff = LayoutDirector.planTimeline(
            obsSet, shots, CropMode.SMART_AUTO, 9f / 16f,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.DISABLED, gamingWebcamPreference = GamingWebcamPreference.ON)
        )
        assertTrue(
            "Split OFF MUST produce 0 multi-panel poses",
            splitOff.timeline.poses.none { it.activeMode == CropMode.SPLIT_SCREEN || it.activeMode == CropMode.GAMING_FACECAM || it.camSourceRect != null }
        )

        val camOff = LayoutDirector.planTimeline(
            obsSet, shots, CropMode.SMART_AUTO, 9f / 16f,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.AUTO, gamingWebcamPreference = GamingWebcamPreference.OFF)
        )
        assertTrue("GamingWebcam OFF MUST emit 0 GAMING_FACECAM poses", camOff.timeline.poses.none { it.activeMode == CropMode.GAMING_FACECAM })

        val blurOff = LayoutDirector.planTimeline(
            obsSet, shots, CropMode.SMART_AUTO, 9f / 16f,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.DISABLED, blurPolicy = BlurPolicy.DISABLED)
        )
        assertTrue("Blur DISABLED MUST emit 0 BLUR_BG poses", blurOff.timeline.poses.none { it.activeMode == CropMode.BLUR_BG })
    }

    @Test
    fun pipelineProgressTrackerMonotonicityTimingsAndBoundedObservationCache() {
        var fakeNow = 1000L
        val tracker = PipelineProgressTracker(clockMs = { fakeNow })
        tracker.setQueuePosition(2, 3)

        val progressHistory = mutableListOf<Float>()
        fun step(stage: PipelineStage, frac: Float, dt: Long, indet: Boolean = false) {
            fakeNow += dt
            val snap = tracker.update(stage, frac, "detail_${stage.id}", isIndeterminate = indet)
            progressHistory += snap.overallProgress
        }

        step(PipelineStage.PREPARE, 0.5f, 200L)
        step(PipelineStage.ASR_TRANSCRIPTION, 0.5f, 100L, indet = true)
        assertTrue("Indeterminate flag must reflect active external wait", tracker.snapshot().isIndeterminate)
        step(PipelineStage.AUDIO_ENERGY, 0.8f, 1500L)
        step(PipelineStage.AUDIO_ENERGY, 0.2f, 100L) // Regressive call must NEVER reduce overallProgress
        step(PipelineStage.SHOT_INDEX, 1.0f, 900L)
        step(PipelineStage.HIGHLIGHT_SELECTION, 0.7f, 1200L, indet = true)
        tracker.setFrameTelemetry(120, 600, 4.0f)
        val clipSnap = tracker.updateClipSubStep(1, 3, 0.5f, "Klip 2/3")
        progressHistory += clipSnap.overallProgress
        assertEquals("Kuyruk: 2/3 video", clipSnap.queueStatusLabel)
        assertTrue("Frame telemetry formatted cleanly", clipSnap.frameTelemetry?.contains("120/600") == true)

        fakeNow += 800L
        val done = tracker.finish()
        progressHistory += done.overallProgress
        assertEquals(1.0f, done.overallProgress, 0.0001f)
        assertFalse(done.isIndeterminate)
        assertTrue("Stage timings must record real durations (asr=${done.stageTimingsMs["asr"]})", (done.stageTimingsMs["asr"] ?: 0L) >= 1500L)
        assertTrue("Stage timings summary non-empty", done.formatTimingsSummary().contains("asr:"))

        for (i in 1 until progressHistory.size) {
            assertTrue(
                "Progress MUST be strictly monotonic non-decreasing (${progressHistory[i - 1]} -> ${progressHistory[i]})",
                progressHistory[i] >= progressHistory[i - 1]
            )
        }

        val cache = BoundedClipObservationCache(maxEntries = 3)
        fun dummyObs(startMs: Long) = ClipObservationSet("v.mp4", startMs, startMs + 5000L, 1920, 1080, observations = emptyList(), motionFrameRatio = 0f, analysisTimeMs = 10L)
        cache.put("srcA", 0L, 5000L, true, dummyObs(0L))
        cache.put("srcA", 5000L, 10000L, true, dummyObs(5000L))
        cache.put("srcA", 10000L, 15000L, true, dummyObs(10000L))
        assertNotNull(cache.get("srcA", 0L, 5000L, true))
        cache.put("srcA", 15000L, 20000L, true, dummyObs(15000L))
        assertEquals("LRU cache must stay bounded at maxEntries=3", 3, cache.size())
        assertNull("LRU entry (5000..10000) must have been evicted", cache.get("srcA", 5000L, 10000L, true))
        assertNotNull("Recently accessed entry must remain cached", cache.get("srcA", 0L, 5000L, true))
        cache.invalidateIfDifferentSource("srcB")
        assertEquals("Source change MUST flush stale observation cache", 0, cache.size())
    }

    @Test
    fun embeddedSubtitleBandDetectionAndCollisionGuardRespectsUserOverride() {
        val ocrFrames = listOf(
            0L to listOf(
                OcrBoxSample("Merhaba arkadaslar bugun", 0.22f, 0.80f, 0.56f, 0.08f),
                OcrBoxSample("TV", 0.88f, 0.05f, 0.06f, 0.04f)
            ),
            500_000L to listOf(OcrBoxSample("yeni bolume hos geldiniz", 0.20f, 0.81f, 0.60f, 0.08f)),
            1_000_000L to listOf(OcrBoxSample("cok onemli bir konu var", 0.24f, 0.80f, 0.52f, 0.08f)),
            1_500_000L to listOf(OcrBoxSample("hemen baslayalim", 0.30f, 0.82f, 0.40f, 0.07f)),
            2_000_000L to emptyList()
        )
        val detectedBoxes = OnDeviceOcrEngine.detectEmbeddedSubtitleBand(ocrFrames)
        assertTrue("Persistent bottom burned subtitles must be detected", detectedBoxes.isNotEmpty())
        assertTrue("Detected band should sit in bottom region (>= 0.70)", detectedBoxes.first().top >= 0.70f)

        val defaultBottom = SubtitleStyle(enabled = true, position = SubtitlePosition.BOTTOM, customVerticalY = null, avoidEmbeddedSubtitles = true)
        val (shifted, note) = SubtitleLayoutMath.resolveBurnedTextSafeStyle(
            style = defaultBottom,
            detectedZone = MediaInspector.BurnedTextZone.NONE,
            embeddedSubtitleBoxes = detectedBoxes
        )
        assertNotNull("Collision shift note must be returned", note)
        assertNotNull("customVerticalY must be shifted above embedded band", shifted.customVerticalY)
        assertTrue("Shifted Y must sit cleanly above embedded top (${shifted.customVerticalY} < ${detectedBoxes.first().top})", shifted.customVerticalY!! < detectedBoxes.first().top - 0.05f)

        val optOut = defaultBottom.copy(avoidEmbeddedSubtitles = false)
        val (unchangedOptOut, noteOptOut) = SubtitleLayoutMath.resolveBurnedTextSafeStyle(optOut, MediaInspector.BurnedTextZone.BOTTOM, detectedBoxes)
        assertNull("Opt-out must not shift", unchangedOptOut.customVerticalY)
        assertNull(noteOptOut)

        val userLocked = defaultBottom.copy(customVerticalY = 0.83f)
        val (keptLocked, noteLocked) = SubtitleLayoutMath.resolveBurnedTextSafeStyle(userLocked, MediaInspector.BurnedTextZone.BOTTOM, detectedBoxes)
        assertEquals(0.83f, keptLocked.customVerticalY!!, 0.0001f)
        assertNull(noteLocked)
    }

    @Test
    fun partBadgeLayoutPositionsScaleTopSubtitleAvoidanceAndV47Migration() {
        val baseStyle = SubtitleStyle(
            enabled = true,
            position = SubtitlePosition.BOTTOM,
            partBadgePosition = PartBadgePosition.TOP_LEFT,
            partBadgeSizeScale = 1.0f
        )
        val tl = SubtitleLayoutMath.computePartBadgeRect(1080f, 1920f, 140f, 44f, 20f, 10f, baseStyle)
        val tr = SubtitleLayoutMath.computePartBadgeRect(1080f, 1920f, 140f, 44f, 20f, 10f, baseStyle.copy(partBadgePosition = PartBadgePosition.TOP_RIGHT))
        val bl = SubtitleLayoutMath.computePartBadgeRect(1080f, 1920f, 140f, 44f, 20f, 10f, baseStyle.copy(partBadgePosition = PartBadgePosition.BOTTOM_LEFT))

        assertTrue("TOP_LEFT sits on left top (left=${tl.left}, top=${tl.top})", tl.left < 0.15f && tl.top < 0.15f)
        assertTrue("TOP_RIGHT sits on right top (left=${tr.left}, top=${tr.top})", tr.left > 0.65f && tr.top < 0.15f)
        assertTrue("BOTTOM_LEFT with bottom subtitle shifts safely above bottom subtitle band (top=${bl.top})", bl.left < 0.15f && bl.top in 0.48f..0.72f)

        val topSubStyle = baseStyle.copy(position = SubtitlePosition.TOP, customVerticalY = 0.12f, partBadgePosition = PartBadgePosition.TOP_LEFT)
        val tlAvoided = SubtitleLayoutMath.computePartBadgeRect(1080f, 1920f, 140f, 44f, 20f, 10f, topSubStyle)
        assertTrue("TOP_LEFT badge must avoid colliding with TOP subtitle at Y=0.12 (badge top=${tlAvoided.top})", tlAvoided.top > 0.50f)

        val largeRect = SubtitleLayoutMath.computePartBadgeRect(1080f, 1920f, 196f, 62f, 28f, 14f, baseStyle.copy(partBadgeSizeScale = 1.4f))
        assertTrue("Scaled badge must be wider than 1.0x badge", largeRect.width > tl.width)

        val v47Style = SubtitleStyle(
            enabled = true,
            avoidEmbeddedSubtitles = false,
            partBadgePosition = PartBadgePosition.TOP_RIGHT,
            partBadgeSizeScale = 1.25f,
            partBadgeTextColor = Color.YELLOW,
            partBadgeBgColor = Color.rgb(185, 24, 46)
        )
        val restoredStyle = SubtitleStyleStore.fromJson(SubtitleStyleStore.toJson(v47Style))
        assertEquals(false, restoredStyle.avoidEmbeddedSubtitles)
        assertEquals(PartBadgePosition.TOP_RIGHT, restoredStyle.partBadgePosition)
        assertEquals(1.25f, restoredStyle.partBadgeSizeScale, 0.001f)
        assertEquals(Color.YELLOW, restoredStyle.partBadgeTextColor)
        assertEquals(Color.rgb(185, 24, 46), restoredStyle.partBadgeBgColor)

        val cfg = ExportConfig(subtitleStyle = v47Style, cropSettings = SmartCropSettings().withProfile(TrackingProfile.DYNAMIC_PRO))
        val restoredCfg = StudioPreferencesStore.fromJson(StudioPreferencesStore.toJson(cfg))
        assertEquals(PartBadgePosition.TOP_RIGHT, restoredCfg.subtitleStyle.partBadgePosition)
        assertEquals(false, restoredCfg.subtitleStyle.avoidEmbeddedSubtitles)
        assertEquals(TrackingProfile.DYNAMIC_PRO, restoredCfg.cropSettings.trackingProfile)

        val legacyJson = JSONObject().apply {
            put("schemaVersion", 6)
            put("cropSettings", JSONObject().put("trackingProfile", "v452_safe").put("splitPreference", "disabled"))
            put("subtitleStyle", JSONObject().put("enabled", true))
        }
        val migrated = StudioPreferencesStore.fromJson(legacyJson)
        assertEquals(TrackingProfile.CLASSIC_SAFE, migrated.cropSettings.trackingProfile)
        assertEquals(SplitPreference.DISABLED, migrated.cropSettings.splitPreference)
        assertTrue("Migrated legacy config enables avoidEmbeddedSubtitles by default", migrated.subtitleStyle.avoidEmbeddedSubtitles)
        assertEquals(PartBadgePosition.TOP_LEFT, migrated.subtitleStyle.partBadgePosition)

        val backupJson = BackupRestoreManager.buildBackupJson(
            jobs = emptyList(),
            customPresets = listOf(SavedSubtitlePreset("PartSagUst", v47Style)),
            studioConfig = cfg
        )
        assertFalse("Standard backup MUST NEVER contain API keys", JSONObject(backupJson).getBoolean("containsApiKeys"))
        val parsed = BackupRestoreManager.parseBackupJsonV5(backupJson)
        assertEquals(PartBadgePosition.TOP_RIGHT, parsed.customPresets.first().style.partBadgePosition)
        assertEquals(1.25f, parsed.studioConfig?.subtitleStyle?.partBadgeSizeScale ?: 0f, 0.001f)
    }
}

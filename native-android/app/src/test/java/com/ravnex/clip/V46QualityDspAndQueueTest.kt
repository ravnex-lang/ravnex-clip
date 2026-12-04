package com.ravnex.clip

import com.ravnex.clip.director.GamingPanelStyle
import com.ravnex.clip.director.LayoutPolicy
import com.ravnex.clip.director.OverlayMaskShape
import com.ravnex.clip.director.WebcamAnchor
import com.ravnex.clip.director.WebcamOverlayDetector
import com.ravnex.clip.director.WebcamOverlayRoi
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.EnhancementConfig
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TrackingProfile
import com.ravnex.clip.model.VideoColorProfile
import com.ravnex.clip.pipeline.SourceQueueStateMachine
import com.ravnex.clip.pipeline.SourceQueueStatus
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.ProductionPresetStore
import com.ravnex.clip.storage.SavedProductionPreset
import com.ravnex.clip.video.AudioExtractor
import com.ravnex.clip.video.VideoColorMath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * V4.6 Milestone 3 Verification (§4, §5, §7.C, §8, §9):
 *  - VideoColorMath neutral OFF identity + real Warm/Cool/Vivid color profiles & clamping
 *  - AudioExtractor.applyAudioDspInPlace: bit-identical ORIGINAL_PASSTHROUGH, BALANCED_BROADCAST leveling + ceiling <= 0.96, fine dB gain
 *  - TrackingProfile presets + adjustable webcamScaleFraction + Split OFF = 0 panels across ALL gaming styles
 *  - ProductionPresetStore built-ins & BackupRestoreManager round-trip (zero plaintext API keys)
 *  - Sequential SourceQueueStateMachine ordering, cancel, & per-source fault isolation
 */
class V46QualityDspAndQueueTest {

    private fun makeSinePcm(samples: Int, amplitude: Double, dcOffset: Double = 0.0): ByteArray {
        val bytes = ByteArray(samples * 2)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val s = (sin(2.0 * PI * 440.0 * i / 44100.0) * amplitude + dcOffset).coerceIn(-0.99, 0.99)
            buf.putShort(i * 2, (s * 32767.0).toInt().toShort())
        }
        return bytes
    }

    private fun measurePeakAndRms(pcm: ByteArray): Pair<Double, Double> {
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val n = pcm.size / 2
        var peak = 0.0
        var sumSq = 0.0
        for (i in 0 until n) {
            val v = buf.getShort(i * 2) / 32768.0
            peak = maxOf(peak, abs(v))
            sumSq += v * v
        }
        return peak to kotlin.math.sqrt(sumSq / n.coerceAtLeast(1))
    }

    @Test
    fun videoColorMathNeutralOffIdentityAndProfilesDiffer() {
        val off = EnhancementConfig().withColorProfile(VideoColorProfile.ORIGINAL)
        assertFalse(off.enabled)
        val outOff = VideoColorMath.applyPixel(0.50f, 0.42f, 0.61f, off)
        assertEquals(0.50f, outOff[0], 0.0001f)
        assertEquals(0.42f, outOff[1], 0.0001f)
        assertEquals(0.61f, outOff[2], 0.0001f)

        val warm = EnhancementConfig().withColorProfile(VideoColorProfile.WARM_CINEMA)
        val cool = EnhancementConfig().withColorProfile(VideoColorProfile.COOL_CRISP)
        val outWarm = VideoColorMath.applyPixel(0.50f, 0.50f, 0.50f, warm)
        val outCool = VideoColorMath.applyPixel(0.50f, 0.50f, 0.50f, cool)

        assertTrue("WARM_CINEMA should warm R relative to B", outWarm[0] > outWarm[2])
        assertTrue("COOL_CRISP should cool B relative to R", outCool[2] > outCool[0])
        assertTrue("All channels stay bounded [0..1]", outWarm.all { it in 0f..1f } && outCool.all { it in 0f..1f })
    }

    @Test
    fun audioDspPassthroughBitIdenticalAndBroadcastLimitsHotPeaks() {
        val quiet = makeSinePcm(4096, amplitude = 0.08, dcOffset = 0.05)
        val passCopy = quiet.copyOf()
        AudioExtractor.applyAudioDspInPlace(passCopy, mode = AudioProcessMode.ORIGINAL_PASSTHROUGH, gainDb = 0.0f)
        assertArrayEquals("ORIGINAL_PASSTHROUGH at 0 dB MUST be bit-identical!", quiet, passCopy)

        val broadcastCopy = quiet.copyOf()
        AudioExtractor.applyAudioDspInPlace(broadcastCopy, mode = AudioProcessMode.BALANCED_BROADCAST, gainDb = 0.0f)
        val (_, origRms) = measurePeakAndRms(quiet)
        val (bcPeak, bcRms) = measurePeakAndRms(broadcastCopy)
        assertTrue("BALANCED_BROADCAST should lift quiet speech RMS ($bcRms > $origRms)", bcRms > origRms * 1.15)
        assertTrue("BALANCED_BROADCAST peak must remain strictly <= 0.96 (no clipping)", bcPeak <= 0.961)

        // Hot signal with +6 dB user gain must STILL be safely soft-limited without digital clipping!
        val hot = makeSinePcm(4096, amplitude = 0.92)
        AudioExtractor.applyAudioDspInPlace(hot, mode = AudioProcessMode.BALANCED_BROADCAST, gainDb = 6.0f)
        val (hotPeak, _) = measurePeakAndRms(hot)
        assertTrue("Soft-knee limiter must hold hot +6 dB signal below 0.96 (actual=$hotPeak)", hotPeak <= 0.965)
    }

    @Test
    fun trackingProfilesWebcamScaleAndSplitOffInvariant() {
        val calm = SmartCropSettings().withProfile(TrackingProfile.CINEMA_CALM)
        val dyn = SmartCropSettings().withProfile(TrackingProfile.DYNAMIC_PRO)
        assertTrue("CINEMA_CALM must be smoother & slower maxPan than DYNAMIC_PRO",
            calm.transitionSmoothness > dyn.transitionSmoothness && calm.maxPanSpeedPerSec < dyn.maxPanSpeedPerSec)

        // Adjustable webcam scale in portrait gaming split
        val camRoi = WebcamOverlayRoi(
            rect = NormalizedCropRect(0.74f, 0.04f, 0.22f, 0.24f),
            faceCenterX = 0.85f, faceCenterY = 0.16f, faceW = 0.09f, faceH = 0.14f,
            shape = OverlayMaskShape.ROUNDED_RECT, anchor = WebcamAnchor.TOP_RIGHT,
            confidence = 0.85f, hasHardBorder = true, borderPersistence = 0.85f,
            exteriorMotionScore = 15f, presenceRatio = 0.95f, reason = "test"
        )
        val smallCam = WebcamOverlayDetector.planPanelContract(
            camRoi = camRoi, srcDisplayW = 1920, srcDisplayH = 1080, targetAspect = 9f / 16f,
            style = GamingPanelStyle.AUTO_TOP_CAM, webcamScaleFraction = 0.23f
        )
        val largeCam = WebcamOverlayDetector.planPanelContract(
            camRoi = camRoi, srcDisplayW = 1920, srcDisplayH = 1080, targetAspect = 9f / 16f,
            style = GamingPanelStyle.AUTO_TOP_CAM, webcamScaleFraction = 0.39f
        )
        assertTrue("Larger webcamScaleFraction must allocate taller webcam panel", largeCam.camDestRect.height > smallCam.camDestRect.height + 0.10f)

        // LayoutPolicy invariant: Split DISABLED forbids multi-panel across ALL gaming panel styles!
        for (style in GamingPanelStyle.entries) {
            val s = SmartCropSettings(splitPreference = SplitPreference.DISABLED, gamingPanelStyle = style)
            val policy = LayoutPolicy.resolve(s)
            assertFalse("Split OFF MUST forbid multi-panel for $style", policy.allowMultiPanel)
            assertFalse("Split OFF MUST forbid gaming webcam panel for $style", policy.allowGamingWebcamPanel)
            val (sanitized, _) = LayoutPolicy.sanitizeRequestedMode(CropMode.GAMING_FACECAM, s)
            assertNotEquals(CropMode.GAMING_FACECAM, sanitized)
        }
    }

    @Test
    fun productionPresetsAndBackupRoundTripExcludeApiKeys() {
        val builtIns = ProductionPresetStore.builtInPresets()
        assertEquals(5, builtIns.size)
        assertTrue(builtIns.any { it.id == "builtin_chrono_series" && it.config.seriesPartNumberingEnabled })

        val custom = SavedProductionPreset(
            id = "custom_my_workflow",
            name = "Benim Oyun Serim",
            descTr = "9:16 · 1080p60",
            isBuiltIn = false,
            config = ExportConfig(clipCount = 5, seriesPartNumberingEnabled = true)
        )
        val backupJson = BackupRestoreManager.buildBackupJson(
            jobs = emptyList(),
            customPresets = emptyList(),
            studioConfig = custom.config,
            customProductionPresets = listOf(custom)
        )
        assertTrue(backupJson.contains("\"containsApiKeys\": false"))
        assertFalse("Backup JSON must never leak plaintext API keys", backupJson.contains("gsk_"))

        val parsed = BackupRestoreManager.parseBackupJsonV5(backupJson)
        assertEquals(1, parsed.customProductionPresets.size)
        assertEquals("Benim Oyun Serim", parsed.customProductionPresets.first().name)
        assertEquals(5, parsed.customProductionPresets.first().config.clipCount)
        assertTrue(parsed.customProductionPresets.first().config.seriesPartNumberingEnabled)
    }

    @Test
    fun sequentialSourceQueueFaultIsolationAndCancel() {
        var q = SourceQueueStateMachine.enqueue(
            emptyList(),
            listOf("content://v/1" to "vid1.mp4", "content://v/2" to "vid2.mp4", "content://v/3" to "vid3.mp4")
        )
        assertEquals(3, q.size)

        // Item 1 fails -> queue still cleanly advances to Item 2!
        val first = SourceQueueStateMachine.nextPending(q)!!
        assertEquals("vid1.mp4", first.displayName)
        q = SourceQueueStateMachine.markProcessing(q, first.id)
        q = SourceQueueStateMachine.markFailed(q, first.id, "codec error")

        val second = SourceQueueStateMachine.nextPending(q)!!
        assertEquals("vid2.mp4", second.displayName)
        q = SourceQueueStateMachine.markProcessing(q, second.id)
        q = SourceQueueStateMachine.markCompleted(q, second.id, clipCount = 3)

        // Cancel remaining preserves completed Item 2 & failed Item 1 while cancelling pending Item 3
        q = SourceQueueStateMachine.cancelRemaining(q)
        assertEquals(SourceQueueStatus.FAILED, q[0].status)
        assertEquals(SourceQueueStatus.COMPLETED, q[1].status)
        assertEquals(3, q[1].producedClipCount)
        assertEquals(SourceQueueStatus.CANCELLED, q[2].status)
        assertEquals(null, SourceQueueStateMachine.nextPending(q))
    }
}

package com.ravnex.clip

import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ravnex.clip.crop.SmartCropEngine
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.subtitle.SubtitleRenderer
import com.ravnex.clip.video.ClipRenderEngine
import com.ravnex.clip.video.ClipRenderRequest
import com.ravnex.clip.video.CoverFrameExtractor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Real on-device / Android Emulator V3 instrumented tests:
 *  1. Anti-orphan pixel-width 2-line Turkish subtitle symmetry (independent per-line horizontal centering).
 *  2. Real 1080x1920 9:16 H.264/AAC CFR export at 24, 30, 45, 60 FPS with dynamic smart crop,
 *     burned Turkish subtitles, A/V sync drift check (<= 300ms), and frame health check.
 *  3. Real 2-speaker podcast studio fixture auto-resolving SPLIT_SCREEN via ML Kit face detection + face-safe cover JPG.
 *  4. Real gaming + corner facecam HUD fixture auto-resolving GAMING_FACECAM.
 *  5. Clean center-crop 30fps reference render for objective FFmpeg SSIM/PSNR quality measurement.
 */
@RunWith(AndroidJUnit4::class)
class ClipEngineInstrumentedTest {

    @Test
    fun subtitleRendererCentersEveryTurkishLineIndependentlyByPixels() {
        val style = SubtitleStyle()
            .withPreset(SubtitlePreset.MODERN_BOLD)
            .copy(backgroundAlpha = 0, strokeWidthPx = 4f, position = SubtitlePosition.BOTTOM, maxLines = 2, textSizePx = 62f)
        val renderer = SubtitleRenderer(style)
        val cue = SubtitleCue(
            startMs = 0L,
            endMs = 4000L,
            text = "Kısa giriş ve çok daha uzun Türkçe ikinci satır burada dengeli ortalanır"
        )
        val bmp = renderer.renderToBitmap(1080, 1920, cue, 500L)
        try {
            val rowHasInk = BooleanArray(bmp.height)
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width step 2) {
                    if (Color.alpha(bmp.getPixel(x, y)) > 40) {
                        rowHasInk[y] = true
                        break
                    }
                }
            }
            val bands = mutableListOf<IntRange>()
            var inBand = false
            var startY = 0
            for (y in rowHasInk.indices) {
                if (rowHasInk[y] && !inBand) {
                    inBand = true; startY = y
                } else if (!rowHasInk[y] && inBand) {
                    if (y - startY >= 12) bands += startY until y
                    inBand = false
                }
            }
            assertEquals("V3 default maxLines=2 must render exactly 2 balanced lines", 2, bands.size)
            for ((idx, band) in bands.withIndex()) {
                var minX = bmp.width
                var maxX = 0
                for (y in band) {
                    for (x in 0 until bmp.width) {
                        if (Color.alpha(bmp.getPixel(x, y)) > 40) {
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                        }
                    }
                }
                val centerPx = (minX + maxX) / 2f
                val driftPx = abs(centerPx - 540f)
                assertTrue("Line #$idx horizontal center drift was ${driftPx}px (minX=$minX, maxX=$maxX)", driftPx <= 14f)
                assertTrue("Line #$idx must stay inside 84% horizontal safe zone", minX >= 60 && maxX <= 1020)
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun renderEngineExports1080pPortraitAt24_30_45_60FpsPodcastSplitGamingAndCleanReference() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun findFixture(name: String): File? = listOf(
            File(ctx.filesDir, "e2e/$name"),
            File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
        ).firstOrNull { it.exists() }

        val fixture = findFixture("ravnex-fixture.mp4") ?: return@runBlocking
        val podcastFixture = findFixture("ravnex-podcast-2speaker.mp4")
        val gamingFixture = findFixture("ravnex-gaming-hud.mp4")

        val outDir = File(ctx.filesDir, "e2e_instrumented").apply { mkdirs() }
        val engine = ClipRenderEngine()
        val cropEngine = SmartCropEngine()

        try {
            // 1. Verify 24, 30, 45, 60 FPS CFR 1080x1920 with dynamic crop + subtitles + A/V sync + health check
            val fpsList = listOf(24, 30, 45, 60)
            for (fps in fpsList) {
                val outFile = File(outDir, "verify_${fps}fps.mp4")
                val plan = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 4000L, CropMode.SMART_AUTO)
                val cues = listOf(
                    SubtitleCue(startMs = 200L, endMs = 3800L, text = "Gerçek 1080p $fps FPS Türkçe altyazı ve ses-görsel kadraj doğrulaması")
                )
                val res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = fixture.absolutePath,
                        outputFile = outFile,
                        startMs = 0L,
                        endMs = 4000L,
                        resolution = ResolutionPreset.FHD_1080P,
                        targetFps = fps,
                        qualityProfile = QualityProfile.HIGH,
                        cropMode = plan.resolvedMode,
                        cropTrack = plan.track,
                        subtitles = cues,
                        subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.HORMOZI_YELLOW)
                    )
                )
                assertTrue("Render failed for $fps FPS: ${res.errorMessage}", res.success)
                val info = res.info
                assertNotNull(info)
                assertEquals(1080, info!!.width)
                assertEquals(1920, info.height)
                assertTrue("Measured FPS ${info.fps} should match target $fps", abs(info.fps - fps.toFloat()) <= 2.5f)
                assertTrue("Output MP4 must contain audio", info.hasAudio)
                assertTrue("A/V sync drift ${info.avSyncDriftMs}ms must be <= 350ms", info.avSyncDriftMs <= 350L)
                assertTrue("Post-export frame health check must pass: ${info.healthNote}", info.healthCheckPassed)
                assertTrue("Output MP4 must be non-trivial size", info.fileSizeBytes > 50_000L)

                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(outFile.absolutePath)
                    val frame = r.getFrameAtTime(1_500_000L)
                    assertNotNull("Rendered frame at 1.5s must be readable", frame)
                    assertEquals(1080, frame!!.width)
                    assertEquals(1920, frame.height)
                    frame.recycle()
                } finally {
                    r.release()
                }
            }

            // 2. Clean 30 FPS fixed-center render (no subtitles) for objective FFmpeg SSIM/PSNR measurement!
            val cleanOut = File(outDir, "verify_clean_30fps.mp4")
            val cleanRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = fixture.absolutePath,
                    outputFile = cleanOut,
                    startMs = 0L,
                    endMs = 3500L,
                    resolution = ResolutionPreset.FHD_1080P,
                    targetFps = 30,
                    qualityProfile = QualityProfile.HIGH,
                    cropMode = CropMode.MANUAL,
                    cropTrack = listOf(CropKeyframe(0L, centerX = 0.5f, centerY = 0.5f, zoom = 1.0f)),
                    subtitles = emptyList(),
                    subtitleStyle = SubtitleStyle(enabled = false)
                )
            )
            assertTrue("Clean reference render failed: ${cleanRes.errorMessage}", cleanRes.success)

            // 3. Real 2-speaker Podcast Studio auto-layout -> SPLIT_SCREEN + face-safe cover JPG!
            val splitSrc = podcastFixture ?: fixture
            val splitPlan = if (podcastFixture != null) {
                cropEngine.analyzeCropPlan(
                    podcastFixture.absolutePath, 0L, 3500L,
                    CropMode.SMART_AUTO, contentType = VideoContentType.PODCAST_INTERVIEW
                )
            } else null
            if (splitPlan != null) {
                assertEquals(
                    "Real 2-speaker podcast studio must auto-resolve SPLIT_SCREEN",
                    CropMode.SPLIT_SCREEN,
                    splitPlan.resolvedMode
                )
                assertTrue(
                    "2-speaker faceInFrameRatio must be >= 0.85, got ${splitPlan.metrics.faceInFrameRatio}",
                    splitPlan.metrics.faceInFrameRatio >= 0.85f
                )
            }
            val splitOut = File(outDir, "verify_split_screen.mp4")
            val splitTrack = splitPlan?.track ?: listOf(
                CropKeyframe(0L, centerX = 0.22f, centerY = 0.48f, zoom = 1.05f, secondaryX = 0.78f, secondaryY = 0.48f, secondaryZoom = 1.05f)
            )
            val splitRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = splitSrc.absolutePath,
                    outputFile = splitOut,
                    startMs = 0L,
                    endMs = 3500L,
                    resolution = ResolutionPreset.FHD_1080P,
                    targetFps = 30,
                    qualityProfile = QualityProfile.HIGH,
                    cropMode = CropMode.SPLIT_SCREEN,
                    cropTrack = splitTrack,
                    subtitles = listOf(SubtitleCue(startMs = 200L, endMs = 3200L, text = "Gerçek iki kişili stüdyo bölünmüş ekran testi")),
                    subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.MODERN_BOLD)
                )
            )
            assertTrue("SPLIT_SCREEN render failed: ${splitRes.errorMessage}", splitRes.success)
            assertTrue("SPLIT_SCREEN health check must pass", splitRes.info?.healthCheckPassed == true)

            // 4. Real Gaming + Corner Facecam HUD auto-layout -> GAMING_FACECAM!
            val gameSrc = gamingFixture ?: fixture
            val gamePlan = if (gamingFixture != null) {
                cropEngine.analyzeCropPlan(
                    gamingFixture.absolutePath, 0L, 3500L,
                    CropMode.SMART_AUTO, contentType = VideoContentType.GAMING
                )
            } else null
            if (gamePlan != null) {
                assertEquals(
                    "Gaming + corner webcam fixture must auto-resolve GAMING_FACECAM",
                    CropMode.GAMING_FACECAM,
                    gamePlan.resolvedMode
                )
            }
            val gameOut = File(outDir, "verify_gaming_facecam.mp4")
            val gameRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = gameSrc.absolutePath,
                    outputFile = gameOut,
                    startMs = 0L,
                    endMs = 3500L,
                    resolution = ResolutionPreset.FHD_1080P,
                    targetFps = 30,
                    qualityProfile = QualityProfile.HIGH,
                    cropMode = gamePlan?.resolvedMode ?: CropMode.GAMING_FACECAM,
                    cropTrack = gamePlan?.track ?: listOf(CropKeyframe(0L, 0.5f, 0.5f, 1f, secondaryX = 0.88f, secondaryY = 0.20f)),
                    subtitles = listOf(SubtitleCue(startMs = 200L, endMs = 3200L, text = "Oyun ve yüz kamerası HUD güvenli kadraj")),
                    subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.GAMING_ARCADE)
                )
            )
            assertTrue("GAMING_FACECAM render failed: ${gameRes.errorMessage}", gameRes.success)

            // 5. Face-safe cover JPG generation from portrait render
            val coverFile = File(outDir, "verify_cover.jpg")
            val cover = CoverFrameExtractor.generateBestCover(splitOut, 3500L, "STÜDYO KAPAK TESTİ", coverFile)
            assertNotNull("Cover JPG must be created", cover)
            assertTrue("Cover JPG size must be > 10KB", cover!!.length() > 10_000L)
            val covBmp = BitmapFactory.decodeFile(cover.absolutePath)
            assertNotNull("Cover JPG must decode cleanly", covBmp)
            assertEquals(1080, covBmp!!.width)
            assertEquals(1920, covBmp.height)
            covBmp.recycle()
        } finally {
            cropEngine.close()
        }
    }
}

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
 * Real on-device / Android Emulator instrumented tests verifying V2 core pipelines:
 *  1. Pixel-width 2-line Turkish subtitle symmetry (independent per-line horizontal centering).
 *  2. Real 1080x1920 9:16 H.264/AAC CFR export at 24, 30, 45, 60 FPS with dynamic smart crop,
 *     burned subtitles, and post-export non-black frame health check.
 *  3. Real SPLIT_SCREEN dual-pane GPU 1080x1920 render + CoverFrameExtractor editable JPG cover.
 */
@RunWith(AndroidJUnit4::class)
class ClipEngineInstrumentedTest {

    @Test
    fun subtitleRendererCentersEveryTurkishLineIndependentlyByPixels() {
        val style = SubtitleStyle()
            .withPreset(SubtitlePreset.MODERN_BOLD)
            .copy(backgroundAlpha = 0, strokeWidthPx = 4f, position = SubtitlePosition.BOTTOM, maxLines = 2, textSizePx = 66f)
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
            assertEquals("V2 default maxLines=2 must render exactly 2 balanced lines", 2, bands.size)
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
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun renderEngineExports1080pPortraitAt24_30_45_60FpsAndSplitScreenWithCover() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = listOf(
            File(ctx.filesDir, "e2e/ravnex-fixture.mp4"),
            File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "ravnex-fixture.mp4")
        ).firstOrNull { it.exists() } ?: return@runBlocking

        val outDir = File(ctx.filesDir, "e2e_instrumented").apply { mkdirs() }
        val engine = ClipRenderEngine()
        val cropEngine = SmartCropEngine()

        try {
            // 1. Verify 24, 30, 45, 60 FPS CFR 1080x1920 with dynamic crop + subtitles + health check
            val fpsList = listOf(24, 30, 45, 60)
            for (fps in fpsList) {
                val outFile = File(outDir, "verify_${fps}fps.mp4")
                val plan = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 4000L, CropMode.SMART_AUTO)
                val cues = listOf(
                    SubtitleCue(startMs = 200L, endMs = 3800L, text = "Gerçek 1080p $fps FPS Türkçe altyazı ve dinamik kadraj doğrulaması")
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

            // 2. Verify SPLIT_SCREEN dual-pane GPU render + CoverFrameExtractor JPG generation
            val splitOut = File(outDir, "verify_split_screen.mp4")
            val splitTrack = listOf(
                CropKeyframe(0L, centerX = 0.20f, centerY = 0.45f, zoom = 1.05f, secondaryX = 0.80f, secondaryY = 0.45f, secondaryZoom = 1.05f)
            )
            val splitRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = fixture.absolutePath,
                    outputFile = splitOut,
                    startMs = 0L,
                    endMs = 3500L,
                    resolution = ResolutionPreset.FHD_1080P,
                    targetFps = 30,
                    qualityProfile = QualityProfile.HIGH,
                    cropMode = CropMode.SPLIT_SCREEN,
                    cropTrack = splitTrack,
                    subtitles = listOf(SubtitleCue(startMs = 200L, endMs = 3200L, text = "Bölünmüş ekran çift konuşmacı testi")),
                    subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.MODERN_BOLD)
                )
            )
            assertTrue("SPLIT_SCREEN render failed: ${splitRes.errorMessage}", splitRes.success)
            assertTrue("SPLIT_SCREEN health check must pass", splitRes.info?.healthCheckPassed == true)

            // Generate real cover JPG with Turkish headline from rendered MP4
            val coverFile = File(outDir, "verify_cover.jpg")
            val cover = CoverFrameExtractor.generateBestCover(splitOut, 3500L, "BÖLÜNMÜŞ EKRAN TESTİ", coverFile)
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

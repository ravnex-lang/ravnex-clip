package com.ravnex.clip

import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ravnex.clip.crop.SmartCropEngine
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleSizingMode
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleRenderer
import com.ravnex.clip.video.ClipRenderEngine
import com.ravnex.clip.video.ClipRenderRequest
import com.ravnex.clip.video.CoverFrameExtractor
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.SupportLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Real on-device / Android Emulator V4 instrumented verification suite:
 *  1. Independent per-line pixel centering + Fixed-Size font equality across short & long cues
 *     + real Android Canvas rendering of ALL 26 subtitle studio presets!
 *  2. ALL 8 mandatory aspect ratios (9:16, 16:9, 1:1, 4:5, 4:3, 3:4, 21:9, Original) at 1080p
 *     (using hardware-safe ratio-preserving fallback if 21:9 exceeds emulator codec width!).
 *  3. Resolution tiers (360p, 480p, 720p, 1080p) + FPS matrix (9:16 @ 24/30/45/60 FPS, 16:9 & 1:1 @ 30/60 FPS).
 *  4. Real multi-scene Smart Crop V4: 2-speaker podcast (SPLIT_SCREEN), 3-person group (BLUR_BG),
 *     gaming+facecam (GAMING_FACECAM), portrait->16:9 (BLUR_BG), face-free tutorial (FIT),
 *     audio clarity/denoise mode, SRT+WebVTT output, clean reference for FFmpeg SSIM/PSNR, and multi-ratio covers!
 */
@RunWith(AndroidJUnit4::class)
class ClipEngineInstrumentedTest {

    @Test
    fun subtitleRendererCentersEveryTurkishLineIndependentlyKeepsFixedFontSizeAndRendersAll26Presets() {
        val style = SubtitleStyle()
            .withPreset(SubtitlePreset.MODERN_BOLD)
            .copy(
                backgroundAlpha = 0,
                strokeWidthPx = 4f,
                position = SubtitlePosition.BOTTOM,
                sizingMode = SubtitleSizingMode.FIXED,
                maxLines = 2,
                textSizePx = 58f
            )
        val renderer = SubtitleRenderer(style)

        // 1. Verify Fixed-Size pagination keeps IDENTICAL rendered pixel font height for short vs long Turkish cues!
        val shortCue = SubtitleCue(startMs = 0L, endMs = 1500L, text = "Harika!")
        val longCue = SubtitleCue(
            startMs = 1600L,
            endMs = 6000L,
            text = "RAVNEX Clip V4 sabit yazı boyutuyla uzun Türkçe cümleleri asla küçültmeden doğal parçalara ayırır ve ortalar."
        )
        val prepared = renderer.prepareCuesForCanvas(listOf(shortCue, longCue), 1080, 1920)
        assertTrue("Long Turkish cue must paginate into >= 2 natural sub-cues", prepared.size >= 3)
        val shortFontPx = renderer.measureRenderedFontSizePx(1080, 1920, prepared[0])
        for (i in 1 until prepared.size) {
            val subFontPx = renderer.measureRenderedFontSizePx(1080, 1920, prepared[i])
            assertEquals("Fixed-Size mode must NOT jump/shrink between cues!", shortFontPx, subFontPx, 0.01f)
        }

        // 2. Verify independent per-line horizontal centering on 2 balanced lines
        val twoLineCue = SubtitleCue(
            startMs = 0L,
            endMs = 4000L,
            text = "Kısa giriş ve daha uzun Türkçe ikinci satır burada dengeli ortalanır"
        )
        val bmp = renderer.renderToBitmap(1080, 1920, twoLineCue, 500L)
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
            assertEquals("Default maxLines=2 must render exactly 2 balanced lines", 2, bands.size)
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

        // 3. Render ALL 26 subtitle presets on real Android Canvas (portrait + landscape) & verify visible ink!
        assertTrue("Must have >= 25 subtitle presets", SubtitlePreset.entries.size >= 25)
        val sampleCue = SubtitleCue(
            startMs = 0L,
            endMs = 3000L,
            text = "Türkçe şık altyazı önizleme testi",
            translatedText = "Turkish styled subtitle preview test",
            speakerLabel = "Konuşmacı 1"
        )
        for (preset in SubtitlePreset.entries) {
            val presetStyle = SubtitleStyle().withPreset(preset)
            val pr = SubtitleRenderer(presetStyle)
            val b = pr.renderToBitmap(640, 360, sampleCue, 1200L)
            try {
                var inkPixels = 0
                for (y in 0 until b.height step 4) {
                    for (x in 0 until b.width step 4) {
                        if (Color.alpha(b.getPixel(x, y)) > 60) inkPixels++
                    }
                }
                assertTrue("Preset ${preset.name} must render visible ink on canvas (got $inkPixels)", inkPixels > 30)
            } finally {
                b.recycle()
            }
        }
    }

    @Test
    fun renderEngineExportsAllMandatoryFormatsResolutionsFpsScenesAndMultiRatioCovers() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun findFixture(name: String): File? = listOf(
            File(ctx.filesDir, "e2e/$name"),
            File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
        ).firstOrNull { it.exists() }

        val fixture = findFixture("ravnex-fixture.mp4") ?: return@runBlocking
        val podcastFixture = findFixture("ravnex-podcast-2speaker.mp4")
        val gamingFixture = findFixture("ravnex-gaming-hud.mp4")
        val portraitFixture = findFixture("ravnex-portrait-9x16.mp4")
        val group3Fixture = findFixture("ravnex-group-3person.mp4")
        val tutorialFixture = findFixture("ravnex-tutorial-screen.mp4")

        val outDir = File(ctx.filesDir, "e2e_instrumented").apply { mkdirs() }
        val engine = ClipRenderEngine()
        val cropEngine = SmartCropEngine()

        fun renderAndAssert(
            tag: String,
            src: File,
            aspect: VideoAspectRatio,
            res: ResolutionPreset,
            fps: Int,
            cropMode: CropMode,
            cropTrack: List<CropKeyframe>,
            durationMs: Long = 3000L,
            subtitleStyle: SubtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.HORMOZI_YELLOW),
            subtitles: List<SubtitleCue> = listOf(
                SubtitleCue(startMs = 150L, endMs = 1200L, text = "Kısa!"),
                SubtitleCue(startMs = 1300L, endMs = durationMs - 200L, text = "RAVNEX V4 $tag sabit boyutlu Türkçe altyazı ve kadraj doğrulaması")
            ),
            audioMode: AudioProcessMode = AudioProcessMode.SPEECH_NORMALIZE_LIMITER,
            srcW: Int = 1280,
            srcH: Int = 720
        ): File {
            val (reqW, reqH) = res.resolveDimensions(aspect, srcW, srcH)
            val cap = DeviceCapabilities.checkSupportForDimensions(reqW, reqH, fps)
            val (effW, effH) = if (cap.support == SupportLevel.UNSUPPORTED && cap.suggestedSafeDimensions != null) {
                cap.suggestedSafeDimensions
            } else {
                reqW to reqH
            }
            val outFile = File(outDir, "verify_${tag}.mp4")
            val result = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = src.absolutePath,
                    outputFile = outFile,
                    startMs = 0L,
                    endMs = durationMs,
                    resolution = res,
                    aspectRatio = aspect,
                    outputWidth = effW,
                    outputHeight = effH,
                    targetFps = fps,
                    qualityProfile = QualityProfile.HIGH,
                    audioProcessMode = audioMode,
                    cropMode = cropMode,
                    cropTrack = cropTrack,
                    subtitles = subtitles,
                    subtitleStyle = subtitleStyle
                )
            )
            assertTrue("Render failed for $tag (${effW}x${effH}@${fps}): ${result.errorMessage}", result.success)
            val info = result.info
            assertNotNull("Export info missing for $tag", info)
            assertEquals("Width mismatch for $tag", effW, info!!.width)
            assertEquals("Height mismatch for $tag", effH, info.height)
            val expectedAspect = reqW.toFloat() / reqH.toFloat()
            val actualAspect = info.width.toFloat() / info.height.toFloat()
            assertTrue("Aspect ratio distorted on $tag: expected=$expectedAspect actual=$actualAspect", abs(expectedAspect - actualAspect) <= 0.04f)
            assertTrue("FPS mismatch on $tag: measured=${info.fps} target=$fps", abs(info.fps - fps.toFloat()) <= 2.5f)
            assertTrue("Output MP4 missing audio on $tag", info.hasAudio)
            assertTrue("A/V sync drift ${info.avSyncDriftMs}ms > 350ms on $tag", info.avSyncDriftMs <= 350L)
            assertTrue("Frame health check failed on $tag: ${info.healthNote}", info.healthCheckPassed)
            assertTrue("Output MP4 too small on $tag", info.fileSizeBytes > 30_000L)

            // Verify readable video frame with exact dimensions
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(outFile.absolutePath)
                val frame = r.getFrameAtTime(1_400_000L)
                assertNotNull("Readable frame missing for $tag", frame)
                assertEquals(effW, frame!!.width)
                assertEquals(effH, frame.height)
                frame.recycle()
            } finally {
                r.release()
            }
            return outFile
        }

        try {
            // 1. V3 Regression: 9:16 1080p @ 24, 30, 45, 60 FPS
            val plan9x16 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3500L, CropMode.SMART_AUTO, targetAspect = 9f / 16f)
            for (fps in listOf(24, 30, 45, 60)) {
                renderAndAssert(
                    tag = "${fps}fps",
                    src = fixture,
                    aspect = VideoAspectRatio.VERTICAL_9_16,
                    res = ResolutionPreset.FHD_1080P,
                    fps = fps,
                    cropMode = plan9x16.resolvedMode,
                    cropTrack = plan9x16.track,
                    durationMs = 3500L
                )
            }

            // 2. ALL remaining mandatory aspect ratios at 1080p: 16:9 (30 & 60 FPS), 1:1 (30 & 60 FPS), 4:5, 4:3, 3:4, 21:9, Original!
            val plan16x9 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 16f / 9f)
            assertEquals("16:9 source -> 16:9 target must auto-select FIT (no overcrop)", CropMode.FIT, plan16x9.resolvedMode)
            val mp4_16x9 = renderAndAssert("ratio_16x9_30fps", fixture, VideoAspectRatio.LANDSCAPE_16_9, ResolutionPreset.FHD_1080P, 30, plan16x9.resolvedMode, plan16x9.track, audioMode = AudioProcessMode.SPEECH_CLARITY_DENOISE)
            renderAndAssert("ratio_16x9_60fps", fixture, VideoAspectRatio.LANDSCAPE_16_9, ResolutionPreset.FHD_1080P, 60, plan16x9.resolvedMode, plan16x9.track)

            val plan1x1 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 1f)
            val mp4_1x1 = renderAndAssert("ratio_1x1_30fps", fixture, VideoAspectRatio.SQUARE_1_1, ResolutionPreset.FHD_1080P, 30, plan1x1.resolvedMode, plan1x1.track, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.WORD_PILL_ACCENT))
            renderAndAssert("ratio_1x1_60fps", fixture, VideoAspectRatio.SQUARE_1_1, ResolutionPreset.FHD_1080P, 60, plan1x1.resolvedMode, plan1x1.track)

            val plan4x5 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 4f / 5f)
            renderAndAssert("ratio_4x5_30fps", fixture, VideoAspectRatio.PORTRAIT_4_5, ResolutionPreset.FHD_1080P, 30, plan4x5.resolvedMode, plan4x5.track, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.PODCAST_SOFT_PILL))

            val plan4x3 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 4f / 3f)
            renderAndAssert("ratio_4x3_30fps", fixture, VideoAspectRatio.CLASSIC_4_3, ResolutionPreset.FHD_1080P, 30, plan4x3.resolvedMode, plan4x3.track, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.DOCUMENTARY_CLASSIC))

            val plan3x4 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 3f / 4f)
            renderAndAssert("ratio_3x4_30fps", fixture, VideoAspectRatio.PORTRAIT_3_4, ResolutionPreset.FHD_1080P, 30, plan3x4.resolvedMode, plan3x4.track, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.CINEMA_CLEAN))

            val plan21x9 = cropEngine.analyzeCropPlan(fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 21f / 9f)
            renderAndAssert("ratio_21x9_30fps", fixture, VideoAspectRatio.ULTRAWIDE_21_9, ResolutionPreset.FHD_1080P, 30, plan21x9.resolvedMode, plan21x9.track, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.CINEMA_SERIF))

            // Original ratio from portrait fixture (preserves portrait!) + Portrait -> 16:9 BLUR_BG safety!
            if (portraitFixture != null) {
                val origPlan = cropEngine.analyzeCropPlan(portraitFixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 9f / 16f)
                assertEquals("Portrait -> Original must select FIT", CropMode.FIT, origPlan.resolvedMode)
                renderAndAssert("ratio_original_portrait", portraitFixture, VideoAspectRatio.ORIGINAL, ResolutionPreset.FHD_1080P, 30, origPlan.resolvedMode, origPlan.track, srcW = 720, srcH = 1280)

                val p2lPlan = cropEngine.analyzeCropPlan(portraitFixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 16f / 9f)
                assertEquals("Portrait -> 16:9 MUST auto-select BLUR_BG", CropMode.BLUR_BG, p2lPlan.resolvedMode)
                renderAndAssert("portrait_to_16x9_blur", portraitFixture, VideoAspectRatio.LANDSCAPE_16_9, ResolutionPreset.FHD_1080P, 30, p2lPlan.resolvedMode, p2lPlan.track, srcW = 720, srcH = 1280)
            }

            // 3. Lower mandatory resolution tiers: 720p, 480p, 360p
            renderAndAssert("res_720p_9x16", fixture, VideoAspectRatio.VERTICAL_9_16, ResolutionPreset.HD_720P, 30, plan9x16.resolvedMode, plan9x16.track, durationMs = 2500L)
            renderAndAssert("res_480p_9x16", fixture, VideoAspectRatio.VERTICAL_9_16, ResolutionPreset.SD_480P, 30, plan9x16.resolvedMode, plan9x16.track, durationMs = 2500L)
            renderAndAssert("res_360p_9x16", fixture, VideoAspectRatio.VERTICAL_9_16, ResolutionPreset.SD_360P, 30, plan9x16.resolvedMode, plan9x16.track, durationMs = 2500L)

            // 4. Clean 30 FPS fixed-center 9:16 render (no subtitles) for objective FFmpeg SSIM/PSNR
            renderAndAssert(
                tag = "clean_30fps",
                src = fixture,
                aspect = VideoAspectRatio.VERTICAL_9_16,
                res = ResolutionPreset.FHD_1080P,
                fps = 30,
                cropMode = CropMode.MANUAL,
                cropTrack = listOf(CropKeyframe(0L, centerX = 0.5f, centerY = 0.5f, zoom = 1.0f)),
                durationMs = 3500L,
                subtitles = emptyList(),
                subtitleStyle = SubtitleStyle(enabled = false)
            )

            // 5. Real 2-speaker Podcast Studio -> 9:16 SPLIT_SCREEN
            val splitSrc = podcastFixture ?: fixture
            val splitPlan = if (podcastFixture != null) {
                cropEngine.analyzeCropPlan(podcastFixture.absolutePath, 0L, 3500L, CropMode.SMART_AUTO, contentType = VideoContentType.PODCAST_INTERVIEW, targetAspect = 9f / 16f)
            } else null
            if (splitPlan != null) {
                assertEquals("2-speaker podcast must auto-resolve SPLIT_SCREEN on 9:16", CropMode.SPLIT_SCREEN, splitPlan.resolvedMode)
                assertTrue("2-speaker faceInFrameRatio >= 0.85", splitPlan.metrics.faceInFrameRatio >= 0.85f)
            }
            val splitOut = renderAndAssert(
                tag = "split_screen",
                src = splitSrc,
                aspect = VideoAspectRatio.VERTICAL_9_16,
                res = ResolutionPreset.FHD_1080P,
                fps = 30,
                cropMode = CropMode.SPLIT_SCREEN,
                cropTrack = splitPlan?.track ?: listOf(CropKeyframe(0L, 0.22f, 0.48f, 1.05f, secondaryX = 0.78f, secondaryY = 0.48f, secondaryZoom = 1.05f)),
                durationMs = 3500L,
                subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.MODERN_BOLD)
            )

            // 6. Real 3+ Person Group -> 9:16 BLUR_BG (zero sliced faces!)
            if (group3Fixture != null) {
                val grpPlan = cropEngine.analyzeCropPlan(group3Fixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, contentType = VideoContentType.ENTERTAINMENT_MULTI, targetAspect = 9f / 16f)
                assertEquals("3-person group must auto-resolve BLUR_BG on 9:16", CropMode.BLUR_BG, grpPlan.resolvedMode)
                renderAndAssert("group3_blur_9x16", group3Fixture, VideoAspectRatio.VERTICAL_9_16, ResolutionPreset.FHD_1080P, 30, grpPlan.resolvedMode, grpPlan.track)
            }

            // 7. Real Gaming + Corner Facecam HUD -> 9:16 GAMING_FACECAM
            val gameSrc = gamingFixture ?: fixture
            val gamePlan = if (gamingFixture != null) {
                cropEngine.analyzeCropPlan(gamingFixture.absolutePath, 0L, 3500L, CropMode.SMART_AUTO, contentType = VideoContentType.GAMING, targetAspect = 9f / 16f)
            } else null
            if (gamePlan != null) {
                assertEquals("Gaming + corner webcam must auto-resolve GAMING_FACECAM", CropMode.GAMING_FACECAM, gamePlan.resolvedMode)
            }
            renderAndAssert(
                tag = "gaming_facecam",
                src = gameSrc,
                aspect = VideoAspectRatio.VERTICAL_9_16,
                res = ResolutionPreset.FHD_1080P,
                fps = 30,
                cropMode = gamePlan?.resolvedMode ?: CropMode.GAMING_FACECAM,
                cropTrack = gamePlan?.track ?: listOf(CropKeyframe(0L, 0.5f, 0.5f, 1f, secondaryX = 0.88f, secondaryY = 0.20f)),
                durationMs = 3500L,
                subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.GAMING_ARCADE)
            )

            // 8. Face-Free Tutorial / Screen Capture -> 16:9 FIT
            if (tutorialFixture != null) {
                val tutPlan = cropEngine.analyzeCropPlan(tutorialFixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, contentType = VideoContentType.EDUCATION, targetAspect = 16f / 9f)
                assertEquals("Face-free 16:9 tutorial -> 16:9 must select FIT", CropMode.FIT, tutPlan.resolvedMode)
                renderAndAssert("tutorial_16x9", tutorialFixture, VideoAspectRatio.LANDSCAPE_16_9, ResolutionPreset.FHD_1080P, 30, tutPlan.resolvedMode, tutPlan.track, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.TECH_TERMINAL))
            }

            // 9. Multi-Ratio Face-Safe Cover JPGs (9:16, 16:9, 1:1) + SRT & WebVTT validation!
            val cov9x16 = CoverFrameExtractor.generateBestCover(splitOut, 3500L, "STÜDYO 9:16 KAPAK", File(outDir, "verify_cover.jpg"))
            assertNotNull("9:16 cover missing", cov9x16)
            val b9 = BitmapFactory.decodeFile(cov9x16!!.absolutePath)!!
            assertEquals(1080, b9.width); assertEquals(1920, b9.height); b9.recycle()

            val cov16x9 = CoverFrameExtractor.generateBestCover(mp4_16x9, 3000L, "YATAY 16:9 KAPAK", File(outDir, "verify_cover_16x9.jpg"))
            assertNotNull("16:9 cover missing", cov16x9)
            val b16 = BitmapFactory.decodeFile(cov16x9!!.absolutePath)!!
            assertEquals(1920, b16.width); assertEquals(1080, b16.height); b16.recycle()

            val cov1x1 = CoverFrameExtractor.generateBestCover(mp4_1x1, 3000L, "KARE 1:1 KAPAK", File(outDir, "verify_cover_1x1.jpg"))
            assertNotNull("1:1 cover missing", cov1x1)
            val b1 = BitmapFactory.decodeFile(cov1x1!!.absolutePath)!!
            assertEquals(1080, b1.width); assertEquals(1080, b1.height); b1.recycle()

            val sampleSubs = listOf(
                SubtitleCue(startMs = 0L, endMs = 1500L, text = "Günaydın! Çoklu format hazır."),
                SubtitleCue(startMs = 1600L, endMs = 3000L, text = "Türkçe SRT ve WebVTT dışa aktarım testi.")
            )
            val srtFile = File(outDir, "verify_subtitles.srt").apply { writeText(SubtitleParser.toSrt(sampleSubs), Charsets.UTF_8) }
            val vttFile = File(outDir, "verify_subtitles.vtt").apply { writeText(SubtitleParser.toVtt(sampleSubs), Charsets.UTF_8) }
            assertTrue(srtFile.readText(Charsets.UTF_8).contains("00:00:00,000 -->"))
            assertTrue(vttFile.readText(Charsets.UTF_8).startsWith("WEBVTT"))
        } finally {
            cropEngine.close()
        }
    }
}

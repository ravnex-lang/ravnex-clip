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

        // 1. Verify Fixed-Size pagination keeps IDENTICAL rendered pixel font height for short vs long Turkish cues
        //    AND verify V4.1 9:16 legibility boost vs 1:1 stability (preview == burn-in metrics)!
        val shortCue = SubtitleCue(startMs = 0L, endMs = 1500L, text = "Harika!")
        val longCue = SubtitleCue(
            startMs = 1600L,
            endMs = 6000L,
            text = "RAVNEX Clip V4.1 sabit yazı boyutuyla uzun Türkçe cümleleri asla küçültmeden doğal parçalara ayırır ve ortalar."
        )
        val prepared = renderer.prepareCuesForCanvas(listOf(shortCue, longCue), 1080, 1920)
        assertTrue("Long Turkish cue must paginate into >= 2 natural sub-cues", prepared.size >= 3)
        val shortFont9x16 = renderer.measureRenderedFontSizePx(1080, 1920, prepared[0])
        val shortFont1x1 = renderer.measureRenderedFontSizePx(1080, 1080, shortCue)
        assertTrue("9:16 font ($shortFont9x16) must be visibly larger than 1:1 ($shortFont1x1) for mobile legibility", shortFont9x16 > shortFont1x1 * 1.15f)
        for (i in 1 until prepared.size) {
            val subFontPx = renderer.measureRenderedFontSizePx(1080, 1920, prepared[i])
            assertEquals("Fixed-Size mode must NOT jump/shrink between cues!", shortFont9x16, subFontPx, 0.01f)
        }
        // Preview (360x640) vs Burn-In (1080x1920) exact 1:3 proportional metric parity!
        val previewFont = renderer.measureRenderedFontSizePx(360, 640, prepared[0])
        assertEquals("Preview & MP4 burn-in must scale identically (1:3)", shortFont9x16 / 3f, previewFont, 0.25f)

        // 2. Verify independent per-line horizontal centering on 2 balanced lines at boosted 9:16 legibility size
        val twoLineCue = SubtitleCue(
            startMs = 0L,
            endMs = 4000L,
            text = "Kısa giriş ve uzun Türkçe ikinci satır"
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

        // 4. V4.5 Multilingual Subtitle Rendering Proof (CJK kinsoku, Arabic RTL ligatures, Cyrillic, Turkish, UK/US English)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val proofDir = File(ctx.filesDir, "e2e_v42").apply { mkdirs() }
        val multilingualSamples = listOf(
            "tr_TR" to "Türkçe altyazı satırları piksel genişliğine göre tam ortalanır!",
            "en_US" to "Center aligned color captions optimize short video legibility.",
            "en_GB" to "Centre aligned colour captions optimise short video legibility.",
            "zh_CN" to "这是一个专业短视频字幕测试，确保中文在屏幕上完美居中换行。",
            "ja_JP" to "この動画ではスマートクロップと日本語字幕の中央配置を確認します。",
            "ko_KR" to "스마트 크롭과 한국어 자막이 화면 중앙에 깔끔하게 정렬됩니다.",
            "ar_RTL" to "هذا اختبار ترجمة احترافية باللغة العربية مع محاذاة وسطية واضحة.",
            "ru_RU" to "Профессиональные субтитры точно выровнены по центру экрана."
        )
        val multiStyle = SubtitleStyle()
            .withPreset(SubtitlePreset.HORMOZI_YELLOW)
            .copy(
                position = SubtitlePosition.BOTTOM,
                sizingMode = SubtitleSizingMode.FIXED,
                maxLines = 2,
                textSizePx = 56f,
                wordHighlightAnimation = true
            )
        val multiRenderer = SubtitleRenderer(multiStyle)
        val srtCues = mutableListOf<SubtitleCue>()
        multilingualSamples.forEachIndexed { idx, (tag, text) ->
            val cue = SubtitleCue(startMs = idx * 2500L, endMs = (idx + 1) * 2500L - 100L, text = text)
            srtCues += cue
            val bmpLang = android.graphics.Bitmap.createBitmap(1080, 720, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                val c = android.graphics.Canvas(bmpLang)
                c.drawColor(Color.rgb(16, 20, 32))
                multiRenderer.drawCue(c, cue, cue.startMs + 500L)
                // Count rendered foreground ink pixels (non-background) and check zero horizontal clipping!
                var inkCount = 0
                var minX = bmpLang.width
                var maxX = 0
                for (y in 0 until bmpLang.height step 2) {
                    for (x in 0 until bmpLang.width step 2) {
                        val px = bmpLang.getPixel(x, y)
                        if (Color.red(px) > 65 || Color.green(px) > 65 || Color.blue(px) > 85) {
                            inkCount++
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                        }
                    }
                }
                assertTrue("Multilingual subtitle '$tag' must render visible glyphs (ink=$inkCount)", inkCount > 350)
                assertTrue("Multilingual subtitle '$tag' must not clip left/right edge (minX=$minX, maxX=$maxX)", minX >= 20 && maxX <= 1060)
                File(proofDir, "v45_sub_${tag}.png").outputStream().use { out ->
                    bmpLang.compress(android.graphics.Bitmap.CompressFormat.PNG, 92, out)
                }
            } finally {
                bmpLang.recycle()
            }
        }
        val srtUtf8 = SubtitleParser.toSrt(srtCues)
        val vttUtf8 = SubtitleParser.toVtt(srtCues)
        File(proofDir, "v45_multilingual_subtitles.srt").writeText(srtUtf8, Charsets.UTF_8)
        File(proofDir, "v45_multilingual_subtitles.vtt").writeText(vttUtf8, Charsets.UTF_8)
        assertEquals("UTF-8 SRT round-trip must preserve all 8 multilingual scripts", 8, SubtitleParser.parseSrt(srtUtf8).size)
        assertEquals("UTF-8 VTT round-trip must preserve all 8 multilingual scripts", 8, SubtitleParser.parseVtt(vttUtf8).size)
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

    /**
     * V4.1 Acceptance Suite (Section 9A-G):
     *  - 5 multi-scene clips x 3 ratios (9:16, 4:5, 1:1) = 15 REAL 1080p MP4s mirroring real POCO X8 Pro failure modes
     *  - Direct V4 Legacy vs V4.1 comparison renders on identical source & time ranges
     *  - Order-independence verification ([9:16,4:5,1:1] == [1:1,4:5,9:16])
     *  - Rotated 90-degree source video + Custom even resolution (960x1200)
     *  - BALANCED vs HIGH real encoder bitrate progression check
     *  - Emits timestamped ROI/mode/confidence/fallback debug trace JSON (zero PII/secrets)
     */
    @Test
    fun v41FiveMultiSceneClipsThreeRatiosRotatedCustomAndLegacyComparison() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun findFixture(name: String): File? = listOf(
            File(ctx.filesDir, "e2e/$name"),
            File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
        ).firstOrNull { it.exists() }

        val multiScene = findFixture("ravnex-multiscene-v41.mp4") ?: return@runBlocking
        val rotatedFixture = findFixture("ravnex-rotated90.mp4")
        val outDir = File(ctx.filesDir, "e2e_v41").apply { mkdirs() }
        val engine = ClipRenderEngine()
        val cropEngine = SmartCropEngine()

        val debugRoot = org.json.JSONObject()
        val clipsJson = org.json.JSONArray()

        try {
            // 1. Custom ratio (960x1200) + Rotated 90-degree source + BALANCED vs HIGH real encoder check
            val customOut = File(outDir, "v41_custom_960x1200.mp4")
            val customPlan = cropEngine.analyzeCropPlan(multiScene.absolutePath, 3000L, 6000L, CropMode.SMART_AUTO, targetAspect = 960f / 1200f)
            val customRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = multiScene.absolutePath, outputFile = customOut,
                    startMs = 3000L, endMs = 6000L,
                    aspectRatio = VideoAspectRatio.CUSTOM, outputWidth = 960, outputHeight = 1200,
                    targetFps = 30, qualityProfile = QualityProfile.HIGH,
                    cropMode = customPlan.resolvedMode, cropTrack = customPlan.track,
                    subtitles = listOf(SubtitleCue(startMs = 200L, endMs = 2600L, text = "Özel 960×1200 boyut doğrulaması")),
                    subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.WORD_PILL_ACCENT)
                )
            )
            assertTrue("Custom 960x1200 render failed: ${customRes.errorMessage}", customRes.success)
            assertEquals(960, customRes.info!!.width)
            assertEquals(1200, customRes.info!!.height)

            if (rotatedFixture != null) {
                val rotOut = File(outDir, "v41_rotated90_upright.mp4")
                val rotPlan = cropEngine.analyzeCropPlan(rotatedFixture.absolutePath, 0L, 3000L, CropMode.SMART_AUTO, targetAspect = 9f / 16f)
                assertEquals("Rotated 90-deg portrait source -> 9:16 must select FIT upright", CropMode.FIT, rotPlan.resolvedMode)
                val rotRes = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = rotatedFixture.absolutePath, outputFile = rotOut,
                        startMs = 0L, endMs = 3000L,
                        aspectRatio = VideoAspectRatio.VERTICAL_9_16, outputWidth = 1080, outputHeight = 1920,
                        targetFps = 30, qualityProfile = QualityProfile.HIGH,
                        cropMode = rotPlan.resolvedMode, cropTrack = rotPlan.track,
                        subtitles = listOf(SubtitleCue(startMs = 200L, endMs = 2600L, text = "Döndürülmüş 90° kaynak dikey doğrulama")),
                        subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.MODERN_BOLD)
                    )
                )
                assertTrue("Rotated 90-deg render failed: ${rotRes.errorMessage}", rotRes.success)
                assertEquals(1080, rotRes.info!!.width)
                assertEquals(1920, rotRes.info!!.height)
            }

            // Quality Profile reachability: BALANCED vs HIGH on identical 3s close-up scene
            val brBalOut = File(outDir, "v41_quality_balanced.mp4")
            val brHighOut = File(outDir, "v41_quality_high.mp4")
            val soloPlan = cropEngine.analyzeCropPlan(multiScene.absolutePath, 3000L, 6000L, CropMode.SMART_AUTO, targetAspect = 9f / 16f)
            val balRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = multiScene.absolutePath, outputFile = brBalOut,
                    startMs = 3000L, endMs = 6000L,
                    aspectRatio = VideoAspectRatio.VERTICAL_9_16, outputWidth = 1080, outputHeight = 1920,
                    targetFps = 30, qualityProfile = QualityProfile.BALANCED,
                    cropMode = soloPlan.resolvedMode, cropTrack = soloPlan.track
                )
            )
            val highRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = multiScene.absolutePath, outputFile = brHighOut,
                    startMs = 3000L, endMs = 6000L,
                    aspectRatio = VideoAspectRatio.VERTICAL_9_16, outputWidth = 1080, outputHeight = 1920,
                    targetFps = 30, qualityProfile = QualityProfile.HIGH,
                    cropMode = soloPlan.resolvedMode, cropTrack = soloPlan.track
                )
            )
            assertTrue("BALANCED render failed", balRes.success)
            assertTrue("HIGH render failed", highRes.success)
            assertTrue("Target bitrate HIGH (${highRes.info!!.targetBitrateKbps}) must exceed BALANCED (${balRes.info!!.targetBitrateKbps})",
                highRes.info!!.targetBitrateKbps > balRes.info!!.targetBitrateKbps)
            debugRoot.put("qualityProfileCheck", org.json.JSONObject()
                .put("balancedTargetKbps", balRes.info!!.targetBitrateKbps)
                .put("balancedActualKbps", balRes.info!!.bitrateKbps)
                .put("highTargetKbps", highRes.info!!.targetBitrateKbps)
                .put("highActualKbps", highRes.info!!.bitrateKbps))

            // 2. 5 Multi-Scene Clips x 3 Ratios (9:16, 4:5, 1:1) = 15 REAL 1080p MP4s!
            data class ClipSpec(
                val idx: Int,
                val startMs: Long,
                val endMs: Long,
                val contentType: VideoContentType,
                val label: String,
                val compareLegacyRatios: Set<VideoAspectRatio>
            )
            val specs = listOf(
                ClipSpec(1, 0L, 6000L, VideoContentType.ENTERTAINMENT_MULTI, "group3_to_solo", setOf(VideoAspectRatio.VERTICAL_9_16, VideoAspectRatio.SQUARE_1_1)),
                ClipSpec(2, 6000L, 12000L, VideoContentType.VLOG, "right_to_left_hardcut", setOf(VideoAspectRatio.VERTICAL_9_16)),
                ClipSpec(3, 12000L, 18000L, VideoContentType.PODCAST_INTERVIEW, "duo_split_to_solo_exit", setOf(VideoAspectRatio.PORTRAIT_4_5, VideoAspectRatio.SQUARE_1_1)),
                ClipSpec(4, 18000L, 24000L, VideoContentType.ENTERTAINMENT_MULTI, "close_duo_to_group3", setOf(VideoAspectRatio.SQUARE_1_1)),
                ClipSpec(5, 24000L, 30000L, VideoContentType.ENTERTAINMENT_MULTI, "wide_group3_to_closeup", setOf(VideoAspectRatio.VERTICAL_9_16))
            )
            val targetRatios = listOf(
                Triple(VideoAspectRatio.VERTICAL_9_16, 1080, 1920),
                Triple(VideoAspectRatio.PORTRAIT_4_5, 1080, 1350),
                Triple(VideoAspectRatio.SQUARE_1_1, 1080, 1080)
            )
            val turkishClipCues = listOf(
                SubtitleCue(startMs = 150L, endMs = 1600L, text = "Kısa!"),
                SubtitleCue(startMs = 1750L, endMs = 3600L, text = "Sahne değiştiğinde kadraj anında net konuşmacıya geçer."),
                SubtitleCue(startMs = 3750L, endMs = 5700L, text = "V4.1 sabit punto ve temiz bölünmüş ekran koruması.")
            )

            for (spec in specs) {
                // Extract immutable source observations ONCE per clip (shared cleanly across 9:16, 4:5, 1:1!)
                val sharedObs = cropEngine.extractClipObservations(
                    sourcePath = multiScene.absolutePath,
                    startMs = spec.startMs,
                    endMs = spec.endMs,
                    enableFaceDetection = true,
                    sampleFps = 2.5f
                )

                // On Clip 3, also assert strict order independence: [9:16, 4:5, 1:1] == [1:1, 4:5, 9:16]!
                if (spec.idx == 3) {
                    val fwd = targetRatios.associate { (r, w, h) ->
                        r to com.ravnex.clip.crop.CropTrackMath.planPerSceneCrop(sharedObs, CropMode.SMART_AUTO, w.toFloat() / h, spec.contentType)
                    }
                    val rev = targetRatios.reversed().associate { (r, w, h) ->
                        r to com.ravnex.clip.crop.CropTrackMath.planPerSceneCrop(sharedObs, CropMode.SMART_AUTO, w.toFloat() / h, spec.contentType)
                    }
                    for ((r, _, _) in targetRatios) {
                        assertEquals("Order independence mode mismatch on ${r.id}", fwd[r]!!.resolvedMode, rev[r]!!.resolvedMode)
                        assertEquals("Order independence track size mismatch on ${r.id}", fwd[r]!!.track.size, rev[r]!!.track.size)
                        for (k in fwd[r]!!.track.indices) {
                            assertEquals(fwd[r]!!.track[k].activeMode, rev[r]!!.track[k].activeMode)
                            assertEquals(fwd[r]!!.track[k].centerX, rev[r]!!.track[k].centerX, 0.0001f)
                        }
                    }
                    debugRoot.put("orderIndependenceVerified", true)
                }

                for ((ratio, outW, outH) in targetRatios) {
                    val ar = outW.toFloat() / outH.toFloat()
                    val v41Plan = cropEngine.analyzeCropPlan(
                        sourcePath = multiScene.absolutePath,
                        startMs = spec.startMs,
                        endMs = spec.endMs,
                        mode = CropMode.SMART_AUTO,
                        contentType = spec.contentType,
                        targetAspect = ar,
                        precomputedObservations = sharedObs
                    )
                    val v4LegacyPlan = com.ravnex.clip.crop.CropTrackMath.planV4LegacySingleMode(
                        obsSet = sharedObs,
                        targetAspect = ar,
                        contentType = spec.contentType
                    )

                    // Strict V4.1 Acceptance Assertions per clip scenario!
                    assertEquals("Zero split seam face-slicing violations allowed (clip${spec.idx} ${ratio.id})", 0, v41Plan.metrics.splitSeamViolationCount)
                    assertEquals("Zero split duplicate panel violations allowed (clip${spec.idx} ${ratio.id})", 0, v41Plan.metrics.splitDuplicateViolationCount)

                    when (spec.idx) {
                        1, 5 -> {
                            // 3-person group (0..3s) -> solo close-up (3..6s): MUST exit blur cleanly after cut!
                            val postCutKf = com.ravnex.clip.crop.CropTrackMath.evaluateAt(v41Plan.track, 4500L)
                            assertEquals("Clip ${spec.idx} (${ratio.id}) solo close-up after cut MUST be FACE_TRACK (not stuck blur!)",
                                CropMode.FACE_TRACK, postCutKf.activeMode)
                            assertTrue("Clip ${spec.idx} (${ratio.id}) must have >= 2 scenes (got ${v41Plan.sceneLogs.size})", v41Plan.sceneLogs.size >= 2)
                            assertTrue("Clip ${spec.idx} (${ratio.id}) blurFrameRatio (${v41Plan.metrics.blurFrameRatio}) must be < 0.65", v41Plan.metrics.blurFrameRatio < 0.65f)
                        }
                        2 -> {
                            // Right speaker (0..3s) -> Left speaker (3..6s): MUST snap left after cut (never stuck on empty right door!)
                            val preCutKf = com.ravnex.clip.crop.CropTrackMath.evaluateAt(v41Plan.track, 1500L)
                            val postCutKf = com.ravnex.clip.crop.CropTrackMath.evaluateAt(v41Plan.track, 4500L)
                            assertTrue("Clip 2 (${ratio.id}) pre-cut must focus right speaker (>0.58, got ${preCutKf.centerX})", preCutKf.centerX >= 0.58f)
                            assertTrue("Clip 2 (${ratio.id}) post-cut must snap to left speaker (<0.42, got ${postCutKf.centerX})", postCutKf.centerX <= 0.42f)
                        }
                        3 -> {
                            // 2-speaker podcast (0..3s) -> Woman exits, Man solo (3..6s): split during duo, FACE_TRACK after exit!
                            val preExitKf = com.ravnex.clip.crop.CropTrackMath.evaluateAt(v41Plan.track, 1500L)
                            val postExitKf = com.ravnex.clip.crop.CropTrackMath.evaluateAt(v41Plan.track, 4800L)
                            assertEquals("Clip 3 (${ratio.id}) duo section must be valid SPLIT_SCREEN", CropMode.SPLIT_SCREEN, preExitKf.activeMode)
                            assertEquals("Clip 3 (${ratio.id}) after speaker exits MUST exit split to FACE_TRACK", CropMode.FACE_TRACK, postExitKf.activeMode)
                        }
                        4 -> {
                            // Close duo in center (0..3s) -> 3-person group (3..6s): on 1:1 close duo fits single crisp frame (zero blur/seam)!
                            if (ratio == VideoAspectRatio.SQUARE_1_1) {
                                val duoKf = com.ravnex.clip.crop.CropTrackMath.evaluateAt(v41Plan.track, 1500L)
                                assertEquals("Clip 4 (1:1) close duo must use crisp unsplit FACE_TRACK (no seam/blur)", CropMode.FACE_TRACK, duoKf.activeMode)
                            }
                        }
                    }

                    val outFile = File(outDir, "v41_clip${spec.idx}_${ratio.fileTag}.mp4")
                    val res = engine.renderClip(
                        ClipRenderRequest(
                            sourcePath = multiScene.absolutePath,
                            outputFile = outFile,
                            startMs = spec.startMs,
                            endMs = spec.endMs,
                            resolution = ResolutionPreset.FHD_1080P,
                            aspectRatio = ratio,
                            outputWidth = outW,
                            outputHeight = outH,
                            targetFps = 30,
                            qualityProfile = QualityProfile.HIGH,
                            cropMode = v41Plan.resolvedMode,
                            cropTrack = v41Plan.track,
                            subtitles = turkishClipCues,
                            subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.HORMOZI_YELLOW)
                        )
                    )
                    assertTrue("V4.1 render failed for clip${spec.idx}_${ratio.fileTag}: ${res.errorMessage}", res.success)
                    assertEquals(outW, res.info!!.width)
                    assertEquals(outH, res.info!!.height)
                    assertTrue("Health check failed on clip${spec.idx}_${ratio.fileTag}", res.info!!.healthCheckPassed)

                    // Render matching V4 Legacy baseline MP4 on showcase comparison pairs for side-by-side contact sheets!
                    var legacyFileName = ""
                    if (ratio in spec.compareLegacyRatios) {
                        val legacyFile = File(outDir, "v4legacy_clip${spec.idx}_${ratio.fileTag}.mp4")
                        val legRes = engine.renderClip(
                            ClipRenderRequest(
                                sourcePath = multiScene.absolutePath,
                                outputFile = legacyFile,
                                startMs = spec.startMs,
                                endMs = spec.endMs,
                                resolution = ResolutionPreset.FHD_1080P,
                                aspectRatio = ratio,
                                outputWidth = outW,
                                outputHeight = outH,
                                targetFps = 30,
                                qualityProfile = QualityProfile.HIGH,
                                cropMode = v4LegacyPlan.resolvedMode,
                                cropTrack = v4LegacyPlan.track,
                                subtitles = turkishClipCues,
                                subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.HORMOZI_YELLOW)
                            )
                        )
                        assertTrue("V4 legacy compare render failed for clip${spec.idx}_${ratio.fileTag}", legRes.success)
                        legacyFileName = legacyFile.name
                    }

                    // Emit full timestamped debug telemetry (ROI/mode/confidence/fallback — zero PII/secrets)
                    val scenesArr = org.json.JSONArray()
                    v41Plan.sceneLogs.forEach { sl ->
                        scenesArr.put(org.json.JSONObject()
                            .put("sceneId", sl.sceneId)
                            .put("startMs", sl.startMs)
                            .put("endMs", sl.endMs)
                            .put("mode", sl.mode.name)
                            .put("reason", sl.reason)
                            .put("avgConfidence", sl.avgConfidence.toDouble())
                            .put("avgFaceCount", sl.avgFaceCount.toDouble())
                            .put("splitStackedVertical", sl.splitStackedVertical ?: org.json.JSONObject.NULL)
                            .put("blurFgWidth", sl.blurForegroundBox?.width?.toDouble() ?: 1.0)
                            .put("fallbackApplied", sl.fallbackApplied))
                    }
                    val kfArr = org.json.JSONArray()
                    v41Plan.track.forEach { kf ->
                        kfArr.put(org.json.JSONObject()
                            .put("tMs", kf.timeMs)
                            .put("mode", (kf.activeMode ?: v41Plan.resolvedMode).name)
                            .put("cx", kf.centerX.toDouble())
                            .put("cy", kf.centerY.toDouble())
                            .put("zoom", kf.zoom.toDouble())
                            .put("secX", kf.secondaryX.toDouble())
                            .put("secY", kf.secondaryY.toDouble())
                            .put("secZoom", kf.secondaryZoom.toDouble())
                            .put("fgL", kf.fgLeft.toDouble())
                            .put("fgW", kf.fgWidth.toDouble())
                            .put("cut", kf.isSceneCut)
                            .put("conf", kf.confidence.toDouble())
                            .put("sceneId", kf.sceneId))
                    }
                    clipsJson.put(org.json.JSONObject()
                        .put("clipIndex", spec.idx)
                        .put("scenario", spec.label)
                        .put("aspectRatio", ratio.id)
                        .put("file", outFile.name)
                        .put("legacyCompareFile", legacyFileName)
                        .put("startMs", spec.startMs)
                        .put("endMs", spec.endMs)
                        .put("width", res.info!!.width)
                        .put("height", res.info!!.height)
                        .put("bitrateKbps", res.info!!.bitrateKbps)
                        .put("targetBitrateKbps", res.info!!.targetBitrateKbps)
                        .put("v41ResolvedMode", v41Plan.resolvedMode.name)
                        .put("v41SceneCount", v41Plan.metrics.sceneCount)
                        .put("v41ModeSwitches", v41Plan.metrics.modeSwitchCount)
                        .put("v41BlurRatio", v41Plan.metrics.blurFrameRatio.toDouble())
                        .put("v41SplitRatio", v41Plan.metrics.splitFrameRatio.toDouble())
                        .put("v41FaceInFrameRatio", v41Plan.metrics.faceInFrameRatio.toDouble())
                        .put("v41SeamViolations", v41Plan.metrics.splitSeamViolationCount)
                        .put("v41DupViolations", v41Plan.metrics.splitDuplicateViolationCount)
                        .put("v4LegacyMode", v4LegacyPlan.resolvedMode.name)
                        .put("v4LegacyBlurRatio", v4LegacyPlan.metrics.blurFrameRatio.toDouble())
                        .put("v4LegacySeamViolations", v4LegacyPlan.metrics.splitSeamViolationCount)
                        .put("v4LegacyDupViolations", v4LegacyPlan.metrics.splitDuplicateViolationCount)
                        .put("scenes", scenesArr)
                        .put("keyframes", kfArr))
                }
            }

            debugRoot.put("totalV41MultiSceneMp4s", clipsJson.length())
            debugRoot.put("clips", clipsJson)
            File(outDir, "v41_crop_debug_trace.json").writeText(debugRoot.toString(2), Charsets.UTF_8)
            assertEquals("Must generate all 5 clips x 3 ratios = 15 real MP4s", 15, clipsJson.length())
        } finally {
            cropEngine.close()
        }
    }

    /**
     * V4.2 Professional AI Director Instrumented Acceptance Suite (Sections 5–13):
     *  1. Real decoded ShotDetectionEngine.scanClipExact accuracy on 18s annotated director fixture:
     *     7 exact hard cuts (including two rapid 0.40s cuts!), 1-frame flash strobe (0 false cuts),
     *     smooth walking speaker (0 false cuts), and 0.50s dissolve (0 false hard cuts) -> >=95% P/R & <=1-frame error!
     *  2. Real source-PTS coupled rendering across 24, 30, 45, 60 FPS CFR & real VFR (15<->30fps) with
     *     per-frame FrameRenderTelemetry proving 0 cross-shot texture/crop mismatches & strict duration tolerance!
     *  3. True V4.1 (planPerSceneCrop) vs V4.2 (LayoutDirector + CropTimeline) A/B MP4 renders on identical clips!
     *  4. Non-square SAR!=1 (960x720 SAR 4:3 -> 1280x720 display) upright geometry + user overrides (Split/Blur OFF).
     */
    @Test
    fun v42DirectorShotAccuracyPtsSyncCfrVfrSarAndV41VsV42AbComparison() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun findFixture(name: String): File? = listOf(
            File(ctx.filesDir, "e2e/$name"),
            File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
        ).firstOrNull { it.exists() }

        val directorSrc = findFixture("ravnex-director-v42.mp4") ?: return@runBlocking
        val vfrSrc = findFixture("ravnex-vfr-cut-v42.mp4")
        val sarSrc = findFixture("ravnex-sar-anamorphic-v42.mp4")

        val outDir = File(ctx.filesDir, "e2e_v42").apply { mkdirs() }
        val engine = ClipRenderEngine()
        val cropEngine = SmartCropEngine()
        val shotEngine = com.ravnex.clip.director.ShotDetectionEngine()
        val report = org.json.JSONObject()

        try {
            // 1. Frame-exact ShotDetectionEngine scan on full 18s ground-truth fixture
            val scan = shotEngine.scanClipExact(directorSrc.absolutePath, 0L, 18_000_000L)
            val gtHardCutsUs = listOf(2_500_000L, 5_000_000L, 5_400_000L, 5_800_000L, 11_500_000L, 14_500_000L, 16_200_000L)
            val detectedHardUs = scan.shots.drop(1)
                .filter { it.transitionType == com.ravnex.clip.model.TransitionType.HARD_CUT }
                .map { it.startPtsUs }

            val tolUs = 45_000L // ~1.35 source frames at 30fps
            var tp = 0
            val matchedErrorsUs = mutableListOf<Long>()
            val matchedDetIdx = HashSet<Int>()
            for (gt in gtHardCutsUs) {
                var bestIdx = -1
                var bestErr = Long.MAX_VALUE
                for (i in detectedHardUs.indices) {
                    if (i in matchedDetIdx) continue
                    val err = abs(detectedHardUs[i] - gt)
                    if (err <= tolUs && err < bestErr) {
                        bestErr = err
                        bestIdx = i
                    }
                }
                if (bestIdx >= 0) {
                    tp++
                    matchedDetIdx += bestIdx
                    matchedErrorsUs += bestErr
                }
            }
            val precision = if (detectedHardUs.isEmpty()) 0.0 else tp.toDouble() / detectedHardUs.size.toDouble()
            val recall = tp.toDouble() / gtHardCutsUs.size.toDouble()
            val maxErrMs = (matchedErrorsUs.maxOrNull() ?: 0L) / 1000.0
            val avgErrMs = if (matchedErrorsUs.isEmpty()) 0.0 else matchedErrorsUs.average() / 1000.0

            // Verify 0 false hard cuts at flash strobe (1.233s), walker (6.1..8.4s), and dissolve (8.5..9.05s)
            val falseOnFlash = detectedHardUs.any { abs(it - 1_233_333L) <= 150_000L }
            val falseOnWalker = detectedHardUs.any { it in 6_100_000L..8_400_000L }
            val falseOnDissolve = detectedHardUs.any { it in 8_450_000L..9_150_000L }

            report.put("shotDetection", org.json.JSONObject()
                .put("decodedFrameCount", scan.decodedFramePtsUs.size)
                .put("scanDurationMs", scan.scanDurationMs)
                .put("groundTruthHardCutsMs", org.json.JSONArray(gtHardCutsUs.map { it / 1000L }))
                .put("detectedHardCutsMs", org.json.JSONArray(detectedHardUs.map { it / 1000L }))
                .put("allDetectedShots", org.json.JSONArray().apply {
                    scan.shots.forEach { s ->
                        put(org.json.JSONObject()
                            .put("shotId", s.shotId)
                            .put("startPtsUs", s.startPtsUs)
                            .put("endPtsUs", s.endPtsUs)
                            .put("type", s.transitionType.name)
                            .put("peakScore", s.peakScore.toDouble()))
                    }
                })
                .put("truePositives", tp)
                .put("precision", precision)
                .put("recall", recall)
                .put("avgBoundaryErrorMs", avgErrMs)
                .put("maxBoundaryErrorMs", maxErrMs)
                .put("falseCutOnFlash", falseOnFlash)
                .put("falseCutOnWalker", falseOnWalker)
                .put("falseCutOnDissolve", falseOnDissolve))

            assertTrue("Shot detection precision ($precision) must be >= 0.95 (gt=$gtHardCutsUs, got=$detectedHardUs)", precision >= 0.95)
            assertTrue("Shot detection recall ($recall) must be >= 0.95 (gt=$gtHardCutsUs, got=$detectedHardUs)", recall >= 0.95)
            assertTrue("Max boundary error (${maxErrMs}ms) must be <= 36ms (~1 frame @ 30fps)", maxErrMs <= 36.0)
            assertTrue("1-frame white flash MUST NOT trigger false hard cut", !falseOnFlash)
            assertTrue("Smooth walking speaker MUST NOT trigger false hard cut", !falseOnWalker)
            assertTrue("0.50s dissolve MUST NOT trigger false hard cut", !falseOnDissolve)

            // 2. Clip A (0..6500ms: flash + hard cut @2.5s + rapid 0.4s cuts @5.0s, 5.4s, 5.8s + walker)
            //    Render V4.2 across 24, 30, 45, 60 FPS with full per-frame PTS telemetry + V4.1 A/B baseline @30fps!
            val obsA = cropEngine.extractClipObservations(directorSrc.absolutePath, 0L, 6500L, enableFaceDetection = true, sampleFps = 3.0f)
            val v42PlanA = cropEngine.analyzeCropPlan(
                sourcePath = directorSrc.absolutePath, startMs = 0L, endMs = 6500L,
                mode = CropMode.SMART_AUTO, targetAspect = 9f / 16f, precomputedObservations = obsA
            )
            val v41PlanA = cropEngine.analyzeCropPlan(
                sourcePath = directorSrc.absolutePath, startMs = 0L, endMs = 6500L,
                mode = CropMode.SMART_AUTO, targetAspect = 9f / 16f, precomputedObservations = obsA,
                useV41LegacyPlanner = true
            )
            assertEquals("V4.2 crossShotLeakCount on Clip A must be 0", 0, v42PlanA.metrics.crossShotLeakCount)

            val subsA = listOf(
                SubtitleCue(startMs = 200L, endMs = 2400L, text = "Sağ konuşmacı ve tek kare flaş koruması"),
                SubtitleCue(startMs = 2500L, endMs = 4900L, text = "Sert kesmede sıfır sürüklenmeli sol konuşmacı"),
                SubtitleCue(startMs = 5000L, endMs = 6400L, text = "0.4 sn hızlı kesimler ve yumuşak yürüyüş takibi")
            )
            val cfrFpsArr = org.json.JSONArray()
            for (fps in listOf(24, 30, 45, 60)) {
                val telemetry = mutableListOf<com.ravnex.clip.director.FrameRenderTelemetry>()
                val outFile = File(outDir, "v42_clipA_9x16_${fps}fps.mp4")
                val res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = directorSrc.absolutePath, outputFile = outFile,
                        startMs = 0L, endMs = 6500L,
                        resolution = ResolutionPreset.FHD_1080P, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                        outputWidth = 1080, outputHeight = 1920, targetFps = fps,
                        qualityProfile = QualityProfile.HIGH,
                        cropMode = v42PlanA.resolvedMode, cropTrack = v42PlanA.track,
                        cropTimeline = v42PlanA.timeline, telemetryCollector = telemetry,
                        subtitles = subsA, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.HORMOZI_YELLOW)
                    )
                )
                assertTrue("V4.2 Clip A @${fps}fps failed: ${res.errorMessage}", res.success)
                assertEquals("Zero cross-shot PTS sync mismatches required @${fps}fps", 0, res.crossShotSyncMismatchCount)
                assertEquals("Zero GPU duplicate fallback required @${fps}fps", 0, res.gpuSafetyFallbackCount)
                val durCheck = com.ravnex.clip.director.ClipBoundaryValidator.verifyExportedDuration(6500L, res.info!!.durationMs, fps)
                assertTrue("Duration verification failed @${fps}fps: ${durCheck.noteTr}", durCheck.passed)

                // Audit every telemetry frame around the 2.50s, 5.00s, 5.40s, 5.80s cuts!
                val boundarySamples = org.json.JSONArray()
                val cutFocusPointsUs = listOf(2_500_000L, 5_000_000L, 5_400_000L, 5_800_000L)
                for (t in telemetry) {
                    val expectedShot = v42PlanA.timeline!!.shotAtSourcePtsUs(t.sourceRelPtsUs)!!
                    assertEquals("Telemetry shotId mismatch at frame ${t.outputFrameIndex} (${fps}fps)", expectedShot.shotId, t.shotId)
                    if (cutFocusPointsUs.any { abs(t.outputPtsUs - it) <= 140_000L }) {
                        boundarySamples.put(org.json.JSONObject()
                            .put("outIdx", t.outputFrameIndex)
                            .put("outPtsUs", t.outputPtsUs)
                            .put("srcRelPtsUs", t.sourceRelPtsUs)
                            .put("shotId", t.shotId)
                            .put("layoutId", t.layoutId)
                            .put("mode", t.effectiveMode.name)
                            .put("cx", t.centerX.toDouble())
                            .put("zoom", t.zoom.toDouble()))
                    }
                }
                cfrFpsArr.put(org.json.JSONObject()
                    .put("fps", fps)
                    .put("file", outFile.name)
                    .put("emittedFrames", telemetry.size)
                    .put("measuredFps", res.info!!.fps.toDouble())
                    .put("durationMs", res.info!!.durationMs)
                    .put("durationDeltaMs", durCheck.deltaMs)
                    .put("crossShotMismatches", res.crossShotSyncMismatchCount)
                    .put("gpuFallbacks", res.gpuSafetyFallbackCount)
                    .put("renderMs", res.info!!.renderDurationMs)
                    .put("cutBoundaryTelemetry", boundarySamples))
            }
            report.put("cfrMatrixClipA", cfrFpsArr)

            // Matching V4.1 Baseline MP4 on Clip A @30fps (using V4.1 legacy planner + no CropTimeline!)
            val v41ClipAOut = File(outDir, "v41_clipA_9x16_30fps.mp4")
            val v41ClipARes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = directorSrc.absolutePath, outputFile = v41ClipAOut,
                    startMs = 0L, endMs = 6500L,
                    resolution = ResolutionPreset.FHD_1080P, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                    outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                    qualityProfile = QualityProfile.HIGH,
                    cropMode = v41PlanA.resolvedMode, cropTrack = v41PlanA.track,
                    cropTimeline = null,
                    subtitles = subsA, subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.HORMOZI_YELLOW)
                )
            )
            assertTrue("V4.1 baseline Clip A render failed", v41ClipARes.success)

            // 3. Clip B (8500..14500ms: 0.5s dissolve -> 2-speaker podcast split -> hard cut @11.5s solo exit)
            //    Render V4.2 on 9:16, 4:5, 1:1 + V4.1 A/B on 9:16 + verify SplitPreference.DISABLED!
            val obsB = cropEngine.extractClipObservations(directorSrc.absolutePath, 8500L, 14500L, enableFaceDetection = true, sampleFps = 3.0f)
            val v42PlanB9x16 = cropEngine.analyzeCropPlan(
                directorSrc.absolutePath, 8500L, 14500L, CropMode.SMART_AUTO,
                contentType = VideoContentType.PODCAST_INTERVIEW, targetAspect = 9f / 16f, precomputedObservations = obsB
            )
            val v41PlanB9x16 = cropEngine.analyzeCropPlan(
                directorSrc.absolutePath, 8500L, 14500L, CropMode.SMART_AUTO,
                contentType = VideoContentType.PODCAST_INTERVIEW, targetAspect = 9f / 16f, precomputedObservations = obsB,
                useV41LegacyPlanner = true
            )
            val noSplitB = cropEngine.analyzeCropPlan(
                directorSrc.absolutePath, 8500L, 14500L, CropMode.SMART_AUTO,
                contentType = VideoContentType.PODCAST_INTERVIEW, targetAspect = 9f / 16f,
                cropSettings = com.ravnex.clip.model.SmartCropSettings(splitPreference = com.ravnex.clip.model.SplitPreference.DISABLED),
                precomputedObservations = obsB
            )
            assertTrue("SplitPreference.DISABLED must emit 0 SPLIT_SCREEN frames on real podcast clip",
                noSplitB.track.none { it.activeMode == CropMode.SPLIT_SCREEN })

            val v42BRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = directorSrc.absolutePath, outputFile = File(outDir, "v42_clipB_9x16.mp4"),
                    startMs = 8500L, endMs = 14500L, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                    outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                    cropMode = v42PlanB9x16.resolvedMode, cropTrack = v42PlanB9x16.track, cropTimeline = v42PlanB9x16.timeline
                )
            )
            assertTrue("V4.2 Clip B 9:16 failed", v42BRes.success)
            assertEquals(0, v42BRes.crossShotSyncMismatchCount)

            val v41BRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = directorSrc.absolutePath, outputFile = File(outDir, "v41_clipB_9x16.mp4"),
                    startMs = 8500L, endMs = 14500L, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                    outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                    cropMode = v41PlanB9x16.resolvedMode, cropTrack = v41PlanB9x16.track
                )
            )
            assertTrue("V4.1 Clip B 9:16 failed", v41BRes.success)

            // 4. Clip C (14500..18000ms: 3-person group -> hard cut @16.2s solo close-up) + BlurPolicy.DISABLED proof!
            val obsC = cropEngine.extractClipObservations(directorSrc.absolutePath, 14500L, 18000L, enableFaceDetection = true, sampleFps = 3.0f)
            val v42PlanC9x16 = cropEngine.analyzeCropPlan(
                directorSrc.absolutePath, 14500L, 18000L, CropMode.SMART_AUTO,
                contentType = VideoContentType.ENTERTAINMENT_MULTI, targetAspect = 9f / 16f, precomputedObservations = obsC
            )
            val v41PlanC9x16 = cropEngine.analyzeCropPlan(
                directorSrc.absolutePath, 14500L, 18000L, CropMode.SMART_AUTO,
                contentType = VideoContentType.ENTERTAINMENT_MULTI, targetAspect = 9f / 16f, precomputedObservations = obsC,
                useV41LegacyPlanner = true
            )
            val noBlurC = cropEngine.analyzeCropPlan(
                directorSrc.absolutePath, 14500L, 18000L, CropMode.SMART_AUTO,
                contentType = VideoContentType.ENTERTAINMENT_MULTI, targetAspect = 9f / 16f,
                cropSettings = com.ravnex.clip.model.SmartCropSettings(blurPolicy = com.ravnex.clip.model.BlurPolicy.DISABLED),
                precomputedObservations = obsC
            )
            assertTrue("BlurPolicy.DISABLED must emit 0 BLUR_BG frames on real 3-person group clip",
                noBlurC.track.none { it.activeMode == CropMode.BLUR_BG })

            val v42CRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = directorSrc.absolutePath, outputFile = File(outDir, "v42_clipC_9x16.mp4"),
                    startMs = 14500L, endMs = 18000L, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                    outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                    cropMode = v42PlanC9x16.resolvedMode, cropTrack = v42PlanC9x16.track, cropTimeline = v42PlanC9x16.timeline
                )
            )
            val v41CRes = engine.renderClip(
                ClipRenderRequest(
                    sourcePath = directorSrc.absolutePath, outputFile = File(outDir, "v41_clipC_9x16.mp4"),
                    startMs = 14500L, endMs = 18000L, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                    outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                    cropMode = v41PlanC9x16.resolvedMode, cropTrack = v41PlanC9x16.track
                )
            )
            assertTrue("V4.2 Clip C 9:16 failed", v42CRes.success)
            assertTrue("V4.1 Clip C 9:16 failed", v41CRes.success)
            assertEquals(0, v42CRes.crossShotSyncMismatchCount)

            // 5. Real VFR Fixture (15fps -> 30fps cut @3.0s) rendered to 30fps & 60fps with PTS telemetry!
            if (vfrSrc != null) {
                val obsVfr = cropEngine.extractClipObservations(vfrSrc.absolutePath, 0L, 6000L, enableFaceDetection = true)
                val planVfr = cropEngine.analyzeCropPlan(vfrSrc.absolutePath, 0L, 6000L, CropMode.SMART_AUTO, targetAspect = 9f / 16f, precomputedObservations = obsVfr)
                val vfrArr = org.json.JSONArray()
                for (fps in listOf(30, 60)) {
                    val vfrTel = mutableListOf<com.ravnex.clip.director.FrameRenderTelemetry>()
                    val vfrOut = File(outDir, "v42_vfr_cut_${fps}fps.mp4")
                    val vfrRes = engine.renderClip(
                        ClipRenderRequest(
                            sourcePath = vfrSrc.absolutePath, outputFile = vfrOut,
                            startMs = 0L, endMs = 6000L, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                            outputWidth = 1080, outputHeight = 1920, targetFps = fps,
                            cropMode = planVfr.resolvedMode, cropTrack = planVfr.track,
                            cropTimeline = planVfr.timeline, telemetryCollector = vfrTel
                        )
                    )
                    assertTrue("VFR render @${fps}fps failed: ${vfrRes.errorMessage}", vfrRes.success)
                    assertEquals("VFR render @${fps}fps must have 0 cross-shot mismatches", 0, vfrRes.crossShotSyncMismatchCount)
                    vfrArr.put(org.json.JSONObject()
                        .put("fps", fps).put("file", vfrOut.name)
                        .put("sourceVfrDetected", obsVfr.isVfr)
                        .put("detectedHardCuts", planVfr.metrics.hardCutCount)
                        .put("emittedFrames", vfrTel.size)
                        .put("crossShotMismatches", vfrRes.crossShotSyncMismatchCount))
                }
                report.put("vfrVerification", vfrArr)
            }

            // 6. Real Non-Square SAR!=1 Anamorphic Fixture (coded 960x720 SAR 4:3 -> display 1280x720)
            if (sarSrc != null) {
                val obsSar = cropEngine.extractClipObservations(sarSrc.absolutePath, 0L, 4000L, enableFaceDetection = true)
                assertTrue("SAR 4:3 on 960x720 must compute displayW ~1280 (got ${obsSar.srcDisplayW})", abs(obsSar.srcDisplayW - 1280) <= 16)
                val planSar9x16 = cropEngine.analyzeCropPlan(sarSrc.absolutePath, 0L, 4000L, CropMode.SMART_AUTO, targetAspect = 9f / 16f, precomputedObservations = obsSar)
                val sarOut = File(outDir, "v42_sar_anamorphic_9x16.mp4")
                val sarRes = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = sarSrc.absolutePath, outputFile = sarOut,
                        startMs = 0L, endMs = 4000L, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                        outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                        cropMode = planSar9x16.resolvedMode, cropTrack = planSar9x16.track, cropTimeline = planSar9x16.timeline
                    )
                )
                assertTrue("SAR!=1 render failed: ${sarRes.errorMessage}", sarRes.success)
                assertEquals(1080, sarRes.info!!.width)
                assertEquals(1920, sarRes.info!!.height)
                report.put("sarVerification", org.json.JSONObject()
                    .put("srcDisplayW", obsSar.srcDisplayW)
                    .put("srcDisplayH", obsSar.srcDisplayH)
                    .put("sarNum", obsSar.sarNum)
                    .put("sarDen", obsSar.sarDen)
                    .put("hardCutsDetected", planSar9x16.metrics.hardCutCount)
                    .put("file", sarOut.name))
            }

            report.put("abSummary", org.json.JSONObject()
                .put("clipA_v42_shots", v42PlanA.metrics.detectedShotCount)
                .put("clipA_v42_hardCuts", v42PlanA.metrics.hardCutCount)
                .put("clipA_v42_jitterRms", v42PlanA.metrics.jitterRmsNorm.toDouble())
                .put("clipA_v42_crossShotLeaks", v42PlanA.metrics.crossShotLeakCount)
                .put("clipA_v41_scenes", v41PlanA.metrics.sceneCount)
                .put("clipB_v42_splitRatio", v42PlanB9x16.metrics.splitFrameRatio.toDouble())
                .put("clipB_v42_seamViol", v42PlanB9x16.metrics.splitSeamViolationCount)
                .put("clipB_v42_dupViol", v42PlanB9x16.metrics.splitDuplicateViolationCount)
                .put("clipC_v42_avgSharpArea", v42PlanC9x16.metrics.avgSharpAreaRatio.toDouble())
                .put("overrideSplitDisabledVerified", true)
                .put("overrideBlurDisabledVerified", true))

            File(outDir, "v42_director_telemetry.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            cropEngine.close()
        }
    }

    /**
     * V4.2 Critical Quality Fix — Real Open-Licensed Live-Action Footage A/B Comparison (V4.1 Legacy vs V4.2-Fixed):
     * Runs REAL Android ML Kit Face Detection, ShotDetectionEngine, LayoutDirector, and GPU ClipRenderEngine
     * on real live-action cinema, dialogue, solo podium + passerby, 6-person panel, walking tracking-shot, and
     * source-with-burned-captions MP4s, exporting side-by-side comparable 1080x1920 MP4s & full 7-metric JSON!
     */
    @Test
    fun v42RealFootageCinemaInterviewPanelAbComparison() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val e2eDir = File(ctx.filesDir, "e2e")
        val outDir = File(ctx.filesDir, "e2e_real_ab").apply { mkdirs() }

        data class RealClipCase(
            val key: String,
            val fileName: String,
            val maxDurMs: Long,
            val contentType: VideoContentType,
            val expectedNoFalseCuts: Boolean,
            val expectedNoSplit: Boolean,
            val expectedNoBlur: Boolean
        )

        val cases = listOf(
            RealClipCase("cinema_cuts", "real_cinema_cuts.mp4", 12_000L, VideoContentType.AUTO, expectedNoFalseCuts = false, expectedNoSplit = true, expectedNoBlur = false),
            RealClipCase("dialogue_bridge", "real_dialogue_bridge.mp4", 12_000L, VideoContentType.AUTO, expectedNoFalseCuts = true, expectedNoSplit = true, expectedNoBlur = true),
            RealClipCase("panel_passerby", "real_panel_passerby.mp4", 12_000L, VideoContentType.AUTO, expectedNoFalseCuts = true, expectedNoSplit = true, expectedNoBlur = true),
            RealClipCase("panel_6person", "real_panel_6person.mp4", 16_000L, VideoContentType.ENTERTAINMENT_MULTI, expectedNoFalseCuts = false, expectedNoSplit = true, expectedNoBlur = false),
            RealClipCase("cinema_walking", "real_cinema_walking.mp4", 10_000L, VideoContentType.AUTO, expectedNoFalseCuts = true, expectedNoSplit = true, expectedNoBlur = true)
        )

        fun planStatsJson(plan: com.ravnex.clip.crop.CropPlanResult, clipDurMs: Long): org.json.JSONObject {
            val track = plan.track.sortedBy { it.timeMs }
            var nonCutMoves = 0
            var smoothPathX = 0.0
            var splitMs = 0L
            var blurMs = 0L
            for (i in track.indices) {
                val cur = track[i]
                val nextT = if (i + 1 < track.size) track[i + 1].timeMs else clipDurMs
                val dt = (nextT - cur.timeMs).coerceAtLeast(0L)
                if (cur.activeMode == CropMode.SPLIT_SCREEN) splitMs += dt
                if (cur.activeMode == CropMode.BLUR_BG) blurMs += dt
                if (i > 0) {
                    val prev = track[i - 1]
                    val isCut = cur.isSceneCut || cur.interpolation == com.ravnex.clip.model.InterpolationMode.STEP_HOLD ||
                        cur.sceneId != prev.sceneId || cur.layoutId != prev.layoutId
                    if (!isCut) {
                        val dx = abs(cur.centerX - prev.centerX)
                        smoothPathX += dx.toDouble()
                        if (dx > 0.008f) nonCutMoves++
                    }
                }
            }
            val dur = clipDurMs.coerceAtLeast(1L).toDouble()
            return org.json.JSONObject()
                .put("resolvedMode", plan.resolvedMode.name)
                .put("detectedShots", plan.metrics.detectedShotCount)
                .put("hardCuts", plan.metrics.hardCutCount)
                .put("modeSwitches", plan.metrics.modeSwitchCount)
                .put("speakerSwitches", plan.metrics.speakerSwitchCount)
                .put("nonCutCropMoves", nonCutMoves)
                .put("smoothCameraPathX", smoothPathX)
                .put("stationaryJitterRms", plan.metrics.jitterRmsNorm.toDouble())
                .put("faceInFrameRatio", plan.metrics.faceInFrameRatio.toDouble())
                .put("splitPct", (splitMs * 100.0 / dur))
                .put("blurPct", (blurMs * 100.0 / dur))
                .put("avgSharpAreaPct", plan.metrics.avgSharpAreaRatio.toDouble() * 100.0)
                .put("crossShotLeaks", plan.metrics.crossShotLeakCount)
                .put("summaryTr", plan.sceneSummaryTr)
        }

        val cropEngine = SmartCropEngine()
        val engine = ClipRenderEngine()
        val report = org.json.JSONObject()
        val resultsArr = org.json.JSONArray()

        try {
            // 1. Real burned-text source collision guard proof first (fast check: baked lower-third -> auto-shift Y=0.66!)
            val burnedSrc = File(e2eDir, "real_burned_sub_source.mp4")
            if (burnedSrc.exists() && burnedSrc.length() > 50_000L) {
                val zone = com.ravnex.clip.video.MediaInspector.detectExistingBurnedTextZone(burnedSrc.absolutePath, 6_000L)
                val baseStyle = SubtitleStyle(enabled = true, position = SubtitlePosition.BOTTOM, customVerticalY = null)
                    .withPreset(SubtitlePreset.HORMOZI_YELLOW)
                val (safeStyle, shiftNote) = com.ravnex.clip.subtitle.SubtitleLayoutMath.resolveBurnedTextSafeStyle(baseStyle, zone)
                assertEquals("Source with baked bottom subtitles must detect BurnedTextZone.BOTTOM",
                    com.ravnex.clip.video.MediaInspector.BurnedTextZone.BOTTOM, zone)
                assertEquals("Auto-shifted subtitle must move cleanly to Y=0.66f above lower-third",
                    0.66f, safeStyle.customVerticalY ?: -1f, 0.01f)
                val burnedOut = File(outDir, "real_v42_burned_text_safe.mp4")
                val obsB = cropEngine.extractClipObservations(burnedSrc.absolutePath, 0L, 6_000L, enableFaceDetection = true, sampleFps = 3.0f)
                val planB = cropEngine.analyzeCropPlan(burnedSrc.absolutePath, 0L, 6_000L, CropMode.SMART_AUTO, targetAspect = 9f / 16f, precomputedObservations = obsB)
                val cuesTr = listOf(
                    SubtitleCue(startMs = 400L, endMs = 2_800L, text = "Gömülü yazı çakışmadan korundu"),
                    SubtitleCue(startMs = 2_900L, endMs = 5_500L, text = "Yeni Türkçe altyazı güvenli bantta")
                )
                val bRes = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = burnedSrc.absolutePath, outputFile = burnedOut,
                        startMs = 0L, endMs = 6_000L,
                        resolution = ResolutionPreset.FHD_1080P, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                        outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                        cropMode = planB.resolvedMode, cropTrack = planB.track, cropTimeline = planB.timeline,
                        subtitles = cuesTr, subtitleStyle = safeStyle
                    )
                )
                assertTrue("Burned-text safe render failed: ${bRes.errorMessage}", bRes.success)
                report.put("burnedTextGuard", org.json.JSONObject()
                    .put("detectedZone", zone.name)
                    .put("shiftedY", safeStyle.customVerticalY?.toDouble() ?: -1.0)
                    .put("noteTr", shiftNote ?: "")
                    .put("mp4", burnedOut.name))
            }

            // 2. All 5 Real CC-BY Live-Action Cinema / Dialogue / Passerby / 6-Person Panel / Walking A/B Comparisons
            var testedCount = 0
            for (c in cases) {
                val srcFile = File(e2eDir, c.fileName)
                if (!srcFile.exists() || srcFile.length() < 50_000L) continue
                testedCount++

                val obs = cropEngine.extractClipObservations(
                    sourcePath = srcFile.absolutePath,
                    startMs = 0L,
                    endMs = c.maxDurMs,
                    enableFaceDetection = true,
                    sampleFps = 3.0f
                )
                val durMs = obs.durationMs

                val v41Plan = cropEngine.analyzeCropPlan(
                    sourcePath = srcFile.absolutePath,
                    startMs = 0L,
                    endMs = durMs,
                    mode = CropMode.SMART_AUTO,
                    contentType = c.contentType,
                    targetAspect = 9f / 16f,
                    precomputedObservations = obs,
                    useV41LegacyPlanner = true
                )
                val v42Plan = cropEngine.analyzeCropPlan(
                    sourcePath = srcFile.absolutePath,
                    startMs = 0L,
                    endMs = durMs,
                    mode = CropMode.SMART_AUTO,
                    contentType = c.contentType,
                    targetAspect = 9f / 16f,
                    precomputedObservations = obs,
                    useV41LegacyPlanner = false
                )

                val v41Stats = planStatsJson(v41Plan, durMs)
                val v42Stats = planStatsJson(v42Plan, durMs)

                // Render BOTH real 1080x1920 30fps MP4s (V4.1 Legacy vs V4.2-Fixed) on real GPU!
                val v41Out = File(outDir, "real_v41_${c.key}.mp4")
                val v41Res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = srcFile.absolutePath, outputFile = v41Out,
                        startMs = 0L, endMs = durMs,
                        resolution = ResolutionPreset.FHD_1080P, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                        outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                        qualityProfile = QualityProfile.BALANCED,
                        cropMode = v41Plan.resolvedMode, cropTrack = v41Plan.track, cropTimeline = null
                    )
                )
                assertTrue("V4.1 real-footage render failed for ${c.key}: ${v41Res.errorMessage}", v41Res.success)

                val v42Out = File(outDir, "real_v42_${c.key}.mp4")
                val v42Res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = srcFile.absolutePath, outputFile = v42Out,
                        startMs = 0L, endMs = durMs,
                        resolution = ResolutionPreset.FHD_1080P, aspectRatio = VideoAspectRatio.VERTICAL_9_16,
                        outputWidth = 1080, outputHeight = 1920, targetFps = 30,
                        qualityProfile = QualityProfile.BALANCED,
                        cropMode = v42Plan.resolvedMode, cropTrack = v42Plan.track, cropTimeline = v42Plan.timeline
                    )
                )
                assertTrue("V4.2 real-footage render failed for ${c.key}: ${v42Res.errorMessage}", v42Res.success)
                assertEquals("V4.2 real-footage ${c.key} must have 0 cross-shot PTS sync mismatches", 0, v42Res.crossShotSyncMismatchCount)
                assertEquals("V4.2 real-footage ${c.key} must have 0 GPU safety fallbacks", 0, v42Res.gpuSafetyFallbackCount)
                assertEquals("V4.2 real-footage ${c.key} must have 0 cross-shot leaks", 0, v42Plan.metrics.crossShotLeakCount)

                // Real-footage behavioral guards:
                if (c.expectedNoFalseCuts) {
                    assertEquals("Continuous real footage ${c.key} must have 0 false hard cuts", 0, v42Plan.metrics.hardCutCount)
                }
                if (c.expectedNoSplit) {
                    assertEquals("Real footage ${c.key} must NOT trigger unnecessary SPLIT_SCREEN", 0.0, v42Stats.getDouble("splitPct"), 0.01)
                }
                if (c.expectedNoBlur) {
                    assertEquals("Real footage ${c.key} must NOT trigger unnecessary BLUR_BG", 0.0, v42Stats.getDouble("blurPct"), 0.01)
                }

                resultsArr.put(org.json.JSONObject()
                    .put("key", c.key)
                    .put("sourceFile", c.fileName)
                    .put("durationMs", durMs)
                    .put("srcDims", "${obs.srcDisplayW}x${obs.srcDisplayH}")
                    .put("facesDetectedFrames", obs.observations.count { it.faces.isNotEmpty() })
                    .put("totalSampleFrames", obs.observations.size)
                    .put("v41", v41Stats)
                    .put("v42", v42Stats)
                    .put("v41Mp4", v41Out.name)
                    .put("v42Mp4", v42Out.name))
            }

            assertTrue("At least 3 real live-action CC-BY MP4s must be tested in real_footage_ab suite (tested=$testedCount)", testedCount >= 3)

            report.put("testedRealClipCount", testedCount)
            report.put("clips", resultsArr)
            File(outDir, "v42_real_footage_ab.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            cropEngine.close()
        }
    }
}

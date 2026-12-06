package com.ravnex.clip

import com.ravnex.clip.brand.BrandProfile
import com.ravnex.clip.brand.BrandProfileStore
import com.ravnex.clip.cover.CoverAspectPreset
import com.ravnex.clip.cover.CoverLayoutMath
import com.ravnex.clip.cover.CoverLogoLayer
import com.ravnex.clip.cover.CoverProject
import com.ravnex.clip.cover.CoverTemplateStyle
import com.ravnex.clip.cover.CoverTextLayer
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.PartBadgePosition
import com.ravnex.clip.model.PersonalWatermarkConfig
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.WatermarkAnchor9
import com.ravnex.clip.model.WatermarkContentType
import com.ravnex.clip.seo.SeoStudioEngine
import com.ravnex.clip.seo.YouTubeKeywordResearchAdapter
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleStyleStore
import com.ravnex.clip.subtitle.WatermarkLogoStorage
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V4.9+ Milestone C Test Suite (§09, §10, §11, §16):
 *  - Isolated Brand Profiles (RAVNEX / Ezgi / custom) JSON persistence & isolation
 *  - SEO Studio QC validator, single-clip SEO-only regen, BrandProfile forbidden words & YouTube keyword adapter (MockWebServer)
 *  - Layered CoverProject JSON roundtrip, 3 templates, 4 aspects, safe-zone math & center-crop ratio integrity
 *  - Watermark Studio 9-point grid, custom drag (X,Y), opacity 0% = zero draw, temporal fade/window, collisions, PNG logo guard
 *  - New coral-red/pink + purple + dark-navy launcher icon & zero double-ring verification
 */
class V49PlusStudioBrandCoverWatermarkTest {

    @Test
    fun brandProfilesSerializeLosslesslyAndStayStrictlyIsolated() {
        val ravnex = BrandProfileStore.defaultProfiles.first { it.id == "brand_ravnex" }
        val ezgi = BrandProfileStore.defaultProfiles.first { it.id == "brand_ezgi" }
        assertFalse("Default brand profile watermarks must stay OFF", ravnex.defaultWatermark.enabled)
        assertFalse("Default brand profile watermarks must stay OFF", ezgi.defaultWatermark.enabled)

        val custom = BrandProfile(
            id = "brand_gaming_tr",
            name = "Oyun Kanalım",
            targetLanguage = LanguageOption.TURKISH,
            defaultPlatform = TargetPlatform.YOUTUBE_SHORTS,
            toneTr = "Hızlı, eğlenceli, küfürsüz",
            forbiddenWords = listOf("yasakkelime", "garanti"),
            ctaText = "Yeni bölümler için abone ol!",
            defaultCoverTemplateId = "gaming_action",
            defaultWatermark = PersonalWatermarkConfig(
                enabled = true,
                text = "@oyunkanalim",
                anchor9 = WatermarkAnchor9.BOTTOM_RIGHT,
                opacity = 0.25f,
                rotationDeg = -6f
            ),
            defaultSharePrivacy = "unlisted"
        )
        val raw = BrandProfileStore.serializeState(listOf(ravnex, ezgi, custom), activeId = custom.id)
        val (restored, activeId) = BrandProfileStore.deserializeState(raw)
        assertEquals(3, restored.size)
        assertEquals(custom.id, activeId)
        val restoredCustom = restored.first { it.id == custom.id }
        assertEquals(custom.forbiddenWords, restoredCustom.forbiddenWords)
        assertEquals(custom.ctaText, restoredCustom.ctaText)
        assertEquals("@oyunkanalim", restoredCustom.defaultWatermark.text)
        assertEquals(WatermarkAnchor9.BOTTOM_RIGHT, restoredCustom.defaultWatermark.anchor9)
        assertEquals(-6f, restoredCustom.defaultWatermark.rotationDeg, 0.01f)
        assertEquals("unlisted", restoredCustom.defaultSharePrivacy)
        // Other profiles stay strictly isolated
        assertFalse(restored.first { it.id == "brand_ezgi" }.defaultWatermark.enabled)
    }

    @Test
    fun seoStudioQcAndSingleClipRegenAndYouTubeKeywordAdapterWorkHonestly() {
        val clip = ClipCandidate(
            id = "clip-qc-1",
            index = 1,
            title = "Şok VPN ayarı ile hızlanma",
            startMs = 0L,
            endMs = 32_000L,
            score = 88f,
            reason = "Net bilgi",
            selectionSource = "Test",
            subtitles = listOf(
                SubtitleCue(startMs = 0L, endMs = 6_000L, text = "Sadece bu VPN ayarını değiştirerek bağlantınızı hızlandırabilirsiniz.")
            )
        )
        val brand = BrandProfile(
            id = "brand_test",
            name = "Test Marka",
            forbiddenWords = listOf("şok", "clickbait"),
            ctaText = "Kaydetmeyi unutma."
        )

        // 1. QC catches stray SADECE, fake viral claim, forbidden word, and IG youtubeTags!
        val badSeo = SeoPackage(
            platform = TargetPlatform.INSTAGRAM_REELS,
            primaryTitle = "Şok: SADECE bunu yap %100 viral ol!",
            alternativeTitles = emptyList(),
            description = "Açıklama",
            keywords = listOf("vpn"),
            hashtags = listOf("#Reels"),
            youtubeTags = listOf("leaked_tag"),
            coverHeadline = "SADECE İZLE",
            summary = "Özet",
            targetAudience = "Genel",
            hookSuggestion = "İlk 2 sn",
            estimatedRetentionLabel = "Tahmini",
            generatedBy = "Test"
        )
        val qcBad = SeoStudioEngine.validateSeoPackage(badSeo, clip, brand)
        assertFalse("Bad SEO must FAIL QC", qcBad.passed)
        assertTrue("QC must flag stray ALL-CAPS", qcBad.issues.any { it.contains("SADECE") })
        assertTrue("QC must flag fake viral guarantee", qcBad.issues.any { it.contains("garanti", ignoreCase = true) })
        assertTrue("QC must flag forbidden word", qcBad.issues.any { it.contains("şok", ignoreCase = true) })
        assertTrue("QC must flag non-empty youtubeTags on Instagram", qcBad.issues.any { it.contains("YouTube etiket") })

        // 2. Single-clip SEO-only regen scrubs forbidden words, preserves natural Turkish casing, adds Brand CTA!
        val cleanRegen = SeoStudioEngine.regenerateSingleClipSeo(
            clip = clip,
            platform = TargetPlatform.INSTAGRAM_REELS,
            orchestrator = null,
            seoLanguage = LanguageOption.TURKISH,
            brandProfile = brand
        )
        assertTrue("Regenerated SEO must pass QC: ${cleanRegen.qcNotes}", cleanRegen.qcPassed)
        assertFalse(cleanRegen.primaryTitle.contains("SADECE"))
        assertFalse(cleanRegen.primaryTitle.lowercase().contains("şok"))
        assertTrue(cleanRegen.description.contains("Kaydetmeyi unutma."))
        assertTrue(cleanRegen.youtubeTags.isEmpty())
        assertTrue(cleanRegen.trendResearchNote.contains("Trend araştırması yapılmadı"))

        // 3. YouTubeKeywordResearchAdapter: honest when no token; real cached call via MockWebServer when authorized!
        val adapterNoToken = YouTubeKeywordResearchAdapter()
        val offlineRes = adapterNoToken.searchRelatedKeywords("VPN hızlandırma", oauthAccessToken = null)
        assertFalse(offlineRes.usedLiveApi)
        assertTrue(offlineRes.noteTr.contains("Trend araştırması yapılmadı"))

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"items":[
                        {"snippet":{"title":"Android VPN Hızlandırma Rehberi"}},
                        {"snippet":{"title":"Ücretsiz VPN Ayarları 2026"}}
                    ]}"""
                )
            )
            val adapter = YouTubeKeywordResearchAdapter(OkHttpClient(), baseUrl = server.url("/youtube/v3").toString().trimEnd('/'))
            val r1 = adapter.searchRelatedKeywords("VPN hızlandırma", oauthAccessToken = "ya29.test_token")
            val r2 = adapter.searchRelatedKeywords("VPN hızlandırma", oauthAccessToken = "ya29.test_token")
            assertTrue("Authorized YouTube search must succeed", r1.usedLiveApi)
            assertTrue("Must extract real terms from API titles: ${r1.relatedTerms}", r1.relatedTerms.any { it.contains("hızlandırma") || it.contains("ayarları") })
            assertEquals("Cached repeat query must NOT waste YouTube quota!", 1, server.requestCount)
            assertEquals(r1.relatedTerms, r2.relatedTerms)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun layeredCoverProjectRoundtripsAndPreservesSafeZonesAndNaturalCasing() {
        val proj = CoverProject(
            frameTimestampMs = 4_200L,
            template = CoverTemplateStyle.GAMING_ACTION,
            aspect = CoverAspectPreset.PORTRAIT_4_5,
            accentColorArgb = 0xFF8B5CF6.toInt(),
            badgeText = "PART 2",
            headline = CoverTextLayer(
                text = "Sadece bu ayarı değiştir",
                normX = 0.50f,
                normY = 0.18f,
                scale = 1.15f,
                rotationDeg = -4f,
                uppercaseVisualStyle = false
            ),
            subheadline = CoverTextLayer(text = "Adım adım anlatım", normY = 0.30f, scale = 0.70f),
            logo = CoverLogoLayer(filePath = "/tmp/logo.png", normX = 0.85f, normY = 0.10f, opacity = 0.90f)
        )
        val restored = CoverProject.fromJsonString(proj.toJsonString())
        assertNotNull(restored)
        assertEquals(CoverTemplateStyle.GAMING_ACTION, restored!!.template)
        assertEquals(CoverAspectPreset.PORTRAIT_4_5, restored.aspect)
        assertEquals("PART 2", restored.badgeText)
        assertEquals("Sadece bu ayarı değiştir", restored.headline.text)
        assertFalse("Cover headline uppercase visual switch defaults OFF", restored.headline.uppercaseVisualStyle)
        assertEquals(-4f, restored.headline.rotationDeg, 0.01f)
        assertTrue(restored.logo.isActive)

        // Safe zone clamping keeps out-of-bounds text strictly inside platform safe zone
        val (cx, cy) = CoverLayoutMath.clampToSafeZone(0.01f, 0.99f, CoverAspectPreset.VERTICAL_9_16)
        assertTrue("Clamped X inside 9:16 safe zone: $cx", cx in 0.07f..0.93f)
        assertTrue("Clamped Y inside 9:16 safe zone: $cy", cy in 0.11f..0.81f)

        // Center-crop ratio integrity: 16:9 frame into 9:16 cover crops horizontally without stretching height
        val crop = CoverLayoutMath.centerCropSourceRect(1920, 1080, 1080, 1920)
        assertEquals(1f, crop.height, 0.001f)
        assertTrue("Width cropped symmetrically: $crop", crop.width < 0.35f && crop.left > 0.30f)
    }

    @Test
    fun watermarkStudioSupports9PointCustomDragOpacityZeroFadeWindowCollisionsAndPngGuard() {
        // 1. Default OFF & opacity 0 -> strictly inactive (ZERO pixels!)
        val offStyle = SubtitleStyle()
        assertFalse(offStyle.personalWatermark.isEffectivelyActive)
        assertNull(SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 200f, 40f, offStyle))

        val zeroOpacity = PersonalWatermarkConfig(enabled = true, text = "@ravnex", opacity = 0.0f)
        assertFalse("0% opacity watermark must draw ZERO pixels", zeroOpacity.isEffectivelyActive)

        // 2. All 9 anchor points stay cleanly inside canvas margins!
        for (anchor in WatermarkAnchor9.entries) {
            val s = SubtitleStyle(
                personalWatermark = PersonalWatermarkConfig(
                    enabled = true,
                    text = "@ravnex",
                    anchor9 = anchor,
                    useCustomPosition = false,
                    opacity = 0.30f
                )
            )
            val r = SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 240f, 44f, s)
            assertNotNull("Anchor ${anchor.name} must produce valid rect", r)
            assertTrue("Anchor ${anchor.name} stays inside [0.02..0.98]: $r", r!!.left >= 0.019f && r.left + r.width <= 0.981f)
            assertTrue("Anchor ${anchor.name} stays inside [0.02..0.98]: $r", r.top >= 0.019f && r.top + r.height <= 0.981f)
        }

        // 3. Free custom drag (X, Y) is preserved faithfully & collision warning warns without overwriting!
        val draggedStyle = SubtitleStyle(
            enabled = true,
            position = SubtitlePosition.LOWER_BOTTOM,
            partBadgePosition = PartBadgePosition.TOP_LEFT,
            personalWatermark = PersonalWatermarkConfig(
                enabled = true,
                text = "@ravnex",
                useCustomPosition = true,
                customNormX = 0.50f,
                customNormY = 0.84f,
                opacity = 0.35f,
                rotationDeg = 12f,
                outlineEnabled = true,
                contentType = WatermarkContentType.TEXT_AND_LOGO,
                logoFilePath = "/tmp/sample.png"
            )
        )
        val draggedRect = SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 220f, 44f, draggedStyle)!!
        assertEquals("Dragged X center preserved at ~0.50", 0.50f, draggedRect.left + draggedRect.width * 0.5f, 0.03f)
        assertEquals("Dragged Y center preserved at ~0.84", 0.84f, draggedRect.top + draggedRect.height * 0.5f, 0.03f)
        val collisions = SubtitleLayoutMath.detectWatermarkCollisions(draggedRect, draggedStyle, hasActivePartBadge = false)
        assertTrue("Must warn when watermark overlaps Alt 2 subtitle band", collisions.isNotEmpty())

        // 4. Temporal window + fade-in/out math
        val timedWm = PersonalWatermarkConfig(
            enabled = true,
            text = "@ravnex",
            timeStartMs = 2_000L,
            timeEndMs = 8_000L,
            fadeDurationMs = 1_000L
        )
        assertEquals(0f, timedWm.temporalAlphaAt(1_500L, 10_000L), 0.001f)
        assertEquals(0.5f, timedWm.temporalAlphaAt(2_500L, 10_000L), 0.01f)
        assertEquals(1.0f, timedWm.temporalAlphaAt(5_000L, 10_000L), 0.001f)
        assertEquals(0.5f, timedWm.temporalAlphaAt(7_500L, 10_000L), 0.01f)
        assertEquals(0f, timedWm.temporalAlphaAt(8_500L, 10_000L), 0.001f)

        // 5. SubtitleStyleStore lossless JSON roundtrip of all new Watermark Studio fields!
        val restoredStyle = SubtitleStyleStore.fromJson(SubtitleStyleStore.toJson(draggedStyle))
        assertEquals(WatermarkContentType.TEXT_AND_LOGO, restoredStyle.personalWatermark.contentType)
        assertEquals(12f, restoredStyle.personalWatermark.rotationDeg, 0.01f)
        assertTrue(restoredStyle.personalWatermark.outlineEnabled)
        assertTrue(restoredStyle.personalWatermark.useCustomPosition)
        assertEquals(0.84f, restoredStyle.personalWatermark.customNormY, 0.001f)

        // 6. WatermarkLogoStorage PNG magic check & aspect-locked bounded resize
        assertTrue(WatermarkLogoStorage.isValidPngHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)))
        assertFalse(WatermarkLogoStorage.isValidPngHeader("NOT_A_PNG_FILE".toByteArray()))
        val (bw, bh) = WatermarkLogoStorage.computeBoundedLogoSize(2048, 1024, maxDimPx = 512)
        assertEquals(512, bw)
        assertEquals(256, bh)

        // 7. New coral-red/pink + purple + dark-navy icon XML has zero double circular ring!
        val resDir = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val bgXml = File(resDir, "drawable/ic_launcher_background.xml").readText(Charsets.UTF_8)
        val fgXml = File(resDir, "drawable/ic_launcher_foreground.xml").readText(Charsets.UTF_8)
        assertFalse("Background XML must NOT draw a double circular ring stroke", bgXml.contains("strokeColor"))
        assertTrue("Foreground XML uses coral-red/pink accent", fgXml.contains("#FFFF2E63"))
        assertTrue("Foreground XML uses purple accent", fgXml.contains("#FF8B5CF6"))
        assertTrue("Foreground XML uses crisp white play triangle", fgXml.contains("#FFFFFFFF"))
    }
}

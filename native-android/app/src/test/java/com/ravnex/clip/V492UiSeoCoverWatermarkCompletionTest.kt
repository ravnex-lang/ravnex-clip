package com.ravnex.clip

import com.ravnex.clip.cover.CoverAspectPreset
import com.ravnex.clip.cover.CoverLayoutMath
import com.ravnex.clip.cover.CoverLogoLayer
import com.ravnex.clip.cover.CoverProject
import com.ravnex.clip.cover.CoverTemplateStyle
import com.ravnex.clip.cover.CoverTextLayer
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.PersonalWatermarkConfig
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.seo.SeoStudioEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * V4.9+ Completion (4.9.2) M3 Verification Suite (A07, A08, A11, A12):
 *  - 10-case SEO Studio quality & alternative angle diversity test across Turkish & English categories
 *  - 6 Cover Template styles + CoverProject v2 JSON round-trip (ML Kit Subject Separation) + WCAG 2.1 contrast math
 *  - Standalone Watermark independence when subtitles are OFF
 *  - 13-locale strings_studio.xml parity + strict strings.xml 74-key preservation invariant
 */
class V492UiSeoCoverWatermarkCompletionTest {

    @Test
    fun tenCaseSeoStudioQualityBenchmarkEnforcesNaturalCasingDiversityAndHonesty() {
        data class Case(val id: String, val title: String, val speech: String, val platform: TargetPlatform, val lang: LanguageOption)
        val cases = listOf(
            Case("c1", "Valorant Clutch Anı", "Sadece iki saniye kalmıştı ama bomba kurulumunu son anda durdurduk. Takım arkadaşım harika destek verdi.", TargetPlatform.YOUTUBE_SHORTS, LanguageOption.TURKISH),
            Case("c2", "Podcast Girişimcilik", "Yeni bir yazılım ürünü çıkarırken kullanıcı geri bildirimini ilk haftadan toplamak çok önemlidir. Plansız büyümek risklidir.", TargetPlatform.INSTAGRAM_REELS, LanguageOption.TURKISH),
            Case("c3", "Android 16 Performans İncelemesi", "POCO X8 Pro üzerinde donanım kodlayıcı ile 1080p 60 FPS video işleme çok hızlı çalışıyor. Pil tüketimi de dengeli.", TargetPlatform.YOUTUBE_LANDSCAPE, LanguageOption.TURKISH),
            Case("c4", "Evde Espresso Demleme", "Kahve çekirdeğini ince öğütmek ekstraksiyon dengesini doğrudan etkiler. Su sıcaklığı doksan üç derece olmalı.", TargetPlatform.TIKTOK, LanguageOption.TURKISH),
            Case("c5", "Yapay Zeka Kodlama İpucu", "Küçük testleri önce yazmak büyük mimari hataları erkenden yakalar. Otomasyon geliştirme hızını artırır.", TargetPlatform.YOUTUBE_SHORTS, LanguageOption.TURKISH),
            Case("c6", "Futbol Taktik Analizi", "Orta saha baskısı rakibin kanat geçişlerini tamamen kilitledi. İkinci yarıda tempo yükseldi.", TargetPlatform.FACEBOOK_REELS, LanguageOption.TURKISH),
            Case("c7", "Seyahat Vlog Kapadokya", "Sabah güneş doğarken balonların yükselişini izlemek unutulmaz bir manzaraydı. Hava oldukça serindi.", TargetPlatform.INSTAGRAM_FEED, LanguageOption.TURKISH),
            Case("c8", "Finans Tasarruf Planı", "Aylık bütçe takibi yapmak gereksiz abonelikleri fark etmenizi sağlar. Küçük birikimler zamanla büyür.", TargetPlatform.X_VIDEO, LanguageOption.TURKISH),
            Case("c9", "Local Whisper Offline ASR Demo", "Running quantized Whisper models locally on Android keeps your voice private and removes cloud wait times. Audio timing stays sharp.", TargetPlatform.YOUTUBE_SHORTS, LanguageOption.ENGLISH),
            Case("c10", "Camera Framing Tutorial", "Smooth tracking with a gentle deadzone prevents dizzy camera shake during podcasts. Always leave safe headroom above the speaker.", TargetPlatform.YOUTUBE_LANDSCAPE, LanguageOption.ENGLISH)
        )

        var passedCount = 0
        for ((idx, tc) in cases.withIndex()) {
            val clip = ClipCandidate(
                id = tc.id,
                index = idx + 1,
                title = tc.title,
                startMs = 0L,
                endMs = 28_000L,
                score = 84f,
                reason = "Konuşma zirvesi",
                selectionSource = "Test",
                subtitles = listOf(SubtitleCue(startMs = 0L, endMs = 28_000L, text = tc.speech))
            )
            val pkg = SeoGenerator.buildLocalFallback(clip, tc.platform, tc.lang, maxAlternatives = 5)
            val qc = SeoStudioEngine.validateSeoPackage(pkg, clip)
            assertTrue("Case ${tc.id} failed QC: ${qc.issues}", qc.passed)
            assertTrue("Case ${tc.id} should produce >= 3 distinct alternatives (got ${pkg.alternativeTitles.size})", pkg.alternativeTitles.size >= 3)
            assertFalse("Case ${tc.id} must not shout SADECE", pkg.primaryTitle.contains("SADECE"))
            val isYt = tc.platform == TargetPlatform.YOUTUBE_SHORTS || tc.platform == TargetPlatform.YOUTUBE_LANDSCAPE
            if (!isYt) {
                assertTrue("Non-YouTube platform ${tc.platform} must have empty youtubeTags", pkg.youtubeTags.isEmpty())
            } else {
                assertTrue("YouTube platform ${tc.platform} should include youtubeTags", pkg.youtubeTags.isNotEmpty())
            }
            passedCount++
        }
        assertEquals(10, passedCount)
    }

    @Test
    fun sixCoverTemplatesSubjectSeparationJsonRoundTripAndWcagContrastMath() {
        assertEquals(6, CoverTemplateStyle.entries.size)
        val ids = CoverTemplateStyle.entries.map { it.id }.toSet()
        assertTrue("clean_premium" in ids)
        assertTrue("gaming_action" in ids)
        assertTrue("cinematic_editorial" in ids)
        assertTrue("podcast_talk" in ids)
        assertTrue("education_tech" in ids)
        assertTrue("sports_dynamic" in ids)

        val project = CoverProject(
            frameTimestampMs = 4_200L,
            template = CoverTemplateStyle.PODCAST_TALK,
            aspect = CoverAspectPreset.VERTICAL_9_16,
            accentColorArgb = 0xFFFF2E63.toInt(),
            scrimIntensity = 0.62f,
            badgeText = "PART 2",
            headline = CoverTextLayer("Doğal Türkçe Kapak", normX = 0.50f, normY = 0.18f, scale = 1.15f),
            subheadline = CoverTextLayer("Özne ayrımı aktif", normX = 0.50f, normY = 0.30f, scale = 0.72f),
            logo = CoverLogoLayer("/tmp/logo.png", normX = 0.85f, normY = 0.10f, scale = 1.1f, opacity = 0.9f),
            subjectSeparationEnabled = true,
            backgroundBlurDimStrength = 0.70f
        )
        val parsed = CoverProject.fromJsonString(project.toJsonString())
        assertNotNull(parsed)
        assertEquals(CoverTemplateStyle.PODCAST_TALK, parsed!!.template)
        assertTrue(parsed.subjectSeparationEnabled)
        assertEquals(0.70f, parsed.backgroundBlurDimStrength, 0.001f)
        assertEquals("PART 2", parsed.badgeText)
        assertEquals("Doğal Türkçe Kapak", parsed.headline.text)

        // WCAG 2.1 contrast ratio math (pure Kotlin bit ops — zero Android Color stub issues!)
        val whiteOnDark = CoverLayoutMath.contrastRatio(0xFFFFFFFF.toInt(), 0xFF0B0D14.toInt())
        val whiteOnWhite = CoverLayoutMath.contrastRatio(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())
        assertTrue("White on studio dark should exceed WCAG AAA 7:1 (got $whiteOnDark)", whiteOnDark >= 15f)
        assertEquals(1.0f, whiteOnWhite, 0.01f)
        assertEquals(0xFF0E111B.toInt(), CoverLayoutMath.recommendedTextColorForLuminance(0.85f))
        assertEquals(0xFFFFFFFF.toInt(), CoverLayoutMath.recommendedTextColorForLuminance(0.10f))
    }

    @Test
    fun standaloneWatermarkWorksIndependentlyWhenSubtitlesAreOff() {
        val defaultStyle = SubtitleStyle()
        assertFalse("Personal watermark MUST default OFF", defaultStyle.personalWatermark.enabled)
        assertFalse("Personal watermark MUST default inactive", defaultStyle.personalWatermark.isEffectivelyActive)

        val subtitlesOffWithWatermark = SubtitleStyle(
            enabled = false,
            personalWatermark = PersonalWatermarkConfig(
                enabled = true,
                text = "@ravnex",
                opacity = 0.25f
            )
        )
        assertFalse(subtitlesOffWithWatermark.enabled)
        assertTrue("Watermark must stay active even when Subtitles are OFF", subtitlesOffWithWatermark.personalWatermark.isEffectivelyActive)
    }

    @Test
    fun thirteenLocaleStringsStudioParityAndStringsXml74KeyInvariantHold() {
        val resRoot = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("native-android/app/src/main/res")
        ).firstOrNull { it.isDirectory }
        assertNotNull("Could not locate res directory", resRoot)

        val locales = listOf(
            "values", "values-tr", "values-en-rUS", "values-en-rGB",
            "values-de", "values-fr", "values-es", "values-it",
            "values-ru", "values-ar", "values-ja", "values-ko", "values-zh-rCN"
        )

        fun readKeys(file: File): Set<String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            val out = LinkedHashSet<String>()
            for (i in 0 until nodes.length) {
                val n = nodes.item(i).attributes?.getNamedItem("name")?.nodeValue
                if (!n.isNullOrBlank()) out += n
            }
            return out
        }

        // 1. Existing strings.xml MUST stay at EXACTLY 74 keys!
        val baseStringsXml = File(resRoot, "values/strings.xml")
        assertEquals(74, readKeys(baseStringsXml).size)

        // 2. New strings_studio.xml MUST exist with identical keys across ALL 13 locales!
        val baseStudioKeys = readKeys(File(resRoot, "values/strings_studio.xml"))
        assertTrue("strings_studio.xml must define >= 20 keys", baseStudioKeys.size >= 20)
        for (loc in locales) {
            val f = File(resRoot, "$loc/strings_studio.xml")
            assertTrue("Missing $loc/strings_studio.xml", f.isFile)
            assertEquals("Key mismatch in $loc/strings_studio.xml", baseStudioKeys, readKeys(f))
        }
    }
}

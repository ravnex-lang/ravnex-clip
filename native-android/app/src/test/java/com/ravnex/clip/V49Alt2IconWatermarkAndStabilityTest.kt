package com.ravnex.clip

import android.graphics.Color
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.PartBadgePosition
import com.ravnex.clip.model.PersonalWatermarkConfig
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.WatermarkCorner
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.subtitle.FormatSafeArea
import com.ravnex.clip.subtitle.SavedSubtitlePreset
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleStyleStore
import com.ravnex.clip.video.MediaInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * V4.9 Regression Suite for:
 *  - §04 New Subtitle Position `LOWER_BOTTOM` (`Alt 2`) across 9:16, 4:5, 1:1, 16:9, 1080p & 4K, single/multi-line & dual bilingual
 *  - §08 Professional Adaptive Launcher Icon resources & AndroidManifest declarations
 *  - §09 Opt-in Personal Transparent Watermark (default OFF = zero draw, bounds, opacity, collision, persistence/backup)
 *  - §05 Persistence, Backup/Restore, 13-language XML parity, and V4.8 -> V4.9 lossless upgrade compatibility.
 */
class V49Alt2IconWatermarkAndStabilityTest {

    @Test
    fun alt2LowerBottomIsVisiblyLowerThanBottomInsideSafeAreaAcrossAllFormatsAndResolutions() {
        val canvases = listOf(
            "9:16 1080p" to (1080f to 1920f),
            "9:16 4K" to (2160f to 3840f),
            "4:5 1080p" to (1080f to 1350f),
            "1:1 1080p" to (1080f to 1080f),
            "16:9 1080p" to (1920f to 1080f),
            "16:9 4K" to (3840f to 2160f)
        )

        // Default SubtitleStyle position MUST remain BOTTOM (unchanged!)
        assertEquals(SubtitlePosition.BOTTOM, SubtitleStyle().position)

        for ((label, dims) in canvases) {
            val (w, h) = dims
            val safe = FormatSafeArea.forCanvas(w, h)
            val scale = SubtitleLayoutMath.shortEdgeScale(w, h)
            val lineH = 74f * scale
            val ascent = -54f * scale
            val descent = 14f * scale

            // Verify BOTTOM anchor stays 100% pixel-identical to V4.8!
            if (label.startsWith("9:16")) {
                assertEquals(0.82f, safe.bottomAnchorFraction, 0.0001f)
                assertEquals(0.865f, safe.lowerBottomAnchorFraction, 0.0001f)
            }

            // Test single-line, 2-line, AND dual bilingual blocks!
            val blockCases = listOf(
                listOf("Tek satır altyazı") to emptyList(),
                listOf("Birinci uzun Türkçe satır", "İkinci dengeli satır") to emptyList(),
                listOf("Orijinal Türkçe satır") to listOf("Translated English subtitle line")
            )
            for ((prim, sec) in blockCases) {
                val bottomLines = SubtitleLayoutMath.computeCenteredLines(
                    primaryLines = prim,
                    secondaryLines = sec,
                    canvasWidth = w,
                    canvasHeight = h,
                    position = SubtitlePosition.BOTTOM,
                    lineHeight = lineH,
                    ascent = ascent,
                    descent = descent
                ) { txt, _ -> txt.length * 24f * scale }

                val alt2Lines = SubtitleLayoutMath.computeCenteredLines(
                    primaryLines = prim,
                    secondaryLines = sec,
                    canvasWidth = w,
                    canvasHeight = h,
                    position = SubtitlePosition.LOWER_BOTTOM,
                    lineHeight = lineH,
                    ascent = ascent,
                    descent = descent
                ) { txt, _ -> txt.length * 24f * scale }

                assertEquals(bottomLines.size, alt2Lines.size)
                val bottomTop = bottomLines.first().topY
                val alt2Top = alt2Lines.first().topY
                val alt2Bottom = alt2Lines.last().topY + alt2Lines.last().lineHeight
                val clampPad = h * safe.verticalEdgeClampFraction

                // 1. Alt 2 MUST be strictly lower (larger Y) than standard Alt (`BOTTOM`)!
                val deltaFraction = (alt2Top - bottomTop) / h
                assertTrue(
                    "[$label] Alt 2 must be visibly lower than BOTTOM (deltaFrac=$deltaFraction)",
                    deltaFraction in 0.025f..0.060f
                )
                // 2. Alt 2 MUST stay strictly inside canvas safe margins (never clipped at bottom!)
                assertTrue("[$label] Alt 2 top must stay inside top clamp", alt2Top >= clampPad - 1f)
                assertTrue(
                    "[$label] Alt 2 bottom ($alt2Bottom) must stay inside safe bottom clamp (${h - clampPad + 1f})",
                    alt2Bottom <= (h - clampPad + 1f)
                )
            }
        }

        // Verify ALL 26 subtitle presets preserve LOWER_BOTTOM cleanly when switching presets!
        val alt2Style = SubtitleStyle(position = SubtitlePosition.LOWER_BOTTOM)
        for (preset in SubtitlePreset.entries) {
            assertEquals(
                "Preset ${preset.name} must preserve LOWER_BOTTOM position!",
                SubtitlePosition.LOWER_BOTTOM,
                alt2Style.withPreset(preset).position
            )
        }

        // Verify embedded source bottom-subtitle collision shifts LOWER_BOTTOM safely unless manually locked!
        val (shiftedStyle, note) = SubtitleLayoutMath.resolveBurnedTextSafeStyle(
            style = SubtitleStyle(position = SubtitlePosition.LOWER_BOTTOM, avoidEmbeddedSubtitles = true),
            detectedZone = MediaInspector.BurnedTextZone.BOTTOM
        )
        assertNotNull("Embedded bottom text should shift auto LOWER_BOTTOM", shiftedStyle.customVerticalY)
        assertNotNull(note)
        val (lockedStyle, lockedNote) = SubtitleLayoutMath.resolveBurnedTextSafeStyle(
            style = SubtitleStyle(position = SubtitlePosition.LOWER_BOTTOM, customVerticalY = 0.86f, avoidEmbeddedSubtitles = true),
            detectedZone = MediaInspector.BurnedTextZone.BOTTOM
        )
        assertEquals(0.86f, lockedStyle.customVerticalY!!, 0.0001f)
        assertNull("User-locked vertical Y must never be overridden", lockedNote)
    }

    @Test
    fun personalWatermarkIsOffByDefaultDrawsNothingWhenEmptyAndStaysInsideSafeMarginsWhenEnabled() {
        // 1. Strictly OFF by default -> ZERO draw!
        val defaultStyle = SubtitleStyle()
        assertFalse("Personal watermark MUST be OFF by default!", defaultStyle.personalWatermark.enabled)
        assertEquals("", defaultStyle.personalWatermark.text)
        assertFalse(defaultStyle.personalWatermark.isEffectivelyActive)
        assertNull(
            "Disabled default watermark must produce null rect (ZERO pixels drawn)!",
            SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 200f, 40f, defaultStyle)
        )

        // 2. Enabled with blank/whitespace text -> STILL draws NOTHING!
        val blankEnabled = defaultStyle.copy(personalWatermark = PersonalWatermarkConfig(enabled = true, text = "   \n  "))
        assertFalse(blankEnabled.personalWatermark.isEffectivelyActive)
        assertNull(SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 200f, 40f, blankEnabled))

        // 3. Enabled with Turkish Unicode handle -> respects max length 32, opacity clamp [0.10..0.40], all 4 corners!
        val longText = "@ŞebnemÖztürkİçerikÜreticisiÇokUzunKanalAdı12345"
        val wmCfg = PersonalWatermarkConfig(enabled = true, text = longText, corner = WatermarkCorner.TOP_RIGHT, opacity = 0.22f)
        assertEquals(32, wmCfg.sanitizedText.length)
        assertTrue(wmCfg.sanitizedText.startsWith("@ŞebnemÖztürk"))

        for (corner in WatermarkCorner.entries) {
            val st = defaultStyle.copy(
                personalWatermark = wmCfg.copy(corner = corner),
                partBadgePosition = PartBadgePosition.TOP_LEFT
            )
            val rect = SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 240f, 38f, st, hasActivePartBadge = false)
            assertNotNull("Active watermark on $corner must have valid rect", rect)
            assertTrue(rect!!.left >= 0.02f && rect.left + rect.width <= 0.98f)
            assertTrue(rect.top >= 0.02f && rect.top + rect.height <= 0.98f)
            when (corner) {
                WatermarkCorner.TOP_LEFT -> {
                    assertTrue(rect.left < 0.15f && rect.top < 0.15f)
                }
                WatermarkCorner.TOP_RIGHT -> {
                    assertTrue(rect.left + rect.width > 0.85f && rect.top < 0.15f)
                }
                WatermarkCorner.BOTTOM_LEFT -> {
                    assertTrue(rect.left < 0.15f && rect.top + rect.height > 0.85f)
                }
                WatermarkCorner.BOTTOM_RIGHT -> {
                    assertTrue(rect.left + rect.width > 0.85f && rect.top + rect.height > 0.85f)
                }
            }
        }

        // 4. Collision avoidance with active Part badge on the SAME corner (TOP_LEFT): watermark shifts cleanly below badge!
        val sameCornerStyle = defaultStyle.copy(
            partBadgePosition = PartBadgePosition.TOP_LEFT,
            personalWatermark = PersonalWatermarkConfig(enabled = true, text = "@benimkanalim", corner = WatermarkCorner.TOP_LEFT)
        )
        val rectWithoutPart = SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 220f, 36f, sameCornerStyle, hasActivePartBadge = false)!!
        val rectWithPart = SubtitleLayoutMath.computePersonalWatermarkRect(1080f, 1920f, 220f, 36f, sameCornerStyle, hasActivePartBadge = true)!!
        assertTrue(
            "When Part badge occupies TOP_LEFT, watermark must shift cleanly below Part badge (${rectWithPart.top} > ${rectWithoutPart.top})",
            rectWithPart.top > rectWithoutPart.top + 0.04f
        )

        // Suggested non-colliding corner avoids TOP_LEFT when Part badge is on TOP_LEFT!
        assertEquals(
            WatermarkCorner.TOP_RIGHT,
            SubtitleLayoutMath.suggestNonCollidingWatermarkCorner(sameCornerStyle, hasActivePartBadge = true)
        )
    }

    @Test
    fun alt2WatermarkAndProvenancePersistLosslesslyAcrossPrefsHistoryAndBackup() {
        val customStyle = SubtitleStyle(
            position = SubtitlePosition.LOWER_BOTTOM,
            personalWatermark = PersonalWatermarkConfig(
                enabled = true,
                text = "@ravnex_kisisel",
                corner = WatermarkCorner.BOTTOM_RIGHT,
                sizeScale = 1.15f,
                opacity = 0.25f,
                colorArgb = Color.rgb(215, 224, 238),
                shadowEnabled = false
            )
        )
        val cfg = ExportConfig(subtitleStyle = customStyle)

        // 1. SubtitleStyleStore JSON round-trip
        val styleRestored = SubtitleStyleStore.fromJson(SubtitleStyleStore.toJson(customStyle))
        assertEquals(SubtitlePosition.LOWER_BOTTOM, styleRestored.position)
        assertTrue(styleRestored.personalWatermark.enabled)
        assertEquals("@ravnex_kisisel", styleRestored.personalWatermark.text)
        assertEquals(WatermarkCorner.BOTTOM_RIGHT, styleRestored.personalWatermark.corner)
        assertEquals(1.15f, styleRestored.personalWatermark.sizeScale, 0.001f)
        assertEquals(0.25f, styleRestored.personalWatermark.opacity, 0.001f)
        assertFalse(styleRestored.personalWatermark.shadowEnabled)

        // 2. StudioPreferencesStore JSON round-trip (preserving CURRENT_SCHEMA_VERSION == 7!)
        val prefsJson = StudioPreferencesStore.toJson(cfg)
        assertEquals(7, StudioPreferencesStore.CURRENT_SCHEMA_VERSION)
        assertEquals(9, prefsJson.optInt("prefsMinorVersion"))
        val cfgRestored = StudioPreferencesStore.fromJson(prefsJson)
        assertEquals(SubtitlePosition.LOWER_BOTTOM, cfgRestored.subtitleStyle.position)
        assertEquals("@ravnex_kisisel", cfgRestored.subtitleStyle.personalWatermark.text)

        // 3. JobHistoryStore + BackupRestoreManager round-trip (including cue provenance & timing offset!)
        val clip = ClipCandidate(
            id = "clip_persist_v49",
            jobId = "job_persist_v49",
            sourceFingerprint = "fp_persist_abc",
            index = 1,
            title = "Persist Test",
            startMs = 5_000L,
            endMs = 20_000L,
            score = 88f,
            reason = "test",
            selectionSource = "test",
            subtitleStyle = customStyle,
            subtitleProvenanceHash = "prov_hash_123456",
            subtitleTimingOffsetMs = -200L,
            subtitleProvenanceNote = "Doğrulandı ✓ (1 satır)",
            subtitles = listOf(
                SubtitleCue(
                    id = "c_1",
                    startMs = 500L,
                    endMs = 3_000L,
                    text = "Test satırı",
                    sourceFingerprint = "fp_persist_abc",
                    originCueId = "orig_c_1"
                )
            )
        )
        val job = JobRecord(
            jobId = "job_persist_v49",
            createdAtMs = 1_765_000_000_000L,
            sourceFingerprint = "fp_persist_abc",
            sourceDisplayName = "test.mp4",
            sourceDurationMs = 60_000L,
            sourceResolution = "1920×1080",
            sourceFps = 30f,
            platform = TargetPlatform.YOUTUBE_SHORTS,
            clips = listOf(clip),
            completed = true
        )
        val backupJson = BackupRestoreManager.buildBackupJson(
            jobs = listOf(job),
            customPresets = listOf(SavedSubtitlePreset("Alt2 Stilim", customStyle)),
            studioConfig = cfg
        )
        assertFalse("Backup MUST NEVER contain API keys!", backupJson.contains("gsk_"))
        val parsedBackup = BackupRestoreManager.parseBackupJsonV5(backupJson)
        val restoredClip = parsedBackup.jobs.first().clips.first()
        assertEquals(SubtitlePosition.LOWER_BOTTOM, restoredClip.subtitleStyle.position)
        assertEquals("@ravnex_kisisel", restoredClip.subtitleStyle.personalWatermark.text)
        assertEquals("prov_hash_123456", restoredClip.subtitleProvenanceHash)
        assertEquals(-200L, restoredClip.subtitleTimingOffsetMs)
        assertEquals("orig_c_1", restoredClip.subtitles.first().originCueId)
        assertEquals("fp_persist_abc", restoredClip.subtitles.first().sourceFingerprint)
        assertEquals(SubtitlePosition.LOWER_BOTTOM, parsedBackup.customPresets.first().style.position)
        assertEquals(SubtitlePosition.LOWER_BOTTOM, parsedBackup.studioConfig!!.subtitleStyle.position)

        // 4. V4.8 backwards compatibility: old JSON WITHOUT personalWatermark defaults cleanly to OFF!
        val legacyStyleJson = SubtitleStyleStore.toJson(SubtitleStyle()).apply { remove("personalWatermark") }
        val migratedLegacy = SubtitleStyleStore.fromJson(legacyStyleJson)
        assertFalse(migratedLegacy.personalWatermark.enabled)
        assertEquals("", migratedLegacy.personalWatermark.text)
        assertEquals(SubtitlePosition.BOTTOM, migratedLegacy.position)
    }

    @Test
    fun launcherIconResourcesAndManifestWiringAnd13LanguageStringParityAreComplete() {
        val mainDir = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val manifest = File(mainDir, "AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue("AndroidManifest must declare android:icon=@mipmap/ic_launcher", manifest.contains("android:icon=\"@mipmap/ic_launcher\""))
        assertTrue("AndroidManifest must declare android:roundIcon=@mipmap/ic_launcher_round", manifest.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""))
        assertTrue("App label must remain @string/app_name", manifest.contains("android:label=\"@string/app_name\""))

        val resDir = File(mainDir, "res")
        val requiredXmls = listOf(
            "drawable/ic_launcher_background.xml",
            "drawable/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml",
            "mipmap-anydpi-v26/ic_launcher.xml",
            "mipmap-anydpi-v26/ic_launcher_round.xml"
        )
        for (rel in requiredXmls) {
            val f = File(resDir, rel)
            assertTrue("Missing launcher resource: $rel", f.isFile && f.length() > 120L)
        }

        // Verify all 5 density fallback mipmaps exist and have real PNG signatures!
        val densities = listOf("mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi")
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (d in densities) {
            for (name in listOf("ic_launcher.png", "ic_launcher_round.png")) {
                val f = File(resDir, "$d/$name")
                assertTrue("Missing fallback mipmap PNG: $d/$name", f.isFile && f.length() > 500L)
                val header = f.inputStream().use { ins -> ByteArray(8).also { ins.read(it) } }
                assertTrue("Invalid PNG header on $d/$name", header.contentEquals(pngMagic))
            }
        }

        // Verify 13-language strings.xml strict key parity including V4.9 Alt 2 & Watermark keys!
        val locales = listOf(
            "values", "values-tr", "values-en-rUS", "values-en-rGB", "values-de", "values-fr",
            "values-es", "values-it", "values-ru", "values-ar", "values-ja", "values-ko", "values-zh-rCN"
        )
        val dbf = DocumentBuilderFactory.newInstance()
        var baseKeys: Set<String>? = null
        for (loc in locales) {
            val xml = File(resDir, "$loc/strings.xml")
            assertTrue("Missing $loc/strings.xml", xml.isFile)
            val doc = dbf.newDocumentBuilder().parse(xml)
            val nodes = doc.getElementsByTagName("string")
            val keys = (0 until nodes.length).map { nodes.item(it).attributes.getNamedItem("name").nodeValue }.toSet()
            assertTrue("$loc missing sub_pos_lower_bottom", "sub_pos_lower_bottom" in keys)
            assertTrue("$loc missing personal_watermark_title", "personal_watermark_title" in keys)
            if (baseKeys == null) {
                baseKeys = keys
            } else {
                assertEquals("Key mismatch in $loc/strings.xml", baseKeys, keys)
            }
        }
        assertEquals(74, baseKeys!!.size)
    }
}

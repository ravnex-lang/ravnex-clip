package com.ravnex.clip.ml

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ravnex.clip.director.OcrBoxSample
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.video.MediaInspector
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Timestamped visual OCR event (score change, kill feed, victory/defeat banner, slide transition). */
data class OcrTimelineEvent(
    val ptsUs: Long,
    val eventType: String,
    val label: String,
    val weight: Float
)

/** Summary of multi-frame OCR signals across a source video or clip window. */
data class OcrSceneSummary(
    val hudScore: Float,
    val slideOrScreenScore: Float,
    val hudProtectedRects: List<NormalizedCropRect>,
    val burnedSubtitleZone: MediaInspector.BurnedTextZone,
    val events: List<OcrTimelineEvent>,
    val glossaryTerms: List<String>,
    val summaryReason: String,
    /** V4.7 Exact detected vertical band boxes of embedded source subtitles (100% on-device). */
    val embeddedSubtitleBoxes: List<NormalizedCropRect> = emptyList()
)

/**
 * On-Device Offline OCR Engine powered by ML Kit Text Recognition v2 (`com.google.mlkit:text-recognition:16.0.1`).
 * Reuses the existing ML Kit runtime (zero extra neural engine bloat) to detect:
 *  - Gaming HUD indicators (HP, ammo, timer, FPS, K/D, minimap labels, scoreboards, victory/defeat banners)
 *  - Education/Screen/IDE slide text density & protected display boxes
 *  - Burned-in lower-third / upper-third / mid-frame subtitles for zero-collision subtitle placement
 *  - On-screen proper nouns & technical terms (e.g. "Tor", "VPN", game/character names) for context-aware subtitle polish!
 */
object OnDeviceOcrEngine {

    private val lock = Any()

    @Volatile
    private var recognizer: TextRecognizer? = null

    private fun getOrCreateRecognizer(): TextRecognizer {
        recognizer?.let { return it }
        synchronized(lock) {
            recognizer?.let { return it }
            val created = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer = created
            return created
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching { recognizer?.close() }
            recognizer = null
        }
    }

    /** Runs offline ML Kit Latin OCR on a single upright Bitmap, returning normalized `[0..1]` text boxes. */
    fun recognizeBitmap(bitmap: Bitmap, timeoutMs: Long = 2_500L): List<OcrBoxSample> {
        if (bitmap.width < 32 || bitmap.height < 32) return emptyList()
        return runCatching {
            val client = getOrCreateRecognizer()
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(client.process(image), timeoutMs, TimeUnit.MILLISECONDS)
            val w = bitmap.width.toFloat().coerceAtLeast(1f)
            val h = bitmap.height.toFloat().coerceAtLeast(1f)
            val out = mutableListOf<OcrBoxSample>()
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val txt = line.text.trim()
                    val box = line.boundingBox ?: continue
                    if (txt.isEmpty()) continue
                    val l = (box.left / w).coerceIn(0f, 0.99f)
                    val t = (box.top / h).coerceIn(0f, 0.99f)
                    val bw = (box.width() / w).coerceIn(0.01f, 1f - l)
                    val bh = (box.height() / h).coerceIn(0.01f, 1f - t)
                    out += OcrBoxSample(txt, l, t, bw, bh)
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    // Pure-Kotlin OCR Signal Analyzer (100% JVM unit-testable!)

    private val GAMING_HUD_TOKENS = setOf(
        "hp", "mp", "xp", "fps", "ping", "ms", "lvl", "level", "ammo", "shield", "armor",
        "kill", "kills", "eliminated", "knocked", "assist", "headshot", "victory", "defeat",
        "win", "winner", "round", "match", "score", "wave", "combo", "ace", "clutch",
        "alive", "remaining", "zone", "storm", "ult", "ready", "reload", "respawn", "ko",
        "k/d", "kda", "gold", "mana", "stamina", "boost", "nitro", "lap", "pos", "km/h", "mph"
    )

    private val EVENT_BANNER_REGEX = Regex(
        """(?i)\b(victory|defeat|eliminated|knocked|headshot|double kill|triple kill|ace|clutch|winner|goal|checkmate|ko|level up|mission complete|zafer|yenilgi|kazandın)\b"""
    )
    private val HUD_NUMERIC_COUNTER_REGEX = Regex("""^\d{1,3}\s*/\s*\d{1,3}$|^\d{1,2}:\d{2}$|^\d+\s?(hp|fps|ms|km/h|mph|xp)$""", RegexOption.IGNORE_CASE)
    private val EDUCATION_UI_TOKENS = setOf(
        "chapter", "lesson", "step", "slide", "function", "class", "import", "return",
        "const", "def", "public", "private", "http", "https", "terminal", "readme",
        "ders", "bölüm", "adım", "örnek", "özet", "kaynak", "ekran", "ayarlar"
    )
    private val PROPER_NOUN_TOKEN_REGEX = Regex("""\b[A-ZÇĞİÖŞÜ][A-Za-zÇĞİÖŞÜçğıöşü0-9+\-]{1,22}\b|\b[A-Z0-9]{2,8}\b""")

    /**
     * Pure-Kotlin helper extracting persistent centered embedded-subtitle bounding boxes across OCR frames.
     * Distinguishes real burned-in subtitles (centered wide multi-word lines appearing across >= 35% of frames)
     * from corner watermarks, gaming HUD numbers, or single-frame title cards.
     */
    fun detectEmbeddedSubtitleBand(frames: List<Pair<Long, List<OcrBoxSample>>>): List<NormalizedCropRect> {
        if (frames.isEmpty()) return emptyList()
        val bottomBoxes = mutableListOf<OcrBoxSample>()
        val topBoxes = mutableListOf<OcrBoxSample>()
        var bottomFrames = 0
        var topFrames = 0

        for ((_, boxes) in frames) {
            var hitBottom = false
            var hitTop = false
            for (box in boxes) {
                val wordCount = box.text.trim().split(Regex("\\s+")).size
                val isCenteredWide = wordCount >= 2 && box.centerX in 0.25f..0.75f && box.width >= 0.20f && box.height <= 0.16f
                if (!isCenteredWide) continue
                if (box.centerY in 0.66f..0.95f) {
                    bottomBoxes += box
                    hitBottom = true
                } else if (box.centerY in 0.05f..0.28f) {
                    topBoxes += box
                    hitTop = true
                }
            }
            if (hitBottom) bottomFrames++
            if (hitTop) topFrames++
        }

        val frameCount = frames.size.toFloat().coerceAtLeast(1f)
        val out = mutableListOf<NormalizedCropRect>()
        if (bottomBoxes.isNotEmpty() && bottomFrames.toFloat() / frameCount >= 0.35f) {
            val l = bottomBoxes.minOf { it.left }.coerceIn(0f, 0.90f)
            val t = bottomBoxes.minOf { it.top }.coerceIn(0f, 0.92f)
            val r = bottomBoxes.maxOf { it.right }.coerceIn(l + 0.08f, 1f)
            val b = bottomBoxes.maxOf { it.bottom }.coerceIn(t + 0.04f, 1f)
            out += NormalizedCropRect(l, t, r - l, b - t)
        }
        if (topBoxes.isNotEmpty() && topFrames.toFloat() / frameCount >= 0.35f) {
            val l = topBoxes.minOf { it.left }.coerceIn(0f, 0.90f)
            val t = topBoxes.minOf { it.top }.coerceIn(0f, 0.92f)
            val r = topBoxes.maxOf { it.right }.coerceIn(l + 0.08f, 1f)
            val b = topBoxes.maxOf { it.bottom }.coerceIn(t + 0.04f, 1f)
            out += NormalizedCropRect(l, t, r - l, b - t)
        }
        return out
    }

    /**
     * Evaluates multi-frame OCR observations to quantify gaming HUD probability, slide/tutorial probability,
     * HUD safe zones, burned-in subtitle bands, temporal highlight events, and on-screen proper nouns.
     */
    fun analyzeFrames(frames: List<Pair<Long, List<OcrBoxSample>>>): OcrSceneSummary {
        if (frames.isEmpty()) {
            return OcrSceneSummary(0f, 0f, emptyList(), MediaInspector.BurnedTextZone.NONE, emptyList(), emptyList(), "OCR verisi yok", emptyList())
        }

        var hudKeywordHits = 0
        var edgeCounterHits = 0
        var eduHits = 0
        var totalLines = 0
        var bottomSubFrames = 0
        var topSubFrames = 0

        val hudBuckets = HashMap<String, MutableList<OcrBoxSample>>()
        val termFreq = HashMap<String, Int>()
        val events = mutableListOf<OcrTimelineEvent>()
        var prevNormalizedTexts = emptySet<String>()
        var prevNumericSignature = ""

        for ((ptsUs, boxes) in frames) {
            totalLines += boxes.size
            val curNormTexts = HashSet<String>()
            val curNums = StringBuilder()
            var hasBottomWideLine = false
            var hasTopWideLine = false

            for (box in boxes) {
                val lower = box.text.lowercase()
                val words = lower.split(Regex("[^a-z0-9çğıöşü/]+")).filter { it.isNotEmpty() }
                curNormTexts += lower

                val inEdgeBand = box.top <= 0.22f || box.bottom >= 0.78f || box.left <= 0.22f || box.right >= 0.78f
                val isHudKeyword = words.any { it in GAMING_HUD_TOKENS }
                val isHudCounter = HUD_NUMERIC_COUNTER_REGEX.matches(box.text.trim())

                if (isHudKeyword) hudKeywordHits++
                if (inEdgeBand && (isHudCounter || isHudKeyword || (box.text.length <= 12 && box.text.any { it.isDigit() }))) {
                    edgeCounterHits++
                    val bucketKey = "${(box.centerX * 5).toInt()}_${(box.centerY * 5).toInt()}"
                    hudBuckets.getOrPut(bucketKey) { mutableListOf() } += box
                    curNums.append(box.text).append('|')
                }
                if (words.any { it in EDUCATION_UI_TOKENS }) {
                    eduHits++
                }

                // Detect burned-in lower-third / upper-third subtitles (centered wide multi-word text!)
                val wordCount = box.text.trim().split(Regex("\\s+")).size
                if (wordCount >= 3 && box.centerX in 0.28f..0.72f && box.width >= 0.24f) {
                    if (box.centerY in 0.70f..0.95f) hasBottomWideLine = true
                    if (box.centerY in 0.05f..0.24f) hasTopWideLine = true
                }

                // Detect major game/broadcast banner events (kill/victory/goal/checkmate)
                val bannerMatch = EVENT_BANNER_REGEX.find(box.text)
                if (bannerMatch != null && lower !in prevNormalizedTexts) {
                    events += OcrTimelineEvent(
                        ptsUs = ptsUs,
                        eventType = "OCR_BANNER",
                        label = bannerMatch.value.uppercase(),
                        weight = 1.0f
                    )
                }

                // Collect on-screen technical terms / proper nouns for Tor/Thor-style subtitle disambiguation
                // V4.9+ Bug C fix: NEVER add common Turkish/English words or shouting ALL-CAPS banners ("SADECE", "HEMEN", "ONLY")!
                for (m in PROPER_NOUN_TOKEN_REGEX.findAll(box.text)) {
                    val tok = m.value.trim()
                    if (tok.length < 2) continue
                    if (com.ravnex.clip.seo.TurkishCasing.isCommonDictionaryWord(tok)) continue
                    val letters = tok.filter { it.isLetter() }
                    val isAllUpper = letters.length >= 2 && letters.all { it.isUpperCase() }
                    if (isAllUpper && !com.ravnex.clip.seo.TurkishCasing.isLegitimateAllCapsToken(tok)) continue
                    termFreq[tok] = (termFreq[tok] ?: 0) + 1
                }
            }

            if (hasBottomWideLine) bottomSubFrames++
            if (hasTopWideLine) topSubFrames++

            val numSig = curNums.toString()
            if (prevNumericSignature.isNotEmpty() && numSig.isNotEmpty() && numSig != prevNumericSignature &&
                abs(numSig.length - prevNumericSignature.length) <= 12
            ) {
                events += OcrTimelineEvent(
                    ptsUs = ptsUs,
                    eventType = "HUD_SCORE_DELTA",
                    label = "HUD/Skor Değişimi",
                    weight = 0.65f
                )
            }
            if (prevNormalizedTexts.isNotEmpty() && curNormTexts.isNotEmpty()) {
                val overlap = curNormTexts.intersect(prevNormalizedTexts).size.toFloat() / maxOf(curNormTexts.size, prevNormalizedTexts.size)
                if (overlap < 0.25f && curNormTexts.size >= 3 && eduHits > 0) {
                    events += OcrTimelineEvent(
                        ptsUs = ptsUs,
                        eventType = "SLIDE_CHANGE",
                        label = "Slayt/Ekran Geçişi",
                        weight = 0.70f
                    )
                }
            }
            prevNormalizedTexts = curNormTexts
            prevNumericSignature = numSig
        }

        val frameCount = frames.size.toFloat().coerceAtLeast(1f)
        val persistentHudRects = hudBuckets.values
            .filter { it.size.toFloat() / frameCount >= 0.35f }
            .map { group ->
                val l = group.minOf { it.left }.coerceIn(0f, 0.96f)
                val t = group.minOf { it.top }.coerceIn(0f, 0.96f)
                val r = group.maxOf { it.right }.coerceIn(l + 0.04f, 1f)
                val b = group.maxOf { it.bottom }.coerceIn(t + 0.04f, 1f)
                NormalizedCropRect(l, t, r - l, b - t)
            }

        val hudScore = (
            (hudKeywordHits.toFloat() / frameCount * 0.45f).coerceAtMost(0.50f) +
                (edgeCounterHits.toFloat() / (frameCount * 2f) * 0.35f).coerceAtMost(0.35f) +
                (persistentHudRects.size * 0.14f).coerceAtMost(0.35f)
            ).coerceIn(0f, 1f)

        val avgLinesPerFrame = totalLines.toFloat() / frameCount
        val slideScore = (
            (eduHits.toFloat() / frameCount * 0.42f).coerceAtMost(0.55f) +
                (if (avgLinesPerFrame >= 4.5f && hudScore < 0.35f) 0.38f else 0f)
            ).coerceIn(0f, 1f)

        val embeddedBoxes = detectEmbeddedSubtitleBand(frames)
        val burnedZone = when {
            bottomSubFrames.toFloat() / frameCount >= 0.35f || embeddedBoxes.any { it.top >= 0.60f } -> MediaInspector.BurnedTextZone.BOTTOM
            topSubFrames.toFloat() / frameCount >= 0.35f || embeddedBoxes.any { it.top + it.height <= 0.32f } -> MediaInspector.BurnedTextZone.TOP
            else -> MediaInspector.BurnedTextZone.NONE
        }

        val glossaryTerms = termFreq.entries
            .filter { entry ->
                val k = entry.key
                !com.ravnex.clip.seo.TurkishCasing.isCommonDictionaryWord(k) && (
                    entry.value >= 2 ||
                        com.ravnex.clip.seo.TurkishCasing.isLegitimateAllCapsToken(k)
                    )
            }
            .sortedByDescending { it.value }
            .take(18)
            .map { it.key }

        return OcrSceneSummary(
            hudScore = hudScore,
            slideOrScreenScore = slideScore,
            hudProtectedRects = persistentHudRects,
            burnedSubtitleZone = burnedZone,
            events = events.take(40),
            glossaryTerms = glossaryTerms,
            summaryReason = "OCR(hud=${"%.2f".format(hudScore)}, slide=${"%.2f".format(slideScore)}, events=${events.size}, terms=${glossaryTerms.size})",
            embeddedSubtitleBoxes = embeddedBoxes
        )
    }
}

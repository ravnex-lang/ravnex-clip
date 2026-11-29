package com.ravnex.clip.director

import com.ravnex.clip.ml.OcrSceneSummary
import com.ravnex.clip.ml.OnDeviceOcrEngine
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.VideoContentType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Fine-grained content category produced by V4.5+ visual + temporal + OCR + audio ContentClassifier. */
enum class DetailedContentCategory(val id: String, val uiType: VideoContentType, val labelTr: String) {
    GAMING_WITH_FACECAM("gaming_facecam", VideoContentType.GAMING, "Oyun + Yüz Kamerası"),
    GAMING("gaming", VideoContentType.GAMING, "Oyun / Oynanış"),
    PODCAST("podcast", VideoContentType.PODCAST_INTERVIEW, "Podcast / Röportaj"),
    INTERVIEW("interview", VideoContentType.PODCAST_INTERVIEW, "Röportaj / Söyleşi"),
    ENTERTAINMENT_MULTI("entertainment", VideoContentType.ENTERTAINMENT_MULTI, "Eğlence / Çok Kişili"),
    FILM("film", VideoContentType.ENTERTAINMENT_MULTI, "Film / Dizi / Sinema"),
    EDUCATION_SCREEN("education_screen", VideoContentType.EDUCATION, "Eğitim / Ekran Kaydı"),
    VLOG("vlog", VideoContentType.VLOG, "Vlog / Tek Konuşmacı"),
    MUSIC_OTHER("music_other", VideoContentType.AUTO, "Müzik / Genel"),
    UNKNOWN_MIXED("unknown_mixed", VideoContentType.AUTO, "Karma / Belirsiz")
}

/**
 * Calibrated visual+temporal+OCR+audio classification result for either a whole source video or a single segment.
 */
data class ContentClassificationResult(
    val category: DetailedContentCategory,
    val resolvedUiContentType: VideoContentType,
    val confidence: Float,
    val scoresByCategory: Map<DetailedContentCategory, Float>,
    val webcamRoi: WebcamOverlayRoi?,
    val hudScore: Float,
    val hudProtectedRects: List<NormalizedCropRect>,
    val detectedSpeakerCount: Int,
    val ocrSummary: OcrSceneSummary,
    val evidenceSummaryTr: String,
    val isLowConfidence: Boolean = confidence < 0.55f
)

/**
 * V4.5+ True Visual + Temporal + OCR + Audio ContentClassifier (§5.B & §17.A).
 *
 * Replaces the old filename-only `inferContentType`:
 *  - Primary signals: visual webcam overlay evidence, synthetic/HUD pixel & OCR evidence,
 *    global motion dynamics, face count/scale geometry, shot cut cadence, and speech/ASR structure.
 *  - Filename is strictly a weak tie-breaker (`<= 0.08` weight) — a gameplay video named `5268.mp4`
 *    or `VID_20261129.mp4` classifies accurately as `GAMING_WITH_FACECAM` or `GAMING` purely from pixels & OCR!
 *  - Supports both full-source pre-analysis and per-shot/segment classification so mixed videos
 *    (e.g. full-screen streamer intro -> gameplay+facecam -> cutscene) never stay locked in one wrong mode!
 */
object ContentClassifier {

    /**
     * Classifies a video or segment from multi-timestamp visual frames, optional OCR boxes, shot count,
     * optional ASR cues, and an optional weak filename hint (`<= 0.08` max weight!).
     */
    fun classify(
        frames: List<VisualFrameSample>,
        shotCount: Int = 1,
        durationMs: Long = 30_000L,
        cues: List<SubtitleCue> = emptyList(),
        fileNameHint: String = "",
        explicitOverride: VideoContentType = VideoContentType.AUTO
    ): ContentClassificationResult {
        if (frames.isEmpty()) {
            val fallbackCat = mapOverrideToCategory(explicitOverride)
            return ContentClassificationResult(
                category = fallbackCat,
                resolvedUiContentType = if (explicitOverride != VideoContentType.AUTO) explicitOverride else fallbackCat.uiType,
                confidence = if (explicitOverride != VideoContentType.AUTO) 1f else 0.25f,
                scoresByCategory = mapOf(fallbackCat to 0.25f),
                webcamRoi = null,
                hudScore = 0f,
                hudProtectedRects = emptyList(),
                detectedSpeakerCount = 0,
                ocrSummary = OnDeviceOcrEngine.analyzeFrames(emptyList()),
                evidenceSummaryTr = "Görsel örnek yok; varsayılan güvenli akış.",
                isLowConfidence = explicitOverride == VideoContentType.AUTO
            )
        }

        // 1. OCR evidence (HUD keywords, numeric counters, slide text, banners, proper nouns)
        val ocrSummary = OnDeviceOcrEngine.analyzeFrames(frames.map { it.ptsUs to it.ocrBoxes })

        // 2. Visual pixel statistics (global motion, high-saturation synthetic game edges, static peripheral HUD stability)
        val visStats = computeVisualDynamics(frames)
        val combinedHudScore = (ocrSummary.hudScore * 0.62f + visStats.peripheralStaticHudScore * 0.38f).coerceIn(0f, 1f)

        // 3. True region-based webcam overlay detection (NOT just corner face bbox!)
        val webcamRoi = WebcamOverlayDetector.detectWebcamOverlay(
            frames = frames,
            hudEvidenceScore = combinedHudScore,
            explicitGamingHint = explicitOverride == VideoContentType.GAMING
        )

        // 4. Face & composition geometry across frames
        val n = frames.size.toFloat().coerceAtLeast(1f)
        var framesWithFaces = 0
        var soloCloseFrames = 0
        var duoFrames = 0
        var group3PlusFrames = 0
        var maxProminentFaces = 0
        val faceAreas = mutableListOf<Float>()
        val faceCentersX = mutableListOf<Float>()

        for (fr in frames) {
            val prom = fr.faces.filter { it.normW >= 0.038f && it.normH >= 0.046f }
            if (prom.isNotEmpty()) framesWithFaces++
            if (prom.size > maxProminentFaces) maxProminentFaces = prom.size
            when {
                prom.size >= 3 -> group3PlusFrames++
                prom.size == 2 -> duoFrames++
                prom.size == 1 -> {
                    val f = prom.first()
                    faceAreas += f.normW * f.normH
                    faceCentersX += f.normX
                    if (f.normW >= 0.11f && f.normH >= 0.15f) soloCloseFrames++
                }
            }
        }
        val facePresence = framesWithFaces / n
        val soloCloseRatio = soloCloseFrames / n
        val duoRatio = duoFrames / n
        val groupRatio = group3PlusFrames / n
        val cutsPerMin = if (durationMs > 1_000L) ((shotCount - 1).coerceAtLeast(0) * 60_000f) / durationMs.toFloat() else 0f
        val distinctAsrSpeakers = cues.mapNotNull { it.speakerLabel?.takeIf { s -> s.isNotBlank() } }.distinct().size
        val detectedSpeakerCount = max(maxProminentFaces, distinctAsrSpeakers).coerceAtMost(8)

        // 5. Category scoring using calibrated visual + temporal + OCR evidence (filename strictly <= 0.08!)
        val scores = LinkedHashMap<DetailedContentCategory, Float>()
        val nameLower = fileNameHint.lowercase()

        // A) GAMING_WITH_FACECAM
        var sGameCam = 0f
        if (webcamRoi != null) {
            sGameCam += webcamRoi.confidence * 0.62f
            sGameCam += combinedHudScore * 0.24f
            sGameCam += (visStats.globalMotion / 20f).coerceIn(0f, 1f) * 0.14f
            sGameCam += visStats.syntheticColorEdgeScore * 0.10f
            if (webcamRoi.hasHardBorder) sGameCam += 0.12f
        }
        if (containsAny(nameLower, listOf("game", "oyun", "gameplay", "twitch", "facecam", "valorant", "cs2", "lol", "pubg", "gta", "minecraft"))) {
            sGameCam += 0.06f
        }
        scores[DetailedContentCategory.GAMING_WITH_FACECAM] = sGameCam.coerceIn(0f, 0.99f)

        // B) GAMING (gameplay-only without confirmed webcam)
        var sGame = 0f
        if (webcamRoi == null) {
            sGame += combinedHudScore * 0.50f
            sGame += visStats.syntheticColorEdgeScore * 0.28f
            sGame += (visStats.globalMotion / 22f).coerceIn(0f, 1f) * 0.20f
            if (facePresence < 0.25f) sGame += 0.14f
            if (ocrSummary.events.any { it.eventType == "OCR_BANNER" || it.eventType == "HUD_SCORE_DELTA" }) sGame += 0.16f
            // Penalize if large room faces dominate
            if (soloCloseRatio >= 0.45f || duoRatio >= 0.40f) sGame *= 0.35f
        } else {
            sGame = sGameCam * 0.55f
        }
        if (containsAny(nameLower, listOf("game", "oyun", "gameplay", "valorant", "cs2", "lol", "pubg", "gta", "minecraft", "fortnite"))) {
            sGame += 0.07f
        }
        scores[DetailedContentCategory.GAMING] = sGame.coerceIn(0f, 0.98f)

        // C) EDUCATION / SCREEN / TUTORIAL
        var sEdu = 0f
        sEdu += ocrSummary.slideOrScreenScore * 0.56f
        sEdu += visStats.staticScreenRectScore * 0.32f
        if (visStats.globalMotion < 5.5f && combinedHudScore < 0.35f) sEdu += 0.16f
        if (webcamRoi != null && ocrSummary.slideOrScreenScore >= 0.45f && visStats.globalMotion < 4.5f) {
            // Talking-head corner cam over static PowerPoint/IDE slides -> Education rather than fast gaming!
            sEdu += 0.28f
        }
        if (containsAny(nameLower, listOf("ders", "egitim", "eğitim", "tutorial", "rehber", "course", "nasil", "nasıl", "slide"))) {
            sEdu += 0.07f
        }
        scores[DetailedContentCategory.EDUCATION_SCREEN] = sEdu.coerceIn(0f, 0.96f)

        // D) PODCAST / INTERVIEW
        var sPod = 0f
        if (duoRatio >= 0.32f && webcamRoi == null) sPod += 0.44f
        if (distinctAsrSpeakers >= 2 && webcamRoi == null) sPod += 0.24f
        if (visStats.globalMotion < 8.5f && facePresence >= 0.55f && webcamRoi == null) sPod += 0.20f
        if (cutsPerMin in 2f..22f && facePresence >= 0.65f && webcamRoi == null) sPod += 0.12f
        if (combinedHudScore >= 0.40f) sPod *= 0.40f
        if (containsAny(nameLower, listOf("podcast", "sohbet", "roportaj", "röportaj", "interview", "panel", "tartisma"))) {
            sPod += 0.07f
        }
        scores[DetailedContentCategory.PODCAST] = sPod.coerceIn(0f, 0.96f)

        // E) ENTERTAINMENT_MULTI (group / show / reaction / multi-person dynamic)
        var sEnt = 0f
        if (groupRatio >= 0.25f) sEnt += 0.46f
        if (duoRatio >= 0.22f && visStats.globalMotion >= 7.5f) sEnt += 0.26f
        if (cutsPerMin >= 12f && facePresence >= 0.35f) sEnt += 0.22f
        if (webcamRoi == null && combinedHudScore < 0.30f && facePresence >= 0.40f && visStats.globalMotion >= 8.5f) sEnt += 0.16f
        if (containsAny(nameLower, listOf("eglence", "eğlence", "komedi", "show", "challenge", "yarisma", "yarışma"))) {
            sEnt += 0.06f
        }
        scores[DetailedContentCategory.ENTERTAINMENT_MULTI] = sEnt.coerceIn(0f, 0.95f)

        // F) FILM / CINEMA (multi-cut cinematic narrative, dynamic shots, no HUD/webcam)
        var sFilm = 0f
        if (webcamRoi == null && combinedHudScore < 0.22f && ocrSummary.slideOrScreenScore < 0.22f) {
            if (cutsPerMin >= 10f) sFilm += 0.38f
            if (visStats.globalMotion in 5f..18f && facePresence in 0.25f..0.85f) sFilm += 0.24f
            if (visStats.letterboxOrCinematicRatio) sFilm += 0.16f
            if (groupRatio in 0.05f..0.35f) sFilm += 0.10f
        }
        if (containsAny(nameLower, listOf("film", "movie", "dizi", "cinema", "scene", "sahne", "trailer"))) {
            sFilm += 0.06f
        }
        scores[DetailedContentCategory.FILM] = sFilm.coerceIn(0f, 0.94f)

        // G) VLOG / SOLO TALKING HEAD
        var sVlog = 0f
        if (webcamRoi == null && soloCloseRatio >= 0.45f && duoRatio < 0.20f && groupRatio < 0.15f) {
            sVlog += 0.56f
            if (combinedHudScore < 0.25f && ocrSummary.slideOrScreenScore < 0.30f) sVlog += 0.22f
        }
        if (containsAny(nameLower, listOf("vlog", "gezi", "gunluk", "günlük", "storytime"))) {
            sVlog += 0.06f
        }
        scores[DetailedContentCategory.VLOG] = sVlog.coerceIn(0f, 0.95f)

        // Determine winner (respecting explicit user manual override if set!)
        val topEntry = scores.entries.maxByOrNull { it.value }
        val autoCategory = if (topEntry != null && topEntry.value >= 0.36f) {
            topEntry.key
        } else {
            DetailedContentCategory.UNKNOWN_MIXED
        }

        val finalCategory = if (explicitOverride != VideoContentType.AUTO) {
            if (explicitOverride == VideoContentType.GAMING && webcamRoi != null) {
                DetailedContentCategory.GAMING_WITH_FACECAM
            } else {
                mapOverrideToCategory(explicitOverride)
            }
        } else {
            autoCategory
        }

        val topConf = if (explicitOverride != VideoContentType.AUTO) 1.0f else (topEntry?.value ?: 0.30f)
        val resolvedUiType = if (explicitOverride != VideoContentType.AUTO) explicitOverride else finalCategory.uiType
        val camTag = when {
            webcamRoi != null && webcamRoi.confidence >= 0.62f -> "Webcam algılandı (${webcamRoi.anchor.id}, ${webcamRoi.shape.id}, güven %${(webcamRoi.confidence * 100).toInt()})"
            webcamRoi != null -> "Webcam olası (düşük güven %${(webcamRoi.confidence * 100).toInt()})"
            else -> "Webcam yok"
        }
        val summary = "${finalCategory.labelTr} (%${(topConf * 100).toInt()}) · $camTag · HUD=%${(combinedHudScore * 100).toInt()} · Konuşmacı=$detectedSpeakerCount"

        return ContentClassificationResult(
            category = finalCategory,
            resolvedUiContentType = resolvedUiType,
            confidence = topConf,
            scoresByCategory = scores,
            webcamRoi = webcamRoi,
            hudScore = combinedHudScore,
            hudProtectedRects = ocrSummary.hudProtectedRects,
            detectedSpeakerCount = detectedSpeakerCount,
            ocrSummary = ocrSummary,
            evidenceSummaryTr = summary,
            isLowConfidence = topConf < 0.55f
        )
    }

    private data class VisualDynamics(
        val globalMotion: Float,
        val syntheticColorEdgeScore: Float,
        val peripheralStaticHudScore: Float,
        val staticScreenRectScore: Float,
        val letterboxOrCinematicRatio: Boolean
    )

    private fun computeVisualDynamics(frames: List<VisualFrameSample>): VisualDynamics {
        val gw = frames.first().width
        val gh = frames.first().height
        if (gw < 16 || gh < 12 || frames.any { it.width != gw || it.height != gh || it.rgb.size < gw * gh * 3 }) {
            return VisualDynamics(0f, 0f, 0f, 0f, false)
        }
        val pixels = gw * gh
        var totalMotionSum = 0.0
        var motionPairs = 0
        var satEdgeAcc = 0.0
        var darkBarFrames = 0

        val perPixelEdgePersist = FloatArray(pixels)
        val perPixelMotionAcc = FloatArray(pixels)
        var prevLuma: IntArray? = null

        for (fr in frames) {
            val rgb = fr.rgb
            val luma = IntArray(pixels)
            var highSatCount = 0
            var crispEdgeCount = 0
            var topBarLuma = 0L; var botBarLuma = 0L; var barCnt = 0

            for (i in 0 until pixels) {
                val b = i * 3
                val r = rgb[b].toInt() and 0xFF
                val g = rgb[b + 1].toInt() and 0xFF
                val bl = rgb[b + 2].toInt() and 0xFF
                val l = (r * 77 + g * 150 + bl * 29) shr 8
                luma[i] = l
                val mx = max(r, max(g, bl))
                val mn = min(r, min(g, bl))
                if (mx - mn >= 95 && mx >= 110) highSatCount++
                val y = i / gw
                if (y < gh / 10) { topBarLuma += l; barCnt++ }
                else if (y >= gh - gh / 10) { botBarLuma += l }
            }
            if (barCnt > 0 && topBarLuma / barCnt < 14 && botBarLuma / barCnt < 14) {
                darkBarFrames++
            }
            for (y in 1 until gh - 1) {
                val row = y * gw
                for (x in 1 until gw - 1) {
                    val idx = row + x
                    val gx = abs(luma[idx + 1] - luma[idx - 1])
                    val gy = abs(luma[idx + gw] - luma[idx - gw])
                    if (gx >= 24 || gy >= 24) {
                        crispEdgeCount++
                        perPixelEdgePersist[idx] += 1f
                    }
                }
            }
            val satFrac = highSatCount.toDouble() / pixels
            val edgeFrac = crispEdgeCount.toDouble() / pixels
            satEdgeAcc += ((satFrac * 1.4).coerceAtMost(0.55) + (edgeFrac * 1.8).coerceAtMost(0.45))

            prevLuma?.let { prev ->
                var pairDiff = 0L
                for (i in 0 until pixels) {
                    val d = abs(luma[i] - prev[i])
                    pairDiff += d
                    perPixelMotionAcc[i] += d.toFloat()
                }
                totalMotionSum += pairDiff.toDouble() / pixels
                motionPairs++
            }
            prevLuma = luma
        }

        val invN = 1f / frames.size.toFloat()
        val invPairs = 1f / motionPairs.coerceAtLeast(1).toFloat()
        val globalMotion = if (motionPairs > 0) (totalMotionSum / motionPairs).toFloat() else 0f

        // Detect static peripheral HUD elements: pixels in top/bottom 18% strips that keep sharp edges
        // across >= 65% of frames while interior gameplay moves!
        var staticHudEdges = 0
        var peripheralTotal = 0
        var interiorStaticTextEdges = 0
        var interiorTotal = 0
        for (y in 1 until gh - 1) {
            val isEdgeStrip = y < (gh * 0.18f).toInt() || y > (gh * 0.82f).toInt()
            for (x in 1 until gw - 1) {
                val idx = y * gw + x
                val persist = perPixelEdgePersist[idx] * invN
                val avgMot = perPixelMotionAcc[idx] * invPairs
                if (isEdgeStrip) {
                    peripheralTotal++
                    if (persist >= 0.62f && avgMot <= 7.5f) staticHudEdges++
                } else {
                    interiorTotal++
                    if (persist >= 0.68f && avgMot <= 4.0f) interiorStaticTextEdges++
                }
            }
        }
        val hudEdgeFrac = if (peripheralTotal > 0) staticHudEdges.toFloat() / peripheralTotal else 0f
        // Static peripheral HUD while center moves strongly is a classic gaming signature!
        val peripheralStaticHudScore = if (globalMotion >= 5.5f) {
            (hudEdgeFrac * 9.5f).coerceIn(0f, 1f)
        } else {
            (hudEdgeFrac * 3.5f).coerceIn(0f, 0.55f)
        }

        // Static structured interior screen (IDE / presentation slide / tutorial): low global motion + high persistent interior edges
        val interiorStaticFrac = if (interiorTotal > 0) interiorStaticTextEdges.toFloat() / interiorTotal else 0f
        val staticScreenRectScore = if (globalMotion < 6.0f) {
            (interiorStaticFrac * 6.5f).coerceIn(0f, 1f)
        } else 0f

        return VisualDynamics(
            globalMotion = globalMotion,
            syntheticColorEdgeScore = (satEdgeAcc / frames.size).toFloat().coerceIn(0f, 1f),
            peripheralStaticHudScore = peripheralStaticHudScore,
            staticScreenRectScore = staticScreenRectScore,
            letterboxOrCinematicRatio = darkBarFrames.toFloat() / frames.size >= 0.55f
        )
    }

    private fun mapOverrideToCategory(override: VideoContentType): DetailedContentCategory = when (override) {
        VideoContentType.GAMING -> DetailedContentCategory.GAMING
        VideoContentType.PODCAST_INTERVIEW -> DetailedContentCategory.PODCAST
        VideoContentType.ENTERTAINMENT_MULTI -> DetailedContentCategory.ENTERTAINMENT_MULTI
        VideoContentType.EDUCATION -> DetailedContentCategory.EDUCATION_SCREEN
        VideoContentType.VLOG -> DetailedContentCategory.VLOG
        VideoContentType.AUTO -> DetailedContentCategory.UNKNOWN_MIXED
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean = keywords.any { it in text }
}

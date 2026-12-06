package com.ravnex.clip.director

import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.model.NormalizedCropRect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Geometric shape / masking contract for a detected webcam overlay panel. */
enum class OverlayMaskShape(val id: String) {
    NONE("none"),
    ROUNDED_RECT("rounded_rect"),
    CIRCLE_OVAL("circle_oval"),
    CHROMA_KEY("chroma_key")
}

/** Anchor zone describing where a picture-in-picture webcam sits inside the source frame. */
enum class WebcamAnchor(val id: String) {
    TOP_LEFT("top_left"),
    TOP_RIGHT("top_right"),
    BOTTOM_LEFT("bottom_left"),
    BOTTOM_RIGHT("bottom_right"),
    LEFT_MID("left_mid"),
    RIGHT_MID("right_mid"),
    TOP_CENTER("top_center"),
    BOTTOM_CENTER("bottom_center"),
    CUSTOM("custom")
}

/** User-selectable gaming+facecam panel arrangement (AUTO_TOP_CAM is the default for 9:16). */
enum class GamingPanelStyle(val id: String, val labelTr: String) {
    AUTO_TOP_CAM("auto_top", "Üst Kamera + Alt Oyun (Varsayılan)"),
    BOTTOM_CAM("bottom_cam", "Üst Oyun + Alt Kamera"),
    PIP_OVERLAY("pip", "Oyun Üzeri Küçük Kamera (PiP)"),
    GAME_ONLY("game_only", "Yalnızca Oyun Alanı"),
    CAM_FOCUSED("cam_focused", "Kamera Ağırlıklı")
}

/**
 * Verified source-frame webcam container ROI (explicitly distinct from the inner moving face bbox!).
 * All coordinates are normalized `[0..1]` in upright source display space.
 */
data class WebcamOverlayRoi(
    val rect: NormalizedCropRect,
    val faceCenterX: Float,
    val faceCenterY: Float,
    val faceW: Float,
    val faceH: Float,
    val shape: OverlayMaskShape,
    val anchor: WebcamAnchor,
    val confidence: Float,
    val hasHardBorder: Boolean,
    val borderPersistence: Float,
    val exteriorMotionScore: Float,
    val presenceRatio: Float,
    val isManualOverride: Boolean = false,
    val reason: String = ""
)

/** Explicit render contract passed from EditorialPlanner -> QualityGate -> ClipRenderEngine (single source of truth). */
data class PanelRenderContract(
    val camSourceRect: NormalizedCropRect,
    val camDestRect: NormalizedCropRect,
    val camMaskShape: OverlayMaskShape,
    val gameSourceRect: NormalizedCropRect,
    val gameDestRect: NormalizedCropRect,
    val doubleWebcamOverlapRatio: Float,
    val gameplayAreaFraction: Float,
    val reason: String
)

/** Compact normalized OCR text box used by ContentClassifier, WebcamOverlayDetector, and Subtitle safe-zones. */
data class OcrBoxSample(
    val text: String,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
) {
    val right: Float get() = (left + width).coerceAtMost(1f)
    val bottom: Float get() = (top + height).coerceAtMost(1f)
    val centerX: Float get() = left + width * 0.5f
    val centerY: Float get() = top + height * 0.5f
}

/** Frame input sample for multi-frame visual/border/motion/OCR webcam & content analysis. */
data class VisualFrameSample(
    val ptsUs: Long,
    val width: Int,
    val height: Int,
    /** Packed RGB24 bytes (`width * height * 3`), e.g. 160x90 or 128x72. */
    val rgb: ByteArray,
    val faces: List<DetectedFaceSample> = emptyList(),
    val ocrBoxes: List<OcrBoxSample> = emptyList()
)

/**
 * V4.5+ Region-Based Webcam Overlay Detector & Gaming Panel Contract Planner.
 *
 * Solves all V4.5 gaming/facecam root causes:
 *  - Detects webcam overlays across ALL 4 corners, left/right mid-edges, top/bottom center,
 *    inset/margin-padded rectangles, square, circular/oval, borderless, and green-screen overlays.
 *  - Separates fixed webcam container ROI from moving inner face bbox via multi-frame temporal
 *    border persistence + interior-vs-exterior motion discontinuity.
 *  - Proposes candidate high-res 2nd-pass scan boxes when low-res face detection misses tiny webcams.
 *  - Strictly rejects full-screen streamers, podcast/interview duos, in-game NPC faces, and calm room shots.
 *  - NEVER fabricates fake `0.84/0.80` coordinates when webcam confidence is insufficient.
 */
object WebcamOverlayDetector {

    /**
     * Proposes candidate persistent-border overlay regions for selective high-res 2nd-pass face scanning
     * when initial low-res face detection missed tiny (3–6% width) corner/side webcams.
     */
    fun proposeHighResScanBoxes(frames: List<VisualFrameSample>): List<NormalizedCropRect> {
        if (frames.size < 3) return emptyList()
        val gw = frames.first().width
        val gh = frames.first().height
        if (gw < 32 || gh < 18 || frames.any { it.width != gw || it.height != gh || it.rgb.size < gw * gh * 3 }) {
            return emptyList()
        }
        val maps = buildTemporalMaps(frames)
        // Standard streamer overlay search zones (all 4 corners + left/right mid, slightly wider for inset cams)
        val probeZones = listOf(
            NormalizedCropRect(0.00f, 0.00f, 0.36f, 0.44f), // top-left
            NormalizedCropRect(0.64f, 0.00f, 0.36f, 0.44f), // top-right
            NormalizedCropRect(0.00f, 0.56f, 0.36f, 0.44f), // bottom-left
            NormalizedCropRect(0.64f, 0.56f, 0.36f, 0.44f), // bottom-right
            NormalizedCropRect(0.00f, 0.26f, 0.32f, 0.48f), // left-mid
            NormalizedCropRect(0.68f, 0.26f, 0.32f, 0.48f)  // right-mid
        )
        val scored = mutableListOf<Pair<NormalizedCropRect, Float>>()
        for (zone in probeZones) {
            val borderScore = scoreZoneBorderEvidence(maps, zone)
            val extMotion = maps.exteriorMotion(zone)
            val intSkin = maps.meanSkin(zone)
            val combined = borderScore * 0.58f + (extMotion / 24f).coerceIn(0f, 1f) * 0.24f + (intSkin / 0.16f).coerceIn(0f, 1f) * 0.18f
            if (borderScore >= 0.22f || (intSkin >= 0.045f && extMotion >= 5.5f)) {
                scored += zone to combined
            }
        }
        return scored.sortedByDescending { it.second }.take(4).map { it.first }
    }

    /**
     * Verifies whether a previously confirmed [roi] is STILL physically present in [frames]
     * (via persistent border edges around the ROI perimeter or skin/face presence inside it).
     * Used to distinguish brief streamer lean-out (same shot, border still visible -> hysteresis holds)
     * from a real hard cut or fullscreen cutscene (border gone -> reset immediately!).
     */
    fun verifyExistingRoiPersistence(
        frames: List<VisualFrameSample>,
        roi: WebcamOverlayRoi
    ): Float {
        if (frames.size < 2) return 0f
        val gw = frames.first().width
        val gh = frames.first().height
        if (gw < 32 || gh < 18 || frames.any { it.width != gw || it.height != gh || it.rgb.size < gw * gh * 3 }) {
            return 0f
        }
        val maps = buildTemporalMaps(frames)
        val r = clampRect(roi.rect)
        val x0 = (r.left * gw).toInt().coerceIn(0, gw - 1)
        val x1 = ((r.left + r.width) * gw).toInt().coerceIn(x0 + 2, gw - 1)
        val y0 = (r.top * gh).toInt().coerceIn(0, gh - 1)
        val y1 = ((r.top + r.height) * gh).toInt().coerceIn(y0 + 2, gh - 1)

        val edgeScores = mutableListOf<Float>()
        if (x0 > 2) {
            edgeScores += findBestVerticalEdge(maps, (x0 - 2).coerceAtLeast(2), (x0 + 2).coerceAtMost(gw - 3), y0, y1, allowFrameEdge = false, isLeft = true).second
        }
        if (x1 < gw - 3) {
            edgeScores += findBestVerticalEdge(maps, (x1 - 2).coerceAtLeast(2), (x1 + 2).coerceAtMost(gw - 3), y0, y1, allowFrameEdge = false, isLeft = false).second
        }
        if (y0 > 2) {
            edgeScores += findBestHorizontalEdge(maps, (y0 - 2).coerceAtLeast(2), (y0 + 2).coerceAtMost(gh - 3), x0, x1, allowFrameEdge = false, isTop = true).second
        }
        if (y1 < gh - 3) {
            edgeScores += findBestHorizontalEdge(maps, (y1 - 2).coerceAtLeast(2), (y1 + 2).coerceAtMost(gh - 3), x0, x1, allowFrameEdge = false, isTop = false).second
        }
        val borderPersist = if (edgeScores.isNotEmpty()) edgeScores.average().toFloat() else 0f
        val faceInsideRatio = frames.count { fr ->
            fr.faces.any { f ->
                f.normX in (r.left - 0.03f)..(r.left + r.width + 0.03f) &&
                    f.normY in (r.top - 0.03f)..(r.top + r.height + 0.03f)
            }
        }.toFloat() / frames.size.toFloat()
        val extMotion = maps.exteriorMotion(r)
        val motionOk = if (extMotion >= 4.0f) 1f else 0.5f
        return ((borderPersist * 0.65f + faceInsideRatio * 0.35f) * motionOk).coerceIn(0f, 1f)
    }

    /**
     * Detects the verified webcam container ROI across a sequence of multi-timestamp frames.
     * Returns `null` when no genuine webcam overlay is confirmed (ZERO hallucinated coordinates!).
     */
    fun detectWebcamOverlay(
        frames: List<VisualFrameSample>,
        hudEvidenceScore: Float = 0f,
        explicitGamingHint: Boolean = false
    ): WebcamOverlayRoi? {
        if (frames.isEmpty()) return null
        val gw = frames.first().width
        val gh = frames.first().height
        val validRgb = gw >= 32 && gh >= 18 &&
            frames.all { it.width == gw && it.height == gh && it.rgb.size >= gw * gh * 3 }
        // Require real multi-frame RGB pixels to measure border persistence & interior/exterior motion contrast!
        val maps = if (validRgb && frames.size >= 2) buildTemporalMaps(frames) else null
        if (maps == null) return null

        // Step 1: Cluster stationary compact faces across time (separating real overlay streamer from moving NPCs/crowd)
        val clusters = clusterStationaryFaceCandidates(frames)
        if (clusters.isEmpty()) return null

        // Multi-person studio / couch / podcast room guard: detect >= 2 comparable human faces even at medium distance!
        var coEqualMultiFaceFrames = 0
        for (fr in frames) {
            val humanFaces = fr.faces.filter { it.normW >= 0.048f && it.normH >= 0.060f }
            if (humanFaces.size >= 2) {
                val sorted = humanFaces.sortedByDescending { it.normW * it.normH }
                val a0 = sorted[0].normW * sorted[0].normH
                val a1 = sorted[1].normW * sorted[1].normH
                if (a0 > 0f && a1 / a0 >= 0.42f) coEqualMultiFaceFrames++
            }
        }
        val coEqualMultiFaceRatio = coEqualMultiFaceFrames.toFloat() / frames.size.toFloat()

        var bestRoi: WebcamOverlayRoi? = null
        for (cluster in clusters) {
            val presence = cluster.samples.size.toFloat() / frames.size.toFloat()
            val minPresence = if (explicitGamingHint) 0.30f else 0.38f
            if (presence < minPresence) continue

            val medX = median(cluster.samples.map { it.normX })
            val medY = median(cluster.samples.map { it.normY })
            val medW = median(cluster.samples.map { it.normW })
            val medH = median(cluster.samples.map { it.normH })
            val stdX = stdDev(cluster.samples.map { it.normX })
            val stdY = stdDev(cluster.samples.map { it.normY })

            // Stationary check: a real webcam container doesn't walk across the screen (NPCs/vloggers do!)
            val maxStd = if (explicitGamingHint) 0.080f else 0.062f
            if (cluster.samples.size >= 3 && (stdX > maxStd || stdY > maxStd)) continue

            // Reject full-screen close-up streamers / solo vloggers
            if (medW > 0.25f || medH > 0.42f || (medW * medH) > 0.085f) continue

            val anchor = classifyAnchor(medX, medY)
            // Center-screen faces without an explicit PiP frame are normal talking heads, never webcams
            val inTrueCenter = medX in 0.34f..0.66f && medY in 0.24f..0.72f

            // Step 2: Refine from inner face bbox -> true webcam container ROI + shape (rect / circle / chroma)
            val refined = refineOverlayContainer(maps, medX, medY, medW, medH, anchor)

            // Hard size cap: a PiP webcam overlay cannot occupy > 28% of the total source video area
            val roiArea = refined.rect.width * refined.rect.height
            if (roiArea > 0.28f || refined.rect.width > 0.46f || refined.rect.height > 0.56f) continue

            // Center faces require strong 4-sided closed PiP border evidence!
            if (inTrueCenter && (!refined.hasHardBorder || refined.borderPersistence < 0.58f)) continue

            val extMotion = maps.exteriorMotion(refined.rect)
            val intOuterContrast = maps.interiorExteriorMotionContrast(refined.rect, medX, medY, medW, medH)
            val interiorFaceMot = maps.interiorFaceMotion(medX, medY, medW, medH)
            val yawSpan = (cluster.samples.maxOf { it.headYawDeg } - cluster.samples.minOf { it.headYawDeg })
            val maxLip = cluster.samples.maxOf { it.lipApertureNorm }
            val hasRealPersonDynamics = interiorFaceMot >= 0.70f || yawSpan >= 1.2f ||
                max(stdX, stdY) >= 0.0035f || maxLip >= 0.015f

            // Reject frozen decorative mannequin / poster / statue in frame corner when no real PiP overlay border exists!
            if (!refined.hasHardBorder && !hasRealPersonDynamics) {
                continue
            }
            // Even with background picture-frame edges around a poster/mannequin, reject completely frozen decor
            // unless BOTH strong gaming HUD AND strong exterior gameplay motion prove it's a real game broadcast!
            if (!hasRealPersonDynamics && (hudEvidenceScore < 0.40f || extMotion < 12f)) {
                continue
            }

            // Reject multi-person studio/couch/podcast rooms unless a genuine hard PiP border + HUD/gameplay is confirmed!
            if (coEqualMultiFaceRatio >= 0.30f) {
                val strongBorder = refined.hasHardBorder && refined.borderPersistence >= 0.60f
                val strongGameCtx = hudEvidenceScore >= 0.30f || extMotion >= 12f
                if (!strongBorder || !strongGameCtx) continue
            }

            val hasBorderOrCircle = refined.hasHardBorder || refined.shape == OverlayMaskShape.CIRCLE_OVAL
            val isCornerOrSideAnchor = anchor in setOf(
                WebcamAnchor.TOP_LEFT, WebcamAnchor.TOP_RIGHT,
                WebcamAnchor.BOTTOM_LEFT, WebcamAnchor.BOTTOM_RIGHT,
                WebcamAnchor.LEFT_MID, WebcamAnchor.RIGHT_MID
            )
            // Borderless/chroma/dark-corner overlays: require strong multi-signal proof in AUTO,
            // and allow verified living stationary corner faces during calmer gameplay when explicitGamingHint is set!
            if (!hasBorderOrCircle) {
                val strongBorderlessOk = extMotion >= 9.0f &&
                    intOuterContrast >= 0.30f &&
                    (hudEvidenceScore >= 0.25f || explicitGamingHint) &&
                    coEqualMultiFaceRatio < 0.25f
                val explicitDarkCornerOk = explicitGamingHint &&
                    isCornerOrSideAnchor &&
                    hasRealPersonDynamics &&
                    presence >= 0.35f &&
                    coEqualMultiFaceRatio < 0.20f &&
                    (extMotion >= 3.2f || intOuterContrast >= 0.16f || hudEvidenceScore >= 0.18f || refined.borderPersistence >= 0.26f)
                if (!strongBorderlessOk && !explicitDarkCornerOk) continue
            } else {
                // Even with a border, reject calm non-gaming rooms (e.g., portrait painting or window behind speaker)
                val hasGameplayExterior = extMotion >= 6.5f || intOuterContrast >= 0.25f || hudEvidenceScore >= 0.28f
                if (!explicitGamingHint && !hasGameplayExterior) continue
            }

            // Compute calibrated confidence score [0..1]
            var conf = 0f
            conf += (presence.coerceIn(0f, 1f) * 0.22f)
            conf += ((1f - (max(stdX, stdY) / 0.08f).coerceIn(0f, 1f)) * 0.16f)
            conf += (refined.borderPersistence.coerceIn(0f, 1f) * 0.28f)
            conf += ((extMotion / 18f).coerceIn(0f, 1f) * 0.14f)
            conf += (hudEvidenceScore.coerceIn(0f, 1f) * 0.14f)
            conf += (intOuterContrast.coerceIn(0f, 1f) * 0.08f)
            if (isCornerOrSideAnchor) {
                conf += 0.05f
            }
            if (explicitGamingHint) conf += 0.10f
            if (explicitGamingHint && !hasBorderOrCircle && isCornerOrSideAnchor && hasRealPersonDynamics) {
                // Compensate for missing bright PiP border on dark-corner/frameless gaming webcams
                conf += 0.09f
            }
            conf = conf.coerceIn(0f, 0.98f)

            val minConf = if (explicitGamingHint) 0.48f else 0.56f
            if (conf < minConf) continue

            val candidate = WebcamOverlayRoi(
                rect = refined.rect,
                faceCenterX = medX,
                faceCenterY = medY,
                faceW = medW,
                faceH = medH,
                shape = refined.shape,
                anchor = anchor,
                confidence = conf,
                hasHardBorder = refined.hasHardBorder,
                borderPersistence = refined.borderPersistence,
                exteriorMotionScore = extMotion,
                presenceRatio = presence,
                isManualOverride = false,
                reason = buildString {
                    append("Webcam ROI (${anchor.id}, ${refined.shape.id}): ")
                    append("border=${"%.2f".format(refined.borderPersistence)}, ")
                    append("extMot=${"%.1f".format(extMotion)}, hud=${"%.2f".format(hudEvidenceScore)}, ")
                    append("pres=${(presence * 100).toInt()}%")
                }
            )
            if (bestRoi == null || candidate.confidence > bestRoi.confidence) {
                bestRoi = candidate
            }
        }
        return bestRoi
    }

    /**
     * Plans explicit, verified `PanelRenderContract` for `GAMING_FACECAM` across portrait, square, and landscape targets.
     *  - Keeps webcam strictly inside `camRoi` (ZERO gameplay leakage into webcam panel!).
     *  - Keeps head+shoulders uncut inside `camSourceRect`.
     *  - Shifts `gameSourceRect` cleanly away from `camRoi` to eliminate/minimize double-webcam duplication!
     *  - Dynamically chooses `24%..34%` portrait cam height matching real webcam aspect ratio (flexible 20–35% / 65–80% range).
     */
    fun planPanelContract(
        camRoi: WebcamOverlayRoi,
        srcDisplayW: Int,
        srcDisplayH: Int,
        targetAspect: Float,
        gameplayFocusX: Float = 0.50f,
        gameplayFocusY: Float = 0.50f,
        hudProtectedRects: List<NormalizedCropRect> = emptyList(),
        style: GamingPanelStyle = GamingPanelStyle.AUTO_TOP_CAM,
        webcamScaleFraction: Float = 0.31f
    ): PanelRenderContract {
        val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat().coerceAtLeast(1f)
        val roi = clampRect(camRoi.rect)
        val clampedCamScale = webcamScaleFraction.coerceIn(0.22f, 0.42f)
        val hasCustomCamScale = kotlin.math.abs(clampedCamScale - 0.31f) > 0.005f

        if (style == GamingPanelStyle.GAME_ONLY) {
            val gameSrc = computeGameplayCropAvoidingCam(
                srcAspect = srcAspect,
                targetAspect = targetAspect,
                focusX = gameplayFocusX,
                focusY = gameplayFocusY,
                camRoi = roi,
                hudProtectedRects = hudProtectedRects
            )
            val overlap = intersectionArea(gameSrc, roi) / (roi.width * roi.height).coerceAtLeast(1e-5f)
            return PanelRenderContract(
                camSourceRect = roi,
                camDestRect = NormalizedCropRect(0f, 0f, 0f, 0f),
                camMaskShape = OverlayMaskShape.NONE,
                gameSourceRect = gameSrc,
                gameDestRect = NormalizedCropRect(0f, 0f, 1f, 1f),
                doubleWebcamOverlapRatio = overlap,
                gameplayAreaFraction = 1f,
                reason = "Oyun-odaklı tam ekran kadraj"
            )
        }

        // Portrait targets (9:16, 4:5, 3:4): flexible top-cam + bottom-game (or bottom-cam / PiP per user choice)
        if (targetAspect < 0.95f && style != GamingPanelStyle.PIP_OVERLAY) {
            val roiPixelAspect = ((roi.width * srcDisplayW) / (roi.height * srcDisplayH).coerceAtLeast(1f)).coerceIn(0.65f, 2.4f)
            // Target camera panel height fraction: honors explicit V4.6 webcamScaleFraction [0.22..0.42] or V4.5.2 aspect-matched auto!
            val idealCamFrac = when (style) {
                GamingPanelStyle.CAM_FOCUSED -> if (hasCustomCamScale) (clampedCamScale + 0.07f).coerceIn(0.32f, 0.46f) else 0.40f
                else -> if (hasCustomCamScale) clampedCamScale else (targetAspect / roiPixelAspect.coerceIn(1.35f, 2.25f)).coerceIn(0.24f, 0.34f)
            }
            val seamGap = 0.005f
            val gameFrac = (1f - idealCamFrac - seamGap).coerceIn(0.53f, 0.775f)

            val camDest = if (style == GamingPanelStyle.BOTTOM_CAM) {
                NormalizedCropRect(0f, gameFrac + seamGap, 1f, idealCamFrac)
            } else {
                NormalizedCropRect(0f, 0f, 1f, idealCamFrac)
            }
            val gameDest = if (style == GamingPanelStyle.BOTTOM_CAM) {
                NormalizedCropRect(0f, 0f, 1f, gameFrac)
            } else {
                NormalizedCropRect(0f, idealCamFrac + seamGap, 1f, gameFrac)
            }

            val camPanelAspect = targetAspect / idealCamFrac
            val camSrc = fitInnerCropInsideWebcamRoi(
                roi = roi,
                faceCenterX = camRoi.faceCenterX,
                faceCenterY = camRoi.faceCenterY,
                faceW = camRoi.faceW,
                faceH = camRoi.faceH,
                srcAspect = srcAspect,
                panelAspect = camPanelAspect
            )
            val gamePanelAspect = targetAspect / gameFrac
            val gameSrc = computeGameplayCropAvoidingCam(
                srcAspect = srcAspect,
                targetAspect = gamePanelAspect,
                focusX = gameplayFocusX,
                focusY = gameplayFocusY,
                camRoi = roi,
                hudProtectedRects = hudProtectedRects
            )
            val overlap = intersectionArea(gameSrc, roi) / (roi.width * roi.height).coerceAtLeast(1e-5f)
            return PanelRenderContract(
                camSourceRect = camSrc,
                camDestRect = camDest,
                camMaskShape = if (camRoi.shape == OverlayMaskShape.CIRCLE_OVAL) OverlayMaskShape.ROUNDED_RECT else OverlayMaskShape.NONE,
                gameSourceRect = gameSrc,
                gameDestRect = gameDest,
                doubleWebcamOverlapRatio = overlap,
                gameplayAreaFraction = gameFrac,
                reason = "Dikey Gaming+Webcam (%${(idealCamFrac * 100).toInt()} kamera / %${(gameFrac * 100).toInt()} oyun, çifte kamera örtüşmesi=%${(overlap * 100).toInt()})"
            )
        }

        // Square / Landscape / Explicit PiP mode:
        // If target aspect already preserves the source width (e.g. 16:9 -> 16:9), avoid stamping a duplicate PiP!
        val gameSrc = computeGameplayCropAvoidingCam(
            srcAspect = srcAspect,
            targetAspect = targetAspect,
            focusX = gameplayFocusX,
            focusY = gameplayFocusY,
            camRoi = roi,
            hudProtectedRects = hudProtectedRects
        )
        val overlap = intersectionArea(gameSrc, roi) / (roi.width * roi.height).coerceAtLeast(1e-5f)
        if (targetAspect >= 1.25f && overlap >= 0.85f && style != GamingPanelStyle.PIP_OVERLAY) {
            return PanelRenderContract(
                camSourceRect = roi,
                camDestRect = NormalizedCropRect(0f, 0f, 0f, 0f),
                camMaskShape = OverlayMaskShape.NONE,
                gameSourceRect = NormalizedCropRect(0f, 0f, 1f, 1f),
                gameDestRect = NormalizedCropRect(0f, 0f, 1f, 1f),
                doubleWebcamOverlapRatio = 0f,
                gameplayAreaFraction = 1f,
                reason = "Yatay oranda kaynak webcam zaten korunuyor (çift PiP engellendi)"
            )
        }

        // Crisp PiP overlay positioned opposite the gameplay HUD/focus, scaled gently by webcamScaleFraction
        val pipScale = (clampedCamScale / 0.31f).coerceIn(0.76f, 1.30f)
        val pipW = ((if (targetAspect < 0.95f) 0.36f else 0.27f) * pipScale).coerceIn(0.22f, 0.46f)
        val pipH = ((if (targetAspect < 0.95f) 0.22f else 0.30f) * pipScale).coerceIn(0.16f, 0.38f)
        val pipLeft = if (camRoi.anchor == WebcamAnchor.TOP_LEFT || camRoi.anchor == WebcamAnchor.BOTTOM_LEFT) 0.03f else (1f - pipW - 0.03f)
        val pipTop = 0.03f
        val pipDest = NormalizedCropRect(pipLeft, pipTop, pipW, pipH)
        val pipAspect = (targetAspect * pipW) / pipH
        val camSrc = fitInnerCropInsideWebcamRoi(
            roi = roi,
            faceCenterX = camRoi.faceCenterX,
            faceCenterY = camRoi.faceCenterY,
            faceW = camRoi.faceW,
            faceH = camRoi.faceH,
            srcAspect = srcAspect,
            panelAspect = pipAspect
        )
        return PanelRenderContract(
            camSourceRect = camSrc,
            camDestRect = pipDest,
            camMaskShape = if (camRoi.shape == OverlayMaskShape.CIRCLE_OVAL) OverlayMaskShape.CIRCLE_OVAL else OverlayMaskShape.ROUNDED_RECT,
            gameSourceRect = gameSrc,
            gameDestRect = NormalizedCropRect(0f, 0f, 1f, 1f),
            doubleWebcamOverlapRatio = overlap,
            gameplayAreaFraction = 1f,
            reason = "Oyun üzeri PiP kamera düzeni (${camRoi.shape.id})"
        )
    }

    /**
     * Fits the camera panel crop STRICTLY INSIDE the detected webcam ROI so zero unrelated gameplay
     * pixels leak into the webcam panel, while centering cleanly on the streamer's head+shoulders!
     */
    fun fitInnerCropInsideWebcamRoi(
        roi: NormalizedCropRect,
        faceCenterX: Float,
        faceCenterY: Float,
        faceW: Float,
        faceH: Float,
        srcAspect: Float,
        panelAspect: Float
    ): NormalizedCropRect {
        val safeRoi = clampRect(roi)
        val roiDisplayAspect = (safeRoi.width * srcAspect) / safeRoi.height.coerceAtLeast(1e-4f)
        // Compute largest rectangle INSIDE safeRoi whose display aspect ratio == panelAspect (zero stretch, zero game leak!)
        val cropW: Float
        val cropH: Float
        if (roiDisplayAspect >= panelAspect) {
            cropH = safeRoi.height
            cropW = ((cropH * panelAspect) / srcAspect).coerceAtMost(safeRoi.width)
        } else {
            cropW = safeRoi.width
            cropH = ((cropW * srcAspect) / panelAspect).coerceAtMost(safeRoi.height)
        }
        // Center on streamer's head + natural shoulder headroom while strictly clamped inside safeRoi!
        val desiredCx = faceCenterX.coerceIn(safeRoi.left, safeRoi.left + safeRoi.width)
        val desiredCy = (faceCenterY + faceH * 0.10f).coerceIn(safeRoi.top, safeRoi.top + safeRoi.height)
        val maxLeft = (safeRoi.left + safeRoi.width - cropW).coerceAtLeast(safeRoi.left)
        val maxTop = (safeRoi.top + safeRoi.height - cropH).coerceAtLeast(safeRoi.top)
        val left = (desiredCx - cropW * 0.5f).coerceIn(safeRoi.left, maxLeft)
        val top = (desiredCy - cropH * 0.5f).coerceIn(safeRoi.top, maxTop)
        return clampRect(NormalizedCropRect(left, top, cropW, cropH))
    }

    /**
     * Computes gameplay source crop matching `targetAspect` that maximizes crisp gameplay + HUD visibility
     * while actively shifting away from `camRoi` to prevent the webcam from appearing twice in the output!
     */
    fun computeGameplayCropAvoidingCam(
        srcAspect: Float,
        targetAspect: Float,
        focusX: Float,
        focusY: Float,
        camRoi: NormalizedCropRect,
        hudProtectedRects: List<NormalizedCropRect> = emptyList()
    ): NormalizedCropRect {
        val cropW: Float
        val cropH: Float
        if (srcAspect > targetAspect) {
            cropH = 1.0f
            cropW = (targetAspect / srcAspect).coerceIn(0.18f, 1.0f)
        } else {
            cropW = 1.0f
            cropH = (srcAspect / targetAspect).coerceIn(0.18f, 1.0f)
        }
        val maxLeft = (1f - cropW).coerceAtLeast(0f)
        val maxTop = (1f - cropH).coerceAtLeast(0f)
        val baseLeft = (focusX.coerceIn(0.28f, 0.72f) - cropW * 0.5f).coerceIn(0f, maxLeft)
        val baseTop = (focusY.coerceIn(0.32f, 0.68f) - cropH * 0.5f).coerceIn(0f, maxTop)

        if (cropW >= 0.98f && cropH >= 0.98f) {
            return NormalizedCropRect(0f, 0f, 1f, 1f)
        }

        // Candidate horizontal shifts: base center, exact avoidance left-of-cam, exact avoidance right-of-cam
        val camRight = camRoi.left + camRoi.width
        val camCenterX = camRoi.left + camRoi.width * 0.5f
        val candidates = mutableListOf(baseLeft)
        if (camCenterX < 0.50f) {
            // Webcam is on the left -> try shifting gameplay crop right past camRight!
            candidates += camRight.coerceIn(0f, maxLeft)
            candidates += ((baseLeft + camRight) * 0.5f).coerceIn(0f, maxLeft)
        } else {
            // Webcam is on the right -> try shifting gameplay crop left before camRoi.left!
            candidates += (camRoi.left - cropW).coerceIn(0f, maxLeft)
            candidates += ((baseLeft + (camRoi.left - cropW)) * 0.5f).coerceIn(0f, maxLeft)
        }

        val roiArea = (camRoi.width * camRoi.height).coerceAtLeast(1e-5f)
        var bestRect = NormalizedCropRect(baseLeft, baseTop, cropW, cropH)
        var bestCost = Float.MAX_VALUE
        for (candLeft in candidates.distinct()) {
            val r = NormalizedCropRect(candLeft, baseTop, cropW, cropH)
            val overlapFrac = intersectionArea(r, camRoi) / roiArea
            val centerDrift = abs((candLeft + cropW * 0.5f) - focusX)
            // Keep center gameplay action strong while heavily penalizing double-webcam duplication!
            val hudBonus = if (hudProtectedRects.isNotEmpty()) {
                val kept = hudProtectedRects.count { hb ->
                    val ha = (hb.width * hb.height).coerceAtLeast(1e-5f)
                    intersectionArea(r, hb) / ha >= 0.5f
                }.toFloat() / hudProtectedRects.size
                -0.18f * kept
            } else 0f
            val cost = overlapFrac * 2.2f + centerDrift * 1.15f + hudBonus
            if (cost < bestCost) {
                bestCost = cost
                bestRect = r
            }
        }
        return clampRect(bestRect)
    }

    /** Intersection over Union `[0..1]` for objective webcam ROI accuracy evaluation (§17.B). */
    fun iou(a: NormalizedCropRect, b: NormalizedCropRect): Float {
        val inter = intersectionArea(a, b)
        if (inter <= 0f) return 0f
        val union = a.width * a.height + b.width * b.height - inter
        return if (union > 1e-6f) (inter / union).coerceIn(0f, 1f) else 0f
    }

    fun intersectionArea(a: NormalizedCropRect, b: NormalizedCropRect): Float {
        val x0 = max(a.left, b.left)
        val y0 = max(a.top, b.top)
        val x1 = min(a.left + a.width, b.left + b.width)
        val y1 = min(a.top + a.height, b.top + b.height)
        val w = (x1 - x0).coerceAtLeast(0f)
        val h = (y1 - y0).coerceAtLeast(0f)
        return w * h
    }

    // -------------------------------------------------------------------------
    // Internal Temporal Edge, Border & Motion Continuity Engine
    // -------------------------------------------------------------------------

    private data class FaceCluster(val samples: MutableList<DetectedFaceSample>)

    private fun clusterStationaryFaceCandidates(frames: List<VisualFrameSample>): List<FaceCluster> {
        val clusters = mutableListOf<FaceCluster>()
        for (fr in frames) {
            for (f in fr.faces) {
                // Allow smaller webcams (down to 2.5% width) up to 25% width
                if (f.normW < 0.024f || f.normW > 0.26f || f.normH < 0.032f || f.normH > 0.44f) continue
                var matched: FaceCluster? = null
                var bestDist = Float.MAX_VALUE
                for (c in clusters) {
                    val last = c.samples.last()
                    val dist = sqrt((f.normX - last.normX) * (f.normX - last.normX) + (f.normY - last.normY) * (f.normY - last.normY))
                    if (dist <= 0.11f && dist < bestDist) {
                        bestDist = dist
                        matched = c
                    }
                }
                if (matched != null) {
                    matched.samples += f
                } else {
                    clusters += FaceCluster(mutableListOf(f))
                }
            }
        }
        return clusters
    }

    private data class RefinedContainer(
        val rect: NormalizedCropRect,
        val shape: OverlayMaskShape,
        val hasHardBorder: Boolean,
        val borderPersistence: Float
    )

    private class TemporalMaps(
        val gw: Int,
        val gh: Int,
        val hEdgePersist: FloatArray, // vertical gradient -> horizontal border lines
        val vEdgePersist: FloatArray, // horizontal gradient -> vertical border lines
        val meanMotion: FloatArray,
        val skinFreq: FloatArray
    ) {
        fun exteriorMotion(rect: NormalizedCropRect): Float {
            val x0 = (rect.left * gw).toInt().coerceIn(0, gw - 1)
            val x1 = ((rect.left + rect.width) * gw).toInt().coerceIn(x0 + 1, gw)
            val y0 = (rect.top * gh).toInt().coerceIn(0, gh - 1)
            val y1 = ((rect.top + rect.height) * gh).toInt().coerceIn(y0 + 1, gh)
            var sum = 0.0
            var cnt = 0
            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    if (x in x0 until x1 && y in y0 until y1) continue
                    sum += meanMotion[y * gw + x]
                    cnt++
                }
            }
            return if (cnt > 0) (sum / cnt).toFloat() else 0f
        }

        fun meanSkin(rect: NormalizedCropRect): Float {
            val x0 = (rect.left * gw).toInt().coerceIn(0, gw - 1)
            val x1 = ((rect.left + rect.width) * gw).toInt().coerceIn(x0 + 1, gw)
            val y0 = (rect.top * gh).toInt().coerceIn(0, gh - 1)
            val y1 = ((rect.top + rect.height) * gh).toInt().coerceIn(y0 + 1, gh)
            var sum = 0.0
            var cnt = 0
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    sum += skinFreq[y * gw + x]
                    cnt++
                }
            }
            return if (cnt > 0) (sum / cnt).toFloat() else 0f
        }

        /**
         * Measures temporal motion discontinuity between the webcam interior background ring (around face)
         * and the gameplay exterior ring immediately outside the webcam box.
         */
        fun interiorExteriorMotionContrast(
            rect: NormalizedCropRect,
            faceX: Float,
            faceY: Float,
            faceW: Float,
            faceH: Float
        ): Float {
            val x0 = (rect.left * gw).toInt().coerceIn(0, gw - 1)
            val x1 = ((rect.left + rect.width) * gw).toInt().coerceIn(x0 + 1, gw)
            val y0 = (rect.top * gh).toInt().coerceIn(0, gh - 1)
            val y1 = ((rect.top + rect.height) * gh).toInt().coerceIn(y0 + 1, gh)
            val fx0 = ((faceX - faceW * 0.55f) * gw).toInt()
            val fx1 = ((faceX + faceW * 0.55f) * gw).toInt()
            val fy0 = ((faceY - faceH * 0.55f) * gh).toInt()
            val fy1 = ((faceY + faceH * 0.55f) * gh).toInt()

            var inBgSum = 0.0; var inBgCnt = 0
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    if (x in fx0..fx1 && y in fy0..fy1) continue
                    inBgSum += meanMotion[y * gw + x]
                    inBgCnt++
                }
            }
            val ox0 = (x0 - gw / 8).coerceAtLeast(0)
            val ox1 = (x1 + gw / 8).coerceAtMost(gw)
            val oy0 = (y0 - gh / 6).coerceAtLeast(0)
            val oy1 = (y1 + gh / 6).coerceAtMost(gh)
            var outSum = 0.0; var outCnt = 0
            for (y in oy0 until oy1) {
                for (x in ox0 until ox1) {
                    if (x in x0 until x1 && y in y0 until y1) continue
                    outSum += meanMotion[y * gw + x]
                    outCnt++
                }
            }
            if (inBgCnt < 4 || outCnt < 8) return 0f
            val inAvg = (inBgSum / inBgCnt).toFloat()
            val outAvg = (outSum / outCnt).toFloat()
            // Positive contrast when exterior gameplay moves markedly more than the webcam room backdrop!
            return ((outAvg - inAvg) / max(outAvg, 10f)).coerceIn(0f, 1f)
        }

        /** Measures temporal luma activity inside the candidate face box to distinguish living humans from frozen mannequins/posters. */
        fun interiorFaceMotion(faceX: Float, faceY: Float, faceW: Float, faceH: Float): Float {
            val fx0 = ((faceX - faceW * 0.50f) * gw).toInt().coerceIn(0, gw - 1)
            val fx1 = ((faceX + faceW * 0.50f) * gw).toInt().coerceIn(fx0 + 1, gw)
            val fy0 = ((faceY - faceH * 0.50f) * gh).toInt().coerceIn(0, gh - 1)
            val fy1 = ((faceY + faceH * 0.50f) * gh).toInt().coerceIn(fy0 + 1, gh)
            var sum = 0.0
            var cnt = 0
            for (y in fy0 until fy1) {
                for (x in fx0 until fx1) {
                    sum += meanMotion[y * gw + x]
                    cnt++
                }
            }
            return if (cnt > 0) (sum / cnt).toFloat() else 0f
        }
    }

    private fun buildTemporalMaps(frames: List<VisualFrameSample>): TemporalMaps {
        val gw = frames.first().width
        val gh = frames.first().height
        val n = frames.size
        val pixels = gw * gh
        val hEdgeHit = FloatArray(pixels)
        val vEdgeHit = FloatArray(pixels)
        val motionAcc = FloatArray(pixels)
        val skinAcc = FloatArray(pixels)

        var prevLuma: IntArray? = null
        for (fr in frames) {
            val luma = IntArray(pixels)
            val rgb = fr.rgb
            for (i in 0 until pixels) {
                val b = i * 3
                val r = rgb[b].toInt() and 0xFF
                val g = rgb[b + 1].toInt() and 0xFF
                val bl = rgb[b + 2].toInt() and 0xFF
                val l = (r * 77 + g * 150 + bl * 29) shr 8
                luma[i] = l
                val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * bl
                val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * bl
                if (l in 42..232 && cb in 76f..128f && cr in 131f..176f) {
                    skinAcc[i] += 1f
                }
            }
            for (y in 1 until gh - 1) {
                val row = y * gw
                for (x in 1 until gw - 1) {
                    val idx = row + x
                    val gx = abs(luma[idx + 1] - luma[idx - 1])
                    val gy = abs(luma[idx + gw] - luma[idx - gw])
                    // Also check chroma edge jumps so colored borders over equal-luma game are caught!
                    val bL = (idx - 1) * 3; val bR = (idx + 1) * 3
                    val bU = (idx - gw) * 3; val bD = (idx + gw) * 3
                    val cgx = abs((rgb[bR].toInt() and 0xFF) - (rgb[bL].toInt() and 0xFF)) +
                        abs((rgb[bR + 1].toInt() and 0xFF) - (rgb[bL + 1].toInt() and 0xFF)) +
                        abs((rgb[bR + 2].toInt() and 0xFF) - (rgb[bL + 2].toInt() and 0xFF))
                    val cgy = abs((rgb[bD].toInt() and 0xFF) - (rgb[bU].toInt() and 0xFF)) +
                        abs((rgb[bD + 1].toInt() and 0xFF) - (rgb[bU + 1].toInt() and 0xFF)) +
                        abs((rgb[bD + 2].toInt() and 0xFF) - (rgb[bU + 2].toInt() and 0xFF))
                    val localLuma = luma[idx]
                    val lumaThresh = if (localLuma < 70) 13 else 20
                    val chromaThresh = if (localLuma < 70) 36 else 54
                    if (gy >= lumaThresh || cgy >= chromaThresh) hEdgeHit[idx] += 1f
                    if (gx >= lumaThresh || cgx >= chromaThresh) vEdgeHit[idx] += 1f
                }
            }
            prevLuma?.let { prev ->
                for (i in 0 until pixels) {
                    motionAcc[i] += abs(luma[i] - prev[i]).toFloat()
                }
            }
            prevLuma = luma
        }

        val invN = 1f / n.toFloat()
        val invPairs = 1f / (n - 1).coerceAtLeast(1).toFloat()
        for (i in 0 until pixels) {
            hEdgeHit[i] *= invN
            vEdgeHit[i] *= invN
            motionAcc[i] *= invPairs
            skinAcc[i] *= invN
        }
        return TemporalMaps(gw, gh, hEdgeHit, vEdgeHit, motionAcc, skinAcc)
    }

    private fun refineOverlayContainer(
        maps: TemporalMaps,
        faceX: Float,
        faceY: Float,
        faceW: Float,
        faceH: Float,
        anchor: WebcamAnchor
    ): RefinedContainer {
        val gw = maps.gw
        val gh = maps.gh
        val fx = (faceX * gw).toInt().coerceIn(2, gw - 3)
        val fy = (faceY * gh).toInt().coerceIn(2, gh - 3)
        val fwPx = (faceW * gw).toInt().coerceAtLeast(3)
        val fhPx = (faceH * gh).toInt().coerceAtLeast(3)

        val minL = (fx - (fwPx * 3.0f).toInt()).coerceAtLeast(0)
        val maxL = (fx - (fwPx * 0.55f).toInt()).coerceIn(0, gw - 3)
        val minR = (fx + (fwPx * 0.55f).toInt()).coerceIn(2, gw - 1)
        val maxR = (fx + (fwPx * 3.0f).toInt()).coerceAtMost(gw - 1)

        val minT = (fy - (fhPx * 1.8f).toInt()).coerceAtLeast(0)
        val maxT = (fy - (fhPx * 0.50f).toInt()).coerceIn(0, gh - 3)
        val minB = (fy + (fhPx * 0.65f).toInt()).coerceIn(2, gh - 1)
        val maxB = (fy + (fhPx * 2.8f).toInt()).coerceAtMost(gh - 1)

        // First find strongest vertical boundary lines (left/right) over estimated vertical band
        val estT = (fy - (fhPx * 0.9f).toInt()).coerceIn(1, gh - 2)
        val estB = (fy + (fhPx * 1.4f).toInt()).coerceIn(estT + 2, gh - 1)
        val (bestL, scoreL) = findBestVerticalEdge(maps, minL, maxL, estT, estB, allowFrameEdge = true, isLeft = true)
        val (bestR, scoreR) = findBestVerticalEdge(maps, minR, maxR, estT, estB, allowFrameEdge = true, isLeft = false)

        val spanL = bestL.coerceIn(1, gw - 3)
        val spanR = bestR.coerceIn(spanL + 3, gw - 2)
        val (bestT, scoreT) = findBestHorizontalEdge(maps, minT, maxT, spanL, spanR, allowFrameEdge = true, isTop = true)
        val (bestB, scoreB) = findBestHorizontalEdge(maps, minB, maxB, spanL, spanR, allowFrameEdge = true, isTop = false)

        // Second pass: re-refine vertical edges along exact [bestT..bestB] for sub-pixel-tight rectangle IoU!
        val (refL, refScoreL) = findBestVerticalEdge(maps, minL, maxL, bestT.coerceAtLeast(1), bestB.coerceAtMost(gh - 2), allowFrameEdge = true, isLeft = true)
        val (refR, refScoreR) = findBestVerticalEdge(maps, minR, maxR, bestT.coerceAtLeast(1), bestB.coerceAtMost(gh - 2), allowFrameEdge = true, isLeft = false)

        // Score ONLY interior (non-screen-edge) boundaries for true border persistence so screen edges don't inflate score!
        val interiorScores = mutableListOf<Float>()
        if (refL > 2) interiorScores += refScoreL
        if (refR < gw - 3) interiorScores += refScoreR
        if (bestT > 2) interiorScores += scoreT
        if (bestB < gh - 3) interiorScores += scoreB
        val rectBorderPersistence = if (interiorScores.isNotEmpty()) interiorScores.average().toFloat() else 0f

        // Check circular/oval ring border persistence around face center (for round streamer cams!)
        val (circleRect, circleScore) = detectCircularOverlayRing(maps, faceX, faceY, faceW, faceH)

        if (circleScore >= 0.56f && circleScore > rectBorderPersistence + 0.08f) {
            return RefinedContainer(
                rect = clampRect(circleRect),
                shape = OverlayMaskShape.CIRCLE_OVAL,
                hasHardBorder = true,
                borderPersistence = circleScore
            )
        }

        if (rectBorderPersistence >= 0.48f && refR > refL + 5 && bestB > bestT + 5) {
            val rect = clampRect(
                NormalizedCropRect(
                    left = refL.toFloat() / gw,
                    top = bestT.toFloat() / gh,
                    width = (refR - refL).toFloat() / gw,
                    height = (bestB - bestT).toFloat() / gh
                )
            )
            // Sanity check: face must lie comfortably inside the refined container
            if (faceX in rect.left..(rect.left + rect.width) && faceY in rect.top..(rect.top + rect.height)) {
                return RefinedContainer(
                    rect = rect,
                    shape = OverlayMaskShape.ROUNDED_RECT,
                    hasHardBorder = true,
                    borderPersistence = rectBorderPersistence
                )
            }
        }

        // Borderless or green-screen webcam fallback: natural head+shoulders ROI anchored cleanly to nearest edge
        val fb = fallbackContainerFromFace(faceX, faceY, faceW, faceH, anchor)
        return fb.copy(
            shape = OverlayMaskShape.CHROMA_KEY,
            hasHardBorder = false,
            borderPersistence = max(rectBorderPersistence, circleScore)
        )
    }

    private fun findBestVerticalEdge(
        maps: TemporalMaps,
        xMin: Int,
        xMax: Int,
        y0: Int,
        y1: Int,
        allowFrameEdge: Boolean,
        isLeft: Boolean
    ): Pair<Int, Float> {
        val gw = maps.gw
        val safeY0 = y0.coerceIn(1, maps.gh - 2)
        val safeY1 = y1.coerceIn(safeY0 + 1, maps.gh - 1)
        val count = (safeY1 - safeY0).toFloat()
        var bestX = if (isLeft) xMin.coerceAtLeast(0) else xMax.coerceAtMost(gw - 1)
        var bestScore = 0f

        val lo = xMin.coerceIn(2, gw - 3)
        val hi = xMax.coerceIn(lo, gw - 3)
        for (x in lo..hi) {
            var sum = 0f
            for (y in safeY0 until safeY1) {
                val p = max(maps.vEdgePersist[y * gw + x], max(maps.vEdgePersist[y * gw + x - 1], maps.vEdgePersist[y * gw + x + 1]))
                sum += p
            }
            val score = sum / count
            if (score > bestScore) {
                bestScore = score
                bestX = x
            }
        }
        // If no interior border is found and search reaches frame edge, snap flush to screen edge (0 or gw-1)
        if (allowFrameEdge && bestScore < 0.45f) {
            if (isLeft && xMin <= 2) return 0 to bestScore
            if (!isLeft && xMax >= gw - 3) return (gw - 1) to bestScore
        }
        return bestX to bestScore
    }

    private fun findBestHorizontalEdge(
        maps: TemporalMaps,
        yMin: Int,
        yMax: Int,
        x0: Int,
        x1: Int,
        allowFrameEdge: Boolean,
        isTop: Boolean
    ): Pair<Int, Float> {
        val gw = maps.gw
        val gh = maps.gh
        val safeX0 = x0.coerceIn(1, gw - 2)
        val safeX1 = x1.coerceIn(safeX0 + 1, gw - 1)
        val count = (safeX1 - safeX0).toFloat()
        var bestY = if (isTop) yMin.coerceAtLeast(0) else yMax.coerceAtMost(gh - 1)
        var bestScore = 0f

        val lo = yMin.coerceIn(2, gh - 3)
        val hi = yMax.coerceIn(lo, gh - 3)
        for (y in lo..hi) {
            var sum = 0f
            for (x in safeX0 until safeX1) {
                val p = max(maps.hEdgePersist[y * gw + x], max(maps.hEdgePersist[(y - 1) * gw + x], maps.hEdgePersist[(y + 1) * gw + x]))
                sum += p
            }
            val score = sum / count
            if (score > bestScore) {
                bestScore = score
                bestY = y
            }
        }
        if (allowFrameEdge && bestScore < 0.45f) {
            if (isTop && yMin <= 2) return 0 to bestScore
            if (!isTop && yMax >= gh - 3) return (gh - 1) to bestScore
        }
        return bestY to bestScore
    }

    private fun detectCircularOverlayRing(
        maps: TemporalMaps,
        faceX: Float,
        faceY: Float,
        faceW: Float,
        faceH: Float
    ): Pair<NormalizedCropRect, Float> {
        val gw = maps.gw
        val gh = maps.gh
        val cx = faceX * gw
        val cy = (faceY + faceH * 0.08f) * gh
        val minRad = max(faceW * gw * 0.72f, faceH * gh * 0.68f).coerceAtLeast(4f)
        val maxRad = max(faceW * gw * 1.95f, faceH * gh * 1.65f).coerceAtMost(min(gw, gh) * 0.28f)
        if (maxRad <= minRad + 1f) {
            return NormalizedCropRect(faceX - faceW, faceY - faceH, faceW * 2f, faceH * 2f) to 0f
        }
        var bestR = minRad
        var bestScore = 0f
        val samples = 24
        var r = minRad
        while (r <= maxRad) {
            var hits = 0f
            var validPts = 0
            for (k in 0 until samples) {
                val ang = (2.0 * Math.PI * k) / samples
                val px = (cx + cos(ang) * r).toInt()
                val py = (cy + sin(ang) * r).toInt()
                if (px in 1 until gw - 1 && py in 1 until gh - 1) {
                    val idx = py * gw + px
                    hits += max(maps.hEdgePersist[idx], maps.vEdgePersist[idx])
                    validPts++
                }
            }
            if (validPts >= 18) {
                val sc = hits / validPts.toFloat()
                if (sc > bestScore) {
                    bestScore = sc
                    bestR = r
                }
            }
            r += 1.5f
        }
        val normRx = bestR / gw.toFloat()
        val normRy = bestR / gh.toFloat()
        val rect = clampRect(
            NormalizedCropRect(
                left = (faceX - normRx).coerceAtLeast(0f),
                top = (faceY + faceH * 0.08f - normRy).coerceAtLeast(0f),
                width = (normRx * 2f).coerceAtMost(0.40f),
                height = (normRy * 2f).coerceAtMost(0.50f)
            )
        )
        return rect to bestScore
    }

    private fun scoreZoneBorderEvidence(maps: TemporalMaps, zone: NormalizedCropRect): Float {
        val x0 = (zone.left * maps.gw).toInt().coerceIn(2, maps.gw - 3)
        val x1 = ((zone.left + zone.width) * maps.gw).toInt().coerceIn(x0 + 4, maps.gw - 2)
        val y0 = (zone.top * maps.gh).toInt().coerceIn(2, maps.gh - 3)
        val y1 = ((zone.top + zone.height) * maps.gh).toInt().coerceIn(y0 + 4, maps.gh - 2)
        val (_, bestV) = findBestVerticalEdge(maps, x0, x1, y0, y1, allowFrameEdge = false, isLeft = true)
        val (_, bestH) = findBestHorizontalEdge(maps, y0, y1, x0, x1, allowFrameEdge = false, isTop = true)
        return (bestV + bestH) * 0.5f
    }

    private fun fallbackContainerFromFace(
        faceX: Float,
        faceY: Float,
        faceW: Float,
        faceH: Float,
        anchor: WebcamAnchor
    ): RefinedContainer {
        val estW = (faceW * 2.55f).coerceIn(0.14f, 0.30f)
        val estH = (faceH * 2.25f).coerceIn(0.18f, 0.36f)
        var left = (faceX - estW * 0.5f).coerceIn(0f, (1f - estW).coerceAtLeast(0f))
        var top = (faceY - estH * 0.38f).coerceIn(0f, (1f - estH).coerceAtLeast(0f))
        // Snap gently when flush against outer edges
        if (left < 0.03f) left = 0f
        if (1f - (left + estW) < 0.03f) left = (1f - estW).coerceAtLeast(0f)
        if (top < 0.03f) top = 0f
        if (1f - (top + estH) < 0.03f) top = (1f - estH).coerceAtLeast(0f)
        return RefinedContainer(
            rect = clampRect(NormalizedCropRect(left, top, estW, estH)),
            shape = OverlayMaskShape.CHROMA_KEY,
            hasHardBorder = false,
            borderPersistence = 0f
        )
    }

    private fun classifyAnchor(x: Float, y: Float): WebcamAnchor = when {
        x <= 0.34f && y <= 0.38f -> WebcamAnchor.TOP_LEFT
        x >= 0.66f && y <= 0.38f -> WebcamAnchor.TOP_RIGHT
        x <= 0.34f && y >= 0.62f -> WebcamAnchor.BOTTOM_LEFT
        x >= 0.66f && y >= 0.62f -> WebcamAnchor.BOTTOM_RIGHT
        x <= 0.28f -> WebcamAnchor.LEFT_MID
        x >= 0.72f -> WebcamAnchor.RIGHT_MID
        y <= 0.26f -> WebcamAnchor.TOP_CENTER
        y >= 0.74f -> WebcamAnchor.BOTTOM_CENTER
        else -> WebcamAnchor.CUSTOM
    }

    private fun clampRect(r: NormalizedCropRect): NormalizedCropRect {
        val l = r.left.coerceIn(0f, 0.96f)
        val t = r.top.coerceIn(0f, 0.96f)
        val w = r.width.coerceIn(0.04f, (1f - l).coerceAtLeast(0.04f))
        val h = r.height.coerceIn(0.04f, (1f - t).coerceAtLeast(0.04f))
        return NormalizedCropRect(l, t, w, h)
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) * 0.5f
    }

    private fun stdDev(values: List<Float>): Float {
        if (values.size < 2) return 0f
        val mean = values.average().toFloat()
        val variance = values.sumOf { ((it - mean) * (it - mean)).toDouble() } / values.size
        return sqrt(variance).toFloat()
    }
}

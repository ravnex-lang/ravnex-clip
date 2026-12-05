package com.ravnex.clip.crop

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.ravnex.clip.director.CropTimeline
import com.ravnex.clip.director.DecodedRgbFrame
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.ShotDetectionEngine
import com.ravnex.clip.director.SourceShotIndex
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.CropQualityMetrics
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class DetectedFaceSample(
    val normX: Float,
    val normY: Float,
    val normW: Float,
    val normH: Float,
    val headYawDeg: Float = 0f,
    /** Normalized lip opening height (lipGapPx / faceHeightPx). Note: ML Kit contours only populate for the single largest face! */
    val lipApertureNorm: Float = 0f,
    /** Anonymous ML Kit persistent trackingId across consecutive frames (zero identity recognition). */
    val trackingId: Int? = null,
    val headRollDeg: Float = 0f,
    /** V4.5 High-res 12x8 grayscale mouth+chin patch extracted from 640px frame for EVERY face (fixes ML Kit 1-face contour limit!). */
    val mouthLumaPatch: ByteArray? = null,
    /** V4.5 High-res 12x4 forehead stability patch for lighting/exposure & micro head-motion compensation. */
    val browLumaPatch: ByteArray? = null,
    /** ML Kit smiling probability [0..1] (available for all faces; helps reject silent smiling listeners). */
    val smilingProb: Float = -1f,
    /** V4.5.2 ML Kit eye-open probabilities & head pitch for living-person vs frozen-mannequin separation. */
    val leftEyeOpenProb: Float = -1f,
    val rightEyeOpenProb: Float = -1f,
    val headPitchDeg: Float = 0f
)

data class SpeakerDecision(
    val selected: DetectedFaceSample?,
    val confidence: Float,
    val switchedFromPrevious: Boolean
)

data class RawFrameFocus(
    val timeMs: Long,
    val detectedX: Float?,
    val detectedY: Float?,
    val confidence: Float,
    val isSceneCut: Boolean,
    val secondaryX: Float? = null,
    val secondaryY: Float? = null,
    val secondaryZoom: Float = 1.15f,
    val faceW: Float = 0f,
    val faceH: Float = 0f,
    val activeMode: CropMode? = null,
    val zoom: Float = 1.0f,
    val secondaryFaceW: Float = 0f,
    val secondaryFaceH: Float = 0f,
    val splitStackedVertical: Boolean? = null,
    val fgLeft: Float = 0f,
    val fgTop: Float = 0f,
    val fgWidth: Float = 1f,
    val fgHeight: Float = 1f,
    val sceneId: Int = 0,
    val decisionReason: String = ""
)

/**
 * Immutable per-frame observation extracted ONCE per source clip interval (target-aspect independent!).
 * Can be safely shared read-only across 9:16, 4:5, 1:1, 16:9, etc. with ZERO cross-format mutable state leakage.
 */
data class FrameObservation(
    val relMs: Long,
    val faces: List<DetectedFaceSample>,
    val motionPos: Pair<Float, Float>?,
    val saliencyPos: Pair<Float, Float>?,
    val salientBox: NormalizedCropRect? = null,
    val isSceneCut: Boolean,
    val sceneDiffScore: Float = 0f,
    val audioRms: Float = 0.50f,
    /** V4.2 Exact clip-local decoded source presentation timestamp in microseconds. */
    val ptsUs: Long = relMs * 1000L,
    /** V4.5 Detected meaningful computer/monitor/slide/presentation screen bounding box (when visible). */
    val screenBox: NormalizedCropRect? = null,
    /** V4.5+ Offline ML Kit OCR boxes detected in this sampled frame (empty when OCR skipped). */
    val ocrBoxes: List<com.ravnex.clip.director.OcrBoxSample> = emptyList(),
    /** V4.5+ Speech-band spectral ratio [0..1] (`300..3400 Hz` / total audio energy; -1f when unavailable). */
    val speechBandRatio: Float = -1f
)

/** Immutable read-only visual/audio observations for one clip interval, reusable across all output ratios. */
data class ClipObservationSet(
    val sourcePath: String,
    val startMs: Long,
    val endMs: Long,
    val srcDisplayW: Int,
    val srcDisplayH: Int,
    val rotationDegrees: Int = 0,
    val sarNum: Int = 1,
    val sarDen: Int = 1,
    val observations: List<FrameObservation>,
    val motionFrameRatio: Float,
    val analysisTimeMs: Long,
    /** V4.2 Exact per-frame decoded shot boundaries (`[startPtsUs, endPtsUs)` in clip-local microseconds). */
    val shots: List<Shot> = emptyList(),
    val decodedFramePtsUs: List<Long> = emptyList(),
    val sampledRgbFrames: List<DecodedRgbFrame> = emptyList(),
    val isVfr: Boolean = false,
    /** V4.5+ Verified webcam container ROI, visual content classification, HUD zones, and 16kHz PCM for LR-ASD ONNX. */
    val detectedWebcamRoi: com.ravnex.clip.director.WebcamOverlayRoi? = null,
    val contentClassification: com.ravnex.clip.director.ContentClassificationResult? = null,
    val hudProtectedRects: List<NormalizedCropRect> = emptyList(),
    val sourceFingerprint: String = "",
    val pcm16kMono: ShortArray? = null,
    /** Genuine time-ordered ~25 Hz 112x112 grayscale face crops extracted ONLY on multi-face shots for LR-ASD! */
    val highRateFaceCropsByShot: Map<Int, List<com.ravnex.clip.director.HighRateFaceCropSample>> = emptyMap(),
    /** V4.7 Persistent active content area excluding baked-in source black bars (full 0..1 when none). */
    val activeContentRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f),
    val sourceBlackBarDetected: Boolean = false,
    /** V4.7 Detected embedded burned-in source subtitle boxes (from on-device OCR band analysis). */
    val embeddedSubtitleBoxes: List<NormalizedCropRect> = emptyList()
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
}

/** Validated two-panel split-screen geometry proven free of panel duplication and face-seam slicing. */
data class SplitPanelSolution(
    val stackedVertical: Boolean,
    val panelAspect: Float,
    val rectA: NormalizedCropRect,
    val rectB: NormalizedCropRect,
    val zoomA: Float,
    val zoomB: Float,
    val overlapIoU: Float,
    val valid: Boolean,
    val rejectReason: String = ""
) {
    val isValid: Boolean get() = valid
}

/** Structured per-scene decision telemetry (zero PII or user secrets) for debugging & V4.1/V4.2 verification. */
data class SceneDecisionLog(
    val sceneId: Int,
    val startMs: Long,
    val endMs: Long,
    val mode: CropMode,
    val reason: String,
    val avgConfidence: Float,
    val avgFaceCount: Float,
    val splitStackedVertical: Boolean? = null,
    val blurForegroundBox: NormalizedCropRect? = null,
    val fallbackApplied: Boolean = false
)

data class CropPlanResult(
    val resolvedMode: CropMode,
    val track: List<CropKeyframe>,
    val sceneSummaryTr: String,
    val metrics: CropQualityMetrics = CropQualityMetrics(),
    val sceneLogs: List<SceneDecisionLog> = emptyList(),
    val fallbackWarningTr: String? = null,
    /** V4.2 Exact deterministic timeline shared by Preview & GPU Render. */
    val timeline: CropTimeline? = null
)

/**
 * Pure-Kotlin V4.1 Scene-Aware Smart Crop & Multi-Format Composition Core (100% JVM unit-testable!).
 *
 * Key V4.1 Root-Cause Fixes over V4:
 *  1. Per-scene dynamic layout switching: segments every clip on hard cuts AND sustained composition changes
 *     (solo <-> duo <-> 3+ group), eliminating clip-wide stuck BLUR_BG / SPLIT_SCREEN!
 *  2. Multi-signal scene cut detector (luma MAD + RGB histogram L1 + 6x4 spatial tile diff) so indoor cuts
 *     with similar brightness ALWAYS reset tracking, lip history, and ROI smoothing immediately.
 *  3. Strict 5-gate Split-Screen validator (`validateSplitScreenPanels`): mathematically forbids duplicate
 *     single-person panels (`4862` bug), overlapping scene clones, and face-slicing split dividers (`4863` bug).
 *  4. Group-Fit-First + Tight Smart `BLUR_BG`: fits close groups in 1 sharp full-bleed panel whenever physically
 *     possible; when blur is truly unavoidable, crops empty margins to maximize sharp foreground area.
 *  5. Subject-prior saliency suppressing tiled floors and side door frames (`4858–4860` bug).
 *  6. Strict corner-webcam validator preventing multi-person room videos from being misclassified as gaming.
 *  7. Zero cross-format state leakage: reads immutable `ClipObservationSet` and produces identical format-specific
 *     plans regardless of export order (e.g. [9:16,4:5,1:1] == [1:1,4:5,9:16] == independent single-format runs).
 */
object CropTrackMath {

    const val TARGET_ASPECT = 9f / 16f

    private enum class SceneBucket { NONE, SOLO, DUO, GROUP }

    fun trackKeyFor(face: DetectedFaceSample): Int =
        face.trackingId ?: (10_000 + (face.normX * 6f).toInt().coerceIn(0, 5) * 10 + (face.normY * 4f).toInt().coerceIn(0, 3))

    /**
     * Multi-signal scene cut detector over compact `gw × gh` RGB byte arrays (length = gw * gh * 3).
     * Combines global luma MAD, 16-bin RGB histogram L1 distance, and 6x4 spatial tile mean diff so
     * hard cuts inside the same room (similar overall exposure) are reliably caught.
     */
    fun detectSceneCutRgb(prevRgb: ByteArray, curRgb: ByteArray, gw: Int, gh: Int): Pair<Boolean, Float> {
        val pixels = gw * gh
        if (prevRgb.size < pixels * 3 || curRgb.size < pixels * 3 || pixels <= 0) return false to 0f

        var lumaDiffSum = 0L
        val histPrev = IntArray(48) // 16 bins x 3 channels
        val histCur = IntArray(48)

        val tileCols = 6
        val tileRows = 4
        val tileCount = tileCols * tileRows
        val tileDiffSum = LongArray(tileCount)
        val tilePixels = IntArray(tileCount)

        for (y in 0 until gh) {
            val tr = (y * tileRows / gh).coerceIn(0, tileRows - 1)
            for (x in 0 until gw) {
                val tc = (x * tileCols / gw).coerceIn(0, tileCols - 1)
                val tIdx = tr * tileCols + tc
                val base = (y * gw + x) * 3

                val pr = prevRgb[base].toInt() and 0xFF
                val pg = prevRgb[base + 1].toInt() and 0xFF
                val pb = prevRgb[base + 2].toInt() and 0xFF
                val cr = curRgb[base].toInt() and 0xFF
                val cg = curRgb[base + 1].toInt() and 0xFF
                val cb = curRgb[base + 2].toInt() and 0xFF

                val pLuma = (pr * 77 + pg * 150 + pb * 29) shr 8
                val cLuma = (cr * 77 + cg * 150 + cb * 29) shr 8
                lumaDiffSum += abs(cLuma - pLuma)

                histPrev[pr shr 4]++
                histPrev[16 + (pg shr 4)]++
                histPrev[32 + (pb shr 4)]++
                histCur[cr shr 4]++
                histCur[16 + (cg shr 4)]++
                histCur[32 + (cb shr 4)]++

                val rgbDiff = (abs(cr - pr) + abs(cg - pg) + abs(cb - pb)) / 3
                tileDiffSum[tIdx] += rgbDiff
                tilePixels[tIdx]++
            }
        }

        val lumaMad = lumaDiffSum.toFloat() / (pixels * 255f)
        val totalRgbDiff = tileDiffSum.sum()
        val rgbMad = totalRgbDiff.toFloat() / (pixels * 255f)
        var histL1 = 0L
        for (i in 0 until 48) histL1 += abs(histCur[i] - histPrev[i])
        val histDist = histL1.toFloat() / (pixels * 6f) // normalized [0..1]

        var changedTiles = 0
        for (t in 0 until tileCount) {
            if (tilePixels[t] > 0 && (tileDiffSum[t].toFloat() / tilePixels[t]) >= 26f) {
                changedTiles++
            }
        }
        val tileRatio = changedTiles.toFloat() / tileCount.toFloat()

        val score = (max(lumaMad, rgbMad) * 1.4f + histDist * 1.1f + tileRatio * 0.55f).coerceIn(0f, 3f)
        val isCut = lumaMad >= 0.175f ||
            rgbMad >= 0.21f ||
            (histDist >= 0.27f && tileRatio >= 0.45f) ||
            (tileRatio >= 0.70f && max(lumaMad, rgbMad) >= 0.12f) ||
            (histDist >= 0.36f && max(lumaMad, rgbMad) >= 0.08f)
        return isCut to score
    }

    /**
     * Subject-aware foreground saliency & motion centroid over compact RGB grids.
     * Strongly attenuates bottom floor strip (`y > 0.78`) and side door-frame edges (`x < 0.06 || x > 0.94`)
     * while gently prioritizing upper-center human/subject regions and bright central objects/screens.
     */
    fun computeSubjectSaliencyRgb(
        curRgb: ByteArray,
        prevRgb: ByteArray?,
        gw: Int,
        gh: Int,
        isSceneCut: Boolean
    ): Triple<Pair<Float, Float>?, Pair<Float, Float>?, NormalizedCropRect?> {
        val pixels = gw * gh
        if (curRgb.size < pixels * 3 || gw < 6 || gh < 6) return Triple(null, null, null)

        // 1. Motion centroid (only when not a scene cut, strongly suppressing floor, ceiling lamps, and side door edges)
        var motionPos: Pair<Float, Float>? = null
        if (prevRgb != null && prevRgb.size >= pixels * 3 && !isSceneCut) {
            var mWeightSum = 0f
            var mSumX = 0f
            var mSumY = 0f
            for (y in 0 until gh) {
                val ny = (y + 0.5f) / gh
                val yWeight = when {
                    ny > 0.74f -> 0.08f // suppress floor/foot shadows & desk-edge reflections
                    ny < 0.12f -> 0.10f // suppress studio ceiling lamps / softbox flicker
                    else -> 1.0f
                }
                for (x in 0 until gw) {
                    val nx = (x + 0.5f) / gw
                    val xWeight = if (nx < 0.10f || nx > 0.90f) 0.15f else 1.0f
                    val base = (y * gw + x) * 3
                    val cr = curRgb[base].toInt() and 0xFF
                    val cg = curRgb[base + 1].toInt() and 0xFF
                    val cb = curRgb[base + 2].toInt() and 0xFF
                    val curLuma = (cr * 77 + cg * 150 + cb * 29) shr 8
                    val curSat = (max(cr, max(cg, cb)) - min(cr, min(cg, cb))).toFloat() / 255f
                    // Reject blown-out specular studio lamp glare
                    val lampAtten = if (curLuma > 232 && curSat < 0.14f) 0.05f else 1.0f
                    val dr = abs(cr - (prevRgb[base].toInt() and 0xFF))
                    val dg = abs(cg - (prevRgb[base + 1].toInt() and 0xFF))
                    val db = abs(cb - (prevRgb[base + 2].toInt() and 0xFF))
                    val diff = (dr + dg + db) / 3
                    if (diff > 18) {
                        val w = diff.toFloat() * diff.toFloat() * yWeight * xWeight * lampAtten
                        mWeightSum += w
                        mSumX += nx * w
                        mSumY += ny * w
                    }
                }
            }
            if (mWeightSum >= 24_000f) {
                motionPos = (mSumX / mWeightSum).coerceIn(0.14f, 0.86f) to (mSumY / mWeightSum).coerceIn(0.20f, 0.68f)
            }
        }

        // 2. Compositional subject + object saliency (anti-lamp, anti-floor, anti-door-edge!)
        var salWeightSum = 0f
        var salSumX = 0f
        var salSumY = 0f
        var boxMinX = 1f
        var boxMaxX = 0f
        var boxMinY = 1f
        var boxMaxY = 0f
        var salientPx = 0

        val luma = IntArray(pixels)
        for (i in 0 until pixels) {
            val b = i * 3
            val r = curRgb[b].toInt() and 0xFF
            val g = curRgb[b + 1].toInt() and 0xFF
            val bl = curRgb[b + 2].toInt() and 0xFF
            luma[i] = (r * 77 + g * 150 + bl * 29) shr 8
        }

        for (y in 1 until gh - 1) {
            val ny = (y + 0.5f) / gh
            val floorAtten = when {
                ny > 0.72f -> 0.08f
                ny > 0.64f -> 0.35f
                ny < 0.12f -> 0.12f // ceiling lights / lamps
                else -> 1.0f
            }
            for (x in 1 until gw - 1) {
                val nx = (x + 0.5f) / gw
                val edgeAtten = when {
                    nx < 0.10f || nx > 0.90f -> 0.10f // door frames & side wall trims
                    nx < 0.16f || nx > 0.84f -> 0.45f
                    else -> 1.0f
                }
                val dxC = (nx - 0.50f) / 0.32f
                val dyC = (ny - 0.44f) / 0.25f
                val centerPrior = exp((-0.5 * (dxC * dxC + dyC * dyC)).toDouble()).toFloat().coerceAtLeast(0.10f)

                val idx = y * gw + x
                val gx = abs(luma[idx + 1] - luma[idx - 1])
                val gy = abs(luma[idx + gw] - luma[idx - gw])
                val grad = gx + gy

                val b = idx * 3
                val r = curRgb[b].toInt() and 0xFF
                val g = curRgb[b + 1].toInt() and 0xFF
                val bl = curRgb[b + 2].toInt() and 0xFF

                val chromaSat = (max(r, max(g, bl)) - min(r, min(g, bl))).toFloat() / 255f
                // Reject blown-out specular studio lamps / ceiling softboxes (bright white, low saturation)
                val isBlownOutLamp = luma[idx] > 232 && chromaSat < 0.14f
                // Reject pure tall architectural vertical edges near sides (door frames / wall corners)
                val isDoorVertical = (nx < 0.20f || nx > 0.80f) && gx > 35 && gy < 12

                // Subtle skin-tone chroma hint (YCbCr inclusive range) + vivid foreground object contrast
                val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * bl
                val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * bl
                val isSkinLike = luma[idx] in 45..228 && cb in 76f..128f && cr in 131f..176f

                val rawScore = when {
                    isBlownOutLamp -> 1.5f
                    isDoorVertical -> 2.0f
                    else -> (if (grad > 30) grad.toFloat() * 0.42f else 0f) +
                        (if (isSkinLike) 52f else 0f) +
                        (if (chromaSat > 0.22f && luma[idx] in 45..228) chromaSat * 34f else 0f)
                }
                val weight = rawScore * centerPrior * floorAtten * edgeAtten
                if (weight > 12f) {
                    salWeightSum += weight
                    salSumX += nx * weight
                    salSumY += ny * weight
                    if (weight > 28f && ny in 0.14f..0.72f && nx in 0.12f..0.88f) {
                        if (nx < boxMinX) boxMinX = nx
                        if (nx > boxMaxX) boxMaxX = nx
                        if (ny < boxMinY) boxMinY = ny
                        if (ny > boxMaxY) boxMaxY = ny
                        salientPx++
                    }
                }
            }
        }

        val saliencyPos = if (salWeightSum >= 520f) {
            // Conservatively blend 30% toward compositional center so empty walls/lamps never hijack focus
            val cx = (salSumX / salWeightSum) * 0.70f + 0.50f * 0.30f
            val cy = (salSumY / salWeightSum) * 0.70f + 0.44f * 0.30f
            cx.coerceIn(0.18f, 0.82f) to cy.coerceIn(0.22f, 0.64f)
        } else null

        val salientBox = if (salientPx >= (pixels * 0.04f).toInt() && boxMaxX > boxMinX + 0.10f && boxMaxY > boxMinY + 0.10f) {
            NormalizedCropRect(
                left = (boxMinX - 0.04f).coerceIn(0f, 0.9f),
                top = (boxMinY - 0.04f).coerceIn(0f, 0.9f),
                width = (boxMaxX - boxMinX + 0.08f).coerceIn(0.12f, 1f),
                height = (boxMaxY - boxMinY + 0.08f).coerceIn(0.12f, 1f)
            )
        } else null

        return Triple(motionPos, saliencyPos, salientBox)
    }

    /**
     * V4.5 Meaningful Computer / Monitor / Slide / Presentation Screen Detector:
     * Identifies structured interior rectangular display areas (high horizontal text/UI stroke density,
     * well-lit non-blown-out surface `luma in 75..228`, low skin fraction) so education/tech/laptop
     * scenes preserve readable screen content alongside the speaker and NEVER drift to lamps/doors!
     */
    fun detectMeaningfulScreenBox(curRgb: ByteArray, gw: Int, gh: Int): NormalizedCropRect? {
        val pixels = gw * gh
        if (curRgb.size < pixels * 3 || gw < 16 || gh < 12) return null

        val luma = IntArray(pixels)
        val isSkin = BooleanArray(pixels)
        val isLamp = BooleanArray(pixels)
        for (i in 0 until pixels) {
            val b = i * 3
            val r = curRgb[b].toInt() and 0xFF
            val g = curRgb[b + 1].toInt() and 0xFF
            val bl = curRgb[b + 2].toInt() and 0xFF
            val l = (r * 77 + g * 150 + bl * 29) shr 8
            luma[i] = l
            val sat = (max(r, max(g, bl)) - min(r, min(g, bl))).toFloat() / 255f
            isLamp[i] = l > 236 && sat < 0.12f
            val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * bl
            val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * bl
            isSkin[i] = l in 45..228 && cb in 76f..128f && cr in 131f..176f
        }

        // Partition frame into an 8x6 tile grid and find high-structure display/text/UI tiles
        val cols = 8
        val rows = 6
        val screenTile = BooleanArray(cols * rows)
        var screenTileCount = 0

        for (tr in 0 until rows) {
            val y0 = (tr * gh) / rows
            val y1 = ((tr + 1) * gh) / rows
            val nyMid = (tr + 0.5f) / rows
            if (nyMid < 0.10f || nyMid > 0.88f) continue // exclude ceiling & floor strips
            for (tc in 0 until cols) {
                val x0 = (tc * gw) / cols
                val x1 = ((tc + 1) * gw) / cols
                var cnt = 0
                var textEdges = 0
                var structuredLuma = 0
                var skinCnt = 0
                var lampCnt = 0
                for (y in max(1, y0) until min(gh - 1, y1)) {
                    for (x in max(1, x0) until min(gw - 1, x1)) {
                        val idx = y * gw + x
                        cnt++
                        val gx = abs(luma[idx + 1] - luma[idx - 1])
                        val gy = abs(luma[idx + gw] - luma[idx - gw])
                        // High-frequency crisp text/UI contrast (both light-mode & dark-mode IDE/terminal screens!)
                        if (gx >= 28 || (gx >= 18 && gy >= 18)) textEdges++
                        if (luma[idx] in 70..230 || luma[idx] in 15..52) structuredLuma++
                        if (isSkin[idx]) skinCnt++
                        if (isLamp[idx]) lampCnt++
                    }
                }
                if (cnt >= 8) {
                    val edgeFrac = textEdges.toFloat() / cnt
                    val skinFrac = skinCnt.toFloat() / cnt
                    val lampFrac = lampCnt.toFloat() / cnt
                    val lumaOk = structuredLuma.toFloat() / cnt >= 0.65f
                    if (edgeFrac >= 0.24f && skinFrac < 0.22f && lampFrac < 0.25f && lumaOk) {
                        screenTile[tr * cols + tc] = true
                        screenTileCount++
                    }
                }
            }
        }

        // Require at least 4 contiguous/clustered structured display tiles (avoids isolated small wall clutter)
        if (screenTileCount < 4) return null

        // Keep only tiles with at least 1 active 4-connected neighbor so scattered wall patterns are rejected
        var minC = cols; var maxC = -1; var minR = rows; var maxR = -1; var connected = 0
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (!screenTile[r * cols + c]) continue
                val hasNeighbor = (c > 0 && screenTile[r * cols + c - 1]) ||
                    (c + 1 < cols && screenTile[r * cols + c + 1]) ||
                    (r > 0 && screenTile[(r - 1) * cols + c]) ||
                    (r + 1 < rows && screenTile[(r + 1) * cols + c])
                if (hasNeighbor) {
                    connected++
                    if (c < minC) minC = c
                    if (c > maxC) maxC = c
                    if (r < minR) minR = r
                    if (r > maxR) maxR = r
                }
            }
        }
        if (connected < 4 || maxC < minC || maxR < minR) return null

        val left = (minC.toFloat() / cols).coerceIn(0f, 0.90f)
        val right = ((maxC + 1).toFloat() / cols).coerceIn(left + 0.12f, 1f)
        val top = (minR.toFloat() / rows).coerceIn(0f, 0.85f)
        val bottom = ((maxR + 1).toFloat() / rows).coerceIn(top + 0.14f, 1f)
        val boxW = right - left
        val boxH = bottom - top
        // Fill check: bounding box should be genuinely rectangular/filled (>= 42% density)
        val boxTiles = ((maxC - minC + 1) * (maxR - minR + 1)).coerceAtLeast(1)
        if (connected.toFloat() / boxTiles < 0.42f) return null
        if (boxW < 0.20f || boxH < 0.20f) return null
        return NormalizedCropRect(left = left, top = top, width = boxW, height = boxH)
    }

    /**
     * V3/V4.1 Audio-Visual Synchronized Active Speaker Estimator.
     * Combines multi-frame lip oscillation (ONLY credited when audio RMS confirms real speech),
     * prominence, forward gaze, and anonymous track-ID continuity with hysteresis.
     */
    fun selectActiveSpeakerV3(
        faces: List<DetectedFaceSample>,
        lipHistoryByTrack: Map<Int, List<Float>>,
        audioRms: Float,
        currentTrackKey: Int?,
        pendingSwitchTrackKey: Int?,
        pendingSwitchStreak: Int
    ): Triple<SpeakerDecision, Int?, Int> {
        if (faces.isEmpty()) {
            return Triple(SpeakerDecision(null, 0f, false), null, 0)
        }
        if (faces.size == 1) {
            val only = faces.first()
            val key = trackKeyFor(only)
            return Triple(SpeakerDecision(only, 0.92f, currentTrackKey != null && currentTrackKey != key), null, 0)
        }

        val speechActive = audioRms >= 0.16f
        val scored = faces.map { f ->
            val key = trackKeyFor(f)
            val hist = lipHistoryByTrack[key].orEmpty() + f.lipApertureNorm
            val recent = hist.takeLast(5)
            val lipStd = stdDev(recent)
            val lipDelta = if (recent.size >= 2) abs(recent.last() - recent[recent.size - 2]) else 0f

            val avSpeechScore = if (speechActive) {
                val energyWeight = ((audioRms - 0.12f) / 0.65f).coerceIn(0.35f, 1.2f)
                ((lipStd * 22f + lipDelta * 12f) * energyWeight).coerceAtMost(1.65f)
            } else {
                0f
            }

            val areaScore = (sqrt((f.normW * f.normH).toDouble()).toFloat() * 1.4f).coerceAtMost(0.55f)
            val frontBonus = (1f - (abs(f.headYawDeg) / 90f).coerceIn(0f, 1f)) * 0.20f
            val continuity = if (currentTrackKey != null && key == currentTrackKey) 0.34f else 0f

            Triple(f, key, avSpeechScore + areaScore + frontBonus + continuity)
        }.sortedByDescending { it.third }

        val top = scored[0]
        val second = scored[1]
        val margin = (top.third - second.third).coerceAtLeast(0f)
        val rawConfidence = when {
            !speechActive -> 0.40f
            margin >= 0.35f -> 0.90f
            margin >= 0.18f -> 0.72f
            else -> 0.45f
        }

        val currentStillVisible = currentTrackKey != null && scored.any { it.second == currentTrackKey }
        if (currentStillVisible && top.second != currentTrackKey) {
            val newStreak = if (pendingSwitchTrackKey == top.second) pendingSwitchStreak + 1 else 1
            val overwhelming = speechActive && margin >= 0.55f
            if (!overwhelming && newStreak < 2) {
                val stayFace = scored.first { it.second == currentTrackKey }.first
                return Triple(SpeakerDecision(stayFace, 0.65f, false), top.second, newStreak)
            }
            return Triple(SpeakerDecision(top.first, rawConfidence, true), null, 0)
        }

        return Triple(SpeakerDecision(top.first, rawConfidence, currentTrackKey != null && currentTrackKey != top.second), null, 0)
    }

    /** Backwards-compatible V2 helper kept for comparative regression tests. */
    fun selectActiveSpeaker(
        faces: List<DetectedFaceSample>,
        prevLipBySlot: Map<Int, Float>,
        prevPrimaryX: Float?
    ): DetectedFaceSample? {
        if (faces.isEmpty()) return null
        if (faces.size == 1) return faces.first()
        return faces.maxByOrNull { f ->
            val slot = (f.normX * 4f).toInt().coerceIn(0, 3)
            val prevLip = prevLipBySlot[slot] ?: f.lipApertureNorm
            val lipDelta = abs(f.lipApertureNorm - prevLip)
            val speakingScore = (lipDelta * 14f).coerceAtMost(1.2f) + (f.lipApertureNorm * 3.5f).coerceAtMost(0.45f)
            val areaScore = (f.normW * f.normH * 5.0f).coerceAtMost(1.0f)
            val frontBonus = (1f - (abs(f.headYawDeg) / 90f).coerceIn(0f, 1f)) * 0.22f
            val continuity = if (prevPrimaryX != null) {
                (1f - abs(f.normX - prevPrimaryX)).coerceIn(0f, 1f) * 0.28f
            } else 0f
            speakingScore + areaScore + frontBonus + continuity
        }
    }

    // -------------------------------------------------------------------------
    // V4.1 STRICT SPLIT-SCREEN, GROUP-FIT, SMART BLUR & GAMING VALIDATORS
    // -------------------------------------------------------------------------

    fun rectIoU(a: NormalizedCropRect, b: NormalizedCropRect): Float {
        val ix1 = max(a.left, b.left)
        val iy1 = max(a.top, b.top)
        val ix2 = min(a.left + a.width, b.left + b.width)
        val iy2 = min(a.top + a.height, b.top + b.height)
        val iw = (ix2 - ix1).coerceAtLeast(0f)
        val ih = (iy2 - iy1).coerceAtLeast(0f)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val union = (a.width * a.height) + (b.width * b.height) - inter
        return if (union > 0f) (inter / union).coerceIn(0f, 1f) else 0f
    }

    fun horizontalOverlapFraction(a: NormalizedCropRect, b: NormalizedCropRect): Float {
        val ix1 = max(a.left, b.left)
        val ix2 = min(a.left + a.width, b.left + b.width)
        val iw = (ix2 - ix1).coerceAtLeast(0f)
        val minW = min(a.width, b.width).coerceAtLeast(0.001f)
        return (iw / minW).coerceIn(0f, 1f)
    }

    /** True when the face's core head+chin+ears bounding box lies safely inside [rect]. */
    fun isFaceStrictlySafeInRect(f: DetectedFaceSample, r: NormalizedCropRect, margin: Float = 0.28f): Boolean {
        val padX = f.normW * (0.50f + margin * 0.45f)
        val padTop = f.normH * (0.58f + margin * 0.40f)
        val padBot = f.normH * (0.52f + margin * 0.25f)
        val reqL = (f.normX - padX).coerceAtLeast(0f)
        val reqR = (f.normX + padX).coerceAtMost(1f)
        val reqT = (f.normY - padTop).coerceAtLeast(0f)
        val reqB = (f.normY + padBot).coerceAtMost(1f)
        return reqL >= r.left - 0.015f &&
            reqR <= r.left + r.width + 0.015f &&
            reqT >= r.top - 0.015f &&
            reqB <= r.top + r.height + 0.015f
    }

    /** True when any prominent face in [allFaces] is partially sliced (cut in half) by the boundaries of [r]. */
    fun isAnyFaceSlicedByRect(allFaces: List<DetectedFaceSample>, r: NormalizedCropRect): Boolean {
        val rR = r.left + r.width
        val rB = r.top + r.height
        for (f in allFaces) {
            if (f.normW < 0.045f || f.normH < 0.055f) continue
            val fL = (f.normX - f.normW * 0.46f).coerceIn(0f, 1f)
            val fR = (f.normX + f.normW * 0.46f).coerceIn(0f, 1f)
            val fT = (f.normY - f.normH * 0.48f).coerceIn(0f, 1f)
            val fB = (f.normY + f.normH * 0.48f).coerceIn(0f, 1f)
            val fArea = ((fR - fL) * (fB - fT)).coerceAtLeast(0.0001f)
            val iw = (min(fR, rR) - max(fL, r.left)).coerceAtLeast(0f)
            val ih = (min(fB, rB) - max(fT, r.top)).coerceAtLeast(0f)
            val cov = (iw * ih) / fArea
            if (cov in 0.10f..0.88f) return true
        }
        return false
    }

    private fun isFaceCenterInsideRect(f: DetectedFaceSample, r: NormalizedCropRect): Boolean =
        f.normX in (r.left + 0.01f)..(r.left + r.width - 0.01f) &&
            f.normY in (r.top + 0.01f)..(r.top + r.height - 0.01f)

    /**
     * V4.1 5-Gate Split-Screen Validator:
     *  Gate 1: Distinct subjects (never same trackingId or colliding positions).
     *  Gate 2: Both Face A & Face B strictly safe inside their own panel (head, chin, ears uncut).
     *  Gate 3: Zero cross-duplication (Panel A must NOT contain Face B; Panel B must NOT contain Face A).
     *  Gate 4: Disjoint ROIs (rectIoU <= 0.16 && horizontalOverlap <= 0.22 — never shows same full scene twice!).
     *  Gate 5: Zero face-seam slicing (NO prominent face cut in half by a panel boundary or split divider!).
     */
    fun validateSplitScreenPanels(
        faceA: DetectedFaceSample,
        faceB: DetectedFaceSample,
        allFaces: List<DetectedFaceSample>,
        srcDisplayW: Int,
        srcDisplayH: Int,
        targetAspect: Float,
        faceSafeMargin: Float = 0.36f,
        forceStacked: Boolean? = null
    ): SplitPanelSolution {
        val empty = NormalizedCropRect(0f, 0f, 1f, 1f)
        if (srcDisplayW <= 0 || srcDisplayH <= 0) {
            return SplitPanelSolution(forceStacked ?: (targetAspect < 0.95f), targetAspect, empty, empty, 1f, 1f, 1f, false, "invalid_source_dims")
        }

        // Gate 1: Distinct person identity & physical separation
        if (faceA.trackingId != null && faceB.trackingId != null && faceA.trackingId == faceB.trackingId) {
            return SplitPanelSolution(forceStacked ?: (targetAspect < 0.95f), targetAspect, empty, empty, 1f, 1f, 1f, false, "duplicate_tracking_id")
        }
        val ordered = listOf(faceA, faceB).sortedBy { it.normX }
        val leftFace = ordered[0]
        val rightFace = ordered[1]
        val sepX = abs(rightFace.normX - leftFace.normX)
        val sepY = abs(rightFace.normY - leftFace.normY)
        val minSepX = max(0.22f, (leftFace.normW + rightFace.normW) * 1.10f)
        if (sepX < minSepX && sepY < 0.28f) {
            return SplitPanelSolution(forceStacked ?: (targetAspect < 0.95f), targetAspect, empty, empty, 1f, 1f, 1f, false, "faces_too_close_for_split")
        }

        val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat()
        // Try preferred layout first, then secondary layout if preferred fails safety
        val orientations = when (forceStacked) {
            true -> listOf(true)
            false -> listOf(false)
            null -> if (targetAspect < 0.92f) listOf(true, false) else listOf(false, true)
        }
        var lastReject = "split_gates_failed"

        for (stacked in orientations) {
            val panelAspect = if (stacked) targetAspect / 0.496f else targetAspect * 0.496f
            // Reject extreme skinny/wide panel shapes that distort framing
            if (panelAspect < 0.38f || panelAspect > 2.35f) {
                lastReject = "unusable_panel_aspect_${"%.2f".format(panelAspect)}"
                continue
            }
            val baseW = if (srcAspect > panelAspect) (panelAspect / srcAspect).coerceIn(0.05f, 1f) else 1f
            // Target non-overlapping panel width bounded by speaker separation
            val maxDisjointW = (sepX * 0.90f).coerceIn(0.18f, 0.56f)
            val neededZoom = if (baseW > maxDisjointW) (baseW / maxDisjointW).coerceIn(1.05f, 2.25f) else 1.05f

            val zoomCandList = listOf(neededZoom, (neededZoom * 1.12f).coerceAtMost(2.25f), 1.05f).distinct()
            for (zCand in zoomCandList) {
                val rectA = toNormalizedCropRect(
                    srcDisplayW = srcDisplayW,
                    srcDisplayH = srcDisplayH,
                    focusX = leftFace.normX,
                    focusY = leftFace.normY,
                    zoom = zCand,
                    targetAspect = panelAspect,
                    faceW = leftFace.normW,
                    faceH = leftFace.normH,
                    faceSafeMargin = faceSafeMargin
                )
                val rectB = toNormalizedCropRect(
                    srcDisplayW = srcDisplayW,
                    srcDisplayH = srcDisplayH,
                    focusX = rightFace.normX,
                    focusY = rightFace.normY,
                    zoom = zCand,
                    targetAspect = panelAspect,
                    faceW = rightFace.normW,
                    faceH = rightFace.normH,
                    faceSafeMargin = faceSafeMargin
                )

                val iou = rectIoU(rectA, rectB)
                val hOv = horizontalOverlapFraction(rectA, rectB)

                if (!isFaceStrictlySafeInRect(leftFace, rectA, margin = 0.24f) ||
                    !isFaceStrictlySafeInRect(rightFace, rectB, margin = 0.24f)
                ) {
                    lastReject = "face_clipped_inside_panel"
                    continue
                }
                if (isFaceCenterInsideRect(rightFace, rectA) || isFaceCenterInsideRect(leftFace, rectB)) {
                    lastReject = "cross_panel_duplicate_subject"
                    continue
                }
                if (iou > 0.16f || hOv > 0.22f) {
                    lastReject = "excessive_panel_roi_overlap_iou_${"%.2f".format(iou)}"
                    continue
                }
                if (isAnyFaceSlicedByRect(allFaces, rectA) || isAnyFaceSlicedByRect(allFaces, rectB)) {
                    lastReject = "panel_boundary_slices_face"
                    continue
                }

                // Derive actual realized zooms (accounting for face-safety zoom back-off inside toNormalizedCropRect)
                val actualZoomA = (baseW / rectA.width.coerceAtLeast(0.05f)).coerceIn(1.0f, 2.25f)
                val actualZoomB = (baseW / rectB.width.coerceAtLeast(0.05f)).coerceIn(1.0f, 2.25f)
                return SplitPanelSolution(
                    stackedVertical = stacked,
                    panelAspect = panelAspect,
                    rectA = rectA,
                    rectB = rectB,
                    zoomA = actualZoomA,
                    zoomB = actualZoomB,
                    overlapIoU = iou,
                    valid = true,
                    rejectReason = ""
                )
            }
        }
        return SplitPanelSolution(targetAspect < 0.95f, targetAspect, empty, empty, 1f, 1f, 1f, false, lastReject)
    }

    /**
     * Checks whether ALL prominent people in a multi-person scene fit simultaneously (uncut, with margin!)
     * inside ONE single crisp [targetAspect] full-bleed crop window.
     * Eliminates unnecessary BLUR_BG and unnecessary SPLIT_SCREEN on 1:1, 4:5, 3:4, and compact 9:16 groups!
     */
    fun canFitGroupInSingleCrop(
        sceneObservations: List<FrameObservation>,
        srcDisplayW: Int,
        srcDisplayH: Int,
        targetAspect: Float,
        faceSafeMargin: Float = 0.36f
    ): Triple<Boolean, Pair<Float, Float>, Pair<Float, Float>> {
        if (srcDisplayW <= 0 || srcDisplayH <= 0) return Triple(false, 0.5f to 0.44f, 0f to 0f)
        val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat()
        val baseW = if (srcAspect > targetAspect) (targetAspect / srcAspect).coerceIn(0.05f, 1f) else 1f
        val baseH = if (srcAspect > targetAspect) 1f else (srcAspect / targetAspect).coerceIn(0.05f, 1f)

        val multiFrames = sceneObservations.filter { it.faces.size >= 2 }
        if (multiFrames.isEmpty()) return Triple(false, 0.5f to 0.44f, 0f to 0f)

        var fitFrames = 0
        var sumCx = 0f
        var sumCy = 0f
        var maxSpanW = 0f
        var maxSpanH = 0f

        for (obs in multiFrames) {
            val prom = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }.ifEmpty { obs.faces }
            val minX = prom.minOf { (it.normX - it.normW * (0.58f + faceSafeMargin * 0.45f)).coerceAtLeast(0f) }
            val maxX = prom.maxOf { (it.normX + it.normW * (0.58f + faceSafeMargin * 0.45f)).coerceAtMost(1f) }
            val minY = prom.minOf { (it.normY - it.normH * (0.65f + faceSafeMargin * 0.40f)).coerceAtLeast(0f) }
            val maxY = prom.maxOf { (it.normY + it.normH * (0.62f + faceSafeMargin * 0.30f)).coerceAtMost(1f) }
            val spanW = maxX - minX
            val spanH = maxY - minY
            if (spanW <= baseW * 0.96f && spanH <= baseH * 0.96f) {
                fitFrames++
                sumCx += (minX + maxX) / 2f
                sumCy += (minY + maxY) / 2f
                if (spanW > maxSpanW) maxSpanW = spanW
                if (spanH > maxSpanH) maxSpanH = spanH
            }
        }
        val fitRatio = fitFrames.toFloat() / multiFrames.size.toFloat()
        if (fitRatio >= 0.72f) {
            return Triple(true, (sumCx / fitFrames) to (sumCy / fitFrames), maxSpanW to maxSpanH)
        }
        return Triple(false, 0.5f to 0.44f, maxSpanW to maxSpanH)
    }

    /**
     * V4.5 Smart `BLUR_BG` Foreground Box (Fixes 5220 8–12s small foreground strip):
     * When blur fallback is genuinely needed (e.g., wide 3+ group on 9:16), trims empty outer side margins
     * AND dead top ceiling / bottom table/floor margins around the prominent subjects (plus meaningful
     * `screenBox` if present — NEVER letting noisy wall/lamp props stretch the box to full width!),
     * substantially increasing sharp foreground area without stretching or cutting anyone off!
     */
    fun computeSmartBlurForegroundBox(
        sceneObservations: List<FrameObservation>,
        srcDisplayW: Int,
        srcDisplayH: Int,
        targetAspect: Float,
        faceSafeMargin: Float = 0.36f
    ): NormalizedCropRect {
        val srcAspect = if (srcDisplayW > 0 && srcDisplayH > 0) srcDisplayW.toFloat() / srcDisplayH.toFloat() else (16f / 9f)
        // Portrait source into landscape target -> always keep full uncropped portrait source!
        if (srcAspect < 0.95f && targetAspect > 1.15f) {
            return NormalizedCropRect(0f, 0f, 1f, 1f)
        }

        val allProminent = sceneObservations.flatMap { obs ->
            obs.faces.filter { it.normW >= 0.04f && it.normH >= 0.05f }
        }
        if (allProminent.isEmpty()) {
            return NormalizedCropRect(0f, 0f, 1f, 1f)
        }

        // Tight horizontal union around prominent faces (5th/95th percentiles ignore single-frame glitches)
        val padFactorX = 0.58f + faceSafeMargin * 0.38f
        val leftEdges = allProminent.map { (it.normX - it.normW * padFactorX).coerceAtLeast(0f) }.sorted()
        val rightEdges = allProminent.map { (it.normX + it.normW * padFactorX).coerceAtMost(1f) }.sorted()
        var minX = leftEdges[(leftEdges.size * 0.05f).toInt().coerceIn(0, leftEdges.lastIndex)]
        var maxX = rightEdges[(rightEdges.size * 0.95f).toInt().coerceIn(0, rightEdges.lastIndex)]

        // Vertical union preserving full head headroom + upper torso while trimming dead empty ceiling & floor
        val topEdges = allProminent.map { (it.normY - it.normH * (0.88f + faceSafeMargin * 0.45f)).coerceAtLeast(0f) }.sorted()
        val botEdges = allProminent.map { (it.normY + it.normH * 2.10f).coerceAtMost(1f) }.sorted()
        var minY = topEdges[(topEdges.size * 0.05f).toInt().coerceIn(0, topEdges.lastIndex)].coerceIn(0f, 0.20f)
        var maxY = botEdges[(botEdges.size * 0.95f).toInt().coerceIn(0, botEdges.lastIndex)].coerceIn(0.76f, 1.0f)

        // Include meaningful computer/presentation screenBox (NOT random studio lamps/wall clutter!) when persistent
        val screens = sceneObservations.mapNotNull { it.screenBox }
        if (screens.size >= (sceneObservations.size * 0.40f).toInt().coerceAtLeast(1)) {
            val sMinX = screens.map { it.left }.sorted()[screens.size / 4]
            val sMaxX = screens.map { it.left + it.width }.sorted()[(screens.size * 3) / 4]
            val sMinY = screens.map { it.top }.sorted()[screens.size / 4]
            val sMaxY = screens.map { it.top + it.height }.sorted()[(screens.size * 3) / 4]
            minX = min(minX, sMinX).coerceIn(0f, 1f)
            maxX = max(maxX, sMaxX).coerceIn(0f, 1f)
            minY = min(minY, sMinY).coerceIn(0f, 0.20f)
            maxY = max(maxY, sMaxY).coerceIn(0.76f, 1.0f)
        }

        val spanW = (maxX - minX).coerceIn(0.38f, 1.0f)
        val targetW = if (spanW >= 0.94f) 1.0f else (spanW + 0.03f).coerceIn(0.42f, 1.0f)
        val centerX = (minX + maxX) / 2f
        val left = if (targetW >= 0.99f) 0f else (centerX - targetW / 2f).coerceIn(0f, (1f - targetW).coerceAtLeast(0f))

        // On portrait (9:16 / 4:5), keeping full height=1.0f makes fgAspect=(W*targetW)/H narrower,
        // maximizing sharp vertical foreground area on screen without stretching!
        val targetH: Float
        val top: Float
        if (targetAspect < 0.95f) {
            targetH = 1.0f
            top = 0f
        } else {
            targetH = (maxY - minY).coerceIn(0.72f, 1.0f)
            top = if (targetH >= 0.99f) 0f else minY.coerceIn(0f, (1f - targetH).coerceAtLeast(0f))
        }
        return NormalizedCropRect(left = left, top = top, width = targetW, height = targetH)
    }

    /**
     * Strict Gaming Corner Webcam validator:
     * Prevents multi-person room/group videos from ever being misclassified as GAMING_FACECAM!
     * Requires a stationary compact webcam face in a true frame corner + real gameplay activity.
     */
    fun isStrictGamingCornerWebcam(
        sceneObservations: List<FrameObservation>,
        motionFrameRatio: Float,
        contentType: VideoContentType
    ): Boolean {
        if (sceneObservations.isEmpty()) return false
        val cornerPositions = mutableListOf<Pair<Float, Float>>()
        var multiPersonRoomFrames = 0

        for (obs in sceneObservations) {
            val corners = obs.faces.filter { isCornerWebcamCandidate(it) }
            val nonCorners = obs.faces.filterNot { isCornerWebcamCandidate(it) }
            val comparableFaces = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }
            if (nonCorners.size >= 2 || (comparableFaces.size >= 2 && contentType != VideoContentType.GAMING)) {
                multiPersonRoomFrames++
            }
            if (corners.isNotEmpty() && (nonCorners.isEmpty() || contentType == VideoContentType.GAMING)) {
                val cam = corners.minBy { it.normW * it.normH }
                cornerPositions += cam.normX to cam.normY
            }
        }

        val total = sceneObservations.size.toFloat()
        val cornerRatio = cornerPositions.size / total
        val roomGroupRatio = multiPersonRoomFrames / total

        // Reject room/group scenes with >= 2 people talking in frame (even if one sits near a corner!)
        if (contentType != VideoContentType.GAMING && roomGroupRatio >= 0.20f) return false
        if (cornerRatio < 0.48f) return false

        // A genuine corner webcam is spatially stationary (doesn't walk across the room!)
        if (cornerPositions.size >= 3) {
            val stdX = stdDev(cornerPositions.map { it.first })
            val stdY = stdDev(cornerPositions.map { it.second })
            if (stdX > 0.055f || stdY > 0.055f) return false
        }

        return contentType == VideoContentType.GAMING || motionFrameRatio >= 0.32f
    }

    private fun isCornerWebcamCandidate(f: DetectedFaceSample): Boolean {
        val inHorizontalCorner = f.normX <= 0.26f || f.normX >= 0.74f
        val inVerticalCorner = f.normY <= 0.34f || f.normY >= 0.66f
        val compactWebcam = f.normW in 0.04f..0.22f && f.normH <= 0.34f
        return inHorizontalCorner && inVerticalCorner && compactWebcam
    }

    // -------------------------------------------------------------------------
    // V4.1 SCENE SEGMENTATION + PER-SCENE DYNAMIC PLANNER
    // -------------------------------------------------------------------------

    private fun classifyFrameBucket(faces: List<DetectedFaceSample>): SceneBucket {
        val prom = faces.filter { it.normW >= 0.042f && it.normH >= 0.050f }
        if (prom.isEmpty()) return SceneBucket.NONE
        if (prom.size == 1) return SceneBucket.SOLO
        val sorted = prom.sortedByDescending { it.normW * it.normH }
        val a0 = sorted[0].normW * sorted[0].normH
        val a1 = sorted[1].normW * sorted[1].normH
        // If one close-up foreground speaker dominates tiny background faces (>= 2.5x area), treat as SOLO!
        if (a1 > 0f && a0 / a1 >= 2.5f && sorted[0].normW >= 0.11f) return SceneBucket.SOLO
        return if (prom.size >= 3) SceneBucket.GROUP else SceneBucket.DUO
    }

    /**
     * Splits a clip's frame observations into coherent scenes:
     *  1. Always splits strictly on visual hard scene cuts (`obs.isSceneCut == true`).
     *  2. Within a continuous camera shot, also splits when subject composition changes sustainably
     *     (e.g., 2 speakers -> 1 speaker walks out, or group zoom-in -> solo) for >= 2 consecutive frames
     *     (filtering out 1-frame ML Kit detection dropouts!).
     */
    fun segmentIntoScenes(observations: List<FrameObservation>): List<List<FrameObservation>> {
        if (observations.isEmpty()) return emptyList()
        if (observations.size == 1) return listOf(observations)

        // Step 1: Hard split on visual scene cuts
        val visualShots = mutableListOf<MutableList<FrameObservation>>()
        var curShot = mutableListOf<FrameObservation>()
        for ((idx, obs) in observations.withIndex()) {
            if (idx > 0 && obs.isSceneCut && curShot.isNotEmpty()) {
                visualShots += curShot
                curShot = mutableListOf()
            }
            curShot += obs
        }
        if (curShot.isNotEmpty()) visualShots += curShot

        // Step 2: Within each continuous visual shot, split on sustained composition shifts (e.g., DUO -> SOLO)
        val finalScenes = mutableListOf<List<FrameObservation>>()
        for (shot in visualShots) {
            if (shot.size < 4) {
                finalScenes += shot
                continue
            }
            val rawBuckets = shot.map { classifyFrameBucket(it.faces) }.toMutableList()
            // 1-frame dropout smoother: if A-B-A where B lasts 1 frame, smooth B -> A
            for (k in 1 until rawBuckets.lastIndex) {
                if (rawBuckets[k - 1] == rawBuckets[k + 1] && rawBuckets[k] != rawBuckets[k - 1]) {
                    rawBuckets[k] = rawBuckets[k - 1]
                }
            }
            var segStart = 0
            var curBucket = rawBuckets[0]
            var i = 1
            while (i < shot.size) {
                val b = rawBuckets[i]
                if (b != curBucket) {
                    // Check whether this new bucket sustains for >= 2 consecutive samples (or reaches end with >= 2 samples)
                    var runLen = 1
                    while (i + runLen < shot.size && rawBuckets[i + runLen] == b) runLen++
                    val runDurMs = shot[(i + runLen - 1).coerceAtMost(shot.lastIndex)].relMs - shot[i].relMs
                    val prevSegLen = i - segStart
                    val meaningfulShift = (curBucket == SceneBucket.DUO && b == SceneBucket.SOLO) ||
                        (curBucket == SceneBucket.SOLO && b == SceneBucket.DUO) ||
                        (curBucket == SceneBucket.GROUP && b != SceneBucket.GROUP) ||
                        (curBucket != SceneBucket.GROUP && b == SceneBucket.GROUP)
                    if (meaningfulShift && runLen >= 2 && (runDurMs >= 350L || runLen >= 3) && prevSegLen >= 2) {
                        finalScenes += shot.subList(segStart, i)
                        segStart = i
                        curBucket = b
                    }
                    i += runLen
                } else {
                    i++
                }
            }
            if (segStart < shot.size) {
                finalScenes += shot.subList(segStart, shot.size)
            }
        }
        return finalScenes
    }

    /**
     * V4.1 Master Per-Scene Multi-Format Crop Planner (100% pure Kotlin, zero side effects, order-independent!):
     * Consumes immutable [obsSet] and produces a complete target-aspect-specific [CropPlanResult]
     * with per-keyframe `activeMode`, validated split panels, smart blur foreground boxes, hard-cut resets,
     * and honest debug/quality telemetry.
     */
    fun planPerSceneCrop(
        obsSet: ClipObservationSet,
        requestedMode: CropMode,
        targetAspect: Float = TARGET_ASPECT,
        contentType: VideoContentType = VideoContentType.AUTO,
        cropSettings: SmartCropSettings = SmartCropSettings(),
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.45f,
        manualZoom: Float = 1.0f
    ): CropPlanResult {
        val srcW = obsSet.srcDisplayW.coerceAtLeast(1)
        val srcH = obsSet.srcDisplayH.coerceAtLeast(1)
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val aspectDelta = abs(srcAspect - targetAspect) / max(srcAspect, targetAspect).coerceAtLeast(0.1f)
        val layoutPolicy = com.ravnex.clip.director.LayoutPolicy.resolve(cropSettings)
        val (effectiveRequestedMode, policyNotice) = com.ravnex.clip.director.LayoutPolicy.sanitizeRequestedMode(requestedMode, cropSettings)

        // 0. Manual overrides respected strictly within LayoutPolicy
        if (effectiveRequestedMode == CropMode.FIT) {
            return CropPlanResult(
                resolvedMode = CropMode.FIT,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f, activeMode = CropMode.FIT, decisionReason = if (policyNotice != null) "policy_fit" else "manual_fit")),
                sceneSummaryTr = CropMode.FIT.labelTr,
                metrics = CropQualityMetrics(analysisTimeMs = obsSet.analysisTimeMs, sceneCount = 1, fallbackWarningTr = policyNotice),
                fallbackWarningTr = policyNotice
            )
        }
        if (effectiveRequestedMode == CropMode.BLUR_BG) {
            return CropPlanResult(
                resolvedMode = CropMode.BLUR_BG,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f, activeMode = CropMode.BLUR_BG, decisionReason = "manual_blur_bg")),
                sceneSummaryTr = CropMode.BLUR_BG.labelTr,
                metrics = CropQualityMetrics(analysisTimeMs = obsSet.analysisTimeMs, sceneCount = 1, blurFrameRatio = 1f)
            )
        }
        if (effectiveRequestedMode == CropMode.MANUAL || cropSettings.lockManualFraming) {
            return CropPlanResult(
                resolvedMode = CropMode.MANUAL,
                track = listOf(
                    CropKeyframe(
                        timeMs = 0L,
                        centerX = manualFocusX.coerceIn(0f, 1f),
                        centerY = manualFocusY.coerceIn(0f, 1f),
                        zoom = manualZoom.coerceIn(1f, 2.5f),
                        activeMode = CropMode.MANUAL,
                        decisionReason = "manual_locked"
                    )
                ),
                sceneSummaryTr = "Manuel kilitli odak (${(manualFocusX * 100).toInt()}%, ${(manualFocusY * 100).toInt()}%, ${String.format("%.1fx", manualZoom)})",
                metrics = CropQualityMetrics(analysisTimeMs = obsSet.analysisTimeMs, sceneCount = 1)
            )
        }

        // 1. Same source & target aspect ratio in SMART_AUTO -> NEVER over-crop, split, or blur!
        if (effectiveRequestedMode == CropMode.SMART_AUTO && aspectDelta <= 0.14f) {
            return CropPlanResult(
                resolvedMode = CropMode.FIT,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f, activeMode = CropMode.FIT, decisionReason = "matching_aspect_fit")),
                sceneSummaryTr = "Kaynak oranıyla uyumlu (${srcW}×${srcH}) -> Gereksiz kırpma yok",
                metrics = CropQualityMetrics(analysisTimeMs = obsSet.analysisTimeMs, sceneCount = 1, fallbackWarningTr = policyNotice),
                fallbackWarningTr = policyNotice
            )
        }

        // 2. Portrait source -> Landscape/Ultrawide target in SMART_AUTO -> honest full-source BLUR_BG or FIT when blur disabled
        if (effectiveRequestedMode == CropMode.SMART_AUTO && srcAspect < 0.85f && targetAspect > 1.15f) {
            val mode = if (layoutPolicy.allowBlurBackground) CropMode.BLUR_BG else CropMode.FIT
            return CropPlanResult(
                resolvedMode = mode,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f, activeMode = mode, decisionReason = if (mode == CropMode.BLUR_BG) "portrait_to_landscape_blur" else "portrait_to_landscape_fit")),
                sceneSummaryTr = if (mode == CropMode.BLUR_BG) "Dikey kaynak yatay orana aktarılıyor -> Kişi kesmeden bulanık arka plan" else "Dikey kaynak yatay orana aktarılıyor -> Blur kapalı: Tam görüntü",
                metrics = CropQualityMetrics(analysisTimeMs = obsSet.analysisTimeMs, sceneCount = 1, blurFrameRatio = if (mode == CropMode.BLUR_BG) 1f else 0f, fallbackWarningTr = policyNotice),
                fallbackWarningTr = policyNotice
            )
        }

        if (obsSet.observations.isEmpty()) {
            val fallbackMode = if (effectiveRequestedMode == CropMode.SMART_AUTO || com.ravnex.clip.director.LayoutPolicy.isModeForbidden(effectiveRequestedMode, layoutPolicy)) {
                CropMode.OBJECT_TRACK
            } else effectiveRequestedMode
            return CropPlanResult(
                resolvedMode = fallbackMode,
                track = listOf(CropKeyframe(0L, 0.5f, 0.44f, 1.0f, activeMode = fallbackMode, decisionReason = "no_observations")),
                sceneSummaryTr = "Merkez güvenli kadraj",
                metrics = CropQualityMetrics(analysisTimeMs = obsSet.analysisTimeMs, sceneCount = 1, fallbackWarningTr = policyNotice),
                fallbackWarningTr = policyNotice
            )
        }

        val scenes = segmentIntoScenes(obsSet.observations)
        val isWideOutput = targetAspect >= 1.25f
        val allKeyframes = mutableListOf<CropKeyframe>()
        val sceneLogs = mutableListOf<SceneDecisionLog>()
        var totalSwitches = 0
        var totalLowConf = 0
        val modeFrameCounts = mutableMapOf<CropMode, Int>()
        var fallbackWarning: String? = policyNotice

        scenes.forEachIndexed { sceneIdx, sceneObs ->
            val decision = resolveScenePlan(
                sceneId = sceneIdx,
                sceneObs = sceneObs,
                requestedMode = effectiveRequestedMode,
                srcW = srcW,
                srcH = srcH,
                targetAspect = targetAspect,
                isWideOutput = isWideOutput,
                motionFrameRatio = obsSet.motionFrameRatio,
                contentType = contentType,
                cropSettings = cropSettings,
                layoutPolicy = layoutPolicy
            )
            totalSwitches += decision.speakerSwitches
            totalLowConf += decision.lowConfFrames
            if (decision.fallbackWarningTr != null) {
                fallbackWarning = listOfNotNull(fallbackWarning, decision.fallbackWarningTr).distinct().joinToString(" ")
            }
            modeFrameCounts[decision.mode] = (modeFrameCounts[decision.mode] ?: 0) + sceneObs.size
            sceneLogs += decision.log

            // Force isSceneCut = true on first keyframe of every scene > 0 so renderer snaps cleanly with ZERO drift!
            val sceneKfs = decision.keyframes.mapIndexed { kIdx, kf ->
                if (sceneIdx > 0 && kIdx == 0) kf.copy(isSceneCut = true) else kf
            }
            allKeyframes += sceneKfs
        }

        val dominantMode = modeFrameCounts.maxByOrNull { it.value }?.key ?: CropMode.FACE_TRACK
        val distinctModes = sceneLogs.map { it.mode }.distinct()
        var modeSwitches = 0
        for (i in 1 until sceneLogs.size) {
            if (sceneLogs[i].mode != sceneLogs[i - 1].mode) modeSwitches++
        }

        val metrics = evaluateCropQuality(
            resolvedMode = dominantMode,
            track = allKeyframes,
            frameFaces = obsSet.observations.map { it.relMs to it.faces },
            srcDisplayW = srcW,
            srcDisplayH = srcH,
            speakerSwitches = totalSwitches,
            lowConfidenceFallbacks = totalLowConf,
            analysisTimeMs = obsSet.analysisTimeMs,
            targetAspect = targetAspect,
            sceneCount = scenes.size,
            modeSwitchCount = modeSwitches,
            fallbackWarningTr = fallbackWarning
        )

        val summaryTr = if (distinctModes.size > 1) {
            "Sahne bazlı dinamik (${scenes.size} sahne: ${distinctModes.joinToString(" + ") { it.labelTr }})"
        } else {
            sceneLogs.firstOrNull()?.reason ?: dominantMode.labelTr
        }

        val rawPlan = CropPlanResult(
            resolvedMode = dominantMode,
            track = allKeyframes,
            sceneSummaryTr = summaryTr,
            metrics = metrics,
            sceneLogs = sceneLogs,
            fallbackWarningTr = fallbackWarning
        )
        return com.ravnex.clip.director.LayoutPolicy.enforceOnPlan(rawPlan, layoutPolicy).first
    }

    private data class ScenePlanOutput(
        val mode: CropMode,
        val keyframes: List<CropKeyframe>,
        val speakerSwitches: Int,
        val lowConfFrames: Int,
        val log: SceneDecisionLog,
        val fallbackWarningTr: String?
    )

    private fun resolveScenePlan(
        sceneId: Int,
        sceneObs: List<FrameObservation>,
        requestedMode: CropMode,
        srcW: Int,
        srcH: Int,
        targetAspect: Float,
        isWideOutput: Boolean,
        motionFrameRatio: Float,
        contentType: VideoContentType,
        cropSettings: SmartCropSettings,
        layoutPolicy: com.ravnex.clip.director.ResolvedLayoutPolicy = com.ravnex.clip.director.LayoutPolicy.resolve(cropSettings)
    ): ScenePlanOutput {
        val total = sceneObs.size.coerceAtLeast(1).toFloat()
        val avgFaceCount = sceneObs.map { it.faces.size }.average().toFloat()
        val anyFaceFrames = sceneObs.count { it.faces.isNotEmpty() }
        val faceRatio = anyFaceFrames / total
        val singleFaceFrames = sceneObs.count { classifyFrameBucket(it.faces) == SceneBucket.SOLO }
        val multiFaceFrames = sceneObs.count { it.faces.size >= 2 }
        val group3Frames = sceneObs.count {
            it.faces.count { f -> f.normW >= 0.045f && f.normH >= 0.055f } >= 3
        }

        // Check active speaker confidence inside this scene
        val avStats = analyzeSceneActiveSpeaker(sceneObs)
        val groupFit = canFitGroupInSingleCrop(sceneObs, srcW, srcH, targetAspect, cropSettings.faceSafeMargin)
        val bestSplitStats = evaluateSceneSplitFeasibility(sceneObs, srcW, srcH, targetAspect, cropSettings.faceSafeMargin)
        val gamingOk = layoutPolicy.allowGamingWebcamPanel && isStrictGamingCornerWebcam(sceneObs, motionFrameRatio, contentType)

        var fallbackApplied = false
        var fallbackWarning: String? = null
        var useGroupCenterMode = false
        var groupCenter = 0.5f to 0.44f
        var blurFgBox = NormalizedCropRect(0f, 0f, 1f, 1f)
        var chosenSplitStacked: Boolean? = null

        val (chosenMode, reason) = when (requestedMode) {
            CropMode.SPLIT_SCREEN -> {
                if (layoutPolicy.allowSplitScreen && bestSplitStats.feasibleRatio >= 0.45f) {
                    chosenSplitStacked = bestSplitStats.preferredStacked
                    CropMode.SPLIT_SCREEN to "Manuel Bölünmüş Ekran doğrulandı (${if (bestSplitStats.preferredStacked) "üst-alt" else "yan-yana"})"
                } else {
                    fallbackApplied = true
                    fallbackWarning = if (!layoutPolicy.allowSplitScreen) {
                        "Bölünmüş ekran 'Kapalı' olduğu için güvenli tek kadraja geçildi."
                    } else {
                        "Bölünmüş ekran bu sahnede yüz kesme veya tekrar riski taşıdığı için güvenli kadraja geçildi (${bestSplitStats.lastRejectReason})."
                    }
                    if (groupFit.first) {
                        useGroupCenterMode = true
                        groupCenter = groupFit.second
                        CropMode.FACE_TRACK to "Split güvenli yedek -> Tek panel grup kadrajı"
                    } else if (singleFaceFrames > 0 || faceRatio >= 0.25f) {
                        CropMode.FACE_TRACK to "Split güvenli yedek -> Tek kişi konuşmacı takibi"
                    } else if (layoutPolicy.allowBlurBackground) {
                        blurFgBox = computeSmartBlurForegroundBox(sceneObs, srcW, srcH, targetAspect, cropSettings.faceSafeMargin)
                        CropMode.BLUR_BG to "Split güvenli yedek -> Geniş güvenli kadraj"
                    } else {
                        CropMode.FIT to "Split güvenli yedek -> Tam görüntü (Blur kapalı)"
                    }
                }
            }

            CropMode.GAMING_FACECAM -> {
                if (layoutPolicy.allowGamingWebcamPanel && (gamingOk || sceneObs.any { obs -> obs.faces.any { isCornerWebcamCandidate(it) } })) {
                    CropMode.GAMING_FACECAM to "Oyun + köşe yüz kamerası"
                } else {
                    fallbackApplied = true
                    fallbackWarning = if (!layoutPolicy.allowGamingWebcamPanel) {
                        "Çoklu oyun+kamera paneli kapalı olduğu için tek kare kadraj kullanıldı."
                    } else {
                        "Köşe yüz kamerası doğrulanamadı; HUD ve yüz güvenliği için uyumlu kadraja geçildi."
                    }
                    if (isWideOutput) CropMode.FIT to "Oyun güvenli yedek -> Tam görüntü HUD"
                    else CropMode.OBJECT_TRACK to "Oyun güvenli yedek -> Ana ekran takibi"
                }
            }

            CropMode.FACE_TRACK -> {
                if (faceRatio >= 0.15f) CropMode.FACE_TRACK to "Konuşmacı takibi"
                else CropMode.OBJECT_TRACK to "Yüz bulunamadı -> Merkez/hareket takibi"
            }

            CropMode.OBJECT_TRACK -> CropMode.OBJECT_TRACK to "Ana nesne ve hareket takibi"

            else -> {
                // SMART_AUTO Per-Scene Director (STRICT priority: LayoutPolicy -> Sharp Fill/Crop -> Valid Split -> Smart BLUR_BG)
                when {
                    // 1. Strict verified Gaming + stationary corner webcam (ONLY when gaming panel allowed!)
                    gamingOk -> {
                        if (isWideOutput) CropMode.FIT to "Geniş oranda oyun + HUD tam görünürlük"
                        else CropMode.GAMING_FACECAM to "Köşe sabit kamera + oyun alanı -> Oyun + Yüz Kamerası"
                    }

                    // 2. Single-person close-up / dominant solo subject -> ALWAYS crisp full-screen FILL/CROP (ZERO blur!)
                    faceRatio >= 0.20f && (singleFaceFrames.toFloat() / anyFaceFrames.coerceAtLeast(1) >= 0.58f) -> {
                        CropMode.FACE_TRACK to "Tek konuşmacı yakın çekim -> Tam ekran kesintisiz takip"
                    }

                    // 3. Multi-person group (2 or 3+ people) that FITS COMPLETELY UNCUT inside ONE crisp target frame!
                    multiFaceFrames > 0 && groupFit.first -> {
                        useGroupCenterMode = true
                        groupCenter = groupFit.second
                        CropMode.FACE_TRACK to "Çok kişili sahne tek keskin kadraja sığdı (sıfır blur)"
                    }

                    // 4. Genuine 2-speaker scene passing ALL 5 split safety gates (ONLY when split allowed!)
                    layoutPolicy.allowSplitScreen && !isWideOutput && group3Frames < (total * 0.30f) && bestSplitStats.feasibleRatio >= 0.55f &&
                        (contentType == VideoContentType.PODCAST_INTERVIEW ||
                            contentType == VideoContentType.ENTERTAINMENT_MULTI ||
                            avStats.lowConfRatio >= 0.25f ||
                            bestSplitStats.feasibleRatio >= 0.65f) -> {
                        chosenSplitStacked = bestSplitStats.preferredStacked
                        CropMode.SPLIT_SCREEN to "2 ayrı konuşmacı doğrulandı -> Güvenli Bölünmüş Ekran"
                    }

                    // 5. 2-person scene with HIGH sustained audio-visual active speaker confidence (or split disabled) -> crisp FACE_TRACK
                    multiFaceFrames > 0 && group3Frames < (total * 0.30f) && (avStats.highConfRatio >= 0.60f || !layoutPolicy.allowSplitScreen) -> {
                        CropMode.FACE_TRACK to "Yüksek güvenilirlikli aktif konuşmacı takibi"
                    }

                    // 6. Wide 3+ person group OR uncroppable wide duo -> Last-resort Smart BLUR_BG (or FIT when blur disabled!)
                    group3Frames >= (total * 0.30f) || (multiFaceFrames >= (total * 0.40f) && !isWideOutput) -> {
                        if (layoutPolicy.allowBlurBackground) {
                            blurFgBox = computeSmartBlurForegroundBox(sceneObs, srcW, srcH, targetAspect, cropSettings.faceSafeMargin)
                            val fgPct = (blurFgBox.width * 100).toInt()
                            CropMode.BLUR_BG to "Geniş çok kişili sahne -> Akıllı ön plan (%$fgPct genişlik) + güvenli arka plan"
                        } else {
                            CropMode.FIT to "Geniş çok kişili sahne -> Blur kapalı: Tam görüntü (FIT)"
                        }
                    }

                    // 7. Moderate single/moving face scene
                    faceRatio >= 0.18f -> {
                        CropMode.FACE_TRACK to "Aktif konuşmacı takibi"
                    }

                    // 8. Face-free scene (never invent fake face or inherit old scene ROI!)
                    else -> {
                        if (isWideOutput) CropMode.FIT to "Yüzsüz geniş sahne -> Tam görüntü"
                        else CropMode.OBJECT_TRACK to "Yüzsüz sahne -> Merkez/ilgi alanı takibi"
                    }
                }
            }
        }

        // Build per-frame raw focus samples INSIDE this scene (fresh isolated state — ZERO carry-over from previous scene!)
        val rawSamples = buildSceneRawSamples(
            sceneId = sceneId,
            sceneObs = sceneObs,
            mode = chosenMode,
            reason = reason,
            srcW = srcW,
            srcH = srcH,
            targetAspect = targetAspect,
            faceSafeMargin = cropSettings.faceSafeMargin,
            useGroupCenterMode = useGroupCenterMode,
            groupCenter = groupCenter,
            blurFgBox = blurFgBox,
            preferredSplitStacked = chosenSplitStacked
        )

        val smoothed = smoothTrack(
            samples = rawSamples.first,
            defaultX = if (chosenMode == CropMode.SPLIT_SCREEN) 0.25f else 0.50f,
            defaultY = 0.43f,
            zoom = 1.0f,
            cropSettings = cropSettings
        )

        val avgConf = if (rawSamples.first.isEmpty()) 1f else rawSamples.first.map { it.confidence }.average().toFloat()
        val log = SceneDecisionLog(
            sceneId = sceneId,
            startMs = sceneObs.first().relMs,
            endMs = sceneObs.last().relMs,
            mode = chosenMode,
            reason = reason,
            avgConfidence = avgConf,
            avgFaceCount = avgFaceCount,
            splitStackedVertical = chosenSplitStacked,
            blurForegroundBox = if (chosenMode == CropMode.BLUR_BG) blurFgBox else null,
            fallbackApplied = fallbackApplied
        )
        return ScenePlanOutput(
            mode = chosenMode,
            keyframes = smoothed,
            speakerSwitches = rawSamples.second,
            lowConfFrames = rawSamples.third,
            log = log,
            fallbackWarningTr = fallbackWarning
        )
    }

    private data class SceneAvStats(val highConfRatio: Float, val lowConfRatio: Float)

    private fun analyzeSceneActiveSpeaker(sceneObs: List<FrameObservation>): SceneAvStats {
        val multi = sceneObs.filter { it.faces.size >= 2 }
        if (multi.isEmpty()) return SceneAvStats(1f, 0f)
        val lipHist = mutableMapOf<Int, MutableList<Float>>()
        var curKey: Int? = null
        var pendKey: Int? = null
        var pendStreak = 0
        var highConf = 0
        var lowConf = 0

        for (obs in multi) {
            val (dec, np, ns) = selectActiveSpeakerV3(obs.faces, lipHist, obs.audioRms, curKey, pendKey, pendStreak)
            pendKey = np
            pendStreak = ns
            dec.selected?.let { curKey = trackKeyFor(it) }
            if (dec.confidence >= 0.72f) highConf++
            if (dec.confidence < 0.55f) lowConf++
            for (f in obs.faces) {
                val k = trackKeyFor(f)
                val list = lipHist.getOrPut(k) { mutableListOf() }
                list += f.lipApertureNorm
                if (list.size > 6) list.removeAt(0)
            }
        }
        return SceneAvStats(
            highConfRatio = highConf.toFloat() / multi.size.toFloat(),
            lowConfRatio = lowConf.toFloat() / multi.size.toFloat()
        )
    }

    private data class SceneSplitFeasibility(
        val feasibleRatio: Float,
        val preferredStacked: Boolean,
        val lastRejectReason: String
    )

    private fun evaluateSceneSplitFeasibility(
        sceneObs: List<FrameObservation>,
        srcW: Int,
        srcH: Int,
        targetAspect: Float,
        faceSafeMargin: Float
    ): SceneSplitFeasibility {
        if (sceneObs.isEmpty()) return SceneSplitFeasibility(0f, targetAspect < 0.92f, "empty_scene")
        var validCount = 0
        var stackedVotes = 0
        var sideVotes = 0
        var lastReject = "insufficient_distinct_speakers"

        for (obs in sceneObs) {
            val prom = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }
            if (prom.size < 2) {
                lastReject = "less_than_two_faces"
                continue
            }
            val topTwo = prom.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
            val sol = validateSplitScreenPanels(topTwo[0], topTwo[1], prom, srcW, srcH, targetAspect, faceSafeMargin)
            if (sol.valid) {
                validCount++
                if (sol.stackedVertical) stackedVotes++ else sideVotes++
            } else {
                lastReject = sol.rejectReason
            }
        }
        val ratio = validCount.toFloat() / sceneObs.size.toFloat()
        val preferredStacked = if (stackedVotes == sideVotes) targetAspect < 0.92f else stackedVotes > sideVotes
        return SceneSplitFeasibility(ratio, preferredStacked, lastReject)
    }

    private fun buildSceneRawSamples(
        sceneId: Int,
        sceneObs: List<FrameObservation>,
        mode: CropMode,
        reason: String,
        srcW: Int,
        srcH: Int,
        targetAspect: Float,
        faceSafeMargin: Float,
        useGroupCenterMode: Boolean,
        groupCenter: Pair<Float, Float>,
        blurFgBox: NormalizedCropRect,
        preferredSplitStacked: Boolean?
    ): Triple<List<RawFrameFocus>, Int, Int> {
        val out = ArrayList<RawFrameFocus>(sceneObs.size)
        val lipHist = mutableMapOf<Int, MutableList<Float>>()
        var curTrackKey: Int? = null
        var pendTrackKey: Int? = null
        var pendStreak = 0
        var switches = 0
        var lowConfFrames = 0

        var lastReliablePos: Pair<Float, Float>? = null
        var lastReliableMs = sceneObs.firstOrNull()?.relMs ?: 0L
        var lastSplitLeft: DetectedFaceSample? = null
        var lastSplitRight: DetectedFaceSample? = null
        var lastSplitZoomA = 1.05f
        var lastSplitZoomB = 1.05f
        var lastSplitValidMs = sceneObs.firstOrNull()?.relMs ?: 0L
        var lastFacecam: DetectedFaceSample? = null

        for ((idx, obs) in sceneObs.withIndex()) {
            when (mode) {
                CropMode.FIT -> {
                    out += RawFrameFocus(
                        timeMs = obs.relMs, detectedX = 0.5f, detectedY = 0.5f, confidence = 1f,
                        isSceneCut = idx == 0, activeMode = CropMode.FIT, zoom = 1.0f,
                        sceneId = sceneId, decisionReason = reason
                    )
                }

                CropMode.BLUR_BG -> {
                    out += RawFrameFocus(
                        timeMs = obs.relMs, detectedX = 0.5f, detectedY = 0.5f, confidence = 1f,
                        isSceneCut = idx == 0, activeMode = CropMode.BLUR_BG, zoom = 1.0f,
                        fgLeft = blurFgBox.left, fgTop = blurFgBox.top, fgWidth = blurFgBox.width, fgHeight = blurFgBox.height,
                        sceneId = sceneId, decisionReason = reason
                    )
                }

                CropMode.SPLIT_SCREEN -> {
                    val prom = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }
                    val pair = if (prom.size >= 2) {
                        prom.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
                    } else emptyList()

                    val sol = if (pair.size == 2) {
                        validateSplitScreenPanels(
                            pair[0], pair[1], prom, srcW, srcH, targetAspect, faceSafeMargin,
                            forceStacked = preferredSplitStacked
                        )
                    } else null

                    if (sol != null && sol.valid) {
                        lastSplitLeft = pair[0]
                        lastSplitRight = pair[1]
                        lastSplitZoomA = sol.zoomA
                        lastSplitZoomB = sol.zoomB
                        lastSplitValidMs = obs.relMs
                        out += RawFrameFocus(
                            timeMs = obs.relMs,
                            detectedX = pair[0].normX,
                            detectedY = pair[0].normY,
                            confidence = 0.95f,
                            isSceneCut = idx == 0,
                            secondaryX = pair[1].normX,
                            secondaryY = pair[1].normY,
                            secondaryZoom = sol.zoomB,
                            faceW = pair[0].normW,
                            faceH = pair[0].normH,
                            activeMode = CropMode.SPLIT_SCREEN,
                            zoom = sol.zoomA,
                            secondaryFaceW = pair[1].normW,
                            secondaryFaceH = pair[1].normH,
                            splitStackedVertical = sol.stackedVertical,
                            sceneId = sceneId,
                            decisionReason = reason
                        )
                    } else if (lastSplitLeft != null && lastSplitRight != null && (obs.relMs - lastSplitValidMs) <= 850L) {
                        // Brief <= 850ms occlusion hold inside the same split scene
                        out += RawFrameFocus(
                            timeMs = obs.relMs,
                            detectedX = lastSplitLeft!!.normX,
                            detectedY = lastSplitLeft!!.normY,
                            confidence = 0.60f,
                            isSceneCut = idx == 0,
                            secondaryX = lastSplitRight!!.normX,
                            secondaryY = lastSplitRight!!.normY,
                            secondaryZoom = lastSplitZoomB,
                            faceW = lastSplitLeft!!.normW,
                            faceH = lastSplitLeft!!.normH,
                            activeMode = CropMode.SPLIT_SCREEN,
                            zoom = lastSplitZoomA,
                            secondaryFaceW = lastSplitRight!!.normW,
                            secondaryFaceH = lastSplitRight!!.normH,
                            splitStackedVertical = preferredSplitStacked,
                            sceneId = sceneId,
                            decisionReason = "split_brief_hold"
                        )
                    } else {
                        // One panel's target disappeared or failed safety -> immediate clean fallback to single-pane!
                        val solo = prom.maxByOrNull { it.normW * it.normH }
                        if (solo != null) {
                            out += RawFrameFocus(
                                timeMs = obs.relMs,
                                detectedX = solo.normX,
                                detectedY = solo.normY,
                                confidence = 0.80f,
                                isSceneCut = true,
                                faceW = solo.normW,
                                faceH = solo.normH,
                                activeMode = CropMode.FACE_TRACK,
                                zoom = 1.0f,
                                sceneId = sceneId,
                                decisionReason = "split_target_lost_single_fallback"
                            )
                        } else {
                            out += RawFrameFocus(
                                timeMs = obs.relMs,
                                detectedX = 0.5f,
                                detectedY = 0.44f,
                                confidence = 0.5f,
                                isSceneCut = true,
                                activeMode = CropMode.OBJECT_TRACK,
                                zoom = 1.0f,
                                sceneId = sceneId,
                                decisionReason = "split_no_faces_center_fallback"
                            )
                        }
                    }
                }

                CropMode.GAMING_FACECAM -> {
                    val cam = obs.faces.filter { isCornerWebcamCandidate(it) }.minByOrNull { it.normW * it.normH }
                        ?: obs.faces.minByOrNull { it.normW * it.normH }
                    if (cam != null) lastFacecam = cam
                    val gameFocus = obs.motionPos ?: obs.saliencyPos ?: (0.50f to 0.52f)
                    val camX = lastFacecam?.normX ?: 0.86f
                    val camY = lastFacecam?.normY ?: 0.20f
                    out += RawFrameFocus(
                        timeMs = obs.relMs,
                        detectedX = gameFocus.first,
                        detectedY = gameFocus.second,
                        confidence = if (cam != null) 0.85f else 0.55f,
                        isSceneCut = idx == 0,
                        secondaryX = camX,
                        secondaryY = camY,
                        secondaryZoom = 1.50f,
                        activeMode = CropMode.GAMING_FACECAM,
                        zoom = 1.0f,
                        secondaryFaceW = lastFacecam?.normW ?: 0.12f,
                        secondaryFaceH = lastFacecam?.normH ?: 0.18f,
                        sceneId = sceneId,
                        decisionReason = reason
                    )
                }

                CropMode.OBJECT_TRACK -> {
                    val pos = obs.motionPos ?: obs.saliencyPos
                    if (pos != null) {
                        lastReliablePos = pos
                        lastReliableMs = obs.relMs
                    }
                    val target = when {
                        pos != null -> pos
                        lastReliablePos != null && (obs.relMs - lastReliableMs) <= 1000L -> lastReliablePos!!
                        else -> 0.50f to 0.43f
                    }
                    out += RawFrameFocus(
                        timeMs = obs.relMs,
                        detectedX = target.first,
                        detectedY = target.second,
                        confidence = if (obs.motionPos != null) 0.78f else if (obs.saliencyPos != null) 0.55f else 0.35f,
                        isSceneCut = idx == 0,
                        activeMode = CropMode.OBJECT_TRACK,
                        zoom = 1.0f,
                        sceneId = sceneId,
                        decisionReason = reason
                    )
                }

                else -> {
                    // FACE_TRACK (either solo/active speaker OR compact uncut single-pane group!)
                    if (useGroupCenterMode && obs.faces.size >= 2) {
                        val prom = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }.ifEmpty { obs.faces }
                        val minX = prom.minOf { it.normX - it.normW * 0.55f }.coerceAtLeast(0f)
                        val maxX = prom.maxOf { it.normX + it.normW * 0.55f }.coerceAtMost(1f)
                        val minY = prom.minOf { it.normY - it.normH * 0.55f }.coerceAtLeast(0f)
                        val maxY = prom.maxOf { it.normY + it.normH * 0.55f }.coerceAtMost(1f)
                        val cx = ((minX + maxX) / 2f).coerceIn(0.15f, 0.85f)
                        val cy = ((minY + maxY) / 2f).coerceIn(0.20f, 0.70f)
                        lastReliablePos = cx to cy
                        lastReliableMs = obs.relMs
                        out += RawFrameFocus(
                            timeMs = obs.relMs,
                            detectedX = cx,
                            detectedY = cy,
                            confidence = 0.92f,
                            isSceneCut = idx == 0,
                            faceW = (maxX - minX).coerceAtMost(0.65f),
                            faceH = (maxY - minY).coerceAtMost(0.65f),
                            activeMode = CropMode.FACE_TRACK,
                            zoom = 1.0f,
                            sceneId = sceneId,
                            decisionReason = reason
                        )
                    } else {
                        val (decision, nextPendKey, nextPendStreak) = selectActiveSpeakerV3(
                            faces = obs.faces,
                            lipHistoryByTrack = lipHist,
                            audioRms = obs.audioRms,
                            currentTrackKey = curTrackKey,
                            pendingSwitchTrackKey = pendTrackKey,
                            pendingSwitchStreak = pendStreak
                        )
                        pendTrackKey = nextPendKey
                        pendStreak = nextPendStreak
                        if (decision.switchedFromPrevious) switches++
                        if (decision.selected != null && decision.confidence < 0.55f) lowConfFrames++

                        for (f in obs.faces) {
                            val k = trackKeyFor(f)
                            val list = lipHist.getOrPut(k) { mutableListOf() }
                            list += f.lipApertureNorm
                            if (list.size > 6) list.removeAt(0)
                        }

                        val active = decision.selected
                        if (active != null) {
                            curTrackKey = trackKeyFor(active)
                            lastReliablePos = active.normX to active.normY
                            lastReliableMs = obs.relMs
                            out += RawFrameFocus(
                                timeMs = obs.relMs,
                                detectedX = active.normX,
                                detectedY = active.normY,
                                confidence = decision.confidence,
                                isSceneCut = idx == 0,
                                faceW = active.normW,
                                faceH = active.normH,
                                activeMode = CropMode.FACE_TRACK,
                                zoom = 1.0f,
                                sceneId = sceneId,
                                decisionReason = reason
                            )
                        } else {
                            // Brief hold <= 1000ms on temporary face occlusion (never across scene cuts!), then safe fallback
                            val fallback = when {
                                lastReliablePos != null && (obs.relMs - lastReliableMs) <= 1000L -> lastReliablePos!!
                                useGroupCenterMode -> groupCenter
                                else -> obs.motionPos ?: obs.saliencyPos ?: (0.50f to 0.43f)
                            }
                            out += RawFrameFocus(
                                timeMs = obs.relMs,
                                detectedX = fallback.first,
                                detectedY = fallback.second,
                                confidence = if (lastReliablePos != null && (obs.relMs - lastReliableMs) <= 1000L) 0.58f else 0.42f,
                                isSceneCut = idx == 0,
                                activeMode = CropMode.FACE_TRACK,
                                zoom = 1.0f,
                                sceneId = sceneId,
                                decisionReason = "face_temporarily_occluded_safe_hold"
                            )
                        }
                    }
                }
            }
        }
        return Triple(out, switches, lowConfFrames)
    }

    /**
     * Legacy V4 single-mode clip-wide planner kept ONLY for direct V4 vs V4.1 side-by-side
     * acceptance benchmarks on identical source footage & time ranges!
     */
    fun planV4LegacySingleMode(
        obsSet: ClipObservationSet,
        targetAspect: Float = TARGET_ASPECT,
        contentType: VideoContentType = VideoContentType.AUTO,
        cropSettings: SmartCropSettings = SmartCropSettings()
    ): CropPlanResult {
        val (resolvedMode, summary) = resolveAutoLayout(
            frameFaces = obsSet.observations.map { it.faces },
            motionFrameRatio = obsSet.motionFrameRatio,
            contentType = contentType,
            lowConfidenceMultiRatio = 0.35f,
            srcDisplayW = obsSet.srcDisplayW,
            srcDisplayH = obsSet.srcDisplayH,
            targetAspect = targetAspect
        )
        val raw = mutableListOf<RawFrameFocus>()
        var lastLeft = 0.27f to 0.40f
        var lastRight = 0.73f to 0.40f
        for (obs in obsSet.observations) {
            when (resolvedMode) {
                CropMode.BLUR_BG, CropMode.FIT -> {
                    raw += RawFrameFocus(obs.relMs, 0.5f, 0.5f, 1f, false, activeMode = resolvedMode)
                }
                CropMode.SPLIT_SCREEN -> {
                    val sorted = obs.faces.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
                    if (sorted.size >= 2) {
                        lastLeft = sorted[0].normX to sorted[0].normY
                        lastRight = sorted[1].normX to sorted[1].normY
                    } else if (sorted.size == 1) {
                        if (sorted[0].normX < 0.5f) lastLeft = sorted[0].normX to sorted[0].normY
                        else lastRight = sorted[0].normX to sorted[0].normY
                    }
                    raw += RawFrameFocus(
                        obs.relMs, lastLeft.first, lastLeft.second, 0.8f, obs.isSceneCut,
                        secondaryX = lastRight.first, secondaryY = lastRight.second, secondaryZoom = 1.06f,
                        activeMode = CropMode.SPLIT_SCREEN, zoom = 1.05f,
                        splitStackedVertical = targetAspect < 1.0f
                    )
                }
                else -> {
                    val f = obs.faces.maxByOrNull { it.normW * it.normH }
                    raw += RawFrameFocus(
                        obs.relMs, f?.normX ?: obs.motionPos?.first, f?.normY ?: obs.motionPos?.second,
                        if (f != null) 0.9f else 0.4f, obs.isSceneCut,
                        faceW = f?.normW ?: 0f, faceH = f?.normH ?: 0f, activeMode = resolvedMode
                    )
                }
            }
        }
        val track = smoothTrack(raw, zoom = if (resolvedMode == CropMode.SPLIT_SCREEN) 1.05f else 1.0f, cropSettings = cropSettings)
        val metrics = evaluateCropQuality(
            resolvedMode = resolvedMode,
            track = track,
            frameFaces = obsSet.observations.map { it.relMs to it.faces },
            srcDisplayW = obsSet.srcDisplayW,
            srcDisplayH = obsSet.srcDisplayH,
            speakerSwitches = 0,
            lowConfidenceFallbacks = 0,
            analysisTimeMs = obsSet.analysisTimeMs,
            targetAspect = targetAspect
        )
        return CropPlanResult(resolvedMode, track, "V4 Legacy: $summary", metrics)
    }

    /**
     * Backwards-compatible single-shot layout resolver (used by legacy V2/V3/V4 tests & callers).
     * Now incorporates V4.1 Group-Fit-First and strict Gaming-Webcam checks while preserving 3+ wide group safety!
     */
    fun resolveAutoLayout(
        frameFaces: List<List<DetectedFaceSample>>,
        motionFrameRatio: Float,
        contentType: VideoContentType = VideoContentType.AUTO,
        lowConfidenceMultiRatio: Float = 0f,
        srcDisplayW: Int = 1920,
        srcDisplayH: Int = 1080,
        targetAspect: Float = TARGET_ASPECT
    ): Pair<CropMode, String> {
        val srcAspect = if (srcDisplayW > 0 && srcDisplayH > 0) srcDisplayW.toFloat() / srcDisplayH.toFloat() else (16f / 9f)
        val aspectDelta = abs(srcAspect - targetAspect) / max(srcAspect, targetAspect).coerceAtLeast(0.1f)

        if (aspectDelta <= 0.14f) {
            return CropMode.FIT to "Kaynak oranıyla uyumlu (${srcDisplayW}×${srcDisplayH}) -> Gereksiz kırpma yok"
        }
        if (srcAspect < 0.85f && targetAspect > 1.15f) {
            return CropMode.BLUR_BG to "Dikey kaynak yatay orana aktarılıyor -> Kişi kesmeden bulanık arka plan"
        }
        if (frameFaces.isEmpty()) return CropMode.OBJECT_TRACK to "Hareket / ana odak takibi"

        val total = frameFaces.size.toFloat()
        var dualSpeakerFrames = 0
        var groupThreePlusFrames = 0
        var closeDuoUncropSafeFrames = 0
        var cornerFacecamFrames = 0
        var anyFaceFrames = 0

        for (faces in frameFaces) {
            if (faces.isEmpty()) continue
            anyFaceFrames++
            val hasCornerWebcam = faces.any { isCornerWebcamCandidate(it) }
            val nonCorners = faces.count { !isCornerWebcamCandidate(it) }
            if (hasCornerWebcam && (nonCorners == 0 || contentType == VideoContentType.GAMING)) {
                cornerFacecamFrames++
            }
            if (faces.size >= 3) {
                val prominent = faces.count { it.normW >= 0.045f && it.normH >= 0.055f }
                if (prominent >= 3) groupThreePlusFrames++
            }
            if (faces.size >= 2) {
                val sorted = faces.sortedByDescending { it.normW * it.normH }
                val a = sorted[0]
                val b = sorted[1]
                val sep = abs(a.normX - b.normX)
                val sizeRatio = min(a.normW, b.normW) / max(a.normW, b.normW).coerceAtLeast(0.001f)
                if (sep >= 0.22f && sizeRatio >= 0.40f && a.normW >= 0.05f && b.normW >= 0.05f) {
                    dualSpeakerFrames++
                } else if (sep < 0.22f && sizeRatio >= 0.50f) {
                    closeDuoUncropSafeFrames++
                }
            }
        }

        val dualRatio = dualSpeakerFrames / total
        val groupRatio = groupThreePlusFrames / total
        val facecamRatio = cornerFacecamFrames / total
        val faceRatio = anyFaceFrames / total
        val closeDuoRatio = closeDuoUncropSafeFrames / total
        val isWideOutput = targetAspect >= 1.25f

        return when {
            facecamRatio >= 0.35f && (motionFrameRatio >= 0.20f || contentType == VideoContentType.GAMING) ->
                if (isWideOutput) CropMode.FIT to "Geniş oranda oyun + HUD tam görünürlük"
                else CropMode.GAMING_FACECAM to "Köşe yüz kamerası + geniş oyun/ekran -> Oyun + Yüz Kamerası"

            groupRatio >= 0.26f ->
                CropMode.BLUR_BG to "Çok kişili grup sahnesi ($groupThreePlusFrames kare) -> Tüm Kişiler Güvenli Geniş Kadraj"

            !isWideOutput && dualRatio >= 0.30f && (contentType == VideoContentType.PODCAST_INTERVIEW ||
                contentType == VideoContentType.ENTERTAINMENT_MULTI ||
                lowConfidenceMultiRatio >= 0.30f || dualRatio >= 0.36f) ->
                CropMode.SPLIT_SCREEN to "Çift konuşmacı algılandı -> Bölünmüş Ekran (iki yüz de kadrajda)"

            !isWideOutput && (closeDuoRatio >= 0.32f && lowConfidenceMultiRatio >= 0.45f) ->
                CropMode.BLUR_BG to "Yakın çok kişili reaksiyon sahnesi -> Yüz kesmeden geniş kadraj"

            faceRatio >= 0.20f ->
                CropMode.FACE_TRACK to "Ses-görüntü eşleşmeli aktif konuşmacı takibi"

            else ->
                if (isWideOutput) CropMode.FIT to "Yüzsüz geniş sahne -> Tam ekran oran korumalı yerleşim"
                else CropMode.OBJECT_TRACK to "Ana nesne ve hareket takibi"
        }
    }

    fun smoothTrack(
        samples: List<RawFrameFocus>,
        defaultX: Float = 0.5f,
        defaultY: Float = 0.44f,
        deadband: Float = 0.030f,
        smoothAlpha: Float = 0.30f,
        maxPanPerSec: Float = 0.54f,
        speakerJumpThreshold: Float = 0.30f,
        zoom: Float = 1.0f,
        cropSettings: SmartCropSettings = SmartCropSettings()
    ): List<CropKeyframe> {
        val speed = cropSettings.trackingSpeed.coerceIn(0.45f, 1.6f)
        val effDeadband = (deadband / speed).coerceIn(0.015f, 0.065f)
        val effAlpha = (smoothAlpha * speed).coerceIn(0.14f, 0.55f)
        val effMaxPan = (maxPanPerSec * speed).coerceIn(0.24f, 0.95f)
        val defaultEffZoom = zoom.coerceIn(1.0f, cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f))

        if (samples.isEmpty()) {
            return listOf(CropKeyframe(0L, defaultX.coerceIn(0f, 1f), defaultY.coerceIn(0f, 1f), defaultEffZoom, false))
        }
        val out = ArrayList<CropKeyframe>(samples.size)
        val first = samples.first()
        var curX = first.detectedX ?: defaultX
        var curY = first.detectedY ?: defaultY
        var curSecX = first.secondaryX ?: 0.78f
        var curSecY = first.secondaryY ?: 0.42f
        var curFaceW = first.faceW
        var curFaceH = first.faceH
        var curSecFaceW = first.secondaryFaceW
        var curSecFaceH = first.secondaryFaceH
        var prevMode = first.activeMode
        var prevTimeMs = first.timeMs

        for ((idx, s) in samples.withIndex()) {
            val dtSec = ((s.timeMs - prevTimeMs).coerceAtLeast(1L)) / 1000f
            val modeChanged = idx > 0 && s.activeMode != prevMode
            val targetX = (s.detectedX ?: curX).coerceIn(0f, 1f)
            val targetY = (s.detectedY ?: curY).coerceIn(0f, 1f)
            val targetSecX = (s.secondaryX ?: curSecX).coerceIn(0f, 1f)
            val targetSecY = (s.secondaryY ?: curSecY).coerceIn(0f, 1f)

            val isSpeakerJump = idx > 0 && s.detectedX != null && s.confidence >= 0.65f &&
                abs(targetX - curX) >= speakerJumpThreshold
            val hardCut = idx == 0 || s.isSceneCut || modeChanged || isSpeakerJump

            if (hardCut) {
                curX = (s.detectedX ?: defaultX).coerceIn(0f, 1f)
                curY = (s.detectedY ?: defaultY).coerceIn(0f, 1f)
                curSecX = targetSecX
                curSecY = targetSecY
                curFaceW = s.faceW
                curFaceH = s.faceH
                curSecFaceW = s.secondaryFaceW
                curSecFaceH = s.secondaryFaceH
            } else {
                val maxStep = (effMaxPan * dtSec).coerceAtLeast(0.016f)
                val dx = targetX - curX
                val dy = targetY - curY
                if (abs(dx) > effDeadband) {
                    curX = (curX + (dx * effAlpha).coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
                }
                if (abs(dy) > effDeadband * 1.45f) {
                    curY = (curY + (dy * effAlpha * 0.68f).coerceIn(-maxStep * 0.62f, maxStep * 0.62f)).coerceIn(0f, 1f)
                }
                val sdx = targetSecX - curSecX
                val sdy = targetSecY - curSecY
                if (abs(sdx) > effDeadband) {
                    curSecX = (curSecX + (sdx * effAlpha).coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
                }
                if (abs(sdy) > effDeadband * 1.45f) {
                    curSecY = (curSecY + (sdy * effAlpha * 0.68f).coerceIn(-maxStep * 0.62f, maxStep * 0.62f)).coerceIn(0f, 1f)
                }
                if (s.faceW > 0f) curFaceW = curFaceW * 0.6f + s.faceW * 0.4f
                if (s.faceH > 0f) curFaceH = curFaceH * 0.6f + s.faceH * 0.4f
                if (s.secondaryFaceW > 0f) curSecFaceW = curSecFaceW * 0.6f + s.secondaryFaceW * 0.4f
                if (s.secondaryFaceH > 0f) curSecFaceH = curSecFaceH * 0.6f + s.secondaryFaceH * 0.4f
            }

            // For SPLIT_SCREEN, honor the validator's computed non-overlap separation zoom (up to 2.25x);
            // for single-pane auto tracking, respect user's maxAutoZoom cap.
            val sampleZoom = if (s.activeMode == CropMode.SPLIT_SCREEN) {
                s.zoom.coerceIn(1.0f, 2.25f)
            } else {
                max(s.zoom, defaultEffZoom).coerceIn(1.0f, cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f))
            }

            out += CropKeyframe(
                timeMs = s.timeMs,
                centerX = curX,
                centerY = curY,
                zoom = sampleZoom,
                isSceneCut = hardCut && idx > 0,
                secondaryX = curSecX,
                secondaryY = curSecY,
                secondaryZoom = s.secondaryZoom.coerceIn(1.0f, 2.25f),
                primaryFaceW = curFaceW,
                primaryFaceH = curFaceH,
                activeMode = s.activeMode,
                secondaryFaceW = curSecFaceW,
                secondaryFaceH = curSecFaceH,
                splitStackedVertical = s.splitStackedVertical,
                fgLeft = s.fgLeft,
                fgTop = s.fgTop,
                fgWidth = s.fgWidth,
                fgHeight = s.fgHeight,
                sceneId = s.sceneId,
                confidence = s.confidence,
                decisionReason = s.decisionReason
            )
            prevMode = s.activeMode
            prevTimeMs = s.timeMs
        }
        return out
    }

    /** Evaluates deterministic focus at exact clip-local source PTS (microseconds), NEVER interpolating across cuts/layouts. */
    fun evaluateAtPtsUs(track: List<CropKeyframe>, sourceRelPtsUs: Long): CropKeyframe =
        CropTimeline.evaluateKeyframeAtPtsUs(track, sourceRelPtsUs)

    /** Evaluates focus at clip-local timeMs (strictly snapping on shot/layout/mode/STEP_HOLD boundaries). */
    fun evaluateAt(track: List<CropKeyframe>, timeMs: Long): CropKeyframe =
        CropTimeline.evaluateKeyframeAtPtsUs(track, timeMs * 1000L)

    /**
     * Uncut Face-Safe Crop Geometry:
     * Converts focus center + zoom + optional detected face box extents into a strict [targetAspect]
     * NormalizedCropRect enforcing generous head/upper-body clearance, left/right edge-slicing prevention,
     * and subtitle safe-zone headroom. Strictly clamped inside [activeContentRect] (excluding baked-in black bars)!
     */
    fun toNormalizedCropRect(
        srcDisplayW: Int,
        srcDisplayH: Int,
        focusX: Float,
        focusY: Float,
        zoom: Float = 1.0f,
        targetAspect: Float = TARGET_ASPECT,
        faceW: Float = 0f,
        faceH: Float = 0f,
        faceSafeMargin: Float = 0.36f,
        activeContentRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f)
    ): NormalizedCropRect {
        if (srcDisplayW <= 0 || srcDisplayH <= 0) {
            return NormalizedCropRect(0f, 0f, 1f, 1f)
        }
        val actLeft = activeContentRect.left.coerceIn(0f, 0.45f)
        val actTop = activeContentRect.top.coerceIn(0f, 0.45f)
        val actW = activeContentRect.width.coerceIn(0.40f, 1f - actLeft)
        val actH = activeContentRect.height.coerceIn(0.40f, 1f - actTop)
        val actRight = (actLeft + actW).coerceAtMost(1f)
        val actBottom = (actTop + actH).coerceAtMost(1f)

        val srcAspect = srcDisplayW.toFloat() / srcDisplayH.toFloat()
        val activeSrcAspect = (srcDisplayW.toFloat() * actW) / (srcDisplayH.toFloat() * actH).coerceAtLeast(1f)
        var safeZoom = zoom.coerceIn(1.0f, 2.5f)
        val marginFactor = faceSafeMargin.coerceIn(0.20f, 0.55f)

        val baseW: Float
        val baseH: Float
        if (activeSrcAspect > targetAspect) {
            baseH = actH
            baseW = (actH * (targetAspect / srcAspect)).coerceIn(0.05f, actW)
        } else {
            baseW = actW
            baseH = (actW * (srcAspect / targetAspect)).coerceIn(0.05f, actH)
        }

        if (faceW > 0.02f) {
            val neededW = (faceW * (1.0f + marginFactor * 2.4f)).coerceAtMost(baseW)
            val maxSafeZoomW = (baseW / neededW).coerceIn(1.0f, 2.5f)
            if (safeZoom > maxSafeZoomW) safeZoom = maxSafeZoomW
        }
        if (faceH > 0.02f) {
            val neededH = (faceH * (1.0f + marginFactor * 2.9f)).coerceAtMost(baseH)
            val maxSafeZoomH = (baseH / neededH).coerceIn(1.0f, 2.5f)
            if (safeZoom > maxSafeZoomH) safeZoom = maxSafeZoomH
        }

        val cropW = (baseW / safeZoom).coerceIn(0.08f, actW)
        val cropH = (baseH / safeZoom).coerceIn(0.08f, actH)

        val maxLeft = (actRight - cropW).coerceAtLeast(actLeft)
        val maxTop = (actBottom - cropH).coerceAtLeast(actTop)

        var left = (focusX - cropW / 2f).coerceIn(actLeft, maxLeft)
        val anchorFrac = when {
            faceH > 0.02f && targetAspect < 1.0f -> 0.34f
            faceH > 0.02f -> 0.38f
            else -> 0.44f
        }
        var top = (focusY - cropH * anchorFrac).coerceIn(actTop, maxTop)

        if (faceW > 0.02f) {
            val padX = (faceW * (0.52f + marginFactor * 0.72f)).coerceAtMost(cropW * 0.48f)
            val reqLeft = (focusX - padX).coerceAtLeast(actLeft)
            val reqRight = (focusX + padX).coerceAtMost(actRight)
            if (reqLeft < left) left = reqLeft
            if (reqRight > left + cropW) left = (reqRight - cropW).coerceAtLeast(actLeft)
            left = left.coerceIn(actLeft, maxLeft)
        }
        if (faceH > 0.02f) {
            val padTop = (faceH * (0.64f + marginFactor * 0.60f)).coerceAtMost(cropH * 0.44f)
            val padBot = (faceH * (0.55f + marginFactor * 0.45f)).coerceAtMost(cropH * 0.46f)
            val reqTop = (focusY - padTop).coerceAtLeast(actTop)
            val reqBot = (focusY + padBot).coerceAtMost(actBottom)
            if (reqTop < top) top = reqTop
            if (reqBot > top + cropH) top = (reqBot - cropH).coerceAtLeast(actTop)
            top = top.coerceIn(actTop, maxTop)
        }
        return NormalizedCropRect(left, top, cropW, cropH)
    }

    /**
     * Objective framing quality evaluator supporting per-keyframe dynamic `activeMode`,
     * split-seam violation counting, duplicate-panel counting, and blur-area ratio tracking.
     */
    fun evaluateCropQuality(
        resolvedMode: CropMode,
        track: List<CropKeyframe>,
        frameFaces: List<Pair<Long, List<DetectedFaceSample>>>,
        srcDisplayW: Int,
        srcDisplayH: Int,
        speakerSwitches: Int,
        lowConfidenceFallbacks: Int,
        analysisTimeMs: Long,
        targetAspect: Float = TARGET_ASPECT,
        sceneCount: Int = 1,
        modeSwitchCount: Int = 0,
        fallbackWarningTr: String? = null
    ): CropQualityMetrics {
        var faceFrames = 0
        var keptUncut = 0
        var blurFrames = 0
        var splitFrames = 0
        var splitSeamViolations = 0
        var splitDuplicateViolations = 0
        val totalFrames = frameFaces.size.coerceAtLeast(1)
        val fullRect = NormalizedCropRect(0f, 0f, 1f, 1f)

        for ((tMs, faces) in frameFaces) {
            val kf = evaluateAt(track, tMs)
            val modeAtT = kf.activeMode ?: resolvedMode
            val actRect = kf.activeContentRect ?: fullRect
            if (modeAtT == CropMode.BLUR_BG) blurFrames++
            if (modeAtT == CropMode.SPLIT_SCREEN) splitFrames++

            if (faces.isEmpty()) continue
            faceFrames++

            when (modeAtT) {
                CropMode.FIT -> keptUncut++
                CropMode.BLUR_BG -> {
                    val fgRect = NormalizedCropRect(kf.fgLeft, kf.fgTop, kf.fgWidth, kf.fgHeight)
                    if (faces.all { isFaceInsideRect(it, fgRect) }) keptUncut++
                }
                CropMode.SPLIT_SCREEN -> {
                    val stacked = kf.splitStackedVertical ?: (targetAspect < 0.92f)
                    val halfAspect = if (stacked) targetAspect / 0.496f else targetAspect * 0.496f
                    val rectA = toNormalizedCropRect(
                        srcDisplayW, srcDisplayH, kf.centerX, kf.centerY, kf.zoom, halfAspect,
                        faceW = kf.primaryFaceW, faceH = kf.primaryFaceH, activeContentRect = actRect
                    )
                    val rectB = toNormalizedCropRect(
                        srcDisplayW, srcDisplayH, kf.secondaryX, kf.secondaryY, kf.secondaryZoom, halfAspect,
                        faceW = kf.secondaryFaceW, faceH = kf.secondaryFaceH, activeContentRect = actRect
                    )
                    if (rectIoU(rectA, rectB) > 0.25f) splitDuplicateViolations++
                    if (isAnyFaceSlicedByRect(faces, rectA) || isAnyFaceSlicedByRect(faces, rectB)) {
                        splitSeamViolations++
                    }
                    val topTwo = faces.sortedByDescending { it.normW * it.normH }.take(2)
                    val allIn = topTwo.all { f -> isFaceInsideRect(f, rectA) || isFaceInsideRect(f, rectB) }
                    if (allIn) keptUncut++
                }
                else -> {
                    val rect = toNormalizedCropRect(
                        srcDisplayW, srcDisplayH, kf.centerX, kf.centerY, kf.zoom,
                        targetAspect = targetAspect,
                        faceW = kf.primaryFaceW, faceH = kf.primaryFaceH,
                        activeContentRect = actRect
                    )
                    val best = faces.minByOrNull { abs(it.normX - kf.centerX) }
                    if (best != null && isFaceInsideRect(best, rect)) keptUncut++
                }
            }
        }

        var excessiveJumps = 0
        for (i in 1 until track.size) {
            val prev = track[i - 1]
            val cur = track[i]
            val dist = abs(cur.centerX - prev.centerX)
            if (!cur.isSceneCut && prev.activeMode == cur.activeMode && dist > 0.22f) excessiveJumps++
        }

        val ratio = if (faceFrames > 0) keptUncut.toFloat() / faceFrames.toFloat() else 1f
        return CropQualityMetrics(
            faceInFrameRatio = ratio,
            totalFaceFrames = faceFrames,
            speakerSwitchCount = speakerSwitches,
            excessiveJumpCount = excessiveJumps,
            lowConfidenceFallbackFrames = lowConfidenceFallbacks,
            analysisTimeMs = analysisTimeMs,
            sceneCount = sceneCount,
            modeSwitchCount = modeSwitchCount,
            blurFrameRatio = blurFrames.toFloat() / totalFrames.toFloat(),
            splitFrameRatio = splitFrames.toFloat() / totalFrames.toFloat(),
            splitSeamViolationCount = splitSeamViolations,
            splitDuplicateViolationCount = splitDuplicateViolations,
            fallbackWarningTr = fallbackWarningTr
        )
    }

    private fun isFaceInsideRect(f: DetectedFaceSample, r: NormalizedCropRect): Boolean {
        val marginX = f.normW * 0.42f
        val marginY = f.normH * 0.42f
        return (f.normX - marginX >= r.left - 0.02f) &&
            (f.normX + marginX <= r.left + r.width + 0.02f) &&
            (f.normY - marginY >= r.top - 0.02f) &&
            (f.normY + marginY <= r.top + r.height + 0.02f)
    }

    private fun stdDev(values: List<Float>): Float {
        if (values.size < 2) return 0f
        val mean = values.average().toFloat()
        var sumSq = 0f
        for (v in values) {
            val d = v - mean
            sumSq += d * d
        }
        return sqrt((sumSq / values.size).toDouble()).toFloat()
    }
}

/** Whole-source visual pre-analysis run BEFORE highlight selection to power true AUTO content classification & multimodal highlight scoring. */
data class SourceVisualPreAnalysis(
    val classification: com.ravnex.clip.director.ContentClassificationResult,
    val motionScoresByMs: List<Pair<Long, Float>>,
    val sourceFingerprint: String,
    val analysisTimeMs: Long
)

/**
 * V4.5+ Professional AI Director On-Device Smart Crop Engine:
 *  - Stage 1: Exact sequential `MediaExtractor + MediaCodec` -> Offscreen EGL `128x72` shot boundary scan
 *    (`ShotDetectionEngine.scanClipExact`, `frameStep = 1`) for ±1-frame cut precision across CFR/VFR/B-frames/rotation/SAR!
 *  - Stage 2: Shot-aware adaptive ML Kit Face + Contour + Roll/Yaw + Lip-Aperture + Sparse Offline OCR +
 *    Selective High-Res 2nd-Pass Webcam Scan strictly snapped to real decoded source `ptsUs`, resetting `FaceDetector` at EVERY shot boundary!
 *  - Stage 3: Format-independent `ClipObservationSet` (with visual `ContentClassificationResult`, verified `WebcamOverlayRoi`,
 *    HUD safe-zones, and 16 kHz mono PCM for real MIT LR-ASD ONNX active speaker detection) passed into `LayoutDirector.planTimeline(...)`.
 */
class SmartCropEngine(private val appContext: android.content.Context? = null) {

    companion object {
        private const val TAG = "SmartCropEngine"
        private const val GRID_W = 48
        private const val GRID_H = 27
        private const val MAX_FACE_SAMPLES = 185

        fun computeSourceFingerprint(sourcePath: String): String {
            val f = java.io.File(sourcePath)
            return if (f.exists()) "${f.name.hashCode()}_${f.length()}_${f.lastModified()}" else "${sourcePath.hashCode()}"
        }
    }

    private fun createFaceDetector(): FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .enableTracking()
            .setMinFaceSize(0.032f)
            .build()
    )

    private data class ScheduledSample(
        val relPtsUs: Long,
        val shot: Shot,
        val isShotStart: Boolean
    )

    /**
     * Builds a deterministic shot-aware sample schedule strictly aligned to decoded source frame `ptsUs`:
     *  - ALWAYS includes the EXACT first decoded frame of EVERY shot (`shot.startPtsUs`) so post-cut framing starts at frame 0.
     *  - Includes a short post-cut look-ahead sample (`+120..180ms` inside the SAME shot) to cover first-frame motion blur.
     *  - Fills shot interiors at adaptive cadence while respecting `MAX_FACE_SAMPLES` without ever dropping a shot start.
     */
    private fun buildShotAwareSampleSchedule(
        shots: List<Shot>,
        decodedPtsUs: List<Long>,
        durUs: Long,
        requestedFps: Float
    ): List<ScheduledSample> {
        val effectiveFps = when {
            durUs >= 60_000_000L -> minOf(requestedFps.coerceAtLeast(2.0f), 2.2f)
            durUs >= 30_000_000L -> minOf(requestedFps.coerceAtLeast(2.5f), 2.8f)
            else -> requestedFps.coerceIn(2.5f, 4.0f)
        }
        val baseStepUs = (1_000_000.0 / effectiveFps).toLong().coerceIn(220_000L, 500_000L)

        // First collect mandatory shot starts (never dropped!) and optional interior samples separately.
        val mandatory = ArrayList<ScheduledSample>(shots.size * 2)
        val optional = ArrayList<ScheduledSample>(160)

        for (shot in shots) {
            val shotFrames = if (decodedPtsUs.isNotEmpty()) {
                decodedPtsUs.filter { it >= shot.startPtsUs && it < shot.endPtsUs }
            } else emptyList()

            val firstPts = shotFrames.firstOrNull() ?: shot.startPtsUs
            mandatory += ScheduledSample(firstPts, shot, isShotStart = shot.shotId > 0)

            val shotDurUs = (shot.endPtsUs - shot.startPtsUs).coerceAtLeast(1L)
            val usedPts = HashSet<Long>().apply { add(firstPts) }

            // Post-cut look-ahead sample inside SAME shot (~140ms or 2-3 frames after cut)
            if (shotDurUs >= 160_000L) {
                val targetLa = firstPts + min(140_000L, shotDurUs / 3L)
                val laPts = snapToShotFrame(targetLa, shot, shotFrames)
                if (usedPts.add(laPts)) {
                    optional += ScheduledSample(laPts, shot, isShotStart = false)
                }
            }

            // Interior samples at adaptive step
            var t = firstPts + baseStepUs
            while (t < shot.endPtsUs - 60_000L) {
                val snapped = snapToShotFrame(t, shot, shotFrames)
                if (usedPts.add(snapped)) {
                    optional += ScheduledSample(snapped, shot, isShotStart = false)
                }
                t += baseStepUs
            }

            // Near-end frame of longer shots so tracking remains smooth right up to the cut
            if (shotDurUs >= 360_000L) {
                val tailPts = shotFrames.lastOrNull() ?: (shot.endPtsUs - 35_000L).coerceAtLeast(firstPts)
                if (tailPts > firstPts + 120_000L && usedPts.add(tailPts)) {
                    optional += ScheduledSample(tailPts, shot, isShotStart = false)
                }
            }
        }

        val budgetForOptional = (MAX_FACE_SAMPLES - mandatory.size).coerceAtLeast(0)
        val keptOptional = if (optional.size <= budgetForOptional) {
            optional
        } else if (budgetForOptional == 0) {
            emptyList()
        } else {
            val stride = optional.size.toDouble() / budgetForOptional.toDouble()
            List(budgetForOptional) { idx ->
                optional[(idx * stride).toInt().coerceIn(0, optional.lastIndex)]
            }
        }

        // Deduplicate by relPtsUs preserving isShotStart = true when timestamps coincide
        val merged = (mandatory + keptOptional).sortedBy { it.relPtsUs }
        val deduped = ArrayList<ScheduledSample>(merged.size)
        for (item in merged) {
            val prev = deduped.lastOrNull()
            if (prev != null && prev.relPtsUs == item.relPtsUs) {
                if (item.isShotStart && !prev.isShotStart) {
                    deduped[deduped.lastIndex] = item
                }
            } else {
                deduped += item
            }
        }
        return deduped
    }

    private fun snapToShotFrame(targetUs: Long, shot: Shot, shotFrames: List<Long>): Long {
        if (shotFrames.isEmpty()) {
            return targetUs.coerceIn(shot.startPtsUs, (shot.endPtsUs - 1_000L).coerceAtLeast(shot.startPtsUs))
        }
        var lo = 0
        var hi = shotFrames.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (shotFrames[mid] < targetUs) lo = mid + 1 else hi = mid
        }
        val cand = shotFrames[lo]
        val prev = if (lo > 0) shotFrames[lo - 1] else cand
        return if (abs(prev - targetUs) <= abs(cand - targetUs)) prev else cand
    }

    /**
     * Extracts target-aspect-independent immutable observations for `[startMs..endMs]` ONCE:
     *  1. Exact sequential `ShotDetectionEngine.scanClipExact` (`frameStep = 1`, exact decoded `ptsUs`).
     *  2. Shot-aware adaptive ML Kit face/contour/lip sampling with mandatory `FaceDetector` reset on every shot cut.
     * Safe to pass into multiple `analyzeCropPlan` calls for 9:16, 4:5, 1:1, 16:9 without mutable state leakage.
     */
    suspend fun extractClipObservations(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        enableFaceDetection: Boolean = true,
        sampleFps: Float = 3.0f,
        audioRmsEnvelope: FloatArray? = null,
        audioWindowMs: Int = 250,
        precomputedSourceShotIndex: SourceShotIndex? = null,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        onStageDetail: (String) -> Unit = {}
    ): ClipObservationSet {
        val startedMs = System.currentTimeMillis()
        val durMs = (endMs - startMs).coerceAtLeast(500L)
        val startUs = startMs * 1000L
        val endUs = endMs * 1000L
        val durUs = (endUs - startUs).coerceAtLeast(500_000L)

        // Stage 1 (0% -> 28%): Frame-exact sequential MediaCodec + EGL shot scan (`frameStep = 1`)
        onStageDetail("Sahne sınırları taranıyor…")
        val shotScan = runCatching {
            ShotDetectionEngine().scanClipExact(
                sourcePath = sourcePath,
                clipStartUs = startUs,
                clipEndUs = endUs,
                maxRetainedRgbFrames = 180,
                onProgress = { onProgress(it * 0.28f) },
                isCancelled = isCancelled
            )
        }.onFailure {
            if (it is java.util.concurrent.CancellationException) throw it
            Log.w(TAG, "ShotDetectionEngine.scanClipExact fallback triggered: ${it.message}")
        }.getOrNull()

        if (isCancelled()) throw java.util.concurrent.CancellationException("Clip observation cancelled")

        val initialShots: List<Shot> = when {
            shotScan != null && shotScan.shots.isNotEmpty() -> shotScan.shots
            precomputedSourceShotIndex != null -> precomputedSourceShotIndex.sliceForClip(startUs, endUs)
            else -> listOf(Shot(0, 0L, durUs, TransitionType.START, 1f, 0f, "fallback_single_shot"))
        }
        val decodedPtsUs = shotScan?.decodedFramePtsUs.orEmpty()
        val retainedRgb = shotScan?.sampledRgbFrames.orEmpty()
        val isVfr = shotScan?.isVfr ?: false

        // Detect persistent baked-in source black bars (letterbox/pillarbox) from retained RGB frames
        val activeAreaRes = com.ravnex.clip.director.SourceActiveAreaDetector.detectActiveContentRect(retainedRgb)

        val schedule = buildShotAwareSampleSchedule(
            shots = initialShots,
            decodedPtsUs = decodedPtsUs,
            durUs = durUs,
            requestedFps = sampleFps
        )

        val observations = ArrayList<FrameObservation>(schedule.size + 4)
        val fallbackVisualSamples = ArrayList<com.ravnex.clip.director.VisualFrameSample>(schedule.size)
        var clipFaceDetector: FaceDetector? = if (enableFaceDetection) createFaceDetector() else null
        var prevRgb: ByteArray? = null
        var prevShotId = -1
        var motionFrames = 0
        var srcDisplayW = shotScan?.srcDisplayW ?: 1280
        var srcDisplayH = shotScan?.srcDisplayH ?: 720
        var normRot = shotScan?.rotationDegrees ?: 0
        var sarNum = shotScan?.sarNum ?: 1
        var sarDen = shotScan?.sarDen ?: 1

        val totalSamples = schedule.size.coerceAtLeast(1)
        val ocrStep = maxOf(1, totalSamples / 6)
        var ocrFramesRun = 0

        fun processSampleBitmap(sampleIndex: Int, relPtsUs: Long, readableBmp: Bitmap) {
            val item = schedule[sampleIndex]
            val relMs = relPtsUs / 1000L
            val rmsAtFrame = sampleAudioRms(audioRmsEnvelope, audioWindowMs, startMs + relMs)
            val shotChanged = prevShotId >= 0 && item.shot.shotId != prevShotId
            val isHardCutStart = shotChanged && item.shot.transitionType == TransitionType.HARD_CUT
            if (shotChanged) {
                prevRgb = null
                if (clipFaceDetector != null) {
                    runCatching { clipFaceDetector?.close() }
                    clipFaceDetector = createFaceDetector()
                }
            }
            prevShotId = item.shot.shotId

            val curRgb = downsampleRgb(readableBmp, GRID_W, GRID_H)
            val faces = if (clipFaceDetector != null) {
                kotlinx.coroutines.runBlocking { detectAllFaces(clipFaceDetector!!, readableBmp) }
            } else emptyList()
            val ocrBoxes = if (sampleIndex % ocrStep == 0 && ocrFramesRun < 6) {
                ocrFramesRun++
                com.ravnex.clip.ml.OnDeviceOcrEngine.recognizeBitmap(readableBmp, timeoutMs = 1_800L)
            } else emptyList()

            val (motionPos, salPos, salBox) = CropTrackMath.computeSubjectSaliencyRgb(
                curRgb = curRgb,
                prevRgb = prevRgb,
                gw = GRID_W,
                gh = GRID_H,
                isSceneCut = isHardCutStart
            )
            val screenBox = CropTrackMath.detectMeaningfulScreenBox(curRgb, GRID_W, GRID_H)
            if (motionPos != null) motionFrames++

            var effectiveIsCut = isHardCutStart
            var effectiveScore = if (shotChanged) item.shot.peakScore else 0f
            if (shotScan == null && prevRgb != null) {
                val (fbCut, fbScore) = CropTrackMath.detectSceneCutRgb(prevRgb!!, curRgb, GRID_W, GRID_H)
                if (fbCut) {
                    effectiveIsCut = true
                    effectiveScore = fbScore
                }
            }

            observations += FrameObservation(
                relMs = relMs,
                faces = faces,
                motionPos = motionPos,
                saliencyPos = salPos,
                salientBox = salBox,
                isSceneCut = effectiveIsCut,
                sceneDiffScore = effectiveScore,
                audioRms = rmsAtFrame,
                ptsUs = relPtsUs,
                screenBox = screenBox,
                ocrBoxes = ocrBoxes
            )
            fallbackVisualSamples += com.ravnex.clip.director.VisualFrameSample(
                ptsUs = relPtsUs,
                width = GRID_W,
                height = GRID_H,
                rgb = curRgb,
                faces = faces,
                ocrBoxes = ocrBoxes
            )
            prevRgb = curRgb
        }

        // Stage 2 (28% -> 72%): V4.7 Fast Single-Pass Hardware Sequential Frame Extraction!
        // Replaces up to 185 random GOP seeks with ONE linear MediaCodec pass (~6-10x faster at %79!).
        onStageDetail("Yüz, hareket ve ekran metinleri analiz ediliyor…")
        val maxSampleEdge = minOf(640, maxOf(srcDisplayW, srcDisplayH).coerceAtLeast(320))
        val targetRelPts = schedule.map { it.relPtsUs.coerceIn(0L, (durUs - 1_000L).coerceAtLeast(0L)) }
        var usedSequentialFastPath = false

        val seqDelivered = if (shotScan != null && targetRelPts.isNotEmpty()) {
            runCatching {
                ShotDetectionEngine().decodeScheduledFramesSequential(
                    sourcePath = sourcePath,
                    clipStartUs = startUs,
                    clipEndUs = endUs,
                    sortedTargetRelPtsUs = targetRelPts,
                    maxLongEdge = maxSampleEdge,
                    isCancelled = isCancelled,
                    onProgress = { frac -> onProgress(0.28f + 0.44f * frac) },
                    onTargetBitmap = { idx, actualRelPtsUs, bmp ->
                        processSampleBitmap(idx, actualRelPtsUs, bmp)
                    }
                )
            }.onFailure { e ->
                if (e is java.util.concurrent.CancellationException) throw e
                Log.w(TAG, "Sequential scheduled frame extraction fallback to MMR: ${e.message}")
            }.getOrDefault(0)
        } else 0

        if (seqDelivered >= (totalSamples / 2).coerceAtLeast(1)) {
            usedSequentialFastPath = true
        } else {
            // Safe fallback to MediaMetadataRetriever if hardware sequential pass wasn't available
            observations.clear()
            fallbackVisualSamples.clear()
            prevRgb = null
            prevShotId = -1
            motionFrames = 0
            ocrFramesRun = 0
        }

        val retriever = MediaMetadataRetriever()
        var retrieverOpened = false
        try {
            if (!usedSequentialFastPath) {
                retriever.setDataSource(sourcePath)
                retrieverOpened = true
                if (shotScan == null) {
                    val rw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
                    val rh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
                    val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val sar = probeSar(sourcePath)
                    val geom = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
                        codedW = rw,
                        codedH = rh,
                        rotationDegrees = rot,
                        formatSarW = sar.first,
                        formatSarH = sar.second,
                        mp4FilePath = sourcePath
                    )
                    normRot = geom.rotationDegrees
                    sarNum = geom.sarNum
                    sarDen = geom.sarDen
                    srcDisplayW = geom.displayW
                    srcDisplayH = geom.displayH
                }

                for (i in schedule.indices) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("Clip observation cancelled")
                    val item = schedule[i]
                    val relPtsUs = item.relPtsUs.coerceIn(0L, (durUs - 1_000L).coerceAtLeast(0L))
                    val absUs = startUs + relPtsUs
                    val bmp = extractAccurateScaledFrame(retriever, absUs, maxSampleEdge)
                    if (bmp == null) {
                        val relMs = relPtsUs / 1000L
                        val rmsAtFrame = sampleAudioRms(audioRmsEnvelope, audioWindowMs, startMs + relMs)
                        val shotChanged = prevShotId >= 0 && item.shot.shotId != prevShotId
                        observations += FrameObservation(
                            relMs = relMs,
                            faces = emptyList(),
                            motionPos = null,
                            saliencyPos = null,
                            salientBox = null,
                            isSceneCut = shotChanged && item.shot.transitionType == TransitionType.HARD_CUT,
                            sceneDiffScore = if (shotChanged) item.shot.peakScore else 0f,
                            audioRms = rmsAtFrame,
                            ptsUs = relPtsUs
                        )
                        prevShotId = item.shot.shotId
                        onProgress(0.28f + 0.44f * ((i + 1f) / totalSamples))
                        continue
                    }

                    var swBmpCopy: Bitmap? = null
                    try {
                        val readableBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bmp.config == Bitmap.Config.HARDWARE) {
                            bmp.copy(Bitmap.Config.ARGB_8888, false).also { swBmpCopy = it }
                        } else bmp
                        processSampleBitmap(i, relPtsUs, readableBmp)
                    } finally {
                        swBmpCopy?.recycle()
                        bmp.recycle()
                    }
                    onProgress(0.28f + 0.44f * ((i + 1f) / totalSamples))
                }
            }

            // Stage 3 (72% -> 79%): Selective High-Res 2nd-Pass Webcam Face Detection (up to 4 frames at 1280px)
            val smallPeripheralCount = observations.count { o ->
                o.faces.any { f -> f.normW <= 0.22f && (f.normX <= 0.30f || f.normX >= 0.70f || f.normY <= 0.26f || f.normY >= 0.74f) }
            }
            if (!isCancelled() && enableFaceDetection && clipFaceDetector != null && observations.size >= 4 &&
                smallPeripheralCount.toFloat() / observations.size.toFloat() < 0.25f
            ) {
                val baseVisualForPropose = buildAlignedVisualSamples(observations, retainedRgb, fallbackVisualSamples)
                val scanBoxes = com.ravnex.clip.director.WebcamOverlayDetector.proposeHighResScanBoxes(baseVisualForPropose)
                if (scanBoxes.isNotEmpty()) {
                    onStageDetail("Yüz kamerası ayrıntı doğrulaması…")
                    if (!retrieverOpened) {
                        retriever.setDataSource(sourcePath)
                        retrieverOpened = true
                    }
                    val hiResDetector = createFaceDetector()
                    try {
                        val hiEdge = minOf(1280, maxOf(srcDisplayW, srcDisplayH).coerceAtLeast(640))
                        val probeIndices = listOf(
                            observations.size / 6,
                            (observations.size * 2) / 5,
                            (observations.size * 3) / 5,
                            (observations.size * 5) / 6
                        ).map { it.coerceIn(0, observations.lastIndex) }.distinct()
                        for ((k, pIdx) in probeIndices.withIndex()) {
                            if (isCancelled()) throw java.util.concurrent.CancellationException("Webcam probe cancelled")
                            val absUs = startUs + observations[pIdx].ptsUs
                            val hiBmp = extractAccurateScaledFrame(retriever, absUs, hiEdge) ?: continue
                            var hiSwCopy: Bitmap? = null
                            try {
                                val srcBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hiBmp.config == Bitmap.Config.HARDWARE) {
                                    hiBmp.copy(Bitmap.Config.ARGB_8888, false).also { hiSwCopy = it }
                                } else hiBmp
                                val newFaces = mutableListOf<DetectedFaceSample>()
                                for (box in scanBoxes.take(3)) {
                                    val x0 = (box.left * srcBmp.width).toInt().coerceIn(0, (srcBmp.width - 16).coerceAtLeast(0))
                                    val y0 = (box.top * srcBmp.height).toInt().coerceIn(0, (srcBmp.height - 16).coerceAtLeast(0))
                                    val availableW = srcBmp.width - x0
                                    val availableH = srcBmp.height - y0
                                    if (availableW < 48 || availableH < 48) continue
                                    val cw = (box.width * srcBmp.width).toInt().coerceIn(16, availableW)
                                    val ch = (box.height * srcBmp.height).toInt().coerceIn(16, availableH)
                                    if (cw < 48 || ch < 48) continue
                                    val cropBmp = Bitmap.createBitmap(srcBmp, x0, y0, cw, ch)
                                    try {
                                        val subFaces = detectAllFaces(hiResDetector, cropBmp)
                                        for (sf in subFaces) {
                                            val mapped = sf.copy(
                                                normX = (box.left + sf.normX * box.width).coerceIn(0f, 1f),
                                                normY = (box.top + sf.normY * box.height).coerceIn(0f, 1f),
                                                normW = (sf.normW * box.width).coerceIn(0.02f, 0.35f),
                                                normH = (sf.normH * box.height).coerceIn(0.02f, 0.45f),
                                                trackingId = null
                                            )
                                            val alreadyFound = observations[pIdx].faces.any { existing ->
                                                abs(existing.normX - mapped.normX) < 0.06f && abs(existing.normY - mapped.normY) < 0.06f
                                            }
                                            if (!alreadyFound) newFaces += mapped
                                        }
                                    } finally {
                                        cropBmp.recycle()
                                    }
                                }
                                if (newFaces.isNotEmpty()) {
                                    observations[pIdx] = observations[pIdx].copy(faces = observations[pIdx].faces + newFaces)
                                }
                            } finally {
                                hiSwCopy?.recycle()
                                hiBmp.recycle()
                            }
                            onProgress(0.72f + 0.07f * ((k + 1f) / probeIndices.size.coerceAtLeast(1)))
                        }
                    } finally {
                        runCatching { hiResDetector.close() }
                    }
                }
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "SmartCrop observation extraction encountered error: ${e.message}")
        } finally {
            runCatching { clipFaceDetector?.close() }
            runCatching { retriever.release() }
        }
        onProgress(0.80f)

        // Stage 4 (80% -> 84%): Content Classification + Embedded Subtitle OCR Band Extraction
        val alignedVisuals = buildAlignedVisualSamples(observations, retainedRgb, fallbackVisualSamples)
        val classification = if (alignedVisuals.isNotEmpty()) {
            com.ravnex.clip.director.ContentClassifier.classify(
                frames = alignedVisuals,
                shotCount = initialShots.size,
                durationMs = durMs,
                fileNameHint = java.io.File(sourcePath).name
            )
        } else null
        val ocrFrames = observations.filter { it.ocrBoxes.isNotEmpty() }.map { it.ptsUs to it.ocrBoxes }
        val embeddedSubBoxes = com.ravnex.clip.ml.OnDeviceOcrEngine.detectEmbeddedSubtitleBand(ocrFrames)

        // Stage 5 (84% -> 99%): PTS-Aligned 16 kHz Mono PCM + Selective ~25 Hz Face Crops (ONLY on active-audio multi-face shots!)
        val hasMultiFace = observations.any { it.faces.size >= 2 }
        var pcm16k: ShortArray? = null
        var highRateFaceCrops: Map<Int, List<com.ravnex.clip.director.HighRateFaceCropSample>> = emptyMap()
        if (hasMultiFace && !isCancelled()) {
            onStageDetail("Aktif konuşmacı (ses + 25 Hz dudak) analizi…")
            appContext?.let { ctx -> com.ravnex.clip.ml.LrAsdOnnxEngine.ensureInitialized(ctx) }
            pcm16k = com.ravnex.clip.video.AudioExtractor.decodeIntervalTo16kMonoPcm(
                sourcePath = sourcePath,
                startMs = startMs,
                endMs = endMs,
                isCancelled = isCancelled
            )
            onProgress(0.87f)
            if (pcm16k != null && pcm16k.size >= 800) {
                for (i in observations.indices) {
                    val centerSample = ((observations[i].ptsUs / 1_000_000.0) * 16_000.0).toInt()
                        .coerceIn(0, (pcm16k.size - 1).coerceAtLeast(0))
                    val sbr = com.ravnex.clip.ml.MfccExtractor.computeSpeechBandRatio(pcm16k, centerSample)
                    observations[i] = observations[i].copy(speechBandRatio = sbr)
                }
            }
            if (com.ravnex.clip.ml.LrAsdOnnxEngine.isReady() && pcm16k != null && pcm16k.size >= 3200) {
                val multiFaceShots = initialShots.filter { shot ->
                    val shotObsList = observations.filter { o -> o.ptsUs >= shot.startPtsUs && o.ptsUs < shot.endPtsUs }
                    val multiFaceCount = shotObsList.count { it.faces.size >= 2 }
                    val activeAudioCount = shotObsList.count { it.audioRms >= 0.08f || it.speechBandRatio >= 0.18f }
                    multiFaceCount >= 2 && (activeAudioCount >= 2 || shotObsList.all { it.audioRms >= 0.08f })
                }
                if (multiFaceShots.isNotEmpty()) {
                    val faceBoxesByShot = multiFaceShots.associate { shot ->
                        shot.shotId to observations
                            .filter { o -> o.ptsUs >= shot.startPtsUs && o.ptsUs < shot.endPtsUs && o.faces.isNotEmpty() }
                            .map { it.ptsUs to it.faces }
                    }
                    highRateFaceCrops = runCatching {
                        ShotDetectionEngine().extract25HzFaceCropsForMultiFaceShots(
                            sourcePath = sourcePath,
                            clipStartUs = startUs,
                            clipEndUs = endUs,
                            multiFaceShots = multiFaceShots,
                            faceBoxesByShot = faceBoxesByShot,
                            onProgress = { frac -> onProgress(0.87f + 0.12f * frac) },
                            isCancelled = isCancelled
                        )
                    }.onFailure { e ->
                        if (e is java.util.concurrent.CancellationException) throw e
                        Log.w(TAG, "High-rate 25Hz face crop pass fallback: ${e.message}")
                    }.getOrDefault(emptyMap())
                }
            }
        }

        onProgress(1f)
        val motionRatio = motionFrames.toFloat() / observations.size.coerceAtLeast(1)
        return ClipObservationSet(
            sourcePath = sourcePath,
            startMs = startMs,
            endMs = endMs,
            srcDisplayW = srcDisplayW,
            srcDisplayH = srcDisplayH,
            rotationDegrees = normRot,
            sarNum = sarNum,
            sarDen = sarDen,
            observations = observations.toList(),
            motionFrameRatio = motionRatio,
            analysisTimeMs = System.currentTimeMillis() - startedMs,
            shots = initialShots,
            decodedFramePtsUs = decodedPtsUs,
            sampledRgbFrames = retainedRgb,
            isVfr = isVfr,
            detectedWebcamRoi = classification?.webcamRoi,
            contentClassification = classification,
            hudProtectedRects = classification?.hudProtectedRects.orEmpty(),
            sourceFingerprint = computeSourceFingerprint(sourcePath),
            pcm16kMono = pcm16k,
            highRateFaceCropsByShot = highRateFaceCrops,
            activeContentRect = activeAreaRes.activeRect,
            sourceBlackBarDetected = activeAreaRes.hasAnyBlackBars,
            embeddedSubtitleBoxes = embeddedSubBoxes
        )
    }

    /**
     * V4.5+ Fast Whole-Source Visual Pre-Analysis run BEFORE highlight selection:
     * Samples ~12 evenly spaced upright frames across the source video, runs ML Kit face + OCR + motion +
     * WebcamOverlayDetector + ContentClassifier so AUTO content classification and silent gaming/OCR highlight
     * scoring work accurately even on random filenames like `5268.mp4`!
     */
    suspend fun preAnalyzeSource(
        sourcePath: String,
        durationMs: Long,
        cues: List<com.ravnex.clip.model.SubtitleCue> = emptyList(),
        explicitOverride: VideoContentType = VideoContentType.AUTO,
        sampleCount: Int = 12
    ): SourceVisualPreAnalysis {
        val startedMs = System.currentTimeMillis()
        val fp = computeSourceFingerprint(sourcePath)
        val safeDurMs = durationMs.coerceAtLeast(2_000L)
        val n = sampleCount.coerceIn(6, 16)
        val visualSamples = ArrayList<com.ravnex.clip.director.VisualFrameSample>(n)
        val motionScores = ArrayList<Pair<Long, Float>>(n)
        val retriever = MediaMetadataRetriever()
        val detector = createFaceDetector()
        var prevRgb: ByteArray? = null

        try {
            retriever.setDataSource(sourcePath)
            val stepMs = (safeDurMs / (n + 1)).coerceAtLeast(300L)
            for (i in 1..n) {
                val tMs = (i * stepMs).coerceIn(200L, (safeDurMs - 200L).coerceAtLeast(200L))
                val bmp = extractAccurateScaledFrame(retriever, tMs * 1000L, 640) ?: continue
                var swCopy: Bitmap? = null
                try {
                    val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bmp.config == Bitmap.Config.HARDWARE) {
                        bmp.copy(Bitmap.Config.ARGB_8888, false).also { swCopy = it }
                    } else bmp
                    val rgb = downsampleRgb(readable, 96, 54)
                    val faces = detectAllFaces(detector, readable)
                    val ocr = if (i % 2 == 1) com.ravnex.clip.ml.OnDeviceOcrEngine.recognizeBitmap(readable, 1_500L) else emptyList()
                    if (prevRgb != null) {
                        var diffSum = 0L
                        for (k in rgb.indices) diffSum += abs((rgb[k].toInt() and 0xFF) - (prevRgb!![k].toInt() and 0xFF))
                        val mad = (diffSum.toFloat() / (rgb.size * 255f)).coerceIn(0f, 1f)
                        motionScores += tMs to mad
                    }
                    prevRgb = rgb
                    visualSamples += com.ravnex.clip.director.VisualFrameSample(
                        ptsUs = tMs * 1000L,
                        width = 96,
                        height = 54,
                        rgb = rgb,
                        faces = faces,
                        ocrBoxes = ocr
                    )
                } finally {
                    swCopy?.recycle()
                    bmp.recycle()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Source visual pre-analysis partial error: ${e.message}")
        } finally {
            runCatching { detector.close() }
            runCatching { retriever.release() }
        }

        val classification = com.ravnex.clip.director.ContentClassifier.classify(
            frames = visualSamples,
            shotCount = (motionScores.count { it.second >= 0.16f } + 1).coerceAtLeast(1),
            durationMs = safeDurMs,
            cues = cues,
            fileNameHint = java.io.File(sourcePath).name,
            explicitOverride = explicitOverride
        )
        return SourceVisualPreAnalysis(
            classification = classification,
            motionScoresByMs = motionScores,
            sourceFingerprint = fp,
            analysisTimeMs = System.currentTimeMillis() - startedMs
        )
    }

    private fun buildAlignedVisualSamples(
        observations: List<FrameObservation>,
        retainedRgb: List<DecodedRgbFrame>,
        fallbackSamples: List<com.ravnex.clip.director.VisualFrameSample>
    ): List<com.ravnex.clip.director.VisualFrameSample> {
        if (retainedRgb.isNotEmpty() && observations.isNotEmpty()) {
            val sortedRgb = retainedRgb.sortedBy { it.ptsUs }
            val out = ArrayList<com.ravnex.clip.director.VisualFrameSample>(observations.size)
            for (obs in observations) {
                var best: DecodedRgbFrame? = null
                var bestDiff = 350_000L
                for (rf in sortedRgb) {
                    val d = abs(rf.ptsUs - obs.ptsUs)
                    if (d < bestDiff) {
                        bestDiff = d
                        best = rf
                    }
                }
                if (best != null) {
                    out += com.ravnex.clip.director.VisualFrameSample(
                        ptsUs = obs.ptsUs,
                        width = best.width,
                        height = best.height,
                        rgb = best.rgb,
                        faces = obs.faces,
                        ocrBoxes = obs.ocrBoxes
                    )
                }
            }
            if (out.size >= 3) return out
        }
        val observationsByPts = observations.associateBy { it.ptsUs }
        return fallbackSamples.map { sample ->
            val observed = observationsByPts[sample.ptsUs]
            if (observed != null) sample.copy(faces = observed.faces, ocrBoxes = observed.ocrBoxes) else sample
        }
    }

    suspend fun analyzeCropPlan(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        mode: CropMode,
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.45f,
        manualZoom: Float = 1.0f,
        sampleFps: Float = 3.0f,
        contentType: VideoContentType = VideoContentType.AUTO,
        audioRmsEnvelope: FloatArray? = null,
        audioWindowMs: Int = 250,
        targetAspect: Float = CropTrackMath.TARGET_ASPECT,
        cropSettings: SmartCropSettings = SmartCropSettings(),
        precomputedObservations: ClipObservationSet? = null,
        precomputedSourceShotIndex: SourceShotIndex? = null,
        useV41LegacyPlanner: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): CropPlanResult {
        val startedMs = System.currentTimeMillis()
        val layoutPolicy = com.ravnex.clip.director.LayoutPolicy.resolve(cropSettings)
        val (effectiveMode, policyOverrideNotice) = com.ravnex.clip.director.LayoutPolicy.sanitizeRequestedMode(mode, cropSettings)
        if (effectiveMode == CropMode.FIT || effectiveMode == CropMode.BLUR_BG) {
            val resolved = if (effectiveMode == CropMode.BLUR_BG && !layoutPolicy.allowBlurBackground) {
                CropMode.FIT
            } else effectiveMode
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = resolved,
                track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f, activeMode = resolved, decisionReason = if (policyOverrideNotice != null) "policy_${resolved.name.lowercase()}" else "manual_${resolved.name.lowercase()}")),
                sceneSummaryTr = resolved.labelTr,
                metrics = CropQualityMetrics(
                    analysisTimeMs = System.currentTimeMillis() - startedMs,
                    blurFrameRatio = if (resolved == CropMode.BLUR_BG) 1f else 0f,
                    fallbackWarningTr = policyOverrideNotice
                ),
                fallbackWarningTr = policyOverrideNotice
            )
        }
        if (effectiveMode == CropMode.MANUAL || cropSettings.lockManualFraming) {
            onProgress(1f)
            return CropPlanResult(
                resolvedMode = CropMode.MANUAL,
                track = listOf(
                    CropKeyframe(
                        timeMs = 0L,
                        centerX = manualFocusX.coerceIn(0f, 1f),
                        centerY = manualFocusY.coerceIn(0f, 1f),
                        zoom = manualZoom.coerceIn(1f, 2.5f),
                        activeMode = CropMode.MANUAL,
                        decisionReason = "manual_locked"
                    )
                ),
                sceneSummaryTr = "Manuel kilitli odak (${(manualFocusX * 100).toInt()}%, ${(manualFocusY * 100).toInt()}%, ${String.format("%.1fx", manualZoom)})",
                metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs)
            )
        }

        // Fast-path without frame scan ONLY when no precomputed observations exist and source/target match closely
        if (precomputedObservations == null && effectiveMode == CropMode.SMART_AUTO && !useV41LegacyPlanner) {
            val dims = quickProbeDisplayDims(sourcePath)
            if (dims != null) {
                val (sw, sh) = dims
                val srcAspect = sw.toFloat() / sh.toFloat().coerceAtLeast(1f)
                val delta = abs(srcAspect - targetAspect) / max(srcAspect, targetAspect).coerceAtLeast(0.1f)
                if (delta <= 0.14f) {
                    onProgress(1f)
                    return CropPlanResult(
                        resolvedMode = CropMode.FIT,
                        track = listOf(CropKeyframe(0L, 0.5f, 0.5f, 1.0f, activeMode = CropMode.FIT, decisionReason = "matching_aspect_fit")),
                        sceneSummaryTr = "Kaynak oranıyla uyumlu (${sw}×${sh}) -> Gereksiz kırpma yok",
                        metrics = CropQualityMetrics(analysisTimeMs = System.currentTimeMillis() - startedMs, avgSharpAreaRatio = 1f, fallbackWarningTr = policyOverrideNotice),
                        fallbackWarningTr = policyOverrideNotice
                    )
                }
                if (srcAspect < 0.85f && targetAspect > 1.15f && layoutPolicy.allowBlurBackground) {
                    onProgress(1f)
                    val sharpArea = LayoutDirector.computeSharpAreaRatio(sw, sh, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
                    return CropPlanResult(
                        resolvedMode = CropMode.BLUR_BG,
                        track = listOf(
                            CropKeyframe(
                                timeMs = 0L,
                                centerX = 0.5f,
                                centerY = 0.5f,
                                zoom = 1.0f,
                                activeMode = CropMode.BLUR_BG,
                                decisionReason = "portrait_to_landscape_blur",
                                sharpAreaRatio = sharpArea
                            )
                        ),
                        sceneSummaryTr = "Dikey kaynak yatay orana aktarılıyor -> Keskin alan %${(sharpArea * 100).toInt()}",
                        metrics = CropQualityMetrics(
                            analysisTimeMs = System.currentTimeMillis() - startedMs,
                            blurFrameRatio = 1f,
                            avgSharpAreaRatio = sharpArea,
                            fallbackWarningTr = policyOverrideNotice
                        ),
                        fallbackWarningTr = policyOverrideNotice
                    )
                }
            }
        }

        val obsSet = precomputedObservations ?: extractClipObservations(
            sourcePath = sourcePath,
            startMs = startMs,
            endMs = endMs,
            enableFaceDetection = effectiveMode != CropMode.OBJECT_TRACK,
            sampleFps = sampleFps,
            audioRmsEnvelope = audioRmsEnvelope,
            audioWindowMs = audioWindowMs,
            precomputedSourceShotIndex = precomputedSourceShotIndex,
            onProgress = { onProgress(it * 0.90f) }
        )

        val rawPlan = if (useV41LegacyPlanner) {
            CropTrackMath.planPerSceneCrop(
                obsSet = obsSet,
                requestedMode = mode,
                targetAspect = targetAspect,
                contentType = contentType,
                cropSettings = cropSettings,
                manualFocusX = manualFocusX,
                manualFocusY = manualFocusY,
                manualZoom = manualZoom
            )
        } else {
            val rgbByPts = obsSet.sampledRgbFrames.associateBy { it.ptsUs }
            val outcome = LayoutDirector.planTimeline(
                obsSet = obsSet,
                shots = obsSet.shots,
                requestedMode = mode,
                targetAspect = targetAspect,
                contentType = contentType,
                cropSettings = cropSettings,
                manualFocusX = manualFocusX,
                manualFocusY = manualFocusY,
                manualZoom = manualZoom,
                rgbByPtsUs = rgbByPts
            )
            outcome.cropPlan.copy(timeline = outcome.timeline)
        }
        val (enforcedPlan, _) = com.ravnex.clip.director.LayoutPolicy.enforceOnPlan(rawPlan, layoutPolicy)
        onProgress(1f)
        return enforcedPlan
    }

    /** Convenience wrapper for callers/tests needing only the smoothed keyframe track. */
    suspend fun computeCropTrack(
        sourcePath: String,
        startMs: Long,
        endMs: Long,
        mode: CropMode,
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.45f,
        manualZoom: Float = 1.0f,
        sampleFps: Float = 3.0f,
        onProgress: (Float) -> Unit = {}
    ): List<CropKeyframe> = analyzeCropPlan(
        sourcePath, startMs, endMs, mode, manualFocusX, manualFocusY, manualZoom, sampleFps, onProgress = onProgress
    ).track

    private fun quickProbeDisplayDims(sourcePath: String): Pair<Int, Int>? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(sourcePath)
            val rw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val rh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (sarNum, sarDen) = probeSar(sourcePath)
            val geom = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
                codedW = rw,
                codedH = rh,
                rotationDegrees = rot,
                formatSarW = sarNum,
                formatSarH = sarDen,
                mp4FilePath = sourcePath
            )
            geom.displayW to geom.displayH
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    private fun probeSar(sourcePath: String): Pair<Int, Int> {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(sourcePath)
            for (i in 0 until ex.trackCount) {
                val fmt = ex.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    val codedW = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 1280
                    val codedH = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 720
                    val rot = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else 0
                    val sw = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fmt.containsKey(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH) ->
                            fmt.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH)
                        fmt.containsKey("sar-width") -> fmt.getInteger("sar-width")
                        else -> 1
                    }
                    val sh = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fmt.containsKey(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT) ->
                            fmt.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT)
                        fmt.containsKey("sar-height") -> fmt.getInteger("sar-height")
                        else -> 1
                    }
                    val dw = if (fmt.containsKey("display-width")) fmt.getInteger("display-width") else 0
                    val dh = if (fmt.containsKey("display-height")) fmt.getInteger("display-height") else 0
                    val geom = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
                        codedW = codedW,
                        codedH = codedH,
                        rotationDegrees = rot,
                        formatSarW = sw,
                        formatSarH = sh,
                        formatDisplayW = dw,
                        formatDisplayH = dh,
                        mp4FilePath = sourcePath
                    )
                    return geom.sarNum to geom.sarDen
                }
            }
            com.ravnex.clip.director.VideoDisplayGeometry.readMp4PaspSar(sourcePath) ?: (1 to 1)
        } catch (_: Throwable) {
            com.ravnex.clip.director.VideoDisplayGeometry.readMp4PaspSar(sourcePath) ?: (1 to 1)
        } finally {
            runCatching { ex.release() }
        }
    }

    private fun sampleAudioRms(envelope: FloatArray?, windowMs: Int, absMs: Long): Float {
        if (envelope == null || envelope.isEmpty() || windowMs <= 0) return 0.50f
        val idx = (absMs / windowMs).toInt().coerceIn(0, envelope.lastIndex)
        val lo = (idx - 1).coerceAtLeast(0)
        val hi = (idx + 1).coerceAtMost(envelope.lastIndex)
        var best = 0f
        for (i in lo..hi) if (envelope[i] > best) best = envelope[i]
        return best
    }

    /**
     * Frame-accurate sampler using `OPTION_CLOSEST` (so multi-second GOPs NEVER misalign scene cuts or freeze
     * lip/motion observations!), falling back to `OPTION_CLOSEST_SYNC` only if a decoder returns null.
     */
    private fun extractAccurateScaledFrame(retriever: MediaMetadataRetriever, timeUs: Long, maxEdge: Int): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, maxEdge, maxEdge)
                    ?: retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxEdge, maxEdge)
                    ?: retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, maxEdge, maxEdge)
            } else {
                val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return null
                val maxSide = max(raw.width, raw.height)
                if (maxSide <= maxEdge) raw else {
                    val scale = maxEdge.toFloat() / maxSide
                    val nw = (raw.width * scale).toInt().coerceAtLeast(16)
                    val nh = (raw.height * scale).toInt().coerceAtLeast(16)
                    Bitmap.createScaledBitmap(raw, nw, nh, true).also { if (it !== raw) raw.recycle() }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun detectAllFaces(detector: FaceDetector, bmp: Bitmap): List<DetectedFaceSample> {
        return try {
            val faces = detector.process(InputImage.fromBitmap(bmp, 0)).await()
            if (faces.isEmpty()) return emptyList()
            val w = bmp.width.toFloat().coerceAtLeast(1f)
            val h = bmp.height.toFloat().coerceAtLeast(1f)

            faces.mapNotNull { face ->
                val box = face.boundingBox
                val normW = box.width() / w
                val normH = box.height() / h
                if (normW < 0.032f || normH < 0.036f) return@mapNotNull null

                val upperLip = face.getContour(FaceContour.UPPER_LIP_BOTTOM)?.points
                val lowerLip = face.getContour(FaceContour.LOWER_LIP_TOP)?.points
                val lipApertureNorm = if (!upperLip.isNullOrEmpty() && !lowerLip.isNullOrEmpty()) {
                    val uAvgY = upperLip.map { it.y }.average().toFloat()
                    val lAvgY = lowerLip.map { it.y }.average().toFloat()
                    (abs(lAvgY - uAvgY) / box.height().toFloat().coerceAtLeast(1f)).coerceIn(0f, 0.5f)
                } else 0f

                val cx = (box.exactCenterX() / w).coerceIn(0f, 1f)
                val cy = (box.exactCenterY() / h).coerceIn(0f, 1f)
                // High-res face-relative 12x8 mouth+jaw patch & 12x4 forehead baseline for EVERY face
                // (eliminates ML Kit's 1-face-only contour restriction in 2+ person scenes!)
                val mouthPatch = extractLumaPatch(
                    bmp = bmp,
                    x0Norm = cx - normW * 0.30f,
                    y0Norm = cy + normH * 0.12f,
                    x1Norm = cx + normW * 0.30f,
                    y1Norm = cy + normH * 0.48f,
                    pw = 12,
                    ph = 8
                )
                val browPatch = extractLumaPatch(
                    bmp = bmp,
                    x0Norm = cx - normW * 0.28f,
                    y0Norm = cy - normH * 0.36f,
                    x1Norm = cx + normW * 0.28f,
                    y1Norm = cy - normH * 0.12f,
                    pw = 12,
                    ph = 4
                )
                val smilingProb = face.smilingProbability ?: -1f
                val leftEyeOpen = face.leftEyeOpenProbability ?: -1f
                val rightEyeOpen = face.rightEyeOpenProbability ?: -1f

                DetectedFaceSample(
                    normX = cx,
                    normY = cy,
                    normW = normW.coerceIn(0f, 1f),
                    normH = normH.coerceIn(0f, 1f),
                    headYawDeg = face.headEulerAngleY,
                    lipApertureNorm = lipApertureNorm,
                    trackingId = face.trackingId,
                    headRollDeg = face.headEulerAngleZ,
                    mouthLumaPatch = mouthPatch,
                    browLumaPatch = browPatch,
                    smilingProb = smilingProb,
                    leftEyeOpenProb = leftEyeOpen,
                    rightEyeOpenProb = rightEyeOpen,
                    headPitchDeg = face.headEulerAngleX
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit face detect failed: ${e.message}")
            emptyList()
        }
    }

    private fun extractLumaPatch(
        bmp: Bitmap,
        x0Norm: Float,
        y0Norm: Float,
        x1Norm: Float,
        y1Norm: Float,
        pw: Int,
        ph: Int
    ): ByteArray {
        val sw = bmp.width
        val sh = bmp.height
        val out = ByteArray(pw * ph)
        if (sw < 4 || sh < 4) return out
        val fx0 = (x0Norm * sw).coerceIn(0f, (sw - 1).toFloat())
        val fx1 = (x1Norm * sw).coerceIn(fx0 + 1f, sw.toFloat())
        val fy0 = (y0Norm * sh).coerceIn(0f, (sh - 1).toFloat())
        val fy1 = (y1Norm * sh).coerceIn(fy0 + 1f, sh.toFloat())
        val stepX = (fx1 - fx0) / pw
        val stepY = (fy1 - fy0) / ph
        var idx = 0
        for (y in 0 until ph) {
            val py = (fy0 + (y + 0.5f) * stepY).toInt().coerceIn(0, sh - 1)
            for (x in 0 until pw) {
                val px = (fx0 + (x + 0.5f) * stepX).toInt().coerceIn(0, sw - 1)
                val c = bmp.getPixel(px, py)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[idx++] = (((r * 77 + g * 150 + b * 29) shr 8).coerceIn(0, 255)).toByte()
            }
        }
        return out
    }

    private fun downsampleRgb(bmp: Bitmap, gw: Int, gh: Int): ByteArray {
        val out = ByteArray(gw * gh * 3)
        val sw = bmp.width
        val sh = bmp.height
        val stepX = sw.toFloat() / gw
        val stepY = sh.toFloat() / gh
        var idx = 0
        for (y in 0 until gh) {
            val py = (y * stepY).toInt().coerceIn(0, sh - 1)
            for (x in 0 until gw) {
                val px = (x * stepX).toInt().coerceIn(0, sw - 1)
                val c = bmp.getPixel(px, py)
                out[idx++] = ((c shr 16) and 0xFF).toByte()
                out[idx++] = ((c shr 8) and 0xFF).toByte()
                out[idx++] = (c and 0xFF).toByte()
            }
        }
        return out
    }

    fun close() {
        // Per-clip & per-cut FaceDetector instances are closed in extractClipObservations.
    }
}

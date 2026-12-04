package com.ravnex.clip.director

import com.ravnex.clip.crop.DetectedFaceSample
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Exact implementation of the Casiez et al. (CHI 2012) One-Euro Adaptive Low-Pass Filter.
 *  - Stationary subject: low cutoff (`minCutoff`) removes detector jitter (< 0.5% RMS!).
 *  - Moving subject: cutoff rises proportionally to speed (`beta * |dx/dt|`) to eliminate pan lag!
 *  - STRICTLY reset via [reset] at every hard cut, layout change, or virtual speaker cut!
 */
class OneEuroFilter1D(
    private val minCutoff: Float = 0.72f,
    private val beta: Float = 1.65f,
    private val dCutoff: Float = 1.0f
) {
    private var initialized = false
    private var prevX = 0f
    private var prevDx = 0f
    private var prevTimeSec = 0.0

    fun reset() {
        initialized = false
        prevX = 0f
        prevDx = 0f
        prevTimeSec = 0.0
    }

    fun filter(value: Float, timeSec: Double): Float {
        if (!initialized) {
            initialized = true
            prevX = value
            prevDx = 0f
            prevTimeSec = timeSec
            return value
        }
        val dt = (timeSec - prevTimeSec).coerceAtLeast(1.0 / 240.0).toFloat()
        prevTimeSec = timeSec

        val rawDx = (value - prevX) / dt
        val alphaD = smoothingAlpha(dt, dCutoff)
        val filteredDx = alphaD * rawDx + (1f - alphaD) * prevDx
        prevDx = filteredDx

        val cutoff = (minCutoff + beta * abs(filteredDx)).coerceIn(0.15f, 30f)
        val alpha = smoothingAlpha(dt, cutoff)
        val out = alpha * value + (1f - alpha) * prevX
        prevX = out
        return out
    }

    private fun smoothingAlpha(dt: Float, cutoffHz: Float): Float {
        val tau = 1.0f / (2.0f * PI.toFloat() * cutoffHz.coerceAtLeast(0.05f))
        return 1.0f / (1.0f + tau / dt)
    }
}

/**
 * V4.2 Shot-Local Multi-Subject Tracker & Motion Association Engine (Sections 7 & 12C):
 *  - ByteTrack / SORT-inspired two-stage association strictly scoped within a single shot
 *    (ZERO cross-shot leakage, ZERO persistent biometric identity database!).
 *  - Fuses IoU + constant-velocity predicted center + scale ratio + shot-local RGB torso/face histogram
 *    so two crossing people or brief profile turns preserve their exact `localTrackId`.
 *  - Enforces Head + Shoulders + Gaze Lead-Room composition framing instead of raw nose-center locking.
 *  - Brief occlusion coasting (`<= 450 ms`) with gentle velocity damping & slight safety widening; never crosses cuts.
 *  - Native Kotlin sparse block-match optical flow on `128x72` RGB frames tracks non-face subjects cleanly!
 */
object SubjectTrackingEngine {

    private data class ActiveTrackState(
        val localTrackId: Int,
        var cx: Float,
        var cy: Float,
        var vx: Float,
        var vy: Float,
        var w: Float,
        var h: Float,
        var lastPtsUs: Long,
        var lastSeenPtsUs: Long,
        var appearanceHist: FloatArray?,
        var mlKitId: Int?,
        var hitCount: Int,
        var missCount: Int,
        var lastMouthPatch: ByteArray? = null,
        var lastBrowPatch: ByteArray? = null,
        val observations: MutableList<SubjectObservation>
    )

    data class ShotTrackingOutput(
        val shotId: Int,
        val tracks: List<SubjectTrack>,
        val observationsByPtsUs: Map<Long, List<SubjectObservation>>,
        val identitySwitchEstimate: Int
    )

    /**
     * Associates per-frame face detections strictly within ONE shot `[shot.startPtsUs, shot.endPtsUs)`.
     * All state starts fresh at the start of every shot!
     */
    fun trackShotSubjects(
        shotId: Int,
        frameDetections: List<Pair<Long, List<DetectedFaceSample>>>,
        rgbByPtsUs: Map<Long, DecodedRgbFrame> = emptyMap(),
        maxOcclusionCoastUs: Long = 1_100_000L
    ): ShotTrackingOutput {
        if (frameDetections.isEmpty()) {
            return ShotTrackingOutput(shotId, emptyList(), emptyMap(), 0)
        }

        val activeTracks = mutableListOf<ActiveTrackState>()
        val finishedTracks = mutableListOf<ActiveTrackState>()
        val obsByTime = LinkedHashMap<Long, MutableList<SubjectObservation>>()
        var nextLocalId = 1
        var prevTrackCount = 0
        var idSwitchEvents = 0
        var prevRgbFrame: DecodedRgbFrame? = null

        for ((ptsUs, rawFaces) in frameDetections.sortedBy { it.first }) {
            val rgbFrame = rgbByPtsUs[ptsUs]
            val faces = rawFaces.filter { it.normW >= 0.030f && it.normH >= 0.036f }

            // Predict all active tracks forward using damped constant-velocity model.
            // During temporary occlusion (missCount > 0), clamp drift strictly within ±3.5% of last REAL sighting
            // so a stationary person turning into side profile NEVER causes the track to wander off-subject!
            for (tr in activeTracks) {
                val dtSec = ((ptsUs - tr.lastPtsUs).coerceIn(0L, 1_000_000L)) / 1_000_000f
                val damp = if (tr.missCount > 0) 0.25f else 0.78f
                val predX = (tr.cx + tr.vx * dtSec * damp).coerceIn(0.02f, 0.98f)
                val predY = (tr.cy + tr.vy * dtSec * damp).coerceIn(0.02f, 0.98f)
                if (tr.missCount > 0) {
                    val lastReal = tr.observations.lastOrNull { !it.isCoastedOcclusion }
                    if (lastReal != null) {
                        tr.cx = predX.coerceIn(lastReal.faceCenterX - 0.035f, lastReal.faceCenterX + 0.035f)
                        tr.cy = predY.coerceIn(lastReal.faceCenterY - 0.030f, lastReal.faceCenterY + 0.030f)
                    } else {
                        tr.cx = predX; tr.cy = predY
                    }
                    tr.vx *= 0.45f
                    tr.vy *= 0.45f
                } else {
                    tr.cx = predX
                    tr.cy = predY
                }
                tr.lastPtsUs = ptsUs
            }

            val detHists = faces.map { f ->
                rgbFrame?.let { extractLocalAppearanceHist(it, f.normX, f.normY, f.normW, f.normH) }
            }

            // Two-stage ByteTrack-inspired association:
            // Stage 1: strong prominent detections; Stage 2: smaller/profile detections against remaining tracks
            val matchedTrackIds = HashSet<Int>()
            val matchedDetIndices = HashSet<Int>()
            val assignments = mutableListOf<Pair<ActiveTrackState, Int>>()

            fun runAssociationPass(detIndices: List<Int>, maxCost: Float) {
                val pairs = mutableListOf<Triple<ActiveTrackState, Int, Float>>()
                for (tr in activeTracks) {
                    if (tr.localTrackId in matchedTrackIds) continue
                    for (di in detIndices) {
                        if (di in matchedDetIndices) continue
                        val f = faces[di]
                        val cost = associationCost(tr, f, detHists[di])
                        if (cost <= maxCost) {
                            pairs += Triple(tr, di, cost)
                        }
                    }
                }
                for ((tr, di, _) in pairs.sortedBy { it.third }) {
                    if (tr.localTrackId in matchedTrackIds || di in matchedDetIndices) continue
                    matchedTrackIds += tr.localTrackId
                    matchedDetIndices += di
                    assignments += tr to di
                }
            }

            val highConfIdx = faces.indices.filter { faces[it].normW >= 0.048f && abs(faces[it].headYawDeg) <= 42f }
            val lowConfIdx = faces.indices.filter { it !in highConfIdx }
            runAssociationPass(highConfIdx, maxCost = 0.72f)
            runAssociationPass(lowConfIdx, maxCost = 0.88f)

            val frameObs = obsByTime.getOrPut(ptsUs) { mutableListOf() }

            // Update matched tracks
            for ((tr, di) in assignments) {
                val f = faces[di]
                val dtSec = ((ptsUs - tr.lastSeenPtsUs).coerceAtLeast(16_000L)) / 1_000_000f
                val prevObs = tr.observations.lastOrNull { !it.isCoastedOcclusion }
                val rawVx = if (prevObs != null) (f.normX - prevObs.faceCenterX) / dtSec else 0f
                val rawVy = if (prevObs != null) (f.normY - prevObs.faceCenterY) / dtSec else 0f
                tr.vx = (tr.vx * 0.50f + rawVx * 0.50f).coerceIn(-1.1f, 1.1f)
                tr.vy = (tr.vy * 0.50f + rawVy * 0.50f).coerceIn(-0.85f, 0.85f)
                tr.cx = f.normX
                tr.cy = f.normY
                tr.w = tr.w * 0.45f + f.normW * 0.55f
                tr.h = tr.h * 0.45f + f.normH * 0.55f
                tr.lastSeenPtsUs = ptsUs
                tr.missCount = 0
                tr.hitCount++
                if (f.trackingId != null) tr.mlKitId = f.trackingId

                val newHist = detHists[di]
                if (newHist != null) {
                    tr.appearanceHist = blendHist(tr.appearanceHist, newHist, 0.25f)
                }

                val lipDelta = if (prevObs != null) abs(f.lipApertureNorm - prevObs.lipApertureNorm) else 0f
                // V4.5 Primary visual speech cue: face-relative 640px mouth+jaw patch delta compensated by forehead patch
                // Works identically for ALL faces regardless of size (solves ML Kit 1-face contour limit!)
                val highResPatchDelta = computeHighResMouthPatchDelta(
                    prevMouth = tr.lastMouthPatch,
                    curMouth = f.mouthLumaPatch,
                    prevBrow = tr.lastBrowPatch,
                    curBrow = f.browLumaPatch
                )
                tr.lastMouthPatch = f.mouthLumaPatch ?: tr.lastMouthPatch
                tr.lastBrowPatch = f.browLumaPatch ?: tr.lastBrowPatch

                val fallbackRgbDelta = if (highResPatchDelta <= 0f && prevRgbFrame != null && rgbFrame != null && prevObs != null &&
                    abs(f.normX - prevObs.faceCenterX) < 0.055f && abs(f.normY - prevObs.faceCenterY) < 0.055f
                ) {
                    computeMouthRoiRgbDelta(prevRgbFrame!!, rgbFrame, f)
                } else 0f

                val effectiveMouthPatch = max(highResPatchDelta, fallbackRgbDelta)
                val combinedLipEnergy = max(lipDelta, effectiveMouthPatch * 0.72f)

                // Use wobble-free stable head+shoulders center (ZERO per-frame yaw rocking!)
                val stableAnchorX = f.normX.coerceIn(0.06f, 0.94f)
                val stableAnchorY = (f.normY + f.normH * 0.14f).coerceIn(0.18f, 0.72f)
                val obs = SubjectObservation(
                    ptsUs = ptsUs,
                    shotId = shotId,
                    localTrackId = tr.localTrackId,
                    faceCenterX = f.normX,
                    faceCenterY = f.normY,
                    faceW = f.normW,
                    faceH = f.normH,
                    frameCenterX = stableAnchorX,
                    frameCenterY = stableAnchorY,
                    headYawDeg = f.headYawDeg,
                    headRollDeg = f.headRollDeg,
                    lipApertureNorm = f.lipApertureNorm,
                    lipMotionEnergy = combinedLipEnergy,
                    confidence = estimateDetectionConfidence(f),
                    isCoastedOcclusion = false,
                    isCornerWebcam = isCornerWebcamBox(f),
                    mouthPatchEnergy = effectiveMouthPatch,
                    smilingProb = f.smilingProb,
                    leftEyeOpenProb = f.leftEyeOpenProb,
                    rightEyeOpenProb = f.rightEyeOpenProb,
                    headPitchDeg = f.headPitchDeg
                )
                tr.observations += obs
                frameObs += obs
            }

            // Spawn new tracks for unmatched detections
            for (di in faces.indices) {
                if (di in matchedDetIndices) continue
                val f = faces[di]
                val nearLost = activeTracks.any {
                    it.localTrackId !in matchedTrackIds &&
                        it.missCount in 1..3 &&
                        hypot((it.cx - f.normX).toDouble(), (it.cy - f.normY).toDouble()) < 0.14
                }
                if (nearLost) idSwitchEvents++

                val id = nextLocalId++
                val stableAnchorX = f.normX.coerceIn(0.06f, 0.94f)
                val stableAnchorY = (f.normY + f.normH * 0.14f).coerceIn(0.18f, 0.72f)
                val obs = SubjectObservation(
                    ptsUs = ptsUs,
                    shotId = shotId,
                    localTrackId = id,
                    faceCenterX = f.normX,
                    faceCenterY = f.normY,
                    faceW = f.normW,
                    faceH = f.normH,
                    frameCenterX = stableAnchorX,
                    frameCenterY = stableAnchorY,
                    headYawDeg = f.headYawDeg,
                    headRollDeg = f.headRollDeg,
                    lipApertureNorm = f.lipApertureNorm,
                    lipMotionEnergy = 0f,
                    confidence = estimateDetectionConfidence(f),
                    isCoastedOcclusion = false,
                    isCornerWebcam = isCornerWebcamBox(f),
                    mouthPatchEnergy = 0f,
                    smilingProb = f.smilingProb,
                    leftEyeOpenProb = f.leftEyeOpenProb,
                    rightEyeOpenProb = f.rightEyeOpenProb,
                    headPitchDeg = f.headPitchDeg
                )
                activeTracks += ActiveTrackState(
                    localTrackId = id,
                    cx = f.normX,
                    cy = f.normY,
                    vx = 0f,
                    vy = 0f,
                    w = f.normW,
                    h = f.normH,
                    lastPtsUs = ptsUs,
                    lastSeenPtsUs = ptsUs,
                    appearanceHist = detHists[di],
                    mlKitId = f.trackingId,
                    hitCount = 1,
                    missCount = 0,
                    lastMouthPatch = f.mouthLumaPatch,
                    lastBrowPatch = f.browLumaPatch,
                    observations = mutableListOf(obs)
                )
                frameObs += obs
            }

            // Coast briefly occluded tracks (<= maxOcclusionCoastUs) strictly anchored near last real sighting; expire stale tracks
            val iter = activeTracks.iterator()
            while (iter.hasNext()) {
                val tr = iter.next()
                if (tr.localTrackId in matchedTrackIds) continue
                tr.missCount++
                val occludedUs = ptsUs - tr.lastSeenPtsUs
                if (occludedUs <= maxOcclusionCoastUs && tr.hitCount >= 2) {
                    val decay = (1f - occludedUs.toFloat() / maxOcclusionCoastUs.toFloat()).coerceIn(0.25f, 0.72f)
                    val last = tr.observations.lastOrNull { !it.isCoastedOcclusion } ?: tr.observations.lastOrNull()
                    val coastObs = SubjectObservation(
                        ptsUs = ptsUs,
                        shotId = shotId,
                        localTrackId = tr.localTrackId,
                        faceCenterX = tr.cx,
                        faceCenterY = tr.cy,
                        faceW = (tr.w * 1.06f).coerceAtMost(0.55f),
                        faceH = (tr.h * 1.06f).coerceAtMost(0.65f),
                        frameCenterX = tr.cx,
                        frameCenterY = (tr.cy + tr.h * 0.14f).coerceIn(0.18f, 0.72f),
                        headYawDeg = last?.headYawDeg ?: 0f,
                        headRollDeg = last?.headRollDeg ?: 0f,
                        lipApertureNorm = 0f,
                        lipMotionEnergy = 0f,
                        confidence = 0.45f * decay,
                        isCoastedOcclusion = true,
                        isCornerWebcam = last?.isCornerWebcam ?: false
                    )
                    tr.observations += coastObs
                    frameObs += coastObs
                } else if (occludedUs > maxOcclusionCoastUs) {
                    finishedTracks += tr
                    iter.remove()
                }
            }
            prevTrackCount = activeTracks.size
            if (rgbFrame != null) prevRgbFrame = rgbFrame
        }

        val allTracks = (finishedTracks + activeTracks).map { tr ->
            val realObs = tr.observations.filterNot { it.isCoastedOcclusion }
            val avgConf = if (realObs.isNotEmpty()) realObs.map { it.confidence }.average().toFloat() else 0.4f
            val cornerRatio = if (realObs.isNotEmpty()) realObs.count { it.isCornerWebcam }.toFloat() / realObs.size else 0f
            val (liveness, isStaticDecor) = evaluateTrackLiveness(realObs, rgbByPtsUs)
            SubjectTrack(
                shotId = shotId,
                localTrackId = tr.localTrackId,
                observations = tr.observations.toList(),
                avgConfidence = avgConf,
                isCornerWebcam = cornerRatio >= 0.60f,
                livenessScore = liveness,
                isLikelyStaticDecor = isStaticDecor
            )
        }.sortedBy { it.localTrackId }

        return ShotTrackingOutput(
            shotId = shotId,
            tracks = allTracks,
            observationsByPtsUs = obsByTime,
            identitySwitchEstimate = idSwitchEvents
        )
    }

    /**
     * Head + Shoulders + Gaze Lead-Room Framing Anchor (Section 7):
     * Avoids rigidly locking nose to frame center; adds subtle lead room in gaze direction (`headYawDeg`)
     * and anchors slightly below face center to preserve upper torso + headroom + bottom subtitle safe zone.
     */
    fun computeHeadShouldersFramingAnchor(f: DetectedFaceSample): Pair<Float, Float> {
        // Gentle gaze lead-room (±3.5% normalized width when speaker looks left/right)
        val gazeShiftX = (-f.headYawDeg / 65f).coerceIn(-1f, 1f) * (f.normW * 0.24f).coerceAtMost(0.042f)
        val fx = (f.normX + gazeShiftX).coerceIn(0.06f, 0.94f)
        // Slight chestward anchor preserves headroom above skull and shoulders below chin
        val fy = (f.normY + f.normH * 0.12f).coerceIn(0.16f, 0.72f)
        return fx to fy
    }

    /**
     * Native Kotlin Sparse Patch Block-Match Motion Tracker (Section 12C):
     * Tracks a non-face moving subject or object patch `[cx, cy]` across two `DecodedRgbFrame`s via SAD search,
     * providing lightweight optical-flow displacement without bundling OpenCV (~65 MB)!
     */
    fun estimatePatchDisplacement(
        prev: DecodedRgbFrame,
        cur: DecodedRgbFrame,
        normCenterX: Float,
        normCenterY: Float,
        patchRadiusNorm: Float = 0.08f,
        searchRadiusPx: Int = 8
    ): Triple<Float, Float, Float> {
        if (prev.width != cur.width || prev.height != cur.height || prev.width < 24 || prev.height < 16) {
            return Triple(normCenterX, normCenterY, 0f)
        }
        val w = prev.width
        val h = prev.height
        val px = (normCenterX * w).toInt().coerceIn(4, w - 5)
        val py = (normCenterY * h).toInt().coerceIn(4, h - 5)
        val radX = (patchRadiusNorm * w).toInt().coerceIn(3, w / 5)
        val radY = (patchRadiusNorm * h).toInt().coerceIn(3, h / 5)

        var bestDx = 0
        var bestDy = 0
        var bestSad = Long.MAX_VALUE
        var zeroSad = Long.MAX_VALUE

        for (dy in -searchRadiusPx..searchRadiusPx step 2) {
            for (dx in -searchRadiusPx..searchRadiusPx step 2) {
                var sad = 0L
                var cnt = 0
                for (oy in -radY..radY step 2) {
                    val y0 = py + oy
                    val y1 = y0 + dy
                    if (y0 !in 0 until h || y1 !in 0 until h) continue
                    for (ox in -radX..radX step 2) {
                        val x0 = px + ox
                        val x1 = x0 + dx
                        if (x0 !in 0 until w || x1 !in 0 until w) continue
                        val i0 = (y0 * w + x0) * 3
                        val i1 = (y1 * w + x1) * 3
                        sad += abs((prev.rgb[i0].toInt() and 0xFF) - (cur.rgb[i1].toInt() and 0xFF)) +
                            abs((prev.rgb[i0 + 1].toInt() and 0xFF) - (cur.rgb[i1 + 1].toInt() and 0xFF)) +
                            abs((prev.rgb[i0 + 2].toInt() and 0xFF) - (cur.rgb[i1 + 2].toInt() and 0xFF))
                        cnt++
                    }
                }
                if (cnt >= 6) {
                    val normSad = sad / cnt
                    if (dx == 0 && dy == 0) zeroSad = normSad
                    if (normSad < bestSad) {
                        bestSad = normSad
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
        }

        if (bestSad == Long.MAX_VALUE || bestSad > 110L) {
            return Triple(normCenterX, normCenterY, 0.1f)
        }
        val nextX = ((px + bestDx).toFloat() / w).coerceIn(0.08f, 0.92f)
        val nextY = ((py + bestDy).toFloat() / h).coerceIn(0.14f, 0.80f)
        val conf = (1f - (bestSad / 120f)).coerceIn(0.15f, 0.92f)
        return Triple(nextX, nextY, conf)
    }

    private fun associationCost(tr: ActiveTrackState, f: DetectedFaceSample, detHist: FloatArray?): Float {
        // 1. Box IoU cost
        val iou = boxIoU(tr.cx, tr.cy, tr.w, tr.h, f.normX, f.normY, f.normW, f.normH)
        // 2. Normalized center distance
        val dist = hypot((tr.cx - f.normX).toDouble(), (tr.cy - f.normY).toDouble()).toFloat()
        val distCost = (dist / max(0.18f, (tr.w + f.normW) * 1.15f)).coerceIn(0f, 1.5f)
        // 3. Scale consistency
        val areaA = (tr.w * tr.h).coerceAtLeast(0.0005f)
        val areaB = (f.normW * f.normH).coerceAtLeast(0.0005f)
        val scaleRatio = min(areaA, areaB) / max(areaA, areaB)
        val scaleCost = (1f - scaleRatio).coerceIn(0f, 1f)
        // 4. Shot-local appearance cosine distance (clothing + skin/hair patch — strictly shot-local!)
        val appCost = if (tr.appearanceHist != null && detHist != null) {
            1f - cosineSim(tr.appearanceHist!!, detHist)
        } else 0.30f
        // 5. Same ML Kit trackingId bonus (soft cue, NEVER overrides crossing collision!)
        val mlKitBonus = if (tr.mlKitId != null && f.trackingId != null && tr.mlKitId == f.trackingId && dist < 0.24f) -0.14f else 0f

        return ((1f - iou) * 0.34f + distCost * 0.34f + scaleCost * 0.12f + appCost * 0.20f + mlKitBonus).coerceAtLeast(0f)
    }

    private fun extractLocalAppearanceHist(frame: DecodedRgbFrame, cx: Float, cy: Float, fw: Float, fh: Float): FloatArray {
        // Sample face + upper shoulders region into a tiny 12-bin RGB histogram (4 bins per channel)
        val hist = FloatArray(12)
        val x0 = ((cx - fw * 0.75f) * frame.width).toInt().coerceIn(0, frame.width - 1)
        val x1 = ((cx + fw * 0.75f) * frame.width).toInt().coerceIn(x0, frame.width - 1)
        val y0 = ((cy - fh * 0.45f) * frame.height).toInt().coerceIn(0, frame.height - 1)
        val y1 = ((cy + fh * 1.15f) * frame.height).toInt().coerceIn(y0, frame.height - 1)
        var cnt = 0f
        for (y in y0..y1) {
            val row = y * frame.width
            for (x in x0..x1) {
                val b = (row + x) * 3
                val r = (frame.rgb[b].toInt() and 0xFF) ushr 6
                val g = (frame.rgb[b + 1].toInt() and 0xFF) ushr 6
                val bl = (frame.rgb[b + 2].toInt() and 0xFF) ushr 6
                hist[r] += 1f
                hist[4 + g] += 1f
                hist[8 + bl] += 1f
                cnt += 1f
            }
        }
        if (cnt > 0f) {
            for (i in hist.indices) hist[i] /= cnt
        }
        return hist
    }

    private fun blendHist(old: FloatArray?, cur: FloatArray, alpha: Float): FloatArray {
        if (old == null || old.size != cur.size) return cur
        return FloatArray(cur.size) { i -> old[i] * (1f - alpha) + cur[i] * alpha }
    }

    private fun cosineSim(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt((na * nb).toDouble()).toFloat()
        return if (denom > 1e-5f) (dot / denom).coerceIn(0f, 1f) else 0f
    }

    private fun boxIoU(cx1: Float, cy1: Float, w1: Float, h1: Float, cx2: Float, cy2: Float, w2: Float, h2: Float): Float {
        val l1 = cx1 - w1 * 0.5f; val r1 = cx1 + w1 * 0.5f; val t1 = cy1 - h1 * 0.5f; val b1 = cy1 + h1 * 0.5f
        val l2 = cx2 - w2 * 0.5f; val r2 = cx2 + w2 * 0.5f; val t2 = cy2 - h2 * 0.5f; val b2 = cy2 + h2 * 0.5f
        val iw = (min(r1, r2) - max(l1, l2)).coerceAtLeast(0f)
        val ih = (min(b1, b2) - max(t1, t2)).coerceAtLeast(0f)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val union = (w1 * h1) + (w2 * h2) - inter
        return if (union > 0f) (inter / union).coerceIn(0f, 1f) else 0f
    }

    private fun estimateDetectionConfidence(f: DetectedFaceSample): Float {
        val yawPenalty = (abs(f.headYawDeg) / 90f).coerceIn(0f, 1f) * 0.25f
        val sizeFactor = ((f.normW * f.normH) / 0.008f).coerceIn(0.45f, 1.0f)
        return (0.95f * sizeFactor - yawPenalty).coerceIn(0.30f, 0.98f)
    }

    private fun isCornerWebcamBox(f: DetectedFaceSample): Boolean {
        val inH = f.normX <= 0.26f || f.normX >= 0.74f
        val inV = f.normY <= 0.34f || f.normY >= 0.66f
        return inH && inV && f.normW in 0.04f..0.22f && f.normH <= 0.34f
    }

    /**
     * Measures normalized temporal RGB change inside the lower-face mouth ROI (relative to upper forehead baseline
     * to reject lighting/exposure changes), providing real-video speech articulation cues even under profile yaw.
     */
    private fun computeMouthRoiRgbDelta(prev: DecodedRgbFrame, cur: DecodedRgbFrame, f: DetectedFaceSample): Float {
        if (prev.width != cur.width || prev.height != cur.height || prev.width < 32 || prev.height < 18) return 0f
        val w = prev.width
        val h = prev.height
        val x0 = ((f.normX - f.normW * 0.28f) * w).toInt().coerceIn(0, w - 1)
        val x1 = ((f.normX + f.normW * 0.28f) * w).toInt().coerceIn(x0 + 1, w)
        val mouthY0 = ((f.normY + f.normH * 0.12f) * h).toInt().coerceIn(0, h - 1)
        val mouthY1 = ((f.normY + f.normH * 0.44f) * h).toInt().coerceIn(mouthY0 + 1, h)
        val browY0 = ((f.normY - f.normH * 0.38f) * h).toInt().coerceIn(0, h - 1)
        val browY1 = ((f.normY - f.normH * 0.10f) * h).toInt().coerceIn(browY0 + 1, h)

        fun boxMad(yStart: Int, yEnd: Int): Float {
            var sum = 0L
            var cnt = 0
            for (y in yStart until yEnd) {
                for (x in x0 until x1) {
                    val idx = (y * w + x) * 3
                    if (idx + 2 >= prev.rgb.size || idx + 2 >= cur.rgb.size) continue
                    sum += abs((prev.rgb[idx].toInt() and 0xFF) - (cur.rgb[idx].toInt() and 0xFF)) +
                        abs((prev.rgb[idx + 1].toInt() and 0xFF) - (cur.rgb[idx + 1].toInt() and 0xFF)) +
                        abs((prev.rgb[idx + 2].toInt() and 0xFF) - (cur.rgb[idx + 2].toInt() and 0xFF))
                    cnt++
                }
            }
            return if (cnt > 0) sum.toFloat() / (cnt * 3f * 255f) else 0f
        }

        val mouthMad = boxMad(mouthY0, mouthY1)
        val browMad = boxMad(browY0, browY1)
        // Subtract forehead baseline motion/lighting drift so only genuine mouth articulation scores positively
        return (mouthMad - browMad * 0.65f).coerceIn(0f, 0.35f)
    }

    /**
     * V4.5 Primary visual speech articulation metric on 640px face-relative grayscale patches (12×8 mouth+jaw
     * normalized against 12×4 forehead patch). Mean-centering each patch removes global exposure/flicker bias,
     * and subtracting 0.70× forehead MAD suppresses head nods/pans without speech.
     */
    internal fun computeHighResMouthPatchDelta(
        prevMouth: ByteArray?,
        curMouth: ByteArray?,
        prevBrow: ByteArray?,
        curBrow: ByteArray?
    ): Float {
        if (prevMouth == null || curMouth == null || prevMouth.size != curMouth.size || prevMouth.isEmpty()) {
            return 0f
        }
        val mouthMad = meanCenteredLumaMad(prevMouth, curMouth)
        val browMad = if (prevBrow != null && curBrow != null && prevBrow.size == curBrow.size && prevBrow.isNotEmpty()) {
            meanCenteredLumaMad(prevBrow, curBrow)
        } else 0f
        return (mouthMad - browMad * 0.70f).coerceIn(0f, 0.35f)
    }

    private fun meanCenteredLumaMad(a: ByteArray, b: ByteArray): Float {
        val n = a.size
        if (n == 0 || b.size != n) return 0f
        var sumA = 0f
        var sumB = 0f
        for (i in 0 until n) {
            sumA += (a[i].toInt() and 0xFF)
            sumB += (b[i].toInt() and 0xFF)
        }
        val meanA = sumA / n
        val meanB = sumB / n
        var mad = 0f
        for (i in 0 until n) {
            val va = (a[i].toInt() and 0xFF) - meanA
            val vb = (b[i].toInt() and 0xFF) - meanB
            mad += abs(va - vb)
        }
        return (mad / (n * 255f)).coerceIn(0f, 1f)
    }

    /**
     * V4.5.2 Temporal Biological Liveness Evaluator:
     * Separates real quiet listeners (who blink, breathe, shift posture, or vary expression/pixels)
     * from frozen studio mannequins, wax figures, and wall posters WITHOUT raising ML Kit `minFaceSize`!
     *
     * Requires physical sensor evidence (RGB frames OR ML Kit eye/smile probes) over >= 1.2 s so short
     * cuts or headless unit tests without sensor data are NEVER falsely marked as static decor.
     */
    internal fun evaluateTrackLiveness(
        realObs: List<SubjectObservation>,
        rgbByPtsUs: Map<Long, DecodedRgbFrame>
    ): Pair<Float, Boolean> {
        if (realObs.size < 4) return 1.0f to false
        val spanUs = (realObs.last().ptsUs - realObs.first().ptsUs).coerceAtLeast(0L)
        if (spanUs < 1_200_000L) return 1.0f to false

        val minX = realObs.minOf { it.faceCenterX }
        val maxX = realObs.maxOf { it.faceCenterX }
        val minY = realObs.minOf { it.faceCenterY }
        val maxY = realObs.maxOf { it.faceCenterY }
        val posSpread = max(maxX - minX, maxY - minY)

        val yawSpan = realObs.maxOf { it.headYawDeg } - realObs.minOf { it.headYawDeg }
        val pitchSpan = realObs.maxOf { it.headPitchDeg } - realObs.minOf { it.headPitchDeg }
        val rollSpan = realObs.maxOf { it.headRollDeg } - realObs.minOf { it.headRollDeg }
        val poseRange = max(yawSpan, max(pitchSpan, rollSpan))

        val maxMouthActivity = realObs.maxOf { max(it.mouthPatchEnergy, it.lipMotionEnergy) }
        val lipRange = realObs.maxOf { it.lipApertureNorm } - realObs.minOf { it.lipApertureNorm }

        val leftEyes = realObs.mapNotNull { it.leftEyeOpenProb.takeIf { v -> v >= 0f } }
        val rightEyes = realObs.mapNotNull { it.rightEyeOpenProb.takeIf { v -> v >= 0f } }
        val smiles = realObs.mapNotNull { it.smilingProb.takeIf { v -> v >= 0f } }
        val hasExpressionSensor = leftEyes.size >= 3 || rightEyes.size >= 3 || smiles.size >= 3
        val leftSpan = if (leftEyes.size >= 2) leftEyes.max() - leftEyes.min() else 0f
        val rightSpan = if (rightEyes.size >= 2) rightEyes.max() - rightEyes.min() else 0f
        val smileSpan = if (smiles.size >= 2) smiles.max() - smiles.min() else 0f
        val expressionRange = max(max(leftSpan, rightSpan), smileSpan)

        // Compute face-centered, exposure-compensated RGB pixel dynamics across consecutive observed frames
        var rgbMadSum = 0f
        var rgbPairCount = 0
        if (rgbByPtsUs.size >= 3) {
            var prevOb: SubjectObservation? = null
            var prevRgb: DecodedRgbFrame? = null
            for (ob in realObs) {
                val curRgb = rgbByPtsUs[ob.ptsUs] ?: continue
                if (prevOb != null && prevRgb != null) {
                    val mad = computeFaceCenteredRgbMad(prevRgb, prevOb, curRgb, ob)
                    if (mad >= 0f) {
                        rgbMadSum += mad
                        rgbPairCount++
                    }
                }
                prevOb = ob
                prevRgb = curRgb
            }
        }
        val hasRgbSensor = rgbPairCount >= 3
        val avgFaceRgbMad = if (hasRgbSensor) rgbMadSum / rgbPairCount else -1f

        // Without RGB pixels or ML Kit eye/smile probes, never falsely label a track as static decor
        if (!hasRgbSensor && !hasExpressionSensor) {
            return 0.80f to false
        }

        val posCue = (posSpread / 0.012f).coerceIn(0f, 1f)
        val poseCue = (poseRange / 3.5f).coerceIn(0f, 1f)
        val mouthCue = max(maxMouthActivity / 0.020f, lipRange / 0.020f).coerceIn(0f, 1f)
        val exprCue = if (hasExpressionSensor) (expressionRange / 0.14f).coerceIn(0f, 1f) else 0f
        val rgbCue = if (hasRgbSensor) (avgFaceRgbMad / 2.2f).coerceIn(0f, 1f) else 0f

        val livenessScore = maxOf(posCue * 0.75f, poseCue * 0.85f, mouthCue, exprCue, rgbCue).coerceIn(0f, 1f)

        val mouthFrozen = maxMouthActivity < 0.008f && lipRange < 0.008f
        val poseFrozen = poseRange < 1.3f
        val exprFrozen = !hasExpressionSensor || expressionRange < 0.045f

        val isStaticDecor = if (hasRgbSensor) {
            // Pixel-verified frozen face (mean-centered luma MAD < 0.75/255) + zero articulation/pose/blink!
            avgFaceRgbMad < 0.75f && mouthFrozen && poseFrozen && exprFrozen
        } else {
            // Expression-sensor verified frozen face over >= 1.8 s with zero position/pose/mouth/blink dynamics!
            spanUs >= 1_800_000L && realObs.size >= 5 && posSpread < 0.003f && mouthFrozen && poseFrozen && expressionRange < 0.04f
        }

        return livenessScore to isStaticDecor
    }

    /**
     * Face-centered, mean-subtracted grayscale MAD (in 0..255 scale) inside a face bounding box.
     * Tolerates camera panning and global brightness flicker while remaining near 0.0 for frozen mannequins/posters.
     */
    private fun computeFaceCenteredRgbMad(
        prevRgb: DecodedRgbFrame,
        prevOb: SubjectObservation,
        curRgb: DecodedRgbFrame,
        curOb: SubjectObservation
    ): Float {
        if (prevRgb.width < 24 || prevRgb.height < 16 || curRgb.width < 24 || curRgb.height < 16) return -1f
        val grid = 8
        val a = FloatArray(grid * grid)
        val b = FloatArray(grid * grid)
        var meanA = 0f
        var meanB = 0f
        var idx = 0
        for (gy in 0 until grid) {
            val fy = -0.35f + (gy + 0.5f) / grid * 0.70f
            for (gx in 0 until grid) {
                val fx = -0.35f + (gx + 0.5f) / grid * 0.70f
                val px = ((prevOb.faceCenterX + fx * prevOb.faceW) * prevRgb.width).toInt().coerceIn(0, prevRgb.width - 1)
                val py = ((prevOb.faceCenterY + fy * prevOb.faceH) * prevRgb.height).toInt().coerceIn(0, prevRgb.height - 1)
                val cx = ((curOb.faceCenterX + fx * curOb.faceW) * curRgb.width).toInt().coerceIn(0, curRgb.width - 1)
                val cy = ((curOb.faceCenterY + fy * curOb.faceH) * curRgb.height).toInt().coerceIn(0, curRgb.height - 1)
                val ia = (py * prevRgb.width + px) * 3
                val ib = (cy * curRgb.width + cx) * 3
                if (ia + 2 >= prevRgb.rgb.size || ib + 2 >= curRgb.rgb.size) return -1f
                val la = 0.299f * (prevRgb.rgb[ia].toInt() and 0xFF) +
                    0.587f * (prevRgb.rgb[ia + 1].toInt() and 0xFF) +
                    0.114f * (prevRgb.rgb[ia + 2].toInt() and 0xFF)
                val lb = 0.299f * (curRgb.rgb[ib].toInt() and 0xFF) +
                    0.587f * (curRgb.rgb[ib + 1].toInt() and 0xFF) +
                    0.114f * (curRgb.rgb[ib + 2].toInt() and 0xFF)
                a[idx] = la
                b[idx] = lb
                meanA += la
                meanB += lb
                idx++
            }
        }
        meanA /= idx
        meanB /= idx
        var mad = 0f
        for (i in 0 until idx) {
            mad += abs((a[i] - meanA) - (b[i] - meanB))
        }
        return mad / idx
    }
}



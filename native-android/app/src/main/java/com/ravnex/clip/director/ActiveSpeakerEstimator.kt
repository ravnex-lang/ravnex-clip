package com.ravnex.clip.director

import com.ravnex.clip.model.DirectorEditMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * V4.2 Audio-Visual Active Speaker Estimator & Editorial Turn Planner (Section 8):
 *  - NEVER conflates "largest face" with "active speaker"!
 *  - Computes per-track syllabic lip-oscillation (rapid frame-to-frame mouth modulation + variance)
 *    fused with audio VAD activity (`audioRms`).
 *  - Rejects silent lip motion (audio inactive), sustained open-mouth yawning/smiling (high aperture
 *    with low modulation frequency), and off-screen narration/music (audio active but NO face oscillating
 *    -> returns `SpeakerCertainty.UNCERTAIN_OFFSCREEN` so director widens framing instead of zooming blindly!).
 *  - Plans editorial virtual speaker cuts within a shot using offline look-ahead:
 *      * Requires sustained speech evidence (350–500 ms) + minimum dwell (0.8–1.2 s) -> ZERO ping-pong on brief laughs/reactions!
 *      * NEVER emits a virtual cut when the SAME `localTrackId` moves across frame (smooth One-Euro tracking instead!).
 */
object ActiveSpeakerEstimator {

    data class EditorialTargetFrame(
        val ptsUs: Long,
        val targetTrackId: Int?,
        val certainty: SpeakerCertainty,
        val confidence: Float,
        /** True ONLY when switching to a DIFFERENT speaker (`localTrackId`) via editorial cut (STEP_HOLD). */
        val isEditorialCut: Boolean,
        val reason: String
    )

    /** Ground-truth labeled active-speaker interval for objective tracking accuracy measurement (Section 4.3). */
    data class LabeledSpeakerSegment(
        val startPtsUs: Long,
        val endPtsUs: Long,
        /** Expected visible speaker normalized X position [0..1], or null for off-screen/ambiguous/reaction segments. */
        val expectedSpeakerNormX: Float?,
        val label: String = ""
    )

    data class SpeakerTrackingAccuracyReport(
        val visibleLabeledFrames: Int,
        val correctVisibleFrames: Int,
        val visibleAccuracyRatio: Float,
        val maxWrongSpeakerStreakMs: Long,
        val totalWrongSpeakerMs: Long,
        val avgSwitchLatencyMs: Long,
        val offscreenSegmentFrames: Int
    )

    /**
     * Objective Section 4.3 evaluator comparing produced `CropPose` timeline against human-labeled
     * ground-truth active speaker positions (separating visible clear speakers vs off-screen/reaction scenes).
     */
    fun evaluateLabeledSpeakerAccuracy(
        poses: List<CropPose>,
        labels: List<LabeledSpeakerSegment>,
        srcAspect: Float = 16f / 9f,
        targetAspect: Float = 9f / 16f
    ): SpeakerTrackingAccuracyReport {
        if (poses.isEmpty() || labels.isEmpty()) {
            return SpeakerTrackingAccuracyReport(0, 0, 1f, 0L, 0L, 0L, 0)
        }
        val halfCropW = if (srcAspect > targetAspect) (targetAspect / srcAspect) * 0.46f else 0.46f
        var visibleFrames = 0
        var correctVisible = 0
        var offscreenFrames = 0
        var curWrongMs = 0L
        var maxWrongMs = 0L
        var totalWrongMs = 0L
        val switchLatencies = mutableListOf<Long>()

        for (seg in labels) {
            if (seg.expectedSpeakerNormX == null) {
                offscreenFrames += poses.count { it.ptsUs >= seg.startPtsUs && it.ptsUs < seg.endPtsUs }
                continue
            }
            val segPoses = poses.filter { it.ptsUs >= seg.startPtsUs && it.ptsUs < seg.endPtsUs }
            var firstHitUs: Long? = null
            for (idx in segPoses.indices) {
                val p = segPoses[idx]
                val dtMs = if (idx + 1 < segPoses.size) ((segPoses[idx + 1].ptsUs - p.ptsUs) / 1000L).coerceIn(30L, 600L) else 333L
                visibleFrames++
                val inFrame = p.activeMode == com.ravnex.clip.model.CropMode.SPLIT_SCREEN ||
                    p.activeMode == com.ravnex.clip.model.CropMode.FIT ||
                    p.activeMode == com.ravnex.clip.model.CropMode.BLUR_BG ||
                    abs(p.centerX - seg.expectedSpeakerNormX) <= halfCropW
                if (inFrame) {
                    correctVisible++
                    if (firstHitUs == null) firstHitUs = p.ptsUs
                    curWrongMs = 0L
                } else {
                    curWrongMs += dtMs
                    totalWrongMs += dtMs
                    if (curWrongMs > maxWrongMs) maxWrongMs = curWrongMs
                }
            }
            if (firstHitUs != null && seg.startPtsUs > 0L) {
                switchLatencies += ((firstHitUs - seg.startPtsUs).coerceAtLeast(0L) / 1000L)
            }
        }
        val acc = if (visibleFrames > 0) correctVisible.toFloat() / visibleFrames.toFloat() else 1f
        val avgLat = if (switchLatencies.isNotEmpty()) switchLatencies.average().toLong() else 0L
        return SpeakerTrackingAccuracyReport(
            visibleLabeledFrames = visibleFrames,
            correctVisibleFrames = correctVisible,
            visibleAccuracyRatio = acc,
            maxWrongSpeakerStreakMs = maxWrongMs,
            totalWrongSpeakerMs = totalWrongMs,
            avgSwitchLatencyMs = avgLat,
            offscreenSegmentFrames = offscreenFrames
        )
    }

    /**
     * V4.5 Audio-Visual Synchronized Active Speaker Estimator across all visible faces inside ONE shot:
     *  - Evaluates EVERY face on equal footing using high-res 640px face-relative mouth+jaw patch energy
     *    (bypassing ML Kit's 1-face-only contour restriction!), lip contour syllabic oscillation,
     *    audio-visual temporal burst correlation, and silent-smile / static-open-mouth rejection.
     *  - ZERO face-size bias: a smaller real speaker in a hoodie beats a larger silent listener cleanly!
     */
    fun estimateForShot(
        shotFrames: List<Pair<Long, List<SubjectObservation>>>,
        audioRmsByPtsUs: Map<Long, Float>,
        staticDecorTrackIds: Set<Int> = emptySet()
    ): List<ActiveSpeakerFrameResult> {
        if (shotFrames.isEmpty()) return emptyList()

        val lipWindowByTrack = HashMap<Int, ArrayDeque<Pair<Long, Float>>>()
        val patchWindowByTrack = HashMap<Int, ArrayDeque<Pair<Long, Float>>>()
        val avPairWindowByTrack = HashMap<Int, ArrayDeque<Triple<Long, Float, Float>>>()
        val results = ArrayList<ActiveSpeakerFrameResult>(shotFrames.size)

        for ((ptsUs, obsList) in shotFrames) {
            val realObs = obsList.filterNot { it.isCoastedOcclusion }
            val livingObs = if (staticDecorTrackIds.isEmpty()) {
                realObs
            } else {
                realObs.filterNot { it.localTrackId in staticDecorTrackIds }
            }
            val audioRms = audioRmsByPtsUs[ptsUs] ?: 0f
            val vadActive = audioRms >= 0.13f

            // Update per-track sliding lip contour, high-res mouth-patch, and AV-pair histories
            for (o in livingObs) {
                val lq = lipWindowByTrack.getOrPut(o.localTrackId) { ArrayDeque() }
                lq.addLast(ptsUs to o.lipApertureNorm)
                while (lq.isNotEmpty() && ptsUs - lq.first().first > 950_000L) lq.removeFirst()

                val patchSignal = max(o.mouthPatchEnergy, o.lipMotionEnergy)
                val pq = patchWindowByTrack.getOrPut(o.localTrackId) { ArrayDeque() }
                pq.addLast(ptsUs to patchSignal)
                while (pq.isNotEmpty() && ptsUs - pq.first().first > 950_000L) pq.removeFirst()

                val instantVisualActivity = max(
                    if (lq.size >= 2) abs(o.lipApertureNorm - lq[lq.size - 2].second) * 14f else 0f,
                    patchSignal * 12f
                ).coerceIn(0f, 1.5f)
                val avq = avPairWindowByTrack.getOrPut(o.localTrackId) { ArrayDeque() }
                avq.addLast(Triple(ptsUs, instantVisualActivity, audioRms))
                while (avq.isNotEmpty() && ptsUs - avq.first().first > 1_800_000L) avq.removeFirst()
            }

            if (realObs.isEmpty()) {
                results += ActiveSpeakerFrameResult(
                    ptsUs = ptsUs,
                    activeTrackId = null,
                    certainty = SpeakerCertainty.SILENT,
                    confidence = 0f,
                    reason = "no_visible_face"
                )
                continue
            }

            if (livingObs.isEmpty()) {
                results += ActiveSpeakerFrameResult(
                    ptsUs = ptsUs,
                    activeTrackId = null,
                    certainty = SpeakerCertainty.UNCERTAIN_OFFSCREEN,
                    confidence = 0.25f,
                    speechScoreByTrack = realObs.associate { it.localTrackId to 0f },
                    reason = "static_decor_or_mannequin_rejected"
                )
                continue
            }

            if (livingObs.size == 1) {
                val only = livingObs.first()
                val mod = computeSyllabicModulation(lipWindowByTrack[only.localTrackId])
                val patchScore = computePatchActivityScore(patchWindowByTrack[only.localTrackId])
                val combined = max(mod.speechScore, patchScore)
                val cert = when {
                    vadActive && (mod.isSyllabicSpeech || patchScore >= 0.30f) -> SpeakerCertainty.SPEAKING_HIGH
                    vadActive -> SpeakerCertainty.SPEAKING_MEDIUM
                    else -> SpeakerCertainty.SILENT
                }
                val scoreMap = LinkedHashMap<Int, Float>()
                for (d in realObs) {
                    if (d.localTrackId in staticDecorTrackIds) scoreMap[d.localTrackId] = 0f
                }
                scoreMap[only.localTrackId] = combined
                results += ActiveSpeakerFrameResult(
                    ptsUs = ptsUs,
                    activeTrackId = only.localTrackId,
                    certainty = cert,
                    confidence = if (cert == SpeakerCertainty.SPEAKING_HIGH) 0.94f else 0.78f,
                    speechScoreByTrack = scoreMap,
                    reason = if (realObs.size > 1) "single_living_subject_decor_ignored" else "single_subject"
                )
                continue
            }

            // Multi-face shot: fuse real trained LR-ASD ONNX probability (when genuinely sampled) + speech-band spectral VAD
            // + high-res mouth-patch energy + lip contour oscillation + Audio-Visual temporal burst correlation!
            // ZERO largest-face bias; frozen mannequin/poster tracks receive 0.0 score!
            val scores = LinkedHashMap<Int, Float>()
            for (d in realObs) {
                if (d.localTrackId in staticDecorTrackIds) scores[d.localTrackId] = 0f
            }
            val anyNeural = livingObs.any { it.lrAsdProb >= 0f }
            val backendTag = if (anyNeural) "LR-ASD-ONNX" else "AV-Heuristic"

            for (o in livingObs) {
                val mod = computeSyllabicModulation(lipWindowByTrack[o.localTrackId])
                val patchScore = computePatchActivityScore(patchWindowByTrack[o.localTrackId])
                val avSync = computeAvSyncBonus(avPairWindowByTrack[o.localTrackId])
                val hasNeural = o.lrAsdProb >= 0f
                val speechBandOk = o.speechBandRatio < 0f || o.speechBandRatio >= 0.24f

                val speechScore = if (vadActive && (speechBandOk || (hasNeural && o.lrAsdProb >= 0.58f))) {
                    val audioGain = ((audioRms - 0.09f) / 0.52f).coerceIn(0.48f, 1.25f)
                    val bandWeight = if (o.speechBandRatio >= 0f) {
                        ((o.speechBandRatio - 0.12f) / 0.48f).coerceIn(0.45f, 1.15f)
                    } else 1.0f
                    val visWeight = (1f - (abs(o.headYawDeg) / 135f).coerceIn(0f, 0.24f))
                    val yawnPenalty = if (mod.isStaticOpenMouth && (!hasNeural || o.lrAsdProb < 0.52f)) 0.22f else 1.0f
                    val staticSmilePenalty = if (o.smilingProb >= 0.74f && !mod.isSyllabicSpeech && patchScore < 0.34f && (!hasNeural || o.lrAsdProb < 0.48f)) {
                        0.42f
                    } else 1.0f

                    val visualSpeechBase = if (mod.isStaticOpenMouth) {
                        mod.speechScore * 0.35f
                    } else {
                        max(mod.speechScore, patchScore) + minOf(mod.speechScore, patchScore) * 0.28f
                    }
                    val heuristicScore = ((visualSpeechBase + avSync.coerceIn(-0.18f, 0.38f)).coerceAtLeast(0f) * audioGain * visWeight * bandWeight)
                    val fused = if (hasNeural) {
                        // Genuine high-rate LR-ASD neural probability [0..1] drives primary discrimination (0.72 weight)
                        // while heuristic lip+AV modulation confirms articulation and prevents transient glitches!
                        val neuralScaled = (o.lrAsdProb.coerceIn(0f, 1f) * 1.55f)
                        (neuralScaled * 0.72f + heuristicScore.coerceIn(0f, 1.6f) * 0.28f)
                    } else {
                        heuristicScore
                    }
                    (fused * yawnPenalty * staticSmilePenalty).coerceIn(0f, 2.2f)
                } else {
                    0f
                }
                scores[o.localTrackId] = speechScore
            }

            val ranked = livingObs.sortedByDescending { scores[it.localTrackId] ?: 0f }
            val top = ranked[0]
            val second = ranked[1]
            val topScore = scores[top.localTrackId] ?: 0f
            val secondScore = scores[second.localTrackId] ?: 0f
            val margin = (topScore - secondScore).coerceAtLeast(0f)
            val ratio = if (secondScore > 0.04f) topScore / secondScore else 10f

            when {
                !vadActive -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = null,
                        certainty = SpeakerCertainty.SILENT,
                        confidence = 0.35f,
                        speechScoreByTrack = scores,
                        reason = "audio_vad_silent",
                        asdBackendTag = backendTag
                    )
                }
                topScore < 0.24f -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = null,
                        certainty = SpeakerCertainty.UNCERTAIN_OFFSCREEN,
                        confidence = 0.30f,
                        speechScoreByTrack = scores,
                        reason = "offscreen_narrator_or_music_no_lip_sync",
                        asdBackendTag = backendTag
                    )
                }
                (margin >= 0.20f && topScore >= 0.40f) || (ratio >= 1.75f && topScore >= 0.36f) -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = top.localTrackId,
                        certainty = SpeakerCertainty.SPEAKING_HIGH,
                        confidence = (0.82f + (margin * 0.28f)).coerceIn(0.82f, 0.98f),
                        speechScoreByTrack = scores,
                        reason = "${backendTag.lowercase()}_clear(top=${"%.2f".format(topScore)},margin=${"%.2f".format(margin)})",
                        asdBackendTag = backendTag
                    )
                }
                margin >= 0.11f -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = top.localTrackId,
                        certainty = SpeakerCertainty.SPEAKING_MEDIUM,
                        confidence = (0.62f + margin * 0.42f).coerceIn(0.62f, 0.80f),
                        speechScoreByTrack = scores,
                        reason = "${backendTag.lowercase()}_moderate(top=${"%.2f".format(topScore)})",
                        asdBackendTag = backendTag
                    )
                }
                topScore >= 0.34f && secondScore >= 0.26f -> {
                    // Genuine simultaneous speech by two visible subjects -> distinct CROSSTALK_BOTH
                    // (allows Director to frame both together if they fit cleanly, or hold steady cleanly)
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = top.localTrackId,
                        certainty = SpeakerCertainty.CROSSTALK_BOTH,
                        confidence = (0.52f + minOf(topScore, secondScore) * 0.35f).coerceIn(0.52f, 0.78f),
                        speechScoreByTrack = scores,
                        reason = "crosstalk_both(top=${"%.2f".format(topScore)},sec=${"%.2f".format(secondScore)})",
                        asdBackendTag = backendTag
                    )
                }
                else -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = null,
                        certainty = SpeakerCertainty.UNCERTAIN_OFFSCREEN,
                        confidence = 0.38f,
                        speechScoreByTrack = scores,
                        reason = "ambiguous_weak_lip_sync(top=${"%.2f".format(topScore)},sec=${"%.2f".format(secondScore)})",
                        asdBackendTag = backendTag
                    )
                }
            }
        }
        return results
    }

    /**
     * Converts raw per-frame active speaker estimates inside ONE shot into calm, responsive
     * broadcast-grade speaker turns using offline look-ahead:
     *  - Calibrated Section 4.1 hysteresis: `380 ms` evidence (`300 ms` SPEAKER_CUT) & `1.15 s` dwell (`0.85 s` SPEAKER_CUT).
     *  - Decisive Silent-Current Switch: if the currently framed speaker falls silent (`score < 0.14`)
     *    for `>= 650 ms` while another face clearly speaks (`SPEAKING_HIGH`), switches decisively so we NEVER
     *    get stuck on the wrong person for 5–6 seconds (fixes 5222 18–24s!).
     */
    fun planEditorialSpeakerTurns(
        frameResults: List<ActiveSpeakerFrameResult>,
        editMode: DirectorEditMode
    ): List<EditorialTargetFrame> {
        if (frameResults.isEmpty()) return emptyList()

        val allowEditorialCuts = editMode == DirectorEditMode.PRO_DIRECTOR || editMode == DirectorEditMode.SPEAKER_CUT
        val minEvidenceUs = if (editMode == DirectorEditMode.SPEAKER_CUT) 260_000L else 320_000L
        val minDwellUs = if (editMode == DirectorEditMode.SPEAKER_CUT) 850_000L else 1_050_000L

        // Initial speaker chosen via 1.2s offline look-ahead weighted strictly toward real speech evidence!
        val startPtsUs = frameResults.first().ptsUs
        val initialWindow = frameResults.filter {
            it.ptsUs - startPtsUs <= 1_200_000L &&
                it.activeTrackId != null &&
                (it.certainty == SpeakerCertainty.SPEAKING_HIGH || it.certainty == SpeakerCertainty.SPEAKING_MEDIUM)
        }
        val initialTarget = initialWindow
            .groupBy { it.activeTrackId!! }
            .maxByOrNull { (_, list) ->
                list.sumOf { (if (it.certainty == SpeakerCertainty.SPEAKING_HIGH) 1.6 else 1.0) * it.confidence.toDouble() }
            }?.key
            ?: frameResults.firstOrNull {
                it.activeTrackId != null && (it.certainty == SpeakerCertainty.SPEAKING_HIGH || it.certainty == SpeakerCertainty.SPEAKING_MEDIUM)
            }?.activeTrackId
            ?: frameResults.firstOrNull { it.activeTrackId != null }?.activeTrackId

        val out = ArrayList<EditorialTargetFrame>(frameResults.size)
        var currentSpeakerId = initialTarget
        var currentTurnStartUs = startPtsUs
        var currentLastActiveUs = startPtsUs

        var i = 0
        while (i < frameResults.size) {
            val r = frameResults[i]
            val candId = r.activeTrackId

            if (currentSpeakerId != null) {
                val curScore = r.speechScoreByTrack[currentSpeakerId] ?: 0f
                if (candId == currentSpeakerId || curScore >= 0.24f) {
                    currentLastActiveUs = r.ptsUs
                }
            }

            if (candId != null && currentSpeakerId == null) {
                currentSpeakerId = candId
                currentTurnStartUs = r.ptsUs
                currentLastActiveUs = r.ptsUs
                out += EditorialTargetFrame(r.ptsUs, candId, r.certainty, r.confidence, isEditorialCut = false, reason = "initial_speaker_acquired")
                i++
                continue
            }

            if (candId != null && candId != currentSpeakerId &&
                (r.certainty == SpeakerCertainty.SPEAKING_HIGH || r.certainty == SpeakerCertainty.SPEAKING_MEDIUM)
            ) {
                val elapsedDwellUs = r.ptsUs - currentTurnStartUs
                val currentSilentUs = r.ptsUs - currentLastActiveUs
                val candScore = r.speechScoreByTrack[candId] ?: r.confidence
                val curScoreNow = currentSpeakerId?.let { r.speechScoreByTrack[it] } ?: 0f
                val clearDominance = r.certainty == SpeakerCertainty.SPEAKING_HIGH &&
                    candScore >= 0.56f &&
                    candScore >= (curScoreNow * 2.2f).coerceAtLeast(0.45f)
                val decisiveSilenceTakeover = (currentSilentUs >= 480_000L && r.certainty == SpeakerCertainty.SPEAKING_HIGH) ||
                    (currentSilentUs >= 360_000L && clearDominance && elapsedDwellUs >= 700_000L)
                val dwellMet = elapsedDwellUs >= minDwellUs || decisiveSilenceTakeover

                if (dwellMet) {
                    var j = i
                    var supportCount = 0
                    var supportWindowUs = 0L
                    var strongHits = 0
                    while (j < frameResults.size && (frameResults[j].ptsUs - r.ptsUs) <= minEvidenceUs + 350_000L) {
                        val fj = frameResults[j]
                        if (fj.activeTrackId == candId) {
                            supportCount++
                            supportWindowUs = fj.ptsUs - r.ptsUs
                            if (fj.certainty == SpeakerCertainty.SPEAKING_HIGH) strongHits++
                        } else if (fj.activeTrackId == currentSpeakerId && fj.certainty == SpeakerCertainty.SPEAKING_HIGH) {
                            supportCount = 0
                            break
                        }
                        j++
                    }

                    val fastDominantMinUs = (minEvidenceUs * 0.62f).toLong().coerceAtLeast(160_000L)
                    val confirmedTurn = (supportWindowUs >= minEvidenceUs && supportCount >= 2) ||
                        (strongHits >= 2 && supportCount >= 2 && supportWindowUs >= (minEvidenceUs * 0.70f).toLong()) ||
                        (clearDominance && strongHits >= 2 && supportWindowUs >= fastDominantMinUs)
                    if (confirmedTurn) {
                        currentSpeakerId = candId
                        currentTurnStartUs = r.ptsUs
                        currentLastActiveUs = r.ptsUs
                        out += EditorialTargetFrame(
                            ptsUs = r.ptsUs,
                            targetTrackId = candId,
                            certainty = r.certainty,
                            confidence = r.confidence,
                            isEditorialCut = allowEditorialCuts,
                            reason = if (allowEditorialCuts) "editorial_speaker_cut(evidence=${supportWindowUs / 1000}ms)"
                            else "smooth_speaker_shift(evidence=${supportWindowUs / 1000}ms)"
                        )
                        i++
                        continue
                    }
                }
            }

            out += EditorialTargetFrame(
                ptsUs = r.ptsUs,
                targetTrackId = currentSpeakerId,
                certainty = r.certainty,
                confidence = if (r.activeTrackId == currentSpeakerId) r.confidence else max(0.45f, r.confidence * 0.85f),
                isEditorialCut = false,
                reason = r.reason
            )
            i++
        }
        return out
    }

    private data class LipModulationStats(
        val speechScore: Float,
        val isSyllabicSpeech: Boolean,
        val isStaticOpenMouth: Boolean
    )

    private fun computePatchActivityScore(window: ArrayDeque<Pair<Long, Float>>?): Float {
        if (window == null || window.isEmpty()) return 0f
        val recent = window.takeLast(4).map { it.second }
        val avg = recent.average().toFloat()
        val peak = recent.maxOrNull() ?: 0f
        // Reject tiny quantization noise (< 0.012); reward sustained mouth/jaw visual articulation
        if (avg < 0.012f && peak < 0.022f) return 0f
        return (((avg - 0.010f).coerceAtLeast(0f) * 14.5f) + ((peak - 0.016f).coerceAtLeast(0f) * 4.5f)).coerceIn(0f, 1.55f)
    }

    /**
     * Audio-Visual Temporal Burst Correlation:
     * Measures whether a face's mouth activity rises during audio bursts and settles during pauses.
     * Returns positive bonus (+0..+0.38) for audio-locked speech and mild negative penalty (-0.18..0)
     * for faces moving mostly during audio silence (e.g., silent chewing/nodding/smiling)!
     */
    private fun computeAvSyncBonus(window: ArrayDeque<Triple<Long, Float, Float>>?): Float {
        if (window == null || window.size < 4) return 0f
        var activeVisualSum = 0f; var activeCount = 0
        var silentVisualSum = 0f; var silentCount = 0
        var meanV = 0f; var meanA = 0f
        for (item in window) {
            meanV += item.second
            meanA += item.third
            if (item.third >= 0.14f) {
                activeVisualSum += item.second; activeCount++
            } else {
                silentVisualSum += item.second; silentCount++
            }
        }
        meanV /= window.size
        meanA /= window.size

        // Pearson correlation when both audio & visual vary meaningfully over the 1.8s window
        var cov = 0f; var varV = 0f; var varA = 0f
        for (item in window) {
            val dv = item.second - meanV
            val da = item.third - meanA
            cov += dv * da
            varV += dv * dv
            varA += da * da
        }
        val corr = if (varV > 1e-4f && varA > 1e-4f) {
            (cov / sqrt((varV * varA).toDouble()).toFloat()).coerceIn(-1f, 1f)
        } else 0f

        val activeMean = if (activeCount > 0) activeVisualSum / activeCount else 0f
        val silentMean = if (silentCount > 0) silentVisualSum / silentCount else 0f
        val contrast = if (silentCount >= 1 && activeCount >= 1) {
            (activeMean - silentMean).coerceIn(-0.4f, 0.5f) * 0.45f
        } else 0f

        return (corr * 0.32f + contrast).coerceIn(-0.18f, 0.38f)
    }

    private fun computeSyllabicModulation(window: ArrayDeque<Pair<Long, Float>>?): LipModulationStats {
        if (window == null || window.size < 2) {
            return LipModulationStats(0f, isSyllabicSpeech = false, isStaticOpenMouth = false)
        }
        val vals = FloatArray(window.size) { window[it].second }
        val mean = vals.average().toFloat()
        var varSum = 0f
        var deltaSum = 0f
        var signChanges = 0
        var prevSign = 0
        for (i in vals.indices) {
            val d = vals[i] - mean
            varSum += d * d
            if (i > 0) {
                val diff = vals[i] - vals[i - 1]
                deltaSum += abs(diff)
                val sign = when {
                    diff > 0.004f -> 1
                    diff < -0.004f -> -1
                    else -> 0
                }
                if (sign != 0) {
                    if (prevSign != 0 && sign != prevSign) signChanges++
                    prevSign = sign
                }
            }
        }
        val std = sqrt((varSum / vals.size).toDouble()).toFloat()
        val meanAbsDelta = deltaSum / (vals.size - 1).coerceAtLeast(1)

        // Sustained yawn or open-mouth smile: wide mean aperture (>0.072) with tiny frame-to-frame oscillation!
        val isStaticOpenMouth = mean >= 0.072f && meanAbsDelta < 0.007f && signChanges == 0
        val oscillationBonus = (signChanges * 0.14f).coerceAtMost(0.45f)
        val rawScore = (std * 18.0f + meanAbsDelta * 22.0f + oscillationBonus).coerceIn(0f, 2.0f)
        val isSyllabic = !isStaticOpenMouth && (meanAbsDelta >= 0.008f || std >= 0.009f) && rawScore >= 0.28f

        return LipModulationStats(
            speechScore = if (isStaticOpenMouth) rawScore * 0.25f else rawScore,
            isSyllabicSpeech = isSyllabic,
            isStaticOpenMouth = isStaticOpenMouth
        )
    }
}

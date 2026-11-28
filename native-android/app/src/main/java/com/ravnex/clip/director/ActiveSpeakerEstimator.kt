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

    /**
     * Evaluates per-frame speaker activity across all visible tracked faces inside ONE shot.
     * Input `shotFrames` must be ordered by ascending `ptsUs` and strictly belong to a single shot.
     */
    fun estimateForShot(
        shotFrames: List<Pair<Long, List<SubjectObservation>>>,
        audioRmsByPtsUs: Map<Long, Float>
    ): List<ActiveSpeakerFrameResult> {
        if (shotFrames.isEmpty()) return emptyList()

        val lipWindowByTrack = HashMap<Int, ArrayDeque<Pair<Long, Float>>>()
        val rgbMotionWindowByTrack = HashMap<Int, ArrayDeque<Pair<Long, Float>>>()
        val results = ArrayList<ActiveSpeakerFrameResult>(shotFrames.size)

        for ((ptsUs, obsList) in shotFrames) {
            val realObs = obsList.filterNot { it.isCoastedOcclusion }
            val audioRms = audioRmsByPtsUs[ptsUs] ?: 0f
            val vadActive = audioRms >= 0.14f

            // Update per-track sliding lip + mouth-RGB motion history (~850 ms window)
            for (o in realObs) {
                val q = lipWindowByTrack.getOrPut(o.localTrackId) { ArrayDeque() }
                q.addLast(ptsUs to o.lipApertureNorm)
                while (q.isNotEmpty() && ptsUs - q.first().first > 850_000L) {
                    q.removeFirst()
                }
                val mq = rgbMotionWindowByTrack.getOrPut(o.localTrackId) { ArrayDeque() }
                mq.addLast(ptsUs to o.lipMotionEnergy)
                while (mq.isNotEmpty() && ptsUs - mq.first().first > 850_000L) {
                    mq.removeFirst()
                }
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

            if (realObs.size == 1) {
                val only = realObs.first()
                val mod = computeSyllabicModulation(lipWindowByTrack[only.localTrackId])
                val cert = when {
                    vadActive && mod.isSyllabicSpeech -> SpeakerCertainty.SPEAKING_HIGH
                    vadActive -> SpeakerCertainty.SPEAKING_MEDIUM
                    else -> SpeakerCertainty.SILENT
                }
                results += ActiveSpeakerFrameResult(
                    ptsUs = ptsUs,
                    activeTrackId = only.localTrackId,
                    certainty = cert,
                    confidence = if (cert == SpeakerCertainty.SPEAKING_HIGH) 0.94f else 0.78f,
                    speechScoreByTrack = mapOf(only.localTrackId to mod.speechScore),
                    reason = "single_subject"
                )
                continue
            }

            // Multi-face shot: fuse syllabic lip oscillation + mouth-ROI visual RGB delta (NOT raw face area!)
            val scores = LinkedHashMap<Int, Float>()
            val mods = LinkedHashMap<Int, LipModulationStats>()
            for (o in realObs) {
                val mod = computeSyllabicModulation(lipWindowByTrack[o.localTrackId])
                mods[o.localTrackId] = mod
                val avgMouthRgb = rgbMotionWindowByTrack[o.localTrackId]
                    ?.takeLast(4)?.map { it.second }?.average()?.toFloat() ?: 0f
                val speechScore = if (vadActive) {
                    val audioGain = ((audioRms - 0.10f) / 0.55f).coerceIn(0.45f, 1.25f)
                    val visWeight = (1f - (abs(o.headYawDeg) / 110f).coerceIn(0f, 0.35f))
                    val yawnPenalty = if (mod.isStaticOpenMouth) 0.25f else 1.0f
                    // Mouth RGB motion only helps when lip contour is not locked open in a static yawn
                    val visualMouthBoost = if (!mod.isStaticOpenMouth && avgMouthRgb >= 0.020f) {
                        ((avgMouthRgb - 0.015f) * 8.5f).coerceIn(0f, 0.55f)
                    } else 0f
                    ((mod.speechScore + visualMouthBoost) * audioGain * visWeight * yawnPenalty).coerceIn(0f, 2.0f)
                } else {
                    0f
                }
                scores[o.localTrackId] = speechScore
            }

            val ranked = realObs.sortedByDescending { scores[it.localTrackId] ?: 0f }
            val top = ranked[0]
            val second = ranked[1]
            val topScore = scores[top.localTrackId] ?: 0f
            val secondScore = scores[second.localTrackId] ?: 0f
            val margin = (topScore - secondScore).coerceAtLeast(0f)

            when {
                !vadActive -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = null,
                        certainty = SpeakerCertainty.SILENT,
                        confidence = 0.35f,
                        speechScoreByTrack = scores,
                        reason = "audio_vad_silent"
                    )
                }
                topScore < 0.28f -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = null,
                        certainty = SpeakerCertainty.UNCERTAIN_OFFSCREEN,
                        confidence = 0.30f,
                        speechScoreByTrack = scores,
                        reason = "offscreen_narrator_or_music_no_lip_sync"
                    )
                }
                margin >= 0.25f && topScore >= 0.45f -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = top.localTrackId,
                        certainty = SpeakerCertainty.SPEAKING_HIGH,
                        confidence = (0.78f + (margin * 0.32f)).coerceIn(0.78f, 0.96f),
                        speechScoreByTrack = scores,
                        reason = "av_lip_sync_clear(top=${"%.2f".format(topScore)},margin=${"%.2f".format(margin)})"
                    )
                }
                margin >= 0.14f -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = top.localTrackId,
                        certainty = SpeakerCertainty.SPEAKING_MEDIUM,
                        confidence = (0.58f + margin * 0.45f).coerceIn(0.58f, 0.78f),
                        speechScoreByTrack = scores,
                        reason = "av_lip_sync_moderate(top=${"%.2f".format(topScore)})"
                    )
                }
                else -> {
                    results += ActiveSpeakerFrameResult(
                        ptsUs = ptsUs,
                        activeTrackId = null,
                        certainty = SpeakerCertainty.UNCERTAIN_OFFSCREEN,
                        confidence = 0.40f,
                        speechScoreByTrack = scores,
                        reason = "crosstalk_tie(top=${"%.2f".format(topScore)},sec=${"%.2f".format(secondScore)})"
                    )
                }
            }
        }
        return results
    }

    /**
     * Converts raw per-frame active speaker estimates inside ONE shot into calm, broadcast-grade
     * speaker turns using offline look-ahead:
     *  - Minimum speech evidence (`0.60s` PRO_DIRECTOR / `0.45s` SPEAKER_CUT) prevents cutting on brief laughs/nods.
     *  - Minimum virtual shot dwell (`1.80s` PRO_DIRECTOR / `1.20s` SPEAKER_CUT) eliminates rapid ping-ponging!
     *  - Offline look-ahead places the editorial cut cleanly at the START of the confirmed new turn!
     */
    fun planEditorialSpeakerTurns(
        frameResults: List<ActiveSpeakerFrameResult>,
        editMode: DirectorEditMode
    ): List<EditorialTargetFrame> {
        if (frameResults.isEmpty()) return emptyList()

        val allowEditorialCuts = editMode == DirectorEditMode.PRO_DIRECTOR || editMode == DirectorEditMode.SPEAKER_CUT
        val minEvidenceUs = if (editMode == DirectorEditMode.SPEAKER_CUT) 450_000L else 600_000L
        val minDwellUs = if (editMode == DirectorEditMode.SPEAKER_CUT) 1_200_000L else 1_800_000L

        // Initial speaker chosen via offline look-ahead inside the first ~1.0s of this shot (more robust than 650ms!)
        val startPtsUs = frameResults.first().ptsUs
        val initialTarget = frameResults
            .filter { it.ptsUs - startPtsUs <= 1_000_000L && it.activeTrackId != null }
            .groupBy { it.activeTrackId!! }
            .maxByOrNull { (_, list) -> list.sumOf { it.confidence.toDouble() } }
            ?.key ?: frameResults.firstOrNull { it.activeTrackId != null }?.activeTrackId

        val out = ArrayList<EditorialTargetFrame>(frameResults.size)
        var currentSpeakerId = initialTarget
        var currentTurnStartUs = startPtsUs

        var i = 0
        while (i < frameResults.size) {
            val r = frameResults[i]
            val candId = r.activeTrackId

            if (candId != null && currentSpeakerId == null) {
                currentSpeakerId = candId
                currentTurnStartUs = r.ptsUs
                out += EditorialTargetFrame(r.ptsUs, candId, r.certainty, r.confidence, isEditorialCut = false, reason = "initial_speaker_acquired")
                i++
                continue
            }

            if (candId != null && candId != currentSpeakerId &&
                (r.certainty == SpeakerCertainty.SPEAKING_HIGH || r.certainty == SpeakerCertainty.SPEAKING_MEDIUM)
            ) {
                val dwellMet = (r.ptsUs - currentTurnStartUs) >= minDwellUs
                if (dwellMet) {
                    var j = i
                    var supportCount = 0
                    var supportWindowUs = 0L
                    var strongHits = 0
                    while (j < frameResults.size && (frameResults[j].ptsUs - r.ptsUs) <= minEvidenceUs + 300_000L) {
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

                    val confirmedTurn = (supportWindowUs >= minEvidenceUs && supportCount >= 3) ||
                        (strongHits >= 2 && supportCount >= 2 && supportWindowUs >= minEvidenceUs * 0.78f)
                    if (confirmedTurn) {
                        currentSpeakerId = candId
                        currentTurnStartUs = r.ptsUs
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

        // Sustained yawn or open-mouth smile: wide mean aperture (>0.075) with tiny frame-to-frame oscillation!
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

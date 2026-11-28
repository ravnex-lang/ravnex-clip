package com.ravnex.clip.director

import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.CropPlanResult
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.crop.SceneDecisionLog
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.DirectorEditMode
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TransitionType
import com.ravnex.clip.model.VideoContentType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * V4.2 Professional AI Layout Director (Sections 4, 6, 7, 8, 9):
 *  - Consumes format-independent `ClipObservationSet` + exact decoded `List<Shot>` (`[startPtsUs, endPtsUs)`).
 *  - Runs shot-local `SubjectTrackingEngine` + `ActiveSpeakerEstimator` (strictly reset at every shot boundary!).
 *  - Evaluates ALL candidate layouts per shot & target aspect via an explicit cost function:
 *      * Prefers crisp full-bleed single-frame (`FIT` / `FACE_TRACK` single / `FACE_TRACK` compact duo/group) FIRST.
 *      * Selects `SPLIT_SCREEN` ONLY when two distinct subjects are important, cannot fit cleanly in one crisp frame,
 *        AND pass all 5 strict safety gates (zero duplicate panels, zero face-slicing seam, zero empty panel).
 *      * Enforces user overrides honestly: `SplitPreference` (AUTO/DISABLED/TOP_BOTTOM/LEFT_RIGHT),
 *        `BlurPolicy` (AUTO/DISABLED), and `DirectorEditMode` (PRO_DIRECTOR/SMOOTH_FOLLOW/LOCKED_FRAME/SPEAKER_CUT).
 *      * Uses `BLUR_BG` ONLY as justified last resort with tight foreground box + logged sharp-area % & rejected alternatives.
 *  - Within-shot stabilization uses Casiez 2012 `OneEuroFilter1D` (<1% RMS jitter on stationary speakers)
 *    with STRICT `STEP_HOLD` + filter reset at every shot boundary, layout change, and editorial speaker cut!
 *  - Uses offline look-ahead inside the SAME new shot if the first post-cut frame has motion blur / face miss
 *    so OLD shot ROI NEVER leaks into the new shot!
 */
object LayoutDirector {

    data class DirectorPlanOutcome(
        val cropPlan: CropPlanResult,
        val timeline: CropTimeline
    )

    private enum class Regime { NONE, SOLO, DUO, GROUP }

    private data class LayoutOptionEval(
        val mode: CropMode,
        val stackedVertical: Boolean?,
        val useGroupSingleFrame: Boolean,
        val blurFgBox: NormalizedCropRect?,
        val sharpAreaRatio: Float,
        val cost: Float,
        val valid: Boolean,
        val reason: String,
        val rejectNote: String = ""
    )

    /**
     * Master V4.2 Director planner (100% pure Kotlin & JVM unit-testable, order-independent across aspect ratios!).
     */
    fun planTimeline(
        obsSet: ClipObservationSet,
        shots: List<Shot>,
        requestedMode: CropMode = CropMode.SMART_AUTO,
        targetAspect: Float = CropTrackMath.TARGET_ASPECT,
        contentType: VideoContentType = VideoContentType.AUTO,
        cropSettings: SmartCropSettings = SmartCropSettings(),
        manualFocusX: Float = 0.5f,
        manualFocusY: Float = 0.44f,
        manualZoom: Float = 1.0f,
        rgbByPtsUs: Map<Long, DecodedRgbFrame> = emptyMap()
    ): DirectorPlanOutcome {
        val clipDurUs = max(obsSet.durationMs * 1000L, shots.lastOrNull()?.endPtsUs ?: 1_000_000L)
        val sortedObs = obsSet.observations.sortedBy { it.ptsUs }
        val normalizedShots = if (shots.isNotEmpty()) shots else listOf(
            Shot(0, 0L, clipDurUs, TransitionType.START, 1f, 0f, "single_shot")
        )

        // Manual lock or explicit FIT/MANUAL bypasses auto-director cleanly
        if (cropSettings.lockManualFraming || requestedMode == CropMode.MANUAL) {
            val z = manualZoom.coerceIn(1.0f, cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f))
            val pose = CropPose(
                ptsUs = 0L, shotId = 0, layoutId = 0, activeMode = CropMode.MANUAL,
                centerX = manualFocusX.coerceIn(0f, 1f), centerY = manualFocusY.coerceIn(0f, 1f),
                zoom = z, interpolation = InterpolationMode.MANUAL, confidence = 1f,
                decisionReason = "manual_locked_framing", sharpAreaRatio = 1f
            )
            val seg = LayoutSegment(0, 0, 0L, clipDurUs, CropMode.MANUAL, reason = "Kullanıcı manuel kadraj kilidi")
            val tl = CropTimeline(0L, clipDurUs, targetAspect, normalizedShots, listOf(seg), listOf(pose), "Manuel kadraj kilidi")
            val track = tl.toCropKeyframes()
            val metrics = CropTrackMath.evaluateCropQuality(
                resolvedMode = CropMode.MANUAL, track = track,
                frameFaces = sortedObs.map { it.relMs to it.faces },
                srcDisplayW = obsSet.srcDisplayW, srcDisplayH = obsSet.srcDisplayH,
                speakerSwitches = 0, lowConfidenceFallbacks = 0, analysisTimeMs = obsSet.analysisTimeMs,
                targetAspect = targetAspect, sceneCount = normalizedShots.size, modeSwitchCount = 0
            ).copy(detectedShotCount = normalizedShots.size, directorSummaryTr = "Manuel kadraj kilidi")
            return DirectorPlanOutcome(
                CropPlanResult(CropMode.MANUAL, track, "Manuel kadraj kilidi", metrics),
                tl
            )
        }

        if (requestedMode == CropMode.FIT) {
            val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
            val pose = CropPose(
                ptsUs = 0L, shotId = 0, layoutId = 0, activeMode = CropMode.FIT,
                centerX = 0.5f, centerY = 0.5f, zoom = 1f, interpolation = InterpolationMode.STEP_HOLD,
                confidence = 1f, decisionReason = "explicit_fit", sharpAreaRatio = sharp
            )
            val seg = LayoutSegment(0, 0, 0L, clipDurUs, CropMode.FIT, sharpAreaRatio = sharp, reason = "Tam görüntü (kırpmasız)")
            val tl = CropTimeline(0L, clipDurUs, targetAspect, normalizedShots, listOf(seg), listOf(pose), "Tam görüntü")
            val track = tl.toCropKeyframes()
            val metrics = CropTrackMath.evaluateCropQuality(
                resolvedMode = CropMode.FIT, track = track,
                frameFaces = sortedObs.map { it.relMs to it.faces },
                srcDisplayW = obsSet.srcDisplayW, srcDisplayH = obsSet.srcDisplayH,
                speakerSwitches = 0, lowConfidenceFallbacks = 0, analysisTimeMs = obsSet.analysisTimeMs,
                targetAspect = targetAspect, sceneCount = normalizedShots.size, modeSwitchCount = 0
            ).copy(detectedShotCount = normalizedShots.size, avgSharpAreaRatio = sharp, directorSummaryTr = "Tam görüntü (FIT)")
            return DirectorPlanOutcome(CropPlanResult(CropMode.FIT, track, "Tam görüntü (FIT)", metrics), tl)
        }

        val allPoses = mutableListOf<CropPose>()
        val allSegments = mutableListOf<LayoutSegment>()
        val sceneLogs = mutableListOf<SceneDecisionLog>()
        var nextLayoutId = 0
        var totalIdentitySwitches = 0
        var totalSpeakerSwitches = 0
        var totalLowConfFallbacks = 0
        val warnings = mutableListOf<String>()

        val hardCutCount = normalizedShots.drop(1).count { it.transitionType == TransitionType.HARD_CUT }
        val dissolveCount = normalizedShots.drop(1).count {
            it.transitionType == TransitionType.DISSOLVE ||
                it.transitionType == TransitionType.FADE_IN ||
                it.transitionType == TransitionType.FADE_OUT
        }

        for (shot in normalizedShots) {
            val shotObs = sortedObs.filter { it.ptsUs >= shot.startPtsUs && it.ptsUs < shot.endPtsUs }
            if (shotObs.isEmpty()) {
                // Shot had no face sample points inside its range (e.g., ultra-short 0.2s cut!):
                // NEVER inherit previous shot ROI -> emit clean centered STEP_HOLD pose at shot.startPtsUs!
                val layoutId = nextLayoutId++
                val fallbackMode = if (requestedMode == CropMode.BLUR_BG && cropSettings.blurPolicy != BlurPolicy.DISABLED) {
                    CropMode.BLUR_BG
                } else CropMode.OBJECT_TRACK
                val sharp = if (fallbackMode == CropMode.BLUR_BG) {
                    computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
                } else 1f
                allSegments += LayoutSegment(
                    layoutId = layoutId, shotId = shot.shotId, startPtsUs = shot.startPtsUs, endPtsUs = shot.endPtsUs,
                    layout = fallbackMode, sharpAreaRatio = sharp, reason = "short_shot_safe_center"
                )
                allPoses += CropPose(
                    ptsUs = shot.startPtsUs, shotId = shot.shotId, layoutId = layoutId, activeMode = fallbackMode,
                    centerX = 0.5f, centerY = 0.44f, zoom = 1f, interpolation = InterpolationMode.STEP_HOLD,
                    confidence = 0.5f, decisionReason = "short_shot_safe_center", sharpAreaRatio = sharp
                )
                continue
            }

            // 1. Shot-local multi-subject tracking (STRICTLY fresh per shot!)
            val tracking = SubjectTrackingEngine.trackShotSubjects(
                shotId = shot.shotId,
                frameDetections = shotObs.map { it.ptsUs to it.faces },
                rgbByPtsUs = rgbByPtsUs
            )
            totalIdentitySwitches += tracking.identitySwitchEstimate

            // 2. Shot-local active speaker estimation + offline look-ahead editorial turn planning
            val audioMap = shotObs.associate { it.ptsUs to it.audioRms }
            val speakerFrames = ActiveSpeakerEstimator.estimateForShot(
                shotFrames = shotObs.map { it.ptsUs to tracking.observationsByPtsUs[it.ptsUs].orEmpty() },
                audioRmsByPtsUs = audioMap
            )
            val editorialTargets = ActiveSpeakerEstimator.planEditorialSpeakerTurns(
                frameResults = speakerFrames,
                editMode = cropSettings.editMode
            ).associateBy { it.ptsUs }

            // 3. Sub-segment this shot on sustained composition regime shifts (e.g., 2 speakers -> 1 exits!)
            // Ignores <= 350ms brief detector dropouts -> ZERO panel flicker!
            val subSpans = segmentShotByCompositionRegime(shotObs, shot)

            for ((spanIdx, spanObs) in subSpans.withIndex()) {
                val spanStartUs = if (spanIdx == 0) shot.startPtsUs else spanObs.first().ptsUs
                val spanEndUs = if (spanIdx == subSpans.lastIndex) shot.endPtsUs else subSpans[spanIdx + 1].first().ptsUs
                val layoutId = nextLayoutId++

                val chosenEval = chooseBestLayoutForSpan(
                    spanObs = spanObs,
                    obsSet = obsSet,
                    requestedMode = requestedMode,
                    targetAspect = targetAspect,
                    contentType = contentType,
                    cropSettings = cropSettings,
                    warnings = warnings
                )

                val seg = LayoutSegment(
                    layoutId = layoutId,
                    shotId = shot.shotId,
                    startPtsUs = spanStartUs,
                    endPtsUs = spanEndUs,
                    layout = chosenEval.mode,
                    splitStackedVertical = chosenEval.stackedVertical,
                    blurForegroundBox = chosenEval.blurFgBox,
                    sharpAreaRatio = chosenEval.sharpAreaRatio,
                    costScore = chosenEval.cost,
                    reason = chosenEval.reason,
                    rejectedAlternatives = if (chosenEval.rejectNote.isNotBlank()) chosenEval.rejectNote.split("; ") else emptyList(),
                    fallbackApplied = chosenEval.rejectNote.contains("fallback", ignoreCase = true)
                )
                allSegments += seg
                sceneLogs += SceneDecisionLog(
                    sceneId = shot.shotId,
                    startMs = spanStartUs / 1000L,
                    endMs = spanEndUs / 1000L,
                    mode = chosenEval.mode,
                    reason = chosenEval.reason,
                    avgConfidence = spanObs.map { if (it.faces.isNotEmpty()) 0.9f else 0.5f }.average().toFloat(),
                    avgFaceCount = spanObs.map { it.faces.size }.average().toFloat(),
                    splitStackedVertical = chosenEval.stackedVertical,
                    blurForegroundBox = chosenEval.blurFgBox,
                    fallbackApplied = seg.fallbackApplied
                )

                val (spanPoses, spSwitches, lowConf) = buildSpanPoses(
                    shot = shot,
                    layoutId = layoutId,
                    spanStartUs = spanStartUs,
                    spanObs = spanObs,
                    tracking = tracking,
                    editorialTargets = editorialTargets,
                    chosen = chosenEval,
                    obsSet = obsSet,
                    targetAspect = targetAspect,
                    cropSettings = cropSettings,
                    rgbByPtsUs = rgbByPtsUs
                )
                totalSpeakerSwitches += spSwitches
                totalLowConfFallbacks += lowConf
                allPoses += spanPoses
            }
        }

        val finalPoses = ensureMonotonicPoses(allPoses)
        val track = finalPoses.map { it.toCropKeyframe() }
        val dominantMode = resolveDominantMode(allSegments, requestedMode)
        val modeSwitches = allSegments.zipWithNext().count { (a, b) ->
            a.layout != b.layout || a.splitStackedVertical != b.splitStackedVertical
        }
        val avgSharpArea = if (allSegments.isNotEmpty()) {
            val totalDur = allSegments.sumOf { (it.endPtsUs - it.startPtsUs).coerceAtLeast(1L) }.toDouble()
            allSegments.sumOf { it.sharpAreaRatio.toDouble() * (it.endPtsUs - it.startPtsUs).coerceAtLeast(1L) }.toFloat() / totalDur.toFloat()
        } else 1f

        val jitterRms = computeStationaryJitterRms(finalPoses, sortedObs)
        val crossShotLeaks = auditCrossShotLeaks(finalPoses, normalizedShots)

        val summaryTr = buildString {
            append("${normalizedShots.size} çekim")
            if (hardCutCount > 0) append(" ($hardCutCount sert kesme")
            if (dissolveCount > 0) append(if (hardCutCount > 0) ", $dissolveCount yumuşak geçiş)" else " ($dissolveCount yumuşak geçiş)")
            else if (hardCutCount > 0) append(")")
            append(" · ${dominantMode.labelTr}")
            if (modeSwitches > 0) append(" · $modeSwitches düzen geçişi")
            if (avgSharpArea < 0.98f) append(" · Net alan %${(avgSharpArea * 100).toInt()}")
        }

        val baseMetrics = CropTrackMath.evaluateCropQuality(
            resolvedMode = dominantMode,
            track = track,
            frameFaces = sortedObs.map { it.relMs to it.faces },
            srcDisplayW = obsSet.srcDisplayW,
            srcDisplayH = obsSet.srcDisplayH,
            speakerSwitches = totalSpeakerSwitches,
            lowConfidenceFallbacks = totalLowConfFallbacks,
            analysisTimeMs = obsSet.analysisTimeMs,
            targetAspect = targetAspect,
            sceneCount = normalizedShots.size,
            modeSwitchCount = modeSwitches,
            fallbackWarningTr = warnings.distinct().joinToString(" ").ifBlank { null }
        )
        val metrics = baseMetrics.copy(
            detectedShotCount = normalizedShots.size,
            hardCutCount = hardCutCount,
            dissolveCount = dissolveCount,
            identitySwitchCount = totalIdentitySwitches,
            jitterRmsNorm = jitterRms,
            avgSharpAreaRatio = avgSharpArea,
            crossShotLeakCount = crossShotLeaks,
            directorSummaryTr = summaryTr
        )

        val timeline = CropTimeline(
            clipStartUs = 0L,
            clipEndUs = clipDurUs,
            targetAspect = targetAspect,
            shots = normalizedShots,
            layoutSegments = allSegments,
            poses = finalPoses,
            directorSummaryTr = summaryTr
        )
        val cropPlan = CropPlanResult(
            resolvedMode = dominantMode,
            track = track,
            sceneSummaryTr = summaryTr,
            metrics = metrics,
            sceneLogs = sceneLogs,
            fallbackWarningTr = metrics.fallbackWarningTr,
            timeline = timeline
        )
        return DirectorPlanOutcome(cropPlan, timeline)
    }

    /**
     * Sub-segments frames within a single continuous shot ONLY when subject count composition changes
     * sustainably (>= 380 ms & >= 2 frames) so brief 1-frame ML Kit dropouts NEVER cause panel flicker!
     */
    private fun segmentShotByCompositionRegime(shotObs: List<FrameObservation>, shot: Shot): List<List<FrameObservation>> {
        if (shotObs.size <= 3) return listOf(shotObs)
        val buckets = shotObs.map { classifyRegime(it.faces) }

        val segments = mutableListOf<List<FrameObservation>>()
        var segStart = 0
        var curRegime = buckets[0]
        var pendingRegime: Regime? = null
        var pendingStartIdx = -1

        for (i in 1 until shotObs.size) {
            val b = buckets[i]
            if (b == curRegime) {
                pendingRegime = null
                pendingStartIdx = -1
                continue
            }
            if (b != pendingRegime) {
                pendingRegime = b
                pendingStartIdx = i
            } else {
                val sustainedUs = shotObs[i].ptsUs - shotObs[pendingStartIdx].ptsUs
                val count = i - pendingStartIdx + 1
                // Require >= 2 frames AND >= 350ms sustained regime shift (0 flicker on 1-frame dropouts!)
                val meaningfulChange = (curRegime == Regime.DUO && b == Regime.SOLO) ||
                    (curRegime == Regime.SOLO && b == Regime.DUO) ||
                    (curRegime == Regime.GROUP && b != Regime.GROUP) ||
                    (curRegime != Regime.GROUP && b == Regime.GROUP)
                if (meaningfulChange && count >= 2 && sustainedUs >= 350_000L && pendingStartIdx > segStart) {
                    segments += shotObs.subList(segStart, pendingStartIdx)
                    segStart = pendingStartIdx
                    curRegime = b
                    pendingRegime = null
                    pendingStartIdx = -1
                }
            }
        }
        segments += shotObs.subList(segStart, shotObs.size)
        return segments
    }

    private fun classifyRegime(faces: List<DetectedFaceSample>): Regime {
        val prom = faces.filter { it.normW >= 0.042f && it.normH >= 0.050f }
        if (prom.isEmpty()) return Regime.NONE
        if (prom.size == 1) return Regime.SOLO
        val sorted = prom.sortedByDescending { it.normW * it.normH }
        val a0 = sorted[0].normW * sorted[0].normH
        val a1 = sorted[1].normW * sorted[1].normH
        if (a1 > 0f && a0 / a1 >= 2.6f && sorted[0].normW >= 0.11f) return Regime.SOLO
        return if (prom.size >= 3) Regime.GROUP else Regime.DUO
    }

    /**
     * Explicit cost-function evaluator per composition span & target aspect (Section 9):
     * Lower cost wins; invalid candidates (e.g. split failing 5 gates or blur disabled) are strictly eliminated!
     */
    private fun chooseBestLayoutForSpan(
        spanObs: List<FrameObservation>,
        obsSet: ClipObservationSet,
        requestedMode: CropMode,
        targetAspect: Float,
        contentType: VideoContentType,
        cropSettings: SmartCropSettings,
        warnings: MutableList<String>
    ): LayoutOptionEval {
        val srcAspect = obsSet.srcDisplayW.toFloat() / obsSet.srcDisplayH.toFloat().coerceAtLeast(1f)
        val aspectDelta = abs(srcAspect - targetAspect) / max(srcAspect, targetAspect).coerceAtLeast(0.1f)
        val blurAllowed = cropSettings.blurPolicy != BlurPolicy.DISABLED
        val splitPref = cropSettings.splitPreference
        val rejectedNotes = mutableListOf<String>()

        // Explicit user mode overrides (honored with safety validation!)
        if (requestedMode == CropMode.BLUR_BG) {
            if (!blurAllowed) {
                val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
                return LayoutOptionEval(CropMode.FIT, null, false, null, sharp, 1f, true, "Blur kapalı -> Tam görüntü (FIT)")
            }
            val fgBox = CropTrackMath.computeSmartBlurForegroundBox(spanObs, obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect)
            val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, fgBox, targetAspect)
            return LayoutOptionEval(CropMode.BLUR_BG, null, false, fgBox, sharp, 1f, true, "Kullanıcı seçimi: Akıllı Bulanık Arka Plan")
        }
        if (requestedMode == CropMode.OBJECT_TRACK) {
            return LayoutOptionEval(CropMode.OBJECT_TRACK, null, false, null, 1f, 1f, true, "Kullanıcı seçimi: Ana nesne & hareket takibi")
        }
        if (requestedMode == CropMode.FACE_TRACK) {
            return LayoutOptionEval(CropMode.FACE_TRACK, null, false, null, 1f, 1f, true, "Kullanıcı seçimi: Aktif konuşmacı takibi")
        }

        // Exact aspect match (e.g. 16:9->16:9 or 9:16->9:16): FIT always wins (zero crop loss!)
        if (aspectDelta <= 0.14f && requestedMode == CropMode.SMART_AUTO) {
            return LayoutOptionEval(CropMode.FIT, null, false, null, 1f, 0.05f, true, "Kaynak oranıyla uyumlu (${obsSet.srcDisplayW}×${obsSet.srcDisplayH}) -> Kırpmasız FIT")
        }

        // Portrait source -> Landscape output (e.g., 9:16 -> 16:9)
        if (srcAspect < 0.85f && targetAspect > 1.15f && requestedMode == CropMode.SMART_AUTO) {
            val fgBox = NormalizedCropRect(0f, 0f, 1f, 1f)
            val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, fgBox, targetAspect)
            return if (blurAllowed) {
                LayoutOptionEval(CropMode.BLUR_BG, null, false, fgBox, sharp, 0.20f, true, "Dikey kaynak -> Yatay çıkış (kişi kesmeden akıllı blur)", "single_crop_would_slice_head_or_body")
            } else {
                LayoutOptionEval(CropMode.FIT, null, false, null, sharp, 0.25f, true, "Dikey kaynak -> Yatay çıkış (Blur kapalı: FIT)")
            }
        }

        // Gather composition stats
        val total = spanObs.size.toFloat().coerceAtLeast(1f)
        var soloFrames = 0
        var duoFrames = 0
        var group3Frames = 0
        var faceFrames = 0
        var motionFrames = 0
        for (o in spanObs) {
            if (o.motionPos != null) motionFrames++
            if (o.faces.isNotEmpty()) faceFrames++
            when (classifyRegime(o.faces)) {
                Regime.SOLO -> soloFrames++
                Regime.DUO -> duoFrames++
                Regime.GROUP -> group3Frames++
                Regime.NONE -> Unit
            }
        }
        val faceRatio = faceFrames / total
        val soloRatio = soloFrames / total
        val duoRatio = duoFrames / total
        val groupRatio = group3Frames / total
        val motionRatio = motionFrames / total

        // Helper: validate split for this span respecting user SplitPreference
        fun evaluateSplit(forceStacked: Boolean?): LayoutOptionEval {
            if (splitPref == SplitPreference.DISABLED && requestedMode == CropMode.SMART_AUTO) {
                return LayoutOptionEval(CropMode.SPLIT_SCREEN, null, false, null, 0f, 99f, false, "", "split_disabled_by_user")
            }
            val effectiveStack = forceStacked ?: when (splitPref) {
                SplitPreference.TOP_BOTTOM -> true
                SplitPreference.LEFT_RIGHT -> false
                else -> null
            }
            val multiFrames = spanObs.filter { it.faces.size >= 2 }
            if (multiFrames.isEmpty()) {
                return LayoutOptionEval(CropMode.SPLIT_SCREEN, effectiveStack, false, null, 0f, 99f, false, "", "split_rejected:no_two_subjects")
            }
            var validCount = 0
            var stackedVotes = 0
            var lastReject = "split_validation_failed"
            for (o in multiFrames) {
                val topTwo = o.faces.sortedByDescending { it.normW * it.normH }.take(2)
                val sol = CropTrackMath.validateSplitScreenPanels(
                    faceA = topTwo[0], faceB = topTwo[1], allFaces = o.faces,
                    srcDisplayW = obsSet.srcDisplayW, srcDisplayH = obsSet.srcDisplayH,
                    targetAspect = targetAspect, faceSafeMargin = cropSettings.faceSafeMargin,
                    forceStacked = effectiveStack
                )
                if (sol.isValid) {
                    validCount++
                    if (sol.stackedVertical) stackedVotes++
                } else {
                    lastReject = sol.rejectReason
                }
            }
            val passRatio = validCount.toFloat() / multiFrames.size.toFloat()
            val stacked = stackedVotes >= (validCount - stackedVotes)
            return if (passRatio >= 0.62f) {
                val cost = if (contentType == VideoContentType.PODCAST_INTERVIEW) 0.22f else 0.34f
                LayoutOptionEval(
                    mode = CropMode.SPLIT_SCREEN,
                    stackedVertical = stacked,
                    useGroupSingleFrame = false,
                    blurFgBox = null,
                    sharpAreaRatio = 1f,
                    cost = cost,
                    valid = true,
                    reason = "2 ayrı konuşmacı 5-kapı doğrulamasından geçti -> Güvenli Bölünmüş Ekran (${if (stacked) "Üst-Alt" else "Sağ-Sol"})"
                )
            } else {
                LayoutOptionEval(CropMode.SPLIT_SCREEN, stacked, false, null, 0f, 99f, false, "", "split_rejected:$lastReject")
            }
        }

        // Explicit SPLIT_SCREEN request: try user orientation, fallback honestly if unsafe!
        if (requestedMode == CropMode.SPLIT_SCREEN) {
            val sp = evaluateSplit(null)
            if (sp.valid) return sp
            val warn = "Bölünmüş ekran güvenlik kontrolünden geçemedi (${sp.rejectNote.removePrefix("split_rejected:")}); yüz kesmeden güvenli tek kadraja geçildi."
            warnings += warn
            val (fitsGroup, _) = CropTrackMath.canFitGroupInSingleCrop(spanObs, obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect, cropSettings.faceSafeMargin)
            return if (fitsGroup || faceRatio >= 0.25f) {
                LayoutOptionEval(CropMode.FACE_TRACK, null, fitsGroup, null, 1f, 0.30f, true, warn, "manual_split_fallback")
            } else {
                LayoutOptionEval(CropMode.OBJECT_TRACK, null, false, null, 1f, 0.45f, true, warn, "manual_split_fallback")
            }
        }

        // Explicit GAMING_FACECAM request
        if (requestedMode == CropMode.GAMING_FACECAM) {
            return if (targetAspect >= 1.25f) {
                LayoutOptionEval(CropMode.FIT, null, false, null, 1f, 0.15f, true, "Geniş oranda oyun + HUD tam görünürlük")
            } else {
                LayoutOptionEval(CropMode.GAMING_FACECAM, null, false, null, 1f, 0.22f, true, "Oyun + köşe yüz kamerası")
            }
        }

        // SMART_AUTO Cost-Function Evaluation:
        val candidates = mutableListOf<LayoutOptionEval>()

        // 1. Strict Gaming Corner Webcam check (takes priority over solo FACE_TRACK so corner webcam never hides gameplay!)
        val isGamingCorner = CropTrackMath.isStrictGamingCornerWebcam(spanObs, motionRatio, contentType)
        if (isGamingCorner) {
            if (targetAspect >= 1.25f) {
                candidates += LayoutOptionEval(CropMode.FIT, null, false, null, 1f, 0.08f, true, "Oyun + HUD geniş oranda tam kare")
            } else {
                candidates += LayoutOptionEval(CropMode.GAMING_FACECAM, null, false, null, 1f, 0.08f, true, "Sabit köşe yüz kamerası + oyun akışı -> Oyun + Kamera")
            }
        }

        // 2. Solo close-up / single speaker -> ALWAYS full-bleed FACE_TRACK (ZERO blur, ZERO split!)
        if (!isGamingCorner && soloRatio >= 0.45f && groupRatio < 0.28f && duoRatio < 0.35f) {
            candidates += LayoutOptionEval(
                mode = CropMode.FACE_TRACK, stackedVertical = null, useGroupSingleFrame = false,
                blurFgBox = null, sharpAreaRatio = 1f, cost = 0.10f, valid = true,
                reason = "Tek konuşmacı yakın çekim -> Tam ekran keskin takip (sıfır blur)"
            )
        }

        // 3. Multi-person (duo or 3+ group): test Group-Fit-First BEFORE split or blur!
        if (duoRatio >= 0.30f || groupRatio >= 0.25f) {
            val (fitsInOne, _) = CropTrackMath.canFitGroupInSingleCrop(
                spanObs, obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect, cropSettings.faceSafeMargin
            )
            if (fitsInOne) {
                // Single crisp unsplit frame containing ALL subjects cleanly beats both split and blur!
                candidates += LayoutOptionEval(
                    mode = CropMode.FACE_TRACK, stackedVertical = null, useGroupSingleFrame = true,
                    blurFgBox = null, sharpAreaRatio = 1f,
                    cost = if (groupRatio >= 0.25f || contentType != VideoContentType.PODCAST_INTERVIEW) 0.15f else 0.28f,
                    valid = true,
                    reason = "Çok kişili sahne tek keskin kadraja sığdı (sıfır blur, sıfır bölme çizgisi)"
                )
            } else {
                rejectedNotes += "single_frame_cannot_fit_all_subjects_uncut"
            }

            // Evaluate 5-gate split screen for 2-speaker scenes (never for 3+ wide groups!)
            if (duoRatio >= 0.35f && groupRatio < 0.30f && targetAspect < 1.25f) {
                val sp = evaluateSplit(null)
                if (sp.valid) {
                    candidates += sp
                } else {
                    rejectedNotes += sp.rejectNote
                }
            }

            // Evaluate active-speaker single full-bleed when 2 speakers are separated (e.g. 9:16 non-podcast or split disabled)
            if (groupRatio < 0.30f) {
                val activeCost = when {
                    splitPref == SplitPreference.DISABLED -> 0.24f
                    contentType == VideoContentType.PODCAST_INTERVIEW -> 0.42f
                    else -> 0.30f
                }
                candidates += LayoutOptionEval(
                    mode = CropMode.FACE_TRACK, stackedVertical = null, useGroupSingleFrame = false,
                    blurFgBox = null, sharpAreaRatio = 1f, cost = activeCost, valid = true,
                    reason = "Aktif konuşmacı tam ekran takibi"
                )
            }

            // Evaluate BLUR_BG ONLY when 3+ wide group cannot fit in single crisp frame (and user didn't disable blur)
            if (groupRatio >= 0.30f && !fitsInOne) {
                val fgBox = CropTrackMath.computeSmartBlurForegroundBox(spanObs, obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect)
                val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, fgBox, targetAspect)
                if (blurAllowed) {
                    candidates += LayoutOptionEval(
                        mode = CropMode.BLUR_BG, stackedVertical = null, useGroupSingleFrame = false,
                        blurFgBox = fgBox, sharpAreaRatio = sharp, cost = 0.26f, valid = true,
                        reason = "Geniş 3+ kişili sahne tek kadraja sığmıyor -> Akıllı ön plan (%${(fgBox.width * 100).toInt()} kaynak, %${(sharp * 100).toInt()} net alan) + bokeh arka plan",
                        rejectNote = rejectedNotes.joinToString("; ")
                    )
                } else {
                    candidates += LayoutOptionEval(
                        mode = CropMode.FIT, stackedVertical = null, useGroupSingleFrame = false,
                        blurFgBox = null, sharpAreaRatio = sharp, cost = 0.28f, valid = true,
                        reason = "Geniş 3+ kişili sahne (Blur kapalı -> Kırpmasız FIT)"
                    )
                }
            }
        }

        // 4. Fallback single-face or face-free scene
        if (candidates.isEmpty()) {
            if (faceRatio >= 0.18f) {
                candidates += LayoutOptionEval(
                    CropMode.FACE_TRACK, null, false, null, 1f, 0.25f, true,
                    "Aktif konuşmacı takibi"
                )
            } else if (targetAspect >= 1.25f || contentType == VideoContentType.EDUCATION) {
                val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
                candidates += LayoutOptionEval(
                    CropMode.FIT, null, false, null, sharp, 0.22f, true,
                    "Yüzsüz sunum/ekran sahnesi -> Bilgi kayıpsız FIT"
                )
            } else {
                candidates += LayoutOptionEval(
                    CropMode.OBJECT_TRACK, null, false, null, 1f, 0.35f, true,
                    "Ana nesne ve zemin/kapı bastırmalı hareket takibi"
                )
            }
        }

        val winner = candidates.filter { it.valid }.minBy { it.cost }
        val finalReject = (rejectedNotes + if (winner.rejectNote.isNotBlank()) listOf(winner.rejectNote) else emptyList())
            .filter { it.isNotBlank() }.distinct().joinToString("; ")
        return winner.copy(rejectNote = finalReject)
    }

    /**
     * Generates exact frame poses for ONE layout segment `[spanStartUs, spanEndUs)` using:
     *  - Offline look-ahead initial ROI inside this SAME shot (ZERO old-shot ROI bleed!)
     *  - Casiez 2012 `OneEuroFilter1D` reset strictly at the start of this span & at every editorial cut!
     */
    private fun buildSpanPoses(
        shot: Shot,
        layoutId: Int,
        spanStartUs: Long,
        spanObs: List<FrameObservation>,
        tracking: SubjectTrackingEngine.ShotTrackingOutput,
        editorialTargets: Map<Long, ActiveSpeakerEstimator.EditorialTargetFrame>,
        chosen: LayoutOptionEval,
        obsSet: ClipObservationSet,
        targetAspect: Float,
        cropSettings: SmartCropSettings,
        rgbByPtsUs: Map<Long, DecodedRgbFrame>
    ): Triple<List<CropPose>, Int, Int> {
        val poses = ArrayList<CropPose>(spanObs.size + 1)
        val speed = cropSettings.trackingSpeed.coerceIn(0.45f, 1.6f)
        val filterX = OneEuroFilter1D(minCutoff = 0.55f * speed, beta = 1.55f * speed)
        val filterY = OneEuroFilter1D(minCutoff = 0.45f * speed, beta = 1.15f * speed)
        val filterSecX = OneEuroFilter1D(minCutoff = 0.55f * speed, beta = 1.40f * speed)
        val filterSecY = OneEuroFilter1D(minCutoff = 0.45f * speed, beta = 1.10f * speed)

        var speakerSwitches = 0
        var lowConfFallbacks = 0
        val maxAutoZoom = cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f)
        val fg = chosen.blurFgBox ?: NormalizedCropRect(0f, 0f, 1f, 1f)

        // Offline look-ahead within THIS SAME SHOT (<= 650ms) so first post-cut frame NEVER starts on empty center
        // if frame 0 had motion blur or temporary face miss!
        val lookAheadObs = spanObs.firstOrNull {
            (it.ptsUs - spanStartUs) <= 650_000L && it.faces.isNotEmpty()
        } ?: spanObs.firstOrNull { it.faces.isNotEmpty() }

        val lookAheadFocus: Pair<Float, Float> = lookAheadObs?.let { o ->
            val tracked = tracking.observationsByPtsUs[o.ptsUs].orEmpty()
            val primary = tracked.maxByOrNull { it.faceW * it.faceH }
            if (primary != null) primary.frameCenterX to primary.frameCenterY
            else {
                val f = o.faces.maxByOrNull { it.normW * it.normH }
                if (f != null) SubjectTrackingEngine.computeHeadShouldersFramingAnchor(f) else (0.5f to 0.44f)
            }
        } ?: (spanObs.firstOrNull { it.motionPos != null }?.motionPos
            ?: spanObs.firstOrNull { it.saliencyPos != null }?.saliencyPos
            ?: (0.5f to 0.44f))

        // Locked-frame mode: compute median stable subject center for this entire shot!
        val lockedCenter: Pair<Float, Float>? = if (cropSettings.editMode == DirectorEditMode.LOCKED_FRAME && chosen.mode == CropMode.FACE_TRACK) {
            val allAnchors = spanObs.flatMap { o ->
                val tr = tracking.observationsByPtsUs[o.ptsUs].orEmpty().filterNot { it.isCoastedOcclusion }
                tr.map { it.frameCenterX to it.frameCenterY }
            }
            if (allAnchors.isNotEmpty()) {
                val mx = allAnchors.map { it.first }.sorted()[allAnchors.size / 2]
                val my = allAnchors.map { it.second }.sorted()[allAnchors.size / 2]
                mx to my
            } else lookAheadFocus
        } else null

        var lastReliableX = lookAheadFocus.first
        var lastReliableY = lookAheadFocus.second
        var lastFaceW = lookAheadObs?.faces?.maxByOrNull { it.normW * it.normH }?.normW ?: 0f
        var lastFaceH = lookAheadObs?.faces?.maxByOrNull { it.normW * it.normH }?.normH ?: 0f
        var lastSecX = 0.78f
        var lastSecY = 0.42f
        var lastSecW = 0.14f
        var lastSecH = 0.22f
        var lastSplitZoomA = 1.10f
        var lastSplitZoomB = 1.10f
        var lastRgb: DecodedRgbFrame? = null
        var objectPatchX = lookAheadFocus.first
        var objectPatchY = lookAheadFocus.second

        // Pre-initialize split panels via look-ahead inside THIS SAME shot so frame 0 is valid immediately!
        if (chosen.mode == CropMode.SPLIT_SCREEN) {
            val firstSplitFrame = spanObs.firstOrNull { it.faces.size >= 2 }
            if (firstSplitFrame != null) {
                val topTwo = firstSplitFrame.faces.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
                val sol = CropTrackMath.validateSplitScreenPanels(
                    topTwo[0], topTwo[1], firstSplitFrame.faces,
                    obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect,
                    cropSettings.faceSafeMargin, chosen.stackedVertical
                )
                lastReliableX = topTwo[0].normX; lastReliableY = topTwo[0].normY
                lastFaceW = topTwo[0].normW; lastFaceH = topTwo[0].normH
                lastSecX = topTwo[1].normX; lastSecY = topTwo[1].normY
                lastSecW = topTwo[1].normW; lastSecH = topTwo[1].normH
                if (sol.isValid) {
                    lastSplitZoomA = sol.zoomA
                    lastSplitZoomB = sol.zoomB
                }
            }
        }

        var virtualLayoutOffset = 0

        for ((idx, obs) in spanObs.withIndex()) {
            // Anchor first pose of the span EXACTLY at `spanStartUs` (exact decoded shot boundary PTS!)
            val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
            val timeSec = posePtsUs / 1_000_000.0
            val isBoundary = idx == 0

            when (chosen.mode) {
                CropMode.FIT -> {
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.FIT, centerX = 0.5f, centerY = 0.5f, zoom = 1f,
                        interpolation = if (isBoundary) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = 1f, decisionReason = chosen.reason, sharpAreaRatio = chosen.sharpAreaRatio
                    )
                }

                CropMode.BLUR_BG -> {
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.BLUR_BG, centerX = 0.5f, centerY = 0.5f, zoom = 1f,
                        fgLeft = fg.left, fgTop = fg.top, fgWidth = fg.width, fgHeight = fg.height,
                        interpolation = if (isBoundary) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = 1f, decisionReason = chosen.reason, sharpAreaRatio = chosen.sharpAreaRatio
                    )
                }

                CropMode.SPLIT_SCREEN -> {
                    val topTwo = obs.faces.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
                    if (topTwo.size >= 2) {
                        val sol = CropTrackMath.validateSplitScreenPanels(
                            topTwo[0], topTwo[1], obs.faces,
                            obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect,
                            cropSettings.faceSafeMargin, chosen.stackedVertical
                        )
                        if (sol.isValid) {
                            lastReliableX = topTwo[0].normX; lastReliableY = topTwo[0].normY
                            lastFaceW = topTwo[0].normW; lastFaceH = topTwo[0].normH
                            lastSecX = topTwo[1].normX; lastSecY = topTwo[1].normY
                            lastSecW = topTwo[1].normW; lastSecH = topTwo[1].normH
                            lastSplitZoomA = sol.zoomA; lastSplitZoomB = sol.zoomB
                        }
                    }
                    if (isBoundary) {
                        filterX.reset(); filterY.reset(); filterSecX.reset(); filterSecY.reset()
                    }
                    val sxA = filterX.filter(lastReliableX, timeSec).coerceIn(0f, 1f)
                    val syA = filterY.filter(lastReliableY, timeSec).coerceIn(0f, 1f)
                    val sxB = filterSecX.filter(lastSecX, timeSec).coerceIn(0f, 1f)
                    val syB = filterSecY.filter(lastSecY, timeSec).coerceIn(0f, 1f)
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.SPLIT_SCREEN,
                        centerX = sxA, centerY = syA, zoom = lastSplitZoomA.coerceIn(1f, 2.25f),
                        secondaryX = sxB, secondaryY = syB, secondaryZoom = lastSplitZoomB.coerceIn(1f, 2.25f),
                        primaryFaceW = lastFaceW, primaryFaceH = lastFaceH,
                        secondaryFaceW = lastSecW, secondaryFaceH = lastSecH,
                        splitStackedVertical = chosen.stackedVertical,
                        interpolation = if (isBoundary) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = 0.92f, decisionReason = chosen.reason, sharpAreaRatio = 1f
                    )
                }

                CropMode.GAMING_FACECAM -> {
                    val cam = obs.faces.minByOrNull { it.normW * it.normH }
                    if (cam != null) {
                        lastSecX = cam.normX; lastSecY = cam.normY; lastSecW = cam.normW; lastSecH = cam.normH
                    }
                    val gameTarget = obs.motionPos ?: obs.saliencyPos ?: (0.50f to 0.52f)
                    if (isBoundary) {
                        filterX.reset(); filterY.reset()
                    }
                    val gx = filterX.filter(gameTarget.first, timeSec).coerceIn(0f, 1f)
                    val gy = filterY.filter(gameTarget.second, timeSec).coerceIn(0f, 1f)
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.GAMING_FACECAM,
                        centerX = gx, centerY = gy, zoom = 1f,
                        secondaryX = lastSecX, secondaryY = lastSecY, secondaryZoom = 1.48f,
                        secondaryFaceW = lastSecW, secondaryFaceH = lastSecH,
                        interpolation = if (isBoundary) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = if (cam != null) 0.88f else 0.60f,
                        decisionReason = chosen.reason, sharpAreaRatio = 1f
                    )
                }

                CropMode.OBJECT_TRACK -> {
                    val curRgb = rgbByPtsUs[obs.ptsUs]
                    var targetX = obs.motionPos?.first ?: obs.saliencyPos?.first
                    var targetY = obs.motionPos?.second ?: obs.saliencyPos?.second
                    if (targetX == null && lastRgb != null && curRgb != null) {
                        val (nx, ny, conf) = SubjectTrackingEngine.estimatePatchDisplacement(lastRgb!!, curRgb, objectPatchX, objectPatchY)
                        if (conf >= 0.45f) {
                            targetX = nx
                            targetY = ny
                        }
                    }
                    if (targetX != null && targetY != null) {
                        objectPatchX = targetX
                        objectPatchY = targetY
                    }
                    lastRgb = curRgb
                    if (isBoundary) {
                        filterX.reset(); filterY.reset()
                    }
                    val fx = filterX.filter(objectPatchX, timeSec).coerceIn(0f, 1f)
                    val fy = filterY.filter(objectPatchY, timeSec).coerceIn(0f, 1f)
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.OBJECT_TRACK,
                        centerX = fx, centerY = fy, zoom = 1f,
                        interpolation = if (isBoundary) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = if (obs.motionPos != null) 0.78f else 0.55f,
                        decisionReason = chosen.reason, sharpAreaRatio = 1f
                    )
                }

                else -> {
                    // FACE_TRACK: either single-pane group fit OR active speaker with One-Euro & editorial cuts!
                    val trackedNow = tracking.observationsByPtsUs[obs.ptsUs].orEmpty()
                    val ed = editorialTargets[obs.ptsUs]
                    val isVirtualCut = !isBoundary && ed?.isEditorialCut == true && !chosen.useGroupSingleFrame
                    if (isVirtualCut) {
                        speakerSwitches++
                        virtualLayoutOffset++
                        filterX.reset()
                        filterY.reset()
                    } else if (isBoundary) {
                        filterX.reset()
                        filterY.reset()
                    }

                    val rawX: Float
                    val rawY: Float
                    val fw: Float
                    val fh: Float
                    val conf: Float
                    var reason = chosen.reason

                    if (chosen.useGroupSingleFrame && obs.faces.size >= 2) {
                        val prom = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }.ifEmpty { obs.faces }
                        val minX = prom.minOf { it.normX - it.normW * 0.55f }.coerceAtLeast(0f)
                        val maxX = prom.maxOf { it.normX + it.normW * 0.55f }.coerceAtMost(1f)
                        val minY = prom.minOf { it.normY - it.normH * 0.55f }.coerceAtLeast(0f)
                        val maxY = prom.maxOf { it.normY + it.normH * 0.55f }.coerceAtMost(1f)
                        rawX = ((minX + maxX) / 2f).coerceIn(0.12f, 0.88f)
                        rawY = ((minY + maxY) / 2f).coerceIn(0.18f, 0.70f)
                        fw = (maxX - minX).coerceAtMost(0.70f)
                        fh = (maxY - minY).coerceAtMost(0.70f)
                        conf = 0.92f
                    } else if (lockedCenter != null) {
                        rawX = lockedCenter.first
                        rawY = lockedCenter.second
                        fw = lastFaceW
                        fh = lastFaceH
                        conf = 0.90f
                        reason = "Sabit kadraj (çekim içi medyan odak)"
                    } else {
                        val targetSubj = ed?.targetTrackId?.let { tid ->
                            trackedNow.firstOrNull { it.localTrackId == tid }
                        } ?: trackedNow.maxByOrNull { it.faceW * it.faceH }

                        if (ed?.certainty == SpeakerCertainty.UNCERTAIN_OFFSCREEN && trackedNow.size >= 2) {
                            // Low speaker certainty (off-screen narrator or cross-talk): stay balanced instead of zooming aggressively!
                            lowConfFallbacks++
                            val cx = trackedNow.map { it.frameCenterX }.average().toFloat()
                            val cy = trackedNow.map { it.frameCenterY }.average().toFloat()
                            rawX = cx
                            rawY = cy
                            fw = (trackedNow.maxOf { it.faceCenterX + it.faceW * 0.5f } - trackedNow.minOf { it.faceCenterX - it.faceW * 0.5f }).coerceAtMost(0.65f)
                            fh = trackedNow.maxOf { it.faceH }
                            conf = 0.45f
                            reason = ed.reason
                        } else if (targetSubj != null) {
                            rawX = targetSubj.frameCenterX
                            rawY = targetSubj.frameCenterY
                            fw = targetSubj.faceW
                            fh = targetSubj.faceH
                            conf = targetSubj.confidence
                            lastReliableX = rawX; lastReliableY = rawY; lastFaceW = fw; lastFaceH = fh
                            if (isVirtualCut && ed != null) reason = ed.reason
                        } else {
                            // Temporary face loss inside shot: hold last reliable shot-local focus (never old shot!)
                            lowConfFallbacks++
                            rawX = lastReliableX
                            rawY = lastReliableY
                            fw = lastFaceW * 1.10f
                            fh = lastFaceH * 1.10f
                            conf = 0.48f
                            reason = "in_shot_occlusion_hold"
                        }
                    }

                    val stepCut = isBoundary || isVirtualCut
                    val fx = if (stepCut) {
                        filterX.filter(rawX, timeSec)
                        rawX
                    } else {
                        val candidateX = filterX.filter(rawX, timeSec)
                        // Subtle deadband (< 0.011 normalized) completely eliminates micro-jitter on static speakers!
                        val prevX = poses.lastOrNull()?.centerX ?: rawX
                        if (abs(candidateX - prevX) < 0.011f) prevX else candidateX
                    }.coerceIn(0f, 1f)

                    val fy = if (stepCut) {
                        filterY.filter(rawY, timeSec)
                        rawY
                    } else {
                        val candidateY = filterY.filter(rawY, timeSec)
                        val prevY = poses.lastOrNull()?.centerY ?: rawY
                        if (abs(candidateY - prevY) < 0.014f) prevY else candidateY
                    }.coerceIn(0f, 1f)

                    poses += CropPose(
                        ptsUs = posePtsUs,
                        shotId = shot.shotId,
                        layoutId = layoutId * 100 + virtualLayoutOffset,
                        activeMode = CropMode.FACE_TRACK,
                        centerX = fx,
                        centerY = fy,
                        zoom = 1.0f.coerceIn(1.0f, maxAutoZoom),
                        primaryFaceW = fw,
                        primaryFaceH = fh,
                        interpolation = if (stepCut) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = conf,
                        decisionReason = reason,
                        sharpAreaRatio = 1f
                    )
                }
            }
        }
        return Triple(poses, speakerSwitches, lowConfFallbacks)
    }

    /** Exact fraction [0..1] of output pixels occupied by sharp foreground content for FIT / BLUR_BG. */
    fun computeSharpAreaRatio(
        srcDisplayW: Int,
        srcDisplayH: Int,
        fgBox: NormalizedCropRect,
        targetAspect: Float
    ): Float {
        if (srcDisplayW <= 0 || srcDisplayH <= 0 || targetAspect <= 0f) return 1f
        val fgW = (srcDisplayW * fgBox.width.coerceIn(0.1f, 1f))
        val fgH = (srcDisplayH * fgBox.height.coerceIn(0.1f, 1f))
        val fgAspect = fgW / fgH.coerceAtLeast(1f)
        return if (fgAspect >= targetAspect) {
            (targetAspect / fgAspect).coerceIn(0.15f, 1f)
        } else {
            (fgAspect / targetAspect).coerceIn(0.15f, 1f)
        }
    }

    /** Measures RMS centerX jitter across stationary same-shot frames (target: < 0.010 = < 1% short edge). */
    private fun computeStationaryJitterRms(poses: List<CropPose>, obs: List<FrameObservation>): Float {
        if (poses.size < 3) return 0f
        val obsByPts = obs.associateBy { it.ptsUs }
        var sqSum = 0.0
        var count = 0
        for (i in 1 until poses.size) {
            val prev = poses[i - 1]
            val cur = poses[i]
            if (cur.interpolation == InterpolationMode.STEP_HOLD || prev.shotId != cur.shotId || prev.layoutId != cur.layoutId) {
                continue
            }
            val fPrev = obsByPts[prev.ptsUs]?.faces?.maxByOrNull { it.normW * it.normH }
            val fCur = obsByPts[cur.ptsUs]?.faces?.maxByOrNull { it.normW * it.normH }
            // Only measure jitter when underlying subject is stationary (< 0.025 true displacement)
            if (fPrev != null && fCur != null && abs(fCur.normX - fPrev.normX) <= 0.025f) {
                val d = (cur.centerX - prev.centerX).toDouble()
                sqSum += d * d
                count++
            }
        }
        return if (count > 0) sqrt(sqSum / count).toFloat() else 0f
    }

    /** Audits that EVERY hard-cut shot boundary starts with a strict STEP_HOLD pose (0 cross-shot interpolation). */
    private fun auditCrossShotLeaks(poses: List<CropPose>, shots: List<Shot>): Int {
        if (shots.size <= 1 || poses.isEmpty()) return 0
        var leaks = 0
        for (s in shots.drop(1)) {
            if (s.transitionType != TransitionType.HARD_CUT) continue
            val firstInShot = poses.firstOrNull { it.shotId == s.shotId } ?: continue
            if (firstInShot.interpolation != InterpolationMode.STEP_HOLD) leaks++
        }
        return leaks
    }

    private fun ensureMonotonicPoses(poses: List<CropPose>): List<CropPose> {
        if (poses.size <= 1) return poses
        val out = ArrayList<CropPose>(poses.size)
        for (p in poses.sortedBy { it.ptsUs }) {
            if (out.isNotEmpty() && out.last().ptsUs == p.ptsUs) {
                // Keep later shot/STEP_HOLD pose deterministically at exact cut timestamp
                out[out.lastIndex] = p
            } else {
                out += p
            }
        }
        return out
    }

    private fun resolveDominantMode(segments: List<LayoutSegment>, requested: CropMode): CropMode {
        if (segments.isEmpty()) return if (requested == CropMode.SMART_AUTO) CropMode.FACE_TRACK else requested
        val byMode = HashMap<CropMode, Long>()
        for (s in segments) {
            val dur = (s.endPtsUs - s.startPtsUs).coerceAtLeast(1L)
            byMode[s.layout] = (byMode[s.layout] ?: 0L) + dur
        }
        return byMode.maxByOrNull { it.value }?.key ?: CropMode.FACE_TRACK
    }
}

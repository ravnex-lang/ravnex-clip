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
        val rejectNote: String = "",
        val webcamRoi: WebcamOverlayRoi? = null
    )

    private data class AsdShotEnrichmentResult(
        val frames: List<Pair<Long, List<SubjectObservation>>>,
        val neuralUsed: Boolean,
        val windowsAttempted: Int,
        val windowsSucceeded: Int,
        val windowsFailed: Int,
        val effectiveFps: Float,
        val inferenceMs: Long = 0L
    )

    /**
     * Master AI Director planner (100% pure Kotlin & JVM unit-testable, order-independent across aspect ratios!).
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
        rgbByPtsUs: Map<Long, DecodedRgbFrame> = emptyMap(),
        isCancelled: () -> Boolean = { false }
    ): DirectorPlanOutcome {
        val clipDurUs = max(obsSet.durationMs * 1000L, shots.lastOrNull()?.endPtsUs ?: 1_000_000L)
        val sortedObs = obsSet.observations.sortedBy { it.ptsUs }
        val normalizedShots = if (shots.isNotEmpty()) shots else listOf(
            Shot(0, 0L, clipDurUs, TransitionType.START, 1f, 0f, "single_shot")
        )
        val activeRect = obsSet.activeContentRect
        val hasBlackBars = obsSet.sourceBlackBarDetected || !SourceActiveAreaDetector.isFullFrame(activeRect)
        val poseActiveRect: NormalizedCropRect? = if (hasBlackBars) activeRect else null
        val layoutPolicy = LayoutPolicy.resolve(cropSettings)
        val (effectiveRequestedMode, policyOverrideNotice) = LayoutPolicy.sanitizeRequestedMode(requestedMode, cropSettings)

        // Manual lock or explicit FIT/MANUAL bypasses auto-director cleanly
        if (cropSettings.lockManualFraming || effectiveRequestedMode == CropMode.MANUAL) {
            val z = manualZoom.coerceIn(1.0f, cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f))
            val pose = CropPose(
                ptsUs = 0L, shotId = 0, layoutId = 0, activeMode = CropMode.MANUAL,
                centerX = manualFocusX.coerceIn(0f, 1f), centerY = manualFocusY.coerceIn(0f, 1f),
                zoom = z, interpolation = InterpolationMode.MANUAL, confidence = 1f,
                decisionReason = "manual_locked_framing", sharpAreaRatio = 1f,
                activeContentRect = poseActiveRect
            )
            val seg = LayoutSegment(0, 0, 0L, clipDurUs, CropMode.MANUAL, reason = "Kullanıcı manuel kadraj kilidi")
            val tl = CropTimeline(0L, clipDurUs, targetAspect, normalizedShots, listOf(seg), listOf(pose), "Manuel kadraj kilidi", activeContentRect = activeRect)
            val track = tl.toCropKeyframes()
            val metrics = CropTrackMath.evaluateCropQuality(
                resolvedMode = CropMode.MANUAL, track = track,
                frameFaces = sortedObs.map { it.relMs to it.faces },
                srcDisplayW = obsSet.srcDisplayW, srcDisplayH = obsSet.srcDisplayH,
                speakerSwitches = 0, lowConfidenceFallbacks = 0, analysisTimeMs = obsSet.analysisTimeMs,
                targetAspect = targetAspect, sceneCount = normalizedShots.size, modeSwitchCount = 0
            ).copy(
                detectedShotCount = normalizedShots.size,
                directorSummaryTr = "Manuel kadraj kilidi",
                sourceBlackBarDetected = hasBlackBars
            )
            return DirectorPlanOutcome(
                CropPlanResult(CropMode.MANUAL, track, "Manuel kadraj kilidi", metrics, timeline = tl),
                tl
            )
        }

        if (effectiveRequestedMode == CropMode.FIT) {
            val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, activeRect, targetAspect)
            val pose = CropPose(
                ptsUs = 0L, shotId = 0, layoutId = 0, activeMode = CropMode.FIT,
                centerX = activeRect.left + activeRect.width * 0.5f,
                centerY = activeRect.top + activeRect.height * 0.5f,
                zoom = 1f, interpolation = InterpolationMode.STEP_HOLD,
                confidence = 1f, decisionReason = if (policyOverrideNotice != null) "policy_blur_disabled_fit" else "explicit_fit",
                sharpAreaRatio = sharp,
                activeContentRect = poseActiveRect
            )
            val seg = LayoutSegment(0, 0, 0L, clipDurUs, CropMode.FIT, sharpAreaRatio = sharp, reason = policyOverrideNotice ?: "Tam görüntü (kırpmasız)")
            val tl = CropTimeline(0L, clipDurUs, targetAspect, normalizedShots, listOf(seg), listOf(pose), "Tam görüntü", activeContentRect = activeRect)
            val track = tl.toCropKeyframes()
            val metrics = CropTrackMath.evaluateCropQuality(
                resolvedMode = CropMode.FIT, track = track,
                frameFaces = sortedObs.map { it.relMs to it.faces },
                srcDisplayW = obsSet.srcDisplayW, srcDisplayH = obsSet.srcDisplayH,
                speakerSwitches = 0, lowConfidenceFallbacks = 0, analysisTimeMs = obsSet.analysisTimeMs,
                targetAspect = targetAspect, sceneCount = normalizedShots.size, modeSwitchCount = 0,
                fallbackWarningTr = policyOverrideNotice
            ).copy(
                detectedShotCount = normalizedShots.size,
                avgSharpAreaRatio = sharp,
                directorSummaryTr = "Tam görüntü (FIT)",
                sourceBlackBarDetected = hasBlackBars
            )
            return DirectorPlanOutcome(
                CropPlanResult(
                    resolvedMode = CropMode.FIT,
                    track = track,
                    sceneSummaryTr = "Tam görüntü (FIT)",
                    metrics = metrics,
                    fallbackWarningTr = policyOverrideNotice,
                    timeline = tl
                ),
                tl
            )
        }

        val allPoses = mutableListOf<CropPose>()
        val allSegments = mutableListOf<LayoutSegment>()
        val sceneLogs = mutableListOf<SceneDecisionLog>()
        var nextLayoutId = 0
        var totalIdentitySwitches = 0
        var totalSpeakerSwitches = 0
        var totalLowConfFallbacks = 0
        var totalAsdWinAttempted = 0
        var totalAsdWinSucceeded = 0
        var totalAsdWinFailed = 0
        var totalAsdInferenceMs = 0L
        var maxAsdEffectiveFps = 0f
        var totalStaticDecorRejected = 0
        var anyWebcamUsed = false
        val warnings = mutableListOf<String>()
        val livingObsForMetrics = ArrayList<FrameObservation>(sortedObs.size)
        policyOverrideNotice?.let { warnings += it }

        val hardCutCount = normalizedShots.drop(1).count { it.transitionType == TransitionType.HARD_CUT }
        val dissolveCount = normalizedShots.drop(1).count {
            it.transitionType == TransitionType.DISSOLVE ||
                it.transitionType == TransitionType.FADE_IN ||
                it.transitionType == TransitionType.FADE_OUT
        }

        for (shot in normalizedShots) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Director planning cancelled")
            val shotObs = sortedObs.filter { it.ptsUs >= shot.startPtsUs && it.ptsUs < shot.endPtsUs }
            if (shotObs.isEmpty()) {
                val layoutId = nextLayoutId++
                val fallbackMode = if (effectiveRequestedMode == CropMode.BLUR_BG && layoutPolicy.allowBlurBackground) {
                    CropMode.BLUR_BG
                } else CropMode.OBJECT_TRACK
                val sharp = if (fallbackMode == CropMode.BLUR_BG) {
                    computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, activeRect, targetAspect)
                } else 1f
                allSegments += LayoutSegment(
                    layoutId = layoutId, shotId = shot.shotId, startPtsUs = shot.startPtsUs, endPtsUs = shot.endPtsUs,
                    layout = fallbackMode, sharpAreaRatio = sharp, reason = "short_shot_safe_center"
                )
                allPoses += CropPose(
                    ptsUs = shot.startPtsUs, shotId = shot.shotId, layoutId = layoutId, activeMode = fallbackMode,
                    centerX = activeRect.left + activeRect.width * 0.5f,
                    centerY = activeRect.top + activeRect.height * 0.44f,
                    zoom = 1f, interpolation = InterpolationMode.STEP_HOLD,
                    confidence = 0.5f, decisionReason = "short_shot_safe_center", sharpAreaRatio = sharp,
                    activeContentRect = poseActiveRect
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
            val staticDecorTrackIds = tracking.tracks.filter { it.isLikelyStaticDecor }.map { it.localTrackId }.toSet()
            totalStaticDecorRejected += staticDecorTrackIds.size

            val effectiveShotObs = if (staticDecorTrackIds.isEmpty()) {
                shotObs
            } else {
                shotObs.map { fo ->
                    val decorObsAtPts = tracking.observationsByPtsUs[fo.ptsUs].orEmpty()
                        .filter { it.localTrackId in staticDecorTrackIds }
                    if (decorObsAtPts.isEmpty()) fo else {
                        val livingFaces = fo.faces.filterNot { f ->
                            decorObsAtPts.any { d ->
                                abs(f.normX - d.faceCenterX) < 0.045f && abs(f.normY - d.faceCenterY) < 0.045f
                            }
                        }
                        fo.copy(faces = livingFaces)
                    }
                }
            }
            livingObsForMetrics += effectiveShotObs

            // 2. Shot-local active speaker estimation (genuine high-rate LR-ASD ONNX fusion on active-audio multi-face shots!)
            val asdEnrichment = enrichShotWithNeuralAsdAndSpeechBand(
                shot = shot,
                shotObs = shotObs,
                tracking = tracking,
                obsSet = obsSet,
                rgbByPtsUs = rgbByPtsUs,
                staticDecorTrackIds = staticDecorTrackIds,
                isCancelled = isCancelled
            )
            totalAsdWinAttempted += asdEnrichment.windowsAttempted
            totalAsdWinSucceeded += asdEnrichment.windowsSucceeded
            totalAsdWinFailed += asdEnrichment.windowsFailed
            totalAsdInferenceMs += asdEnrichment.inferenceMs
            if (asdEnrichment.effectiveFps > maxAsdEffectiveFps) {
                maxAsdEffectiveFps = asdEnrichment.effectiveFps
            }

            val audioMap = shotObs.associate { it.ptsUs to it.audioRms }
            val speakerFrames = ActiveSpeakerEstimator.estimateForShot(
                shotFrames = asdEnrichment.frames,
                audioRmsByPtsUs = audioMap,
                staticDecorTrackIds = staticDecorTrackIds
            )
            val editorialTargets = ActiveSpeakerEstimator.planEditorialSpeakerTurns(
                frameResults = speakerFrames,
                editMode = cropSettings.editMode
            ).associateBy { it.ptsUs }

            // 3. Sub-segment this shot ONLY on sustained real composition shifts (>= 1.05s & >= 3 frames)
            val subSpans = segmentShotByCompositionRegime(effectiveShotObs, shot)
            var shotPreviousWebcamRoi: WebcamOverlayRoi? = null

            for ((spanIdx, spanObs) in subSpans.withIndex()) {
                val spanStartUs = if (spanIdx == 0) shot.startPtsUs else spanObs.first().ptsUs
                val spanEndUs = if (spanIdx == subSpans.lastIndex) shot.endPtsUs else subSpans[spanIdx + 1].first().ptsUs
                val spanDurUs = (spanEndUs - spanStartUs).coerceAtLeast(1L)
                val layoutId = nextLayoutId++

                val chosenEval = chooseBestLayoutForSpan(
                    spanObs = spanObs,
                    spanDurUs = spanDurUs,
                    obsSet = obsSet,
                    requestedMode = effectiveRequestedMode,
                    targetAspect = targetAspect,
                    contentType = contentType,
                    cropSettings = cropSettings,
                    warnings = warnings,
                    rgbByPtsUs = rgbByPtsUs,
                    layoutPolicy = layoutPolicy,
                    shot = shot,
                    spanIdx = spanIdx,
                    shotPreviousWebcamRoi = shotPreviousWebcamRoi
                )
                if (chosenEval.mode == CropMode.GAMING_FACECAM && chosenEval.webcamRoi != null) {
                    anyWebcamUsed = true
                    shotPreviousWebcamRoi = chosenEval.webcamRoi
                } else {
                    shotPreviousWebcamRoi = null
                }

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
                    rgbByPtsUs = rgbByPtsUs,
                    staticDecorTrackIds = staticDecorTrackIds
                )
                totalSpeakerSwitches += spSwitches
                totalLowConfFallbacks += lowConf
                allPoses += spanPoses
            }
        }

        // 4. Pre-render Director Plan Validator + V4.9+ Inter-Shot Layout Hysteresis + V4.8 Opt-In Smart Emphasis Zoom + EditorialQualityGate:
        val (hystSegments, hystPoses) = suppressRapidInterShotLayoutChurn(allSegments, ensureMonotonicPoses(allPoses))
        val (validatedSegments, validatedPosesRaw) = validateAndSanitizePlan(
            shots = normalizedShots,
            segments = hystSegments,
            poses = hystPoses
        )
        val validatedPoses = applySmartEmphasisZoom(
            poses = validatedPosesRaw,
            obsSet = obsSet,
            cropSettings = cropSettings,
            targetAspect = targetAspect,
            activeRect = activeRect
        )
        val anyNeuralAsdUsed = totalAsdWinSucceeded > 0
        val asdBackendTag = if (anyNeuralAsdUsed) "LR-ASD-ONNX" else "AV-Heuristic"
        val metricsObs = if (livingObsForMetrics.isNotEmpty()) livingObsForMetrics else sortedObs
        val rawTimeline = CropTimeline(
            clipStartUs = 0L,
            clipEndUs = clipDurUs,
            targetAspect = targetAspect,
            shots = normalizedShots,
            layoutSegments = validatedSegments,
            poses = ensureMonotonicPoses(validatedPoses),
            directorSummaryTr = "",
            asdBackendTag = asdBackendTag,
            activeContentRect = activeRect
        )
        val qgReport = EditorialQualityGate.auditAndRepair(
            timeline = rawTimeline,
            hudProtectedRects = obsSet.hudProtectedRects,
            layoutPolicy = layoutPolicy,
            observations = metricsObs,
            srcDisplayW = obsSet.srcDisplayW,
            srcDisplayH = obsSet.srcDisplayH,
            faceSafeMargin = cropSettings.faceSafeMargin,
            activeContentRect = activeRect,
            embeddedSubtitleBoxes = obsSet.embeddedSubtitleBoxes
        )
        warnings += qgReport.warnings
        val finalSegments = qgReport.timeline.layoutSegments
        val finalPoses = ensureMonotonicPoses(qgReport.timeline.poses)
        val track = finalPoses.map { it.toCropKeyframe() }
        val dominantMode = resolveDominantMode(finalSegments, effectiveRequestedMode)
        val modeSwitches = finalSegments.zipWithNext().count { (a, b) ->
            a.layout != b.layout || a.splitStackedVertical != b.splitStackedVertical
        }
        val avgSharpArea = if (finalSegments.isNotEmpty()) {
            val totalDur = finalSegments.sumOf { (it.endPtsUs - it.startPtsUs).coerceAtLeast(1L) }.toDouble()
            finalSegments.sumOf { it.sharpAreaRatio.toDouble() * (it.endPtsUs - it.startPtsUs).coerceAtLeast(1L) }.toFloat() / totalDur.toFloat()
        } else 1f

        val jitterRms = computeStationaryJitterRms(finalPoses, metricsObs)
        val crossShotLeaks = auditCrossShotLeaks(finalPoses, normalizedShots)

        val summaryTr = buildString {
            append("${normalizedShots.size} çekim")
            if (hardCutCount > 0) append(" ($hardCutCount sert kesme")
            if (dissolveCount > 0) append(if (hardCutCount > 0) ", $dissolveCount yumuşak geçiş)" else " ($dissolveCount yumuşak geçiş)")
            else if (hardCutCount > 0) append(")")
            append(" · ${dominantMode.labelTr}")
            if (modeSwitches > 0) append(" · $modeSwitches düzen geçişi")
            if (hasBlackBars) append(" · Kaynak siyah bant ayıklandı")
            if (anyNeuralAsdUsed) append(" · LR-ASD ONNX ($totalAsdWinSucceeded/$totalAsdWinAttempted pencere)")
            if (totalStaticDecorRejected > 0) append(" · $totalStaticDecorRejected sabit dekor elendi")
            if (qgReport.faceClipViolationsRepaired > 0) append(" · ${qgReport.faceClipViolationsRepaired} yüz taşması onarıldı")
            if (avgSharpArea < 0.98f) append(" · Net alan %${(avgSharpArea * 100).toInt()}")
        }

        val baseMetrics = CropTrackMath.evaluateCropQuality(
            resolvedMode = dominantMode,
            track = track,
            frameFaces = metricsObs.map { it.relMs to it.faces },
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
            sourceShotCount = normalizedShots.size,
            hardCutCount = hardCutCount,
            dissolveCount = dissolveCount,
            identitySwitchCount = totalIdentitySwitches,
            jitterRmsNorm = jitterRms,
            avgSharpAreaRatio = avgSharpArea,
            crossShotLeakCount = crossShotLeaks,
            directorSummaryTr = summaryTr,
            asdBackendTag = asdBackendTag,
            asdWindowsAttempted = totalAsdWinAttempted,
            asdWindowsSucceeded = totalAsdWinSucceeded,
            asdWindowsFailed = totalAsdWinFailed,
            asdEffectiveFps = maxAsdEffectiveFps,
            staticDecorTracksRejected = totalStaticDecorRejected,
            detectedContentSummary = obsSet.contentClassification?.evidenceSummaryTr.orEmpty(),
            webcamDetected = layoutPolicy.allowGamingWebcamPanel && (anyWebcamUsed || obsSet.detectedWebcamRoi != null),
            qualityGateRepairs = qgReport.repairsApplied.size,
            framingQualityScore = qgReport.framingQualityScore,
            faceClipViolationsRepaired = qgReport.faceClipViolationsRepaired,
            unfitMultiSubjectIntervals = qgReport.unfitMultiSubjectIntervalsCount,
            sourceBlackBarDetected = hasBlackBars,
            asdInferenceMs = totalAsdInferenceMs,
            faceCoverageAvailable = qgReport.faceCoverageAvailable && baseMetrics.totalFaceFrames > 0,
            framingQualityBreakdownTr = qgReport.framingQualityBreakdownTr
        )

        val timeline = qgReport.timeline.copy(
            poses = finalPoses,
            directorSummaryTr = summaryTr,
            asdBackendTag = asdBackendTag,
            activeContentRect = activeRect
        )
        val rawCropPlan = CropPlanResult(
            resolvedMode = dominantMode,
            track = track,
            sceneSummaryTr = summaryTr,
            metrics = metrics,
            sceneLogs = sceneLogs,
            fallbackWarningTr = metrics.fallbackWarningTr,
            timeline = timeline
        )
        val (enforcedPlan, _) = LayoutPolicy.enforceOnPlan(rawCropPlan, layoutPolicy)
        return DirectorPlanOutcome(enforcedPlan, enforcedPlan.timeline ?: timeline)
    }

    /**
     * Runs genuine on-device MIT-licensed `LR-ASD` ONNX inference on active-audio multi-face shots when
     * `LrAsdOnnxEngine` is ready AND a genuine high-rate visual sequence (`>= 10 Hz`) is present.
     * V4.7 upgrades:
     *  - Skips CPU ONNX inference completely on silent multi-face shots (faster without losing accuracy).
     *  - Prefers exact `sample.trackId` matching when available, else mutually exclusive nearest-track assignment
     *    so neighboring faces NEVER cross-contaminate each other's 25 Hz face crops!
     */
    private fun enrichShotWithNeuralAsdAndSpeechBand(
        shot: Shot,
        shotObs: List<FrameObservation>,
        tracking: SubjectTrackingEngine.ShotTrackingOutput,
        obsSet: ClipObservationSet,
        rgbByPtsUs: Map<Long, DecodedRgbFrame>,
        staticDecorTrackIds: Set<Int>,
        isCancelled: () -> Boolean = { false }
    ): AsdShotEnrichmentResult {
        val speechByPts = shotObs.associate { it.ptsUs to it.speechBandRatio }
        val pcm = obsSet.pcm16kMono
        val livingTracks = tracking.tracks.filterNot { it.localTrackId in staticDecorTrackIds }
        val isMultiFaceShot = livingTracks.size >= 2 && shotObs.count { it.faces.size >= 2 } >= 2
        val activeAudioFrames = shotObs.count { it.audioRms >= 0.08f || it.speechBandRatio >= 0.18f }
        val hasVoiceActivity = activeAudioFrames >= 2 || (shotObs.isNotEmpty() && shotObs.all { it.audioRms >= 0.08f })

        val neuralProbsByTrackAndPts = HashMap<Int, Map<Long, Float>>()
        var winAttempted = 0
        var winSucceeded = 0
        var winFailed = 0
        var maxEffectiveFps = 0f
        var inferenceMs = 0L

        if (isMultiFaceShot && hasVoiceActivity && pcm != null && pcm.isNotEmpty() && com.ravnex.clip.ml.LrAsdOnnxEngine.isReady()) {
            val sr = com.ravnex.clip.ml.MfccExtractor.SAMPLE_RATE
            val shotStartUs = shot.startPtsUs.coerceAtLeast(0L)
            val shotEndUs = shot.endPtsUs.coerceAtLeast(shotStartUs + 400_000L)
            val startSample = ((shotStartUs * sr) / 1_000_000L).toInt().coerceIn(0, pcm.size)
            val endSample = ((shotEndUs * sr) / 1_000_000L).toInt().coerceIn(startSample, pcm.size)
            val highRateSamples = obsSet.highRateFaceCropsByShot[shot.shotId].orEmpty()

            if (endSample - startSample >= sr / 5 && (highRateSamples.isNotEmpty() || rgbByPtsUs.isNotEmpty())) {
                val shotPcm = pcm.copyOfRange(startSample, endSample)
                val topTracks = livingTracks.sortedByDescending { it.observations.size }.take(4)
                val realObsByTrack = topTracks.associate { tr ->
                    tr.localTrackId to tr.observations.filterNot { it.isCoastedOcclusion }
                }

                // Mutually exclusive assignment of high-rate samples to tracks (exact trackId first, else nearest unique track)
                val assignedHighRateByTrack = HashMap<Int, MutableList<Pair<Long, FloatArray>>>()
                if (highRateSamples.isNotEmpty()) {
                    for (sample in highRateSamples) {
                        var ownerTrackId: Int? = sample.trackId?.takeIf { it in realObsByTrack }
                        if (ownerTrackId == null) {
                            var bestTid: Int? = null
                            var bestDistSq = 0.14f * 0.14f
                            for ((tid, realObs) in realObsByTrack) {
                                val nearest = realObs.minByOrNull { abs(it.ptsUs - sample.ptsUs) } ?: continue
                                if (abs(nearest.ptsUs - sample.ptsUs) > 450_000L) continue
                                val dx = sample.faceCenterX - nearest.faceCenterX
                                val dy = sample.faceCenterY - nearest.faceCenterY
                                val dSq = dx * dx + dy * dy
                                if (dSq < bestDistSq) {
                                    bestDistSq = dSq
                                    bestTid = tid
                                }
                            }
                            ownerTrackId = bestTid
                        }
                        if (ownerTrackId != null) {
                            assignedHighRateByTrack.getOrPut(ownerTrackId) { ArrayList() }
                                .add(sample.ptsUs to com.ravnex.clip.ml.LrAsdOnnxEngine.bytesToFloatCrop112(sample.gray112Bytes))
                        }
                    }
                }

                for (tr in topTracks) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("ASD inference cancelled")
                    val realTrackObs = realObsByTrack[tr.localTrackId].orEmpty()
                    if (realTrackObs.size < 2) continue

                    val cropsWithPts: List<Pair<Long, FloatArray>> = if (highRateSamples.isNotEmpty()) {
                        assignedHighRateByTrack[tr.localTrackId].orEmpty()
                    } else {
                        realTrackObs.mapNotNull { ob ->
                            val rgb = rgbByPtsUs[ob.ptsUs] ?: return@mapNotNull null
                            val crop = com.ravnex.clip.ml.LrAsdOnnxEngine.extractFaceCrop112FromRgb(
                                rgb.rgb, rgb.width, rgb.height, ob.faceCenterX, ob.faceCenterY, ob.faceW, ob.faceH
                            )
                            ob.ptsUs to crop
                        }
                    }
                    if (cropsWithPts.size < 6) continue

                    val seqStats = com.ravnex.clip.ml.LrAsdOnnxEngine.buildUniform25HzTrackCropsWithStats(
                        shotStartUs, shotEndUs, cropsWithPts
                    )
                    if (seqStats.effectiveInputFps > maxEffectiveFps) {
                        maxEffectiveFps = seqStats.effectiveInputFps
                    }
                    // HONESTY GATE: NEVER run neural LR-ASD on sparse 3 Hz repeated stills!
                    if (!seqStats.isGenuineTemporalSequence) continue

                    val t0 = System.currentTimeMillis()
                    val res = try {
                        com.ravnex.clip.ml.LrAsdOnnxEngine.inferTrackWindow(
                            pcm16kMono = shotPcm,
                            faceCropsGray112 = seqStats.crops,
                            effectiveVisualFps = seqStats.effectiveInputFps
                        )
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: java.util.concurrent.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        winAttempted++
                        winFailed++
                        android.util.Log.w("RavnexASD", "Neural inference failed; using AV fallback: ${e.javaClass.simpleName}")
                        null
                    } finally {
                        inferenceMs += (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    } ?: continue

                    winAttempted += res.windowsAttempted
                    winSucceeded += res.windowsSucceeded
                    winFailed += res.windowsFailed

                    if (res.windowsSucceeded == 0 || res.speakingProbs.isEmpty()) continue
                    val mapped = HashMap<Long, Float>()
                    for (ob in tr.observations) {
                        val relSec = ((ob.ptsUs - shotStartUs).coerceAtLeast(0L) / 1_000_000.0)
                        val idx = (relSec * com.ravnex.clip.ml.LrAsdOnnxEngine.TARGET_VIDEO_FPS).toInt()
                            .coerceIn(0, res.speakingProbs.lastIndex)
                        val p = res.speakingProbs[idx]
                        if (p.isFinite() && p in 0f..1f) {
                            mapped[ob.ptsUs] = p
                        }
                    }
                    if (mapped.isNotEmpty()) {
                        neuralProbsByTrackAndPts[tr.localTrackId] = mapped
                    }
                }
            }
        }

        val frames = shotObs.map { fo ->
            val sb = speechByPts[fo.ptsUs] ?: -1f
            val list = tracking.observationsByPtsUs[fo.ptsUs].orEmpty().map { ob ->
                val prob = neuralProbsByTrackAndPts[ob.localTrackId]?.get(fo.ptsUs) ?: -1f
                if (prob >= 0f || sb >= 0f) ob.copy(lrAsdProb = prob, speechBandRatio = sb) else ob
            }
            fo.ptsUs to list
        }
        return AsdShotEnrichmentResult(
            frames = frames,
            neuralUsed = winSucceeded > 0,
            windowsAttempted = winAttempted,
            windowsSucceeded = winSucceeded,
            windowsFailed = winFailed,
            effectiveFps = maxEffectiveFps,
            inferenceMs = inferenceMs
        )
    }

    /**
     * Sub-segments frames within a single continuous shot ONLY when subject count composition changes
     * sustainably (>= 1.05 s & >= 3 consecutive frames) AND does NOT immediately bounce back within 1.2 s!
     * Real hard cuts already started a brand-new `Shot` with 0 ms latency; intra-shot regime switches
     * must ignore brief side-profile face drops and passersby crossing behind a speaker!
     */
    private fun segmentShotByCompositionRegime(shotObs: List<FrameObservation>, shot: Shot): List<List<FrameObservation>> {
        if (shotObs.size <= 5) return listOf(shotObs)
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
            // Brief 1-frame NONE dropout inside SOLO/DUO never breaks an active regime
            if (b == Regime.NONE && curRegime != Regime.NONE) {
                continue
            }
            if (b != pendingRegime) {
                pendingRegime = b
                pendingStartIdx = i
            } else {
                val sustainedUs = shotObs[i].ptsUs - shotObs[pendingStartIdx].ptsUs
                val count = i - pendingStartIdx + 1
                val meaningfulChange = (curRegime == Regime.DUO && b == Regime.SOLO) ||
                    (curRegime == Regime.SOLO && b == Regime.DUO) ||
                    (curRegime == Regime.GROUP && b != Regime.GROUP) ||
                    (curRegime != Regime.GROUP && b == Regime.GROUP)
                if (meaningfulChange && count >= 3 && sustainedUs >= 1_050_000L && pendingStartIdx > segStart) {
                    // Bounce-back guard: if a passerby briefly triggers DUO/GROUP and disappears within 1.2s,
                    // returning directly to `curRegime`, do NOT split the continuous shot!
                    val bouncesBackSoon = (curRegime == Regime.SOLO && (b == Regime.DUO || b == Regime.GROUP)) &&
                        (i + 1 until shotObs.size).any { k ->
                            (shotObs[k].ptsUs - shotObs[i].ptsUs) <= 1_200_000L && buckets[k] == curRegime
                        }
                    if (!bouncesBackSoon) {
                        segments += shotObs.subList(segStart, pendingStartIdx)
                        segStart = pendingStartIdx
                        curRegime = b
                        pendingRegime = null
                        pendingStartIdx = -1
                    }
                }
            }
        }
        segments += shotObs.subList(segStart, shotObs.size)
        return segments
    }

    private fun classifyRegime(faces: List<DetectedFaceSample>): Regime {
        val prom = faces.filter { it.normW >= 0.048f && it.normH >= 0.056f }
        if (prom.isEmpty()) return Regime.NONE
        if (prom.size == 1) return Regime.SOLO
        val sorted = prom.sortedByDescending { it.normW * it.normH }
        val a0 = sorted[0].normW * sorted[0].normH
        val a1 = sorted[1].normW * sorted[1].normH
        // Dominant foreground speaker (> 2.2x area of distant passerby/background person) stays SOLO!
        if (a1 > 0f && a0 / a1 >= 2.2f && sorted[0].normW >= 0.095f) return Regime.SOLO
        return if (prom.size >= 3) Regime.GROUP else Regime.DUO
    }

    private fun resolveSpanWebcamRoi(
        spanObs: List<FrameObservation>,
        obsSet: ClipObservationSet,
        cropSettings: SmartCropSettings,
        contentType: VideoContentType,
        motionRatio: Float,
        explicitHint: Boolean,
        rgbByPtsUs: Map<Long, DecodedRgbFrame>,
        shot: Shot? = null,
        spanIdx: Int = 0,
        shotPreviousWebcamRoi: WebcamOverlayRoi? = null,
        spanDurUs: Long = 0L
    ): WebcamOverlayRoi? {
        // 1. User per-source manual webcam ROI override (STRICTLY scoped to matching source fingerprint!)
        val manualRect = cropSettings.manualWebcamRoi
        if (manualRect != null && manualRect.width >= 0.06f && manualRect.height >= 0.06f) {
            val fpMatches = if (obsSet.sourceFingerprint.isNotBlank()) {
                cropSettings.manualRoiSourceFingerprint.isNotBlank() &&
                    cropSettings.manualRoiSourceFingerprint == obsSet.sourceFingerprint
            } else {
                // Allow headless unit tests that construct ClipObservationSet without a fingerprint
                cropSettings.manualRoiSourceFingerprint.isBlank()
            }
            if (fpMatches) {
                val facesInRoi = spanObs.flatMap { it.faces }.filter { f ->
                    f.normX in manualRect.left..(manualRect.left + manualRect.width) &&
                        f.normY in manualRect.top..(manualRect.top + manualRect.height)
                }
                val fx = if (facesInRoi.isNotEmpty()) medianOf(facesInRoi.map { it.normX }) else manualRect.left + manualRect.width * 0.5f
                val fy = if (facesInRoi.isNotEmpty()) medianOf(facesInRoi.map { it.normY }) else manualRect.top + manualRect.height * 0.42f
                val fw = if (facesInRoi.isNotEmpty()) medianOf(facesInRoi.map { it.normW }) else manualRect.width * 0.45f
                val fh = if (facesInRoi.isNotEmpty()) medianOf(facesInRoi.map { it.normH }) else manualRect.height * 0.52f
                return WebcamOverlayRoi(
                    rect = manualRect,
                    faceCenterX = fx,
                    faceCenterY = fy,
                    faceW = fw,
                    faceH = fh,
                    shape = OverlayMaskShape.ROUNDED_RECT,
                    anchor = WebcamAnchor.CUSTOM,
                    confidence = 0.99f,
                    hasHardBorder = true,
                    borderPersistence = 1f,
                    exteriorMotionScore = 15f,
                    presenceRatio = 1f,
                    isManualOverride = true,
                    reason = "Kullanıcı manuel webcam ROI"
                )
            }
        }

        // 2. Span-level multi-frame RGB/border/motion/face WebcamOverlayDetector (handles ALL corners, sides, inset, circle, chroma!)
        val visualSamples = ArrayList<VisualFrameSample>(spanObs.size)
        if (rgbByPtsUs.isNotEmpty()) {
            val rgbKeys = rgbByPtsUs.keys.sorted()
            for (obs in spanObs) {
                val exact = rgbByPtsUs[obs.ptsUs] ?: run {
                    var bestKey: Long? = null
                    var bestDiff = 260_000L
                    for (k in rgbKeys) {
                        val d = abs(k - obs.ptsUs)
                        if (d < bestDiff) {
                            bestDiff = d
                            bestKey = k
                        }
                    }
                    bestKey?.let { rgbByPtsUs[it] }
                }
                if (exact != null) {
                    visualSamples += VisualFrameSample(
                        ptsUs = obs.ptsUs,
                        width = exact.width,
                        height = exact.height,
                        rgb = exact.rgb,
                        faces = obs.faces,
                        ocrBoxes = obs.ocrBoxes
                    )
                }
            }
        }
        val hudScore = obsSet.contentClassification?.hudScore ?: 0f
        val gamingHint = explicitHint || contentType == VideoContentType.GAMING ||
            obsSet.contentClassification?.resolvedUiContentType == VideoContentType.GAMING
        val isHardCutStart = shot != null && shot.transitionType == TransitionType.HARD_CUT && spanIdx == 0

        if (visualSamples.size >= 3) {
            val spanDetected = WebcamOverlayDetector.detectWebcamOverlay(
                frames = visualSamples,
                hudEvidenceScore = hudScore,
                explicitGamingHint = gamingHint
            )
            if (spanDetected != null) return spanDetected

            // Intra-shot temporal hysteresis ONLY (STRICTLY reset at hard cuts!):
            // If the streamer briefly leaned out of frame inside the SAME continuous shot while the
            // webcam overlay border physically persists on screen, hold the verified ROI cleanly.
            if (!isHardCutStart && spanIdx > 0 && shotPreviousWebcamRoi != null && spanDurUs <= 2_500_000L) {
                val persist = WebcamOverlayDetector.verifyExistingRoiPersistence(visualSamples, shotPreviousWebcamRoi)
                if (persist >= 0.48f) {
                    return shotPreviousWebcamRoi.copy(reason = "${shotPreviousWebcamRoi.reason} (kısa kamera kaybı histerezisi)")
                }
            }

            // NEVER carry over a clip-level webcam ROI across a hard cut or cutscene unless BOTH border
            // persistence AND face presence inside the exact ROI are newly re-verified in THIS shot's pixels!
            val clipRoi = obsSet.detectedWebcamRoi
            if (clipRoi != null && !isHardCutStart) {
                val persist = WebcamOverlayDetector.verifyExistingRoiPersistence(visualSamples, clipRoi)
                val stillPresent = spanObs.count { o ->
                    o.faces.any { f ->
                        f.normX in (clipRoi.rect.left - 0.03f)..(clipRoi.rect.left + clipRoi.rect.width + 0.03f) &&
                            f.normY in (clipRoi.rect.top - 0.03f)..(clipRoi.rect.top + clipRoi.rect.height + 0.03f)
                    }
                }.toFloat() / spanObs.size.coerceAtLeast(1)
                if (stillPresent >= 0.40f && persist >= 0.48f) return clipRoi
            }
            return null
        }

        // 3. Pre-verified clip-level webcam ROI ONLY when RGB frames weren't passed into span (e.g. lightweight tests)
        //    and NOT across an unverified hard cut where the face vanished!
        val clipRoi = obsSet.detectedWebcamRoi
        if (clipRoi != null && (clipRoi.isManualOverride || clipRoi.hasHardBorder || clipRoi.confidence >= 0.65f)) {
            val stillPresent = spanObs.count { o ->
                o.faces.any { f ->
                    f.normX in (clipRoi.rect.left - 0.04f)..(clipRoi.rect.left + clipRoi.rect.width + 0.04f) &&
                        f.normY in (clipRoi.rect.top - 0.04f)..(clipRoi.rect.top + clipRoi.rect.height + 0.04f)
                }
            }.toFloat() / spanObs.size.coerceAtLeast(1)
            if (stillPresent >= 0.40f || clipRoi.isManualOverride) return clipRoi
        }

        // 4. Observation-only fallback STRICTLY restricted to explicit GAMING mode when RGB frames are completely
        //    absent (e.g. headless unit tests) AND ONLY a single stationary corner face exists (NEVER in AUTO,
        //    NEVER in multi-person rooms, NEVER picking "smallest corner face" from a group!).
        val isSingleSubjectOnly = spanObs.all { it.faces.size <= 1 }
        if (rgbByPtsUs.isEmpty() && contentType == VideoContentType.GAMING && isSingleSubjectOnly) {
            val strictCorner = CropTrackMath.isStrictGamingCornerWebcam(spanObs, motionRatio, contentType)
            if (strictCorner) {
                val camFaces = spanObs.mapNotNull { o ->
                    o.faces.firstOrNull { f ->
                        f.normW in 0.04f..0.22f && f.normH <= 0.34f &&
                            (f.normX <= 0.26f || f.normX >= 0.74f) &&
                            (f.normY <= 0.34f || f.normY >= 0.66f)
                    }
                }
                if (camFaces.size.toFloat() / spanObs.size.coerceAtLeast(1) >= 0.55f) {
                    val fx = medianOf(camFaces.map { it.normX })
                    val fy = medianOf(camFaces.map { it.normY })
                    val fw = medianOf(camFaces.map { it.normW })
                    val fh = medianOf(camFaces.map { it.normH })
                    val boxW = (fw * 2.35f).coerceIn(0.14f, 0.32f)
                    val boxH = (fh * 2.15f).coerceIn(0.16f, 0.36f)
                    val left = (fx - boxW * 0.50f).coerceIn(0f, (1f - boxW).coerceAtLeast(0f))
                    val top = (fy - boxH * 0.42f).coerceIn(0f, (1f - boxH).coerceAtLeast(0f))
                    val anchor = when {
                        fx < 0.35f && fy < 0.40f -> WebcamAnchor.TOP_LEFT
                        fx > 0.65f && fy < 0.40f -> WebcamAnchor.TOP_RIGHT
                        fx < 0.35f && fy > 0.60f -> WebcamAnchor.BOTTOM_LEFT
                        else -> WebcamAnchor.BOTTOM_RIGHT
                    }
                    return WebcamOverlayRoi(
                        rect = NormalizedCropRect(left, top, boxW, boxH),
                        faceCenterX = fx,
                        faceCenterY = fy,
                        faceW = fw,
                        faceH = fh,
                        shape = OverlayMaskShape.ROUNDED_RECT,
                        anchor = anchor,
                        confidence = 0.72f,
                        hasHardBorder = false,
                        borderPersistence = 0f,
                        exteriorMotionScore = motionRatio * 20f,
                        presenceRatio = camFaces.size.toFloat() / spanObs.size.coerceAtLeast(1),
                        isManualOverride = false,
                        reason = "Açık oyun modu sabit köşe kamerası (${anchor.id})"
                    )
                }
            }
        }
        return null
    }

    /**
     * Explicit cost-function evaluator per composition span & target aspect (Section 9):
     * Lower cost wins; invalid candidates (e.g. split failing 5 gates or blur disabled) are strictly eliminated!
     */
    private fun chooseBestLayoutForSpan(
        spanObs: List<FrameObservation>,
        spanDurUs: Long,
        obsSet: ClipObservationSet,
        requestedMode: CropMode,
        targetAspect: Float,
        contentType: VideoContentType,
        cropSettings: SmartCropSettings,
        warnings: MutableList<String>,
        rgbByPtsUs: Map<Long, DecodedRgbFrame> = emptyMap(),
        layoutPolicy: ResolvedLayoutPolicy = LayoutPolicy.resolve(cropSettings),
        shot: Shot? = null,
        spanIdx: Int = 0,
        shotPreviousWebcamRoi: WebcamOverlayRoi? = null
    ): LayoutOptionEval {
        val effectiveContentType = if (contentType == VideoContentType.AUTO &&
            obsSet.contentClassification != null &&
            obsSet.contentClassification.confidence >= 0.48f
        ) {
            obsSet.contentClassification.resolvedUiContentType
        } else {
            contentType
        }
        val srcAspect = obsSet.srcDisplayW.toFloat() / obsSet.srcDisplayH.toFloat().coerceAtLeast(1f)
        val aspectDelta = abs(srcAspect - targetAspect) / max(srcAspect, targetAspect).coerceAtLeast(0.1f)
        val blurAllowed = layoutPolicy.allowBlurBackground
        val splitPref = layoutPolicy.splitPreference
        val rejectedNotes = mutableListOf<String>()

        // Explicit user mode overrides (honored strictly within LayoutPolicy!)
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
        var ocrRichFrames = 0
        for (o in spanObs) {
            if (o.motionPos != null) motionFrames++
            if (o.faces.isNotEmpty()) faceFrames++
            if (o.ocrBoxes.size >= 2) ocrRichFrames++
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
        val hasVerifiedOcrSlide = (ocrRichFrames / total) >= 0.30f ||
            (obsSet.contentClassification?.ocrSummary?.slideOrScreenScore ?: 0f) >= 0.45f

        // Helper: validate split for this span respecting user LayoutPolicy and broadcast quality gates
        fun evaluateSplit(forceStacked: Boolean?): LayoutOptionEval {
            if (!layoutPolicy.allowSplitScreen) {
                return LayoutOptionEval(CropMode.SPLIT_SCREEN, null, false, null, 0f, 99f, false, "", "split_disabled_by_layout_policy")
            }
            if (requestedMode == CropMode.SMART_AUTO && spanDurUs < 1_100_000L) {
                return LayoutOptionEval(CropMode.SPLIT_SCREEN, null, false, null, 0f, 99f, false, "", "split_rejected:span_too_short")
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
            val sepList = ArrayList<Float>(multiFrames.size)
            val sizeRatioList = ArrayList<Float>(multiFrames.size)
            var lastReject = "split_validation_failed"
            for (o in multiFrames) {
                val topTwo = o.faces.sortedByDescending { it.normW * it.normH }.take(2)
                val sizeRatio = min(topTwo[0].normW, topTwo[1].normW) / max(topTwo[0].normW, topTwo[1].normW).coerceAtLeast(0.001f)
                // Reject huge foreground-vs-background scale mismatch (background passerby is NEVER split-screened!)
                if (sizeRatio < 0.48f) {
                    lastReject = "face_scale_mismatch_${"%.2f".format(sizeRatio)}"
                    continue
                }
                val sol = CropTrackMath.validateSplitScreenPanels(
                    faceA = topTwo[0], faceB = topTwo[1], allFaces = o.faces,
                    srcDisplayW = obsSet.srcDisplayW, srcDisplayH = obsSet.srcDisplayH,
                    targetAspect = targetAspect, faceSafeMargin = cropSettings.faceSafeMargin,
                    forceStacked = effectiveStack
                )
                if (sol.isValid) {
                    validCount++
                    sepList += abs(topTwo[0].normX - topTwo[1].normX)
                    sizeRatioList += sizeRatio
                    if (sol.stackedVertical) stackedVotes++
                } else {
                    lastReject = sol.rejectReason
                }
            }
            val passRatio = validCount.toFloat() / multiFrames.size.toFloat()
            val stacked = stackedVotes >= (validCount - stackedVotes)
            val isExplicitSplitPref = splitPref == SplitPreference.TOP_BOTTOM || splitPref == SplitPreference.LEFT_RIGHT
            val isPodcast = effectiveContentType == VideoContentType.PODCAST_INTERVIEW

            // General AUTO (movies/interviews/vlogs) must NOT unnecessarily split unless truly symmetric sit-down dual speakers!
            val requiredPassRatio = if (isPodcast || requestedMode == CropMode.SPLIT_SCREEN || isExplicitSplitPref) 0.70f else 0.82f
            val medSep = if (sepList.isNotEmpty()) medianOf(sepList) else 0f
            val medSizeRatio = if (sizeRatioList.isNotEmpty()) medianOf(sizeRatioList) else 0f
            val passesAutoSymmetry = isPodcast || requestedMode == CropMode.SPLIT_SCREEN || isExplicitSplitPref ||
                (spanDurUs >= 2_000_000L && duoRatio >= 0.75f && targetAspect < 0.85f && medSep >= 0.40f && medSizeRatio >= 0.62f)

            return if (passRatio >= requiredPassRatio && passesAutoSymmetry) {
                val cost = when {
                    isPodcast || isExplicitSplitPref -> 0.20f
                    else -> 0.27f
                }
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
                val rejectDetail = if (!passesAutoSymmetry) "auto_prefers_fullbleed_speaker" else lastReject
                LayoutOptionEval(CropMode.SPLIT_SCREEN, stacked, false, null, 0f, 99f, false, "", "split_rejected:$rejectDetail")
            }
        }

        // Explicit SPLIT_SCREEN request: strictly honors LayoutPolicy, then tries user orientation with honest fallback!
        if (requestedMode == CropMode.SPLIT_SCREEN) {
            val sp = evaluateSplit(null)
            if (sp.valid) return sp
            val warn = if (!layoutPolicy.allowSplitScreen) {
                "Bölünmüş ekran politikası 'Kapalı' olduğu için güvenli tek kadraja geçildi."
            } else {
                "Bölünmüş ekran güvenlik kontrolünden geçemedi (${sp.rejectNote.removePrefix("split_rejected:")}); yüz kesmeden güvenli tek kadraja geçildi."
            }
            warnings += warn
            val (fitsGroup, _) = CropTrackMath.canFitGroupInSingleCrop(spanObs, obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect, cropSettings.faceSafeMargin)
            return if (fitsGroup || faceRatio >= 0.25f) {
                LayoutOptionEval(CropMode.FACE_TRACK, null, fitsGroup, null, 1f, 0.30f, true, warn, "manual_split_fallback")
            } else {
                LayoutOptionEval(CropMode.OBJECT_TRACK, null, false, null, 1f, 0.45f, true, warn, "manual_split_fallback")
            }
        }

        // Explicit GAMING_FACECAM request: strictly honors LayoutPolicy AND NEVER fabricates fake corner webcam!
        if (requestedMode == CropMode.GAMING_FACECAM) {
            if (!layoutPolicy.allowGamingWebcamPanel) {
                val warn = if (!layoutPolicy.allowMultiPanel) {
                    "Genel Bölünmüş Ekran 'Kapalı' olduğu için Oyun + Yüz Kamerası paneli kapatıldı; tek kare kadraj kullanılıyor."
                } else {
                    "Oyun Yüz Kamerası Paneli 'Kapalı' olduğu için tek kare oyun/konu kadrajı kullanılıyor."
                }
                warnings += warn
                return if (targetAspect >= 1.25f) {
                    LayoutOptionEval(CropMode.FIT, null, false, null, 1f, 0.15f, true, warn, "policy_gaming_panel_disabled")
                } else if (soloRatio >= 0.55f && groupRatio < 0.25f) {
                    LayoutOptionEval(CropMode.FACE_TRACK, null, false, null, 1f, 0.22f, true, warn, "policy_gaming_panel_disabled")
                } else {
                    LayoutOptionEval(CropMode.OBJECT_TRACK, null, false, null, 1f, 0.22f, true, warn, "policy_gaming_panel_disabled")
                }
            }
            if (targetAspect >= 1.25f && cropSettings.gamingPanelStyle != GamingPanelStyle.PIP_OVERLAY) {
                return LayoutOptionEval(CropMode.FIT, null, false, null, 1f, 0.15f, true, "Geniş oranda oyun + HUD tam görünürlük")
            }
            val verifiedCam = resolveSpanWebcamRoi(
                spanObs = spanObs,
                obsSet = obsSet,
                cropSettings = cropSettings,
                contentType = effectiveContentType,
                motionRatio = motionRatio,
                explicitHint = true,
                rgbByPtsUs = rgbByPtsUs,
                shot = shot,
                spanIdx = spanIdx,
                shotPreviousWebcamRoi = shotPreviousWebcamRoi,
                spanDurUs = spanDurUs
            )
            if (verifiedCam != null) {
                return LayoutOptionEval(
                    mode = CropMode.GAMING_FACECAM,
                    stackedVertical = null,
                    useGroupSingleFrame = false,
                    blurFgBox = null,
                    sharpAreaRatio = 1f,
                    cost = 0.18f,
                    valid = true,
                    reason = "Doğrulanmış oyun + yüz kamerası (${verifiedCam.anchor.id})",
                    webcamRoi = verifiedCam
                )
            }
            val warn = "Bu sahnede sabit yüz kamerası doğrulanamadı; sahte kamera kutusu yerine temiz oyun/konu kadrajı kullanıldı (isterseniz Manuel ROI ile işaretleyebilirsiniz)."
            warnings += warn
            return if (soloRatio >= 0.55f && groupRatio < 0.25f) {
                LayoutOptionEval(CropMode.FACE_TRACK, null, false, null, 1f, 0.28f, true, warn, "gaming_no_webcam_fallback")
            } else {
                LayoutOptionEval(CropMode.OBJECT_TRACK, null, false, null, 1f, 0.28f, true, warn, "gaming_no_webcam_fallback")
            }
        }

        // SMART_AUTO Cost-Function Evaluation:
        val candidates = mutableListOf<LayoutOptionEval>()

        // 1. V4.5.2 Region-Based Webcam Overlay Detection:
        //    STRICTLY gated by `layoutPolicy.allowGamingWebcamPanel` (NEVER emits GAMING_FACECAM when Split OFF or Gaming Panel OFF!)
        val verifiedWebcamRoi = if (layoutPolicy.allowGamingWebcamPanel) {
            resolveSpanWebcamRoi(
                spanObs = spanObs,
                obsSet = obsSet,
                cropSettings = cropSettings,
                contentType = effectiveContentType,
                motionRatio = motionRatio,
                explicitHint = false,
                rgbByPtsUs = rgbByPtsUs,
                shot = shot,
                spanIdx = spanIdx,
                shotPreviousWebcamRoi = shotPreviousWebcamRoi,
                spanDurUs = spanDurUs
            )
        } else null
        val isGamingCorner = verifiedWebcamRoi != null && layoutPolicy.allowGamingWebcamPanel
        if (isGamingCorner) {
            if (targetAspect >= 1.25f && cropSettings.gamingPanelStyle != GamingPanelStyle.PIP_OVERLAY) {
                candidates += LayoutOptionEval(
                    CropMode.FIT, null, false, null, 1f, 0.08f, true,
                    "Oyun + HUD geniş oranda tam kare", webcamRoi = verifiedWebcamRoi
                )
            } else {
                val gamingCost = if (layoutPolicy.gamingWebcamPreference == com.ravnex.clip.model.GamingWebcamPreference.ON) 0.06f else 0.08f
                candidates += LayoutOptionEval(
                    CropMode.GAMING_FACECAM, null, false, null, 1f, gamingCost, true,
                    "Doğrulanmış yüz kamerası (${verifiedWebcamRoi!!.anchor.id}) + oyun akışı -> Oyun + Kamera",
                    webcamRoi = verifiedWebcamRoi
                )
            }
        } else if (!layoutPolicy.allowGamingWebcamPanel) {
            rejectedNotes += "gaming_webcam_panel_disabled_by_policy"
        }

        // 2. Solo close-up / single speaker -> ALWAYS full-bleed FACE_TRACK (ZERO blur, ZERO split!)
        if (!isGamingCorner && soloRatio >= 0.42f && groupRatio < 0.30f && duoRatio < 0.40f) {
            candidates += LayoutOptionEval(
                mode = CropMode.FACE_TRACK, stackedVertical = null, useGroupSingleFrame = false,
                blurFgBox = null, sharpAreaRatio = 1f, cost = 0.10f, valid = true,
                reason = "Tek konuşmacı yakın çekim -> Tam ekran keskin takip (sıfır blur)"
            )
        }

        // 3. Multi-person (duo or 3+ group): test Group-Fit-First BEFORE split or blur!
        if (!isGamingCorner && (duoRatio >= 0.35f || groupRatio >= 0.30f)) {
            val (fitsInOne, _) = CropTrackMath.canFitGroupInSingleCrop(
                spanObs, obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect, cropSettings.faceSafeMargin
            )
            if (fitsInOne) {
                // Single crisp unsplit frame containing ALL subjects cleanly beats both split and blur!
                candidates += LayoutOptionEval(
                    mode = CropMode.FACE_TRACK, stackedVertical = null, useGroupSingleFrame = true,
                    blurFgBox = null, sharpAreaRatio = 1f,
                    cost = if (groupRatio >= 0.30f || effectiveContentType != VideoContentType.PODCAST_INTERVIEW) 0.14f else 0.28f,
                    valid = true,
                    reason = "Çok kişili sahne tek keskin kadraja sığdı (sıfır blur, sıfır bölme çizgisi)"
                )
            } else {
                rejectedNotes += "single_frame_cannot_fit_all_subjects_uncut"
            }

            // Evaluate 5-gate split screen ONLY when LayoutPolicy allows it and for sustained 2-speaker scenes (< 1.20 aspect)
            if (layoutPolicy.allowSplitScreen && duoRatio >= 0.55f && groupRatio < 0.25f && targetAspect < 1.20f) {
                val sp = evaluateSplit(null)
                if (sp.valid) {
                    candidates += sp
                } else {
                    rejectedNotes += sp.rejectNote
                }
            } else if (!layoutPolicy.allowSplitScreen) {
                rejectedNotes += "split_disabled_by_layout_policy"
            }

            // Evaluate crisp full-bleed active speaker (preferred in general AUTO cinema/dialogue over unnecessary split!)
            if (groupRatio < 0.46f) {
                val activeCost = when {
                    !layoutPolicy.allowSplitScreen -> 0.22f
                    effectiveContentType == VideoContentType.PODCAST_INTERVIEW -> 0.42f
                    else -> 0.24f
                }
                candidates += LayoutOptionEval(
                    mode = CropMode.FACE_TRACK, stackedVertical = null, useGroupSingleFrame = false,
                    blurFgBox = null, sharpAreaRatio = 1f, cost = activeCost, valid = true,
                    reason = "Aktif konuşmacı tam ekran takibi"
                )
            }

            // Evaluate BLUR_BG STRICTLY as last resort: sustained 3+ wide group (>= 46% frames & >= 1.0s) that cannot fit in 1 sharp frame!
            if (groupRatio >= 0.46f && !fitsInOne && spanDurUs >= 1_000_000L) {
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

        // 4. Fallback single-face or face-free scene (V4.5+ fix: NEVER trigger BLUR_BG on cinema/gaming/vlog texture
        //    without explicit EDUCATION content type or verified OCR slide evidence -> fixes cinema_cuts & 5268/5270/5272!)
        if (candidates.isEmpty()) {
            val persistentScreen = computePersistentScreenBox(spanObs, minPresenceRatio = 0.58f)
            if (faceRatio >= 0.18f) {
                candidates += LayoutOptionEval(
                    CropMode.FACE_TRACK, null, false, null, 1f, 0.25f, true,
                    "Aktif konuşmacı takibi"
                )
            } else if (persistentScreen != null &&
                (targetAspect >= 1.25f || effectiveContentType == VideoContentType.EDUCATION || (hasVerifiedOcrSlide && persistentScreen.width >= 0.52f))
            ) {
                val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, persistentScreen, targetAspect)
                if (targetAspect < 0.85f && blurAllowed && effectiveContentType != VideoContentType.EDUCATION && hasVerifiedOcrSlide) {
                    candidates += LayoutOptionEval(
                        CropMode.BLUR_BG, null, false, persistentScreen, sharp, 0.21f, true,
                        "Doğrulanmış sunum/ekran metni -> Okunaklı ön plan (%${(sharp * 100).toInt()} net alan) + bokeh"
                    )
                } else {
                    val fullSharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
                    candidates += LayoutOptionEval(
                        CropMode.FIT, null, false, null, fullSharp, 0.20f, true,
                        "Ekran/sunum içeriği algılandı -> Bilgi kayıpsız FIT"
                    )
                }
            } else if (targetAspect >= 1.25f || effectiveContentType == VideoContentType.EDUCATION) {
                val sharp = computeSharpAreaRatio(obsSet.srcDisplayW, obsSet.srcDisplayH, NormalizedCropRect(0f, 0f, 1f, 1f), targetAspect)
                candidates += LayoutOptionEval(
                    CropMode.FIT, null, false, null, sharp, 0.22f, true,
                    "Yüzsüz sunum/ekran sahnesi -> Bilgi kayıpsız FIT"
                )
            } else {
                candidates += LayoutOptionEval(
                    CropMode.OBJECT_TRACK, null, false, null, 1f, 0.35f, true,
                    if (effectiveContentType == VideoContentType.GAMING) {
                        "Tam ekran oyun aksiyonu (sıfır gereksiz blur)"
                    } else if (persistentScreen != null) {
                        "Ekran/monitör odaklı sabit tam ekran kadraj (sıfır gereksiz blur)"
                    } else {
                        "Ana nesne ve zemin/lamba/kapı bastırmalı tam ekran kadraj"
                    }
                )
            }
        }

        val winner = candidates.filter { it.valid }.minBy { it.cost }
        val finalReject = (rejectedNotes + if (winner.rejectNote.isNotBlank()) listOf(winner.rejectNote) else emptyList())
            .filter { it.isNotBlank() }.distinct().joinToString("; ")
        return winner.copy(rejectNote = finalReject)
    }

    /**
     * Returns the median meaningful screen/monitor/slide box when consistently present across the span.
     */
    private fun computePersistentScreenBox(
        spanObs: List<FrameObservation>,
        minPresenceRatio: Float = 0.42f
    ): NormalizedCropRect? {
        if (spanObs.isEmpty()) return null
        val boxes = spanObs.mapNotNull { it.screenBox }
        if (boxes.size.toFloat() / spanObs.size.toFloat() < minPresenceRatio) return null
        val left = medianOf(boxes.map { it.left }).coerceIn(0f, 0.90f)
        val top = medianOf(boxes.map { it.top }).coerceIn(0f, 0.90f)
        val width = medianOf(boxes.map { it.width }).coerceIn(0.14f, 1f - left)
        val height = medianOf(boxes.map { it.height }).coerceIn(0.14f, 1f - top)
        return NormalizedCropRect(left, top, width, height)
    }

    /** Rejects studio-lamp corners, floor reflections, ceiling lights, and door edges in face-free scenes. */
    private fun isInteriorSubjectPoint(
        pt: Pair<Float, Float>?,
        activeRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f)
    ): Boolean {
        if (pt == null) return false
        val relX = (pt.first - activeRect.left) / activeRect.width.coerceAtLeast(0.1f)
        val relY = (pt.second - activeRect.top) / activeRect.height.coerceAtLeast(0.1f)
        return relX in 0.22f..0.78f && relY in 0.24f..0.62f
    }

    private data class ResolvedFaceFrame(
        val ptsUs: Long,
        val isBoundary: Boolean,
        val isVirtualCut: Boolean,
        val layoutId: Int,
        val rawX: Float,
        val rawY: Float,
        val faceW: Float,
        val faceH: Float,
        val conf: Float,
        val isRealDetection: Boolean,
        val reason: String
    )

    /**
     * Generates exact frame poses for ONE layout segment `[spanStartUs, spanEndUs)` using:
     *  - Active content area exclusion (baked-in black bars excluded from crop width/height & framing center)
     *  - Offline look-ahead initial ROI inside this SAME shot (ZERO old-shot ROI bleed!)
     *  - Tier 1: Shot/Turn-Level Broadcast Tripod Lock (0.000 camera jitter ONLY when every real face stays safely uncut!)
     *  - Tier 2: Profile-Tuned Predictive Lookahead + Acceleration-Limited Sled + Hard Face-Edge Safety Catch-Up!
     *  - Distinct CROSSTALK_BOTH handling + brief dropout steady hold + zero midpoint slam on `UNCERTAIN_OFFSCREEN`!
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
        rgbByPtsUs: Map<Long, DecodedRgbFrame>,
        staticDecorTrackIds: Set<Int> = emptySet()
    ): Triple<List<CropPose>, Int, Int> {
        val poses = ArrayList<CropPose>(spanObs.size + 1)
        val speed = cropSettings.trackingSpeed.coerceIn(0.45f, 1.6f)
        val activeRect = obsSet.activeContentRect
        val hasBlackBars = obsSet.sourceBlackBarDetected || !SourceActiveAreaDetector.isFullFrame(activeRect)
        val poseActiveRect: NormalizedCropRect? = if (hasBlackBars) activeRect else null
        val actCenterX = activeRect.left + activeRect.width * 0.5f
        val actCenterY = activeRect.top + activeRect.height * 0.44f

        val srcAspect = obsSet.srcDisplayW.toFloat() / obsSet.srcDisplayH.toFloat().coerceAtLeast(1f)
        val activeSrcAspect = (obsSet.srcDisplayW.toFloat() * activeRect.width) /
            (obsSet.srcDisplayH.toFloat() * activeRect.height).coerceAtLeast(1f)
        val baseCropW = if (activeSrcAspect > targetAspect) {
            (activeRect.height * (targetAspect / srcAspect)).coerceIn(0.08f, activeRect.width)
        } else activeRect.width
        val baseCropH = if (activeSrcAspect > targetAspect) {
            activeRect.height
        } else (activeRect.width * (srcAspect / targetAspect)).coerceIn(0.08f, activeRect.height)

        var speakerSwitches = 0
        var lowConfFallbacks = 0
        val maxAutoZoom = cropSettings.maxAutoZoom.coerceIn(1.0f, 2.5f)
        val fg = chosen.blurFgBox ?: activeRect
        val persistentScreen = computePersistentScreenBox(spanObs, minPresenceRatio = 0.58f)
        val screenCenter: Pair<Float, Float>? = persistentScreen?.let {
            (it.left + it.width * 0.5f).coerceIn(0.10f, 0.90f) to (it.top + it.height * 0.5f).coerceIn(0.16f, 0.72f)
        }

        // Offline look-ahead within THIS SAME SHOT (<= 650ms) so first post-cut frame NEVER starts on empty center
        val lookAheadObs = spanObs.firstOrNull {
            (it.ptsUs - spanStartUs) <= 650_000L && it.faces.isNotEmpty()
        } ?: spanObs.firstOrNull { it.faces.isNotEmpty() }

        val lookAheadFocus: Pair<Float, Float> = lookAheadObs?.let { o ->
            val tracked = tracking.observationsByPtsUs[o.ptsUs].orEmpty()
                .filterNot { it.localTrackId in staticDecorTrackIds }
            val primary = tracked.maxByOrNull { it.faceW * it.faceH }
            if (primary != null) primary.frameCenterX to primary.frameCenterY
            else {
                val f = o.faces.maxByOrNull { it.normW * it.normH }
                if (f != null) f.normX to (f.normY + f.normH * 0.14f).coerceIn(0.18f, 0.72f) else (actCenterX to actCenterY)
            }
        } ?: screenCenter
            ?: spanObs.firstOrNull { isInteriorSubjectPoint(it.motionPos, activeRect) }?.motionPos
            ?: (actCenterX to actCenterY)

        when (chosen.mode) {
            CropMode.FIT -> {
                for ((idx, obs) in spanObs.withIndex()) {
                    val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.FIT,
                        centerX = actCenterX, centerY = activeRect.top + activeRect.height * 0.5f, zoom = 1f,
                        interpolation = if (idx == 0) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = 1f, decisionReason = chosen.reason, sharpAreaRatio = chosen.sharpAreaRatio,
                        activeContentRect = poseActiveRect
                    )
                }
                return Triple(poses, 0, 0)
            }

            CropMode.BLUR_BG -> {
                for ((idx, obs) in spanObs.withIndex()) {
                    val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.BLUR_BG, centerX = actCenterX, centerY = activeRect.top + activeRect.height * 0.5f, zoom = 1f,
                        fgLeft = fg.left, fgTop = fg.top, fgWidth = fg.width, fgHeight = fg.height,
                        interpolation = if (idx == 0) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = 1f, decisionReason = chosen.reason, sharpAreaRatio = chosen.sharpAreaRatio,
                        activeContentRect = poseActiveRect
                    )
                }
                return Triple(poses, 0, 0)
            }

            CropMode.SPLIT_SCREEN -> {
                // Pre-collect valid split observations for offline panel Tripod Lock + stable zoom!
                data class SplitRaw(
                    val ptsUs: Long, val valid: Boolean,
                    val ax: Float, val ay: Float, val aw: Float, val ah: Float, val za: Float,
                    val bx: Float, val by: Float, val bw: Float, val bh: Float, val zb: Float
                )
                var lastAX = 0.25f; var lastAY = 0.42f; var lastAW = 0.14f; var lastAH = 0.22f; var lastZA = 1.10f
                var lastBX = 0.75f; var lastBY = 0.42f; var lastBW = 0.14f; var lastBH = 0.22f; var lastZB = 1.10f
                val firstSplit = spanObs.firstOrNull { it.faces.size >= 2 }
                if (firstSplit != null) {
                    val topTwo = firstSplit.faces.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
                    val sol = CropTrackMath.validateSplitScreenPanels(
                        topTwo[0], topTwo[1], firstSplit.faces,
                        obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect,
                        cropSettings.faceSafeMargin, chosen.stackedVertical
                    )
                    lastAX = topTwo[0].normX; lastAY = topTwo[0].normY; lastAW = topTwo[0].normW; lastAH = topTwo[0].normH
                    lastBX = topTwo[1].normX; lastBY = topTwo[1].normY; lastBW = topTwo[1].normW; lastBH = topTwo[1].normH
                    if (sol.isValid) { lastZA = sol.zoomA; lastZB = sol.zoomB }
                }
                val rawSplits = spanObs.mapIndexed { idx, obs ->
                    val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
                    val topTwo = obs.faces.sortedByDescending { it.normW * it.normH }.take(2).sortedBy { it.normX }
                    var valid = false
                    if (topTwo.size >= 2) {
                        val sol = CropTrackMath.validateSplitScreenPanels(
                            topTwo[0], topTwo[1], obs.faces,
                            obsSet.srcDisplayW, obsSet.srcDisplayH, targetAspect,
                            cropSettings.faceSafeMargin, chosen.stackedVertical
                        )
                        if (sol.isValid) {
                            valid = true
                            lastAX = topTwo[0].normX; lastAY = topTwo[0].normY; lastAW = topTwo[0].normW; lastAH = topTwo[0].normH
                            lastBX = topTwo[1].normX; lastBY = topTwo[1].normY; lastBW = topTwo[1].normW; lastBH = topTwo[1].normH
                            lastZA = sol.zoomA; lastZB = sol.zoomB
                        }
                    }
                    SplitRaw(posePtsUs, valid, lastAX, lastAY, lastAW, lastAH, lastZA, lastBX, lastBY, lastBW, lastBH, lastZB)
                }
                val validOnly = rawSplits.filter { it.valid }.ifEmpty { rawSplits }
                val medAX = medianOf(validOnly.map { it.ax }); val medAY = medianOf(validOnly.map { it.ay })
                val medAW = medianOf(validOnly.map { it.aw }); val medAH = medianOf(validOnly.map { it.ah })
                val medZA = medianOf(validOnly.map { it.za }).coerceIn(1f, 2.25f)
                val medBX = medianOf(validOnly.map { it.bx }); val medBY = medianOf(validOnly.map { it.by })
                val medBW = medianOf(validOnly.map { it.bw }); val medBH = medianOf(validOnly.map { it.bh })
                val medZB = medianOf(validOnly.map { it.zb }).coerceIn(1f, 2.25f)

                val lockA = cropSettings.editMode == DirectorEditMode.LOCKED_FRAME ||
                    (percentileOf(validOnly.map { abs(it.ax - medAX) }, 0.90f) <= 0.055f &&
                        percentileOf(validOnly.map { abs(it.ay - medAY) }, 0.90f) <= 0.060f)
                val lockB = cropSettings.editMode == DirectorEditMode.LOCKED_FRAME ||
                    (percentileOf(validOnly.map { abs(it.bx - medBX) }, 0.90f) <= 0.055f &&
                        percentileOf(validOnly.map { abs(it.by - medBY) }, 0.90f) <= 0.060f)

                val fAX = OneEuroFilter1D(minCutoff = 0.24f * speed, beta = 0.60f * speed)
                val fAY = OneEuroFilter1D(minCutoff = 0.22f * speed, beta = 0.50f * speed)
                val fBX = OneEuroFilter1D(minCutoff = 0.24f * speed, beta = 0.60f * speed)
                val fBY = OneEuroFilter1D(minCutoff = 0.22f * speed, beta = 0.50f * speed)
                var tgtAX = medAX; var tgtAY = medAY; var tgtBX = medBX; var tgtBY = medBY

                for ((idx, r) in rawSplits.withIndex()) {
                    val tSec = r.ptsUs / 1_000_000.0
                    val sxA: Float; val syA: Float
                    if (lockA) {
                        sxA = medAX; syA = medAY
                    } else if (idx == 0) {
                        tgtAX = r.ax; tgtAY = r.ay
                        fAX.filter(tgtAX, tSec); fAY.filter(tgtAY, tSec)
                        sxA = tgtAX; syA = tgtAY
                    } else {
                        if (r.valid) {
                            tgtAX = pullDeadZone(tgtAX, r.ax, 0.032f)
                            tgtAY = pullDeadZone(tgtAY, r.ay, 0.040f)
                        }
                        sxA = fAX.filter(tgtAX, tSec).coerceIn(0f, 1f)
                        syA = fAY.filter(tgtAY, tSec).coerceIn(0f, 1f)
                    }

                    val sxB: Float; val syB: Float
                    if (lockB) {
                        sxB = medBX; syB = medBY
                    } else if (idx == 0) {
                        tgtBX = r.bx; tgtBY = r.by
                        fBX.filter(tgtBX, tSec); fBY.filter(tgtBY, tSec)
                        sxB = tgtBX; syB = tgtBY
                    } else {
                        if (r.valid) {
                            tgtBX = pullDeadZone(tgtBX, r.bx, 0.032f)
                            tgtBY = pullDeadZone(tgtBY, r.by, 0.040f)
                        }
                        sxB = fBX.filter(tgtBX, tSec).coerceIn(0f, 1f)
                        syB = fBY.filter(tgtBY, tSec).coerceIn(0f, 1f)
                    }

                    poses += CropPose(
                        ptsUs = r.ptsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.SPLIT_SCREEN,
                        centerX = sxA, centerY = syA, zoom = medZA,
                        secondaryX = sxB, secondaryY = syB, secondaryZoom = medZB,
                        primaryFaceW = medAW, primaryFaceH = medAH,
                        secondaryFaceW = medBW, secondaryFaceH = medBH,
                        splitStackedVertical = chosen.stackedVertical,
                        interpolation = if (idx == 0) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = 0.92f, decisionReason = chosen.reason, sharpAreaRatio = 1f
                    )
                }
                return Triple(poses, 0, 0)
            }

            CropMode.GAMING_FACECAM -> {
                // V4.5+ Unified PanelRenderContract: webcam ROI stays strictly locked to its verified container
                // (ZERO gameplay leakage into cam panel, ZERO double-webcam duplication, ZERO fake 0.84/0.80!).
                val camRoi = chosen.webcamRoi ?: obsSet.detectedWebcamRoi ?: run {
                    val camSamples = spanObs.mapNotNull { o -> o.faces.minByOrNull { it.normW * it.normH } }
                    val fx = if (camSamples.isNotEmpty()) medianOf(camSamples.map { it.normX }) else 0.16f
                    val fy = if (camSamples.isNotEmpty()) medianOf(camSamples.map { it.normY }) else 0.78f
                    val fw = if (camSamples.isNotEmpty()) medianOf(camSamples.map { it.normW }) else 0.08f
                    val fh = if (camSamples.isNotEmpty()) medianOf(camSamples.map { it.normH }) else 0.14f
                    val bw = (fw * 2.35f).coerceIn(0.14f, 0.34f)
                    val bh = (fh * 2.15f).coerceIn(0.16f, 0.38f)
                    WebcamOverlayRoi(
                        rect = NormalizedCropRect(
                            left = (fx - bw * 0.50f).coerceIn(0f, (1f - bw).coerceAtLeast(0f)),
                            top = (fy - bh * 0.42f).coerceIn(0f, (1f - bh).coerceAtLeast(0f)),
                            width = bw,
                            height = bh
                        ),
                        faceCenterX = fx, faceCenterY = fy, faceW = fw, faceH = fh,
                        shape = OverlayMaskShape.ROUNDED_RECT, anchor = WebcamAnchor.CUSTOM,
                        confidence = 0.65f, hasHardBorder = false, borderPersistence = 0f,
                        exteriorMotionScore = 10f, presenceRatio = 0.6f, reason = "face_derived_webcam_roi"
                    )
                }

                val manualGameRect = cropSettings.manualGameRoi?.takeIf { r ->
                    val fpMatches = if (obsSet.sourceFingerprint.isNotBlank()) {
                        cropSettings.manualRoiSourceFingerprint.isNotBlank() &&
                            cropSettings.manualRoiSourceFingerprint == obsSet.sourceFingerprint
                    } else {
                        cropSettings.manualRoiSourceFingerprint.isBlank()
                    }
                    r.width >= 0.20f && r.height >= 0.20f && fpMatches
                }
                val panelStyle = cropSettings.gamingPanelStyle

                // Gameplay focus stays calm and centered (tripod-locked unless strong sustained motion shifts away!)
                val fGX = OneEuroFilter1D(minCutoff = 0.18f * speed, beta = 0.35f * speed)
                val fGY = OneEuroFilter1D(minCutoff = 0.18f * speed, beta = 0.32f * speed)
                val defaultFocusX = manualGameRect?.let { it.left + it.width * 0.5f } ?: 0.50f
                val defaultFocusY = manualGameRect?.let { it.top + it.height * 0.5f } ?: 0.50f
                var tgtGX = defaultFocusX
                var tgtGY = defaultFocusY

                for ((idx, obs) in spanObs.withIndex()) {
                    val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
                    val tSec = posePtsUs / 1_000_000.0
                    val gx: Float
                    val gy: Float
                    if (manualGameRect != null || cropSettings.editMode == DirectorEditMode.LOCKED_FRAME) {
                        gx = defaultFocusX
                        gy = defaultFocusY
                    } else {
                        // Gentle gameplay bias toward interior action while resisting noisy corner HUD flicker
                        val rawGame = obs.motionPos?.takeIf { it.first in 0.22f..0.78f && it.second in 0.22f..0.78f }
                            ?: (0.50f to 0.50f)
                        val biasedX = rawGame.first * 0.45f + 0.50f * 0.55f
                        val biasedY = rawGame.second * 0.35f + 0.50f * 0.65f
                        if (idx == 0) {
                            tgtGX = biasedX; tgtGY = biasedY
                            fGX.filter(tgtGX, tSec); fGY.filter(tgtGY, tSec)
                            gx = tgtGX; gy = tgtGY
                        } else {
                            tgtGX = pullDeadZone(tgtGX, biasedX, 0.065f)
                            tgtGY = pullDeadZone(tgtGY, biasedY, 0.070f)
                            gx = fGX.filter(tgtGX, tSec).coerceIn(0.25f, 0.75f)
                            gy = fGY.filter(tgtGY, tSec).coerceIn(0.25f, 0.75f)
                        }
                    }

                    val baseContract = WebcamOverlayDetector.planPanelContract(
                        camRoi = camRoi,
                        srcDisplayW = obsSet.srcDisplayW,
                        srcDisplayH = obsSet.srcDisplayH,
                        targetAspect = targetAspect,
                        gameplayFocusX = gx,
                        gameplayFocusY = gy,
                        hudProtectedRects = obsSet.hudProtectedRects,
                        style = panelStyle,
                        webcamScaleFraction = cropSettings.webcamScaleFraction
                    )
                    val finalGameSrc = manualGameRect ?: baseContract.gameSourceRect
                    poses += CropPose(
                        ptsUs = posePtsUs, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.GAMING_FACECAM,
                        centerX = (finalGameSrc.left + finalGameSrc.width * 0.5f).coerceIn(0f, 1f),
                        centerY = (finalGameSrc.top + finalGameSrc.height * 0.5f).coerceIn(0f, 1f),
                        zoom = 1f,
                        secondaryX = camRoi.faceCenterX,
                        secondaryY = camRoi.faceCenterY,
                        secondaryZoom = 1.40f,
                        secondaryFaceW = camRoi.faceW,
                        secondaryFaceH = camRoi.faceH,
                        camSourceRect = baseContract.camSourceRect,
                        camDestRect = baseContract.camDestRect,
                        camMaskShape = baseContract.camMaskShape,
                        gameSourceRect = finalGameSrc,
                        gameDestRect = baseContract.gameDestRect,
                        interpolation = if (idx == 0) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = camRoi.confidence,
                        decisionReason = "${chosen.reason} · ${baseContract.reason}",
                        sharpAreaRatio = 1f
                    )
                }
                return Triple(poses, 0, 0)
            }

            CropMode.OBJECT_TRACK -> {
                var lastRgb: DecodedRgbFrame? = null
                var patchX = lookAheadFocus.first
                var patchY = lookAheadFocus.second
                val rawPts = ArrayList<Triple<Long, Float, Float>>(spanObs.size)
                var reliableMotionCount = 0
                var reliableOcrUiCount = 0
                var reliableInteriorCount = 0
                val interiorSamplesX = ArrayList<Float>(spanObs.size)
                val ocrSamplesX = ArrayList<Float>(spanObs.size)
                val ocrSamplesY = ArrayList<Float>(spanObs.size)
                for ((idx, obs) in spanObs.withIndex()) {
                    val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
                    val curRgb = rgbByPtsUs[obs.ptsUs]
                    val frameScreenCenter = screenCenter
                    val ocrUiCenter = if (frameScreenCenter == null && obs.ocrBoxes.isNotEmpty()) {
                        computeMeaningfulOcrClusterCenter(obs.ocrBoxes, activeRect, obsSet.embeddedSubtitleBoxes)
                    } else null

                    var targetX: Float? = null
                    var targetY: Float? = null
                    if (frameScreenCenter != null) {
                        targetX = frameScreenCenter.first
                        targetY = frameScreenCenter.second
                        reliableInteriorCount++
                        interiorSamplesX += targetX
                    } else if (ocrUiCenter != null) {
                        // V4.8 P0 Non-face OCR/UI content cluster priority: anchors cleanly onto meaningful
                        // slide/UI/code/chart text clusters instead of drifting to lamps, walls, or edge motion!
                        targetX = ocrUiCenter.first
                        targetY = ocrUiCenter.second
                        reliableOcrUiCount++
                        reliableInteriorCount++
                        interiorSamplesX += targetX
                        ocrSamplesX += targetX
                        ocrSamplesY += targetY
                    } else if (isInteriorSubjectPoint(obs.motionPos, activeRect)) {
                        targetX = obs.motionPos!!.first
                        targetY = obs.motionPos!!.second
                        reliableMotionCount++
                        reliableInteriorCount++
                        interiorSamplesX += targetX
                    } else if (lastRgb != null && curRgb != null && reliableMotionCount > 0 && isInteriorSubjectPoint(patchX to patchY, activeRect)) {
                        val (nx, ny, conf) = SubjectTrackingEngine.estimatePatchDisplacement(lastRgb, curRgb, patchX, patchY)
                        if (conf >= 0.58f && isInteriorSubjectPoint(nx to ny, activeRect)) {
                            targetX = nx
                            targetY = ny
                            reliableMotionCount++
                            reliableInteriorCount++
                            interiorSamplesX += targetX
                        }
                    } else if (obs.saliencyPos != null && isInteriorSubjectPoint(obs.saliencyPos, activeRect)) {
                        // Weak central saliency only softly anchors center — never chases peripheral lamps/doors/floor!
                        targetX = obs.saliencyPos.first * 0.45f + actCenterX * 0.55f
                        targetY = obs.saliencyPos.second * 0.45f + actCenterY * 0.55f
                    }
                    if (targetX != null && targetY != null) {
                        patchX = targetX
                        patchY = targetY
                    } else {
                        // Anti-lamp/floor/door guard: smoothly hold calm compositional center instead of drifting to edge noise!
                        patchX = patchX * 0.72f + actCenterX * 0.28f
                        patchY = patchY * 0.72f + actCenterY * 0.28f
                    }
                    lastRgb = curRgb
                    rawPts += Triple(posePtsUs, patchX, patchY)
                }
                val avgStepJumpX = if (interiorSamplesX.size >= 2) {
                    var sum = 0f
                    for (k in 1 until interiorSamplesX.size) {
                        sum += abs(interiorSamplesX[k] - interiorSamplesX[k - 1])
                    }
                    sum / (interiorSamplesX.size - 1)
                } else 0f
                val hasPersistentOcrUi = ocrSamplesX.size >= 2 &&
                    reliableOcrUiCount.toFloat() / spanObs.size.coerceAtLeast(1) >= 0.30f
                val isCoherentMotion = reliableMotionCount.toFloat() / spanObs.size.coerceAtLeast(1) >= 0.35f &&
                    avgStepJumpX <= 0.14f
                val hasReliableSignal = screenCenter != null || hasPersistentOcrUi || isCoherentMotion
                val medX = when {
                    screenCenter != null -> screenCenter.first
                    hasPersistentOcrUi -> medianOf(ocrSamplesX)
                    hasReliableSignal -> medianOf(rawPts.map { it.second })
                    else -> actCenterX
                }
                val medY = when {
                    screenCenter != null -> screenCenter.second
                    hasPersistentOcrUi -> medianOf(ocrSamplesY)
                    hasReliableSignal -> medianOf(rawPts.map { it.third })
                    else -> actCenterY
                }
                val p90Dx = percentileOf(rawPts.map { abs(it.second - medX) }, 0.90f)
                val p90Dy = percentileOf(rawPts.map { abs(it.third - medY) }, 0.90f)
                val tripodLock = screenCenter != null || !hasReliableSignal ||
                    cropSettings.editMode == DirectorEditMode.LOCKED_FRAME ||
                    (hasPersistentOcrUi && p90Dx <= 0.11f && p90Dy <= 0.11f) ||
                    (p90Dx <= 0.085f && p90Dy <= 0.085f)

                val fOX = OneEuroFilter1D(minCutoff = 0.22f * speed, beta = 0.55f * speed)
                val fOY = OneEuroFilter1D(minCutoff = 0.20f * speed, beta = 0.48f * speed)
                var tgtX = medX; var tgtY = medY
                var prevX = medX; var prevY = medY
                var prevPtsUs = rawPts.firstOrNull()?.first ?: spanStartUs

                for ((idx, pt) in rawPts.withIndex()) {
                    val tSec = pt.first / 1_000_000.0
                    val fx: Float; val fy: Float
                    if (tripodLock) {
                        fx = medX; fy = medY
                    } else if (idx == 0) {
                        tgtX = pt.second; tgtY = pt.third
                        fOX.filter(tgtX, tSec); fOY.filter(tgtY, tSec)
                        fx = tgtX; fy = tgtY
                    } else {
                        val dtSec = ((pt.first - prevPtsUs).coerceAtLeast(33_000L) / 1_000_000.0).toFloat()
                        val maxStep = (0.34f * speed).coerceIn(0.18f, 0.56f) * dtSec
                        tgtX = pullDeadZone(tgtX, pt.second, 0.044f)
                        tgtY = pullDeadZone(tgtY, pt.third, 0.052f)
                        fx = clampDelta(prevX, fOX.filter(tgtX, tSec), maxStep).coerceIn(activeRect.left, activeRect.left + activeRect.width)
                        fy = clampDelta(prevY, fOY.filter(tgtY, tSec), maxStep).coerceIn(activeRect.top, activeRect.top + activeRect.height)
                    }
                    prevX = fx; prevY = fy; prevPtsUs = pt.first
                    val reasonLabel = when {
                        screenCenter != null -> "${chosen.reason} (ekran kilitli)"
                        hasPersistentOcrUi -> "${chosen.reason} (ekran/UI metin odağı)"
                        !hasReliableSignal -> "${chosen.reason} (sakin merkez koruma)"
                        tripodLock -> "${chosen.reason} (sabit tripod)"
                        else -> chosen.reason
                    }
                    poses += CropPose(
                        ptsUs = pt.first, shotId = shot.shotId, layoutId = layoutId,
                        activeMode = CropMode.OBJECT_TRACK,
                        centerX = fx, centerY = fy, zoom = 1f,
                        interpolation = if (idx == 0) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                        confidence = when {
                            screenCenter != null -> 0.88f
                            hasPersistentOcrUi -> 0.84f
                            isCoherentMotion && spanObs[idx].motionPos != null -> 0.78f
                            else -> 0.55f
                        },
                        decisionReason = reasonLabel,
                        sharpAreaRatio = 1f,
                        activeContentRect = poseActiveRect
                    )
                }
                return Triple(poses, 0, 0)
            }

            else -> {
                // FACE_TRACK: Pass 1 resolves per-frame targets, dropout hysteresis, CROSSTALK_BOTH, and speaker cuts.
                // Pass 2 applies Face-Edge-Verified Tripod Lock OR Predictive Lookahead + Acceleration-Limited Sled
                // with Hard Face-Edge Catch-Up Guarantee!
                var lastReliableX = lookAheadFocus.first
                var lastReliableY = lookAheadFocus.second
                var lastFaceW = lookAheadObs?.faces?.maxByOrNull { it.normW * it.normH }?.normW ?: 0f
                var lastFaceH = lookAheadObs?.faces?.maxByOrNull { it.normW * it.normH }?.normH ?: 0f
                var lastConfirmedTrackId: Int? = null
                var lastConfirmedPtsUs = spanStartUs
                var pendingAdoptTrackId: Int? = null
                var pendingAdoptCount = 0
                var virtualLayoutOffset = 0

                val resolvedFrames = ArrayList<ResolvedFaceFrame>(spanObs.size)
                for ((idx, obs) in spanObs.withIndex()) {
                    val posePtsUs = if (idx == 0) spanStartUs else obs.ptsUs
                    val isBoundary = idx == 0
                    val trackedNow = tracking.observationsByPtsUs[obs.ptsUs].orEmpty()
                        .filterNot { it.localTrackId in staticDecorTrackIds }
                    val ed = editorialTargets[obs.ptsUs]
                    val isVirtualCut = !isBoundary && ed?.isEditorialCut == true && !chosen.useGroupSingleFrame
                    if (isVirtualCut) {
                        speakerSwitches++
                        virtualLayoutOffset++
                    }

                    val rawX: Float; val rawY: Float; val fw: Float; val fh: Float; val conf: Float
                    val isReal: Boolean
                    var reason = chosen.reason

                    if (chosen.useGroupSingleFrame && obs.faces.size >= 2) {
                        val prom = obs.faces.filter { it.normW >= 0.045f && it.normH >= 0.055f }.ifEmpty { obs.faces }
                        val minX = prom.minOf { it.normX - it.normW * 0.55f }.coerceAtLeast(activeRect.left)
                        val maxX = prom.maxOf { it.normX + it.normW * 0.55f }.coerceAtMost(activeRect.left + activeRect.width)
                        val minY = prom.minOf { it.normY - it.normH * 0.55f }.coerceAtLeast(activeRect.top)
                        val maxY = prom.maxOf { it.normY + it.normH * 0.55f }.coerceAtMost(activeRect.top + activeRect.height)
                        rawX = ((minX + maxX) / 2f).coerceIn(0.10f, 0.90f)
                        rawY = ((minY + maxY) / 2f).coerceIn(0.16f, 0.72f)
                        fw = (maxX - minX).coerceAtMost(0.70f)
                        fh = (maxY - minY).coerceAtMost(0.70f)
                        conf = 0.92f
                        isReal = true
                        lastReliableX = rawX; lastReliableY = rawY; lastFaceW = fw; lastFaceH = fh
                        lastConfirmedPtsUs = posePtsUs
                    } else if (ed?.certainty == SpeakerCertainty.CROSSTALK_BOTH && trackedNow.size >= 2) {
                        // V4.7 Distinct Simultaneous Multi-Speaker Handling:
                        // If top 2 active speakers fit cleanly inside one crop width, frame BOTH; else hold current speaker!
                        val realLiving = trackedNow.filterNot { it.isCoastedOcclusion }
                            .sortedByDescending { it.faceW * it.faceH }.take(2)
                        val spanL = realLiving.minOfOrNull { it.faceCenterX - it.faceW * 0.58f } ?: 0f
                        val spanR = realLiving.maxOfOrNull { it.faceCenterX + it.faceW * 0.58f } ?: 1f
                        if (realLiving.size == 2 && (spanR - spanL) <= baseCropW * 0.94f) {
                            val spanT = realLiving.minOf { it.faceCenterY - it.faceH * 0.55f }
                            val spanB = realLiving.maxOf { it.faceCenterY + it.faceH * 0.55f }
                            rawX = ((spanL + spanR) * 0.5f).coerceIn(0.10f, 0.90f)
                            rawY = ((spanT + spanB) * 0.5f).coerceIn(0.16f, 0.72f)
                            fw = (spanR - spanL).coerceAtMost(baseCropW * 0.92f)
                            fh = (spanB - spanT).coerceAtMost(baseCropH * 0.85f)
                            conf = 0.78f; isReal = true
                            lastReliableX = rawX; lastReliableY = rawY; lastFaceW = fw; lastFaceH = fh
                            lastConfirmedPtsUs = posePtsUs
                            reason = "crosstalk_group_both"
                        } else {
                            val holdSubj = lastConfirmedTrackId?.let { tid -> trackedNow.firstOrNull { it.localTrackId == tid } }
                                ?: ed.targetTrackId?.let { tid -> trackedNow.firstOrNull { it.localTrackId == tid } }
                                ?: trackedNow.minByOrNull { abs(it.frameCenterX - lastReliableX) }
                            if (holdSubj != null && !holdSubj.isCoastedOcclusion) {
                                rawX = holdSubj.frameCenterX; rawY = holdSubj.frameCenterY
                                fw = holdSubj.faceW; fh = holdSubj.faceH
                                conf = 0.70f; isReal = true
                                lastConfirmedTrackId = holdSubj.localTrackId
                                lastReliableX = rawX; lastReliableY = rawY; lastFaceW = fw; lastFaceH = fh
                                lastConfirmedPtsUs = posePtsUs
                            } else {
                                rawX = lastReliableX; rawY = lastReliableY; fw = lastFaceW; fh = lastFaceH
                                conf = 0.55f; isReal = false
                            }
                            reason = "crosstalk_steady_hold"
                        }
                    } else if (ed?.certainty == SpeakerCertainty.UNCERTAIN_OFFSCREEN && trackedNow.size >= 2) {
                        // NEVER slam to empty wall midpoint between two far-apart speakers!
                        lowConfFallbacks++
                        val holdSubj = lastConfirmedTrackId?.let { tid -> trackedNow.firstOrNull { it.localTrackId == tid } }
                            ?: ed.targetTrackId?.let { tid -> trackedNow.firstOrNull { it.localTrackId == tid } }
                            ?: trackedNow.minByOrNull { abs(it.frameCenterX - lastReliableX) }
                        if (holdSubj != null && !holdSubj.isCoastedOcclusion) {
                            rawX = holdSubj.frameCenterX; rawY = holdSubj.frameCenterY
                            fw = holdSubj.faceW; fh = holdSubj.faceH
                            conf = 0.62f; isReal = true
                            lastConfirmedTrackId = holdSubj.localTrackId
                            lastReliableX = rawX; lastReliableY = rawY; lastFaceW = fw; lastFaceH = fh
                            lastConfirmedPtsUs = posePtsUs
                        } else {
                            rawX = lastReliableX; rawY = lastReliableY; fw = lastFaceW; fh = lastFaceH
                            conf = 0.50f; isReal = false
                        }
                        reason = "uncertain_speaker_steady_hold"
                    } else {
                        val editorialSubj = ed?.targetTrackId?.let { tid -> trackedNow.firstOrNull { it.localTrackId == tid } }
                        val priorSubj = lastConfirmedTrackId?.let { tid -> trackedNow.firstOrNull { it.localTrackId == tid } }
                        val dominantSubj = trackedNow.filterNot { it.isCoastedOcclusion }.maxByOrNull { it.faceW * it.faceH }
                            ?: trackedNow.maxByOrNull { it.faceW * it.faceH }

                        // V4.7 Dropout & Background-Face Guard:
                        // If our confirmed track briefly disappeared (< 900ms) and only a noticeably smaller/distant
                        // background face appears for 1 frame, hold steady instead of snapping to the background!
                        val lostUs = (posePtsUs - lastConfirmedPtsUs).coerceAtLeast(0L)
                        val targetSubj: SubjectObservation? = when {
                            editorialSubj != null -> {
                                pendingAdoptTrackId = null; pendingAdoptCount = 0
                                editorialSubj
                            }
                            priorSubj != null -> {
                                pendingAdoptTrackId = null; pendingAdoptCount = 0
                                priorSubj
                            }
                            dominantSubj != null && lastConfirmedTrackId != null && lostUs < 900_000L -> {
                                val priorArea = (lastFaceW * lastFaceH).coerceAtLeast(0.002f)
                                val domArea = dominantSubj.faceW * dominantSubj.faceH
                                val isProminentOrClose = domArea >= priorArea * 0.72f || abs(dominantSubj.frameCenterX - lastReliableX) <= 0.20f
                                if (isProminentOrClose) {
                                    pendingAdoptTrackId = null; pendingAdoptCount = 0
                                    dominantSubj
                                } else {
                                    if (pendingAdoptTrackId == dominantSubj.localTrackId) pendingAdoptCount++
                                    else {
                                        pendingAdoptTrackId = dominantSubj.localTrackId
                                        pendingAdoptCount = 1
                                    }
                                    if (pendingAdoptCount >= 2) dominantSubj else null
                                }
                            }
                            else -> {
                                pendingAdoptTrackId = null; pendingAdoptCount = 0
                                dominantSubj
                            }
                        }

                        if (targetSubj != null && !targetSubj.isCoastedOcclusion) {
                            var resolvedX = targetSubj.frameCenterX
                            var resolvedY = targetSubj.frameCenterY
                            val activeScreen = persistentScreen
                            if (activeScreen != null && trackedNow.size == 1 && !chosen.useGroupSingleFrame) {
                                val margin = cropSettings.faceSafeMargin.coerceIn(0.20f, 0.55f)
                                val faceHalfSafe = targetSubj.faceW * (0.55f + margin * 0.45f) + 0.025f
                                val maxSafeLean = (baseCropW * 0.50f - faceHalfSafe).coerceIn(0f, 0.14f)
                                if (maxSafeLean >= 0.018f) {
                                    val unionLeft = min(targetSubj.faceCenterX - faceHalfSafe, activeScreen.left)
                                    val unionRight = max(targetSubj.faceCenterX + faceHalfSafe, activeScreen.left + activeScreen.width)
                                    val unionCenterX = ((unionLeft + unionRight) * 0.5f).coerceIn(0.10f, 0.90f)
                                    val leanDelta = (unionCenterX - targetSubj.frameCenterX).coerceIn(-maxSafeLean, maxSafeLean)
                                    resolvedX = (targetSubj.frameCenterX + leanDelta).coerceIn(0.06f, 0.94f)
                                    val screenCy = (activeScreen.top + activeScreen.height * 0.5f).coerceIn(0.20f, 0.68f)
                                    val maxLeanY = (baseCropH * 0.50f - targetSubj.faceH * 0.85f).coerceIn(0f, 0.06f)
                                    resolvedY = (targetSubj.frameCenterY + (screenCy - targetSubj.frameCenterY).coerceIn(-maxLeanY, maxLeanY)).coerceIn(0.16f, 0.72f)
                                    if (abs(leanDelta) >= 0.018f && !isVirtualCut) {
                                        reason = "Konuşmacı + ekran dengeli kadraj"
                                    }
                                }
                            }
                            rawX = resolvedX
                            rawY = resolvedY
                            fw = targetSubj.faceW
                            fh = targetSubj.faceH
                            conf = targetSubj.confidence
                            isReal = true
                            lastConfirmedTrackId = targetSubj.localTrackId
                            lastConfirmedPtsUs = posePtsUs
                            lastReliableX = rawX; lastReliableY = rawY; lastFaceW = fw; lastFaceH = fh
                            if (isVirtualCut) reason = ed.reason
                        } else if (trackedNow.isEmpty() && staticDecorTrackIds.isNotEmpty() && lastConfirmedTrackId == null) {
                            lowConfFallbacks++
                            rawX = actCenterX
                            rawY = actCenterY
                            fw = 0f
                            fh = 0f
                            conf = 0.55f
                            isReal = true
                            lastReliableX = rawX; lastReliableY = rawY; lastFaceW = 0f; lastFaceH = 0f
                            reason = "static_decor_rejected_safe_wide"
                        } else if (screenCenter != null && obs.screenBox != null && trackedNow.isEmpty()) {
                            lowConfFallbacks++
                            rawX = screenCenter.first
                            rawY = screenCenter.second
                            fw = 0f
                            fh = 0f
                            conf = 0.72f
                            isReal = true
                            lastReliableX = rawX; lastReliableY = rawY; lastFaceW = 0f; lastFaceH = 0f
                            reason = "Ekran/içerik odaklı geçiş koruması"
                        } else {
                            lowConfFallbacks++
                            rawX = lastReliableX
                            rawY = lastReliableY
                            fw = lastFaceW
                            fh = lastFaceH
                            conf = 0.50f
                            isReal = false
                            reason = "in_shot_occlusion_hold"
                        }
                    }

                    resolvedFrames += ResolvedFaceFrame(
                        ptsUs = posePtsUs,
                        isBoundary = isBoundary,
                        isVirtualCut = isVirtualCut,
                        layoutId = layoutId * 100 + virtualLayoutOffset,
                        rawX = rawX, rawY = rawY, faceW = fw, faceH = fh,
                        conf = conf, isRealDetection = isReal, reason = reason
                    )
                }

                // Promote confirmed instantaneous subject relocations (including across 1-2 brief missing frames <= 900ms!)
                var extraRelocOffset = 0
                var lastRealFrame: ResolvedFaceFrame? = resolvedFrames.firstOrNull { it.isRealDetection }
                for (rIdx in 1 until resolvedFrames.size) {
                    val cur = resolvedFrames[rIdx]
                    val refPrev = lastRealFrame ?: resolvedFrames[rIdx - 1]
                    val dtUs = cur.ptsUs - refPrev.ptsUs
                    if (cur.isRealDetection && refPrev.isRealDetection && !cur.isBoundary && !cur.isVirtualCut &&
                        dtUs in 1L..900_000L && abs(cur.rawX - refPrev.rawX) >= 0.34f
                    ) {
                        val nextReal = resolvedFrames.drop(rIdx + 1).firstOrNull { it.isRealDetection }
                        val confirmed = nextReal == null || abs(nextReal.rawX - cur.rawX) <= 0.18f
                        if (confirmed) {
                            extraRelocOffset++
                            resolvedFrames[rIdx] = cur.copy(
                                isVirtualCut = true,
                                layoutId = cur.layoutId + extraRelocOffset,
                                reason = "same_room_angle_reframe_cut"
                            )
                            lastRealFrame = resolvedFrames[rIdx]
                            continue
                        }
                    }
                    if (extraRelocOffset > 0) {
                        resolvedFrames[rIdx] = cur.copy(layoutId = cur.layoutId + extraRelocOffset)
                    }
                    if (cur.isRealDetection) lastRealFrame = resolvedFrames[rIdx]
                }

                // Split resolvedFrames into contiguous per-turn chunks (each hard cut / editorial speaker cut resets!)
                val turnChunks = mutableListOf<MutableList<ResolvedFaceFrame>>()
                for (rf in resolvedFrames) {
                    if (turnChunks.isEmpty() || rf.isBoundary || rf.isVirtualCut) {
                        turnChunks += mutableListOf(rf)
                    } else {
                        turnChunks.last() += rf
                    }
                }

                // V4.7 Profile-Tuned Dynamics (genuinely differentiates CALM vs KARARLI vs DINAMIK!)
                val profile = cropSettings.trackingProfile
                val tripodScale = when (profile) {
                    com.ravnex.clip.model.TrackingProfile.CINEMA_CALM -> 1.12f
                    com.ravnex.clip.model.TrackingProfile.DYNAMIC_PRO -> 0.78f
                    else -> 1.00f
                }
                val lookaheadSec = when (profile) {
                    com.ravnex.clip.model.TrackingProfile.CINEMA_CALM -> 0.08f
                    com.ravnex.clip.model.TrackingProfile.DYNAMIC_PRO -> 0.24f
                    else -> 0.16f
                }
                val maxAccelPerSec2 = when (profile) {
                    com.ravnex.clip.model.TrackingProfile.CINEMA_CALM -> 1.65f
                    com.ravnex.clip.model.TrackingProfile.DYNAMIC_PRO -> 4.20f
                    else -> 2.75f
                } * speed

                for (chunk in turnChunks) {
                    val realSamples = chunk.filter { it.isRealDetection }.ifEmpty { chunk }
                    val medX = medianOf(realSamples.map { it.rawX })
                    val medY = medianOf(realSamples.map { it.rawY })
                    val medW = medianOf(realSamples.map { it.faceW })
                    val medH = medianOf(realSamples.map { it.faceH })

                    val margin = cropSettings.faceSafeMargin.coerceIn(0.20f, 0.55f)
                    val faceHalfW = medW * (0.50f + margin * 0.50f)
                    val faceHalfH = medH * (0.55f + margin * 0.45f)
                    val safeSlackX = (baseCropW * 0.50f - faceHalfW - 0.022f).coerceIn(0.032f, 0.14f)
                    val safeSlackY = (baseCropH * 0.50f - faceHalfH - 0.028f).coerceIn(0.040f, 0.14f)

                    val p90Dx = percentileOf(realSamples.map { abs(it.rawX - medX) }, 0.90f)
                    val maxDx = realSamples.maxOf { abs(it.rawX - medX) }
                    val p90Dy = percentileOf(realSamples.map { abs(it.rawY - medY) }, 0.90f)

                    // V4.7 Strict Face-Edge Verification for Tripod Lock:
                    // NEVER lock tripod if ANY real face sample in this turn would touch or exceed crop edge clearance!
                    val lockedCropHalfW = baseCropW * 0.50f
                    val anyFaceOverflowsTripod = realSamples.any { s ->
                        val reqHalfW = s.faceW * (0.52f + margin * 0.42f) + 0.018f
                        abs(s.rawX - medX) + reqHalfW > lockedCropHalfW
                    }

                    // Tier 1: Shot/Turn-Level Broadcast Tripod Lock (0.000 jitter when strictly safe!)
                    val tripodLock = cropSettings.editMode == DirectorEditMode.LOCKED_FRAME ||
                        (!anyFaceOverflowsTripod &&
                            p90Dx <= min(0.062f, safeSlackX * 0.72f) * tripodScale &&
                            maxDx <= min(0.092f, safeSlackX * 0.95f) * tripodScale &&
                            p90Dy <= 0.068f * tripodScale)

                    val smoothFactor = ((1.0f - cropSettings.transitionSmoothness.coerceIn(0.20f, 0.95f)) / 0.45f).coerceIn(0.28f, 1.95f)
                    val deadZoneX = (safeSlackX * 0.42f / (speed * smoothFactor).coerceIn(0.70f, 1.55f)).coerceIn(0.020f, 0.056f)
                    val deadZoneY = (safeSlackY * 0.52f / (speed * smoothFactor).coerceIn(0.70f, 1.55f)).coerceIn(0.030f, 0.078f)
                    val baseMaxPanPerSec = (cropSettings.maxPanSpeedPerSec.coerceIn(0.18f, 0.75f) * speed).coerceIn(0.20f, 0.78f)

                    val filterX = OneEuroFilter1D(minCutoff = 0.34f * speed * smoothFactor, beta = 0.95f * speed * smoothFactor)
                    val filterY = OneEuroFilter1D(minCutoff = 0.24f * speed * smoothFactor, beta = 0.62f * speed * smoothFactor)

                    val initReal = chunk.firstOrNull { it.isRealDetection } ?: chunk.first()
                    var camTargetX = if (tripodLock) medX else initReal.rawX
                    var camTargetY = if (tripodLock) medY else initReal.rawY
                    var prevX = camTargetX
                    var prevY = camTargetY
                    var prevVelX = 0f
                    var prevVelY = 0f
                    var prevPtsUs = chunk.first().ptsUs
                    var smoothW = medW
                    var smoothH = medH

                    for ((cIdx, rf) in chunk.withIndex()) {
                        val tSec = rf.ptsUs / 1_000_000.0
                        val stepCut = cIdx == 0 && (rf.isBoundary || rf.isVirtualCut)
                        val fx: Float; val fy: Float
                        val outW: Float; val outH: Float
                        val outReason: String

                        if (tripodLock) {
                            fx = medX.coerceIn(activeRect.left, activeRect.left + activeRect.width)
                            fy = medY.coerceIn(activeRect.top, activeRect.top + activeRect.height)
                            outW = medW
                            outH = medH
                            outReason = if (cropSettings.editMode == DirectorEditMode.LOCKED_FRAME) {
                                "Sabit kadraj (çekim içi medyan odak)"
                            } else {
                                "${rf.reason} (sabit tripod)"
                            }
                        } else if (cIdx == 0) {
                            camTargetX = initReal.rawX
                            camTargetY = initReal.rawY
                            filterX.filter(camTargetX, tSec)
                            filterY.filter(camTargetY, tSec)
                            fx = camTargetX.coerceIn(activeRect.left, activeRect.left + activeRect.width)
                            fy = camTargetY.coerceIn(activeRect.top, activeRect.top + activeRect.height)
                            outW = smoothW
                            outH = smoothH
                            outReason = rf.reason
                        } else if (!rf.isRealDetection) {
                            // Occlusion hold: strictly freeze camera until subject cleanly reappears!
                            fx = prevX
                            fy = prevY
                            prevVelX *= 0.4f
                            prevVelY *= 0.4f
                            outW = smoothW
                            outH = smoothH
                            outReason = rf.reason
                        } else {
                            val dtSec = ((rf.ptsUs - prevPtsUs).coerceAtLeast(33_000L) / 1_000_000.0).toFloat()

                            // V4.7 Zero-Lag Intra-Shot Predictive Lookahead (strictly inside SAME turn chunk!):
                            // Cancels One-Euro filter lag during sustained walking/leaning without adding static jitter.
                            var aimX = rf.rawX
                            var aimY = rf.rawY
                            val nextReal = chunk.drop(cIdx + 1).firstOrNull { it.isRealDetection && (it.ptsUs - rf.ptsUs) <= 550_000L }
                            val prevReal = chunk.take(cIdx).lastOrNull { it.isRealDetection && (rf.ptsUs - it.ptsUs) <= 550_000L }
                            if (nextReal != null) {
                                val nextDt = ((nextReal.ptsUs - rf.ptsUs).coerceAtLeast(33_000L) / 1_000_000.0).toFloat()
                                val fwdVx = (nextReal.rawX - rf.rawX) / nextDt
                                val consistentDir = prevReal == null ||
                                    ((rf.rawX - prevReal.rawX) * (nextReal.rawX - rf.rawX) >= 0f) ||
                                    abs(nextReal.rawX - rf.rawX) >= 0.045f
                                if (consistentDir && abs(fwdVx) >= 0.06f) {
                                    val leadDx = (fwdVx * lookaheadSec).coerceIn(-0.055f, 0.055f)
                                    aimX = (rf.rawX + leadDx).coerceIn(activeRect.left, activeRect.left + activeRect.width)
                                }
                                val fwdVy = (nextReal.rawY - rf.rawY) / nextDt
                                if (abs(fwdVy) >= 0.06f) {
                                    val leadDy = (fwdVy * lookaheadSec * 0.65f).coerceIn(-0.035f, 0.035f)
                                    aimY = (rf.rawY + leadDy).coerceIn(activeRect.top, activeRect.top + activeRect.height)
                                }
                            }

                            val lagX = abs(rf.rawX - prevX)
                            val adaptivePanRate = if (lagX > 0.08f) {
                                (baseMaxPanPerSec + (lagX - 0.08f) * 2.1f).coerceAtMost(0.92f * speed)
                            } else baseMaxPanPerSec

                            camTargetX = pullDeadZone(camTargetX, aimX, deadZoneX)
                            camTargetY = pullDeadZone(camTargetY, aimY, deadZoneY)
                            val filtX = filterX.filter(camTargetX, tSec)
                            val filtY = filterY.filter(camTargetY, tSec)

                            // Acceleration-limited + velocity-capped smooth step
                            val desiredVelX = ((filtX - prevX) / dtSec).coerceIn(-adaptivePanRate, adaptivePanRate)
                            val desiredVelY = ((filtY - prevY) / dtSec).coerceIn(-adaptivePanRate * 0.85f, adaptivePanRate * 0.85f)
                            val maxDv = maxAccelPerSec2 * dtSec
                            var newVelX = (prevVelX + (desiredVelX - prevVelX).coerceIn(-maxDv, maxDv))
                                .coerceIn(-adaptivePanRate, adaptivePanRate)
                            var newVelY = (prevVelY + (desiredVelY - prevVelY).coerceIn(-maxDv, maxDv))
                                .coerceIn(-adaptivePanRate * 0.85f, adaptivePanRate * 0.85f)

                            var candX = (prevX + newVelX * dtSec).coerceIn(activeRect.left, activeRect.left + activeRect.width)
                            var candY = (prevY + newVelY * dtSec).coerceIn(activeRect.top, activeRect.top + activeRect.height)

                            // V4.7 HARD FACE-EDGE SAFETY CATCH-UP GUARANTEE:
                            // If a fast-moving subject is about to touch/cross the crop boundary, override gentle lag
                            // smoothly so the face NEVER leaves the 9:16 frame (fixes 6075 fast-motion slicing)!
                            val curHalfSafeX = (rf.faceW * (0.52f + margin * 0.42f) + 0.016f).coerceAtMost(baseCropW * 0.46f)
                            val minEdgeSafeX = rf.rawX + curHalfSafeX - baseCropW * 0.50f
                            val maxEdgeSafeX = rf.rawX - curHalfSafeX + baseCropW * 0.50f
                            if (minEdgeSafeX <= maxEdgeSafeX && (candX < minEdgeSafeX || candX > maxEdgeSafeX)) {
                                val emergencyTargetX = candX.coerceIn(minEdgeSafeX, maxEdgeSafeX)
                                val emergencyMaxStep = (0.98f * speed).coerceAtLeast(0.75f) * dtSec
                                candX = clampDelta(prevX, emergencyTargetX, emergencyMaxStep)
                                    .coerceIn(activeRect.left, activeRect.left + activeRect.width)
                                newVelX = ((candX - prevX) / dtSec).coerceIn(-1.05f, 1.05f)
                                camTargetX = rf.rawX
                            }

                            fx = candX
                            fy = candY
                            prevVelX = newVelX
                            prevVelY = newVelY
                            smoothW = smoothW * 0.86f + rf.faceW * 0.14f
                            smoothH = smoothH * 0.86f + rf.faceH * 0.14f
                            outW = smoothW
                            outH = smoothH
                            outReason = rf.reason
                        }

                        prevX = fx; prevY = fy; prevPtsUs = rf.ptsUs
                        poses += CropPose(
                            ptsUs = rf.ptsUs,
                            shotId = shot.shotId,
                            layoutId = rf.layoutId,
                            activeMode = CropMode.FACE_TRACK,
                            centerX = fx,
                            centerY = fy,
                            zoom = 1.0f.coerceIn(1.0f, maxAutoZoom),
                            primaryFaceW = outW,
                            primaryFaceH = outH,
                            interpolation = if (stepCut) InterpolationMode.STEP_HOLD else InterpolationMode.SMOOTH,
                            confidence = rf.conf,
                            decisionReason = outReason,
                            sharpAreaRatio = 1f,
                            activeContentRect = poseActiveRect
                        )
                    }
                }
                return Triple(poses, speakerSwitches, lowConfFallbacks)
            }
        }
    }

    /**
     * Pre-Render Director Plan Validator & Sanitizer:
     *  1. Eliminates isolated short (< 1.05s) `BLUR_BG` / `SPLIT_SCREEN` flicker islands inside the same shot.
     *  2. Audits and guarantees strict `STEP_HOLD` at every shot cut and layout change (0 cross-shot pan leaks).
     *  3. Clamps any anomalous unmotivated intra-shot smooth jump (> 0.92/s) while preserving genuine fast-subject catch-up.
     */
    fun validateAndSanitizePlan(
        shots: List<Shot>,
        segments: List<LayoutSegment>,
        poses: List<CropPose>
    ): Pair<List<LayoutSegment>, List<CropPose>> {
        if (segments.isEmpty() || poses.isEmpty()) return segments to poses

        val cleanSegments = segments.toMutableList()
        val replacedLayoutMap = HashMap<Int, LayoutSegment>()

        // Pass 1: Suppress isolated <1.05s BLUR_BG or SPLIT_SCREEN flicker islands within the same shot!
        for (i in cleanSegments.indices) {
            val cur = cleanSegments[i]
            val durUs = cur.endPtsUs - cur.startPtsUs
            val isDisruptive = cur.layout == CropMode.BLUR_BG || cur.layout == CropMode.SPLIT_SCREEN
            if (!isDisruptive || durUs >= 1_050_000L) continue

            val prevSameShot = if (i > 0 && cleanSegments[i - 1].shotId == cur.shotId) cleanSegments[i - 1] else null
            val nextSameShot = if (i + 1 < cleanSegments.size && cleanSegments[i + 1].shotId == cur.shotId) cleanSegments[i + 1] else null
            val neighbor = when {
                prevSameShot != null && prevSameShot.layout != CropMode.BLUR_BG && prevSameShot.layout != CropMode.SPLIT_SCREEN -> prevSameShot
                nextSameShot != null && nextSameShot.layout != CropMode.BLUR_BG && nextSameShot.layout != CropMode.SPLIT_SCREEN -> nextSameShot
                else -> null
            }
            if (neighbor != null) {
                val fixedSeg = cur.copy(
                    layout = neighbor.layout,
                    splitStackedVertical = neighbor.splitStackedVertical,
                    blurForegroundBox = neighbor.blurForegroundBox,
                    sharpAreaRatio = neighbor.sharpAreaRatio,
                    reason = "${neighbor.reason} (anti-flicker)"
                )
                cleanSegments[i] = fixedSeg
                replacedLayoutMap[cur.layoutId] = fixedSeg
            }
        }

        // Pass 2: Repair poses for replaced flicker segments, enforce strict STEP_HOLD on boundaries,
        // and clamp any anomalous unmotivated intra-shot smooth camera spike!
        val outPoses = ArrayList<CropPose>(poses.size)
        for ((idx, rawPose) in poses.withIndex()) {
            var p = rawPose
            val repSeg = replacedLayoutMap[p.layoutId] ?: replacedLayoutMap[p.layoutId / 100]
            if (repSeg != null) {
                val anchor = outPoses.lastOrNull { it.shotId == p.shotId && it.activeMode == repSeg.layout }
                p = p.copy(
                    activeMode = repSeg.layout,
                    centerX = anchor?.centerX ?: p.centerX,
                    centerY = anchor?.centerY ?: p.centerY,
                    zoom = anchor?.zoom ?: 1f,
                    splitStackedVertical = repSeg.splitStackedVertical,
                    sharpAreaRatio = repSeg.sharpAreaRatio,
                    decisionReason = repSeg.reason
                )
            }

            val prev = outPoses.lastOrNull()
            if (prev != null) {
                val shotChanged = p.shotId != prev.shotId
                val layoutChanged = p.layoutId != prev.layoutId || p.activeMode != prev.activeMode
                if (shotChanged || layoutChanged) {
                    if (p.interpolation != InterpolationMode.STEP_HOLD && p.interpolation != InterpolationMode.MANUAL) {
                        p = p.copy(interpolation = InterpolationMode.STEP_HOLD)
                    }
                } else if (p.interpolation == InterpolationMode.SMOOTH) {
                    val dtSec = ((p.ptsUs - prev.ptsUs).coerceAtLeast(33_000L) / 1_000_000.0).toFloat()
                    val maxSmoothJump = max(0.20f, 0.92f * dtSec)
                    if (abs(p.centerX - prev.centerX) > maxSmoothJump || abs(p.centerY - prev.centerY) > maxSmoothJump) {
                        p = p.copy(
                            centerX = clampDelta(prev.centerX, p.centerX, maxSmoothJump).coerceIn(0f, 1f),
                            centerY = clampDelta(prev.centerY, p.centerY, maxSmoothJump).coerceIn(0f, 1f)
                        )
                    }
                }
            } else if (p.interpolation == InterpolationMode.SMOOTH) {
                p = p.copy(interpolation = InterpolationMode.STEP_HOLD)
            }
            outPoses += p
        }

        return cleanSegments to outPoses
    }

    /** Virtual safe-zone dead-zone pull box: zero camera movement while subject remains inside `±deadZone`. */
    private fun pullDeadZone(current: Float, raw: Float, deadZone: Float): Float {
        val delta = raw - current
        return when {
            abs(delta) <= deadZone -> current
            delta > 0f -> raw - deadZone * 0.65f
            else -> raw + deadZone * 0.65f
        }
    }

    private fun clampDelta(prev: Float, target: Float, maxDelta: Float): Float {
        val d = target - prev
        return when {
            d > maxDelta -> prev + maxDelta
            d < -maxDelta -> prev - maxDelta
            else -> target
        }
    }

    private fun medianOf(values: List<Float>): Float {
        if (values.isEmpty()) return 0.5f
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) * 0.5f
    }

    private fun percentileOf(values: List<Float>, p: Float): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val idx = ((s.size - 1) * p.coerceIn(0f, 1f)).toInt().coerceIn(0, s.lastIndex)
        return s[idx]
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

    /**
     * V4.8 P0 Non-face OCR/UI Cluster Framing Helper:
     * Filters out tiny peripheral corner watermarks (`area < 0.0025` near corners) and detected embedded
     * subtitle bands, then computes an area-weighted center of clustered interior UI/content boxes so
     * non-face screen/slide/code shots focus cleanly on readable content rather than drifting to ceilings or lamps!
     */
    fun computeMeaningfulOcrClusterCenter(
        ocrBoxes: List<OcrBoxSample>,
        activeRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f),
        embeddedSubtitleBoxes: List<NormalizedCropRect> = emptyList()
    ): Pair<Float, Float>? {
        if (ocrBoxes.isEmpty()) return null
        val meaningful = ocrBoxes.filter { box ->
            val area = box.width * box.height
            val cx = box.centerX
            val cy = box.centerY
            val inActive = cx in (activeRect.left + activeRect.width * 0.05f)..(activeRect.left + activeRect.width * 0.95f) &&
                cy in (activeRect.top + activeRect.height * 0.06f)..(activeRect.top + activeRect.height * 0.92f)
            if (!inActive) return@filter false
            val isCornerWatermark = area < 0.0045f &&
                (cx < activeRect.left + activeRect.width * 0.16f || cx > activeRect.left + activeRect.width * 0.84f) &&
                (cy < activeRect.top + activeRect.height * 0.16f || cy > activeRect.top + activeRect.height * 0.84f)
            if (isCornerWatermark) return@filter false
            // Exclude bottom-band embedded subtitles so we focus on UI/content rather than bottom caption strip
            val overlapsEmbeddedSub = embeddedSubtitleBoxes.any { sub ->
                val interW = (min(box.right, sub.left + sub.width) - max(box.left, sub.left)).coerceAtLeast(0f)
                val interH = (min(box.bottom, sub.top + sub.height) - max(box.top, sub.top)).coerceAtLeast(0f)
                interW * interH > area * 0.35f
            }
            if (overlapsEmbeddedSub) return@filter false
            val cleanText = box.text.trim()
            cleanText.length >= 2 && area >= 0.0012f
        }
        if (meaningful.isEmpty()) return null
        // Require either >= 2 interior boxes OR 1 prominent text block (>= 1.2% frame area) so stray 1-word noise never hijacks crop
        val totalArea = meaningful.sumOf { (it.width * it.height).toDouble() }.toFloat()
        if (meaningful.size < 2 && totalArea < 0.012f) return null

        var sumWx = 0f
        var sumWy = 0f
        var sumW = 0f
        for (b in meaningful) {
            val w = ((b.width * b.height).coerceIn(0.0012f, 0.25f) * (1f + (b.text.trim().length.coerceAtMost(24) / 24f)))
            sumWx += b.centerX * w
            sumWy += b.centerY * w
            sumW += w
        }
        if (sumW <= 1e-6f) return null
        val cx = (sumWx / sumW).coerceIn(activeRect.left + activeRect.width * 0.12f, activeRect.left + activeRect.width * 0.88f)
        val cy = (sumWy / sumW).coerceIn(activeRect.top + activeRect.height * 0.14f, activeRect.top + activeRect.height * 0.84f)
        return cx to cy
    }

    /**
     * V4.8 P1 Opt-In Smart Emphasis Zoom (strictly default OFF!):
     *  - Applies smooth cubic ease-in/hold/ease-out micro zoom (`1.0x -> min(1.18f, maxAutoZoom)`) ONLY during
     *    sustained vocal energy peaks (`>= 550ms`) on clear single-subject `FACE_TRACK` shots.
     *  - Strict safety invariants:
     *      * Completely bypassed when `smartEmphasisZoomEnabled == false`, `lockManualFraming == true`,
     *        or source resolution `< 720p` (prevents visible upscaling softness).
     *      * NEVER touches `SPLIT_SCREEN`, `GAMING_FACECAM`, `BLUR_BG`, `FIT`, or `MANUAL` poses.
     *      * Respects face margin (`faceW * (1 + 2 * faceSafeMargin) <= baseCropW / zoom`), >= 3.5s cooldown,
     *        and resets cleanly at every `STEP_HOLD` shot/speaker cut!
     */
    fun applySmartEmphasisZoom(
        poses: List<CropPose>,
        obsSet: ClipObservationSet,
        cropSettings: SmartCropSettings,
        targetAspect: Float,
        activeRect: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f)
    ): List<CropPose> {
        if (!cropSettings.smartEmphasisZoomEnabled ||
            cropSettings.lockManualFraming ||
            poses.size < 6 ||
            obsSet.srcDisplayH < 720 ||
            cropSettings.maxAutoZoom <= 1.03f
        ) {
            return poses
        }
        val obsSorted = obsSet.observations.sortedBy { it.ptsUs }
        if (obsSorted.isEmpty()) return poses

        val rmsValues = obsSorted.map { it.audioRms }.filter { it.isFinite() }
        if (rmsValues.size < 4) return poses
        val medianRms = medianOf(rmsValues)
        val peakThreshold = max(0.62f, (medianRms + 0.16f).coerceAtMost(0.84f))

        // Base 1.0x crop width in normalized upright source coordinates
        val srcAspect = (obsSet.srcDisplayW.toFloat() * activeRect.width) /
            (obsSet.srcDisplayH.toFloat() * activeRect.height).coerceAtLeast(1f)
        val baseCropW = if (srcAspect > targetAspect) {
            (targetAspect / srcAspect) * activeRect.width
        } else {
            activeRect.width
        }.coerceIn(0.25f, 1f)

        val hardZoomCap = min(1.18f, cropSettings.maxAutoZoom.coerceIn(1.0f, 1.50f))
        val out = poses.toMutableList()
        var lastSwellEndUs = -10_000_000L

        // Scan contiguous same-shot, same-layout FACE_TRACK spans independently
        var spanStart = 0
        while (spanStart < out.size) {
            val first = out[spanStart]
            if (first.activeMode != CropMode.FACE_TRACK) {
                spanStart++
                continue
            }
            var spanEnd = spanStart + 1
            while (spanEnd < out.size &&
                out[spanEnd].shotId == first.shotId &&
                out[spanEnd].layoutId == first.layoutId &&
                out[spanEnd].activeMode == CropMode.FACE_TRACK &&
                out[spanEnd].interpolation != InterpolationMode.STEP_HOLD
            ) {
                spanEnd++
            }

            // Detect sustained vocal peak runs inside [spanStart .. spanEnd)
            var idx = spanStart
            while (idx < spanEnd) {
                val p = out[idx]
                if (p.ptsUs - lastSwellEndUs < 3_500_000L) {
                    idx++
                    continue
                }
                val nearObs = obsSorted.minByOrNull { abs(it.ptsUs - p.ptsUs) }
                val isPeak = nearObs != null && abs(nearObs.ptsUs - p.ptsUs) <= 450_000L && nearObs.audioRms >= peakThreshold
                val faceClear = p.primaryFaceW in 0.05f..0.42f && p.primaryFaceH in 0.07f..0.52f && p.confidence >= 0.70f
                if (!isPeak || !faceClear) {
                    idx++
                    continue
                }

                // Measure contiguous peak run
                var runEnd = idx + 1
                while (runEnd < spanEnd) {
                    val rp = out[runEnd]
                    val ro = obsSorted.minByOrNull { abs(it.ptsUs - rp.ptsUs) }
                    val stillHigh = ro != null && abs(ro.ptsUs - rp.ptsUs) <= 450_000L && ro.audioRms >= (peakThreshold - 0.08f)
                    if (!stillHigh || rp.primaryFaceW > 0.44f || rp.confidence < 0.65f) break
                    runEnd++
                }

                val peakStartUs = out[idx].ptsUs
                val peakEndUs = out[runEnd - 1].ptsUs
                if (peakEndUs - peakStartUs >= 550_000L) {
                    val swellStartUs = (peakStartUs - 200_000L).coerceAtLeast(out[spanStart].ptsUs)
                    val easeInUs = 450_000L
                    val holdEndUs = max(peakEndUs, swellStartUs + easeInUs + 1_500_000L)
                        .coerceAtMost(swellStartUs + 3_200_000L)
                        .coerceAtMost(out[spanEnd - 1].ptsUs)
                    val easeOutUs = 550_000L
                    val swellEndUs = (holdEndUs + easeOutUs).coerceAtMost(out[spanEnd - 1].ptsUs)

                    // Compute strict face-safe zoom cap across the swell window
                    val maxFaceWInSwell = (spanStart until spanEnd)
                        .filter { out[it].ptsUs in swellStartUs..swellEndUs }
                        .maxOfOrNull { out[it].primaryFaceW }
                        ?: p.primaryFaceW
                    val reqWidth = maxFaceWInSwell * (1f + 2f * cropSettings.faceSafeMargin.coerceIn(0.24f, 0.50f))
                    val faceSafeCap = if (reqWidth > 0.05f) (baseCropW / reqWidth).coerceIn(1.0f, hardZoomCap) else hardZoomCap
                    val targetPeakZoom = min(hardZoomCap, faceSafeCap)

                    if (targetPeakZoom >= 1.04f && swellEndUs > swellStartUs + easeInUs) {
                        for (k in spanStart until spanEnd) {
                            val kp = out[k]
                            if (kp.ptsUs < swellStartUs || kp.ptsUs > swellEndUs) continue
                            val tFrac = when {
                                kp.ptsUs < swellStartUs + easeInUs -> {
                                    val u = ((kp.ptsUs - swellStartUs).toFloat() / easeInUs).coerceIn(0f, 1f)
                                    u * u * (3f - 2f * u) // smoothstep cubic ease-in
                                }
                                kp.ptsUs <= holdEndUs -> 1f
                                else -> {
                                    val u = ((swellEndUs - kp.ptsUs).toFloat() / easeOutUs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                                    u * u * (3f - 2f * u) // smoothstep cubic ease-out
                                }
                            }
                            val zoomed = (1.0f + (targetPeakZoom - 1.0f) * tFrac).coerceIn(1.0f, targetPeakZoom)
                            if (zoomed > kp.zoom + 0.002f) {
                                out[k] = kp.copy(
                                    zoom = zoomed,
                                    decisionReason = "${kp.decisionReason} (vurgu yakınlaştırma)"
                                )
                            }
                        }
                        lastSwellEndUs = swellEndUs
                    }
                    idx = runEnd
                } else {
                    idx = runEnd
                }
            }
            spanStart = spanEnd
        }
        return out
    }

    /**
     * V4.9+ Bug E: Inter-shot layout-switch hysteresis.
     * Eliminates distracting rapid layout-mode flip-flops (e.g., 13 switches in 31.9s between FACE_TRACK,
     * OBJECT_TRACK, and BLUR_BG across brief < 1.35s micro-shots sandwiched between identical surrounding layouts)
     * while strictly preserving real sustained mode shifts, explicit GAMING_FACECAM, and STEP_HOLD cut boundaries!
     */
    internal fun suppressRapidInterShotLayoutChurn(
        segments: List<LayoutSegment>,
        poses: List<CropPose>,
        minSwitchHoldUs: Long = 1_350_000L
    ): Pair<List<LayoutSegment>, List<CropPose>> {
        if (segments.size < 3 || poses.isEmpty()) return segments to poses
        val outSegs = segments.toMutableList()
        val outPoses = poses.toMutableList()

        for (i in 1 until outSegs.lastIndex) {
            val prev = outSegs[i - 1]
            val cur = outSegs[i]
            val next = outSegs[i + 1]
            val durUs = (cur.endPtsUs - cur.startPtsUs).coerceAtLeast(0L)
            val isSandwichFlipFlop = durUs < minSwitchHoldUs &&
                prev.layout == next.layout &&
                cur.layout != prev.layout &&
                cur.layout != CropMode.GAMING_FACECAM &&
                prev.layout != CropMode.GAMING_FACECAM &&
                cur.layout != CropMode.SPLIT_SCREEN &&
                prev.layout != CropMode.SPLIT_SCREEN
            if (isSandwichFlipFlop) {
                // Keep framing safe inside the suppressed micro-shot while stabilizing the active layout mode
                val mergedSeg = cur.copy(
                    layout = prev.layout,
                    splitStackedVertical = prev.splitStackedVertical,
                    blurForegroundBox = if (prev.layout == CropMode.BLUR_BG) prev.blurForegroundBox else null,
                    sharpAreaRatio = if (prev.layout == CropMode.BLUR_BG) prev.sharpAreaRatio else 1f,
                    reason = "${cur.reason} [histerezis: <1.35sn salınım önlendi]"
                )
                outSegs[i] = mergedSeg
                for (k in outPoses.indices) {
                    val p = outPoses[k]
                    if (p.layoutId == cur.layoutId) {
                        outPoses[k] = p.copy(
                            activeMode = prev.layout,
                            splitStackedVertical = prev.splitStackedVertical,
                            sharpAreaRatio = mergedSeg.sharpAreaRatio,
                            decisionReason = "${p.decisionReason} [histerezis]"
                        )
                    }
                }
            }
        }
        return outSegs to outPoses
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

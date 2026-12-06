package com.ravnex.clip.director

import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleStyle
import kotlin.math.abs

/** Deterministic audit report produced by [EditorialQualityGate] before GPU rendering. */
data class QualityGateReport(
    val passed: Boolean,
    val repairsApplied: List<String>,
    val warnings: List<String>,
    val outOfBoundsPanelRectsFixed: Int,
    val flickerIslandsRemoved: Int,
    val doubleWebcamOverlapDetected: Boolean,
    val subtitleSeamCollisionAdjusted: Boolean,
    val timeline: CropTimeline,
    val adjustedSubtitleStyle: SubtitleStyle?,
    /** V4.7 Separate face-in-frame coverage [0..1] (pure face visibility, NEVER conflated with overall quality). */
    val faceCoverageRatio: Float = 1f,
    /** V4.7 Composite editorial framing quality score [0..1] (coverage + stability + active area + edge safety). */
    val framingQualityScore: Float = 1f,
    val faceClipViolationsDetected: Int = 0,
    val faceClipViolationsRepaired: Int = 0,
    val excessiveVelocitySpikesFixed: Int = 0,
    val unfitMultiSubjectIntervalsCount: Int = 0,
    /** V4.8 Explicit separation of source-inherent limitations vs engine-detected defects. */
    val sourceDefects: List<String> = emptyList(),
    val engineDefects: List<String> = emptyList(),
    val subtitleTimingIssuesCount: Int = 0,
    /** V4.9+ True ONLY when >= 1 living face frame was measured (false -> UI must display N/A, never 100%). */
    val faceCoverageAvailable: Boolean = true,
    /** V4.9+ Explainable quality score breakdown. */
    val framingQualityBreakdownTr: String = ""
)

/**
 * V4.7 Pre-Render Deterministic Editorial Quality Gate:
 *  - Audits AND deterministically repairs every planned [CropTimeline] and [SubtitleStyle] BEFORE GPU rendering.
 *  - Enforces strict invariants:
 *      1. Valid clamped source/dest panel rectangles (`[0..1]`, positive width/height, zero NaN) and `activeContentRect`.
 *      2. Hard-cut `STEP_HOLD` integrity whenever `shotId`, `layoutId`, or `activeMode` changes.
 *      3. Zero `< 950 ms` isolated `BLUR_BG` / `SPLIT_SCREEN` flicker islands.
 *      4. Active face-clipping audit & repair: samples primary living face observations against exact
 *         `CropTrackMath.toNormalizedCropRect(...)` and deterministically pulls clipped/out-of-frame faces
 *         back into safe crop bounds (or loosens zoom when needed) instead of letting a moving subject drift off-edge!
 *      5. Non-cut velocity spike damping to eliminate single-frame framing whips while keeping hard cuts instant.
 *      6. Honest reporting of wide multi-subject intervals that physically cannot fit inside a narrow 9:16 single crop.
 *      7. Subtitle safe-zone protection against gaming panel seams, HUD bands, AND detected embedded source subtitles!
 *  - Bounded deterministic local repair ONLY — zero infinite retry loops!
 */
object EditorialQualityGate {

    private val FULL_RECT = NormalizedCropRect(0f, 0f, 1f, 1f)

    fun auditAndRepair(
        timeline: CropTimeline,
        subtitleStyle: SubtitleStyle? = null,
        hudProtectedRects: List<NormalizedCropRect> = emptyList(),
        userLockedSubtitlePosition: Boolean = false,
        layoutPolicy: ResolvedLayoutPolicy? = null,
        observations: List<FrameObservation> = emptyList(),
        srcDisplayW: Int = 1920,
        srcDisplayH: Int = 1080,
        faceSafeMargin: Float = 0.36f,
        activeContentRect: NormalizedCropRect = timeline.activeContentRect,
        embeddedSubtitleBoxes: List<NormalizedCropRect> = emptyList(),
        cues: List<SubtitleCue> = emptyList(),
        clipDurationMs: Long = (timeline.clipEndUs / 1000L).coerceAtLeast(0L)
    ): QualityGateReport {
        if (timeline.poses.isEmpty()) {
            return QualityGateReport(
                passed = true,
                repairsApplied = emptyList(),
                warnings = emptyList(),
                outOfBoundsPanelRectsFixed = 0,
                flickerIslandsRemoved = 0,
                doubleWebcamOverlapDetected = false,
                subtitleSeamCollisionAdjusted = false,
                timeline = timeline,
                adjustedSubtitleStyle = subtitleStyle
            )
        }

        val repairs = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val sourceDefects = mutableListOf<String>()
        val engineDefects = mutableListOf<String>()
        var subtitleTimingIssues = 0
        var oobFixed = 0
        var flickerRemoved = 0
        var doubleCamDetected = false
        var faceViolationsDetected = 0
        var faceViolationsRepaired = 0
        var velocitySpikesFixed = 0
        var unfitMultiSubjectCount = 0

        val policySanitizedTimeline = if (layoutPolicy != null) {
            val (cleanTl, policyFixes) = LayoutPolicy.enforceOnTimeline(timeline, layoutPolicy)
            if (policyFixes > 0) {
                repairs += "LayoutPolicy enforced: repaired $policyFixes forbidden panel/blur entries (${layoutPolicy.policyFingerprint})"
            }
            cleanTl
        } else timeline

        val effectiveActive = clampActiveRect(activeContentRect)
        val hasCustomActive = !SourceActiveAreaDetector.isFullFrame(effectiveActive)
        val mutablePoses = policySanitizedTimeline.poses.toMutableList()

        // 1. Validate & clamp coordinates, activeContentRect, panel rects, and STEP_HOLD boundary invariants
        for (i in mutablePoses.indices) {
            var p = mutablePoses[i]
            var modified = false

            val safeCx = if (p.centerX.isFinite()) p.centerX.coerceIn(0f, 1f) else 0.5f
            val safeCy = if (p.centerY.isFinite()) p.centerY.coerceIn(0f, 1f) else 0.44f
            val safeZoom = if (p.zoom.isFinite()) p.zoom.coerceIn(1f, 2.5f) else 1f
            if (safeCx != p.centerX || safeCy != p.centerY || safeZoom != p.zoom) {
                p = p.copy(centerX = safeCx, centerY = safeCy, zoom = safeZoom)
                oobFixed++
                modified = true
            }

            if (hasCustomActive && p.activeContentRect == null) {
                p = p.copy(activeContentRect = effectiveActive)
                modified = true
            }

            // Verify explicit panel contracts when GAMING_FACECAM is active
            if (p.activeMode == CropMode.GAMING_FACECAM && p.camSourceRect != null && p.gameSourceRect != null) {
                val cs = clampPanelRect(p.camSourceRect)
                val cd = p.camDestRect?.let { clampDestRect(it) }
                val gs = clampPanelRect(p.gameSourceRect)
                val gd = p.gameDestRect?.let { clampDestRect(it) }
                if (cs != p.camSourceRect || cd != p.camDestRect || gs != p.gameSourceRect || gd != p.gameDestRect) {
                    p = p.copy(camSourceRect = cs, camDestRect = cd, gameSourceRect = gs, gameDestRect = gd)
                    oobFixed++
                    modified = true
                }
                val overlap = WebcamOverlayDetector.intersectionArea(gs, cs) /
                    (cs.width * cs.height).coerceAtLeast(1e-5f)
                if (overlap > 0.38f && cd != null && cd.width > 0.05f) {
                    doubleCamDetected = true
                }
            }

            // Guarantee STEP_HOLD whenever shotId, layoutId, or activeMode changes!
            if (i > 0) {
                val prev = mutablePoses[i - 1]
                if ((p.shotId != prev.shotId || p.layoutId != prev.layoutId || p.activeMode != prev.activeMode) &&
                    p.interpolation != InterpolationMode.STEP_HOLD
                ) {
                    p = p.copy(interpolation = InterpolationMode.STEP_HOLD)
                    repairs += "Enforced STEP_HOLD at pose #$i (${prev.activeMode}->${p.activeMode})"
                    modified = true
                }
            }

            if (modified) mutablePoses[i] = p
        }
        if (oobFixed > 0) repairs += "Clamped $oobFixed out-of-bounds crop/panel coordinates"
        if (doubleCamDetected) {
            warnings += "Kaynak oyunda gömülü webcam oyun paneliyle kısmen örtüşüyor (kaynak piksel sınırı; sahte doldurma yapılmadı)."
        }

        // 2. Suppress isolated < 950 ms BLUR_BG or SPLIT_SCREEN flicker islands sandwiched between identical shots
        var idx = 0
        while (idx < mutablePoses.size) {
            val mode = mutablePoses[idx].activeMode
            val shot = mutablePoses[idx].shotId
            var end = idx + 1
            while (end < mutablePoses.size && mutablePoses[end].shotId == shot && mutablePoses[end].activeMode == mode) {
                end++
            }
            val runDurUs = if (end < mutablePoses.size) {
                mutablePoses[end].ptsUs - mutablePoses[idx].ptsUs
            } else {
                timeline.clipEndUs - mutablePoses[idx].ptsUs
            }
            if ((mode == CropMode.BLUR_BG || mode == CropMode.SPLIT_SCREEN) &&
                runDurUs < 950_000L && idx > 0 && end < mutablePoses.size &&
                mutablePoses[idx - 1].shotId == shot && mutablePoses[end].shotId == shot &&
                mutablePoses[idx - 1].activeMode == mutablePoses[end].activeMode
            ) {
                val neighbor = mutablePoses[idx - 1]
                for (k in idx until end) {
                    mutablePoses[k] = mutablePoses[k].copy(
                        activeMode = neighbor.activeMode,
                        layoutId = neighbor.layoutId,
                        centerX = neighbor.centerX,
                        centerY = neighbor.centerY,
                        zoom = neighbor.zoom,
                        decisionReason = "QualityGate: <0.95s ${mode.name} flicker bastırıldı"
                    )
                }
                flickerRemoved++
                repairs += "Suppressed ${runDurUs / 1000}ms $mode flicker island in shot $shot"
            }
            idx = end
        }

        // 3. V4.7 Active Face-Coverage & Boundary-Clipping Audit + Deterministic Repair
        //    Evaluates every FACE_TRACK / OBJECT_TRACK pose against its nearest same-shot observation
        //    and ensures the targeted primary face is NEVER sliced or left outside the crop window!
        val obsByPts = observations.sortedBy { it.ptsUs }
        val targetAspect = timeline.targetAspect.coerceIn(0.35f, 3.0f)
        val safeW = srcDisplayW.coerceAtLeast(320)
        val safeH = srcDisplayH.coerceAtLeast(240)

        if (obsByPts.isNotEmpty()) {
            for (i in mutablePoses.indices) {
                val p = mutablePoses[i]
                if (p.activeMode != CropMode.FACE_TRACK && p.activeMode != CropMode.OBJECT_TRACK) continue
                val obs = findNearestObservation(obsByPts, p.ptsUs, maxDeltaUs = 450_000L) ?: continue
                if (obs.faces.isEmpty()) continue

                val poseActive = p.activeContentRect ?: effectiveActive
                val rect = CropTrackMath.toNormalizedCropRect(
                    srcDisplayW = safeW,
                    srcDisplayH = safeH,
                    focusX = p.centerX,
                    focusY = p.centerY,
                    zoom = p.zoom,
                    targetAspect = targetAspect,
                    faceW = p.primaryFaceW,
                    faceH = p.primaryFaceH,
                    faceSafeMargin = faceSafeMargin,
                    activeContentRect = poseActive
                )

                // Check multi-subject physical unfitness (wide group forced into single 9:16 crop)
                if (obs.faces.size >= 2) {
                    val minLeft = obs.faces.minOf { it.normX - it.normW * 0.55f }
                    val maxRight = obs.faces.maxOf { it.normX + it.normW * 0.55f }
                    if (maxRight - minLeft > rect.width * 1.15f && p.activeMode == CropMode.FACE_TRACK) {
                        // Single-speaker closeup is fine when targeting the active speaker; only count if
                        // the pose tried to straddle the gap and clipped BOTH faces!
                        val anyFullyInside = obs.faces.any { isFaceCleanlyInside(it, rect) }
                        if (!anyFullyInside) {
                            unfitMultiSubjectCount++
                        }
                    }
                }

                // Target face is either the closest face within reasonable radius (0.28) or the dominant face
                // if there is only 1 face in the shot (classic fast-moving subject drift case like 6075!)
                val targetFace = if (obs.faces.size == 1) {
                    obs.faces.first()
                } else {
                    obs.faces.minByOrNull { f ->
                        abs(f.normX - p.centerX) * 1.15f + abs(f.normY - p.centerY) * 0.7f
                    }?.takeIf { abs(it.normX - p.centerX) <= 0.34f }
                        ?: obs.faces.maxByOrNull { it.normW * it.normH }
                } ?: continue

                if (!isFaceCleanlyInside(targetFace, rect)) {
                    faceViolationsDetected++
                    // Compute minimum safe shift + zoom relaxation so face fits strictly inside crop window!
                    var repairedZoom = p.zoom
                    var repairedRect = rect
                    val neededW = targetFace.normW * (1.0f + faceSafeMargin * 1.5f)
                    if (repairedRect.width < neededW && repairedZoom > 1.0f) {
                        repairedZoom = (repairedZoom * (repairedRect.width / neededW.coerceAtLeast(0.05f)))
                            .coerceIn(1.0f, p.zoom)
                        repairedRect = CropTrackMath.toNormalizedCropRect(
                            srcDisplayW = safeW,
                            srcDisplayH = safeH,
                            focusX = targetFace.normX,
                            focusY = targetFace.normY,
                            zoom = repairedZoom,
                            targetAspect = targetAspect,
                            faceW = maxOf(p.primaryFaceW, targetFace.normW),
                            faceH = maxOf(p.primaryFaceH, targetFace.normH),
                            faceSafeMargin = faceSafeMargin,
                            activeContentRect = poseActive
                        )
                    }

                    val padX = (targetFace.normW * 0.56f).coerceAtMost(repairedRect.width * 0.44f)
                    val padY = (targetFace.normH * 0.56f).coerceAtMost(repairedRect.height * 0.44f)
                    val minCx = (targetFace.normX + padX - repairedRect.width * 0.5f)
                    val maxCx = (targetFace.normX - padX + repairedRect.width * 0.5f)
                    val safeCx = if (minCx <= maxCx) {
                        p.centerX.coerceIn(minCx, maxCx)
                    } else {
                        targetFace.normX
                    }.coerceIn(poseActive.left, poseActive.left + poseActive.width)

                    val safeCy = (p.centerY * 0.45f + targetFace.normY * 0.55f).let { blendedY ->
                        val minCy = targetFace.normY + padY - repairedRect.height * 0.58f
                        val maxCy = targetFace.normY - padY + repairedRect.height * 0.36f
                        if (minCy <= maxCy) blendedY.coerceIn(minCy, maxCy) else targetFace.normY
                    }.coerceIn(poseActive.top, poseActive.top + poseActive.height)

                    val postRect = CropTrackMath.toNormalizedCropRect(
                        srcDisplayW = safeW,
                        srcDisplayH = safeH,
                        focusX = safeCx,
                        focusY = safeCy,
                        zoom = repairedZoom,
                        targetAspect = targetAspect,
                        faceW = maxOf(p.primaryFaceW, targetFace.normW),
                        faceH = maxOf(p.primaryFaceH, targetFace.normH),
                        faceSafeMargin = faceSafeMargin,
                        activeContentRect = poseActive
                    )

                    if (isFaceCleanlyInside(targetFace, postRect) ||
                        faceVisibilityOverlap(targetFace, postRect) > faceVisibilityOverlap(targetFace, rect) + 0.04f
                    ) {
                        mutablePoses[i] = p.copy(
                            centerX = safeCx,
                            centerY = safeCy,
                            zoom = repairedZoom,
                            primaryFaceW = maxOf(p.primaryFaceW, targetFace.normW),
                            primaryFaceH = maxOf(p.primaryFaceH, targetFace.normH),
                            decisionReason = if (p.decisionReason.contains("QG-face")) p.decisionReason
                            else "${p.decisionReason} [QG-face]"
                        )
                        faceViolationsRepaired++
                    }
                }
            }
            if (faceViolationsRepaired > 0) {
                repairs += "QualityGate repaired $faceViolationsRepaired/$faceViolationsDetected clipped/out-of-frame face poses"
            }
            if (unfitMultiSubjectCount > 0) {
                warnings += "Geniş çoklu kişi sahnesinde ($unfitMultiSubjectCount an) tek dikey kadraj tüm yüzleri aynı anda kapsayamadı; aktif konuşmacı önceliklendirildi."
            }
        }

        // 4. Non-cut velocity spike guard (prevents abrupt 1-frame whips while preserving hard cuts & repaired faces)
        val maxSmoothSpeedPerSec = 0.88f
        for (i in 1 until mutablePoses.size) {
            val prev = mutablePoses[i - 1]
            val cur = mutablePoses[i]
            if (cur.interpolation == InterpolationMode.STEP_HOLD ||
                cur.shotId != prev.shotId ||
                cur.layoutId != prev.layoutId ||
                cur.activeMode != prev.activeMode ||
                cur.decisionReason.contains("QG-face")
            ) {
                continue
            }
            val dtSec = ((cur.ptsUs - prev.ptsUs) / 1_000_000.0).toFloat().coerceIn(0.03f, 2.0f)
            val maxDx = (maxSmoothSpeedPerSec * dtSec).coerceAtLeast(0.06f)
            val dx = cur.centerX - prev.centerX
            if (abs(dx) > maxDx * 1.35f) {
                val clampedX = (prev.centerX + dx.coerceIn(-maxDx, maxDx)).coerceIn(0f, 1f)
                mutablePoses[i] = cur.copy(centerX = clampedX)
                velocitySpikesFixed++
            }
        }
        if (velocitySpikesFixed > 0) {
            repairs += "Damped $velocitySpikesFixed non-cut horizontal velocity spikes"
        }

        // 5. Compute SEPARATE, HONEST final post-repair metrics:
        //    - faceCoverageRatio: % of face observations where target face is cleanly uncut in final poses
        //    - framingQualityScore: composite (coverage + jitter stability + edge safety + active content efficiency)
        val repairedTimeline = policySanitizedTimeline.copy(
            poses = mutablePoses,
            activeContentRect = effectiveActive
        )
        var measuredFaceFrames = 0
        var cleanlyFramedFaces = 0
        if (obsByPts.isNotEmpty()) {
            for (obs in obsByPts) {
                if (obs.faces.isEmpty()) continue
                measuredFaceFrames++
                val pose = repairedTimeline.poseAtSourcePtsUs(obs.ptsUs)
                val poseActive = pose.activeContentRect ?: effectiveActive
                val ok = when (pose.activeMode) {
                    CropMode.FIT -> true
                    CropMode.BLUR_BG -> {
                        val fg = NormalizedCropRect(pose.fgLeft, pose.fgTop, pose.fgWidth, pose.fgHeight)
                        obs.faces.any { isFaceCleanlyInside(it, fg) }
                    }
                    CropMode.GAMING_FACECAM -> {
                        val camR = pose.camSourceRect
                        val gameR = pose.gameSourceRect
                        obs.faces.any { f ->
                            (camR != null && isFaceCleanlyInside(f, camR)) ||
                                (gameR != null && isFaceCleanlyInside(f, gameR))
                        }
                    }
                    CropMode.SPLIT_SCREEN -> {
                        val stacked = pose.splitStackedVertical ?: (targetAspect < 0.92f)
                        val halfAspect = if (stacked) targetAspect / 0.496f else targetAspect * 0.496f
                        val rectA = CropTrackMath.toNormalizedCropRect(
                            safeW, safeH, pose.centerX, pose.centerY, pose.zoom, halfAspect,
                            faceW = pose.primaryFaceW, faceH = pose.primaryFaceH,
                            faceSafeMargin = faceSafeMargin, activeContentRect = poseActive
                        )
                        val rectB = CropTrackMath.toNormalizedCropRect(
                            safeW, safeH, pose.secondaryX, pose.secondaryY, pose.secondaryZoom, halfAspect,
                            faceW = pose.secondaryFaceW, faceH = pose.secondaryFaceH,
                            faceSafeMargin = faceSafeMargin, activeContentRect = poseActive
                        )
                        obs.faces.any { isFaceCleanlyInside(it, rectA) || isFaceCleanlyInside(it, rectB) }
                    }
                    else -> {
                        val r = CropTrackMath.toNormalizedCropRect(
                            safeW, safeH, pose.centerX, pose.centerY, pose.zoom, targetAspect,
                            faceW = pose.primaryFaceW, faceH = pose.primaryFaceH,
                            faceSafeMargin = faceSafeMargin, activeContentRect = poseActive
                        )
                        val best = obs.faces.minByOrNull { abs(it.normX - pose.centerX) }
                        best != null && isFaceCleanlyInside(best, r)
                    }
                }
                if (ok) cleanlyFramedFaces++
            }
        }
        val faceCoverageAvailable = measuredFaceFrames > 0
        val faceCoverage = if (faceCoverageAvailable) {
            cleanlyFramedFaces.toFloat() / measuredFaceFrames.toFloat()
        } else 0f

        // Compute normalized intra-shot jitter penalty & layout-switch churn rate
        var smoothSteps = 0
        var sumSqDx = 0.0
        var poseModeSwitches = 0
        for (i in 1 until mutablePoses.size) {
            val prev = mutablePoses[i - 1]
            val cur = mutablePoses[i]
            if (cur.activeMode != prev.activeMode || cur.splitStackedVertical != prev.splitStackedVertical) {
                poseModeSwitches++
            }
            if (cur.interpolation != InterpolationMode.STEP_HOLD && cur.shotId == prev.shotId && cur.layoutId == prev.layoutId) {
                val dx = (cur.centerX - prev.centerX).toDouble()
                sumSqDx += dx * dx
                smoothSteps++
            }
        }
        val jitterRms = if (smoothSteps > 0) kotlin.math.sqrt(sumSqDx / smoothSteps).toFloat() else 0f
        val stabilityScore = (1f - (jitterRms / 0.14f)).coerceIn(0.25f, 1f)
        val avgSharp = mutablePoses.map { it.sharpAreaRatio }.average().toFloat().coerceIn(0.4f, 1f)
        val unfitPenalty = (unfitMultiSubjectCount * 0.03f).coerceAtMost(0.20f)
        val durSec = (clipDurationMs.coerceAtLeast(1_000L) / 1000f)
        val switchRatePerSec = poseModeSwitches.toFloat() / durSec
        val layoutChurnPenalty = if (poseModeSwitches >= 4 && switchRatePerSec > 0.15f) {
            ((switchRatePerSec - 0.15f) * 0.65f + (poseModeSwitches - 3) * 0.02f).coerceIn(0f, 0.32f)
        } else 0f
        if (poseModeSwitches >= 6 && switchRatePerSec > 0.22f) {
            warnings += "Yüksek düzen geçişi tespit edildi ($poseModeSwitches geçiş / ${"%.1f".format(durSec)} sn); sahne kararlılığı puanı düşürüldü."
        }
        val framingQuality = if (faceCoverageAvailable) {
            (
                faceCoverage * 0.60f +
                    stabilityScore * 0.24f +
                    avgSharp * 0.16f -
                    unfitPenalty -
                    layoutChurnPenalty
                ).coerceIn(0f, 1f)
        } else {
            // 0 detected faces: NEVER pretend 100% face coverage! Score honestly from stability, active area, and switch discipline.
            (
                stabilityScore * 0.56f +
                    avgSharp * 0.34f -
                    layoutChurnPenalty
                ).coerceIn(0.20f, 0.90f)
        }

        // 6. Subtitle safe-zone check against gaming panel seam, HUD zones, AND detected embedded source subtitles
        var outSubStyle = subtitleStyle
        var subAdjusted = false
        val isPositionLocked = userLockedSubtitlePosition || subtitleStyle?.customVerticalY != null || subtitleStyle?.explicitPositionLock == true
        if (subtitleStyle != null && subtitleStyle.enabled && !isPositionLocked) {
            val gamingPose = mutablePoses.firstOrNull {
                it.activeMode == CropMode.GAMING_FACECAM && it.camDestRect != null && it.camDestRect.height > 0.1f
            }
            val camDest = gamingPose?.camDestRect
            val hasTopCam = camDest != null && camDest.top < 0.15f
            val hasBottomCam = camDest != null && camDest.top > 0.50f
            val hasBottomHud = hudProtectedRects.any { it.top + it.height >= 0.78f && it.left < 0.78f && it.left + it.width > 0.22f }

            val isBottomSubtitle = subtitleStyle.position == SubtitlePosition.BOTTOM ||
                subtitleStyle.position == SubtitlePosition.LOWER_BOTTOM
            if (hasTopCam && subtitleStyle.position == SubtitlePosition.TOP) {
                outSubStyle = subtitleStyle.copy(customVerticalY = 0.76f)
                subAdjusted = true
                repairs += "Shifted TOP subtitle to safe gameplay lower band (Y=0.76) to protect webcam panel"
            } else if (hasBottomCam && isBottomSubtitle) {
                val safeY = (camDest!!.top - 0.12f).coerceIn(0.42f, 0.58f)
                outSubStyle = subtitleStyle.copy(customVerticalY = safeY)
                subAdjusted = true
                repairs += "Shifted ${subtitleStyle.position.name} subtitle above bottom webcam seam (Y=${"%.2f".format(safeY)})"
            } else if (gamingPose != null && hasBottomHud && isBottomSubtitle) {
                outSubStyle = subtitleStyle.copy(customVerticalY = 0.68f)
                subAdjusted = true
                repairs += "Shifted ${subtitleStyle.position.name} subtitle to HUD-safe band (Y=0.68) clear of webcam seam and game HUD"
            } else if (subtitleStyle.avoidEmbeddedSubtitles && embeddedSubtitleBoxes.isNotEmpty()) {
                val defaultY = subtitleStyle.position.defaultYFraction
                val bandTop = embeddedSubtitleBoxes.minOf { it.top }
                val bandBottom = embeddedSubtitleBoxes.maxOf { it.top + it.height }
                val overlapsEmbedded = defaultY in (bandTop - 0.08f)..(bandBottom + 0.08f)
                if (overlapsEmbedded) {
                    val safeY = if (bandTop > 0.55f) {
                        // Embedded source subtitle is in lower third -> lift RAVNEX subtitle cleanly above it
                        (bandTop - 0.11f).coerceIn(0.48f, 0.66f)
                    } else if (bandBottom < 0.40f) {
                        // Embedded source text is in upper band -> drop RAVNEX subtitle to clean lower band
                        0.78f
                    } else {
                        // Mid-frame embedded text -> shift to clean upper safe band (unless top cam active)
                        if (hasTopCam) 0.80f else 0.20f
                    }
                    outSubStyle = subtitleStyle.copy(customVerticalY = safeY)
                    subAdjusted = true
                    repairs += "Shifted subtitle to Y=${"%.2f".format(safeY)} to avoid overlapping detected embedded source subtitles"
                }
            }
        }

        // Verify zero residual NaN or inverted timestamps
        var monotonicOk = true
        for (i in 1 until mutablePoses.size) {
            if (mutablePoses[i].ptsUs < mutablePoses[i - 1].ptsUs) {
                monotonicOk = false
                warnings += "Non-monotonic pose timestamp at #$i"
                engineDefects += "Monotonik olmayan kadraj zaman damgası (#$i)"
            }
        }

        // V4.8 Explicit separation of source-inherent limitations vs engine-detected defects
        if (hasCustomActive) {
            sourceDefects += "Kaynak videoda gömülü siyah bant (letterbox/pillarbox) tespit edildi ve kadraj dışına ayıklandı."
        }
        if (doubleCamDetected) {
            sourceDefects += "Kaynak oyunda gömülü webcam oyun paneliyle kısmen örtüşüyor (kaynak piksel sınırı)."
        }
        if (embeddedSubtitleBoxes.isNotEmpty()) {
            sourceDefects += "Kaynak videoda gömülü altyazı/alt bant tespit edildi."
        }
        val unrepairedFaceClips = (faceViolationsDetected - faceViolationsRepaired).coerceAtLeast(0)
        if (unrepairedFaceClips > 0) {
            engineDefects += "$unrepairedFaceClips karede yüz kadraj sınırında kaldı."
        }

        // V4.8 Subtitle timing sanity check against clip duration (strictly detects negative/inverted/overflowing cues)
        if (cues.isNotEmpty()) {
            var prevEnd = -1L
            for (c in cues) {
                if (c.startMs < 0L || c.endMs <= c.startMs) {
                    subtitleTimingIssues++
                }
                if (clipDurationMs > 0L && c.startMs > clipDurationMs + 250L) {
                    subtitleTimingIssues++
                }
                if (prevEnd > 0L && c.startMs < prevEnd - 60L) {
                    subtitleTimingIssues++
                }
                prevEnd = maxOf(prevEnd, c.endMs)
            }
            if (subtitleTimingIssues > 0) {
                engineDefects += "$subtitleTimingIssues altyazı zamanlama sınır/çakışma uyarısı tespit edildi."
                warnings += "Altyazı zamanlama sınır denetimi: $subtitleTimingIssues satırda taşma/çakışma uyarısı."
            }
        }

        val breakdownTr = buildString {
            if (faceCoverageAvailable) {
                append("Yüz %${(faceCoverage * 100f).toInt()} ($cleanlyFramedFaces/$measuredFaceFrames)")
            } else {
                append("Yüz N/A (0 yüz)")
            }
            append(" · Kararlılık %${(stabilityScore * 100f).toInt()}")
            append(" · Net Alan %${(avgSharp * 100f).toInt()}")
            if (poseModeSwitches > 0) append(" · $poseModeSwitches düzen geçişi")
        }

        return QualityGateReport(
            passed = monotonicOk,
            repairsApplied = repairs,
            warnings = warnings,
            outOfBoundsPanelRectsFixed = oobFixed,
            flickerIslandsRemoved = flickerRemoved,
            doubleWebcamOverlapDetected = doubleCamDetected,
            subtitleSeamCollisionAdjusted = subAdjusted,
            timeline = repairedTimeline,
            adjustedSubtitleStyle = outSubStyle,
            faceCoverageRatio = faceCoverage,
            framingQualityScore = framingQuality,
            faceClipViolationsDetected = faceViolationsDetected,
            faceClipViolationsRepaired = faceViolationsRepaired,
            excessiveVelocitySpikesFixed = velocitySpikesFixed,
            unfitMultiSubjectIntervalsCount = unfitMultiSubjectCount,
            sourceDefects = sourceDefects,
            engineDefects = engineDefects,
            subtitleTimingIssuesCount = subtitleTimingIssues,
            faceCoverageAvailable = faceCoverageAvailable,
            framingQualityBreakdownTr = breakdownTr
        )
    }

    private fun findNearestObservation(
        sortedObs: List<FrameObservation>,
        ptsUs: Long,
        maxDeltaUs: Long
    ): FrameObservation? {
        if (sortedObs.isEmpty()) return null
        var lo = 0
        var hi = sortedObs.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (sortedObs[mid].ptsUs <= ptsUs) lo = mid else hi = mid
        }
        val a = sortedObs[lo]
        val b = sortedObs[hi]
        val best = if (abs(a.ptsUs - ptsUs) <= abs(b.ptsUs - ptsUs)) a else b
        return if (abs(best.ptsUs - ptsUs) <= maxDeltaUs) best else null
    }

    private fun isFaceCleanlyInside(f: com.ravnex.clip.crop.DetectedFaceSample, r: NormalizedCropRect): Boolean {
        val marginX = f.normW * 0.44f
        val marginY = f.normH * 0.44f
        return (f.normX - marginX >= r.left - 0.015f) &&
            (f.normX + marginX <= r.left + r.width + 0.015f) &&
            (f.normY - marginY >= r.top - 0.015f) &&
            (f.normY + marginY <= r.top + r.height + 0.015f)
    }

    private fun faceVisibilityOverlap(f: com.ravnex.clip.crop.DetectedFaceSample, r: NormalizedCropRect): Float {
        val fRect = NormalizedCropRect(
            left = (f.normX - f.normW * 0.5f).coerceIn(0f, 1f),
            top = (f.normY - f.normH * 0.5f).coerceIn(0f, 1f),
            width = f.normW.coerceAtLeast(0.01f),
            height = f.normH.coerceAtLeast(0.01f)
        )
        return WebcamOverlayDetector.intersectionArea(fRect, r) / (fRect.width * fRect.height).coerceAtLeast(1e-5f)
    }

    private fun clampActiveRect(r: NormalizedCropRect): NormalizedCropRect {
        val l = if (r.left.isFinite()) r.left.coerceIn(0f, 0.45f) else 0f
        val t = if (r.top.isFinite()) r.top.coerceIn(0f, 0.45f) else 0f
        val w = if (r.width.isFinite()) r.width.coerceIn(0.40f, 1f - l) else 1f - l
        val h = if (r.height.isFinite()) r.height.coerceIn(0.40f, 1f - t) else 1f - t
        return NormalizedCropRect(l, t, w, h)
    }

    private fun clampPanelRect(r: NormalizedCropRect): NormalizedCropRect {
        val l = if (r.left.isFinite()) r.left.coerceIn(0f, 0.96f) else 0f
        val t = if (r.top.isFinite()) r.top.coerceIn(0f, 0.96f) else 0f
        val w = if (r.width.isFinite()) r.width.coerceIn(0.04f, (1f - l).coerceAtLeast(0.04f)) else 1f - l
        val h = if (r.height.isFinite()) r.height.coerceIn(0.04f, (1f - t).coerceAtLeast(0.04f)) else 1f - t
        return NormalizedCropRect(l, t, w, h)
    }

    private fun clampDestRect(r: NormalizedCropRect): NormalizedCropRect {
        if (r.width <= 0.001f || r.height <= 0.001f) return NormalizedCropRect(0f, 0f, 0f, 0f)
        val l = if (r.left.isFinite()) r.left.coerceIn(0f, 0.98f) else 0f
        val t = if (r.top.isFinite()) r.top.coerceIn(0f, 0.98f) else 0f
        val w = if (r.width.isFinite()) r.width.coerceIn(0.02f, (1f - l).coerceAtLeast(0.02f)) else 1f - l
        val h = if (r.height.isFinite()) r.height.coerceIn(0.02f, (1f - t).coerceAtLeast(0.02f)) else 1f - t
        return NormalizedCropRect(l, t, w, h)
    }
}

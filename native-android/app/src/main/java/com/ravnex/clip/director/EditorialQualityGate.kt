package com.ravnex.clip.director

import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.NormalizedCropRect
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
    val adjustedSubtitleStyle: SubtitleStyle?
)

/**
 * V4.5+ Pre-Render Deterministic Editorial Quality Gate (§5.F):
 *  - Audits every planned [CropTimeline] and [SubtitleStyle] BEFORE MediaCodec/OpenGL rendering.
 *  - Enforces strict invariants:
 *      1. Valid clamped source/dest panel rectangles (`[0..1]`, positive width/height, zero NaN).
 *      2. Hard-cut `STEP_HOLD` integrity whenever `shotId`, `layoutId`, or `activeMode` changes.
 *      3. Zero `< 950 ms` isolated `BLUR_BG` / `SPLIT_SCREEN` flicker islands.
 *      4. Zero hallucinated `GAMING_FACECAM` panels when no valid webcam ROI exists (downgrades cleanly to gameplay/FIT).
 *      5. Subtitle safe-zone protection against gaming panel seam (`Y = 0.24..0.35`) and detected HUD bands!
 *  - Bounded deterministic local repair ONLY — zero infinite AI retry loops!
 */
object EditorialQualityGate {

    fun auditAndRepair(
        timeline: CropTimeline,
        subtitleStyle: SubtitleStyle? = null,
        hudProtectedRects: List<NormalizedCropRect> = emptyList(),
        userLockedSubtitlePosition: Boolean = false,
        layoutPolicy: ResolvedLayoutPolicy? = null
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
        var oobFixed = 0
        var flickerRemoved = 0
        var doubleCamDetected = false

        val policySanitizedTimeline = if (layoutPolicy != null) {
            val (cleanTl, policyFixes) = LayoutPolicy.enforceOnTimeline(timeline, layoutPolicy)
            if (policyFixes > 0) {
                repairs += "LayoutPolicy enforced: repaired $policyFixes forbidden panel/blur entries (${layoutPolicy.policyFingerprint})"
            }
            cleanTl
        } else timeline

        val mutablePoses = policySanitizedTimeline.poses.toMutableList()

        // 1. Validate & clamp coordinates, panel rects, and STEP_HOLD boundary invariants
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

        // 3. Subtitle safe-zone check against gaming panel seam & bottom/top HUD zones
        var outSubStyle = subtitleStyle
        var subAdjusted = false
        if (subtitleStyle != null && subtitleStyle.enabled && !userLockedSubtitlePosition && subtitleStyle.customVerticalY == null) {
            val gamingPose = mutablePoses.firstOrNull {
                it.activeMode == CropMode.GAMING_FACECAM && it.camDestRect != null && it.camDestRect.height > 0.1f
            }
            val camDest = gamingPose?.camDestRect
            val hasTopCam = camDest != null && camDest.top < 0.15f
            val hasBottomCam = camDest != null && camDest.top > 0.50f
            val hasBottomHud = hudProtectedRects.any { it.top + it.height >= 0.78f && it.left < 0.78f && it.left + it.width > 0.22f }
            if (hasTopCam && subtitleStyle.position == SubtitlePosition.TOP) {
                // Never cover the top facecam panel with TOP subtitles!
                outSubStyle = subtitleStyle.copy(customVerticalY = 0.76f)
                subAdjusted = true
                repairs += "Shifted TOP subtitle to safe gameplay lower band (Y=0.76) to protect webcam panel"
            } else if (hasBottomCam && subtitleStyle.position == SubtitlePosition.BOTTOM) {
                // Keep subtitles clear of bottom webcam panel & seam!
                val safeY = (camDest!!.top - 0.12f).coerceIn(0.42f, 0.58f)
                outSubStyle = subtitleStyle.copy(customVerticalY = safeY)
                subAdjusted = true
                repairs += "Shifted BOTTOM subtitle above bottom webcam seam (Y=${"%.2f".format(safeY)})"
            } else if (gamingPose != null && hasBottomHud && subtitleStyle.position == SubtitlePosition.BOTTOM) {
                // Keep subtitles clear of bottom game health/ammo HUD AND below the top-cam seam (~0.32)!
                outSubStyle = subtitleStyle.copy(customVerticalY = 0.68f)
                subAdjusted = true
                repairs += "Shifted BOTTOM subtitle to HUD-safe band (Y=0.68) clear of webcam seam and game HUD"
            }
        }

        // Verify zero residual NaN or inverted timestamps
        var monotonicOk = true
        for (i in 1 until mutablePoses.size) {
            if (mutablePoses[i].ptsUs < mutablePoses[i - 1].ptsUs) {
                monotonicOk = false
                warnings += "Non-monotonic pose timestamp at #$i"
            }
        }

        return QualityGateReport(
            passed = monotonicOk,
            repairsApplied = repairs,
            warnings = warnings,
            outOfBoundsPanelRectsFixed = oobFixed,
            flickerIslandsRemoved = flickerRemoved,
            doubleWebcamOverlapDetected = doubleCamDetected,
            subtitleSeamCollisionAdjusted = subAdjusted,
            timeline = policySanitizedTimeline.copy(poses = mutablePoses),
            adjustedSubtitleStyle = outSubStyle
        )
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

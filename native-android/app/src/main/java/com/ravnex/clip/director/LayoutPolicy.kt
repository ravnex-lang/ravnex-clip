package com.ravnex.clip.director

import com.ravnex.clip.crop.CropPlanResult
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.GamingWebcamPreference
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference

/**
 * Resolved immutable layout policy snapshot for a single clip job or render pass.
 * Enforces the P0 V4.5.2 invariant:
 *   - `SplitPreference.DISABLED` strictly forbids EVERY app-created multi-panel composition
 *     (`SPLIT_SCREEN`, `GAMING_FACECAM`, top/bottom, left/right, PIP) across AUTO, manual,
 *     legacy fallback, resume, preview, and GPU renderer!
 *   - `GamingWebcamPreference.OFF` (or `GamingPanelStyle.GAME_ONLY`) forbids `GAMING_FACECAM`
 *     independently while keeping general split configurable when `allowMultiPanel == true`.
 *   - `BlurPolicy.DISABLED` strictly forbids `BLUR_BG` across every fallback path.
 *   - Source-embedded split frames are NOT modified by this policy — single-frame `FIT` / `FACE_TRACK`
 *     keeps the source intact without fabricating any new app-created panels.
 */
data class ResolvedLayoutPolicy(
    val allowMultiPanel: Boolean,
    val allowSplitScreen: Boolean,
    val allowGamingWebcamPanel: Boolean,
    val allowBlurBackground: Boolean,
    val splitPreference: SplitPreference,
    val gamingWebcamPreference: GamingWebcamPreference,
    val gamingPanelStyle: GamingPanelStyle,
    val blurPolicy: BlurPolicy,
    val policyFingerprint: String,
    val policySchemaVersion: Int = LayoutPolicy.LAYOUT_POLICY_SCHEMA_VERSION
)

/** Audit output proving whether a finished crop plan strictly honors a [ResolvedLayoutPolicy]. */
data class PolicyAuditResult(
    val isCompliant: Boolean,
    val forbiddenKeyframeCount: Int,
    val forbiddenSegmentCount: Int,
    val stalePanelGeometryCount: Int,
    val violations: List<String>
)

/**
 * Single centralized layout policy contract shared by:
 *   StudioScreen -> ClipPipelineController (new job / resume / re-export) ->
 *   SmartCropEngine -> LayoutDirector -> EditorialQualityGate -> CropTrackMath (legacy) -> ClipRenderEngine.
 */
object LayoutPolicy {

    const val LAYOUT_POLICY_SCHEMA_VERSION = 2

    fun isMultiPanelMode(mode: CropMode): Boolean =
        mode == CropMode.SPLIT_SCREEN || mode == CropMode.GAMING_FACECAM

    fun resolve(settings: SmartCropSettings): ResolvedLayoutPolicy {
        val allowMulti = settings.splitPreference != SplitPreference.DISABLED
        val allowSplit = allowMulti
        val allowGaming = allowMulti &&
            settings.gamingWebcamPreference != GamingWebcamPreference.OFF &&
            settings.gamingPanelStyle != GamingPanelStyle.GAME_ONLY
        val allowBlur = settings.blurPolicy != BlurPolicy.DISABLED
        val fp = "lp${LAYOUT_POLICY_SCHEMA_VERSION}_sp=${settings.splitPreference.id}" +
            "_gw=${settings.gamingWebcamPreference.id}" +
            "_gs=${settings.gamingPanelStyle.id}" +
            "_bl=${settings.blurPolicy.id}"
        return ResolvedLayoutPolicy(
            allowMultiPanel = allowMulti,
            allowSplitScreen = allowSplit,
            allowGamingWebcamPanel = allowGaming,
            allowBlurBackground = allowBlur,
            splitPreference = settings.splitPreference,
            gamingWebcamPreference = settings.gamingWebcamPreference,
            gamingPanelStyle = settings.gamingPanelStyle,
            blurPolicy = settings.blurPolicy,
            policyFingerprint = fp
        )
    }

    fun fromFlags(
        allowMultiPanel: Boolean,
        allowGamingWebcamPanel: Boolean = allowMultiPanel,
        allowBlurBackground: Boolean = true
    ): ResolvedLayoutPolicy {
        val effGaming = allowMultiPanel && allowGamingWebcamPanel
        return ResolvedLayoutPolicy(
            allowMultiPanel = allowMultiPanel,
            allowSplitScreen = allowMultiPanel,
            allowGamingWebcamPanel = effGaming,
            allowBlurBackground = allowBlurBackground,
            splitPreference = if (allowMultiPanel) SplitPreference.AUTO else SplitPreference.DISABLED,
            gamingWebcamPreference = if (effGaming) GamingWebcamPreference.AUTO else GamingWebcamPreference.OFF,
            gamingPanelStyle = if (effGaming) GamingPanelStyle.AUTO_TOP_CAM else GamingPanelStyle.GAME_ONLY,
            blurPolicy = if (allowBlurBackground) BlurPolicy.AUTO else BlurPolicy.DISABLED,
            policyFingerprint = "lp${LAYOUT_POLICY_SCHEMA_VERSION}_flags=${allowMultiPanel}_${effGaming}_$allowBlurBackground"
        )
    }

    fun isModeForbidden(mode: CropMode, policy: ResolvedLayoutPolicy): Boolean = when (mode) {
        CropMode.SPLIT_SCREEN -> !policy.allowSplitScreen
        CropMode.GAMING_FACECAM -> !policy.allowGamingWebcamPanel
        CropMode.BLUR_BG -> !policy.allowBlurBackground
        else -> false
    }

    /**
     * Resolves any conflict between explicit manual [requestedMode] and user's [SmartCropSettings].
     * Rule (§3.B): OFF ALWAYS WINS over manual multi-panel or blur selection, with an explicit user-facing notice!
     */
    fun sanitizeRequestedMode(
        requestedMode: CropMode,
        settings: SmartCropSettings
    ): Pair<CropMode, String?> {
        val policy = resolve(settings)
        return when {
            requestedMode == CropMode.SPLIT_SCREEN && !policy.allowSplitScreen ->
                CropMode.SMART_AUTO to
                    "Bölünmüş ekran 'Kapalı' seçili olduğu için manuel Bölünmüş Ekran devre dışı bırakıldı; güvenli tek kare kadraj uygulanıyor."
            requestedMode == CropMode.GAMING_FACECAM && !policy.allowGamingWebcamPanel ->
                CropMode.SMART_AUTO to if (!policy.allowMultiPanel) {
                    "Genel Bölünmüş Ekran 'Kapalı' olduğu için Oyun + Yüz Kamerası çoklu paneli devre dışı bırakıldı; güvenli tek kare kadraj uygulanıyor."
                } else {
                    "Oyun Yüz Kamerası Paneli 'Kapalı' seçili olduğu için tek kare oyun/konu kadrajı uygulanıyor."
                }
            requestedMode == CropMode.BLUR_BG && !policy.allowBlurBackground ->
                CropMode.FIT to
                    "Blur politikası 'Kapalı' olduğu için Bulanık Arka Plan yerine kırpmasız Tam Görüntü (FIT) uygulanıyor."
            else -> requestedMode to null
        }
    }

    /** Returns an immediate UI-level conflict warning when settings contradict the selected CropMode. */
    fun describeConflictWarningTr(requestedMode: CropMode, settings: SmartCropSettings): String? {
        val (_, notice) = sanitizeRequestedMode(requestedMode, settings)
        if (notice != null) return notice
        if (settings.splitPreference == SplitPreference.DISABLED &&
            settings.gamingWebcamPreference == GamingWebcamPreference.ON
        ) {
            return "Genel Bölünmüş Ekran 'Kapalı' olduğu için Oyun + Yüz Kamerası 'Açık' tercihi etkisizdir; yeni çoklu panel oluşturulmaz."
        }
        return null
    }

    /**
     * Merges a restored checkpoint's [ExportConfig] with the user's current [ExportConfig] on resume (§3.E).
     * If the user tightened layout restrictions (e.g. turned Split OFF, Gaming Panel OFF, or Blur OFF)
     * before resuming, the stricter policy applies to all remaining un-rendered clips with a clear notice!
     */
    fun mergePolicyForResume(
        checkpointCfg: ExportConfig,
        currentCfg: ExportConfig
    ): Pair<ExportConfig, String?> {
        val cpCs = checkpointCfg.cropSettings
        val curCs = currentCfg.cropSettings
        val notes = mutableListOf<String>()

        val mergedSplit = if (curCs.splitPreference == SplitPreference.DISABLED && cpCs.splitPreference != SplitPreference.DISABLED) {
            notes += "Bölünmüş ekran: Kapalı"
            SplitPreference.DISABLED
        } else cpCs.splitPreference

        val mergedGaming = if (curCs.gamingWebcamPreference == GamingWebcamPreference.OFF && cpCs.gamingWebcamPreference != GamingWebcamPreference.OFF) {
            notes += "Oyun kamera paneli: Kapalı"
            GamingWebcamPreference.OFF
        } else cpCs.gamingWebcamPreference

        val mergedBlur = if (curCs.blurPolicy == BlurPolicy.DISABLED && cpCs.blurPolicy != BlurPolicy.DISABLED) {
            notes += "Blur: Kapalı"
            BlurPolicy.DISABLED
        } else cpCs.blurPolicy

        if (notes.isEmpty()) return checkpointCfg to null
        val mergedCs = cpCs.copy(
            splitPreference = mergedSplit,
            gamingWebcamPreference = mergedGaming,
            blurPolicy = mergedBlur
        )
        val (sanitizedMode, _) = sanitizeRequestedMode(checkpointCfg.cropMode, mergedCs)
        val mergedCfg = checkpointCfg.copy(cropMode = sanitizedMode, cropSettings = mergedCs)
        val notice = "Güncel kadraj politikanız (${notes.joinToString(", ")}) kalan işlenmemiş kliplere uygulandı."
        return mergedCfg to notice
    }

    /**
     * Sanitizes a single [CropPose] so forbidden modes AND stale multi-panel geometry can NEVER survive.
     * Preserves primary subject framing (or gameplay focus center) cleanly inside the same shot!
     */
    fun sanitizePose(pose: CropPose, policy: ResolvedLayoutPolicy): Pair<CropPose, Boolean> {
        val modeForbidden = isModeForbidden(pose.activeMode, policy)
        val hasStalePanelGeom = (!policy.allowMultiPanel || !isMultiPanelMode(pose.activeMode)) && (
            pose.camSourceRect != null ||
                pose.camDestRect != null ||
                pose.gameSourceRect != null ||
                pose.gameDestRect != null ||
                pose.camMaskShape != OverlayMaskShape.NONE ||
                pose.splitStackedVertical != null
            )

        if (!modeForbidden && !hasStalePanelGeom) return pose to false

        if (pose.activeMode == CropMode.BLUR_BG && !policy.allowBlurBackground) {
            val repaired = pose.copy(
                activeMode = CropMode.FIT,
                centerX = 0.5f,
                centerY = 0.5f,
                zoom = 1.0f,
                splitStackedVertical = null,
                fgLeft = 0f,
                fgTop = 0f,
                fgWidth = 1f,
                fgHeight = 1f,
                camSourceRect = null,
                camDestRect = null,
                camMaskShape = OverlayMaskShape.NONE,
                gameSourceRect = null,
                gameDestRect = null,
                decisionReason = "LayoutPolicy: BLUR_BG -> FIT (blur kapalı)"
            )
            return repaired to true
        }

        if (modeForbidden && isMultiPanelMode(pose.activeMode)) {
            val safeMode = resolveSafeSingleFrameMode(
                originalMode = pose.activeMode,
                hasPrimaryFace = pose.primaryFaceW > 0.005f || pose.primaryFaceH > 0.005f
            )
            // For GAMING_FACECAM downgraded to single frame, prefer verified gameplay center over webcam corner!
            val gameBox = pose.gameSourceRect
            val targetX = if (pose.activeMode == CropMode.GAMING_FACECAM && gameBox != null) {
                (gameBox.left + gameBox.width * 0.5f).coerceIn(0f, 1f)
            } else {
                if (pose.centerX.isFinite()) pose.centerX.coerceIn(0f, 1f) else 0.5f
            }
            val targetY = if (pose.activeMode == CropMode.GAMING_FACECAM && gameBox != null) {
                (gameBox.top + gameBox.height * 0.5f).coerceIn(0f, 1f)
            } else {
                if (pose.centerY.isFinite()) pose.centerY.coerceIn(0f, 1f) else 0.45f
            }
            val safeZoom = if (safeMode == CropMode.FACE_TRACK) pose.zoom.coerceIn(1.0f, 1.35f) else 1.0f
            val repaired = pose.copy(
                activeMode = safeMode,
                centerX = targetX,
                centerY = targetY,
                zoom = safeZoom,
                secondaryX = 0.5f,
                secondaryY = 0.5f,
                secondaryZoom = 1.0f,
                secondaryFaceW = 0f,
                secondaryFaceH = 0f,
                splitStackedVertical = null,
                camSourceRect = null,
                camDestRect = null,
                camMaskShape = OverlayMaskShape.NONE,
                gameSourceRect = null,
                gameDestRect = null,
                sharpAreaRatio = 1.0f,
                decisionReason = "LayoutPolicy: ${pose.activeMode.name} engellendi -> ${safeMode.name}"
            )
            return repaired to true
        }

        // Allowed single-frame mode that carried stale panel metadata: strip stale panel rects cleanly!
        val stripped = pose.copy(
            splitStackedVertical = null,
            camSourceRect = null,
            camDestRect = null,
            camMaskShape = OverlayMaskShape.NONE,
            gameSourceRect = null,
            gameDestRect = null
        )
        return stripped to true
    }

    /**
     * Sanitizes a single [CropKeyframe] (used by track validation, legacy planner, AND GPU renderer last-line guard!).
     * Never simply renames the enum while leaving old panel coordinates attached.
     */
    fun sanitizeKeyframe(
        kf: CropKeyframe,
        fallbackCropMode: CropMode,
        policy: ResolvedLayoutPolicy
    ): Pair<CropKeyframe, Boolean> {
        val effectiveMode = kf.activeMode ?: fallbackCropMode
        val modeForbidden = isModeForbidden(effectiveMode, policy)
        val hasStalePanelGeom = (!policy.allowMultiPanel || !isMultiPanelMode(effectiveMode)) && (
            kf.camSourceRect != null ||
                kf.camDestRect != null ||
                kf.gameSourceRect != null ||
                kf.gameDestRect != null ||
                kf.camMaskShape != OverlayMaskShape.NONE ||
                kf.splitStackedVertical != null
            )

        if (!modeForbidden && !hasStalePanelGeom) return kf to false

        if (effectiveMode == CropMode.BLUR_BG && !policy.allowBlurBackground) {
            return kf.copy(
                activeMode = CropMode.FIT,
                centerX = 0.5f,
                centerY = 0.5f,
                zoom = 1.0f,
                splitStackedVertical = null,
                fgLeft = 0f,
                fgTop = 0f,
                fgWidth = 1f,
                fgHeight = 1f,
                camSourceRect = null,
                camDestRect = null,
                camMaskShape = OverlayMaskShape.NONE,
                gameSourceRect = null,
                gameDestRect = null,
                decisionReason = "LayoutPolicy: BLUR_BG -> FIT (blur kapalı)"
            ) to true
        }

        if (modeForbidden && isMultiPanelMode(effectiveMode)) {
            val safeMode = resolveSafeSingleFrameMode(
                originalMode = effectiveMode,
                hasPrimaryFace = kf.primaryFaceW > 0.005f || kf.primaryFaceH > 0.005f
            )
            val gameBox = kf.gameSourceRect
            val targetX = if (effectiveMode == CropMode.GAMING_FACECAM && gameBox != null) {
                (gameBox.left + gameBox.width * 0.5f).coerceIn(0f, 1f)
            } else {
                if (kf.centerX.isFinite()) kf.centerX.coerceIn(0f, 1f) else 0.5f
            }
            val targetY = if (effectiveMode == CropMode.GAMING_FACECAM && gameBox != null) {
                (gameBox.top + gameBox.height * 0.5f).coerceIn(0f, 1f)
            } else {
                if (kf.centerY.isFinite()) kf.centerY.coerceIn(0f, 1f) else 0.45f
            }
            val safeZoom = if (safeMode == CropMode.FACE_TRACK) kf.zoom.coerceIn(1.0f, 1.35f) else 1.0f
            return kf.copy(
                activeMode = safeMode,
                centerX = targetX,
                centerY = targetY,
                zoom = safeZoom,
                secondaryX = 0.5f,
                secondaryY = 0.5f,
                secondaryZoom = 1.0f,
                secondaryFaceW = 0f,
                secondaryFaceH = 0f,
                splitStackedVertical = null,
                camSourceRect = null,
                camDestRect = null,
                camMaskShape = OverlayMaskShape.NONE,
                gameSourceRect = null,
                gameDestRect = null,
                sharpAreaRatio = 1.0f,
                decisionReason = "LayoutPolicy: ${effectiveMode.name} engellendi -> ${safeMode.name}"
            ) to true
        }

        return kf.copy(
            splitStackedVertical = null,
            camSourceRect = null,
            camDestRect = null,
            camMaskShape = OverlayMaskShape.NONE,
            gameSourceRect = null,
            gameDestRect = null
        ) to true
    }

    /** Enforces [policy] across every segment and pose in [timeline], guaranteeing STEP_HOLD on mode changes. */
    fun enforceOnTimeline(
        timeline: CropTimeline,
        policy: ResolvedLayoutPolicy
    ): Pair<CropTimeline, Int> {
        var repaired = 0
        val cleanSegments = timeline.layoutSegments.map { seg ->
            if (isModeForbidden(seg.layout, policy)) {
                repaired++
                val safeMode = when {
                    seg.layout == CropMode.BLUR_BG && !policy.allowBlurBackground -> CropMode.FIT
                    seg.layout == CropMode.GAMING_FACECAM -> CropMode.OBJECT_TRACK
                    else -> CropMode.FACE_TRACK
                }
                seg.copy(
                    layout = safeMode,
                    splitStackedVertical = null,
                    secondaryTrackId = null,
                    blurForegroundBox = null,
                    sharpAreaRatio = if (safeMode == CropMode.FIT) seg.sharpAreaRatio else 1f,
                    fallbackApplied = true,
                    reason = "LayoutPolicy: ${seg.layout.name} -> ${safeMode.name}"
                )
            } else if (!policy.allowMultiPanel && (seg.splitStackedVertical != null || seg.secondaryTrackId != null)) {
                repaired++
                seg.copy(splitStackedVertical = null, secondaryTrackId = null)
            } else seg
        }

        val cleanPoses = ArrayList<CropPose>(timeline.poses.size)
        for (rawPose in timeline.poses) {
            val (sanitized, changed) = sanitizePose(rawPose, policy)
            if (changed) repaired++
            val prev = cleanPoses.lastOrNull()
            val finalPose = if (prev != null &&
                (sanitized.shotId != prev.shotId || sanitized.layoutId != prev.layoutId || sanitized.activeMode != prev.activeMode) &&
                sanitized.interpolation != InterpolationMode.STEP_HOLD &&
                sanitized.interpolation != InterpolationMode.MANUAL
            ) {
                sanitized.copy(interpolation = InterpolationMode.STEP_HOLD)
            } else sanitized
            cleanPoses += finalPose
        }

        return timeline.copy(layoutSegments = cleanSegments, poses = cleanPoses) to repaired
    }

    /**
     * Master post-condition enforcement on any [CropPlanResult] before it leaves SmartCropEngine/LayoutDirector.
     * Guarantees ZERO forbidden keyframes, segments, scene logs, or stale panel rectangles.
     */
    fun enforceOnPlan(
        plan: CropPlanResult,
        policy: ResolvedLayoutPolicy
    ): Pair<CropPlanResult, Int> {
        var totalRepairs = 0

        val cleanTimeline = plan.timeline?.let { tl ->
            val (ct, r) = enforceOnTimeline(tl, policy)
            totalRepairs += r
            ct
        }

        val cleanTrack = if (cleanTimeline != null) {
            cleanTimeline.toCropKeyframes()
        } else {
            plan.track.map { kf ->
                val (skf, changed) = sanitizeKeyframe(kf, plan.resolvedMode, policy)
                if (changed) totalRepairs++
                skf
            }
        }

        val cleanSceneLogs = plan.sceneLogs.map { log ->
            if (isModeForbidden(log.mode, policy)) {
                val safeMode = when {
                    log.mode == CropMode.BLUR_BG && !policy.allowBlurBackground -> CropMode.FIT
                    log.mode == CropMode.GAMING_FACECAM -> CropMode.OBJECT_TRACK
                    else -> CropMode.FACE_TRACK
                }
                log.copy(
                    mode = safeMode,
                    splitStackedVertical = null,
                    blurForegroundBox = null,
                    fallbackApplied = true,
                    reason = "LayoutPolicy: ${log.mode.name} -> ${safeMode.name}"
                )
            } else log
        }

        val cleanResolvedMode = if (isModeForbidden(plan.resolvedMode, policy)) {
            totalRepairs++
            cleanTrack.firstOrNull()?.activeMode ?: when {
                plan.resolvedMode == CropMode.BLUR_BG && !policy.allowBlurBackground -> CropMode.FIT
                plan.resolvedMode == CropMode.GAMING_FACECAM -> CropMode.OBJECT_TRACK
                else -> CropMode.FACE_TRACK
            }
        } else plan.resolvedMode

        val splitRatio = if (cleanTrack.isEmpty()) 0f else {
            cleanTrack.count { (it.activeMode ?: cleanResolvedMode) == CropMode.SPLIT_SCREEN }.toFloat() / cleanTrack.size
        }
        val blurRatio = if (cleanTrack.isEmpty()) 0f else {
            cleanTrack.count { (it.activeMode ?: cleanResolvedMode) == CropMode.BLUR_BG }.toFloat() / cleanTrack.size
        }
        val existingWarn = plan.metrics.fallbackWarningTr
        val policyWarn = if (totalRepairs > 0) {
            "Kadraj politikası koruma katmanı $totalRepairs yasaklı panel/blur karesini tek kareye dönüştürdü."
        } else null
        val mergedWarn = listOfNotNull(existingWarn, policyWarn).distinct().joinToString(" ").ifBlank { null }

        val cleanMetrics = plan.metrics.copy(
            splitFrameRatio = splitRatio,
            blurFrameRatio = blurRatio,
            webcamDetected = if (!policy.allowGamingWebcamPanel) false else plan.metrics.webcamDetected,
            qualityGateRepairs = plan.metrics.qualityGateRepairs + totalRepairs,
            fallbackWarningTr = mergedWarn
        )

        return plan.copy(
            resolvedMode = cleanResolvedMode,
            track = cleanTrack,
            metrics = cleanMetrics,
            sceneLogs = cleanSceneLogs,
            timeline = cleanTimeline
        ) to totalRepairs
    }

    /** Deterministic compliance verifier for diagnostics and automated P0 regression tests. */
    fun auditPlanCompliance(plan: CropPlanResult, policy: ResolvedLayoutPolicy): PolicyAuditResult {
        val violations = mutableListOf<String>()
        var forbiddenKf = 0
        var forbiddenSeg = 0
        var staleGeom = 0

        if (isModeForbidden(plan.resolvedMode, policy)) {
            violations += "resolvedMode=${plan.resolvedMode} forbidden by ${policy.policyFingerprint}"
        }
        plan.track.forEachIndexed { idx, kf ->
            val eff = kf.activeMode ?: plan.resolvedMode
            if (isModeForbidden(eff, policy)) {
                forbiddenKf++
                violations += "track[$idx] mode=$eff forbidden"
            }
            if (!policy.allowMultiPanel && (
                kf.camSourceRect != null || kf.camDestRect != null ||
                    kf.gameSourceRect != null || kf.gameDestRect != null ||
                    kf.splitStackedVertical != null
                )
            ) {
                staleGeom++
                violations += "track[$idx] has stale multi-panel geometry"
            }
        }
        plan.timeline?.layoutSegments?.forEachIndexed { idx, seg ->
            if (isModeForbidden(seg.layout, policy)) {
                forbiddenSeg++
                violations += "segment[$idx] layout=${seg.layout} forbidden"
            }
        }
        plan.timeline?.poses?.forEachIndexed { idx, pose ->
            if (isModeForbidden(pose.activeMode, policy)) {
                forbiddenKf++
                violations += "pose[$idx] activeMode=${pose.activeMode} forbidden"
            }
            if (!policy.allowMultiPanel && (
                pose.camSourceRect != null || pose.camDestRect != null ||
                    pose.gameSourceRect != null || pose.gameDestRect != null ||
                    pose.splitStackedVertical != null
                )
            ) {
                staleGeom++
                violations += "pose[$idx] has stale multi-panel geometry"
            }
        }
        return PolicyAuditResult(
            isCompliant = violations.isEmpty(),
            forbiddenKeyframeCount = forbiddenKf,
            forbiddenSegmentCount = forbiddenSeg,
            stalePanelGeometryCount = staleGeom,
            violations = violations
        )
    }

    private fun resolveSafeSingleFrameMode(originalMode: CropMode, hasPrimaryFace: Boolean): CropMode = when {
        originalMode == CropMode.GAMING_FACECAM && !hasPrimaryFace -> CropMode.OBJECT_TRACK
        hasPrimaryFace -> CropMode.FACE_TRACK
        originalMode == CropMode.SPLIT_SCREEN -> CropMode.FACE_TRACK
        else -> CropMode.OBJECT_TRACK
    }
}

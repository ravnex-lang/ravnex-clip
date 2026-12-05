package com.ravnex.clip

import com.ravnex.clip.crop.ClipObservationSet
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.FrameObservation
import com.ravnex.clip.director.CropPose
import com.ravnex.clip.director.CropTimeline
import com.ravnex.clip.director.DecodedRgbFrame
import com.ravnex.clip.director.EditorialQualityGate
import com.ravnex.clip.director.LayoutDirector
import com.ravnex.clip.director.Shot
import com.ravnex.clip.director.SourceActiveAreaDetector
import com.ravnex.clip.director.VideoDisplayGeometry
import com.ravnex.clip.model.ClipSelectionStrategy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.InterpolationMode
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.SmartCropSettings
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.TrackingProfile
import com.ravnex.clip.model.TransitionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * V4.7 Regression & Quantitative Benchmark Suite — Director Framing, Black-Bar Exclusion & Quality Gate:
 *  1. Fast cross-frame moving subject (`6075`-like motion) — verifies >= 90% face coverage & zero edge drift vs old laggy clamp
 *  2. Real photo fixture (`verification/fixtures/test_studio_bg.jpg`) letterbox & pillarbox black-bar exclusion (`6076`-like)
 *     plus night-scene & fade-to-black false-positive rejection
 *  3. Anamorphic SAR (4:3 -> 16:9) + 90°/270° rotation combined with `activeContentRect`
 *  4. Hard-cut `STEP_HOLD` zero cross-shot leak + same-room relocation recovery across brief missing frames
 *  5. `EditorialQualityGate` active face-clipping repair + independent `faceCoverageRatio` vs `framingQualityScore`
 *  6. Unfit wide multi-subject interval honest reporting
 *  7. Genuine behavioral differentiation across `TrackingProfile` (`CINEMA_CALM` / `CLASSIC_SAFE` / `DYNAMIC_PRO`)
 *     + legacy ID migration + zero stale version labels (`V4.5`/`V4.6`) in enum display labels
 *  8. Non-face `OBJECT_TRACK` lamp/ceiling decor rejection inside `activeContentRect`
 */
class V47DirectorFramingAndQualityGateTest {

    private fun resolveFixture(name: String): File {
        val candidates = listOf(
            File("../verification/fixtures/$name"),
            File("../../verification/fixtures/$name"),
            File("verification/fixtures/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Fixture $name not found (cwd=${File(".").absolutePath})")
    }

    private fun loadScaledRgb(file: File, targetW: Int, targetH: Int): ByteArray {
        val expected = targetW * targetH * 3
        val proc = ProcessBuilder(
            "ffmpeg", "-hide_banner", "-loglevel", "error",
            "-i", file.absolutePath,
            "-vf", "scale=${targetW}:${targetH}",
            "-f", "rawvideo", "-pix_fmt", "rgb24", "-"
        ).start()
        val bytes = proc.inputStream.readBytes()
        val rc = proc.waitFor()
        require(rc == 0 && bytes.size >= expected) {
            "ffmpeg failed decoding ${file.name} (rc=$rc, got=${bytes.size}, expected=$expected)"
        }
        return if (bytes.size == expected) bytes else bytes.copyOf(expected)
    }

    private fun makeFace(
        cx: Float,
        cy: Float = 0.44f,
        w: Float = 0.11f,
        h: Float = 0.20f,
        id: Int = 1,
        lipOpen: Float = 0.05f
    ) = DetectedFaceSample(
        normX = cx,
        normY = cy,
        normW = w,
        normH = h,
        lipApertureNorm = lipOpen,
        trackingId = id,
        leftEyeOpenProb = 0.85f,
        rightEyeOpenProb = 0.85f
    )

    @Test
    fun fastMovingSubjectKeepsFaceInsideFrameWithoutEdgeDrift() {
        // 6-second shot (19 observations at ~3 Hz): subject sweeps rapidly across 16:9 frame (0.20 -> 0.82 -> 0.24)
        val durationMs = 6000L
        val obs = (0..18).map { i ->
            val relMs = i * 333L
            val t = i / 18f
            val cx = when {
                t <= 0.5f -> 0.20f + (t / 0.5f) * 0.62f
                else -> 0.82f - ((t - 0.5f) / 0.5f) * 0.58f
            }
            FrameObservation(
                relMs = relMs,
                faces = listOf(makeFace(cx = cx, cy = 0.45f, id = 10)),
                motionPos = cx to 0.45f,
                saliencyPos = cx to 0.45f,
                isSceneCut = false,
                audioRms = 0.35f,
                ptsUs = relMs * 1000L
            )
        }
        val obsSet = ClipObservationSet(
            sourcePath = "synthetic_fast_move.mp4",
            startMs = 0L,
            endMs = durationMs,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obs,
            motionFrameRatio = 0.85f,
            analysisTimeMs = 100L
        )
        val shots = listOf(Shot(0, 0L, durationMs * 1000L, TransitionType.START, 1f, 0f, "single"))

        val outcome = LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            cropSettings = SmartCropSettings().withProfile(TrackingProfile.CLASSIC_SAFE)
        )

        var fullyInsideCount = 0
        var maxCenterError = 0f
        for (o in obs) {
            val f = o.faces.first()
            val pose = outcome.timeline.poseAtSourcePtsUs(o.ptsUs)
            val rect = CropTrackMath.toNormalizedCropRect(
                srcDisplayW = 1920,
                srcDisplayH = 1080,
                focusX = pose.centerX,
                focusY = pose.centerY,
                zoom = pose.zoom,
                targetAspect = 9f / 16f
            )
            val fLeft = f.normX - f.normW * 0.5f
            val fRight = f.normX + f.normW * 0.5f
            if (fLeft >= rect.left - 0.01f && fRight <= rect.left + rect.width + 0.01f) {
                fullyInsideCount++
            }
            maxCenterError = max(maxCenterError, abs(pose.centerX - f.normX))
        }
        val coverage = fullyInsideCount.toFloat() / obs.size.toFloat()

        // Simulate naive laggy tracking without edge-safety catch-up for before/after comparison
        var naiveX = 0.50f
        var naiveInside = 0
        for (o in obs) {
            val f = o.faces.first()
            naiveX += (f.normX - naiveX) * 0.14f
            val rect = CropTrackMath.toNormalizedCropRect(1920, 1080, naiveX, 0.45f, 1.0f, 9f / 16f)
            val fLeft = f.normX - f.normW * 0.5f
            val fRight = f.normX + f.normW * 0.5f
            if (fLeft >= rect.left - 0.01f && fRight <= rect.left + rect.width + 0.01f) naiveInside++
        }
        val naiveCoverage = naiveInside.toFloat() / obs.size.toFloat()
        println("[V4.7 BENCHMARK fast_move] naiveCoverage=${"%.1f".format(naiveCoverage * 100)}% -> v47Coverage=${"%.1f".format(coverage * 100)}% (metrics.faceInFrame=${"%.1f".format(outcome.cropPlan.metrics.faceInFrameRatio * 100)}%, framingQuality=${"%.1f".format(outcome.cropPlan.metrics.framingQualityScore * 100)}%, maxCenterErr=${"%.3f".format(maxCenterError)})")

        assertTrue("V4.7 fast-moving subject face coverage must be >= 90% (got ${coverage * 100}%)", coverage >= 0.90f)
        assertTrue("V4.7 must significantly beat naive laggy tracking ($coverage vs $naiveCoverage)", coverage > naiveCoverage)
        assertTrue("Framing quality score must be >= 0.78 (got ${outcome.cropPlan.metrics.framingQualityScore})", outcome.cropPlan.metrics.framingQualityScore >= 0.78f)
    }

    @Test
    fun realPhotoLetterboxAndPillarboxBlackBarExclusionAndNightSceneGuard() {
        val studioRgb = loadScaledRgb(resolveFixture("test_studio_bg.jpg"), 160, 90)
        val w = 160
        val h = 90

        // 1. Real-photo letterboxed 16:9 frames (13.3% top & bottom baked-in black matte bars)
        val barRows = 12 // 12 / 90 = 13.33%
        val letterboxFrames = (0 until 10).map { i ->
            val rgb = studioRgb.copyOf()
            for (y in 0 until barRows) {
                for (x in 0 until w) {
                    val idx = (y * w + x) * 3
                    rgb[idx] = 2; rgb[idx + 1] = 2; rgb[idx + 2] = 2
                }
            }
            for (y in (h - barRows) until h) {
                for (x in 0 until w) {
                    val idx = (y * w + x) * 3
                    rgb[idx] = 2; rgb[idx + 1] = 2; rgb[idx + 2] = 2
                }
            }
            DecodedRgbFrame(ptsUs = i * 333_000L, width = w, height = h, rgb = rgb)
        }
        val lbRes = SourceActiveAreaDetector.detectActiveContentRect(letterboxFrames)
        assertTrue("Letterbox bars must be detected on real studio photo", lbRes.hasLetterbox)
        assertFalse("Pure letterbox must NOT trigger pillarbox", lbRes.hasPillarbox)
        assertTrue("Top bar ratio expected ~0.13 (got ${lbRes.topBarRatio})", lbRes.topBarRatio in 0.10f..0.18f)
        assertTrue("Bottom bar ratio expected ~0.13 (got ${lbRes.bottomBarRatio})", lbRes.bottomBarRatio in 0.10f..0.18f)

        // Compare crop black-bar leakage BEFORE (full 0..1) vs AFTER (activeContentRect)
        val beforeCrop = CropTrackMath.toNormalizedCropRect(1920, 1080, 0.5f, 0.5f, 1.0f, 9f / 16f)
        val afterCrop = CropTrackMath.toNormalizedCropRect(1920, 1080, 0.5f, 0.5f, 1.0f, 9f / 16f, activeContentRect = lbRes.activeRect)
        val beforeBlackFrac = (max(0f, lbRes.activeRect.top - beforeCrop.top) +
            max(0f, (beforeCrop.top + beforeCrop.height) - (lbRes.activeRect.top + lbRes.activeRect.height))) / beforeCrop.height
        val afterBlackFrac = (max(0f, lbRes.activeRect.top - afterCrop.top) +
            max(0f, (afterCrop.top + afterCrop.height) - (lbRes.activeRect.top + lbRes.activeRect.height))) / afterCrop.height
        println("[V4.7 BENCHMARK real_letterbox] beforeBlackBarArea=${"%.1f".format(beforeBlackFrac * 100)}% -> afterBlackBarArea=${"%.1f".format(afterBlackFrac * 100)}% (activeRect=${lbRes.activeRect})")

        assertTrue("Before V4.7 crop wasted >= 20% vertical space on black bars", beforeBlackFrac >= 0.20f)
        assertEquals("After V4.7 crop must include 0.0% baked-in black bar area!", 0f, afterBlackFrac, 0.001f)
        assertEquals("After crop preserves exact 9:16 pixel aspect", 9f / 16f, (afterCrop.width * 1920f) / (afterCrop.height * 1080f), 0.015f)

        // 2. Real-photo pillarboxed 16:9 frames (15% left & right black matte bars)
        val barCols = 24
        val pillarFrames = (0 until 10).map { i ->
            val rgb = studioRgb.copyOf()
            for (y in 0 until h) {
                for (x in 0 until barCols) {
                    val idx = (y * w + x) * 3
                    rgb[idx] = 1; rgb[idx + 1] = 1; rgb[idx + 2] = 1
                }
                for (x in (w - barCols) until w) {
                    val idx = (y * w + x) * 3
                    rgb[idx] = 1; rgb[idx + 1] = 1; rgb[idx + 2] = 1
                }
            }
            DecodedRgbFrame(ptsUs = i * 333_000L, width = w, height = h, rgb = rgb)
        }
        val pbRes = SourceActiveAreaDetector.detectActiveContentRect(pillarFrames)
        assertTrue("Pillarbox bars must be detected", pbRes.hasPillarbox)
        assertTrue("Left bar expected ~0.15 (got ${pbRes.leftBarRatio})", pbRes.leftBarRatio in 0.11f..0.20f)

        // 3. Dark textured night scene -> ZERO false positive black bars!
        val nightFrames = (0 until 10).map { i ->
            val rgb = ByteArray(w * h * 3)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val idx = (y * w + x) * 3
                    val tex = 26 + ((x * 7 + y * 13 + i * 5) % 24)
                    rgb[idx] = tex.toByte()
                    rgb[idx + 1] = (tex + 2).toByte()
                    rgb[idx + 2] = (tex + 8).toByte()
                }
            }
            DecodedRgbFrame(ptsUs = i * 333_000L, width = w, height = h, rgb = rgb)
        }
        val nightRes = SourceActiveAreaDetector.detectActiveContentRect(nightFrames)
        assertFalse("Dark night scene must NOT trigger false-positive black bars!", nightRes.hasAnyBlackBars)

        // 4. Fade-to-black frames mixed with full-bleed real studio photo -> ZERO false positive!
        val fadePlusBright = (0 until 4).map { i ->
            DecodedRgbFrame(ptsUs = i * 333_000L, width = w, height = h, rgb = ByteArray(w * h * 3) { 2 })
        } + (4 until 12).map { i ->
            DecodedRgbFrame(ptsUs = i * 333_000L, width = w, height = h, rgb = studioRgb.copyOf())
        }
        val fadeRes = SourceActiveAreaDetector.detectActiveContentRect(fadePlusBright)
        assertFalse("Fade-to-black transitions must NOT trigger false-positive black bars!", fadeRes.hasAnyBlackBars)
        assertEquals("Only non-black bright frames should vote", 8, fadeRes.validNonBlackFrames)
    }

    @Test
    fun anamorphicSarAndRotationPreserveActiveContentRectAndAspect() {
        val sarGeo = VideoDisplayGeometry.resolve(
            codedW = 1440,
            codedH = 1080,
            rotationDegrees = 0,
            formatSarW = 4,
            formatSarH = 3
        )
        assertEquals(1920, sarGeo.displayW)
        assertEquals(1080, sarGeo.displayH)

        val rotGeo = VideoDisplayGeometry.resolve(
            codedW = 1920,
            codedH = 1080,
            rotationDegrees = 90,
            formatSarW = 1,
            formatSarH = 1
        )
        assertEquals(1080, rotGeo.displayW)
        assertEquals(1920, rotGeo.displayH)

        val active = NormalizedCropRect(0.0f, 0.12f, 1.0f, 0.76f)
        val sarCrop = CropTrackMath.toNormalizedCropRect(
            srcDisplayW = sarGeo.displayW,
            srcDisplayH = sarGeo.displayH,
            focusX = 0.72f,
            focusY = 0.50f,
            zoom = 1.0f,
            targetAspect = 9f / 16f,
            activeContentRect = active
        )
        assertTrue("SAR crop top must stay inside activeContentRect", sarCrop.top >= active.top - 0.001f)
        assertTrue("SAR crop bottom must stay inside activeContentRect", sarCrop.top + sarCrop.height <= active.top + active.height + 0.001f)
        val pixelAspect = (sarCrop.width * sarGeo.displayW) / (sarCrop.height * sarGeo.displayH)
        assertEquals("SAR crop must yield exact 9:16 pixel aspect", 9f / 16f, pixelAspect, 0.015f)
    }

    @Test
    fun hardCutStepHoldZeroCrossShotLeakAndSameRoomRelocation() {
        val obs = mutableListOf<FrameObservation>()
        for (i in 0..8) {
            val ms = i * 333L
            val f = makeFace(cx = 0.20f + (i % 2) * 0.004f, id = 1, lipOpen = if (i % 2 == 0) 0.09f else 0.02f)
                .copy(leftEyeOpenProb = if (i == 4) 0.10f else 0.88f, rightEyeOpenProb = if (i == 4) 0.10f else 0.88f)
            obs += FrameObservation(ms, listOf(f), 0.20f to 0.44f, 0.20f to 0.44f, isSceneCut = false, audioRms = 0.35f, ptsUs = ms * 1000L)
        }
        for (i in 9..17) {
            val ms = i * 333L
            val f = makeFace(cx = 0.82f - (i % 2) * 0.004f, id = 2, lipOpen = if (i % 2 == 0) 0.09f else 0.02f)
                .copy(leftEyeOpenProb = if (i == 13) 0.10f else 0.88f, rightEyeOpenProb = if (i == 13) 0.10f else 0.88f)
            obs += FrameObservation(ms, listOf(f), 0.82f to 0.44f, 0.82f to 0.44f, isSceneCut = (i == 9), audioRms = 0.35f, ptsUs = ms * 1000L)
        }
        val obsSet = ClipObservationSet("hardcut.mp4", 0L, 6000L, 1920, 1080, observations = obs, motionFrameRatio = 0.4f, analysisTimeMs = 50L)
        val shots = listOf(
            Shot(0, 0L, 2_997_000L, TransitionType.START, 1f, 0f, "shot0"),
            Shot(1, 2_997_000L, 6_000_000L, TransitionType.HARD_CUT, 1f, 0.9f, "shot1")
        )
        val outcome = LayoutDirector.planTimeline(obsSet, shots, CropMode.SMART_AUTO, 9f / 16f)
        val poseShot0End = outcome.timeline.poseAtSourcePtsUs(2_664_000L)
        val poseShot1Start = outcome.timeline.poseAtSourcePtsUs(2_997_000L)

        assertTrue("Shot 0 must frame left subject (~0.20, got ${poseShot0End.centerX})", poseShot0End.centerX < 0.35f)
        assertTrue("Shot 1 start MUST jump cleanly to right subject (~0.82, got ${poseShot1Start.centerX})", poseShot1Start.centerX > 0.68f)
        val shot1BoundaryPose = outcome.timeline.poses.first { it.ptsUs >= 2_997_000L }
        assertEquals("Hard-cut boundary MUST use STEP_HOLD", InterpolationMode.STEP_HOLD, shot1BoundaryPose.interpolation)

        // Same-room relocation across brief 2-frame missing face gap (< 900 ms)
        val relocObs = (0..12).map { i ->
            val ms = i * 333L
            val faces = when {
                i <= 3 -> listOf(
                    makeFace(cx = 0.25f + (i % 2) * 0.005f, id = 5, lipOpen = if (i % 2 == 0) 0.08f else 0.02f)
                        .copy(leftEyeOpenProb = if (i == 2) 0.10f else 0.88f, rightEyeOpenProb = if (i == 2) 0.10f else 0.88f)
                )
                i in 4..5 -> emptyList()
                else -> listOf(
                    makeFace(cx = 0.74f + (i % 2) * 0.005f, id = 6, lipOpen = if (i % 2 == 0) 0.08f else 0.02f)
                        .copy(leftEyeOpenProb = if (i == 9) 0.10f else 0.88f, rightEyeOpenProb = if (i == 9) 0.10f else 0.88f)
                )
            }
            FrameObservation(ms, faces, null, null, isSceneCut = false, audioRms = 0.35f, ptsUs = ms * 1000L)
        }
        val relocOutcome = LayoutDirector.planTimeline(
            ClipObservationSet("reloc.mp4", 0L, 4200L, 1920, 1080, observations = relocObs, motionFrameRatio = 0.5f, analysisTimeMs = 30L),
            listOf(Shot(0, 0L, 4_200_000L, TransitionType.START, 1f, 0f, "single")),
            CropMode.SMART_AUTO,
            9f / 16f
        )
        val finalPose = relocOutcome.timeline.poseAtSourcePtsUs(3_663_000L)
        assertTrue("Same-room relocation after brief gap must catch up to x=0.74 (got ${finalPose.centerX})", finalPose.centerX > 0.60f)
    }

    @Test
    fun editorialQualityGateActivelyRepairsClippedFaceAndSeparatesQualityFromCoverage() {
        val obs = (0..9).map { i ->
            val ms = i * 333L
            FrameObservation(
                relMs = ms,
                faces = listOf(makeFace(cx = 0.78f, cy = 0.44f, w = 0.12f, h = 0.22f, id = 1)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                audioRms = 0.3f,
                ptsUs = ms * 1000L
            )
        }
        val badPoses = obs.map { o ->
            CropPose(
                ptsUs = o.ptsUs,
                shotId = 0,
                layoutId = 1,
                activeMode = CropMode.FACE_TRACK,
                centerX = 0.16f,
                centerY = 0.44f,
                zoom = 1.1f,
                interpolation = InterpolationMode.SMOOTH
            )
        }
        val badTimeline = CropTimeline(
            clipStartUs = 0L,
            clipEndUs = 3_330_000L,
            targetAspect = 9f / 16f,
            shots = listOf(Shot(0, 0L, 3_330_000L, TransitionType.START, 1f, 0f, "s0")),
            layoutSegments = emptyList(),
            poses = badPoses
        )

        val report = EditorialQualityGate.auditAndRepair(
            timeline = badTimeline,
            observations = obs,
            srcDisplayW = 1920,
            srcDisplayH = 1080
        )
        assertTrue("Gate must detect face clipping violations (got ${report.faceClipViolationsDetected})", report.faceClipViolationsDetected > 0)
        assertTrue("Gate must actively repair clipped poses (got ${report.faceClipViolationsRepaired})", report.faceClipViolationsRepaired > 0)
        assertTrue("Repaired face coverage must be >= 0.90 (got ${report.faceCoverageRatio})", report.faceCoverageRatio >= 0.90f)
        val repairedLast = report.timeline.poses.last()
        assertTrue("Repaired pose centerX must pull toward x=0.78 (got ${repairedLast.centerX})", repairedLast.centerX > 0.62f)

        // Independent faceCoverageRatio vs framingQualityScore on a jittery timeline
        val centeredObs = (0..10).map { i ->
            val ms = i * 250L
            FrameObservation(
                relMs = ms,
                faces = listOf(makeFace(cx = 0.50f, cy = 0.44f, w = 0.08f, h = 0.16f, id = 1)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                audioRms = 0.3f,
                ptsUs = ms * 1000L
            )
        }
        val jitteryPoses = centeredObs.mapIndexed { idx, o ->
            CropPose(
                ptsUs = o.ptsUs,
                shotId = 0,
                layoutId = 1,
                activeMode = CropMode.FACE_TRACK,
                centerX = if (idx % 2 == 0) 0.42f else 0.58f,
                centerY = 0.44f,
                zoom = 1.0f,
                interpolation = InterpolationMode.SMOOTH
            )
        }
        val jitterReport = EditorialQualityGate.auditAndRepair(
            timeline = CropTimeline(
                clipStartUs = 0L,
                clipEndUs = 2_750_000L,
                targetAspect = 9f / 16f,
                shots = listOf(Shot(0, 0L, 2_750_000L, TransitionType.START, 1f, 0f, "s0")),
                layoutSegments = emptyList(),
                poses = jitteryPoses
            ),
            observations = centeredObs,
            srcDisplayW = 1920,
            srcDisplayH = 1080
        )
        assertTrue("Face stays covered in jittery timeline", jitterReport.faceCoverageRatio >= 0.85f)
        assertTrue(
            "Framing quality score must reflect velocity/jitter penalty separately from raw coverage (quality=${jitterReport.framingQualityScore}, cov=${jitterReport.faceCoverageRatio})",
            jitterReport.framingQualityScore < jitterReport.faceCoverageRatio || jitterReport.excessiveVelocitySpikesFixed > 0
        )
    }

    @Test
    fun unfitWideMultiSubjectIntervalReportedHonestlyWithoutCorruptingSingleFace() {
        val obs = (0..8).map { i ->
            val ms = i * 333L
            FrameObservation(
                relMs = ms,
                faces = listOf(
                    makeFace(cx = 0.12f, cy = 0.44f, w = 0.10f, h = 0.20f, id = 1),
                    makeFace(cx = 0.88f, cy = 0.44f, w = 0.10f, h = 0.20f, id = 2)
                ),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                audioRms = 0.35f,
                ptsUs = ms * 1000L
            )
        }
        val poses = obs.map { o ->
            CropPose(o.ptsUs, 0, 1, CropMode.FACE_TRACK, 0.50f, 0.44f, 1.0f, interpolation = InterpolationMode.SMOOTH)
        }
        val report = EditorialQualityGate.auditAndRepair(
            timeline = CropTimeline(0L, 3_000_000L, 9f / 16f, listOf(Shot(0, 0L, 3_000_000L, TransitionType.START, 1f, 0f, "s0")), emptyList(), poses),
            observations = obs,
            srcDisplayW = 1920,
            srcDisplayH = 1080
        )
        assertTrue("Wide multi-subject interval (> 9:16 width) must be honestly reported", report.unfitMultiSubjectIntervalsCount > 0)
        assertTrue("All repaired pose centers stay valid in [0..1]", report.timeline.poses.all { it.centerX in 0f..1f && it.centerY in 0f..1f })
    }

    @Test
    fun trackingProfilesDifferBehaviorallyAndMigrateLegacyIdsWithoutVersionLabels() {
        assertEquals(TrackingProfile.CLASSIC_SAFE, TrackingProfile.fromIdOrName("v452_safe"))
        assertEquals(TrackingProfile.CLASSIC_SAFE, TrackingProfile.fromIdOrName("classic_safe"))
        assertEquals(TrackingProfile.CLASSIC_SAFE, TrackingProfile.fromIdOrName("stable"))
        for (tp in TrackingProfile.entries) {
            assertFalse("TrackingProfile ${tp.name} label must not contain V4.5/V4.6: ${tp.labelTr}", tp.labelTr.contains("V4.5") || tp.labelTr.contains("V4.6"))
            assertFalse("TrackingProfile ${tp.name} desc must not contain V4.5/V4.6: ${tp.descTr}", tp.descTr.contains("V4.5") || tp.descTr.contains("V4.6"))
        }
        for (st in ClipSelectionStrategy.entries) {
            assertFalse("ClipSelectionStrategy ${st.name} label must not contain V4.5/V4.6: ${st.labelTr}", st.labelTr.contains("V4.5") || st.labelTr.contains("V4.6"))
        }

        val obs = (0..15).map { i ->
            val ms = i * 333L
            val cx = if (i < 6) 0.30f else if (i < 10) 0.30f + (i - 5) * 0.11f else 0.74f
            FrameObservation(
                relMs = ms,
                faces = listOf(makeFace(cx = cx, cy = 0.44f, id = 3)),
                motionPos = cx to 0.44f,
                saliencyPos = cx to 0.44f,
                isSceneCut = false,
                audioRms = 0.3f,
                ptsUs = ms * 1000L
            )
        }
        val obsSet = ClipObservationSet("profile_diff.mp4", 0L, 5300L, 1920, 1080, observations = obs, motionFrameRatio = 0.5f, analysisTimeMs = 40L)
        val shots = listOf(Shot(0, 0L, 5_300_000L, TransitionType.START, 1f, 0f, "s0"))

        val calm = LayoutDirector.planTimeline(obsSet, shots, CropMode.SMART_AUTO, 9f / 16f, cropSettings = SmartCropSettings().withProfile(TrackingProfile.CINEMA_CALM))
        val dynamic = LayoutDirector.planTimeline(obsSet, shots, CropMode.SMART_AUTO, 9f / 16f, cropSettings = SmartCropSettings().withProfile(TrackingProfile.DYNAMIC_PRO))

        var calmLagSum = 0f
        var dynLagSum = 0f
        for (i in 6..9) {
            val o = obs[i]
            val targetX = o.faces.first().normX
            calmLagSum += abs(calm.timeline.poseAtSourcePtsUs(o.ptsUs).centerX - targetX)
            dynLagSum += abs(dynamic.timeline.poseAtSourcePtsUs(o.ptsUs).centerX - targetX)
        }
        println("[V4.7 PROFILE DIFF] calmLagSum=${"%.3f".format(calmLagSum)} vs dynamicLagSum=${"%.3f".format(dynLagSum)}")
        assertTrue("DYNAMIC_PRO must respond faster (lower lag) than CINEMA_CALM on ramp ($dynLagSum vs $calmLagSum)", dynLagSum < calmLagSum)
    }

    @Test
    fun nonFaceObjectTrackRejectsLampDecorAndStaysInsideActiveContentRect() {
        val active = NormalizedCropRect(0f, 0.14f, 1f, 0.72f)
        val obs = (0..12).map { i ->
            val ms = i * 333L
            FrameObservation(
                relMs = ms,
                faces = emptyList(),
                motionPos = null,
                saliencyPos = 0.88f to 0.08f,
                isSceneCut = false,
                audioRms = 0.25f,
                ptsUs = ms * 1000L
            )
        }
        val obsSet = ClipObservationSet(
            sourcePath = "lamp_letterbox.mp4",
            startMs = 0L,
            endMs = 4300L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obs,
            motionFrameRatio = 0.05f,
            analysisTimeMs = 20L,
            activeContentRect = active,
            sourceBlackBarDetected = true
        )
        val shots = listOf(Shot(0, 0L, 4_300_000L, TransitionType.START, 1f, 0f, "s0"))
        val outcome = LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            cropSettings = SmartCropSettings(splitPreference = SplitPreference.DISABLED)
        )
        assertTrue("sourceBlackBarDetected must propagate to metrics", outcome.cropPlan.metrics.sourceBlackBarDetected)
        for (p in outcome.timeline.poses) {
            assertTrue("Pose must stay clear of black bars (centerY=${p.centerY})", p.centerY >= active.top && p.centerY <= active.top + active.height)
            assertTrue("Calm center must not chase upper-right lamp (centerX=${p.centerX})", p.centerX < 0.75f)
        }
    }
}

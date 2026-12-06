package com.ravnex.clip.storage

import android.content.Context
import android.util.Log
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipOrderMode
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.CropQualityMetrics
import com.ravnex.clip.model.ExportedVideoInfo
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.subtitle.SubtitleStyleStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class JobCheckpoint(
    val jobId: String,
    val createdAtMs: Long,
    val sourcePath: String,
    val sourceFingerprint: String,
    val sourceDisplayName: String,
    val sourceDurationMs: Long,
    val sourceResolution: String,
    val sourceFps: Float,
    val platform: TargetPlatform,
    val clips: List<ClipCandidate>,
    val completed: Boolean,
    val schemaVersion: Int = 7,
    val stageLabel: String = "render",
    val configSnapshotJson: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val clipOrderMode: ClipOrderMode = ClipOrderMode.RECOMMENDED,
    val orderSeed: Long = 0L,
    val seriesPartNumberingEnabled: Boolean = false,
    val seriesId: String? = null
)

/**
 * Pure JSON codec + atomic disk store for isolated RAVNEX Clip jobs, clip history preservation,
 * previously-selected time-range exclusion (for diverse re-generation), and safe checkpoint resume (v5/v6/v7).
 */
object JobHistoryStore {

    private const val TAG = "JobHistoryStore"
    private const val MAX_HISTORY_JOBS = 25

    fun jobsRootDir(context: Context): File =
        File(context.filesDir, "ravnex_jobs").apply { mkdirs() }

    fun jobDir(context: Context, jobId: String): File =
        File(jobsRootDir(context), jobId).apply { mkdirs() }

    fun saveJobRecord(context: Context, record: JobRecord) {
        val current = loadHistory(context).filterNot { it.jobId == record.jobId }
        val updated = (listOf(record) + current).take(MAX_HISTORY_JOBS)
        val arr = JSONArray()
        updated.forEach { arr.put(jobRecordToJson(it)) }
        writeAtomically(File(jobsRootDir(context), "history.json"), arr.toString())
    }

    fun loadHistory(context: Context): List<JobRecord> {
        val file = File(jobsRootDir(context), "history.json")
        if (!file.exists() || file.length() < 2L) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                runCatching { jobRecordFromJson(arr.getJSONObject(i)) }.getOrNull()
            }
        }.getOrElse {
            Log.w(TAG, "Failed to load history: ${it.message}")
            emptyList()
        }
    }

    /** Returns all [startMs, endMs] ranges previously produced for [sourceFingerprint] so re-generation picks fresh moments. */
    fun excludedRangesForSource(context: Context, sourceFingerprint: String): List<Pair<Long, Long>> {
        if (sourceFingerprint.isBlank()) return emptyList()
        return loadHistory(context)
            .filter { it.sourceFingerprint == sourceFingerprint }
            .flatMap { it.clips }
            .filter { it.status == ClipStatus.READY && it.endMs > it.startMs }
            .map { it.startMs to it.endMs }
    }

    fun deleteClipFromHistory(context: Context, clipId: String): List<JobRecord> {
        val history = loadHistory(context).mapNotNull { job ->
            val target = job.clips.firstOrNull { it.id == clipId }
            if (target != null) {
                runCatching { target.outputFile?.delete() }
                runCatching { target.coverImageFile?.delete() }
            }
            // V4.6 §6.A: NEVER silently renumber remaining clips' partNumber when a clip is deleted!
            val remaining = job.clips.filterNot { it.id == clipId }
            if (remaining.isEmpty()) null else job.copy(clips = remaining)
        }
        val arr = JSONArray()
        history.forEach { arr.put(jobRecordToJson(it)) }
        writeAtomically(File(jobsRootDir(context), "history.json"), arr.toString())
        return history
    }

    fun updateClipInHistory(context: Context, updatedClip: ClipCandidate): List<JobRecord> {
        val history = loadHistory(context).map { job ->
            if (job.clips.any { it.id == updatedClip.id }) {
                job.copy(clips = job.clips.map { if (it.id == updatedClip.id) updatedClip else it })
            } else job
        }
        val arr = JSONArray()
        history.forEach { arr.put(jobRecordToJson(it)) }
        writeAtomically(File(jobsRootDir(context), "history.json"), arr.toString())
        return history
    }

    fun saveCheckpoint(context: Context, cp: JobCheckpoint) {
        val srcFile = File(cp.sourcePath)
        val obj = JSONObject()
            .put("schemaVersion", cp.schemaVersion)
            .put("jobId", cp.jobId)
            .put("createdAtMs", cp.createdAtMs)
            .put("updatedAtMs", System.currentTimeMillis())
            .put("stageLabel", cp.stageLabel)
            .put("sourcePath", cp.sourcePath)
            .put("sourceFileSize", if (srcFile.exists()) srcFile.length() else -1L)
            .put("sourceFingerprint", cp.sourceFingerprint)
            .put("sourceDisplayName", cp.sourceDisplayName)
            .put("sourceDurationMs", cp.sourceDurationMs)
            .put("sourceResolution", cp.sourceResolution)
            .put("sourceFps", cp.sourceFps.toDouble())
            .put("platform", cp.platform.id)
            .put("completed", cp.completed)
            .put("clipOrderMode", cp.clipOrderMode.id)
            .put("orderSeed", cp.orderSeed)
            .put("seriesPartNumberingEnabled", cp.seriesPartNumberingEnabled)
            .put("clips", JSONArray().apply { cp.clips.forEach { put(clipToJson(it)) } })
        if (!cp.seriesId.isNullOrBlank()) {
            obj.put("seriesId", cp.seriesId)
        }
        if (!cp.configSnapshotJson.isNullOrBlank()) {
            obj.put("configSnapshotJson", cp.configSnapshotJson)
        }
        writeAtomically(File(jobsRootDir(context), "active_checkpoint.json"), obj.toString())
    }

    fun loadResumableCheckpoint(context: Context): JobCheckpoint? {
        val file = File(jobsRootDir(context), "active_checkpoint.json")
        if (!file.exists() || file.length() < 10L) return null
        return runCatching {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            if (o.optBoolean("completed", true)) return null
            val srcPath = o.optString("sourcePath", "")
            val srcFile = if (srcPath.isNotBlank()) File(srcPath) else null
            if (srcFile == null || !srcFile.exists()) return null
            val expectedSize = o.optLong("sourceFileSize", -1L)
            if (expectedSize > 0L && srcFile.length() != expectedSize) {
                // Source file changed on disk — invalidate stale checkpoint safely!
                clearCheckpoint(context)
                return null
            }
            val clipsArr = o.optJSONArray("clips") ?: JSONArray()
            val clips = (0 until clipsArr.length()).mapNotNull { i ->
                runCatching { clipFromJson(clipsArr.getJSONObject(i)) }.getOrNull()
            }
            if (clips.isEmpty() || clips.all { it.status == ClipStatus.READY }) return null
            JobCheckpoint(
                jobId = o.getString("jobId"),
                createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                sourcePath = srcPath,
                sourceFingerprint = o.optString("sourceFingerprint", ""),
                sourceDisplayName = o.optString("sourceDisplayName", "video.mp4"),
                sourceDurationMs = o.optLong("sourceDurationMs", 0L),
                sourceResolution = o.optString("sourceResolution", ""),
                sourceFps = o.optDouble("sourceFps", 30.0).toFloat(),
                platform = TargetPlatform.entries.firstOrNull { it.id == o.optString("platform") }
                    ?: TargetPlatform.YOUTUBE_SHORTS,
                clips = clips,
                completed = false,
                schemaVersion = o.optInt("schemaVersion", 4),
                stageLabel = o.optString("stageLabel", "render"),
                configSnapshotJson = o.optString("configSnapshotJson", "").ifBlank { null },
                updatedAtMs = o.optLong("updatedAtMs", System.currentTimeMillis()),
                clipOrderMode = ClipOrderMode.fromIdOrName(o.optString("clipOrderMode", ClipOrderMode.RECOMMENDED.id)),
                orderSeed = o.optLong("orderSeed", 0L),
                seriesPartNumberingEnabled = o.optBoolean("seriesPartNumberingEnabled", false),
                seriesId = o.optString("seriesId", "").ifBlank { null }
            )
        }.getOrNull()
    }

    fun clearCheckpoint(context: Context) {
        runCatching { File(jobsRootDir(context), "active_checkpoint.json").delete() }
    }

    // --- Pure JSON serialization helpers (JVM unit-testable) ---

    fun jobRecordToJson(r: JobRecord): JSONObject = JSONObject().apply {
        put("jobId", r.jobId)
        put("createdAtMs", r.createdAtMs)
        put("sourceFingerprint", r.sourceFingerprint)
        put("sourceDisplayName", r.sourceDisplayName)
        put("sourceDurationMs", r.sourceDurationMs)
        put("sourceResolution", r.sourceResolution)
        put("sourceFps", r.sourceFps.toDouble())
        put("platform", r.platform.id)
        put("completed", r.completed)
        put("clipOrderMode", r.clipOrderMode.id)
        put("orderSeed", r.orderSeed)
        put("seriesPartNumberingEnabled", r.seriesPartNumberingEnabled)
        if (!r.seriesId.isNullOrBlank()) put("seriesId", r.seriesId)
        put("clips", JSONArray().apply { r.clips.forEach { put(clipToJson(it)) } })
    }

    fun jobRecordFromJson(o: JSONObject): JobRecord {
        val clipsArr = o.optJSONArray("clips") ?: JSONArray()
        val clips = (0 until clipsArr.length()).mapNotNull { i ->
            runCatching { clipFromJson(clipsArr.getJSONObject(i)) }.getOrNull()
        }
        return JobRecord(
            jobId = o.getString("jobId"),
            createdAtMs = o.optLong("createdAtMs", 0L),
            sourceFingerprint = o.optString("sourceFingerprint", ""),
            sourceDisplayName = o.optString("sourceDisplayName", "video.mp4"),
            sourceDurationMs = o.optLong("sourceDurationMs", 0L),
            sourceResolution = o.optString("sourceResolution", ""),
            sourceFps = o.optDouble("sourceFps", 30.0).toFloat(),
            platform = TargetPlatform.entries.firstOrNull { it.id == o.optString("platform") }
                ?: TargetPlatform.YOUTUBE_SHORTS,
            clips = clips,
            completed = o.optBoolean("completed", true),
            clipOrderMode = ClipOrderMode.fromIdOrName(o.optString("clipOrderMode", ClipOrderMode.RECOMMENDED.id)),
            orderSeed = o.optLong("orderSeed", 0L),
            seriesPartNumberingEnabled = o.optBoolean("seriesPartNumberingEnabled", false),
            seriesId = o.optString("seriesId", "").ifBlank { null }
        )
    }

    fun clipToJson(c: ClipCandidate): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("jobId", c.jobId)
        put("sourceFingerprint", c.sourceFingerprint)
        put("sourceDisplayName", c.sourceDisplayName)
        put("index", c.index)
        put("title", c.title)
        put("startMs", c.startMs)
        put("endMs", c.endMs)
        put("score", c.score.toDouble())
        put("reason", c.reason)
        put("selectionSource", c.selectionSource)
        put("aspectRatio", c.aspectRatio.id)
        put("outputWidth", c.outputWidth)
        put("outputHeight", c.outputHeight)
        put("cropMode", c.cropMode.name)
        put("resolvedCropMode", c.resolvedCropMode.name)
        put("manualFocusX", c.manualFocusX.toDouble())
        put("manualFocusY", c.manualFocusY.toDouble())
        put("manualZoom", c.manualZoom.toDouble())
        put("subtitleStyle", SubtitleStyleStore.toJson(c.subtitleStyle))
        put("outputPath", c.outputFile?.absolutePath ?: "")
        put("coverPath", c.coverImageFile?.absolutePath ?: "")
        put("status", c.status.name)
        put("errorMessage", c.errorMessage ?: "")
        if (c.partNumber != null) put("partNumber", c.partNumber)
        if (!c.seriesId.isNullOrBlank()) put("seriesId", c.seriesId)
        if (!c.customPartLabel.isNullOrBlank()) put("customPartLabel", c.customPartLabel)
        put("burnPartBadgeOnVideo", c.burnPartBadgeOnVideo)
        if (c.subtitleProvenanceHash.isNotBlank()) put("subtitleProvenanceHash", c.subtitleProvenanceHash)
        if (c.subtitleTimingOffsetMs != 0L) put("subtitleTimingOffsetMs", c.subtitleTimingOffsetMs)
        if (!c.subtitleProvenanceNote.isNullOrBlank()) put("subtitleProvenanceNote", c.subtitleProvenanceNote)
        put("outputRevision", c.outputRevision)
        if (c.visualConfigFingerprint.isNotBlank()) put("visualConfigFingerprint", c.visualConfigFingerprint)
        if (!c.effectiveSubtitlePositionSummary.isNullOrBlank()) put("effectiveSubPos", c.effectiveSubtitlePositionSummary)
        if (c.savedGalleryRevision > 0) put("savedGalleryRevision", c.savedGalleryRevision)
        if (!c.framingTelemetrySummary.isNullOrBlank()) put("framingTelemetry", c.framingTelemetrySummary)
        put("subtitles", JSONArray().apply {
            c.subtitles.forEach { q ->
                put(JSONObject()
                    .put("id", q.id)
                    .put("oid", q.originCueId.ifBlank { q.id })
                    .put("sfp", q.sourceFingerprint)
                    .put("s", q.startMs)
                    .put("e", q.endMs)
                    .put("t", q.text)
                    .put("tr", q.translatedText ?: "")
                    .put("sp", q.speakerLabel ?: "")
                    .put("rw", q.hasRealWordTimestamps)
                    .put("w", JSONArray().apply {
                        q.words.forEach { w -> put(JSONObject().put("t", w.text).put("s", w.startMs).put("e", w.endMs)) }
                    }))
            }
        })
        c.exportInfo?.let { inf ->
            put("exportInfo", JSONObject()
                .put("w", inf.width).put("h", inf.height)
                .put("fps", inf.fps.toDouble()).put("dur", inf.durationMs)
                .put("size", inf.fileSizeBytes).put("br", inf.bitrateKbps)
                .put("audio", inf.hasAudio).put("codec", inf.videoCodec)
                .put("enc", inf.encoderUsed)
                .put("healthOk", inf.healthCheckPassed)
                .put("healthNote", inf.healthNote ?: "")
                .put("galleryUri", inf.savedGalleryUri ?: "")
                .put("avDrift", inf.avSyncDriftMs)
                .put("renderMs", inf.renderDurationMs)
                .put("aspectLabel", inf.aspectRatioLabel)
                .put("audioMode", inf.audioModeUsed)
                .put("targetBr", inf.targetBitrateKbps)
                .put("qcStatus", inf.qcStatusLabel)
                .put("ptsMono", inf.ptsMonotonic))
        }
        c.cropMetrics?.let { cm ->
            put("cropMetrics", JSONObject()
                .put("faceRatio", cm.faceInFrameRatio.toDouble())
                .put("faceFrames", cm.totalFaceFrames)
                .put("switches", cm.speakerSwitchCount)
                .put("jumps", cm.excessiveJumpCount)
                .put("lowConf", cm.lowConfidenceFallbackFrames)
                .put("analysisMs", cm.analysisTimeMs)
                .put("scenes", cm.sceneCount)
                .put("modeSwitches", cm.modeSwitchCount)
                .put("blurRatio", cm.blurFrameRatio.toDouble())
                .put("splitRatio", cm.splitFrameRatio.toDouble())
                .put("seamViol", cm.splitSeamViolationCount)
                .put("dupViol", cm.splitDuplicateViolationCount)
                .put("fallbackWarn", cm.fallbackWarningTr ?: "")
                .put("detShots", cm.detectedShotCount)
                .put("hardCuts", cm.hardCutCount)
                .put("dissolves", cm.dissolveCount)
                .put("idSwitches", cm.identitySwitchCount)
                .put("jitterRms", cm.jitterRmsNorm.toDouble())
                .put("sharpArea", cm.avgSharpAreaRatio.toDouble())
                .put("crossLeaks", cm.crossShotLeakCount)
                .put("dirSummary", cm.directorSummaryTr))
        }
        c.seo?.let { seo ->
            put("seo", JSONObject()
                .put("platform", seo.platform.id)
                .put("primaryTitle", seo.primaryTitle)
                .put("alts", JSONArray(seo.alternativeTitles))
                .put("desc", seo.description)
                .put("keywords", JSONArray(seo.keywords))
                .put("hashtags", JSONArray(seo.hashtags))
                .put("ytTags", JSONArray(seo.youtubeTags))
                .put("coverHeadline", seo.coverHeadline)
                .put("summary", seo.summary)
                .put("audience", seo.targetAudience)
                .put("hook", seo.hookSuggestion)
                .put("retention", seo.estimatedRetentionLabel)
                .put("generatedBy", seo.generatedBy))
        }
    }

    fun clipFromJson(o: JSONObject): ClipCandidate {
        val outPath = o.optString("outputPath", "").ifBlank { null }
        val outFile = outPath?.let { File(it) }?.takeIf { it.exists() }
        val covPath = o.optString("coverPath", "").ifBlank { null }
        val covFile = covPath?.let { File(it) }?.takeIf { it.exists() }

        val subsArr = o.optJSONArray("subtitles") ?: JSONArray()
        val subs = (0 until subsArr.length()).mapNotNull { i ->
            val q = subsArr.optJSONObject(i) ?: return@mapNotNull null
            val wArr = q.optJSONArray("w")
            val words = mutableListOf<SubtitleWord>()
            if (wArr != null) {
                for (k in 0 until wArr.length()) {
                    val wo = wArr.optJSONObject(k) ?: continue
                    words += SubtitleWord(wo.optString("t"), wo.optLong("s"), wo.optLong("e"))
                }
            }
            val cid = q.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
            SubtitleCue(
                id = cid,
                startMs = q.optLong("s"),
                endMs = q.optLong("e"),
                text = q.optString("t"),
                translatedText = q.optString("tr").ifBlank { null },
                speakerLabel = q.optString("sp").ifBlank { null },
                words = words,
                hasRealWordTimestamps = q.optBoolean("rw", words.isNotEmpty()),
                sourceFingerprint = q.optString("sfp", ""),
                originCueId = q.optString("oid", cid).ifBlank { cid }
            )
        }

        val infoObj = o.optJSONObject("exportInfo")
        val exportInfo = infoObj?.let {
            ExportedVideoInfo(
                width = it.optInt("w"),
                height = it.optInt("h"),
                fps = it.optDouble("fps", 30.0).toFloat(),
                durationMs = it.optLong("dur"),
                fileSizeBytes = it.optLong("size"),
                bitrateKbps = it.optInt("br"),
                hasAudio = it.optBoolean("audio", true),
                videoCodec = it.optString("codec", "avc"),
                encoderUsed = it.optString("enc", ""),
                healthCheckPassed = it.optBoolean("healthOk", true),
                healthNote = it.optString("healthNote").ifBlank { null },
                savedGalleryUri = it.optString("galleryUri").ifBlank { null },
                avSyncDriftMs = it.optLong("avDrift", 0L),
                renderDurationMs = it.optLong("renderMs", 0L),
                aspectRatioLabel = it.optString("aspectLabel", "9:16"),
                audioModeUsed = it.optString("audioMode", ""),
                targetBitrateKbps = it.optInt("targetBr", 0),
                qcStatusLabel = it.optString("qcStatus", ""),
                ptsMonotonic = it.optBoolean("ptsMono", true)
            )
        }

        val cmObj = o.optJSONObject("cropMetrics")
        val cropMetrics = cmObj?.let {
            CropQualityMetrics(
                faceInFrameRatio = it.optDouble("faceRatio", 1.0).toFloat(),
                totalFaceFrames = it.optInt("faceFrames", 0),
                speakerSwitchCount = it.optInt("switches", 0),
                excessiveJumpCount = it.optInt("jumps", 0),
                lowConfidenceFallbackFrames = it.optInt("lowConf", 0),
                analysisTimeMs = it.optLong("analysisMs", 0L),
                sceneCount = it.optInt("scenes", 1),
                modeSwitchCount = it.optInt("modeSwitches", 0),
                blurFrameRatio = it.optDouble("blurRatio", 0.0).toFloat(),
                splitFrameRatio = it.optDouble("splitRatio", 0.0).toFloat(),
                splitSeamViolationCount = it.optInt("seamViol", 0),
                splitDuplicateViolationCount = it.optInt("dupViol", 0),
                fallbackWarningTr = it.optString("fallbackWarn", "").ifBlank { null },
                detectedShotCount = it.optInt("detShots", it.optInt("scenes", 1)),
                hardCutCount = it.optInt("hardCuts", 0),
                dissolveCount = it.optInt("dissolves", 0),
                identitySwitchCount = it.optInt("idSwitches", 0),
                jitterRmsNorm = it.optDouble("jitterRms", 0.0).toFloat(),
                avgSharpAreaRatio = it.optDouble("sharpArea", 1.0).toFloat(),
                crossShotLeakCount = it.optInt("crossLeaks", 0),
                directorSummaryTr = it.optString("dirSummary", "")
            )
        }

        val seoObj = o.optJSONObject("seo")
        val seo = seoObj?.let {
            SeoPackage(
                platform = TargetPlatform.entries.firstOrNull { p -> p.id == it.optString("platform") }
                    ?: TargetPlatform.YOUTUBE_SHORTS,
                primaryTitle = it.optString("primaryTitle"),
                alternativeTitles = strList(it.optJSONArray("alts")),
                description = it.optString("desc"),
                keywords = strList(it.optJSONArray("keywords")),
                hashtags = strList(it.optJSONArray("hashtags")),
                youtubeTags = strList(it.optJSONArray("ytTags")),
                coverHeadline = it.optString("coverHeadline"),
                summary = it.optString("summary"),
                targetAudience = it.optString("audience"),
                hookSuggestion = it.optString("hook"),
                estimatedRetentionLabel = it.optString("retention"),
                generatedBy = it.optString("generatedBy")
            )
        }

        val rawStatus = runCatching { ClipStatus.valueOf(o.optString("status", "PENDING")) }.getOrDefault(ClipStatus.PENDING)
        val effectiveStatus = if (rawStatus == ClipStatus.READY && outFile == null) ClipStatus.PENDING else rawStatus
        val aspect = VideoAspectRatio.fromIdOrName(o.optString("aspectRatio", "9:16"))
        val savedStyle = o.optJSONObject("subtitleStyle")?.let { runCatching { SubtitleStyleStore.fromJson(it) }.getOrNull() }

        return ClipCandidate(
            id = o.getString("id"),
            jobId = o.optString("jobId", ""),
            sourceFingerprint = o.optString("sourceFingerprint", ""),
            sourceDisplayName = o.optString("sourceDisplayName", ""),
            index = o.optInt("index", 1),
            title = o.optString("title", "Klip"),
            startMs = o.optLong("startMs", 0L),
            endMs = o.optLong("endMs", 10_000L),
            score = o.optDouble("score", 70.0).toFloat(),
            reason = o.optString("reason", ""),
            selectionSource = o.optString("selectionSource", ""),
            aspectRatio = aspect,
            outputWidth = o.optInt("outputWidth", exportInfo?.width ?: 1080),
            outputHeight = o.optInt("outputHeight", exportInfo?.height ?: 1920),
            cropMode = runCatching { CropMode.valueOf(o.optString("cropMode")) }.getOrDefault(CropMode.SMART_AUTO),
            resolvedCropMode = runCatching { CropMode.valueOf(o.optString("resolvedCropMode")) }.getOrDefault(CropMode.FACE_TRACK),
            manualFocusX = o.optDouble("manualFocusX", 0.5).toFloat(),
            manualFocusY = o.optDouble("manualFocusY", 0.5).toFloat(),
            manualZoom = o.optDouble("manualZoom", 1.0).toFloat(),
            cropMetrics = cropMetrics,
            subtitles = subs,
            subtitleStyle = savedStyle ?: SubtitleStyle(),
            seo = seo,
            coverImageFile = covFile,
            outputFile = outFile,
            exportInfo = exportInfo,
            status = effectiveStatus,
            progress = if (effectiveStatus == ClipStatus.READY) 1f else 0f,
            errorMessage = o.optString("errorMessage").ifBlank { null },
            partNumber = if (o.has("partNumber") && !o.isNull("partNumber")) o.optInt("partNumber").takeIf { it > 0 } else null,
            seriesId = o.optString("seriesId", "").ifBlank { null },
            customPartLabel = o.optString("customPartLabel", "").ifBlank { null },
            burnPartBadgeOnVideo = o.optBoolean("burnPartBadgeOnVideo", false),
            subtitleProvenanceHash = o.optString("subtitleProvenanceHash", ""),
            subtitleTimingOffsetMs = o.optLong("subtitleTimingOffsetMs", 0L).coerceIn(-2000L, 2000L),
            subtitleProvenanceNote = o.optString("subtitleProvenanceNote", "").ifBlank { null },
            outputRevision = o.optInt("outputRevision", 1).coerceAtLeast(1),
            visualConfigFingerprint = o.optString("visualConfigFingerprint", ""),
            effectiveSubtitlePositionSummary = o.optString("effectiveSubPos", "").ifBlank { null },
            savedGalleryRevision = o.optInt("savedGalleryRevision", 0).coerceAtLeast(0),
            framingTelemetrySummary = o.optString("framingTelemetry", "").ifBlank { null }
        )
    }

    private fun strList(arr: JSONArray?): List<String> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optString(it).ifBlank { null } }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

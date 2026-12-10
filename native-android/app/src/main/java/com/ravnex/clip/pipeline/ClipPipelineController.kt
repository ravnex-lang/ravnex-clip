package com.ravnex.clip.pipeline

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.util.Log
import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.AiHighlightProposal
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.AsrPipeline
import com.ravnex.clip.ai.HighlightAnalyzer
import com.ravnex.clip.ai.OnDeviceTranslator
import com.ravnex.clip.ai.Task
import com.ravnex.clip.crop.SmartCropEngine
import com.ravnex.clip.director.CandidateInterval
import com.ravnex.clip.director.ClipBoundaryValidator
import com.ravnex.clip.director.SourceShotIndex
import com.ravnex.clip.model.AiUsageEvent
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.RenderEngineMode
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.model.VideoMetadata
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.service.ClipProcessingService
import com.ravnex.clip.storage.DiagnosticLogStore
import com.ravnex.clip.storage.JobCheckpoint
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioAnalysisResult
import com.ravnex.clip.video.ClipRenderEngine
import com.ravnex.clip.video.ClipRenderRequest
import com.ravnex.clip.video.CoverFrameExtractor
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.MediaInspector
import com.ravnex.clip.video.SupportLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class PipelineState(
    val source: VideoMetadata? = null,
    val config: ExportConfig = ExportConfig(),
    val globalSubtitles: List<SubtitleCue> = emptyList(),
    /** V4.9 Immutable raw ASR/imported transcript for [globalSubtitlesFingerprint]; never mutated by polish/translate/timing! */
    val rawGlobalSubtitles: List<SubtitleCue> = emptyList(),
    val globalSubtitlesFingerprint: String = "",
    val hasRealWordTimestamps: Boolean = false,
    val transcriptionInfo: String? = null,
    val asrErrorDetail: String? = null,
    val pendingAsrFailureReason: String? = null,
    val pendingTranslationFailureReason: String? = null,
    val burnedSubtitleRiskWarning: String? = null,
    val detectedBurnedTextZone: MediaInspector.BurnedTextZone = MediaInspector.BurnedTextZone.NONE,
    val activeJobId: String? = null,
    val clips: List<ClipCandidate> = emptyList(),
    val jobHistory: List<JobRecord> = emptyList(),
    val resumableCheckpoint: JobCheckpoint? = null,
    val aiUsageEvents: List<AiUsageEvent> = emptyList(),
    val shortSourceWarning: String? = null,
    val previousClipCountForSource: Int = 0,
    val isBusy: Boolean = false,
    val phaseMessage: String = "Galeriden bir video seçerek başlayın.",
    val stageDetail: String? = null,
    val retryWaitReason: String? = null,
    val jobStartedAtMs: Long = 0L,
    val lastCheckpointLabel: String? = null,
    val overallProgress: Float = 0f,
    val activeProviderInfo: String? = null,
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null,
    val toastMessage: String? = null,
    /** V4.5+ Gerçek analiz bilgisi paneli için veri (sahte confidence yüzdesi yok!). */
    val detectedContentTypeLabel: String? = null,
    val webcamDetected: Boolean = false,
    val webcamConfidence: Float = 0f,
    val contentConfidence: Float = 0f,
    val analysisEngine: String? = null,
    val asdBackendUsed: String? = null,
    val analysisEvidenceSummary: String? = null,
    val detectedSpeakerCount: Int = 0,
    /** Optional candidate review before GPU encode (empty unless reviewCandidatesBeforeRender is enabled). */
    val pendingReviewCandidates: List<ClipCandidate> = emptyList(),
    /** Sequential multi-source queue (1 source / 1 GPU render at a time, fault-isolated). */
    val sourceQueue: List<SourceQueueItem> = emptyList(),
    val isQueueRunning: Boolean = false,
    /** V4.7 Transparent live stage telemetry (eliminates stuck %23 / %79 perception!). */
    val activeStageName: String? = null,
    val isIndeterminateStage: Boolean = false,
    val lastFrameTelemetry: String? = null,
    val queueStatusLabel: String? = null,
    val stageTimingsSummary: String? = null,
    val fallbackReason: String? = null
)

/**
 * V4.7 Multi-Format Application-Scoped Pipeline Orchestrator:
 *  - Atomic sequence-guarded concurrency isolation + low-storage preflight check
 *  - Monotonic real-stage progress tracking + indeterminate external-wait telemetry + bounded source-scoped caches
 *  - 4-Mode Subtitle Output (OFF / ORIGINAL / TARGET_ONLY / DUAL) + embedded source subtitle overlap avoidance
 *  - Production Ordering (RECOMMENDED / CHRONOLOGICAL / SHUFFLED), Chronological Series & customizable Part badge
 *  - Optional Candidate Review before GPU render + Sequential Multi-Source Queue (fault-isolated)
 *  - Real HTTP + Render cancellation, Android 15/16 FGS onTimeout safe checkpoint pause, per-clip retry
 *  - Persistent StudioPreferencesStore + Checkpoint resume + redacted DiagnosticLogStore
 */
object ClipPipelineController {

    private data class PendingReviewSession(
        val jobId: String,
        val source: VideoMetadata,
        val config: ExportConfig,
        val candidates: List<ClipCandidate>,
        val clipsDir: File,
        val coversDir: File,
        val sharedAudio: AudioAnalysisResult?,
        val orderSeed: Long,
        val seriesId: String?,
        val activeRatios: List<VideoAspectRatio>,
        val onFinished: (List<ClipCandidate>) -> Unit
    )

    private const val TAG = "ClipPipeline"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(PipelineState())
    val state: StateFlow<PipelineState> = _state.asStateFlow()

    @Volatile
    private var initialized = false
    @Volatile
    private var appContextRef: Context? = null
    private val activeJobSequence = AtomicLong(0L)
    private var activeJob: Job? = null
    private var queueJob: Job? = null
    @Volatile
    private var activeRenderEngine: ClipRenderEngine? = null
    @Volatile
    private var activeOrchestrator: AIOrchestrator? = null
    @Volatile
    private var lastPendingCustomProposals: List<AiHighlightProposal>? = null
    @Volatile
    private var lastPendingCustomLabel: String? = null
    @Volatile
    private var cachedShotIndex: SourceShotIndex? = null
    @Volatile
    private var cachedAudioAnalysis: Pair<String, AudioAnalysisResult>? = null
    private val observationCache = BoundedClipObservationCache(maxEntries = 8)
    @Volatile
    private var pendingReviewSession: PendingReviewSession? = null

    fun dismissCandidateReview() {
        pendingReviewSession = null
        _state.update {
            it.copy(
                pendingReviewCandidates = emptyList(),
                phaseMessage = "Aday incelemesi iptal edildi."
            )
        }
    }

    /** Confirms selected candidates from pre-render review and executes the GPU render loop cleanly! */
    fun confirmCandidateReviewAndRender(
        context: Context,
        selectedClipIds: Set<String>
    ) {
        val session = pendingReviewSession ?: return
        val chosen = session.candidates.filter { it.id in selectedClipIds }
        if (chosen.isEmpty()) {
            postToast("Render için en az bir klip adayı seçin.")
            return
        }
        if (_state.value.isBusy) {
            postToast("Başka bir işlem sürüyor.")
            return
        }
        pendingReviewSession = null
        val appCtx = context.applicationContext
        val jobSeq = activeJobSequence.incrementAndGet()

        activeJob = scope.launch {
            val cropEngine = SmartCropEngine(appCtx)
            val orchestrator = AIOrchestrator(
                keys = ApiKeyStore(appCtx),
                qualityProfileOverride = { session.config.aiQualityProfile },
                onStatus = { st -> updateIfCurrent(jobSeq) { it.copy(activeProviderInfo = st) } },
                onRetryWait = { w -> updateIfCurrent(jobSeq) { it.copy(retryWaitReason = w) } },
                onUsageEvent = { recordUsageEvent(it) }
            )
            activeOrchestrator = orchestrator
            ClipProcessingService.start(appCtx, "Onaylanan ${chosen.size} klip kodlanıyor…")
            updateIfCurrent(jobSeq) {
                it.copy(
                    isBusy = true,
                    activeJobId = session.jobId,
                    clips = chosen,
                    pendingReviewCandidates = emptyList(),
                    overallProgress = 0.30f,
                    jobStartedAtMs = System.currentTimeMillis(),
                    errorMessage = null,
                    phaseMessage = "Onaylanan ${chosen.size} çıktı render ediliyor…"
                )
            }
            try {
                val finalClips = executeClipRenderLoop(
                    appCtx = appCtx,
                    jobSeq = jobSeq,
                    jobId = session.jobId,
                    src = session.source,
                    cfg = session.config,
                    initialClips = chosen,
                    clipsDir = session.clipsDir,
                    coversDir = session.coversDir,
                    cropEngine = cropEngine,
                    orchestrator = orchestrator,
                    sharedAudio = session.sharedAudio,
                    orderSeed = session.orderSeed,
                    seriesId = session.seriesId
                )
                val okCount = finalClips.count { it.status == ClipStatus.READY }
                JobHistoryStore.saveJobRecord(
                    appCtx,
                    JobRecord(
                        jobId = session.jobId,
                        createdAtMs = System.currentTimeMillis(),
                        sourceFingerprint = session.source.fingerprint,
                        sourceDisplayName = session.source.displayName,
                        sourceDurationMs = session.source.durationMs,
                        sourceResolution = "${session.source.displayWidth}×${session.source.displayHeight}",
                        sourceFps = session.source.fps,
                        platform = session.config.targetPlatform,
                        clips = finalClips,
                        completed = okCount > 0,
                        clipOrderMode = session.config.clipOrderMode,
                        orderSeed = session.orderSeed,
                        seriesPartNumberingEnabled = session.config.seriesPartNumberingEnabled,
                        seriesId = session.seriesId
                    )
                )
                if (okCount == finalClips.size) JobHistoryStore.clearCheckpoint(appCtx)
                val ratioTag = session.activeRatios.joinToString("+") { it.shortLabel }
                val summary = if (okCount > 0) {
                    "$okCount/${finalClips.size} onaylı çıktı hazır ($ratioTag · ${session.config.resolution.label} · ${session.config.fps.fps} FPS) ✓"
                } else {
                    "Seçili klipler kodlanamadı."
                }
                updateIfCurrent(jobSeq) {
                    it.copy(
                        isBusy = false,
                        stageDetail = null,
                        retryWaitReason = null,
                        clips = finalClips,
                        jobHistory = JobHistoryStore.loadHistory(appCtx),
                        resumableCheckpoint = JobHistoryStore.loadResumableCheckpoint(appCtx),
                        previousClipCountForSource = JobHistoryStore.excludedRangesForSource(appCtx, session.source.fingerprint).size,
                        overallProgress = 1f,
                        phaseMessage = summary
                    )
                }
                ClipProcessingService.stop(appCtx, summary)
                withContext(Dispatchers.Main) { session.onFinished(finalClips) }
            } catch (_: CancellationException) {
                ClipProcessingService.stop(appCtx, null)
                updateIfCurrent(jobSeq) {
                    it.copy(isBusy = false, stageDetail = null, retryWaitReason = null, phaseMessage = "Render iptal edildi.")
                }
            } catch (e: Exception) {
                ClipProcessingService.stop(appCtx, null)
                updateIfCurrent(jobSeq) {
                    it.copy(isBusy = false, stageDetail = null, retryWaitReason = null, errorMessage = "Render hatası: ${e.message}")
                }
            } finally {
                if (isCurrentJob(jobSeq)) {
                    activeRenderEngine = null
                    activeOrchestrator = null
                }
                cropEngine.close()
            }
        }
    }

    // --- V4.6 Sequential Multi-Source Queue (strictly 1 source & 1 GPU render at a time!) ---

    fun enqueueSources(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val appCtx = context.applicationContext
        val entries = uris.map { uri ->
            val name = runCatching {
                var n: String? = null
                appCtx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) n = c.getString(0)
                }
                n
            }.getOrNull() ?: uri.lastPathSegment ?: "video.mp4"
            uri.toString() to name
        }
        _state.update { s ->
            val updated = SourceQueueStateMachine.enqueue(s.sourceQueue, entries)
            s.copy(
                sourceQueue = updated,
                toastMessage = "${entries.size} kaynak video sıraya eklendi (toplam ${updated.size})."
            )
        }
    }

    fun removeQueueItem(id: String) {
        _state.update { s -> s.copy(sourceQueue = SourceQueueStateMachine.removeItem(s.sourceQueue, id)) }
    }

    fun clearQueue() {
        if (_state.value.isQueueRunning) {
            postToast("Önce çalışan kuyruğu iptal edin.")
            return
        }
        _state.update { it.copy(sourceQueue = emptyList()) }
    }

    fun startQueueProcessing(context: Context, onAllFinished: (Int) -> Unit = {}) {
        initIfNeeded(context)
        if (_state.value.isBusy || _state.value.isQueueRunning) {
            postToast("Başka bir üretim veya kuyruk zaten çalışıyor.")
            return
        }
        if (SourceQueueStateMachine.nextPending(_state.value.sourceQueue) == null) {
            postToast("Kuyrukta bekleyen kaynak video yok.")
            return
        }
        val appCtx = context.applicationContext
        queueJob = scope.launch {
            _state.update { it.copy(isQueueRunning = true) }
            var totalProduced = 0
            try {
                while (true) {
                    val next = SourceQueueStateMachine.nextPending(_state.value.sourceQueue) ?: break
                    _state.update { s ->
                        s.copy(sourceQueue = SourceQueueStateMachine.markProcessing(s.sourceQueue, next.id))
                    }
                    try {
                        val uri = Uri.parse(next.uriString)
                        val meta = MediaInspector.stageAndInspect(appCtx, uri)
                        cachedShotIndex = null
                        cachedAudioAnalysis = null
                        observationCache.invalidateIfDifferentSource(meta.fingerprint)
                        _state.update { s ->
                            s.copy(
                                source = meta,
                                globalSubtitles = emptyList(),
                                rawGlobalSubtitles = emptyList(),
                                globalSubtitlesFingerprint = "",
                                transcriptionInfo = null,
                                burnedSubtitleRiskWarning = null,
                                detectedBurnedTextZone = MediaInspector.BurnedTextZone.NONE
                            )
                        }
                        val done = kotlinx.coroutines.CompletableDeferred<List<ClipCandidate>>()
                        generateClips(
                            context = appCtx,
                            allowContinueWithoutAsr = !_state.value.config.subtitleStyle.enabled,
                            skipCandidateReview = true
                        ) { clips -> done.complete(clips) }
                        val clips = done.await()
                        val ready = clips.count { it.status == ClipStatus.READY }
                        totalProduced += ready
                        _state.update { s ->
                            s.copy(
                                sourceQueue = if (ready > 0) {
                                    SourceQueueStateMachine.markCompleted(s.sourceQueue, next.id, ready)
                                } else {
                                    SourceQueueStateMachine.markFailed(s.sourceQueue, next.id, s.errorMessage ?: "Hazır klip üretilemedi")
                                }
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        DiagnosticLogStore.append(appCtx, "QUEUE", "Queue item ${next.displayName} failed (isolated): ${e.message}")
                        _state.update { s ->
                            s.copy(sourceQueue = SourceQueueStateMachine.markFailed(s.sourceQueue, next.id, e.message ?: "İşleme hatası"))
                        }
                    }
                }
            } catch (_: CancellationException) {
                _state.update { s -> s.copy(sourceQueue = SourceQueueStateMachine.cancelRemaining(s.sourceQueue)) }
            } finally {
                _state.update { it.copy(isQueueRunning = false) }
                withContext(Dispatchers.Main) { onAllFinished(totalProduced) }
            }
        }
    }

    private fun isCurrentJob(seq: Long): Boolean = activeJobSequence.get() == seq

    private fun updateIfCurrent(seq: Long, transform: (PipelineState) -> PipelineState) {
        if (isCurrentJob(seq)) _state.update(transform)
    }

    private fun retailConfig(cfg: ExportConfig): ExportConfig {
        val minSec = cfg.minDurationSec.coerceIn(10, 60)
        val maxSec = cfg.maxDurationSec.coerceIn(minSec, 60)
        return cfg.copy(
            resolution = if (cfg.resolution == com.ravnex.clip.model.ResolutionPreset.HD_720P)
                cfg.resolution else com.ravnex.clip.model.ResolutionPreset.FHD_1080P,
            fps = if (cfg.fps == com.ravnex.clip.model.FpsOption.FPS_60)
                cfg.fps else com.ravnex.clip.model.FpsOption.FPS_30,
            minDurationSec = minSec,
            maxDurationSec = maxSec,
            renderEngine = RenderEngineMode.RAVNEX_LOCAL,
            autoPublishEnabled = false
        )
    }

    fun initIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (initialized) return
        initialized = true
        val savedCfg = StudioPreferencesStore.load(appCtx)
        val savedProfile = ApiKeyStore(appCtx).getAiQualityProfile()
        _state.update { s -> s.copy(config = retailConfig(savedCfg.copy(aiQualityProfile = savedProfile))) }
        reloadHistory(appCtx)
    }

    fun reloadHistory(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val history = JobHistoryStore.loadHistory(appCtx)
            val checkpoint = JobHistoryStore.loadResumableCheckpoint(appCtx)
            _state.update { s ->
                val prevCount = s.source?.let { JobHistoryStore.excludedRangesForSource(appCtx, it.fingerprint).size } ?: s.previousClipCountForSource
                s.copy(
                    jobHistory = history,
                    resumableCheckpoint = checkpoint,
                    previousClipCountForSource = prevCount,
                    clips = if (s.clips.isEmpty()) history.firstOrNull()?.clips.orEmpty() else s.clips
                )
            }
        }
    }

    fun updateConfig(transform: (ExportConfig) -> ExportConfig) {
        var persistedNext: ExportConfig? = null
        var activeJobChangedNotice: String? = null
        _state.update { s ->
            val rawNext = retailConfig(transform(s.config))
            val next = if (rawNext.outputAspectRatios.isEmpty()) {
                rawNext.copy(outputAspectRatios = listOf(VideoAspectRatio.VERTICAL_9_16))
            } else rawNext
            persistedNext = next
            if (s.isBusy && (next.cropMode != s.config.cropMode || next.cropSettings != s.config.cropSettings)) {
                activeJobChangedNotice = "Kadraj/panel ayarı kaydedildi. Devam eden iş başlangıçtaki ayarıyla sürer; yeni politika sonraki işte uygulanır."
            }
            val warns = buildList {
                s.source?.let { src ->
                    addAll(
                        DeviceCapabilities.qualityWarningsForFormat(
                            sourceWidth = src.displayWidth,
                            sourceHeight = src.displayHeight,
                            sourceFps = src.fps,
                            aspectRatios = next.outputAspectRatios,
                            targetRes = next.resolution,
                            targetFps = next.fps,
                            codec = next.videoCodec,
                            customW = next.customWidth,
                            customH = next.customHeight
                        )
                    )
                }
                com.ravnex.clip.director.LayoutPolicy.describeConflictWarningTr(next.cropMode, next.cropSettings)?.let { add(it) }
            }.distinct()
            val shortWarn = buildShortSourceWarning(s.source, next)
            s.copy(
                config = next,
                warnings = warns,
                shortSourceWarning = shortWarn,
                toastMessage = activeJobChangedNotice ?: s.toastMessage
            )
        }
        val ctx = appContextRef
        val cfgToSave = persistedNext
        if (ctx != null && cfgToSave != null) {
            StudioPreferencesStore.save(ctx, cfgToSave)
            ApiKeyStore(ctx).setAiQualityProfile(cfgToSave.aiQualityProfile)
        }
    }

    fun consumeToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    fun postToast(msg: String) {
        _state.update { it.copy(toastMessage = msg) }
    }

    fun dismissPendingAsrFailure() {
        _state.update { it.copy(pendingAsrFailureReason = null) }
    }

    /** Imports an external .srt or .vtt subtitle file directly for the active source video (also usable from ASR failure dialog!). */
    fun importSubtitlesForCurrentSource(
        context: Context,
        rawText: String,
        sourceLabel: String = "İçe Aktarılan SRT/VTT",
        autoStartGeneration: Boolean = false,
        onFinished: (List<ClipCandidate>) -> Unit = {}
    ): Int {
        val src = _state.value.source ?: return 0
        val parsed = if (rawText.trimStart().startsWith("WEBVTT", ignoreCase = true)) {
            SubtitleParser.parseVtt(rawText)
        } else {
            val srt = SubtitleParser.parseSrt(rawText)
            if (srt.isNotEmpty()) srt else SubtitleParser.parseVtt(rawText)
        }
        if (parsed.isEmpty()) {
            postToast("Geçerli SRT/VTT zaman damgası bulunamadı.")
            return 0
        }
        val taggedParsed = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
            cues = SubtitleParser.enforceNonOverlapping(parsed),
            sourceFingerprint = src.fingerprint,
            chunkIndex = 0
        )
        _state.update {
            it.copy(
                globalSubtitles = taggedParsed,
                rawGlobalSubtitles = taggedParsed,
                globalSubtitlesFingerprint = src.fingerprint,
                hasRealWordTimestamps = false,
                transcriptionInfo = "$sourceLabel (${taggedParsed.size} satır · Satır zamanlı)",
                asrErrorDetail = null,
                pendingAsrFailureReason = null
            )
        }
        if (autoStartGeneration) {
            generateClips(
                context = context,
                customProposals = lastPendingCustomProposals,
                customSourceLabel = lastPendingCustomLabel,
                overrideSubtitles = taggedParsed,
                allowContinueWithoutAsr = true,
                onFinished = onFinished
            )
        }
        return taggedParsed.size
    }

    fun retryAsrAndGenerate(context: Context, onFinished: (List<ClipCandidate>) -> Unit = {}) {
        _state.update { it.copy(pendingAsrFailureReason = null, asrErrorDetail = null) }
        generateClips(
            context = context,
            customProposals = lastPendingCustomProposals,
            customSourceLabel = lastPendingCustomLabel,
            allowContinueWithoutAsr = false,
            onFinished = onFinished
        )
    }

    fun continueGenerationWithoutSubtitles(context: Context, onFinished: (List<ClipCandidate>) -> Unit = {}) {
        _state.update { it.copy(pendingAsrFailureReason = null) }
        generateClips(
            context = context,
            customProposals = lastPendingCustomProposals,
            customSourceLabel = lastPendingCustomLabel,
            allowContinueWithoutAsr = true,
            onFinished = onFinished
        )
    }

    fun dismissPendingTranslationFailure() {
        _state.update { it.copy(pendingTranslationFailureReason = null) }
    }

    fun retryTranslationAndGenerate(context: Context, onFinished: (List<ClipCandidate>) -> Unit = {}) {
        _state.update { it.copy(pendingTranslationFailureReason = null) }
        generateClips(
            context = context,
            customProposals = lastPendingCustomProposals,
            customSourceLabel = lastPendingCustomLabel,
            allowContinueWithoutTranslation = false,
            onFinished = onFinished
        )
    }

    fun continueGenerationWithoutTranslationSubtitles(context: Context, onFinished: (List<ClipCandidate>) -> Unit = {}) {
        _state.update { it.copy(pendingTranslationFailureReason = null) }
        generateClips(
            context = context,
            customProposals = lastPendingCustomProposals,
            customSourceLabel = lastPendingCustomLabel,
            allowContinueWithoutTranslation = true,
            onFinished = onFinished
        )
    }

    fun recordUsageEvent(ev: AiUsageEvent) {
        _state.update { s -> s.copy(aiUsageEvents = (listOf(ev) + s.aiUsageEvents).take(40)) }
    }

    fun loadSourceVideo(context: Context, uri: Uri) {
        initIfNeeded(context)
        if (_state.value.isBusy) {
            postToast("Önce devam eden işlemi tamamlayın veya iptal edin.")
            return
        }
        val appCtx = context.applicationContext
        scope.launch {
            _state.update {
                it.copy(
                    isBusy = true,
                    phaseMessage = "Kaynak video inceleniyor…",
                    errorMessage = null,
                    asrErrorDetail = null,
                    pendingAsrFailureReason = null,
                    pendingTranslationFailureReason = null,
                    burnedSubtitleRiskWarning = null,
                    detectedBurnedTextZone = MediaInspector.BurnedTextZone.NONE
                )
            }
            try {
                val meta = MediaInspector.stageAndInspect(appCtx, uri)
                val cfg = _state.value.config
                val warns = DeviceCapabilities.qualityWarningsForFormat(
                    sourceWidth = meta.displayWidth,
                    sourceHeight = meta.displayHeight,
                    sourceFps = meta.fps,
                    aspectRatios = cfg.outputAspectRatios,
                    targetRes = cfg.resolution,
                    targetFps = cfg.fps,
                    codec = cfg.videoCodec,
                    customW = cfg.customWidth,
                    customH = cfg.customHeight
                )
                val shortWarn = buildShortSourceWarning(meta, cfg)
                val burnedZone = runCatching {
                    MediaInspector.detectExistingBurnedTextZone(meta.localFilePath, meta.durationMs)
                }.getOrDefault(MediaInspector.BurnedTextZone.NONE)
                val burnedSubWarn = when (burnedZone) {
                    MediaInspector.BurnedTextZone.BOTTOM ->
                        "Kaynak videonun alt kısmında gömülü (yakılı) altyazı/yazı tespit edildi. Yeni altyazılar çakışmayı önlemek için otomatik olarak üstteki güvenli banda (Y=%66) kaydırılacak; dilerseniz konumu elle değiştirebilirsiniz."
                    MediaInspector.BurnedTextZone.TOP ->
                        "Kaynak videonun üst kısmında gömülü yazı tespit edildi. Üst konum seçiliyse yeni altyazılar çakışmaması için otomatik olarak alt güvenli banda taşınacak."
                    MediaInspector.BurnedTextZone.NONE -> null
                }
                val prevCount = JobHistoryStore.excludedRangesForSource(appCtx, meta.fingerprint).size
                val sameSource = _state.value.globalSubtitlesFingerprint == meta.fingerprint
                if (!sameSource && cachedShotIndex?.sourceFingerprint != meta.fingerprint) {
                    cachedShotIndex = null
                }
                if (cachedAudioAnalysis?.first != meta.fingerprint) {
                    cachedAudioAnalysis = null
                }
                observationCache.invalidateIfDifferentSource(meta.fingerprint)

                _state.update { s ->
                    s.copy(
                        source = meta,
                        // Strictly purge subtitles & analysis panel state when source changes so old video data NEVER leaks!
                        globalSubtitles = if (sameSource) s.globalSubtitles else emptyList(),
                        rawGlobalSubtitles = if (sameSource) s.rawGlobalSubtitles else emptyList(),
                        globalSubtitlesFingerprint = if (sameSource) s.globalSubtitlesFingerprint else "",
                        hasRealWordTimestamps = if (sameSource) s.hasRealWordTimestamps else false,
                        transcriptionInfo = if (sameSource) s.transcriptionInfo else null,
                        asrErrorDetail = null,
                        pendingAsrFailureReason = null,
                        pendingTranslationFailureReason = null,
                        burnedSubtitleRiskWarning = burnedSubWarn,
                        detectedBurnedTextZone = burnedZone,
                        detectedContentTypeLabel = if (sameSource) s.detectedContentTypeLabel else null,
                        webcamDetected = if (sameSource) s.webcamDetected else false,
                        webcamConfidence = if (sameSource) s.webcamConfidence else 0f,
                        contentConfidence = if (sameSource) s.contentConfidence else 0f,
                        analysisEngine = if (sameSource) s.analysisEngine else null,
                        asdBackendUsed = if (sameSource) s.asdBackendUsed else null,
                        analysisEvidenceSummary = if (sameSource) s.analysisEvidenceSummary else null,
                        detectedSpeakerCount = if (sameSource) s.detectedSpeakerCount else 0,
                        isBusy = false,
                        overallProgress = 0f,
                        warnings = warns,
                        shortSourceWarning = shortWarn,
                        previousClipCountForSource = prevCount,
                        phaseMessage = "Kaynak hazır: ${meta.displayName} (${formatSec(meta.durationMs)} · ${meta.displayWidth}×${meta.displayHeight} · ${"%.1f".format(meta.fps)} FPS)"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "loadSourceVideo failed", e)
                _state.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Video yüklenemedi: ${e.message}",
                        phaseMessage = "Video yükleme hatası."
                    )
                }
            }
        }
    }

    fun cancel(context: Context? = null) {
        activeJobSequence.incrementAndGet()
        activeOrchestrator?.cancelActiveCalls()
        activeOrchestrator = null
        com.ravnex.clip.modelcenter.LocalWhisperEngine.requestAbort()
        activeRenderEngine?.cancel()
        activeJob?.cancel()
        activeJob = null
        queueJob?.cancel()
        queueJob = null
        pendingReviewSession = null
        context?.let { ClipProcessingService.stop(it.applicationContext, null) }
        _state.update {
            it.copy(
                isBusy = false,
                isQueueRunning = false,
                sourceQueue = if (it.isQueueRunning) SourceQueueStateMachine.cancelRemaining(it.sourceQueue) else it.sourceQueue,
                pendingReviewCandidates = emptyList(),
                stageDetail = null,
                retryWaitReason = null,
                pendingAsrFailureReason = null,
                pendingTranslationFailureReason = null,
                phaseMessage = "İşlem iptal edildi. Tamamlanan kontrol noktaları korundu."
            )
        }
    }

    /** Called by ClipProcessingService.onTimeout() on Android 15/16 FGS timeout so checkpoint is preserved cleanly. */
    fun pauseForSystemTimeout(context: Context) {
        val appCtx = context.applicationContext
        DiagnosticLogStore.append(appCtx, "FGS", "Android foreground service timeout — pausing cleanly with checkpoint preserved.")
        activeJobSequence.incrementAndGet()
        activeOrchestrator?.cancelActiveCalls()
        activeOrchestrator = null
        activeRenderEngine?.cancel()
        activeJob?.cancel()
        activeJob = null
        _state.update {
            it.copy(
                isBusy = false,
                stageDetail = null,
                retryWaitReason = null,
                resumableCheckpoint = JobHistoryStore.loadResumableCheckpoint(appCtx),
                phaseMessage = "Android arka plan süre sınırı nedeniyle duraklatıldı. Kontrol noktası kaydedildi; kaldığınız yerden sürdürebilirsiniz."
            )
        }
    }

    /**
     * Runs the complete isolated V4.5 / V4.6 production pipeline.
     *  - Guarded by AtomicLong job sequence so cancelled/stale runs NEVER corrupt newer state.
     *  - Clip-scoped AI Turkish polish & 4-mode subtitle output (OFF / ORIGINAL / TARGET_ONLY / DUAL).
     *  - Explicit user choice on ASR or TARGET_ONLY translation failure (zero silent fallback).
     *  - Preserves previous job clips in [jobHistory] and never overwrites older jobs!
     */
    fun generateClips(
        context: Context,
        customProposals: List<AiHighlightProposal>? = null,
        customSourceLabel: String? = null,
        overrideSubtitles: List<SubtitleCue>? = null,
        allowContinueWithoutAsr: Boolean = false,
        allowContinueWithoutTranslation: Boolean = false,
        allowOutOfRangeShortSource: Boolean = false,
        skipCandidateReview: Boolean = false,
        onFinished: (List<ClipCandidate>) -> Unit = {}
    ) {
        initIfNeeded(context)
        val current = _state.value
        val src = current.source
        if (src == null) {
            postToast("Önce galeriden bir video seçin.")
            return
        }
        if (current.isBusy) {
            postToast("Klip üretimi zaten devam ediyor.")
            return
        }

        lastPendingCustomProposals = customProposals
        lastPendingCustomLabel = customSourceLabel

        val appCtx = context.applicationContext
        val cfg = retailConfig(current.config)
        val jobStartedMs = System.currentTimeMillis()
        val jobId = "job_${jobStartedMs}_${UUID.randomUUID().toString().take(6)}"
        val jobDir = JobHistoryStore.jobDir(appCtx, jobId)
        val clipsDir = File(jobDir, "clips").apply { mkdirs() }
        val coversDir = File(jobDir, "covers").apply { mkdirs() }
        val asrCheckpointDir = File(appCtx.filesDir, "ravnex_asr_checkpoints").apply { mkdirs() }
        val jobSeq = activeJobSequence.incrementAndGet()

        activeJob = scope.launch {
            val keyStore = ApiKeyStore(appCtx)
            val orchestrator = AIOrchestrator(
                keys = keyStore,
                qualityProfileOverride = { cfg.aiQualityProfile },
                onStatus = { statusMsg -> updateIfCurrent(jobSeq) { it.copy(activeProviderInfo = statusMsg) } },
                onRetryWait = { waitMsg ->
                    updateIfCurrent(jobSeq) { it.copy(retryWaitReason = waitMsg) }
                    if (waitMsg != null) {
                        val curState = _state.value
                        ClipProcessingService.update(
                            appCtx,
                            curState.phaseMessage,
                            (curState.overallProgress * 100).toInt(),
                            subText = waitMsg
                        )
                    }
                },
                onUsageEvent = { ev -> recordUsageEvent(ev) }
            )
            activeOrchestrator = orchestrator
            val cropEngine = SmartCropEngine(appCtx)
            val activeRatios = cfg.outputAspectRatios.distinct().ifEmpty { listOf(VideoAspectRatio.VERTICAL_9_16) }
            val runWarnings = DeviceCapabilities.qualityWarningsForFormat(
                sourceWidth = src.displayWidth,
                sourceHeight = src.displayHeight,
                sourceFps = src.fps,
                aspectRatios = activeRatios,
                targetRes = cfg.resolution,
                targetFps = cfg.fps,
                codec = cfg.videoCodec,
                customW = cfg.customWidth,
                customH = cfg.customHeight
            ).toMutableList()
            current.burnedSubtitleRiskWarning?.let { runWarnings += it }

            // Low-storage preflight safety check (protects phone storage before multi-format export)
            val freeMb = availableStorageMb(appCtx.filesDir)
            if (freeMb in 0L..29L) {
                val msg = "Cihazda yeterli boş depolama alanı yok (${freeMb} MB kaldı). En az 100 MB yer açıp tekrar deneyin."
                updateIfCurrent(jobSeq) { it.copy(isBusy = false, errorMessage = msg, phaseMessage = "Depolama alanı yetersiz.") }
                withContext(Dispatchers.Main) { onFinished(emptyList()) }
                return@launch
            } else if (freeMb in 30L..180L) {
                runWarnings += "Düşük boş depolama uyarısı: Yalnızca ${freeMb} MB boş alan kaldı; çoklu format üretiminde alan dolabilir."
            }

            if (cfg.renderEngine != RenderEngineMode.RAVNEX_LOCAL) {
                if (!keyStore.hasExternalUploadConsent()) {
                    runWarnings += "Harici bulut motoru için gizlilik/yükleme onayı verilmedi; yerel RAVNEX GPU motoru kullanılıyor."
                } else {
                    runWarnings += "Bulut motoru yapılandırılmadıysa veya yanıt vermezse yerel RAVNEX GPU motoru otomatik devralır."
                }
            }

            com.ravnex.clip.director.LayoutPolicy.describeConflictWarningTr(cfg.cropMode, cfg.cropSettings)?.let { runWarnings += it }

            ClipProcessingService.start(appCtx, "İş başlatıldı ($jobId)…", "AI Profili: ${cfg.aiQualityProfile.labelTr}")
            updateIfCurrent(jobSeq) {
                it.copy(
                    isBusy = true,
                    activeJobId = jobId,
                    clips = emptyList(),
                    overallProgress = 0.03f,
                    jobStartedAtMs = jobStartedMs,
                    stageDetail = "Hazırlık · AI Profili: ${cfg.aiQualityProfile.labelTr}",
                    retryWaitReason = null,
                    lastCheckpointLabel = null,
                    errorMessage = null,
                    asrErrorDetail = null,
                    pendingAsrFailureReason = null,
                    pendingTranslationFailureReason = null,
                    detectedContentTypeLabel = null,
                    webcamDetected = false,
                    webcamConfidence = 0f,
                    contentConfidence = 0f,
                    analysisEngine = null,
                    asdBackendUsed = null,
                    analysisEvidenceSummary = null,
                    detectedSpeakerCount = 0,
                    warnings = runWarnings.distinct(),
                    phaseMessage = "Başlatılıyor ($jobId)…"
                )
            }

            try {
                // Step 1: Source-fingerprinted Resilient Chunked ASR (shared across ALL output aspect ratios!)
                // V4.9 P0: Always start each run from IMMUTABLE rawGlobalSubtitles so prior runs' polish/translation
                // NEVER mutates or contaminates subsequent runs on the same video!
                val initialRaw = when {
                    overrideSubtitles != null -> com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                        cues = SubtitleParser.enforceNonOverlapping(overrideSubtitles),
                        sourceFingerprint = src.fingerprint,
                        chunkIndex = 0
                    )
                    current.globalSubtitlesFingerprint == src.fingerprint && current.rawGlobalSubtitles.isNotEmpty() ->
                        SubtitleParser.enforceNonOverlapping(current.rawGlobalSubtitles)
                    current.globalSubtitlesFingerprint == src.fingerprint && current.globalSubtitles.isNotEmpty() ->
                        com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                            cues = SubtitleParser.enforceNonOverlapping(current.globalSubtitles),
                            sourceFingerprint = src.fingerprint,
                            chunkIndex = 0
                        )
                    else -> emptyList()
                }
                var immutableRawCues = initialRaw
                var globalCues = initialRaw
                var trInfo = if (current.globalSubtitlesFingerprint == src.fingerprint) current.transcriptionInfo else null
                var hasRealWordTiming = if (current.globalSubtitlesFingerprint == src.fingerprint) current.hasRealWordTimestamps else globalCues.any { it.hasRealWordTimestamps }
                var asrErr: String? = null

                if (overrideSubtitles == null && src.hasAudio && globalCues.isEmpty()) {
                    if (cfg.subtitleStyle.enabled) {
                        if (allowContinueWithoutAsr) {
                            runWarnings += "Kullanıcı seçimiyle otomatik altyazı atlandı; klipler altyazısız üretiliyor."
                        } else {
                            val asrPipeline = AsrPipeline(orchestrator, com.ravnex.clip.modelcenter.ModelCenterCatalog.modelStorageDir(appCtx))
                            val asrRes = asrPipeline.transcribeWithCheckpoints(
                                sourcePath = src.localFilePath,
                                sourceFingerprint = src.fingerprint,
                                durationMs = src.durationMs,
                                language = cfg.speechLanguage,
                                checkpointDir = asrCheckpointDir
                            ) { msg, p ->
                                updatePhase(appCtx, jobSeq, msg, 0.05f + p * 0.13f, stageDetail = msg)
                            }

                            if (asrRes.success && asrRes.cues.isNotEmpty()) {
                                immutableRawCues = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                                    cues = SubtitleParser.enforceNonOverlapping(asrRes.cues),
                                    sourceFingerprint = src.fingerprint,
                                    chunkIndex = 0
                                )
                                globalCues = immutableRawCues
                                hasRealWordTiming = asrRes.hasRealWordTimestamps
                                val wordTag = if (hasRealWordTiming) "Gerçek kelime zamanlı" else "Satır zamanlı (tahmini kelime vurgusu)"
                                trInfo = "${asrRes.providerName ?: "ASR"} · ${asrRes.modelName ?: ""} (${globalCues.size} satır · ${asrRes.succeededChunks}/${asrRes.totalChunks} parça · $wordTag)"
                                asrErr = asrRes.errorDetail
                                if (asrErr != null) runWarnings += asrErr
                                if (asrRes.failedChunkRangesTr.isNotEmpty()) {
                                    runWarnings += "Başarısız ses parçaları: ${asrRes.failedChunkRangesTr.joinToString(", ")}"
                                }

                                updateIfCurrent(jobSeq) {
                                    it.copy(
                                        globalSubtitles = globalCues,
                                        rawGlobalSubtitles = immutableRawCues,
                                        globalSubtitlesFingerprint = src.fingerprint,
                                        hasRealWordTimestamps = hasRealWordTiming,
                                        transcriptionInfo = trInfo,
                                        asrErrorDetail = asrErr,
                                        lastCheckpointLabel = "ASR tamamlandı (${globalCues.size} satır)"
                                    )
                                }
                            } else {
                                asrErr = asrRes.errorDetail ?: "Otomatik konuşma tanıma başarısız oldu veya konuşma algılanamadı."
                                DiagnosticLogStore.append(appCtx, "ASR", "ASR failed: $asrErr")
                                ClipProcessingService.stop(appCtx, null)
                                updateIfCurrent(jobSeq) {
                                    it.copy(
                                        isBusy = false,
                                        overallProgress = 0f,
                                        stageDetail = null,
                                        retryWaitReason = null,
                                        asrErrorDetail = asrErr,
                                        pendingAsrFailureReason = asrErr,
                                        transcriptionInfo = "Altyazı başarısız — onay bekleniyor",
                                        phaseMessage = "Altyazı oluşturulamadı. Tekrar deneyebilir, SRT içe aktarabilir veya altyazısız devam edebilirsiniz."
                                    )
                                }
                                return@launch
                            }
                        }
                    } else if (!allowContinueWithoutAsr && (orchestrator.hasAnyProviderFor(Task.TRANSCRIPTION) || com.ravnex.clip.modelcenter.LocalWhisperEngine.isReadyForInference(appCtx))) {
                        // Subtitle OFF: attempt lightweight non-blocking ASR ONLY for semantic clip selection & SEO (never blocks!)
                        runCatching {
                            val asrPipeline = AsrPipeline(orchestrator, com.ravnex.clip.modelcenter.ModelCenterCatalog.modelStorageDir(appCtx))
                            val asrRes = asrPipeline.transcribeWithCheckpoints(
                                sourcePath = src.localFilePath,
                                sourceFingerprint = src.fingerprint,
                                durationMs = src.durationMs,
                                language = cfg.speechLanguage,
                                checkpointDir = asrCheckpointDir
                            ) { msg, p ->
                                updatePhase(appCtx, jobSeq, "Anlam analizi için konuşma okunuyor (altyazı kapalı)…", 0.05f + p * 0.10f, stageDetail = msg)
                            }
                            if (asrRes.success && asrRes.cues.isNotEmpty()) {
                                immutableRawCues = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.assignStableCueIds(
                                    cues = SubtitleParser.enforceNonOverlapping(asrRes.cues),
                                    sourceFingerprint = src.fingerprint,
                                    chunkIndex = 0
                                )
                                globalCues = immutableRawCues
                                hasRealWordTiming = asrRes.hasRealWordTimestamps
                                trInfo = "Anlam analizi transkripti alındı (${globalCues.size} satır · Altyazı çıkışı KAPALI)"
                                updateIfCurrent(jobSeq) {
                                    it.copy(
                                        globalSubtitles = globalCues,
                                        rawGlobalSubtitles = immutableRawCues,
                                        globalSubtitlesFingerprint = src.fingerprint,
                                        hasRealWordTimestamps = hasRealWordTiming,
                                        transcriptionInfo = trInfo
                                    )
                                }
                            }
                        }.onFailure { err ->
                            DiagnosticLogStore.append(appCtx, "ASR", "Optional transcript analysis skipped (Subtitle OFF): ${err.message}")
                        }
                    }
                } else if (overrideSubtitles != null) {
                    hasRealWordTiming = globalCues.any { it.hasRealWordTimestamps }
                    trInfo = "İçe aktarılan / Test altyazısı (${globalCues.size} satır)"
                    updateIfCurrent(jobSeq) {
                        it.copy(
                            globalSubtitles = globalCues,
                            rawGlobalSubtitles = immutableRawCues,
                            globalSubtitlesFingerprint = src.fingerprint,
                            hasRealWordTimestamps = hasRealWordTiming,
                            transcriptionInfo = trInfo
                        )
                    }
                }

                // Step 2: Burned-text collision guard + Full-Video Highlight Selection FIRST!
                // Selecting clips BEFORE optional polish & translation avoids polishing 900+ unused cues!
                val (safeBurnedStyle, burnedShiftNote) = com.ravnex.clip.subtitle.SubtitleLayoutMath.resolveBurnedTextSafeStyle(
                    cfg.subtitleStyle,
                    current.detectedBurnedTextZone
                )
                var effectiveSubStyle = safeBurnedStyle
                if (burnedShiftNote != null) runWarnings += burnedShiftNote

                // V4.9+ Bug A fix: Run visual/OCR/webcam pre-analysis on AUTO AND explicit GAMING / GAMING_FACECAM / Webcam ON!
                val hasMatchingManualRoi = cfg.cropSettings.manualWebcamRoi != null &&
                    cfg.cropSettings.manualRoiSourceFingerprint.isNotBlank() &&
                    cfg.cropSettings.manualRoiSourceFingerprint == src.fingerprint
                val shouldRunVisualPreAnalysis = cfg.contentType == VideoContentType.AUTO ||
                    cfg.contentType == VideoContentType.GAMING ||
                    cfg.cropMode == com.ravnex.clip.model.CropMode.GAMING_FACECAM ||
                    cfg.cropSettings.gamingWebcamPreference == com.ravnex.clip.model.GamingWebcamPreference.ON
                val visualPreAnalysis = if (shouldRunVisualPreAnalysis) {
                    updatePhase(appCtx, jobSeq, "Video türü, oyun alanı ve kamera görsel olarak analiz ediliyor…", 0.198f)
                    cropEngine.preAnalyzeSource(
                        sourcePath = src.localFilePath,
                        durationMs = src.durationMs,
                        cues = globalCues,
                        explicitOverride = cfg.contentType
                    )
                } else null
                val visualClassification = visualPreAnalysis?.classification
                val effectiveContentType = if (cfg.contentType != VideoContentType.AUTO) {
                    cfg.contentType
                } else if (visualClassification != null && !visualClassification.isLowConfidence) {
                    visualClassification.resolvedUiContentType
                } else {
                    // Uncertain visual evidence must not force a filename-only gaming classification.
                    VideoContentType.AUTO
                }
                if (visualClassification != null) {
                    runWarnings += visualClassification.evidenceSummaryTr
                    val camConf = if (hasMatchingManualRoi) 0.99f else (visualClassification.webcamRoi?.confidence ?: 0f)
                    val hasCam = hasMatchingManualRoi || (visualClassification.webcamRoi != null && camConf >= 0.48f)
                    val summaryWithManual = if (hasMatchingManualRoi) {
                        "${visualClassification.evidenceSummaryTr} · Manuel Webcam ROI aktif ✓"
                    } else visualClassification.evidenceSummaryTr
                    updateIfCurrent(jobSeq) { st ->
                        st.copy(
                            detectedContentTypeLabel = if (cfg.contentType != VideoContentType.AUTO) {
                                "${cfg.contentType.labelTr} (manuel · görsel doğrulandı)"
                            } else visualClassification.category.labelTr,
                            webcamDetected = hasCam,
                            webcamConfidence = camConf,
                            contentConfidence = visualClassification.confidence,
                            analysisEngine = "Visual+OCR+Audio Pre-Analysis (yerel)",
                            asdBackendUsed = com.ravnex.clip.ml.LrAsdOnnxEngine.statusSummary(),
                            analysisEvidenceSummary = summaryWithManual,
                            detectedSpeakerCount = visualClassification.detectedSpeakerCount
                        )
                    }
                } else if (cfg.contentType != VideoContentType.AUTO) {
                    val label = when (cfg.contentType) {
                        VideoContentType.GAMING -> "Oyun / Oynanış (manuel)"
                        VideoContentType.PODCAST_INTERVIEW -> "Podcast / Röportaj (manuel)"
                        VideoContentType.ENTERTAINMENT_MULTI -> "Eğlence / Çok Kişili (manuel)"
                        VideoContentType.EDUCATION -> "Eğitim / Ekran Kaydı (manuel)"
                        VideoContentType.VLOG -> "Vlog / Tek Konuşmacı (manuel)"
                        else -> "Otomatik / Karma (belirsiz)"
                    }
                    updateIfCurrent(jobSeq) { st ->
                        st.copy(
                            detectedContentTypeLabel = label,
                            webcamDetected = hasMatchingManualRoi,
                            webcamConfidence = if (hasMatchingManualRoi) 0.99f else 0f,
                            contentConfidence = 0f,
                            analysisEngine = "Manuel içerik türü seçimi",
                            asdBackendUsed = com.ravnex.clip.ml.LrAsdOnnxEngine.statusSummary(),
                            analysisEvidenceSummary = if (hasMatchingManualRoi) {
                                "Manuel içerik türü + Manuel Webcam ROI aktif ✓"
                            } else {
                                "Kullanıcı tarafından manuel içerik türü seçildi; görsel ön analiz gerekmedi."
                            },
                            detectedSpeakerCount = 0
                        )
                    }
                }
                val excludedRanges = if (cfg.excludePreviousClips && customProposals.isNullOrEmpty()) {
                    JobHistoryStore.excludedRangesForSource(appCtx, src.fingerprint)
                } else emptyList()

                if (excludedRanges.isNotEmpty()) {
                    runWarnings += "Önceki üretimlerden ${excludedRanges.size} klip aralığı hariç tutularak yeni bölümler aranıyor."
                }

                val effectiveMinSec = if (cfg.autoIdealDuration) {
                    if (cfg.targetPlatform == TargetPlatform.YOUTUBE_LANDSCAPE) 20 else 15
                } else cfg.minDurationSec
                val effectiveMaxSec = if (cfg.autoIdealDuration) {
                    if (cfg.targetPlatform == TargetPlatform.YOUTUBE_LANDSCAPE) 90 else 58
                } else cfg.maxDurationSec

                updatePhase(appCtx, jobSeq, "Tüm video analiz edilerek anlamlı klipler seçiliyor (${effectiveContentType.labelTr})…", 0.20f)
                var sharedAudio: AudioAnalysisResult? = null
                val reusableShotIndex = cachedShotIndex?.takeIf { it.sourceFingerprint == src.fingerprint }
                var baseHighlights: List<ClipCandidate> = if (!customProposals.isNullOrEmpty()) {
                    val validatedCustom = ClipBoundaryValidator.validateBatch(
                        candidates = customProposals.map { p ->
                            CandidateInterval(
                                title = p.title,
                                startMs = p.startMs,
                                endMs = p.endMs,
                                score = p.score,
                                reason = p.reason,
                                source = customSourceLabel ?: "Manuel Abonelik Köprüsü",
                                hookType = p.hookType
                            )
                        },
                        sourceDurationMs = src.durationMs,
                        minSec = 3,
                        maxSec = 3600,
                        requestedCount = customProposals.size.coerceAtMost(20),
                        excludedRanges = emptyList(),
                        allowOutOfRangeShortSource = true
                    ).valid
                    validatedCustom.mapIndexed { idx, p ->
                        ClipCandidate(
                            jobId = jobId,
                            sourceFingerprint = src.fingerprint,
                            sourceDisplayName = src.displayName,
                            index = idx + 1,
                            title = p.title,
                            startMs = p.startMs,
                            endMs = p.endMs,
                            score = p.score,
                            reason = p.reason,
                            selectionSource = p.source,
                            cropMode = cfg.cropMode,
                            resolvedCropMode = cfg.cropMode,
                            manualFocusX = cfg.manualFocusX,
                            manualFocusY = cfg.manualFocusY,
                            manualZoom = cfg.manualZoom,
                            subtitles = SubtitleParser.sliceForClip(globalCues, p.startMs, p.endMs),
                            subtitleStyle = effectiveSubStyle
                        )
                    }
                } else {
                    val analyzer = HighlightAnalyzer(orchestrator)
                    val reusableAudio = cachedAudioAnalysis?.takeIf { it.first == src.fingerprint }?.second
                    val outcome = analyzer.analyzeAndSelectWithAudio(
                        jobId = jobId,
                        sourcePath = src.localFilePath,
                        sourceFingerprint = src.fingerprint,
                        sourceDisplayName = src.displayName,
                        durationMs = src.durationMs,
                        minSec = effectiveMinSec,
                        maxSec = effectiveMaxSec,
                        requestedCount = cfg.clipCount,
                        globalCues = globalCues,
                        excludedRanges = excludedRanges,
                        defaultCropMode = cfg.cropMode,
                        manualFocusX = cfg.manualFocusX,
                        manualFocusY = cfg.manualFocusY,
                        manualZoom = cfg.manualZoom,
                        subtitleStyle = effectiveSubStyle,
                        contentType = effectiveContentType,
                        allowOutOfRangeShortSource = allowOutOfRangeShortSource,
                        precomputedShotIndex = reusableShotIndex,
                        visualPreAnalysis = visualPreAnalysis,
                        allowCloudVideoUpload = cfg.allowCloudVideoUpload,
                        workDir = appCtx.cacheDir,
                        selectionStrategy = cfg.clipSelectionStrategy,
                        precomputedAudio = reusableAudio,
                        mergeAdjacentRelatedClips = cfg.mergeAdjacentRelatedClips,
                        isCancelled = { !isCurrentJob(jobSeq) },
                        onProgress = { frac, detail, indet ->
                            val mapped = (0.22f + frac.coerceIn(0f, 1f) * 0.15f).coerceIn(0.22f, 0.37f)
                            val stageName = when {
                                frac < 0.26f -> PipelineStage.AUDIO_ENERGY.labelTr
                                frac < 0.58f -> PipelineStage.SHOT_INDEX.labelTr
                                else -> PipelineStage.HIGHLIGHT_SELECTION.labelTr
                            }
                            updatePhase(
                                appCtx,
                                jobSeq,
                                detail.ifBlank { stageName },
                                mapped,
                                stageDetail = detail,
                                activeStageName = stageName,
                                isIndeterminate = indet
                            )
                        }
                    ) { msg ->
                        updateIfCurrent(jobSeq) { it.copy(phaseMessage = msg, stageDetail = msg) }
                    }
                    val rawAudio = outcome.audioAnalysis
                    val sileroFile = com.ravnex.clip.modelcenter.ModelCenterCatalog.sileroVadFileIfInstalled(appCtx)
                    val refinedAudio = if (rawAudio != null && sileroFile != null) {
                        com.ravnex.clip.modelcenter.OnDeviceAudioVad.refineAudioFromSourceIfInstalled(
                            sourcePath = src.localFilePath,
                            durationMs = src.durationMs,
                            base = rawAudio,
                            sileroModelFile = sileroFile
                        )
                    } else rawAudio
                    sharedAudio = refinedAudio
                    refinedAudio?.let {
                        cachedAudioAnalysis = src.fingerprint to it
                        com.ravnex.clip.storage.DiagnosticLogStore.record(
                            appCtx,
                            "VAD_ENGINE",
                            "backend=${it.vadBackend} pauses=${it.pauseTimestampsMs.size} speech=${it.hasSpeechEnergy}"
                        )
                    }
                    outcome.sourceShotIndex?.let { cachedShotIndex = it }
                    outcome.clips
                }

                if (baseHighlights.isEmpty()) {
                    val reason = if (src.durationMs < effectiveMinSec * 1000L) {
                        "Kaynak video (${"%.1f".format(src.durationMs / 1000.0)} sn), seçili minimum klip süresinden (${effectiveMinSec} sn) kısa. Min süreyi düşürün veya kısa kaynak onayını kullanın."
                    } else {
                        "Hariç tutulan aralıklar ve süre kısıtları nedeniyle yeni çakışmayan klip bölümü kalmadı. 'Önceki klipleri hariç tut' seçeneğini kapatabilirsiniz."
                    }
                    ClipProcessingService.stop(appCtx, null)
                    updateIfCurrent(jobSeq) {
                        it.copy(
                            isBusy = false,
                            overallProgress = 0f,
                            stageDetail = null,
                            retryWaitReason = null,
                            errorMessage = reason,
                            warnings = (runWarnings + reason).distinct(),
                            phaseMessage = "Uygun klip aralığı bulunamadı."
                        )
                    }
                    withContext(Dispatchers.Main) { onFinished(emptyList()) }
                    return@launch
                }

                if (baseHighlights.size < cfg.clipCount) {
                    runWarnings += "Kaynak süre/hariç tutma koşulları nedeniyle istenen ${cfg.clipCount} yerine ${baseHighlights.size} benzersiz klip seçilebildi (zorla tekrar doldurulmadı)."
                }

                // V4.8 P0: Acoustic Speech-Onset Subtitle Timing Alignment (fixes early first-word / leading-silence ghost text!).
                // Reuses the already-computed 50 ms RMS envelope (zero extra decode pass), preserving accurate post-onset
                // words untouched and updating SRT/VTT, preview, and burned MP4 from ONE single source of truth.
                val audioForTiming = sharedAudio ?: cachedAudioAnalysis?.takeIf { it.first == src.fingerprint }?.second
                if (globalCues.isNotEmpty() && audioForTiming != null && audioForTiming.rmsEnvelope.isNotEmpty()) {
                    val timingReport = com.ravnex.clip.subtitle.SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(
                        cues = globalCues,
                        rmsEnvelope = audioForTiming.rmsEnvelope,
                        windowMs = audioForTiming.windowMs,
                        maxTimelineMs = src.durationMs,
                        hasAudioSpeechEnergy = audioForTiming.hasSpeechEnergy
                    )
                    if (timingReport.hadAdjustments || timingReport.uncertainLowVadCuesPreserved > 0) {
                        globalCues = timingReport.cues
                        baseHighlights = baseHighlights.map { h ->
                            h.copy(subtitles = SubtitleParser.sliceForClip(globalCues, h.startMs, h.endMs))
                        }
                        if (timingReport.summaryTr.isNotBlank()) {
                            trInfo = "${trInfo.orEmpty()} · ${timingReport.summaryTr}".trim(' ', '·')
                            com.ravnex.clip.storage.DiagnosticLogStore.record(
                                appCtx,
                                "SUBTITLE_TIMING",
                                timingReport.summaryTr
                            )
                        }
                        updateIfCurrent(jobSeq) {
                            it.copy(
                                globalSubtitles = globalCues,
                                globalSubtitlesFingerprint = src.fingerprint,
                                transcriptionInfo = trInfo
                            )
                        }
                    }
                }

                // Step 3 (Clip-Scoped 4-Mode Subtitle Processing):
                // Strictly respects SubtitleOutputMode (OFF / ORIGINAL_ONLY / TARGET_ONLY / DUAL_BILINGUAL):
                //  - OFF: burns ZERO subtitles, skips polish & translation, leaves globalCues only for highlight/SEO.
                //  - ORIGINAL_ONLY: runs offline disambiguation + optional Turkish polish; skips translation completely.
                //  - TARGET_ONLY: runs disambiguation + translation with proper-noun shielding; NEVER silently falls back
                //    to original language if translation fails (pauses with explicit user choice)!
                //  - DUAL_BILINGUAL: runs disambiguation + translation; deduplicates identical lines cleanly.
                val subOutputMode = cfg.subtitleOutputMode
                if (subOutputMode == com.ravnex.clip.model.SubtitleOutputMode.OFF) {
                    effectiveSubStyle = effectiveSubStyle.copy(enabled = false)
                    baseHighlights = baseHighlights.map { it.copy(subtitleStyle = effectiveSubStyle) }
                } else if (globalCues.isNotEmpty() && baseHighlights.isNotEmpty()) {
                    val selectedIndices = globalCues.indices.filter { idx ->
                        val q = globalCues[idx]
                        baseHighlights.any { clip -> q.endMs > clip.startMs && q.startMs < clip.endMs }
                    }
                    if (selectedIndices.isNotEmpty()) {
                        val customGlossary = com.ravnex.clip.subtitle.SubtitleContextDisambiguator
                            .parseCustomGlossary(cfg.customGlossaryText)
                        val ocrTerms = visualPreAnalysis?.classification?.ocrSummary?.glossaryTerms.orEmpty()
                        var scopedCues = selectedIndices.map { globalCues[it] }
                        var cuesModified = false

                        val (disambigCues, disambigFixes) = com.ravnex.clip.subtitle.SubtitleContextDisambiguator
                            .disambiguateCues(
                                cues = scopedCues,
                                customGlossary = customGlossary,
                                ocrContextTerms = ocrTerms
                            )
                        if (disambigFixes > 0) {
                            scopedCues = disambigCues
                            cuesModified = true
                            trInfo = "${trInfo.orEmpty()} · Bağlam terim koruması: $disambigFixes düzeltme".trim(' ', '·')
                        }

                        if (cfg.polishTurkishSubtitlesWithAi && (cfg.speechLanguage == "auto" || cfg.speechLanguage == "tr")) {
                            updatePhase(
                                appCtx,
                                jobSeq,
                                "Seçilen ${baseHighlights.size} klibin Türkçe imlası kontrol ediliyor (${scopedCues.size}/${globalCues.size} satır)…",
                                0.25f,
                                stageDetail = "Klip kapsamlı imla kontrolü (${scopedCues.size} satır)"
                            )
                            // V4.9 P0: AIOrchestrator hashes full src.fingerprint + EVERY scoped cue (id, start, end, text)
                            // + glossary + OCR terms with SHA-256 -> eliminates V4.8 48-char truncation & clip-set collision!
                            val polishOut = orchestrator.polishTurkishSubtitlesResilient(
                                cues = scopedCues,
                                checkpointDir = asrCheckpointDir,
                                cacheKey = src.fingerprint,
                                maxTotalBudgetMs = 45_000L,
                                customGlossaryText = cfg.customGlossaryText,
                                ocrTerms = ocrTerms
                            ) { prog ->
                                val frac = prog.completedBatches.toFloat() / prog.totalBatches.coerceAtLeast(1)
                                val elapsedSec = (prog.elapsedMs / 1000L).coerceAtLeast(0L)
                                val detail = "İmla paketi ${prog.completedBatches}/${prog.totalBatches} · ${prog.completedCues}/${prog.totalCues} satır · ${prog.activeModel ?: "AI"} · ${elapsedSec} sn"
                                updatePhase(appCtx, jobSeq, "Türkçe imla kontrolü (${prog.completedBatches}/${prog.totalBatches})…", 0.25f + frac * 0.025f, stageDetail = detail)
                            }
                            scopedCues = com.ravnex.clip.subtitle.SubtitleContextDisambiguator
                                .disambiguateCues(
                                    cues = polishOut.cues,
                                    customGlossary = customGlossary,
                                    ocrContextTerms = ocrTerms
                                ).first
                            cuesModified = true
                            polishOut.result?.let { pr ->
                                trInfo = "${trInfo.orEmpty()} · İmla: ${pr.provider.displayName} (${polishOut.polishedBatchCount}/${polishOut.totalBatchCount} paket)".trim(' ', '·')
                            }
                            polishOut.skippedReason?.let { skip -> runWarnings += skip }
                        }

                        if (cfg.speechLanguage == "auto" || cfg.speechLanguage == "tr") {
                            val orthoReport = com.ravnex.clip.subtitle.TurkishOrthographyEngine.applyToCues(
                                cues = scopedCues,
                                mode = com.ravnex.clip.subtitle.TurkishSubtitleMode.FAITHFUL_SPOKEN,
                                customGlossary = customGlossary,
                                restoreTerminalPunctuation = true
                            )
                            if (orthoReport.correctedCueCount > 0) {
                                scopedCues = orthoReport.cues
                                cuesModified = true
                                trInfo = "${trInfo.orEmpty()} · TDK yazım: ${orthoReport.correctedCueCount} satır".trim(' ', '·')
                            }
                        }

                        val needsTranslation = subOutputMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY ||
                            subOutputMode == com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL

                        if (needsTranslation) {
                            if (cfg.translateTo == LanguageOption.NONE) {
                                if (subOutputMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY) {
                                    if (!allowContinueWithoutTranslation) {
                                        val trErr = "Yalnızca Hedef Dil modu seçili ancak hedef dil belirlenmemiş. Lütfen bir hedef dil seçin veya altyazısız devam edin."
                                        ClipProcessingService.stop(appCtx, null)
                                        updateIfCurrent(jobSeq) {
                                            it.copy(
                                                isBusy = false,
                                                overallProgress = 0f,
                                                stageDetail = null,
                                                retryWaitReason = null,
                                                pendingTranslationFailureReason = trErr,
                                                phaseMessage = "Hedef dil seçilmeden Yalnızca Hedef Dil üretilemez."
                                            )
                                        }
                                        return@launch
                                    } else {
                                        effectiveSubStyle = effectiveSubStyle.copy(enabled = false)
                                        runWarnings += "Hedef dil seçilmediği için kullanıcı onayıyla altyazısız devam edildi."
                                    }
                                } else {
                                    effectiveSubStyle = effectiveSubStyle.copy(translationMode = TranslationDisplayMode.ORIGINAL_ONLY)
                                    runWarnings += "Çift Dil seçili ancak hedef dil belirlenmediği için yalnızca orijinal dil gösterilecek."
                                }
                            } else {
                                updatePhase(
                                    appCtx,
                                    jobSeq,
                                    "Seçilen klipler ${cfg.translateTo.labelTr} diline çevriliyor (${scopedCues.size} satır)…",
                                    0.275f,
                                    stageDetail = "${cfg.translateTo.nativeLabel} (${scopedCues.size} satır)"
                                )
                                val trOutcome = translateCuesResilient(
                                    cues = scopedCues,
                                    targetLang = cfg.translateTo,
                                    sourceLang = cfg.speechLanguage,
                                    orchestrator = orchestrator,
                                    customGlossaryText = cfg.customGlossaryText,
                                    ocrTerms = ocrTerms
                                ) { st ->
                                    updatePhase(appCtx, jobSeq, st, 0.285f, stageDetail = st)
                                }
                                if (trOutcome.succeeded) {
                                    scopedCues = trOutcome.cues
                                    cuesModified = true
                                    trOutcome.providerLabel?.let { lbl ->
                                        trInfo = "${trInfo.orEmpty()} · Çeviri (${cfg.translateTo.labelTr}): $lbl".trim(' ', '·')
                                    }
                                    if (trOutcome.sameLanguageDetected) {
                                        runWarnings += "Kaynak ve hedef dil aynı (${cfg.translateTo.labelTr}); çift satır tekrarı otomatik engellendi."
                                    }
                                } else {
                                    val trErr = trOutcome.failureReason ?: "${cfg.translateTo.labelTr} çevirisi tamamlanamadı."
                                    DiagnosticLogStore.append(appCtx, "TRANSLATE", "Translation failed ($subOutputMode -> ${cfg.translateTo.code}): $trErr")
                                    if (subOutputMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY) {
                                        if (!allowContinueWithoutTranslation) {
                                            ClipProcessingService.stop(appCtx, null)
                                            updateIfCurrent(jobSeq) {
                                                it.copy(
                                                    isBusy = false,
                                                    overallProgress = 0f,
                                                    stageDetail = null,
                                                    retryWaitReason = null,
                                                    pendingTranslationFailureReason = trErr,
                                                    phaseMessage = "Hedef dil çevirisi başarısız oldu. Tekrar deneyebilir veya altyazısız devam edebilirsiniz."
                                                )
                                            }
                                            return@launch
                                        } else {
                                            // User explicitly chose to continue without translation -> NEVER leak original language!
                                            effectiveSubStyle = effectiveSubStyle.copy(enabled = false)
                                            runWarnings += "Kullanıcı onayıyla çeviri atlandı; orijinal dil sızmaması için klipler altyazısız üretiliyor."
                                        }
                                    } else {
                                        effectiveSubStyle = effectiveSubStyle.copy(translationMode = TranslationDisplayMode.ORIGINAL_ONLY)
                                        runWarnings += "Çeviri başarısız oldu ($trErr); çift dil yerine yalnızca orijinal altyazı yakılacak."
                                    }
                                }
                            }
                        } else {
                            // ORIGINAL_ONLY strictly preserves ORIGINAL_ONLY (never hijacked into DUAL_BILINGUAL!)
                            effectiveSubStyle = effectiveSubStyle.copy(
                                enabled = true,
                                translationMode = TranslationDisplayMode.ORIGINAL_ONLY
                            )
                        }

                        if (cuesModified) {
                            // V4.9 P0: Merge transformed cues STRICTLY by stable cue.id (NEVER positional list index!)
                            // and NEVER mutate immutableRawCues!
                            val mergedGlobal = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.mergeScopedCuesById(
                                baseGlobalCues = globalCues,
                                updatedScopedCues = scopedCues
                            )
                            globalCues = SubtitleParser.enforceNonOverlapping(mergedGlobal)
                            baseHighlights = baseHighlights.map { h ->
                                h.copy(
                                    subtitles = SubtitleParser.sliceForClip(globalCues, h.startMs, h.endMs),
                                    subtitleStyle = effectiveSubStyle
                                )
                            }
                            updateIfCurrent(jobSeq) {
                                it.copy(
                                    globalSubtitles = globalCues,
                                    globalSubtitlesFingerprint = src.fingerprint,
                                    transcriptionInfo = trInfo
                                )
                            }
                        } else {
                            baseHighlights = baseHighlights.map { it.copy(subtitleStyle = effectiveSubStyle) }
                        }
                    }
                } else {
                    baseHighlights = baseHighlights.map { it.copy(subtitleStyle = effectiveSubStyle) }
                }

                // V4.6 §6.A: Apply decoupled Production Order (RECOMMENDED / CHRONOLOGICAL / SHUFFLED)
                // and optional source-scoped Part 1/2/3 numbering BEFORE multi-format aspect expansion!
                val orderSeed = com.ravnex.clip.ai.ClipOrderingEngine.defaultSeedForJob(jobStartedMs, src.fingerprint)
                val seriesId = if (cfg.seriesPartNumberingEnabled) {
                    com.ravnex.clip.ai.ClipOrderingEngine.buildSourceSeriesId(src.fingerprint, jobId)
                } else null
                baseHighlights = com.ravnex.clip.ai.ClipOrderingEngine.applyOrderAndPartNumbers(
                    clips = baseHighlights,
                    orderMode = cfg.clipOrderMode,
                    enablePartNumbering = cfg.seriesPartNumberingEnabled,
                    orderSeed = orderSeed,
                    seriesId = seriesId,
                    burnPartBadge = cfg.seriesPartNumberingEnabled && cfg.burnPartBadgeOnVideo
                )

                // Expand highlights across ALL selected output aspect ratios (shared ASR & highlights, distinct per-format outputs!)
                val expandedCandidates = mutableListOf<ClipCandidate>()
                for (highlight in baseHighlights) {
                    for (ratio in activeRatios) {
                        val (rawW, rawH) = cfg.resolution.resolveDimensions(
                            aspect = ratio,
                            srcDisplayW = src.displayWidth,
                            srcDisplayH = src.displayHeight,
                            customW = cfg.customWidth,
                            customH = cfg.customHeight
                        )
                        // If 21:9 or Custom exceeds hardware encoder limits, use aspect-preserving safe resolution & warn honestly!
                        val cap = DeviceCapabilities.checkSupportForDimensions(rawW, rawH, cfg.fps.fps, cfg.videoCodec)
                        val (finalW, finalH) = if (cap.support == SupportLevel.UNSUPPORTED && cap.suggestedSafeDimensions != null) {
                            val (sw, sh) = cap.suggestedSafeDimensions
                            runWarnings += "${ratio.shortLabel}: ${rawW}×${rawH} kodlayıcı sınırını aştığı için aynı oranı koruyan güvenli ${sw}×${sh} kullanıldı."
                            sw to sh
                        } else {
                            rawW to rawH
                        }
                        expandedCandidates += highlight.copy(
                            id = UUID.randomUUID().toString(),
                            aspectRatio = ratio,
                            outputWidth = finalW,
                            outputHeight = finalH
                        )
                    }
                }

                // V4.6 Optional Candidate Preview Before Render (default OFF so 1-tap production stays instant!)
                if (cfg.reviewCandidatesBeforeRender && !skipCandidateReview) {
                    pendingReviewSession = PendingReviewSession(
                        jobId = jobId,
                        source = src,
                        config = cfg.copy(contentType = effectiveContentType),
                        candidates = expandedCandidates.toList(),
                        clipsDir = clipsDir,
                        coversDir = coversDir,
                        sharedAudio = sharedAudio,
                        orderSeed = orderSeed,
                        seriesId = seriesId,
                        activeRatios = activeRatios,
                        onFinished = onFinished
                    )
                    ClipProcessingService.stop(appCtx, null)
                    updateIfCurrent(jobSeq) {
                        it.copy(
                            isBusy = false,
                            overallProgress = 0.29f,
                            stageDetail = null,
                            retryWaitReason = null,
                            pendingReviewCandidates = expandedCandidates.toList(),
                            warnings = runWarnings.distinct(),
                            phaseMessage = "${expandedCandidates.size} klip adayı hazır — render öncesi onaylayın veya istemediklerinizi çıkarın."
                        )
                    }
                    return@launch
                }

                updateIfCurrent(jobSeq) {
                    it.copy(
                        clips = expandedCandidates,
                        pendingReviewCandidates = emptyList(),
                        warnings = runWarnings.distinct(),
                        lastCheckpointLabel = "${expandedCandidates.size} klip planlandı"
                    )
                }

                // Step 4: Render each (clip × format) output with format-specific Smart Crop V4, Fixed-Size Subtitles & Cover!
                val finalClips = executeClipRenderLoop(
                    appCtx = appCtx,
                    jobSeq = jobSeq,
                    jobId = jobId,
                    src = src,
                    cfg = cfg.copy(contentType = effectiveContentType),
                    initialClips = expandedCandidates,
                    clipsDir = clipsDir,
                    coversDir = coversDir,
                    cropEngine = cropEngine,
                    orchestrator = orchestrator,
                    sharedAudio = sharedAudio,
                    orderSeed = orderSeed,
                    seriesId = seriesId
                )

                val okCount = finalClips.count { it.status == ClipStatus.READY }
                val jobRecord = JobRecord(
                    jobId = jobId,
                    createdAtMs = System.currentTimeMillis(),
                    sourceFingerprint = src.fingerprint,
                    sourceDisplayName = src.displayName,
                    sourceDurationMs = src.durationMs,
                    sourceResolution = "${src.displayWidth}×${src.displayHeight}",
                    sourceFps = src.fps,
                    platform = cfg.targetPlatform,
                    clips = finalClips,
                    completed = okCount > 0,
                    clipOrderMode = cfg.clipOrderMode,
                    orderSeed = orderSeed,
                    seriesPartNumberingEnabled = cfg.seriesPartNumberingEnabled,
                    seriesId = seriesId
                )
                JobHistoryStore.saveJobRecord(appCtx, jobRecord)
                if (okCount == finalClips.size) {
                    JobHistoryStore.clearCheckpoint(appCtx)
                }

                val updatedHistory = JobHistoryStore.loadHistory(appCtx)
                val prevCount = JobHistoryStore.excludedRangesForSource(appCtx, src.fingerprint).size
                val ratioTag = activeRatios.joinToString("+") { it.shortLabel }
                val totalElapsedMs = (System.currentTimeMillis() - _state.value.jobStartedAtMs).coerceAtLeast(0L)
                val benchRecord = com.ravnex.clip.storage.PipelineBenchmarkRecord(
                    runId = jobId,
                    recordedAtMs = System.currentTimeMillis(),
                    appVersion = com.ravnex.clip.BuildConfig.VERSION_NAME,
                    sourceDurationSec = (src.durationMs / 1000L).toInt(),
                    sourceResolutionLabel = "${src.displayWidth}×${src.displayHeight}@${src.fps.toInt()}fps",
                    outputResolutionLabel = "$ratioTag ${cfg.resolution.label}@${cfg.fps.fps}fps",
                    clipCountProduced = okCount,
                    totalMs = totalElapsedMs,
                    asrCacheHit = _state.value.transcriptionInfo?.contains("Önbellek", ignoreCase = true) == true,
                    audioCacheHit = cachedAudioAnalysis?.first == src.fingerprint,
                    peakHeapMb = com.ravnex.clip.storage.PerformanceBenchmarkStore.capturePeakHeapMb(),
                    thermalStatusLabel = com.ravnex.clip.storage.PerformanceBenchmarkStore.captureThermalStatus(appCtx),
                    vadBackend = sharedAudio?.vadBackend ?: "Deterministic-Energy-VAD",
                    asdBackend = _state.value.asdBackendUsed ?: "Not-Run"
                )
                com.ravnex.clip.storage.PerformanceBenchmarkStore.record(appCtx, benchRecord)
                val timingLine = "Toplam ${"%.1f".format(totalElapsedMs / 1000.0)} sn · Peak RAM ${benchRecord.peakHeapMb} MB · Termal: ${benchRecord.thermalStatusLabel} · VAD: ${benchRecord.vadBackend}"
                val summary = if (okCount > 0) {
                    "$okCount/${finalClips.size} çıktı hazır ($ratioTag · ${cfg.resolution.label} · ${cfg.fps.fps} FPS) ✓"
                } else {
                    "Klipler oluşturulamadı — ayrıntılar için klip kartlarını kontrol edin."
                }
                updateIfCurrent(jobSeq) {
                    it.copy(
                        isBusy = false,
                        stageDetail = null,
                        retryWaitReason = null,
                        clips = finalClips,
                        jobHistory = updatedHistory,
                        resumableCheckpoint = JobHistoryStore.loadResumableCheckpoint(appCtx),
                        previousClipCountForSource = prevCount,
                        overallProgress = 1f,
                        stageTimingsSummary = timingLine,
                        phaseMessage = summary,
                        errorMessage = if (okCount == 0) finalClips.firstOrNull()?.errorMessage else null
                    )
                }
                if (okCount > 0 && com.ravnex.clip.storage.StudioPreferencesStore.isSubtleSoundsEnabled(appCtx)) {
                    runCatching {
                        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                        if (am?.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL) {
                            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 35)
                            tg.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 140)
                            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { tg.release() } }, 350L)
                        }
                    }
                }
                ClipProcessingService.stop(appCtx, summary)
                withContext(Dispatchers.Main) { onFinished(finalClips) }
            } catch (_: CancellationException) {
                ClipProcessingService.stop(appCtx, null)
                updateIfCurrent(jobSeq) {
                    it.copy(
                        isBusy = false,
                        stageDetail = null,
                        retryWaitReason = null,
                        resumableCheckpoint = JobHistoryStore.loadResumableCheckpoint(appCtx),
                        phaseMessage = "İşlem iptal edildi. Kaldığınız yerden devam edebilirsiniz."
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline failed", e)
                DiagnosticLogStore.append(appCtx, "PIPELINE", "Job $jobId failed: ${e.javaClass.simpleName}: ${e.message}")
                ClipProcessingService.stop(appCtx, null)
                updateIfCurrent(jobSeq) {
                    it.copy(
                        isBusy = false,
                        stageDetail = null,
                        retryWaitReason = null,
                        resumableCheckpoint = JobHistoryStore.loadResumableCheckpoint(appCtx),
                        errorMessage = "İşleme hatası: ${e.message}",
                        phaseMessage = "Hata oluştu."
                    )
                }
            } finally {
                if (isCurrentJob(jobSeq)) {
                    activeRenderEngine = null
                    activeOrchestrator = null
                }
                cropEngine.close()
            }
        }
    }

    /** Resumes an interrupted/cancelled job safely from its last completed v5 clip checkpoint! */
    fun resumeInterruptedJob(context: Context, onFinished: (List<ClipCandidate>) -> Unit = {}) {
        val cp = _state.value.resumableCheckpoint ?: JobHistoryStore.loadResumableCheckpoint(context)
        if (cp == null) {
            postToast("Devam edilecek yarım iş bulunamadı.")
            return
        }
        if (_state.value.isBusy) {
            postToast("Başka bir işlem sürüyor.")
            return
        }
        val appCtx = context.applicationContext
        val srcFile = File(cp.sourcePath)
        if (!srcFile.exists()) {
            JobHistoryStore.clearCheckpoint(appCtx)
            _state.update { it.copy(resumableCheckpoint = null) }
            postToast("Kaynak dosya artık cihazda bulunamadığı için kontrol noktası temizlendi.")
            return
        }

        val jobSeq = activeJobSequence.incrementAndGet()
        activeJob = scope.launch {
            val cropEngine = SmartCropEngine(appCtx)
            try {
                val meta = MediaInspector.inspectFile(Uri.fromFile(srcFile), cp.sourceDisplayName, srcFile)
                val restoredCfg = cp.configSnapshotJson?.let { raw ->
                    runCatching { StudioPreferencesStore.fromJson(JSONObject(raw)) }.getOrNull()
                }
                val baseCfg = restoredCfg ?: _state.value.config.copy(targetPlatform = cp.platform)
                val (cfg, resumePolicyNotice) = com.ravnex.clip.director.LayoutPolicy.mergePolicyForResume(
                    checkpointCfg = baseCfg,
                    currentCfg = _state.value.config
                )
                val currentUserSubStyle = _state.value.config.subtitleStyle
                val styleChangedSinceCheckpoint = currentUserSubStyle.visualConfigFingerprint() != cfg.subtitleStyle.visualConfigFingerprint()
                val effectiveResumeCfg = if (styleChangedSinceCheckpoint) cfg.copy(subtitleStyle = currentUserSubStyle) else cfg
                val resumePolicy = com.ravnex.clip.director.LayoutPolicy.resolve(effectiveResumeCfg.cropSettings)
                // Preserve already-rendered READY clips untouched; clear stale cropTrack & sync updated visual style on pending/failed clips!
                val resumeClips = cp.clips.map { clip ->
                    if (clip.status == ClipStatus.READY && clip.outputFile?.exists() == true) {
                        clip
                    } else {
                        val withUpdatedStyle = if (styleChangedSinceCheckpoint) {
                            clip.copy(subtitleStyle = currentUserSubStyle)
                        } else clip
                        if (resumePolicyNotice != null || com.ravnex.clip.director.LayoutPolicy.isModeForbidden(withUpdatedStyle.cropMode, resumePolicy)) {
                            val (safeClipMode, _) = com.ravnex.clip.director.LayoutPolicy.sanitizeRequestedMode(withUpdatedStyle.cropMode, effectiveResumeCfg.cropSettings)
                            withUpdatedStyle.copy(cropMode = safeClipMode, cropTrack = emptyList())
                        } else withUpdatedStyle
                    }
                }
                val jobDir = JobHistoryStore.jobDir(appCtx, cp.jobId)
                val clipsDir = File(jobDir, "clips").apply { mkdirs() }
                val coversDir = File(jobDir, "covers").apply { mkdirs() }
                val orchestrator = AIOrchestrator(
                    keys = ApiKeyStore(appCtx),
                    qualityProfileOverride = { cfg.aiQualityProfile },
                    onStatus = { st -> updateIfCurrent(jobSeq) { it.copy(activeProviderInfo = st) } },
                    onRetryWait = { w -> updateIfCurrent(jobSeq) { it.copy(retryWaitReason = w) } },
                    onUsageEvent = { recordUsageEvent(it) }
                )
                activeOrchestrator = orchestrator

                ClipProcessingService.start(appCtx, "Yarım kalan iş sürdürülüyor…")
                updateIfCurrent(jobSeq) {
                    it.copy(
                        source = meta,
                        activeJobId = cp.jobId,
                        clips = resumeClips,
                        isBusy = true,
                        jobStartedAtMs = System.currentTimeMillis(),
                        stageDetail = "v${cp.schemaVersion} kontrol noktasından sürdürülüyor",
                        retryWaitReason = null,
                        errorMessage = null,
                        warnings = listOfNotNull(resumePolicyNotice),
                        detectedContentTypeLabel = null,
                        webcamDetected = false,
                        webcamConfidence = 0f,
                        contentConfidence = 0f,
                        analysisEngine = null,
                        asdBackendUsed = null,
                        analysisEvidenceSummary = null,
                        detectedSpeakerCount = 0,
                        phaseMessage = "Kontrol noktasından sürdürülüyor…"
                    )
                }

                val finalClips = executeClipRenderLoop(
                    appCtx = appCtx,
                    jobSeq = jobSeq,
                    jobId = cp.jobId,
                    src = meta,
                    cfg = effectiveResumeCfg,
                    initialClips = resumeClips,
                    clipsDir = clipsDir,
                    coversDir = coversDir,
                    cropEngine = cropEngine,
                    orchestrator = orchestrator,
                    sharedAudio = null,
                    orderSeed = cp.orderSeed,
                    seriesId = cp.seriesId
                )

                val okCount = finalClips.count { it.status == ClipStatus.READY }
                JobHistoryStore.saveJobRecord(
                    appCtx,
                    JobRecord(
                        jobId = cp.jobId,
                        createdAtMs = cp.createdAtMs,
                        sourceFingerprint = cp.sourceFingerprint,
                        sourceDisplayName = cp.sourceDisplayName,
                        sourceDurationMs = cp.sourceDurationMs,
                        sourceResolution = cp.sourceResolution,
                        sourceFps = cp.sourceFps,
                        platform = cp.platform,
                        clips = finalClips,
                        completed = okCount > 0,
                        clipOrderMode = cp.clipOrderMode,
                        orderSeed = cp.orderSeed,
                        seriesPartNumberingEnabled = cp.seriesPartNumberingEnabled,
                        seriesId = cp.seriesId
                    )
                )
                JobHistoryStore.clearCheckpoint(appCtx)
                val summary = "Kaldığı yerden tamamlandı: $okCount/${finalClips.size} klip hazır ✓"
                updateIfCurrent(jobSeq) {
                    it.copy(
                        isBusy = false,
                        stageDetail = null,
                        retryWaitReason = null,
                        clips = finalClips,
                        jobHistory = JobHistoryStore.loadHistory(appCtx),
                        resumableCheckpoint = null,
                        overallProgress = 1f,
                        phaseMessage = summary
                    )
                }
                ClipProcessingService.stop(appCtx, summary)
                withContext(Dispatchers.Main) { onFinished(finalClips) }
            } catch (_: CancellationException) {
                ClipProcessingService.stop(appCtx, null)
                updateIfCurrent(jobSeq) { it.copy(isBusy = false, stageDetail = null, retryWaitReason = null, phaseMessage = "Sürdürme iptal edildi.") }
            } catch (e: Exception) {
                DiagnosticLogStore.append(appCtx, "RESUME", "Resume failed: ${e.javaClass.simpleName}: ${e.message}")
                ClipProcessingService.stop(appCtx, null)
                updateIfCurrent(jobSeq) { it.copy(isBusy = false, stageDetail = null, retryWaitReason = null, errorMessage = "Sürdürme hatası: ${e.message}") }
            } finally {
                if (isCurrentJob(jobSeq)) {
                    activeRenderEngine = null
                    activeOrchestrator = null
                }
                cropEngine.close()
            }
        }
    }

    fun dismissResumableCheckpoint(context: Context) {
        JobHistoryStore.clearCheckpoint(context.applicationContext)
        _state.update { it.copy(resumableCheckpoint = null) }
    }

    private suspend fun executeClipRenderLoop(
        appCtx: Context,
        jobSeq: Long,
        jobId: String,
        src: VideoMetadata,
        cfg: ExportConfig,
        initialClips: List<ClipCandidate>,
        clipsDir: File,
        coversDir: File,
        cropEngine: SmartCropEngine,
        orchestrator: AIOrchestrator,
        sharedAudio: AudioAnalysisResult?,
        orderSeed: Long = 0L,
        seriesId: String? = null
    ): List<ClipCandidate> {
        val totalClips = initialClips.size.coerceAtLeast(1)
        val updatedClips = initialClips.toMutableList()
        val layoutPolicy = com.ravnex.clip.director.LayoutPolicy.resolve(cfg.cropSettings)
        val configSnapshot = runCatching { StudioPreferencesStore.toJson(cfg).toString() }.getOrNull()

        fun persistCp(completed: Boolean, stage: String = "render") {
            val doneCount = updatedClips.count { it.status == ClipStatus.READY }
            JobHistoryStore.saveCheckpoint(
                appCtx,
                JobCheckpoint(
                    jobId = jobId,
                    createdAtMs = System.currentTimeMillis(),
                    sourcePath = src.localFilePath,
                    sourceFingerprint = src.fingerprint,
                    sourceDisplayName = src.displayName,
                    sourceDurationMs = src.durationMs,
                    sourceResolution = "${src.displayWidth}×${src.displayHeight}",
                    sourceFps = src.fps,
                    platform = cfg.targetPlatform,
                    clips = updatedClips.toList(),
                    completed = completed,
                    schemaVersion = StudioPreferencesStore.CURRENT_SCHEMA_VERSION,
                    stageLabel = stage,
                    configSnapshotJson = configSnapshot,
                    clipOrderMode = cfg.clipOrderMode,
                    orderSeed = orderSeed,
                    seriesPartNumberingEnabled = cfg.seriesPartNumberingEnabled,
                    seriesId = seriesId
                )
            )
            updateIfCurrent(jobSeq) {
                it.copy(lastCheckpointLabel = "Kontrol noktası: $doneCount/$totalClips hazır ($stage)")
            }
        }
        persistCp(false, "render_start")

        for (i in updatedClips.indices) {
            val clip = updatedClips[i]
            // Skip clips already rendered during a previous checkpointed run!
            if (clip.status == ClipStatus.READY && clip.outputFile?.exists() == true) {
                continue
            }
            val baseProgress = 0.42f + (i.toFloat() / totalClips) * 0.50f
            val clipSpan = 0.50f / totalClips

            try {
                val clipTargetAspect = clip.outputWidth.toFloat() / clip.outputHeight.toFloat().coerceAtLeast(1f)
                updatedClips[i] = clip.copy(status = ClipStatus.TRACKING, progress = 0.05f, errorMessage = null)
                updateIfCurrent(jobSeq) { it.copy(clips = updatedClips.toList(), lastFrameTelemetry = null) }
                updatePhase(
                    appCtx,
                    jobSeq,
                    "Çıktı ${i + 1}/$totalClips (${clip.aspectRatio.shortLabel}): Sahne bazlı akıllı kadraj analizi…",
                    baseProgress,
                    stageDetail = "Sahne & yüz analizi hazırlanıyor…",
                    activeStageName = "Klip ${i + 1}/$totalClips · Kadraj Analizi",
                    isIndeterminate = false
                )

                val (effectiveClipMode, _) = com.ravnex.clip.director.LayoutPolicy.sanitizeRequestedMode(clip.cropMode, cfg.cropSettings)
                val needsVisualScan = effectiveClipMode != com.ravnex.clip.model.CropMode.FIT &&
                    effectiveClipMode != com.ravnex.clip.model.CropMode.BLUR_BG &&
                    effectiveClipMode != com.ravnex.clip.model.CropMode.MANUAL &&
                    !cfg.cropSettings.lockManualFraming
                val enableFace = effectiveClipMode != com.ravnex.clip.model.CropMode.OBJECT_TRACK
                val reusableShots = cachedShotIndex?.takeIf { it.sourceFingerprint == src.fingerprint }
                val cachedObs = if (needsVisualScan) {
                    observationCache.get(src.fingerprint, clip.startMs, clip.endMs, enableFace, rotationDegrees = src.rotationDegrees)
                        ?: cropEngine.extractClipObservations(
                            sourcePath = src.localFilePath,
                            startMs = clip.startMs,
                            endMs = clip.endMs,
                            enableFaceDetection = enableFace,
                            audioRmsEnvelope = sharedAudio?.rmsEnvelope,
                            audioWindowMs = sharedAudio?.windowMs ?: 250,
                            precomputedSourceShotIndex = reusableShots,
                            onProgress = { p ->
                                val cp = 0.05f + p * 0.25f
                                updatedClips[i] = updatedClips[i].copy(progress = cp)
                                val ov = (baseProgress + cp * clipSpan).coerceIn(0f, 0.92f)
                                updateIfCurrent(jobSeq) { s ->
                                    s.copy(
                                        clips = updatedClips.toList(),
                                        overallProgress = maxOf(s.overallProgress, ov)
                                    )
                                }
                            },
                            isCancelled = { !isCurrentJob(jobSeq) },
                            onStageDetail = { detail ->
                                updateIfCurrent(jobSeq) { s ->
                                    s.copy(
                                        activeStageName = "Klip ${i + 1}/$totalClips · Kadraj Analizi",
                                        stageDetail = detail,
                                        isIndeterminateStage = false
                                    )
                                }
                            }
                        ).also {
                            observationCache.put(src.fingerprint, clip.startMs, clip.endMs, enableFace, it, rotationDegrees = src.rotationDegrees)
                        }
                } else null

                updateIfCurrent(jobSeq) { s ->
                    s.copy(
                        activeStageName = "Klip ${i + 1}/$totalClips · Yönetmen Planlaması",
                        stageDetail = "Kadraj zaman çizelgesi ve kalite denetimi hesaplanıyor…",
                        isIndeterminateStage = false
                    )
                }
                val plan = cropEngine.analyzeCropPlan(
                    sourcePath = src.localFilePath,
                    startMs = clip.startMs,
                    endMs = clip.endMs,
                    mode = clip.cropMode,
                    manualFocusX = clip.manualFocusX,
                    manualFocusY = clip.manualFocusY,
                    manualZoom = clip.manualZoom,
                    contentType = cfg.contentType,
                    audioRmsEnvelope = sharedAudio?.rmsEnvelope,
                    audioWindowMs = sharedAudio?.windowMs ?: 250,
                    targetAspect = clipTargetAspect,
                    cropSettings = cfg.cropSettings,
                    precomputedObservations = cachedObs,
                    precomputedSourceShotIndex = reusableShots
                ) { p ->
                    val cp = 0.30f + p * 0.05f
                    updatedClips[i] = updatedClips[i].copy(progress = cp)
                    val ov = (baseProgress + cp * clipSpan).coerceIn(0f, 0.92f)
                    updateIfCurrent(jobSeq) { s ->
                        s.copy(clips = updatedClips.toList(), overallProgress = maxOf(s.overallProgress, ov))
                    }
                }

                // V4.7 / V4.9.2 Pre-render subtitle collision avoidance — STRICTLY respects user-locked Alt 2 / customVerticalY!
                val isUserSubPosLocked = clip.subtitleStyle.customVerticalY != null || clip.subtitleStyle.explicitPositionLock
                val renderSubStyle = if (plan.timeline != null && clip.subtitleStyle.enabled) {
                    val subGate = com.ravnex.clip.director.EditorialQualityGate.auditAndRepair(
                        timeline = plan.timeline,
                        subtitleStyle = clip.subtitleStyle,
                        hudProtectedRects = cachedObs?.hudProtectedRects.orEmpty(),
                        userLockedSubtitlePosition = isUserSubPosLocked,
                        layoutPolicy = layoutPolicy,
                        embeddedSubtitleBoxes = cachedObs?.embeddedSubtitleBoxes.orEmpty()
                    )
                    subGate.adjustedSubtitleStyle ?: clip.subtitleStyle
                } else clip.subtitleStyle
                val effectivePosLabel = renderSubStyle.effectivePositionSummaryTr(
                    clip.outputWidth.toFloat(),
                    clip.outputHeight.toFloat()
                )
                val clipVisualFp = "${renderSubStyle.visualConfigFingerprint()}|crop:${plan.resolvedMode.name}|part:${clip.burnPartBadgeOnVideo}|w:${clip.outputWidth}x${clip.outputHeight}"
                val roiSource = when {
                    cfg.cropSettings.manualWebcamRoi != null && cfg.cropSettings.manualRoiSourceFingerprint == src.fingerprint -> "MANUAL"
                    _state.value.webcamDetected -> "AUTO"
                    else -> "NONE"
                }
                val roiConf = when (roiSource) {
                    "MANUAL" -> 0.99f
                    "AUTO" -> _state.value.webcamConfidence
                    else -> null
                }
                val framingTrace = com.ravnex.clip.model.FramingDecisionTrace(
                    requestedMode = clip.cropMode,
                    effectiveMode = effectiveClipMode,
                    actualRenderedMode = plan.resolvedMode,
                    fallbackReason = plan.metrics.fallbackWarningTr?.takeIf { it.isNotBlank() },
                    roiConfidence = roiConf,
                    roiSource = roiSource
                )
                val framingSummary = framingTrace.toSummaryTr()
                DiagnosticLogStore.record(
                    appCtx,
                    "SUB_POS_TRACE",
                    "clip=${clip.id.take(8)} rev=${clip.outputRevision} reqPos=${clip.subtitleStyle.position.name} " +
                        "effPos=${renderSubStyle.position.name} customY=${renderSubStyle.customVerticalY ?: "auto"} " +
                        "lock=${renderSubStyle.explicitPositionLock} wm=${renderSubStyle.personalWatermark.isEffectivelyActive} " +
                        "vfp=${clipVisualFp.take(16)}"
                )

                plan.metrics.fallbackWarningTr?.let { warn ->
                    updateIfCurrent(jobSeq) { s ->
                        s.copy(
                            warnings = (s.warnings + "Klip ${clip.index} (${clip.aspectRatio.shortLabel}): $warn").distinct(),
                            fallbackReason = warn
                        )
                    }
                }

                updatedClips[i] = updatedClips[i].copy(
                    resolvedCropMode = plan.resolvedMode,
                    cropTrack = plan.track,
                    cropMetrics = plan.metrics,
                    subtitleStyle = renderSubStyle,
                    visualConfigFingerprint = clipVisualFp,
                    effectiveSubtitlePositionSummary = effectivePosLabel,
                    framingTelemetrySummary = framingSummary,
                    framingDecisionTrace = framingTrace,
                    status = ClipStatus.ENCODING,
                    progress = 0.35f
                )
                val totalAsdOk = updatedClips.sumOf { it.cropMetrics?.asdWindowsSucceeded ?: 0 }
                val totalAsdAtt = updatedClips.sumOf { it.cropMetrics?.asdWindowsAttempted ?: 0 }
                val totalAsdFail = updatedClips.sumOf { it.cropMetrics?.asdWindowsFailed ?: 0 }
                val maxAsdFps = updatedClips.mapNotNull { it.cropMetrics?.asdEffectiveFps }.maxOrNull() ?: 0f
                val liveAsdStatus = when {
                    totalAsdOk > 0 -> "LR-ASD ONNX ($totalAsdOk/$totalAsdAtt pencere · ${"%.0f".format(maxAsdFps)} Hz)"
                    totalAsdAtt > 0 -> "Yerel AV Yedek ($totalAsdFail pencere hatası)"
                    com.ravnex.clip.ml.LrAsdOnnxEngine.isReady() ->
                        "${com.ravnex.clip.ml.LrAsdOnnxEngine.statusSummary()} · Çok-yüzlü 25 Hz çekim gerekmedi (AV Yedek)"
                    else -> com.ravnex.clip.ml.LrAsdOnnxEngine.statusSummary()
                }
                updateIfCurrent(jobSeq) { it.copy(clips = updatedClips.toList(), asdBackendUsed = liveAsdStatus) }
                updatePhase(
                    appCtx,
                    jobSeq,
                    "Çıktı ${i + 1}/$totalClips: ${clip.aspectRatio.shortLabel} (${clip.outputWidth}×${clip.outputHeight} · ${cfg.fps.fps} FPS · ${plan.sceneSummaryTr.take(40)}) kodlanıyor…",
                    baseProgress + clipSpan * 0.35f,
                    stageDetail = "${clip.outputWidth}×${clip.outputHeight} · ${cfg.fps.fps} FPS · GPU Kodlama",
                    activeStageName = "Klip ${i + 1}/$totalClips · GPU Kodlama",
                    isIndeterminate = false
                )

                val rawGlobalForAudit = _state.value.let { st ->
                    if (st.globalSubtitlesFingerprint == src.fingerprint) st.rawGlobalSubtitles else emptyList()
                }
                val clipSubtitlesForRender = if (clip.subtitleTimingOffsetMs != 0L) {
                    com.ravnex.clip.subtitle.SubtitleTimingEngine.applyManualTimingOffset(
                        cues = clip.subtitles,
                        offsetMs = clip.subtitleTimingOffsetMs,
                        clipDurationMs = clip.durationMs
                    )
                } else {
                    SubtitleParser.enforceNonOverlapping(clip.subtitles, maxEndMs = clip.durationMs)
                }
                val clipForAudit = updatedClips[i].copy(
                    subtitles = clipSubtitlesForRender,
                    subtitleStyle = renderSubStyle
                )
                val provenance = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.validateClipSubtitleProvenance(
                    clip = clipForAudit,
                    rawGlobalCues = rawGlobalForAudit,
                    expectedSourceFingerprint = src.fingerprint,
                    expectedJobId = jobId
                )
                DiagnosticLogStore.record(appCtx, "SUB_PROVENANCE", provenance.safeDiagnosticLog)
                if (!provenance.passed) {
                    updatedClips[i] = updatedClips[i].copy(
                        status = ClipStatus.FAILED,
                        progress = 0f,
                        subtitleProvenanceHash = provenance.provenanceHash,
                        subtitleProvenanceNote = "Engellendi ✕",
                        errorMessage = provenance.failureReason ?: "Altyazı bütünlük doğrulaması başarısız."
                    )
                    updateIfCurrent(jobSeq) { it.copy(clips = updatedClips.toList()) }
                    persistCp(false, "provenance_blocked_${i + 1}")
                    continue
                }
                updatedClips[i] = updatedClips[i].copy(
                    subtitles = clipSubtitlesForRender,
                    subtitleProvenanceHash = provenance.provenanceHash,
                    subtitleProvenanceNote = if (renderSubStyle.enabled && clipSubtitlesForRender.isNotEmpty()) {
                        "Doğrulandı ✓ (${clipSubtitlesForRender.size} satır)"
                    } else null
                )

                val outFile = File(clipsDir, "ravnex_${jobId}_clip${clip.index}_r${clip.outputRevision}_${clip.aspectRatio.fileTag}.mp4")
                val engine = ClipRenderEngine()
                activeRenderEngine = engine

                val res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = src.localFilePath,
                        outputFile = outFile,
                        startMs = clip.startMs,
                        endMs = clip.endMs,
                        resolution = cfg.resolution,
                        aspectRatio = clip.aspectRatio,
                        outputWidth = clip.outputWidth,
                        outputHeight = clip.outputHeight,
                        targetFps = cfg.fps.fps,
                        qualityProfile = cfg.qualityProfile,
                        manualBitrateKbps = cfg.manualBitrateKbps,
                        videoCodec = cfg.videoCodec,
                        audioProcessMode = cfg.audioProcessMode,
                        audioGainDb = cfg.audioGainDb,
                        sourceBitrateBps = src.bitrateBps,
                        cropMode = plan.resolvedMode,
                        faceSafeMargin = cfg.cropSettings.faceSafeMargin,
                        cropTrack = plan.track,
                        cropTimeline = plan.timeline,
                        subtitles = clipSubtitlesForRender,
                        subtitleStyle = renderSubStyle,
                        enhancement = cfg.enhancement,
                        allowMultiPanel = layoutPolicy.allowMultiPanel,
                        allowGamingWebcamPanel = layoutPolicy.allowGamingWebcamPanel,
                        allowBlurBackground = layoutPolicy.allowBlurBackground,
                        partBadgeLabel = if (clip.burnPartBadgeOnVideo) clip.resolvedPartLabel else null,
                        onFrameTelemetry = { renderedF, totalF, curSec ->
                            val tel = "Kare $renderedF/$totalF · ${"%.1f".format(curSec)} sn"
                            updateIfCurrent(jobSeq) { s ->
                                s.copy(
                                    lastFrameTelemetry = tel,
                                    stageDetail = tel,
                                    activeStageName = "Klip ${i + 1}/$totalClips · GPU Kodlama",
                                    isIndeterminateStage = false
                                )
                            }
                        }
                    )
                ) { p ->
                    val cp = 0.35f + p * 0.65f
                    updatedClips[i] = updatedClips[i].copy(progress = cp)
                    val overall = (baseProgress + cp * clipSpan).coerceIn(0f, 0.92f)
                    updateIfCurrent(jobSeq) { s ->
                        s.copy(clips = updatedClips.toList(), overallProgress = maxOf(s.overallProgress, overall))
                    }
                    ClipProcessingService.update(
                        appCtx,
                        "Çıktı ${i + 1}/$totalClips (${clip.aspectRatio.shortLabel}) kodlanıyor (%${(overall * 100).toInt()})",
                        (overall * 100).toInt(),
                        subText = _state.value.lastFrameTelemetry
                    )
                }
                if (isCurrentJob(jobSeq)) activeRenderEngine = null

                updatedClips[i] = if (res.success && res.outputFile != null) {
                    val durCheck = res.info?.let { inf ->
                        ClipBoundaryValidator.verifyExportedDuration(
                            expectedDurationMs = clip.endMs - clip.startMs,
                            exportedDurationMs = inf.durationMs,
                            targetFps = cfg.fps.fps
                        )
                    }
                    if (durCheck != null && !durCheck.passed) {
                        updateIfCurrent(jobSeq) { s ->
                            s.copy(warnings = (s.warnings + "Klip ${clip.index} (${clip.aspectRatio.shortLabel}): ${durCheck.noteTr}").distinct())
                        }
                    }
                    val enrichedInfo = res.info?.let { inf ->
                        val noteParts = listOfNotNull(
                            inf.healthNote,
                            durCheck?.takeIf { !it.passed }?.noteTr,
                            if (res.gpuSafetyFallbackCount > 0) "GPU split güvenlik koruması: ${res.gpuSafetyFallbackCount} kare" else null,
                            if (res.policyGuardFallbackCount > 0) "Kadraj politikası son güvenlik koruması: ${res.policyGuardFallbackCount} kare" else null
                        )
                        inf.copy(healthNote = noteParts.joinToString(" | ").ifBlank { null })
                    }
                    updatedClips[i].copy(
                        outputFile = res.outputFile,
                        exportInfo = enrichedInfo,
                        status = ClipStatus.READY,
                        progress = 1f,
                        errorMessage = null
                    )
                } else {
                    updatedClips[i].copy(
                        status = ClipStatus.FAILED,
                        progress = 0f,
                        errorMessage = res.errorMessage ?: "Bilinmeyen kodlama hatası"
                    )
                }
            } catch (e: CancellationException) {
                persistCp(false, "cancelled_at_${i + 1}")
                throw e
            } catch (e: Exception) {
                // Per-clip fault isolation: 1 clip/format error never blocks the remaining outputs!
                Log.e(TAG, "Output ${i + 1} (${clip.aspectRatio.shortLabel}) failed (isolated)", e)
                DiagnosticLogStore.append(appCtx, "CLIP_${clip.index}", "${clip.aspectRatio.shortLabel} failed: ${e.javaClass.simpleName}: ${e.message}")
                updatedClips[i] = updatedClips[i].copy(
                    status = ClipStatus.FAILED,
                    progress = 0f,
                    errorMessage = e.message ?: e.javaClass.simpleName
                )
            }
            updateIfCurrent(jobSeq) { it.copy(clips = updatedClips.toList()) }
            persistCp(false, "clip_${i + 1}_of_$totalClips")
        }

        // Step 5: Automatic Batch SEO & Format-Matched Face-Safe Cover Extraction (1 compact AI call!)
        val readyClips = updatedClips.filter { it.status == ClipStatus.READY && it.outputFile != null }
        if (cfg.generateSeoAndCover && readyClips.isNotEmpty()) {
            updatePhase(appCtx, jobSeq, "SEO yayın paketi ve yüz-güvenli kapak kareleri hazırlanıyor…", 0.93f)
            val seoMap = runCatching {
                SeoGenerator.generateBatch(readyClips, cfg.targetPlatform, orchestrator, cfg.seoLanguage)
            }.getOrDefault(emptyMap())

            for (i in updatedClips.indices) {
                val c = updatedClips[i]
                if (c.status != ClipStatus.READY || c.outputFile == null) continue
                val baseSeo = seoMap[c.id] ?: SeoGenerator.buildLocalFallback(c, cfg.targetPlatform, cfg.seoLanguage)
                val seo = com.ravnex.clip.ai.ClipOrderingEngine.applyPartToSeo(baseSeo, c.resolvedPartLabel)
                val coverFile = File(coversDir, "cover_${jobId}_clip${c.index}_${c.aspectRatio.fileTag}.jpg")
                val generatedCover = CoverFrameExtractor.generateBestCover(
                    mp4File = c.outputFile,
                    durationMs = c.exportInfo?.durationMs ?: c.durationMs,
                    headline = seo.coverHeadline,
                    outFile = coverFile
                )
                updatedClips[i] = c.copy(seo = seo, coverImageFile = generatedCover)
            }
            updateIfCurrent(jobSeq) { it.copy(clips = updatedClips.toList(), overallProgress = 0.99f) }
        }

        persistCp(true)
        return updatedClips.toList()
    }

    /** Re-renders a single edited clip preserving its format/aspect ratio, clamped trim, crop, and V4.2 Director timeline. */
    fun reExportClip(context: Context, edited: ClipCandidate, onDone: (Boolean) -> Unit = {}) {
        val current = _state.value
        val src = current.source
        if (src == null) {
            postToast("Düzenlenen klibin kaynak videosu yüklü değil.")
            onDone(false)
            return
        }
        // V4.9 P0 Cross-source guard: NEVER render Video B frames with Video A's timestamps/subtitles!
        if (edited.sourceFingerprint.isNotBlank() && edited.sourceFingerprint != src.fingerprint) {
            postToast("Bu klip farklı bir kaynak videodan üretilmiş; yeniden oluşturmak için önce ilgili kaynak videoyu yükleyin.")
            onDone(false)
            return
        }
        if (current.isBusy) {
            postToast("Başka bir işlem sürüyor.")
            onDone(false)
            return
        }
        val (clampedStart, clampedEnd) = ClipBoundaryValidator.clampManualTrim(edited.startMs, edited.endMs, src.durationMs)
        val safeEdited = edited.copy(
            startMs = clampedStart,
            endMs = clampedEnd,
            sourceFingerprint = edited.sourceFingerprint.ifBlank { src.fingerprint }
        )
        val rawGlobalForAudit = if (current.globalSubtitlesFingerprint == src.fingerprint) current.rawGlobalSubtitles else emptyList()
        val provenance = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.validateClipSubtitleProvenance(
            clip = safeEdited,
            rawGlobalCues = rawGlobalForAudit,
            expectedSourceFingerprint = src.fingerprint,
            expectedJobId = safeEdited.jobId
        )
        if (!provenance.passed) {
            DiagnosticLogStore.record(context.applicationContext, "SUB_PROVENANCE", provenance.safeDiagnosticLog)
            postToast(provenance.failureReason ?: "Altyazı bütünlük doğrulaması başarısız; yeniden render engellendi.")
            onDone(false)
            return
        }
        val verifiedEdited = safeEdited.copy(
            subtitleProvenanceHash = provenance.provenanceHash,
            subtitleProvenanceNote = if (safeEdited.subtitleStyle.enabled && safeEdited.subtitles.isNotEmpty()) {
                "Doğrulandı ✓ (${safeEdited.subtitles.size} satır)"
            } else null
        )
        val appCtx = context.applicationContext
        val cfg = retailConfig(current.config)
        val jobSeq = activeJobSequence.incrementAndGet()

        activeJob = scope.launch {
            val cropEngine = SmartCropEngine(appCtx)
            ClipProcessingService.start(appCtx, "Klip ${verifiedEdited.index} (${verifiedEdited.aspectRatio.shortLabel}) yeniden oluşturuluyor…")
            updateIfCurrent(jobSeq) { s ->
                s.copy(
                    isBusy = true,
                    phaseMessage = "Klip ${verifiedEdited.index} (${verifiedEdited.aspectRatio.shortLabel}) yeniden işleniyor…",
                    clips = s.clips.map { if (it.id == verifiedEdited.id) verifiedEdited.copy(status = ClipStatus.TRACKING, progress = 0.05f, errorMessage = null) else it }
                )
            }
            try {
                val layoutPolicy = com.ravnex.clip.director.LayoutPolicy.resolve(cfg.cropSettings)
                val editTargetAspect = verifiedEdited.outputWidth.toFloat() / verifiedEdited.outputHeight.toFloat().coerceAtLeast(1f)
                val reusableShots = cachedShotIndex?.takeIf { it.sourceFingerprint == src.fingerprint }
                val enableFace = verifiedEdited.cropMode != com.ravnex.clip.model.CropMode.OBJECT_TRACK
                val cachedObs = observationCache.get(src.fingerprint, verifiedEdited.startMs, verifiedEdited.endMs, enableFace, rotationDegrees = src.rotationDegrees)
                val plan = cropEngine.analyzeCropPlan(
                    sourcePath = src.localFilePath,
                    startMs = verifiedEdited.startMs,
                    endMs = verifiedEdited.endMs,
                    mode = verifiedEdited.cropMode,
                    manualFocusX = verifiedEdited.manualFocusX,
                    manualFocusY = verifiedEdited.manualFocusY,
                    manualZoom = verifiedEdited.manualZoom,
                    contentType = cfg.contentType,
                    targetAspect = editTargetAspect,
                    cropSettings = cfg.cropSettings,
                    precomputedObservations = cachedObs,
                    precomputedSourceShotIndex = reusableShots
                )
                plan.metrics.fallbackWarningTr?.let { warn ->
                    updateIfCurrent(jobSeq) { s ->
                        s.copy(warnings = (s.warnings + "Klip ${verifiedEdited.index}: $warn").distinct())
                    }
                }
                val nextRev = verifiedEdited.outputRevision + 1
                val editSubStyle = verifiedEdited.subtitleStyle
                val editPosLabel = editSubStyle.effectivePositionSummaryTr(
                    verifiedEdited.outputWidth.toFloat(),
                    verifiedEdited.outputHeight.toFloat()
                )
                val editVisualFp = "${editSubStyle.visualConfigFingerprint()}|crop:${plan.resolvedMode.name}|part:${verifiedEdited.burnPartBadgeOnVideo}|w:${verifiedEdited.outputWidth}x${verifiedEdited.outputHeight}"
                val editRoiSource = when {
                    cfg.cropSettings.manualWebcamRoi != null && cfg.cropSettings.manualRoiSourceFingerprint == src.fingerprint -> "MANUAL"
                    _state.value.webcamDetected -> "AUTO"
                    else -> "NONE"
                }
                val editRoiConf = when (editRoiSource) {
                    "MANUAL" -> 0.99f
                    "AUTO" -> _state.value.webcamConfidence
                    else -> null
                }
                val editFramingTrace = com.ravnex.clip.model.FramingDecisionTrace(
                    requestedMode = verifiedEdited.cropMode,
                    effectiveMode = plan.resolvedMode,
                    actualRenderedMode = plan.resolvedMode,
                    fallbackReason = plan.metrics.fallbackWarningTr?.takeIf { it.isNotBlank() },
                    roiConfidence = editRoiConf,
                    roiSource = editRoiSource
                )
                val editFramingSummary = editFramingTrace.toSummaryTr()
                DiagnosticLogStore.record(
                    appCtx,
                    "SUB_POS_TRACE",
                    "reExport clip=${verifiedEdited.id.take(8)} rev=$nextRev pos=${editSubStyle.position.name} " +
                        "customY=${editSubStyle.customVerticalY ?: "auto"} lock=${editSubStyle.explicitPositionLock} " +
                        "wm=${editSubStyle.personalWatermark.isEffectivelyActive} vfp=${editVisualFp.take(16)}"
                )
                val jobId = verifiedEdited.jobId.ifBlank { "edit_${System.currentTimeMillis()}" }
                val outDir = File(JobHistoryStore.jobDir(appCtx, jobId), "clips").apply { mkdirs() }
                val outFile = File(outDir, "ravnex_edit_r${nextRev}_${System.currentTimeMillis()}_clip${verifiedEdited.index}_${verifiedEdited.aspectRatio.fileTag}.mp4")
                val engine = ClipRenderEngine()
                activeRenderEngine = engine

                val res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = src.localFilePath,
                        outputFile = outFile,
                        startMs = verifiedEdited.startMs,
                        endMs = verifiedEdited.endMs,
                        resolution = cfg.resolution,
                        aspectRatio = verifiedEdited.aspectRatio,
                        outputWidth = verifiedEdited.outputWidth,
                        outputHeight = verifiedEdited.outputHeight,
                        targetFps = cfg.fps.fps,
                        qualityProfile = cfg.qualityProfile,
                        manualBitrateKbps = cfg.manualBitrateKbps,
                        videoCodec = cfg.videoCodec,
                        audioProcessMode = cfg.audioProcessMode,
                        audioGainDb = cfg.audioGainDb,
                        sourceBitrateBps = src.bitrateBps,
                        cropMode = plan.resolvedMode,
                        faceSafeMargin = cfg.cropSettings.faceSafeMargin,
                        cropTrack = plan.track,
                        cropTimeline = plan.timeline,
                        subtitles = SubtitleParser.enforceNonOverlapping(verifiedEdited.subtitles, maxEndMs = verifiedEdited.durationMs),
                        subtitleStyle = editSubStyle,
                        enhancement = cfg.enhancement,
                        allowMultiPanel = layoutPolicy.allowMultiPanel,
                        allowGamingWebcamPanel = layoutPolicy.allowGamingWebcamPanel,
                        allowBlurBackground = layoutPolicy.allowBlurBackground,
                        partBadgeLabel = if (verifiedEdited.burnPartBadgeOnVideo) verifiedEdited.resolvedPartLabel else null,
                        onFrameTelemetry = { renderedF, totalF, curSec ->
                            val tel = "Kare $renderedF/$totalF · ${"%.1f".format(curSec)} sn"
                            updateIfCurrent(jobSeq) { s ->
                                s.copy(
                                    lastFrameTelemetry = tel,
                                    stageDetail = tel,
                                    activeStageName = "Yeniden Kodlama",
                                    isIndeterminateStage = false
                                )
                            }
                        }
                    )
                ) { p ->
                    updateIfCurrent(jobSeq) { s ->
                        s.copy(
                            overallProgress = p,
                            clips = s.clips.map { if (it.id == verifiedEdited.id) it.copy(status = ClipStatus.ENCODING, progress = p) else it }
                        )
                    }
                }
                if (isCurrentJob(jobSeq)) activeRenderEngine = null

                val hasPriorWorkingMp4 = verifiedEdited.outputFile?.exists() == true && (verifiedEdited.outputFile?.length() ?: 0L) > 1024L
                val updatedClip = if (res.success && res.outputFile != null) {
                    val coverFile = File(
                        File(JobHistoryStore.jobDir(appCtx, jobId), "covers").apply { mkdirs() },
                        "cover_edit_r${nextRev}_${System.currentTimeMillis()}_clip${verifiedEdited.index}.jpg"
                    )
                    val refreshedCover = CoverFrameExtractor.generateBestCover(
                        mp4File = res.outputFile,
                        durationMs = res.info?.durationMs ?: verifiedEdited.durationMs,
                        headline = verifiedEdited.seo?.coverHeadline ?: verifiedEdited.title.take(24),
                        outFile = coverFile
                    )
                    // Clear stale Gallery URI on the NEW revision so the user knows this revision hasn't been exported to Gallery yet
                    // (previously saved Gallery files are NEVER deleted!).
                    val freshExportInfo = res.info?.copy(savedGalleryUri = null)
                    verifiedEdited.copy(
                        resolvedCropMode = plan.resolvedMode,
                        cropTrack = plan.track,
                        cropMetrics = plan.metrics,
                        outputFile = res.outputFile,
                        coverImageFile = refreshedCover ?: verifiedEdited.coverImageFile,
                        exportInfo = freshExportInfo,
                        outputRevision = nextRev,
                        visualConfigFingerprint = editVisualFp,
                        effectiveSubtitlePositionSummary = editPosLabel,
                        savedGalleryRevision = 0,
                        framingTelemetrySummary = editFramingSummary,
                        framingDecisionTrace = editFramingTrace,
                        status = ClipStatus.READY,
                        progress = 1f,
                        errorMessage = null
                    )
                } else if (hasPriorWorkingMp4) {
                    // V4.6 Safe Re-Render: never overwrite/destroy a working MP4 if re-export fails!
                    runCatching { outFile.delete() }
                    verifiedEdited.copy(
                        status = ClipStatus.READY,
                        progress = 1f,
                        errorMessage = "Yeniden işleme başarısız (önceki MP4 korundu): ${res.errorMessage}"
                    )
                } else {
                    verifiedEdited.copy(status = ClipStatus.FAILED, progress = 0f, errorMessage = res.errorMessage)
                }

                val newHistory = JobHistoryStore.updateClipInHistory(appCtx, updatedClip)
                updateIfCurrent(jobSeq) { s ->
                    s.copy(
                        isBusy = false,
                        overallProgress = 1f,
                        jobHistory = newHistory,
                        phaseMessage = if (res.success) "Klip ${verifiedEdited.index} güncellendi ✓" else "Klip ${verifiedEdited.index} hatası: ${res.errorMessage}",
                        toastMessage = if (!res.success && hasPriorWorkingMp4) "Yeniden işleme başarısız oldu; önceki çalışan MP4 korundu." else s.toastMessage,
                        clips = s.clips.map { if (it.id == verifiedEdited.id) updatedClip else it }
                    )
                }
                ClipProcessingService.stop(appCtx, if (res.success) "Klip ${verifiedEdited.index} hazır ✓" else null)
                withContext(Dispatchers.Main) { onDone(res.success) }
            } catch (e: Exception) {
                ClipProcessingService.stop(appCtx, null)
                val hasPriorWorkingMp4 = verifiedEdited.outputFile?.exists() == true && (verifiedEdited.outputFile?.length() ?: 0L) > 1024L
                val restoredClip = if (hasPriorWorkingMp4) {
                    verifiedEdited.copy(
                        status = ClipStatus.READY,
                        progress = 1f,
                        errorMessage = "Yeniden işleme başarısız (önceki MP4 korundu): ${e.message}"
                    )
                } else {
                    verifiedEdited.copy(status = ClipStatus.FAILED, errorMessage = e.message)
                }
                updateIfCurrent(jobSeq) { s ->
                    s.copy(
                        isBusy = false,
                        phaseMessage = "Yeniden işleme hatası: ${e.message}",
                        clips = s.clips.map { if (it.id == verifiedEdited.id) restoredClip else it }
                    )
                }
                withContext(Dispatchers.Main) { onDone(false) }
            } finally {
                if (isCurrentJob(jobSeq)) activeRenderEngine = null
                cropEngine.close()
            }
        }
    }

    /**
     * V4.9 Sidecar Subtitle-Only Save (§03):
     * Saves updated cues, timing offset, and style immediately for SRT/WebVTT export WITHOUT forcing
     * a video re-render! Burned-in MP4 pixels only change if the user explicitly triggers re-export.
     */
    fun saveClipSubtitlesOnly(
        context: Context,
        edited: ClipCandidate,
        onDone: (ClipCandidate) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        val sanitizedCues = SubtitleParser.enforceNonOverlapping(edited.subtitles, maxEndMs = edited.durationMs)
        val hash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildSubtitleContentHash(sanitizedCues)
        val updated = edited.copy(
            subtitles = sanitizedCues,
            subtitleProvenanceHash = hash,
            subtitleProvenanceNote = if (sanitizedCues.isNotEmpty()) {
                "SRT/VTT kaydedildi (${sanitizedCues.size} satır · Yakılı MP4 için yeniden render gerekir)"
            } else null
        )
        scope.launch {
            val newHistory = JobHistoryStore.updateClipInHistory(appCtx, updated)
            _state.update { s ->
                s.copy(
                    clips = s.clips.map { if (it.id == updated.id) updated else it },
                    jobHistory = newHistory,
                    toastMessage = "Altyazı değişiklikleri SRT/VTT için kaydedildi ✓ (Videodaki yakılı altyazıyı güncellemek için yeniden render edin)"
                )
            }
            withContext(Dispatchers.Main) { onDone(updated) }
        }
    }

    /**
     * V4.9 Single-Clip Subtitle Regeneration / Re-Transcription (§02e / §03):
     * Rebuilds ONLY this clip's subtitles WITHOUT re-running highlight selection or crop tracking!
     *  - When [reTranscribeFromAudio] is `true`: extracts ONLY `[clip.startMs, clip.endMs]` audio and runs
     *    fresh ASR solely for this clip (bypassing full-video cache).
     *  - When `false`: cleanly re-slices from the immutable source `rawGlobalSubtitles` (if matching
     *    `sourceFingerprint`) and re-applies VAD speech-onset alignment + glossary disambiguation.
     */
    suspend fun regenerateSubtitlesForClip(
        context: Context,
        clip: ClipCandidate,
        source: VideoMetadata,
        reTranscribeFromAudio: Boolean,
        onStatus: (String) -> Unit = {}
    ): Pair<List<SubtitleCue>, String> = withContext(Dispatchers.IO) {
        if (clip.sourceFingerprint.isNotBlank() && clip.sourceFingerprint != source.fingerprint) {
            return@withContext clip.subtitles to "Klip farklı bir kaynak videoya ait; yeniden altyazı üretimi engellendi."
        }
        val appCtx = context.applicationContext
        val cfg = _state.value.config
        val customGlossary = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.parseCustomGlossary(cfg.customGlossaryText)

        val baseClipCues: List<SubtitleCue>
        val sourceNote: String
        if (reTranscribeFromAudio) {
            val orchestrator = AIOrchestrator(
                keys = ApiKeyStore(appCtx),
                qualityProfileOverride = { cfg.aiQualityProfile },
                onUsageEvent = { recordUsageEvent(it) }
            )
            val asrRes = AsrPipeline(orchestrator, com.ravnex.clip.modelcenter.ModelCenterCatalog.modelStorageDir(appCtx)).transcribeSingleClipRange(
                sourcePath = source.localFilePath,
                sourceFingerprint = source.fingerprint,
                clipStartMs = clip.startMs,
                clipEndMs = clip.endMs,
                language = cfg.speechLanguage,
                workDir = File(appCtx.cacheDir, "asr_chunks"),
                onProgress = onStatus
            )
            if (!asrRes.success || asrRes.cues.isEmpty()) {
                return@withContext clip.subtitles to (asrRes.errorDetail ?: "Tek klip ASR başarısız oldu.")
            }
            baseClipCues = asrRes.cues
            sourceNote = "Klip sesi yeniden transkribe edildi (${asrRes.modelName ?: "ASR"} · ${baseClipCues.size} satır)"
        } else {
            val st = _state.value
            val immutableRaw = if (st.globalSubtitlesFingerprint == source.fingerprint) {
                st.rawGlobalSubtitles.ifEmpty { st.globalSubtitles }
            } else emptyList()
            if (immutableRaw.isEmpty()) {
                return@withContext clip.subtitles to "Ham transkript bellekte yok; 'Ses Dosyasından Yeniden Transkribe Et' seçeneğini kullanın."
            }
            onStatus("Ham transkriptten klip aralığı yeniden kesiliyor…")
            baseClipCues = SubtitleParser.sliceForClip(immutableRaw, clip.startMs, clip.endMs)
            sourceNote = "Ham transkriptten yeniden oluşturuldu (${baseClipCues.size} satır)"
        }

        // Apply clip-local acoustic onset alignment if audio envelope is cached for this source
        val audioEnv = cachedAudioAnalysis?.takeIf { it.first == source.fingerprint }?.second
        var refined = if (audioEnv != null && audioEnv.rmsEnvelope.isNotEmpty() && audioEnv.windowMs > 0) {
            val startIdx = (clip.startMs / audioEnv.windowMs).toInt().coerceIn(0, audioEnv.rmsEnvelope.lastIndex)
            val endIdx = (clip.endMs / audioEnv.windowMs).toInt().coerceIn(startIdx, audioEnv.rmsEnvelope.lastIndex)
            val sliceEnv = audioEnv.rmsEnvelope.copyOfRange(startIdx, (endIdx + 1).coerceAtMost(audioEnv.rmsEnvelope.size))
            com.ravnex.clip.subtitle.SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad(
                cues = baseClipCues,
                rmsEnvelope = sliceEnv,
                windowMs = audioEnv.windowMs,
                maxTimelineMs = clip.durationMs,
                hasAudioSpeechEnergy = audioEnv.hasSpeechEnergy
            ).cues
        } else {
            SubtitleParser.enforceNonOverlapping(baseClipCues, maxEndMs = clip.durationMs)
        }

        refined = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.disambiguateCues(
            cues = refined,
            customGlossary = customGlossary
        ).first

        val outMode = clip.subtitleStyle.outputMode
        if ((outMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY ||
                outMode == com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL) &&
            cfg.translateTo != LanguageOption.NONE &&
            refined.isNotEmpty()
        ) {
            onStatus("${cfg.translateTo.labelTr} çevirisi yenileniyor…")
            val orchestrator = AIOrchestrator(
                keys = ApiKeyStore(appCtx),
                qualityProfileOverride = { cfg.aiQualityProfile },
                onUsageEvent = { recordUsageEvent(it) }
            )
            val trOut = translateCuesResilient(
                cues = refined,
                targetLang = cfg.translateTo,
                sourceLang = cfg.speechLanguage,
                orchestrator = orchestrator,
                customGlossaryText = cfg.customGlossaryText
            ) { onStatus(it) }
            if (trOut.succeeded) {
                refined = trOut.cues
            }
        }

        val finalCues = SubtitleParser.enforceNonOverlapping(refined, maxEndMs = clip.durationMs)
        DiagnosticLogStore.record(
            appCtx,
            "SUB_REGEN",
            "clip=${clip.id.take(8)} reAsr=$reTranscribeFromAudio cues=${finalCues.size} range=${clip.startMs}..${clip.endMs}"
        )
        finalCues to "$sourceNote ✓ (Yakılı MP4'ü güncellemek için 'Uygula ve MP4'ü Yeniden Oluştur' kullanın)"
    }

    /** Updates SEO metadata and optionally re-renders the editable cover JPG at a chosen timestamp & headline. */
    fun updateClipSeoAndCover(
        context: Context,
        clip: ClipCandidate,
        updatedSeo: SeoPackage,
        coverTimestampMs: Long? = null,
        onDone: (ClipCandidate) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        scope.launch {
            var newCover = clip.coverImageFile
            val mp4 = clip.outputFile
            if (mp4 != null && mp4.exists()) {
                val jobId = clip.jobId.ifBlank { "covers" }
                val coversDir = File(JobHistoryStore.jobDir(appCtx, jobId), "covers").apply { mkdirs() }
                val dest = File(coversDir, "cover_${clip.id.take(8)}_${System.currentTimeMillis()}.jpg")
                newCover = if (coverTimestampMs != null) {
                    CoverFrameExtractor.renderCoverAtTimestamp(mp4, coverTimestampMs, updatedSeo.coverHeadline, dest)
                } else {
                    CoverFrameExtractor.generateBestCover(mp4, clip.exportInfo?.durationMs ?: clip.durationMs, updatedSeo.coverHeadline, dest)
                } ?: clip.coverImageFile
            }
            val updated = clip.copy(seo = updatedSeo, coverImageFile = newCover)
            val newHistory = JobHistoryStore.updateClipInHistory(appCtx, updated)
            _state.update { s ->
                s.copy(
                    clips = s.clips.map { if (it.id == clip.id) updated else it },
                    jobHistory = newHistory
                )
            }
            withContext(Dispatchers.Main) { onDone(updated) }
        }
    }

    /** V4.9+ §09: Regenerates ONLY the clip's SEO package (up to 5 titles + BrandProfile + QC) with ZERO video re-encode! */
    fun regenerateClipSeoOnly(
        context: Context,
        clip: ClipCandidate,
        platform: TargetPlatform,
        brandProfile: com.ravnex.clip.brand.BrandProfile? = null,
        useLiveYouTubeKeywords: Boolean = false,
        onDone: (ClipCandidate) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        scope.launch {
            val keys = ApiKeyStore(appCtx)
            val orch = AIOrchestrator(keys, onUsageEvent = { recordUsageEvent(it) })
            val seoLang = brandProfile?.targetLanguage ?: _state.value.config.seoLanguage
            val kwRes = if (useLiveYouTubeKeywords) {
                com.ravnex.clip.seo.YouTubeKeywordResearchAdapter().searchRelatedKeywords(
                    query = clip.seo?.primaryTitle?.ifBlank { clip.title } ?: clip.title,
                    oauthAccessToken = keys.getYouTubeAccessToken()
                )
            } else null
            val newSeo = com.ravnex.clip.seo.SeoStudioEngine.regenerateSingleClipSeo(
                clip = clip,
                platform = platform,
                orchestrator = orch,
                seoLanguage = seoLang,
                brandProfile = brandProfile,
                keywordResearch = kwRes
            )
            val updated = clip.copy(seo = newSeo)
            val newHistory = JobHistoryStore.updateClipInHistory(appCtx, updated)
            _state.update { s ->
                s.copy(
                    clips = s.clips.map { if (it.id == clip.id) updated else it },
                    jobHistory = newHistory
                )
            }
            withContext(Dispatchers.Main) { onDone(updated) }
        }
    }

    /** V4.9+ §10: Renders a layered CoverProject to JPG or PNG directly from the clip MP4 (zero video re-encode!). */
    fun renderLayeredCoverForClip(
        context: Context,
        clip: ClipCandidate,
        project: com.ravnex.clip.cover.CoverProject,
        updatedSeo: SeoPackage? = null,
        exportPng: Boolean = false,
        onDone: (ClipCandidate) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        scope.launch {
            var newCover = clip.coverImageFile
            val mp4 = clip.outputFile
            if (mp4 != null && mp4.exists()) {
                val jobId = clip.jobId.ifBlank { "covers" }
                val coversDir = File(JobHistoryStore.jobDir(appCtx, jobId), "covers").apply { mkdirs() }
                val ext = if (exportPng) "png" else "jpg"
                val dest = File(coversDir, "cover_studio_${clip.id.take(8)}_${System.currentTimeMillis()}.$ext")
                newCover = com.ravnex.clip.cover.CoverDesignEngine.renderCoverProject(mp4, project, dest, exportPng)
                    ?: clip.coverImageFile
                File(coversDir, "cover_project_${clip.id.take(8)}.json").writeText(project.toJsonString(), Charsets.UTF_8)
            }
            val updated = clip.copy(seo = updatedSeo ?: clip.seo, coverImageFile = newCover)
            val newHistory = JobHistoryStore.updateClipInHistory(appCtx, updated)
            _state.update { s ->
                s.copy(
                    clips = s.clips.map { if (it.id == clip.id) updated else it },
                    jobHistory = newHistory
                )
            }
            withContext(Dispatchers.Main) { onDone(updated) }
        }
    }

    /** Records a saved MediaStore Gallery URI + revision on a clip (active OR past jobHistory!) so external editors & social share reuse it cleanly. */
    fun markClipSavedGalleryUri(context: Context, clipId: String, galleryUri: String) {
        val appCtx = context.applicationContext
        scope.launch {
            var targetUpdated: ClipCandidate? = null
            _state.update { s ->
                val updatedActive = s.clips.map { c ->
                    if (c.id == clipId && c.exportInfo != null) {
                        c.copy(
                            exportInfo = c.exportInfo.copy(savedGalleryUri = galleryUri),
                            savedGalleryRevision = c.outputRevision
                        ).also { targetUpdated = it }
                    } else c
                }
                if (targetUpdated == null) {
                    for (job in s.jobHistory) {
                        val found = job.clips.firstOrNull { it.id == clipId && it.exportInfo != null }
                        if (found != null) {
                            targetUpdated = found.copy(
                                exportInfo = found.exportInfo!!.copy(savedGalleryUri = galleryUri),
                                savedGalleryRevision = found.outputRevision
                            )
                            break
                        }
                    }
                }
                s.copy(clips = updatedActive)
            }
            targetUpdated?.let {
                val hist = JobHistoryStore.updateClipInHistory(appCtx, it)
                _state.update { s -> s.copy(jobHistory = hist) }
            }
        }
    }

    data class TranslationOutcome(
        val cues: List<SubtitleCue>,
        val succeeded: Boolean,
        val providerLabel: String? = null,
        val failureReason: String? = null,
        val sameLanguageDetected: Boolean = false
    )

    /** Translates a single clip's subtitles on-demand using AI Orchestrator or free offline ML Kit Translate. */
    suspend fun translateSingleClipCues(
        context: Context,
        cues: List<SubtitleCue>,
        targetLang: LanguageOption
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        val cfg = _state.value.config
        val orchestrator = AIOrchestrator(ApiKeyStore(context.applicationContext), onUsageEvent = { recordUsageEvent(it) })
        translateCuesResilient(
            cues = cues,
            targetLang = targetLang,
            sourceLang = cfg.speechLanguage,
            orchestrator = orchestrator,
            customGlossaryText = cfg.customGlossaryText
        ) {}.cues
    }

    internal suspend fun translateCuesResilient(
        cues: List<SubtitleCue>,
        targetLang: LanguageOption,
        sourceLang: String,
        orchestrator: AIOrchestrator,
        customGlossaryText: String = "",
        ocrTerms: List<String> = emptyList(),
        onStatus: (String) -> Unit
    ): TranslationOutcome {
        if (cues.isEmpty()) {
            return TranslationOutcome(cues = cues, succeeded = true, providerLabel = "Boş")
        }
        if (targetLang == LanguageOption.NONE) {
            return TranslationOutcome(
                cues = cues,
                succeeded = false,
                failureReason = "Hedef çeviri dili seçilmedi."
            )
        }
        val normSrc = sourceLang.trim().lowercase().substringBefore('-').substringBefore('_')
        if (normSrc.isNotBlank() && normSrc != "auto" && normSrc == targetLang.baseIsoCode.lowercase()) {
            val mirrored = cues.map { it.copy(translatedText = it.text) }
            return TranslationOutcome(
                cues = mirrored,
                succeeded = true,
                providerLabel = "Aynı Dil (${targetLang.labelTr})",
                sameLanguageDetected = true
            )
        }

        val errors = mutableListOf<String>()
        if (orchestrator.hasAnyProviderFor(Task.TRANSLATION)) {
            val aiRes = runCatching {
                onStatus("AI ile ${targetLang.labelTr} çevirisi yapılıyor…")
                orchestrator.translateSubtitles(
                    cues = cues,
                    targetLanguage = targetLang,
                    customGlossaryText = customGlossaryText,
                    ocrTerms = ocrTerms
                )
            }
            if (aiRes.isSuccess) {
                val (translated, provRes) = aiRes.getOrThrow()
                if (translated.any { !it.translatedText.isNullOrBlank() }) {
                    return TranslationOutcome(
                        cues = translated,
                        succeeded = true,
                        providerLabel = provRes.provider.displayName
                    )
                } else {
                    errors += "AI çeviri boş döndü (${provRes.provider.displayName})"
                }
            } else {
                errors += "AI çeviri: ${aiRes.exceptionOrNull()?.message ?: "hatası"}"
            }
        }

        val parsedGlossary = com.ravnex.clip.subtitle.SubtitleContextDisambiguator.parseCustomGlossary(customGlossaryText)
        val offlineRes = runCatching {
            OnDeviceTranslator.translateCues(
                cues = cues,
                targetLanguage = targetLang,
                sourceLangHint = sourceLang,
                customGlossary = parsedGlossary,
                ocrTerms = ocrTerms,
                onStatus = onStatus
            )
        }
        if (offlineRes.isSuccess) {
            val translated = offlineRes.getOrThrow()
            if (translated.any { !it.translatedText.isNullOrBlank() }) {
                return TranslationOutcome(
                    cues = translated,
                    succeeded = true,
                    providerLabel = "Cihaz İçi ML Kit Çeviri"
                )
            } else {
                errors += "Cihaz içi çeviri boş döndü"
            }
        } else {
            errors += "Cihaz içi çeviri: ${offlineRes.exceptionOrNull()?.message ?: "model indirilemedi veya çevrimdışı"}"
        }

        return TranslationOutcome(
            cues = cues,
            succeeded = false,
            failureReason = errors.joinToString(" · ").ifBlank { "Çeviri tamamlanamadı." }
        )
    }

    /** Retries a single failed clip cleanly without re-running the entire multi-clip job! */
    fun retryFailedClip(context: Context, failedClip: ClipCandidate, onDone: (Boolean) -> Unit = {}) {
        reExportClip(context, failedClip.copy(status = ClipStatus.PENDING, errorMessage = null), onDone)
    }

    fun deleteClip(context: Context, clipId: String) {
        deleteClipsBatch(context, setOf(clipId))
    }

    /**
     * V4.9+ Bug B: Atomic multi-clip & job-group batch delete (works identically on active job AND past jobHistory!).
     * Strictly deletes ONLY the selected clip IDs and their private rendered MP4/cover files.
     * NEVER deletes gallery copies, source videos, unrelated jobs, presets, settings, or API keys.
     */
    fun deleteClipsBatch(context: Context, clipIds: Set<String>, onDone: (Int) -> Unit = {}) {
        if (clipIds.isEmpty()) {
            onDone(0)
            return
        }
        val appCtx = context.applicationContext
        scope.launch {
            var removedCount = 0
            val cur = _state.value
            val filesToDelete = mutableListOf<File>()
            cur.clips.filter { it.id in clipIds }.forEach { c ->
                c.outputFile?.let { filesToDelete += it }
                c.coverImageFile?.let { filesToDelete += it }
                removedCount++
            }
            cur.jobHistory.forEach { job ->
                job.clips.filter { it.id in clipIds }.forEach { c ->
                    c.outputFile?.let { filesToDelete += it }
                    c.coverImageFile?.let { filesToDelete += it }
                    if (cur.clips.none { it.id == c.id }) removedCount++
                }
            }
            var latestHistory = cur.jobHistory
            for (id in clipIds) {
                latestHistory = JobHistoryStore.deleteClipFromHistory(appCtx, id)
            }
            filesToDelete.distinctBy { it.absolutePath }.forEach { f ->
                runCatching { if (f.exists()) f.delete() }
            }
            _state.update { s ->
                s.copy(
                    clips = s.clips.filterNot { it.id in clipIds },
                    jobHistory = latestHistory
                )
            }
            onDone(removedCount)
        }
    }

    /**
     * V4.9+ Bug A: Saves user-drawn Manual Webcam & optional Game ROI strictly scoped to the current source video's
     * content fingerprint so manual ROI NEVER leaks onto a different source video!
     */
    fun setManualRoiForCurrentSource(
        webcamRoi: com.ravnex.clip.model.NormalizedCropRect?,
        gameRoi: com.ravnex.clip.model.NormalizedCropRect?
    ) {
        val fp = _state.value.source?.fingerprint.orEmpty()
        updateConfig { cfg ->
            cfg.copy(
                cropSettings = cfg.cropSettings.copy(
                    manualWebcamRoi = webcamRoi,
                    manualGameRoi = gameRoi,
                    manualRoiSourceFingerprint = if (webcamRoi != null || gameRoi != null) fp else ""
                )
            )
        }
        _state.update { st ->
            if (webcamRoi != null) {
                st.copy(webcamDetected = true, webcamConfidence = 0.99f)
            } else {
                st
            }
        }
    }

    /** V4.9+ Bug D: Manually merges two adjacent pending candidates during pre-render review (strictly bounded by maxDurationSec). */
    fun mergePendingCandidateWithNext(index: Int): Boolean {
        val st = _state.value
        val list = st.pendingReviewCandidates
        if (index < 0 || index >= list.lastIndex) return false
        val a = list[index]
        val b = list[index + 1]
        val mergedStart = minOf(a.startMs, b.startMs)
        val mergedEnd = maxOf(a.endMs, b.endMs)
        val maxMs = (st.config.maxDurationSec * 1000L).coerceAtLeast(10_000L)
        if (mergedEnd - mergedStart > maxMs) {
            postToast("Birleştirilen klip (${(mergedEnd - mergedStart) / 1000} sn) maksimum süre sınırını (${st.config.maxDurationSec} sn) aşıyor.")
            return false
        }
        val globalSubs = if (st.globalSubtitlesFingerprint == st.source?.fingerprint) {
            st.rawGlobalSubtitles.ifEmpty { st.globalSubtitles }
        } else emptyList()
        val mergedSubs = if (globalSubs.isNotEmpty()) {
            SubtitleParser.sliceForClip(globalSubs, mergedStart, mergedEnd)
        } else {
            (a.subtitles + b.subtitles).distinctBy { "${it.startMs}_${it.text}" }.sortedBy { it.startMs }
        }
        val mergedHash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildSubtitleContentHash(mergedSubs)
        val merged = a.copy(
            startMs = mergedStart,
            endMs = mergedEnd,
            title = a.title,
            score = ((a.score + b.score) * 0.5f + 2f).coerceAtMost(98f),
            reason = "Kullanıcı tarafından ardışık 2 aday tek klipte birleştirildi",
            subtitles = mergedSubs,
            subtitleProvenanceHash = mergedHash,
            subtitleProvenanceNote = if (mergedSubs.isNotEmpty()) "Birleştirildi (${mergedSubs.size} satır)" else null,
            cropTrack = emptyList(),
            cropMetrics = null,
            seo = null,
            outputFile = null,
            outputRevision = 1
        )
        val updated = list.toMutableList().apply {
            removeAt(index + 1)
            set(index, merged)
        }.mapIndexed { idx, c ->
            c.copy(
                index = idx + 1,
                partNumber = if (st.config.seriesPartNumberingEnabled) idx + 1 else c.partNumber
            )
        }
        _state.update { it.copy(pendingReviewCandidates = updated) }
        return true
    }

    /** V4.9+ Bug D: Manually splits a pending candidate at its clean midpoint (respecting minDurationSec). */
    fun splitPendingCandidate(index: Int): Boolean {
        val st = _state.value
        val list = st.pendingReviewCandidates
        if (index !in list.indices) return false
        val c = list[index]
        val minMs = (st.config.minDurationSec * 1000L).coerceAtLeast(3_000L)
        if (c.durationMs < minMs * 2L) {
            postToast("Bu klip ikiye bölünecek kadar uzun değil (en az ${st.config.minDurationSec * 2} sn gerekli).")
            return false
        }
        val mid = c.startMs + c.durationMs / 2L
        val globalSubs = if (st.globalSubtitlesFingerprint == st.source?.fingerprint) {
            st.rawGlobalSubtitles.ifEmpty { st.globalSubtitles }
        } else emptyList()
        val snapBoundary = globalSubs
            .map { it.endMs }
            .filter { it in (c.startMs + minMs)..(c.endMs - minMs) }
            .minByOrNull { kotlin.math.abs(it - mid) } ?: mid
        val firstSubs = if (globalSubs.isNotEmpty()) SubtitleParser.sliceForClip(globalSubs, c.startMs, snapBoundary)
            else SubtitleParser.sliceForClip(c.subtitles, 0L, snapBoundary - c.startMs)
        val secondSubs = if (globalSubs.isNotEmpty()) SubtitleParser.sliceForClip(globalSubs, snapBoundary, c.endMs)
            else SubtitleParser.sliceForClip(c.subtitles, snapBoundary - c.startMs, c.durationMs)
        val first = c.copy(
            id = java.util.UUID.randomUUID().toString(),
            endMs = snapBoundary,
            subtitles = firstSubs,
            subtitleProvenanceHash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildSubtitleContentHash(firstSubs),
            cropTrack = emptyList(),
            cropMetrics = null,
            seo = null,
            outputFile = null,
            outputRevision = 1
        )
        val second = c.copy(
            id = java.util.UUID.randomUUID().toString(),
            startMs = snapBoundary,
            title = "${c.title} (2)",
            subtitles = secondSubs,
            subtitleProvenanceHash = com.ravnex.clip.subtitle.SubtitleProvenanceEngine.buildSubtitleContentHash(secondSubs),
            cropTrack = emptyList(),
            cropMetrics = null,
            seo = null,
            outputFile = null,
            outputRevision = 1
        )
        val updated = list.toMutableList().apply {
            set(index, first)
            add(index + 1, second)
        }.mapIndexed { idx, item ->
            item.copy(
                index = idx + 1,
                partNumber = if (st.config.seriesPartNumberingEnabled) idx + 1 else item.partNumber
            )
        }
        _state.update { it.copy(pendingReviewCandidates = updated) }
        return true
    }

    /**
     * Clears ONLY temporary cache/staged/ASR files — NEVER deletes the user's finished saved clips!
     */
    fun clearCache(context: Context): Long {
        var freed = 0L
        listOf(
            File(context.cacheDir, "staged_sources"),
            File(context.cacheDir, "asr_chunks"),
            File(context.cacheDir, "exports"),
            File(context.filesDir, "ravnex_asr_checkpoints")
        ).forEach { dir ->
            dir.walkBottomUp().forEach { f ->
                if (f.isFile) {
                    freed += f.length()
                    runCatching { f.delete() }
                }
            }
        }
        return freed
    }

    fun clipOutputDir(context: Context): File =
        File(context.filesDir, "RAVNEX_CLIP").apply { mkdirs() }

    /** Lightweight content-type inference when VideoContentType.AUTO is selected; user override always wins. */
    fun inferContentType(
        selected: VideoContentType,
        meta: VideoMetadata,
        cues: List<SubtitleCue>
    ): VideoContentType {
        if (selected != VideoContentType.AUTO) return selected
        val nameLower = meta.displayName.lowercase()
        return when {
            listOf("game", "oyun", "valorant", "cs2", "lol", "pubg", "stream", "twitch", "facecam", "gameplay").any { it in nameLower } ->
                VideoContentType.GAMING
            listOf("podcast", "sohbet", "roportaj", "röportaj", "interview", "bolum", "bölüm").any { it in nameLower } ->
                VideoContentType.PODCAST_INTERVIEW
            listOf("ders", "egitim", "eğitim", "tutorial", "nasil", "nasıl", "rehber", "course").any { it in nameLower } ->
                VideoContentType.EDUCATION
            listOf("vlog", "gezi", "gunluk", "günlük").any { it in nameLower } ->
                VideoContentType.VLOG
            cues.mapNotNull { it.speakerLabel }.distinct().size >= 2 ->
                VideoContentType.PODCAST_INTERVIEW
            else -> VideoContentType.AUTO
        }
    }

    private fun buildShortSourceWarning(meta: VideoMetadata?, cfg: ExportConfig): String? {
        if (meta == null) return null
        val durSec = meta.durationMs / 1000.0
        val looksLikePreviousOutput = (
            meta.displayName.contains("ravnex_clip", ignoreCase = true) ||
                meta.displayName.contains("ravnex_edit", ignoreCase = true) ||
                (meta.displayHeight > meta.displayWidth && durSec <= 62.0)
            ) && durSec <= 65.0
        return when {
            looksLikePreviousOutput ->
                "Dikkat: '${meta.displayName}' (${"%.1f".format(durSec)} sn) daha önce üretilmiş bir çıktı klibine benziyor! Yanlışlıkla kısa çıktı videosunu kaynak seçmiş olabilirsiniz."
            meta.isShortForMultiClip(cfg.minDurationSec, cfg.clipCount) ->
                "Kısa kaynak uyarısı: Seçili video yalnızca ${"%.1f".format(durSec)} sn uzunluğunda. ${cfg.clipCount} adet ${cfg.minDurationSec}–${cfg.maxDurationSec} sn klip için kaynak yetersiz; yalnızca uygun sayıda anlamlı klip üretilebilir."
            else -> null
        }
    }

    private fun formatSec(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(total / 60L, total % 60L)
    }

    private fun availableStorageMb(dir: File): Long = try {
        val stat = StatFs(dir.absolutePath)
        stat.availableBytes / (1024L * 1024L)
    } catch (_: Throwable) {
        -1L
    }

    private fun updatePhase(
        context: Context,
        jobSeq: Long,
        message: String,
        progress: Float,
        stageDetail: String? = null,
        activeStageName: String? = null,
        isIndeterminate: Boolean = false,
        fallbackReason: String? = null
    ) {
        if (!isCurrentJob(jobSeq)) return
        val started = _state.value.jobStartedAtMs
        val elapsedNote = if (started > 0L) {
            val sec = ((System.currentTimeMillis() - started) / 1000L).coerceAtLeast(0L)
            "${sec / 60}:${"%02d".format(sec % 60)}"
        } else null
        val sub = listOfNotNull(stageDetail, elapsedNote?.let { "Geçen: $it" }).joinToString(" · ").ifBlank { null }
        val clamped = progress.coerceIn(0f, 1f)
        _state.update { s ->
            val monotonic = if (s.isBusy && clamped > 0f) maxOf(s.overallProgress, clamped) else clamped
            s.copy(
                phaseMessage = message,
                overallProgress = monotonic,
                stageDetail = stageDetail ?: s.stageDetail,
                activeStageName = activeStageName ?: s.activeStageName,
                isIndeterminateStage = isIndeterminate,
                fallbackReason = fallbackReason ?: s.fallbackReason
            )
        }
        ClipProcessingService.update(context, message, (_state.value.overallProgress * 100).toInt(), subText = sub)
    }
}

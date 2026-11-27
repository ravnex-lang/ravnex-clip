package com.ravnex.clip.pipeline

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.AiHighlightProposal
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.HighlightAnalyzer
import com.ravnex.clip.ai.OnDeviceTranslator
import com.ravnex.clip.ai.Task
import com.ravnex.clip.crop.SmartCropEngine
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoMetadata
import com.ravnex.clip.service.ClipProcessingService
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioExtractor
import com.ravnex.clip.video.ClipRenderEngine
import com.ravnex.clip.video.ClipRenderRequest
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.MediaInspector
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
import java.io.File

data class PipelineState(
    val source: VideoMetadata? = null,
    val config: ExportConfig = ExportConfig(),
    val globalSubtitles: List<SubtitleCue> = emptyList(),
    val transcriptionInfo: String? = null,
    val clips: List<ClipCandidate> = emptyList(),
    val isBusy: Boolean = false,
    val phaseMessage: String = "Galeriden bir video seçerek başlayın.",
    val overallProgress: Float = 0f,
    val activeProviderInfo: String? = null,
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null,
    val toastMessage: String? = null
)

/**
 * Application-scoped controller orchestrating the full RAVNEX Clip pipeline:
 *  Gallery Ingest -> Audio Extraction -> Turkish Auto-Transcription & Translation ->
 *  AI / On-Device Multi-Clip Selection (>=3 clips) -> ML Kit Dynamic Smart Crop ->
 *  GPU 1080p/2K/4K 24/30/45/60/90/120 FPS CFR MP4 Render + Centered Subtitle Burn-in.
 */
object ClipPipelineController {

    private const val TAG = "ClipPipeline"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(PipelineState())
    val state: StateFlow<PipelineState> = _state.asStateFlow()

    private var activeJob: Job? = null
    @Volatile
    private var activeRenderEngine: ClipRenderEngine? = null

    fun updateConfig(transform: (ExportConfig) -> ExportConfig) {
        _state.update { s ->
            val next = transform(s.config)
            val warns = s.source?.let { src ->
                DeviceCapabilities.qualityWarnings(src.displayWidth, src.displayHeight, src.fps, next.resolution, next.fps)
            }.orEmpty()
            s.copy(config = next, warnings = warns)
        }
    }

    fun consumeToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    fun postToast(msg: String) {
        _state.update { it.copy(toastMessage = msg) }
    }

    fun loadSourceVideo(context: Context, uri: Uri) {
        if (_state.value.isBusy) {
            postToast("Önce devam eden işlemi tamamlayın veya iptal edin.")
            return
        }
        scope.launch {
            _state.update {
                it.copy(
                    isBusy = true,
                    phaseMessage = "Video inceleniyor ve hazırlanıyor…",
                    errorMessage = null
                )
            }
            try {
                val meta = MediaInspector.stageAndInspect(context.applicationContext, uri)
                val cfg = _state.value.config
                val warns = DeviceCapabilities.qualityWarnings(
                    meta.displayWidth, meta.displayHeight, meta.fps, cfg.resolution, cfg.fps
                )
                _state.update {
                    it.copy(
                        source = meta,
                        globalSubtitles = emptyList(),
                        transcriptionInfo = null,
                        clips = emptyList(),
                        isBusy = false,
                        overallProgress = 0f,
                        warnings = warns,
                        phaseMessage = "Video hazır: ${meta.displayName} (${meta.displayWidth}×${meta.displayHeight} · ${"%.1f".format(meta.fps)} FPS)"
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

    fun cancel() {
        activeRenderEngine?.cancel()
        activeJob?.cancel()
        activeJob = null
        _state.update {
            it.copy(isBusy = false, phaseMessage = "İşlem kullanıcı tarafından iptal edildi.")
        }
    }

    /**
     * Runs the complete multi-clip production pipeline end-to-end.
     * Supports optional [customProposals] (from Subscription Bridge) and [overrideSubtitles] (from SRT import or E2E test).
     */
    fun generateClips(
        context: Context,
        customProposals: List<AiHighlightProposal>? = null,
        customSourceLabel: String? = null,
        overrideSubtitles: List<SubtitleCue>? = null,
        onFinished: (List<ClipCandidate>) -> Unit = {}
    ) {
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

        val appCtx = context.applicationContext
        val cfg = current.config

        activeJob = scope.launch {
            val keyStore = ApiKeyStore(appCtx)
            val orchestrator = AIOrchestrator(keyStore) { statusMsg ->
                _state.update { it.copy(activeProviderInfo = statusMsg) }
            }
            val cropEngine = SmartCropEngine()
            val outDir = clipOutputDir(appCtx)
            val asrDir = File(appCtx.cacheDir, "asr_chunks").apply { mkdirs() }
            val runWarnings = DeviceCapabilities.qualityWarnings(
                src.displayWidth, src.displayHeight, src.fps, cfg.resolution, cfg.fps
            ).toMutableList()

            ClipProcessingService.start(appCtx, "Video analiz ediliyor…")
            _state.update {
                it.copy(
                    isBusy = true,
                    clips = emptyList(),
                    overallProgress = 0.03f,
                    errorMessage = null,
                    warnings = runWarnings,
                    phaseMessage = "Başlatılıyor…"
                )
            }

            try {
                // Step 1: Automatic Turkish Speech Transcription (Groq Whisper / OpenAI / Gemini Audio)
                var globalCues = overrideSubtitles ?: current.globalSubtitles
                var trInfo = current.transcriptionInfo

                if (overrideSubtitles == null && cfg.subtitleStyle.enabled && src.hasAudio && globalCues.isEmpty()) {
                    if (orchestrator.hasAnyProviderFor(Task.TRANSCRIPTION)) {
                        updatePhase(appCtx, "Ses ayrıştırılıyor (Türkçe altyazı için)…", 0.08f)
                        val chunks = AudioExtractor.extractAudioChunksForAsr(src.localFilePath, asrDir, src.durationMs)
                        if (chunks.isNotEmpty()) {
                            try {
                                updatePhase(appCtx, "Türkçe otomatik altyazı oluşturuluyor…", 0.14f)
                                val asrRes = orchestrator.transcribeChunks(chunks, cfg.speechLanguage)
                                globalCues = asrRes.cues
                                trInfo = "${asrRes.provider.displayName} · ${asrRes.model} (${globalCues.size} satır)"
                                _state.update { it.copy(globalSubtitles = globalCues, transcriptionInfo = trInfo) }
                            } catch (e: Exception) {
                                Log.w(TAG, "Transcription failed: ${e.message}")
                                runWarnings += "Otomatik altyazı üretilemedi (${e.message}). Klipler altyazısız oluşturulacak; sonradan elle ekleyebilirsiniz."
                            } finally {
                                chunks.forEach { runCatching { it.file.delete() } }
                            }
                        }
                    } else {
                        runWarnings += "Otomatik Türkçe konuşma tanıma için Hesaplar sekmesinden Groq veya Gemini API anahtarınızı ekleyin. Klipler hazırlandıktan sonra altyazı ekleyebilir veya SRT içe aktarabilirsiniz."
                    }
                }

                // Step 2: Optional Auto-Translation (AI Provider -> Free Offline ML Kit Translate fallback)
                var effectiveSubStyle = cfg.subtitleStyle
                if (globalCues.isNotEmpty() && cfg.translateTo != LanguageOption.NONE) {
                    updatePhase(appCtx, "Altyazılar ${cfg.translateTo.labelTr} diline çevriliyor…", 0.22f)
                    globalCues = translateCuesResilient(globalCues, cfg.translateTo, cfg.speechLanguage, orchestrator) { st ->
                        updatePhase(appCtx, st, 0.24f)
                    }
                    if (effectiveSubStyle.translationMode == TranslationDisplayMode.ORIGINAL_ONLY) {
                        effectiveSubStyle = effectiveSubStyle.copy(translationMode = TranslationDisplayMode.DUAL_BILINGUAL)
                    }
                    _state.update { it.copy(globalSubtitles = globalCues) }
                }

                // Step 3: Multi-clip Meaningful Highlight Selection (>=3 clips when video duration allows)
                updatePhase(appCtx, "Anlamlı klip bölümleri belirleniyor…", 0.28f)
                val candidates: List<ClipCandidate> = if (!customProposals.isNullOrEmpty()) {
                    customProposals.mapIndexed { idx, p ->
                        ClipCandidate(
                            index = idx + 1,
                            title = p.title,
                            startMs = p.startMs,
                            endMs = p.endMs,
                            score = p.score,
                            reason = p.reason,
                            selectionSource = customSourceLabel ?: "Abonelik Köprüsü",
                            cropMode = cfg.cropMode,
                            manualFocusX = cfg.manualFocusX,
                            manualFocusY = cfg.manualFocusY,
                            manualZoom = cfg.manualZoom,
                            subtitles = SubtitleParser.sliceForClip(globalCues, p.startMs, p.endMs),
                            subtitleStyle = effectiveSubStyle
                        )
                    }
                } else {
                    val analyzer = HighlightAnalyzer(orchestrator)
                    analyzer.analyzeAndSelect(
                        sourcePath = src.localFilePath,
                        durationMs = src.durationMs,
                        minSec = cfg.minDurationSec,
                        maxSec = cfg.maxDurationSec,
                        requestedCount = cfg.clipCount,
                        globalCues = globalCues,
                        defaultCropMode = cfg.cropMode,
                        manualFocusX = cfg.manualFocusX,
                        manualFocusY = cfg.manualFocusY,
                        manualZoom = cfg.manualZoom,
                        subtitleStyle = effectiveSubStyle
                    ) { msg -> updatePhase(appCtx, msg, 0.30f) }
                }

                _state.update { it.copy(clips = candidates, warnings = runWarnings.distinct()) }

                // Step 4: Isolated Per-Clip Smart Crop Tracking + GPU 9:16 CFR Encoding
                val totalClips = candidates.size.coerceAtLeast(1)
                val stamp = System.currentTimeMillis()
                val updatedClips = candidates.toMutableList()

                for (i in updatedClips.indices) {
                    val clip = updatedClips[i]
                    val baseProgress = 0.32f + (i.toFloat() / totalClips) * 0.68f
                    val clipSpan = 0.68f / totalClips

                    try {
                        updatedClips[i] = clip.copy(status = ClipStatus.TRACKING, progress = 0.05f, errorMessage = null)
                        _state.update { it.copy(clips = updatedClips.toList()) }
                        updatePhase(appCtx, "Klip ${i + 1}/$totalClips: Akıllı kadraj takibi…", baseProgress)

                        val cropTrack = cropEngine.computeCropTrack(
                            sourcePath = src.localFilePath,
                            startMs = clip.startMs,
                            endMs = clip.endMs,
                            mode = clip.cropMode,
                            manualFocusX = clip.manualFocusX,
                            manualFocusY = clip.manualFocusY,
                            manualZoom = clip.manualZoom
                        ) { p ->
                            val cp = 0.05f + p * 0.20f
                            updatedClips[i] = updatedClips[i].copy(progress = cp)
                            _state.update { it.copy(clips = updatedClips.toList(), overallProgress = baseProgress + cp * clipSpan) }
                        }

                        updatedClips[i] = updatedClips[i].copy(
                            cropTrack = cropTrack,
                            status = ClipStatus.ENCODING,
                            progress = 0.25f
                        )
                        _state.update { it.copy(clips = updatedClips.toList()) }
                        updatePhase(appCtx, "Klip ${i + 1}/$totalClips: ${cfg.resolution.label} ${cfg.fps.fps} FPS kodlanıyor…", baseProgress + clipSpan * 0.25f)

                        val outFile = File(outDir, "ravnex_${stamp}_clip${i + 1}.mp4")
                        val engine = ClipRenderEngine()
                        activeRenderEngine = engine

                        val res = engine.renderClip(
                            ClipRenderRequest(
                                sourcePath = src.localFilePath,
                                outputFile = outFile,
                                startMs = clip.startMs,
                                endMs = clip.endMs,
                                resolution = cfg.resolution,
                                targetFps = cfg.fps.fps,
                                cropMode = clip.cropMode,
                                cropTrack = cropTrack,
                                subtitles = clip.subtitles,
                                subtitleStyle = clip.subtitleStyle,
                                enhancement = cfg.enhancement
                            )
                        ) { p ->
                            val cp = 0.25f + p * 0.75f
                            updatedClips[i] = updatedClips[i].copy(progress = cp)
                            val overall = (baseProgress + cp * clipSpan).coerceIn(0f, 0.99f)
                            _state.update { it.copy(clips = updatedClips.toList(), overallProgress = overall) }
                            ClipProcessingService.update(appCtx, "Klip ${i + 1}/$totalClips işleniyor (%${(overall * 100).toInt()})", (overall * 100).toInt())
                        }
                        activeRenderEngine = null

                        updatedClips[i] = if (res.success && res.outputFile != null) {
                            updatedClips[i].copy(
                                outputFile = res.outputFile,
                                exportInfo = res.info,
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
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Clip ${i + 1} failed (isolated)", e)
                        updatedClips[i] = updatedClips[i].copy(
                            status = ClipStatus.FAILED,
                            progress = 0f,
                            errorMessage = e.message ?: e.javaClass.simpleName
                        )
                    }
                    _state.update { it.copy(clips = updatedClips.toList()) }
                }

                val okCount = updatedClips.count { it.status == ClipStatus.READY }
                val summary = if (okCount > 0) {
                    "$okCount/${updatedClips.size} klip hazır (${cfg.resolution.label} · ${cfg.fps.fps} FPS) ✓"
                } else {
                    "Klipler oluşturulamadı — ayrıntılar için klip kartlarını kontrol edin."
                }
                _state.update {
                    it.copy(
                        isBusy = false,
                        overallProgress = 1f,
                        phaseMessage = summary,
                        errorMessage = if (okCount == 0) updatedClips.firstOrNull()?.errorMessage else null
                    )
                }
                ClipProcessingService.stop(appCtx, summary)
                withContext(Dispatchers.Main) { onFinished(updatedClips.toList()) }
            } catch (_: CancellationException) {
                ClipProcessingService.stop(appCtx, null)
                _state.update { it.copy(isBusy = false, phaseMessage = "İşlem iptal edildi.") }
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline failed", e)
                ClipProcessingService.stop(appCtx, null)
                _state.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "İşleme hatası: ${e.message}",
                        phaseMessage = "Hata oluştu."
                    )
                }
            } finally {
                activeRenderEngine = null
                cropEngine.close()
            }
        }
    }

    /** Re-renders a single edited clip (after trim, manual crop, subtitle edit, or translation) without re-analyzing the source. */
    fun reExportClip(context: Context, edited: ClipCandidate, onDone: (Boolean) -> Unit = {}) {
        val current = _state.value
        val src = current.source ?: return
        if (current.isBusy) {
            postToast("Başka bir işlem sürüyor.")
            return
        }
        val appCtx = context.applicationContext
        val cfg = current.config

        activeJob = scope.launch {
            val cropEngine = SmartCropEngine()
            ClipProcessingService.start(appCtx, "Klip ${edited.index} yeniden oluşturuluyor…")
            _state.update { s ->
                s.copy(
                    isBusy = true,
                    phaseMessage = "Klip ${edited.index} yeniden işleniyor…",
                    clips = s.clips.map { if (it.id == edited.id) edited.copy(status = ClipStatus.TRACKING, progress = 0.05f, errorMessage = null) else it }
                )
            }
            try {
                val track = cropEngine.computeCropTrack(
                    sourcePath = src.localFilePath,
                    startMs = edited.startMs,
                    endMs = edited.endMs,
                    mode = edited.cropMode,
                    manualFocusX = edited.manualFocusX,
                    manualFocusY = edited.manualFocusY,
                    manualZoom = edited.manualZoom
                )
                val outFile = File(clipOutputDir(appCtx), "ravnex_edit_${System.currentTimeMillis()}_clip${edited.index}.mp4")
                val engine = ClipRenderEngine()
                activeRenderEngine = engine

                val res = engine.renderClip(
                    ClipRenderRequest(
                        sourcePath = src.localFilePath,
                        outputFile = outFile,
                        startMs = edited.startMs,
                        endMs = edited.endMs,
                        resolution = cfg.resolution,
                        targetFps = cfg.fps.fps,
                        cropMode = edited.cropMode,
                        cropTrack = track,
                        subtitles = edited.subtitles,
                        subtitleStyle = edited.subtitleStyle,
                        enhancement = cfg.enhancement
                    )
                ) { p ->
                    _state.update { s ->
                        s.copy(
                            overallProgress = p,
                            clips = s.clips.map { if (it.id == edited.id) it.copy(status = ClipStatus.ENCODING, progress = p) else it }
                        )
                    }
                }
                activeRenderEngine = null

                _state.update { s ->
                    s.copy(
                        isBusy = false,
                        overallProgress = 1f,
                        phaseMessage = if (res.success) "Klip ${edited.index} güncellendi ✓" else "Klip ${edited.index} hatası: ${res.errorMessage}",
                        clips = s.clips.map {
                            if (it.id == edited.id) {
                                if (res.success && res.outputFile != null) {
                                    edited.copy(
                                        cropTrack = track,
                                        outputFile = res.outputFile,
                                        exportInfo = res.info,
                                        status = ClipStatus.READY,
                                        progress = 1f,
                                        errorMessage = null
                                    )
                                } else {
                                    edited.copy(status = ClipStatus.FAILED, progress = 0f, errorMessage = res.errorMessage)
                                }
                            } else it
                        }
                    )
                }
                ClipProcessingService.stop(appCtx, if (res.success) "Klip ${edited.index} hazır ✓" else null)
                withContext(Dispatchers.Main) { onDone(res.success) }
            } catch (e: Exception) {
                ClipProcessingService.stop(appCtx, null)
                _state.update { s ->
                    s.copy(
                        isBusy = false,
                        phaseMessage = "Yeniden işleme hatası: ${e.message}",
                        clips = s.clips.map { if (it.id == edited.id) edited.copy(status = ClipStatus.FAILED, errorMessage = e.message) else it }
                    )
                }
                withContext(Dispatchers.Main) { onDone(false) }
            } finally {
                activeRenderEngine = null
                cropEngine.close()
            }
        }
    }

    /** Translates a single clip's subtitles on-demand using AI Orchestrator or free offline ML Kit Translate. */
    suspend fun translateSingleClipCues(
        context: Context,
        cues: List<SubtitleCue>,
        targetLang: LanguageOption
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        val orchestrator = AIOrchestrator(ApiKeyStore(context.applicationContext))
        translateCuesResilient(cues, targetLang, _state.value.config.speechLanguage, orchestrator) {}
    }

    private suspend fun translateCuesResilient(
        cues: List<SubtitleCue>,
        targetLang: LanguageOption,
        sourceLang: String,
        orchestrator: AIOrchestrator,
        onStatus: (String) -> Unit
    ): List<SubtitleCue> {
        if (cues.isEmpty() || targetLang == LanguageOption.NONE) return cues
        if (orchestrator.hasAnyProviderFor(Task.TRANSLATION)) {
            runCatching {
                onStatus("AI ile ${targetLang.labelTr} çevirisi yapılıyor…")
                return orchestrator.translateSubtitles(cues, targetLang).first
            }
        }
        return runCatching {
            OnDeviceTranslator.translateCues(cues, targetLang, sourceLang, onStatus)
        }.getOrElse { cues }
    }

    fun deleteClip(clipId: String) {
        _state.update { s ->
            val target = s.clips.firstOrNull { it.id == clipId }
            runCatching { target?.outputFile?.delete() }
            s.copy(clips = s.clips.filterNot { it.id == clipId })
        }
    }

    fun clearCache(context: Context): Long {
        var freed = 0L
        listOf(
            File(context.cacheDir, "staged_sources"),
            File(context.cacheDir, "asr_chunks"),
            File(context.cacheDir, "exports"),
            clipOutputDir(context)
        ).forEach { dir ->
            dir.listFiles()?.forEach { f ->
                freed += f.length()
                runCatching { f.delete() }
            }
        }
        return freed
    }

    fun clipOutputDir(context: Context): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "RAVNEX_CLIP").apply { mkdirs() }

    private fun updatePhase(context: Context, message: String, progress: Float) {
        _state.update { it.copy(phaseMessage = message, overallProgress = progress) }
        ClipProcessingService.update(context, message, (progress * 100).toInt())
    }
}

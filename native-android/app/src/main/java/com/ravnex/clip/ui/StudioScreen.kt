package com.ravnex.clip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.BlurPolicy
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.DirectorEditMode
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.OutputDimensionMath
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.RenderEngineMode
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SplitPreference
import com.ravnex.clip.model.SubtitleAnimation
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleSizingMode
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoCodecPreference
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.SupportLevel
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioScreen(
    state: PipelineState,
    onPickVideo: () -> Unit,
    onPickMultipleVideos: () -> Unit = {},
    onOpenAccounts: () -> Unit,
    onNavigateToClips: () -> Unit
) {
    val context = LocalContext.current
    val keyStore = remember(context) { ApiKeyStore(context) }
    val safeProviders = remember(state.isBusy, state.activeProviderInfo) { keyStore.activeSafeProviders() }
    val freeOnlyMode = remember(state.isBusy, state.activeProviderInfo) { keyStore.isFreeOnlyMode() }
    val cfg = state.config
    val srcW = state.source?.displayWidth ?: 1920
    val srcH = state.source?.displayHeight ?: 1080
    val primaryRatio = cfg.primaryAspectRatio
    val (primaryOutW, primaryOutH) = remember(primaryRatio, cfg.resolution, srcW, srcH, cfg.customWidth, cfg.customHeight) {
        cfg.resolution.resolveDimensions(primaryRatio, srcW, srcH, cfg.customWidth, cfg.customHeight)
    }
    val capCheck = remember(primaryOutW, primaryOutH, cfg.fps, cfg.videoCodec) {
        DeviceCapabilities.checkSupportForDimensions(primaryOutW, primaryOutH, cfg.fps.fps, cfg.videoCodec)
    }
    var showShortConfirmDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showManualRoiDialog by remember { mutableStateOf(false) }
    var showAsrSrtPaste by remember { mutableStateOf(false) }
    var asrSrtDraft by remember { mutableStateOf("") }
    var multiFormatEnabled by remember { mutableStateOf(cfg.outputAspectRatios.size > 1) }
    var selectedSubtitleCategory by remember { mutableStateOf("Tümü") }

    val manualRoiMatchesCurrentSource = state.source != null &&
        cfg.cropSettings.manualWebcamRoi != null &&
        cfg.cropSettings.manualRoiSourceFingerprint.isNotBlank() &&
        cfg.cropSettings.manualRoiSourceFingerprint == state.source.fingerprint

    fun launchGeneration(allowOutOfRangeShort: Boolean = false) {
        ClipPipelineController.generateClips(
            context = context,
            allowOutOfRangeShortSource = allowOutOfRangeShort
        ) { clips ->
            if (clips.isNotEmpty()) onNavigateToClips()
        }
    }

    if (showManualRoiDialog && state.source != null) {
        ManualRoiPickerDialog(
            source = state.source,
            initialWebcamRoi = if (manualRoiMatchesCurrentSource) cfg.cropSettings.manualWebcamRoi else null,
            initialGameRoi = if (manualRoiMatchesCurrentSource) cfg.cropSettings.manualGameRoi else null,
            onDismiss = { showManualRoiDialog = false },
            onSave = { camRoi, gameRoi ->
                showManualRoiDialog = false
                ClipPipelineController.setManualRoiForCurrentSource(camRoi, gameRoi)
                ClipPipelineController.postToast(
                    if (camRoi != null) "Manuel Webcam ROI bu video için kaydedildi ✓"
                    else "Manuel ROI temizlendi — otomatik algılama aktif"
                )
            }
        )
    }

    if (showHelpDialog) {
        HelpCenterDialog(
            onDismiss = { showHelpDialog = false },
            onOpenAccounts = {
                showHelpDialog = false
                onOpenAccounts()
            }
        )
    }

    if (showShortConfirmDialog && state.shortSourceWarning != null) {
        AlertDialog(
            onDismissRequest = { showShortConfirmDialog = false },
            containerColor = RavnexColors.Surface,
            title = { Text("Kısa / Çıktı Kaynak Uyarısı", color = RavnexColors.Warning, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "${state.shortSourceWarning}\n\nYine de bu kaynak videodan mevcut uygun klip sayısıyla üretim yapmak istiyor musunuz?",
                    color = RavnexColors.TextPrimary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showShortConfirmDialog = false
                        launchGeneration(allowOutOfRangeShort = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Evet, Devam Et") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showShortConfirmDialog = false }) { Text("Farklı Video Seç") }
            }
        )
    }

    // V4.6 Explicit TARGET_ONLY Translation Failure Dialog (NEVER silently leaks original language!)
    state.pendingTranslationFailureReason?.let { trReason ->
        AlertDialog(
            onDismissRequest = { ClipPipelineController.dismissPendingTranslationFailure() },
            containerColor = RavnexColors.Surface,
            title = { Text("Hedef Dil Çevirisi Başarısız Oldu", color = RavnexColors.Error, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(trReason, color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Text(
                        "'Yalnızca Hedef Dil' modunda çeviri başarısız olduğunda kaynak dil sessizce videoya yakılmaz. Tekrar deneyebilir, Hesaplar'dan çeviri sağlayıcısı ekleyebilir veya açıkça altyazısız devam edebilirsiniz.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        ClipPipelineController.retryTranslationAndGenerate(context) { clips ->
                            if (clips.isNotEmpty()) onNavigateToClips()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Tekrar Dene", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        ClipPipelineController.dismissPendingTranslationFailure()
                        onOpenAccounts()
                    }) { Text("Hesaplar", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        ClipPipelineController.continueGenerationWithoutTranslationSubtitles(context) { clips ->
                            if (clips.isNotEmpty()) onNavigateToClips()
                        }
                    }) { Text("Altyazısız Devam", fontSize = 11.sp, color = RavnexColors.Warning) }
                }
            }
        )
    }

    // V4.6 Optional Pre-Render Candidate Review Dialog (only shown when user enables reviewCandidatesBeforeRender!)
    if (state.pendingReviewCandidates.isNotEmpty()) {
        var selectedIds by remember(state.pendingReviewCandidates) {
            mutableStateOf(state.pendingReviewCandidates.map { it.id }.toSet())
        }
        AlertDialog(
            onDismissRequest = { ClipPipelineController.dismissCandidateReview() },
            containerColor = RavnexColors.Surface,
            title = {
                Text(
                    "Render Öncesi Aday Önizleme (${selectedIds.size}/${state.pendingReviewCandidates.size})",
                    color = RavnexColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Kodlanmasını istediğiniz adayları seçili bırakın. Sıra: ${cfg.clipOrderMode.labelTr.substringBefore(" (")}",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    state.pendingReviewCandidates.forEachIndexed { idx, cand ->
                        val isChecked = cand.id in selectedIds
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isChecked) RavnexColors.Accent.copy(alpha = 0.14f) else RavnexColors.SurfaceElevated)
                                .clickable {
                                    selectedIds = if (isChecked) selectedIds - cand.id else selectedIds + cand.id
                                }
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(if (isChecked) "☑" else "☐", color = if (isChecked) RavnexColors.Accent else RavnexColors.TextSecondary, fontSize = 16.sp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${cand.resolvedPartLabel?.let { "$it · " } ?: ""}${cand.title} [${cand.aspectRatio.shortLabel}]",
                                        color = RavnexColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "${formatMs(cand.startMs)} → ${formatMs(cand.endMs)} (${"%.0f".format(cand.durationMs / 1000.0)} sn) · %${cand.score.toInt()}",
                                        color = RavnexColors.TextSecondary,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (idx < state.pendingReviewCandidates.lastIndex) {
                                    OutlinedButton(
                                        onClick = { ClipPipelineController.mergePendingCandidateWithNext(idx) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) { Text("Sonrakiyle Birleştir", fontSize = 10.sp, color = RavnexColors.Purple) }
                                }
                                if (cand.durationMs >= cfg.minDurationSec * 2000L) {
                                    OutlinedButton(
                                        onClick = { ClipPipelineController.splitPendingCandidate(idx) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) { Text("İkiye Böl", fontSize = 10.sp, color = RavnexColors.Warning) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = selectedIds.isNotEmpty(),
                    onClick = { ClipPipelineController.confirmCandidateReviewAndRender(context, selectedIds) },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Seçilenleri Render Et (${selectedIds.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { ClipPipelineController.dismissCandidateReview() }) {
                    Text("İptal", fontSize = 12.sp, color = RavnexColors.TextSecondary)
                }
            }
        )
    }

    // V4 Explicit ASR Failure Choice Dialog: Retry / Import SRT-VTT / Continue Without Subtitles
    state.pendingAsrFailureReason?.let { asrReason ->
        AlertDialog(
            onDismissRequest = {
                showAsrSrtPaste = false
                ClipPipelineController.dismissPendingAsrFailure()
            },
            containerColor = RavnexColors.Surface,
            title = { Text("Otomatik Altyazı Oluşturulamadı", color = RavnexColors.Error, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(asrReason, color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Text(
                        "Altyazısız üretim sessizce başarılı sayılmaz. Tekrar deneyebilir, hazır SRT/VTT yapıştırabilir veya açıkça altyazısız devam edebilirsiniz.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    if (showAsrSrtPaste) {
                        OutlinedTextField(
                            value = asrSrtDraft,
                            onValueChange = { asrSrtDraft = it },
                            label = { Text("SRT veya WebVTT yapıştırın") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = asrSrtDraft.isNotBlank(),
                            onClick = {
                                val count = ClipPipelineController.importSubtitlesForCurrentSource(
                                    context = context,
                                    rawText = asrSrtDraft,
                                    autoStartGeneration = true
                                ) { clips -> if (clips.isNotEmpty()) onNavigateToClips() }
                                if (count > 0) {
                                    showAsrSrtPaste = false
                                    asrSrtDraft = ""
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                        ) { Text("SRT/VTT ile Devam Et", fontSize = 12.sp) }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAsrSrtPaste = false
                        ClipPipelineController.retryAsrAndGenerate(context) { clips ->
                            if (clips.isNotEmpty()) onNavigateToClips()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Tekrar Dene", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { showAsrSrtPaste = !showAsrSrtPaste }) {
                        Text("SRT İçe Aktar", fontSize = 11.sp, color = RavnexColors.Purple)
                    }
                    OutlinedButton(onClick = {
                        showAsrSrtPaste = false
                        ClipPipelineController.dismissPendingAsrFailure()
                        onOpenAccounts()
                    }) { Text("Hesaplar", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        showAsrSrtPaste = false
                        ClipPipelineController.continueGenerationWithoutSubtitles(context) { clips ->
                            if (clips.isNotEmpty()) onNavigateToClips()
                        }
                    }) { Text("Altyazısız Devam", fontSize = 11.sp, color = RavnexColors.Warning) }
                }
            }
        )
    }

    val reducedMotion = remember {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }
    var studioSearchQuery by remember { mutableStateOf("") }
    var expandAspect by remember { mutableStateOf(false) }
    var expandContent by remember { mutableStateOf(true) }
    var expandWatermark by remember { mutableStateOf(false) }
    var expandQuality by remember { mutableStateOf(false) }
    var expandDirector by remember { mutableStateOf(false) }
    var expandSubtitles by remember { mutableStateOf(false) }
    var showStandaloneWatermarkStudio by remember { mutableStateOf(false) }
    val activeBrandProfiles = remember(context, showStandaloneWatermarkStudio) {
        com.ravnex.clip.brand.BrandProfileStore.loadAll(context)
    }
    val activeBrandName = remember(activeBrandProfiles) {
        activeBrandProfiles.first.firstOrNull { it.id == activeBrandProfiles.second }?.name ?: "Profilsiz"
    }
    val detectedConflicts = remember(cfg) { cfg.detectConflictingSettings() }

    if (showStandaloneWatermarkStudio) {
        WatermarkStudioDialog(
            initialStyle = cfg.subtitleStyle,
            hasActivePartBadge = cfg.burnPartBadgeOnVideo,
            previewBackground = null,
            sourceVideoPath = state.source?.localFilePath,
            sourceDurationMs = state.source?.durationMs ?: 0L,
            aspectRatio = (cfg.outputAspectRatios.firstOrNull()?.let { it.ratioW.toFloat() / it.ratioH.toFloat() } ?: (9f / 16f)),
            onApply = { updatedWm ->
                ClipPipelineController.updateConfig {
                    it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = updatedWm))
                }
            },
            onDismiss = { showStandaloneWatermarkStudio = false }
        )
    }

    fun sectionMatchesSearch(keywords: String): Boolean {
        val q = studioSearchQuery.trim()
        return q.isEmpty() || keywords.contains(q, ignoreCase = true)
    }

    Column(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Brand Header (compact & 360dp-safe!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("RAVNEX", color = RavnexColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Black, maxLines = 1, softWrap = false)
                    Text("CLIP", color = RavnexColors.Accent, fontSize = 20.sp, fontWeight = FontWeight.Black, maxLines = 1, softWrap = false)
                }
                Text(
                    com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_tagline),
                    color = RavnexColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { showHelpDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(26.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_guide_short), fontSize = 10.sp, color = RavnexColors.TextPrimary, maxLines = 1)
                    }
                    StatusPill(
                        text = if (safeProviders.isEmpty()) com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_offline_badge) else "${safeProviders.size} AI",
                        color = if (safeProviders.isEmpty()) RavnexColors.Warning else RavnexColors.Success
                    )
                }
                if (freeOnlyMode) {
                    StatusPill(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_free_mode_badge), RavnexColors.Success)
                }
            }
        }

        // V4.9.2 Compact Live Quick-Summary Strip (scan active setup in < 2 sec)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val ratiosTxt = cfg.outputAspectRatios.joinToString("+") { it.shortLabel }
            StatusPill("$ratiosTxt · ${cfg.resolution.label} ${cfg.fps.fps}fps", RavnexColors.Purple)
            StatusPill(
                text = if (!cfg.subtitleStyle.enabled) "Altyazı: KAPALI" else "Altyazı: ${cfg.subtitleStyle.effectivePositionSummaryTr()}",
                color = if (cfg.subtitleStyle.position == SubtitlePosition.LOWER_BOTTOM && cfg.subtitleStyle.enabled) RavnexColors.Cyan else RavnexColors.Success
            )
            val wmQuick = cfg.subtitleStyle.personalWatermark
            StatusPill(
                text = if (wmQuick.isEffectivelyActive) "Filigran: ${wmQuick.text.ifBlank { "Logo" }}" else "Filigran: KAPALI",
                color = if (wmQuick.isEffectivelyActive) RavnexColors.Accent else RavnexColors.TextSecondary
            )
        }

        // V4.9.2 Conflicting Settings Warning Banner with 1-Tap Fix (A01 / A11)
        if (detectedConflicts.isNotEmpty()) {
            SectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.conflict_banner_title) + " (${detectedConflicts.size})",
                subtitle = "Aşağıdaki ayarlar birbiriyle çakışıyor; tek dokunuşla uyumlu hale getirebilirsiniz."
            ) {
                detectedConflicts.forEach { conflict ->
                    Text("• ${conflict.titleTr}", color = RavnexColors.Warning, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(conflict.detailTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = {
                            ClipPipelineController.updateConfig { conflict.fix(it) }
                            ClipPipelineController.postToast("${conflict.fixLabelTr} uygulandı ✓")
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(conflict.fixLabelTr, fontSize = 11.sp, color = RavnexColors.Accent, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }

        // Resumable Interrupted Job Checkpoint Banner
        state.resumableCheckpoint?.let { cp ->
            val ready = cp.clips.count { it.status == com.ravnex.clip.model.ClipStatus.READY }
            SectionCard(
                title = "Yarım Kalan İş Bulundu ($ready/${cp.clips.size} çıktı tamamlanmıştı)",
                subtitle = "Kaynak: ${cp.sourceDisplayName} · Aşama: ${cp.stageLabel} · Kaldığınız yerden güvenle devam edebilirsiniz."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !state.isBusy,
                        onClick = {
                            ClipPipelineController.resumeInterruptedJob(context) {
                                if (it.isNotEmpty()) onNavigateToClips()
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Success)
                    ) { Text("Kaldığı Yerden Sürdür", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    OutlinedButton(
                        enabled = !state.isBusy,
                        onClick = { ClipPipelineController.dismissResumableCheckpoint(context) }
                    ) { Text("Temizle", color = RavnexColors.TextSecondary, fontSize = 12.sp) }
                }
            }
        }

        // Auto Pro Mode vs Advanced Manual Mode Switcher
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            val proSelected = cfg.autoProMode
            Button(
                onClick = { ClipPipelineController.updateConfig { it.copy(autoProMode = true) } },
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (proSelected) RavnexColors.Accent else RavnexColors.SurfaceElevated
                )
            ) {
                Text(
                    com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_auto_pro),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    color = if (proSelected) Color.White else RavnexColors.TextSecondary
                )
            }
            Button(
                onClick = { ClipPipelineController.updateConfig { it.copy(autoProMode = false) } },
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (!proSelected) RavnexColors.Purple else RavnexColors.SurfaceElevated
                )
            ) {
                Text(
                    com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_advanced_settings),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    color = if (!proSelected) Color.White else RavnexColors.TextSecondary
                )
            }
        }

        // Quick Search Filter across Studio sections
        OutlinedTextField(
            value = studioSearchQuery,
            onValueChange = { studioSearchQuery = it.take(40) },
            placeholder = { Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_search_hint), fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        // V4.6 1-Tap Production Presets (5 Built-ins + Custom Saved Workflows)
        var showPresetsPanel by remember { mutableStateOf(false) }
        var customProdPresetName by remember { mutableStateOf("") }
        var allProdPresets by remember { mutableStateOf(com.ravnex.clip.storage.ProductionPresetStore.listAll(context)) }
        SectionCard(
            title = "Hazır Üretim Preset'leri (${allProdPresets.size})",
            subtitle = "Tek dokunuşla Shorts 1080p60, Gaming+Webcam, Podcast, Hızlı Test veya Kronolojik Seri ayarlarını uygulayın."
        ) {
            OutlinedButton(
                onClick = { showPresetsPanel = !showPresetsPanel },
                modifier = Modifier.fillMaxWidth().height(38.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    if (showPresetsPanel) "Preset Listesini Gizle ▲" else "Hazır & Özel Preset'leri Göster ▼",
                    fontSize = 12.sp,
                    color = RavnexColors.TextPrimary
                )
            }
            if (showPresetsPanel) {
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    allProdPresets.forEach { preset ->
                        OutlinedButton(
                            onClick = {
                                ClipPipelineController.updateConfig { cur ->
                                    com.ravnex.clip.storage.ProductionPresetStore.applyPresetPreservingUserStyle(cur, preset)
                                }
                                ClipPipelineController.postToast("'${preset.name}' preseti uygulandı ✓ (Altyazı konumu ve filigran korundu)")
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(preset.name, fontSize = 11.sp, color = if (preset.isBuiltIn) RavnexColors.Accent else RavnexColors.Purple)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = customProdPresetName,
                        onValueChange = { customProdPresetName = it.take(32) },
                        label = { Text("Mevcut Ayarı Preset Kaydet", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = customProdPresetName.isNotBlank(),
                        onClick = {
                            com.ravnex.clip.storage.ProductionPresetStore.saveCustomPreset(context, customProdPresetName, cfg)
                            allProdPresets = com.ravnex.clip.storage.ProductionPresetStore.listAll(context)
                            ClipPipelineController.postToast("'${customProdPresetName.trim()}' üretim preseti kaydedildi ✓")
                            customProdPresetName = ""
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) { Text("Kaydet", fontSize = 11.sp) }
                }
            }
        }

        // 1. Source Video Card
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_source),
            subtitle = "Uzun videonun tamamı analiz edilir. Aynı videodan farklı formatlarda üretimde eski klipleriniz silinmez."
        ) {
            Button(
                onClick = onPickVideo,
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) {
                Text(
                    if (state.source == null) com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_pick_video)
                    else com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_change_video),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = onPickMultipleVideos,
                enabled = !state.isBusy && !state.isQueueRunning,
                modifier = Modifier.fillMaxWidth().height(38.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("+ Sıralı Toplu Kuyruğa Video Ekle (Opsiyonel)", fontSize = 11.sp, color = RavnexColors.TextSecondary)
            }

            if (state.sourceQueue.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(RavnexColors.SurfaceElevated)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "Sıralı Kaynak Kuyruğu (${state.sourceQueue.size} video · Teker teker işlenir)",
                        color = RavnexColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    state.sourceQueue.forEach { qItem ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${qItem.displayName} · ${qItem.status.labelTr}" +
                                    (if (qItem.producedClipCount > 0) " (${qItem.producedClipCount} klip)" else ""),
                                color = when (qItem.status) {
                                    com.ravnex.clip.pipeline.SourceQueueStatus.COMPLETED -> RavnexColors.Success
                                    com.ravnex.clip.pipeline.SourceQueueStatus.FAILED -> RavnexColors.Error
                                    com.ravnex.clip.pipeline.SourceQueueStatus.PROCESSING -> RavnexColors.Purple
                                    else -> RavnexColors.TextSecondary
                                },
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (qItem.status != com.ravnex.clip.pipeline.SourceQueueStatus.PROCESSING) {
                                OutlinedButton(
                                    onClick = { ClipPipelineController.removeQueueItem(qItem.id) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(26.dp)
                                ) { Text("Kaldır", fontSize = 10.sp, color = RavnexColors.Error) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            enabled = !state.isBusy && !state.isQueueRunning && state.sourceQueue.any { it.status == com.ravnex.clip.pipeline.SourceQueueStatus.PENDING },
                            onClick = {
                                ClipPipelineController.startQueueProcessing(context) { total ->
                                    if (total > 0) onNavigateToClips()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                        ) { Text(if (state.isQueueRunning) "Kuyruk İşleniyor…" else "Kuyruğu Sırayla Başlat", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            enabled = !state.isQueueRunning,
                            onClick = { ClipPipelineController.clearQueue() }
                        ) { Text("Temizle", fontSize = 11.sp, color = RavnexColors.TextSecondary) }
                    }
                }
            }

            state.source?.let { src ->
                Spacer(Modifier.height(12.dp))
                SourceVideoPreview(filePath = src.localFilePath)
                Spacer(Modifier.height(8.dp))
                Text("KAYNAK: ${src.displayName}", color = RavnexColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill("Süre: ${formatMs(src.durationMs)}", RavnexColors.Purple)
                    StatusPill("${src.displayWidth}×${src.displayHeight}", RavnexColors.Success)
                    StatusPill("${"%.1f".format(src.fps)} FPS", RavnexColors.Success)
                    StatusPill(formatFileSize(src.fileSizeBytes), RavnexColors.TextSecondary)
                    StatusPill(
                        if (src.hasAudio) "Sesli (${src.audioMime?.removePrefix("audio/") ?: "ok"})" else "Sessiz",
                        if (src.hasAudio) RavnexColors.Warning else RavnexColors.Error
                    )
                }

                state.shortSourceWarning?.let { warn ->
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(RavnexColors.Warning.copy(alpha = 0.14f))
                            .padding(10.dp)
                    ) {
                        Text("⚠ $warn", color = RavnexColors.Warning, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                state.burnedSubtitleRiskWarning?.let { bWarn ->
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(RavnexColors.Purple.copy(alpha = 0.14f))
                            .padding(10.dp)
                    ) {
                        Text("ℹ $bWarn", color = RavnexColors.TextPrimary, fontSize = 11.sp)
                    }
                }
            }
        }

        // 2. V4.5 Multi-Format Aspect Ratio & Platform Studio Card
        val aspectKeywords = "oran aspect format platform shorts reels tiktok youtube 9:16 16:9 4:5 1:1"
        val aspectSummary = "${cfg.targetPlatform.shortLabel} · ${cfg.outputAspectRatios.joinToString("+") { it.shortLabel }}"
        CollapsibleSectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_aspect),
            summaryBadge = aspectSummary,
            expanded = expandAspect || (studioSearchQuery.isNotBlank() && sectionMatchesSearch(aspectKeywords)),
            onToggle = { expandAspect = !expandAspect },
            subtitle = "Gerçek oran önizlemesi ve piksel boyutları. Tek işte birden fazla oranda çıktı üretebilirsiniz.",
            reducedMotion = reducedMotion
        ) {
            Text("Platform Hazır Ayarı (Resmi Kurallara Uygun)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = TargetPlatform.entries,
                selected = cfg.targetPlatform,
                label = { it.shortLabel },
                onSelect = { p ->
                    ClipPipelineController.updateConfig { cur ->
                        val nextRatios = if (!multiFormatEnabled) listOf(p.recommendedAspect) else cur.outputAspectRatios
                        cur.copy(targetPlatform = p, outputAspectRatios = nextRatios)
                    }
                }
            )
            Spacer(Modifier.height(4.dp))
            Text(cfg.targetPlatform.officialSpecNoteTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Tek İşle Çoklu Oran Üret", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("ASR ve klip seçimi ortak kullanılır; seçili her oran ayrı MP4 olarak üretilir.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                Switch(
                    checked = multiFormatEnabled,
                    onCheckedChange = { on ->
                        multiFormatEnabled = on
                        if (!on && cfg.outputAspectRatios.size > 1) {
                            ClipPipelineController.updateConfig { it.copy(outputAspectRatios = listOf(it.primaryAspectRatio)) }
                        }
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Purple)
                )
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "Çıktı Oranları (${cfg.outputAspectRatios.size} seçili · ${cfg.resolution.label})",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VideoAspectRatio.entries.forEach { ratio ->
                    val isSelected = ratio in cfg.outputAspectRatios
                    val (rw, rh) = cfg.resolution.resolveDimensions(ratio, srcW, srcH, cfg.customWidth, cfg.customHeight)
                    AspectRatioPreviewChip(
                        ratio = ratio,
                        widthPx = rw,
                        heightPx = rh,
                        selected = isSelected,
                        onClick = {
                            ClipPipelineController.updateConfig { cur ->
                                val nextList = if (multiFormatEnabled) {
                                    if (ratio in cur.outputAspectRatios) {
                                        val rem = cur.outputAspectRatios.filterNot { it == ratio }
                                        if (rem.isEmpty()) listOf(ratio) else rem
                                    } else {
                                        cur.outputAspectRatios + ratio
                                    }
                                } else {
                                    listOf(ratio)
                                }
                                cur.copy(outputAspectRatios = nextList)
                            }
                        }
                    )
                }
            }

            if (VideoAspectRatio.CUSTOM in cfg.outputAspectRatios) {
                Spacer(Modifier.height(10.dp))
                Text("Özel Çift Piksel Boyut (320–4096 px)", color = RavnexColors.Purple, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = cfg.customWidth.toString(),
                        onValueChange = { s ->
                            val v = s.filter { it.isDigit() }.toIntOrNull()
                            if (v != null) ClipPipelineController.updateConfig { it.copy(customWidth = v.coerceIn(320, 4096)) }
                        },
                        label = { Text("Genişlik") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = cfg.customHeight.toString(),
                        onValueChange = { s ->
                            val v = s.filter { it.isDigit() }.toIntOrNull()
                            if (v != null) ClipPipelineController.updateConfig { it.copy(customHeight = v.coerceIn(240, 4096)) }
                        },
                        label = { Text("Yükseklik") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (capCheck.support == SupportLevel.UNSUPPORTED && capCheck.suggestedSafeDimensions != null) {
                Spacer(Modifier.height(8.dp))
                val (sw, sh) = capCheck.suggestedSafeDimensions
                Text(
                    "⚠ ${primaryRatio.shortLabel} (${primaryOutW}×${primaryOutH}) kodlayıcı sınırını aşıyor; üretimde oranı koruyan güvenli ${sw}×${sh} önerilir.",
                    color = RavnexColors.Warning,
                    fontSize = 11.sp
                )
            }
        }

        // 3. Content Type, Clip Count, Duration & AI Quality Profile
        val contentKeywords = "içerik content tür klip süre adet kronolojik part seri ai kalite profil"
        val contentSummary = "${cfg.contentType.labelTr} · ${cfg.clipCount} klip · ${if (cfg.autoIdealDuration) "Oto Süre" else "${cfg.minDurationSec}-${cfg.maxDurationSec}sn"}"
        CollapsibleSectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_content),
            summaryBadge = contentSummary,
            expanded = expandContent || (studioSearchQuery.isNotBlank() && sectionMatchesSearch(contentKeywords)),
            onToggle = { expandContent = !expandContent },
            subtitle = "Her klip doğal cümle sonlarına göre değişken uzunlukta seçilir; tüm klipler sabit süreye kilitlenmez.",
            reducedMotion = reducedMotion
        ) {
            Text("Video İçerik Türü (AI Seçimi & Kadraj Yönetmeni)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = VideoContentType.entries,
                selected = cfg.contentType,
                label = { it.labelTr },
                onSelect = { ct -> ClipPipelineController.updateConfig { it.copy(contentType = ct) } }
            )

            Spacer(Modifier.height(10.dp))
            Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_title), color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            val aiFastLbl = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_fast)
            val aiBalLbl = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_balanced)
            val aiMaxLbl = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_max)
            ChoiceChipRow(
                items = com.ravnex.clip.ai.AiQualityProfile.entries,
                selected = cfg.aiQualityProfile,
                label = { p ->
                    when (p) {
                        com.ravnex.clip.ai.AiQualityProfile.FAST -> aiFastLbl
                        com.ravnex.clip.ai.AiQualityProfile.BALANCED -> aiBalLbl
                        com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY -> aiMaxLbl
                    }
                },
                onSelect = { p ->
                    keyStore.setAiQualityProfile(p)
                    ClipPipelineController.updateConfig { it.copy(aiQualityProfile = p) }
                }
            )
            Text(cfg.aiQualityProfile.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

            Spacer(Modifier.height(10.dp))
            Text("Üretilecek Klip Adedi (Toplam çıktı = Klip × Seçili Oran)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = listOf(3, 4, 5, 6, 8, 10),
                selected = cfg.clipCount,
                label = { "$it Klip" },
                onSelect = { n -> ClipPipelineController.updateConfig { it.copy(clipCount = n) } }
            )

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Otomatik İdeal Süre", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("Seçili platform ve konuşma akışına göre ideal süre aralığını otomatik belirler.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                Switch(
                    checked = cfg.autoIdealDuration,
                    onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(autoIdealDuration = on) } },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                )
            }

            if (!cfg.autoIdealDuration) {
                Spacer(Modifier.height(8.dp))
                Text("Klip Süre Aralığı (Doğal Cümle Bitişli)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                val durationPresets = listOf(10 to 30, 10 to 60, 15 to 45, 30 to 60, 45 to 90, 60 to 120)
                ChoiceChipRow(
                    items = durationPresets,
                    selected = cfg.minDurationSec to cfg.maxDurationSec,
                    label = { (a, b) -> "$a–$b sn${if (b > 60) "*" else ""}" },
                    onSelect = { (a, b) -> ClipPipelineController.updateConfig { it.copy(minDurationSec = a, maxDurationSec = b) } }
                )
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
            Spacer(Modifier.height(10.dp))

            // V4.6 §7.A Quick 4-Mode Subtitle Bar (accessible in BOTH Auto Pro & Advanced!)
            Text("Altyazı Modu (4 Bağımsız Mod)", color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            ChoiceChipRow(
                items = com.ravnex.clip.model.SubtitleOutputMode.entries,
                selected = cfg.subtitleOutputMode,
                label = { it.labelTr },
                onSelect = { mode ->
                    ClipPipelineController.updateConfig { cur ->
                        val nextTarget = if ((mode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY ||
                                mode == com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL) &&
                            cur.translateTo == LanguageOption.NONE
                        ) LanguageOption.TURKISH else cur.translateTo
                        cur.copy(subtitleStyle = cur.subtitleStyle.withOutputMode(mode), translateTo = nextTarget)
                    }
                }
            )
            if (cfg.subtitleOutputMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY ||
                cfg.subtitleOutputMode == com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL
            ) {
                Spacer(Modifier.height(6.dp))
                Text("Hedef Altyazı Dili", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(3.dp))
                ChoiceChipRow(
                    items = LanguageOption.translationTargets,
                    selected = if (cfg.translateTo == LanguageOption.NONE) LanguageOption.TURKISH else cfg.translateTo,
                    label = { it.labelTr },
                    onSelect = { lang -> ClipPipelineController.updateConfig { it.copy(translateTo = lang) } }
                )
            }

            if (cfg.subtitleStyle.enabled) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Gömülü Altyazı Çakışma Koruması", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text("Kaynakta yakılı altyazı varsa silinmez; yeni altyazı otomatik boş banda kaydırılır.", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    Switch(
                        checked = cfg.subtitleStyle.avoidEmbeddedSubtitles,
                        onCheckedChange = { on ->
                            ClipPipelineController.updateConfig { cur ->
                                cur.copy(subtitleStyle = cur.subtitleStyle.copy(avoidEmbeddedSubtitles = on))
                            }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
            Spacer(Modifier.height(10.dp))

            // Production Ordering, Selection Strategy & Optional Part 1/2/3 Series
            Text("Üretim Sırası (Seçimden Bağımsız)", color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            ChoiceChipRow(
                items = com.ravnex.clip.model.ClipOrderMode.entries,
                selected = cfg.clipOrderMode,
                label = { it.labelTr.substringBefore(" (") },
                onSelect = { om -> ClipPipelineController.updateConfig { it.copy(clipOrderMode = om) } }
            )
            Text(cfg.clipOrderMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

            Spacer(Modifier.height(8.dp))
            Text("Klip Seçim Stratejisi", color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            ChoiceChipRow(
                items = com.ravnex.clip.model.ClipSelectionStrategy.entries,
                selected = cfg.clipSelectionStrategy,
                label = { it.labelTr.substringBefore(" (") },
                onSelect = { st ->
                    ClipPipelineController.updateConfig { cur ->
                        val nextOrder = if (st == com.ravnex.clip.model.ClipSelectionStrategy.CHRONOLOGICAL_SERIES) {
                            com.ravnex.clip.model.ClipOrderMode.CHRONOLOGICAL
                        } else cur.clipOrderMode
                        cur.copy(clipSelectionStrategy = st, clipOrderMode = nextOrder)
                    }
                }
            )
            Text(cfg.clipSelectionStrategy.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Part 1, Part 2, Part 3 Numaralandırma", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("Kartlarda, dosya adlarında ve SEO başlıklarında tutarlı seri numarası kullanır.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                Switch(
                    checked = cfg.seriesPartNumberingEnabled,
                    onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(seriesPartNumberingEnabled = on) } },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Purple)
                )
            }
            if (cfg.seriesPartNumberingEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Videoya Part Etiketi Yak (Opsiyonel)", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                        Text("Varsayılan kapalı — açılırsa seçilen köşeye 'Part 1' etiketi eklenir (konum/boyut/renk klip düzenleyiciden ayarlanabilir).", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    Switch(
                        checked = cfg.burnPartBadgeOnVideo,
                        onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(burnPartBadgeOnVideo = on) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Ardışık İlgili Klipleri Birleştir", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("Aynı olayı anlatan ardışık bölümleri maksimum süre (${cfg.maxDurationSec} sn) içinde tek bütünlüklü klipte toplar.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                Switch(
                    checked = cfg.mergeAdjacentRelatedClips,
                    onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(mergeAdjacentRelatedClips = on) } },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Render Öncesi Aday Önizleme", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("Varsayılan kapalı (tek dokunuşla üretim). Açılırsa kodlamadan önce aday klipleri onaylayıp birleştirebilir/bölebilirsiniz.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                Switch(
                    checked = cfg.reviewCandidatesBeforeRender,
                    onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(reviewCandidatesBeforeRender = on) } },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                )
            }

            if (state.previousClipCountForSource > 0) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Önceki ${state.previousClipCountForSource} Klibi Hariç Tut", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Aynı videodan yeni ve farklı sahneler seçer; eski klipler korunur.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = cfg.excludePreviousClips,
                        onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(excludePreviousClips = on) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Success)
                    )
                }
            }

            if (cfg.autoProMode) {
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(cfg.outputAspectRatios.joinToString("+") { it.shortLabel }, RavnexColors.Accent)
                    StatusPill("${cfg.resolution.label} · ${cfg.fps.fps} FPS", RavnexColors.Success)
                    StatusPill(cfg.cropMode.labelTr, RavnexColors.Purple)
                    val subPill = when (cfg.subtitleOutputMode) {
                        com.ravnex.clip.model.SubtitleOutputMode.OFF -> "Altyazı Kapalı"
                        com.ravnex.clip.model.SubtitleOutputMode.ORIGINAL_ONLY -> "${cfg.subtitleStyle.preset.labelTr} (Orijinal)"
                        com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY -> "Yalnızca ${cfg.translateTo.labelTr}"
                        com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL -> "Çift Dil (${cfg.translateTo.labelTr})"
                    }
                    StatusPill(subPill, RavnexColors.Warning)
                    if (cfg.clipOrderMode != com.ravnex.clip.model.ClipOrderMode.RECOMMENDED) {
                        StatusPill(cfg.clipOrderMode.labelTr.substringBefore(" ("), RavnexColors.Purple)
                    }
                    if (cfg.seriesPartNumberingEnabled) StatusPill("Part 1/2/3 ✓", RavnexColors.Success)
                    if (cfg.generateSeoAndCover) StatusPill("SEO & Kapak ✓", RavnexColors.Success)
                }
            }
        }

        // V4.9.2 A08: STANDALONE Top-Level Brand & Watermark Card (accessible in BOTH AutoPro & Advanced, works independently even when Subtitles are OFF!)
        run {
            val wm = cfg.subtitleStyle.personalWatermark
            val wmKeywords = "filigran watermark marka brand logo png opaklık şeffaf"
            val wmSummary = if (wm.isEffectivelyActive) {
                "AÇIK · ${wm.text.ifBlank { "PNG Logo" }} · %${(wm.opacity * 100f).toInt()} · Profil: $activeBrandName"
            } else {
                "KAPALI (Varsayılan) · Profil: $activeBrandName"
            }
            CollapsibleSectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_section_brand_watermark),
                summaryBadge = wmSummary,
                expanded = expandWatermark || (studioSearchQuery.isNotBlank() && sectionMatchesSearch(wmKeywords)),
                onToggle = { expandWatermark = !expandWatermark },
                subtitle = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.watermark_independent_note),
                badgeColor = if (wm.isEffectivelyActive) RavnexColors.Accent else RavnexColors.TextSecondary,
                reducedMotion = reducedMotion
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.personal_watermark_title), color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Marka Profili: $activeBrandName · Altyazı kapalıyken de MP4'e bağımsız yazılır.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = wm.enabled,
                        onCheckedChange = { on ->
                            ClipPipelineController.updateConfig {
                                it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = wm.copy(enabled = on)))
                            }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { showStandaloneWatermarkStudio = true },
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                ) {
                    Text(
                        com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.watermark_standalone_cta),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                if (wm.enabled) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = wm.text,
                        onValueChange = { txt ->
                            val cleaned = txt.replace("\n", " ").take(com.ravnex.clip.model.PersonalWatermarkConfig.MAX_TEXT_LENGTH)
                            ClipPipelineController.updateConfig {
                                it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = wm.copy(text = cleaned)))
                            }
                        },
                        label = { Text("Kişisel Filigran Metni (örn: @kanaladiniz · maks. 32 karakter)", fontSize = 11.sp) },
                        placeholder = { Text("@hesabiniz", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Hızlı Köşe Seçimi (veya yukarıdan sürükle-bırak)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = com.ravnex.clip.model.WatermarkCorner.entries,
                        selected = wm.corner,
                        label = { it.labelTr },
                        onSelect = { corner ->
                            ClipPipelineController.updateConfig {
                                it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = wm.copy(corner = corner, anchor9 = com.ravnex.clip.model.WatermarkAnchor9.fromCorner(corner), useCustomPosition = false)))
                            }
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Saydamlık: %${(wm.opacity * 100f).toInt()} (Önerilen %20–%25)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = wm.opacity.coerceIn(0f, 1f),
                        valueRange = 0f..1f,
                        onValueChange = { op ->
                            ClipPipelineController.updateConfig {
                                it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = wm.copy(opacity = op)))
                            }
                        }
                    )
                    Text("Boyut Ölçeği: ${"%.2f".format(wm.sizeScale)}x", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = wm.sizeScale.coerceIn(0.65f, 1.60f),
                        valueRange = 0.65f..1.60f,
                        onValueChange = { sc ->
                            ClipPipelineController.updateConfig {
                                it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = wm.copy(sizeScale = sc)))
                            }
                        }
                    )
                    val wmColorChoices = listOf(
                        android.graphics.Color.WHITE to "Beyaz",
                        android.graphics.Color.rgb(215, 224, 238) to "Gümüş",
                        android.graphics.Color.BLACK to "Siyah"
                    )
                    ChoiceChipRow(
                        items = wmColorChoices,
                        selected = wmColorChoices.firstOrNull { it.first == wm.colorArgb } ?: wmColorChoices.first(),
                        label = { it.second },
                        onSelect = { (argb, _) ->
                            ClipPipelineController.updateConfig {
                                it.copy(subtitleStyle = it.subtitleStyle.copy(personalWatermark = wm.copy(colorArgb = argb)))
                            }
                        }
                    )
                }
            }
        }

        // Advanced Manual Controls (visible when Gelişmiş Ayarlar is active)
        if (!cfg.autoProMode) {
            val qualityKeywords = "çözünürlük 1080p 2k 4k fps 60 120 h265 hevc codec ses loudness dsp audio"
            val qualitySummary = "${cfg.resolution.label} · ${cfg.fps.fps} FPS · ${cfg.qualityProfile.labelTr} · ${cfg.audioProcessMode.labelTr}"
            CollapsibleSectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_quality),
                summaryBadge = qualitySummary,
                expanded = expandQuality || (studioSearchQuery.isNotBlank() && sectionMatchesSearch(qualityKeywords)),
                onToggle = { expandQuality = !expandQuality },
                subtitle = "Yayın sürümü: 720p / 1080p ve 30 / 60 FPS. Kodlayıcı desteği cihaza göre değişir.",
                reducedMotion = reducedMotion
            ) {
                Text("Çözünürlük Sınıfı (${primaryRatio.shortLabel} → ${primaryOutW}×${primaryOutH})", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = listOf(ResolutionPreset.HD_720P, ResolutionPreset.FHD_1080P),
                    selected = cfg.resolution,
                    label = { res ->
                        val (w, h) = res.resolveDimensions(primaryRatio, srcW, srcH, cfg.customWidth, cfg.customHeight)
                        val sup = DeviceCapabilities.checkSupportForDimensions(w, h, cfg.fps.fps, cfg.videoCodec).support
                        val mark = when (sup) {
                            SupportLevel.SUPPORTED_HW -> "✓"
                            SupportLevel.SUPPORTED_SW -> "SW"
                            SupportLevel.UNSUPPORTED -> "✕"
                        }
                        "${res.label}${if (res.optional) "*" else ""} $mark"
                    },
                    onSelect = { res -> ClipPipelineController.updateConfig { it.copy(resolution = res, manualBitrateKbps = null) } }
                )

                Spacer(Modifier.height(10.dp))
                Text("Kare Hızı (Sabit CFR FPS)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = listOf(FpsOption.FPS_30, FpsOption.FPS_60),
                    selected = cfg.fps,
                    label = { f -> "${f.fps} FPS${if (f.optional) "*" else ""}" },
                    onSelect = { f -> ClipPipelineController.updateConfig { it.copy(fps = f) } }
                )

                Spacer(Modifier.height(6.dp))
                val capColor = when (capCheck.support) {
                    SupportLevel.SUPPORTED_HW -> RavnexColors.Success
                    SupportLevel.SUPPORTED_SW -> RavnexColors.Warning
                    SupportLevel.UNSUPPORTED -> RavnexColors.Error
                }
                Text(
                    "Kodlayıcı (${primaryOutW}×${primaryOutH} @ ${cfg.fps.fps} FPS): ${capCheck.support.labelTr}" +
                        (capCheck.encoderName?.let { " ($it)" } ?: ""),
                    color = capColor,
                    fontSize = 12.sp
                )

                Spacer(Modifier.height(10.dp))
                Text("Video Codec", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                val hevcHwOk = remember(primaryOutW, primaryOutH, cfg.fps) {
                    DeviceCapabilities.supportsHardwareHevc(primaryOutW, primaryOutH, cfg.fps.fps)
                }
                ChoiceChipRow(
                    items = VideoCodecPreference.entries,
                    selected = cfg.videoCodec,
                    label = { c ->
                        if (c == VideoCodecPreference.H265_HEVC_OPTIONAL) {
                            "${c.labelTr} ${if (hevcHwOk) "✓" else "(Yok)"}"
                        } else c.labelTr
                    },
                    onSelect = { c ->
                        if (c == VideoCodecPreference.H265_HEVC_OPTIONAL && !hevcHwOk) {
                            ClipPipelineController.postToast("Bu cihazda ${primaryOutW}×${primaryOutH} donanım H.265 bulunamadı; H.264 korunuyor.")
                        } else {
                            ClipPipelineController.updateConfig { it.copy(videoCodec = c) }
                        }
                    }
                )

                Spacer(Modifier.height(10.dp))
                Text("Görüntü Kalite Modu & İsteğe Bağlı Manuel Bitrate", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = QualityProfile.entries,
                    selected = cfg.qualityProfile,
                    label = { it.labelTr },
                    onSelect = { qp -> ClipPipelineController.updateConfig { it.copy(qualityProfile = qp, manualBitrateKbps = null) } }
                )
                val (minBr, maxBr) = remember(primaryOutW, primaryOutH, cfg.fps) {
                    OutputDimensionMath.manualBitrateBoundsKbps(primaryOutW, primaryOutH, cfg.fps.fps)
                }
                val activeBitrateBps = remember(primaryOutW, primaryOutH, cfg.fps, cfg.qualityProfile, cfg.manualBitrateKbps, cfg.videoCodec, state.source) {
                    OutputDimensionMath.recommendedBitrateBps(
                        primaryOutW, primaryOutH, cfg.fps.fps, cfg.qualityProfile,
                        state.source?.bitrateBps ?: 0L, cfg.manualBitrateKbps, cfg.videoCodec
                    )
                }
                val est30sMb = remember(activeBitrateBps) { OutputDimensionMath.estimateFileSizeMb(activeBitrateBps, 30f) }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Hedef Bitrate: ${"%.1f".format(activeBitrateBps / 1_000_000.0)} Mbps" +
                        (if (cfg.manualBitrateKbps != null) " (Manuel)" else " (Otomatik)") +
                        " · Tahmini 30 sn boyut: ~${"%.1f".format(est30sMb)} MB",
                    color = RavnexColors.TextPrimary,
                    fontSize = 11.sp
                )
                Slider(
                    value = (activeBitrateBps / 1000f).coerceIn(minBr.toFloat(), maxBr.toFloat()),
                    valueRange = minBr.toFloat()..maxBr.toFloat(),
                    onValueChange = { kbps ->
                        ClipPipelineController.updateConfig { it.copy(manualBitrateKbps = kbps.roundToInt()) }
                    },
                    colors = SliderDefaults.colors(thumbColor = RavnexColors.Accent, activeTrackColor = RavnexColors.Accent)
                )

                Spacer(Modifier.height(8.dp))
                Text("Ses İşleme Modu & İnce Kazanç (${"%+.1f".format(cfg.audioGainDb)} dB)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = AudioProcessMode.entries,
                    selected = cfg.audioProcessMode,
                    label = { it.labelTr },
                    onSelect = { am -> ClipPipelineController.updateConfig { it.copy(audioProcessMode = am) } }
                )
                Text(cfg.audioProcessMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = cfg.audioGainDb,
                    valueRange = -6.0f..6.0f,
                    onValueChange = { db -> ClipPipelineController.updateConfig { it.copy(audioGainDb = (db * 2f).roundToInt() / 2f) } },
                    colors = SliderDefaults.colors(thumbColor = RavnexColors.Purple, activeTrackColor = RavnexColors.Purple)
                )

                Spacer(Modifier.height(10.dp))
                Text("İşleme Motoru (Her Zaman Yerel Yedekli)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = listOf(RenderEngineMode.RAVNEX_LOCAL),
                    selected = cfg.renderEngine,
                    label = { it.labelTr },
                    onSelect = { eng -> ClipPipelineController.updateConfig { it.copy(renderEngine = eng) } }
                )
            }

            val directorKeywords = "kadraj crop yönetmen director webcam roi manuel takip split ekran renk zoom blur"
            val directorSummary = "${cfg.cropMode.labelTr} · ${cfg.cropSettings.trackingProfile.labelTr}" +
                if (manualRoiMatchesCurrentSource) " · Manuel ROI ✓" else ""
            CollapsibleSectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_director),
                summaryBadge = directorSummary,
                expanded = expandDirector || (studioSearchQuery.isNotBlank() && sectionMatchesSearch(directorKeywords)),
                onToggle = { expandDirector = !expandDirector },
                subtitle = "Hazır takip profilleri, geçiş yumuşaklığı, webcam panel ölçeği ve kontrollü GPU renk profilleri.",
                reducedMotion = reducedMotion
            ) {
                Text("Hazır Takip Profili", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = com.ravnex.clip.model.TrackingProfile.entries,
                    selected = cfg.cropSettings.trackingProfile,
                    label = { it.labelTr },
                    onSelect = { tp ->
                        ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.withProfile(tp)) }
                    }
                )
                Text(cfg.cropSettings.trackingProfile.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                Spacer(Modifier.height(10.dp))
                ChoiceChipRow(
                    items = CropMode.entries,
                    selected = cfg.cropMode,
                    label = { it.labelTr },
                    onSelect = { mode -> ClipPipelineController.updateConfig { it.copy(cropMode = mode) } }
                )
                Spacer(Modifier.height(4.dp))
                Text(cfg.cropMode.descriptionTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                Spacer(Modifier.height(10.dp))
                Text("Kurgu / Yönetmen Davranışı", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = DirectorEditMode.entries,
                    selected = cfg.cropSettings.editMode,
                    label = { it.labelTr },
                    onSelect = { em ->
                        ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(editMode = em, trackingProfile = com.ravnex.clip.model.TrackingProfile.CUSTOM)) }
                    }
                )
                Text(cfg.cropSettings.editMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                Spacer(Modifier.height(8.dp))
                Text("Bölünmüş Ekran (Genel Çoklu Panel Politikası)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = SplitPreference.entries,
                    selected = cfg.cropSettings.splitPreference,
                    label = { it.labelTr },
                    onSelect = { sp ->
                        ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(splitPreference = sp)) }
                    }
                )
                Text(
                    text = if (cfg.cropSettings.splitPreference == SplitPreference.DISABLED) {
                        "Kapalı: Uygulama yeni üst-alt, sağ-sol veya oyun+kamera çoklu paneli oluşturmaz (yalnız tek kare kadraj; kaynaktaki mevcut düzen korunur)."
                    } else {
                        "Açık: Yalnızca güvenlik doğrulamasından geçen çok kişili veya oyun+kamera sahnelerinde çift panel kullanılır."
                    },
                    color = RavnexColors.TextSecondary,
                    fontSize = 11.sp
                )

                Spacer(Modifier.height(8.dp))
                Text("Oyun + Yüz Kamerası Paneli (Bağımsız Tercih)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = com.ravnex.clip.model.GamingWebcamPreference.entries,
                    selected = cfg.cropSettings.gamingWebcamPreference,
                    label = { it.labelTr },
                    onSelect = { gp ->
                        ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(gamingWebcamPreference = gp)) }
                    }
                )
                Text(
                    text = if (cfg.cropSettings.splitPreference == SplitPreference.DISABLED) {
                        "Genel Bölünmüş Ekran 'Kapalı' olduğu için oyun+kamera paneli kapalı tutulur."
                    } else {
                        cfg.cropSettings.gamingWebcamPreference.descTr
                    },
                    color = RavnexColors.TextSecondary,
                    fontSize = 11.sp
                )
                if (cfg.cropSettings.splitPreference != SplitPreference.DISABLED &&
                    cfg.cropSettings.gamingWebcamPreference != com.ravnex.clip.model.GamingWebcamPreference.OFF
                ) {
                    Spacer(Modifier.height(6.dp))
                    Text("Oyun Panel Düzeni", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(3.dp))
                    ChoiceChipRow(
                        items = com.ravnex.clip.director.GamingPanelStyle.entries,
                        selected = cfg.cropSettings.gamingPanelStyle,
                        label = { it.labelTr },
                        onSelect = { gps ->
                            ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(gamingPanelStyle = gps)) }
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Webcam Panel Yüksekliği / Ölçeği: %${(cfg.cropSettings.webcamScaleFraction * 100).toInt()} (22–42%)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = cfg.cropSettings.webcamScaleFraction,
                        valueRange = 0.22f..0.42f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(webcamScaleFraction = v)) } }
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        enabled = state.source != null && !state.isBusy,
                        onClick = { showManualRoiDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = when {
                                state.source == null -> "Manuel Webcam / Oyun ROI Seç (Önce video seçin)"
                                manualRoiMatchesCurrentSource -> "Manuel Webcam / Oyun ROI Aktif ✓ — Düzenle"
                                else -> "Manuel Webcam / Oyun ROI İşaretle (Kare Üzerinden)"
                            },
                            fontSize = 11.sp,
                            color = if (manualRoiMatchesCurrentSource) RavnexColors.Success else RavnexColors.Accent
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text("Arka Plan Blur Politikası", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = BlurPolicy.entries,
                    selected = cfg.cropSettings.blurPolicy,
                    label = { it.labelTr },
                    onSelect = { bp ->
                        ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(blurPolicy = bp)) }
                    }
                )

                val policyConflict = com.ravnex.clip.director.LayoutPolicy.describeConflictWarningTr(cfg.cropMode, cfg.cropSettings)
                if (policyConflict != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "⚠ $policyConflict",
                        color = RavnexColors.Warning,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "Yüz Kenar Payı: %${(cfg.cropSettings.faceSafeMargin * 100).toInt()} · Takip Hızı: ${"%.1fx".format(cfg.cropSettings.trackingSpeed)}",
                    color = RavnexColors.TextPrimary,
                    fontSize = 11.sp
                )
                Slider(
                    value = cfg.cropSettings.faceSafeMargin,
                    valueRange = 0.22f..0.52f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(faceSafeMargin = v, trackingProfile = com.ravnex.clip.model.TrackingProfile.CUSTOM)) } }
                )
                Slider(
                    value = cfg.cropSettings.trackingSpeed,
                    valueRange = 0.5f..1.5f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(trackingSpeed = v, trackingProfile = com.ravnex.clip.model.TrackingProfile.CUSTOM)) } }
                )
                Text(
                    "Geçiş Yumuşaklığı: %${(cfg.cropSettings.transitionSmoothness * 100).toInt()} · Maks. Pan Hızı: ${"%.2f".format(cfg.cropSettings.maxPanSpeedPerSec)}/sn · Maks. Zoom: ${"%.2fx".format(cfg.cropSettings.maxAutoZoom)}",
                    color = RavnexColors.TextSecondary,
                    fontSize = 11.sp
                )
                Slider(
                    value = cfg.cropSettings.transitionSmoothness,
                    valueRange = 0.25f..0.90f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(transitionSmoothness = v, trackingProfile = com.ravnex.clip.model.TrackingProfile.CUSTOM)) } }
                )
                Slider(
                    value = cfg.cropSettings.maxPanSpeedPerSec,
                    valueRange = 0.20f..0.58f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(maxPanSpeedPerSec = v, trackingProfile = com.ravnex.clip.model.TrackingProfile.CUSTOM)) } }
                )
                Slider(
                    value = cfg.cropSettings.maxAutoZoom,
                    valueRange = 1.0f..1.8f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(maxAutoZoom = v, trackingProfile = com.ravnex.clip.model.TrackingProfile.CUSTOM)) } }
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Akıllı Vurgu Yakınlaştırma (İsteğe Bağlı)", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text("Varsayılan KAPALI. Yalnızca ≥720p tek konuşmacılı sahnelerde belirgin ses vurgularında yumuşak yakınlaştırma (≤1.18x) uygular.", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    Switch(
                        checked = cfg.cropSettings.smartEmphasisZoomEnabled,
                        onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(smartEmphasisZoomEnabled = on)) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }

                if (cfg.cropMode == CropMode.MANUAL || cfg.cropSettings.lockManualFraming) {
                    Spacer(Modifier.height(8.dp))
                    Text("Manuel Yatay Odak: %${(cfg.manualFocusX * 100).toInt()} · Yakınlaştırma: ${"%.2fx".format(cfg.manualZoom)}", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Slider(
                        value = cfg.manualFocusX,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(manualFocusX = v) } },
                        colors = SliderDefaults.colors(thumbColor = RavnexColors.Accent, activeTrackColor = RavnexColors.Accent)
                    )
                    Slider(
                        value = cfg.manualZoom,
                        valueRange = 1.0f..2.2f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(manualZoom = v) } },
                        colors = SliderDefaults.colors(thumbColor = RavnexColors.Purple, activeTrackColor = RavnexColors.Purple)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Manuel Kadrajı Kilitle", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Takip hareketini kapatıp odak noktasını sabit tutar", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = cfg.cropSettings.lockManualFraming,
                        onCheckedChange = { on ->
                            ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(lockManualFraming = on)) }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }

                Spacer(Modifier.height(8.dp))
                HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
                Spacer(Modifier.height(8.dp))
                Text("GPU Görüntü & Renk Profili (Varsayılan: Orijinal / Kapalı)", color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = com.ravnex.clip.model.VideoColorProfile.entries,
                    selected = cfg.enhancement.colorProfile,
                    label = { it.labelTr },
                    onSelect = { cp ->
                        ClipPipelineController.updateConfig { it.copy(enhancement = it.enhancement.withColorProfile(cp)) }
                    }
                )
                Text(cfg.enhancement.colorProfile.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)
                if (cfg.enhancement.enabled) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Pozlama: ${"%+.2f".format(cfg.enhancement.exposure)} · Sıcaklık: ${"%+.2f".format(cfg.enhancement.temperature)} · Kontrast: ${"%.2f".format(cfg.enhancement.contrast)} · Doygunluk: ${"%.2f".format(cfg.enhancement.saturation)}",
                        color = RavnexColors.TextPrimary,
                        fontSize = 11.sp
                    )
                    Slider(
                        value = cfg.enhancement.exposure,
                        valueRange = -0.25f..0.25f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(enhancement = it.enhancement.copy(exposure = v, colorProfile = com.ravnex.clip.model.VideoColorProfile.CUSTOM)) } }
                    )
                    Slider(
                        value = cfg.enhancement.temperature,
                        valueRange = -0.20f..0.20f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(enhancement = it.enhancement.copy(temperature = v, colorProfile = com.ravnex.clip.model.VideoColorProfile.CUSTOM)) } }
                    )
                    Text(
                        "Keskinlik: %${(cfg.enhancement.sharpness * 100).toInt()} · Hafif Gürültü Azaltma (Denoise): %${(cfg.enhancement.denoiseStrength * 100).toInt()}",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    Slider(
                        value = cfg.enhancement.sharpness,
                        valueRange = 0.0f..0.45f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(enhancement = it.enhancement.copy(sharpness = v, colorProfile = com.ravnex.clip.model.VideoColorProfile.CUSTOM)) } }
                    )
                    Slider(
                        value = cfg.enhancement.denoiseStrength,
                        valueRange = 0.0f..0.35f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(enhancement = it.enhancement.copy(denoiseStrength = v, colorProfile = com.ravnex.clip.model.VideoColorProfile.CUSTOM)) } }
                    )
                }
            }

            val subKeywords = "altyazı subtitle alt 2 konum stil preset çeviri dil zamanlama seo kapak"
            val subSummary = if (!cfg.subtitleStyle.enabled) {
                "KAPALI · SEO: ${if (cfg.generateSeoAndCover) "AÇIK" else "KAPALI"}"
            } else {
                "${cfg.subtitleStyle.outputMode.labelTr} · ${cfg.subtitleStyle.effectivePositionSummaryTr()} · ${cfg.subtitleStyle.preset.labelTr}"
            }
            CollapsibleSectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_subtitles),
                summaryBadge = subSummary,
                expanded = expandSubtitles || (studioSearchQuery.isNotBlank() && sectionMatchesSearch(subKeywords)),
                onToggle = { expandSubtitles = !expandSubtitles },
                subtitle = "4 bağımsız altyazı modu (Kapalı / Orijinal / Yalnızca Hedef Dil / Çift Dil), sabit boyut, 26 stil ve 12 dil çevirisi.",
                badgeColor = if (cfg.subtitleStyle.position == SubtitlePosition.LOWER_BOTTOM && cfg.subtitleStyle.enabled) RavnexColors.Cyan else RavnexColors.Purple,
                reducedMotion = reducedMotion
            ) {
                Text("Altyazı Çıktı Modu", color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = com.ravnex.clip.model.SubtitleOutputMode.entries,
                    selected = cfg.subtitleOutputMode,
                    label = { it.labelTr },
                    onSelect = { mode ->
                        ClipPipelineController.updateConfig { cur ->
                            val nextTarget = if ((mode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY ||
                                    mode == com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL) &&
                                cur.translateTo == LanguageOption.NONE
                            ) LanguageOption.TURKISH else cur.translateTo
                            cur.copy(
                                subtitleStyle = cur.subtitleStyle.withOutputMode(mode),
                                translateTo = nextTarget
                            )
                        }
                    }
                )
                Spacer(Modifier.height(3.dp))
                Text(cfg.subtitleOutputMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (safeProviders.any { it.supportsAudioAsr })
                        "Hazır Ücretsiz ASR: ${safeProviders.filter { it.supportsAudioAsr }.joinToString { it.displayName }}"
                    else
                        "Otomatik konuşma tanıma için Hesaplar'dan Groq veya Gemini ekleyin (SRT içe aktarım her zaman açık)",
                    color = if (safeProviders.any { it.supportsAudioAsr }) RavnexColors.Success else RavnexColors.Warning,
                    fontSize = 11.sp
                )

                Spacer(Modifier.height(10.dp))
                Text("Kaynak Konuşma Dili (ASR)", color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                val speechLangChoices = listOf(
                    "auto" to "Otomatik",
                    "tr" to "Türkçe",
                    "en" to "İngilizce",
                    "de" to "Almanca",
                    "fr" to "Fransızca",
                    "es" to "İspanyolca",
                    "it" to "İtalyanca",
                    "ru" to "Rusça",
                    "ar" to "Arapça",
                    "ja" to "Japonca",
                    "ko" to "Korece",
                    "zh" to "Çince"
                )
                ChoiceChipRow(
                    items = speechLangChoices,
                    selected = speechLangChoices.firstOrNull { it.first == cfg.speechLanguage } ?: speechLangChoices.first(),
                    label = { it.second },
                    onSelect = { (code, _) -> ClipPipelineController.updateConfig { it.copy(speechLanguage = code) } }
                )

                if (cfg.subtitleStyle.enabled) {
                    if (cfg.subtitleOutputMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY ||
                        cfg.subtitleOutputMode == com.ravnex.clip.model.SubtitleOutputMode.DUAL_BILINGUAL
                    ) {
                        Spacer(Modifier.height(10.dp))
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_translation_title), color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        ChoiceChipRow(
                            items = LanguageOption.translationTargets,
                            selected = if (cfg.translateTo == LanguageOption.NONE) LanguageOption.TURKISH else cfg.translateTo,
                            label = { lang ->
                                if (lang.isCjk || lang.isRtl) "${lang.labelTr} · ${lang.nativeLabel}" else lang.labelTr
                            },
                            onSelect = { lang -> ClipPipelineController.updateConfig { it.copy(translateTo = lang) } }
                        )
                        if (cfg.subtitleOutputMode == com.ravnex.clip.model.SubtitleOutputMode.TARGET_ONLY) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "Yalnızca Hedef Dil modunda kaynak dil yakılmaz; çeviri başarısız olursa orijinal dile sessizce dönülmez, onayınız istenir.",
                                color = RavnexColors.Purple,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_sizing_title), color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = SubtitleSizingMode.entries,
                        selected = cfg.subtitleStyle.sizingMode,
                        label = { it.labelTr },
                        onSelect = { sm -> ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(sizingMode = sm)) } }
                    )
                    Text(cfg.subtitleStyle.sizingMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                    Spacer(Modifier.height(12.dp))
                    SubtitlePresetStudioSelector(
                        selectedCategory = selectedSubtitleCategory,
                        onSelectCategory = { selectedSubtitleCategory = it },
                        selectedPreset = cfg.subtitleStyle.preset,
                        onSelectPreset = { preset ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.withPreset(preset)) }
                        }
                    )

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
                    Spacer(Modifier.height(10.dp))
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_animation_title), color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = SubtitleAnimation.entries,
                        selected = cfg.subtitleStyle.animation,
                        label = { it.labelTr },
                        onSelect = { anim ->
                            ClipPipelineController.updateConfig {
                                it.copy(
                                    subtitleStyle = it.subtitleStyle.copy(
                                        animation = anim,
                                        wordHighlightAnimation = anim == SubtitleAnimation.WORD_HIGHLIGHT || anim == SubtitleAnimation.KARAOKE_POP
                                    )
                                )
                            }
                        }
                    )

                    Spacer(Modifier.height(10.dp))
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_position_title), color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    val posLabels = mapOf(
                        SubtitlePosition.TOP to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_top),
                        SubtitlePosition.MIDDLE to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_middle),
                        SubtitlePosition.BOTTOM to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_bottom),
                        SubtitlePosition.LOWER_BOTTOM to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_lower_bottom)
                    )
                    ChoiceChipRow(
                        items = SubtitlePosition.entries,
                        selected = cfg.subtitleStyle.position,
                        label = { pos -> posLabels[pos] ?: pos.labelTr },
                        onSelect = { pos ->
                            ClipPipelineController.updateConfig {
                                it.copy(
                                    subtitleStyle = it.subtitleStyle.copy(
                                        position = pos,
                                        customVerticalY = null,
                                        explicitPositionLock = (pos == SubtitlePosition.LOWER_BOTTOM)
                                    )
                                )
                            }
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Etkin konum: ${cfg.subtitleStyle.effectivePositionSummaryTr(primaryOutW.toFloat(), primaryOutH.toFloat())}",
                        color = if (cfg.subtitleStyle.position == SubtitlePosition.LOWER_BOTTOM) RavnexColors.Accent else RavnexColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    Spacer(Modifier.height(10.dp))
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_max_lines_title), color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = listOf(1, 2, 3),
                        selected = cfg.subtitleStyle.maxLines,
                        label = { "Maks. $it Satır" },
                        onSelect = { m ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(maxLines = m)) }
                        }
                    )

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_polish_title), color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("Yalnızca seçilen klip satırlarını hızlıca düzeltir; zaman damgalarını bozmaz, kelime uydurmaz.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                        }
                        Switch(
                            checked = cfg.polishTurkishSubtitlesWithAi,
                            onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(polishTurkishSubtitlesWithAi = on) } },
                            colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Purple)
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = cfg.customGlossaryText,
                        onValueChange = { txt -> ClipPipelineController.updateConfig { it.copy(customGlossaryText = txt.take(240)) } },
                        label = { Text("Özel Terimler / İsim Sözlüğü (İsteğe Bağlı)", fontSize = 11.sp) },
                        placeholder = { Text("Örn: Ash, Tor, VPN, Valorant, RAVNEX, POCO X8 Pro", fontSize = 11.sp) },
                        supportingText = {
                            Text("Özel kişi/karakter adları ve teknik terimler (örn. Ash, Tor) çeviride ve imlada korunur.", fontSize = 10.sp)
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Otomatik SEO Paketi + Kapak Görseli", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Kaynağa dayalı başlık, açıklama, hashtag ve format uyumlu yüz-güvenli kapak JPG", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = cfg.generateSeoAndCover,
                        onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(generateSeoAndCover = on) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Success)
                    )
                }
                if (cfg.generateSeoAndCover) {
                    Spacer(Modifier.height(6.dp))
                    Text("SEO Dili", color = RavnexColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = listOf(LanguageOption.TURKISH, LanguageOption.ENGLISH),
                        selected = if (cfg.seoLanguage == LanguageOption.ENGLISH) LanguageOption.ENGLISH else LanguageOption.TURKISH,
                        label = { if (it == LanguageOption.ENGLISH) "English" else "Türkçe" },
                        onSelect = { lang -> ClipPipelineController.updateConfig { it.copy(seoLanguage = lang) } }
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Gemini Video Analizi (İsteğe Bağlı Bulut Yükleme)", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Varsayılan KAPALI. Açılırsa yalnızca aday klip segmentleri Gemini Files API ile incelenir ve işlem biter bitmez silinir.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = cfg.allowCloudVideoUpload,
                        onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(allowCloudVideoUpload = on) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }
            }
        }

        // Honest Warnings & Explicit ASR Error Card
        if (state.warnings.isNotEmpty() || state.asrErrorDetail != null) {
            SectionCard(title = "Dürüst Durum, ASR ve Kalite Bildirimleri") {
                state.asrErrorDetail?.let { asrErr ->
                    Text("✕ ASR Hatası: $asrErr", color = RavnexColors.Error, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                }
                state.warnings.forEach { w ->
                    Text("• $w", color = RavnexColors.Warning, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }

        // Live Progress / Active Job Status (Real elapsed time, sub-stage, model & retry-wait telemetry — NO fake ETA!)
        if (state.isBusy || state.errorMessage != null || state.clips.isNotEmpty()) {
            var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(state.isBusy, state.jobStartedAtMs) {
                while (state.isBusy && state.jobStartedAtMs > 0L) {
                    nowMs = System.currentTimeMillis()
                    delay(1000L)
                }
            }
            val elapsedMs = if (state.jobStartedAtMs > 0L) (nowMs - state.jobStartedAtMs).coerceAtLeast(0L) else 0L

            SectionCard(title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.status_card_title) + (state.activeJobId?.let { " · ${it.takeLast(8)}" } ?: "")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        state.phaseMessage,
                        color = RavnexColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.isBusy && elapsedMs > 0L) {
                        StatusPill(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.status_elapsed, formatMs(elapsedMs)), RavnexColors.Purple)
                    }
                }
                if (state.activeStageName != null || state.queueStatusLabel != null || state.lastFrameTelemetry != null || state.fallbackReason != null) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.activeStageName?.takeIf { it.isNotBlank() }?.let { stageName ->
                            StatusPill(stageName, RavnexColors.Accent)
                        }
                        state.queueStatusLabel?.takeIf { it.isNotBlank() }?.let { qLabel ->
                            StatusPill(qLabel, RavnexColors.Purple)
                        }
                        state.lastFrameTelemetry?.takeIf { it.isNotBlank() }?.let { frameTel ->
                            StatusPill(frameTel, RavnexColors.Success)
                        }
                        state.fallbackReason?.takeIf { it.isNotBlank() }?.let { fb ->
                            StatusPill("Yedek: $fb", RavnexColors.Warning)
                        }
                    }
                }
                state.stageDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                    Spacer(Modifier.height(4.dp))
                    Text(detail, color = RavnexColors.TextSecondary, fontSize = 12.sp)
                }
                state.retryWaitReason?.takeIf { it.isNotBlank() }?.let { wait ->
                    Spacer(Modifier.height(6.dp))
                    StatusPill("⏳ $wait", RavnexColors.Warning)
                }
                state.transcriptionInfo?.let {
                    Spacer(Modifier.height(4.dp))
                    Text("Altyazı: $it", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                }
                state.activeProviderInfo?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = RavnexColors.Purple, fontSize = 12.sp)
                }
                state.lastCheckpointLabel?.takeIf { it.isNotBlank() }?.let { cpLabel ->
                    Spacer(Modifier.height(3.dp))
                    Text("Kontrol noktası: $cpLabel", color = RavnexColors.Success, fontSize = 11.sp)
                }
                if (!state.isBusy && !state.stageTimingsSummary.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text("Aşama süreleri: ${state.stageTimingsSummary}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                if (state.isBusy) {
                    Spacer(Modifier.height(10.dp))
                    val pctInt = (state.overallProgress * 100f).toInt().coerceIn(0, 100)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (state.isIndeterminateStage) "Harici yanıt / analiz bekleniyor…" else "Genel ilerleme",
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        Text(
                            if (state.isIndeterminateStage) "%$pctInt · Aktif" else "%$pctInt",
                            color = RavnexColors.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (state.isIndeterminateStage) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                            color = RavnexColors.Accent,
                            trackColor = RavnexColors.SurfaceElevated
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { state.overallProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                            color = RavnexColors.Accent,
                            trackColor = RavnexColors.SurfaceElevated
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { ClipPipelineController.cancel(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.status_cancel_keep_cp), color = RavnexColors.Error)
                    }
                }
                state.errorMessage?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(err, color = RavnexColors.Error, fontSize = 12.sp)
                }
                if (!state.isBusy && state.clips.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onNavigateToClips,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Success)
                    ) {
                        Text("Mevcut ${state.clips.size} Çıktıyı Önizle, Düzenle & Paylaş", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
                // V4.5+ Gerçek Analiz Bilgisi Paneli: üretim tamamlandığında gerçek analiz verilerini gösterir.
                if (!state.isBusy && state.detectedContentTypeLabel != null) {
                    Spacer(Modifier.height(14.dp))
                    AnalysisInfoPanel(
                        detectedContentTypeLabel = state.detectedContentTypeLabel,
                        webcamDetected = state.webcamDetected,
                        webcamConfidence = state.webcamConfidence,
                        contentConfidence = state.contentConfidence,
                        analysisEngine = state.analysisEngine,
                        asdBackendUsed = state.asdBackendUsed,
                        analysisEvidenceSummary = state.analysisEvidenceSummary,
                        detectedSpeakerCount = state.detectedSpeakerCount,
                        hasAnalysis = true,
                        manualRoiActive = manualRoiMatchesCurrentSource,
                        onOpenManualRoiPicker = if (state.source != null) ({ showManualRoiDialog = true }) else null
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onOpenAccounts,
                modifier = Modifier.weight(1f).height(44.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.btn_open_accounts), color = RavnexColors.TextPrimary, fontSize = 12.sp, maxLines = 1)
            }
            OutlinedButton(
                onClick = { showHelpDialog = true },
                modifier = Modifier.weight(1f).height(44.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.btn_open_guide), color = RavnexColors.Purple, fontSize = 12.sp, maxLines = 1)
            }
        }
        Spacer(Modifier.height(10.dp))
    } // end scrollable content Column

    // V4.9.2 A11: Sticky Bottom Generate CTA Bar (always 1-thumb reachable on 360dp-412dp screens!)
    val totalPlannedOutputs = cfg.clipCount * cfg.outputAspectRatios.size.coerceAtLeast(1)
    val ratiosSummary = cfg.outputAspectRatios.joinToString("+") { it.shortLabel }
    Surface(
        color = RavnexColors.Surface,
        shadowElevation = 10.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
            if (state.isBusy) {
                LinearProgressIndicator(
                    progress = { state.overallProgress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = RavnexColors.Accent,
                    trackColor = RavnexColors.SurfaceElevated
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        if (state.shortSourceWarning != null) {
                            showShortConfirmDialog = true
                        } else {
                            launchGeneration()
                        }
                    },
                    enabled = !state.isBusy && state.source != null,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) {
                    Text(
                        text = when {
                            state.isBusy -> "Üretiliyor (%${(state.overallProgress * 100).toInt()})…"
                            state.source == null -> "Başlamak İçin Video Seçin"
                            cfg.outputAspectRatios.size > 1 ->
                                "$totalPlannedOutputs ÇOKLU ORAN ÜRET ($ratiosSummary)"
                            state.previousClipCountForSource > 0 ->
                                "YENİ ${cfg.clipCount} KLİP ÜRET ($ratiosSummary · ${cfg.resolution.label})"
                            cfg.autoProMode -> "OTOMATİK PRO ÜRET ($ratiosSummary · ${cfg.clipCount} Klip)"
                            else -> "${cfg.clipCount} KLİP ÜRET ($ratiosSummary · ${cfg.resolution.label} · ${cfg.fps.fps}fps)"
                        },
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                }
                if (state.isBusy) {
                    OutlinedButton(
                        onClick = { ClipPipelineController.cancel(context) },
                        modifier = Modifier.height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Text("Durdur", color = RavnexColors.Error, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
    } // end outer Column
}

@Composable
private fun AspectRatioPreviewChip(
    ratio: VideoAspectRatio,
    widthPx: Int,
    heightPx: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) RavnexColors.Accent.copy(alpha = 0.20f) else RavnexColors.SurfaceElevated
    val border = if (selected) RavnexColors.Accent else RavnexColors.Border
    val aspect = (widthPx.toFloat() / heightPx.toFloat().coerceAtLeast(1f)).coerceIn(0.45f, 2.4f)
    val boxMax = 24f
    val iconW = if (aspect >= 1f) boxMax else (boxMax * aspect).coerceAtLeast(10f)
    val iconH = if (aspect >= 1f) (boxMax / aspect).coerceAtLeast(10f) else boxMax

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier.size(26.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(iconW.dp)
                    .height(iconH.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .border(
                        width = 1.6.dp,
                        color = if (selected) RavnexColors.Accent else RavnexColors.TextSecondary,
                        shape = RoundedCornerShape(3.dp)
                    )
                    .background(if (selected) RavnexColors.Accent.copy(alpha = 0.22f) else Color.Transparent)
            )
        }
        Text(
            ratio.shortLabel,
            color = if (selected) Color.White else RavnexColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            "${widthPx}×${heightPx}",
            color = RavnexColors.TextSecondary,
            fontSize = 9.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun SourceVideoPreview(filePath: String) {
    val context = LocalContext.current
    val player = remember(filePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(java.io.File(filePath))))
            prepare()
            playWhenReady = false
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                }
            },
            update = { it.player = player }
        )
    }
}

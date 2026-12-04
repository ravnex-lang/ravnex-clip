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
    var showAsrSrtPaste by remember { mutableStateOf(false) }
    var asrSrtDraft by remember { mutableStateOf("") }
    var multiFormatEnabled by remember { mutableStateOf(cfg.outputAspectRatios.size > 1) }
    var selectedSubtitleCategory by remember { mutableStateOf("Tümü") }

    fun launchGeneration(allowOutOfRangeShort: Boolean = false) {
        ClipPipelineController.generateClips(
            context = context,
            allowOutOfRangeShortSource = allowOutOfRangeShort
        ) { clips ->
            if (clips.isNotEmpty()) onNavigateToClips()
        }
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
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
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_aspect),
            subtitle = "Gerçek oran önizlemesi ve piksel boyutları. Tek işte birden fazla oranda çıktı üretebilirsiniz."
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
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_content),
            subtitle = "Her klip doğal cümle sonlarına göre değişken uzunlukta seçilir; tüm klipler sabit süreye kilitlenmez."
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
                    StatusPill(if (cfg.subtitleStyle.enabled) "${cfg.subtitleStyle.preset.labelTr} (${cfg.subtitleStyle.sizingMode.labelTr.substringBefore(' ')})" else "Altyazı Kapalı", RavnexColors.Warning)
                    if (cfg.generateSeoAndCover) StatusPill("SEO & Kapak ✓", RavnexColors.Success)
                }
            }
        }

        // Advanced Manual Controls (visible when Gelişmiş Ayarlar is active)
        if (!cfg.autoProMode) {
            SectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_quality),
                subtitle = "360p–1080p ve 24/30/45/60 FPS zorunlu temel; 2K/4K/90/120 FPS ve H.265 donanım kontrollü opsiyoneldir."
            ) {
                Text("Çözünürlük Sınıfı (${primaryRatio.shortLabel} → ${primaryOutW}×${primaryOutH})", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = ResolutionPreset.entries,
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
                    items = FpsOption.entries,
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
                Text("Ses İşleme Modu", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = AudioProcessMode.entries,
                    selected = cfg.audioProcessMode,
                    label = { it.labelTr },
                    onSelect = { am -> ClipPipelineController.updateConfig { it.copy(audioProcessMode = am) } }
                )
                Text(cfg.audioProcessMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                Spacer(Modifier.height(10.dp))
                Text("İşleme Motoru (Her Zaman Yerel Yedekli)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = RenderEngineMode.entries,
                    selected = cfg.renderEngine,
                    label = { it.labelTr },
                    onSelect = { eng -> ClipPipelineController.updateConfig { it.copy(renderEngine = eng) } }
                )
            }

            SectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_director),
                subtitle = "Sahne içinde yumuşak takip, kamera açısı değişiminde sıfır sürüklenmeli sert kesme ve yüksek çözünürlüklü aktif konuşmacı takibi."
            ) {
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
                        ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(editMode = em)) }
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
                Text("Yüz Güvenli Kenar Payı: %${(cfg.cropSettings.faceSafeMargin * 100).toInt()} · Takip Hızı: ${"%.1fx".format(cfg.cropSettings.trackingSpeed)}", color = RavnexColors.TextPrimary, fontSize = 11.sp)
                Slider(
                    value = cfg.cropSettings.faceSafeMargin,
                    valueRange = 0.22f..0.52f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(faceSafeMargin = v)) } }
                )
                Slider(
                    value = cfg.cropSettings.trackingSpeed,
                    valueRange = 0.5f..1.5f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(trackingSpeed = v)) } }
                )
                Text("Otomatik Zoom Üst Sınırı: ${"%.2fx".format(cfg.cropSettings.maxAutoZoom)}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = cfg.cropSettings.maxAutoZoom,
                    valueRange = 1.0f..1.8f,
                    onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(cropSettings = it.cropSettings.copy(maxAutoZoom = v)) } }
                )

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

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("GPU Görüntü Netleştirme (Opsiyonel)", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Hafif keskinlik, kontrast ve canlılık (varsayılan kapalı — orijinali korur)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = cfg.enhancement.enabled,
                        onCheckedChange = { on ->
                            ClipPipelineController.updateConfig { it.copy(enhancement = it.enhancement.copy(enabled = on)) }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Purple)
                    )
                }
            }

            SectionCard(
                title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_sec_subtitles),
                subtitle = "Sabit boyut modu kısa/uzun cümlelerde yazı büyüklüğünü korur; CJK ve Arapça RTL dahil 12 dil çevirisi desteklenir."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Otomatik Türkçe Altyazı Ekle", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (safeProviders.any { it.supportsAudioAsr })
                                "Hazır Ücretsiz ASR: ${safeProviders.filter { it.supportsAudioAsr }.joinToString { it.displayName }}"
                            else
                                "Otomatik konuşma tanıma için Hesaplar'dan Groq veya Gemini ekleyin (SRT içe aktarım her zaman açık)",
                            color = if (safeProviders.any { it.supportsAudioAsr }) RavnexColors.Success else RavnexColors.Warning,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = cfg.subtitleStyle.enabled,
                        onCheckedChange = { on ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(enabled = on)) }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }

                if (cfg.subtitleStyle.enabled) {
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
                    ChoiceChipRow(
                        items = SubtitlePosition.entries,
                        selected = cfg.subtitleStyle.position,
                        label = { it.labelTr },
                        onSelect = { pos ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(position = pos, customVerticalY = null)) }
                        }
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

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
                    Spacer(Modifier.height(10.dp))
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_translation_title), color = RavnexColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = LanguageOption.entries,
                        selected = cfg.translateTo,
                        label = { lang ->
                            if (lang == LanguageOption.NONE) lang.labelTr
                            else if (lang.isCjk || lang.isRtl) "${lang.labelTr} · ${lang.nativeLabel}"
                            else lang.labelTr
                        },
                        onSelect = { lang -> ClipPipelineController.updateConfig { it.copy(translateTo = lang) } }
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
                        label = { Text("Özel Terimler / Sözlük (İsteğe Bağlı)", fontSize = 11.sp) },
                        placeholder = { Text("Örn: Tor, VPN, Valorant, RAVNEX, POCO X8 Pro", fontSize = 11.sp) },
                        supportingText = {
                            Text("Çevrimdışı bağlam koruması her zaman aktiftir; buraya yazılan özel isimler bozulmaz.", fontSize = 10.sp)
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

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
                if (state.isBusy) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { state.overallProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = RavnexColors.Accent,
                        trackColor = RavnexColors.SurfaceElevated
                    )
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
                        hasAnalysis = true
                    )
                }
            }
        }

        // Primary CTA (truthfully displays total output count = clips × formats!)
        val totalPlannedOutputs = cfg.clipCount * cfg.outputAspectRatios.size.coerceAtLeast(1)
        val ratiosSummary = cfg.outputAspectRatios.joinToString("+") { it.shortLabel }
        Button(
            onClick = {
                if (state.shortSourceWarning != null) {
                    showShortConfirmDialog = true
                } else {
                    launchGeneration()
                }
            },
            enabled = !state.isBusy && state.source != null,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
        ) {
            Text(
                text = when {
                    state.isBusy -> "Çıktılar Hazırlanıyor (%${(state.overallProgress * 100).toInt()})…"
                    cfg.outputAspectRatios.size > 1 ->
                        "$totalPlannedOutputs ÇOKLU ORAN ÇIKTI ÜRET ($ratiosSummary)"
                    state.previousClipCountForSource > 0 ->
                        "YENİ ${cfg.clipCount} KLİP ÜRET ($ratiosSummary · ${cfg.resolution.label})"
                    cfg.autoProMode -> "OTOMATİK PRO ÜRETİMİ BAŞLAT ($ratiosSummary · ${cfg.clipCount} Klip)"
                    else -> "${cfg.clipCount} KLİP OLUŞTUR ($ratiosSummary · ${cfg.resolution.label} · ${cfg.fps.fps} FPS)"
                },
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp,
                maxLines = 1
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onOpenAccounts,
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.btn_open_accounts), color = RavnexColors.TextPrimary, fontSize = 12.sp, maxLines = 1)
            }
            OutlinedButton(
                onClick = { showHelpDialog = true },
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.btn_open_guide), color = RavnexColors.Purple, fontSize = 12.sp, maxLines = 1)
            }
        }

        Spacer(Modifier.height(16.dp))
    }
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

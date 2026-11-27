package com.ravnex.clip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.RenderEngineMode
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.SupportLevel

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
    val capCheck = remember(cfg.resolution, cfg.fps) { DeviceCapabilities.checkSupport(cfg.resolution, cfg.fps) }
    var showShortConfirmDialog by remember { mutableStateOf(false) }

    fun launchGeneration(allowOutOfRangeShort: Boolean = false) {
        ClipPipelineController.generateClips(
            context = context,
            allowOutOfRangeShortSource = allowOutOfRangeShort
        ) { clips ->
            if (clips.isNotEmpty()) onNavigateToClips()
        }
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
                OutlinedButton(onClick = { showShortConfirmDialog = false }) { Text("Farklı Video Seçeceğim") }
            }
        )
    }

    // V3 Explicit ASR Failure Choice Dialog (NEVER silently mark subtitleless output as ASR success!)
    state.pendingAsrFailureReason?.let { asrReason ->
        AlertDialog(
            onDismissRequest = { ClipPipelineController.dismissPendingAsrFailure() },
            containerColor = RavnexColors.Surface,
            title = { Text("Otomatik Altyazı Oluşturulamadı", color = RavnexColors.Error, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(asrReason, color = RavnexColors.TextPrimary, fontSize = 13.sp)
                    Text(
                        "Altyazısız üretim sessizce başarılı sayılmaz. Aşağıdan tekrar deneyebilir, Hesaplar sekmesinden ücretsiz Groq/Gemini anahtarı ekleyebilir veya açıkça altyazısız devam edebilirsiniz.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        ClipPipelineController.retryAsrAndGenerate(context) { clips ->
                            if (clips.isNotEmpty()) onNavigateToClips()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Altyazıyı Tekrar Dene", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        ClipPipelineController.dismissPendingAsrFailure()
                        onOpenAccounts()
                    }) { Text("Hesaplar", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        ClipPipelineController.continueGenerationWithoutSubtitles(context) { clips ->
                            if (clips.isNotEmpty()) onNavigateToClips()
                        }
                    }) { Text("Altyazısız Devam", fontSize = 12.sp, color = RavnexColors.Warning) }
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
        // Brand Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("RAVNEX", color = RavnexColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Black, maxLines = 1, softWrap = false)
                    Text("CLIP", color = RavnexColors.Accent, fontSize = 22.sp, fontWeight = FontWeight.Black, maxLines = 1, softWrap = false)
                    Text("V3", color = RavnexColors.Purple, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                }
                Text(
                    "Reklamsız · Filigransız · Sıfır Ek Maliyet",
                    color = RavnexColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill(
                    text = if (safeProviders.isEmpty()) "Çevrimdışı" else "${safeProviders.size} Güvenli AI",
                    color = if (safeProviders.isEmpty()) RavnexColors.Warning else RavnexColors.Success
                )
                if (freeOnlyMode) {
                    StatusPill("Ücretsiz Mod ✓", RavnexColors.Success)
                }
            }
        }

        // Resumable Interrupted Job Checkpoint Banner
        state.resumableCheckpoint?.let { cp ->
            val ready = cp.clips.count { it.status == com.ravnex.clip.model.ClipStatus.READY }
            SectionCard(
                title = "Yarım Kalan İş Bulundu ($ready/${cp.clips.size} klip tamamlanmıştı)",
                subtitle = "Kaynak: ${cp.sourceDisplayName} · Kaldığınız klipten güvenle devam edebilirsiniz."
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
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (proSelected) RavnexColors.Accent else RavnexColors.SurfaceElevated
                )
            ) {
                Text(
                    "Otomatik Pro",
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
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (!proSelected) RavnexColors.Purple else RavnexColors.SurfaceElevated
                )
            ) {
                Text(
                    "Gelişmiş Ayarlar",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    color = if (!proSelected) Color.White else RavnexColors.TextSecondary
                )
            }
        }

        // 1. Source Video Card with Clear Source Specs + Short-Source Warning
        SectionCard(
            title = "1. Kaynak Video",
            subtitle = "Uzun videonun TAMAMI analiz edilir (24.000 karakter sınırı yok). Önceki klipleriniz silinmez."
        ) {
            Button(
                onClick = onPickVideo,
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) {
                Text(
                    if (state.source == null) "Galeriden Kaynak Video Seç" else "Farklı Kaynak Video Seç",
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

                // Short source / previously exported clip warning!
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

                // Embedded burned-in subtitle risk warning (honest disclosure: cannot auto-remove)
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

        // 2. Quick Pro Production Parameters (Always Visible in both Auto Pro & Advanced!)
        SectionCard(
            title = "2. Platform, İçerik Türü, Klip Adedi ve Süre",
            subtitle = "Her klip içeriğe göre doğal değişken uzunlukta seçilir; tüm klipler 60 sn'ye sabitlenmez."
        ) {
            Text("Hedef Platform (SEO & Yayın Paketi)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = TargetPlatform.entries,
                selected = cfg.targetPlatform,
                label = { it.shortLabel },
                onSelect = { p -> ClipPipelineController.updateConfig { it.copy(targetPlatform = p) } }
            )

            Spacer(Modifier.height(10.dp))
            Text("Video İçerik Türü (AI Seçimi & Kadraj Yönetmeni)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = VideoContentType.entries,
                selected = cfg.contentType,
                label = { it.labelTr },
                onSelect = { ct -> ClipPipelineController.updateConfig { it.copy(contentType = ct) } }
            )

            Spacer(Modifier.height(10.dp))
            Text("Üretilecek Klip Adedi", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = listOf(3, 4, 5, 6, 8, 10),
                selected = cfg.clipCount,
                label = { "$it Klip" },
                onSelect = { n -> ClipPipelineController.updateConfig { it.copy(clipCount = n) } }
            )

            Spacer(Modifier.height(10.dp))
            Text("Klip Süre Aralığı (Doğal Cümle Bitişli)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            val durationPresets = listOf(
                10 to 30,
                10 to 60,
                15 to 45,
                30 to 60,
                45 to 90,
                60 to 120
            )
            ChoiceChipRow(
                items = durationPresets,
                selected = cfg.minDurationSec to cfg.maxDurationSec,
                label = { (a, b) -> "$a–$b sn${if (b > 60) "*" else ""}" },
                onSelect = { (a, b) ->
                    ClipPipelineController.updateConfig { it.copy(minDurationSec = a, maxDurationSec = b) }
                }
            )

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
                    StatusPill("${cfg.resolution.label} · ${cfg.fps.fps} FPS", RavnexColors.Success)
                    StatusPill(cfg.cropMode.labelTr, RavnexColors.Purple)
                    StatusPill(cfg.contentType.labelTr, RavnexColors.Purple)
                    StatusPill(cfg.qualityProfile.labelTr, RavnexColors.TextSecondary)
                    StatusPill(if (cfg.subtitleStyle.enabled) "Altyazı: ${cfg.subtitleStyle.preset.labelTr}" else "Altyazı Kapalı", RavnexColors.Warning)
                    if (cfg.generateSeoAndCover) StatusPill("Otomatik SEO & Kapak ✓", RavnexColors.Success)
                }
            }
        }

        // Advanced Manual Controls (visible when Gelişmiş Ayarlar is active)
        if (!cfg.autoProMode) {
            SectionCard(
                title = "3. Çözünürlük, Kare Hızı, Kalite & Motor",
                subtitle = "Cihaz kodlayıcısı canlı denetlenir; kaynaktan yüksek FPS kare tekrarı olarak dürüstçe bildirilir."
            ) {
                Text("Çözünürlük (9:16 Dikey MP4)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = ResolutionPreset.entries,
                    selected = cfg.resolution,
                    label = { res ->
                        val sup = DeviceCapabilities.checkSupport(res, cfg.fps).support
                        val mark = when (sup) {
                            SupportLevel.SUPPORTED_HW -> "✓"
                            SupportLevel.SUPPORTED_SW -> "SW"
                            SupportLevel.UNSUPPORTED -> "✕"
                        }
                        "${res.label}${if (res.optional) "*" else ""} $mark"
                    },
                    onSelect = { res -> ClipPipelineController.updateConfig { it.copy(resolution = res) } }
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
                    "Kodlayıcı (${cfg.resolution.width}×${cfg.resolution.height} @ ${cfg.fps.fps} FPS): ${capCheck.support.labelTr}" +
                        (capCheck.encoderName?.let { " ($it)" } ?: ""),
                    color = capColor,
                    fontSize = 12.sp
                )

                Spacer(Modifier.height(10.dp))
                Text("Görüntü Kalite Modu", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = QualityProfile.entries,
                    selected = cfg.qualityProfile,
                    label = { it.labelTr },
                    onSelect = { qp -> ClipPipelineController.updateConfig { it.copy(qualityProfile = qp) } }
                )
                Spacer(Modifier.height(4.dp))
                Text(cfg.qualityProfile.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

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
                title = "4. Akıllı Kadraj V3 (8 Mod) & Görüntü İyileştirme",
                subtitle = "Ses-görsel aktif konuşmacı takibi + 3+ kişi geniş güvenlik + yüz-güvenli kesilmez kadraj."
            ) {
                ChoiceChipRow(
                    items = CropMode.entries,
                    selected = cfg.cropMode,
                    label = { it.labelTr },
                    onSelect = { mode -> ClipPipelineController.updateConfig { it.copy(cropMode = mode) } }
                )
                Spacer(Modifier.height(6.dp))
                Text(cfg.cropMode.descriptionTr, color = RavnexColors.TextSecondary, fontSize = 12.sp)

                if (cfg.cropMode == CropMode.MANUAL) {
                    Spacer(Modifier.height(10.dp))
                    Text("Yatay Odak: %${(cfg.manualFocusX * 100).toInt()}", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Slider(
                        value = cfg.manualFocusX,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(manualFocusX = v) } },
                        colors = SliderDefaults.colors(thumbColor = RavnexColors.Accent, activeTrackColor = RavnexColors.Accent)
                    )
                    Text("Yakınlaştırma: ${"%.2f".format(cfg.manualZoom)}x", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Slider(
                        value = cfg.manualZoom,
                        valueRange = 1.0f..2.2f,
                        onValueChange = { v -> ClipPipelineController.updateConfig { it.copy(manualZoom = v) } },
                        colors = SliderDefaults.colors(thumbColor = RavnexColors.Purple, activeTrackColor = RavnexColors.Purple)
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("GPU Görüntü Netleştirme (Opsiyonel)", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Keskinlik, kontrast ve canlılık iyileştirmesi", color = RavnexColors.TextSecondary, fontSize = 11.sp)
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
                title = "5. Profesyonel Türkçe Altyazı (14 Stil) & SEO",
                subtitle = "Gerçek piksel genişliğiyle dengeli 2 satır kırma, yetim kelime önleme ve her satırda bağımsız ortalama."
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
                                "Otomatik konuşma tanıma için Hesaplar'dan Groq veya Gemini ekleyin",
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
                    Text("Altyazı Stili (14 Modern Hazır Stil)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = SubtitlePreset.entries,
                        selected = cfg.subtitleStyle.preset,
                        label = { it.labelTr },
                        onSelect = { preset ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.withPreset(preset)) }
                        }
                    )

                    Spacer(Modifier.height(10.dp))
                    Text("Konum & En Fazla Satır", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = SubtitlePosition.entries,
                        selected = cfg.subtitleStyle.position,
                        label = { it.labelTr },
                        onSelect = { pos ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(position = pos, customVerticalY = null)) }
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = listOf(1, 2, 3),
                        selected = cfg.subtitleStyle.maxLines,
                        label = { "Maks. $it Satır" },
                        onSelect = { m ->
                            ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(maxLines = m)) }
                        }
                    )

                    Spacer(Modifier.height(10.dp))
                    Text("Otomatik Çeviri Hedef Dili", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = LanguageOption.entries,
                        selected = cfg.translateTo,
                        label = { it.labelTr },
                        onSelect = { lang -> ClipPipelineController.updateConfig { it.copy(translateTo = lang) } }
                    )

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Türkçe İmla & Noktalama Kontrolü (AI · Opsiyonel)", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("Zaman damgalarını bozmadan yalnızca Türkçe harf ve noktalama düzeltir (ek kota kullanır).", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                        }
                        Switch(
                            checked = cfg.polishTurkishSubtitlesWithAi,
                            onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(polishTurkishSubtitlesWithAi = on) } },
                            colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Purple)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Otomatik SEO Paketi + Kapak Görseli", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("Başlık, açıklama, hashtag ve yüz-güvenli düzenlenebilir kapak JPG", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = cfg.generateSeoAndCover,
                        onCheckedChange = { on -> ClipPipelineController.updateConfig { it.copy(generateSeoAndCover = on) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Success)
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

        // Live Progress / Active Job Status
        if (state.isBusy || state.errorMessage != null || state.clips.isNotEmpty()) {
            SectionCard(title = "İşlem Durumu" + (state.activeJobId?.let { " · ${it.takeLast(8)}" } ?: "")) {
                Text(state.phaseMessage, color = RavnexColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                state.transcriptionInfo?.let {
                    Spacer(Modifier.height(4.dp))
                    Text("Altyazı: $it", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                }
                state.activeProviderInfo?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = RavnexColors.Purple, fontSize = 12.sp)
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
                        Text("İşlemi İptal Et (Kontrol Noktasını Koru)", color = RavnexColors.Error)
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
                        Text("Mevcut ${state.clips.size} Klibi Düzenle, SEO & Paylaş", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Primary CTA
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
                    state.isBusy -> "Klipler Hazırlanıyor (%${(state.overallProgress * 100).toInt()})…"
                    state.previousClipCountForSource > 0 ->
                        "AYNI KAYNAKTAN YENİ ${cfg.clipCount} KLİP ÜRET (${cfg.targetPlatform.shortLabel})"
                    cfg.autoProMode -> "OTOMATİK PRO ÜRETİMİ BAŞLAT (${cfg.clipCount} Klip · ${cfg.targetPlatform.shortLabel})"
                    else -> "${cfg.clipCount} KLİP OLUŞTUR (${cfg.resolution.label} · ${cfg.fps.fps} FPS)"
                },
                fontWeight = FontWeight.ExtraBold,
                fontSize = 14.sp,
                maxLines = 1
            )
        }

        OutlinedButton(
            onClick = onOpenAccounts,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                "AI Anahtarları, Ücretsiz Mod & Abonelik Hesaplarını Yönet",
                color = RavnexColors.TextPrimary,
                fontSize = 12.sp
            )
        }

        Spacer(Modifier.height(16.dp))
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

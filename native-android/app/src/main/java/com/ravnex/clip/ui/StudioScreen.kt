package com.ravnex.clip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.remember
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
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.SupportLevel

@Composable
fun StudioScreen(
    state: PipelineState,
    onPickVideo: () -> Unit,
    onOpenAccounts: () -> Unit,
    onNavigateToClips: () -> Unit
) {
    val context = LocalContext.current
    val keyStore = remember(context) { ApiKeyStore(context) }
    val configuredProviders = remember(state.isBusy, state.activeProviderInfo) { keyStore.configured() }
    val cfg = state.config
    val capCheck = remember(cfg.resolution, cfg.fps) { DeviceCapabilities.checkSupport(cfg.resolution, cfg.fps) }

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
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("RAVNEX", color = RavnexColors.TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Black)
                    Text("CLIP", color = RavnexColors.Accent, fontSize = 26.sp, fontWeight = FontWeight.Black)
                }
                Text(
                    "Reklamsız · Filigransız · Gerçek 1080p 9:16 Stüdyo",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            StatusPill(
                text = if (configuredProviders.isEmpty()) "Çevrimdışı" else "${configuredProviders.size} AI Bağlı",
                color = if (configuredProviders.isEmpty()) RavnexColors.Warning else RavnexColors.Success
            )
        }

        // Source Video Picker & Inline Preview
        SectionCard(
            title = "1. Kaynak Video",
            subtitle = "Galeriden MP4 / MOV / MKV video seçin — yerel cihazda işlenir."
        ) {
            Button(
                onClick = onPickVideo,
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) {
                Text(
                    if (state.source == null) "Galeriden Video Seç" else "Farklı Video Seç",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            state.source?.let { src ->
                Spacer(Modifier.height(12.dp))
                SourceVideoPreview(filePath = src.localFilePath)
                Spacer(Modifier.height(8.dp))
                Text(src.displayName, color = RavnexColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    "${src.displayWidth}×${src.displayHeight} · ${"%.1f".format(src.fps)} FPS · " +
                        "${formatMs(src.durationMs)} · ${formatFileSize(src.fileSizeBytes)} · " +
                        if (src.hasAudio) "Sesli (${src.audioMime?.removePrefix("audio/") ?: "ok"})" else "Sessiz",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        // Output Resolution & FPS (with truthful device codec support indicator)
        SectionCard(
            title = "2. Çözünürlük ve Kare Hızı (FPS)",
            subtitle = "Cihaz donanım kodlayıcısı canlı denetlenir; sahte kare veya yapay ölçekleme yapılmaz."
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
                    "${res.label}${if (res.optional) " (Ops.)" else ""} $mark"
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

            Spacer(Modifier.height(8.dp))
            val capColor = when (capCheck.support) {
                SupportLevel.SUPPORTED_HW -> RavnexColors.Success
                SupportLevel.SUPPORTED_SW -> RavnexColors.Warning
                SupportLevel.UNSUPPORTED -> RavnexColors.Error
            }
            Text(
                text = "Seçili mod (${cfg.resolution.width}×${cfg.resolution.height} @ ${cfg.fps.fps} FPS): ${capCheck.support.labelTr}" +
                    (capCheck.encoderName?.let { " ($it)" } ?: ""),
                color = capColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            capCheck.note?.let {
                Text(it, color = RavnexColors.Warning, fontSize = 11.sp)
            }
        }

        // Clip Count & Duration Bounds
        SectionCard(
            title = "3. Klip Adedi ve Süre Aralığı",
            subtitle = "Uygun kaynak videodan en az 3 anlamlı, çakışmayan klip üretilir."
        ) {
            Text("Üretilecek Klip Adedi", color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ChoiceChipRow(
                items = listOf(3, 4, 5, 6, 8, 10),
                selected = cfg.clipCount,
                label = { "$it Klip" },
                onSelect = { n -> ClipPipelineController.updateConfig { it.copy(clipCount = n) } }
            )

            Spacer(Modifier.height(10.dp))
            Text("Klip Süre Aralığı", color = RavnexColors.TextSecondary, fontSize = 12.sp)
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
                label = { (a, b) -> "$a–$b sn${if (b > 60) " (Ops.)" else ""}" },
                onSelect = { (a, b) ->
                    ClipPipelineController.updateConfig { it.copy(minDurationSec = a, maxDurationSec = b) }
                }
            )
        }

        // Dynamic Smart Crop & Optional Enhancement
        SectionCard(
            title = "4. Dinamik Akıllı Kadraj & Kalite",
            subtitle = "ML Kit yüz takibi + hareket algılama + sahne kesme uyumu. Her klip sonradan manuel düzenlenebilir."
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
                    valueRange = 1.0f..2.0f,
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
                    Text("Gelişmiş Görüntü Netleştirme (Opsiyonel)", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("GPU keskinlik, kontrast ve canlılık iyileştirmesi", color = RavnexColors.TextSecondary, fontSize = 11.sp)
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

        // Turkish Automatic Subtitles & Translation
        SectionCard(
            title = "5. Türkçe Otomatik Altyazı ve Çeviri",
            subtitle = "Her altyazı satırı kendi genişliğine göre bağımsız ortalanır (2. ve 3. satır kayması olmaz)."
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Otomatik Türkçe Altyazı Ekle", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (configuredProviders.any { it.supportsAudioAsr })
                            "Hazır ASR: ${configuredProviders.filter { it.supportsAudioAsr }.joinToString { it.displayName }}"
                        else
                            "Otomatik konuşma tanıma için Hesaplar'dan Groq veya Gemini anahtarı ekleyin",
                        color = if (configuredProviders.any { it.supportsAudioAsr }) RavnexColors.Success else RavnexColors.Warning,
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
                Text("Altyazı Stili", color = RavnexColors.TextSecondary, fontSize = 12.sp)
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
                Text("Altyazı Konumu", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = SubtitlePosition.entries,
                    selected = cfg.subtitleStyle.position,
                    label = { it.labelTr },
                    onSelect = { pos ->
                        ClipPipelineController.updateConfig { it.copy(subtitleStyle = it.subtitleStyle.copy(position = pos)) }
                    }
                )

                Spacer(Modifier.height(10.dp))
                Text("Otomatik Çeviri Hedef Dili (AI + Ücretsiz ML Kit)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = LanguageOption.entries,
                    selected = cfg.translateTo,
                    label = { it.labelTr },
                    onSelect = { lang -> ClipPipelineController.updateConfig { it.copy(translateTo = lang) } }
                )
            }
        }

        // Warnings (Honest transparency)
        if (state.warnings.isNotEmpty()) {
            SectionCard(title = "Dürüst Kalite & Cihaz Notları") {
                state.warnings.forEach { w ->
                    Text("• $w", color = RavnexColors.Warning, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }

        // Progress / Error Banner
        if (state.isBusy || state.errorMessage != null || state.clips.isNotEmpty()) {
            SectionCard(title = "İşlem Durumu") {
                Text(state.phaseMessage, color = RavnexColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
                        onClick = { ClipPipelineController.cancel() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("İşlemi İptal Et", color = RavnexColors.Error)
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
                        Text("Üretilen ${state.clips.size} Klibi Görüntüle ve Düzenle", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Primary Action CTA
        Button(
            onClick = {
                ClipPipelineController.generateClips(context) { clips ->
                    if (clips.isNotEmpty()) onNavigateToClips()
                }
            },
            enabled = !state.isBusy && state.source != null,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
        ) {
            Text(
                text = if (state.isBusy) "Klipler Hazırlanıyor…"
                else "${cfg.clipCount} KLİP OLUŞTUR (${cfg.resolution.label} · ${cfg.fps.fps} FPS)",
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp
            )
        }

        OutlinedButton(
            onClick = onOpenAccounts,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                "AI Anahtarları & Abonelik Hesaplarını Yönet (Gemini · Groq · NVIDIA · OpenRouter)",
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

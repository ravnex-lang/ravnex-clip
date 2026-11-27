package com.ravnex.clip.ui

import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.ravnex.clip.ai.EditorAppIntegration
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.storage.GallerySaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipsScreen(
    state: PipelineState,
    onGoToStudio: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editingClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var activePreviewId by remember { mutableStateOf<String?>(null) }
    var batchBusy by remember { mutableStateOf(false) }

    val readyClips = remember(state.clips) { state.clips.filter { it.status == ClipStatus.READY && it.outputFile?.exists() == true } }

    editingClip?.let { clip ->
        state.source?.let { src ->
            ClipEditorDialog(
                clip = clip,
                source = src,
                globalSubtitles = state.globalSubtitles,
                onDismiss = { editingClip = null },
                onApplyAndReExport = { updated ->
                    editingClip = null
                    ClipPipelineController.reExportClip(context, updated)
                }
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Üretilen Klipler", color = RavnexColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)

        if (state.clips.isEmpty()) {
            SectionCard(title = "Henüz Klip Yok") {
                Text(
                    "Stüdyo sekmesinden galeriden bir video seçip 'Klip Oluştur' butonuna dokunun.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onGoToStudio,
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Stüdyoya Git") }
            }
            return
        }

        // Batch Save & ZIP Bar
        if (readyClips.isNotEmpty()) {
            SectionCard(
                title = "Toplu İşlemler (${readyClips.size} Hazır Klip)",
                subtitle = "Tüm 9:16 MP4 klipleri tek dokunuşla galeriye kaydedin veya MP4+SRT ZIP paketi oluşturun."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !batchBusy,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        onClick = {
                            batchBusy = true
                            scope.launch {
                                val saved = withContext(Dispatchers.IO) {
                                    runCatching { GallerySaver.saveAllToGallery(context, readyClips) }.getOrDefault(0)
                                }
                                batchBusy = false
                                ClipPipelineController.postToast("$saved klip Galeri > Movies/RAVNEX Clip klasörüne kaydedildi ✓")
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) {
                        Text(
                            if (batchBusy) "Kaydediliyor…" else "Hepsini Kaydet",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        enabled = !batchBusy,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        onClick = {
                            batchBusy = true
                            scope.launch {
                                val zip = withContext(Dispatchers.IO) {
                                    runCatching { GallerySaver.createBundleZip(context, readyClips) }.getOrNull()
                                }
                                batchBusy = false
                                if (zip != null) {
                                    GallerySaver.shareFile(context, zip, "application/zip", "Tüm Klipleri (ZIP) Paylaş / Kaydet")
                                } else {
                                    ClipPipelineController.postToast("ZIP paketi oluşturulamadı.")
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                    ) {
                        Text(
                            "ZIP (MP4+SRT)",
                            fontSize = 12.sp,
                            color = RavnexColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Individual Clip Cards
        state.clips.forEach { clip ->
            SectionCard(
                title = "Klip ${clip.index}  ·  ${clip.title}",
                subtitle = "${clip.selectionSource}  ·  Skor: %${clip.score.toInt()}"
            ) {
                Text(
                    "${formatMs(clip.startMs)} → ${formatMs(clip.endMs)} (${"%.1f".format(clip.durationMs / 1000.0)} sn) · Kadraj: ${clip.cropMode.labelTr}",
                    color = RavnexColors.TextPrimary,
                    fontSize = 13.sp
                )
                if (clip.reason.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(clip.reason, color = RavnexColors.TextSecondary, fontSize = 12.sp)
                }

                when (clip.status) {
                    ClipStatus.PENDING -> {
                        Spacer(Modifier.height(8.dp))
                        StatusPill("Sırada bekliyor", RavnexColors.TextSecondary)
                    }
                    ClipStatus.TRACKING, ClipStatus.ENCODING -> {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (clip.status == ClipStatus.TRACKING) "Akıllı kadraj analiz ediliyor…"
                            else "9:16 MP4 kodlanıyor (%${(clip.progress * 100).toInt()})…",
                            color = RavnexColors.Purple,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { clip.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = RavnexColors.Purple
                        )
                    }
                    ClipStatus.FAILED -> {
                        Spacer(Modifier.height(8.dp))
                        StatusPill("Başarısız", RavnexColors.Error)
                        clip.errorMessage?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, color = RavnexColors.Error, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { editingClip = clip }) {
                            Text("Ayarları Düzenle ve Tekrar Dene")
                        }
                    }
                    ClipStatus.READY -> {
                        val info = clip.exportInfo
                        val file = clip.outputFile
                        Spacer(Modifier.height(8.dp))
                        if (info != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StatusPill("${info.width}×${info.height}", RavnexColors.Success)
                                StatusPill("${"%.1f".format(info.fps)} FPS", RavnexColors.Success)
                                StatusPill(formatFileSize(info.fileSizeBytes), RavnexColors.Purple)
                                StatusPill(if (info.hasAudio) "H.264 + AAC" else "H.264", RavnexColors.TextSecondary)
                                if (clip.subtitles.isNotEmpty() && clip.subtitleStyle.enabled) {
                                    StatusPill("${clip.subtitles.size} Altyazı ✓", RavnexColors.Warning)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Kodlayıcı: ${info.encoderUsed} · ~${info.bitrateKbps} kbps",
                                color = RavnexColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }

                        // Inline 9:16 ExoPlayer preview toggle
                        if (file != null && file.exists()) {
                            Spacer(Modifier.height(10.dp))
                            if (activePreviewId == clip.id) {
                                PortraitClipPlayer(file = file)
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(
                                    onClick = { activePreviewId = null },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Önizlemeyi Kapat") }
                            } else {
                                OutlinedButton(
                                    onClick = { activePreviewId = clip.id },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("▶ 9:16 Klibi Önizle", color = RavnexColors.TextPrimary) }
                            }

                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val ok = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    GallerySaver.saveVideoToGallery(context, file, "ravnex_clip_${clip.index}_${System.currentTimeMillis()}.mp4")
                                                }.isSuccess
                                            }
                                            ClipPipelineController.postToast(
                                                if (ok) "Klip ${clip.index} Galeriye kaydedildi ✓" else "Galeriye kaydetme başarısız."
                                            )
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                                ) { Text("Galeriye Kaydet", fontSize = 12.sp) }

                                OutlinedButton(onClick = { editingClip = clip }) {
                                    Text("Kadraj & Altyazı Düzenle", fontSize = 12.sp, color = RavnexColors.TextPrimary)
                                }

                                OutlinedButton(onClick = {
                                    GallerySaver.shareFile(context, file, "video/mp4", "Klip ${clip.index} Paylaş")
                                }) { Text("Paylaş", fontSize = 12.sp, color = RavnexColors.TextPrimary) }

                                OutlinedButton(onClick = {
                                    val launched = GallerySaver.sendClipToEditorApp(context, EditorAppIntegration.CAPCUT, file)
                                    if (!launched) ClipPipelineController.postToast("CapCut yüklü değil; mağaza sayfası açıldı.")
                                }) { Text("CapCut", fontSize = 12.sp, color = RavnexColors.Purple) }

                                OutlinedButton(onClick = {
                                    val launched = GallerySaver.sendClipToEditorApp(context, EditorAppIntegration.ALIGHT_MOTION, file)
                                    if (!launched) ClipPipelineController.postToast("Alight Motion yüklü değil; mağaza sayfası açıldı.")
                                }) { Text("Alight Motion", fontSize = 12.sp, color = RavnexColors.Purple) }

                                if (clip.subtitles.isNotEmpty()) {
                                    OutlinedButton(onClick = {
                                        val srt = GallerySaver.writeClipSrt(context, clip)
                                        GallerySaver.shareFile(context, srt, "application/x-subrip", "SRT Altyazı Kaydet/Paylaş")
                                    }) { Text("SRT", fontSize = 12.sp, color = RavnexColors.Warning) }
                                }

                                OutlinedButton(onClick = {
                                    if (activePreviewId == clip.id) activePreviewId = null
                                    ClipPipelineController.deleteClip(clip.id)
                                }) { Text("Sil", fontSize = 12.sp, color = RavnexColors.Error) }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PortraitClipPlayer(file: File) {
    val context = LocalContext.current
    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth(0.72f)
            .aspectRatio(9f / 16f)
            .clip(RoundedCornerShape(14.dp))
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

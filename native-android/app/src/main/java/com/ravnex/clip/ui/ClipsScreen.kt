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
import androidx.compose.material3.AlertDialog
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
import com.ravnex.clip.integrations.ExternalIntegrations
import com.ravnex.clip.integrations.TransferResult
import com.ravnex.clip.integrations.TransferStatus
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.storage.GallerySaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipsScreen(
    state: PipelineState,
    onGoToStudio: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editingClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var seoClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var shareClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var activePreviewId by remember { mutableStateOf<String?>(null) }
    var batchBusy by remember { mutableStateOf(false) }
    var transferDialog by remember { mutableStateOf<Triple<EditorAppIntegration, File, TransferResult>?>(null) }

    val readyClips = remember(state.clips) {
        state.clips.filter { it.status == ClipStatus.READY && it.outputFile?.exists() == true }
    }
    val olderJobs = remember(state.jobHistory, state.activeJobId) {
        val currentIds = state.clips.map { it.id }.toSet()
        state.jobHistory.filter { job ->
            job.jobId != state.activeJobId && job.clips.any { it.id !in currentIds }
        }
    }

    editingClip?.let { clip ->
        state.source?.let { src ->
            if (clip.sourceFingerprint.isNotBlank() && clip.sourceFingerprint != src.fingerprint) {
                ClipPipelineController.postToast("Bu klip farklı bir kaynak videodan üretilmiş; düzenlemek için önce ilgili kaynak videoyu Stüdyo'dan yükleyin.")
                editingClip = null
            } else {
                val matchingGlobalSubs = if (state.globalSubtitlesFingerprint == src.fingerprint) {
                    state.rawGlobalSubtitles.ifEmpty { state.globalSubtitles }
                } else emptyList()
                ClipEditorDialog(
                    clip = clip,
                    source = src,
                    globalSubtitles = matchingGlobalSubs,
                    onDismiss = { editingClip = null },
                    onSaveSubtitlesOnly = { updated ->
                        editingClip = null
                        ClipPipelineController.saveClipSubtitlesOnly(context, updated)
                    },
                    onApplyAndReExport = { updated ->
                        editingClip = null
                        ClipPipelineController.reExportClip(context, updated)
                    }
                )
            }
        } ?: run {
            ClipPipelineController.postToast("Düzenleme için önce klibin kaynak videosunu Stüdyo'dan yükleyin.")
            editingClip = null
        }
    }

    seoClip?.let { clip ->
        SeoCoverDialog(clip = clip, onDismiss = { seoClip = null })
    }

    shareClip?.let { clip ->
        SocialShareSheet(clip = clip, onDismiss = { shareClip = null })
    }

    // Honest External Editor Transfer Result Dialog (e.g. when Alight Motion build lacks direct video Intent receiver!)
    transferDialog?.let { (editor, file, result) ->
        AlertDialog(
            onDismissRequest = { transferDialog = null },
            containerColor = RavnexColors.Surface,
            title = { Text("${editor.displayName} Aktarım Durumu", color = RavnexColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(result.messageTr, color = RavnexColors.TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                when (result.status) {
                    TransferStatus.SAVED_TO_GALLERY_NO_DIRECT_INTENT -> {
                        Button(
                            onClick = {
                                transferDialog = null
                                result.installedPackage?.let { ExternalIntegrations.openInstalledApp(context, it) }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                        ) { Text("${editor.displayName}'ı Aç") }
                    }
                    TransferStatus.APP_NOT_INSTALLED -> {
                        Button(
                            onClick = {
                                transferDialog = null
                                ExternalIntegrations.openPlayStoreOrWeb(context, editor)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                        ) { Text("Play Store") }
                    }
                    else -> {
                        Button(onClick = { transferDialog = null }) { Text("Tamam") }
                    }
                }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    transferDialog = null
                    GallerySaver.shareFile(context, file, "video/mp4", "${editor.displayName} ile Paylaş")
                }) { Text("Paylaş Menüsü") }
            }
        )
    }

    fun handleEditorTransfer(editor: EditorAppIntegration, clip: ClipCandidate, file: File) {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ExternalIntegrations.transferClipToEditor(context, editor, file, clip.exportInfo?.savedGalleryUri)
            }
            res.galleryUri?.let { uri ->
                ClipPipelineController.markClipSavedGalleryUri(context, clip.id, uri.toString())
            }
            if (res.status == TransferStatus.TRANSFERRED_DIRECT) {
                ClipPipelineController.postToast(res.messageTr)
            } else {
                transferDialog = Triple(editor, file, res)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_title), color = RavnexColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)

        if (state.clips.isEmpty() && state.jobHistory.isEmpty()) {
            SectionCard(title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_empty_title)) {
                Text(
                    "Stüdyo sekmesinden galeriden bir video seçip 'Otomatik Pro Üretimi Başlat' butonuna dokunun.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onGoToStudio,
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_go_studio)) }
            }
            return
        }

        // Batch Save & Complete ZIP Package Bar
        if (readyClips.isNotEmpty()) {
            SectionCard(
                title = "Toplu İşlemler (${readyClips.size} Hazır Klip)",
                subtitle = "Tüm MP4 klipleri tek dokunuşla galeriye kaydedin veya MP4 + SRT + VTT + Kapak + SEO ZIP paketi oluşturun."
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
                            if (batchBusy) "Kaydediliyor…" else com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_save_all),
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
                                    GallerySaver.shareFile(context, zip, "application/zip", "Tüm Klipler (MP4+SRT+VTT+Kapak+SEO)")
                                } else {
                                    ClipPipelineController.postToast("ZIP paketi oluşturulamadı.")
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                    ) {
                        Text(
                            com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_zip_bundle),
                            fontSize = 12.sp,
                            color = RavnexColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // V4.6 §6.A: Explicit missing/failed Part warning (NEVER silently renumbers surviving clips!)
        val missingParts = remember(state.clips) {
            val activeSeriesId = state.clips.firstOrNull { !it.seriesId.isNullOrBlank() }?.seriesId
            com.ravnex.clip.ai.ClipOrderingEngine.detectMissingPartNumbers(state.clips, seriesIdFilter = activeSeriesId)
        }
        if (missingParts.isNotEmpty()) {
            SectionCard(
                title = "⚠ Eksik Seri Bölümü Tespit Edildi",
                subtitle = "Eksik/başarısız bölümler: ${missingParts.joinToString(", ") { "Part $it" }}. Mevcut diğer kliplerin Part numaraları bozulmadan korundu."
            ) {}
        }

        // Current Job Clips
        state.clips.forEach { clip ->
            ClipCardItem(
                clip = clip,
                activePreviewId = activePreviewId,
                onTogglePreview = { id -> activePreviewId = if (activePreviewId == id) null else id },
                onEdit = { editingClip = it },
                onSeoCover = { seoClip = it },
                onSocialShare = { shareClip = it },
                onTransferEditor = { editor, c, f -> handleEditorTransfer(editor, c, f) },
                onDelete = { id ->
                    if (activePreviewId == id) activePreviewId = null
                    ClipPipelineController.deleteClip(context, id)
                }
            )
        }

        // Preserved Previous Generation Jobs (NEVER silently deleted on re-generation!)
        if (olderJobs.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "ÖNCEKİ ÜRETİMLER (KORUNAN GEÇMİŞ · ${olderJobs.size} İŞ)",
                color = RavnexColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            val fmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()) }
            olderJobs.forEach { job ->
                Text(
                    "İş: ${job.sourceDisplayName} · ${fmt.format(Date(job.createdAtMs))} · ${job.platform.shortLabel} (${job.clips.size} klip)",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                job.clips.forEach { oldClip ->
                    ClipCardItem(
                        clip = oldClip,
                        activePreviewId = activePreviewId,
                        onTogglePreview = { id -> activePreviewId = if (activePreviewId == id) null else id },
                        onEdit = { editingClip = it },
                        onSeoCover = { seoClip = it },
                        onSocialShare = { shareClip = it },
                        onTransferEditor = { editor, c, f -> handleEditorTransfer(editor, c, f) },
                        onDelete = { id ->
                            if (activePreviewId == id) activePreviewId = null
                            ClipPipelineController.deleteClip(context, id)
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClipCardItem(
    clip: ClipCandidate,
    activePreviewId: String?,
    onTogglePreview: (String) -> Unit,
    onEdit: (ClipCandidate) -> Unit,
    onSeoCover: (ClipCandidate) -> Unit,
    onSocialShare: (ClipCandidate) -> Unit,
    onTransferEditor: (EditorAppIntegration, ClipCandidate, File) -> Unit,
    onDelete: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ratioLabel = clip.exportInfo?.aspectRatioLabel?.takeIf { it.isNotBlank() } ?: clip.aspectRatio.shortLabel

    SectionCard(
        title = "Klip ${clip.index} [$ratioLabel]  ·  ${clip.seo?.primaryTitle ?: clip.title}",
        subtitle = "${clip.selectionSource}  ·  Tahmini Potansiyel: %${clip.score.toInt()} (garanti değildir)" +
            (if (clip.sourceDisplayName.isNotBlank()) "\nKaynak: ${clip.sourceDisplayName}" else "")
    ) {
        Text(
            "${formatMs(clip.startMs)} → ${formatMs(clip.endMs)} (${"%.1f".format(clip.durationMs / 1000.0)} sn) · Format: $ratioLabel · Kadraj: ${clip.resolvedCropMode.labelTr}",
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
                    if (clip.status == ClipStatus.TRACKING) "$ratioLabel akıllı kadraj analiz ediliyor…"
                    else "$ratioLabel MP4 kodlanıyor (%${(clip.progress * 100).toInt()})…",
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { ClipPipelineController.retryFailedClip(context, clip) },
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_retry_now), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { onEdit(clip) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_edit_retry), fontSize = 12.sp)
                    }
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
                        clip.resolvedPartLabel?.let { pLbl ->
                            StatusPill(pLbl, RavnexColors.Purple)
                        }
                        StatusPill(ratioLabel, RavnexColors.Accent)
                        StatusPill("${info.width}×${info.height}", RavnexColors.Success)
                        StatusPill("${"%.1f".format(info.fps)} FPS", RavnexColors.Success)
                        StatusPill(formatFileSize(info.fileSizeBytes), RavnexColors.Purple)
                        val codecShort = if (info.videoCodec.contains("hevc", ignoreCase = true) || info.videoCodec.contains("265")) "H.265" else "H.264"
                        StatusPill(if (info.hasAudio) "$codecShort + AAC" else codecShort, RavnexColors.TextSecondary)
                        if (info.hasAudio) {
                            StatusPill(
                                "A/V: ${info.avSyncDriftMs}ms",
                                if (info.avSyncDriftMs <= 180L) RavnexColors.Success else RavnexColors.Warning
                            )
                        }
                        clip.cropMetrics?.takeIf { it.totalFaceFrames > 0 || it.detectedShotCount > 1 || it.sceneCount > 1 || it.framingQualityScore > 0f || it.sourceBlackBarDetected }?.let { cm ->
                            val shots = maxOf(cm.detectedShotCount, cm.sceneCount)
                            if (cm.totalFaceFrames > 0) {
                                val pct = (cm.faceInFrameRatio * 100f).toInt().coerceIn(0, 100)
                                val inCount = ((cm.faceInFrameRatio * cm.totalFaceFrames) + 0.5f).toInt().coerceIn(0, cm.totalFaceFrames)
                                StatusPill(
                                    "Yüz Kapsama: %$pct ($inCount/${cm.totalFaceFrames} kare)",
                                    if (pct >= 85) RavnexColors.Success else RavnexColors.Warning
                                )
                            }
                            if (cm.framingQualityScore > 0f) {
                                val qPct = (cm.framingQualityScore * 100f).toInt().coerceIn(0, 100)
                                StatusPill(
                                    "Kadraj Kalite: %$qPct",
                                    if (qPct >= 80) RavnexColors.Success else RavnexColors.Warning
                                )
                            }
                            if (shots > 1) {
                                StatusPill("Çekim: $shots", RavnexColors.Accent)
                            }
                            if (cm.avgSharpAreaRatio < 0.96f) {
                                StatusPill("Net Alan: %${(cm.avgSharpAreaRatio * 100f).toInt()}", RavnexColors.TextSecondary)
                            }
                            if (cm.sourceBlackBarDetected) {
                                StatusPill("Siyah Bant Ayıklandı ✓", RavnexColors.Success)
                            }
                            if (cm.faceClipViolationsRepaired > 0) {
                                StatusPill("Kadraj Onarım: ${cm.faceClipViolationsRepaired}", RavnexColors.Purple)
                            }
                        }
                        if (!clip.subtitleStyle.enabled) {
                            StatusPill("Altyazı: Kapalı", RavnexColors.TextSecondary)
                        } else if (clip.subtitles.isNotEmpty()) {
                            val hasRealWords = clip.subtitles.any { it.hasRealWordTimestamps }
                            val modeTag = clip.subtitleStyle.outputMode.labelTr
                            val sizeTag = if (clip.subtitleStyle.sizingMode.id == "fixed") "Sabit" else "Dinamik"
                            val subLabel = if (clip.subtitleStyle.wordHighlightAnimation) {
                                "$modeTag (${clip.subtitles.size}) · $sizeTag (${if (hasRealWords) "Gerçek Kelime" else "Tahmini"})"
                            } else {
                                "$modeTag (${clip.subtitles.size}) · $sizeTag ✓"
                            }
                            StatusPill(subLabel, RavnexColors.Warning)
                            clip.subtitleProvenanceNote?.takeIf { it.isNotBlank() }?.let { provNote ->
                                StatusPill(provNote, RavnexColors.Success)
                            }
                        }
                        if (clip.subtitleStyle.personalWatermark.isEffectivelyActive) {
                            StatusPill("Filigran: ${clip.subtitleStyle.personalWatermark.sanitizedText}", RavnexColors.Accent)
                        }
                        if (clip.coverImageFile?.exists() == true) {
                            StatusPill("Kapak JPG ✓", RavnexColors.Success)
                        }
                        if (!info.healthCheckPassed) {
                            StatusPill(info.qcStatusLabel.ifBlank { "Kare/QC Hatası ✕" }, RavnexColors.Error)
                        } else if (info.qcWarnings.isNotEmpty()) {
                            StatusPill(info.qcStatusLabel.ifBlank { "Kalite Uyarısı ⚠" }, RavnexColors.Warning)
                        } else if (info.qcStatusLabel.isNotBlank()) {
                            StatusPill(info.qcStatusLabel, RavnexColors.Success)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    val renderSecNote = if (info.renderDurationMs > 0L) " · Render: ${"%.1f".format(info.renderDurationMs / 1000.0)} sn" else ""
                    val audioModeNote = if (info.audioModeUsed.isNotBlank()) " · Ses: ${info.audioModeUsed}" else ""
                    val bitrateModeTag = if (info.bitrateModeUsed.isNotBlank()) " (${info.bitrateModeUsed})" else ""
                    val encoderBitrateNote = info.encoderBitrateNote?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                    val fallbackNote = clip.cropMetrics?.takeIf { it.lowConfidenceFallbackFrames > 0 }?.let {
                        " · Güvenli odak: ${it.lowConfidenceFallbackFrames} kare"
                    } ?: ""
                    Text(
                        "Kodlayıcı: ${info.encoderUsed} · ~${info.bitrateKbps} kbps$bitrateModeTag$encoderBitrateNote$renderSecNote$audioModeNote$fallbackNote" +
                            (info.healthNote?.let { " · $it" } ?: ""),
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    clip.cropMetrics?.takeIf { it.directorSummaryTr.isNotBlank() }?.let { cm ->
                        Spacer(Modifier.height(2.dp))
                        val jitterPct = cm.jitterRmsNorm * 100f
                        val asdDetail = when {
                            cm.asdWindowsSucceeded > 0 ->
                                " · ASD: LR-ASD (${cm.asdWindowsSucceeded}/${cm.asdWindowsAttempted} pencere, ${"%.0f".format(cm.asdEffectiveFps)} Hz)"
                            cm.asdWindowsAttempted > 0 ->
                                " · ASD: AV Yedek (${cm.asdWindowsFailed} pencere hatası)"
                            else -> ""
                        }
                        Text(
                            "Yönetmen: ${cm.directorSummaryTr}$asdDetail" +
                                (if (jitterPct > 0.01f) " · Titreme RMS: %${"%.2f".format(jitterPct)}" else ""),
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    clip.cropMetrics?.fallbackWarningTr?.let { fw ->
                        Spacer(Modifier.height(2.dp))
                        Text("⚠ $fw", color = RavnexColors.Warning, fontSize = 11.sp)
                    }
                }

                if (file != null && file.exists()) {
                    Spacer(Modifier.height(10.dp))
                    if (activePreviewId == clip.id) {
                        val previewW = info?.width?.takeIf { it > 0 } ?: clip.outputWidth
                        val previewH = info?.height?.takeIf { it > 0 } ?: clip.outputHeight
                        MultiFormatClipPlayer(file = file, videoWidth = previewW, videoHeight = previewH)
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = { onTogglePreview(clip.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Önizlemeyi Kapat") }
                    } else {
                        OutlinedButton(
                            onClick = { onTogglePreview(clip.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("▶ $ratioLabel Klibi Önizle", color = RavnexColors.TextPrimary) }
                    }

                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val savedUri = withContext(Dispatchers.IO) {
                                        runCatching {
                                            GallerySaver.saveVideoToGallery(
                                                context,
                                                file,
                                                "${GallerySaver.clipBaseFileName(clip)}_${System.currentTimeMillis()}.mp4"
                                            )
                                        }.getOrNull()
                                    }
                                    if (savedUri != null) {
                                        ClipPipelineController.markClipSavedGalleryUri(context, clip.id, savedUri.toString())
                                        ClipPipelineController.postToast("${clip.resolvedPartLabel ?: "Klip ${clip.index}"} ($ratioLabel) Galeriye kaydedildi ✓")
                                    } else {
                                        ClipPipelineController.postToast("Galeriye kaydetme başarısız.")
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                        ) { Text("Galeriye Kaydet", fontSize = 12.sp) }

                        Button(
                            onClick = { onSocialShare(clip) },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                        ) { Text("Yayınla / Paylaş", fontSize = 12.sp) }

                        OutlinedButton(onClick = { onSeoCover(clip) }) {
                            Text("SEO & Kapak", fontSize = 12.sp, color = RavnexColors.Success)
                        }

                        OutlinedButton(onClick = { onEdit(clip) }) {
                            Text("Kadraj & Altyazı", fontSize = 12.sp, color = RavnexColors.TextPrimary)
                        }

                        OutlinedButton(onClick = { onTransferEditor(EditorAppIntegration.CAPCUT, clip, file) }) {
                            Text("CapCut", fontSize = 12.sp, color = RavnexColors.Purple)
                        }

                        OutlinedButton(onClick = { onTransferEditor(EditorAppIntegration.ALIGHT_MOTION, clip, file) }) {
                            Text("Alight Motion", fontSize = 12.sp, color = RavnexColors.Purple)
                        }

                        if (clip.subtitles.isNotEmpty()) {
                            OutlinedButton(onClick = {
                                val srt = GallerySaver.writeClipSrt(context, clip)
                                GallerySaver.shareFile(context, srt, "application/x-subrip", "SRT Altyazı")
                            }) { Text("SRT", fontSize = 12.sp, color = RavnexColors.Warning) }

                            OutlinedButton(onClick = {
                                val vtt = GallerySaver.writeClipVtt(context, clip)
                                GallerySaver.shareFile(context, vtt, "text/vtt", "WebVTT Altyazı")
                            }) { Text("VTT", fontSize = 12.sp, color = RavnexColors.Warning) }
                        }

                        OutlinedButton(onClick = { onDelete(clip.id) }) {
                            Text("Sil", fontSize = 12.sp, color = RavnexColors.Error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MultiFormatClipPlayer(file: File, videoWidth: Int, videoHeight: Int) {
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
    val aspect = if (videoWidth > 0 && videoHeight > 0) {
        (videoWidth.toFloat() / videoHeight.toFloat()).coerceIn(0.45f, 2.5f)
    } else {
        9f / 16f
    }
    val widthFraction = when {
        aspect < 0.70f -> 0.68f
        aspect < 0.95f -> 0.78f
        aspect < 1.15f -> 0.86f
        else -> 1.0f
    }
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(widthFraction)
                .aspectRatio(aspect)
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
}

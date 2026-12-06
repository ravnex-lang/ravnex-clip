package com.ravnex.clip.ui

import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.ravnex.clip.storage.ClipBatchOperations
import com.ravnex.clip.storage.ClipListFilter
import com.ravnex.clip.storage.ClipListSort
import com.ravnex.clip.storage.GallerySaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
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
    onGoToStudio: () -> Unit,
    onAddToPublishQueue: ((List<ClipCandidate>) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editingClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var seoClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var shareClip by remember { mutableStateOf<ClipCandidate?>(null) }
    var activePreviewId by remember { mutableStateOf<String?>(null) }
    var transferDialog by remember { mutableStateOf<Triple<EditorAppIntegration, File, TransferResult>?>(null) }

    // V4.9+ Bug B: Unified search, filter, sort, job-group collapse, and multi-selection state (Active + Past Jobs!)
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(ClipListFilter.ALL) }
    var sortMode by remember { mutableStateOf(ClipListSort.NEWEST) }
    var selectedClipIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var collapsedGroupIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var batchBusy by remember { mutableStateOf(false) }
    var batchLabel by remember { mutableStateOf("") }
    var batchDoneCount by remember { mutableIntStateOf(0) }
    var batchTotalCount by remember { mutableIntStateOf(0) }
    var batchJob by remember { mutableStateOf<Job?>(null) }
    var pendingBatchDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val jobGroups = remember(state.activeJobId, state.clips, state.jobHistory, searchQuery, filterMode, sortMode) {
        ClipBatchOperations.buildJobGroups(
            activeJobId = state.activeJobId.orEmpty(),
            activeClips = state.clips,
            jobHistory = state.jobHistory,
            searchQuery = searchQuery,
            filter = filterMode,
            sort = sortMode
        )
    }
    val allVisibleClips = remember(jobGroups) { jobGroups.flatMap { it.clips } }
    val allVisibleIds = remember(allVisibleClips) { allVisibleClips.map { it.id }.toSet() }
    val effectiveSelectedIds = remember(selectedClipIds, allVisibleIds) { selectedClipIds.intersect(allVisibleIds) }
    val selectedClips = remember(allVisibleClips, effectiveSelectedIds) {
        allVisibleClips.filter { it.id in effectiveSelectedIds }
    }
    val totalAllClips = remember(state.clips, state.jobHistory) {
        ClipBatchOperations.totalDistinctClipCount(state.clips, state.jobHistory)
    }

    fun runBatchSaveToGallery(targetClips: List<ClipCandidate>, skipAlreadySaved: Boolean = true) {
        if (batchBusy || targetClips.isEmpty()) return
        val plan = ClipBatchOperations.planGalleryBatchSave(targetClips, skipAlreadySaved = skipAlreadySaved)
        if (plan.toSave.isEmpty()) {
            val msg = when {
                plan.alreadySavedCount > 0 -> "${plan.alreadySavedCount} klip zaten Galeriye kaydedilmiş (tekrar kopya oluşturulmadı)."
                else -> "Galeriye kaydedilebilir hazır MP4 klibi bulunamadı."
            }
            ClipPipelineController.postToast(msg)
            return
        }
        batchBusy = true
        batchLabel = "Galeriye kaydediliyor…"
        batchDoneCount = 0
        batchTotalCount = plan.toSave.size
        batchJob = scope.launch {
            var savedOk = 0
            var failed = 0
            for (clip in plan.toSave) {
                if (!isActive) break
                val f = clip.outputFile
                if (f != null && f.exists()) {
                    val savedUri = withContext(Dispatchers.IO) {
                        runCatching {
                            GallerySaver.saveVideoToGallery(
                                context,
                                f,
                                "${GallerySaver.clipBaseFileName(clip)}_${System.currentTimeMillis()}.mp4"
                            )
                        }.getOrNull()
                    }
                    if (savedUri != null) {
                        ClipPipelineController.markClipSavedGalleryUri(context, clip.id, savedUri.toString())
                        savedOk++
                    } else {
                        failed++
                    }
                } else {
                    failed++
                }
                batchDoneCount++
            }
            val wasCancelled = !isActive
            batchBusy = false
            batchJob = null
            val parts = mutableListOf("$savedOk yeni klip Galeri > Movies/RAVNEX Clip klasörüne kaydedildi ✓")
            if (plan.alreadySavedCount > 0) parts += "${plan.alreadySavedCount} zaten galerideydi"
            if (failed > 0) parts += "$failed başarısız"
            if (wasCancelled) parts += "işlem iptal edildi"
            ClipPipelineController.postToast(parts.joinToString(" · "))
        }
    }

    fun runBatchZip(targetClips: List<ClipCandidate>) {
        if (batchBusy) return
        val ready = targetClips.filter { it.status == ClipStatus.READY && it.outputFile?.exists() == true }
        if (ready.isEmpty()) {
            ClipPipelineController.postToast("ZIP paketi için hazır MP4 klip seçilmedi.")
            return
        }
        batchBusy = true
        batchLabel = "ZIP paketi hazırlanıyor (${ready.size} klip)…"
        batchDoneCount = 0
        batchTotalCount = ready.size
        batchJob = scope.launch {
            val zip = withContext(Dispatchers.IO) {
                runCatching { GallerySaver.createBundleZip(context, ready) }.getOrNull()
            }
            batchBusy = false
            batchJob = null
            if (zip != null) {
                GallerySaver.shareFile(context, zip, "application/zip", "${ready.size} Klip ZIP Paketi (MP4+SRT+VTT+Kapak+SEO)")
            } else {
                ClipPipelineController.postToast("ZIP paketi oluşturulamadı.")
            }
        }
    }

    // Confirmation Dialog for Batch Delete (NEVER deletes gallery copies or source videos!)
    if (pendingBatchDeleteIds.isNotEmpty()) {
        val count = pendingBatchDeleteIds.size
        AlertDialog(
            onDismissRequest = { pendingBatchDeleteIds = emptySet() },
            containerColor = RavnexColors.Surface,
            title = { Text("Seçili $count Klibi Sil?", color = RavnexColors.Error, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Uygulama içindeki seçili $count klip ve bunların uygulama içi MP4/kapak dosyaları silinecek.\n\n" +
                        "• Galeri > Movies/RAVNEX Clip içine daha önce kaydettiğiniz kopyalar SİLİNMEZ.\n" +
                        "• Kaynak videonuz, diğer işler, ayarlar ve API anahtarlarınız KORUNUR.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val toDelete = pendingBatchDeleteIds
                        pendingBatchDeleteIds = emptySet()
                        if (activePreviewId in toDelete) activePreviewId = null
                        selectedClipIds = selectedClipIds - toDelete
                        ClipPipelineController.deleteClipsBatch(context, toDelete) { removed ->
                            ClipPipelineController.postToast("$removed klip uygulama arşivinden silindi (galeri kopyaları korundu).")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Error)
                ) { Text("$count Klibi Sil", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingBatchDeleteIds = emptySet() }) {
                    Text("Vazgeç", color = RavnexColors.TextPrimary)
                }
            }
        )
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

    val missingParts = remember(state.clips) {
        val activeSeriesId = state.clips.firstOrNull { !it.seriesId.isNullOrBlank() }?.seriesId
        com.ravnex.clip.ai.ClipOrderingEngine.detectMissingPartNumbers(state.clips, seriesIdFilter = activeSeriesId)
    }
    val fmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "clips_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_title)} ($totalAllClips)",
                    color = RavnexColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                if (effectiveSelectedIds.isNotEmpty()) {
                    StatusPill("${effectiveSelectedIds.size} seçili", RavnexColors.Accent)
                }
            }
        }

        if (totalAllClips == 0) {
            item(key = "clips_empty") {
                SectionCard(title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_empty_title)) {
                    Text(
                        "Stüdyo sekmesinden galeriden bir video seçip 'Otomatik Pro Üret' butonuna dokunun.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onGoToStudio,
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) { Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.clips_go_studio)) }
                }
            }
        } else {
            // V4.9+ Bug B: Unified Search, Filter, Sort & Selection Batch Toolbar (Active + ALL Past Jobs!)
            item(key = "clips_toolbar") {
                SectionCard(
                    title = if (effectiveSelectedIds.isNotEmpty()) {
                        "Toplu İşlemler (${effectiveSelectedIds.size} Seçili Klip)"
                    } else {
                        "Toplu İşlemler & Arşiv Yönetimi (${allVisibleClips.size} Görünür / $totalAllClips Toplam)"
                    },
                    subtitle = "Hem aktif hem geçmiş işlerde çoklu seçimle Galeriye Kaydet, ZIP Oluştur, Yayın Kuyruğuna Ekle veya Toplu Sil."
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Klip veya kaynak video ara…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    ChoiceChipRow(
                        items = ClipListFilter.entries,
                        selected = filterMode,
                        label = { it.labelTr },
                        onSelect = { filterMode = it }
                    )
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = ClipListSort.entries,
                        selected = sortMode,
                        label = { "Sıra: ${it.labelTr}" },
                        onSelect = { sortMode = it }
                    )
                    Spacer(Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { selectedClipIds = allVisibleIds },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Tümünü Seç (${allVisibleIds.size})", fontSize = 11.sp, color = RavnexColors.Accent)
                        }
                        OutlinedButton(
                            enabled = effectiveSelectedIds.isNotEmpty(),
                            onClick = { selectedClipIds = emptySet() },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Seçimi Temizle", fontSize = 11.sp, color = RavnexColors.TextSecondary)
                        }
                    }

                    if (batchBusy) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "$batchLabel ($batchDoneCount/$batchTotalCount)",
                            color = RavnexColors.Purple,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { if (batchTotalCount > 0) batchDoneCount.toFloat() / batchTotalCount.toFloat() else 0f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = RavnexColors.Accent
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                batchJob?.cancel()
                                batchJob = null
                                batchBusy = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Toplu İşlemi İptal Et", color = RavnexColors.Error, fontSize = 11.sp) }
                    }

                    Spacer(Modifier.height(8.dp))
                    val actionTargets = if (selectedClips.isNotEmpty()) selectedClips else allVisibleClips
                    val targetTag = if (selectedClips.isNotEmpty()) "${selectedClips.size} Seçili" else "Tümü (${actionTargets.size})"

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            enabled = !batchBusy && actionTargets.any { it.status == ClipStatus.READY && it.outputFile?.exists() == true },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            onClick = { runBatchSaveToGallery(actionTargets, skipAlreadySaved = true) },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                        ) {
                            Text("Galeriye Kaydet ($targetTag)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            enabled = !batchBusy && actionTargets.any { it.status == ClipStatus.READY && it.outputFile?.exists() == true },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            onClick = { runBatchZip(actionTargets) }
                        ) {
                            Text("ZIP Paketi ($targetTag)", fontSize = 11.sp, color = RavnexColors.TextPrimary)
                        }

                        if (onAddToPublishQueue != null) {
                            OutlinedButton(
                                enabled = !batchBusy && actionTargets.any { it.status == ClipStatus.READY && it.outputFile?.exists() == true },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                onClick = {
                                    val readyTargets = actionTargets.filter { it.status == ClipStatus.READY && it.outputFile?.exists() == true }
                                    onAddToPublishQueue(readyTargets)
                                }
                            ) {
                                Text("Yayın Kuyruğu ($targetTag)", fontSize = 11.sp, color = RavnexColors.Purple)
                            }
                        }

                        OutlinedButton(
                            enabled = !batchBusy && effectiveSelectedIds.isNotEmpty(),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            onClick = { pendingBatchDeleteIds = effectiveSelectedIds }
                        ) {
                            Text(
                                "Seçilenleri Sil (${effectiveSelectedIds.size})",
                                fontSize = 11.sp,
                                color = if (effectiveSelectedIds.isNotEmpty()) RavnexColors.Error else RavnexColors.TextSecondary
                            )
                        }
                    }
                }
            }

            if (missingParts.isNotEmpty()) {
                item(key = "missing_parts_banner") {
                    SectionCard(
                        title = "⚠ Eksik Seri Bölümü Tespit Edildi",
                        subtitle = "Eksik/başarısız bölümler: ${missingParts.joinToString(", ") { "Part $it" }}. Mevcut diğer kliplerin Part numaraları bozulmadan korundu."
                    ) {}
                }
            }

            if (jobGroups.isEmpty()) {
                item(key = "clips_no_filter_match") {
                    SectionCard(title = "Filtreyle Eşleşen Klip Yok") {
                        Text("Arama veya filtre ölçütünü temizleyerek tüm $totalAllClips klibi görebilirsiniz.", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }

            jobGroups.forEach { group ->
                val groupIds = group.clips.map { it.id }.toSet()
                val allGroupSelected = groupIds.isNotEmpty() && groupIds.all { it in effectiveSelectedIds }
                val isCollapsed = group.groupId in collapsedGroupIds
                val dateNote = if (group.isActiveJob) "Aktif İş" else fmt.format(Date(group.createdAtMs))

                item(key = "group_hdr_${group.groupId}") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(RavnexColors.SurfaceElevated)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        collapsedGroupIds = if (isCollapsed) collapsedGroupIds - group.groupId else collapsedGroupIds + group.groupId
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(if (isCollapsed) "▶" else "▼", color = RavnexColors.Accent, fontSize = 12.sp)
                                Column {
                                    Text(
                                        group.title,
                                        color = if (group.isActiveJob) RavnexColors.Accent else RavnexColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "$dateNote · ${group.subtitle} (${group.readyClips.size} hazır)",
                                        color = RavnexColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    selectedClipIds = if (allGroupSelected) selectedClipIds - groupIds else selectedClipIds + groupIds
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text(
                                    if (allGroupSelected) "Grubu Bırak" else "Grubu Seç",
                                    fontSize = 10.sp,
                                    color = RavnexColors.Accent
                                )
                            }
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                enabled = !batchBusy && group.readyClips.isNotEmpty(),
                                onClick = { runBatchSaveToGallery(group.clips, skipAlreadySaved = true) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) { Text("Bu İşi Kaydet (${group.readyClips.size})", fontSize = 10.sp, color = RavnexColors.Success) }

                            OutlinedButton(
                                enabled = !batchBusy && group.readyClips.isNotEmpty(),
                                onClick = { runBatchZip(group.clips) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) { Text("İş ZIP", fontSize = 10.sp, color = RavnexColors.TextPrimary) }

                            OutlinedButton(
                                enabled = !batchBusy,
                                onClick = { pendingBatchDeleteIds = groupIds },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) { Text("İşi Sil (${groupIds.size})", fontSize = 10.sp, color = RavnexColors.Error) }
                        }
                    }
                }

                if (!isCollapsed) {
                    items(
                        items = group.clips,
                        key = { clip -> "${group.groupId}_${clip.id}" }
                    ) { clip ->
                        ClipCardItem(
                            clip = clip,
                            isSelected = clip.id in effectiveSelectedIds,
                            onToggleSelect = { id ->
                                selectedClipIds = if (id in selectedClipIds) selectedClipIds - id else selectedClipIds + id
                            },
                            activePreviewId = activePreviewId,
                            onTogglePreview = { id -> activePreviewId = if (activePreviewId == id) null else id },
                            onEdit = { editingClip = it },
                            onSeoCover = { seoClip = it },
                            onSocialShare = { shareClip = it },
                            onTransferEditor = { editor, c, f -> handleEditorTransfer(editor, c, f) },
                            onDelete = { id -> pendingBatchDeleteIds = setOf(id) }
                        )
                    }
                }
            }

            item(key = "clips_bottom_spacer") {
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClipCardItem(
    clip: ClipCandidate,
    isSelected: Boolean,
    onToggleSelect: (String) -> Unit,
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
        title = "${if (isSelected) "☑" else "☐"} Klip ${clip.index} [$ratioLabel]  ·  ${clip.seo?.primaryTitle ?: clip.title}",
        subtitle = "${clip.selectionSource}  ·  Tahmini Potansiyel: %${clip.score.toInt()} (garanti değildir)" +
            (if (clip.sourceDisplayName.isNotBlank()) "\nKaynak: ${clip.sourceDisplayName}" else "")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${formatMs(clip.startMs)} → ${formatMs(clip.endMs)} (${"%.1f".format(clip.durationMs / 1000.0)} sn) · Format: $ratioLabel · Kadraj: ${clip.resolvedCropMode.labelTr}",
                color = RavnexColors.TextPrimary,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { onToggleSelect(clip.id) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Text(
                    if (isSelected) "Seçili ✓" else "Seç",
                    fontSize = 10.sp,
                    color = if (isSelected) RavnexColors.Accent else RavnexColors.TextSecondary
                )
            }
        }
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
                        if (!info.savedGalleryUri.isNullOrBlank()) {
                            StatusPill("Galeride ✓", RavnexColors.Success)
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
                        // V4.9+ Bug E: Honest separate metrics — NEVER show 100% face coverage when 0 faces detected!
                        clip.cropMetrics?.let { cm ->
                            val sourceShots = maxOf(cm.sourceShotCount, cm.detectedShotCount, cm.sceneCount)
                            if (cm.totalFaceFrames > 0 && cm.faceCoverageAvailable) {
                                val pct = (cm.faceInFrameRatio * 100f).toInt().coerceIn(0, 100)
                                val inCount = ((cm.faceInFrameRatio * cm.totalFaceFrames) + 0.5f).toInt().coerceIn(0, cm.totalFaceFrames)
                                StatusPill(
                                    "Yüz Kapsama: %$pct ($inCount/${cm.totalFaceFrames} kare)",
                                    if (pct >= 85) RavnexColors.Success else RavnexColors.Warning
                                )
                            } else {
                                StatusPill("Yüz Kapsama: N/A (0 yüz)", RavnexColors.TextSecondary)
                            }
                            if (cm.framingQualityScore > 0f) {
                                val qPct = (cm.framingQualityScore * 100f).toInt().coerceIn(0, 100)
                                StatusPill(
                                    "Kadraj Skoru: %$qPct",
                                    if (qPct >= 80) RavnexColors.Success else RavnexColors.Warning
                                )
                            }
                            if (sourceShots > 1) {
                                StatusPill("Kaynak Çekim: $sourceShots", RavnexColors.Accent)
                            }
                            if (cm.modeSwitchCount > 0) {
                                StatusPill(
                                    "Düzen Geçişi: ${cm.modeSwitchCount}",
                                    if (cm.modeSwitchCount <= 4) RavnexColors.Purple else RavnexColors.Warning
                                )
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
                        if (clip.outputRevision > 1) {
                            StatusPill("Rev #${clip.outputRevision}", RavnexColors.Purple)
                        }
                        clip.effectiveSubtitlePositionSummary?.takeIf { it.isNotBlank() && clip.subtitleStyle.enabled }?.let { posSummary ->
                            StatusPill("Konum: $posSummary", RavnexColors.Accent)
                        }
                        if (clip.subtitleStyle.personalWatermark.isEffectivelyActive) {
                            val wmTag = clip.subtitleStyle.personalWatermark.sanitizedText.ifBlank { "Logo" }
                            StatusPill("Filigran: $wmTag", RavnexColors.Accent)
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
                    clip.framingTelemetrySummary?.takeIf { it.isNotBlank() }?.let { ft ->
                        Spacer(Modifier.height(2.dp))
                        Text(ft, color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    clip.cropMetrics?.takeIf { it.directorSummaryTr.isNotBlank() || it.framingQualityBreakdownTr.isNotBlank() }?.let { cm ->
                        Spacer(Modifier.height(2.dp))
                        val jitterPct = cm.jitterRmsNorm * 100f
                        val asdDetail = when {
                            cm.asdWindowsSucceeded > 0 ->
                                " · ASD: LR-ASD (${cm.asdWindowsSucceeded}/${cm.asdWindowsAttempted} pencere, ${"%.0f".format(cm.asdEffectiveFps)} Hz)"
                            cm.asdWindowsAttempted > 0 ->
                                " · ASD: AV Yedek (${cm.asdWindowsFailed} pencere hatası)"
                            else -> ""
                        }
                        val breakdown = cm.framingQualityBreakdownTr.takeIf { it.isNotBlank() }?.let { " · [$it]" } ?: ""
                        Text(
                            "Yönetmen: ${cm.directorSummaryTr}$asdDetail$breakdown" +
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
                        MultiFormatClipPlayer(
                            file = file,
                            videoWidth = previewW,
                            videoHeight = previewH,
                            revisionKey = clip.outputRevision
                        )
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
                                                "${GallerySaver.clipBaseFileName(clip)}_r${clip.outputRevision}_${System.currentTimeMillis()}.mp4"
                                            )
                                        }.getOrNull()
                                    }
                                    if (savedUri != null) {
                                        ClipPipelineController.markClipSavedGalleryUri(context, clip.id, savedUri.toString())
                                        ClipPipelineController.postToast("${clip.resolvedPartLabel ?: "Klip ${clip.index}"} ($ratioLabel · Rev #${clip.outputRevision}) Galeriye kaydedildi ✓")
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
private fun MultiFormatClipPlayer(
    file: File,
    videoWidth: Int,
    videoHeight: Int,
    revisionKey: Int = 1
) {
    val context = LocalContext.current
    val fileMtime = remember(file.absolutePath, revisionKey) { file.lastModified() }
    val player = remember(file.absolutePath, fileMtime, revisionKey) {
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

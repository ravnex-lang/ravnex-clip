package com.ravnex.clip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.integrations.AdobeFireflyContractAdapter
import com.ravnex.clip.integrations.CanvaConnectContractAdapter
import com.ravnex.clip.integrations.EditorIntegrationRegistry
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.social.AnalyticsFeedbackEngine
import com.ravnex.clip.social.PostPerformanceRecord
import com.ravnex.clip.social.PublicationQueueEngine
import com.ravnex.clip.social.PublicationQueueStore
import com.ravnex.clip.social.PublishItemState
import com.ravnex.clip.social.ScheduledPublishJobService
import com.ravnex.clip.social.SocialCapabilityMatrix
import com.ravnex.clip.social.SocialShareHub
import com.ravnex.clip.social.YouTubeAnalyticsAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * V4.9+ RAVNEX Social Publication Queue, Capability Matrix, Authorized Analytics & L1/L2/L3 Hub (§12, §13, §14).
 *  - Auto-publish is STRICTLY OFF by default; every queued item requires explicit user approval.
 *  - Editing title/privacy/schedule IMMEDIATELY invalidates prior approval and reverts item to REVIEW!
 *  - Prevents duplicate uploads via idempotency keys + single active lease + UNCERTAIN network-drop guard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocialPublishQueueDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyStore = remember(context) { ApiKeyStore(context) }

    var tick by remember { mutableIntStateOf(0) }
    var items by remember(tick) { mutableStateOf(PublicationQueueStore.loadAll(context)) }
    var analyticsRecords by remember(tick) { mutableStateOf(AnalyticsFeedbackEngine.loadAll(context)) }
    val feedbackReport = remember(analyticsRecords) { AnalyticsFeedbackEngine.evaluate(analyticsRecords) }
    var busyItemId by remember { mutableStateOf<String?>(null) }

    val ytToken = remember(tick) { keyStore.getYouTubeAccessToken() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(RavnexColors.Background)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("RAVNEX Sosyal · Yayın Kuyruğu & Analitik", color = RavnexColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("Otomatik yayın varsayılan KAPALI · Onay kilitli & çift paylaşım korumalı", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // 1. Platform Capability Matrix
            SectionCard(
                title = "Platform Resmi API Yetenek Matrisi (2026 Dürüst Durum)",
                subtitle = "Desteklenmeyen hiçbir platformda sahte otomatik yayın/zamanlama iddia edilmez."
            ) {
                SocialCapabilityMatrix.rows.forEach { row ->
                    Text(
                        "${row.displayName}: Yetki=${row.auth.labelTr} · Yükleme=${row.upload.labelTr} · Zamanlama=${row.schedule.labelTr}",
                        color = RavnexColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(row.officialLimitationTr, color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    Spacer(Modifier.height(6.dp))
                }
            }

            // 2. Publication Queue Items
            SectionCard(
                title = "Yayın Kuyruğu (${items.size} öğe)",
                subtitle = "Başlık, gizlilik veya zamanlama değişirse onay otomatik düşer ve yeniden onay gerekir."
            ) {
                if (items.isEmpty()) {
                    Text(
                        "Kuyrukta bekleyen klip yok. Klipler sekmesinde klipleri seçip 'Yayın Kuyruğu'na ekleyebilirsiniz.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 12.sp
                    )
                } else {
                    items.forEach { item ->
                        var editTitle by remember(item.id, item.updatedAtMs) { mutableStateOf(item.title) }
                        var editScheduleIso by remember(item.id, item.updatedAtMs) { mutableStateOf(item.scheduledAtIsoUtc.orEmpty()) }
                        val stateColor = when (item.state) {
                            PublishItemState.PUBLISHED -> RavnexColors.Success
                            PublishItemState.APPROVED, PublishItemState.SCHEDULED -> RavnexColors.Accent
                            PublishItemState.FAILED, PublishItemState.UNCERTAIN -> RavnexColors.Error
                            else -> RavnexColors.Warning
                        }
                        SectionCard(
                            title = "${item.platform.shortLabel} · ${item.sourceDisplayName.ifBlank { item.clipId }}",
                            subtitle = "Durum: ${item.state.labelTr} · Gizlilik: ${item.privacyStatus} · Onay: ${if (item.isApprovalValid) "Geçerli ✓" else "Gerekli"}"
                        ) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusPill(item.state.labelTr, stateColor)
                                StatusPill("Gizlilik: ${item.privacyStatus}", RavnexColors.Purple)
                                if (item.isApprovalValid) StatusPill("İçerik Kilidi ✓", RavnexColors.Success)
                            }
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = editTitle,
                                onValueChange = { editTitle = it.take(item.platform.maxTitleChars) },
                                label = { Text("Yayın Başlığı (Değişirse onay sıfırlanır)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = editScheduleIso,
                                onValueChange = { editScheduleIso = it.take(30) },
                                label = { Text("Opsiyonel YouTube Zamanlama UTC (örn: 2026-12-10T18:00:00Z)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            item.lastErrorTr?.let { err ->
                                Spacer(Modifier.height(4.dp))
                                Text("Not/Hata: $err", color = RavnexColors.Warning, fontSize = 11.sp)
                            }
                            item.remoteWatchUrl?.let { url ->
                                Spacer(Modifier.height(4.dp))
                                Text("Yayın Bağlantısı: $url", color = RavnexColors.Success, fontSize = 11.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val updated = PublicationQueueEngine.editAndInvalidateApprovalIfChanged(item, {
                                            it.copy(
                                                title = editTitle.trim().ifBlank { it.title },
                                                scheduledAtIsoUtc = editScheduleIso.trim().takeIf { s -> s.isNotBlank() }
                                            )
                                        })
                                        items = PublicationQueueStore.upsert(context, updated)
                                        ClipPipelineController.postToast("Öğe güncellendi (değişiklik olduysa onay yeniden gereklidir).")
                                    }
                                ) { Text("Kaydet", fontSize = 11.sp) }

                                if (!item.state.isTerminal) {
                                    Button(
                                        onClick = {
                                            val edited = PublicationQueueEngine.editAndInvalidateApprovalIfChanged(item, {
                                                it.copy(
                                                    title = editTitle.trim().ifBlank { it.title },
                                                    scheduledAtIsoUtc = editScheduleIso.trim().takeIf { s -> s.isNotBlank() }
                                                )
                                            })
                                            val approved = PublicationQueueEngine.approve(edited)
                                            items = PublicationQueueStore.upsert(context, approved)
                                            if (approved.state == PublishItemState.SCHEDULED) {
                                                ScheduledPublishJobService.scheduleNextRun(context)
                                            }
                                            ClipPipelineController.postToast("Yayın öğesi onaylandı ✓")
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                                    ) { Text("Onayla ✓", fontSize = 11.sp) }
                                }

                                val isYt = item.platform == TargetPlatform.YOUTUBE_SHORTS || item.platform == TargetPlatform.YOUTUBE_LANDSCAPE
                                if (isYt && item.isApprovalValid && !item.state.isTerminal) {
                                    Button(
                                        enabled = busyItemId == null && !ytToken.isNullOrBlank(),
                                        onClick = {
                                            val pre = PublicationQueueEngine.checkPreflight(
                                                item = item,
                                                allQueueItems = items,
                                                activeAccountId = item.accountId
                                            )
                                            if (!pre.allowed) {
                                                ClipPipelineController.postToast("Engellendi: ${pre.detailTr.ifBlank { pre.reason.labelTr }}")
                                                return@Button
                                            }
                                            busyItemId = item.id
                                            val leased = PublicationQueueEngine.acquireUploadLease(item, "manual_ui")
                                            items = PublicationQueueStore.upsert(context, leased)
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    SocialShareHub.uploadToYouTubeShorts(
                                                        accessToken = ytToken.orEmpty(),
                                                        videoFile = File(leased.videoFilePath),
                                                        title = leased.title,
                                                        description = leased.description,
                                                        tags = leased.tags,
                                                        privacyStatus = leased.privacyStatus,
                                                        publishAtIsoUtc = leased.scheduledAtIsoUtc,
                                                        coverImageFile = leased.coverImagePath.takeIf { it.isNotBlank() }?.let { File(it) }
                                                    )
                                                }
                                                val finalItem = when {
                                                    res.ok && !res.videoId.isNullOrBlank() ->
                                                        PublicationQueueEngine.markPublished(leased, res.videoId, res.watchUrl)
                                                    res.networkDroppedMidUpload ->
                                                        PublicationQueueEngine.markUncertainAfterNetworkDrop(leased, res.uploadSessionUrl, res.messageTr)
                                                    else ->
                                                        PublicationQueueEngine.markFailedBeforeUpload(leased, res.messageTr)
                                                }
                                                items = PublicationQueueStore.upsert(context, finalItem)
                                                busyItemId = null
                                                ClipPipelineController.postToast(res.messageTr)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                                    ) { Text(if (busyItemId == item.id) "Yükleniyor…" else "YouTube API Yayınla", fontSize = 11.sp) }
                                }

                                if (item.state == PublishItemState.PUBLISHED && !item.remotePostId.isNullOrBlank() && !ytToken.isNullOrBlank()) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                val fetch = withContext(Dispatchers.IO) {
                                                    YouTubeAnalyticsAdapter().fetchVideoStatistics(item.remotePostId, ytToken)
                                                }
                                                fetch.snapshot?.let { snap ->
                                                    val next = analyticsRecords.filterNot { it.remotePostId == item.remotePostId } + PostPerformanceRecord(
                                                        recordId = "rec_${item.remotePostId}",
                                                        clipId = item.clipId,
                                                        remotePostId = item.remotePostId,
                                                        platformId = item.platform.id,
                                                        durationSec = 30,
                                                        snapshots = listOf(snap)
                                                    )
                                                    AnalyticsFeedbackEngine.saveAll(context, next)
                                                    analyticsRecords = next
                                                }
                                                ClipPipelineController.postToast(fetch.messageTr)
                                            }
                                        }
                                    ) { Text("Metrikleri Çek", fontSize = 11.sp) }
                                }

                                OutlinedButton(
                                    onClick = {
                                        items = PublicationQueueStore.remove(context, item.id)
                                    }
                                ) { Text("Kaldır", fontSize = 11.sp, color = RavnexColors.Error) }
                            }
                        }
                    }
                }
            }

            // 3. Honest Analytics & Feedback Loop
            SectionCard(
                title = "Yayın Sonrası Analitik & Öğrenme Geri Bildirimi",
                subtitle = "Yalnızca yetkili resmi API metrikleri kullanılır; eksik metrikler N/A gösterilir, asla 0 uydurulmaz."
            ) {
                Text(feedbackReport.summaryTr, color = if (feedbackReport.hasEnoughData) RavnexColors.Success else RavnexColors.Warning, fontSize = 12.sp)
                feedbackReport.manualPreferenceHints.forEach { hint ->
                    Spacer(Modifier.height(4.dp))
                    Text("• $hint", color = RavnexColors.TextPrimary, fontSize = 11.sp)
                }
                if (analyticsRecords.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    analyticsRecords.take(5).forEach { rec ->
                        val s = rec.snapshots.lastOrNull()
                        if (s != null) {
                            Text(
                                "ID ${rec.remotePostId}: İzlenme=${s.formatNullableLong(s.views)} · Beğeni=${s.formatNullableLong(s.likes)} · Yorum=${s.formatNullableLong(s.comments)} · Tamamlama=${s.formatNullableFloat(s.completionRate, "%")}",
                                color = RavnexColors.TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }

            // 4. L3 Official Cloud Design Contract Honesty
            SectionCard(
                title = "L3 Harici Tasarım API Sözleşmeleri (Canva / Adobe)",
                subtitle = "Gömülü anahtar veya sahte otomasyon yoktur; durum dürüstçe raporlanır."
            ) {
                val canvaProbe = remember { CanvaConnectContractAdapter.probeContract(null, null, hasBackendBroker = false) }
                val adobeProbe = remember { AdobeFireflyContractAdapter.probeContract(null, null) }
                Text("Canva Connect: ${canvaProbe.status.labelTr} — ${canvaProbe.messageTr}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                Text("Adobe Firefly: ${adobeProbe.status.labelTr} — ${adobeProbe.messageTr}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}

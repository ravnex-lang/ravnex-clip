package com.ravnex.clip.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravnex.clip.R
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.i18n.appStr
import com.ravnex.clip.integrations.AdobeFireflyContractAdapter
import com.ravnex.clip.integrations.CanvaConnectContractAdapter
import com.ravnex.clip.integrations.EditorIntegrationRegistry
import com.ravnex.clip.integrations.RavnexProjectManifestExporter
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.social.AnalyticsFeedbackEngine
import com.ravnex.clip.social.PublishItemState
import com.ravnex.clip.social.PublicationQueueEngine
import com.ravnex.clip.social.PublicationQueueStore
import com.ravnex.clip.social.SocialAuthMode
import com.ravnex.clip.social.SocialCapabilityMatrix
import com.ravnex.clip.social.SocialOAuthManager
import com.ravnex.clip.social.SocialShareHub
import com.ravnex.clip.storage.GallerySaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V4.9.2 Dedicated 5-Tab Publishing, Social OAuth PKCE & External Editor Hub (A09, A10, A11):
 *  - Real Google / YouTube OAuth 2.0 PKCE with user-configured Client ID, channel lookup (`channels.list?mine=true`),
 *    refresh, revoke, and explicit auth-mode separation (NOT_CONFIGURED / OAUTH_CONNECTED / TOKEN_PASTED).
 *  - Publication Calendar & Approval-Gated Queue (zero unconfirmed auto-publish!).
 *  - Honest 2026 Platform Capability Matrix & Analytics Feedback summary.
 *  - External Editors L1 (MediaStore/Share), L2 (open `ravnex_project_manifest.json` export + round-trip check),
 *    and L3 (honest Canva/Adobe contract disclosures).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PublishHubScreen(
    state: PipelineState,
    oauthRefreshTick: Int,
    onNavigateToClips: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyStore = remember(context) { ApiKeyStore(context) }

    var refreshTick by remember { mutableIntStateOf(0) }
    var showPublishQueueDialog by remember { mutableStateOf(false) }

    val authMode = remember(oauthRefreshTick, refreshTick) { keyStore.getYouTubeAuthMode() }
    val savedChannel = remember(oauthRefreshTick, refreshTick) { keyStore.getYouTubeChannelSummary() }
    var ytClientIdInput by remember(oauthRefreshTick) { mutableStateOf(keyStore.getYouTubeOAuthClientId().orEmpty()) }
    var ytManualTokenInput by remember(oauthRefreshTick) { mutableStateOf("") }
    var showManualTokenFallback by remember { mutableStateOf(false) }
    var includeAnalyticsScope by remember { mutableStateOf(false) }
    var oauthStatusNote by remember { mutableStateOf<String?>(null) }
    var oauthBusy by remember { mutableStateOf(false) }

    val queueItems = remember(refreshTick, showPublishQueueDialog) { PublicationQueueStore.loadAll(context) }
    val analyticsEntries = remember(refreshTick, showPublishQueueDialog) {
        AnalyticsFeedbackEngine.loadAll(context)
    }
    val analyticsSummary = remember(analyticsEntries) {
        AnalyticsFeedbackEngine.evaluate(analyticsEntries)
    }
    var manifestStatus by remember { mutableStateOf<String?>(null) }

    if (showPublishQueueDialog) {
        SocialPublishQueueDialog(
            onDismiss = {
                showPublishQueueDialog = false
                refreshTick++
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
        Text(appStr(R.string.publish_tab_title), color = RavnexColors.TextPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(appStr(R.string.publish_tab_subtitle), color = RavnexColors.TextSecondary, fontSize = 12.sp)

        // 1. Real YouTube OAuth 2.0 PKCE & Explicit Auth Mode Card (A09)
        SectionCard(
            title = appStr(R.string.publish_oauth_section),
            subtitle = "Gömülü OAuth sırrı yoktur. Kendi Google Cloud OAuth Client ID'nizle PKCE girişi yapabilir veya geçici belirteç kullanabilirsiniz."
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    text = authMode.labelTr,
                    color = when (authMode) {
                        SocialAuthMode.OAUTH_CONNECTED -> RavnexColors.Success
                        SocialAuthMode.TOKEN_PASTED -> RavnexColors.Warning
                        SocialAuthMode.NOT_CONFIGURED -> RavnexColors.TextSecondary
                    }
                )
                if (!savedChannel.isNullOrBlank()) {
                    StatusPill(savedChannel.take(44), RavnexColors.Cyan)
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = ytClientIdInput,
                onValueChange = { ytClientIdInput = it.trim() },
                label = { Text("Google Cloud OAuth Client ID (Android / Installed)", fontSize = 11.sp) },
                placeholder = { Text("xxxxx.apps.googleusercontent.com", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Analytics okuma iznini de iste (opsiyonel)", color = RavnexColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Switch(checked = includeAnalyticsScope, onCheckedChange = { includeAnalyticsScope = it })
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !oauthBusy && ytClientIdInput.isNotBlank(),
                    onClick = {
                        keyStore.setYouTubeOAuthClientId(ytClientIdInput)
                        val (_, msg) = SocialOAuthManager.launchYouTubeOAuthFlow(context, keyStore, includeAnalyticsScope)
                        oauthStatusNote = msg
                        ClipPipelineController.postToast(msg)
                    },
                    modifier = Modifier.weight(1.3f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) {
                    Text("OAuth PKCE Bağlan", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    enabled = !oauthBusy && keyStore.getYouTubeAccessToken() != null,
                    onClick = {
                        oauthBusy = true
                        scope.launch {
                            val token = keyStore.getYouTubeAccessToken().orEmpty()
                            val ch = withContext(Dispatchers.IO) { SocialOAuthManager.fetchMyYouTubeChannel(token) }
                            if (ch.ok) {
                                keyStore.setYouTubeChannelSummary("${ch.title} (${ch.videoCount} video)")
                            }
                            oauthStatusNote = ch.messageTr
                            oauthBusy = false
                            refreshTick++
                            ClipPipelineController.postToast(ch.messageTr)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Kanalı Doğrula", fontSize = 11.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { showManualTokenFallback = !showManualTokenFallback },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(if (showManualTokenFallback) "Manuel Belirteç Gizle" else "Manuel Belirteç Yedeği", fontSize = 11.sp, color = RavnexColors.TextSecondary)
                }
                if (authMode != SocialAuthMode.NOT_CONFIGURED) {
                    OutlinedButton(
                        enabled = !oauthBusy,
                        onClick = {
                            oauthBusy = true
                            scope.launch {
                                val tok = keyStore.getYouTubeAccessToken().orEmpty()
                                val (_, msg) = withContext(Dispatchers.IO) { SocialOAuthManager.revokeToken(tok) }
                                keyStore.clearYouTubeSession()
                                oauthStatusNote = msg
                                oauthBusy = false
                                refreshTick++
                                ClipPipelineController.postToast(msg)
                            }
                        },
                        modifier = Modifier.weight(0.9f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) { Text("Bağlantıyı Kes", fontSize = 11.sp, color = RavnexColors.Error) }
                }
            }
            if (showManualTokenFallback) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = ytManualTokenInput,
                    onValueChange = { ytManualTokenInput = it },
                    label = { Text("Geçici YouTube Access Token (ya29.…)", fontSize = 11.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    enabled = ytManualTokenInput.isNotBlank(),
                    onClick = {
                        keyStore.setYouTubeAccessToken(ytManualTokenInput)
                        keyStore.setYouTubeAuthMode(SocialAuthMode.TOKEN_PASTED)
                        ytManualTokenInput = ""
                        refreshTick++
                        ClipPipelineController.postToast("Geçici YouTube belirteci şifreli kasaya kaydedildi ✓")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                ) { Text("Geçici Belirteci Kaydet", fontSize = 12.sp) }
            }
            oauthStatusNote?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = RavnexColors.Cyan, fontSize = 11.sp)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Şeffaf Google Politikası: Google uygulama doğrulaması olmayan projelerde YouTube Data API v3 ile yüklenen videolar gizli (Private) başlar; her yükleme öncesinde onay istenir.",
                color = RavnexColors.TextSecondary,
                fontSize = 10.sp
            )
        }

        // 2. Publication Calendar & Approval Queue Summary (A09)
        SectionCard(
            title = appStr(R.string.publish_calendar_section) + " (${queueItems.size})",
            subtitle = "Onay kilidi olmadan hiçbir klip otomatik yayınlanmaz. Planlı ve taslak klipleri takvim görünümünde yönetin."
        ) {
            val draftCnt = queueItems.count { it.state == PublishItemState.DRAFT || it.state == PublishItemState.REVIEW }
            val approvedCnt = queueItems.count { it.state == PublishItemState.APPROVED || it.state == PublishItemState.SCHEDULED }
            val publishedCnt = queueItems.count { it.state == PublishItemState.PUBLISHED }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill("Taslak/Onay: $draftCnt", RavnexColors.Warning)
                StatusPill("Onaylı/Planlı: $approvedCnt", RavnexColors.Purple)
                StatusPill("Yayınlandı: $publishedCnt", RavnexColors.Success)
            }
            Spacer(Modifier.height(8.dp))
            if (queueItems.isEmpty()) {
                Text(
                    "Kuyruk boş. Klipler sekmesinden istediğiniz klipleri seçip 'Yayın Kuyruğu' düğmesiyle ekleyebilirsiniz.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else {
                val dateFmt = remember { SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()) }
                queueItems.take(6).forEach { item ->
                    val schedStr = item.scheduledAtEpochMs?.let { dateFmt.format(Date(it)) } ?: "Zamanlanmadı"
                    val isApproved = item.approvedFingerprint == item.computeApprovalFingerprint() &&
                        (item.state == PublishItemState.APPROVED || item.state == PublishItemState.SCHEDULED || item.state == PublishItemState.PUBLISHED)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title.take(42), color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text("${item.platform.shortLabel} · $schedStr · ${item.state.labelTr}", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                        }
                        if (!isApproved && !item.state.isTerminal) {
                            OutlinedButton(
                                onClick = {
                                    PublicationQueueStore.upsert(context, PublicationQueueEngine.approve(item))
                                    refreshTick++
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp)
                            ) { Text("Onayla", fontSize = 10.sp, color = RavnexColors.Success) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { showPublishQueueDialog = true },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                ) { Text("Tam Kuyruk & Planlayıcıyı Aç", fontSize = 12.sp) }
                OutlinedButton(
                    onClick = onNavigateToClips,
                    modifier = Modifier.weight(0.75f)
                ) { Text("Kliplere Git", fontSize = 11.sp) }
            }
        }

        // 3. Analytics & Feedback Loop Summary
        SectionCard(
            title = "Analitik & Performans Geri Bildirimi (${analyticsEntries.size} Kayıt)",
            subtitle = "Gerçek API verisi veya manuel performans kayıtlarıyla öneri üretir; sahte metrik uydurmaz."
        ) {
            Text(analyticsSummary.summaryTr, color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            analyticsSummary.manualPreferenceHints.forEach { hint ->
                Text("• $hint", color = RavnexColors.TextSecondary, fontSize = 11.sp)
            }
        }

        // 4. Honest 2026 Platform Capability Matrix
        SectionCard(
            title = "Platform Yayın Yetenek Matrisi (2026 Resmi Politikalar)",
            subtitle = "Hangi platformun doğrudan API, hangisinin 1-dokunuş Paylaşım Paketi kullandığı şeffafça gösterilir."
        ) {
            SocialShareHub.platformSpecs.forEach { spec ->
                val cap = SocialCapabilityMatrix.forPlatform(spec.platform)
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(spec.platform.labelTr, color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        StatusPill(
                            text = if (spec.supportsOptionalDirectUpload) "OAuth API + Paylaş" else "Paylaşım Paketi",
                            color = if (spec.supportsOptionalDirectUpload) RavnexColors.Success else RavnexColors.Purple
                        )
                    }
                    Text(cap.officialLimitationTr, color = RavnexColors.TextSecondary, fontSize = 10.sp)
                }
            }
        }

        // 5. External Editors Hub (L1 · L2 · L3) (A10)
        SectionCard(
            title = appStr(R.string.publish_editors_section),
            subtitle = "L1: Doğrudan MP4/SRT/PNG paylaşımı · L2: Açık RAVNEX JSON proje manifestosu · L3: Resmi bulut API sözleşmeleri."
        ) {
            EditorIntegrationRegistry.allApps.forEach { app ->
                val installed = remember(app.id) { GallerySaver.detectInstalledApp(context, app.packages).installed }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${app.displayName} (${app.level.code})", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(app.honestStatusTr, color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    StatusPill(
                        text = if (installed) "Yüklü ✓" else "Yüklü Değil",
                        color = if (installed) RavnexColors.Success else RavnexColors.TextSecondary
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            val latestClip = state.clips.firstOrNull { it.outputFile?.exists() == true }
                ?: state.jobHistory.firstOrNull()?.clips?.firstOrNull { it.outputFile?.exists() == true }
            Button(
                enabled = latestClip != null,
                onClick = {
                    latestClip?.let { clip ->
                        val outDir = File(context.cacheDir, "manifests").apply { mkdirs() }
                        val dest = File(outDir, "ravnex_project_${clip.id.takeLast(8)}.json")
                        RavnexProjectManifestExporter.exportManifestFile(clip, dest)
                        val verified = RavnexProjectManifestExporter.importManifestJson(dest.readText(Charsets.UTF_8))
                        manifestStatus = if (verified != null) {
                            "L2 Manifesto dışa aktarıldı & doğrulandı ✓ (${verified.outputWidth}×${verified.outputHeight}, ${verified.subtitleCueCount} altyazı, ${verified.keyframeCount} keyframe)"
                        } else {
                            "Manifesto oluşturuldu ancak okuma doğrulaması başarısız."
                        }
                        EditorIntegrationRegistry.shareAssetToAppOrChooser(context, dest, "application/json", emptyList())
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
            ) {
                Text(
                    if (latestClip != null) "Son Klip İçin L2 Proje Manifestosu Dışa Aktar & Paylaş" else "L2 Manifesto İçin Önce Klip Üretin",
                    fontSize = 11.sp
                )
            }
            manifestStatus?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = RavnexColors.Success, fontSize = 11.sp)
            }
            Spacer(Modifier.height(6.dp))
            val canvaProbe = remember { CanvaConnectContractAdapter.probeContract(null, null, hasBackendBroker = false) }
            val adobeProbe = remember { AdobeFireflyContractAdapter.probeContract(null, null) }
            Text("• L3 Canva Connect: ${canvaProbe.messageTr}", color = RavnexColors.TextSecondary, fontSize = 10.sp)
            Text("• L3 Adobe Firefly: ${adobeProbe.messageTr}", color = RavnexColors.TextSecondary, fontSize = 10.sp)
        }

        Spacer(Modifier.height(16.dp))
    }
}

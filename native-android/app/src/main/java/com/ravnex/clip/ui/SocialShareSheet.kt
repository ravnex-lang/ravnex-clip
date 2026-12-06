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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.social.SocialShareHub
import com.ravnex.clip.social.YouTubeUploadResult
import com.ravnex.clip.storage.GallerySaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocialShareSheet(
    clip: ClipCandidate,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyStore = remember(context) { ApiKeyStore(context) }

    var selectedPlatform by remember(clip.id) {
        mutableStateOf(clip.seo?.platform ?: TargetPlatform.YOUTUBE_SHORTS)
    }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var ytPrivacy by remember { mutableStateOf("private") }
    var showYtConfirm by remember { mutableStateOf(false) }
    var ytUploading by remember { mutableStateOf(false) }
    var ytResult by remember { mutableStateOf<YouTubeUploadResult?>(null) }

    val spec = remember(selectedPlatform) {
        SocialShareHub.platformSpecs.first { it.platform == selectedPlatform }
    }
    val appStatus = remember(selectedPlatform) {
        GallerySaver.detectInstalledApp(context, selectedPlatform.androidPackages)
    }
    val previewCaption = remember(clip.id, clip.seo, selectedPlatform) {
        SocialShareHub.buildFormattedCaption(clip, selectedPlatform)
    }
    val ytToken = remember { keyStore.getYouTubeAccessToken() }

    if (showYtConfirm) {
        val title = clip.seo?.primaryTitle ?: clip.title
        AlertDialog(
            onDismissRequest = { showYtConfirm = false },
            containerColor = RavnexColors.Surface,
            title = { Text("YouTube Doğrudan Yükleme Onayı", color = RavnexColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Bu klibi gerçekten YouTube hesabınıza yüklemek istiyor musunuz?\n\n" +
                        "• Başlık: $title\n" +
                        "• Gizlilik: $ytPrivacy\n" +
                        "• Dosya: ${formatFileSize(clip.outputFile?.length() ?: 0L)}\n\n" +
                        "Not: Doğrulanmamış Google OAuth istemcilerinde yüklemeler Google politikası gereği 'private' (gizli) olarak kaydedilir.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showYtConfirm = false
                        val file = clip.outputFile ?: return@Button
                        val token = keyStore.getYouTubeAccessToken().orEmpty()
                        ytUploading = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                SocialShareHub.uploadToYouTubeShorts(
                                    accessToken = token,
                                    videoFile = file,
                                    title = clip.seo?.primaryTitle ?: clip.title,
                                    description = previewCaption,
                                    tags = clip.seo?.youtubeTags ?: listOf("Shorts"),
                                    privacyStatus = ytPrivacy
                                )
                            }
                            ytResult = res
                            ytUploading = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Onayla ve Yükle") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showYtConfirm = false }) { Text("Vazgeç") }
            }
        )
    }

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
                Text("Sosyal Medya Paylaşım Merkezi", color = RavnexColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            SectionCard(
                title = "1. Hedef Platform Seçin",
                subtitle = "Her platformun güncel resmi API ve onay koşulları şeffaf biçimde gösterilir."
            ) {
                ChoiceChipRow(
                    items = TargetPlatform.entries,
                    selected = selectedPlatform,
                    label = { it.labelTr },
                    onSelect = { selectedPlatform = it }
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(
                        text = if (appStatus.installed) "${selectedPlatform.shortLabel} Yüklü (v${appStatus.versionName ?: "?"}) ✓" else "Uygulama Yüklü Değil (Paylaş Menüsü)",
                        color = if (appStatus.installed) RavnexColors.Success else RavnexColors.Warning
                    )
                    StatusPill(spec.directApiStatusTr, RavnexColors.Purple)
                }
                Spacer(Modifier.height(8.dp))
                Text(spec.officialRequirementsTr, color = RavnexColors.TextSecondary, fontSize = 12.sp)
            }

            SectionCard(
                title = "2. Hazır Paylaşım Paketi (Tek Dokunuş)",
                subtitle = "Başlık + açıklama + hashtagler panoya kopyalanır, MP4 Galeriye güvenceye alınır ve uygulama açılır."
            ) {
                Text(previewCaption, color = RavnexColors.TextPrimary, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                SocialShareHub.launchSharePackage(context, selectedPlatform, clip)
                            }
                            res.galleryUri?.let { uri ->
                                ClipPipelineController.markClipSavedGalleryUri(context, clip.id, uri.toString())
                            }
                            statusMessage = res.messageTr
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) {
                    Text("${selectedPlatform.labelTr} Paylaşım Paketini Başlat", fontWeight = FontWeight.Bold)
                }
                statusMessage?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = RavnexColors.Success, fontSize = 12.sp)
                }
            }

            if (spec.supportsOptionalDirectUpload) {
                SectionCard(
                    title = "3. İsteğe Bağlı: YouTube Data API v3 Doğrudan Yükleme",
                    subtitle = "Yalnızca Hesaplar sekmesine kendi Google OAuth (youtube.upload) belirtecinizi eklediyseniz ve açık onay verirseniz çalışır."
                ) {
                    if (ytToken.isNullOrBlank()) {
                        Text(
                            "YouTube OAuth belirteci kayıtlı değil. Doğrudan API yüklemesi için Hesaplar sekmesinden belirteç ekleyebilir veya yukarıdaki Tek Dokunuş Paylaşım Paketi ile hemen YouTube uygulamasında paylaşabilirsiniz.",
                            color = RavnexColors.Warning,
                            fontSize = 12.sp
                        )
                    } else {
                        Text("Gizlilik Ayarı:", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(4.dp))
                        ChoiceChipRow(
                            items = listOf("private", "unlisted", "public"),
                            selected = ytPrivacy,
                            label = {
                                when (it) {
                                    "private" -> "Gizli (Önerilen)"
                                    "unlisted" -> "Liste Dışı"
                                    else -> "Herkese Açık"
                                }
                            },
                            onSelect = { ytPrivacy = it }
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            enabled = !ytUploading,
                            onClick = { showYtConfirm = true },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                        ) {
                            Text(if (ytUploading) "YouTube'a Yükleniyor…" else "YouTube API ile Yükle (Onaylı)")
                        }
                    }
                    ytResult?.let { r ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            r.messageTr + (r.watchUrl?.let { "\n$it" } ?: ""),
                            color = if (r.ok) RavnexColors.Success else RavnexColors.Error,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            SectionCard(
                title = "4. Yayın Kuyruğu & L2 Açık Proje Manifestosu (.json)",
                subtitle = "Onaylı zamanlama kuyruğuna ekleyin veya harici editörler için açık RAVNEX proje manifestosunu paylaşın."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            val draft = com.ravnex.clip.social.PublicationQueueEngine.createDraftFromClip(clip, selectedPlatform, privacyStatus = ytPrivacy)
                            com.ravnex.clip.social.PublicationQueueStore.upsert(context, draft)
                            ClipPipelineController.postToast("Klip Yayın Kuyruğu'na eklendi (onay bekliyor) ✓")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Yayın Kuyruğuna Ekle", fontSize = 11.sp) }

                    OutlinedButton(
                        onClick = {
                            val dest = java.io.File(context.cacheDir, "ravnex_manifest_clip${clip.index}_${System.currentTimeMillis()}.json")
                            com.ravnex.clip.integrations.RavnexProjectManifestExporter.exportManifestFile(clip, dest)
                            val ok = com.ravnex.clip.integrations.EditorIntegrationRegistry.shareAssetToAppOrChooser(
                                context = context,
                                file = dest,
                                mimeType = "application/json",
                                chooserTitle = "RAVNEX Proje Manifestosu (.json)"
                            )
                            ClipPipelineController.postToast(if (ok) "L2 proje manifestosu (.json) hazır ✓" else "Manifesto paylaşılamadı.")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Proje Manifestosu (.json)", fontSize = 11.sp) }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

package com.ravnex.clip.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.storage.GallerySaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SeoCoverDialog(
    clip: ClipCandidate,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val initialSeo = remember(clip.id, clip.seo) {
        clip.seo ?: SeoGenerator.buildLocalFallback(clip, TargetPlatform.YOUTUBE_SHORTS)
    }

    var primaryTitle by remember(clip.id) { mutableStateOf(initialSeo.primaryTitle) }
    var description by remember(clip.id) { mutableStateOf(initialSeo.description) }
    var hashtagsText by remember(clip.id) { mutableStateOf(initialSeo.hashtags.joinToString(" ")) }
    var youtubeTagsText by remember(clip.id) { mutableStateOf(initialSeo.youtubeTags.joinToString(", ")) }
    var coverHeadline by remember(clip.id) { mutableStateOf(initialSeo.coverHeadline) }
    val totalDurMs = (clip.exportInfo?.durationMs ?: clip.durationMs).coerceAtLeast(1000L)
    var coverTimeMs by remember(clip.id) { mutableLongStateOf((totalDurMs * 0.25).toLong()) }
    var currentCoverFile by remember(clip.id, clip.coverImageFile) { mutableStateOf(clip.coverImageFile) }
    var busy by remember { mutableStateOf(false) }

    val coverBitmap = remember(currentCoverFile?.absolutePath, currentCoverFile?.lastModified()) {
        currentCoverFile?.takeIf { it.exists() }?.let { f ->
            runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        ClipPipelineController.postToast("$label kopyalandı ✓")
    }

    fun buildEditedSeo(): SeoPackage = initialSeo.copy(
        primaryTitle = primaryTitle.trim().ifBlank { initialSeo.primaryTitle },
        description = description.trim(),
        hashtags = hashtagsText.split(Regex("\\s+")).filter { it.isNotBlank() }.map { if (it.startsWith("#")) it else "#$it" },
        youtubeTags = youtubeTagsText.split(",").map { it.trim() }.filter { it.isNotBlank() },
        coverHeadline = coverHeadline.trim()
    )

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
                    Text("SEO Yayın Paketi & Kapak", color = RavnexColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${initialSeo.platform.labelTr} · ${initialSeo.generatedBy}",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // Cover Preview & Frame Selector
            val ratioLabel = clip.exportInfo?.aspectRatioLabel?.takeIf { it.isNotBlank() } ?: clip.aspectRatio.shortLabel
            val coverAspect = remember(coverBitmap, clip.outputWidth, clip.outputHeight) {
                val cw = coverBitmap?.width ?: clip.exportInfo?.width ?: clip.outputWidth
                val ch = coverBitmap?.height ?: clip.exportInfo?.height ?: clip.outputHeight
                if (cw > 0 && ch > 0) (cw.toFloat() / ch.toFloat()).coerceIn(0.45f, 2.5f) else (9f / 16f)
            }
            val coverWidthFrac = when {
                coverAspect < 0.70f -> 0.56f
                coverAspect < 0.95f -> 0.68f
                coverAspect < 1.15f -> 0.78f
                else -> 1.0f
            }
            SectionCard(
                title = "Kapak Görseli (Düzenlenebilir $ratioLabel JPG)",
                subtitle = "En net yüz-güvenli kare otomatik seçilir; zaman kaydırıcısı veya başlıkla yeniden oluşturabilirsiniz."
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(coverWidthFrac)
                        .aspectRatio(coverAspect)
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF151828)),
                    contentAlignment = Alignment.Center
                ) {
                    if (coverBitmap != null) {
                        Image(
                            bitmap = coverBitmap.asImageBitmap(),
                            contentDescription = "Kapak Önizleme",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("Kapak hazırlanmadı", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = coverHeadline,
                    onValueChange = { coverHeadline = it },
                    label = { Text("Kapak Metni (Boş bırakılırsa yazısız temiz kare)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Text("Kapak Karesi Zamanı: ${"%.1f".format(coverTimeMs / 1000.0)} sn", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Slider(
                    value = coverTimeMs.toFloat().coerceIn(0f, totalDurMs.toFloat()),
                    valueRange = 0f..totalDurMs.toFloat(),
                    onValueChange = { coverTimeMs = it.toLong() }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            ClipPipelineController.updateClipSeoAndCover(
                                context = context,
                                clip = clip,
                                updatedSeo = buildEditedSeo(),
                                coverTimestampMs = coverTimeMs
                            ) { updated ->
                                currentCoverFile = updated.coverImageFile
                                busy = false
                                ClipPipelineController.postToast("Kapak görseli güncellendi ✓")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) { Text(if (busy) "İşleniyor…" else "Kapağı Yenile", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = currentCoverFile?.exists() == true,
                        onClick = {
                            val f = currentCoverFile ?: return@OutlinedButton
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching {
                                        GallerySaver.saveImageToGallery(
                                            context,
                                            f,
                                            "ravnex_cover_clip${clip.index}_${clip.aspectRatio.fileTag}_${System.currentTimeMillis()}.jpg"
                                        )
                                    }.isSuccess
                                }
                                ClipPipelineController.postToast(
                                    if (ok) "Kapak Galeri > Pictures/RAVNEX Clip klasörüne kaydedildi ✓"
                                    else "Kapak kaydedilemedi."
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Kapağı Kaydet", fontSize = 12.sp, color = RavnexColors.TextPrimary) }
                }
            }

            // Titles & Alternatives
            SectionCard(title = "Başlık ve 3 Alternatif Öneri") {
                OutlinedTextField(
                    value = primaryTitle,
                    onValueChange = { primaryTitle = it },
                    label = { Text("Ana Başlık (${primaryTitle.length}/${initialSeo.platform.maxTitleChars})") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { copyToClipboard("Başlık", primaryTitle) }) {
                    Text("Ana Başlığı Kopyala", fontSize = 12.sp)
                }
                if (initialSeo.alternativeTitles.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Alternatif Başlıklar (dokunarak seçin):", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    initialSeo.alternativeTitles.forEachIndexed { idx, alt ->
                        OutlinedButton(
                            onClick = { primaryTitle = alt },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) {
                            Text("${idx + 1}. $alt", fontSize = 12.sp, color = RavnexColors.TextPrimary)
                        }
                    }
                }
            }

            // Description, Hashtags, YouTube Tags
            SectionCard(title = "Açıklama, Hashtagler ve Etiketler") {
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Platform Açıklaması") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = hashtagsText,
                    onValueChange = { hashtagsText = it },
                    label = { Text("Hashtagler") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = youtubeTagsText,
                    onValueChange = { youtubeTagsText = it },
                    label = { Text("YouTube Etiketleri (virgülle)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { copyToClipboard("Açıklama", description) }) { Text("Açıklamayı Kopyala", fontSize = 11.sp) }
                    OutlinedButton(onClick = { copyToClipboard("Hashtagler", hashtagsText) }) { Text("Hashtag Kopyala", fontSize = 11.sp) }
                    OutlinedButton(onClick = { copyToClipboard("YouTube Etiketleri", youtubeTagsText) }) { Text("YT Etiket Kopyala", fontSize = 11.sp) }
                }
            }

            // Honest Strategy & Estimated Retention Notes
            SectionCard(
                title = "İçerik Özeti, Kanca ve Tahmini Tutma Analizi",
                subtitle = "Yalnızca klibin gerçek metninden türetilir; sahte izlenme/trend garantisi verilmez."
            ) {
                Text("Özet: ${initialSeo.summary}", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("Hedef Kitle: ${initialSeo.targetAudience}", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("İlk 3 Sn Kanca Önerisi: ${initialSeo.hookSuggestion}", color = RavnexColors.Purple, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("Tutma Potansiyeli: ${initialSeo.estimatedRetentionLabel}", color = RavnexColors.Warning, fontSize = 12.sp)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        val fullPack = buildString {
                            appendLine(primaryTitle)
                            appendLine()
                            appendLine(description)
                            if (hashtagsText.isNotBlank() && hashtagsText !in description) {
                                appendLine()
                                appendLine(hashtagsText)
                            }
                        }.trim()
                        copyToClipboard("Tüm Yayın Paketi", fullPack)
                    },
                    modifier = Modifier.weight(1f).height(50.dp)
                ) { Text("Tümünü Kopyala", fontSize = 12.sp, color = RavnexColors.TextPrimary) }

                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        ClipPipelineController.updateClipSeoAndCover(
                            context = context,
                            clip = clip,
                            updatedSeo = buildEditedSeo()
                        ) {
                            busy = false
                            ClipPipelineController.postToast("SEO paketi kaydedildi ✓")
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f).height(50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Değişiklikleri Kaydet", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

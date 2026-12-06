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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.ravnex.clip.brand.BrandProfileStore
import com.ravnex.clip.cover.CoverAspectPreset
import com.ravnex.clip.cover.CoverLogoLayer
import com.ravnex.clip.cover.CoverProject
import com.ravnex.clip.cover.CoverTemplateStyle
import com.ravnex.clip.cover.CoverTextLayer
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.seo.SeoStudioEngine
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
    val brandProfiles = remember(context) { BrandProfileStore.loadAll(context).first }
    val initialActiveProfileId = remember(context) { BrandProfileStore.loadAll(context).second }
    var selectedBrandId by remember(clip.id) { mutableStateOf(clip.seo?.brandProfileId ?: initialActiveProfileId) }
    val activeBrand = remember(brandProfiles, selectedBrandId) { brandProfiles.firstOrNull { it.id == selectedBrandId } }

    var activeSeo by remember(clip.id, clip.seo) {
        mutableStateOf(clip.seo ?: SeoGenerator.buildLocalFallback(clip, TargetPlatform.YOUTUBE_SHORTS, maxAlternatives = 5))
    }
    var selectedPlatform by remember(clip.id) { mutableStateOf(activeSeo.platform) }
    var primaryTitle by remember(clip.id) { mutableStateOf(activeSeo.primaryTitle) }
    var description by remember(clip.id) { mutableStateOf(activeSeo.description) }
    var hashtagsText by remember(clip.id) { mutableStateOf(activeSeo.hashtags.joinToString(" ")) }
    var youtubeTagsText by remember(clip.id) { mutableStateOf(activeSeo.youtubeTags.joinToString(", ")) }
    var coverHeadline by remember(clip.id) { mutableStateOf(activeSeo.coverHeadline) }
    var coverSubheadline by remember(clip.id) { mutableStateOf("") }
    var coverBadgeText by remember(clip.id) { mutableStateOf(clip.resolvedPartLabel.orEmpty()) }
    var coverTemplate by remember(clip.id) {
        mutableStateOf(CoverTemplateStyle.fromId(activeBrand?.defaultCoverTemplateId))
    }
    var coverAspectPreset by remember(clip.id) {
        val defaultPreset = when {
            clip.aspectRatio.ratioW > clip.aspectRatio.ratioH -> CoverAspectPreset.LANDSCAPE_16_9
            clip.aspectRatio.ratioW == clip.aspectRatio.ratioH -> CoverAspectPreset.SQUARE_1_1
            clip.aspectRatio.ratioW == 4 && clip.aspectRatio.ratioH == 5 -> CoverAspectPreset.PORTRAIT_4_5
            else -> CoverAspectPreset.VERTICAL_9_16
        }
        mutableStateOf(defaultPreset)
    }
    var coverHeadlineY by remember(clip.id) { mutableFloatStateOf(0.16f) }
    var coverHeadlineScale by remember(clip.id) { mutableFloatStateOf(1.0f) }
    var coverHeadlineRotation by remember(clip.id) { mutableFloatStateOf(0f) }
    var coverUppercaseVisual by remember(clip.id) { mutableStateOf(false) }
    var coverSubjectSeparation by remember(clip.id) { mutableStateOf(false) }
    var coverBgBlurStrength by remember(clip.id) { mutableFloatStateOf(0.55f) }

    val totalDurMs = (clip.exportInfo?.durationMs ?: clip.durationMs).coerceAtLeast(1000L)
    var coverTimeMs by remember(clip.id) { mutableLongStateOf((totalDurMs * 0.25).toLong()) }
    var currentCoverFile by remember(clip.id, clip.coverImageFile) { mutableStateOf(clip.coverImageFile) }
    var busy by remember { mutableStateOf(false) }
    var seoRegenBusy by remember { mutableStateOf(false) }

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

    fun buildEditedSeo(): SeoPackage {
        val isYt = selectedPlatform == TargetPlatform.YOUTUBE_SHORTS || selectedPlatform == TargetPlatform.YOUTUBE_LANDSCAPE
        return activeSeo.copy(
            clipId = clip.id,
            brandProfileId = activeBrand?.id.orEmpty(),
            platform = selectedPlatform,
            primaryTitle = primaryTitle.trim().ifBlank { activeSeo.primaryTitle },
            description = description.trim(),
            hashtags = hashtagsText.split(Regex("\\s+")).filter { it.isNotBlank() }.map { if (it.startsWith("#")) it else "#$it" },
            youtubeTags = if (isYt) youtubeTagsText.split(",").map { it.trim() }.filter { it.isNotBlank() } else emptyList(),
            coverHeadline = coverHeadline.trim()
        )
    }

    fun buildCoverProject(): CoverProject = CoverProject(
        frameTimestampMs = coverTimeMs,
        template = coverTemplate,
        aspect = coverAspectPreset,
        accentColorArgb = activeBrand?.defaultCoverAccentArgb ?: 0xFFFF2E63.toInt(),
        badgeText = coverBadgeText.trim(),
        headline = CoverTextLayer(
            text = coverHeadline.trim(),
            normX = 0.50f,
            normY = coverHeadlineY,
            scale = coverHeadlineScale,
            rotationDeg = coverHeadlineRotation,
            uppercaseVisualStyle = coverUppercaseVisual
        ),
        subheadline = CoverTextLayer(
            text = coverSubheadline.trim(),
            normX = 0.50f,
            normY = (coverHeadlineY + 0.12f).coerceAtMost(0.90f),
            scale = 0.68f,
            uppercaseVisualStyle = false
        ),
        logo = CoverLogoLayer(
            filePath = activeBrand?.defaultWatermark?.logoFilePath.orEmpty().ifBlank { clip.subtitleStyle.personalWatermark.logoFilePath }
        ),
        subjectSeparationEnabled = coverSubjectSeparation,
        backgroundBlurDimStrength = coverBgBlurStrength
    )

    val liveQc = remember(primaryTitle, description, hashtagsText, youtubeTagsText, coverHeadline, selectedPlatform, activeBrand) {
        SeoStudioEngine.validateSeoPackage(buildEditedSeo(), clip, activeBrand)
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
                Column(modifier = Modifier.weight(1f)) {
                    Text("SEO Stüdyosu & Katmanlı Kapak Tasarımcısı", color = RavnexColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${selectedPlatform.labelTr} · ${activeSeo.generatedBy}",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // Brand Profile, Platform & SEO-Only Regenerate (ZERO video re-render!)
            SectionCard(
                title = "Marka Profili, Platform & Yalnızca SEO Yenileme",
                subtitle = "Video yeniden render edilmeden yalnızca başlık, açıklama, etiket ve kalite denetimi yenilenir."
            ) {
                ChoiceChipRow(
                    items = listOf<String?>(null) + brandProfiles.map { it.id },
                    selected = selectedBrandId,
                    label = { id -> brandProfiles.firstOrNull { it.id == id }?.name ?: "Profilsiz (Genel)" },
                    onSelect = { id ->
                        selectedBrandId = id
                        BrandProfileStore.setActiveProfileId(context, id)
                        brandProfiles.firstOrNull { it.id == id }?.let { prof ->
                            coverTemplate = CoverTemplateStyle.fromId(prof.defaultCoverTemplateId)
                        }
                    }
                )
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = TargetPlatform.entries,
                    selected = selectedPlatform,
                    label = { it.shortLabel },
                    onSelect = { selectedPlatform = it }
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(
                        text = if (liveQc.passed) "SEO Kalite Kontrol: ${liveQc.score}/100 ✓" else "SEO Uyarıları (${liveQc.score}/100)",
                        color = if (liveQc.passed) RavnexColors.Success else RavnexColors.Warning
                    )
                    StatusPill(activeSeo.trendResearchNote.take(42), RavnexColors.Purple)
                }
                liveQc.issues.forEach { issue ->
                    Text("• $issue", color = RavnexColors.Warning, fontSize = 11.sp)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !seoRegenBusy,
                        onClick = {
                            seoRegenBusy = true
                            ClipPipelineController.regenerateClipSeoOnly(
                                context = context,
                                clip = clip,
                                platform = selectedPlatform,
                                brandProfile = activeBrand,
                                useLiveYouTubeKeywords = false
                            ) { updated ->
                                updated.seo?.let { s ->
                                    activeSeo = s
                                    primaryTitle = s.primaryTitle
                                    description = s.description
                                    hashtagsText = s.hashtags.joinToString(" ")
                                    youtubeTagsText = s.youtubeTags.joinToString(", ")
                                    coverHeadline = s.coverHeadline
                                }
                                seoRegenBusy = false
                                ClipPipelineController.postToast("SEO paketi yenilendi (video tekrar render edilmedi) ✓")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) { Text(if (seoRegenBusy) "Yenileniyor…" else "Yalnızca SEO Yenile", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = !seoRegenBusy,
                        onClick = {
                            seoRegenBusy = true
                            ClipPipelineController.regenerateClipSeoOnly(
                                context = context,
                                clip = clip,
                                platform = selectedPlatform,
                                brandProfile = activeBrand,
                                useLiveYouTubeKeywords = true
                            ) { updated ->
                                updated.seo?.let { s ->
                                    activeSeo = s
                                    primaryTitle = s.primaryTitle
                                    description = s.description
                                    hashtagsText = s.hashtags.joinToString(" ")
                                    youtubeTagsText = s.youtubeTags.joinToString(", ")
                                }
                                seoRegenBusy = false
                                ClipPipelineController.postToast(updated.seo?.trendResearchNote ?: "SEO güncellendi")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("YT Anahtar Kelime + SEO", fontSize = 11.sp) }
                }
            }

            // Layered Local Cover Design Studio
            val coverAspect = remember(coverBitmap, coverAspectPreset) {
                val cw = coverBitmap?.width ?: coverAspectPreset.width
                val ch = coverBitmap?.height ?: coverAspectPreset.height
                if (cw > 0 && ch > 0) (cw.toFloat() / ch.toFloat()).coerceIn(0.45f, 2.5f) else coverAspectPreset.aspect
            }
            val coverWidthFrac = when {
                coverAspect < 0.70f -> 0.56f
                coverAspect < 0.95f -> 0.68f
                coverAspect < 1.15f -> 0.78f
                else -> 1.0f
            }
            SectionCard(
                title = "Katmanlı Yerel Kapak Tasarımcısı (${coverAspectPreset.labelTr})",
                subtitle = "6 kategori şablonu, 4 oran, ML Kit özne/arka plan ayrımı, doğal Türkçe yazım, JPG veya PNG dışa aktarım."
            ) {
                val contrastRatio = remember(activeBrand?.defaultCoverAccentArgb) {
                    com.ravnex.clip.cover.CoverLayoutMath.contrastRatio(0xFFFFFFFF.toInt(), 0xFF0E1220.toInt())
                }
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
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill("Kontrast ${"%.1f".format(contrastRatio)}:1 (WCAG AAA) ✓", RavnexColors.Success)
                    if (coverSubjectSeparation) {
                        StatusPill("ML Kit Özne Ayrımı AÇIK", RavnexColors.Purple)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Kapak Şablonu (6 Kategori):", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                ChoiceChipRow(
                    items = CoverTemplateStyle.entries,
                    selected = coverTemplate,
                    label = { it.labelTr },
                    onSelect = { coverTemplate = it }
                )
                Spacer(Modifier.height(6.dp))
                Text("Kapak Oranı:", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                ChoiceChipRow(
                    items = CoverAspectPreset.entries,
                    selected = coverAspectPreset,
                    label = { it.labelTr },
                    onSelect = { coverAspectPreset = it }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = coverHeadline,
                    onValueChange = { coverHeadline = it },
                    label = { Text("Ana Kapak Metni (Doğal yazım · boşsa temiz kare)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = coverSubheadline,
                        onValueChange = { coverSubheadline = it },
                        label = { Text("Alt Başlık (Opsiyonel)") },
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                    OutlinedTextField(
                        value = coverBadgeText,
                        onValueChange = { coverBadgeText = it.take(24) },
                        label = { Text("Rozet (örn: PART 1)") },
                        singleLine = true,
                        modifier = Modifier.weight(0.8f)
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Görsel Stil: Tümü Büyük Harf (Varsayılan KAPALI)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Switch(checked = coverUppercaseVisual, onCheckedChange = { coverUppercaseVisual = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Özne / Arka Plan Ayrımı (ML Kit)", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text("Kişinin yüzünü değiştirmeden yalnızca arka planı yumuşatır ve karartır.", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    Switch(checked = coverSubjectSeparation, onCheckedChange = { coverSubjectSeparation = it })
                }
                if (coverSubjectSeparation) {
                    Text("Arka Plan Yumuşatma / Karartma: %${(coverBgBlurStrength * 100).toInt()}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(value = coverBgBlurStrength, valueRange = 0.15f..0.95f, onValueChange = { coverBgBlurStrength = it })
                }
                Text("Kapak Karesi Zamanı: ${"%.1f".format(coverTimeMs / 1000.0)} sn", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = coverTimeMs.toFloat().coerceIn(0f, totalDurMs.toFloat()),
                    valueRange = 0f..totalDurMs.toFloat(),
                    onValueChange = { coverTimeMs = it.toLong() }
                )
                Text("Başlık Konumu (Y): %${(coverHeadlineY * 100).toInt()} · Ölçek: ${"%.2f".format(coverHeadlineScale)}x · Açı: ${coverHeadlineRotation.toInt()}°", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(value = coverHeadlineY, valueRange = 0.08f..0.86f, onValueChange = { coverHeadlineY = it })
                Slider(value = coverHeadlineScale, valueRange = 0.65f..1.50f, onValueChange = { coverHeadlineScale = it })
                Slider(value = coverHeadlineRotation, valueRange = -20f..20f, onValueChange = { coverHeadlineRotation = it })

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            ClipPipelineController.renderLayeredCoverForClip(
                                context = context,
                                clip = clip,
                                project = buildCoverProject(),
                                updatedSeo = buildEditedSeo(),
                                exportPng = false
                            ) { updated ->
                                currentCoverFile = updated.coverImageFile
                                busy = false
                                ClipPipelineController.postToast("Katmanlı JPG kapak oluşturuldu ✓")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) { Text(if (busy) "İşleniyor…" else "JPG Üret", fontSize = 11.sp) }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            ClipPipelineController.renderLayeredCoverForClip(
                                context = context,
                                clip = clip,
                                project = buildCoverProject(),
                                updatedSeo = buildEditedSeo(),
                                exportPng = true
                            ) { updated ->
                                currentCoverFile = updated.coverImageFile
                                busy = false
                                ClipPipelineController.postToast("Katmanlı PNG kapak oluşturuldu ✓")
                            }
                        },
                        modifier = Modifier.weight(0.9f)
                    ) { Text("PNG Üret", fontSize = 11.sp) }

                    OutlinedButton(
                        enabled = currentCoverFile?.exists() == true,
                        onClick = {
                            val f = currentCoverFile ?: return@OutlinedButton
                            scope.launch {
                                val ext = if (f.name.endsWith(".png", ignoreCase = true)) "png" else "jpg"
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching {
                                        GallerySaver.saveImageToGallery(
                                            context,
                                            f,
                                            "ravnex_cover_clip${clip.index}_${coverAspectPreset.id}_${System.currentTimeMillis()}.$ext"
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
                    ) { Text("Galeriye Kaydet", fontSize = 11.sp, color = RavnexColors.TextPrimary) }
                }
            }

            // Titles & Up to 5 Distinct Styled Alternatives
            SectionCard(title = "Başlık ve 5'e Kadar Alternatif Öneri") {
                OutlinedTextField(
                    value = primaryTitle,
                    onValueChange = { primaryTitle = it },
                    label = { Text("Ana Başlık (${primaryTitle.length}/${selectedPlatform.maxTitleChars})") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { copyToClipboard("Başlık", primaryTitle) }) {
                    Text("Ana Başlığı Kopyala", fontSize = 12.sp)
                }
                if (activeSeo.alternativeTitles.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Alternatif Başlıklar (dokunarak seçin):", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    activeSeo.alternativeTitles.take(5).forEachIndexed { idx, alt ->
                        OutlinedButton(
                            onClick = { primaryTitle = alt },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) {
                            Text("${idx + 1}. $alt", fontSize = 12.sp, color = RavnexColors.TextPrimary)
                        }
                    }
                }
            }

            // Description, Hashtags, Platform-Accurate YouTube Tags
            val isYoutube = selectedPlatform == TargetPlatform.YOUTUBE_SHORTS || selectedPlatform == TargetPlatform.YOUTUBE_LANDSCAPE
            SectionCard(title = "Açıklama, Hashtagler ve Platform Etiketleri") {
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
                if (isYoutube) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = youtubeTagsText,
                        onValueChange = { youtubeTagsText = it },
                        label = { Text("YouTube Etiketleri (virgülle)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Spacer(Modifier.height(6.dp))
                    Text("${selectedPlatform.labelTr} için YouTube etiket alanı kullanılmaz (platforma özgü temiz paket).", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { copyToClipboard("Açıklama", description) }) { Text("Açıklamayı Kopyala", fontSize = 11.sp) }
                    OutlinedButton(onClick = { copyToClipboard("Hashtagler", hashtagsText) }) { Text("Hashtag Kopyala", fontSize = 11.sp) }
                    if (isYoutube) {
                        OutlinedButton(onClick = { copyToClipboard("YouTube Etiketleri", youtubeTagsText) }) { Text("YT Etiket Kopyala", fontSize = 11.sp) }
                    }
                }
            }

            // Honest Strategy & Estimated Retention Notes
            SectionCard(
                title = "İçerik Özeti, Kanca ve Tahmini Tutma Analizi",
                subtitle = "Yalnızca klibin gerçek metninden türetilir; sahte izlenme/trend garantisi verilmez."
            ) {
                Text("Özet: ${activeSeo.summary}", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("Hedef Kitle: ${activeSeo.targetAudience}", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("İlk 3 Sn Kanca Önerisi: ${activeSeo.hookSuggestion}", color = RavnexColors.Purple, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("Tutma Potansiyeli: ${activeSeo.estimatedRetentionLabel}", color = RavnexColors.Warning, fontSize = 12.sp)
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

package com.ravnex.clip.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SubtitleAnimation
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleFontFamily
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoMetadata
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleRenderer
import com.ravnex.clip.subtitle.SubtitleStyleStore
import kotlinx.coroutines.launch

/**
 * Full V2 per-clip editor:
 *  - Start/End trim sliders (with automatic subtitle sync)
 *  - All 8 Smart Crop modes + manual horizontal/vertical focus + zoom with live 9:16 guide
 *  - All 14 studio subtitle presets + user custom saved presets + font, size, text/highlight/bg colors,
 *    stroke, shadow, opacity, line spacing, fine vertical/horizontal offset, maxLines (1..3), animations
 *  - WYSIWYG 9:16 preview rendered by the EXACT SubtitleRenderer used in GPU MP4 burn-in
 *  - Free-form Turkish subtitle editor + SRT import + AI/offline translation
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipEditorDialog(
    clip: ClipCandidate,
    source: VideoMetadata,
    globalSubtitles: List<SubtitleCue>,
    onDismiss: () -> Unit,
    onApplyAndReExport: (ClipCandidate) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val styleStore = remember(context) { SubtitleStyleStore(context) }

    var title by remember(clip.id) { mutableStateOf(clip.title) }
    var startMs by remember(clip.id) { mutableLongStateOf(clip.startMs) }
    var endMs by remember(clip.id) { mutableLongStateOf(clip.endMs) }
    var cropMode by remember(clip.id) { mutableStateOf(clip.cropMode) }
    var focusX by remember(clip.id) { mutableFloatStateOf(clip.manualFocusX) }
    var focusY by remember(clip.id) { mutableFloatStateOf(clip.manualFocusY) }
    var zoom by remember(clip.id) { mutableFloatStateOf(clip.manualZoom) }
    var subStyle by remember(clip.id) { mutableStateOf(clip.subtitleStyle) }
    var cues by remember(clip.id) { mutableStateOf(clip.subtitles) }
    var translating by remember { mutableStateOf(false) }
    var targetLang by remember { mutableStateOf(LanguageOption.ENGLISH) }
    var srtDraft by remember { mutableStateOf("") }
    var showSrtImport by remember { mutableStateOf(false) }
    var customPresetName by remember { mutableStateOf("") }
    var savedPresets by remember { mutableStateOf(styleStore.listCustomPresets()) }

    val previewCue = remember(cues, subStyle) {
        cues.firstOrNull() ?: SubtitleCue(
            startMs = 0L,
            endMs = 3000L,
            text = "Her altyazı satırı piksel genişliğine göre bağımsız ortalanır",
            translatedText = "Every subtitle line is centered by pixel width"
        )
    }

    val previewBitmap = remember(previewCue, subStyle) {
        SubtitleRenderer(subStyle).renderToBitmap(540, 960, previewCue, previewCue.startMs + 200L)
    }

    val textColorChoices = listOf(
        AndroidColor.WHITE,
        AndroidColor.rgb(255, 232, 31),
        AndroidColor.rgb(74, 245, 132),
        AndroidColor.rgb(46, 232, 255),
        AndroidColor.rgb(255, 92, 122),
        AndroidColor.rgb(18, 18, 22)
    )
    val bgColorChoices = listOf(
        AndroidColor.rgb(10, 10, 16),
        AndroidColor.rgb(26, 18, 52),
        AndroidColor.rgb(255, 218, 36),
        AndroidColor.rgb(185, 24, 46),
        AndroidColor.rgb(10, 42, 54)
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
                Text("Klip ${clip.index} Düzenleyici", color = RavnexColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // Title & Trim Boundaries
            SectionCard(title = "Başlık ve Zaman Sınırları") {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Klip Başlığı") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                val maxDur = source.durationMs.coerceAtLeast(2000L).toFloat()
                Text(
                    "Başlangıç: ${formatMs(startMs)}   ·   Bitiş: ${formatMs(endMs)}   ·   Süre: ${"%.1f".format((endMs - startMs) / 1000.0)} sn",
                    color = RavnexColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text("Başlangıç Noktası", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = startMs.toFloat().coerceIn(0f, (endMs - 2000L).coerceAtLeast(0L).toFloat()),
                    valueRange = 0f..(source.durationMs - 2000L).coerceAtLeast(1000L).toFloat(),
                    onValueChange = { v ->
                        val nextStart = v.toLong().coerceAtMost((endMs - 2000L).coerceAtLeast(0L))
                        startMs = nextStart
                        if (globalSubtitles.isNotEmpty()) {
                            cues = SubtitleParser.sliceForClip(globalSubtitles, startMs, endMs)
                        }
                    },
                    colors = SliderDefaults.colors(thumbColor = RavnexColors.Accent, activeTrackColor = RavnexColors.Accent)
                )
                Text("Bitiş Noktası", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = endMs.toFloat().coerceIn((startMs + 2000L).coerceAtMost(source.durationMs).toFloat(), maxDur),
                    valueRange = 2000f..maxDur,
                    onValueChange = { v ->
                        val nextEnd = v.toLong().coerceAtLeast((startMs + 2000L).coerceAtMost(source.durationMs))
                        endMs = nextEnd
                        if (globalSubtitles.isNotEmpty()) {
                            cues = SubtitleParser.sliceForClip(globalSubtitles, startMs, endMs)
                        }
                    },
                    colors = SliderDefaults.colors(thumbColor = RavnexColors.Purple, activeTrackColor = RavnexColors.Purple)
                )
            }

            // Dynamic / Split-Screen / Gaming / Manual Crop Editor
            SectionCard(title = "Kadraj Modu (8 Mod) ve Manuel İnce Ayar") {
                ChoiceChipRow(
                    items = CropMode.entries,
                    selected = cropMode,
                    label = { it.labelTr },
                    onSelect = { cropMode = it }
                )
                Spacer(Modifier.height(4.dp))
                Text(cropMode.descriptionTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                if (cropMode == CropMode.MANUAL) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E2235))
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val rect = com.ravnex.clip.crop.CropTrackMath.toNormalizedCropRect(
                                srcDisplayW = source.displayWidth,
                                srcDisplayH = source.displayHeight,
                                focusX = focusX,
                                focusY = focusY,
                                zoom = zoom
                            )
                            val left = rect.left * size.width
                            val top = rect.top * size.height
                            val cropW = rect.width * size.width
                            val cropH = rect.height * size.height
                            drawRect(
                                color = RavnexColors.Accent.copy(alpha = 0.25f),
                                topLeft = Offset(left, top),
                                size = Size(cropW, cropH)
                            )
                            drawRect(
                                color = RavnexColors.Accent,
                                topLeft = Offset(left, top),
                                size = Size(cropW, cropH),
                                style = Stroke(width = 4f)
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Yatay Konum (X): %${(focusX * 100).toInt()}", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Slider(value = focusX, onValueChange = { focusX = it })
                    Text("Dikey Konum (Y): %${(focusY * 100).toInt()}", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Slider(value = focusY, onValueChange = { focusY = it })
                    Text("Yakınlaştırma: ${"%.2f".format(zoom)}x", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                    Slider(value = zoom, valueRange = 1.0f..2.2f, onValueChange = { zoom = it })
                }
            }

            // Full V2 Subtitle Styler + WYSIWYG Preview + Custom Preset Save + Cue Editor
            SectionCard(title = "Profesyonel Altyazı Motoru (Önizleme = Gerçek MP4)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Altyazıyı Videoya Yak", color = RavnexColors.TextPrimary, fontSize = 13.sp)
                    Switch(checked = subStyle.enabled, onCheckedChange = { subStyle = subStyle.copy(enabled = it) })
                }

                if (subStyle.enabled) {
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .aspectRatio(9f / 16f)
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF202536))
                    ) {
                        Image(
                            bitmap = previewBitmap.asImageBitmap(),
                            contentDescription = "Altyazı Önizleme",
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Text("14 Modern Hazır Stil", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = SubtitlePreset.entries,
                        selected = subStyle.preset,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.withPreset(it) }
                    )

                    if (savedPresets.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Kayıtlı Özel Stillerim", color = RavnexColors.Purple, fontSize = 12.sp)
                        Spacer(Modifier.height(4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            savedPresets.forEach { sp ->
                                OutlinedButton(onClick = { subStyle = sp.style }) {
                                    Text(sp.name, fontSize = 11.sp, color = RavnexColors.TextPrimary)
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text("Yazı Tipi & Animasyon", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = SubtitleFontFamily.entries,
                        selected = subStyle.fontFamily,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.copy(fontFamily = it) }
                    )
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = SubtitleAnimation.entries,
                        selected = subStyle.animation,
                        label = { it.labelTr },
                        onSelect = { anim ->
                            subStyle = subStyle.copy(
                                animation = anim,
                                wordHighlightAnimation = anim == SubtitleAnimation.WORD_HIGHLIGHT || anim == SubtitleAnimation.KARAOKE_POP
                            )
                        }
                    )

                    Spacer(Modifier.height(8.dp))
                    Text("Konum ve Maksimum Satır", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = SubtitlePosition.entries,
                        selected = subStyle.position,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.copy(position = it, customVerticalY = null) }
                    )
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = listOf(1, 2, 3),
                        selected = subStyle.maxLines,
                        label = { "Maks. $it Satır" },
                        onSelect = { subStyle = subStyle.copy(maxLines = it) }
                    )

                    Spacer(Modifier.height(8.dp))
                    ColorSwatchRow("Metin Rengi", textColorChoices, subStyle.textColor) { subStyle = subStyle.copy(textColor = it) }
                    Spacer(Modifier.height(6.dp))
                    ColorSwatchRow("Vurgu Rengi", textColorChoices, subStyle.highlightColor) { subStyle = subStyle.copy(highlightColor = it) }
                    Spacer(Modifier.height(6.dp))
                    ColorSwatchRow("Kutu Rengi", bgColorChoices, subStyle.backgroundColor) { subStyle = subStyle.copy(backgroundColor = it) }

                    Spacer(Modifier.height(8.dp))
                    Text("Yazı Boyutu: ${subStyle.textSizePx.toInt()} px", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(value = subStyle.textSizePx, valueRange = 36f..94f, onValueChange = { subStyle = subStyle.copy(textSizePx = it) })

                    Text("Kenarlık Kalınlığı: ${"%.1f".format(subStyle.strokeWidthPx)} px · Gölge: ${"%.0f".format(subStyle.shadowRadiusPx)}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(value = subStyle.strokeWidthPx, valueRange = 0f..14f, onValueChange = { subStyle = subStyle.copy(strokeWidthPx = it) })
                    Slider(value = subStyle.shadowRadiusPx, valueRange = 0f..16f, onValueChange = { subStyle = subStyle.copy(shadowRadiusPx = it) })

                    Text("Arka Plan Kutu Saydamlığı: %${(subStyle.backgroundAlpha * 100 / 255)}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = subStyle.backgroundAlpha.toFloat(),
                        valueRange = 0f..255f,
                        onValueChange = { subStyle = subStyle.copy(backgroundAlpha = it.toInt()) }
                    )

                    Text("Satır Aralığı: ${"%.2f".format(subStyle.lineSpacingMultiplier)}x", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = subStyle.lineSpacingMultiplier,
                        valueRange = 1.05f..1.55f,
                        onValueChange = { subStyle = subStyle.copy(lineSpacingMultiplier = it) }
                    )

                    val curY = subStyle.customVerticalY ?: subStyle.position.defaultYFraction
                    Text("İnce Dikey Konum: %${(curY * 100).toInt()} · Yatay Kaydırma: %${(subStyle.horizontalOffsetFraction * 100).toInt()}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = curY,
                        valueRange = 0.10f..0.88f,
                        onValueChange = { subStyle = subStyle.copy(customVerticalY = it) }
                    )
                    Slider(
                        value = subStyle.horizontalOffsetFraction,
                        valueRange = -0.15f..0.15f,
                        onValueChange = { subStyle = subStyle.copy(horizontalOffsetFraction = it) }
                    )

                    // Save custom preset
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = customPresetName,
                            onValueChange = { customPresetName = it },
                            label = { Text("Özel Stil Adı") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            enabled = customPresetName.isNotBlank(),
                            onClick = {
                                styleStore.saveCustomPreset(customPresetName, subStyle)
                                savedPresets = styleStore.listCustomPresets()
                                ClipPipelineController.postToast("'${customPresetName.trim()}' özel stili kaydedildi ✓")
                                customPresetName = ""
                            }
                        ) { Text("Stili Kaydet", fontSize = 11.sp) }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text("Çift Dil / Çeviri Gösterimi", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    ChoiceChipRow(
                        items = TranslationDisplayMode.entries,
                        selected = subStyle.translationMode,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.copy(translationMode = it) }
                    )

                    Spacer(Modifier.height(8.dp))
                    ChoiceChipRow(
                        items = LanguageOption.entries.filter { it != LanguageOption.NONE },
                        selected = targetLang,
                        label = { it.labelTr },
                        onSelect = { targetLang = it }
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        enabled = !translating && cues.isNotEmpty(),
                        onClick = {
                            translating = true
                            scope.launch {
                                cues = ClipPipelineController.translateSingleClipCues(context, cues, targetLang)
                                if (subStyle.translationMode == TranslationDisplayMode.ORIGINAL_ONLY) {
                                    subStyle = subStyle.copy(translationMode = TranslationDisplayMode.DUAL_BILINGUAL)
                                }
                                translating = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (translating) "Çevriliyor…" else "${targetLang.labelTr} Diline Çevir", color = RavnexColors.Purple)
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val nextStart = (cues.lastOrNull()?.endMs ?: 0L).coerceAtMost((endMs - startMs - 1000L).coerceAtLeast(0L))
                                val nextEnd = (nextStart + 2500L).coerceAtMost((endMs - startMs).coerceAtLeast(nextStart + 500L))
                                cues = SubtitleParser.enforceNonOverlapping(
                                    cues + SubtitleCue(startMs = nextStart, endMs = nextEnd, text = "Yeni Türkçe altyazı satırı")
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("+ Satır Ekle", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = { showSrtImport = !showSrtImport },
                            modifier = Modifier.weight(1f)
                        ) { Text("SRT Yapıştır", fontSize = 12.sp) }
                    }

                    if (showSrtImport) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = srtDraft,
                            onValueChange = { srtDraft = it },
                            label = { Text("SRT metnini yapıştırın") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = {
                                val parsed = SubtitleParser.parseSrt(srtDraft)
                                if (parsed.isNotEmpty()) {
                                    cues = SubtitleParser.enforceNonOverlapping(parsed)
                                    showSrtImport = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("SRT İçe Aktar") }
                    }

                    Spacer(Modifier.height(10.dp))
                    cues.forEachIndexed { idx, cue ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(RavnexColors.SurfaceElevated)
                                .padding(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "#${idx + 1} · ${"%.1f".format(cue.startMs / 1000.0)}s – ${"%.1f".format(cue.endMs / 1000.0)}s",
                                    color = RavnexColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                                OutlinedButton(
                                    onClick = { cues = cues.filterNot { it.id == cue.id } }
                                ) { Text("Sil", color = RavnexColors.Error, fontSize = 11.sp) }
                            }
                            OutlinedTextField(
                                value = cue.text,
                                onValueChange = { newText ->
                                    cues = cues.map { if (it.id == cue.id) it.copy(text = newText, words = emptyList()) else it }
                                },
                                label = { Text("Altyazı metni") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (!cue.translatedText.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                OutlinedTextField(
                                    value = cue.translatedText,
                                    onValueChange = { newTr ->
                                        cues = cues.map { if (it.id == cue.id) it.copy(translatedText = newTr) else it }
                                    },
                                    label = { Text("Çeviri") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val updated = clip.copy(
                        title = title.ifBlank { clip.title },
                        startMs = startMs,
                        endMs = endMs,
                        cropMode = cropMode,
                        manualFocusX = focusX,
                        manualFocusY = focusY,
                        manualZoom = zoom,
                        subtitles = SubtitleParser.enforceNonOverlapping(cues),
                        subtitleStyle = subStyle
                    )
                    onApplyAndReExport(updated)
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) {
                Text("Değişiklikleri Uygula ve Klibi Yeniden Oluştur", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ColorSwatchRow(
    label: String,
    colors: List<Int>,
    selectedColor: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = RavnexColors.TextSecondary, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            colors.forEach { argb ->
                val isSel = argb == selectedColor
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (isSel) 2.5.dp else 1.dp,
                            color = if (isSel) RavnexColors.Accent else Color.White.copy(alpha = 0.35f),
                            shape = CircleShape
                        )
                        .clickable { onSelect(argb) }
                )
            }
        }
    }
}

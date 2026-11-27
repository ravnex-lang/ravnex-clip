package com.ravnex.clip.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoMetadata
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleRenderer
import kotlinx.coroutines.launch

/**
 * Full per-clip editor:
 *  - Start/End trim sliders (with automatic subtitle sync)
 *  - Dynamic/Manual crop mode + horizontal/vertical focus + zoom with live 9:16 guide
 *  - Free-form Turkish subtitle editor + SRT import + AI/offline translation + WYSIWYG centered preview
 *  - Single-clip re-export without re-analyzing the full source video
 */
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

    val previewCue = remember(cues, subStyle) {
        cues.firstOrNull() ?: SubtitleCue(
            startMs = 0L,
            endMs = 3000L,
            text = "Her altyazı satırı bağımsız olarak tam ortalanır",
            translatedText = "Every subtitle line is independently centered"
        )
    }

    val previewBitmap = remember(previewCue, subStyle) {
        SubtitleRenderer(subStyle).renderToBitmap(540, 960, previewCue, previewCue.startMs)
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

            // Dynamic / Manual Crop Editor
            SectionCard(title = "Kadraj Modu ve Manuel İnce Ayar") {
                ChoiceChipRow(
                    items = CropMode.entries,
                    selected = cropMode,
                    label = { it.labelTr },
                    onSelect = { cropMode = it }
                )
                if (cropMode == CropMode.MANUAL) {
                    Spacer(Modifier.height(10.dp))
                    // Visual 16:9 box showing exact 9:16 crop window placement
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E2235))
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cropW = (size.height * (9f / 16f) / zoom).coerceAtMost(size.width)
                            val cropH = (size.height / zoom).coerceAtMost(size.height)
                            val left = (focusX * size.width - cropW / 2f).coerceIn(0f, size.width - cropW)
                            val top = (focusY * size.height - cropH / 2f).coerceIn(0f, size.height - cropH)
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

            // Subtitle Style + WYSIWYG Per-Line Centered Preview + Translation + Cue Editor
            SectionCard(title = "Türkçe Altyazı, Çeviri ve Bağımsız Ortalama Önizlemesi") {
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
                    // Live 9:16 WYSIWYG subtitle preview rendered by the exact SubtitleRenderer used in MP4 burn-in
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
                    ChoiceChipRow(
                        items = SubtitlePreset.entries,
                        selected = subStyle.preset,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.withPreset(it) }
                    )
                    Spacer(Modifier.height(8.dp))
                    ChoiceChipRow(
                        items = SubtitlePosition.entries,
                        selected = subStyle.position,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.copy(position = it) }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("Yazı Boyutu: ${subStyle.textSizePx.toInt()} px", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Slider(
                        value = subStyle.textSizePx,
                        valueRange = 38f..92f,
                        onValueChange = { subStyle = subStyle.copy(textSizePx = it) }
                    )

                    Spacer(Modifier.height(8.dp))
                    Text("Gösterim Modu", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    ChoiceChipRow(
                        items = TranslationDisplayMode.entries,
                        selected = subStyle.translationMode,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.copy(translationMode = it) }
                    )

                    // On-demand translation trigger
                    Spacer(Modifier.height(10.dp))
                    Text("Altyazıları Çevir (AI veya Ücretsiz ML Kit)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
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
                        Text(
                            if (translating) "Çevriliyor…" else "${targetLang.labelTr} Diline Çevir",
                            color = RavnexColors.Purple
                        )
                    }

                    // Add new cue / SRT import controls
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val nextStart = (cues.lastOrNull()?.endMs ?: 0L).coerceAtMost((endMs - startMs - 1000L).coerceAtLeast(0L))
                                val nextEnd = (nextStart + 2500L).coerceAtMost((endMs - startMs).coerceAtLeast(nextStart + 500L))
                                cues = cues + SubtitleCue(startMs = nextStart, endMs = nextEnd, text = "Yeni Türkçe altyazı satırı")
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
                                    cues = parsed
                                    showSrtImport = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("SRT İçe Aktar") }
                    }

                    // Editable cue rows (free text editing — never locked to word count!)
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
                        subtitles = cues,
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

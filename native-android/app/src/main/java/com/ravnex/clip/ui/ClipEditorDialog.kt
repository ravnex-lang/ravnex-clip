package com.ravnex.clip.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.media.MediaMetadataRetriever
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.layout.ContentScale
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
import com.ravnex.clip.model.SubtitleSizingMode
import com.ravnex.clip.model.TranslationDisplayMode
import com.ravnex.clip.model.VideoMetadata
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleRenderer
import com.ravnex.clip.subtitle.SubtitleStyleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Full V4 per-clip editor:
 *  - Start/End trim sliders (with automatic subtitle sync)
 *  - All 8 Smart Crop modes + manual horizontal/vertical focus + zoom matching the clip's REAL aspect ratio
 *  - All 26 studio subtitle presets (with category filter) + user custom saved presets + Fixed vs Dynamic sizing
 *  - Live WYSIWYG preview over a REAL video frame rendered by the EXACT SubtitleRenderer used in GPU MP4 burn-in
 *  - Free-form Turkish subtitle editor + SRT & WebVTT import + AI/offline translation
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipEditorDialog(
    clip: ClipCandidate,
    source: VideoMetadata,
    globalSubtitles: List<SubtitleCue>,
    onDismiss: () -> Unit,
    onSaveSubtitlesOnly: (ClipCandidate) -> Unit = {},
    onApplyAndReExport: (ClipCandidate) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val styleStore = remember(context) { SubtitleStyleStore(context) }

    val clipW = (clip.exportInfo?.width?.takeIf { it > 0 } ?: clip.outputWidth).coerceAtLeast(320)
    val clipH = (clip.exportInfo?.height?.takeIf { it > 0 } ?: clip.outputHeight).coerceAtLeast(240)
    val clipAspect = (clipW.toFloat() / clipH.toFloat()).coerceIn(0.45f, 2.5f)
    val previewMaxEdge = 640f
    val previewScale = previewMaxEdge / maxOf(clipW, clipH).toFloat()
    val previewW = (clipW * previewScale).roundToInt().coerceAtLeast(240)
    val previewH = (clipH * previewScale).roundToInt().coerceAtLeast(180)

    var title by remember(clip.id) { mutableStateOf(clip.title) }
    var customPartLabel by remember(clip.id) { mutableStateOf(clip.customPartLabel ?: clip.resolvedPartLabel ?: "") }
    var burnPartBadge by remember(clip.id) { mutableStateOf(clip.burnPartBadgeOnVideo) }
    var startMs by remember(clip.id) { mutableLongStateOf(clip.startMs) }
    var endMs by remember(clip.id) { mutableLongStateOf(clip.endMs) }
    var cropMode by remember(clip.id) { mutableStateOf(clip.cropMode) }
    var focusX by remember(clip.id) { mutableFloatStateOf(clip.manualFocusX) }
    var focusY by remember(clip.id) { mutableFloatStateOf(clip.manualFocusY) }
    var zoom by remember(clip.id) { mutableFloatStateOf(clip.manualZoom) }
    var subStyle by remember(clip.id) { mutableStateOf(clip.subtitleStyle) }
    var baseCues by remember(clip.id) { mutableStateOf(clip.subtitles) }
    var timingOffsetMs by remember(clip.id) { mutableLongStateOf(clip.subtitleTimingOffsetMs) }
    var cues by remember(clip.id) { mutableStateOf(clip.subtitles) }
    var translating by remember { mutableStateOf(false) }
    var regeneratingSubs by remember { mutableStateOf(false) }
    var regenStatusNote by remember { mutableStateOf<String?>(null) }
    var targetLang by remember { mutableStateOf(LanguageOption.ENGLISH) }
    var srtDraft by remember { mutableStateOf("") }
    var showSrtImport by remember { mutableStateOf(false) }
    var customPresetName by remember { mutableStateOf("") }
    var savedPresets by remember { mutableStateOf(styleStore.listCustomPresets()) }
    var selectedCategory by remember { mutableStateOf("Tümü") }
    var backdropFrame by remember(clip.id) { mutableStateOf<Bitmap?>(null) }
    var backdropIsFromSource by remember(clip.id) { mutableStateOf(false) }

    // Extract a real video frame: use source frame when Manual crop is active or clip not yet exported,
    // so dragging manual focus/zoom gives exact 1:1 crop geometry parity with the rendered MP4!
    LaunchedEffect(clip.id, clip.outputFile?.absolutePath, source.localFilePath, startMs, cropMode) {
        val useSource = cropMode == CropMode.MANUAL || clip.outputFile?.exists() != true
        backdropIsFromSource = useSource
        backdropFrame = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                val targetPath = if (useSource) source.localFilePath else clip.outputFile!!.absolutePath
                retriever.setDataSource(targetPath)
                val sampleUs = if (useSource) (startMs + 800L) * 1000L else 1_200_000L
                retriever.getFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    val croppedBackdrop = remember(backdropFrame, backdropIsFromSource, focusX, focusY, zoom, clipAspect) {
        val bg = backdropFrame ?: return@remember null
        if (!backdropIsFromSource || bg.width <= 4 || bg.height <= 4) return@remember bg
        val rect = com.ravnex.clip.crop.CropTrackMath.toNormalizedCropRect(
            srcDisplayW = bg.width,
            srcDisplayH = bg.height,
            focusX = focusX,
            focusY = focusY,
            zoom = zoom,
            targetAspect = clipAspect
        )
        val x = (rect.left * bg.width).roundToInt().coerceIn(0, (bg.width - 2).coerceAtLeast(0))
        val y = (rect.top * bg.height).roundToInt().coerceIn(0, (bg.height - 2).coerceAtLeast(0))
        val w = (rect.width * bg.width).roundToInt().coerceIn(2, (bg.width - x).coerceAtLeast(1))
        val h = (rect.height * bg.height).roundToInt().coerceIn(2, (bg.height - y).coerceAtLeast(1))
        runCatching { Bitmap.createBitmap(bg, x, y, w, h) }.getOrDefault(bg)
    }

    val previewCue = remember(cues, subStyle, previewW, previewH) {
        val baseRaw = cues.firstOrNull() ?: SubtitleCue(
            startMs = 0L,
            endMs = 3000L,
            text = "Her altyazı satırı piksel genişliğine göre bağımsız ortalanır",
            translatedText = "Every subtitle line is centered by pixel width"
        )
        val rawWithWords = if (baseRaw.words.isEmpty()) {
            val tokens = baseRaw.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val step = ((baseRaw.endMs - baseRaw.startMs).coerceAtLeast(600L) / tokens.size.coerceAtLeast(1)).coerceAtLeast(120L)
            baseRaw.copy(
                words = tokens.mapIndexed { idx, w ->
                    com.ravnex.clip.model.SubtitleWord(w, baseRaw.startMs + idx * step, baseRaw.startMs + (idx + 1) * step)
                }
            )
        } else baseRaw
        SubtitleRenderer(subStyle).prepareCuesForCanvas(listOf(rawWithWords), previewW, previewH).firstOrNull() ?: rawWithWords
    }

    val previewBadgeLabel = if (burnPartBadge) customPartLabel.trim().ifBlank { clip.resolvedPartLabel } else null
    val previewBitmap = remember(previewCue, subStyle, previewW, previewH, previewBadgeLabel) {
        val sampleMs = previewCue.words.getOrNull(previewCue.words.size / 2)?.let { (it.startMs + it.endMs) / 2L }
            ?: (previewCue.startMs + 250L)
        SubtitleRenderer(subStyle).renderToBitmap(
            width = previewW,
            height = previewH,
            cue = if (subStyle.enabled) previewCue else null,
            clipTimeMs = sampleMs,
            partBadgeLabel = previewBadgeLabel
        )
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${clip.resolvedPartLabel?.let { "$it · " } ?: ""}Klip ${clip.index} Düzenleyici (${clip.aspectRatio.shortLabel})",
                        color = RavnexColors.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text("${clipW}×${clipH} gerçek oran önizlemesi", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // Title & Trim Boundaries
            SectionCard(title = "Başlık, Bölüm Etiketi ve Zaman Sınırları") {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Klip Başlığı") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (clip.partNumber != null || customPartLabel.isNotBlank() || burnPartBadge) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customPartLabel,
                        onValueChange = { customPartLabel = it.take(24) },
                        label = { Text("Seri / Part Etiketi (örn: Part 1, Bölüm 1)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Part Etiketini Videoya Yak", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                        Switch(checked = burnPartBadge, onCheckedChange = { burnPartBadge = it })
                    }
                    if (burnPartBadge) {
                        Spacer(Modifier.height(4.dp))
                        Text("Part Etiketi Konumu (Üst altyazıyla çakışmayı otomatik önler)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                        Spacer(Modifier.height(4.dp))
                        ChoiceChipRow(
                            items = com.ravnex.clip.model.PartBadgePosition.entries,
                            selected = subStyle.partBadgePosition,
                            label = { it.labelTr },
                            onSelect = { pos -> subStyle = subStyle.copy(partBadgePosition = pos) }
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("Part Etiketi Boyutu: ${"%.2f".format(subStyle.partBadgeSizeScale)}x", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                        Slider(
                            value = subStyle.partBadgeSizeScale.coerceIn(0.75f, 1.45f),
                            valueRange = 0.75f..1.45f,
                            onValueChange = { sc -> subStyle = subStyle.copy(partBadgeSizeScale = sc) }
                        )
                        ColorSwatchRow("Etiket Metin", textColorChoices.take(4), subStyle.partBadgeTextColor) {
                            subStyle = subStyle.copy(partBadgeTextColor = it)
                        }
                        Spacer(Modifier.height(4.dp))
                        ColorSwatchRow("Etiket Arka Plan", bgColorChoices.take(4), subStyle.partBadgeBgColor) {
                            subStyle = subStyle.copy(partBadgeBgColor = it)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                val maxDur = source.durationMs.coerceAtLeast(2000L).toFloat()
                val minGapMs = minOf(2000L, source.durationMs.coerceAtLeast(500L))
                Text(
                    "Başlangıç: ${formatMs(startMs)}   ·   Bitiş: ${formatMs(endMs)}   ·   Süre: ${"%.1f".format((endMs - startMs) / 1000.0)} sn",
                    color = RavnexColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text("Başlangıç Noktası", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                val startMaxBound = (endMs - minGapMs).coerceAtLeast(0L).toFloat()
                val startRangeMax = (source.durationMs - minGapMs).coerceAtLeast(1000L).toFloat()
                Slider(
                    value = startMs.toFloat().coerceIn(0f, startMaxBound.coerceAtLeast(0f)),
                    valueRange = 0f..startRangeMax,
                    onValueChange = { v ->
                        val nextStart = v.toLong().coerceIn(0L, (endMs - minGapMs).coerceAtLeast(0L))
                        startMs = nextStart
                        if (globalSubtitles.isNotEmpty()) {
                            val fresh = SubtitleParser.sliceForClip(globalSubtitles, startMs, endMs)
                            baseCues = fresh
                            cues = com.ravnex.clip.subtitle.SubtitleTimingEngine.applyManualTimingOffset(
                                fresh,
                                timingOffsetMs,
                                (endMs - startMs).coerceAtLeast(1000L)
                            )
                        }
                    },
                    colors = SliderDefaults.colors(thumbColor = RavnexColors.Accent, activeTrackColor = RavnexColors.Accent)
                )
                Text("Bitiş Noktası", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                val endMinBound = (startMs + minGapMs).coerceAtMost(maxDur.toLong()).toFloat()
                val endRangeMin = minOf(minGapMs.toFloat(), maxDur - 1f).coerceAtLeast(0f)
                Slider(
                    value = endMs.toFloat().coerceIn(endMinBound, maxOf(endMinBound, maxDur)),
                    valueRange = endRangeMin..maxOf(endRangeMin + 1f, maxDur),
                    onValueChange = { v ->
                        val nextEnd = v.toLong().coerceIn((startMs + minGapMs).coerceAtMost(maxDur.toLong()), maxDur.toLong())
                        endMs = nextEnd
                        if (globalSubtitles.isNotEmpty()) {
                            val fresh = SubtitleParser.sliceForClip(globalSubtitles, startMs, endMs)
                            baseCues = fresh
                            cues = com.ravnex.clip.subtitle.SubtitleTimingEngine.applyManualTimingOffset(
                                fresh,
                                timingOffsetMs,
                                (endMs - startMs).coerceAtLeast(1000L)
                            )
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
                val editorPolicyConflict = com.ravnex.clip.director.LayoutPolicy.describeConflictWarningTr(
                    cropMode,
                    ClipPipelineController.state.value.config.cropSettings
                )
                if (editorPolicyConflict != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "⚠ $editorPolicyConflict",
                        color = RavnexColors.Warning,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (cropMode == CropMode.MANUAL) {
                    Spacer(Modifier.height(10.dp))
                    val srcAspect = (source.displayWidth.toFloat() / source.displayHeight.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.5f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(srcAspect)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E2235))
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val rect = com.ravnex.clip.crop.CropTrackMath.toNormalizedCropRect(
                                srcDisplayW = source.displayWidth,
                                srcDisplayH = source.displayHeight,
                                focusX = focusX,
                                focusY = focusY,
                                zoom = zoom,
                                targetAspect = clipAspect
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

            // Subtitle Styler (4 Output Modes + Real-Frame WYSIWYG Preview + Custom Preset Save + Cue Editor)
            SectionCard(title = "Profesyonel Altyazı Motoru (Önizleme = Gerçek MP4)") {
                Text("Altyazı Çıktı Modu", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                ChoiceChipRow(
                    items = com.ravnex.clip.model.SubtitleOutputMode.entries,
                    selected = subStyle.outputMode,
                    label = { it.labelTr },
                    onSelect = { mode -> subStyle = subStyle.withOutputMode(mode) }
                )
                Spacer(Modifier.height(3.dp))
                Text(subStyle.outputMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                if (subStyle.enabled || burnPartBadge) {
                    Spacer(Modifier.height(8.dp))
                    val previewWidthFrac = when {
                        clipAspect < 0.70f -> 0.56f
                        clipAspect < 0.95f -> 0.68f
                        clipAspect < 1.15f -> 0.78f
                        else -> 1.0f
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(previewWidthFrac)
                            .aspectRatio(clipAspect)
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF181C2B))
                    ) {
                        croppedBackdrop?.let { bg ->
                            Image(
                                bitmap = bg.asImageBitmap(),
                                contentDescription = "Video Karesi",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Image(
                            bitmap = previewBitmap.asImageBitmap(),
                            contentDescription = "Altyazı Önizleme",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                if (subStyle.enabled) {
                    Spacer(Modifier.height(10.dp))
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_sizing_title), color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    ChoiceChipRow(
                        items = SubtitleSizingMode.entries,
                        selected = subStyle.sizingMode,
                        label = { it.labelTr },
                        onSelect = { subStyle = subStyle.copy(sizingMode = it) }
                    )
                    Text(subStyle.sizingMode.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

                    Spacer(Modifier.height(12.dp))
                    SubtitlePresetStudioSelector(
                        selectedCategory = selectedCategory,
                        onSelectCategory = { selectedCategory = it },
                        selectedPreset = subStyle.preset,
                        onSelectPreset = { subStyle = subStyle.withPreset(it) }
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

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Aktif Kelime Kutusu (Pill Vurgu)", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                        Switch(
                            checked = subStyle.highlightBoxActiveWord,
                            onCheckedChange = { subStyle = subStyle.copy(highlightBoxActiveWord = it, wordHighlightAnimation = it || subStyle.wordHighlightAnimation) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Konuşmacı Renk Kodlaması", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                            Text("Yalnızca gerçek konuşmacı etiketi varsa uygulanır.", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                        }
                        Switch(
                            checked = subStyle.speakerColorCoding,
                            onCheckedChange = { subStyle = subStyle.copy(speakerColorCoding = it) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Kaynak Gömülü Altyazısından Kaçın", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                            Text("Kaynakta yakılı yazı varsa silinmez; yeni altyazı boş banda kaydırılır (manuel Y kilitli kalır).", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                        }
                        Switch(
                            checked = subStyle.avoidEmbeddedSubtitles,
                            onCheckedChange = { subStyle = subStyle.copy(avoidEmbeddedSubtitles = it) }
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Text("Konum ve Maksimum Satır", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    val posLabels = mapOf(
                        SubtitlePosition.TOP to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_top),
                        SubtitlePosition.MIDDLE to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_middle),
                        SubtitlePosition.BOTTOM to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_bottom),
                        SubtitlePosition.LOWER_BOTTOM to com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.sub_pos_lower_bottom)
                    )
                    ChoiceChipRow(
                        items = SubtitlePosition.entries,
                        selected = subStyle.position,
                        label = { pos -> posLabels[pos] ?: pos.labelTr },
                        onSelect = {
                            subStyle = subStyle.copy(
                                position = it,
                                customVerticalY = null,
                                explicitPositionLock = (it == SubtitlePosition.LOWER_BOTTOM)
                            )
                        }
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
                    Text("Yazı Boyutu: ${subStyle.textSizePx.toInt()} px (1080p kısa kenar ref.)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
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
                        value = curY.coerceIn(0.10f, 0.90f),
                        valueRange = 0.10f..0.90f,
                        onValueChange = { subStyle = subStyle.copy(customVerticalY = it) }
                    )
                    Slider(
                        value = subStyle.horizontalOffsetFraction,
                        valueRange = -0.15f..0.15f,
                        onValueChange = { subStyle = subStyle.copy(horizontalOffsetFraction = it) }
                    )

                    // V4.9 §03: Manual Subtitle Timing Offset (±100 ms steps + Reset)
                    Spacer(Modifier.height(10.dp))
                    val offsetSign = if (timingOffsetMs > 0L) "+" else ""
                    Text(
                        "Altyazı Zamanlama İnce Ayarı: ${offsetSign}${timingOffsetMs} ms (0 = Otomatik)",
                        color = RavnexColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Altyazı sesten biraz erken geliyorsa +100 ms, geç geliyorsa -100 ms kaydırın.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 10.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    fun applyOffsetDelta(newOffset: Long) {
                        val clamped = newOffset.coerceIn(-2000L, 2000L)
                        timingOffsetMs = clamped
                        cues = com.ravnex.clip.subtitle.SubtitleTimingEngine.applyManualTimingOffset(
                            cues = baseCues,
                            offsetMs = clamped,
                            clipDurationMs = (endMs - startMs).coerceAtLeast(1000L)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { applyOffsetDelta(timingOffsetMs - 100L) }, modifier = Modifier.weight(1f)) {
                            Text("-100 ms", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { applyOffsetDelta(0L) }, modifier = Modifier.weight(1f)) {
                            Text("Sıfırla", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { applyOffsetDelta(timingOffsetMs + 100L) }, modifier = Modifier.weight(1f)) {
                            Text("+100 ms", fontSize = 11.sp)
                        }
                    }
                    Slider(
                        value = timingOffsetMs.toFloat(),
                        valueRange = -2000f..2000f,
                        steps = 39,
                        onValueChange = { v -> applyOffsetDelta(((v / 100f).roundToInt() * 100L)) }
                    )

                    // V4.9 §02e / §03: Single-clip subtitle regeneration (NO highlight or crop re-analysis!)
                    Spacer(Modifier.height(8.dp))
                    Text("Yalnız Bu Klibin Altyazısını Yenile (Kadraj/Seçim Değişmez)", color = RavnexColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            enabled = !regeneratingSubs && globalSubtitles.isNotEmpty(),
                            onClick = {
                                regeneratingSubs = true
                                regenStatusNote = "Ham transkriptten yeniden oluşturuluyor…"
                                scope.launch {
                                    val draftClip = clip.copy(startMs = startMs, endMs = endMs, subtitleStyle = subStyle)
                                    val (fresh, note) = ClipPipelineController.regenerateSubtitlesForClip(
                                        context = context,
                                        clip = draftClip,
                                        source = source,
                                        reTranscribeFromAudio = false
                                    ) { st -> regenStatusNote = st }
                                    baseCues = fresh
                                    timingOffsetMs = 0L
                                    cues = fresh
                                    regenStatusNote = note
                                    regeneratingSubs = false
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Ham Metinden Yenile", fontSize = 11.sp) }
                        OutlinedButton(
                            enabled = !regeneratingSubs,
                            onClick = {
                                regeneratingSubs = true
                                regenStatusNote = "Tek klip sesi yeniden yazıya dökülüyor…"
                                scope.launch {
                                    val draftClip = clip.copy(startMs = startMs, endMs = endMs, subtitleStyle = subStyle)
                                    val (fresh, note) = ClipPipelineController.regenerateSubtitlesForClip(
                                        context = context,
                                        clip = draftClip,
                                        source = source,
                                        reTranscribeFromAudio = true
                                    ) { st -> regenStatusNote = st }
                                    baseCues = fresh
                                    timingOffsetMs = 0L
                                    cues = fresh
                                    regenStatusNote = note
                                    regeneratingSubs = false
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Sesi Tekrar Çöz (ASR)", fontSize = 11.sp) }
                    }
                    regenStatusNote?.let { note ->
                        Spacer(Modifier.height(4.dp))
                        Text(note, color = RavnexColors.Accent, fontSize = 11.sp)
                    }

                    // Save custom preset
                    Spacer(Modifier.height(8.dp))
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
                    Text("Hedef Çeviri Dili (Yalnızca Hedef Dil veya Çift Dil İçin)", color = RavnexColors.TextSecondary, fontSize = 12.sp)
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
                                val translated = ClipPipelineController.translateSingleClipCues(context, cues, targetLang)
                                baseCues = translated
                                cues = translated
                                if (subStyle.translationMode == TranslationDisplayMode.ORIGINAL_ONLY) {
                                    subStyle = subStyle.copy(translationMode = TranslationDisplayMode.TRANSLATED_ONLY)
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
                                val nextList = SubtitleParser.enforceNonOverlapping(
                                    cues + SubtitleCue(startMs = nextStart, endMs = nextEnd, text = "Yeni Türkçe altyazı satırı")
                                )
                                baseCues = nextList
                                cues = nextList
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("+ Satır Ekle", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = { showSrtImport = !showSrtImport },
                            modifier = Modifier.weight(1f)
                        ) { Text("SRT / VTT Yapıştır", fontSize = 12.sp) }
                    }

                    if (showSrtImport) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = srtDraft,
                            onValueChange = { srtDraft = it },
                            label = { Text("SRT veya WebVTT (.vtt) metnini yapıştırın") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = {
                                val parsed = if (srtDraft.trimStart().startsWith("WEBVTT", ignoreCase = true)) {
                                    SubtitleParser.parseVtt(srtDraft)
                                } else {
                                    SubtitleParser.parseSrt(srtDraft)
                                }
                                if (parsed.isNotEmpty()) {
                                    val clean = SubtitleParser.enforceNonOverlapping(parsed)
                                    baseCues = clean
                                    timingOffsetMs = 0L
                                    cues = clean
                                    showSrtImport = false
                                    ClipPipelineController.postToast("${parsed.size} altyazı satırı içe aktarıldı ✓")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("SRT / VTT İçe Aktar") }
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
                                    onClick = {
                                        val nextList = cues.filterNot { it.id == cue.id }
                                        baseCues = nextList
                                        cues = nextList
                                    }
                                ) { Text("Sil", color = RavnexColors.Error, fontSize = 11.sp) }
                            }
                            OutlinedTextField(
                                value = cue.text,
                                onValueChange = { newText ->
                                    val nextList = cues.map { if (it.id == cue.id) it.copy(text = newText, words = emptyList()) else it }
                                    baseCues = nextList
                                    cues = nextList
                                },
                                label = { Text("Altyazı metni") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (!cue.translatedText.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                OutlinedTextField(
                                    value = cue.translatedText,
                                    onValueChange = { newTr ->
                                        val nextList = cues.map { if (it.id == cue.id) it.copy(translatedText = newTr) else it }
                                        baseCues = nextList
                                        cues = nextList
                                    },
                                    label = { Text("Çeviri") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            // V4.9 / V4.9+ §11: Opt-in Personal Watermark & Brand Studio (default OFF — live WYSIWYG preview above!)
            SectionCard(title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.personal_watermark_title)) {
                val wm = subStyle.personalWatermark
                var showWatermarkStudio by remember { mutableStateOf(false) }
                if (showWatermarkStudio) {
                    val wmPreviewPath = clip.outputFile?.takeIf { it.exists() }?.absolutePath ?: source.localFilePath
                    val wmPreviewDur = if (clip.outputFile?.exists() == true) clip.durationMs else source.durationMs
                    WatermarkStudioDialog(
                        initialStyle = subStyle,
                        hasActivePartBadge = burnPartBadge && !previewBadgeLabel.isNullOrBlank(),
                        previewBackground = null,
                        sourceVideoPath = wmPreviewPath,
                        sourceDurationMs = wmPreviewDur,
                        aspectRatio = clip.aspectRatio.ratioW.toFloat() / clip.aspectRatio.ratioH.toFloat().coerceAtLeast(1f),
                        onApply = { updatedWm -> subStyle = subStyle.copy(personalWatermark = updatedWm) },
                        onDismiss = { showWatermarkStudio = false }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Kişisel Filigranı Etkinleştir", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.personal_watermark_desc), color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    }
                    Switch(
                        checked = wm.enabled,
                        onCheckedChange = { on -> subStyle = subStyle.copy(personalWatermark = wm.copy(enabled = on)) }
                    )
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { showWatermarkStudio = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Gelişmiş Filigran & PNG Logo Stüdyosu (Sürükle-Bırak)", fontSize = 11.sp, color = RavnexColors.Purple)
                }
                if (wm.enabled) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = wm.text,
                        onValueChange = { txt ->
                            val cleaned = txt.replace("\n", " ").take(com.ravnex.clip.model.PersonalWatermarkConfig.MAX_TEXT_LENGTH)
                            subStyle = subStyle.copy(personalWatermark = wm.copy(text = cleaned))
                        },
                        label = { Text("Filigran Metni (örn: @kanaladiniz · maks. 32 karakter)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    ChoiceChipRow(
                        items = com.ravnex.clip.model.WatermarkCorner.entries,
                        selected = wm.corner,
                        label = { it.labelTr },
                        onSelect = { corner -> subStyle = subStyle.copy(personalWatermark = wm.copy(corner = corner, anchor9 = com.ravnex.clip.model.WatermarkAnchor9.fromCorner(corner), useCustomPosition = false)) }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Saydamlık: %${(wm.opacity * 100f).toInt()} · Boyut: ${"%.2f".format(wm.sizeScale)}x", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(
                        value = wm.opacity.coerceIn(0f, 1f),
                        valueRange = 0f..1f,
                        onValueChange = { op -> subStyle = subStyle.copy(personalWatermark = wm.copy(opacity = op)) }
                    )
                    Slider(
                        value = wm.sizeScale.coerceIn(0.65f, 1.60f),
                        valueRange = 0.65f..1.60f,
                        onValueChange = { sc -> subStyle = subStyle.copy(personalWatermark = wm.copy(sizeScale = sc)) }
                    )
                    ColorSwatchRow("Filigran Rengi", listOf(AndroidColor.WHITE, AndroidColor.rgb(215, 224, 238), AndroidColor.BLACK), wm.colorArgb) {
                        subStyle = subStyle.copy(personalWatermark = wm.copy(colorArgb = it))
                    }
                }
            }

            fun buildUpdatedClip(): ClipCandidate {
                val (safeStart, safeEnd) = com.ravnex.clip.director.ClipBoundaryValidator.clampManualTrim(
                    startMs = startMs,
                    endMs = endMs,
                    sourceDurationMs = source.durationMs
                )
                return clip.copy(
                    title = title.ifBlank { clip.title },
                    startMs = safeStart,
                    endMs = safeEnd,
                    cropMode = cropMode,
                    manualFocusX = focusX,
                    manualFocusY = focusY,
                    manualZoom = zoom,
                    subtitles = SubtitleParser.enforceNonOverlapping(cues, maxEndMs = (safeEnd - safeStart).coerceAtLeast(500L)),
                    subtitleStyle = subStyle,
                    subtitleTimingOffsetMs = timingOffsetMs,
                    customPartLabel = customPartLabel.trim().ifBlank { null },
                    burnPartBadgeOnVideo = burnPartBadge
                )
            }

            OutlinedButton(
                onClick = { onSaveSubtitlesOnly(buildUpdatedClip()) },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Yalnız Altyazıyı Kaydet (SRT/VTT · Video Render Yok)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = { onApplyAndReExport(buildUpdatedClip()) },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) {
                Text("Değişiklikleri Uygula ve Klibi Yeniden Oluştur (MP4)", fontWeight = FontWeight.Bold)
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

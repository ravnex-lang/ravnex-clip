package com.ravnex.clip.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ravnex.clip.brand.BrandProfileStore
import com.ravnex.clip.model.PersonalWatermarkConfig
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleFontFamily
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.WatermarkAnchor9
import com.ravnex.clip.model.WatermarkContentType
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleRenderer
import com.ravnex.clip.subtitle.WatermarkLogoStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/**
 * V4.9.2 Interactive Watermark & Brand Studio Dialog (A08 / §11):
 *  - Live WYSIWYG overlay preview rendered by the EXACT production [SubtitleRenderer] used in GPU export!
 *  - Automatically decodes a REAL video frame from [sourceVideoPath] (with timeline scrubber) when available!
 *  - Magnetic center/safe-margin snap guides (editor-only; NEVER burned into exported MP4!).
 *  - Drag directly on preview OR fine-tune with X%/Y% sliders OR 9-point grid.
 *  - Works 100% independently even when Subtitles are OFF!
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatermarkStudioDialog(
    initialStyle: SubtitleStyle,
    hasActivePartBadge: Boolean = false,
    previewBackground: Bitmap? = null,
    sourceVideoPath: String? = null,
    sourceDurationMs: Long = 0L,
    aspectRatio: Float = 9f / 16f,
    onApply: (PersonalWatermarkConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var wm by remember { mutableStateOf(initialStyle.personalWatermark) }
    var showSafeGuides by remember { mutableStateOf(true) }
    var snapToGuides by remember { mutableStateOf(true) }
    var previewSize by remember { mutableStateOf(IntSize(1, 1)) }
    var profiles by remember { mutableStateOf(BrandProfileStore.loadAll(context).first) }
    var activeProfileId by remember { mutableStateOf(BrandProfileStore.loadAll(context).second) }
    var logoImportStatus by remember { mutableStateOf<String?>(null) }

    // V4.9.2 A08: Real source video frame preview + timeline scrubber (zero black placeholder when source is loaded!)
    val validSourcePath = remember(sourceVideoPath) {
        sourceVideoPath?.takeIf { it.isNotBlank() && File(it).isFile }
    }
    val effectiveDurationMs = remember(sourceDurationMs) { sourceDurationMs.coerceAtLeast(0L) }
    var frameScrubMs by remember(validSourcePath, effectiveDurationMs) {
        mutableLongStateOf(if (effectiveDurationMs > 0L) (effectiveDurationMs * 0.15).toLong() else 1_000L)
    }
    var extractedVideoFrame by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(validSourcePath, frameScrubMs, previewBackground) {
        if (previewBackground != null || validSourcePath == null) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(validSourcePath)
                val tsUs = frameScrubMs.coerceAtLeast(0L) * 1000L
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    r.getScaledFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
                        ?: r.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else {
                    r.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { r.release() }
            }
        }
        val old = extractedVideoFrame
        extractedVideoFrame = decoded
        if (old != null && old !== decoded && !old.isRecycled) {
            runCatching { old.recycle() }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            extractedVideoFrame?.let { b -> if (!b.isRecycled) runCatching { b.recycle() } }
            extractedVideoFrame = null
        }
    }
    val effectiveBgBitmap = previewBackground ?: extractedVideoFrame

    val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val res = WatermarkLogoStorage.importPngLogoFromUri(context, uri)
            res.onSuccess { file ->
                wm = wm.copy(
                    enabled = true,
                    logoFilePath = file.absolutePath,
                    contentType = if (wm.contentType == WatermarkContentType.TEXT) WatermarkContentType.LOGO else wm.contentType
                )
                logoImportStatus = "PNG logo güvenli kopyalandı: ${file.name} ✓"
            }.onFailure { err ->
                logoImportStatus = err.message ?: "PNG logo yüklenemedi."
            }
        }
    }

    val previewStyle = remember(initialStyle, wm) { initialStyle.copy(personalWatermark = wm) }
    val previewW = if (aspectRatio < 1f) 540 else 960
    val previewH = (previewW / aspectRatio.coerceIn(0.45f, 2.2f)).toInt().coerceAtLeast(360)

    val overlayBitmap = remember(previewStyle, hasActivePartBadge, previewW, previewH) {
        val sampleCue = if (previewStyle.enabled) {
            SubtitleCue(startMs = 0L, endMs = 4_000L, text = "Altyazı güvenli alan önizlemesi")
        } else null
        SubtitleRenderer(previewStyle).renderToBitmap(
            width = previewW,
            height = previewH,
            cue = sampleCue,
            clipTimeMs = 1_500L,
            partBadgeLabel = if (hasActivePartBadge) "PART 1" else null,
            clipDurationMs = 30_000L
        )
    }

    val wmRectNorm = remember(previewStyle, hasActivePartBadge, previewW, previewH) {
        SubtitleLayoutMath.computePersonalWatermarkRect(
            canvasW = previewW.toFloat(),
            canvasH = previewH.toFloat(),
            textWidthPx = previewW * 0.28f,
            textHeightPx = previewH * 0.05f,
            style = previewStyle,
            hasActivePartBadge = hasActivePartBadge
        )
    }
    val collisionWarnings = remember(wmRectNorm, previewStyle, hasActivePartBadge) {
        SubtitleLayoutMath.detectWatermarkCollisions(wmRectNorm, previewStyle, hasActivePartBadge)
    }

    val snappedCenterX = wm.useCustomPosition && abs(wm.customNormX - 0.50f) < 0.015f
    val snappedCenterY = wm.useCustomPosition && abs(wm.customNormY - 0.50f) < 0.015f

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
                    Text("Marka & Filigran Stüdyosu", color = RavnexColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (effectiveBgBitmap != null) "Gerçek video karesi canlı önizleme · Altyazı kapalıyken de bağımsız çalışır"
                        else "Varsayılan KAPALI · Sürükle-bırak konum · PNG Logo · 9 Nokta · WYSIWYG",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // Live Interactive WYSIWYG Drag Canvas (with magnetic center & safe-zone snap!)
            val boxWidthFrac = if (aspectRatio < 0.8f) 0.56f else 1.0f
            Box(
                modifier = Modifier
                    .fillMaxWidth(boxWidthFrac)
                    .aspectRatio(aspectRatio.coerceIn(0.45f, 2.2f))
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF101426))
                    .onSizeChanged { previewSize = it }
                    .pointerInput(snapToGuides) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val pw = previewSize.width.coerceAtLeast(1).toFloat()
                            val ph = previewSize.height.coerceAtLeast(1).toFloat()
                            val baseX = if (wm.useCustomPosition) wm.customNormX else wm.effectiveAnchor9.normX
                            val baseY = if (wm.useCustomPosition) wm.customNormY else wm.effectiveAnchor9.normY
                            var nextX = (baseX + dragAmount.x / pw).coerceIn(0.04f, 0.96f)
                            var nextY = (baseY + dragAmount.y / ph).coerceIn(0.04f, 0.96f)
                            if (snapToGuides) {
                                if (abs(nextX - 0.50f) < 0.022f) nextX = 0.50f
                                if (abs(nextY - 0.50f) < 0.022f) nextY = 0.50f
                                if (abs(nextX - 0.08f) < 0.018f) nextX = 0.08f
                                if (abs(nextX - 0.92f) < 0.018f) nextX = 0.92f
                            }
                            wm = wm.copy(
                                enabled = true,
                                useCustomPosition = true,
                                customNormX = nextX,
                                customNormY = nextY
                            )
                        }
                    }
            ) {
                if (effectiveBgBitmap != null) {
                    Image(
                        bitmap = effectiveBgBitmap.asImageBitmap(),
                        contentDescription = "Video Karesi",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Image(
                    bitmap = overlayBitmap.asImageBitmap(),
                    contentDescription = "Filigran Önizleme",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
                if (showSafeGuides) {
                    // Editor-only guide lines & magnetic center snap crosshairs (NEVER burned into exported MP4!)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        drawRect(
                            color = Color(0x883DDC84),
                            topLeft = Offset(size.width * 0.06f, size.height * 0.08f),
                            size = Size(size.width * 0.88f, size.height * 0.78f),
                            style = Stroke(width = 2f, pathEffect = dash)
                        )
                        if (snappedCenterX) {
                            drawLine(
                                color = Color(0xCC38BDF8),
                                start = Offset(size.width * 0.5f, 0f),
                                end = Offset(size.width * 0.5f, size.height),
                                strokeWidth = 2.5f
                            )
                        }
                        if (snappedCenterY) {
                            drawLine(
                                color = Color(0xCC38BDF8),
                                start = Offset(0f, size.height * 0.5f),
                                end = Offset(size.width, size.height * 0.5f),
                                strokeWidth = 2.5f
                            )
                        }
                        if (wm.isEffectivelyActive && wm.useCustomPosition) {
                            drawCircle(
                                color = RavnexColors.Accent,
                                radius = 9f,
                                center = Offset(wm.customNormX * size.width, wm.customNormY * size.height),
                                style = Stroke(width = 2.5f)
                            )
                        }
                    }
                }
            }

            if (validSourcePath != null && effectiveDurationMs > 1_000L && previewBackground == null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Önizleme Video Karesi Zamanı: ${formatMs(frameScrubMs)} / ${formatMs(effectiveDurationMs)}",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    Slider(
                        value = frameScrubMs.toFloat().coerceIn(0f, effectiveDurationMs.toFloat()),
                        valueRange = 0f..effectiveDurationMs.toFloat(),
                        onValueChange = { frameScrubMs = it.toLong() }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Önizleme üzerinde sürükleyin · Kılavuzlar MP4'e yazılmaz", color = RavnexColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Mıknatıs", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    Switch(checked = snapToGuides, onCheckedChange = { snapToGuides = it })
                    Text("Kılavuz", color = RavnexColors.TextSecondary, fontSize = 10.sp)
                    Switch(checked = showSafeGuides, onCheckedChange = { showSafeGuides = it })
                }
            }

            if (collisionWarnings.isNotEmpty()) {
                SectionCard(title = "Çakışma Uyarısı (Yalnızca Bilgi — Konumunuz Değiştirilmez)") {
                    collisionWarnings.forEach { w ->
                        Text("• $w", color = RavnexColors.Warning, fontSize = 11.sp)
                    }
                }
            }

            // Master Enable & Content Mode
            SectionCard(title = "1. Filigran İçeriği & PNG Logo") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Kişisel Filigranı Etkinleştir", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Switch(
                        checked = wm.enabled,
                        onCheckedChange = { wm = wm.copy(enabled = it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
                    )
                }
                Spacer(Modifier.height(6.dp))
                ChoiceChipRow(
                    items = WatermarkContentType.entries,
                    selected = wm.contentType,
                    label = { it.labelTr },
                    onSelect = { wm = wm.copy(contentType = it) }
                )
                if (wm.contentType != WatermarkContentType.LOGO) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = wm.text,
                        onValueChange = { txt -> wm = wm.copy(text = txt.replace("\n", " ").take(PersonalWatermarkConfig.MAX_TEXT_LENGTH)) },
                        label = { Text("Filigran Metni (örn: @ravnex · maks. 32 karakter)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (wm.contentType != WatermarkContentType.TEXT) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { logoPicker.launch(arrayOf("image/png")) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                        ) { Text(if (wm.hasValidLogoPath) "PNG Logoyu Değiştir" else "Şeffaf PNG Logo Seç", fontSize = 12.sp) }
                        if (wm.logoFilePath.isNotBlank()) {
                            OutlinedButton(onClick = { wm = wm.copy(logoFilePath = "") }) {
                                Text("Logoyu Kaldır", fontSize = 11.sp, color = RavnexColors.Warning)
                            }
                        }
                    }
                    logoImportStatus?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, color = RavnexColors.Success, fontSize = 11.sp)
                    }
                }
            }

            // 9-Point Anchor Grid + Custom Position Reset
            SectionCard(title = "2. Konum (9 Nokta Izgara + Serbest Sürükleme)") {
                ChoiceChipRow(
                    items = WatermarkAnchor9.entries,
                    selected = wm.effectiveAnchor9,
                    label = { it.labelTr },
                    onSelect = { anchor ->
                        wm = wm.copy(anchor9 = anchor, useCustomPosition = false, customNormX = anchor.normX, customNormY = anchor.normY)
                    }
                )
                val curX = if (wm.useCustomPosition) wm.customNormX else wm.effectiveAnchor9.normX
                val curY = if (wm.useCustomPosition) wm.customNormY else wm.effectiveAnchor9.normY
                Spacer(Modifier.height(6.dp))
                Text(
                    "İnce Yatay Konum (X): %${(curX * 100).toInt()}" + if (snappedCenterX) " (Merkez Kilitli)" else "",
                    color = if (wm.useCustomPosition) RavnexColors.Accent else RavnexColors.TextSecondary,
                    fontSize = 11.sp
                )
                Slider(
                    value = curX.coerceIn(0.04f, 0.96f),
                    valueRange = 0.04f..0.96f,
                    onValueChange = { nx -> wm = wm.copy(enabled = true, useCustomPosition = true, customNormX = nx, customNormY = curY) }
                )
                Text(
                    "İnce Dikey Konum (Y): %${(curY * 100).toInt()}" + if (snappedCenterY) " (Merkez Kilitli)" else "",
                    color = if (wm.useCustomPosition) RavnexColors.Accent else RavnexColors.TextSecondary,
                    fontSize = 11.sp
                )
                Slider(
                    value = curY.coerceIn(0.04f, 0.96f),
                    valueRange = 0.04f..0.96f,
                    onValueChange = { ny -> wm = wm.copy(enabled = true, useCustomPosition = true, customNormX = curX, customNormY = ny) }
                )
            }

            // Opacity, Scale, Rotation, Font, Outline, Time Window & Fade
            SectionCard(title = "3. Opaklık, Ölçek, Döndürme & Zamanlama") {
                Text("Opaklık: %${(wm.opacity * 100).toInt()} (Varsayılan %22 ince şeffaf)", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(value = wm.opacity.coerceIn(0f, 1f), valueRange = 0f..1f, onValueChange = { wm = wm.copy(opacity = it) })

                Text("Metin Ölçeği: ${"%.2f".format(wm.sizeScale)}x", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(value = wm.sizeScale.coerceIn(0.65f, 1.60f), valueRange = 0.65f..1.60f, onValueChange = { wm = wm.copy(sizeScale = it) })

                if (wm.contentType != WatermarkContentType.TEXT) {
                    Text("Logo Ölçeği (Oran Kilitli): ${"%.2f".format(wm.logoScale)}x", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                    Slider(value = wm.logoScale.coerceIn(0.5f, 2.0f), valueRange = 0.5f..2.0f, onValueChange = { wm = wm.copy(logoScale = it) })
                }

                Text("Döndürme Açısı: ${wm.rotationDeg.toInt()}°", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(value = wm.rotationDeg.coerceIn(-45f, 45f), valueRange = -45f..45f, onValueChange = { wm = wm.copy(rotationDeg = it) })

                Text("Yazı Tipi", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                ChoiceChipRow(
                    items = SubtitleFontFamily.entries,
                    selected = wm.fontFamily,
                    label = { it.labelTr },
                    onSelect = { wm = wm.copy(fontFamily = it) }
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { wm = wm.copy(colorArgb = AndroidColor.WHITE) }) { Text("Beyaz", fontSize = 11.sp) }
                    OutlinedButton(onClick = { wm = wm.copy(colorArgb = AndroidColor.rgb(255, 46, 99)) }) { Text("Mercan", fontSize = 11.sp) }
                    OutlinedButton(onClick = { wm = wm.copy(colorArgb = AndroidColor.rgb(139, 92, 246)) }) { Text("Mor", fontSize = 11.sp) }
                    OutlinedButton(onClick = { wm = wm.copy(colorArgb = AndroidColor.BLACK) }) { Text("Siyah", fontSize = 11.sp) }
                    OutlinedButton(onClick = { wm = wm.copy(shadowEnabled = !wm.shadowEnabled) }) {
                        Text(if (wm.shadowEnabled) "Gölge: AÇIK" else "Gölge: KAPALI", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { wm = wm.copy(outlineEnabled = !wm.outlineEnabled) }) {
                        Text(if (wm.outlineEnabled) "Kontur: AÇIK" else "Kontur: KAPALI", fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Yumuşak Giriş/Çıkış Solma (Fade): ${wm.fadeDurationMs} ms", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = wm.fadeDurationMs.toFloat().coerceIn(0f, 1500f),
                    valueRange = 0f..1500f,
                    onValueChange = { wm = wm.copy(fadeDurationMs = it.toLong()) }
                )
            }

            // Brand Profiles Quick Apply / Save
            SectionCard(title = "4. Marka Profilleri (Ayrı Kanal Ayarları)") {
                ChoiceChipRow(
                    items = profiles,
                    selected = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first(),
                    label = { it.name },
                    onSelect = { p ->
                        activeProfileId = p.id
                        BrandProfileStore.setActiveProfileId(context, p.id)
                        wm = p.defaultWatermark
                        ClipPipelineController.postToast("${p.name} profilinin filigran ayarı yüklendi")
                    }
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        val cur = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()
                        profiles = BrandProfileStore.upsertProfile(context, cur.copy(defaultWatermark = wm), setAsActive = true)
                        ClipPipelineController.postToast("Filigran '${cur.name}' profiline kaydedildi ✓")
                    }
                ) { Text("Bu Filigranı Seçili Marka Profiline Kaydet", fontSize = 11.sp) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { wm = PersonalWatermarkConfig(enabled = false) },
                    modifier = Modifier.weight(1f)
                ) { Text("Sıfırla (KAPALI)", fontSize = 12.sp, color = RavnexColors.Warning) }
                Button(
                    onClick = {
                        onApply(wm)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1.4f),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Filigranı Uygula ✓", fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

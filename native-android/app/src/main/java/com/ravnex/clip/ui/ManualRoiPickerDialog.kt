package com.ravnex.clip.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ravnex.clip.model.NormalizedCropRect
import com.ravnex.clip.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

private enum class RoiDragTarget { NONE, MOVE, LEFT, RIGHT, TOP, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/**
 * Pure-Kotlin geometry math for Manual Webcam & Game ROI Picker (100% JVM unit-testable!).
 */
object ManualRoiMath {

    fun clampRoi(r: NormalizedCropRect, minW: Float = 0.08f, minH: Float = 0.08f): NormalizedCropRect {
        val w = r.width.coerceIn(minW, 1f)
        val h = r.height.coerceIn(minH, 1f)
        val l = r.left.coerceIn(0f, (1f - w).coerceAtLeast(0f))
        val t = r.top.coerceIn(0f, (1f - h).coerceAtLeast(0f))
        return NormalizedCropRect(l, t, w, h)
    }

    fun translate(r: NormalizedCropRect, dxNorm: Float, dyNorm: Float): NormalizedCropRect {
        val l = (r.left + dxNorm).coerceIn(0f, (1f - r.width).coerceAtLeast(0f))
        val t = (r.top + dyNorm).coerceIn(0f, (1f - r.height).coerceAtLeast(0f))
        return NormalizedCropRect(l, t, r.width, r.height)
    }

    fun resize(
        r: NormalizedCropRect,
        dLeft: Float = 0f,
        dTop: Float = 0f,
        dRight: Float = 0f,
        dBottom: Float = 0f,
        minW: Float = 0.08f,
        minH: Float = 0.08f
    ): NormalizedCropRect {
        val oldRight = r.left + r.width
        val oldBottom = r.top + r.height
        var newL = (r.left + dLeft).coerceIn(0f, oldRight - minW)
        var newR = (oldRight + dRight).coerceIn(newL + minW, 1f)
        var newT = (r.top + dTop).coerceIn(0f, oldBottom - minH)
        var newB = (oldBottom + dBottom).coerceIn(newT + minH, 1f)
        if (newR - newL < minW) newR = (newL + minW).coerceAtMost(1f)
        if (newB - newT < minH) newB = (newT + minH).coerceAtMost(1f)
        newL = newL.coerceAtLeast(0f)
        newT = newT.coerceAtLeast(0f)
        return clampRoi(NormalizedCropRect(newL, newT, newR - newL, newB - newT), minW, minH)
    }

    fun cornerPreset(cornerId: String): NormalizedCropRect = when (cornerId) {
        "top_left" -> NormalizedCropRect(0.02f, 0.03f, 0.26f, 0.30f)
        "top_right" -> NormalizedCropRect(0.72f, 0.03f, 0.26f, 0.30f)
        "bottom_left" -> NormalizedCropRect(0.02f, 0.67f, 0.26f, 0.30f)
        "bottom_right" -> NormalizedCropRect(0.72f, 0.67f, 0.26f, 0.30f)
        else -> NormalizedCropRect(0.72f, 0.67f, 0.26f, 0.30f)
    }
}

/**
 * V4.9+ REAL Interactive Manual Webcam & Game ROI Picker Dialog (§02A, §04):
 *  - Loads real decoded frames from the selected source video with timeline scrubber (upright aspect!).
 *  - Lets the user drag to move AND drag corner handles to resize Webcam ROI (and optional Game ROI).
 *  - Saves strictly scoped to `source.fingerprint` so manual ROI NEVER leaks onto another video!
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManualRoiPickerDialog(
    source: VideoMetadata,
    initialWebcamRoi: NormalizedCropRect?,
    initialGameRoi: NormalizedCropRect?,
    onDismiss: () -> Unit,
    onSave: (webcamRoi: NormalizedCropRect?, gameRoi: NormalizedCropRect?) -> Unit
) {
    val durMs = source.durationMs.coerceAtLeast(1_000L)
    var previewTimeMs by remember(source.fingerprint) { mutableLongStateOf((durMs * 0.20).toLong().coerceIn(0L, durMs)) }
    var activeBoxIdx by remember { mutableIntStateOf(0) } // 0 = Webcam ROI, 1 = Optional Game ROI
    var webcamRect by remember(source.fingerprint, initialWebcamRoi) {
        mutableStateOf(initialWebcamRoi ?: ManualRoiMath.cornerPreset("bottom_right"))
    }
    var gameRect by remember(source.fingerprint, initialGameRoi) {
        mutableStateOf(initialGameRoi)
    }
    var frameBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var frameLoading by remember { mutableStateOf(false) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    DisposableEffect(Unit) {
        onDispose {
            frameBitmap?.let { if (!it.isRecycled) runCatching { it.recycle() } }
        }
    }

    LaunchedEffect(source.localFilePath, previewTimeMs) {
        frameLoading = true
        val bmp = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(source.localFilePath)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(previewTimeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960)
                        ?: retriever.getFrameAtTime(previewTimeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else {
                    retriever.getFrameAtTime(previewTimeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
        val old = frameBitmap
        frameBitmap = bmp
        if (old != null && old != bmp && !old.isRecycled) runCatching { old.recycle() }
        frameLoading = false
    }

    val aspect = remember(source.displayWidth, source.displayHeight, frameBitmap) {
        val w = frameBitmap?.width ?: source.displayWidth.coerceAtLeast(16)
        val h = frameBitmap?.height ?: source.displayHeight.coerceAtLeast(9)
        (w.toFloat() / h.toFloat()).coerceIn(0.45f, 2.4f)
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
                    Text("Manuel Webcam / Oyun ROI Seçici", color = RavnexColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Yalnızca '${source.displayName}' için geçerlidir — başka videoya sızmaz.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            // Active Layer Switcher
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { activeBoxIdx = 0 },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (activeBoxIdx == 0) RavnexColors.Accent else RavnexColors.SurfaceElevated
                    )
                ) {
                    Text("Webcam Kutusu (Pembe)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = {
                        activeBoxIdx = 1
                        if (gameRect == null) gameRect = NormalizedCropRect(0.18f, 0.08f, 0.64f, 0.84f)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (activeBoxIdx == 1) RavnexColors.Purple else RavnexColors.SurfaceElevated
                    )
                ) {
                    Text(
                        if (gameRect != null) "Oyun Alanı (Mor · Aktif)" else "+ İsteğe Bağlı Oyun ROI",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Interactive Frame Canvas with Drag & Resize Handles
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0E1220))
                    .onSizeChanged { boxSize = it }
                    .pointerInput(activeBoxIdx) {
                        var dragTarget = RoiDragTarget.NONE
                        detectDragGestures(
                            onDragStart = { pos ->
                                val w = boxSize.width.toFloat().coerceAtLeast(1f)
                                val h = boxSize.height.toFloat().coerceAtLeast(1f)
                                val nx = pos.x / w
                                val ny = pos.y / h
                                val cur = if (activeBoxIdx == 0) webcamRect else (gameRect ?: return@detectDragGestures)
                                val rRight = cur.left + cur.width
                                val rBottom = cur.top + cur.height
                                val hit = 0.085f
                                dragTarget = when {
                                    abs(nx - cur.left) <= hit && abs(ny - cur.top) <= hit -> RoiDragTarget.TOP_LEFT
                                    abs(nx - rRight) <= hit && abs(ny - cur.top) <= hit -> RoiDragTarget.TOP_RIGHT
                                    abs(nx - cur.left) <= hit && abs(ny - rBottom) <= hit -> RoiDragTarget.BOTTOM_LEFT
                                    abs(nx - rRight) <= hit && abs(ny - rBottom) <= hit -> RoiDragTarget.BOTTOM_RIGHT
                                    nx in cur.left..rRight && ny in cur.top..rBottom -> RoiDragTarget.MOVE
                                    else -> RoiDragTarget.MOVE
                                }
                            },
                            onDragEnd = { dragTarget = RoiDragTarget.NONE },
                            onDragCancel = { dragTarget = RoiDragTarget.NONE },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val w = boxSize.width.toFloat().coerceAtLeast(1f)
                                val h = boxSize.height.toFloat().coerceAtLeast(1f)
                                val dx = dragAmount.x / w
                                val dy = dragAmount.y / h
                                val cur = if (activeBoxIdx == 0) webcamRect else (gameRect ?: return@detectDragGestures)
                                val minW = if (activeBoxIdx == 0) 0.08f else 0.22f
                                val minH = if (activeBoxIdx == 0) 0.08f else 0.22f
                                val updated = when (dragTarget) {
                                    RoiDragTarget.MOVE -> ManualRoiMath.translate(cur, dx, dy)
                                    RoiDragTarget.TOP_LEFT -> ManualRoiMath.resize(cur, dLeft = dx, dTop = dy, minW = minW, minH = minH)
                                    RoiDragTarget.TOP_RIGHT -> ManualRoiMath.resize(cur, dRight = dx, dTop = dy, minW = minW, minH = minH)
                                    RoiDragTarget.BOTTOM_LEFT -> ManualRoiMath.resize(cur, dLeft = dx, dBottom = dy, minW = minW, minH = minH)
                                    RoiDragTarget.BOTTOM_RIGHT -> ManualRoiMath.resize(cur, dRight = dx, dBottom = dy, minW = minW, minH = minH)
                                    else -> cur
                                }
                                if (activeBoxIdx == 0) webcamRect = updated else gameRect = updated
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                val bmp = frameBitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Kaynak Video Karesi",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        if (frameLoading) "Kare yükleniyor…" else "Kare önizlemesi alınamadı (koordinat kutusu yine çalışır)",
                        color = RavnexColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cw = size.width
                    val ch = size.height

                    fun drawBox(r: NormalizedCropRect, color: Color, selected: Boolean) {
                        val tl = Offset(r.left * cw, r.top * ch)
                        val sz = Size(r.width * cw, r.height * ch)
                        drawRect(color = color.copy(alpha = if (selected) 0.20f else 0.10f), topLeft = tl, size = sz)
                        drawRect(color = color, topLeft = tl, size = sz, style = Stroke(width = if (selected) 5f else 3f))
                        if (selected) {
                            val handleR = 12f
                            listOf(
                                tl,
                                Offset(tl.x + sz.width, tl.y),
                                Offset(tl.x, tl.y + sz.height),
                                Offset(tl.x + sz.width, tl.y + sz.height)
                            ).forEach { corner ->
                                drawCircle(color = Color.White, radius = handleR, center = corner)
                                drawCircle(color = color, radius = handleR * 0.72f, center = corner)
                            }
                        }
                    }

                    gameRect?.let { drawBox(it, Color(0xFF8B5CF6), activeBoxIdx == 1) }
                    drawBox(webcamRect, Color(0xFFFF4D6D), activeBoxIdx == 0)
                }
            }

            Text(
                "Kutunun içinden sürükleyerek taşıyın, beyaz köşe noktalarından çekerek boyutlandırın.",
                color = RavnexColors.TextSecondary,
                fontSize = 11.sp
            )

            // Timeline Frame Scrubber
            SectionCard(title = "Kaynak Kare Zamanı: ${"%.1f".format(previewTimeMs / 1000.0)} sn / ${"%.1f".format(durMs / 1000.0)} sn") {
                Slider(
                    value = previewTimeMs.toFloat().coerceIn(0f, durMs.toFloat()),
                    valueRange = 0f..durMs.toFloat(),
                    onValueChange = { previewTimeMs = it.toLong() }
                )
            }

            // Quick Corner Presets for Webcam ROI
            SectionCard(
                title = "Hızlı Webcam Köşe Konumları",
                subtitle = "Webcam ROI: X=${(webcamRect.left * 100).toInt()}%, Y=${(webcamRect.top * 100).toInt()}%, G=${(webcamRect.width * 100).toInt()}%, Yük=${(webcamRect.height * 100).toInt()}%"
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "top_left" to "Sol Üst",
                        "top_right" to "Sağ Üst",
                        "bottom_left" to "Sol Alt",
                        "bottom_right" to "Sağ Alt"
                    ).forEach { (id, lbl) ->
                        OutlinedButton(onClick = {
                            activeBoxIdx = 0
                            webcamRect = ManualRoiMath.cornerPreset(id)
                        }) {
                            Text(lbl, fontSize = 11.sp, color = RavnexColors.TextPrimary)
                        }
                    }
                    if (gameRect != null) {
                        OutlinedButton(onClick = {
                            gameRect = null
                            activeBoxIdx = 0
                        }) {
                            Text("Oyun ROI Kaldır", fontSize = 11.sp, color = RavnexColors.Warning)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { onSave(null, null) },
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("Otomatiğe Sıfırla", fontSize = 12.sp, color = RavnexColors.Warning)
                }
                Button(
                    onClick = { onSave(ManualRoiMath.clampRoi(webcamRect), gameRect?.let { ManualRoiMath.clampRoi(it, 0.22f, 0.22f) }) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) {
                    Text("ROI Kaydet ✓", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

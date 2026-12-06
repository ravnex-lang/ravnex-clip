package com.ravnex.clip.subtitle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * Safe local PNG logo storage for V4.9+ Watermark & Brand Studio (§11):
 *  - Validates PNG magic bytes (rejects corrupt / non-image files cleanly).
 *  - Downscales oversized PNGs to <= 512px preserving exact aspect ratio & alpha channel (zero GPU OOM!).
 *  - Copies into app-private `filesDir/ravnex_watermarks/` so files remain accessible even if original gallery URI disappears.
 */
object WatermarkLogoStorage {

    private const val DIR_NAME = "ravnex_watermarks"
    private const val MAX_DIM_PX = 512
    private const val MAX_RAW_BYTES = 12L * 1024L * 1024L

    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun isValidPngHeader(bytes: ByteArray): Boolean =
        bytes.size >= 8 && PNG_MAGIC.indices.all { bytes[it] == PNG_MAGIC[it] }

    /** Pure-Kotlin aspect-locked bounded target dimensions (100% JVM unit-testable!). */
    fun computeBoundedLogoSize(srcW: Int, srcH: Int, maxDimPx: Int = MAX_DIM_PX): Pair<Int, Int> {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val longest = maxOf(w, h)
        if (longest <= maxDimPx) return w to h
        val scale = maxDimPx.toFloat() / longest.toFloat()
        return (w * scale).toInt().coerceAtLeast(1) to (h * scale).toInt().coerceAtLeast(1)
    }

    fun importPngLogoFromUri(context: Context, uri: Uri): Result<File> = runCatching {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { ins ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            var total = 0L
            while (true) {
                val r = ins.read(buf)
                if (r <= 0) break
                total += r
                if (total > MAX_RAW_BYTES) error("Logo dosyası 12 MB sınırını aşıyor.")
                out.write(buf, 0, r)
            }
            out.toByteArray()
        } ?: error("PNG dosyası okunamadı.")

        if (!isValidPngHeader(rawBytes)) {
            error("Geçersiz dosya: yalnızca şeffaf PNG logo dosyaları desteklenir.")
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            error("PNG görseli bozuk veya okunamıyor.")
        }

        val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / (MAX_DIM_PX * 2))
        val decoded = BitmapFactory.decodeByteArray(
            rawBytes, 0, rawBytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: error("PNG logo çözümlenemedi.")

        val (dstW, dstH) = computeBoundedLogoSize(decoded.width, decoded.height)
        val finalBmp = if (dstW != decoded.width || dstH != decoded.height) {
            Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also { decoded.recycle() }
        } else decoded

        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val outFile = File(dir, "logo_${System.currentTimeMillis()}.png")
        FileOutputStream(outFile).use { fos ->
            finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        finalBmp.recycle()
        if (!outFile.isFile || outFile.length() < 64L) error("Logo kaydedilemedi.")
        outFile
    }
}

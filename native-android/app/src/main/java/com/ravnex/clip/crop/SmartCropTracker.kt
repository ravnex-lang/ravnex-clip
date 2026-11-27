package com.ravnex.clip.crop

import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import kotlinx.coroutines.tasks.await

data class CropRegion(val x: Float, val y: Float, val width: Float, val height: Float,
                      val fitMode: Boolean = false, val useBlurBackground: Boolean = false)

enum class CropMode { SMART_AUTO, FACE_TRACK, OBJECT_TRACK, CENTER, FIT, BLUR_BG, MANUAL }

/**
 * Computes a 9:16 crop window per frame using ML Kit face / object detection with
 * exponential smoothing so the window does not jitter. Falls back to center crop when nothing is found.
 */
class SmartCropTracker(private val smoothAlpha: Float = 0.15f) {
    companion object { private const val TAG = "SmartCropTracker"; private const val ASPECT = 9f / 16f }

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).build())
    private val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE).enableMultipleObjects().build())

    private var cx = 0f; private var cy = 0f; private var initialized = false

    suspend fun getCropRegion(bitmap: Bitmap, mode: CropMode = CropMode.SMART_AUTO, manualCenterX: Float = 0.5f): CropRegion =
        when (mode) {
            CropMode.CENTER -> track(bitmap, bitmap.width / 2f, bitmap.height / 2f)
            CropMode.FIT -> CropRegion(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), fitMode = true)
            CropMode.BLUR_BG -> CropRegion(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), fitMode = true, useBlurBackground = true)
            CropMode.MANUAL -> track(bitmap, manualCenterX * bitmap.width, bitmap.height / 2f)
            CropMode.FACE_TRACK -> faceCenter(bitmap)?.let { track(bitmap, it.first, it.second) } ?: hold(bitmap)
            CropMode.OBJECT_TRACK -> objectCenter(bitmap)?.let { track(bitmap, it.first, it.second) } ?: hold(bitmap)
            CropMode.SMART_AUTO -> (faceCenter(bitmap) ?: objectCenter(bitmap))?.let { track(bitmap, it.first, it.second) } ?: hold(bitmap)
        }

    private suspend fun faceCenter(bmp: Bitmap): Pair<Float, Float>? = try {
        faceDetector.process(InputImage.fromBitmap(bmp, 0)).await()
            .maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
            ?.boundingBox?.let { it.exactCenterX() to it.exactCenterY() }
    } catch (e: Exception) { Log.w(TAG, "face detection failed", e); null }

    private suspend fun objectCenter(bmp: Bitmap): Pair<Float, Float>? = try {
        objectDetector.process(InputImage.fromBitmap(bmp, 0)).await()
            .maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
            ?.boundingBox?.let { it.exactCenterX() to it.exactCenterY() }
    } catch (e: Exception) { Log.w(TAG, "object detection failed", e); null }

    /** No detection this frame: keep last smoothed position, or center if never initialized. */
    private fun hold(bmp: Bitmap): CropRegion =
        if (initialized) window(bmp.width, bmp.height, cx, cy) else track(bmp, bmp.width / 2f, bmp.height / 2f)

    private fun track(bmp: Bitmap, x: Float, y: Float): CropRegion {
        if (!initialized) { cx = x; cy = y; initialized = true }
        else { cx += smoothAlpha * (x - cx); cy += smoothAlpha * (y - cy) }
        return window(bmp.width, bmp.height, cx, cy)
    }

    private fun window(srcW: Int, srcH: Int, centerX: Float, centerY: Float): CropRegion {
        val cropW = minOf(srcW.toFloat(), srcH * ASPECT)
        val cropH = minOf(srcH.toFloat(), cropW / ASPECT)
        // Subject placed at upper third vertically when there is vertical room.
        val x = (centerX - cropW / 2f).coerceIn(0f, srcW - cropW)
        val y = (centerY - cropH / 3f).coerceIn(0f, srcH - cropH)
        return CropRegion(x, y, cropW, cropH)
    }

    fun reset() { initialized = false }
    fun close() { faceDetector.close(); objectDetector.close() }
}

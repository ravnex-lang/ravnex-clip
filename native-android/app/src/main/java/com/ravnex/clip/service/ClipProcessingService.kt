package com.ravnex.clip.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ravnex.clip.R
import com.ravnex.clip.video.VideoProcessor
import java.io.File
import java.util.concurrent.Executors

/**
 * Foreground service so long clip exports survive the app going to background.
 * Input: source path + parallel arrays of start/end ms. Results are broadcast with ACTION_DONE.
 */
class ClipProcessingService : Service() {
    companion object {
        const val CHANNEL = "clip_processing"
        const val ACTION_DONE = "com.ravnex.clip.CLIPS_DONE"
        const val EXTRA_SOURCE = "source"; const val EXTRA_STARTS = "starts"; const val EXTRA_ENDS = "ends"
        const val EXTRA_FPS = "fps"; const val EXTRA_OUTPUTS = "outputs"; const val EXTRA_ERRORS = "errors"
        private const val NOTIF_ID = 4201

        fun start(ctx: Context, source: File, starts: LongArray, ends: LongArray, fps: Int = 30) {
            val i = Intent(ctx, ClipProcessingService::class.java)
                .putExtra(EXTRA_SOURCE, source.absolutePath).putExtra(EXTRA_STARTS, starts)
                .putExtra(EXTRA_ENDS, ends).putExtra(EXTRA_FPS, fps)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private val executor = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        ServiceCompat.startForeground(this, NOTIF_ID, notification(getString(R.string.notification_processing_text), 0, true),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        val src = intent?.getStringExtra(EXTRA_SOURCE)
        val starts = intent?.getLongArrayExtra(EXTRA_STARTS)
        val ends = intent?.getLongArrayExtra(EXTRA_ENDS)
        val fps = intent?.getIntExtra(EXTRA_FPS, 30) ?: 30
        if (src == null || starts == null || ends == null || starts.size != ends.size) { stopSelf(startId); return START_NOT_STICKY }

        executor.execute {
            val outDir = File(getExternalFilesDir(null) ?: filesDir, "clips").apply { mkdirs() }
            val stamp = System.currentTimeMillis()
            val reqs = starts.indices.map { VideoProcessor.ClipRequest(starts[it], ends[it], File(outDir, "ravnex_${stamp}_${it + 1}.mp4"), fps) }
            val nm = getSystemService(NotificationManager::class.java)
            val results = VideoProcessor().processClips(File(src), reqs) { idx, p ->
                val total = ((idx + p) / reqs.size * 100).toInt()
                nm.notify(NOTIF_ID, notification(getString(R.string.status_processing, idx + 1, reqs.size), total, true))
            }
            val ok = results.filter { it.success }
            sendBroadcast(Intent(ACTION_DONE).setPackage(packageName)
                .putExtra(EXTRA_OUTPUTS, ok.mapNotNull { it.outputFile?.absolutePath }.toTypedArray())
                .putExtra(EXTRA_ERRORS, results.filter { !it.success }.map { it.errorMessage ?: "?" }.toTypedArray()))
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            nm.notify(NOTIF_ID, notification(
                if (ok.isNotEmpty()) getString(R.string.notification_complete_text, ok.size) else getString(R.string.status_failed), 100, false))
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String, progress: Int, ongoing: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(if (ongoing) R.string.notification_processing_title else R.string.notification_complete_title))
            .setContentText(text).setOngoing(ongoing).setOnlyAlertOnce(true)
            .apply { if (ongoing) setProgress(100, progress, false) }
            .build()

    override fun onDestroy() { executor.shutdownNow(); super.onDestroy() }
}

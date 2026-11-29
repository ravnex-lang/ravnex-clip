package com.ravnex.clip.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ravnex.clip.MainActivity
import com.ravnex.clip.R
import com.ravnex.clip.pipeline.ClipPipelineController

/**
 * Keeps multi-clip GPU video transcoding alive in the background on POCO X8 Pro / HyperOS / Android 14-16
 * with a live progress notification, direct Cancel action, bounded partial WakeLock, and graceful
 * degradation if notification permission is denied.
 */
class ClipProcessingService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RavnexClip::RenderLock").apply {
            setReferenceCounted(false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_FROM_NOTIF -> {
                ClipPipelineController.cancel(applicationContext)
                releaseWakeLock()
                runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
            ACTION_STOP -> {
                val summary = intent.getStringExtra(EXTRA_TEXT)
                if (!summary.isNullOrBlank()) {
                    runCatching {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm.notify(
                            NOTIF_DONE_ID,
                            buildNotification(
                                title = getString(R.string.notification_complete_title),
                                text = summary,
                                progress = 100,
                                ongoing = false
                            )
                        )
                    }
                }
                releaseWakeLock()
                runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
            ACTION_UPDATE -> {
                val text = intent.getStringExtra(EXTRA_TEXT) ?: getString(R.string.notification_processing_text)
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0).coerceIn(0, 100)
                val subText = intent.getStringExtra(EXTRA_SUBTEXT)
                runCatching {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(
                        NOTIF_ID,
                        buildNotification(
                            title = getString(R.string.notification_processing_title),
                            text = text,
                            subText = subText,
                            progress = progress,
                            ongoing = true
                        )
                    )
                }
            }
            else -> {
                val text = intent?.getStringExtra(EXTRA_TEXT) ?: getString(R.string.notification_processing_text)
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0)?.coerceIn(0, 100) ?: 0
                val subText = intent?.getStringExtra(EXTRA_SUBTEXT)
                val notif = buildNotification(
                    title = getString(R.string.notification_processing_title),
                    text = text,
                    subText = subText,
                    progress = progress,
                    ongoing = true
                )
                startForegroundCompat(notif)
                // Acquire max 45-minute safety WakeLock so CPU/GPU isn't throttled if screen locks.
                runCatching { wakeLock?.acquire(45 * 60_000L) }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Mandatory Android 15/16 (API 35+) foreground service timeout callback for `mediaProcessing` and `dataSync`:
     * Safely persists checkpoint, pauses pipeline cleanly, informs user, releases WakeLock, and stops self
     * promptly so Android NEVER throws RemoteServiceException or ANR!
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Android FGS timeout triggered (startId=$startId, fgsType=$fgsType) — saving checkpoint and stopping safely.")
        runCatching { ClipPipelineController.pauseForSystemTimeout(applicationContext) }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(
                NOTIF_DONE_ID,
                buildNotification(
                    title = getString(R.string.notification_processing_title),
                    text = getString(R.string.notification_timeout_paused),
                    subText = null,
                    progress = 0,
                    ongoing = false
                )
            )
        }
        releaseWakeLock()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf(startId)
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                )
                return
            } catch (e: Throwable) {
                Log.w(TAG, "mediaProcessing FGS start fallback to dataSync: ${e.message}")
            }
        }
        val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fallbackType)
        } catch (e: Throwable) {
            Log.w(TAG, "Foreground start degraded gracefully: ${e.message}")
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        subText: String? = null,
        progress: Int,
        ongoing: Boolean
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val fullText = if (!subText.isNullOrBlank()) "$text\n$subText" else text
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(fullText))
            .setContentIntent(openIntent)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setAutoCancel(!ongoing)
        if (!subText.isNullOrBlank()) {
            builder.setSubText(subText.take(48))
        }
        if (ongoing) {
            val cancelIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, ClipProcessingService::class.java).setAction(ACTION_CANCEL_FROM_NOTIF),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setProgress(100, progress, progress == 0)
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.action_cancel), cancelIntent)
        }
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ClipProcessingService"
        private const val CHANNEL_ID = "ravnex_clip_processing"
        private const val NOTIF_ID = 4201
        private const val NOTIF_DONE_ID = 4202
        private const val ACTION_START = "com.ravnex.clip.FGS_START"
        private const val ACTION_UPDATE = "com.ravnex.clip.FGS_UPDATE"
        private const val ACTION_STOP = "com.ravnex.clip.FGS_STOP"
        private const val ACTION_CANCEL_FROM_NOTIF = "com.ravnex.clip.FGS_CANCEL"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_SUBTEXT = "subtext"
        private const val EXTRA_PROGRESS = "progress"

        fun start(context: Context, text: String, subText: String? = null) {
            val intent = Intent(context, ClipProcessingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TEXT, text)
                .putExtra(EXTRA_SUBTEXT, subText)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun update(context: Context, text: String, progress: Int, subText: String? = null) {
            val intent = Intent(context, ClipProcessingService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_TEXT, text)
                .putExtra(EXTRA_SUBTEXT, subText)
                .putExtra(EXTRA_PROGRESS, progress)
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context, completionSummary: String? = null) {
            val intent = Intent(context, ClipProcessingService::class.java)
                .setAction(ACTION_STOP)
                .putExtra(EXTRA_TEXT, completionSummary)
            runCatching { context.startService(intent) }
        }
    }
}

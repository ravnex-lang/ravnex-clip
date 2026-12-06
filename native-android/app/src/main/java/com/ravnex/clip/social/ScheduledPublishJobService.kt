package com.ravnex.clip.social

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.model.TargetPlatform
import java.io.File
import java.util.concurrent.Executors

/**
 * Android JobScheduler service executing explicitly APPROVED + due SCHEDULED YouTube publications (§12).
 * NEVER runs without explicit per-item approval, valid SHA-256 approvalFingerprint, valid YouTube token,
 * and active idempotency lease!
 */
class ScheduledPublishJobService : JobService() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters?): Boolean {
        val ctx = applicationContext
        executor.execute {
            try {
                val keys = ApiKeyStore(ctx)
                val ytToken = keys.getYouTubeAccessToken()
                if (ytToken.isNullOrBlank()) {
                    Log.i(TAG, "No YouTube OAuth token configured — skipping scheduled publish run.")
                    jobFinished(params, false)
                    return@execute
                }
                val now = System.currentTimeMillis()
                var items = PublicationQueueStore.loadAll(ctx)
                val dueItems = items.filter { item ->
                    item.state == PublishItemState.SCHEDULED &&
                        item.isApprovalValid &&
                        (item.platform == TargetPlatform.YOUTUBE_SHORTS || item.platform == TargetPlatform.YOUTUBE_LANDSCAPE) &&
                        (item.scheduledAtEpochMs == null || item.scheduledAtEpochMs <= now)
                }

                for (due in dueItems) {
                    val pre = PublicationQueueEngine.checkPreflight(
                        item = due,
                        allQueueItems = items,
                        activeAccountId = due.accountId,
                        nowMs = now,
                        respectScheduleTime = true
                    )
                    if (!pre.allowed) continue

                    val leased = PublicationQueueEngine.acquireUploadLease(due, "job_scheduler_$now", now)
                    items = PublicationQueueStore.upsert(ctx, leased)

                    val res = SocialShareHub.uploadToYouTubeShorts(
                        accessToken = ytToken,
                        videoFile = File(leased.videoFilePath),
                        title = leased.title,
                        description = leased.description,
                        tags = leased.tags,
                        privacyStatus = leased.privacyStatus,
                        publishAtIsoUtc = leased.scheduledAtIsoUtc,
                        coverImageFile = leased.coverImagePath.takeIf { it.isNotBlank() }?.let { File(it) }
                    )

                    val updated = when {
                        res.ok && !res.videoId.isNullOrBlank() ->
                            PublicationQueueEngine.markPublished(leased, res.videoId, res.watchUrl)
                        res.networkDroppedMidUpload ->
                            PublicationQueueEngine.markUncertainAfterNetworkDrop(leased, res.uploadSessionUrl, res.messageTr)
                        else ->
                            PublicationQueueEngine.markFailedBeforeUpload(leased, res.messageTr)
                    }
                    items = PublicationQueueStore.upsert(ctx, updated)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Scheduled publish job error: ${e.message}")
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        private const val TAG = "ScheduledPublishJob"
        const val JOB_ID = 4901

        fun scheduleNextRun(context: Context, delayMs: Long = 15_000L): Boolean = runCatching {
            val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, ScheduledPublishJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delayMs.coerceAtLeast(1_000L))
                .setPersisted(false)
                .build()
            js.schedule(info) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
    }
}

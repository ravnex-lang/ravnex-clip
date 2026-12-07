package com.ravnex.clip.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.ravnex.clip.account.AccountOpResult
import com.ravnex.clip.account.AndroidPrefsKeyValueStorage
import com.ravnex.clip.account.RavnexAppId
import com.ravnex.clip.account.RavnexKeystoreSessionStore
import com.ravnex.clip.account.SupabaseAuthRepository
import com.ravnex.clip.pipeline.ClipPipelineController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Battery- and Wi-Fi-aware background sync JobService for RAVNEX Clip V5.
 *
 * Strict safety rules:
 * - Zero execution when `allCloudOff == true` or `syncEnabled == false` or signed out.
 * - Never contends with GPU/video rendering (`ClipPipelineController.state.value.isBusy` -> reschedules politely).
 * - Respects `wifiOnly` via `JobInfo.NETWORK_TYPE_UNMETERED`.
 */
class RavnexSyncJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        scope.launch {
            var needsReschedule = false
            try {
                if (ClipPipelineController.state.value.isBusy) {
                    Log.i(TAG, "Render active; deferring background sync politely.")
                    needsReschedule = true
                    return@launch
                }
                val sessionStore = RavnexKeystoreSessionStore(applicationContext)
                val syncStorage = AndroidPrefsKeyValueStorage(
                    applicationContext.getSharedPreferences(SYNC_PREFS_FILE, Context.MODE_PRIVATE)
                )
                val transport = SupabaseSyncTransport(RavnexAppId.CLIP, sessionStore)
                val engine = RavnexSyncEngine(RavnexAppId.CLIP, syncStorage, transport)
                val prefs = engine.loadPreferences()
                if (prefs.allCloudOff || !prefs.syncEnabled) return@launch

                val authRepo = SupabaseAuthRepository(
                    appId = RavnexAppId.CLIP,
                    sessionStore = sessionStore,
                    isAllCloudOff = { engine.isAllCloudOff() }
                )
                val validSession = when (val ensured = authRepo.ensureValidSession()) {
                    is AccountOpResult.Success -> ensured.data
                    else -> return@launch
                }
                val summary = engine.syncNow(validSession)
                needsReschedule = summary.pendingOutboxCount > 0 && !summary.pausedByQuotaOrProject
                Log.i(TAG, "Background sync finished: ${summary.statusMessageTr}")
            } catch (e: Exception) {
                Log.w(TAG, "Background sync error: ${e.message}")
                needsReschedule = true
            } finally {
                jobFinished(params, needsReschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        scope.cancel()
        return true
    }

    companion object {
        const val JOB_ID = 4950
        const val SYNC_PREFS_FILE = "ravnex_sync_state_v5"
        private const val TAG = "RavnexSyncJobService"

        fun schedule(context: Context, wifiOnly: Boolean, minLatencyMs: Long = 15_000L): Boolean {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return false
            val component = ComponentName(context, RavnexSyncJobService::class.java)
            val info = JobInfo.Builder(JOB_ID, component)
                .setRequiredNetworkType(if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setRequiresBatteryNotLow(true)
                .setMinimumLatency(minLatencyMs.coerceAtLeast(1_000L))
                .setBackoffCriteria(60_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(false)
                .build()
            return scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
        }

        fun cancel(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            scheduler.cancel(JOB_ID)
        }
    }
}

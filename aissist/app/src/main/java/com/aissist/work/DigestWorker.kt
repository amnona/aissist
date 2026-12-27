package com.aissist.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aissist.AissistApp
import com.aissist.data.RunEntity
import com.aissist.data.UserProfile
import com.aissist.engine.isDigestDue
import com.aissist.engine.isProfileDue
import com.aissist.engine.newFeedbackCount
import com.aissist.engine.refreshProfile
import com.aissist.engine.runTimeOf
import com.aissist.engine.zoneOf
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow

/**
 * The phone's daily job: at the run time (and hourly as a safety net, which also catches up after
 * the phone was off) it prepares the digest if one is due, refreshes the taste profile now and
 * then, and syncs with the cloud copy.
 */
class DigestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext)

    override suspend fun doWork(): Result {
        val c = (applicationContext as AissistApp).container
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val syncOn = c.settings.current().syncOn
        // Another device may already have made today's digest.
        if (syncOn) runCatching { c.cloud.syncNow() }

        val p = c.store.profile()
        val now = Instant.now()
        val today = c.pipeline.localToday(p).toString()
        val ready = c.settings.current().hasApiKey && c.store.interests().any { it.enabled }
        if (ready && (manual || isDigestDue(p, c.store.runsOn(today), now))) {
            // Keeps the process alive past the usual limits; refused when the app is in the background.
            runCatching { setForeground(getForegroundInfo()) }
            val run = c.pipeline.runDigest(if (manual) "manual" else "scheduled")
            Log.i(TAG, "digest run: ${run?.status} ${run?.nItems} items")
            if (run != null) notifyFinished(run, manual, today)
        } else if (ready) {
            val latest = c.store.tasteProfile()
            if (isProfileDue(p, latest, newFeedbackCount(c.store), now)) {
                runCatching { refreshProfile(c.store, c.llm) }.onFailure { Log.w(TAG, "profile refresh failed", it) }
            }
        }

        if (c.settings.current().syncOn) runCatching { c.cloud.syncNow() }
        if (!manual) scheduleMorning(applicationContext, c.store.profile())
        return Result.success()
    }

    /**
     * A refresh the user asked for always reports back, whatever happened. The daily one notifies
     * once a day, and only when it found something.
     */
    private suspend fun notifyFinished(run: RunEntity, manual: Boolean, today: String) {
        val c = (applicationContext as AissistApp).container
        val s = c.settings.current()
        if (!s.notifications) return
        if (manual) {
            Notifications.showRun(applicationContext, run, manual = true)
        } else if (run.status == "done" && run.nItems > 0 && s.lastNotifiedDate != today) {
            if (Notifications.showRun(applicationContext, run, manual = false)) c.settings.setLastNotified(today)
        }
    }

    companion object {
        private const val TAG = "DigestWorker"
        private const val KEY_MANUAL = "manual"
        private const val HOURLY = "aissist-hourly"
        private const val MORNING = "aissist-morning"
        private const val NOW = "aissist-now"

        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun foregroundInfo(context: Context): ForegroundInfo =
            if (Build.VERSION.SDK_INT >= 29) {
                ForegroundInfo(Notifications.WORK_ID, Notifications.working(context), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(Notifications.WORK_ID, Notifications.working(context))
            }

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<DigestWorker>(1, TimeUnit.HOURS)
                .setConstraints(network)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(HOURLY, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** A one-off wake-up just after the next run time, so the digest is ready on time. */
        fun scheduleMorning(context: Context, p: UserProfile) {
            val zone = zoneOf(p)
            val now = ZonedDateTime.now(zone)
            var at = now.toLocalDate().atTime(runTimeOf(p)).atZone(zone).plusMinutes(1)
            if (!at.isAfter(now)) at = at.plusDays(1)
            val request = OneTimeWorkRequestBuilder<DigestWorker>()
                .setInitialDelay(Duration.between(now, at).toMillis(), TimeUnit.MILLISECONDS)
                .setConstraints(network)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(MORNING, ExistingWorkPolicy.REPLACE, request)
        }

        /** The "refresh now" job's states (empty if it never ran). */
        fun manualWork(context: Context): Flow<List<WorkInfo>> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(NOW)

        /** "Refresh now": runs right away, even if today's digest is already done. */
        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<DigestWorker>()
                .setInputData(workDataOf(KEY_MANUAL to true))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(network)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
        }
    }
}

package com.aissist.app.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aissist.app.AissistApp
import com.aissist.app.data.SyncResult
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * Background sync: uploads queued feedback, downloads new items into Room and posts a
 * notification when today's digest arrives. Runs periodically, shortly after the user's
 * daily run time, and as a one-off retry when a feedback upload failed.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as AissistApp).container
        if (!container.settings.current().isConfigured) return Result.success()
        return try {
            if (inputData.getBoolean(KEY_FLUSH_ONLY, false)) {
                if (container.repository.flushOutbox()) Result.success() else Result.retry()
            } else {
                val result = container.repository.sync()
                maybeNotify(result)
                container.settings.current().runTime?.let { scheduleMorning(applicationContext, it) }
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "sync failed: $e")
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    private suspend fun maybeNotify(result: SyncResult) {
        val settings = (applicationContext as AissistApp).container.settings
        val latest = result.latest ?: return
        val s = settings.current()
        val today = LocalDate.now().toString()
        if (!s.notifications || latest.date != today || latest.nItems == 0 || s.lastNotifiedDate == today) return
        if (Notifications.showDigest(applicationContext, latest)) settings.setLastNotified(today)
    }

    companion object {
        private const val TAG = "aissist-sync"
        private const val KEY_FLUSH_ONLY = "flush_only"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(3, TimeUnit.HOURS)
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("aissist-sync", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** One sync ~20 minutes after the server's daily run, so the notification arrives promptly. */
        fun scheduleMorning(context: Context, runTime: String) {
            val time = runCatching { LocalTime.parse(runTime) }.getOrNull() ?: return
            val now = LocalDateTime.now()
            var next = now.toLocalDate().atTime(time).plusMinutes(20)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("aissist-morning", ExistingWorkPolicy.REPLACE, req)
        }

        fun scheduleFlush(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(workDataOf(KEY_FLUSH_ONLY to true))
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("aissist-flush", ExistingWorkPolicy.KEEP, req)
        }

        fun syncNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).build()
            WorkManager.getInstance(context).enqueueUniqueWork("aissist-sync-now", ExistingWorkPolicy.REPLACE, req)
        }
    }
}

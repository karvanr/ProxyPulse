package com.example.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules idempotent periodic background collection & testing via WorkManager.
 * Enforces WorkManager's 15-minute minimum periodic interval and requires connected network + battery not low.
 */
@Singleton
class WorkScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun scheduleOrUpdatePeriodicSync(
        intervalMinutes: Int,
        enabled: Boolean = true,
        policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE
    ) {
        val workManager = WorkManager.getInstance(context)
        if (!enabled) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME)
            return
        }
        val request = buildPeriodicWorkRequest(intervalMinutes)
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK_NAME,
            policy,
            request
        )
    }

    fun triggerImmediateSync() {
        val request = buildOneTimeWorkRequest()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_ONETIME_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun cancelAllScheduledSync() {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME)
        workManager.cancelUniqueWork(UNIQUE_ONETIME_WORK_NAME)
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "proxypulse_periodic_collect_and_test"
        const val UNIQUE_ONETIME_WORK_NAME = "proxypulse_immediate_collect_and_test"
        const val MIN_PERIODIC_INTERVAL_MINUTES = 15
        const val MAX_PERIODIC_INTERVAL_MINUTES = 720
        const val WORK_TAG = "proxypulse_auto_sync"

        fun clampIntervalMinutes(requestedMinutes: Int): Int =
            requestedMinutes.coerceIn(MIN_PERIODIC_INTERVAL_MINUTES, MAX_PERIODIC_INTERVAL_MINUTES)

        fun defaultConstraints(): Constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        fun buildPeriodicWorkRequest(intervalMinutes: Int): PeriodicWorkRequest {
            val effectiveMinutes = clampIntervalMinutes(intervalMinutes).toLong()
            return PeriodicWorkRequestBuilder<AutoCollectAndTestWorker>(
                effectiveMinutes,
                TimeUnit.MINUTES
            )
                .setConstraints(defaultConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .addTag(WORK_TAG)
                .build()
        }

        fun buildOneTimeWorkRequest(): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<AutoCollectAndTestWorker>()
                .setConstraints(defaultConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .addTag(WORK_TAG)
                .build()
        }
    }
}

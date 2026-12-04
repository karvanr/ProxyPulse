package com.example.worker

import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import com.example.domain.testing.ConcurrencyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ConcurrencyAndWorkSchedulerTest {

    @Test
    fun `ConcurrencyPolicy lowers default on low-RAM devices and respects user overrides`() {
        assertEquals(
            ConcurrencyPolicy.LOW_RAM_DEFAULT_CONCURRENCY,
            ConcurrencyPolicy.defaultConcurrency(isLowRam = true)
        )
        assertEquals(
            ConcurrencyPolicy.STANDARD_DEFAULT_CONCURRENCY,
            ConcurrencyPolicy.defaultConcurrency(isLowRam = false)
        )
        assertTrue(
            ConcurrencyPolicy.defaultConcurrency(isLowRam = true) <
                ConcurrencyPolicy.defaultConcurrency(isLowRam = false)
        )

        assertEquals(22, ConcurrencyPolicy.resolveEffectiveConcurrency(userConfigured = 22, isLowRam = true))
        assertEquals(ConcurrencyPolicy.MIN_CONCURRENCY, ConcurrencyPolicy.resolveEffectiveConcurrency(0, isLowRam = false))
        assertEquals(ConcurrencyPolicy.MAX_CONCURRENCY, ConcurrencyPolicy.resolveEffectiveConcurrency(99, isLowRam = false))
    }

    @Test
    fun `WorkScheduler enforces 15-minute minimum and battery-not-low + connected network constraints`() {
        assertEquals(15, WorkScheduler.clampIntervalMinutes(1))
        assertEquals(15, WorkScheduler.clampIntervalMinutes(14))
        assertEquals(30, WorkScheduler.clampIntervalMinutes(30))
        assertEquals(720, WorkScheduler.clampIntervalMinutes(2000))

        val request = WorkScheduler.buildPeriodicWorkRequest(intervalMinutes = 5)
        val spec = request.workSpec
        assertEquals(TimeUnit.MINUTES.toMillis(15), spec.intervalDuration)
        assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
        assertTrue(spec.constraints.requiresBatteryNotLow())
        assertEquals(BackoffPolicy.EXPONENTIAL, spec.backoffPolicy)
        assertTrue(request.tags.contains(WorkScheduler.WORK_TAG))
    }
}

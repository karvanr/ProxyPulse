package com.example.domain.testing

import android.app.ActivityManager
import android.content.Context

/**
 * Determines default and user-overridden concurrency limits for the testing engine.
 * Low-RAM devices (`ActivityManager.isLowRamDevice == true`) use a conservative default
 * to avoid memory pressure when probing multiple endpoints concurrently.
 */
object ConcurrencyPolicy {
    const val LOW_RAM_DEFAULT_CONCURRENCY = 6
    const val STANDARD_DEFAULT_CONCURRENCY = 15
    const val MIN_CONCURRENCY = 1
    const val MAX_CONCURRENCY = 50

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.isLowRamDevice
    }

    fun defaultConcurrency(isLowRam: Boolean): Int =
        if (isLowRam) LOW_RAM_DEFAULT_CONCURRENCY else STANDARD_DEFAULT_CONCURRENCY

    fun defaultForContext(context: Context): Int =
        defaultConcurrency(isLowRamDevice(context))

    fun resolveEffectiveConcurrency(userConfigured: Int?, isLowRam: Boolean): Int =
        (userConfigured ?: defaultConcurrency(isLowRam)).coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
}

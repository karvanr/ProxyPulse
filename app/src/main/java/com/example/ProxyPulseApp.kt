package com.example

import android.app.Application
import android.os.Looper
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.SourceRepository
import com.example.vpn.ProxyVpnService
import com.example.vpn.VpnConnectionManager
import com.example.worker.StartupAutomationCoordinator
import com.example.worker.WorkScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class ProxyPulseApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var workScheduler: WorkScheduler

    @Inject
    lateinit var vpnConnectionManager: VpnConnectionManager

    @Inject
    lateinit var sourceRepository: SourceRepository

    @Inject
    lateinit var startupAutomationCoordinator: StartupAutomationCoordinator

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        installBackgroundCrashGuard()
        schedulePeriodicSyncOnStartup()
        appScope.launch {
            sourceRepository.initializeBuiltInSources()
            vpnConnectionManager.reconcileAfterProcessDeath(
                serviceRunning = ProxyVpnService.isServiceAlive.get()
            )
            startupAutomationCoordinator.startIfNeeded()
        }
    }

    /**
     * Safety net against the process aborting at the END of a config test run.
     *
     * A finished test run triggers a burst of teardown work off the main thread: native
     * `libbox` service closes (`boxService.close()` via JNI) for every concurrent probe, plus
     * DB writes (`trimHistoryForConfig`, `updateTestMetricsExtended`, auto-removal). If any of
     * that throws on a background thread (OkHttp dispatcher, `Dispatchers.IO`/`Default`, or a
     * native callback), and nothing catches it, it reaches the default
     * `Thread.UncaughtExceptionHandler` and the Android runtime **aborts the whole process** —
     * which presents to the user as "the app closes when testing finishes".
     *
     * This guard catches background-thread throwables so a single failing probe teardown
     * degrades that one operation instead of killing the app. The main thread is deliberately
     * left to the platform default handler so genuine UI-thread crashes still surface.
     */
    private fun installBackgroundCrashGuard() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val isBackground = thread !== Looper.getMainLooper().thread
            if (!isBackground) {
                // Preserve platform behavior for real UI-thread crashes.
                previous?.uncaughtException(thread, throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            Log.e(
                "ProxyPulseCrashGuard",
                "Caught background-thread exception on ${thread.name}; keeping process alive",
                throwable
            )
            // Swallow: the coroutine/worker that spawned the task observes the failure and
            // reports it through its own state; the process and remaining probes continue.
        }
    }

    private fun schedulePeriodicSyncOnStartup() {
        appScope.launch {
            var isInitialEmission = true
            userPreferencesRepository.settingsFlow
                .map { it.autoUpdateEnabled to it.autoUpdateIntervalMinutes }
                .distinctUntilChanged()
                .collect { (enabled, intervalMinutes) ->
                    val policy = if (isInitialEmission) {
                        isInitialEmission = false
                        ExistingPeriodicWorkPolicy.KEEP
                    } else {
                        ExistingPeriodicWorkPolicy.UPDATE
                    }
                    workScheduler.scheduleOrUpdatePeriodicSync(
                        intervalMinutes = intervalMinutes,
                        enabled = enabled,
                        policy = policy
                    )
                }
        }
    }
}

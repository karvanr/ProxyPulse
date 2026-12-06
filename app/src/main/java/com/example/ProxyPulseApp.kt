package com.example

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.SourceRepository
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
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

    @Inject
    lateinit var diagnosticLogger: DiagnosticLogger

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        diagnosticLogger.installGlobalExceptionHandler()
        registerLifecycleDiagnostics()
        schedulePeriodicSyncOnStartup()
        appScope.launch(Dispatchers.IO) {
            diagnosticLogger.recordPreviousProcessExitReasons()
        }
        appScope.launch {
            sourceRepository.initializeBuiltInSources()
            vpnConnectionManager.reconcileAfterProcessDeath(
                serviceRunning = ProxyVpnService.isServiceAlive.get()
            )
            startupAutomationCoordinator.startIfNeeded()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::diagnosticLogger.isInitialized) {
            diagnosticLogger.logEvent(
                type = DiagnosticEventType.APPLICATION_LIFECYCLE_CHANGED,
                stage = "onTrimMemory",
                detail = "level=$level"
            )
        }
    }

    private fun registerLifecycleDiagnostics() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                diagnosticLogger.logEvent(
                    type = DiagnosticEventType.APPLICATION_LIFECYCLE_CHANGED,
                    stage = "activity_created",
                    detail = activity.javaClass.simpleName
                )
            }

            override fun onActivityStarted(activity: Activity) = Unit

            override fun onActivityResumed(activity: Activity) {
                diagnosticLogger.logEvent(
                    type = DiagnosticEventType.APPLICATION_LIFECYCLE_CHANGED,
                    stage = "activity_resumed",
                    detail = activity.javaClass.simpleName
                )
            }

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                diagnosticLogger.logEvent(
                    type = DiagnosticEventType.APPLICATION_LIFECYCLE_CHANGED,
                    stage = "activity_stopped",
                    detail = activity.javaClass.simpleName
                )
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                diagnosticLogger.logEvent(
                    type = DiagnosticEventType.APPLICATION_LIFECYCLE_CHANGED,
                    stage = "activity_destroyed",
                    detail = "${activity.javaClass.simpleName} finishing=${activity.isFinishing}",
                    flushImmediately = true
                )
            }
        })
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

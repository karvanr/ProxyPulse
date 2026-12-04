package com.example

import android.app.Application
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
        schedulePeriodicSyncOnStartup()
        appScope.launch {
            sourceRepository.initializeBuiltInSources()
            vpnConnectionManager.reconcileAfterProcessDeath(
                serviceRunning = ProxyVpnService.isServiceAlive.get()
            )
            startupAutomationCoordinator.startIfNeeded()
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

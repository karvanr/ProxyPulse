package com.example.vpn

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decoupled hook to trigger Android AppWidget updates from [VpnConnectionManager] without
 * coupling unit tests to Android's [android.appwidget.AppWidgetManager] singleton.
 */
fun interface WidgetStateUpdater {
    fun requestWidgetUpdate()
}

@Singleton
class AndroidWidgetStateUpdater @Inject constructor(
    @ApplicationContext private val context: Context
) : WidgetStateUpdater {
    override fun requestWidgetUpdate() {
        ProxyPulseWidgetProvider.requestWidgetRefresh(context)
    }
}

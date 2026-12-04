package com.example.vpn

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Triggers Quick Settings Tile refreshes when [ProxyQuickSettingsTileService] uses `ACTIVE_TILE=true`.
 */
fun interface TileStateUpdater {
    fun requestTileUpdate()
}

@Singleton
class AndroidTileStateUpdater @Inject constructor(
    @ApplicationContext private val context: Context
) : TileStateUpdater {
    override fun requestTileUpdate() {
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, ProxyQuickSettingsTileService::class.java)
            )
        }
    }
}

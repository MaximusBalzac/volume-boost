package com.maximus.volumeboost

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Quick Settings tile that toggles volume boost on/off using the last saved level.
 */
class BoostTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var listenJob: Job? = null

    /** Follow the saved state while the shade is open, so the tile tracks changes made elsewhere. */
    override fun onStartListening() {
        super.onStartListening()
        val prefs = BoostPreferences(applicationContext)
        listenJob?.cancel()
        listenJob = scope.launch {
            combine(prefs.boostEnabled, prefs.boostLevel, ::Pair).collect { (enabled, level) ->
                refreshTile(enabled, level.roundToInt())
            }
        }
    }

    override fun onStopListening() {
        listenJob?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val prefs = BoostPreferences(applicationContext)
            if (prefs.boostEnabled.first()) {
                prefs.setBoostEnabled(false)
                BoostForegroundService.stop(applicationContext)
            } else {
                val level = prefs.boostLevel.first()
                prefs.setBoostEnabled(true)
                if (!BoostForegroundService.start(applicationContext, level)) {
                    prefs.setBoostEnabled(false)
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshTile(enabled: Boolean, level: Int) {
        val tile = qsTile ?: return
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.contentDescription = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (enabled) {
                getString(R.string.tile_subtitle_on, level)
            } else {
                getString(R.string.tile_subtitle_off)
            }
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_speaker)
        tile.updateTile()
    }
}

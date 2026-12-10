package com.simoneluconi.btcarkey.link

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.simoneluconi.btcarkey.BtCarKeyApp
import com.simoneluconi.btcarkey.EventLog
import com.simoneluconi.btcarkey.R

/**
 * Lock and unlock on the status bar. Each tap is one command for the selected car; the phone is
 * unlocked first when the shade was pulled down over the lock screen. The tiles share
 * [QuickCommandService].
 */
class LockTileService : TileService() {
    override fun onStartListening() = show(R.string.action_lock)

    override fun onClick() {
        unlockAndRun { send(QuickCommandService.ACTION_LOCK) }
    }

    companion object {
        fun requestUpdate(context: Context) =
            requestListeningState(context, ComponentName(context, LockTileService::class.java))
    }
}

class UnlockTileService : TileService() {
    override fun onStartListening() = show(R.string.action_unlock)

    override fun onClick() {
        unlockAndRun { send(QuickCommandService.ACTION_UNLOCK) }
    }

    companion object {
        fun requestUpdate(context: Context) =
            requestListeningState(context, ComponentName(context, UnlockTileService::class.java))
    }
}

private fun TileService.show(label: Int) {
    val tile = qsTile ?: return
    val app = application as BtCarKeyApp
    val device = app.store.selected.value?.let(app.store::device)
    tile.label = getString(label)
    tile.subtitle = ShortcutFeedback.text ?: device?.name
    tile.state = if (device == null) Tile.STATE_UNAVAILABLE else Tile.STATE_INACTIVE
    tile.updateTile()
}

private fun TileService.send(action: String) {
    try {
        startForegroundService(QuickCommandService.intent(this, action))
    } catch (e: Exception) {
        EventLog.log("Shortcut: tile start refused (${e.javaClass.simpleName})")
    }
}

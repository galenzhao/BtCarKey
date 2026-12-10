package com.simoneluconi.btcarkey.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.simoneluconi.btcarkey.BtCarKeyApp
import com.simoneluconi.btcarkey.EventLog
import com.simoneluconi.btcarkey.MainActivity
import com.simoneluconi.btcarkey.R
import com.simoneluconi.btcarkey.history.OpSource
import com.simoneluconi.btcarkey.protocol.CarCommand
import com.simoneluconi.btcarkey.settings.HomeAction
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One lock or unlock from the status bar or the home widget, with the app closed. A foreground
 * service of type connectedDevice for the few seconds the link takes: connect if nobody else is
 * holding it, send the command the way the home button is configured, then let go. Taps queue, so
 * the link is not dropped between two that arrived together.
 */
class QuickCommandService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = Mutex()
    private val pending = AtomicInteger(0)
    private val app get() = application as BtCarKeyApp
    private var alive = false
    /** This instance acquired the link, so destroying it releases only its own hold. */
    private var holding = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
        try {
            ServiceCompat.startForeground(
                this, ONGOING_ID, ongoing(getString(R.string.shortcut_connecting, carName())),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
            alive = true
        } catch (e: Exception) {
            EventLog.log("Shortcut: can't start now (${e.javaClass.simpleName})")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = when (intent?.action) {
            ACTION_LOCK -> CarCommand.LOCK
            ACTION_UNLOCK -> CarCommand.UNLOCK
            else -> null
        }
        if (!alive || command == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        pending.incrementAndGet()
        scope.launch {
            gate.withLock { perform(command) }
            if (pending.decrementAndGet() == 0) {
                ServiceCompat.stopForeground(this@QuickCommandService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                releaseHold()
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releaseHold()
        super.onDestroy()
    }

    /** The system asks a short service to stop; this one is connectedDevice, and stops itself too. */
    @Deprecated("Kept so a timeout still ends the command")
    override fun onTimeout(startId: Int) {
        EventLog.log("Shortcut: the system stopped the command")
        stopSelf()
    }

    private suspend fun perform(command: CarCommand) {
        val serial = app.store.selected.value
        val name = carName()
        val connecting = getString(R.string.shortcut_connecting, name)
        ShortcutFeedback.show(connecting)
        CarKeyWidget.refresh(this)
        refreshTiles()
        updateOngoing(connecting)
        try {
            withTimeout(RUN_MS) {
                show(command, send(command, serial))
            }
        } catch (e: TimeoutCancellationException) {
            EventLog.log("Shortcut: gave up")
            val failed = CommandResult.Failed(command, "Not connected")
            app.history.record(failed, OpSource.MANUAL, serial)
            show(command, failed)
        }
    }

    private fun show(command: CarCommand, result: CommandResult) {
        val text = describe(command, result)
        ShortcutFeedback.show(text)
        CarKeyWidget.refresh(this)
        refreshTiles()
        result(command, text)
    }

    private suspend fun send(command: CarCommand, serial: String?): CommandResult {
        if (serial == null) {
            val failed = CommandResult.Failed(command, "Not connected")
            app.history.record(failed, OpSource.MANUAL, null)
            return failed
        }
        hold()
        val state = withTimeoutOrNull(CONNECT_MS) {
            app.controller.state.first { settled(it, serial) }
        }
        if (state is LinkState.Ready && state.serial == serial) {
            val action = if (command == CarCommand.LOCK) HomeAction.LOCK else HomeAction.UNLOCK
            return app.controller.execute(command, app.settings.actionConfig(action))
        }
        val failed = CommandResult.Failed(command, "Not connected")
        app.history.record(failed, OpSource.MANUAL, serial)
        return failed
    }

    /** Ready to send, or a state that will not become ready by waiting. */
    private fun settled(state: LinkState, serial: String): Boolean = when (state) {
        is LinkState.Ready -> state.serial == serial
        is LinkState.Problem, is LinkState.NeedsPassword -> true
        LinkState.BluetoothOff, LinkState.NeedsPermission, LinkState.NoDevice -> true
        else -> false
    }

    private fun describe(command: CarCommand, result: CommandResult): String {
        val label = getString(if (command == CarCommand.LOCK) R.string.action_lock else R.string.action_unlock)
        return when (result) {
            is CommandResult.Done -> getString(R.string.result_done, label)
            is CommandResult.Unconfirmed -> getString(R.string.result_unconfirmed, label)
            is CommandResult.Failed ->
                if (result.reason == "Not connected") getString(R.string.history_why_offline)
                else getString(R.string.result_failed, label)
        }
    }

    private fun hold() {
        if (holding) return
        holding = true
        app.controller.acquireCommandBurst()
    }

    private fun releaseHold() {
        if (!holding) return
        holding = false
        app.controller.releaseCommandBurst()
    }

    private fun carName(): String =
        app.store.selected.value?.let { app.store.device(it)?.name }?.takeIf { it.isNotBlank() }
            ?: getString(R.string.shortcut_no_car)

    private fun refreshTiles() {
        LockTileService.requestUpdate(this)
        UnlockTileService.requestUpdate(this)
    }

    private fun updateOngoing(text: String) {
        getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing(text))
    }

    private fun ongoing(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun result(command: CarCommand, text: String) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (command == CarCommand.LOCK) R.string.action_lock else R.string.action_unlock))
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_ID, notification)
    }

    companion object {
        const val ACTION_LOCK = "com.simoneluconi.btcarkey.shortcut.LOCK"
        const val ACTION_UNLOCK = "com.simoneluconi.btcarkey.shortcut.UNLOCK"
        private const val CHANNEL_ONGOING = "shortcut_ongoing"
        private const val CHANNEL_RESULT = "shortcut_result"
        private const val ONGOING_ID = 30
        private const val RESULT_ID = 31
        /** How long to wait for the box before giving up. The low-power wait is not for a tap. */
        private const val CONNECT_MS = 20_000L
        /** Connect, then the longest press sequence the settings allow, with room to spare. */
        private const val RUN_MS = 90_000L

        fun createChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ONGOING, context.getString(R.string.shortcut_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, context.getString(R.string.shortcut_channel_result), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

        fun intent(context: Context, action: String): Intent =
            Intent(context, QuickCommandService::class.java).setAction(action)
    }
}

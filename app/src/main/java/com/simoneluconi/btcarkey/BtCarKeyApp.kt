package com.simoneluconi.btcarkey

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.simoneluconi.btcarkey.battery.BatteryHistory
import com.simoneluconi.btcarkey.battery.BatteryReminder
import com.simoneluconi.btcarkey.history.OperationHistory
import com.simoneluconi.btcarkey.keys.DeviceStore
import com.simoneluconi.btcarkey.link.CarKeyController
import com.simoneluconi.btcarkey.link.CommandResult
import com.simoneluconi.btcarkey.protocol.CarCommand
import com.simoneluconi.btcarkey.link.CarKeyWidget
import com.simoneluconi.btcarkey.link.LockTileService
import com.simoneluconi.btcarkey.link.ShortcutFeedback
import com.simoneluconi.btcarkey.link.UnlockTileService
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import com.simoneluconi.btcarkey.link.KeepConnectedService
import com.simoneluconi.btcarkey.settings.AppSettings
import com.simoneluconi.btcarkey.smart.CompanionLink
import com.simoneluconi.btcarkey.smart.PhoneState
import com.simoneluconi.btcarkey.smart.SmartEntry
import com.simoneluconi.btcarkey.smart.SmartEntrySettings
import com.simoneluconi.btcarkey.smart.SmartNotifications
import com.simoneluconi.btcarkey.smart.SmartWaitService

class BtCarKeyApp : Application() {
    private val scope = MainScope()
    lateinit var store: DeviceStore
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var controller: CarKeyController
        private set
    lateinit var history: OperationHistory
        private set
    lateinit var smart: SmartEntrySettings
        private set
    lateinit var battery: BatteryHistory
        private set

    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)
        Diagnostics.logCrashes()
        EventLog.log("App started, ${PhoneState.describe(this)}")
        watchScreen()
        store = DeviceStore(this)
        settings = AppSettings(this)
        smart = SmartEntrySettings(this)
        Diagnostics.start(this, smart, scope)
        history = OperationHistory(this)
        battery = BatteryHistory(this)
        battery.onRecorded = { serial ->
            BatteryReminder.check(this, battery, serial, store.device(serial)?.name?.ifBlank { null } ?: serial)
        }
        controller = CarKeyController(this, store, history, battery)
        // Presence watching is tied to the address the box had when smart unlock was turned on
        store.onMacChanged = { serial, oldMac -> SmartEntry.onMacChanged(this, serial, oldMac) }
        store.onRemoved = { serial, mac ->
            SmartEntry.onRemoved(this, serial, mac)
            battery.forget(serial)
        }
        SmartEntry.refresh(this)
        // A lock from the app also closes a car smart unlock may have left open
        scope.launch {
            controller.results.collect {
                if (it is CommandResult.Failed) return@collect
                when (it.command) {
                    CarCommand.LOCK -> SmartEntry.onCarLocked(this@BtCarKeyApp)
                    CarCommand.UNLOCK -> SmartEntry.onOpened(this@BtCarKeyApp)
                    else -> Unit
                }
            }
        }
        // The home widget names the selected car; the first value is applied when the widget is placed
        scope.launch {
            store.selected.drop(1).collect {
                ShortcutFeedback.clear()
                CarKeyWidget.refresh(this@BtCarKeyApp)
                LockTileService.requestUpdate(this@BtCarKeyApp)
                UnlockTileService.requestUpdate(this@BtCarKeyApp)
            }
        }
        // Presence watching survives in the system, asking again is harmless and repairs a lost one
        smart.enabledSerial.value?.let(store::device)?.mac?.let { CompanionLink.startObserving(this, it) }
        SmartWaitService.sync(this)
        // A pause lasts until the driver resumes: its notification comes back after a reboot or an update
        if (smart.enabledSerial.value != null && smart.paused.value) SmartNotifications.showPaused(this)
        // Connected while the app is on screen, released shortly after it leaves (battery),
        // unless the driver asked to stay connected
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                controller.onForeground()
                // Android only lets a foreground service start while the app is visible
                syncKeepConnected()
                SmartWaitService.onAppOpened(this@BtCarKeyApp)
            }

            override fun onStop(owner: LifecycleOwner) = controller.onBackground()
        })
    }

    /** Screen on, screen off, and unlock: the process has to be alive to hear them. */
    private fun watchScreen() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val which = when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> "turned off"
                    Intent.ACTION_SCREEN_ON -> "turned on"
                    Intent.ACTION_USER_PRESENT -> "unlocked"
                    else -> return
                }
                EventLog.log("Smart: screen $which, ${PhoneState.describe(context)}, ${PhoneState.battery(context)}")
            }
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /**
     * Turns Stay connected on or off (call while visible). It and smart unlock exclude each other:
     * a box kept linked never advertises, so Android can't tell when the car comes and goes. Returns
     * whether turning it on turned smart unlock off.
     */
    fun setKeepConnected(on: Boolean): Boolean {
        settings.setKeepConnected(on)
        val smartOff = on && smart.enabledSerial.value != null
        if (smartOff) {
            EventLog.log("Stay connected on: turning smart unlock off (the box wouldn't advertise)")
            SmartEntry.disable(this)
        }
        syncKeepConnected()
        return smartOff
    }

    /** Starts or stops the background connection to match the setting (call while visible). */
    fun syncKeepConnected() {
        KeepConnectedService.sync(this, settings.keepConnected.value && store.selected.value != null)
    }
}

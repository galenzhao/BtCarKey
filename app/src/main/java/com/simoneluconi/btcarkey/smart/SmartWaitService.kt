package com.simoneluconi.btcarkey.smart

import android.app.AlarmManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.simoneluconi.btcarkey.BtCarKeyApp
import com.simoneluconi.btcarkey.EventLog

/**
 * "Find the car with the screen off" (optional): some phones suspend the system's presence scan
 * while the screen is off, so the arrival is noticed only when the driver takes the phone out.
 * Meanwhile this keeps an autoConnect request pending: no scan of ours and no polling, the Bluetooth
 * controller connects when the box is in reach, and that is the arrival. The visit itself is
 * [SmartEntryService]'s as always; the system's presence events keep working alongside.
 *
 * The other way, instead of the pending request: have the system start its search again after each
 * screen off ([SmartEntry.rewatch]), since only the scans already running then are suspended.
 *
 * A foreground service (connectedDevice) because both live only as long as the process.
 */
class SmartWaitService : Service() {
    private val app get() = application as BtCarKeyApp
    private val handler = Handler(Looper.getMainLooper())
    private val alarms by lazy { getSystemService(AlarmManager::class.java) }
    private val alarm = AlarmManager.OnAlarmListener { arm() }
    /** Holds the CPU from the link coming up until the visit takes over with its own lock. */
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BtCarKey:wait").apply {
            setReferenceCounted(false)
        }
    }
    /** Pausing because the car was still in reach: a real departure ends that early. */
    private var pausedInReach = false
    /** The box needs the driver (wrong key...): no connecting until the app is opened. */
    private var blocked = false
    private var idleVisits = 0
    private var screenWatched = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!app.smart.rewatch.value || stoppedWatching) return
            wakeLock.acquire(REWATCH_WAKE_MS)
            handler.removeCallbacks(rewatch)
            // After the Bluetooth stack has suspended what was running
            handler.postDelayed(rewatch, REWATCH_DELAY_MS)
        }
    }
    private val rewatch = Runnable {
        when {
            getSystemService(PowerManager::class.java).isInteractive -> Unit
            SmartEntryService.running || app.controller.connected -> EventLog.log("Smart: screen off, linked: not looking again")
            else -> {
                EventLog.log("Smart: screen off, asking the system to look for the car again")
                wakeLock.acquire(REWATCH_WAKE_MS)
                SmartEntry.rewatch(app, stop = true)
                stoppedWatching = true
                handler.postDelayed(watchAgain, REWATCH_GAP_MS)
            }
        }
    }
    /** Between the two halves of [SmartEntry.rewatch]: the second must always follow. */
    private var stoppedWatching = false
    private val watchAgain = Runnable(::finishRewatch)

    private fun finishRewatch() {
        if (!stoppedWatching) return
        stoppedWatching = false
        SmartEntry.rewatch(app, stop = false)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(this, SmartNotifications.WAITING_ID, SmartNotifications.waiting(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            EventLog.log("Smart: can't wait for the link now (${e.javaClass.simpleName})")
            stopSelf()
            return
        }
        instance = this
        app.controller.onSmartLink = ::onLink
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenWatched = true
        EventLog.log("Smart: finding the car with the screen off is on (${if (app.smart.waitForLink.value) "waiting for the link" else "looking again"})")
        arm()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    /** Starts waiting, unless something says not now. */
    private fun arm() {
        alarms.cancel(alarm)
        pausedInReach = false
        if (!wanted(app)) return stopSelf()
        waitsForLink = app.smart.waitForLink.value
        if (!waitsForLink) return app.controller.setSmartWaiting(false)
        // The visit's end calls back
        if (SmartEntryService.running || blocked) return
        SmartEntry.expireSuspension(app)
        val serial = app.smart.enabledSerial.value ?: return
        when {
            app.smart.suspendedAt.value != null && !app.smart.leftOpen.value -> pause(SUSPENDED_MS, "smart unlock is suspended")
            // Linked for the app on screen: that is no arrival
            app.controller.connected -> pause(LINKED_MS, "already connected")
            else -> {
                if (app.store.selected.value != serial) app.store.select(serial)
                EventLog.log("Smart: waiting for the car's link, ${PhoneState.describe(this)}")
                app.controller.setSmartWaiting(true)
            }
        }
    }

    /** The setting [arm] last worked for. */
    private var waitsForLink = false

    private fun onModeChanged() {
        if (waitsForLink != app.smart.waitForLink.value) arm()
    }

    private fun pause(ms: Long, why: String) {
        EventLog.log("Smart: waiting for the link again in ${ms / 1000} s ($why)")
        alarms.cancel(alarm)
        // Inexact and without permission: later is fine, and it wakes the CPU, unlike a delay
        alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ms, "BtCarKey:wait", alarm, handler)
    }

    /** The awaited link came up: the car is here. */
    private fun onLink() {
        wakeLock.acquire(HANDOVER_MS)
        EventLog.log("Smart: the car's link came up while waiting, ${PhoneState.describe(this)}")
        SmartEntry.onWaitedLink(this)
        handler.postDelayed({
            if (instance === this && !SmartEntryService.running && app.controller.smartWaiting) {
                EventLog.log("Smart: the visit didn't start")
                app.controller.setSmartWaiting(false)
                onVisitEnded(used = false, inReach = true, needsDriver = false)
            }
        }, HANDOVER_CHECK_MS)
    }

    private fun onVisitStarted() {
        alarms.cancel(alarm)
        app.controller.setSmartWaiting(false)
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun onVisitEnded(used: Boolean, inReach: Boolean, needsDriver: Boolean) {
        if (!wanted(app)) return stopSelf()
        if (!app.smart.waitForLink.value) {
            // The screen may have turned off during the visit, when there was nothing to restart
            wakeLock.acquire(REWATCH_WAKE_MS)
            handler.postDelayed(rewatch, REWATCH_DELAY_MS)
            return
        }
        if (needsDriver) {
            blocked = true
            EventLog.log("Smart: not waiting for the link until the app is opened")
            return
        }
        idleVisits = if (used) 0 else idleVisits + 1
        pausedInReach = inReach
        pause(SmartWaitPolicy.pauseMs(idleVisits, inReach), if (inReach) "the car is still in reach" else "the car is gone")
    }

    override fun onDestroy() {
        if (screenWatched) unregisterReceiver(screenOff)
        if (instance === this) {
            instance = null
            alarms.cancel(alarm)
            handler.removeCallbacksAndMessages(null)
            finishRewatch()
            app.controller.onSmartLink = null
            app.controller.setSmartWaiting(false)
            if (wakeLock.isHeld) wakeLock.release()
            EventLog.log("Smart: finding the car with the screen off is off")
        }
        super.onDestroy()
    }

    companion object {
        private const val LINKED_MS = 60_000L
        private const val SUSPENDED_MS = 30 * 60_000L
        private const val HANDOVER_MS = 30_000L
        private const val REWATCH_DELAY_MS = 2_000L
        private const val REWATCH_GAP_MS = 3_000L
        private const val REWATCH_WAKE_MS = 6_000L
        private const val HANDOVER_CHECK_MS = 15_000L

        private var instance: SmartWaitService? = null

        private fun wanted(app: BtCarKeyApp): Boolean =
            (app.smart.waitForLink.value || app.smart.rewatch.value) && app.smart.enabledSerial.value != null && !app.smart.paused.value

        /** Starts or stops the service to match the settings; the companion association allows it from the background. */
        fun sync(app: BtCarKeyApp) {
            val intent = Intent(app, SmartWaitService::class.java)
            when {
                !wanted(app) -> if (instance != null) app.stopService(intent)
                instance == null -> runCatching { ContextCompat.startForegroundService(app, intent) }
                    .onFailure { EventLog.log("Smart: waiting refused (${it.javaClass.simpleName})") }
                // The other way may have been chosen
                else -> instance?.onModeChanged()
            }
        }

        /** The driver opened the app: a problem that needed them may be solved. */
        fun onAppOpened(app: BtCarKeyApp) {
            sync(app)
            val service = instance ?: return
            if (service.blocked) {
                service.blocked = false
                service.pause(LINKED_MS, "the app was opened")
            }
        }

        fun onVisitStarted() = instance?.onVisitStarted()

        /**
         * [used]: the visit unlocked or locked. [inReach]: it ended with the car still linked.
         * [needsDriver]: it ended on a problem that only the driver can solve.
         */
        fun onVisitEnded(used: Boolean, inReach: Boolean, needsDriver: Boolean) =
            instance?.onVisitEnded(used, inReach, needsDriver)

        /** The system saw the car leave: no reason to keep pausing. */
        fun onDeparted() {
            val service = instance ?: return
            if (!service.pausedInReach) return
            service.pausedInReach = false
            service.pause(SmartWaitPolicy.pauseMs(service.idleVisits, inReach = false), "the car is gone")
        }
    }
}

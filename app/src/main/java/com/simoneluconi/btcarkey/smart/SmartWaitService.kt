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
import com.simoneluconi.btcarkey.auth.Serials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    private val alarm = AlarmManager.OnAlarmListener {
        EventLog.log("Smart: the pause is over after ${(SystemClock.elapsedRealtime() - pausedAt) / 1000} s, ${PhoneState.describe(this)}")
        arm()
    }
    private var pausedAt = 0L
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
            searchSuspended = true
            if (listenJob != null) {
                // Our own scan has just been stopped too, on those phones
                wakeLock.acquire(REWATCH_WAKE_MS)
                startListening(REWATCH_DELAY_MS)
            }
            if (app.smart.rewatch.value || pausing) rewatchSoon()
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** Following the signal of a car too far to connect, instead of trying to connect all the time. */
    private var listenJob: Job? = null
    private val gate = SignalGate()
    private var heardAt = 0L
    private var heard = 0
    private var best = Int.MAX_VALUE
    private val silenceAlarm = AlarmManager.OnAlarmListener { checkSilence() }

    /** Between two waits for the link: the system's search is then all that watches for the car. */
    private var pausing = false
    /** The screen turned off since the system's search last started: some phones have stopped it. */
    private var searchSuspended = false

    private fun rewatchSoon() {
        if (stoppedWatching) return
        wakeLock.acquire(REWATCH_WAKE_MS)
        handler.removeCallbacks(rewatch)
        // After the Bluetooth stack has suspended what was running
        handler.postDelayed(rewatch, REWATCH_DELAY_MS)
    }

    private val rewatch = Runnable {
        when {
            interactive -> Unit
            // Waiting for the link again meanwhile
            app.controller.smartWaiting -> Unit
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
    private val interactive get() = getSystemService(PowerManager::class.java).isInteractive
    /** Between the two halves of [SmartEntry.rewatch]: the second must always follow. */
    private var stoppedWatching = false
    private val watchAgain = Runnable(::finishRewatch)

    private fun finishRewatch() {
        if (!stoppedWatching) return
        stoppedWatching = false
        if (!interactive) searchSuspended = false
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
        app.controller.onSmartWeak = ::onWeakSignal
        searchSuspended = !interactive
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenWatched = true
        EventLog.log("Smart: finding the car with the screen off is on (${if (app.smart.waitForLink.value) "waiting for the link" else "looking again"})")
        arm()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    /** Starts waiting, unless something says not now. */
    private fun arm() {
        alarms.cancel(alarm)
        stopListening()
        pausedInReach = false
        pausing = false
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
        EventLog.log("Smart: waiting for the link again within ${ms / 1000} s ($why)")
        alarms.cancel(alarm)
        // Inexact and without permission, and it wakes the CPU, unlike a delay
        alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + SmartWaitPolicy.alarmDelayMs(ms), "BtCarKey:wait", alarm, handler)
        pausing = true
        pausedAt = SystemClock.elapsedRealtime()
        if (!interactive && searchSuspended) rewatchSoon()
    }

    /** The car is there but too far to connect. */
    private fun onWeakSignal() {
        if (SmartEntryService.running) return
        app.controller.setSmartWaiting(false)
        listen()
    }

    /**
     * Follows the car's signal until it is worth connecting ([SignalGate]) or it goes silent. The one
     * background scan of the app: low power, only after connecting kept failing, and cheaper than that.
     */
    private fun listen() {
        // A car left unlocked is worth every attempt
        if (app.smart.leftOpen.value) return pause(SmartWaitPolicy.SHORT_MS, "the signal is too weak")
        alarms.cancel(alarm)
        pausing = false
        // Not the first time: the signal it opened at wasn't enough
        if (gateOpened) gate.onFailed()
        gateOpened = false
        EventLog.log("Smart: too far to connect, following the signal until it reaches -${gate.openDbm} dBm, ${PhoneState.describe(this)}")
        heardAt = SystemClock.elapsedRealtime()
        heard = 0
        best = Int.MAX_VALUE
        startListening(0)
        scheduleSilenceCheck()
    }

    private var gateOpened = false

    private fun startListening(delayMs: Long) {
        val serial = app.smart.enabledSerial.value ?: return
        listenJob?.cancel()
        listenJob = scope.launch {
            delay(delayMs)
            app.controller.listenForBoxes().collect { box -> if (Serials.same(box.serial, serial)) onHeard(-box.rssi) }
            // Only a scan that failed ends by itself
            listenJob = null
            alarms.cancel(silenceAlarm)
            pause(SmartWaitPolicy.SHORT_MS, "can't follow the signal")
        }
    }

    private fun stopListening() {
        alarms.cancel(silenceAlarm)
        listenJob?.cancel() ?: return
        listenJob = null
        EventLog.log("Smart: signal heard $heard times" + if (heard > 0) ", at best -$best dBm" else "")
    }

    private fun onHeard(level: Int) {
        val now = SystemClock.elapsedRealtime()
        heardAt = now
        heard++
        best = minOf(best, level)
        val asked = gate.openDbm
        val open = gate.onSample(level, now)
        EventLog.log("Smart: heard -$level, connecting from -$asked, ${PhoneState.describe(this)}", screen = false)
        if (!open) return
        wakeLock.acquire(HANDOVER_MS)
        EventLog.log("Smart: signal at -$level dBm, connecting")
        arm()
        gateOpened = true
    }

    private fun scheduleSilenceCheck() {
        alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + SILENCE_MS, "BtCarKey:listen", silenceAlarm, handler)
    }

    private fun checkSilence() {
        if (listenJob == null) return
        if (SystemClock.elapsedRealtime() - heardAt < SILENCE_MS) return scheduleSilenceCheck()
        EventLog.log("Smart: the car went silent, back to waiting for its link")
        gate.reset()
        arm()
    }

    /** The awaited link came up: the car is here. */
    private fun onLink() {
        wakeLock.acquire(HANDOVER_MS)
        gate.reset()
        gateOpened = false
        EventLog.log("Smart: the car's link came up while waiting, ${PhoneState.describe(this)}")
        SmartEntry.onWaitedLink(this)
        handler.postDelayed({
            if (instance === this && !SmartEntryService.running && app.controller.smartWaiting) {
                EventLog.log("Smart: the visit didn't start")
                app.controller.setSmartWaiting(false)
                onVisitEnded(used = false, reached = true, tooWeak = false, inReach = true, needsDriver = false)
            }
        }, HANDOVER_CHECK_MS)
    }

    private fun onVisitStarted() {
        alarms.cancel(alarm)
        stopListening()
        pausing = false
        app.controller.setSmartWaiting(false)
        // Unless the system's search is about to start again
        if (wakeLock.isHeld && !stoppedWatching) wakeLock.release()
    }

    private fun onVisitEnded(used: Boolean, reached: Boolean, tooWeak: Boolean, inReach: Boolean, needsDriver: Boolean) {
        if (!wanted(app)) return stopSelf()
        if (!app.smart.waitForLink.value) {
            // The screen may have turned off during the visit, when there was nothing to restart
            if (searchSuspended) rewatchSoon()
            return
        }
        if (needsDriver) {
            blocked = true
            EventLog.log("Smart: not waiting for the link until the app is opened")
            return
        }
        if (tooWeak) return listen()
        idleVisits = SmartWaitPolicy.idleVisits(idleVisits, used, reached)
        pausedInReach = inReach
        val why = when {
            !reached -> "never connected"
            inReach -> "the car is still in reach"
            else -> "the car is gone"
        }
        pause(SmartWaitPolicy.pauseMs(idleVisits, reached, inReach), why)
    }

    override fun onDestroy() {
        if (screenWatched) unregisterReceiver(screenOff)
        if (instance === this) {
            instance = null
            alarms.cancel(alarm)
            handler.removeCallbacksAndMessages(null)
            stopListening()
            finishRewatch()
            app.controller.onSmartLink = null
            app.controller.onSmartWeak = null
            app.controller.setSmartWaiting(false)
            if (wakeLock.isHeld) wakeLock.release()
            EventLog.log("Smart: finding the car with the screen off is off")
        }
        scope.cancel()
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
        /** Nothing heard for this long: the car is out of range. */
        private const val SILENCE_MS = 2 * 60_000L

        private var instance: SmartWaitService? = null

        /** Following the signal of a car too far to connect. */
        val listening: Boolean get() = instance?.listenJob != null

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
            } else if (service.listenJob != null) {
                // The app connects now whatever the signal: let that link count as the arrival
                service.arm()
            }
        }

        fun onVisitStarted() = instance?.onVisitStarted()

        /**
         * [used]: the visit unlocked or locked. [reached]: it connected. [tooWeak]: the signal didn't allow it. [inReach]: it ended with the car still linked.
         * [needsDriver]: it ended on a problem that only the driver can solve.
         */
        fun onVisitEnded(used: Boolean, reached: Boolean, tooWeak: Boolean, inReach: Boolean, needsDriver: Boolean) =
            instance?.onVisitEnded(used, reached, tooWeak, inReach, needsDriver)

        /** The system saw the car leave: no reason to keep pausing. */
        fun onDeparted() {
            val service = instance ?: return
            if (!service.pausedInReach) return
            service.pausedInReach = false
            service.pause(SmartWaitPolicy.pauseMs(service.idleVisits, reached = true, inReach = false), "the car is gone")
        }
    }
}

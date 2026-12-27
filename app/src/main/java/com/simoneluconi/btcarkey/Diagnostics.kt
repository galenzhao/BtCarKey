package com.simoneluconi.btcarkey

import android.Manifest
import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.simoneluconi.btcarkey.smart.PhoneState
import com.simoneluconi.btcarkey.smart.SmartEntrySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * What the field log needs besides the app's own steps, to explain a late or missing unlock
 * afterwards: how the last process ended, what the phone allows, its power state, the settings in
 * use. Only events the system sends anyway: nothing here polls or wakes the phone.
 */
internal object Diagnostics {
    fun start(app: Context, smart: SmartEntrySettings, scope: CoroutineScope) {
        lastExit(app)
        conditions(app)
        watchPower(app)
        // The settings now, and again whenever one changes
        scope.launch {
            combine(
                listOf<Flow<Any?>>(
                    smart.enabledSerial, smart.paused, smart.suspendedAt, smart.leftOpen, smart.unlockDbm, smart.lockDbm,
                    smart.returnWindowMin, smart.requirePhoneUnlocked, smart.cooldown, smart.waitForLink, smart.rewatch,
                )
            ) { describe(smart) }.distinctUntilChanged().collect { EventLog.log("Settings: $it") }
        }
    }

    /** A crash reaches the file before the process dies. */
    fun logCrashes() {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                // The kinds and places only: a message could quote anything
                val causes = generateSequence(error) { it.cause }.take(4).joinToString(" <- ") { cause ->
                    cause.javaClass.name + cause.stackTrace.take(8).joinToString("") { " at ${it.className}.${it.methodName}:${it.lineNumber}" }
                }
                EventLog.log("App crashed on ${thread.name}: $causes")
                EventLog.flush()
            }
            next?.uncaughtException(thread, error)
        }
    }

    private fun describe(smart: SmartEntrySettings): String = listOf(
        "smart unlock ${if (smart.enabledSerial.value != null) "on" else "off"}",
        "unlock -${smart.unlockDbm.value}",
        "lock -${smart.lockDbm.value}",
        "return window ${smart.returnWindowMin.value} min",
        "phone unlocked ${if (smart.requirePhoneUnlocked.value) "required" else "not required"}",
        "cooldown ${onOff(smart.cooldown.value)}",
        "wait for link ${onOff(smart.waitForLink.value)}",
        "look again ${onOff(smart.rewatch.value)}",
        "paused ${onOff(smart.paused.value)}",
        "suspended ${onOff(smart.suspendedAt.value != null)}",
        "left open ${onOff(smart.leftOpen.value)}",
    ).joinToString()

    private fun lastExit(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val exit = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return
            val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(exit.timestamp), ZoneId.systemDefault())
            // Its own text is the only place with the reason's name
            val reason = Regex("""reason=(\d+ \([^)]*\))""").find(exit.toString())?.groupValues?.get(1) ?: exit.reason.toString()
            EventLog.log("Last process ended at $at: $reason, ${exit.description ?: "no details"}, importance ${exit.importance}")
        }
    }

    private fun conditions(context: Context) {
        runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            val missing = permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
            EventLog.log(
                listOf(
                    "Phone: Android ${Build.VERSION.SDK_INT} ${Build.DISPLAY}",
                    "Bluetooth ${onOff(context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true)}",
                    "location ${onOff(LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java)))}",
                    "battery saver ${onOff(power.isPowerSaveMode)}",
                    "idle ${onOff(power.isDeviceIdleMode)}",
                    "battery optimisation ${onOff(!power.isIgnoringBatteryOptimizations(context.packageName))}",
                    "standby bucket ${context.getSystemService(UsageStatsManager::class.java).appStandbyBucket}",
                    if (missing.isEmpty()) "permissions granted" else "missing ${missing.joinToString { it.substringAfterLast('.') }}",
                    PhoneState.battery(context),
                ).joinToString()
            )
        }
    }

    private fun watchPower(context: Context) {
        val filter = IntentFilter().apply {
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) addAction(PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val power = context.getSystemService(PowerManager::class.java)
                val what = when (intent.action) {
                    PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> "idle ${onOff(power.isDeviceIdleMode)}"
                    PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED ->
                        "light idle ${onOff(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && power.isDeviceLightIdleMode)}"
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> "battery saver ${onOff(power.isPowerSaveMode)}"
                    Intent.ACTION_POWER_CONNECTED -> "charger connected"
                    Intent.ACTION_POWER_DISCONNECTED -> "charger disconnected"
                    LocationManager.MODE_CHANGED_ACTION ->
                        "location ${onOff(LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java)))}"
                    else -> return
                }
                EventLog.log("Phone: $what, ${PhoneState.battery(context)}")
            }
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun onOff(value: Boolean) = if (value) "on" else "off"
}

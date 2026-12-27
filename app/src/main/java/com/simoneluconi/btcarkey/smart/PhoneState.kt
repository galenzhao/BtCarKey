package com.simoneluconi.btcarkey.smart

import android.app.KeyguardManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager

/** Screen and lock as one short phrase, so a presence line can be matched to them later. */
internal object PhoneState {
    fun describe(context: Context): String {
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val locked = context.getSystemService(KeyguardManager::class.java).isDeviceLocked
        return "${if (screenOn) "screen on" else "screen off"}, ${if (locked) "locked" else "open"}"
    }

    /** The phone's own battery: what the waiting costs shows over a day. */
    fun battery(context: Context): String {
        val battery = context.getSystemService(BatteryManager::class.java)
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return "phone battery $percent%${if (battery.isCharging) " charging" else ""}"
    }
}

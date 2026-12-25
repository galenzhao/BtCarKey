package com.simoneluconi.btcarkey.battery

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** One battery reading of a box: what it reported on one connection. */
data class BatterySample(val at: Long, val serial: String, val percent: Int, val voltageMv: Int?)

/**
 * The box's battery, one reading per connection, oldest first. A connection keeps one row: a
 * later report on the same connection updates it, so a long visit doesn't fill the list.
 * Never polled. This list is capped at [MAX]; [BatteryArchive] keeps every reading.
 */
class BatteryHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _samples = MutableStateFlow(load())
    private val archive = BatteryArchive(File(context.applicationContext.filesDir, "battery/readings.txt"))

    init {
        // The readings from before the archive existed
        archive.seed(_samples.value)
    }

    /** Oldest first, all boxes. */
    val samples: StateFlow<List<BatterySample>> = _samples.asStateFlow()

    private val _lowPercent = MutableStateFlow(
        prefs.getInt(LOW, BatteryForecast.DEFAULT_LOW_PERCENT).takeIf { it in BatteryForecast.LOW_CHOICES }
            ?: BatteryForecast.DEFAULT_LOW_PERCENT
    )
    /** The level the charge reminder is about, %. */
    val lowPercent: StateFlow<Int> = _lowPercent.asStateFlow()

    fun setLowPercent(percent: Int) {
        if (percent !in BatteryForecast.LOW_CHOICES) return
        prefs.edit { putInt(LOW, percent) }
        _lowPercent.value = percent
    }

    /** Called after a reading is stored, with the box's serial. */
    var onRecorded: (String) -> Unit = {}

    /** The connection the last row came from: in memory only, a restart starts a new row. */
    private var lastLink: Long? = null

    /** A reading on connection [link]. Returns false when nothing changed. */
    fun record(serial: String, percent: Int, voltageMv: Int?, link: Long, now: Long = System.currentTimeMillis()): Boolean {
        val changed = synchronized(this) {
            val sameLink = link == lastLink
            val sample = BatterySample(now, serial, percent, voltageMv)
            val next = accept(_samples.value, sample, sameLink) ?: return false
            archive.append(sample)
            lastLink = link
            prefs.edit { putString(KEY, next.joinToString("\n", transform = ::encode)) }
            _samples.value = next
            true
        }
        if (changed) onRecorded(serial)
        return changed
    }

    fun of(serial: String): List<BatterySample> = _samples.value.filter { it.serial == serial }

    /** The last reminder shown for [serial]. */
    fun reminded(serial: String): BatteryForecast.Reminded? {
        val parts = prefs.getString(REMINDED + serial, null)?.split("|") ?: return null
        val start = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val stage = BatteryForecast.Stage.entries.firstOrNull { it.name == parts.getOrNull(1) } ?: return null
        val low = parts.getOrNull(2)?.toIntOrNull() ?: BatteryForecast.DEFAULT_LOW_PERCENT
        return BatteryForecast.Reminded(start, stage, low)
    }

    fun setReminded(serial: String, reminded: BatteryForecast.Reminded) {
        prefs.edit { putString(REMINDED + serial, "${reminded.dischargeStart}|${reminded.stage.name}|${reminded.lowPercent}") }
    }

    fun forget(serial: String) {
        synchronized(this) {
            val next = _samples.value.filter { it.serial != serial }
            prefs.edit {
                putString(KEY, next.joinToString("\n", transform = ::encode))
                remove(REMINDED + serial)
            }
            _samples.value = next
        }
    }

    private fun load(): List<BatterySample> =
        prefs.getString(KEY, null)?.lineSequence()?.mapNotNull(::decode)?.toList().orEmpty()

    companion object {
        private const val PREFS = "battery_history"
        private const val KEY = "samples"
        private const val REMINDED = "reminded_"
        private const val LOW = "low_percent"
        /** About three months with several connections a day, for every box together. */
        const val MAX = 1000

        /**
         * The list after [sample]; null when it changes nothing. [sameLink]: the last row came from
         * this connection, so it is replaced instead of a new one added.
         */
        fun accept(existing: List<BatterySample>, sample: BatterySample, sameLink: Boolean): List<BatterySample>? {
            val last = existing.lastOrNull()
            if (sameLink && last != null && last.serial == sample.serial) {
                if (last.percent == sample.percent && last.voltageMv == sample.voltageMv) return null
                return existing.dropLast(1) + sample
            }
            val next = existing + sample
            return if (next.size > MAX) next.takeLast(MAX) else next
        }

        fun encode(sample: BatterySample): String =
            listOf(sample.at.toString(), sample.serial, sample.percent.toString(), sample.voltageMv?.toString().orEmpty()).joinToString("|")

        fun decode(line: String): BatterySample? {
            val parts = line.split("|")
            if (parts.size != 4) return null
            val at = parts[0].toLongOrNull() ?: return null
            val percent = parts[2].toIntOrNull() ?: return null
            return BatterySample(at, parts[1], percent, parts[3].toIntOrNull())
        }
    }
}

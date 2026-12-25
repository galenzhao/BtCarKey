package com.simoneluconi.btcarkey.battery

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * When the box's battery will run low, from its readings. The box reports in steps of 10% and
 * one reading can be a step off, so the estimate is a straight line through the readings since
 * the last charge, over at least [MIN_SPAN_MS], placed by their voltage once that is calibrated.
 * Pure logic.
 */
object BatteryForecast {
    /** The level the reminder is about, until the driver picks another. */
    const val DEFAULT_LOW_PERCENT = 20
    /** The levels offered: the box reports in steps of 10%. */
    val LOW_CHOICES = listOf(10, 20, 30, 40, 50)
    /** Remind this long before the battery reaches the low level. */
    const val LEAD_MS = 3 * DAY_MS
    /** The steps the box reports in. */
    private const val STEP = 10
    /** A rise this big between two readings is a charge, not a reading a step off. */
    const val CHARGE_RISE = 20
    /** Readings must cover this long before the line means anything. */
    const val MIN_SPAN_MS = 2 * DAY_MS
    /** Only the last month of readings goes into the line. */
    const val FIT_WINDOW_MS = 30 * DAY_MS
    /** Slower than this (%/day) counts as not dropping. */
    const val MIN_RATE = 0.2

    enum class Stage { NONE, SOON, LOW }

    /**
     * [latest]: the last reading. [dischargeStart]: when the readings since the last charge begin.
     * [ratePerDay]: % lost a day, null without enough readings. [lowAt] and [emptyAt]: when the line
     * reaches [lowPercent] and 0, null when it isn't dropping (or no estimate yet).
     * [estimatedPercent]: the level now, finer than the box's steps, and [calibratedTo]: the lowest
     * level this box was read at; both null when the voltage isn't used.
     */
    data class Forecast(
        val latest: BatterySample,
        val dischargeStart: Long,
        val ratePerDay: Double?,
        val lowAt: Long?,
        val emptyAt: Long?,
        val readings: Int,
        val lowPercent: Int,
        val estimatedPercent: Int? = null,
        val calibratedTo: Int? = null,
    )

    /** The readings since the last charge, oldest first. [samples] are one box's, oldest first. */
    fun sinceCharge(samples: List<BatterySample>): List<BatterySample> = discharges(samples).lastOrNull().orEmpty()

    /** [samples] cut at each charge, oldest first. */
    fun discharges(samples: List<BatterySample>): List<List<BatterySample>> {
        val result = mutableListOf<MutableList<BatterySample>>()
        samples.forEachIndexed { i, sample ->
            if (i == 0 || sample.percent - samples[i - 1].percent >= CHARGE_RISE) result += mutableListOf<BatterySample>()
            result.last() += sample
        }
        return result
    }

    /**
     * From the voltage when this box's readings say what it means ([VoltageCalibration]), from the
     * box's own 10% steps until then. All of [samples] teach the calibration, only those since the
     * last charge make the line.
     */
    fun forecast(samples: List<BatterySample>, lowPercent: Int = DEFAULT_LOW_PERCENT): Forecast? {
        val latest = samples.lastOrNull() ?: return null
        val discharges = discharges(samples)
        val discharge = discharges.last()
        val used = discharge.filter { latest.at - it.at <= FIT_WINDOW_MS }
        val base = Forecast(latest, discharge.first().at, null, null, null, used.size, lowPercent)
        val calibration = VoltageCalibration.of(discharges, latest.percent)
        val byVoltage = calibration?.let { c ->
            val readings = VoltageCalibration.withoutDips(used).filter(c::covers)
            // At the 100% ceiling nothing seems to drop: start from the last reading there
            val leaving = readings.indexOfLast { it.percent >= 100 }.coerceAtLeast(0)
            line(readings.drop(leaving).map { it.at to c.percent(it.voltageMv!!) }, latest.at)
        }
        val line = byVoltage ?: line(used.map { it.at to it.percent.toDouble() }, latest.at) ?: return base
        val levelNow = if (byVoltage == null) line.levelNow else {
            // The box's own step has the last word
            line.levelNow.coerceIn((latest.percent - STEP).coerceAtLeast(0).toDouble(), (latest.percent + STEP).coerceAtMost(100).toDouble())
        }
        val known = base.copy(
            ratePerDay = line.rate.coerceAtLeast(0.0),
            estimatedPercent = if (byVoltage == null) null else levelNow.roundToInt(),
            calibratedTo = if (byVoltage == null) null else calibration.lowestLevel,
        )
        if (line.rate < MIN_RATE) return known
        fun reach(level: Int): Long = latest.at + (((levelNow - level) / line.rate).coerceAtLeast(0.0) * DAY_MS).toLong()
        return known.copy(lowAt = reach(lowPercent), emptyAt = reach(0))
    }

    /** [rate]: % lost a day. [levelNow]: where the line is at the last reading. */
    private class Line(val rate: Double, val levelNow: Double)

    /** The straight line through (time, %) [points]; null when they are too few or too close. */
    private fun line(points: List<Pair<Long, Double>>, now: Long): Line? {
        if (points.size < 3 || points.last().first - points.first().first < MIN_SPAN_MS) return null
        val xs = points.map { (it.first - now).toDouble() / DAY_MS }
        val ys = points.map { it.second }
        val mx = xs.average()
        val my = ys.average()
        val slope = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / xs.sumOf { (it - mx) * (it - mx) }
        return Line(-slope, my - slope * mx)
    }

    fun stage(forecast: Forecast, now: Long): Stage = when {
        forecast.latest.percent <= forecast.lowPercent -> Stage.LOW
        forecast.lowAt != null && forecast.lowAt - now <= LEAD_MS -> Stage.SOON
        else -> Stage.NONE
    }

    /** One calendar day of readings: lowest and highest %, the last voltage, how many connections. */
    data class Day(val date: LocalDate, val minPercent: Int, val maxPercent: Int, val lastVoltageMv: Int?, val readings: Int)

    /** Newest day first. [samples] oldest first. */
    fun daily(samples: List<BatterySample>, zone: ZoneId): List<Day> =
        samples.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
            .map { (date, day) ->
                Day(date, day.minOf { it.percent }, day.maxOf { it.percent }, day.lastOrNull { it.voltageMv != null }?.voltageMv, day.size)
            }
            .sortedByDescending { it.date }

    /** The last reminder: which discharge, how urgent, and the low level it was about. */
    data class Reminded(val dischargeStart: Long, val stage: Stage, val lowPercent: Int)

    /**
     * Remind when the stage got more urgent within this discharge. A charge starts over, and so
     * does a new low level: the driver asked to hear about a different one.
     */
    fun shouldRemind(stage: Stage, forecast: Forecast, reminded: Reminded?): Boolean {
        if (stage == Stage.NONE) return false
        if (reminded == null || reminded.dischargeStart != forecast.dischargeStart || reminded.lowPercent != forecast.lowPercent) return true
        return stage.ordinal > reminded.stage.ordinal
    }
}

private const val DAY_MS = 24 * 60 * 60_000L

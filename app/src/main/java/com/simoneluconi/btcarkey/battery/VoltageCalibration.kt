package com.simoneluconi.btcarkey.battery

import kotlin.math.abs

/**
 * What a box's voltage means in %, learned from its own readings: the box reports 10% steps but
 * millivolts, so the voltage places a reading inside a step. A straight line through the typical
 * voltage of each level around the current one ([WINDOW]), because the whole curve isn't straight.
 * No general battery table: these boxes say 100% well under a full cell's voltage. Pure logic.
 */
class VoltageCalibration private constructor(
    private val slope: Double,
    private val intercept: Double,
    private val levels: IntRange,
    /** The lowest level this box was ever read at: below it the line is a guess. */
    val lowestLevel: Int,
) {
    fun covers(sample: BatterySample): Boolean = sample.voltageMv != null && sample.percent in levels

    fun percent(voltageMv: Int): Double = intercept + slope * voltageMv

    companion object {
        /** Levels this far from the current one still shape the line. */
        const val WINDOW = 40
        private const val MIN_LEVELS = 3
        /** Levels must differ by this much in all, or the line is mostly noise. */
        private const val MIN_SPAN_MV = 20
        /** A fall this big that comes back is the box working (a load), not the battery. */
        const val DIP_MV = 8
        /** With no later reading to tell, a fall this quick is taken as a load. */
        private const val DIP_MS = 12 * 60 * 60_000L

        /** Null until the box has been read at enough levels. [discharges]: see [BatteryForecast.discharges]. */
        fun of(discharges: List<List<BatterySample>>, currentPercent: Int): VoltageCalibration? {
            val byLevel = discharges.flatMap(::withoutDips).filter { it.voltageMv != null }
                .groupBy({ it.percent }, { it.voltageMv!! })
            val points = byLevel.filterKeys { abs(it - currentPercent) <= WINDOW }.map { (level, mv) ->
                // 100% is a ceiling, whatever the voltage above it: only its lowest reading says where it ends
                (if (level >= 100) mv.min().toDouble() else median(mv)) to level.toDouble()
            }
            if (points.size < MIN_LEVELS) return null
            if (points.maxOf { it.first } - points.minOf { it.first } < MIN_SPAN_MV) return null
            val mx = points.map { it.first }.average()
            val my = points.map { it.second }.average()
            val slope = points.sumOf { (it.first - mx) * (it.second - my) } / points.sumOf { (it.first - mx) * (it.first - mx) }
            if (slope <= 0) return null
            val levels = points.minOf { it.second }.toInt()..points.maxOf { it.second }.toInt()
            return VoltageCalibration(slope, my - slope * mx, levels, byLevel.keys.min())
        }

        /** One discharge without the readings taken while something loaded the battery. */
        fun withoutDips(discharge: List<BatterySample>): List<BatterySample> {
            val kept = mutableListOf<BatterySample>()
            discharge.forEachIndexed { i, sample ->
                val mv = sample.voltageMv
                val before = kept.lastOrNull { it.voltageMv != null }
                val after = discharge.drop(i + 1).firstOrNull { it.voltageMv != null }
                val fell = mv != null && before != null && before.voltageMv!! - mv >= DIP_MV
                val dip = fell && if (after != null) after.voltageMv!! - mv >= DIP_MV else sample.at - before.at <= DIP_MS
                if (!dip) kept += sample
            }
            return kept
        }

        private fun median(values: List<Int>): Double {
            val sorted = values.sorted()
            return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
        }
    }
}

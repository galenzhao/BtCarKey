package com.simoneluconi.btcarkey.battery

import com.simoneluconi.btcarkey.battery.BatteryForecast.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class BatteryForecastTest {
    private val serial = "AA:BB:CC:DD:EE:FF"

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun s(day: Int, hour: Int, percent: Int, mv: Int? = null) = BatterySample(at(day, hour), serial, percent, mv)

    /** The real box, 10 to 19 December 2026: one reading per connection, a step off on the 13th. */
    private val december = listOf(
        s(10, 16, 100, 3838), s(10, 18, 100, 3840), s(10, 20, 100, 3838),
        s(11, 11, 90, 3835),
        s(12, 14, 90, 3832), s(12, 17, 90, 3833),
        s(13, 17, 90, 3828), s(13, 18, 80, 3813), s(13, 20, 90, 3829),
        s(19, 14, 70, 3804), s(19, 16, 70, 3804), s(19, 17, 70, 3802),
    )

    @Test
    fun `the real box loses about 3 percent a day and reaches 20 percent early in January`() {
        val f = BatteryForecast.forecast(december)!!
        val rate = f.ratePerDay!!
        assertTrue("rate $rate", rate in 2.5..4.0)
        val lowAt = f.lowAt!!
        val low = LocalDateTime.ofEpochSecond(lowAt / 1000, 0, ZoneOffset.UTC).toLocalDate()
        assertTrue("low $low", low.isAfter(java.time.LocalDate.of(2026, 12, 30)) && low.isBefore(java.time.LocalDate.of(2027, 1, 8)))
        assertTrue(f.emptyAt!! > lowAt)
        assertEquals(Stage.NONE, BatteryForecast.stage(f, at(19, 18)))
        assertEquals(Stage.SOON, BatteryForecast.stage(f, lowAt - 2 * DAY))
    }

    /** Six more days, down to 60%. */
    private val toChristmas = december + listOf(s(25, 13, 60, 3778), s(25, 15, 60, 3780), s(25, 19, 60, 3778))

    @Test
    fun `the voltage places the level inside the box's step`() {
        val f = BatteryForecast.forecast(toChristmas, 30)!!
        assertTrue("now ${f.estimatedPercent}", f.estimatedPercent!! in 55..65)
        assertTrue("rate ${f.ratePerDay}", f.ratePerDay!! in 2.3..3.3)
        assertEquals(60, f.calibratedTo)
    }

    @Test
    fun `the voltage shows a drop the steps hide`() {
        // Same 60% for four days, 4 mV a day less
        val hidden = toChristmas + (26..29).map { s(it, 12, 60, 3778 - 4 * (it - 25)) }
        val f = BatteryForecast.forecast(hidden)!!
        assertTrue("${f.estimatedPercent}", f.estimatedPercent!! < BatteryForecast.forecast(toChristmas)!!.estimatedPercent!!)
    }

    @Test
    fun `a load dip is left out, also when it is the last reading`() {
        assertEquals(december.filter { it.voltageMv != 3813 }, VoltageCalibration.withoutDips(december))
        val dipLast = toChristmas + s(25, 20, 50, 3764)
        assertEquals(toChristmas.filter { it.voltageMv != 3813 }, VoltageCalibration.withoutDips(dipLast))
        // A slow fall is the battery, not a load
        assertEquals(3778, VoltageCalibration.withoutDips(toChristmas).first { it.percent == 60 }.voltageMv)
    }

    @Test
    fun `without voltages the box's steps make the estimate`() {
        val f = BatteryForecast.forecast(toChristmas.map { it.copy(voltageMv = null) })!!
        assertNull(f.estimatedPercent)
        assertNull(f.calibratedTo)
        assertNotNull(f.lowAt)
    }

    @Test
    fun `the last discharge calibrates the next one`() {
        val next = toChristmas + listOf(s(26, 9, 100, 4050), s(27, 9, 100, 3900), s(28, 9, 100, 3838), s(29, 9, 90, 3834), s(31, 9, 90, 3826))
        val f = BatteryForecast.forecast(next)!!
        assertEquals(60, f.calibratedTo)
        assertTrue("${f.estimatedPercent}", f.estimatedPercent!! in 85..99)
        // The flat time at the 100% ceiling doesn't slow the estimate
        assertTrue("${f.ratePerDay}", f.ratePerDay!! in 2.0..4.0)
    }

    @Test
    fun `a single reading a step off is not a charge`() {
        assertEquals(december, BatteryForecast.sinceCharge(december))
    }

    @Test
    fun `a charge starts the estimate over`() {
        val charged = december + listOf(s(20, 9, 100, 4100), s(20, 12, 100, 4095))
        val since = BatteryForecast.sinceCharge(charged)
        assertEquals(2, since.size)
        val f = BatteryForecast.forecast(charged)!!
        assertNull(f.ratePerDay)
        assertEquals(at(20, 9), f.dischargeStart)
    }

    @Test
    fun `no estimate from less than two days`() {
        val f = BatteryForecast.forecast(december.take(4))!!
        assertNull(f.ratePerDay)
        assertNull(f.lowAt)
        assertNull(BatteryForecast.forecast(emptyList()))
    }

    @Test
    fun `a level not dropping gives no date`() {
        val flat = listOf(s(1, 9, 80), s(2, 9, 80), s(3, 9, 80), s(4, 9, 80))
        val f = BatteryForecast.forecast(flat)!!
        assertNotNull(f.ratePerDay)
        assertNull(f.lowAt)
    }

    @Test
    fun `at 20 percent it is low whatever the estimate`() {
        val f = BatteryForecast.forecast(listOf(s(1, 9, 20)))!!
        assertEquals(Stage.LOW, BatteryForecast.stage(f, at(1, 10)))
    }

    @Test
    fun `reminds once per stage within one discharge`() {
        val f = BatteryForecast.forecast(december)!!
        val start = f.dischargeStart
        fun was(stage: Stage, low: Int = 20, from: Long = start) = BatteryForecast.Reminded(from, stage, low)
        assertFalse(BatteryForecast.shouldRemind(Stage.NONE, f, null))
        assertTrue(BatteryForecast.shouldRemind(Stage.SOON, f, null))
        assertFalse(BatteryForecast.shouldRemind(Stage.SOON, f, was(Stage.SOON)))
        assertTrue(BatteryForecast.shouldRemind(Stage.LOW, f, was(Stage.SOON)))
        assertFalse(BatteryForecast.shouldRemind(Stage.LOW, f, was(Stage.LOW)))
        // After a charge the next discharge reminds again
        assertTrue(BatteryForecast.shouldRemind(Stage.SOON, f, was(Stage.LOW, from = start - DAY)))
        // A different level is a different reminder
        assertTrue(BatteryForecast.shouldRemind(Stage.SOON, f, was(Stage.SOON, low = 30)))
    }

    @Test
    fun `a higher level comes sooner`() {
        val at20 = BatteryForecast.forecast(december, 20)!!
        val at40 = BatteryForecast.forecast(december, 40)!!
        assertEquals(40, at40.lowPercent)
        assertTrue(at40.lowAt!! < at20.lowAt!!)
        assertEquals(at20.emptyAt, at40.emptyAt)
        // 70% now: at 70 it is already low
        assertEquals(Stage.LOW, BatteryForecast.stage(BatteryForecast.forecast(december, 70)!!, at(19, 18)))
    }

    @Test
    fun `one row per connection, updated when the level changes`() {
        val first = BatteryHistory.accept(emptyList(), s(10, 16, 100, 3838), sameLink = false)!!
        assertNull(BatteryHistory.accept(first, s(10, 17, 100, 3838), sameLink = true))
        val updated = BatteryHistory.accept(first, s(10, 17, 90, 3830), sameLink = true)!!
        assertEquals(1, updated.size)
        assertEquals(90, updated.single().percent)
        val next = BatteryHistory.accept(updated, s(11, 9, 90, 3830), sameLink = false)!!
        assertEquals(2, next.size)
    }

    @Test
    fun `rows survive storage`() {
        val rows = listOf(s(10, 16, 100, 3838), s(11, 9, 90))
        assertEquals(rows, rows.map { BatteryHistory.decode(BatteryHistory.encode(it)) })
    }

    @Test
    fun `days group readings, newest first`() {
        val days = BatteryForecast.daily(december, ZoneOffset.UTC)
        assertEquals(java.time.LocalDate.of(2026, 12, 19), days.first().date)
        val thirteenth = days.first { it.date.dayOfMonth == 13 }
        assertEquals(80, thirteenth.minPercent)
        assertEquals(90, thirteenth.maxPercent)
        assertEquals(3, thirteenth.readings)
        assertEquals(3829, thirteenth.lastVoltageMv)
    }

    private companion object {
        const val DAY = 24 * 60 * 60_000L
    }
}

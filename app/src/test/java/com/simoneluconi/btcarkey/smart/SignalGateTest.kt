package com.simoneluconi.btcarkey.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalGateTest {
    @Test
    fun `stays shut however long the signal is weak`() {
        val gate = SignalGate()
        assertFalse((1..5000).any { gate.onSample(89 + it % 3, it * 1_400L) })
    }

    @Test
    fun `opens on two good packets in a row`() {
        val gate = SignalGate()
        assertFalse(gate.onSample(84, 1_000))
        assertTrue(gate.onSample(80, 2_400))
    }

    @Test
    fun `a good packet alone is not enough`() {
        val gate = SignalGate()
        assertFalse(gate.onSample(80, 1_000))
        assertFalse(gate.onSample(90, 2_400))
        assertFalse(gate.onSample(80, 3_800))
        assertFalse(gate.onSample(80, 3_800 + SignalGate.PAIR_MS + 1))
    }

    @Test
    fun `failing to connect asks for more, up to a limit, until it is reset`() {
        val gate = SignalGate()
        gate.onFailed()
        assertEquals(82, gate.openDbm)
        gate.onSample(84, 1_000)
        assertFalse(gate.onSample(84, 2_000))
        repeat(10) { gate.onFailed() }
        assertEquals(SignalGate.STRICTEST_DBM, gate.openDbm)
        gate.reset()
        assertEquals(SignalGate.OPEN_DBM, gate.openDbm)
    }
}

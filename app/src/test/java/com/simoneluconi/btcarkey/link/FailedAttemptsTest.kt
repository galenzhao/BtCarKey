package com.simoneluconi.btcarkey.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailedAttemptsTest {
    private val failed = "[Callback] Connection state changed with status: 133 and new state: 0 (DISCONNECTED)"
    private val error = "Error: (0x85): GATT ERROR"
    private val connected = "[Callback] Connection state changed with status: 0 and new state: 2 (CONNECTED)"

    @Test
    fun `a run of failures is one line, then a count that says the signal is weak`() {
        val attempts = FailedAttempts()
        val lines = mutableListOf<String?>()
        var weakAt = -1L
        for (second in 0L..10L) {
            val reading = attempts.read(failed, second * 1000)
            lines += reading.log
            lines += attempts.read(error, second * 1000).log
            if (reading.weak) weakAt = second
        }
        assertEquals(10L, weakAt)
        assertEquals(listOf(failed, error, "11 failed attempts in 10 s, the signal is too weak"), lines.filterNotNull())
    }

    @Test
    fun `a burst or a few scattered failures are not a weak signal`() {
        val burst = FailedAttempts()
        assertFalse((0L..20L).any { burst.read(failed, it * 100).weak })
        val scattered = FailedAttempts()
        assertFalse((0L..20L).any { scattered.read(failed, it * (FailedAttempts.RUN_GAP_MS + 1)).weak })
    }

    @Test
    fun `it is said again while it lasts`() {
        val attempts = FailedAttempts()
        assertEquals(2, (0L..21L).count { attempts.read(failed, it * 1000).weak })
    }

    @Test
    fun `coming up ends the run, and losing the link is no failed attempt`() {
        val attempts = FailedAttempts()
        repeat(5) { attempts.read(failed, it * 1000L) }
        assertEquals("$connected after 5 failed attempts", attempts.read(connected, 5_000).log)
        assertEquals(failed, attempts.read(failed, 11_000).log)
        assertEquals(error, attempts.read(error, 11_000).log)
        assertFalse(attempts.read(failed, 12_000).weak)
    }

    @Test
    fun `a run that just stops is counted on the next line`() {
        val attempts = FailedAttempts()
        repeat(4) { attempts.read(failed, it * 1000L) }
        assertEquals("$failed after 4 failed attempts", attempts.read(failed, 60_000).log)
        assertEquals(failed, attempts.read(failed, 120_000).log)
    }

    @Test
    fun `an attempt that found nobody, and any other line, go to the log as they are`() {
        val attempts = FailedAttempts()
        val timeout = "[Callback] Connection state changed with status: 147 and new state: 0 (DISCONNECTED)"
        repeat(10) {
            val reading = attempts.read(timeout, it * 2_000L)
            assertEquals(timeout, reading.log)
            assertFalse(reading.weak)
        }
        assertEquals("gatt.close()", attempts.read("gatt.close()", 0).log)
        attempts.read(failed, 1); attempts.read(failed, 2)
        assertNull(attempts.read(error, 2).log)
        assertTrue(attempts.read(error, 3).log != null)
    }
}

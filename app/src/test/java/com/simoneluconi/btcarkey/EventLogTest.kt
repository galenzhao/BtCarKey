package com.simoneluconi.btcarkey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventLogTest {
    @Test
    fun `on-screen restore keeps the time and drops per-sample lines`() {
        assertEquals(
            "14:05:07.185 Smart: close (-53 dBm), unlocking",
            EventLog.shownFromFile("2026-12-12 14:05:07.185 Smart: close (-53 dBm), unlocking"),
        )
        assertEquals(
            "19:16:00.000 0.1.0 abc1234 20261212.1916 App started, screen on, open",
            EventLog.shownFromFile("2026-12-12 19:16:00.000 0.1.0 abc1234 20261212.1916 App started, screen on, open"),
        )
        assertNull(EventLog.shownFromFile("2026-12-12 14:05:04.100 0.1.0 abc1234 20261212.1916 Smart: sample -56 avg -53"))
        assertNull(EventLog.shownFromFile("   "))
    }
}

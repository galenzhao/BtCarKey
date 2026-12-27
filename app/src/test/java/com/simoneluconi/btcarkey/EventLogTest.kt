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
        assertNull(EventLog.shownFromFile("2026-12-12 14:05:04.100 0.1.0 abc1234 20261212.1916 Smart: heard -89, connecting from -85"))
        assertNull(EventLog.shownFromFile("   "))
    }

    private fun logFile(name: String, lines: IntRange) = java.io.File.createTempFile(name, ".txt").apply {
        deleteOnExit()
        writeText(lines.joinToString("") { "2026-01-01 10:00:00.000 line $it\n" })
    }

    @Test
    fun `the screen gets the newest lines, across files`() {
        val shown = EventLog.recentLines(listOf(logFile("old", 1..500), logFile("new", 501..600)), budget = 1_000_000)
        assertEquals(400, shown.size)
        assertEquals("10:00:00.000 line 201", shown.first())
        assertEquals("10:00:00.000 line 600", shown.last())
    }

    @Test
    fun `only the end of a long log is read, from a whole line on`() {
        val shown = EventLog.recentLines(listOf(logFile("old", 1..500), logFile("new", 501..600)), budget = 100)
        assertEquals(listOf("10:00:00.000 line 598", "10:00:00.000 line 599", "10:00:00.000 line 600"), shown)
        assertEquals(emptyList<String>(), EventLog.recentLines(emptyList(), budget = 100))
    }
}

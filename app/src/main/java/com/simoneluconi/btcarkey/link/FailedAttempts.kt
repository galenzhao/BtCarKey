package com.simoneluconi.btcarkey.link

/**
 * Reads the failed connection attempts out of the BLE library's trace, the only place they show: a
 * pending autoConnect request goes on by itself after each one. With the car at the edge of range
 * they come several a second for as long as it lasts, draining the phone and pushing everything else
 * out of the log. So a run of them is logged as its first line and a count, and once it has gone on
 * for a while it means the signal is too weak to connect. Pure logic.
 */
class FailedAttempts {
    /** [log]: the line to write, null to drop it. [weak]: the signal is too weak, said once per run of [MIN_COUNT]. */
    data class Reading(val log: String?, val weak: Boolean = false)

    private var linkUp = false
    private var firstAt = 0L
    private var lastAt = 0L
    private var count = 0
    private var hideError = false

    fun read(message: String, now: Long): Reading {
        val change = stateChange.find(message)
        if (change == null) {
            // The error line that follows a failure says the same thing again
            val hide = hideError && message.startsWith("Error: (0x85)")
            hideError = false
            return Reading(message.takeIf { !hide })
        }
        val (status, state) = change.destructured
        hideError = false
        if (state == CONNECTED) {
            linkUp = true
            val failed = count
            count = 0
            return Reading(message + ended(failed))
        }
        if (linkUp || status != GATT_ERROR) {
            // A real disconnection, or an attempt that found nobody
            linkUp = false
            val failed = count
            count = 0
            return Reading(message + ended(failed))
        }
        val before = if (now - lastAt > RUN_GAP_MS) count else 0
        if (count == 0 || now - lastAt > RUN_GAP_MS) {
            count = 0
            firstAt = now
        }
        count++
        lastAt = now
        hideError = count > 1
        val weak = count >= MIN_COUNT && now - firstAt >= MIN_MS
        val line = when {
            weak -> "$count failed attempts in ${(now - firstAt) / 1000} s, the signal is too weak"
            count == 1 -> message + ended(before)
            else -> null
        }
        if (weak) count = 0
        return Reading(line, weak)
    }

    /** The failures of a run that were not logged one by one. */
    private fun ended(failed: Int) = if (failed > 1) " after $failed failed attempts" else ""

    companion object {
        const val MIN_COUNT = 6
        const val MIN_MS = 10_000L
        /** A longer silence starts a new run. */
        const val RUN_GAP_MS = 15_000L
        private const val GATT_ERROR = "133"
        private const val CONNECTED = "2"
        private val stateChange = Regex("""Connection state changed with status: (\d+) and new state: (\d+)""")
    }
}

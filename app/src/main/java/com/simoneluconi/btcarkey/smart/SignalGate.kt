package com.simoneluconi.btcarkey.smart

/**
 * When a car that was too far to connect is worth connecting to again, from the signal of its
 * advertising. Pure logic; levels are -dBm, so a lower number is a stronger signal.
 */
class SignalGate {
    /** Connecting starts within this. Each connection that fails all the same asks for a stronger signal. */
    var openDbm = OPEN_DBM
        private set
    private var goodAt = 0L

    /** One advertising packet; true when it is time to connect. */
    fun onSample(level: Int, now: Long): Boolean {
        if (level > openDbm) {
            goodAt = 0
            return false
        }
        // One good packet may be a reflection: two in a row
        val open = goodAt > 0 && now - goodAt <= PAIR_MS
        goodAt = if (open) 0 else now
        return open
    }

    /** The gate opened, and the signal was too weak to connect after all. */
    fun onFailed() {
        openDbm = maxOf(STRICTEST_DBM, openDbm - STEP_DB)
        goodAt = 0
    }

    /** Connected, or the car is gone: the next time starts afresh. */
    fun reset() {
        openDbm = OPEN_DBM
        goodAt = 0
    }

    companion object {
        const val OPEN_DBM = 85
        const val STRICTEST_DBM = 76
        const val STEP_DB = 3
        const val PAIR_MS = 10_000L
    }
}

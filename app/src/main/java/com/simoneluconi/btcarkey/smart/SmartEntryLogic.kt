package com.simoneluconi.btcarkey.smart

/**
 * The decisions of smart unlock, from the link's signal as the phone measures it. Pure logic, one
 * instance per arrival at the car:
 * - APPROACHING: unlock once the signal is stronger than [unlockDbm] (averaged over a few samples,
 *   BLE signal is noisy) and, if required, the phone is unlocked. A physical key doesn't tell the
 *   phone, so once the phone has been that close, walking out past [lockDbm] locks anyway. Give up
 *   after [approachTimeoutMs] only if the phone never got that close (parked by the house);
 * - UNLOCKED: lock once the averaged signal is weaker than [lockDbm]. One weak sample is not
 *   enough: a single dip would lock the car and then unlock it again a few seconds later. The
 *   poll speeds up once the newest sample passes the unlock line, so the average only lags by
 *   about two seconds.
 * - LOCKED_NEARBY: just locked, the driver may come back (forgot something) without ever leaving
 *   Bluetooth range, so Android won't report a new arrival: for [returnWindowMs] coming close again
 *   unlocks again; after that, give up (rest until the car has been out of range once).
 *
 * Thresholds are positive numbers meaning -dBm (65 = -65 dBm): smaller is closer.
 */
class SmartEntryLogic(
    unlockDbm: Int,
    lockDbm: Int,
    private val requirePhoneUnlocked: Boolean,
    private val startedAt: Long,
    private val approachTimeoutMs: Long = APPROACH_TIMEOUT_MS,
    private val returnWindowMs: Long = DEFAULT_RETURN_WINDOW_MIN * 60_000L,
) {
    enum class Phase { APPROACHING, UNLOCKED, LOCKED_NEARBY }

    enum class Decision { NONE, UNLOCK, LOCK, GIVE_UP }

    var phase = Phase.APPROACHING
        private set

    /** Follow the settings during the visit; the unlock one is tightened by the cooldown. */
    var unlockDbm: Int = unlockDbm
    var lockDbm: Int = lockDbm

    private var lockedAt = 0L
    private var unlockedAt = 0L
    /** The phone was within [unlockDbm] this visit: the driver may have opened the car with the key. */
    private var reachedCar = false
    private val window = ArrayDeque<Int>()

    /**
     * Milliseconds until the next sample: quick while approaching or maybe coming back (the unlock
     * should come before the driver reaches the door); slower once unlocked; slower still after a
     * long time unlocked (driving with the phone in the car). Once the newest sample is already
     * past the unlock line, sample quickly again: that is the walk to the lock line, and a 6 second
     * gap is what made the lock late.
     */
    fun pollMs(now: Long): Long = when (phase) {
        Phase.APPROACHING -> APPROACH_POLL_MS
        Phase.UNLOCKED -> when {
            leaving() -> APPROACH_POLL_MS
            now - unlockedAt > LONG_NEAR_MS -> LONG_NEAR_POLL_MS
            else -> NEAR_POLL_MS
        }
        Phase.LOCKED_NEARBY -> RETURN_POLL_MS
    }

    /** The time-based decisions alone, for when no signal sample comes (reads failing). */
    fun onTick(now: Long): Decision = when (phase) {
        Phase.APPROACHING -> if (!reachedCar && now - startedAt > approachTimeoutMs) Decision.GIVE_UP else Decision.NONE
        Phase.LOCKED_NEARBY -> if (now - lockedAt > returnWindowMs) Decision.GIVE_UP else Decision.NONE
        Phase.UNLOCKED -> Decision.NONE
    }

    /** Average of the last samples, -dBm; null until the window is full. Unlock and lock both use this. */
    val level: Int? get() = if (window.size < WINDOW) null else Math.round(window.average()).toInt()

    /** Newest sample, -dBm. Used only to speed up sampling once the driver leaves the unlock line. */
    val latest: Int? get() = window.lastOrNull()

    /** Samples currently in the average, oldest first, -dBm. For the diagnostic log. */
    internal fun readings(): List<Int> = window.toList()

    /**
     * One signal sample ([rssi] as Android reports it, negative dBm). [phoneUnlocked]: the phone isn't
     * on its lock screen right now.
     */
    fun onSample(rssi: Int, now: Long, phoneUnlocked: Boolean): Decision {
        window.addLast(if (rssi < 0) -rssi else rssi)
        if (window.size > WINDOW) window.removeFirst()
        val level = level
        val signalClose = level != null && level <= unlockDbm
        if (signalClose) reachedCar = true
        val close = signalClose && (phoneUnlocked || !requirePhoneUnlocked)
        val walkedAway = reachedCar && level != null && level >= lockDbm
        return when (phase) {
            Phase.APPROACHING -> when {
                close -> Decision.UNLOCK
                walkedAway -> Decision.LOCK
                else -> onTick(now)
            }
            Phase.LOCKED_NEARBY -> if (close) Decision.UNLOCK else onTick(now)
            Phase.UNLOCKED -> if (level != null && level >= lockDbm) Decision.LOCK else Decision.NONE
        }
    }

    /** Newest sample is weaker than the unlock line: the driver has left the car, sample quickly. */
    private fun leaving(): Boolean = latest?.let { it > unlockDbm } == true

    /** The car took the unlock: watch for the driver walking away. */
    fun onUnlocked(now: Long) {
        phase = Phase.UNLOCKED
        unlockedAt = now
        window.clear()
    }

    /** Locked: watch for a quick return for a while. */
    fun onLocked(now: Long) {
        phase = Phase.LOCKED_NEARBY
        lockedAt = now
        window.clear()
    }

    companion object {
        /** Samples averaged per decision. */
        const val WINDOW = 3
        const val APPROACH_POLL_MS = 1_000L
        const val NEAR_POLL_MS = 2_000L
        /** As quick as approaching: it only lasts the return window. */
        const val RETURN_POLL_MS = 1_000L
        /** After this long unlocked (likely driving), sample less often: walking away still locks within seconds. */
        const val LONG_NEAR_MS = 3 * 60_000L
        const val LONG_NEAR_POLL_MS = 6_000L
        /** Near the car but never close enough: stop and rest until the car is out of range once. */
        const val APPROACH_TIMEOUT_MS = 5 * 60_000L
        /** Lock must sit further than unlock, with some margin, or the car would toggle. */
        const val MIN_GAP = 6
        const val DEFAULT_UNLOCK_DBM = 65
        const val DEFAULT_LOCK_DBM = 80
        /** Minutes after a lock during which coming back unlocks again; the choices offered. */
        const val DEFAULT_RETURN_WINDOW_MIN = 5
        val RETURN_WINDOW_CHOICES = listOf(2, 5, 10)

        /**
         * Unlock only close to the car: never weaker than -75 dBm (a few metres; at tens of metres
         * the signal is far weaker than that).
         */
        val UNLOCK_RANGE = 45..75

        /**
         * Lock while still connected: the link drops around -90/-95 dBm, and with no link there is no
         * way to send the lock. So the lock threshold stays well before that.
         */
        val LOCK_RANGE = 60..88
    }
}

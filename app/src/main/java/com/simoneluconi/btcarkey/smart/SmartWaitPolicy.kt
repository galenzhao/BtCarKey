package com.simoneluconi.btcarkey.smart

/**
 * When [SmartWaitService] waits for the car's link again after a visit. Pure logic. Parked where
 * the phone lives, the box would otherwise be connected on and off all day, draining both: every
 * visit in a row that neither unlocked nor locked doubles the pause.
 */
object SmartWaitPolicy {
    private const val GONE_MS = 30_000L
    private const val GONE_MAX_MS = 10 * 60_000L
    private const val IN_REACH_MS = 10 * 60_000L
    private const val IN_REACH_MAX_MS = 60 * 60_000L

    /**
     * [idleVisits]: visits in a row, up to the last one, that did nothing. [inReach]: the last one
     * ended with the car still linked, so waiting right away would only connect again.
     */
    fun pauseMs(idleVisits: Int, inReach: Boolean): Long {
        val first = if (inReach) IN_REACH_MS else GONE_MS
        val max = if (inReach) IN_REACH_MAX_MS else GONE_MAX_MS
        return minOf(max, first shl (idleVisits - 1).coerceIn(0, 10))
    }
}

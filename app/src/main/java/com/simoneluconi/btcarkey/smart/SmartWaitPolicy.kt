package com.simoneluconi.btcarkey.smart

/**
 * When [SmartWaitService] waits for the car's link again after a visit. Pure logic. Parked where
 * the phone lives, the box would otherwise be connected on and off all day, draining both: every
 * visit in a row that connected and neither unlocked nor locked doubles the pause. It stays short,
 * because the driver may walk up to the car during it.
 */
object SmartWaitPolicy {
    /** After a real visit, or one that never connected: that says nothing about the car staying close. */
    const val SHORT_MS = 30_000L
    const val MAX_MS = 2 * 60_000L

    /**
     * [idleVisits]: visits in a row, up to the last one, that connected and did nothing. [reached]: the
     * last one connected. [inReach]: it ended with the car still linked, so waiting right away would
     * only connect again.
     */
    fun pauseMs(idleVisits: Int, reached: Boolean, inReach: Boolean): Long = when {
        !reached -> SHORT_MS
        inReach -> MAX_MS
        else -> minOf(MAX_MS, SHORT_MS shl (idleVisits - 1).coerceIn(0, 10))
    }

    /** [idleVisits] after one more visit. */
    fun idleVisits(before: Int, used: Boolean, reached: Boolean): Int = when {
        used -> 0
        reached -> before + 1
        else -> before
    }

    /** What to ask of an inexact alarm, which may come 75% late, so that it fires within [ms]. */
    fun alarmDelayMs(ms: Long): Long = ms * 4 / 7
}

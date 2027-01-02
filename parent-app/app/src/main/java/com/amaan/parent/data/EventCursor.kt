package com.amaan.parent.data

/**
 * The event cursor: this app keeps event timestamps in milliseconds, and the relay's
 * `GET /v1/events?since=` filter is in milliseconds too.
 *
 * Two things went wrong around this cursor and both are fixed here:
 *
 *  - A build that stored the cursor in **seconds** sent a value a thousand times too small, so the
 *    relay re-sent history on every poll. [toRelayMillis] recognises such a value by its magnitude
 *    and converts it once; a real millisecond value is never multiplied.
 *  - The poll re-read a tolerance behind the cursor so an event written in the same instant is not
 *    lost. That tolerance used to be `2` — two milliseconds, which is the right number only if the
 *    cursor were in seconds. [TOLERANCE_MS] keeps it at two seconds in the unit the relay reads.
 */
object EventCursor {

    /** 2001-09-09 in milliseconds: no real cursor from this app is below this. */
    private const val MILLIS_FLOOR = 1_000_000_000_000L

    /** Re-read window on every poll, so an event that landed in the same instant is not skipped. */
    const val TOLERANCE_MS = 2_000L

    /** The value the relay expects in `since`. Seconds are converted, milliseconds are kept. */
    fun toRelayMillis(cursor: Long): Long = when {
        cursor <= 0L -> 0L
        cursor < MILLIS_FLOOR -> cursor * 1000L
        else -> cursor
    }

    /** Where the next poll starts: the stored cursor minus the tolerance, never below zero. */
    fun windowStart(cursor: Long): Long {
        val ms = toRelayMillis(cursor)
        return if (ms <= 0L) 0L else (ms - TOLERANCE_MS).coerceAtLeast(0L)
    }

    /**
     * What to store after a poll: the newest event's time, converted to the same unit the relay
     * reads, so the cursor never drifts between units across builds.
     */
    fun nextCursor(newestEventMs: Long, previous: Long): Long {
        val previousMs = toRelayMillis(previous)
        val newest = toRelayMillis(newestEventMs)
        return maxOf(previousMs, newest)
    }
}

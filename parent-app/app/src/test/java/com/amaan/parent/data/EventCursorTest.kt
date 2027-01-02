package com.amaan.parent.data

import org.junit.Assert.assertEquals
import org.junit.Test

class EventCursorTest {

    @Test
    fun aSecondsCursorIsConvertedOnce() {
        assertEquals(1_797_637_124_000L, EventCursor.toRelayMillis(1_797_637_124L))
        assertEquals(1_797_637_124_000L, EventCursor.toRelayMillis(1_797_637_124_000L))
        assertEquals(0L, EventCursor.toRelayMillis(0L))
        assertEquals(0L, EventCursor.toRelayMillis(-5L))
    }

    @Test
    fun theWindowIsTwoSecondsInTheRelayUnit() {
        assertEquals(1_797_637_122_000L, EventCursor.windowStart(1_797_637_124_000L))
        assertEquals(1_797_637_122_000L, EventCursor.windowStart(1_797_637_124L))
        // 1000 is a valid epoch in seconds (1970), so it converts to 1,000,000 ms and loses the window.
        assertEquals(998_000L, EventCursor.windowStart(1_000L))
        assertEquals(0L, EventCursor.windowStart(0L))
    }

    @Test
    fun theCursorNeverGoesBackwardsAndStaysInMilliseconds() {
        assertEquals(1_797_637_124_000L, EventCursor.nextCursor(1_797_637_124_000L, 1_797_637_124L))
        assertEquals(1_797_637_130_000L, EventCursor.nextCursor(1_797_637_130_000L, 1_797_637_124_000L))
        assertEquals(1_797_637_124_000L, EventCursor.nextCursor(0L, 1_797_637_124_000L))
    }

    @Test
    fun theWholeCursorIsTimeAndId() {
        val start = 1_797_637_124_000L
        // A later row moves the position.
        assertEquals(start + 5_000L to "ev-2", EventCursor.advance(start, "ev-1", start + 5_000L, "ev-2"))
        // The same millisecond, a later id: the second event of that millisecond is not skipped.
        assertEquals(start to "ev-2", EventCursor.advance(start, "ev-1", start, "ev-2"))
        // The same row again changes nothing, so a poll cannot loop on it.
        assertEquals(start to "ev-1", EventCursor.advance(start, "ev-1", start, "ev-1"))
        // An older id in the same millisecond never moves the cursor backwards.
        assertEquals(start to "ev-1", EventCursor.advance(start, "ev-1", start, "ev-0"))
        // A page that is entirely behind the cursor leaves it where it was.
        assertEquals(start to "ev-1", EventCursor.advance(start, "ev-1", start - 2_000L, "ev-9"))
    }

    @Test
    fun aSecondsCursorIsAlsoAdvancedInMilliseconds() {
        // A cursor written by an older build is in seconds; it must not be compared against a
        // millisecond timestamp directly.
        val moved = EventCursor.advance(1_797_637_124L, "ev-1", 1_797_637_130_000L, "ev-2")
        assertEquals(1_797_637_130_000L, moved.first)
        assertEquals("ev-2", moved.second)
    }
}

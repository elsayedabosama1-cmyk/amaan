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
}

package com.amaan.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection going quiet and coming back.
 *
 * The bug these tests hold down: a force stop, an OEM battery cleaner or a crash left the phone
 * silent, and the parent only found out through the relay's ninety-minute protection window — the
 * same ninety minutes a switched-off phone produces. A phone that knows it was down can say so in
 * one event the moment it is back.
 */
class GuardDowntimeTest {

    private val now = 1_766_500_000_000L

    @Test
    fun aPhoneThatWasOffForLongerThanOneBeaconReportsIt() {
        assertTrue(GuardDowntime.wasDown(lastAliveAt = now - 3 * 3600_000L, now = now, expectedAlive = true))
        assertTrue(GuardDowntime.wasDown(lastAliveAt = now - GuardDowntime.THRESHOLD_MS, now = now, expectedAlive = true))
    }

    @Test
    fun aShortGapIsNotAStop() {
        assertFalse(GuardDowntime.wasDown(lastAliveAt = now - 60_000L, now = now, expectedAlive = true))
        assertFalse(GuardDowntime.wasDown(lastAliveAt = now - GuardDowntime.THRESHOLD_MS + 1, now = now, expectedAlive = true))
    }

    @Test
    fun aFirstRunAndAProtectedPhoneThatShouldBeOffSayNothing() {
        assertFalse(GuardDowntime.wasDown(lastAliveAt = 0L, now = now, expectedAlive = true))
        assertFalse(GuardDowntime.wasDown(lastAliveAt = now - 3 * 3600_000L, now = now, expectedAlive = false))
    }

    @Test
    fun aClockThatJumpedBackwardsIsNotReportedAsADowntime() {
        assertFalse(GuardDowntime.wasDown(lastAliveAt = now + 3600_000L, now = now, expectedAlive = true))
    }

    @Test
    fun theMessageSaysHowLongAndThatItIsBack() {
        val message = GuardDowntime.message("سارة", 3 * 3600_000L + 10 * 60_000L)
        assertTrue(message.contains("سارة"))
        assertTrue(message.contains("3 ساعة"))
        assertTrue(message.contains("10 دقيقة"))
        assertTrue(message.contains("رجعت"))
    }

    @Test
    fun shortAndWholeHourGapsReadNaturally() {
        assertTrue(GuardDowntime.human(50 * 60_000L).contains("50 دقيقة"))
        assertTrue(GuardDowntime.human(2 * 3600_000L).contains("2 ساعة"))
        assertTrue(!GuardDowntime.human(2 * 3600_000L).contains("و"))
    }
}

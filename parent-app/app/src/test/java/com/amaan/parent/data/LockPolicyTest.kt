package com.amaan.parent.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parent app asks for the phone's own lock.
 *
 * The bug these tests hold down: the parent app opened straight onto a child's location, her camera
 * button and her alerts. Whoever picked up the unlocked phone had the whole session.
 */
class LockPolicyTest {

    private val now = 1_766_500_000_000L

    @Test
    fun aDisabledLockNeverAsks() {
        assertFalse(LockPolicy.shouldLock(enabled = false, lastUnlockAt = 0L, now = now))
        assertFalse(LockPolicy.shouldLock(enabled = false, lastUnlockAt = now - 24 * 3600_000L, now = now))
    }

    @Test
    fun anEnabledLockAsksTheFirstTime() {
        assertTrue(LockPolicy.shouldLock(enabled = true, lastUnlockAt = 0L, now = now))
    }

    @Test
    fun switchingBetweenScreensDoesNotNag() {
        assertFalse(LockPolicy.shouldLock(enabled = true, lastUnlockAt = now - 60_000L, now = now))
        assertFalse(LockPolicy.shouldLock(enabled = true, lastUnlockAt = now - LockPolicy.TIMEOUT_MS + 1, now = now))
    }

    @Test
    fun comingBackAfterAWhileAsksAgain() {
        assertTrue(LockPolicy.shouldLock(enabled = true, lastUnlockAt = now - LockPolicy.TIMEOUT_MS, now = now))
        assertTrue(LockPolicy.shouldLock(enabled = true, lastUnlockAt = now - 3600_000L, now = now))
    }

    @Test
    fun aClockThatWentBackwardsAsksAgain() {
        assertTrue(LockPolicy.shouldLock(enabled = true, lastUnlockAt = now + 60_000L, now = now))
    }
}

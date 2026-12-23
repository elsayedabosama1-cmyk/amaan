package com.amaan.parent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The connection indicator used to show socketConnected while the app was really polling, so it
 * said "offline" (or "online" for a socket that no longer existed) with no relation to the truth.
 * These tests pin the replacement: the state is the result of the last real sync.
 */
class SyncHealthTest {

    @Test
    fun nothingHasBeenTriedYet() {
        val health = SyncHealth()
        assertNull(health.ok)
        assertEquals("لسه ما اتزامنتش", health.label())
    }

    @Test
    fun aSuccessMarksTheAttemptAndTheTime() {
        val health = SyncHealth().failure(1000L, "timeout").success(2000L)
        assertEquals(true, health.ok)
        assertEquals(2000L, health.lastAttemptAt)
        assertEquals(2000L, health.lastSuccessAt)
        assertNull(health.lastError)
        assertTrue(health.label().contains("نجحت"))
    }

    @Test
    fun aFailureKeepsTheReasonAndTheLastSuccess() {
        val health = SyncHealth().success(1000L).failure(5000L, "الخادم رد 500")
        assertEquals(false, health.ok)
        assertEquals(5000L, health.lastAttemptAt)
        assertEquals(1000L, health.lastSuccessAt)
        assertEquals("الخادم رد 500", health.lastError)
        assertTrue(health.label().contains("فشلت"))
        assertTrue(health.label().contains("500"))
    }

    @Test
    fun anEmptyReasonIsReplaced() {
        val health = SyncHealth().failure(10L, "   ")
        assertEquals("سبب غير معروف", health.lastError)
    }

    @Test
    fun stalenessCountsFromTheLastSuccess() {
        val health = SyncHealth().success(10_000L)
        assertFalse(health.stale(now = 20_000L, windowMs = 15_000L))
        assertTrue(health.stale(now = 40_000L, windowMs = 15_000L))
        assertTrue(SyncHealth().stale(now = 1L, windowMs = 1L))
    }
}

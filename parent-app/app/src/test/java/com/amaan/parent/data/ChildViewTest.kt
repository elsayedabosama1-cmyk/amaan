package com.amaan.parent.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The connection pill on a child's card.
 *
 * The bug these tests hold down: the card read `lastSeenAt > 0`, so it said "متصل" for any device
 * that had *ever* reported. A phone switched off for three days still looked connected, which is
 * the opposite of what the protection section exists to make obvious.
 *
 * Timestamps on this screen are seconds, so [now] and every `lastSeenAt` here are seconds too.
 */
class ChildViewTest {

    private val now = 1_766_500_000L
    private val minute = 60L
    private val hour = 60 * minute
    private val day = 24 * hour

    private fun child(
        online: Boolean? = null,
        lastSeenAt: Long = now - minute
    ) = ChildView(
        id = "dev-1",
        name = "سارة",
        battery = 80,
        locked = false,
        online = online,
        lastSeenAt = lastSeenAt,
        location = null,
        locationAt = 0L,
        lastPhotoPath = null,
        lastPhotoAt = 0L,
        events = emptyList(),
        alertCount = 0
    )

    @Test
    fun aDeviceHeardFromAMinuteAgoIsConnected() {
        assertTrue(ChildViews.connected(child(lastSeenAt = now - minute), now))
    }

    @Test
    fun aDeviceSilentForDaysIsNotConnected() {
        assertFalse(ChildViews.connected(child(lastSeenAt = now - 3 * day), now))
    }

    @Test
    fun oneMissedBeaconIsStillConnected() {
        // The child app beacons every 30 minutes; one missed round must not turn the card red.
        assertTrue(ChildViews.connected(child(lastSeenAt = now - hour), now))
    }

    @Test
    fun aDeviceThatNeverReportedIsNotConnected() {
        assertFalse(ChildViews.connected(child(lastSeenAt = 0L), now))
    }

    @Test
    fun silenceRightAtTheWindowEdgeIsStillConnected() {
        // 90 minutes is the window; exactly at the edge the device has not yet been given up on.
        assertTrue(ChildViews.connected(child(lastSeenAt = now - 90 * minute), now))
        assertFalse(ChildViews.connected(child(lastSeenAt = now - 90 * minute - 1L), now))
    }

    @Test
    fun theRelaySayingOnlineWins() {
        // The relay's own answer is the source of truth when it gives one.
        assertTrue(ChildViews.connected(child(online = true, lastSeenAt = now - 3 * day), now))
    }

    @Test
    fun aFutureLastSeenIsNotTreatedAsSilence() {
        // A device whose clock runs ahead reports a timestamp in the future; that must read as
        // connected, not as a negative age that fails the window test.
        assertTrue(ChildViews.connected(child(lastSeenAt = now + hour), now))
    }
}

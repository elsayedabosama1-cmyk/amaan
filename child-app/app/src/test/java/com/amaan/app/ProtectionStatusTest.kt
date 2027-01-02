package com.amaan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the child's screen is allowed to call "محمي".
 *
 * The bug these tests hold down: the screen said "الحماية شغالة" whenever the switch was on, while
 * the geofence could be unregistered, the block monitor dead, the watchdog cancelled, or the
 * notification permission refused. Every one of those is a part of the promise that is not being
 * kept.
 */
class ProtectionStatusTest {

    private fun allOn() = ProtectionFacts(
        consentActive = true,
        paired = true,
        guardOn = true,
        guardRunning = true,
        notificationsAllowed = true,
        locationPermission = true,
        zoneWanted = true,
        zoneArmed = true,
        blocksExist = true,
        blockServiceRunning = true,
        blockPermissionsOk = true,
        watchdogArmed = true,
    )

    @Test
    fun everyPartLiveIsTheOnlyWayToSayProtected() {
        val report = ProtectionCheck.evaluate(allOn())
        assertTrue(report.protected)
        assertTrue(report.missing.isEmpty())
        assertTrue(report.headline.startsWith("محمي"))
    }

    @Test
    fun aSwitchThatIsOnWithNoServiceIsNotProtected() {
        val report = ProtectionCheck.evaluate(allOn().copy(guardRunning = false))
        assertFalse(report.protected)
        assertEquals(listOf(ProtectionPart.GUARD), report.missing)
        assertTrue(report.headline.contains("خدمة الحماية"))
    }

    @Test
    fun aZoneThatWasAskedForAndIsNotRegisteredIsMissing() {
        val report = ProtectionCheck.evaluate(allOn().copy(zoneArmed = false))
        assertFalse(report.protected)
        assertEquals(listOf(ProtectionPart.ZONE), report.missing)
    }

    @Test
    fun aFamilyWithNoZoneIsNotMissingOne() {
        val report = ProtectionCheck.evaluate(allOn().copy(zoneWanted = false, zoneArmed = false))
        assertTrue(report.protected)
    }

    @Test
    fun blocksWithADeadMonitorOrNoAccessAreNotProtected() {
        val dead = ProtectionCheck.evaluate(allOn().copy(blockServiceRunning = false))
        assertEquals(listOf(ProtectionPart.BLOCKING), dead.missing)
        val noAccess = ProtectionCheck.evaluate(allOn().copy(blockPermissionsOk = false))
        assertEquals(listOf(ProtectionPart.BLOCK_ACCESS), noAccess.missing)
    }

    @Test
    fun withNoBlocksTheBlockPartsAreNotRequired() {
        val report = ProtectionCheck.evaluate(
            allOn().copy(blocksExist = false, blockServiceRunning = false, blockPermissionsOk = false)
        )
        assertTrue(report.protected)
    }

    @Test
    fun everyMissingPartIsNamedAtOnce() {
        val report = ProtectionCheck.evaluate(
            ProtectionFacts(
                consentActive = false,
                paired = false,
                guardOn = false,
                guardRunning = false,
                notificationsAllowed = false,
                locationPermission = false,
                zoneWanted = true,
                zoneArmed = false,
                blocksExist = true,
                blockServiceRunning = false,
                blockPermissionsOk = false,
                watchdogArmed = false,
            )
        )
        assertFalse(report.protected)
        assertEquals(ProtectionPart.values().toList(), report.missing)
    }

    /* --------------------------------------------------------- the geofence gate */

    @Test
    fun aZoneAlertNeedsConsentAndGuardAndPairing() {
        assertTrue(ProtectionCheck.zoneAlertsAllowed(consentActive = true, guardOn = true, paired = true))
        assertFalse(ProtectionCheck.zoneAlertsAllowed(consentActive = false, guardOn = true, paired = true))
        assertFalse(ProtectionCheck.zoneAlertsAllowed(consentActive = true, guardOn = false, paired = true))
        assertFalse(ProtectionCheck.zoneAlertsAllowed(consentActive = true, guardOn = true, paired = false))
    }

    /* ------------------------------------------------------ no notification, no photo */

    @Test
    fun aCaptureWithoutAVisibleNotificationIsRefused() {
        assertEquals(
            "no_notification_permission",
            ProtectionCheck.captureBlockedReason(notificationsAllowed = false, channelBlocked = false)
        )
        assertEquals(
            "notification_channel_off",
            ProtectionCheck.captureBlockedReason(notificationsAllowed = true, channelBlocked = true)
        )
        assertTrue(ProtectionCheck.captureBlockedReason(notificationsAllowed = true, channelBlocked = false) == null)
    }

    @Test
    fun theRefusalSaysWhyInWords() {
        assertTrue(ProtectionCheck.captureBlockedText("no_notification_permission").contains("إذن الإشعارات"))
        assertTrue(ProtectionCheck.captureBlockedText("notification_channel_off").contains("مقفولة"))
    }
}

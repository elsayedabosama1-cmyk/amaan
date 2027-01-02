package com.amaan.parent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The words for an alert from the child's phone.
 *
 * The bug these tests hold down: every kind the child could send that the parent's `when` did not
 * know fell through to one generic line, so "protection was off for three hours" and "the photo was
 * refused" read the same.
 */
class AlertLogicTest {

    @Test
    fun thePhonesOwnSentenceWins() {
        assertEquals("الحماية اتوقفت مؤقتًا على فون سارة", AlertLogic.body("protection_off", "الحماية اتوقفت مؤقتًا على فون سارة"))
        assertEquals("anything", AlertLogic.body(null, "anything"))
    }

    @Test
    fun aStopIsNotAPhoto() {
        assertTrue(AlertLogic.body("protection_off", null).contains("الحماية"))
        assertTrue(AlertLogic.body("photo_blocked", null).contains("الصورة"))
        assertTrue(AlertLogic.body("protection_restarted", null).contains("رجعت"))
        assertTrue(AlertLogic.body("uninstall_protection_off", null).contains("حذف"))
    }

    @Test
    fun aRefusedUnsignedCommandIsSaidOutLoud() {
        assertTrue(AlertLogic.body("command_refused", null).contains("موقّع"))
    }

    @Test
    fun anUnknownKindIsStillShownAsAnAlert() {
        assertEquals(AlertLogic.UNKNOWN, AlertLogic.body("something_new", null))
        assertEquals(AlertLogic.UNKNOWN, AlertLogic.body(null, null))
        assertEquals(AlertLogic.UNKNOWN, AlertLogic.body("  ", "  "))
    }

    @Test
    fun theTitleFollowsTheKind() {
        assertEquals("الحماية اتأثرت", AlertLogic.title("protection_off"))
        assertEquals("الحماية رجعت", AlertLogic.title("protection_restarted"))
        assertEquals("الكاميرا", AlertLogic.title("photo_blocked"))
        assertEquals("النطاق الجغرافي", AlertLogic.title("zone_exit"))
        assertEquals("تنبيه من موبايل الابنة", AlertLogic.title("whatever"))
    }
}

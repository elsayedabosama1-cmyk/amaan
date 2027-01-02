package com.amaan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The consent screen is the only thing that switches the app on, so both paths are pinned here.
 *
 * The old text described four things the app does and stayed silent about six it also does. These
 * tests hold the text to the app: every capability that sends something to the parent has a
 * sentence, and the app list — the most sensitive of them — is named as optional.
 */
class ConsentTest {

    private val text = ConsentText.fullText()

    @Test fun theTextCoversEverythingTheAppReallyDoes() {
        assertTrue("camera", text.contains("الكاميرا"))
        assertTrue("location", text.contains("الموقع"))
        assertTrue("reboot", text.contains("ريستارت"))
        assertTrue("30 minute default", text.contains("٣٠ دقيقة"))
        assertTrue("stream", text.contains("بث الكاميرا"))
        assertTrue("stream takes several photos", text.contains("صور متتابعة"))
        assertTrue("device state", text.contains("البطارية"))
        assertTrue("geofence", text.contains("النطاق الجغرافي"))
        assertTrue("app blocking", text.contains("حجب التطبيقات"))
        assertTrue("app list", text.contains("قائمة التطبيقات"))
        assertTrue("retention", text.contains("مدة الاحتفاظ"))
        assertTrue("who sees the data", text.contains("السيرفر"))
        assertTrue("withdrawing consent stops everything", text.contains("سحب الموافقة"))
        assertEquals(11, ConsentText.POINTS.size)
    }

    @Test fun theAppListIsOptionalAndOffByDefault() {
        assertTrue(ConsentText.APP_LIST.contains("اختيارية"))
        assertTrue(ConsentText.APP_LIST.contains("مقفول افتراضيًا"))
    }

    @Test fun theTextSaysTheServerSeesThePhotosAndTheLocation() {
        assertTrue(ConsentText.WHO_SEES.contains("الصور"))
        assertTrue(ConsentText.WHO_SEES.contains("الموقع"))
        assertTrue(ConsentText.WHO_SEES.contains("مشفّرة"))
    }

    @Test fun theTextSaysHowLongThingsAreKept() {
        assertTrue(ConsentText.RETENTION.contains("٧ أيام"))
        // The relay deletes on its own: locations at 30 days, events at 90, acked commands at 30.
        // The text has to name those numbers, not "until it is deleted", or the person is told a
        // retention rule the server does not actually keep.
        assertTrue(ConsentText.RETENTION.contains("٣٠ يوم"))
        assertTrue(ConsentText.RETENTION.contains("٩٠ يوم"))
    }

    @Test fun theTextSaysNoNotificationMeansNoPhoto() {
        assertTrue(ConsentText.CAMERA.contains("إذن الإشعارات"))
        assertTrue(ConsentText.STREAM.contains("مفيش إشعار ظاهر، مفيش تصوير"))
    }

    @Test fun refusalLeavesTheAppOff() {
        assertFalse(ConsentGate.isActive(accepted = false, acceptedVersion = ""))
        assertFalse(ConsentGate.isActive(accepted = false, acceptedVersion = ConsentText.VERSION))
    }

    @Test fun acceptanceTurnsTheAppOn() {
        assertTrue(ConsentGate.isActive(accepted = true, acceptedVersion = ConsentText.VERSION))
    }

    @Test fun olderWordingDoesNotCount() {
        // Anyone who accepted the four-point text has to read this one before the app switches on.
        assertFalse(ConsentGate.isActive(accepted = true, acceptedVersion = "1.1"))
    }

    @Test fun streamCommandsRoute() {
        assertEquals(Command.Stream(true), Router.route("بث الكاميرا"))
        assertEquals(Command.Stream(false), Router.route("وقف البث"))
        // The plain photo command must still be a photo, not a stream.
        assertEquals(Command.Photo(false), Router.route("صورة"))
    }
}

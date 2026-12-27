package com.amaan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The consent screen is the only thing that switches the app on, so both paths are pinned here. */
class ConsentTest {

    @Test fun textCoversTheFourDisclosures() {
        val t = ConsentText.fullText()
        assertTrue("camera", t.contains("الكاميرا"))
        assertTrue("location", t.contains("الموقع"))
        assertTrue("reboot", t.contains("ريستارت"))
        assertTrue("30 minute default", t.contains("٣٠ دقيقة"))
        assertTrue("stream", t.contains("بث الكاميرا"))
        assertTrue("stream takes several photos", t.contains("صور متتابعة"))
        assertEquals(4, ConsentText.POINTS.size)
    }

    @Test fun refusalLeavesTheAppOff() {
        assertFalse(ConsentGate.isActive(accepted = false, acceptedVersion = ""))
        assertFalse(ConsentGate.isActive(accepted = false, acceptedVersion = ConsentText.VERSION))
    }

    @Test fun acceptanceTurnsTheAppOn() {
        assertTrue(ConsentGate.isActive(accepted = true, acceptedVersion = ConsentText.VERSION))
    }

    @Test fun olderWordingDoesNotCount() {
        assertFalse(ConsentGate.isActive(accepted = true, acceptedVersion = "0.9"))
    }

    @Test fun streamCommandsRoute() {
        assertEquals(Command.Stream(true), Router.route("بث الكاميرا"))
        assertEquals(Command.Stream(false), Router.route("وقف البث"))
        // The plain photo command must still be a photo, not a stream.
        assertEquals(Command.Photo(false), Router.route("صورة"))
    }
}

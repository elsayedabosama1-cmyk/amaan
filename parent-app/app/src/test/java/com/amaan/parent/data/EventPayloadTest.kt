package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * These three JSON objects are verbatim responses captured from the deployed relay
 * (GET /v1/events) on 19 Dec 2026. The relay flattens the event payload onto the event object,
 * which is what broke the parent screen; this test pins that shape.
 */
class EventPayloadTest {

    private val locationJson = """{"id":"c2f5d3cc","device_id":"dev-child","created_at":1797637124,
        "type":"location","lat":30.0459,"lon":31.2243,"accuracy":9,"ts":1797637124087}"""

    private val alertJson = """{"id":"ec6d95f9","device_id":"dev-child","created_at":1797637124,
        "type":"alert","kind":"zone_exit","ts":1797637124534,"message":"خرجت من النطاق"}"""

    private val photoJson = """{"id":"ad201c9c","device_id":"dev-child","created_at":1797637124,
        "type":"photo","kind":"front","bytes":344,
        "sha256":"ab4f3a10","live":true}"""

    @Test
    fun eventCursorSecondsAreConvertedToRelayMilliseconds() {
        assertEquals(1797637124000L, relaySinceMillis(1797637124L))
        assertEquals(1797637124000L, relaySinceMillis(1797637124000L))
        assertEquals(0L, relaySinceMillis(0L))
    }

    @Test
    fun flattenedLocationIsReadable() {
        val event = parseEvent(JSONObject(locationJson))
        assertNotNull(event)
        assertEquals("location", event!!.type)
        assertEquals(30.0459, event.payload.num("lat")!!, 0.000001)
        assertEquals(31.2243, event.payload.num("lon")!!, 0.000001)
        assertEquals(9, event.payload.int("accuracy"))
        assertEquals(1797637124087L, event.deviceTs)
    }

    @Test
    fun flattenedAlertIsReadable() {
        val event = parseEvent(JSONObject(alertJson))!!
        assertEquals("zone_exit", event.payload.text("kind"))
        assertEquals("خرجت من النطاق", event.payload.text("message"))
    }

    @Test
    fun flattenedPhotoIsReadable() {
        val event = parseEvent(JSONObject(photoJson))!!
        assertEquals("front", event.payload.text("kind"))
        assertEquals(344, event.payload.int("bytes"))
    }

    @Test
    fun nestedPayloadStillWorks() {
        val nested = """{"id":"x","device_id":"d","created_at":1,"type":"status",
            "payload":{"battery":55,"locked":true}}"""
        val event = parseEvent(JSONObject(nested))!!
        assertEquals(55, event.payload.int("battery"))
        assertEquals(true, event.payload.bool("locked"))
    }
}

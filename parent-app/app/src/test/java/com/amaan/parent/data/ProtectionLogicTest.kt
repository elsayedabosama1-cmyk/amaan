package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionLogicTest {

    @Test
    fun parsesServerProtectionStateAndLocation() {
        val json = JSONObject(
            """
            {
              "now": 2000,
              "children": [{
                "device_id": "child-1",
                "name": "سارة",
                "state": "paused",
                "last_seen": 1500,
                "last_location": { "lat": 30.1, "lon": 31.2, "ts": 1400 }
              }],
              "alerts": [{
                "id": "alert-1",
                "device_id": "child-1",
                "state": "paused",
                "from": "protected",
                "ts": 1900
              }]
            }
            """.trimIndent()
        )

        val protection = ProtectionLogic.parse(json, 3000)
        val child = protection.forDevice("child-1")

        assertTrue(protection.known)
        assertEquals(ProtectionState.PAUSED, protection.worst())
        assertEquals(1500L, child?.lastSeenAt)
        assertEquals(30.1, child?.lastLat ?: 0.0, 0.0001)
        assertEquals(31.2, child?.lastLon ?: 0.0, 0.0001)
        assertEquals(1, protection.alerts.size)
        assertEquals(ProtectionState.PROTECTED, protection.alerts.first().from)
    }

    @Test
    fun worstChildStateWinsAcrossHousehold() {
        val json = JSONObject(
            """
            {
              "now": 2000,
              "children": [
                { "device_id": "a", "state": "protected" },
                { "device_id": "b", "state": "paused" }
              ],
              "alerts": []
            }
            """.trimIndent()
        )

        assertEquals(ProtectionState.PAUSED, ProtectionLogic.parse(json, 3000).worst())
    }

    @Test
    fun firstObservationIsNotAnnouncedAsAStateChange() {
        val first = ProtectionAlert("a", "child-1", ProtectionState.STOPPED, null, 100)
        val transition = ProtectionAlert("b", "child-1", ProtectionState.PAUSED, ProtectionState.PROTECTED, 200)

        assertFalse(ProtectionLogic.newAlerts(listOf(first), 0).isNotEmpty())
        assertTrue(ProtectionLogic.newAlerts(listOf(transition), 100).contains(transition))
        assertTrue(ProtectionLogic.newAlerts(listOf(transition), 200).isEmpty())
    }
}

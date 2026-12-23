package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Repository-level behaviour without Android: the request bodies a command and a one-device delete
 * send, the two answers the relay gives for /v1/children and /v1/storage, and the merge that the
 * log list is built from.
 */
class RepoLogicTest {

    @Test
    fun aCommandAlwaysNamesItsTarget() {
        val body = RepoLogic.commandBody("dev-child", "photo_front", null)
        assertNotNull(body)
        assertEquals("dev-child", body!!.getString("device_id"))
        assertEquals("photo_front", body.getString("type"))
    }

    @Test
    fun aCommandWithNoChildIsNeverBuilt() {
        assertNull(RepoLogic.commandBody(null, "status", null))
        assertNull(RepoLogic.commandBody("", "status", null))
        assertNull(RepoLogic.commandBody("dev-child", " ", null))
    }

    @Test
    fun aZoneCommandCarriesItsPayload() {
        val payload = JSONObject().put("lat", 30.04).put("lon", 31.23).put("radius_m", 300)
        val body = RepoLogic.commandBody("dev-child", "set_zone", payload)!!
        val sent = body.getJSONObject("payload")
        assertEquals(30.04, sent.getDouble("lat"), 0.000001)
        assertEquals(300, sent.getInt("radius_m"))
    }

    @Test
    fun deleteDeviceSendsOneDeviceNotTheHousehold() {
        val body = RepoLogic.deviceBody("dev-child")
        assertEquals("dev-child", body.getString("device_id"))
        assertEquals(1, body.length())
    }

    @Test
    fun childrenAreReadFromEveryShapeTheRelayUsed() {
        val asDevices = RepoLogic.parseChildren(
            JSONObject("""{"devices":[{"id":"c1","role":"child","name":"سارة","battery":74,"locked":true}]}""")
        )
        assertEquals(1, asDevices.size)
        assertEquals("c1", asDevices[0].id)
        assertEquals("سارة", asDevices[0].name)
        assertEquals(74, asDevices[0].battery ?: -1)
        assertEquals(true, asDevices[0].locked)

        val asChildren = RepoLogic.parseChildren(
            JSONObject("""{"children":[{"device_id":"c2","role":"child"}]}""")
        )
        assertEquals("c2", asChildren[0].id)

        val asOneChild = RepoLogic.parseChildren(
            JSONObject("""{"child":{"id":"c3","name":"ابن"}}""")
        )
        assertEquals("c3", asOneChild[0].id)

        assertEquals(0, RepoLogic.parseChildren(null).size)
        assertEquals(0, RepoLogic.parseChildren(JSONObject("{}")).size)
    }

    @Test
    fun aDeviceWithNoIdIsSkippedAndDuplicatesCollapse() {
        val parsed = RepoLogic.parseChildren(
            JSONObject("""{"devices":[{"name":"بلا هوية"},{"id":"c1"},{"id":"c1"}]}""")
        )
        assertEquals(1, parsed.size)
        assertEquals("c1", parsed[0].id)
    }

    @Test
    fun lastSeenIsNormalisedToSeconds() {
        val seconds = RepoLogic.parseChildren(JSONObject("""{"devices":[{"id":"c1","last_seen":1797637124}]}"""))
        assertEquals(1797637124L, seconds[0].lastSeenAt ?: -1L)

        val millis = RepoLogic.parseChildren(JSONObject("""{"devices":[{"id":"c1","last_seen_at":1797637124087}]}"""))
        assertEquals(1797637124L, millis[0].lastSeenAt ?: -1L)
    }

    @Test
    fun storageNumbersAreReadAndMissingOnesStayNull() {
        val full = RepoLogic.parseStorage(
            JSONObject("""{"events":120,"photos":40,"bytes":1048576,"quota_bytes":10485760}""")
        )!!
        assertEquals(120, full.events ?: -1)
        assertEquals(40, full.photos ?: -1)
        assertEquals(1048576L, full.bytes ?: -1L)
        assertEquals(10485760L, full.quotaBytes ?: -1L)

        val wrapped = RepoLogic.parseStorage(JSONObject("""{"storage":{"events":7,"photos":1}}"""))!!
        assertEquals(7, wrapped.events ?: -1)
        assertNull(wrapped.bytes)

        assertNull(RepoLogic.parseStorage(null))
    }

    private fun event(id: String, at: Long, photo: String? = null) =
        AmEvent(id = id, deviceId = "c1", type = if (photo == null) "status" else "photo",
            createdAt = at, payload = null, photoPath = photo)

    @Test
    fun mergingKeepsOneRowPerEventNewestFirst() {
        val existing = listOf(event("a", 10), event("b", 20))
        val fresh = listOf(event("c", 30), event("a", 10))
        val merged = RepoLogic.mergeEvents(existing, fresh)
        assertEquals(listOf("c", "b", "a"), merged.map { it.id })
    }

    @Test
    fun aLaterCopyOfAnEventKeepsThePhotoThatIsAlreadyOnThePhone() {
        val existing = listOf(event("p", 10, photo = "/data/photos/p.jpg"))
        val fresh = listOf(event("p", 10))
        val merged = RepoLogic.mergeEvents(existing, fresh)
        assertEquals("/data/photos/p.jpg", merged[0].photoPath)
    }

    @Test
    fun theListIsCapped() {
        val many = (1..300).map { event("e$it", it.toLong()) }
        assertEquals(200, RepoLogic.mergeEvents(emptyList(), many).size)
        assertEquals(200, RepoLogic.mergeEvents(many, emptyList()).size)
    }

    @Test
    fun anEmptyBatchChangesNothing() {
        val existing = listOf(event("a", 10))
        assertEquals(existing, RepoLogic.mergeEvents(existing, emptyList()))
        assertTrue(RepoLogic.mergeEvents(emptyList(), emptyList()).isEmpty())
    }
}

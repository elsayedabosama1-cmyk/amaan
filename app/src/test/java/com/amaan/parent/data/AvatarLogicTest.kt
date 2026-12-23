package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Profile pictures without a phone: how a picture is sized, what name it is cached under, when it
 * has to be downloaded again, and that the relay's hash reaches the app through /v1/children.
 */
class AvatarLogicTest {

    @Test
    fun aLargePictureIsShrunkToFitAndKeepsItsShape() {
        assertEquals(512 to 384, AvatarLogic.fit(2000, 1500))
        assertEquals(384 to 512, AvatarLogic.fit(1500, 2000))
        assertEquals(512 to 512, AvatarLogic.fit(1024, 1024))
    }

    @Test
    fun aSmallPictureIsNeverBlownUp() {
        assertEquals(120 to 90, AvatarLogic.fit(120, 90))
    }

    @Test
    fun aBrokenSizeGivesNothingRatherThanACrash() {
        assertEquals(0 to 0, AvatarLogic.fit(0, 400))
        assertEquals(0 to 0, AvatarLogic.fit(-5, -5))
    }

    @Test
    fun theCacheNameIsTheRelayHashAndNothingElse() {
        assertEquals("a1b2c3d4e5f6.jpg", AvatarLogic.cacheName("A1B2C3D4E5F6"))
        assertNull(AvatarLogic.cacheName(null))
        assertNull(AvatarLogic.cacheName(""))
        assertNull(AvatarLogic.cacheName("../../etc/passwd"))
        assertNull(AvatarLogic.cacheName("short"))
    }

    @Test
    fun aPictureIsOnlyDownloadedWhenTheHashChanged() {
        assertTrue(AvatarLogic.needsFetch("abc12345", null))
        assertTrue(AvatarLogic.needsFetch("abc12345", "def67890"))
        assertFalse(AvatarLogic.needsFetch("abc12345", "abc12345"))
        assertFalse(AvatarLogic.needsFetch("ABC12345", "abc12345"))
        assertFalse(AvatarLogic.needsFetch(null, "abc12345"))
        assertFalse(AvatarLogic.needsFetch("", null))
    }

    @Test
    fun theRelayCeilingIsEnforcedBeforeSending() {
        assertFalse(AvatarLogic.tooLarge(AvatarLogic.MAX_BYTES))
        assertTrue(AvatarLogic.tooLarge(AvatarLogic.MAX_BYTES + 1))
    }

    @Test
    fun childrenCarryTheirPictureHash() {
        val json = JSONObject(
            """{"devices":[
                 {"id":"dev-a","name":"سارة","avatar_hash":"aabbccdd11223344"},
                 {"id":"dev-b","name":"منى"},
                 {"id":"dev-c","name":"خالد","avatar_hash":null}
               ]}"""
        )
        val devices = RepoLogic.parseChildren(json)
        assertEquals(3, devices.size)
        assertEquals("aabbccdd11223344", devices.first { it.id == "dev-a" }.avatarHash)
        assertNull(devices.first { it.id == "dev-b" }.avatarHash)
        assertNull(devices.first { it.id == "dev-c" }.avatarHash)
    }
}

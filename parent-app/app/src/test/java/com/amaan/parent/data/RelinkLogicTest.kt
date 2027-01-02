package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Relinking, without a phone: how the relay's `relink` block is read, what the parent is told while
 * they wait, and what the approval card says when a device claims the code with a different key.
 */
class RelinkLogicTest {

    private val now = 1_766_500_000_000L

    private fun json(body: String): JSONObject = JSONObject(body)

    @Test
    fun noRelinkBlockMeansNoRelink() {
        assertNull(RelinkLogic.parse(null, "dev-1"))
        assertNull(RelinkLogic.parse(json("""{"id":null}"""), "dev-1"))
        assertNull(RelinkLogic.parse(json("""{"id":""}"""), "dev-1"))
    }

    @Test
    fun aWaitingRequestIsReadAsWaiting() {
        val relink = RelinkLogic.parse(
            json(
                """{"id":"rel-1","status":"waiting","since":1766500000000,
                    "expires_at":1766586400000,"claimed_at":0,"new_device_name":null,"same_key":null}"""
            ),
            "dev-1"
        )!!
        assertEquals("rel-1", relink.id)
        assertEquals("dev-1", relink.deviceId)
        assertEquals(RelinkStatus.WAITING, relink.status)
        assertEquals(1766586400000L, relink.expiresAt)
        assertNull(relink.newDeviceName)
        assertFalse(relink.awaitingDecision)
    }

    @Test
    fun aClaimedRequestNeedsTheParentsDecision() {
        val relink = RelinkLogic.parse(
            json(
                """{"id":"rel-1","status":"claimed","since":1766500000000,
                    "expires_at":1766586400000,"claimed_at":1766510000000,
                    "new_device_name":"موبايل جديد","same_key":false}"""
            ),
            "dev-1"
        )!!
        assertTrue(relink.awaitingDecision)
        assertEquals("موبايل جديد", relink.newDeviceName)
        assertEquals(false, relink.sameKey)
        assertEquals(1766510000000L, relink.claimedAt)
    }

    @Test
    fun anUnknownStatusIsNeverReadAsApproved() {
        val relink = RelinkLogic.parse(json("""{"id":"rel-1","status":"weird"}"""), "dev-1")!!
        assertEquals(RelinkStatus.UNKNOWN, relink.status)
        assertFalse(relink.awaitingDecision)
    }

    @Test
    fun theCodeIsReadOutInTwoHalves() {
        assertEquals("ABCD-EFGH", RelinkLogic.codeLabel("abcdefgh"))
        assertEquals("ABCD-EFGH", RelinkLogic.codeLabel(" ABCD-EFGH "))
        assertEquals("— — — —", RelinkLogic.codeLabel(null))
        assertEquals("— — — —", RelinkLogic.codeLabel("ABC"))
    }

    @Test
    fun theWindowIsSpokenNotComputed() {
        assertEquals("فاضل 23 ساعة", RelinkLogic.remaining(now + 23 * 3_600_000L, now))
        assertEquals("فاضل 30 دقيقة", RelinkLogic.remaining(now + 30 * 60_000L, now))
        assertEquals("خلص الوقت", RelinkLogic.remaining(now - 1L, now))
        assertEquals("—", RelinkLogic.remaining(0L, now))
    }

    @Test
    fun theApprovalCardNamesTheDeviceAndTheChild() {
        val relink = RelinkLogic.parse(
            json(
                """{"id":"rel-1","status":"claimed","since":1,"expires_at":2,"claimed_at":3,
                    "new_device_name":"موبايل جديد","same_key":false}"""
            ),
            "dev-1"
        )!!
        val lines = RelinkLogic.approvalLines(relink, "سارة")
        assertTrue(lines.any { it.contains("موبايل جديد") })
        assertTrue(lines.any { it.contains("سارة") })
        assertTrue(lines.any { it.contains("مفتاح مختلف") })
        assertTrue(RelinkLogic.approvalTitle("سارة").contains("سارة"))
    }

    @Test
    fun theApprovalCardSaysWhenTheSameKeyClaimedTheCode() {
        val relink = RelinkLogic.parse(
            json("""{"id":"rel-1","status":"claimed","same_key":true}"""),
            "dev-1"
        )!!
        assertTrue(RelinkLogic.approvalLines(relink, "سارة").any { it.contains("الجهاز نفسه") })
    }

    @Test
    fun theStatusLineSaysWhatTheParentIsWaitingFor() {
        val waiting = RelinkLogic.parse(json("""{"id":"r","status":"waiting"}"""), "d")!!
        val claimed = RelinkLogic.parse(json("""{"id":"r","status":"claimed"}"""), "d")!!
        assertEquals("مستني الموبايل يدخل الكود", RelinkLogic.statusLabel(waiting))
        assertEquals("جهاز بيحاول يتربط — محتاج قرارك", RelinkLogic.statusLabel(claimed))
    }
}

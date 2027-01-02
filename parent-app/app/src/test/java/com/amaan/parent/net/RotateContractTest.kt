package com.amaan.parent.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `POST /v1/device/rotate` is the route the parent app's reset uses to replace its own identity
 * without losing the household. The relay checks the body field by field, and this test pins the
 * shape so the app cannot go back to sending `{}` — which the relay answers with `400 bad_pubkey`,
 * leaving the reset blocked and the old identity alive on the server.
 */
class RotateContractTest {

    private val jwk =
        """{"kty":"EC","crv":"P-256","x":"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU","y":"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"}"""

    @Test
    fun newPubkeyIsAnObjectWithXAndY() {
        val body = AmaanApi.rotateBody(jwk, "9f1c2b6e-3a44-4f0e-9a1d-2b3c4d5e6f70", "user_reset")
        val pubkey = body.optJSONObject("new_pubkey")
        assertTrue("new_pubkey must be a JSON object, not the JWK's text", pubkey != null)
        assertEquals("EC", pubkey!!.optString("kty"))
        assertEquals("P-256", pubkey.optString("crv"))
        assertTrue("x must be present", pubkey.optString("x").isNotBlank())
        assertTrue("y must be present", pubkey.optString("y").isNotBlank())
    }

    @Test
    fun theNewDeviceIdIsSentWhenTheAppChoseOne() {
        val body = AmaanApi.rotateBody(jwk, "9f1c2b6e-3a44-4f0e-9a1d-2b3c4d5e6f70", "user_reset")
        assertEquals("9f1c2b6e-3a44-4f0e-9a1d-2b3c4d5e6f70", body.optString("new_device_id"))
    }

    @Test
    fun aBlankDeviceIdIsLeftOutSoTheRelayCanChoose() {
        val body = AmaanApi.rotateBody(jwk, null, "user_reset")
        assertFalse("a blank id must not be sent as an empty string", body.has("new_device_id"))
        assertFalse(body.has("new_device_id"))
        assertTrue(body.has("new_pubkey"))
    }

    @Test
    fun theBodyCarriesNothingTheRelayWouldRefuse() {
        // The relay answers any key outside {new_pubkey, new_device_id, reason} with 400 bad_request.
        val body = AmaanApi.rotateBody(jwk, "9f1c2b6e-3a44-4f0e-9a1d-2b3c4d5e6f70", "user_reset")
        val keys = body.keys().asSequence().toSet()
        assertEquals(setOf("new_pubkey", "new_device_id", "reason"), keys)
    }

    @Test
    fun theReasonIsAlwaysPresentAndShort() {
        val body = AmaanApi.rotateBody(jwk, null, "user_reset")
        assertEquals("user_reset", body.optString("reason"))
        assertTrue("the relay cuts the reason at 80 characters", body.optString("reason").length <= 80)
    }

    @Test
    fun theOldBodyIsGone() {
        // The defect the review found: the app used to post an empty object and the reset never ran.
        val body = AmaanApi.rotateBody(jwk, null, "user_reset")
        assertNull("an empty body is what the relay refuses", body.opt("device_id"))
    }
}

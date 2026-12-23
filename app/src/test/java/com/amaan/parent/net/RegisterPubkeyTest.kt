package com.amaan.parent.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relay reads `pubkey.x` and `pubkey.y` off the register body. Sending the JWK as text (which
 * is what 1.1.5 and earlier did) is answered with bad_pubkey and the device never registers, so the
 * shape is pinned here: a string for `pubkey` must fail this test.
 */
class RegisterPubkeyTest {

    private val jwk =
        """{"kty":"EC","crv":"P-256","x":"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU","y":"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"}"""

    @Test
    fun pubkeyIsAnObjectWithXAndY() {
        val body = AmaanApi.registerBody("أب", jwk)
        val pubkey = body.optJSONObject("pubkey")
        assertTrue("pubkey must be a JSON object, not a string", pubkey != null)
        assertEquals("EC", pubkey!!.optString("kty"))
        assertTrue("x must be present", pubkey.optString("x").isNotBlank())
        assertTrue("y must be present", pubkey.optString("y").isNotBlank())
    }

    @Test
    fun roleAndNameSurviveTheChange() {
        val body = AmaanApi.registerBody("أب", jwk)
        assertEquals("parent", body.optString("role"))
        assertEquals("أب", body.optString("name"))
    }
}

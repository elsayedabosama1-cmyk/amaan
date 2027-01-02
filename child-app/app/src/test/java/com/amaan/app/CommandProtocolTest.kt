package com.amaan.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * The two apps must agree on the bytes, or nothing works.
 *
 * The parent app carries its own copy of the canonical string (`com.amaan.parent.crypto.CommandAuth`)
 * and the child carries this one. They are separate files in separate packages, and the child module
 * does not have the parent's classes on its classpath, so each copy is pinned to the same golden
 * literal (captured from the parent's implementation) instead of one calling the other.
 */
class CommandProtocolTest {

    private val now = 1_766_500_000_000L
    private val device = "dev-child-1"
    private val audience = "amaan-backend-staging.elsayedabosama1.workers.dev"

    // Goldens captured from the PARENT implementation's CommandAuth.canonical() on 2 Jan 2027.
    // Both apps keep their own copy of the protocol; pinning each copy to the same literal is what
    // keeps them identical, and it works without one module seeing the other's classes.
    private val goldenNoPayload =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\n"
    private val goldenBlock =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\npackage=com.whatsapp&until=0"
    private val goldenGeofence =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\nlat=30.0444&lon=31.2357&radius_m=500"
    private val goldenInstagram =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\npackage=com.instagram&until=1766500600000"

    private fun jwk(pair: java.security.KeyPair): String {
        val pub = pair.public as ECPublicKey
        fun fixed(v: java.math.BigInteger): ByteArray {
            val raw = v.toByteArray()
            val out = ByteArray(32)
            val trimmed = if (raw.size > 32) raw.copyOfRange(raw.size - 32, raw.size) else raw
            System.arraycopy(trimmed, 0, out, 32 - trimmed.size, trimmed.size)
            return out
        }
        return JSONObject()
            .put("kty", "EC")
            .put("crv", "P-256")
            .put("x", CommandAuth.b64uEncode(fixed(pub.w.affineX)))
            .put("y", CommandAuth.b64uEncode(fixed(pub.w.affineY)))
            .toString()
    }

    private fun keyPair() = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()

    @Test
    fun theCanonicalStringStillMatchesTheParentGolden() {
        assertEquals(goldenNoPayload, CommandAuth.canonical(audience, "c-1", "block", device, now, null))
        assertEquals(goldenNoPayload, CommandAuth.canonical(audience, "c-1", "block", device, now, JSONObject()))
        assertEquals(
            goldenBlock,
            CommandAuth.canonical(
                audience, "c-1", "block", device, now,
                JSONObject().put("package", "com.whatsapp").put("until", 0L)
            )
        )
        assertEquals(
            goldenGeofence,
            CommandAuth.canonical(
                audience, "c-1", "block", device, now,
                JSONObject().put("lat", 30.0444).put("lon", 31.2357).put("radius_m", 500)
            )
        )
        assertEquals(
            goldenInstagram,
            CommandAuth.canonical(
                audience, "c-1", "block", device, now,
                JSONObject().put("package", "com.instagram").put("until", 1_766_500_600_000L)
            )
        )
    }

    @Test
    fun aCommandSignedTheWayTheParentSignsItIsAcceptedByTheChild() {
        val pair = keyPair()
        val payload = JSONObject().put("package", "com.whatsapp").put("until", 1_766_500_600_000L)
        val exp = now + 5 * 60_000L

        // The parent signs exactly these bytes (its canonical() output is the golden above).
        val message = CommandAuth.canonical(audience, "c-42", "block", device, exp, payload)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(message.toByteArray(Charsets.UTF_8))
        val signature = CommandAuth.b64uEncode(CommandAuth.derToRaw(signer.sign()))

        // The child rebuilds it from the fields the relay forwards and checks it.
        val incoming = CommandAuth.Incoming(
            clientId = "c-42",
            type = "block",
            deviceId = device,
            exp = exp,
            signature = signature,
            payload = payload,
            audience = audience,
        )
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming, now)
        assertTrue(verdict.ok)
        assertEquals("c-42", verdict.clientId)
    }

    @Test
    fun theAudienceOfARelayUrlIsTheHostWhateverThePathOrSlash() {
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev/"))
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev"))
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev/x"))
    }
}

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
 * and the child carries this one. They are separate files in separate packages, so the only thing
 * keeping them identical is a test that builds the same command with both and compares — and then
 * signs with the parent's copy and verifies with the child's.
 */
class CommandProtocolTest {

    private val now = 1_766_500_000_000L
    private val device = "dev-child-1"
    private val audience = "amaan-backend-staging.elsayedabosama1.workers.dev"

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
    fun bothAppsBuildTheSameStringForEveryCommandShape() {
        val payloads = listOf<JSONObject?>(
            null,
            JSONObject(),
            JSONObject().put("package", "com.whatsapp").put("until", 0L),
            JSONObject().put("lat", 30.0444).put("lon", 31.2357).put("radius_m", 500),
            JSONObject().put("package", "com.instagram").put("until", 1_766_500_600_000L),
        )
        for (payload in payloads) {
            val parentSide = com.amaan.parent.crypto.CommandAuth.canonical(audience, "c-1", "block", device, now, payload)
            val childSide = CommandAuth.canonical(audience, "c-1", "block", device, now, payload)
            assertEquals(parentSide, childSide)
        }
    }

    @Test
    fun aCommandSignedByTheParentIsAcceptedByTheChild() {
        val pair = keyPair()
        val payload = JSONObject().put("package", "com.whatsapp").put("until", 1_766_500_600_000L)
        val exp = now + 5 * 60_000L

        // The parent's side: sign what it would send.
        val message = com.amaan.parent.crypto.CommandAuth.canonical(audience, "c-42", "block", device, exp, payload)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(message.toByteArray(Charsets.UTF_8))
        val signature = com.amaan.parent.crypto.CommandAuth.b64uEncode(
            com.amaan.parent.crypto.CommandAuth.derToRaw(signer.sign())
        )

        // The child's side: rebuild it from the fields the relay forwards and check it.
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
    fun theParentAndChildAgreeOnTheAudienceOfARelayUrl() {
        assertEquals(
            com.amaan.parent.crypto.CommandAuth.audienceOf("https://amaan-relay.example.workers.dev/"),
            CommandAuth.audienceOf("https://amaan-relay.example.workers.dev")
        )
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev/x"))
    }
}

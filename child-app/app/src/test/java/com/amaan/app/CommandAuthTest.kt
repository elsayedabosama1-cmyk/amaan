package com.amaan.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * A command is the parent's because it carries the parent's signature, not because the relay passed
 * it on. These tests sign with a real P-256 key and check every way the check must say no.
 */
class CommandAuthTest {

    private val now = 1_766_500_000_000L
    private val device = "dev-child-1"
    private val audience = "amaan-backend-staging.elsayedabosama1.workers.dev"

    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), java.security.SecureRandom()) }
            .generateKeyPair()

    private fun jwk(pair: KeyPair): String {
        val pub = pair.public as java.security.interfaces.ECPublicKey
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

    private fun sign(pair: KeyPair, message: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(message.toByteArray(Charsets.UTF_8))
        return CommandAuth.b64uEncode(CommandAuth.derToRaw(signer.sign()))
    }

    private fun payload() = JSONObject().put("package", "com.whatsapp").put("until", 1_766_500_600_000L)

    private fun incoming(pair: KeyPair, exp: Long = now + 5 * 60 * 1000L, payload: JSONObject? = payload()): CommandAuth.Incoming {
        val clientId = "c-1"
        val type = "block"
        val message = CommandAuth.canonical(audience, clientId, type, device, exp, payload)
        return CommandAuth.Incoming(
            clientId = clientId,
            type = type,
            deviceId = device,
            exp = exp,
            signature = sign(pair, message),
            payload = payload,
            audience = audience,
        )
    }

    @Test
    fun aSignedFreshCommandFromTheParentIsAccepted() {
        val pair = keyPair()
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair), now)
        assertTrue(verdict.ok)
        assertEquals("c-1", verdict.clientId)
    }

    @Test
    fun withNoConfirmedParentKeyEveryCommandIsRefused() {
        val pair = keyPair()
        val verdict = CommandAuth.check(null, audience, device, incoming(pair), now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.NO_PARENT_KEY, verdict.reason)
    }

    @Test
    fun aCommandWithNoSignatureIsRefused() {
        val pair = keyPair()
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair).copy(signature = null), now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.MISSING_SIGNATURE, verdict.reason)
    }

    @Test
    fun aCommandWithNoExpiryIsRefused() {
        val pair = keyPair()
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair, exp = 0L), now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.NO_EXPIRY, verdict.reason)
    }

    @Test
    fun anExpiredCommandIsRefused() {
        val pair = keyPair()
        val old = now - 11 * 60 * 1000L
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair, exp = old), now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.EXPIRED, verdict.reason)
    }

    @Test
    fun aCommandThatIsValidForTooLongIsRefused() {
        val pair = keyPair()
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair, exp = now + 60 * 60 * 1000L), now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.TTL_TOO_LONG, verdict.reason)
    }

    @Test
    fun aSmallClockDifferenceStillAcceptsAFreshCommand() {
        val pair = keyPair()
        // This phone's clock is two minutes behind: the command looks like it expired two minutes ago.
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair, exp = now - 60_000L), now)
        assertTrue(verdict.ok)
    }

    @Test
    fun aCommandSignedForAnotherRelayIsRefused() {
        val pair = keyPair()
        val other = incoming(pair).copy(audience = "someone-elses-relay.workers.dev")
        val verdict = CommandAuth.check(jwk(pair), audience, device, other, now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.WRONG_AUDIENCE, verdict.reason)
    }

    @Test
    fun aCommandAimedAtAnotherChildIsRefused() {
        val pair = keyPair()
        val verdict = CommandAuth.check(jwk(pair), audience, device, incoming(pair).copy(deviceId = "dev-child-2"), now)
        assertFalse(verdict.ok)
    }

    @Test
    fun aTamperedPayloadIsRefused() {
        val pair = keyPair()
        val original = payload()
        val command = incoming(pair, payload = original)
        // The relay swaps the package: the signature covers the payload, so this cannot pass.
        val tampered = command.copy(payload = JSONObject().put("package", "com.android.settings").put("until", 1_766_500_600_000L))
        val verdict = CommandAuth.check(jwk(pair), audience, device, tampered, now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.BAD_SIGNATURE, verdict.reason)
    }

    @Test
    fun aCommandSignedByAnotherKeyIsRefused() {
        val parent = keyPair()
        val stranger = keyPair()
        val command = incoming(stranger)
        val verdict = CommandAuth.check(jwk(parent), audience, device, command, now)
        assertFalse(verdict.ok)
        assertEquals(CommandAuth.BAD_SIGNATURE, verdict.reason)
    }

    @Test
    fun thePayloadIsCanonicalWhateverTheKeyOrderOrNumberForm() {
        val a = JSONObject().put("package", "com.whatsapp").put("until", 500).put("radius_m", 500.0)
        val b = JSONObject().put("radius_m", 500).put("until", 500L).put("package", "com.whatsapp")
        assertEquals(CommandAuth.canonicalPayload(a), CommandAuth.canonicalPayload(b))
        assertTrue(CommandAuth.canonicalPayload(a).contains("radius_m=500"))
    }

    @Test
    fun everyFieldOfTheCommandIsCoveredByTheString() {
        val base = CommandAuth.canonical(audience, "c-1", "block", device, now, payload())
        assertNotEquals(base, CommandAuth.canonical(audience, "c-2", "block", device, now, payload()))
        assertNotEquals(base, CommandAuth.canonical(audience, "c-1", "unblock", device, now, payload()))
        assertNotEquals(base, CommandAuth.canonical(audience, "c-1", "block", "other", now, payload()))
        assertNotEquals(base, CommandAuth.canonical(audience, "c-1", "block", device, now + 1, payload()))
        assertNotEquals(base, CommandAuth.canonical("other.host", "c-1", "block", device, now, payload()))
        assertNotEquals(base, CommandAuth.canonical(audience, "c-1", "block", device, now, JSONObject()))
    }

    @Test
    fun aFingerprintIsStableAndShort() {
        val pair = keyPair()
        val fp = CommandAuth.fingerprint(jwk(pair))
        assertEquals(11, fp.length)
        assertEquals(fp, CommandAuth.fingerprint(jwk(pair)))
        assertNotEquals(fp, CommandAuth.fingerprint(jwk(keyPair())))
    }
}

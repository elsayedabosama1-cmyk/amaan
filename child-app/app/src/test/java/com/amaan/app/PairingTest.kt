package com.amaan.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * Pairing produces a proposal the child confirms, never a pairing the relay declares.
 *
 * The bug these tests hold down: the child typed a code and the relay's "ok" was the whole story —
 * no name, no key, no way to tell her father from a stranger who talked her into typing his code.
 */
class PairingTest {

    private fun jwk(): String {
        val pair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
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

    @Test
    fun aClaimWithTheParentsNameAndKeyAsksTheChildToConfirm() {
        val key = jwk()
        val step = Pairing.plan("hh-1", "بابا", key)
        assertTrue(step is PairStep.Confirm)
        val confirm = step as PairStep.Confirm
        assertEquals("بابا", confirm.parentName)
        assertEquals("hh-1", confirm.householdId)
        assertEquals(key, confirm.parentJwk)
        assertEquals(CommandAuth.fingerprint(key), confirm.fingerprint)
        assertEquals(11, confirm.fingerprint.length)
    }

    @Test
    fun aClaimWithNoParentKeyNeverPairs() {
        val step = Pairing.plan("hh-1", "بابا", null)
        assertTrue(step is PairStep.Refused)
        assertEquals(Pairing.NO_PARENT_KEY, (step as PairStep.Refused).reason)
    }

    @Test
    fun aClaimWithNoHouseholdNeverPairs() {
        assertEquals(Pairing.NO_HOUSEHOLD, (Pairing.plan("", "بابا", jwk()) as PairStep.Refused).reason)
        assertEquals(Pairing.NO_HOUSEHOLD, (Pairing.plan(null, "بابا", jwk()) as PairStep.Refused).reason)
    }

    @Test
    fun aKeyThatIsNotAP256KeyIsRefused() {
        assertEquals(Pairing.BAD_PARENT_KEY, (Pairing.plan("hh-1", "بابا", "{}") as PairStep.Refused).reason)
        assertEquals(Pairing.BAD_PARENT_KEY, (Pairing.plan("hh-1", "بابا", "not json") as PairStep.Refused).reason)
    }

    @Test
    fun aParentWithNoNameIsStillConfirmableByFingerprint() {
        val step = Pairing.plan("hh-1", null, jwk())
        assertTrue(step is PairStep.Confirm)
        assertEquals(Pairing.UNKNOWN_PARENT, (step as PairStep.Confirm).parentName)
    }

    @Test
    fun eachRefusalHasItsOwnSentence() {
        assertTrue(Pairing.text(Pairing.NO_PARENT_KEY).contains("مفتاح الوالد"))
        assertTrue(Pairing.text(Pairing.NO_HOUSEHOLD).contains("بيت"))
        assertTrue(Pairing.text(Pairing.BAD_PARENT_KEY).contains("مش مفتاح صحيح"))
    }
}

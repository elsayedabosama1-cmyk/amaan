package com.amaan.parent.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * The two things that silently break a signed request:
 * the exact string that gets signed, and the DER -> raw r||s conversion.
 */
class SignatureFormatTest {

    @Test
    fun messageMatchesTheWorkerRule() {
        val message = SigningMessage.build(
            method = "post",
            pathWithQuery = "/v1/events?since=42",
            bodySha256Hex = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ts = 1_700_000_000L,
            nonce = "abcdefghijklmnop"
        )
        assertEquals(
            "POST\n/v1/events?since=42\n" +
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\n" +
                "1700000000\nabcdefghijklmnop",
            message
        )
    }

    @Test
    fun derConvertsToRawAndBack() {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair = generator.generateKeyPair()

        val payload = "POST\n/v1/register\nabc123\n1700000000\nnonce".toByteArray()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(payload)
        val der = signer.sign()

        val raw = DerSignature.toRaw(der)
        assertEquals(64, raw.size)
        assertTrue(raw.any { it.toInt() != 0 })

        // Rebuilding DER from the raw halves must verify with the same key: this fails if the
        // two integers were misaligned, truncated or padded on the wrong side.
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pair.public)
        verifier.update(payload)
        assertTrue(verifier.verify(DerSignature.toDer(raw)))
    }

    @Test
    fun publicKeyBecomesAJwkWebCryptoAccepts() {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair = generator.generateKeyPair()
        val jwk = Jwk.of(pair.public as ECPublicKey)

        assertTrue(jwk.contains("\"kty\":\"EC\""))
        assertTrue(jwk.contains("\"crv\":\"P-256\""))
        assertTrue(!jwk.contains("key_ops"))
        assertTrue(!jwk.contains("\"d\":"))

        val x = Regex("\"x\":\"([^\"]+)\"").find(jwk)!!.groupValues[1]
        val decoded = Base64.getUrlDecoder().decode(x)
        assertEquals(32, decoded.size)
    }
}

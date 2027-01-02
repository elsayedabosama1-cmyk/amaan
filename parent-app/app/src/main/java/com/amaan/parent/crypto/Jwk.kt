package com.amaan.parent.crypto

import java.math.BigInteger
import java.security.interfaces.ECPublicKey

/**
 * The public key as a JWK, exactly the shape WebCrypto's importKey('jwk', ...) accepts for
 * an ECDSA verify key. No key_ops: WebCrypto rejects a key whose key_ops lacks "verify".
 *
 * Built as text on purpose: no org.json here, so the shape is unit-testable on the JVM.
 */
object Jwk {

    fun of(publicKey: ECPublicKey): String {
        val x = Base64Url.encode(coordinate(publicKey.w.affineX))
        val y = Base64Url.encode(coordinate(publicKey.w.affineY))
        return "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"$x\",\"y\":\"$y\"}"
    }

    fun coordinate(value: BigInteger, length: Int = 32): ByteArray {
        val raw = value.toByteArray()
        val trimmed = when {
            raw.size == length + 1 && raw[0] == 0.toByte() -> raw.copyOfRange(1, raw.size)
            raw.size > length -> raw.copyOfRange(raw.size - length, raw.size)
            else -> raw
        }
        val out = ByteArray(length)
        System.arraycopy(trimmed, 0, out, length - trimmed.size, trimmed.size)
        return out
    }
}

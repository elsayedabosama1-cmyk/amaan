package com.amaan.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * The device identity: one EC P-256 key pair created inside the Android Keystore on first run.
 * The private key never leaves the keystore - there is no password, no token and no shared secret
 * anywhere in the app or on the relay. Every request is signed with this key.
 */
object DeviceKey {
    private const val ALIAS = "amaan_device_key"
    private const val PROVIDER = "AndroidKeyStore"
    private const val CURVE = "secp256r1"

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    @Synchronized
    private fun ensureKey(): KeyStore {
        val store = keyStore()
        if (!store.containsAlias(ALIAS)) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
            generator.initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(false)
                    .build()
            )
            generator.generateKeyPair()
        }
        return keyStore()
    }

    /** The public half as a JWK string, which is exactly what the relay stores. */
    fun publicJwk(ctx: Context): String {
        val entry = ensureKey().getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        val public = entry.certificate.publicKey as ECPublicKey
        val x = fixed(public.w.affineX, 32)
        val y = fixed(public.w.affineY, 32)
        return JSONObject()
            .put("kty", "EC")
            .put("crv", "P-256")
            .put("x", b64u(x))
            .put("y", b64u(y))
            .toString()
    }

    /** Signs the canonical string and returns the raw r||s signature the relay expects. */
    fun sign(ctx: Context, message: String): String {
        val entry = ensureKey().getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(entry.privateKey)
        signature.update(message.toByteArray(Charsets.UTF_8))
        return b64u(derToRaw(signature.sign()))
    }

    private fun fixed(value: BigInteger, length: Int): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(length)
        val trimmed = if (raw.size > length) raw.copyOfRange(raw.size - length, raw.size) else raw
        System.arraycopy(trimmed, 0, out, length - trimmed.size, trimmed.size)
        return out
    }

    /** Java/Android emit DER; WebCrypto (the relay) wants the raw 64-byte form. */
    private fun derToRaw(der: ByteArray): ByteArray {
        var index = 0
        require(der[index++] == 0x30.toByte()) { "not a DER sequence" }
        if (der[index].toInt() and 0x80 != 0) index += 1 + (der[index].toInt() and 0x7f)
        else index += 1
        val out = ByteArray(64)
        for (slot in 0..1) {
            require(der[index++] == 0x02.toByte()) { "not a DER integer" }
            var length = der[index++].toInt()
            if (length and 0x80 != 0) {
                val bytes = length and 0x7f
                length = 0
                repeat(bytes) { length = (length shl 8) or (der[index++].toInt() and 0xff) }
            }
            var start = index
            var end = index + length
            while (start < end - 1 && der[start] == 0.toByte()) start++
            val size = end - start
            require(size <= 32) { "unexpected DER integer length" }
            System.arraycopy(der, start, out, slot * 32 + (32 - size), size)
            index = end
        }
        return out
    }

    private fun b64u(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}

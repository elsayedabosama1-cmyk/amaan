package com.amaan.parent.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * The device identity: an EC P-256 key generated inside Android Keystore.
 *
 * The private key never leaves the keystore. The relay only ever sees the public JWK and
 * ECDSA signatures in raw r||s form (64 bytes, base64url), which is what WebCrypto verifies.
 */
object DeviceKeys {

    private const val ALIAS = "amaan_parent_key"
    private const val KEYSTORE = "AndroidKeyStore"

    /** Creates the key on first use, then returns the same public key forever. */
    fun ensureKey(): ECPublicKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) return entry.certificate.publicKey as ECPublicKey

        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        kpg.initialize(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return kpg.generateKeyPair().public as ECPublicKey
    }

    fun publicJwk(): String = Jwk.of(ensureKey())

    /** Signs the exact message bytes and returns base64url(raw r||s). */
    fun sign(message: ByteArray): String {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(entry.privateKey)
        signer.update(message)
        return Base64Url.encode(DerSignature.toRaw(signer.sign()))
    }

    /** Shows whether the key exists, without exporting anything. */
    fun hasKey(): Boolean = runCatching {
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.containsAlias(ALIAS)
    }.getOrDefault(false)

    /** Eleven characters, built the same way the child builds hers, so two screens can be compared. */
    fun fingerprint(): String = runCatching { CommandAuth.fingerprint(publicJwk()) }.getOrDefault("—")
}

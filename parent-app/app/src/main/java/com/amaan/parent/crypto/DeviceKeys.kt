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
 *
 * ## Two slots, so an identity can actually be rotated
 *
 * A rotation needs a NEW key, and it needs the old one to still be able to sign the request that
 * retires it — otherwise a phone that failed halfway is left with no identity at all. Keystore has no
 * "rename", so the two keys live in two fixed slots:
 *
 *  - [SLOT_A] is the key the app signs with, unless it is absent and [SLOT_B] is present.
 *  - A rotation writes a fresh key into the slot that is **not** active ([beginRotation]), the app
 *    signs the rotation request with the old key, and only after the relay confirms does
 *    [commitRotation] delete the old key. From that moment the new one is the active slot.
 *
 * The next rotation goes the other way, so the two slots alternate for the life of the install.
 */
object DeviceKeys {

    /** The first key this install ever made. */
    private const val SLOT_A = "amaan_parent_key"

    /** The key a rotation produced, until the rotation is committed. */
    private const val SLOT_B = "amaan_parent_key_next"

    private const val KEYSTORE = "AndroidKeyStore"

    private fun keystore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** The alias this app signs with right now, or null before the first key exists. */
    fun activeAlias(): String? = runCatching {
        val ks = keystore()
        when {
            ks.containsAlias(SLOT_A) -> SLOT_A
            ks.containsAlias(SLOT_B) -> SLOT_B
            else -> null
        }
    }.getOrNull()

    /** Creates the key on first use, then returns the same public key forever. */
    fun ensureKey(): ECPublicKey {
        val alias = activeAlias() ?: return generate(SLOT_A)
        val entry = keystore().getEntry(alias, null) as KeyStore.PrivateKeyEntry
        return entry.certificate.publicKey as ECPublicKey
    }

    fun publicJwk(): String = Jwk.of(ensureKey())

    /** The public JWK of the key sitting in [alias], without exporting anything private. */
    fun publicJwkOf(alias: String): String? = runCatching {
        val entry = keystore().getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: return null
        Jwk.of(entry.certificate.publicKey as ECPublicKey)
    }.getOrNull()

    /** Signs the exact message bytes with the active key and returns base64url(raw r||s). */
    fun sign(message: ByteArray): String {
        val alias = activeAlias() ?: run { generate(SLOT_A); SLOT_A }
        return signWith(alias, message)
    }

    /** Signs with one named slot. The rotation flow signs the retire request with the old key. */
    fun signWith(alias: String, message: ByteArray): String {
        val ks = keystore()
        val entry = ks.getEntry(alias, null) as KeyStore.PrivateKeyEntry
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(entry.privateKey)
        signer.update(message)
        return Base64Url.encode(DerSignature.toRaw(signer.sign()))
    }

    /**
     * Makes the next identity: a fresh key in the free slot, and its public JWK.
     *
     * Nothing about the current identity changes here — the app keeps signing with the old key until
     * [commitRotation]. A half-finished rotation is therefore recoverable: [cancelRotation] throws the
     * new key away and the phone is exactly where it started.
     */
    fun beginRotation(): String {
        val active = activeAlias() ?: run { generate(SLOT_A); SLOT_A }
        val target = if (active == SLOT_A) SLOT_B else SLOT_A
        delete(target)
        val key = generate(target)
        return Jwk.of(key)
    }

    /** The public JWK waiting to be committed, or null when no rotation is in flight. */
    fun pendingPublicJwk(): String? = runCatching {
        val active = activeAlias() ?: return null
        val pending = if (active == SLOT_A) SLOT_B else SLOT_A
        publicJwkOf(pending)
    }.getOrNull()

    /** Whether a rotation is waiting for the relay's answer. */
    fun hasPending(): Boolean = pendingPublicJwk() != null

    /** The slot holding the uncommitted rotation key, or null when no rotation is in flight. */
    fun pendingAlias(): String? = runCatching {
        val active = activeAlias() ?: return null
        val pending = if (active == SLOT_A) SLOT_B else SLOT_A
        if (keystore().containsAlias(pending)) pending else null
    }.getOrNull()

    /**
     * The relay accepted the new key: the old one is gone from this phone as well, and the new slot
     * becomes the identity every later request signs with. Returns false when there was nothing to
     * commit, which means the caller is already on the new key.
     */
    fun commitRotation(): Boolean {
        val active = activeAlias() ?: return false
        val pending = if (active == SLOT_A) SLOT_B else SLOT_A
        if (!runCatching { keystore().containsAlias(pending) }.getOrDefault(false)) return false
        delete(active)
        return true
    }

    /** Throws the uncommitted key away: the relay refused, or never answered. */
    fun cancelRotation() {
        val active = activeAlias() ?: return
        val pending = if (active == SLOT_A) SLOT_B else SLOT_A
        if (runCatching { keystore().containsAlias(pending) }.getOrDefault(false)) delete(pending)
    }

    /** Shows whether a key exists, without exporting anything. */
    fun hasKey(): Boolean = activeAlias() != null

    /** Eleven characters, built the same way the child builds hers, so two screens can be compared. */
    fun fingerprint(): String = runCatching { CommandAuth.fingerprint(publicJwk()) }.getOrDefault("—")

    private fun generate(alias: String): ECPublicKey {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        kpg.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return kpg.generateKeyPair().public as ECPublicKey
    }

    private fun delete(alias: String) {
        runCatching {
            val ks = keystore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }
    }
}

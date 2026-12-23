package com.amaan.parent.crypto

import java.util.Base64

/**
 * base64url without padding, as the relay expects for nonces and signatures.
 * java.util.Base64 is available from API 26, which is this app's minSdk, so it also works
 * in plain JVM unit tests.
 */
object Base64Url {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun decode(text: String): ByteArray = decoder.decode(text)
}

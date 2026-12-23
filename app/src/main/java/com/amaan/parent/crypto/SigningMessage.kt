package com.amaan.parent.crypto

/**
 * The exact string the relay signs and verifies, byte for byte:
 *
 *   METHOD \n path?query \n sha256_hex(body) \n ts \n nonce
 *
 * path?query includes the query string, so a proxy cannot add or change a parameter.
 * Pure Kotlin on purpose: it is unit tested against the worker's rule.
 */
object SigningMessage {
    fun build(
        method: String,
        pathWithQuery: String,
        bodySha256Hex: String,
        ts: Long,
        nonce: String
    ): String = buildString {
        append(method.uppercase())
        append('\n')
        append(pathWithQuery)
        append('\n')
        append(bodySha256Hex)
        append('\n')
        append(ts)
        append('\n')
        append(nonce)
    }
}

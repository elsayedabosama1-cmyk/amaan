package com.amaan.parent.crypto

/**
 * Android Keystore signs with SHA256withECDSA and hands back DER:
 *   SEQUENCE { INTEGER r, INTEGER s }
 * The relay verifies with WebCrypto, which wants the raw 64-byte r||s (P-256).
 * This converts one to the other without touching the key.
 */
object DerSignature {

    fun toRaw(der: ByteArray, partLength: Int = 32): ByteArray {
        var i = 0
        require(der.size > 8 && der[i++] == 0x30.toByte()) { "not a DER sequence" }

        var length = der[i++].toInt() and 0xFF
        if (length and 0x80 != 0) {
            val count = length and 0x7F
            length = 0
            repeat(count) { length = (length shl 8) or (der[i++].toInt() and 0xFF) }
        }

        require(der[i++] == 0x02.toByte()) { "missing r" }
        val rLength = der[i++].toInt() and 0xFF
        var r = der.copyOfRange(i, i + rLength)
        i += rLength

        require(der[i++] == 0x02.toByte()) { "missing s" }
        val sLength = der[i++].toInt() and 0xFF
        var s = der.copyOfRange(i, i + sLength)

        r = trim(r)
        s = trim(s)
        require(r.size <= partLength && s.size <= partLength) { "integer too large for P-256" }

        val out = ByteArray(partLength * 2)
        System.arraycopy(r, 0, out, partLength - r.size, r.size)
        System.arraycopy(s, 0, out, partLength * 2 - s.size, s.size)
        return out
    }

    /** The inverse, used only by tests. */
    fun toDer(raw: ByteArray): ByteArray {
        require(raw.size == 64) { "raw P-256 signature must be 64 bytes" }
        val r = trim(raw.copyOfRange(0, 32))
        val s = trim(raw.copyOfRange(32, 64))
        val body = ByteArray(2 + r.size + 2 + s.size)
        var i = 0
        body[i++] = 0x02
        body[i++] = r.size.toByte()
        System.arraycopy(r, 0, body, i, r.size)
        i += r.size
        body[i++] = 0x02
        body[i++] = s.size.toByte()
        System.arraycopy(s, 0, body, i, s.size)

        val out = ByteArray(2 + body.size)
        out[0] = 0x30
        out[1] = body.size.toByte()
        System.arraycopy(body, 0, out, 2, body.size)
        return out
    }

    private fun trim(bytes: ByteArray): ByteArray {
        var start = 0
        while (start < bytes.size - 1 && bytes[start] == 0.toByte()) start++
        return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
    }
}

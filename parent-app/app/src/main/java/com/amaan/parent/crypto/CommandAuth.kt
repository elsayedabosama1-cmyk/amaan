package com.amaan.parent.crypto

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64

/**
 * The parent's half of the command rule: the exact string a command is signed over.
 *
 * This file is a byte-for-byte twin of the child app's `com.amaan.app.CommandAuth`. The two are
 * separate files because the apps are separate packages and neither depends on the other; the unit
 * tests in both projects build the same string from the same fields and compare, so a change on one
 * side that is not made on the other fails a test instead of silently making every command
 * unverifiable on a child's phone.
 *
 *   amaan-cmd-1 \n audience \n client_id \n type \n device_id \n exp \n payload
 *
 * The audience is the relay's host, so a command signed for one relay cannot be replayed at another
 * one that has registered the same parent key.
 */
object CommandAuth {

    const val VERSION = "amaan-cmd-1"

    /** How long a command may stay valid after it is issued. */
    const val MAX_TTL_MS = 10 * 60 * 1000L

    fun canonical(
        audience: String,
        clientId: String,
        type: String,
        deviceId: String,
        exp: Long,
        payload: JSONObject?,
    ): String = buildString {
        append(VERSION).append('\n')
        append(audience.trim().lowercase()).append('\n')
        append(clientId).append('\n')
        append(type).append('\n')
        append(deviceId).append('\n')
        append(exp).append('\n')
        append(canonicalPayload(payload))
    }

    fun canonicalPayload(payload: JSONObject?): String {
        if (payload == null) return ""
        val keys = payload.keys().asSequence().toList().sorted()
        return keys.joinToString("&") { key -> escape(key) + "=" + value(payload.opt(key)) }
    }

    private fun value(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is String -> escape(value)
        is Boolean -> value.toString()
        is Int -> value.toString()
        is Long -> value.toString()
        is Double -> number(value)
        is Float -> number(value.toDouble())
        is JSONObject -> "{" + canonicalPayload(value) + "}"
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { value(value.opt(it)) }
        else -> escape(value.toString())
    }

    private fun number(value: Double): String =
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    private fun escape(text: String): String = text
        .replace("%", "%25")
        .replace("&", "%26")
        .replace("=", "%3D")

    /** The message a command is signed over, ready for [DeviceKeys.sign]. */
    fun signable(
        audience: String,
        clientId: String,
        type: String,
        deviceId: String,
        exp: Long,
        payload: JSONObject?,
    ): ByteArray = canonical(audience, clientId, type, deviceId, exp, payload).toByteArray(Charsets.UTF_8)

    /* --------------------------------------------------------------- verification */

    /** Kept here too, so the parent's tests can check a signature the parent itself made. */
    fun verify(jwk: String, message: String, signatureB64u: String): Boolean = runCatching {
        val raw = b64uDecode(signatureB64u)
        if (raw.size != 64) return false
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey(jwk))
        verifier.update(message.toByteArray(Charsets.UTF_8))
        verifier.verify(rawToDer(raw))
    }.getOrDefault(false)

    fun publicKey(jwk: String): ECPublicKey {
        val obj = JSONObject(jwk)
        val x = b64uDecode(obj.getString("x"))
        val y = b64uDecode(obj.getString("y"))
        val params = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
        val spec = params.getParameterSpec(ECParameterSpec::class.java)
        val point = ECPoint(java.math.BigInteger(1, x), java.math.BigInteger(1, y))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, spec)) as ECPublicKey
    }

    fun rawToDer(raw: ByteArray): ByteArray {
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

    fun derToRaw(der: ByteArray): ByteArray {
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
        val r = trim(der.copyOfRange(i, i + rLength))
        i += rLength
        require(der[i++] == 0x02.toByte()) { "missing s" }
        val sLength = der[i++].toInt() and 0xFF
        val s = trim(der.copyOfRange(i, i + sLength))
        require(r.size <= 32 && s.size <= 32) { "integer too large for P-256" }
        val out = ByteArray(64)
        System.arraycopy(r, 0, out, 32 - r.size, r.size)
        System.arraycopy(s, 0, out, 64 - s.size, s.size)
        return out
    }

    private fun trim(bytes: ByteArray): ByteArray {
        var start = 0
        while (start < bytes.size - 1 && bytes[start] == 0.toByte()) start++
        return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
    }

    /** Eleven characters two people can read to each other and compare. */
    fun fingerprint(jwk: String): String = runCatching {
        val x = b64uDecode(JSONObject(jwk).getString("x"))
        b64uEncode(MessageDigest.getInstance("SHA-256").digest(x)).take(11)
    }.getOrDefault("—")

    fun b64uEncode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun b64uDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    fun audienceOf(relayUrl: String): String = runCatching {
        java.net.URI(relayUrl.trim()).host?.lowercase().orEmpty()
    }.getOrDefault("")
}

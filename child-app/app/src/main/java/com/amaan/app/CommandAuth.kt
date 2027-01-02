package com.amaan.app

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
 * The rule that makes a command a command from the parent, and not a message from whoever holds the
 * relay.
 *
 * The relay sees every command before this phone does, so nothing the relay says about a command
 * proves who wrote it. What proves it is a signature made with the parent's own device key — the
 * same key the parent uses for its own requests — over a string that names this phone, this relay,
 * this command and the moment it stops being valid:
 *
 *   amaan-cmd-1 \n audience \n client_id \n type \n device_id \n exp \n payload
 *
 * The audience is the relay's own host. A command signed for one relay cannot be replayed at
 * another relay that happens to have registered the same key.
 *
 * Pure Kotlin with plain JCA: the same code runs on the phone and in a JVM test, and the parent app
 * carries an identical copy, so both sides build the same string byte for byte.
 */
object CommandAuth {

    /** Bump only with a matching change on both sides; a mismatch makes every command refused. */
    const val VERSION = "amaan-cmd-1"

    /** How long a command may stay valid after it is issued. */
    const val MAX_TTL_MS = 10 * 60 * 1000L

    /** How far this phone's clock may be behind the parent's before a fresh command looks stale. */
    const val CLOCK_SKEW_MS = 2 * 60 * 1000L

    /* ------------------------------------------------------------------ reasons */

    const val NO_PARENT_KEY = "no_parent_key"
    const val NO_CLIENT_ID = "no_client_id"
    const val MISSING_SIGNATURE = "missing_signature"
    const val BAD_SIGNATURE = "bad_signature"
    const val NO_EXPIRY = "no_expiry"
    const val EXPIRED = "expired"
    const val TTL_TOO_LONG = "ttl_too_long"
    const val WRONG_AUDIENCE = "wrong_audience"

    /** One line the phone's own log and the parent's alert can both show. */
    fun text(reason: String): String = when (reason) {
        NO_PARENT_KEY -> "الأمر اترفض: مفيش مفتاح والد متأكد منه على الفون (الربط ناقص)."
        NO_CLIENT_ID -> "الأمر اترفض: مفيش معرّف أمر من الوالد."
        MISSING_SIGNATURE -> "الأمر اترفض: مش موقّع من الوالد."
        BAD_SIGNATURE -> "الأمر اترفض: توقيع الأمر مش صحيح."
        NO_EXPIRY -> "الأمر اترفض: مفيش وقت انتهاء للأمر."
        EXPIRED -> "الأمر اترفض: صلاحية الأمر انتهت."
        TTL_TOO_LONG -> "الأمر اترفض: صلاحية الأمر أطول من المسموح."
        WRONG_AUDIENCE -> "الأمر اترفض: الأمر متوقّع لسيرفر تاني."
        else -> "الأمر اترفض: $reason"
    }

    /* -------------------------------------------------------------- the string */

    /**
     * The exact bytes the parent signs and this phone rebuilds.
     *
     * Field order is fixed and there are no optional fields: a missing value is an empty string, so
     * two different commands can never produce the same string.
     */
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

    /**
     * Payload keys sorted, primitives as their own text, numbers without a trailing `.0`.
     *
     * Sorting matters: the relay parses the command and re-serialises it, and JSON object order is
     * not part of the format. Numbers are the one place where the two sides could disagree, so both
     * sides format through [number] instead of `toString()`.
     */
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

    /** 500.0 and 500 must be the same string; 31.2 stays 31.2. */
    private fun number(value: Double): String =
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    private fun escape(text: String): String = text
        .replace("%", "%25")
        .replace("&", "%26")
        .replace("=", "%3D")

    /* ------------------------------------------------------------------ verdict */

    /** One incoming command, as the phone received it from the relay. */
    data class Incoming(
        val clientId: String?,
        val type: String?,
        val deviceId: String?,
        val exp: Long,
        val signature: String?,
        val payload: JSONObject?,
        val audience: String?,
    )

    data class Verdict(val ok: Boolean, val reason: String?, val clientId: String?) {
        companion object {
            fun ok(clientId: String) = Verdict(true, null, clientId)
            fun no(reason: String) = Verdict(false, reason, null)
        }
    }

    /**
     * Every check, in the order that fails cheapest first. A refusal is a refusal: there is no
     * "probably the parent" path, because the whole point is that the relay cannot be trusted to
     * vouch for a command.
     */
    fun check(
        parentJwk: String?,
        expectedAudience: String,
        expectedDeviceId: String,
        incoming: Incoming,
        now: Long,
    ): Verdict {
        if (parentJwk.isNullOrBlank()) return Verdict.no(NO_PARENT_KEY)
        val clientId = incoming.clientId?.takeIf { it.isNotBlank() } ?: return Verdict.no(NO_CLIENT_ID)
        val signature = incoming.signature?.takeIf { it.isNotBlank() } ?: return Verdict.no(MISSING_SIGNATURE)
        if (incoming.exp <= 0L) return Verdict.no(NO_EXPIRY)
        if (incoming.audience.isNullOrBlank() ||
            !incoming.audience.trim().equals(expectedAudience.trim(), ignoreCase = true)
        ) return Verdict.no(WRONG_AUDIENCE)
        if (incoming.exp + CLOCK_SKEW_MS <= now) return Verdict.no(EXPIRED)
        if (incoming.exp - now > MAX_TTL_MS + CLOCK_SKEW_MS) return Verdict.no(TTL_TOO_LONG)

        val message = canonical(
            audience = incoming.audience,
            clientId = clientId,
            type = incoming.type.orEmpty(),
            deviceId = incoming.deviceId.orEmpty(),
            exp = incoming.exp,
            payload = incoming.payload,
        )
        // The command must name this phone. Without this, a command the parent sent to one child
        // would be valid on every other child of the same parent.
        if (!incoming.deviceId.isNullOrBlank() && incoming.deviceId != expectedDeviceId) {
            return Verdict.no(WRONG_AUDIENCE)
        }
        return if (verify(parentJwk, message, signature)) Verdict.ok(clientId) else Verdict.no(BAD_SIGNATURE)
    }

    /* ------------------------------------------------------------------- crypto */

    /** True only when [signatureB64u] is a valid ECDSA P-256 SHA-256 signature by [jwk] over [message]. */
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

    /** Java verifies DER; the parent signs DER and converts to raw for the wire. */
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

    /**
     * A short, stable name for a key, so two people can compare the same eleven characters on two
     * screens. Taken from the x coordinate: it is the half both sides already have.
     */
    fun fingerprint(jwk: String): String = runCatching {
        val x = b64uDecode(JSONObject(jwk).getString("x"))
        b64uEncode(MessageDigest.getInstance("SHA-256").digest(x)).take(11)
    }.getOrDefault("—")

    fun b64uEncode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun b64uDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    /** The host a relay URL points at: the audience a command is signed for. */
    fun audienceOf(relayUrl: String): String = runCatching {
        java.net.URI(relayUrl.trim()).host?.lowercase().orEmpty()
    }.getOrDefault("")
}

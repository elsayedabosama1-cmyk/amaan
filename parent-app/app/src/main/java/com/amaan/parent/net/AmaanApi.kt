package com.amaan.parent.net

import com.amaan.parent.crypto.Base64Url
import com.amaan.parent.crypto.CommandAuth
import com.amaan.parent.crypto.DeviceKeys
import com.amaan.parent.data.Store
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Every call is signed the way the relay checks it:
 *
 *   METHOD \n path?query \n sha256_hex(body) \n ts \n nonce
 *
 * with x-amaan-device / x-amaan-ts / x-amaan-nonce / x-amaan-sig headers.
 * The path includes the query string, so a proxy cannot add parameters.
 */
class AmaanApi(private val store: Store) {

    private val random = SecureRandom()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Sockets need no read timeout; keepalive is an app-level {"type":"ping"}. */
    val socketClient: OkHttpClient = client.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    data class Res(val code: Int, val json: JSONObject?, val text: String) {
        val ok: Boolean get() = code in 200..299
        fun message(): String {
            val err = json?.optString("error").orEmpty()
            val msg = json?.optString("message").orEmpty()
            return listOf(err, msg).filter { it.isNotBlank() }.joinToString(" — ").ifBlank { "HTTP $code" }
        }
    }

    fun signedRequest(
        method: String,
        pathWithQuery: String,
        body: ByteArray?,
        contentType: String? = null,
        urlOverride: String? = null
    ): Request {
        val base = store.baseUrl
        if (base.isBlank()) throw IllegalStateException("مفيش رابط خادم محفوظ")
        val ts = System.currentTimeMillis() / 1000L
        val nonceBytes = ByteArray(12).also { random.nextBytes(it) }
        val nonce = Base64Url.encode(nonceBytes)
        val payload = body ?: ByteArray(0)
        val message = "$method\n$pathWithQuery\n${sha256Hex(payload)}\n$ts\n$nonce"
        val signature = DeviceKeys.sign(message.toByteArray(Charsets.UTF_8))

        val builder = Request.Builder()
            .url(urlOverride ?: (base + pathWithQuery))
            .header("x-amaan-device", store.deviceId)
            .header("x-amaan-ts", ts.toString())
            .header("x-amaan-nonce", nonce)
            .header("x-amaan-sig", signature)

        when (method.uppercase()) {
            "GET" -> builder.get()
            "POST" -> builder.post(payload.toRequestBody((contentType ?: JSON).toMediaType()))
            "PUT" -> builder.put(payload.toRequestBody((contentType ?: OCTET).toMediaType()))
            "DELETE" -> builder.delete(payload.toRequestBody((contentType ?: JSON).toMediaType()))
            else -> throw IllegalArgumentException("unsupported method $method")
        }
        return builder.build()
    }

    fun call(
        method: String,
        pathWithQuery: String,
        body: ByteArray? = null,
        contentType: String? = null
    ): Res {
        val response = client.newCall(signedRequest(method, pathWithQuery, body, contentType)).execute()
        response.use { r ->
            val text = r.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            return Res(r.code, json, text)
        }
    }

    fun register(name: String): Res = call(
        "POST",
        "/v1/register",
        registerBody(name, DeviceKeys.publicJwk()).toString().toByteArray(Charsets.UTF_8)
    )

    fun pairStart(): Res = call("POST", "/v1/pair/code", "{}".toByteArray())

    fun events(since: Long): Res = call("GET", "/v1/events?since=$since")

    /** Present once the relay exposes it; a 404 just means we fall back to the first event. */
    fun household(): Res = call("GET", "/v1/household")

    /**
     * A command for exactly one child. The target is a parameter, never a stored "current child":
     * a command addressed to whoever happens to be selected is how a child's phone gets an order
     * meant for her sibling.
     */
    fun command(deviceId: String, type: String, payload: JSONObject?): Res {
        if (deviceId.isBlank()) return Res(409, null, "no child device known yet")
        return sendSignedCommand(type, deviceId, payload)
    }

    /**
     * A command the child's phone can prove came from this one.
     *
     * The relay sits between the two phones and sees every command, so a command that is only
     * "posted through the relay" could have been written by whoever holds the relay. The signature
     * is what makes it the parent's: it is made with this phone's own key over a string naming the
     * relay (audience), a client id, the command, the child's device id, the moment the command
     * stops being valid, and the payload. The child rebuilds that string and checks it before it
     * does anything — see the child app's `CommandAuth`.
     *
     * The relay only has to forward `client_id`, `exp`, `aud` and `sig` unchanged; it does not have
     * to understand them.
     */
    fun sendSignedCommand(type: String, deviceId: String, payload: JSONObject?): Res {
        val clientId = UUID.randomUUID().toString()
        val exp = System.currentTimeMillis() + COMMAND_TTL_MS
        val audience = CommandAuth.audienceOf(store.baseUrl)
        val signature = DeviceKeys.sign(CommandAuth.signable(audience, clientId, type, deviceId, exp, payload))
        val body = JSONObject()
            .put("type", type)
            .put("device_id", deviceId)
            .put("client_id", clientId)
            .put("exp", exp)
            .put("aud", audience)
            .put("sig", signature)
        // Signed with `payload` exactly as sent: a null payload is signed as the empty string and
        // is left out of the body, so the two sides never disagree about what was signed.
        if (payload != null) body.put("payload", payload)
        return call("POST", "/v1/command", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** Revokes a CHILD device. The relay answers not_a_child_device for any other target. */
    fun revoke(deviceId: String): Res {
        val body = JSONObject().put("device_id", deviceId).toString().toByteArray(Charsets.UTF_8)
        return call("POST", "/v1/device/revoke", body)
    }

    /**
     * The parent retiring its own identity in place: the relay revokes the old key and puts the new
     * device in the same household in one step. 404 means the relay does not have the route yet.
     */
    fun rotateDevice(): Res = call("POST", "/v1/device/rotate", "{}".toByteArray())

    /** The compat route, which does accept a device revoking itself. Used only as the fallback. */
    fun revokeSelf(deviceId: String): Res {
        val body = JSONObject().put("device_id", deviceId).toString().toByteArray(Charsets.UTF_8)
        return call("POST", "/v1/revoke", body)
    }

    /** The paired child as the relay sees it: battery, locked screen, last seen. */
    fun children(): Res = call("GET", "/v1/children")

    /** The app list one child reported. Empty until that child has uploaded one. */
    fun apps(deviceId: String): Res =
        call("GET", "/v1/apps?device_id=" + java.net.URLEncoder.encode(deviceId, "UTF-8"))

    /** The block/unblock commands for one child, newest first. */
    fun commands(deviceId: String, state: String? = null): Res {
        var path = "/v1/commands?device_id=" + java.net.URLEncoder.encode(deviceId, "UTF-8")
        if (!state.isNullOrBlank()) path += "&state=" + java.net.URLEncoder.encode(state, "UTF-8")
        return call("GET", path)
    }

    /**
     * Sends a block or unblock command to one child. The body is exactly the contract's shape:
     * `{device_id, type, payload:{package, until}}`. The relay refuses a protected or unknown
     * package, and the app shows that refusal instead of pretending the block is on.
     */
    fun blockCommand(body: org.json.JSONObject): Res {
        // The screen builds the block body; the signature is added here so there is one path that
        // signs a command and no way to post one that skips it.
        val type = body.optString("type")
        val deviceId = body.optString("device_id")
        if (type.isBlank() || deviceId.isBlank()) return Res(400, null, "bad_command_body")
        return sendSignedCommand(type, deviceId, body.optJSONObject("payload"))
    }

    /** The protection state of every child, and the transitions the relay recorded. */
    fun protection(): Res = call("GET", "/v1/protection")

    /**
     * Asks the relay to put one child's device in the relink state. The answer carries the code the
     * parent reads out and the moment it stops working; a 409 means a request is already open and
     * carries that request's code instead of an error worth showing.
     */
    fun relinkRequest(deviceId: String): Res =
        call("POST", "/v1/relink/request", JSONObject().put("device_id", deviceId).toString().toByteArray(Charsets.UTF_8))

    /** Drops the request and its code. */
    fun relinkCancel(deviceId: String): Res =
        call("POST", "/v1/relink/cancel", JSONObject().put("device_id", deviceId).toString().toByteArray(Charsets.UTF_8))

    /** The open relinks, optionally for one device. */
    fun relinkStatus(deviceId: String? = null): Res {
        val path = if (deviceId.isNullOrBlank()) "/v1/relink"
        else "/v1/relink?device_id=" + java.net.URLEncoder.encode(deviceId, "UTF-8")
        return call("GET", path)
    }

    /** Accepts the device that claimed the code and parked on the old device's place. */
    fun relinkApprove(id: String): Res =
        call("POST", "/v1/relink/approve", JSONObject().put("id", id).toString().toByteArray(Charsets.UTF_8))

    /** Refuses it: the relay deletes everything that device uploaded. */
    fun relinkReject(id: String): Res =
        call("POST", "/v1/relink/reject", JSONObject().put("id", id).toString().toByteArray(Charsets.UTF_8))

    /** Row counts and photo-quota use for this household. */
    fun storage(): Res = call("GET", "/v1/storage")

    /** Removes one device's data; the household and the other devices stay. */
    fun deleteDevice(deviceId: String): Res {
        val body = JSONObject().put("device_id", deviceId).toString().toByteArray(Charsets.UTF_8)
        return call("DELETE", "/v1/device", body)
    }

    /** Deletes the whole household from the relay, audit rows included. */
    fun deleteAccount(): Res = call("DELETE", "/v1/account", "{}".toByteArray())

    /** The bytes and the status that came with them, so a 401/403 is never read as "no photo". */
    data class Photo(val bytes: ByteArray?, val code: Int)

    /**
     * The photo itself. The old relay pushed bytes over a socket; this one stores them and serves
     * them here, one fetch per photo. A null byte array with a 2xx means the relay had nothing to
     * give; a 401/403 means the device is gone and the caller has to end the session.
     */
    fun photoBytes(id: String): Photo {
        if (store.baseUrl.isBlank() || id.isBlank()) return Photo(null, 0)
        val path = "/v1/photo?id=" + java.net.URLEncoder.encode(id, "UTF-8")
        val request = signedRequest("GET", path, null)
        return client.newCall(request).execute().use { r ->
            Photo(if (r.isSuccessful) r.body?.bytes() else null, r.code)
        }
    }

    /**
     * A device's profile picture. Passing the hash the phone already has lets the relay answer 304
     * instead of sending the same bytes again, so a refresh costs nothing when nothing changed.
     * A 2xx with no bytes means the relay has no picture for that device yet.
     */
    fun avatarBytes(deviceId: String, knownHash: String? = null): Photo {
        if (store.baseUrl.isBlank() || deviceId.isBlank()) return Photo(null, 0)
        var path = "/v1/avatar?device=" + java.net.URLEncoder.encode(deviceId, "UTF-8")
        if (!knownHash.isNullOrBlank()) path += "&hash=" + java.net.URLEncoder.encode(knownHash, "UTF-8")
        val request = signedRequest("GET", path, null)
        return client.newCall(request).execute().use { r ->
            Photo(if (r.isSuccessful) r.body?.bytes() else null, r.code)
        }
    }

    /**
     * Sends a picture. A blank target means the parent's own; a child's id means that child's,
     * which only a parent in the same household may set. The relay checks that, not the app.
     */
    fun putAvatar(bytes: ByteArray, target: String? = null): Res {
        if (store.baseUrl.isBlank()) return Res(0, null, "مفيش رابط خادم محفوظ")
        val request = signedRequest("PUT", "/v1/avatar", bytes, "image/jpeg")
        val withTarget = request.newBuilder()
            .apply { if (!target.isNullOrBlank()) header("x-amaan-target", target) }
            .build()
        return client.newCall(withTarget).execute().use { r ->
            val text = r.body?.string().orEmpty()
            Res(r.code, runCatching { JSONObject(text) }.getOrNull(), text)
        }
    }

    /** /health is the one route without a signature. The relay has no /v1/health. */
    fun health(): Res {
        val base = store.baseUrl
        if (base.isBlank()) return Res(0, null, "مفيش رابط خادم")
        val request = Request.Builder().url(base + "/health").get().build()
        return client.newCall(request).execute().use { r ->
            val text = r.body?.string().orEmpty()
            Res(r.code, runCatching { JSONObject(text) }.getOrNull(), text)
        }
    }

    fun wsUrl(path: String): String {
        val base = store.baseUrl
        val ws = when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://")
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://")
            else -> "wss://$base"
        }
        return ws.trimEnd('/') + path
    }

    companion object {
        private const val JSON = "application/json; charset=utf-8"
        private const val OCTET = "application/octet-stream"

        /**
         * How long a command stays valid. Short on purpose: a command that is delayed by a relay
         * queue or replayed by someone else has to be useless by the time it arrives.
         */
        const val COMMAND_TTL_MS = 5 * 60 * 1000L

        /**
         * The exact body POST /v1/register sends. `pubkey` is a JSON object (the JWK itself), not
         * the JWK's text: the relay reads x and y off the object, and a string is answered with
         * bad_pubkey. Split out so a unit test can hold the shape without an Android keystore.
         */
        fun registerBody(name: String, pubkeyJwk: String): JSONObject = JSONObject()
            .put("role", "parent")
            .put("name", name)
            .put("pubkey", JSONObject(pubkeyJwk))
    }
}

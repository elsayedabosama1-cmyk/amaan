package com.amaan.app

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The only place that talks to the relay. Every request is signed with the device key, and the
 * signed string is METHOD \n path?query \n sha256(body) \n ts \n nonce - the same string the
 * Worker rebuilds on its side.
 */
class RelayClient(private val ctx: Context, private val settings: Settings) {

    private val json = "application/json; charset=utf-8".toMediaType()
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .build()

    fun http(): OkHttpClient = client

    private fun base(): String = settings.relayUrl.trimEnd('/')

    /** Registers this device the first time it talks to the relay. Safe to call repeatedly. */
    fun registerIfNeeded(): Boolean {
        if (settings.deviceId.isNotBlank() && settings.registered) return true
        if (settings.relayUrl.isBlank()) return false
        if (settings.deviceId.isBlank()) settings.deviceId = UUID.randomUUID().toString()

        val body = registerBody("child", settings.childName, DeviceKey.publicJwk(ctx)).toString()
        val response = execute("POST", "/v1/register", body.toRequestBody(json))
        val ok = response != null && (response.code == 201 || response.code == 409)
        if (ok) settings.registered = true
        return ok
    }

    /** What a pairing claim produced: either a sentence to show, or a step to confirm. */
    data class ClaimResult(val error: String? = null, val step: PairStep? = null)

    /**
     * Claims an 8 character pairing code shown in the parent app.
     *
     * Nothing is written down here. The answer is a *proposal*: the parent's name and the fingerprint
     * of the parent's key, which the person holding this phone reads and confirms on the screen.
     * Pairing happens in MainActivity after that confirmation, and the parent's key is what every
     * later command is checked against. A relay that answers without a parent key cannot produce a
     * pairing at all - see [Pairing.plan].
     */
    fun claimPairing(code: String): ClaimResult {
        if (!registerIfNeeded()) return ClaimResult(error = "التطبيق مش قادر يوصل للسيرفر")
        val cleaned = code.uppercase().filter { it.isLetterOrDigit() }
        if (cleaned.length != 8) return ClaimResult(error = "الكود لازم يكون ٨ حروف أو أرقام")
        val body = JSONObject().put("code", cleaned).toString()
        val response = execute("POST", "/v1/pair/claim", body.toRequestBody(json))
            ?: return ClaimResult(error = "مفيش رد من السيرفر")
        val text = response.body?.string().orEmpty()
        if (response.code != 200) return ClaimResult(error = errorMessage(text, response.code))
        val answer = runCatching { JSONObject(text) }.getOrNull()
            ?: return ClaimResult(error = "رد غير مفهوم من السيرفر")
        val step = Pairing.plan(
            householdId = answer.optString("household_id"),
            parentName = parentName(answer),
            parentJwk = parentKey(answer),
        )
        return ClaimResult(step = step)
    }

    /** The parent's own name for itself, whichever of the documented shapes the relay answers with. */
    private fun parentName(answer: JSONObject): String? {
        answer.optString("parent_name").takeIf { it.isNotBlank() }?.let { return it }
        return answer.optJSONObject("parent")?.optString("name")?.takeIf { it.isNotBlank() }
    }

    /**
     * The parent's public key. Accepted as a JWK object (the shape this app registers with) or as its
     * text, under `parent_pubkey` or inside `parent`: the relay source is not in this repository, so
     * every shape the answer could take is read, and anything else is refused rather than guessed.
     */
    private fun parentKey(answer: JSONObject): String? {
        answer.optJSONObject("parent_pubkey")?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        answer.optString("parent_pubkey").takeIf { it.isNotBlank() }?.let { return it }
        val parent = answer.optJSONObject("parent") ?: return null
        parent.optJSONObject("pubkey")?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        parent.optString("pubkey").takeIf { it.isNotBlank() }?.let { return it }
        return parent.optString("jwk").takeIf { it.isNotBlank() }
    }

    /** This phone's own key fingerprint, sent with every status so the parent can compare it. */
    fun fingerprint(): String = runCatching { CommandAuth.fingerprint(DeviceKey.publicJwk(ctx)) }.getOrDefault("")

    fun nextCommand(): JSONObject? {
        val response = execute("GET", "/v1/command/next", null) ?: run {
            settings.lastError = "مفيش رد من السيرفر على طلب الأوامر"
            return null
        }
        if (response.code != 200 && response.code != 204) {
            settings.lastError = "طلب الأوامر: HTTP ${response.code}: " + response.peekBody(400).string()
            response.close()
            return null
        }
        if (response.code == 204) { response.close(); return null }
        val text = response.body?.string().orEmpty()
        if (text.isBlank()) return null
        return runCatching { JSONObject(text).optJSONObject("command") }.getOrNull()
    }

    fun ack(id: String, executed: Boolean, state: String? = null, reason: String? = null) {
        val body = JSONObject().put("id", id).put("status", if (executed) "executed" else "failed")
        // A block/unblock command carries the state the phone reached, so the parent only ever sees
        // "active" after this phone said so. Other commands leave both out, exactly as before.
        if (state != null) body.put("state", state)
        if (!reason.isNullOrBlank()) body.put("reason", reason.take(120))
        execute("POST", "/v1/command/ack", body.toString().toRequestBody(json))?.close()
    }

    /** Where one of this phone's block commands stands right now. */
    fun reportState(id: String, state: String, reason: String? = null): Boolean {
        val body = JSONObject().put("id", id).put("state", state)
        if (!reason.isNullOrBlank()) body.put("reason", reason.take(120))
        val response = execute("POST", "/v1/command/state", body.toString().toRequestBody(json)) ?: return false
        val ok = response.code == 200
        if (!ok) settings.lastError = "تقرير حالة الحجب: HTTP ${response.code}: " + response.peekBody(400).string()
        response.close()
        return ok
    }

    /** Replaces this phone's app list on the relay, so the parent picks from what is installed. */
    fun postApps(apps: List<Pair<String, String>>): Boolean {
        val array = JSONArray()
        apps.forEach { (pkg, label) -> array.put(JSONObject().put("package", pkg).put("label", label)) }
        val body = JSONObject().put("apps", array).toString()
        val response = execute("POST", "/v1/apps", body.toRequestBody(json)) ?: return false
        val ok = response.code == 200
        if (!ok) settings.lastError = "رفع قائمة التطبيقات: HTTP ${response.code}: " + response.peekBody(400).string()
        response.close()
        return ok
    }

    fun postEvent(event: JSONObject): Boolean {
        val response = execute("POST", "/v1/event", event.toString().toRequestBody(json))
        if (response == null) {
            settings.lastError = "مفيش رد من السيرفر — اتأكد من الإنترنت"
            return false
        }
        val ok = response.code == 201
        settings.lastError = if (ok) "" else "HTTP ${response.code}: " + response.peekBody(400).string()
        if (ok) settings.lastSendAt = System.currentTimeMillis()
        response.close()
        return ok
    }

    /**
     * Uploads one JPEG and returns the status the relay answered with, or -1 when there was no
     * reply at all. Both 200 and 201 mean the relay took the photo: the exact code is the relay's
     * choice, and treating 200 as a failure only caused a pointless second upload.
     */
    fun postPhoto(bytes: ByteArray, kind: String): Int {
        val response = execute("PUT", "/v1/photo", bytes.toRequestBody("image/jpeg".toMediaType()), mapOf("x-amaan-kind" to kind))
        if (response == null) {
            settings.lastError = "مفيش رد من السيرفر أثناء رفع الصورة"
            return -1
        }
        val code = response.code
        val ok = code == 200 || code == 201
        settings.lastError = when {
            ok -> ""
            // The household's photo quota is full. Nothing about this capture can change that: the
            // space frees up when the parent opens the stored photos, so retrying is pointless.
            code == 413 -> "مساحة الصور خلصت. ولي الأمر لازم يفتح الصور المستلمة عشان المساحة تتحرر، وبعدها تتبعت صورة جديدة."
            else -> "رفع الصورة: HTTP $code: " + response.peekBody(400).string()
        }
        if (ok) settings.lastSendAt = System.currentTimeMillis()
        response.close()
        return code
    }

    fun household(): JSONObject? {
        val response = execute("GET", "/v1/household", null) ?: return null
        val text = response.body?.string().orEmpty()
        return if (response.code == 200) runCatching { JSONObject(text) }.getOrNull() else null
    }

    /** A signed upgrade request for the command socket. */
    fun socketRequest(path: String): Request? {
        if (settings.relayUrl.isBlank() || settings.deviceId.isBlank()) return null
        val url = settings.relayUrl.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + path
        val builder = Request.Builder().url(url)
        signedHeaders("GET", path, ByteArray(0)).forEach { (name, value) -> builder.header(name, value) }
        return builder.build()
    }

    private fun execute(method: String, path: String, body: RequestBody?, extra: Map<String, String> = emptyMap()): okhttp3.Response? {
        if (settings.relayUrl.isBlank()) return null
        val bodyBytes = body?.let { buffer(it) } ?: ByteArray(0)
        val builder = Request.Builder().url(base() + path)
        signedHeaders(method, path, bodyBytes).forEach { (name, value) -> builder.header(name, value) }
        extra.forEach { (name, value) -> builder.header(name, value) }
        return when (method) {
            "GET" -> builder.get().build()
            "PUT" -> builder.put(bodyBytes.toRequestBody(body?.contentType())).build()
            else -> builder.post(bodyBytes.toRequestBody(body?.contentType())).build()
        }.let { request ->
            try {
                client.newCall(request).execute()
            } catch (e: Exception) {
                settings.lastError = "فشل الاتصال بالسيرفر: ${e.message ?: e::class.java.simpleName}"
                null
            }
        }
    }

    private fun buffer(body: RequestBody): ByteArray {
        val sink = okio.Buffer()
        body.writeTo(sink)
        return sink.readByteArray()
    }

    private fun signedHeaders(method: String, path: String, body: ByteArray): Map<String, String> {
        val ts = System.currentTimeMillis() / 1000
        val nonceBytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val nonce = android.util.Base64.encodeToString(nonceBytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        val message = "$method\n${canonicalPath(path)}\n${sha256Hex(body)}\n$ts\n$nonce"
        return mapOf(
            "x-amaan-device" to settings.deviceId,
            "x-amaan-ts" to ts.toString(),
            "x-amaan-nonce" to nonce,
            "x-amaan-sig" to DeviceKey.sign(ctx, message),
        )
    }

    /**
     * The signed form of a path plus its query, exactly as the Worker rebuilds it: keys and values
     * decoded, pairs sorted by key then value, each side re-encoded RFC 3986, joined with `&`.
     * A path with no query is signed as itself, with no `?` appended.
     */
    private fun canonicalPath(pathWithQuery: String): String {
        val parts = pathWithQuery.split("?", limit = 2)
        val path = parts[0]
        if (parts.size < 2 || parts[1].isEmpty()) return path
        val pairs = parts[1].split("&").filter { it.isNotEmpty() }.map { pair ->
            val kv = pair.split("=", limit = 2)
            decode(kv[0]) to decode(if (kv.size > 1) kv[1] else "")
        }.sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
        return path + "?" + pairs.joinToString("&") { (k, v) -> rfc3986(k) + "=" + rfc3986(v) }
    }

    private fun decode(s: String): String =
        runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** encodeURIComponent plus the five characters JavaScript leaves alone and RFC 3986 does not. */
    private fun rfc3986(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8")
            .replace("+", "%20")
            .replace("!", "%21")
            .replace("'", "%27")
            .replace("(", "%28")
            .replace(")", "%29")
            .replace("*", "%2A")

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        /**
         * The exact body POST /v1/register sends. `pubkey` is a JSON object (the JWK itself), not
         * the JWK's text: the relay reads x and y off the object, and a string is answered with
         * bad_pubkey. Split out so a unit test can hold the shape without an Android keystore.
         */
        fun registerBody(role: String, name: String, pubkeyJwk: String): JSONObject = JSONObject()
            .put("role", role)
            .put("name", name)
            .put("pubkey", JSONObject(pubkeyJwk))
    }

    private fun errorMessage(text: String, code: Int): String {
        val error = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
        return when {
            error == "bad_code" -> "الكود غلط أو مش موجود"
            error == "code_used" -> "الكود ده اتستخدم قبل كده، اطلب كود جديد"
            error == "code_expired" -> "الكود انتهت صلاحيته، اطلب كود جديد"
            error == "household_full" -> "البيت ده فيه جهاز بنت متسجل بالفعل"
            else -> "السيرفر رفض الطلب ($code)"
        }
    }
}

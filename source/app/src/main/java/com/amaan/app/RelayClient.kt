package com.amaan.app

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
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

        val body = JSONObject()
            .put("role", "child")
            .put("name", settings.childName)
            .put("pubkey", DeviceKey.publicJwk(ctx))
            .toString()
        val response = execute("POST", "/v1/register", body.toRequestBody(json))
        val ok = response != null && (response.code == 201 || response.code == 409)
        if (ok) settings.registered = true
        return ok
    }

    /** Claims an 8 character pairing code shown in the parent app. */
    fun claimPairing(code: String): String? {
        if (!registerIfNeeded()) return "التطبيق مش قادر يوصل للسيرفر"
        val cleaned = code.uppercase().filter { it.isLetterOrDigit() }
        if (cleaned.length != 8) return "الكود لازم يكون ٨ حروف أو أرقام"
        val body = JSONObject().put("code", cleaned).toString()
        val response = execute("POST", "/v1/pair/claim", body.toRequestBody(json)) ?: return "مفيش رد من السيرفر"
        val text = response.body?.string().orEmpty()
        if (response.code != 200) return errorMessage(text, response.code)
        val household = JSONObject(text).optString("household_id", "")
        if (household.isBlank()) return "رد غير مفهوم من السيرفر"
        settings.householdId = household
        settings.paired = true
        return null
    }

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

    fun ack(id: String, executed: Boolean) {
        val body = JSONObject().put("id", id).put("status", if (executed) "executed" else "failed").toString()
        execute("POST", "/v1/command/ack", body.toRequestBody(json))?.close()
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
        settings.lastError = if (ok) "" else "رفع الصورة: HTTP $code: " + response.peekBody(400).string()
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
        val message = "$method\n$path\n${sha256Hex(body)}\n$ts\n$nonce"
        return mapOf(
            "x-amaan-device" to settings.deviceId,
            "x-amaan-ts" to ts.toString(),
            "x-amaan-nonce" to nonce,
            "x-amaan-sig" to DeviceKey.sign(ctx, message),
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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

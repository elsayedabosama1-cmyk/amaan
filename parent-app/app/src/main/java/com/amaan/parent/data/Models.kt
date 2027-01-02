package com.amaan.parent.data

import org.json.JSONObject

/** The relay stores event timestamps in milliseconds; the local cursor is kept in seconds. */
fun relaySinceMillis(cursor: Long): Long = when {
    cursor <= 0L -> 0L
    cursor < 1_000_000_000_000L -> cursor * 1000L
    else -> cursor
}

/** One event exactly as the relay returns it from GET /v1/events. */
data class AmEvent(
    val id: String,
    val deviceId: String,
    val type: String,
    val createdAt: Long,
    val payload: JSONObject?,
    val photoPath: String? = null,
    /** Device clock from the agreed payload ("ts", milliseconds). 0 when absent. */
    val deviceTs: Long = 0L
)

data class GeoPoint(val lat: Double, val lon: Double)

/**
 * The relay answers GET /v1/events with the event's fields flattened onto the event object
 * (battery, lat, lon, kind, message, bytes...), not inside a "payload" object. Older builds
 * nested them, so both shapes are read here.
 */
private val PAYLOAD_KEYS = listOf(
    "battery", "locked", "lat", "lon", "accuracy", "kind", "message",
    "ts", "bytes", "sha256", "live", "online"
)

private fun payloadOf(o: JSONObject): JSONObject? {
    o.optJSONObject("payload")?.let { return it }
    val out = JSONObject()
    var found = false
    for (key in PAYLOAD_KEYS) {
        if (o.has(key) && !o.isNull(key)) {
            out.put(key, o.get(key))
            found = true
        }
    }
    return if (found) out else null
}

/**
 * The relay used to send `created_at` in seconds. It now sends `ts` in milliseconds. Both are read
 * here, and the millisecond form is scaled down, so an event never shows up dated 1970.
 */
private fun createdAtSeconds(o: JSONObject): Long {
    val created = o.optLong("created_at", 0L)
    if (created > 0L) return created
    val ts = o.optLong("ts", 0L)
    return if (ts > 1_000_000_000_000L) ts / 1000L else ts
}

fun parseEvent(o: JSONObject): AmEvent? {
    val id = o.optString("id").ifBlank { return null }
    val payload = payloadOf(o)
    return AmEvent(
        id = id,
        deviceId = o.optString("device_id"),
        type = o.optString("type", "unknown"),
        createdAt = createdAtSeconds(o),
        payload = payload,
        deviceTs = payload?.optLong("ts", 0L) ?: 0L
    )
}

fun JSONObject?.num(vararg keys: String): Double? {
    if (this == null) return null
    for (k in keys) {
        if (!has(k) || isNull(k)) continue
        val d = optDouble(k, Double.NaN)
        if (!d.isNaN()) return d
        val s = optString(k, "")
        s.toDoubleOrNull()?.let { return it }
    }
    return null
}

fun JSONObject?.int(vararg keys: String): Int? = num(*keys)?.toInt()

fun JSONObject?.bool(vararg keys: String): Boolean? {
    if (this == null) return null
    for (k in keys) {
        if (!has(k) || isNull(k)) continue
        return optBoolean(k)
    }
    return null
}

fun JSONObject?.text(vararg keys: String): String? {
    if (this == null) return null
    for (k in keys) {
        val v = optString(k, "")
        if (v.isNotBlank()) return v
    }
    return null
}

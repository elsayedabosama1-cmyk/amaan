package com.amaan.parent.data

import org.json.JSONObject

/**
 * The parts of the repository that are pure decisions rather than Android work: which body a
 * command or a delete sends, how the relay's `/v1/children` and `/v1/storage` answers are read,
 * and how a fresh batch of events merges into the list the screen shows.
 *
 * They live here so they can be unit-tested on a JVM with no emulator and no Context, which is
 * where the mistakes that actually reached the phone were made (a command with no target, a
 * children list read with the wrong key, a merged list that dropped an event or never capped).
 */
object RepoLogic {

    /** One device as `/v1/children` describes it. */
    data class Child(
        val id: String,
        val name: String?,
        val role: String?,
        val battery: Int?,
        val locked: Boolean?,
        val lastSeenAt: Long?,
        val online: Boolean?,
        /**
         * The hash of this device's profile picture, or null when it has none. The app compares it
         * with the picture it already cached: equal means nothing to download.
         */
        val avatarHash: String? = null
    )

    /** What `/v1/storage` says this household is using. */
    data class Storage(
        val events: Int?,
        val photos: Int?,
        val bytes: Long?,
        val quotaBytes: Long?
    )

    /**
     * The body `POST /v1/command` sends. Null when no child is known: the relay no longer assumes
     * one child per household, so a command without a target must never be sent at all rather than
     * answered with a guess.
     */
    fun commandBody(childId: String?, type: String, payload: JSONObject?): JSONObject? {
        if (childId.isNullOrBlank()) return null
        if (type.isBlank()) return null
        val body = JSONObject().put("type", type).put("device_id", childId)
        if (payload != null) body.put("payload", payload)
        return body
    }

    /** The body `DELETE /v1/device` sends: one device, not the household. */
    fun deviceBody(deviceId: String): JSONObject = JSONObject().put("device_id", deviceId)

    /**
     * Reads `/v1/children`. The relay has answered with `{"devices":[…]}`, `{"children":[…]}` and
     * a single `{"child":{…}}` over its life, so all three are accepted. A device with no id is
     * skipped instead of becoming a row that does nothing.
     */
    fun parseChildren(json: JSONObject?): List<Child> {
        if (json == null) return emptyList()
        val out = ArrayList<Child>()
        json.optJSONObject("child")?.let { out.add(childOf(it)) }
        for (key in listOf("devices", "children")) {
            val array = json.optJSONArray(key) ?: continue
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { out.add(childOf(it)) }
            }
        }
        return out.filter { it.id.isNotBlank() }.distinctBy { it.id }
    }

    private fun childOf(o: JSONObject): Child = Child(
        id = o.optString("id").ifBlank { o.optString("device_id") },
        name = o.optString("name").takeIf { it.isNotBlank() },
        role = o.optString("role").takeIf { it.isNotBlank() },
        battery = o.int("battery"),
        locked = o.bool("locked"),
        lastSeenAt = lastSeenOf(o),
        online = o.bool("online"),
        avatarHash = o.optString("avatar_hash").takeIf { it.isNotBlank() && it != "null" }
    )

    /**
     * `/v1/children` has answered with `last_seen` in seconds, `last_seen_at` in milliseconds and
     * a bare `ts`. Anything that looks like milliseconds is scaled down, so a timestamp is never
     * read as a date in 1970 or in year 57000.
     */
    private fun lastSeenOf(o: JSONObject): Long? {
        val raw = o.optLong("last_seen_at", 0L).takeIf { it > 0L }
            ?: o.optLong("last_seen", 0L).takeIf { it > 0L }
            ?: o.optLong("ts", 0L).takeIf { it > 0L }
            ?: return null
        return if (raw > 1_000_000_000_000L) raw / 1000L else raw
    }

    /** Reads `/v1/storage`. Missing numbers stay null so the screen can show "—" instead of 0. */
    fun parseStorage(json: JSONObject?): Storage? {
        if (json == null) return null
        val body = json.optJSONObject("storage") ?: json
        return Storage(
            events = body.int("events", "event_count"),
            photos = body.int("photos", "photo_count"),
            bytes = body.long("bytes", "used_bytes"),
            quotaBytes = body.long("quota_bytes", "quota")
        )
    }

    /**
     * Merges a fresh batch into the list the screen keeps: one row per id, newest first, capped.
     * A fresh copy of an event already known replaces the old one, so a photo that arrived later
     * for an event already in the list gets its path.
     */
    fun mergeEvents(existing: List<AmEvent>, fresh: List<AmEvent>, cap: Int = 200): List<AmEvent> {
        if (fresh.isEmpty()) return existing.take(cap)
        val byId = LinkedHashMap<String, AmEvent>(existing.size + fresh.size)
        existing.forEach { byId[it.id] = it }
        fresh.forEach { event ->
            val old = byId[event.id]
            byId[event.id] = when {
                old == null -> event
                // Keep the stored photo path when the newer copy has none.
                event.photoPath == null && old.photoPath != null -> event.copy(photoPath = old.photoPath)
                else -> event
            }
        }
        return byId.values.sortedByDescending { it.createdAt }.take(cap)
    }

    private fun JSONObject?.int(vararg keys: String): Int? = long(*keys)?.toInt()

    private fun JSONObject?.long(vararg keys: String): Long? {
        if (this == null) return null
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val value = optLong(key, Long.MIN_VALUE)
            if (value != Long.MIN_VALUE) return value
            optString(key, "").toLongOrNull()?.let { return it }
        }
        return null
    }

    private fun JSONObject?.bool(vararg keys: String): Boolean? {
        if (this == null) return null
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            return optBoolean(key)
        }
        return null
    }
}

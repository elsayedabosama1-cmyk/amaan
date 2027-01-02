package com.amaan.parent.data

import org.json.JSONObject

/**
 * The safe zone of every child, stored on this phone as one small JSON object.
 *
 * One key per child device id, so a zone drawn for one child can never be read back as another
 * child's. A malformed or half-written value decodes to an empty map rather than to a guess: the
 * worst outcome here is a zone the parent has to draw again, never a circle around the wrong child.
 */
object ChildZones {

    fun encode(zones: Map<String, ChildZone>): String {
        val json = JSONObject()
        for ((deviceId, zone) in zones) {
            if (deviceId.isBlank()) continue
            json.put(
                deviceId,
                JSONObject()
                    .put("lat", zone.lat)
                    .put("lon", zone.lon)
                    .put("radius_m", zone.radiusM)
            )
        }
        return json.toString()
    }

    fun decode(raw: String?): Map<String, ChildZone> {
        if (raw.isNullOrBlank()) return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, ChildZone>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val o = json.optJSONObject(id) ?: continue
            if (!o.has("lat") || !o.has("lon")) continue
            val lat = o.optDouble("lat", Double.NaN)
            val lon = o.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val radius = o.optInt("radius_m", 300).coerceAtLeast(50)
            out[id] = ChildZone(lat, lon, radius)
        }
        return out
    }
}

package com.amaan.parent.data

import android.content.Context
import java.util.UUID

/** Local, non-secret state. The private key is in Android Keystore, never here. */
class Store(context: Context) {

    private val p = context.getSharedPreferences("amaan_parent", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = p.getString(KEY_BASE_URL, "") ?: ""
        set(value) {
            val clean = value.trim().trimEnd('/')
            val old = baseUrl
            p.edit().putString(KEY_BASE_URL, clean).apply()
            if (old != clean && clean.isNotEmpty() && old.isNotEmpty()) {
                // A different relay does not know this device id yet.
                clearPairing()
                p.edit().putBoolean(KEY_REGISTERED, false).apply()
            }
        }

    var deviceId: String
        get() {
            val cur = p.getString(KEY_DEVICE_ID, null)
            if (cur != null) return cur
            val id = UUID.randomUUID().toString()
            p.edit().putString(KEY_DEVICE_ID, id).apply()
            return id
        }
        set(value) = p.edit().putString(KEY_DEVICE_ID, value).apply()

    var deviceName: String
        get() = p.getString(KEY_DEVICE_NAME, "أب") ?: "أب"
        set(value) = p.edit().putString(KEY_DEVICE_NAME, value).apply()

    var registered: Boolean
        get() = p.getBoolean(KEY_REGISTERED, false)
        set(value) = p.edit().putBoolean(KEY_REGISTERED, value).apply()

    var childDeviceId: String?
        get() = p.getString(KEY_CHILD_ID, null)
        set(value) = p.edit().putString(KEY_CHILD_ID, value).apply()

    var childName: String?
        get() = p.getString(KEY_CHILD_NAME, null)
        set(value) = p.edit().putString(KEY_CHILD_NAME, value).apply()

    var lastEventTs: Long
        get() = p.getLong(KEY_LAST_TS, 0L)
        set(value) = p.edit().putLong(KEY_LAST_TS, value).apply()

    var zoneLat: Double
        get() = p.getFloat(KEY_ZONE_LAT, Float.NaN).toDouble()
        set(value) = p.edit().putFloat(KEY_ZONE_LAT, value.toFloat()).apply()

    var zoneLon: Double
        get() = p.getFloat(KEY_ZONE_LON, Float.NaN).toDouble()
        set(value) = p.edit().putFloat(KEY_ZONE_LON, value.toFloat()).apply()

    var zoneRadiusM: Int
        get() = p.getInt(KEY_ZONE_RADIUS, 300)
        set(value) = p.edit().putInt(KEY_ZONE_RADIUS, value).apply()

    /** Timestamp cursor for protection transition notifications; persisted to avoid duplicates. */
    var lastProtectionAlertAt: Long
        get() = p.getLong(KEY_PROTECTION_ALERT_TS, 0L)
        set(value) = p.edit().putLong(KEY_PROTECTION_ALERT_TS, value).apply()

    var protectionAlertsInitialized: Boolean
        get() = p.getBoolean(KEY_PROTECTION_ALERTS_INITIALIZED, false)
        set(value) = p.edit().putBoolean(KEY_PROTECTION_ALERTS_INITIALIZED, value).apply()

    var serviceEnabled: Boolean
        get() = p.getBoolean(KEY_SERVICE, true)
        set(value) = p.edit().putBoolean(KEY_SERVICE, value).apply()

    var styleUrl: String
        get() = p.getString(KEY_STYLE, DEFAULT_STYLE) ?: DEFAULT_STYLE
        set(value) = p.edit().putString(KEY_STYLE, value.trim()).apply()

    var eventsCache: String?
        get() = p.getString(KEY_EVENTS, null)
        set(value) = p.edit().putString(KEY_EVENTS, value).apply()

    fun clearPairing() {
        p.edit()
            .putString(KEY_CHILD_ID, null)
            .putString(KEY_CHILD_NAME, null)
            .putLong(KEY_LAST_TS, 0L)
            .putString(KEY_EVENTS, null)
            .apply()
    }

    fun wipeRegistration() {
        p.edit()
            .putBoolean(KEY_REGISTERED, false)
            .putString(KEY_CHILD_ID, null)
            .putLong(KEY_LAST_TS, 0L)
            .putString(KEY_EVENTS, null)
            .putString(KEY_DEVICE_ID, UUID.randomUUID().toString())
            .apply()
    }

    companion object {
        const val DEFAULT_STYLE = "https://tiles.openfreemap.org/styles/liberty"

        private const val KEY_BASE_URL = "base_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_REGISTERED = "registered"
        private const val KEY_CHILD_ID = "child_device_id"
        private const val KEY_CHILD_NAME = "child_name"
        private const val KEY_LAST_TS = "last_event_ts"
        private const val KEY_ZONE_LAT = "zone_lat"
        private const val KEY_ZONE_LON = "zone_lon"
        private const val KEY_ZONE_RADIUS = "zone_radius"
        private const val KEY_SERVICE = "service_enabled"
        private const val KEY_PROTECTION_ALERT_TS = "protection_alert_ts"
        private const val KEY_PROTECTION_ALERTS_INITIALIZED = "protection_alerts_initialized"
        private const val KEY_STYLE = "style_url"
        private const val KEY_EVENTS = "events_cache"
    }
}

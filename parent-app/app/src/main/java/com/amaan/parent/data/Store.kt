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

    /**
     * The time of the last protection change the parent was already notified about. Stored so a
     * restart does not re-announce an outage that was announced before it.
     */
    var protectionNotifiedAt: Long
        get() = p.getLong(KEY_PROTECTION_NOTIFIED, 0L)
        set(value) = p.edit().putLong(KEY_PROTECTION_NOTIFIED, value).apply()

    /**
     * The state every block command was in the last time the app looked, as a JSON object of
     * id → state. Stored so a change that was already announced is not announced again after a
     * restart, and so a derived "expired" is still noticed on the next poll.
     */
    var commandStates: String?
        get() = p.getString(KEY_COMMAND_STATES, null)
        set(value) = p.edit().putString(KEY_COMMAND_STATES, value).apply()

    /**
     * The relink request whose claim was already announced. A device asking to take another's place
     * must reach the parent once, not on every poll.
     */
    var relinkNotifiedId: String?
        get() = p.getString(KEY_RELINK_NOTIFIED, null)
        set(value) = p.edit().putString(KEY_RELINK_NOTIFIED, value).apply()

    /**
     * Every device name the app has ever seen, as a JSON object of id → name. A device that is
     * replaced or removed leaves the household list, but its events stay in the log — without this
     * its old rows would show a shortened id instead of the child's name.
     */
    var knownNames: String?
        get() = p.getString(KEY_KNOWN_NAMES, null)
        set(value) = p.edit().putString(KEY_KNOWN_NAMES, value).apply()

    var lastEventTs: Long
        get() = p.getLong(KEY_LAST_TS, 0L)
        set(value) = p.edit().putLong(KEY_LAST_TS, value).apply()

    /**
     * The event the feed stopped at, next to [lastEventTs]. Two events can share one millisecond, and
     * a cursor that only knows the time either skips the second one or asks for it again for ever.
     */
    var lastEventId: String
        get() = p.getString(KEY_LAST_EVENT_ID, "") ?: ""
        set(value) = p.edit().putString(KEY_LAST_EVENT_ID, value).apply()

    var zoneLat: Double
        get() = p.getFloat(KEY_ZONE_LAT, Float.NaN).toDouble()
        set(value) = p.edit().putFloat(KEY_ZONE_LAT, value.toFloat()).apply()

    var zoneLon: Double
        get() = p.getFloat(KEY_ZONE_LON, Float.NaN).toDouble()
        set(value) = p.edit().putFloat(KEY_ZONE_LON, value.toFloat()).apply()

    var zoneRadiusM: Int
        get() = p.getInt(KEY_ZONE_RADIUS, 300)
        set(value) = p.edit().putInt(KEY_ZONE_RADIUS, value).apply()

    /**
     * Whether the app asks for the phone's own lock before it shows anything. On by default: the
     * parent app shows a child's location, her camera and her alerts, so an unlocked phone on a
     * table is the whole session.
     */
    var lockEnabled: Boolean
        get() = p.getBoolean(KEY_LOCK_ENABLED, true)
        set(value) = p.edit().putBoolean(KEY_LOCK_ENABLED, value).apply()

    /** When the app was last unlocked, so it asks again after a while away rather than never. */
    var lockUnlockedAt: Long
        get() = p.getLong(KEY_LOCK_UNLOCKED_AT, 0L)
        set(value) = p.edit().putLong(KEY_LOCK_UNLOCKED_AT, value).apply()

    var serviceEnabled: Boolean
        get() = p.getBoolean(KEY_SERVICE, true)
        set(value) = p.edit().putBoolean(KEY_SERVICE, value).apply()

    var styleUrl: String
        get() = p.getString(KEY_STYLE, DEFAULT_STYLE) ?: DEFAULT_STYLE
        set(value) = p.edit().putString(KEY_STYLE, value.trim()).apply()

    var eventsCache: String?
        get() = p.getString(KEY_EVENTS, null)
        set(value) = p.edit().putString(KEY_EVENTS, value).apply()

    /** The safe zone of every child, keyed by device id. See [ChildZones]. */
    var zones: String?
        get() = p.getString(KEY_ZONES, null)
        set(value) = p.edit().putString(KEY_ZONES, value).apply()

    /** The household the relay put this device in. A reset that changes it means the children are gone. */
    var householdId: String
        get() = p.getString(KEY_HOUSEHOLD, "") ?: ""
        set(value) = p.edit().putString(KEY_HOUSEHOLD, value).apply()

    /** False until the first protection answer has set the notification cursor; see refreshProtection. */
    var protectionAlertsInitialized: Boolean
        get() = p.getBoolean(KEY_PROTECTION_INITIALIZED, false)
        set(value) = p.edit().putBoolean(KEY_PROTECTION_INITIALIZED, value).apply()

    /**
     * The unfinished reset, if any. Written before every step so a phone that dies mid-reset resumes
     * where it stopped instead of starting over or staying stranded on the relay.
     */
    var resetRecord: ResetRecord
        get() = ResetRecord(
            phase = ResetPhase.of(p.getString(KEY_RESET_PHASE, null)),
            oldDeviceId = p.getString(KEY_RESET_OLD_DEVICE, "") ?: "",
            oldHouseholdId = p.getString(KEY_RESET_OLD_HOUSEHOLD, "") ?: "",
            startedAt = p.getLong(KEY_RESET_STARTED, 0L),
            attempts = p.getInt(KEY_RESET_ATTEMPTS, 0),
            lastError = p.getString(KEY_RESET_ERROR, null),
            needsRepair = p.getBoolean(KEY_RESET_REPAIR, false),
            rotated = p.getBoolean(KEY_RESET_ROTATED, false),
            newDeviceId = p.getString(KEY_RESET_NEW_DEVICE, "") ?: ""
        )
        set(value) = p.edit()
            .putString(KEY_RESET_PHASE, value.phase.persisted)
            .putString(KEY_RESET_OLD_DEVICE, value.oldDeviceId)
            .putString(KEY_RESET_OLD_HOUSEHOLD, value.oldHouseholdId)
            .putLong(KEY_RESET_STARTED, value.startedAt)
            .putInt(KEY_RESET_ATTEMPTS, value.attempts)
            .putString(KEY_RESET_ERROR, value.lastError)
            .putBoolean(KEY_RESET_REPAIR, value.needsRepair)
            .putBoolean(KEY_RESET_ROTATED, value.rotated)
            .putString(KEY_RESET_NEW_DEVICE, value.newDeviceId)
            .apply()

    fun clearPairing() {
        p.edit()
            .putString(KEY_CHILD_ID, null)
            .putString(KEY_CHILD_NAME, null)
            .putLong(KEY_LAST_TS, 0L)
            .putString(KEY_LAST_EVENT_ID, "")
            .putString(KEY_EVENTS, null)
            .apply()
    }

    /**
     * Takes on the identity the relay created when it rotated this device in place: the same
     * household, so the children, the events and the cursor all stay exactly where they were.
     */
    fun adoptRotatedIdentity(deviceId: String, householdId: String) {
        p.edit()
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_HOUSEHOLD, householdId)
            .putBoolean(KEY_REGISTERED, true)
            .apply()
    }

    fun wipeRegistration() {
        p.edit()
            .putBoolean(KEY_REGISTERED, false)
            .putString(KEY_CHILD_ID, null)
            .putLong(KEY_LAST_TS, 0L)
            .putString(KEY_LAST_EVENT_ID, "")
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
        private const val KEY_LAST_EVENT_ID = "last_event_id"
        private const val KEY_PROTECTION_NOTIFIED = "protection_notified_at"
        private const val KEY_COMMAND_STATES = "command_states"
        private const val KEY_RELINK_NOTIFIED = "relink_notified"
        private const val KEY_KNOWN_NAMES = "known_names"
        private const val KEY_ZONE_LAT = "zone_lat"
        private const val KEY_ZONE_LON = "zone_lon"
        private const val KEY_ZONE_RADIUS = "zone_radius"
        private const val KEY_SERVICE = "service_enabled"
        private const val KEY_LOCK_ENABLED = "lock_enabled"
        private const val KEY_LOCK_UNLOCKED_AT = "lock_unlocked_at"
        private const val KEY_STYLE = "style_url"
        private const val KEY_EVENTS = "events_cache"
        private const val KEY_ZONES = "child_zones"
        private const val KEY_HOUSEHOLD = "household_id"
        private const val KEY_PROTECTION_INITIALIZED = "protection_alerts_initialized"
        private const val KEY_RESET_PHASE = "reset_phase"
        private const val KEY_RESET_OLD_DEVICE = "reset_old_device"
        private const val KEY_RESET_OLD_HOUSEHOLD = "reset_old_household"
        private const val KEY_RESET_STARTED = "reset_started"
        private const val KEY_RESET_ATTEMPTS = "reset_attempts"
        private const val KEY_RESET_ERROR = "reset_error"
        private const val KEY_RESET_REPAIR = "reset_needs_repair"
        private const val KEY_RESET_ROTATED = "reset_rotated"
        private const val KEY_RESET_NEW_DEVICE = "reset_new_device"
    }
}

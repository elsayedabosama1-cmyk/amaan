package com.amaan.app

import android.content.Context

/**
 * Everything the monitored device keeps locally.
 *
 * There is no token and no password here: the device identity is a key in the Android Keystore,
 * and the relay only knows the matching public key. The relay URL and the household id are
 * configuration, not secrets.
 */
class Settings(ctx: Context) {
    private val sp = ctx.getSharedPreferences("amaan", Context.MODE_PRIVATE)

    var childName: String get() = sp.getString("child_name", "ابنتي") ?: "ابنتي"; set(v) { sp.edit().putString("child_name", v.trim()).apply() }

    // --- relay ---
    // The working relay is the default, so a fresh install reaches it without anyone typing a URL.
    // The field stays editable: a family that runs its own relay changes it on the phone.
    var relayUrl: String get() = sp.getString("relay_url", DEFAULT_RELAY_URL) ?: DEFAULT_RELAY_URL; set(v) { sp.edit().putString("relay_url", v.trim()).apply() }
    var deviceId: String get() = sp.getString("device_id", "") ?: ""; set(v) { sp.edit().putString("device_id", v).apply() }
    var registered: Boolean get() = sp.getBoolean("registered", false); set(v) { sp.edit().putBoolean("registered", v).apply() }
    var householdId: String get() = sp.getString("household_id", "") ?: ""; set(v) { sp.edit().putString("household_id", v).apply() }
    var paired: Boolean get() = sp.getBoolean("paired", false); set(v) { sp.edit().putBoolean("paired", v).apply() }

    /** The last send failure, verbatim, so the phone itself can explain what went wrong. */
    var lastError: String get() = sp.getString("last_error", "") ?: ""; set(v) { sp.edit().putString("last_error", v).apply() }
    var lastSendAt: Long get() = sp.getLong("last_send_at", 0L); set(v) { sp.edit().putLong("last_send_at", v).apply() }

    // --- guard ---
    var guardOn: Boolean get() = sp.getBoolean("guard_on", false); set(v) { sp.edit().putBoolean("guard_on", v).apply() }
    var beaconMinutes: Int get() = sp.getInt("beacon_minutes", 30); set(v) { sp.edit().putInt("beacon_minutes", v).apply() }

    var geofenceLat: Float get() = sp.getFloat("geo_lat", 0f); set(v) { sp.edit().putFloat("geo_lat", v).apply() }
    var geofenceLng: Float get() = sp.getFloat("geo_lng", 0f); set(v) { sp.edit().putFloat("geo_lng", v).apply() }
    var geofenceRadius: Float get() = sp.getFloat("geo_radius", 0f); set(v) { sp.edit().putFloat("geo_radius", v).apply() } // 0 = off
    var geofenceArmed: Boolean get() = sp.getBoolean("geo_armed", false); set(v) { sp.edit().putBoolean("geo_armed", v).apply() }

    /** One line the child sees about the parent's last decision. */
    var notice: String get() = sp.getString("notice", "") ?: ""; set(v) { sp.edit().putString("notice", v).apply() }

    /** When protection last told the parent it paused, so a repeating restart cannot spam it. */
    var lastPauseNotice: Long get() = sp.getLong("last_pause_notice", 0L); set(v) { sp.edit().putLong("last_pause_notice", v).apply() }

    /**
     * Photo requests stay off until they are turned on here on this phone. A camera the parent can
     * open without the phone agreeing is exactly what this switch prevents; it defaults to off so a
     * command that arrives by accident cannot take a picture.
     */
    var photoRequestsAllowed: Boolean get() = sp.getBoolean("photo_requests", false); set(v) { sp.edit().putBoolean("photo_requests", v).apply() }

    /**
     * The phone's own switch for the live camera stream; off means no stream, whatever the parent asks.
     * It starts off, exactly like photo requests: a stream is a run of photos, so it needs the same
     * explicit decision on this phone before anything is captured.
     */
    var streamAllowed: Boolean get() = sp.getBoolean("stream_allowed", false); set(v) { sp.edit().putBoolean("stream_allowed", v).apply() }

    // --- app blocking ---

    /** Signature of the last app list uploaded, so an unchanged list is not re-sent. */
    var lastAppsHash: String get() = sp.getString("apps_hash", "") ?: ""; set(v) { sp.edit().putString("apps_hash", v).apply() }
    var lastAppsAt: Long get() = sp.getLong("apps_at", 0L); set(v) { sp.edit().putLong("apps_at", v).apply() }

    /** When this phone last asked for uninstall protection, so the prompt is not a nag. */
    var lastAdminPrompt: Long get() = sp.getLong("admin_prompt_at", 0L); set(v) { sp.edit().putLong("admin_prompt_at", v).apply() }

    // --- command bookkeeping ---

    private fun doneIds(): List<String> =
        (sp.getString("done_ids", "") ?: "").split(",").filter { it.isNotBlank() }

    /**
     * True when this command was already carried out. The relay keeps a command queued until it is
     * acked and re-serves the oldest one, so the same id can arrive more than once; a repeat must be
     * acked again (to clear the queue) but never carried out twice.
     */
    fun alreadyDone(id: String): Boolean = synchronized(idLock) { doneIds().contains(id) }

    fun markDone(id: String) {
        synchronized(idLock) {
            val ids = (doneIds() + id).takeLast(50)
            sp.edit().putString("done_ids", ids.joinToString(",")).apply()
        }
    }

    private companion object {
        /** One lock for every Settings instance: two commands can run at the same time. */
        val idLock = Any()

        /** Where this build points when nobody has typed anything: the live staging relay. */
        const val DEFAULT_RELAY_URL = "https://amaan-backend-staging.elsayedabosama1.workers.dev"
    }

    /** Clears the pairing here after the parent revoked this device. The device cannot do this itself. */
    fun unpair() {
        sp.edit().putBoolean("paired", false).putString("household_id", "").apply()
    }
}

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
    // The address is a build fact. In a release build the stored value is never read and never
    // written: an editable address is an address an attacker can edit, and whoever edits it becomes
    // "the parent". Only a debug build keeps the field, for a developer running their own relay.
    private var storedRelayUrl: String
        get() = sp.getString("relay_url", "") ?: ""
        set(v) { sp.edit().putString("relay_url", v.trim()).apply() }

    var relayUrl: String
        get() = RelayUrl.pinned(BuildConfig.DEBUG, BuildConfig.RELAY_URL, storedRelayUrl)
        set(v) { if (RelayUrl.editable(BuildConfig.DEBUG)) storedRelayUrl = v }

    /** True when this build lets the address be typed at all. */
    val relayUrlEditable: Boolean get() = RelayUrl.editable(BuildConfig.DEBUG)

    var deviceId: String get() = sp.getString("device_id", "") ?: ""; set(v) { sp.edit().putString("device_id", v).apply() }
    var registered: Boolean get() = sp.getBoolean("registered", false); set(v) { sp.edit().putBoolean("registered", v).apply() }
    var householdId: String get() = sp.getString("household_id", "") ?: ""; set(v) { sp.edit().putString("household_id", v).apply() }
    var paired: Boolean get() = sp.getBoolean("paired", false); set(v) { sp.edit().putBoolean("paired", v).apply() }

    // --- who is allowed to command this phone ---
    /**
     * The parent's public key, stored only after the person holding this phone read the parent's
     * name and key fingerprint and confirmed them. Every command is checked against this key; when
     * it is empty there is nothing to check against and every command is refused.
     */
    var parentPubkey: String get() = sp.getString("parent_pubkey", "") ?: ""
        set(v) { sp.edit().putString("parent_pubkey", v.trim()).apply() }
    var parentName: String get() = sp.getString("parent_name", "") ?: ""
        set(v) { sp.edit().putString("parent_name", v.trim()).apply() }
    var parentConfirmedAt: Long get() = sp.getLong("parent_confirmed_at", 0L)
        set(v) { sp.edit().putLong("parent_confirmed_at", v).apply() }

    /** Eleven characters the parent and the child can read to each other. */
    val parentFingerprint: String get() = if (parentPubkey.isBlank()) "" else CommandAuth.fingerprint(parentPubkey)

    /** The last send failure, verbatim, so the phone itself can explain what went wrong. */
    var lastError: String get() = sp.getString("last_error", "") ?: ""; set(v) { sp.edit().putString("last_error", v).apply() }
    var lastSendAt: Long get() = sp.getLong("last_send_at", 0L); set(v) { sp.edit().putLong("last_send_at", v).apply() }

    // --- guard ---
    var guardOn: Boolean get() = sp.getBoolean("guard_on", false); set(v) { sp.edit().putBoolean("guard_on", v).apply() }
    var beaconMinutes: Int get() = sp.getInt("beacon_minutes", 30); set(v) { sp.edit().putInt("beacon_minutes", v).apply() }

    /**
     * The state of the parts the screen is not otherwise able to see: a service can be asked to stop
     * and stay registered, and a flag that only says "asked" is how a screen ends up claiming
     * protection that is not running.
     */
    var guardRunning: Boolean get() = sp.getBoolean("guard_running", false); set(v) { sp.edit().putBoolean("guard_running", v).apply() }
    var blockServiceRunning: Boolean get() = sp.getBoolean("block_running", false); set(v) { sp.edit().putBoolean("block_running", v).apply() }
    var watchdogArmed: Boolean get() = sp.getBoolean("watchdog_armed", false); set(v) { sp.edit().putBoolean("watchdog_armed", v).apply() }

    /** The last time the guard was known to be alive, so a stop it did not choose can be reported. */
    var lastAliveAt: Long get() = sp.getLong("last_alive_at", 0L); set(v) { sp.edit().putLong("last_alive_at", v).apply() }

    var geofenceLat: Float get() = sp.getFloat("geo_lat", 0f); set(v) { sp.edit().putFloat("geo_lat", v).apply() }
    var geofenceLng: Float get() = sp.getFloat("geo_lng", 0f); set(v) { sp.edit().putFloat("geo_lng", v).apply() }
    var geofenceRadius: Float get() = sp.getFloat("geo_radius", 0f); set(v) { sp.edit().putFloat("geo_radius", v).apply() } // 0 = off
    var geofenceArmed: Boolean get() = sp.getBoolean("geo_armed", false); set(v) { sp.edit().putBoolean("geo_armed", v).apply() }

    /** One line the child sees about the parent's last decision. */
    var notice: String get() = sp.getString("notice", "") ?: ""; set(v) { sp.edit().putString("notice", v).apply() }

    /**
     * When this phone last told the parent that a command was refused for not being signed by them.
     * Throttled: whoever can write to the relay must not be able to turn this phone into a
     * notification machine.
     */
    var lastRefusedAlertAt: Long get() = sp.getLong("refused_alert_at", 0L)
        set(v) { sp.edit().putLong("refused_alert_at", v).apply() }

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
    var lastUsageAt: Long get() = sp.getLong("usage_at", 0L); set(v) { sp.edit().putLong("usage_at", v).apply() }
    var lastIconsAt: Long get() = sp.getLong("icons_at", 0L); set(v) { sp.edit().putLong("icons_at", v).apply() }
    /** Packages whose icon the relay already accepted, so one upload each and never again. */
    var iconsSent: Set<String>
        get() = (sp.getString("icons_sent", "") ?: "").split("\n").filter { it.isNotBlank() }.toSet()
        set(v) { sp.edit().putString("icons_sent", v.joinToString("\n")).apply() }

    /**
     * The app list is the most sensitive thing this phone uploads — installed apps hint at health,
     * religion, relationships — so it is optional and off until someone on this phone turns it on.
     * Blocking keeps working from the parent's own list either way.
     */
    var appListSharing: Boolean get() = sp.getBoolean("app_list_sharing", false)
        set(v) { sp.edit().putBoolean("app_list_sharing", v).apply() }

    /** When this phone last asked for uninstall protection, so the prompt is not a nag. */
    var lastAdminPrompt: Long get() = sp.getLong("admin_prompt_at", 0L); set(v) { sp.edit().putLong("admin_prompt_at", v).apply() }
    /** The protection level last reported to the parent, so it is said once per real change. */
    var lastProtectionLevel: String get() = sp.getString("protection_level", "") ?: ""
        set(v) { sp.edit().putString("protection_level", v).apply() }

    // --- command bookkeeping ---

    private fun doneEntries(): List<DoneEntry> = CommandLedger.decode(sp.getString("done_ids", "") ?: "")

    /**
     * True when this command was already carried out. The relay keeps a command queued until it is
     * acked and re-serves the oldest one, so the same id can arrive more than once; a repeat must be
     * acked again (to clear the queue) but never carried out twice. An id is remembered only as long
     * as its own command could still pass the signature check, so the list can never be the reason a
     * stale command runs.
     */
    fun alreadyDone(id: String): Boolean = synchronized(idLock) {
        CommandLedger.contains(doneEntries(), id)
    }

    fun markDone(id: String, exp: Long) {
        synchronized(idLock) {
            val kept = CommandLedger.remember(doneEntries(), id, exp, System.currentTimeMillis())
            sp.edit().putString("done_ids", CommandLedger.encode(kept)).apply()
        }
    }

    private companion object {
        /** One lock for every Settings instance: two commands can run at the same time. */
        val idLock = Any()
    }

    /** Clears the pairing here after the parent revoked this device. The device cannot do this itself. */
    fun unpair() {
        sp.edit()
            .putBoolean("paired", false)
            .putString("household_id", "")
            .putString("parent_pubkey", "")
            .putString("parent_name", "")
            .putLong("parent_confirmed_at", 0L)
            .apply()
    }
}

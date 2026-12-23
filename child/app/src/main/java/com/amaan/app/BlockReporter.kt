package com.amaan.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reports where a block command stands (received / active / expired / failed) back to the relay.
 *
 * A report can happen while the phone is offline — an expiry at three in the morning is the normal
 * case — so it is kept on the device and sent the next time there is a channel, exactly like the
 * stop notices.
 */
object BlockReporter {

    private const val PREFS = "amaan_block_pending"
    private const val KEY = "reports"
    private const val MAX = 20
    private val lock = Any()

    /** Sends now if it can, and keeps the report for later if it cannot. Never throws. */
    fun report(ctx: Context, commandId: String, state: String, reason: String? = null) {
        if (commandId.isBlank()) return
        val app = ctx.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val sent = runCatching { send(app, commandId, state, reason) }.getOrDefault(false)
            if (!sent) keep(app, commandId, state, reason)
        }
    }

    /** Called once a channel exists, so a report queued offline is not lost. */
    fun flush(ctx: Context) {
        val app = ctx.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val pending = read(app)
            if (pending.isEmpty()) return@launch
            val left = pending.filterNot { r -> runCatching { send(app, r.first, r.second, r.third) }.getOrDefault(false) }
            save(app, left)
        }
    }

    private fun send(ctx: Context, commandId: String, state: String, reason: String?): Boolean {
        val settings = Settings(ctx)
        if (settings.relayUrl.isBlank() || settings.deviceId.isBlank()) return false
        return RelayClient(ctx, settings).reportState(commandId, state, reason)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(ctx: Context): List<Triple<String, String, String?>> = synchronized(lock) {
        val raw = prefs(ctx).getString(KEY, null) ?: return emptyList()
        runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id", "")
                val state = o.optString("state", "")
                if (id.isBlank() || state.isBlank()) null else Triple(id, state, o.optString("reason", "").ifBlank { null })
            }
        }.getOrDefault(emptyList())
    }

    private fun keep(ctx: Context, commandId: String, state: String, reason: String?) = synchronized(lock) {
        val kept = (read(ctx) + Triple(commandId, state, reason)).takeLast(MAX)
        save(ctx, kept)
    }

    private fun save(ctx: Context, reports: List<Triple<String, String, String?>>) = synchronized(lock) {
        val array = JSONArray()
        reports.forEach { r ->
            array.put(JSONObject().put("id", r.first).put("state", r.second).put("reason", r.third ?: ""))
        }
        prefs(ctx).edit().putString(KEY, array.toString()).apply()
    }
}

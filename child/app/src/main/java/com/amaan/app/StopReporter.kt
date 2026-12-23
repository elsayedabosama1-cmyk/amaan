package com.amaan.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tells the parent when protection stops on this phone.
 *
 * A stop can happen while the network is down, so the notice is kept on the device and sent the
 * next time the guard service has a channel. Only the last few notices are kept, and the event
 * shape is the same one the parent already reads for a stop the parent asked for.
 */
object StopReporter {
    private const val PREFS = "amaan_pending"
    private const val KEY = "pending_stops"
    private const val MAX = 10
    private val lock = Any()

    /** Sends now if it can, and keeps the notice for later if it cannot. Never throws. */
    fun report(ctx: Context, message: String) {
        val app = ctx.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val sent = runCatching { send(app, message) }.getOrDefault(false)
            if (!sent) keep(app, message)
        }
    }

    /** Called by the guard service once its channel is up, so a notice sent offline is not lost. */
    fun flush(ctx: Context) {
        val app = ctx.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val pending = read(app)
            if (pending.isEmpty()) return@launch
            val left = pending.filterNot { message -> runCatching { send(app, message) }.getOrDefault(false) }
            save(app, left)
        }
    }

    private fun send(ctx: Context, message: String): Boolean {
        val settings = Settings(ctx)
        if (settings.relayUrl.isBlank() || settings.deviceId.isBlank()) return false
        val event = JSONObject()
            .put("type", "alert")
            .put("kind", "protection_off")
            .put("ts", System.currentTimeMillis())
            .put("message", message.take(200))
        return RelayClient(ctx, settings).postEvent(event)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(ctx: Context): List<String> = synchronized(lock) {
        val raw = prefs(ctx).getString(KEY, null) ?: return emptyList()
        runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { array.getString(it) }
        }.getOrDefault(emptyList())
    }

    private fun keep(ctx: Context, message: String) = synchronized(lock) {
        val kept = (read(ctx) + message).takeLast(MAX)
        save(ctx, kept)
    }

    private fun save(ctx: Context, messages: List<String>) = synchronized(lock) {
        val array = JSONArray()
        messages.forEach { array.put(it) }
        prefs(ctx).edit().putString(KEY, array.toString()).apply()
    }
}

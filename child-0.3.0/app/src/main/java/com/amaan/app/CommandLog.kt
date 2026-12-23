package com.amaan.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One line about one command: what arrived, where it came from, what happened to it and why.
 *
 * The log exists because "nothing happened" is not a diagnosis. Every command the phone sees
 * leaves a line here, including the ones it deliberately ignores, with the reason spelled out.
 */
data class CommandLogEntry(
    val at: Long,
    val id: String,
    val type: String,
    val source: String,
    val outcome: String,
    val reason: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("at", at)
        .put("id", id)
        .put("type", type)
        .put("source", source)
        .put("outcome", outcome)
        .put("reason", reason)

    /** "19/12 15:41:07 · photo_front · سوكيت · اتنفذ · #6462875e" */
    fun line(): String {
        val short = if (id.length > 8) id.take(8) else id
        val tail = if (reason.isBlank()) "" else " · $reason"
        return "${stamp.format(Date(at))} · $type · $source · $outcome$tail · #$short"
    }

    companion object {
        private val stamp = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US)

        fun fromJson(o: JSONObject): CommandLogEntry = CommandLogEntry(
            at = o.optLong("at", 0L),
            id = o.optString("id", ""),
            type = o.optString("type", ""),
            source = o.optString("source", ""),
            outcome = o.optString("outcome", ""),
            reason = o.optString("reason", ""),
        )
    }
}

/** Newest first, capped, kept in SharedPreferences so it survives a service restart. */
object CommandLog {
    private const val PREFS = "amaan_log"
    private const val KEY = "command_log"
    private const val MAX = 200
    private val lock = Any()

    fun add(ctx: Context, entry: CommandLogEntry) {
        synchronized(lock) {
            val all = read(ctx).toMutableList()
            all.add(0, entry)
            while (all.size > MAX) all.removeAt(all.size - 1)
            save(ctx, all)
        }
    }

    fun read(ctx: Context): List<CommandLogEntry> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { CommandLogEntry.fromJson(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun clear(ctx: Context) {
        synchronized(lock) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        }
    }

    private fun save(ctx: Context, entries: List<CommandLogEntry>) {
        val array = JSONArray()
        entries.forEach { array.put(it.toJson()) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
    }
}

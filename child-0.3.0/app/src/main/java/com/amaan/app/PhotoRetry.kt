package com.amaan.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Photos that were captured but not accepted by the relay.
 *
 * A capture is not deleted until the relay takes it: the file stays here and is uploaded again the
 * next time the guard service has a channel. Only the last few are kept, so a phone that is offline
 * for a long time cannot fill its cache with old pictures.
 */
object PhotoRetry {
    private const val PREFS = "amaan_pending"
    private const val KEY = "pending_photos"
    private const val MAX = 3
    private val lock = Any()

    fun keep(ctx: Context, file: File, kind: String) {
        if (!file.exists()) return
        synchronized(lock) {
            val entries = read(ctx).filterNot { it.first == file.absolutePath }.toMutableList()
            entries.add(file.absolutePath to kind)
            while (entries.size > MAX) {
                val dropped = entries.removeAt(0)
                runCatching { File(dropped.first).delete() }
            }
            save(ctx, entries)
        }
    }

    fun remove(ctx: Context, file: File) {
        synchronized(lock) {
            save(ctx, read(ctx).filterNot { it.first == file.absolutePath })
        }
    }

    fun pending(ctx: Context): List<Pair<File, String>> = synchronized(lock) {
        read(ctx).map { File(it.first) to it.second }
    }

    /** Tries every kept photo again. Called by the guard service once its channel is up. */
    fun flush(ctx: Context) {
        val app = ctx.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            for ((file, kind) in pending(app)) {
                if (!file.exists()) {
                    remove(app, file)
                    continue
                }
                val delivered = runCatching { TransportHolder.current.sendPhoto(file, kind) }.getOrDefault(false)
                if (delivered) {
                    file.delete()
                    remove(app, file)
                }
            }
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(ctx: Context): MutableList<Pair<String, String>> {
        val raw = prefs(ctx).getString(KEY, null) ?: return mutableListOf()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val path = o.optString("path", "")
                if (path.isBlank()) null else path to o.optString("kind", "back")
            }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    private fun save(ctx: Context, entries: List<Pair<String, String>>) {
        val array = JSONArray()
        entries.forEach { (path, kind) ->
            array.put(JSONObject().put("path", path).put("kind", kind))
        }
        prefs(ctx).edit().putString(KEY, array.toString()).apply()
    }
}

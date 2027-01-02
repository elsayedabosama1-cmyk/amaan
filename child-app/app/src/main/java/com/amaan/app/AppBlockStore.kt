package com.amaan.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One block the parent asked for, as this phone understands it. */
data class AppBlock(
    val pkg: String,
    /** Epoch ms, or 0 for "until the parent lifts it". */
    val until: Long,
    val commandId: String,
    val since: Long,
)

/**
 * The blocks in force on this phone.
 *
 * Kept in SharedPreferences as JSON so a restart, a reboot, or a killed service puts the same
 * blocks back without asking the relay again. The relay is the source of truth for what the parent
 * asked; this is the phone's copy of it.
 */
class AppBlockStore(ctx: Context) {

    private val sp = ctx.applicationContext.getSharedPreferences("amaan_blocks", Context.MODE_PRIVATE)

    fun all(): List<AppBlock> = synchronized(lock) {
        val raw = sp.getString(KEY, null) ?: return emptyList()
        runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val pkg = o.optString("package", "")
                if (pkg.isBlank()) {
                    null
                } else {
                    AppBlock(pkg, o.optLong("until", 0L), o.optString("command_id", ""), o.optLong("since", 0L))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun put(block: AppBlock) = synchronized(lock) {
        save(all().filterNot { it.pkg == block.pkg } + block)
    }

    fun remove(pkg: String) = synchronized(lock) {
        save(all().filterNot { it.pkg == pkg })
    }

    /**
     * Splits the stored blocks into the ones still in force and the ones whose time ran out, and
     * drops the expired ones in the same step so a restart cannot report them twice.
     */
    fun split(now: Long): Pair<List<AppBlock>, List<AppBlock>> = synchronized(lock) {
        val every = all()
        val active = every.filter { it.until == 0L || it.until > now }
        val expired = every.filter { it.until != 0L && it.until <= now }
        if (expired.isNotEmpty()) save(active)
        active to expired
    }

    fun activePackages(now: Long): Set<String> = split(now).first.map { it.pkg }.toSet()

    fun isEmpty(): Boolean = all().isEmpty()

    /** Removes every block at once, for the one case where none of them may stay: protection stopped. */
    fun clear() = synchronized(lock) {
        sp.edit().remove(KEY).apply()
    }

    private fun save(blocks: List<AppBlock>) {
        val array = JSONArray()
        blocks.forEach { b ->
            array.put(
                JSONObject()
                    .put("package", b.pkg)
                    .put("until", b.until)
                    .put("command_id", b.commandId)
                    .put("since", b.since)
            )
        }
        sp.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "blocks"
        val lock = Any()
    }
}

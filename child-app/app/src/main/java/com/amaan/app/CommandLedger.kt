package com.amaan.app

/**
 * Which command ids this phone has already carried out.
 *
 * The relay keeps a command queued until it is acked and re-serves the oldest one, so the same id
 * arrives more than once and a repeat must be acked but never run twice. The old list kept the last
 * fifty ids and nothing else, which means an id from two days ago fell out of the list and a replay
 * of that command would have run a second time.
 *
 * Each id is therefore kept with the moment its own command stops being valid. An id is forgotten
 * only when its command could no longer pass the signature check anyway, so the list can never be
 * the reason a stale command runs.
 */
data class DoneEntry(val id: String, val exp: Long)

object CommandLedger {

    /** Upper bound, so a relay that re-serves endlessly cannot grow this without limit. */
    const val CAP = 500

    /** A command is refused once it is older than its expiry plus the clock allowance. */
    const val GRACE_MS = CommandAuth.CLOCK_SKEW_MS

    fun contains(entries: List<DoneEntry>, id: String): Boolean =
        id.isNotBlank() && entries.any { it.id == id }

    /**
     * Records [id] as done, drops what can no longer arrive as a valid command, and caps the list.
     *
     * [exp] of 0 means the command carried no expiry; it is kept until the cap pushes it out, which
     * is the same order of safety the expiry rule gives every other command.
     */
    fun remember(
        entries: List<DoneEntry>,
        id: String,
        exp: Long,
        now: Long,
        cap: Int = CAP,
    ): List<DoneEntry> {
        if (id.isBlank()) return prune(entries, now, cap)
        val without = entries.filterNot { it.id == id }
        return prune(without + DoneEntry(id, exp), now, cap)
    }

    /** Drops ids whose command can no longer be valid, then trims to [cap] keeping the newest. */
    fun prune(entries: List<DoneEntry>, now: Long, cap: Int = CAP): List<DoneEntry> {
        val live = entries.filter { it.exp == 0L || it.exp + GRACE_MS >= now }
        return if (live.size <= cap) live else live.takeLast(cap)
    }

    /** "id:exp,id:exp" — compact enough for SharedPreferences and stable across a restart. */
    fun encode(entries: List<DoneEntry>): String =
        entries.joinToString(",") { "${it.id}:${it.exp}" }

    fun decode(raw: String?): List<DoneEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(",").mapNotNull { part ->
            val cut = part.lastIndexOf(':')
            if (cut <= 0) return@mapNotNull null
            val id = part.substring(0, cut).trim()
            val exp = part.substring(cut + 1).trim().toLongOrNull() ?: return@mapNotNull null
            if (id.isEmpty()) null else DoneEntry(id, exp)
        }
    }
}

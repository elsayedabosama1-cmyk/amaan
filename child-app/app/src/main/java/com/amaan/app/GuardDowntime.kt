package com.amaan.app

/**
 * Noticing that protection was down, and saying so at once instead of letting the parent work it out
 * from a silence that looks exactly like a switched-off phone.
 *
 * The child keeps a heartbeat while it is alive. When it comes back and the last heartbeat is far
 * older than one beacon interval, something stopped it — a force stop from Settings, an OEM battery
 * cleaner, a crash — and that is a fact worth one event now rather than ninety minutes of nothing.
 *
 * Pure: the decision and the sentence are testable without a phone.
 */
object GuardDowntime {

    /** One missed beacon is not a stop; a phone that was off for a while is. */
    const val THRESHOLD_MS = 45 * 60 * 1000L

    /** True only when there was a previous heartbeat and it is older than the threshold. */
    fun wasDown(lastAliveAt: Long, now: Long, expectedAlive: Boolean): Boolean {
        if (!expectedAlive) return false
        if (lastAliveAt <= 0L) return false
        if (now <= lastAliveAt) return false
        return now - lastAliveAt >= THRESHOLD_MS
    }

    /** The event line: what happened, for how long, and that it is back. */
    fun message(childName: String, gapMs: Long): String {
        val who = childName.ifBlank { "الجهاز" }
        return "الحماية كانت واقفة على فون $who لمدة ${human(gapMs)}، ورجعت شغالة دلوقتي."
    }

    /** "٣ ساعات و١٠ دقايق" — rough on purpose, this is a notice and not a measurement. */
    fun human(gapMs: Long): String {
        val minutes = (gapMs / 60_000L).coerceAtLeast(1L)
        if (minutes < 60L) return "$minutes دقيقة"
        val hours = minutes / 60L
        val rest = minutes % 60L
        return if (rest == 0L) "$hours ساعة" else "$hours ساعة و$rest دقيقة"
    }
}

package com.amaan.parent.data

/**
 * When the parent app asks for the phone's own lock again.
 *
 * The parent app shows a child's location, opens her camera and reads her messages' alerts. Left
 * open, the phone on the kitchen table is the whole monitoring session: anyone who picks it up sees
 * where she is and can ask for a photo. So the app is behind the phone's own lock, and it asks for it
 * again after a short while away rather than only once per install.
 *
 * Pure: the rule is tested without a phone.
 */
object LockPolicy {

    /** Long enough not to nag while switching between the app's own screens, short enough to matter. */
    const val TIMEOUT_MS = 5 * 60 * 1000L

    /**
     * [lastUnlockAt] is 0 when the app has never been unlocked in this session. A clock that has
     * gone backwards counts as expired: the safe answer to "I cannot tell how long it has been" is
     * to ask again.
     */
    fun shouldLock(enabled: Boolean, lastUnlockAt: Long, now: Long, timeoutMs: Long = TIMEOUT_MS): Boolean {
        if (!enabled) return false
        if (lastUnlockAt <= 0L) return true
        if (now < lastUnlockAt) return true
        return now - lastUnlockAt >= timeoutMs
    }
}

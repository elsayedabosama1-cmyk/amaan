package com.amaan.parent.data

/**
 * What actually happened the last time the app tried to talk to the relay.
 *
 * The screen used to show `socketConnected`, but the parent app has no socket any more: it polls
 * `GET /v1/events`. That flag was therefore always false (or, worse, true for a socket that no
 * longer existed), so "offline" on the screen said nothing about whether the app could reach the
 * relay. This type replaces the idea with the truth: when the last attempt ran, whether it worked,
 * when the last success was, and the reason for the last failure.
 *
 * Pure Kotlin, so the whole state machine is unit-tested without Android.
 */
data class SyncHealth(
    /** null = nothing tried yet, true = last attempt worked, false = last attempt failed. */
    val ok: Boolean? = null,
    val lastAttemptAt: Long = 0L,
    val lastSuccessAt: Long = 0L,
    val lastError: String? = null
) {

    fun success(now: Long): SyncHealth = copy(
        ok = true,
        lastAttemptAt = now,
        lastSuccessAt = now,
        lastError = null
    )

    fun failure(now: Long, reason: String): SyncHealth = copy(
        ok = false,
        lastAttemptAt = now,
        lastError = reason.ifBlank { "سبب غير معروف" }
    )

    /** True when the last success is older than [windowMs]; a success that never happened counts as stale. */
    fun stale(now: Long, windowMs: Long): Boolean =
        lastSuccessAt <= 0L || (now - lastSuccessAt) > windowMs

    /** The Arabic line the screen shows. Never claims a connection the app does not have. */
    fun label(): String = when (ok) {
        null -> "لسه ما اتزامنتش"
        true -> "آخر مزامنة نجحت"
        false -> "آخر مزامنة فشلت: ${lastError.orEmpty()}"
    }
}

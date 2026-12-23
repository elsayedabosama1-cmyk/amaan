package com.amaan.parent.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.amaan.parent.data.Store

/**
 * Brings the parent's sync service back if the phone's battery manager or Android itself stopped it.
 *
 * The same shape as the child app's watchdog, for the same reason: a one-shot alarm that the
 * receiver re-arms itself, exact when the phone allows it, doze-allowed either way. `USE_EXACT_ALARM`
 * in the manifest is what keeps it exact without asking the user for "alarms & reminders".
 */
object ParentWatchdog {

    private const val REQUEST = 9
    private const val INTERVAL_MS = 15 * 60_000L

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx,
        REQUEST,
        Intent(ctx, WatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Whether the phone lets this app schedule exact alarms. */
    fun canWakeExactly(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    /** Arms the next wake: the regular interval, or [afterMs] when something just dropped the service. */
    fun schedule(ctx: Context, afterMs: Long = INTERVAL_MS) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = SystemClock.elapsedRealtime() + afterMs
        val pi = pending(ctx)
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            }
        }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pending(ctx)) }
    }
}

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val store = Store(ctx)
        if (!store.registered || !store.serviceEnabled || store.baseUrl.isBlank()) return
        // Re-arm first: a refused start must never break the chain.
        ParentWatchdog.schedule(ctx)
        ParentSyncService.start(ctx)
    }
}

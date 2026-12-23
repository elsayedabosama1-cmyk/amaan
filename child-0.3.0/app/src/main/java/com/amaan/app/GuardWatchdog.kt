package com.amaan.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * Brings the guard service back if the phone's battery manager killed it.
 *
 * The previous version used `setInexactRepeating` and called `startForegroundService` from a
 * broadcast receiver. On Android 12+ that start is refused with
 * ForegroundServiceStartNotAllowedException, which the old code swallowed, so the watchdog never
 * actually restarted anything. This version:
 *
 *  - uses a one-shot alarm that is re-armed by the receiver itself, so the chain never depends on a
 *    repeating registration that a reboot or an OEM cleanup can drop;
 *  - asks for an exact, doze-allowed alarm when the phone has granted "alarms & reminders", and
 *    falls back to a doze-allowed inexact alarm otherwise (both are allowed to wake the phone);
 *  - is re-armed after a reboot and after an app update by [BootReceiver].
 */
object GuardWatchdog {

    private const val REQUEST = 7
    private const val INTERVAL_MS = 15 * 60_000L

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx,
        REQUEST,
        Intent(ctx, WatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Whether the phone has allowed exact alarms ("التنبيهات والتذكيرات"). */
    fun canWakeExactly(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    /**
     * Arms the next wake. [afterMs] is how long from now it should fire: the regular interval by
     * default, or a shorter delay when something just dropped the service (a reboot, an update).
     */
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
        if (!ConsentStore(ctx).isActive) return
        val settings = Settings(ctx)
        if (!settings.paired || !settings.guardOn) return
        // Re-arm first: a start the platform refuses must never break the chain, and a watchdog that
        // stops re-arming after one refused start is not a watchdog.
        GuardWatchdog.schedule(ctx)
        runCatching {
            val svc = Intent(ctx, GuardService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
        }
    }
}

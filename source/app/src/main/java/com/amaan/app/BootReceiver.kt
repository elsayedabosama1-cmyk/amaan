package com.amaan.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings protection back after a reboot or after the app itself is updated, only if it was already
 * on. An update replaces the package and drops every scheduled alarm, so the watchdog has to be
 * re-armed here or the phone goes quiet after every install.
 *
 * It no longer starts the service itself. Android 15 refuses a foreground-service start straight
 * from BOOT_COMPLETED for the data-sync and camera types, and the old code swallowed that refusal,
 * so the phone stayed silent with nothing in the parent's app to explain it. Arming the watchdog is
 * always allowed: its alarm starts the service a minute later and re-arms itself from then on.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        // Refusal means the app never activates: no acceptance on this phone, no restart after a reboot.
        if (!ConsentStore(ctx).isActive) return
        val settings = Settings(ctx)
        if (!settings.guardOn || !settings.paired) return
        GuardWatchdog.schedule(ctx, afterMs = FIRST_ALARM_MS)
    }

    private companion object {
        /** Short enough that protection is back about a minute after the phone finishes booting. */
        const val FIRST_ALARM_MS = 60_000L
    }
}

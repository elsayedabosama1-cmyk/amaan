package com.amaan.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Restarts the guard service after a reboot or after the app itself is updated, only if it was
 * already on. An update replaces the package and drops every scheduled alarm, so the watchdog has
 * to be re-armed here or the phone goes quiet after every install.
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
        val svc = Intent(ctx, GuardService::class.java)
        // Android 15 refuses some foreground-service starts from boot; the app also starts it on open.
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
        }
        GuardWatchdog.schedule(ctx)
    }
}

package com.amaan.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Brings protection back after a reboot or after the app itself is updated, only if it was already
 * on. An update replaces the package and drops every scheduled alarm, so the watchdog has to be
 * re-armed here or the phone goes quiet after every install.
 *
 * It does two things, because one of them can be refused and protection must not depend on which:
 *
 *  1. starts the service straight away. Android 15 forbids launching a dataSync, camera,
 *     mediaPlayback, phoneCall, mediaProjection or microphone service from BOOT_COMPLETED; location
 *     is not on that list and this is a location service, so this start is allowed;
 *  2. arms the watchdog, which covers the case where the direct start is refused and also keeps
 *     bringing the service back afterwards.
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
        // A refusal here is not the end of the story: the alarm below is the second path.
        runCatching {
            val svc = Intent(ctx, GuardService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
        }
        GuardWatchdog.schedule(ctx, afterMs = FIRST_ALARM_MS)
        // A block outlives a reboot: the store says what is still in force, and the monitor comes
        // back even if the guard service itself is refused a start.
        if (!AppBlockStore(ctx).isEmpty()) BlockService.start(ctx)
    }

    private companion object {
        /** Short enough that protection is back about a minute after the phone finishes booting. */
        const val FIRST_ALARM_MS = 60_000L
    }
}

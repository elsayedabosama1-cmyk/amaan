package com.amaan.parent.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.amaan.parent.data.Store

/**
 * Brings the parent's sync service back after a reboot or after the app is updated.
 *
 * It does two things, because one of them can be refused and the parent must not depend on which:
 * the service is started straight away (its type is specialUse, which a BOOT_COMPLETED receiver may
 * launch on Android 15), and the watchdog is armed as the safety net for everything after that.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val store = Store(context)
        if (!store.registered || !store.serviceEnabled || store.baseUrl.isBlank()) return
        ParentSyncService.start(context)
        ParentWatchdog.schedule(context, afterMs = FIRST_ALARM_MS)
    }

    private companion object {
        /** Short enough that sync is back about a minute after the phone finishes booting. */
        const val FIRST_ALARM_MS = 60_000L
    }
}

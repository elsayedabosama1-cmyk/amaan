package com.amaan.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Turning protection on and off, in one place.
 *
 * Protection is not the switch on the screen. It is the geofence registration, the block monitor,
 * the watchdog alarm and the guard service — and each of them lives somewhere different, so a stop
 * that only did one of them left the others running. That is how a phone whose owner had switched
 * protection off still sent "خرجت من المنطقة الآمنة" with her location attached: the geofence is a
 * registration in Google Play services, not a flag in this app, and it does not care that the
 * service was stopped.
 *
 * Every stop path goes through [stopAll]: the switch on the child's screen, withdrawing consent, a
 * stop the parent asked for, and the parent revoking the device.
 */
object Protection {

    /** What the phone can see about itself right now. */
    fun facts(ctx: Context): ProtectionFacts {
        val settings = Settings(ctx)
        val store = AppBlockStore(ctx)
        val blocks = !store.isEmpty()
        return ProtectionFacts(
            consentActive = ConsentStore(ctx).isActive,
            paired = settings.paired,
            guardOn = settings.guardOn,
            guardRunning = settings.guardRunning,
            notificationsAllowed = Notify.allowed(ctx),
            locationPermission = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ||
                granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION),
            zoneWanted = settings.geofenceRadius > 0f,
            zoneArmed = settings.geofenceArmed,
            blocksExist = blocks,
            blockServiceRunning = settings.blockServiceRunning,
            blockPermissionsOk = AppBlockPermissions.usageAccess(ctx) && AppBlockPermissions.canDrawOverlays(ctx),
            watchdogArmed = settings.watchdogArmed,
        )
    }

    fun report(ctx: Context): ProtectionReport = ProtectionCheck.evaluate(facts(ctx))

    /**
     * Everything a stop must do, in the order that leaves nothing running behind.
     *
     * The geofence goes first and the flags are written before the async work is asked for: a phone
     * that dies halfway through must not come back with a zone still armed and protection "off".
     */
    fun stopAll(ctx: Context, message: String, notifyParent: Boolean = true) {
        val app = ctx.applicationContext
        val settings = Settings(app)

        settings.guardOn = false
        settings.geofenceArmed = false
        settings.guardRunning = false
        settings.watchdogArmed = false

        runCatching { GeofenceTools.disarm(app) {} }
        runCatching { Streamer.stop() }
        runCatching { AppBlockStore(app).clear() }
        runCatching { BlockService.stop(app) }
        runCatching { GuardWatchdog.cancel(app) }

        // The parent is told before the channel dies, and the notice is kept if it cannot be sent.
        if (notifyParent) runCatching { StopReporter.report(app, message) }

        // The service is stopped a moment later, not now: the ack for the command that asked for the
        // stop, and the alert that says the stop happened, both leave from that service's channel.
        // Killing it in the same breath would drop them, and a parent who sees no ack sees a command
        // that "did nothing".
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching { app.stopService(Intent(app, GuardService::class.java)) }
        }, STOP_DELAY_MS)
    }

    private fun granted(ctx: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    /** Long enough for the ack and the notice to leave, short enough that nothing keeps running. */
    private const val STOP_DELAY_MS = 2_000L
}

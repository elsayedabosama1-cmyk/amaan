package com.amaan.app

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationManagerCompat

/**
 * Whether this phone would show a notification right now.
 *
 * The rule the app promises: no visible notification, no photo. Android shows the capture notice
 * from this app, so if the permission is refused, or the person switched this app's notifications
 * off, there is nothing on screen saying a picture is being taken — and then no picture is taken.
 */
object Notify {

    const val ALERT_CHANNEL = "amaan_alert"

    fun allowed(ctx: Context): Boolean =
        runCatching { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrDefault(false)

    /** A channel can be off on its own, even with the permission granted. */
    fun channelBlocked(ctx: Context, channel: String = ALERT_CHANNEL): Boolean = runCatching {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val existing = nm.getNotificationChannel(channel)
        existing != null && existing.importance == NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    /** Why a capture must not happen right now, or null when it may. */
    fun captureBlockedReason(ctx: Context): String? =
        ProtectionCheck.captureBlockedReason(allowed(ctx), channelBlocked(ctx))
}

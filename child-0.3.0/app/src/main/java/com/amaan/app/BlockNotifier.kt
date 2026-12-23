package com.amaan.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Asks the person holding the phone, once every few days, to turn on uninstall protection.
 *
 * A device administrator can only be activated by a tap on that phone — no app can grant it to
 * itself — so this is a prompt with a button, never a silent step.
 */
object BlockNotifier {

    private const val CHANNEL = "amaan_alert"
    private const val ID = 4243
    private const val PROMPT_EVERY_MS = 3 * 24 * 60 * 60 * 1000L

    fun promptAdminIfNeeded(ctx: Context) {
        if (AppBlockPermissions.adminActive(ctx)) return
        val settings = Settings(ctx)
        val now = System.currentTimeMillis()
        if (now - settings.lastAdminPrompt < PROMPT_EVERY_MS) return
        settings.lastAdminPrompt = now

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "أمان - تنبيهات", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(ctx, 0, AppBlockPermissions.adminIntent(ctx), flags)
        val notif = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("أمان")
            .setContentText("فعّل «مسؤول الجهاز» عشان التطبيق مايتحذفش بضغطة.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { nm.notify(ID, notif) }
    }
}

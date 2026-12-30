package com.amaan.parent.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.amaan.parent.R
import com.amaan.parent.ui.MainActivity

object Notifier {

    const val CH_ALERTS = "amaan_alerts"
    const val CH_SYNC = "amaan_sync"
    const val ID_SYNC = 4001

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val alerts = NotificationChannel(
            CH_ALERTS,
            context.getString(R.string.channel_alerts),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.channel_alerts_desc)
            enableVibration(true)
        }

        val sync = NotificationChannel(
            CH_SYNC,
            context.getString(R.string.channel_sync),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.channel_sync_desc)
            setShowBadge(false)
        }

        manager.createNotificationChannel(alerts)
        manager.createNotificationChannel(sync)
    }

    fun alert(context: Context, title: String, text: String, tag: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = Notification.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_amaan)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        runCatching { manager.notify(tag, notification) }
    }

    fun syncNotification(context: Context): Notification =
        Notification.Builder(context, CH_SYNC)
            .setSmallIcon(R.drawable.ic_stat_amaan)
            .setContentTitle(context.getString(R.string.sync_title))
            .setContentText(context.getString(R.string.sync_text))
            .setOngoing(true)
            .setContentIntent(openApp(context))
            .build()

    private fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

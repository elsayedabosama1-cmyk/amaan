package com.amaan.app

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager

data class Status(val batteryPct: Int, val charging: Boolean, val locked: Boolean, val network: String)

object DeviceStatus {
    fun read(ctx: Context): Status {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val st = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "مفيش إنترنت"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "واي فاي"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "بيانات الموبايل"
            else -> "متصل"
        }
        return Status(if (level >= 0) level * 100 / scale else -1, charging, km.isKeyguardLocked, net)
    }

    fun format(name: String, s: Status): String =
        "حالة فون $name:\n" +
        "🔋 البطارية: ${s.batteryPct}%${if (s.charging) " (بيشحن)" else ""}\n" +
        "🔒 الشاشة: ${if (s.locked) "مقفولة" else "مفتوحة"}\n" +
        "🌐 الإنترنت: ${s.network}"
}

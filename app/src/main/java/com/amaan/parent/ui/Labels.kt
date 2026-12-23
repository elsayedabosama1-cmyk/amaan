package com.amaan.parent.ui

import com.amaan.parent.data.AmEvent
import com.amaan.parent.data.bool
import com.amaan.parent.data.int
import com.amaan.parent.data.num
import com.amaan.parent.data.text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

private val stamp = SimpleDateFormat("d MMM، HH:mm", Locale("ar"))

fun formatTime(seconds: Long): String =
    if (seconds <= 0L) "—" else stamp.format(Date(seconds * 1000L))

/** The relay's created_at is authoritative; the device's own "ts" only fills a gap. */
fun eventTime(event: AmEvent): Long = if (event.createdAt > 0L) event.createdAt else event.deviceTs / 1000L

fun relativeTime(seconds: Long): String {
    if (seconds <= 0L) return "—"
    val diff = System.currentTimeMillis() / 1000L - seconds
    return when {
        diff < 45 -> "دلوقتي"
        diff < 3600 -> "قبل ${diff / 60} دقيقة"
        diff < 86_400 -> "قبل ${diff / 3600} ساعة"
        diff < 7 * 86_400 -> "قبل ${TimeUnit.SECONDS.toDays(diff)} يوم"
        else -> formatTime(seconds)
    }
}

fun eventLabel(type: String): String = when (type) {
    "status" -> "حالة"
    "location" -> "موقع"
    "alert" -> "تنبيه"
    "photo" -> "صورة"
    else -> type
}

fun eventDetail(event: AmEvent): String {
    val payload = event.payload
    return when (event.type) {
        "status" -> {
            val battery = payload.int("battery")
            val locked = payload.bool("locked")
            buildList {
                if (battery != null) add("بطارية $battery٪")
                if (locked != null) add(if (locked) "مقفول" else "مفتوح")
            }.joinToString(" • ").ifBlank { "حالة من الموبايل" }
        }
        "location" -> {
            val lat = payload.num("lat")
            val lon = payload.num("lon")
            if (lat != null && lon != null) {
                val accuracy = payload.num("accuracy")
                val base = String.format(Locale.US, "%.5f، %.5f", lat, lon)
                if (accuracy != null) "$base • دقة ${accuracy.toInt()}م" else base
            } else {
                "موقع من الموبايل"
            }
        }
        "alert" -> payload.text("message") ?: when (payload.text("kind")) {
            "zone_exit" -> "خرجت من النطاق"
            "zone_enter" -> "دخلت النطاق"
            "photo_blocked" -> "طلب الصورة اترفض: الكاميرا مقفولة من فونها"
            "photo_declined" -> "رفضت طلب الصورة"
            "sharing_off" -> "أوقفت المشاركة من فونها"
            "sharing_on" -> "رجّعت المشاركة"
            "permission_missing" -> "إذن ناقص على فونها"
            else -> "تنبيه"
        }
        "photo" -> {
            val kind = if (payload.text("kind") == "front") "كاميرا أمامية" else "كاميرا خلفية"
            val kb = (payload.num("bytes") ?: 0.0) / 1024.0
            if (kb >= 1) "$kind • ${kb.toInt()} ك.ب" else kind
        }
        else -> ""
    }
}

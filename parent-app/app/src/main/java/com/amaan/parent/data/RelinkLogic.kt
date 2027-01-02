package com.amaan.parent.data

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * A relink the parent started, as `/v1/protection` describes it.
 *
 * The fifth protection state is not inferred from silence — silence looks the same whether the phone
 * is off, offline or wiped. It exists because the parent declared it: they pressed «أعد الربط», and
 * the device stays in that state until a device links in its place or the window runs out.
 *
 * When a device claims the code with a different key, the relay parks it and asks the parent. That is
 * the [RelinkStatus.CLAIMED] case, and it is the one moment the parent is shown a decision instead of
 * a status.
 */
enum class RelinkStatus(val raw: String) {
    /** The parent asked; nobody has claimed the code yet. */
    WAITING("waiting"),

    /** A device claimed the code with a different key. Waiting for the parent's decision. */
    CLAIMED("claimed"),

    /** A state this build does not know. Shown as waiting, and never as approved. */
    UNKNOWN("unknown");

    companion object {
        fun of(raw: String?): RelinkStatus =
            values().firstOrNull { it.raw == raw?.trim()?.lowercase() } ?: UNKNOWN
    }
}

/** One open relink for one child device. Every timestamp is milliseconds, like the protection route. */
data class Relink(
    val id: String,
    val deviceId: String,
    val status: RelinkStatus,
    val since: Long,
    val expiresAt: Long,
    val claimedAt: Long,
    val newDeviceName: String?,
    val sameKey: Boolean?
) {
    /** True only when the parent has something to decide. */
    val awaitingDecision: Boolean get() = status == RelinkStatus.CLAIMED
}

object RelinkLogic {

    /** Reads the `relink` object `/v1/protection` puts on a child. Null means no relink is open. */
    fun parse(json: JSONObject?, deviceId: String): Relink? {
        if (json == null || json.isNull("id")) return null
        val id = json.optString("id")
        if (id.isBlank()) return null
        return Relink(
            id = id,
            deviceId = deviceId,
            status = RelinkStatus.of(json.optString("status")),
            since = json.optLong("since", 0L),
            expiresAt = json.optLong("expires_at", 0L),
            claimedAt = json.optLong("claimed_at", 0L),
            newDeviceName = json.optString("new_device_name")
                .takeIf { it.isNotBlank() && it != "null" },
            sameKey = if (json.has("same_key") && !json.isNull("same_key")) json.optBoolean("same_key") else null
        )
    }

    /** «ABCD-EFGH»: four and four, because a code read out loud is read in halves. */
    fun codeLabel(code: String?): String {
        val clean = code?.uppercase()?.filter { it.isLetterOrDigit() }.orEmpty()
        if (clean.length != 8) return "— — — —"
        return clean.substring(0, 4) + "-" + clean.substring(4)
    }

    fun statusLabel(relink: Relink): String = when {
        relink.awaitingDecision -> "جهاز بيحاول يتربط — محتاج قرارك"
        relink.status == RelinkStatus.WAITING -> "مستني الموبايل يدخل الكود"
        else -> "في انتظار إعادة الربط"
    }

    fun approvalTitle(childName: String): String =
        "جهاز جديد بيطلب ياخد مكان «$childName»"

    /**
     * The lines on the approval card. The name and the time are both there because a parent
     * approving a device they cannot identify is not a decision, it is a guess.
     */
    fun approvalLines(relink: Relink, childName: String): List<String> = buildList {
        add("الجهاز اللي بيحاول: ${relink.newDeviceName ?: "جهاز من غير اسم"}")
        add("مكانه: «$childName»")
        add(
            if (relink.sameKey == true) "نفس مفتاح الجهاز القديم — ده الجهاز نفسه."
            else "مفتاح مختلف عن الجهاز القديم — يعني تثبيت جديد."
        )
        add("لو وافقت، بياخد مكان «$childName» واسمه. سجل القديم وصوره بيفضلوا في سجل الأحداث.")
    }

    /** «فاضل ٢٣ ساعة» — or that the window has closed. Both arguments are milliseconds. */
    fun remaining(expiresAtMs: Long, nowMs: Long): String {
        if (expiresAtMs <= 0L) return "—"
        val left = expiresAtMs - nowMs
        if (left <= 0L) return "خلص الوقت"
        val hours = TimeUnit.MILLISECONDS.toHours(left)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(left)
        return when {
            hours >= 1 -> "فاضل $hours ساعة"
            minutes >= 1 -> "فاضل $minutes دقيقة"
            else -> "أقل من دقيقة"
        }
    }
}

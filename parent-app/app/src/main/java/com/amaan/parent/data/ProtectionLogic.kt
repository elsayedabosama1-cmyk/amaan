package com.amaan.parent.data

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The protection state of a child's device, as the relay reports it.
 *
 * The app never decides this itself. The relay looks at the last moment it heard from the device and
 * answers "protected", "paused" or "stopped"; this file only reads that answer and turns it into
 * Arabic the parent can act on. Keeping the decision on the server means the screen and the server
 * can never disagree, and it means a phone with a wrong clock cannot make itself look protected.
 */
enum class ProtectionState(val raw: String) {
    /** Heard from recently: the protection is running. */
    PROTECTED("protected"),

    /** Silent for a while. Could be the network, the phone being off, or the app not running. */
    PAUSED("paused"),

    /** Silent for a long time, or never heard from at all: the protection is not working. */
    STOPPED("stopped"),

    /**
     * The parent asked for this device to be linked again and the relay is waiting for a device to
     * claim the code. This state is declared, never inferred: silence alone can never produce it,
     * because silence looks the same whether the phone is off, offline or wiped.
     */
    RELINKING("relinking"),

    /** The relay did not answer, or answered something this build does not know. */
    UNKNOWN("unknown");

    companion object {
        fun of(raw: String?): ProtectionState =
            values().firstOrNull { it.raw == raw?.trim()?.lowercase() } ?: UNKNOWN
    }
}

/** One child as the protection route describes it. */
data class ProtectionChild(
    val deviceId: String,
    val name: String,
    val state: ProtectionState,
    val lastSeenAt: Long,
    val lastLat: Double?,
    val lastLon: Double?,
    val lastLocationAt: Long,
    /** The open relink for this device, when there is one. */
    val relink: Relink? = null
)

/**
 * One recorded change of state. [from] is null on the very first row ever recorded for a device,
 * which is a starting point, not a change, and must never be announced as one.
 */
data class ProtectionAlert(
    val id: String,
    val deviceId: String,
    val state: ProtectionState,
    val from: ProtectionState?,
    val ts: Long
)

/** Everything the protection section and screen draw. */
data class Protection(
    val now: Long,
    val children: List<ProtectionChild>,
    val alerts: List<ProtectionAlert>
) {
    val known: Boolean get() = now > 0L

    fun forDevice(deviceId: String?): ProtectionChild? =
        children.firstOrNull { it.deviceId == deviceId }

    /**
     * The state to show in the home section when there is more than one child: the worst one wins,
     * because a banner that says "protected" while one child is silent would be a lie.
     */
    fun worst(): ProtectionState = when {
        children.isEmpty() -> ProtectionState.UNKNOWN
        children.any { it.state == ProtectionState.STOPPED } -> ProtectionState.STOPPED
        // A device waiting to be linked again is not protected, but it is not a surprise either:
        // someone is already doing something about it, so it ranks below a device that just stopped.
        children.any { it.state == ProtectionState.RELINKING } -> ProtectionState.RELINKING
        children.any { it.state == ProtectionState.PAUSED } -> ProtectionState.PAUSED
        children.any { it.state == ProtectionState.UNKNOWN } -> ProtectionState.UNKNOWN
        else -> ProtectionState.PROTECTED
    }

    companion object {
        val EMPTY = Protection(0L, emptyList(), emptyList())
    }
}

/**
 * Reading the protection route, and the exact words the parent sees. Pure Kotlin, so every line of
 * wording and every state change is unit-tested without a phone.
 *
 * The wording rule from the specification is the reason this lives in one place: silence is
 * "the device is not connected", never "the child deleted the app". Losing the network, switching
 * the phone off and removing the app look identical from the relay, so the text says what is known
 * and offers the step that actually helps.
 */
object ProtectionLogic {

    /** Same window the relay uses, kept here only to explain an age in words, never to decide state. */
    const val PAUSED_AFTER_MS = 90 * 60 * 1000L
    const val STOPPED_AFTER_MS = 24 * 60 * 60 * 1000L

    fun parse(json: JSONObject?, fallbackNowMs: Long): Protection {
        if (json == null) return Protection.EMPTY
        val now = json.optLong("now", 0L).takeIf { it > 0L } ?: fallbackNowMs
        val children = ArrayList<ProtectionChild>()
        json.optJSONArray("children")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("device_id").ifBlank { o.optString("id") }
                if (id.isBlank()) continue
                val location = o.optJSONObject("last_location")
                children.add(
                    ProtectionChild(
                        deviceId = id,
                        name = o.optString("name").takeIf { it.isNotBlank() && it != "null" }
                            ?: ChildViews.shortName(id),
                        state = ProtectionState.of(o.optString("state")),
                        lastSeenAt = o.optLong("last_seen", 0L),
                        lastLat = location?.takeIf { it.has("lat") }?.optDouble("lat"),
                        lastLon = location?.takeIf { it.has("lon") }?.optDouble("lon"),
                        lastLocationAt = location?.optLong("ts", 0L) ?: 0L,
                        relink = RelinkLogic.parse(o.optJSONObject("relink"), id)
                    )
                )
            }
        }
        val alerts = ArrayList<ProtectionAlert>()
        json.optJSONArray("alerts")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                alerts.add(
                    ProtectionAlert(
                        id = id,
                        deviceId = o.optString("device_id"),
                        state = ProtectionState.of(o.optString("state")),
                        from = o.optString("from").takeIf { it.isNotBlank() && it != "null" }
                            ?.let { ProtectionState.of(it) },
                        ts = o.optLong("ts", 0L)
                    )
                )
            }
        }
        return Protection(now, children, alerts.sortedByDescending { it.ts })
    }

    /**
     * How old a state may be before it stops being "now". The app polls every few seconds while it
     * is open, so five minutes of no fresh answer means the network is gone, and the screen must say
     * that instead of showing the last answer as if it were live.
     */
    const val FRESH_WINDOW_MS = 5 * 60 * 1000L

    /** True when the state on screen was read too long ago to be presented as the current one. */
    fun stale(protectionNowMs: Long, nowMs: Long): Boolean =
        protectionNowMs <= 0L || nowMs - protectionNowMs > FRESH_WINDOW_MS

    /** The headline when the answer itself is old: what is known, and that it is old. */
    fun staleTitle(state: ProtectionState): String = "آخر حالة معروفة: ${title(state)}"

    fun staleDetail(protectionNowMs: Long, nowMs: Long): String =
        if (protectionNowMs <= 0L) "لسه ما وصلتش حالة من الخادم. اسحب لتحديث."
        else "مفيش تحديث من الخادم ${ago(protectionNowMs, nowMs)} — الحالة اللي فوق مش لحظية."

    /** The headline. Short, and never a claim the relay did not make. */
    fun title(state: ProtectionState): String = when (state) {
        ProtectionState.PROTECTED -> "محمي"
        ProtectionState.PAUSED -> "الجهاز مش متصل"
        ProtectionState.STOPPED -> "الحماية متوقفة"
        ProtectionState.RELINKING -> "في انتظار إعادة الربط"
        ProtectionState.UNKNOWN -> "الحالة مش معروفة"
    }

    /** The line under the headline, saying what the state actually means. */
    fun detail(state: ProtectionState): String = when (state) {
        ProtectionState.PROTECTED -> "الجهاز بيوصل بانتظام، والحماية شغالة."
        ProtectionState.PAUSED ->
            "مفيش اتصال من الجهاز دلوقتي. ده ممكن يكون نت مقطوع، أو الجهاز مقفول، أو التطبيق مش شغال — مش دليل إنه اتشال."
        ProtectionState.STOPPED ->
            "الجهاز ما بعتش أي إشارة من فترة طويلة. الحماية مش شغالة لحد ما يرجع يتصل."
        ProtectionState.RELINKING ->
            "إنت طلبت إعادة ربط الجهاز. الحماية هترجع أول ما الموبايل يدخل الكود — أو ترجع الحالة زي ما كانت لو الطلب خلص وقته."
        ProtectionState.UNKNOWN -> "لسه ما وصلتش حالة من الخادم. اسحب لتحديث."
    }

    /** "آخر اتصال قبل ١٢ دقيقة" — or the exact time once it is older than a day. */
    fun lastSeenLine(lastSeenAt: Long, nowMs: Long): String =
        if (lastSeenAt <= 0L) "مفيش اتصال مسجّل من الجهاز ده"
        else "آخر اتصال ${ago(lastSeenAt, nowMs)}"

    fun lastLocationLine(child: ProtectionChild, nowMs: Long): String {
        val lat = child.lastLat
        val lon = child.lastLon
        if (lat == null || lon == null) return "مفيش موقع معروف للجهاز"
        val whenText = if (child.lastLocationAt > 0L) " · ${ago(child.lastLocationAt, nowMs)}" else ""
        return "آخر موقع معروف: %.4f, %.4f".format(lat, lon) + whenText
    }

    /** The steps that actually help, in order. Empty when the protection is fine. */
    fun instructions(state: ProtectionState): List<String> = when (state) {
        ProtectionState.PROTECTED -> emptyList()
        ProtectionState.PAUSED -> listOf(
            "اتأكد إن موبايل الطفل متصل بالإنترنت.",
            "افتح تطبيق أمان على موبايل الطفل وسيبه شغال شوية.",
            "لو الموبايل مقفول أو البطارية خلصت، اشحنه وافتحه.",
            "لو مفيش حاجة منهم، ابعت أمر «حالة» من شاشة الطفل عشان تجبره يبعت إشارة."
        )
        ProtectionState.STOPPED -> listOf(
            "افتح موبايل الطفل وشوف تطبيق أمان لسه متثبت وشغال.",
            "لو التطبيق مش موجود، ثبّته تاني من نفس حساب العائلة، وبعد أول اتصال هيرجع يظهر هنا.",
            "لو التطبيق موجود بس واقف، افتحه وامنحه صلاحية العمل في الخلفية ومنع إيقاف التطبيق.",
            "لحد ما الجهاز يرجع يتصل، اعتبر إن الحماية مش شغالة."
        )
        ProtectionState.RELINKING -> listOf(
            "افتح موبايل الطفل، ولو تطبيق أمان مش متثبت ثبّته تاني.",
            "افتح التطبيق واختار «ربط جهاز»، وادخل الكود اللي في شاشة الحماية.",
            "لو الكود خلص وقته، اطلب «أعد الربط» تاني من نفس الشاشة.",
            "أول ما الجهاز يتربط، الحالة هترجع «محمي» لوحدها."
        )
        ProtectionState.UNKNOWN -> listOf(
            "اسحب لتحديث الشاشة.",
            "لو الحالة فضلت مش معروفة، اتأكد إن رابط الخادم صح في الإعدادات."
        )
    }

    /**
     * The notification text for one transition, or null when nothing should be announced.
     *
     * A first-ever row (no previous state) is not a change, and a repeat of the same state is not a
     * change either; both return null so the parent is never woken for a non-event.
     */
    fun alertText(alert: ProtectionAlert, childName: String): String? {
        val from = alert.from ?: return null
        if (from == alert.state) return null
        val name = childName.ifBlank { ChildViews.shortName(alert.deviceId) }
        return when (alert.state) {
            ProtectionState.PAUSED -> "$name مش متصل من وقت. الحماية مش مؤكدة دلوقتي."
            ProtectionState.STOPPED -> "$name: الحماية متوقفة — مفيش إشارة من فترة طويلة."
            ProtectionState.PROTECTED -> "$name رجع يتصل، والحماية شغالة تاني."
            // The parent's own action is not news, and the claim has its own notification.
            ProtectionState.RELINKING -> null
            ProtectionState.UNKNOWN -> null
        }
    }

    fun alertTitle(alert: ProtectionAlert): String? {
        val from = alert.from ?: return null
        if (from == alert.state) return null
        return when (alert.state) {
            ProtectionState.PAUSED -> "انقطاع الاتصال بجهاز الطفل"
            ProtectionState.STOPPED -> "الحماية متوقفة"
            ProtectionState.PROTECTED -> "رجعت الاتصال"
            ProtectionState.RELINKING -> null
            ProtectionState.UNKNOWN -> null
        }
    }

    /**
     * Only transitions newer than the last one already announced are worth a notification. The
     * relay records one row per real change, so this is what keeps a poll every 12 seconds from
     * turning into a notification every 12 seconds.
     */
    fun newAlerts(alerts: List<ProtectionAlert>, lastNotifiedAt: Long): List<ProtectionAlert> =
        alerts.filter { it.ts > lastNotifiedAt && it.from != null && it.from != it.state }
            .sortedBy { it.ts }

    /** "قبل ٥ دقايق" / "قبل ٣ ساعات" / the date once it is older than a week. */
    fun ago(atMs: Long, nowMs: Long): String {
        if (atMs <= 0L) return "—"
        val diff = (nowMs - atMs).coerceAtLeast(0L)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(diff)
        val hours = TimeUnit.MILLISECONDS.toHours(diff)
        val days = TimeUnit.MILLISECONDS.toDays(diff)
        return when {
            minutes < 1 -> "دلوقتي"
            minutes < 60 -> "قبل $minutes دقيقة"
            hours < 24 -> "قبل $hours ساعة"
            days < 7 -> "قبل $days يوم"
            else -> "%d/%d".format(
                java.util.Calendar.getInstance().apply { timeInMillis = atMs }.get(java.util.Calendar.DAY_OF_MONTH),
                java.util.Calendar.getInstance().apply { timeInMillis = atMs }.get(java.util.Calendar.MONTH) + 1
            )
        }
    }
}

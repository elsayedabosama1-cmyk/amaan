package com.amaan.app

/** What the child device should do, for one incoming Telegram message from the paired (parent) chat. Pure and testable. */
sealed interface Command {
    data object Status : Command
    data object Location : Command
    data class Photo(val front: Boolean) : Command
    /** lat/lon of 0.0 means "centre the zone on the current location". */
    data class SetZone(val lat: Double, val lon: Double, val radiusMeters: Float) : Command
    data object ClearZone : Command
    /** Sent only when the parent approves stopping protection from their own app. */
    data object StopGuard : Command
    /** Live camera stream, on or off. */
    data class Stream(val on: Boolean) : Command
    /** Stop one app on this phone until [until] (0 = until the parent lifts it). */
    data class Block(val pkg: String, val until: Long) : Command
    /** Lift a block now, whatever its end time says. */
    data class Unblock(val pkg: String) : Command
    data object Help : Command
}

/**
 * What the phone tells the relay about a command it just carried out.
 *
 * [state] is only meaningful for block/unblock commands, where the parent needs to see the real
 * lifecycle (received, active, expired, failed) instead of a plain "done".
 */
data class CommandOutcome(
    val state: String? = null,
    val reason: String? = null,
    val ok: Boolean = true,
)

object Router {
    private fun norm(s: String) = s.trim().lowercase()
        .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا").replace("ة", "ه").replace("ى", "ي")

    /** Arabic-Indic and Extended Arabic-Indic digits to plain ASCII digits, so a code typed on an Arabic
     *  keyboard ("١٢٣٤٥٦") still matches one generated and displayed as ASCII ("123456"). */
    fun digitsFold(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(when (c) {
                in '٠'..'٩' -> '0' + (c - '٠')
                in '۰'..'۹' -> '0' + (c - '۰')
                else -> c
            })
        }
        return sb.toString()
    }

    fun route(raw: String): Command {
        val t = norm(raw)
        if (t.isEmpty()) return Command.Help
        if (Regex("حاله|بطاريه|الفون عامل ايه").containsMatchIn(t)) return Command.Status
        if (Regex("فين|الموقع|مكانها|مكانه").containsMatchIn(t)) return Command.Location
        if (Regex("بث الكاميرا|بث كاميرا|شغل البث|ابدأ البث").containsMatchIn(t)) return Command.Stream(on = true)
        if (Regex("وقف البث|اقفل البث|بطّل البث|اقفل الكاميرا").containsMatchIn(t)) return Command.Stream(on = false)
        if (Regex("صوره قدام|كاميرا قدام|سيلفي").containsMatchIn(t)) return Command.Photo(front = true)
        if (Regex("صوره|كاميرا").containsMatchIn(t)) return Command.Photo(front = false)
        Regex("حدد (?:نطاق|منطقه)\\s*(\\d+)?").find(t)?.let { m ->
            val meters = m.groupValues[1].toFloatOrNull() ?: 500f
            return Command.SetZone(0.0, 0.0, meters)
        }
        if (Regex("الغاء (?:النطاق|المنطقه)|شيل (?:النطاق|المنطقه)").containsMatchIn(t)) return Command.ClearZone
        return Command.Help
    }

    const val HELP_TEXT = "الأوامر المتاحة:\n" +
        "\"حالة\" — بطارية/قفل/إنترنت\n" +
        "\"فين\" — الموقع الحالي\n" +
        "\"صورة\" أو \"صورة قدام\" — صورة من الكاميرا (بإشعار ظاهر عندها)\n" +
        "\"حدد نطاق 500\" — نطاق أمان 500 متر حوالين مكانها دلوقتي\n" +
        "\"الغاء النطاق\" — يشيل التنبيه الجغرافي\n" +
        "\"بث الكاميرا\" — بث مباشر (٣٠ ثانية، بإشعار ظاهر عندها)\n" +
        "\"وقف البث\" — يوقف البث"
}

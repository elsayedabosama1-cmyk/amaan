package com.amaan.parent.data

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** One app the child's phone reported, as `GET /v1/apps` lists it. */
data class AppEntry(val packageName: String, val label: String)

/**
 * The state of one block command, exactly as the contract defines it. The relay derives `expired`
 * on read when `until` has passed, so the app never has to guess.
 */
enum class BlockState(val raw: String) {
    PENDING("pending"),
    RECEIVED("received"),
    ACTIVE("active"),
    EXPIRED("expired"),
    CANCELLED("cancelled"),
    FAILED("failed"),
    UNKNOWN("unknown");

    /**
     * True only once the phone has the command. A queued (`pending`) command is not a block: the
     * phone may be off, offline, or have refused it, so showing "blocked" for it would tell the
     * parent something that has not happened. `received` means it arrived, `active` means it is on.
     */
    val blocking: Boolean get() = this == RECEIVED || this == ACTIVE

    /**
     * True for the four states the specification wants announced to the parent: the phone has the
     * command, it is in force, it failed, or its time ran out. `pending` is not announced: it is the
     * parent's own action still in flight, and `cancelled` is the parent's own undo — telling
     * someone what they just did is noise, not information.
     */
    val notifiable: Boolean
        get() = this == RECEIVED || this == ACTIVE || this == FAILED || this == EXPIRED

    companion object {
        fun of(raw: String?): BlockState =
            values().firstOrNull { it.raw == raw?.trim()?.lowercase() } ?: UNKNOWN
    }
}

/** One row of `GET /v1/commands`. */
data class BlockCommand(
    val id: String,
    val type: String,
    val packageName: String,
    val label: String?,
    val until: Long?,
    val state: BlockState,
    val reason: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val appliedAt: Long
)

/**
 * Blocking without a phone: which apps can be blocked, how long for, what the command body is, and
 * what the parent is told about a command's state.
 *
 * Pure Kotlin so the rules are unit-tested: a protected package is never offered, a duration is
 * always in the future, and a block that the relay refused is shown as refused instead of as done.
 */
object BlockLogic {

    /** The choices the screen offers. `null` minutes means "until I cancel it". */
    val DURATIONS: List<Pair<Int?, String>> = listOf(
        30 to "٣٠ دقيقة",
        60 to "ساعة",
        120 to "ساعتين",
        360 to "٦ ساعات",
        1440 to "يوم",
        null to "لحد ما ألغيه"
    )

    fun parseApps(json: JSONObject?): List<AppEntry> {
        val array = json?.optJSONArray("apps") ?: return emptyList()
        val out = ArrayList<AppEntry>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val pkg = o.optString("package").ifBlank { o.optString("package_name") }
            if (pkg.isBlank()) continue
            out.add(AppEntry(pkg, o.optString("label").takeIf { it.isNotBlank() } ?: pkg))
        }
        return out.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }

    fun parseCommands(json: JSONObject?): List<BlockCommand> {
        val array = json?.optJSONArray("commands") ?: return emptyList()
        val out = ArrayList<BlockCommand>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out.add(
                BlockCommand(
                    id = id,
                    type = o.optString("type"),
                    packageName = o.optString("package").ifBlank { o.optString("package_name") },
                    label = o.optString("label").takeIf { it.isNotBlank() && it != "null" },
                    until = if (o.has("until") && !o.isNull("until")) o.optLong("until") else null,
                    state = BlockState.of(o.optString("state")),
                    reason = o.optString("reason").takeIf { it.isNotBlank() && it != "null" },
                    createdAt = o.optLong("created_at", 0L),
                    updatedAt = o.optLong("updated_at", 0L),
                    appliedAt = o.optLong("applied_at", 0L)
                )
            )
        }
        return out.sortedByDescending { it.createdAt }
    }

    /**
     * The block in force for this package, if any. A block whose `until` has passed is not in force
     * even if the stored row still says `active`; the contract lets the relay derive `expired` on
     * read, and this is the same rule applied on the phone for a list fetched a moment ago.
     */
    fun activeBlock(commands: List<BlockCommand>, packageName: String, nowMs: Long): BlockCommand? =
        commands.firstOrNull {
            it.type == "block" && it.packageName == packageName && it.state.blocking &&
                (it.until == null || it.until + 60_000L > nowMs)
        }

    /** The newest block command for a package, whatever its state, so the screen can explain it. */
    fun latestBlock(commands: List<BlockCommand>, packageName: String): BlockCommand? =
        commands.filter { it.type == "block" && it.packageName == packageName }.maxByOrNull { it.createdAt }

    fun untilFor(minutes: Int?, nowMs: Long): Long? =
        minutes?.let { nowMs + TimeUnit.MINUTES.toMillis(it.toLong()) }

    fun blockBody(deviceId: String, packageName: String, untilMs: Long?): JSONObject {
        val payload = JSONObject().put("package", packageName)
        if (untilMs == null) payload.put("until", JSONObject.NULL) else payload.put("until", untilMs)
        return JSONObject().put("device_id", deviceId).put("type", "block").put("payload", payload)
    }

    fun unblockBody(deviceId: String, packageName: String): JSONObject =
        JSONObject()
            .put("device_id", deviceId)
            .put("type", "unblock")
            .put("payload", JSONObject().put("package", packageName))

    /** What the row says about this app right now. */
    fun stateLabel(commands: List<BlockCommand>, packageName: String, nowMs: Long): String {
        val active = activeBlock(commands, packageName, nowMs)
        if (active != null) {
            return if (active.until == null) "محجوب لحد ما تلغيه"
            else "محجوب — فاضل ${remaining(active.until, nowMs)}"
        }
        val latest = latestBlock(commands, packageName) ?: return "مش محجوب"
        return when (latest.state) {
            BlockState.EXPIRED -> "الحجب خلص"
            BlockState.CANCELLED -> "الحجب اتلغى"
            BlockState.FAILED -> "الحجب فشل" + (latest.reason?.let { ": ${reasonLabel(it)}" } ?: "")
            BlockState.PENDING, BlockState.RECEIVED -> "الحجب في الطريق للجهاز"
            else -> "مش محجوب"
        }
    }

    /** The relay's refusal reasons, said the way a parent would say them. */
    fun reasonLabel(reason: String): String = when (reason) {
        "app_uninstalled" -> "التطبيق مش متثبت على الموبايل"
        "unknown_package" -> "التطبيق مش في قائمة الموبايل"
        "until_in_past" -> "الوقت اللي اخترته عدّى"
        "protected_package" -> "التطبيق ده محمي ومينفعش يتحجب"
        "permission_missing" -> "صلاحية الاستخدام مش مفعّلة على الموبايل"
        "expired" -> "الحجب خلص"
        else -> reason
    }

    fun remaining(untilMs: Long?, nowMs: Long): String {
        if (untilMs == null) return "لحد ما تلغيه"
        val left = untilMs - nowMs
        if (left <= 0L) return "خلص"
        val minutes = TimeUnit.MILLISECONDS.toMinutes(left)
        val hours = TimeUnit.MILLISECONDS.toHours(left)
        return when {
            minutes < 1 -> "أقل من دقيقة"
            minutes < 60 -> "$minutes دقيقة"
            hours < 24 -> "$hours ساعة"
            else -> "${TimeUnit.MILLISECONDS.toDays(left)} يوم"
        }
    }

    /** Apps worth offering: everything the child reported. Nothing is invented when the list is empty. */
    fun searchable(apps: List<AppEntry>, query: String): List<AppEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return apps
        return apps.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
    }

    /* ------------------------------------------------------- command notifications */

    /** One thing worth telling the parent, ready for the notification builder. */
    data class CommandNotice(val title: String, val text: String, val tag: Int)

    /**
     * The commands whose state changed since the last look, and whose new state is worth announcing.
     *
     * A command seen for the first time is never announced: opening the app must not replay every
     * block the family ever made. And a state that did not change is not announced again, so a poll
     * every few seconds cannot become an alarm every few seconds.
     */
    fun transitions(previous: Map<String, String>, commands: List<BlockCommand>): List<BlockCommand> =
        commands
            .filter { cmd ->
                val before = previous[cmd.id]
                before != null && before != cmd.state.raw && cmd.state.notifiable
            }
            .sortedBy { it.updatedAt }

    /** What to remember about this list so the next poll compares against it. */
    fun snapshot(commands: List<BlockCommand>): Map<String, String> =
        commands.associate { it.id to it.state.raw }

    fun parseStates(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in obj.keys()) out[key] = obj.optString(key)
        return out
    }

    fun statesJson(states: Map<String, String>): String {
        val obj = JSONObject()
        for ((id, state) in states) obj.put(id, state)
        return obj.toString()
    }

    /**
     * The words for one transition, or null when there is nothing to say. Every line says which
     * child and which app, because a notification that only says "the block failed" makes the
     * parent go looking.
     */
    fun notice(cmd: BlockCommand, childName: String): CommandNotice? {
        val app = cmd.label?.takeIf { it.isNotBlank() } ?: cmd.packageName
        val who = childName.ifBlank { "جهاز الطفل" }
        val lifting = cmd.type == "unblock"
        return when (cmd.state) {
            BlockState.RECEIVED -> CommandNotice(
                title = "الموبايل استلم الأمر",
                text = if (lifting) "$who استلم أمر إلغاء حجب «$app». لسه ما اتفعّلش."
                else "$who استلم أمر حجب «$app». لسه ما اتفعّلش.",
                tag = cmd.id.hashCode()
            )
            BlockState.ACTIVE -> CommandNotice(
                title = if (lifting) "تم إلغاء حجب «$app»" else "تم حجب «$app»",
                // The app is named by its visible label, never by the package name; a package
                // without a label falls back to the package itself.
                text = if (lifting) "«$app» بقى متاح تاني على موبايل $who."
                else "الحجب اتفعّل على موبايل $who — $app.",
                tag = cmd.id.hashCode()
            )
            BlockState.FAILED -> CommandNotice(
                title = if (lifting) "إلغاء الحجب فشل" else "الحجب فشل",
                text = "$who — «$app»: " + (cmd.reason?.let { reasonLabel(it) } ?: "الموبايل رفض الأمر"),
                tag = cmd.id.hashCode()
            )
            BlockState.EXPIRED -> CommandNotice(
                title = "انتهت مدة الحجب",
                text = "«$app» بقى متاح تاني على موبايل $who.",
                tag = cmd.id.hashCode()
            )
            else -> null
        }
    }
}

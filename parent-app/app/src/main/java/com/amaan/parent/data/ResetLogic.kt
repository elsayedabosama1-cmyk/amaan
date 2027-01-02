package com.amaan.parent.data

/**
 * The parent-device reset protocol, as a state machine with no Android and no network in it.
 *
 * The old reset wiped the local identity first and asked the relay afterwards, inside a
 * `runCatching` whose failure was thrown away. Two things went wrong with that: the phone could
 * generate a brand-new identity while the relay still held the old one (a stranded device that the
 * household keeps counting), and nothing ever proved the reset had actually finished.
 *
 * The rule this file enforces is the opposite: **nothing local is erased until the relay itself has
 * proved that the old identity is retired.** The proof is a signed call made with the old key that
 * comes back `403 device_revoked`; a 200 on the revoke route alone is not proof, because a route
 * that silently no-ops would answer 200 too.
 *
 * Everything is persisted before it is attempted ([ResetRecord]), so a phone that dies in the
 * middle of a reset resumes at the step it stopped on instead of starting over or staying stranded.
 */
enum class ResetPhase(val persisted: String) {
    /** No reset in flight. */
    IDLE("idle"),

    /** The old identity is written down. Nothing has been erased and nothing is confirmed. */
    PREPARED("prepared"),

    /** The relay proved the old identity is retired. The local wipe is now allowed. */
    SERVER_CONFIRMED("confirmed"),

    /** The local identity is new; the relay does not know it yet. */
    LOCAL_WIPED("wiped"),

    /** The new identity is registered on the relay. */
    REGISTERED("registered"),

    /** Finished; the record is cleared by the caller. */
    DONE("done"),

    /** A step was refused. Nothing further happens until the parent asks again. */
    FAILED("failed");

    companion object {
        fun of(raw: String?): ResetPhase =
            values().firstOrNull { it.persisted == raw?.trim() } ?: IDLE
    }
}

/** The next thing an attempt must do. */
enum class ResetStep { NONE, CONTACT_SERVER, WIPE_LOCAL, REGISTER, FINISH, REPORT }

/** One reset attempt's whole state. Persisted before each step, never derived on the fly. */
data class ResetRecord(
    val phase: ResetPhase = ResetPhase.IDLE,
    /** The identity being retired. Kept until the reset is finished so a resume can prove it. */
    val oldDeviceId: String = "",
    /** The household the old identity belonged to; a new household means the children are lost. */
    val oldHouseholdId: String = "",
    val startedAt: Long = 0L,
    val attempts: Int = 0,
    val lastError: String? = null,
    /** The relay gave the new identity a different household, so the children must be paired again. */
    val needsRepair: Boolean = false,
    /**
     * The relay rotated the identity in place: the new device id and the new key already exist on
     * the relay, in the same household. The local step is then "adopt", not "wipe and register".
     */
    val rotated: Boolean = false,
    /** The device id the rotation created, written down before the relay was asked. */
    val newDeviceId: String = ""
) {
    /** True while a reset is unfinished. A resume runs exactly when this is true. */
    val active: Boolean get() = phase != ResetPhase.IDLE && phase != ResetPhase.DONE
}

/** What happened since the last step. The repository turns relay answers into these. */
sealed class ResetEvent {
    /** The relay accepted the retirement request (it did not prove it yet). */
    object RevokeAccepted : ResetEvent()

    /** The relay refused: wrong device, wrong household, revoked key, server error. */
    data class RevokeRejected(val code: Int, val detail: String) : ResetEvent()

    /** The request never reached the relay, or the answer never came back. */
    object NetworkFailure : ResetEvent()

    /** A signed call with the old key answered 403 device_revoked: the identity is retired. */
    object RevokedProof : ResetEvent()

    /** A signed call with the old key still worked: the retirement did not take effect. */
    object StillActive : ResetEvent()

    object LocalWiped : ResetEvent()

    object Registered : ResetEvent()

    data class RegisterFailed(val code: Int, val detail: String) : ResetEvent()
}

object ResetLogic {

    /** After this many refusals the app stops retrying on its own and says so. */
    const val MAX_ATTEMPTS = 3

    /**
     * A reset record older than this is stale enough that the relay may have changed underneath it
     * (a deleted household, a new key). It is still resumed, but the caller must re-verify rather
     * than trusting the stored phase.
     */
    const val STALE_AFTER_MS = 10 * 60 * 1000L

    /** The local wipe is allowed on exactly one phase, and only that one. */
    fun mayWipeLocal(phase: ResetPhase): Boolean = phase == ResetPhase.SERVER_CONFIRMED

    fun nextStep(record: ResetRecord): ResetStep = when (record.phase) {
        ResetPhase.IDLE -> ResetStep.CONTACT_SERVER
        ResetPhase.PREPARED -> if (record.attempts >= MAX_ATTEMPTS) ResetStep.REPORT else ResetStep.CONTACT_SERVER
        ResetPhase.FAILED -> if (record.attempts >= MAX_ATTEMPTS) ResetStep.REPORT else ResetStep.CONTACT_SERVER
        ResetPhase.SERVER_CONFIRMED -> ResetStep.WIPE_LOCAL
        ResetPhase.LOCAL_WIPED -> ResetStep.REGISTER
        ResetPhase.REGISTERED -> ResetStep.FINISH
        ResetPhase.DONE -> ResetStep.NONE
    }

    fun isStale(record: ResetRecord, nowMs: Long): Boolean =
        record.startedAt > 0L && nowMs - record.startedAt > STALE_AFTER_MS

    /**
     * The one transition table. Every branch keeps the invariant above: [ResetPhase.LOCAL_WIPED]
     * and later are unreachable without a [ResetEvent.RevokedProof] first.
     */
    fun advance(record: ResetRecord, event: ResetEvent, nowMs: Long): ResetRecord = when (event) {
        is ResetEvent.RevokeAccepted ->
            if (record.phase == ResetPhase.PREPARED || record.phase == ResetPhase.FAILED) {
                record.copy(phase = ResetPhase.PREPARED, attempts = record.attempts + 1, lastError = null)
            } else record

        is ResetEvent.NetworkFailure ->
            if (record.phase == ResetPhase.PREPARED || record.phase == ResetPhase.FAILED) {
                record.copy(
                    phase = ResetPhase.PREPARED,
                    attempts = record.attempts + 1,
                    lastError = "مفيش اتصال بالخادم وقت إعادة الضبط. التسجيل المحلي زي ما هو."
                )
            } else record

        is ResetEvent.RevokeRejected ->
            if (record.phase == ResetPhase.PREPARED || record.phase == ResetPhase.FAILED) {
                record.copy(
                    phase = ResetPhase.FAILED,
                    attempts = record.attempts + 1,
                    lastError = "الخادم رفض إعادة الضبط (${event.code} ${event.detail}). التسجيل المحلي زي ما هو."
                )
            } else record

        is ResetEvent.RevokedProof ->
            if (record.phase == ResetPhase.PREPARED || record.phase == ResetPhase.FAILED) {
                record.copy(phase = ResetPhase.SERVER_CONFIRMED, lastError = null)
            } else record

        is ResetEvent.StillActive ->
            if (record.phase == ResetPhase.PREPARED || record.phase == ResetPhase.FAILED) {
                record.copy(
                    phase = ResetPhase.FAILED,
                    attempts = record.attempts + 1,
                    lastError = "الخادم لسه بيقبل هوية الجهاز القديمة، فما اتمسحش حاجة محليًا."
                )
            } else record

        is ResetEvent.LocalWiped ->
            if (mayWipeLocal(record.phase)) record.copy(phase = ResetPhase.LOCAL_WIPED) else record

        is ResetEvent.Registered ->
            if (record.phase == ResetPhase.LOCAL_WIPED) record.copy(phase = ResetPhase.REGISTERED, lastError = null)
            else record

        is ResetEvent.RegisterFailed ->
            if (record.phase == ResetPhase.LOCAL_WIPED) {
                record.copy(
                    phase = ResetPhase.LOCAL_WIPED,
                    attempts = record.attempts + 1,
                    lastError = "الهوية الجديدة ما اتسجلتش على الخادم (${event.code} ${event.detail}). جرّب تاني."
                )
            } else record
    }

    /** The new household differs from the old one: the children are still on the old household. */
    fun needsRepair(oldHouseholdId: String, newHouseholdId: String): Boolean =
        oldHouseholdId.isNotBlank() && newHouseholdId.isNotBlank() && oldHouseholdId != newHouseholdId

    /** What the parent reads when a step stops the reset. */
    fun blockedMessage(record: ResetRecord): String = when {
        record.attempts >= MAX_ATTEMPTS ->
            "إعادة الضبط وقفت بعد ${record.attempts} محاولات. التسجيل المحلي زي ما هو. " +
                (record.lastError ?: "")
        record.phase == ResetPhase.FAILED -> record.lastError
            ?: "إعادة الضبط ما كملتش. التسجيل المحلي زي ما هو."
        else -> record.lastError ?: "إعادة الضبط ما كملتش."
    }

    /** The line the settings screen shows once the reset is finished. */
    fun doneMessage(record: ResetRecord): String = if (record.needsRepair) {
        "الجهاز اتعاد ضبطه بهوية جديدة، والخادم حطه في أسرة جديدة. " +
            "أجهزة الأبناء لسه في الأسرة القديمة، فمحتاج تربطهم من جديد بكود ربط."
    } else {
        "الجهاز اتعاد ضبطه بهوية جديدة ورجع لنفس الأسرة. الأجهزة المربوطة زي ما هي."
    }
}

package com.amaan.app

/**
 * What "protected" is allowed to mean on this phone.
 *
 * Protection here is not one switch. It is a stack: the acceptance on this phone, the pairing, the
 * guard service, the permissions it runs on, the geofence the parent set, the block monitor, and the
 * watchdog that brings the service back. Any one of them missing means a part of the promise is not
 * being kept, and the screen that says "محمي" while one of them is off is the exact lie this file
 * exists to prevent.
 *
 * Pure on purpose: no Android types, so the rule can be tested without a phone.
 */
enum class ProtectionPart(val label: String) {
    CONSENT("الموافقة على النص"),
    PAIRING("الربط بجهاز الوالد"),
    GUARD("خدمة الحماية"),
    NOTIFICATIONS("إذن الإشعارات"),
    LOCATION("إذن الموقع"),
    ZONE("النطاق الجغرافي"),
    BLOCKING("حجب التطبيقات"),
    BLOCK_ACCESS("صلاحيات الحجب"),
    WATCHDOG("إعادة التشغيل التلقائي"),
}

/**
 * The facts, as the phone can observe them right now.
 *
 * [zoneWanted] is "the parent set a zone", [zoneArmed] is "the system really has it registered".
 * They are separate because a zone that was asked for and never registered is a part that is
 * missing, while a family that never asked for one is not missing anything.
 */
data class ProtectionFacts(
    val consentActive: Boolean = false,
    val paired: Boolean = false,
    val guardOn: Boolean = false,
    val guardRunning: Boolean = false,
    val notificationsAllowed: Boolean = false,
    val locationPermission: Boolean = false,
    val zoneWanted: Boolean = false,
    val zoneArmed: Boolean = false,
    val blocksExist: Boolean = false,
    val blockServiceRunning: Boolean = false,
    val blockPermissionsOk: Boolean = true,
    val watchdogArmed: Boolean = false,
)

/**
 * [protected] is the single answer the screen is allowed to print. [missing] names every part that
 * is not live, in the order they are listed above, so the phone can say what to fix instead of
 * saying "something is wrong".
 */
data class ProtectionReport(val protected: Boolean, val missing: List<ProtectionPart>) {

    /** "محمي" or "مش محمي — ناقص: ..." with no invented parts. */
    val headline: String
        get() = if (protected) "محمي: كل أجزاء الحماية شغالة"
        else "مش محمي — ناقص: " + missing.joinToString("، ") { it.label }
}

object ProtectionCheck {

    fun evaluate(facts: ProtectionFacts): ProtectionReport {
        val missing = ArrayList<ProtectionPart>(4)
        if (!facts.consentActive) missing.add(ProtectionPart.CONSENT)
        if (!facts.paired) missing.add(ProtectionPart.PAIRING)
        if (!facts.guardOn || !facts.guardRunning) missing.add(ProtectionPart.GUARD)
        if (!facts.notificationsAllowed) missing.add(ProtectionPart.NOTIFICATIONS)
        if (!facts.locationPermission) missing.add(ProtectionPart.LOCATION)
        // A zone only counts as a part when one was asked for; a zone that was asked for and is not
        // registered is missing, and that is the case the old screen hid.
        if (facts.zoneWanted && !facts.zoneArmed) missing.add(ProtectionPart.ZONE)
        if (facts.blocksExist) {
            if (!facts.blockServiceRunning) missing.add(ProtectionPart.BLOCKING)
            if (!facts.blockPermissionsOk) missing.add(ProtectionPart.BLOCK_ACCESS)
        }
        if (!facts.watchdogArmed) missing.add(ProtectionPart.WATCHDOG)
        return ProtectionReport(protected = missing.isEmpty(), missing = missing)
    }

    /**
     * Whether a geofence crossing may be reported at all.
     *
     * The bug this replaces: the receiver only checked that the phone was paired, so a phone whose
     * owner had withdrawn consent, or switched protection off, still sent "خرجت من المنطقة الآمنة"
     * with her location attached. A zone alert while protection is off is a report the phone has no
     * permission to make, and the consent text says so in as many words.
     */
    fun zoneAlertsAllowed(consentActive: Boolean, guardOn: Boolean, paired: Boolean): Boolean =
        consentActive && guardOn && paired

    /**
     * Why a capture must not happen, or null when it may.
     *
     * The rule the specification puts first: no visible notification, no photo. Android shows the
     * notification from this app, so if the permission is refused or the channel is switched off
     * there is nothing on screen saying a picture is being taken, and the picture is not taken.
     */
    fun captureBlockedReason(notificationsAllowed: Boolean, channelBlocked: Boolean): String? = when {
        !notificationsAllowed -> "no_notification_permission"
        channelBlocked -> "notification_channel_off"
        else -> null
    }

    /** One line for the phone and for the parent, for each reason a capture was refused. */
    fun captureBlockedText(reason: String): String = when (reason) {
        "no_notification_permission" ->
            "مفيش تصوير: إذن الإشعارات مش ممنوح على الفون، ومفيش تصوير من غير إشعار ظاهر."
        "notification_channel_off" ->
            "مفيش تصوير: إشعارات أمان مقفولة من إعدادات الفون، ومفيش تصوير من غير إشعار ظاهر."
        else -> "مفيش تصوير: $reason"
    }
}

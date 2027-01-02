package com.amaan.parent.data

/**
 * The words for one alert from the child's phone.
 *
 * The child sends a `kind` and a short message written by the phone itself. The message wins when
 * there is one — it is the most specific thing available — and the kind is the fallback for the
 * events the phone sends without a sentence. The list below is the child's real vocabulary; a kind
 * this build does not know is still shown, as a generic alert, never dropped.
 *
 * Pure: the mapping is tested without a phone.
 */
object AlertLogic {

    const val UNKNOWN = "تنبيه جديد من موبايل الابنة"

    fun body(kind: String?, message: String?): String {
        val text = message?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        return when (kind?.trim()?.lowercase()) {
            "zone_exit" -> "خرجت من النطاق المحدد"
            "zone_enter" -> "دخلت النطاق المحدد"
            "zone_set" -> "اتحدد نطاق أمان جديد"
            "zone_cleared" -> "اتشال النطاق الجغرافي"
            "photo_blocked" -> "طلب الصورة اترفض: الكاميرا مقفولة من فونها"
            "photo_declined" -> "رفضت طلب الصورة"
            "capture_blocked" -> "مفيش تصوير: الإشعارات مقفولة على فونها"
            "photo_failed" -> "الصورة اتلقطت بس الرفع فشل"
            "stream_blocked" -> "طلب البث اترفض: البث مقفول من فونها"
            "stream" -> "بث الكاميرا"
            "stream_end" -> "خلص بث الكاميرا"
            "sharing_off" -> "أوقفت المشاركة من فونها"
            "sharing_on" -> "رجّعت المشاركة"
            "permission_missing" -> "إذن ناقص على موبايل الابنة"
            "protection_off" -> "الحماية اتوقفت على فونها"
            "protection_restarted" -> "الحماية كانت واقفة ورجعت شغالة"
            "uninstall_protection_off" -> "حماية الحذف اتلغّت من فونها"
            "protection_level" -> "مستوى الحماية على فونها اتغير"
            "command_refused" -> "أمر اترفض على فونها: مش موقّع منك"
            "block" -> "تطبيق اتحجب على فونها"
            "unblock" -> "تطبيق اتفك حجبه على فونها"
            "block_refused" -> "طلب حجب تطبيق محمي اترفض"
            "block_failed" -> "الحجب فشل على فونها"
            "error" -> "خطأ على فونها"
            "help" -> "قائمة الأوامر"
            else -> UNKNOWN
        }
    }

    /** The notification title: a stop is not the same news as a photo. */
    fun title(kind: String?): String = when (kind?.trim()?.lowercase()) {
        "protection_off", "uninstall_protection_off", "permission_missing" -> "الحماية اتأثرت"
        "protection_restarted" -> "الحماية رجعت"
        "command_refused" -> "أمر اترفض"
        "photo_blocked", "capture_blocked", "stream_blocked", "photo_failed" -> "الكاميرا"
        "zone_exit", "zone_enter" -> "النطاق الجغرافي"
        else -> "تنبيه من موبايل الابنة"
    }
}

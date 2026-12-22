package com.amaan.app

import android.content.Context
import android.content.SharedPreferences

/**
 * The disclosures the monitored phone must read and accept before the app does anything at all.
 * Bump [VERSION] whenever the wording changes: an acceptance of an older version stops counting,
 * so the phone has to read the new text again before the app can switch back on.
 */
object ConsentText {
    const val VERSION = "1.1"

    const val CAMERA =
        "الكاميرا: التطبيق يقدر يفتح كاميرا الجهاز ويصوّر صورة عادية أو سيلفي وقت ما والدك يطلبها من التطبيق بتاعه — وبس. " +
            "مش بيصوّر في أي وقت تاني، وبيظهر إشعار على الشاشة كل مرة يتصوّر فيها، وتقدري تقفلي طلبات الصور من الإعدادات."

    const val STREAM =
        "بث الكاميرا: لو والدك طلب بث، التطبيق بياخد صور متتابعة من الكاميرا الأمامية لمدة ٣٠ ثانية " +
            "(صورة كل ثانيتين تقريبًا) وبيبعتهم له. البث مقفول افتراضيًا، ومش بيشتغل غير لما تتفعّل من الشاشة دي، " +
            "وتقدري تقفليه في أي وقت."

    const val LOCATION =
        "الموقع: التطبيق يبعت موقع الجهاز لوالدك أوتوماتيك كل ٣٠ دقيقة، وده الإعداد الافتراضي. " +
            "المدة تتغير من الإعدادات (مفيش / ١٥ دقيقة / ٣٠ دقيقة / ساعة)، وكمان بيتبعت الموقع لما والدك يطلبه."

    const val REBOOT =
        "إعادة التشغيل: لو الجهاز اتعمله ريستارت، الحماية بترجع تشتغل لوحدها من غير ما حد يفتح التطبيق — " +
            "لو كانت شغالة قبل الريستارت."

    val POINTS: List<String> = listOf(CAMERA, LOCATION, STREAM, REBOOT)

    fun fullText(): String = POINTS.joinToString("\n\n")
}

/** One rule, shared by the screens and the service, so both paths can be unit-tested without Android. */
object ConsentGate {
    fun isActive(accepted: Boolean, acceptedVersion: String, requiredVersion: String = ConsentText.VERSION): Boolean =
        accepted && acceptedVersion == requiredVersion
}

/** Stores the acceptance itself: that it happened, when, and which version of the text was accepted. */
class ConsentStore(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("amaan_consent", Context.MODE_PRIVATE)

    val accepted: Boolean get() = sp.getBoolean("accepted", false)
    val version: String get() = sp.getString("version", "") ?: ""
    val acceptedAt: Long get() = sp.getLong("accepted_at", 0L)

    val isActive: Boolean get() = ConsentGate.isActive(accepted, version)

    fun record(version: String, atMillis: Long) {
        sp.edit().putBoolean("accepted", true).putString("version", version).putLong("accepted_at", atMillis).apply()
    }

    fun clear() {
        sp.edit().putBoolean("accepted", false).putString("version", "").putLong("accepted_at", 0L).apply()
    }
}

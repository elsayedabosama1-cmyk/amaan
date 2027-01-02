package com.amaan.app

import android.content.Context
import android.content.SharedPreferences

/**
 * The disclosures the monitored phone must read and accept before the app does anything at all.
 * Bump [VERSION] whenever the wording changes: an acceptance of an older version stops counting,
 * so the phone has to read the new text again before the app can switch back on.
 *
 * Version 2.0 exists because the old text was smaller than the app: it never mentioned the app list,
 * the device state, app blocking, the geofence crossing, how long anything is kept, or that the
 * server itself sees the photos and the location. Every one of those is something this app really
 * does, so every one of them is now written down here in the same words the screens use.
 */
object ConsentText {
    const val VERSION = "2.0"

    const val LOCATION =
        "الموقع: التطبيق يبعت موقع الجهاز لوالدك أوتوماتيك كل ٣٠ دقيقة، وده الإعداد الافتراضي. " +
            "المدة تتغير من الإعدادات (مفيش / ١٥ دقيقة / ٣٠ دقيقة / ساعة)، وكمان بيتبعت الموقع لما والدك يطلبه."

    const val GEOFENCE =
        "النطاق الجغرافي: لو والدك حدد نطاق حوالين مكان (مثل البيت أو المدرسة)، التطبيق يبعت تنبيه بالساعة والموقع " +
            "لما الجهاز يخرج من النطاق أو يرجع له. التنبيهات دي بتتبعت وقت العبور بس، ومش بتتبعت خالص لو الحماية متوقفة."

    const val STATE =
        "حالة الجهاز: التطبيق يبعت لوالدك نسبة البطارية، وهل الشاشة مقفولة، ونوع الشبكة (واي فاي أو بيانات) — " +
            "مع كل تحديث دوري، ووقت ما يطلبه."

    const val CAMERA =
        "الكاميرا: التطبيق يقدر يفتح كاميرا الجهاز ويصوّر صورة عادية أو سيلفي وقت ما والدك يطلبها من التطبيق بتاعه — وبس. " +
            "مش بيصوّر في أي وقت تاني، وبيظهر إشعار على الشاشة كل مرة يتصوّر فيها، وتقدري تقفلي طلبات الصور من الإعدادات. " +
            "ولو إذن الإشعارات مش ممنوح، التطبيق مش بيصوّر خالص."

    const val STREAM =
        "بث الكاميرا: لو والدك طلب بث، التطبيق بياخد صور متتابعة من الكاميرا الأمامية لمدة ٣٠ ثانية " +
            "(صورة كل ثانيتين تقريبًا) وبيبعتهم له. البث مقفول افتراضيًا، ومش بيشتغل غير لما تتفعّل من الشاشة دي، " +
            "وتقدري تقفليه في أي وقت. ونفس قاعدة الصور: مفيش إشعار ظاهر، مفيش تصوير."

    const val BLOCKING =
        "حجب التطبيقات: لو والدك حجب تطبيق، التطبيق يعرف التطبيق اللي مفتوح في المقدمة (بإذن «الاستخدام») " +
            "ويحط شاشة تغطي التطبيق المحجوب (بإذن «الظهور فوق التطبيقات»). التطبيقات الأساسية زي التليفون والرسايل " +
            "وإعدادات الجهاز وأمان نفسه ما بتتحجبش أبدًا."

    const val APP_LIST =
        "قائمة التطبيقات (اختيارية): لو فعّلتي الخيار ده من الشاشة، التطبيق يبعت لوالدك أسماء التطبيقات المثبتة على الجهاز " +
            "عشان يختار منها اللي يحجبه. الخيار ده مقفول افتراضيًا، ولو قفلتيه مفيش قائمة بتتبعت. " +
            "قائمة التطبيقات ممكن تقول حاجات شخصية عنك، فالقرار قرارك."

    const val RETENTION =
        "مدة الاحتفاظ: الصور بتتشال من السيرفر بعد ما والدك يفتحها أو بعد ٧ أيام، أيهما أسرع. " +
            "الموقع بيتشال أوتوماتيك بعد ٣٠ يوم، والأحداث والتنبيهات بعد ٩٠ يوم، وأوامر الحجب المقفولة بعد ٣٠ يوم — " +
            "كل ده من غير ما حد يعمل حاجة. اللي والدك بيمسحه من تطبيقه بيتشال فورًا، وحساب الأسرة لما يتمسح بيتشال معاه كل حاجة."

    const val WHO_SEES =
        "مين بيشوف البيانات: السيرفر (الريلاي) بيشوف الصور والموقع والتنبيهات وهو بيوصّلها لتطبيق والدك — " +
            "يعني البيانات مش مشفّرة من غير السيرفر، والسيرفر بيقدر يقراها. والدك هو اللي بيشوفها في تطبيقه."

    const val CONTROL =
        "الإيقاف والموافقة: تقدري توقفي الحماية من الشاشة، أو تسحبي الموافقة دي في أي وقت. " +
            "سحب الموافقة بيوقف كل حاجة فورًا: الموقع والنطاق والحجب والتصوير، وبيتبلّغ والدك إن الحماية اتوقفت."

    const val REBOOT =
        "إعادة التشغيل: لو الجهاز اتعمله ريستارت، الحماية بترجع تشتغل لوحدها من غير ما حد يفتح التطبيق — " +
            "لو كانت شغالة قبل الريستارت."

    val POINTS: List<String> = listOf(
        LOCATION, GEOFENCE, STATE, CAMERA, STREAM, BLOCKING, APP_LIST, RETENTION, WHO_SEES, CONTROL, REBOOT,
    )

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

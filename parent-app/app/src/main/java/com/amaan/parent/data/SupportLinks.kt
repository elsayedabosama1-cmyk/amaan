package com.amaan.parent.data

/**
 * كل صفحة عامة بيفتحها التطبيق. مكان واحد، عشان أي رابط يتغيّر يتغيّر مرة واحدة.
 * الصفحات دي منشورة على نفس موقع السياسات اللي بيخدم باقي تطبيقات المطوّر.
 */
object SupportLinks {
    const val POLICIES_BASE = "https://elsayed-app-support.github.io/policies"
    const val PRIVACY = "$POLICIES_BASE/amaan.html"
    const val CHILD_SAFETY = "$POLICIES_BASE/amaan-child-safety.html"
    const val TERMS = "$POLICIES_BASE/policy.html"
    const val LATEST_JSON = "$POLICIES_BASE/latest.json"
    const val SUPPORT_EMAIL = "elsayed.app.support@gmail.com"
    /** المفتاح بتاع التطبيق ده جوه latest.json. */
    const val UPDATE_KEY = "amaan-parent"
}

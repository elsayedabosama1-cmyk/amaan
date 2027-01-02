package com.amaan.app

/**
 * Which relay this build talks to.
 *
 * A release build answers to one address that is compiled in. The child app used to let whoever held
 * the phone retype the relay address, and that single field was enough to turn the whole app into
 * someone else's: point it at another server and that server is "the parent". So the address is a
 * build fact, not a setting, and the field only exists in a debug build where a developer is the one
 * typing it.
 *
 * Pure on purpose: the rule is testable without a phone, and it is the same rule the screen asks
 * before it draws an editable field.
 */
object RelayUrl {

    /** https, a host, an optional path. Nothing else: no other scheme, no credentials, no query. */
    private val SHAPE = Regex("^https://[^/?#@\\s]+(/[^?#\\s]*)?$", RegexOption.IGNORE_CASE)

    /**
     * The address this build uses. In a release build [stored] is ignored completely — not
     * preferred, not "used when it looks valid" — because a value that can be edited is a value an
     * attacker can edit.
     */
    fun pinned(debug: Boolean, buildUrl: String, stored: String?): String {
        val built = buildUrl.trim()
        if (!debug) return built
        val typed = stored?.trim().orEmpty()
        return if (typed.isNotEmpty() && valid(typed)) typed else built
    }

    /** Only a debug build may show the field. */
    fun editable(debug: Boolean): Boolean = debug

    fun valid(url: String): Boolean = SHAPE.matches(url.trim())

    /** Why an address is refused, in the words the debug screen shows. */
    fun refusal(url: String): String? {
        val text = url.trim()
        return when {
            text.isEmpty() -> "اكتب عنوان السيرفر"
            !text.startsWith("https://", ignoreCase = true) -> "العنوان لازم يبدأ بـhttps://"
            text.contains('@') -> "العنوان مش ممكن يحتوي على اسم مستخدم"
            text.contains('?') || text.contains('#') -> "العنوان مش ممكن يحتوي على ? أو #"
            !valid(text) -> "العنوان مش صحيح"
            else -> null
        }
    }
}

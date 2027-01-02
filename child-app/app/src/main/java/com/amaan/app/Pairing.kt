package com.amaan.app

/**
 * Pairing, decided before anything is written down.
 *
 * The old flow asked the child to type an eight-character code and then believed the relay when it
 * answered "paired". Nothing on the phone said who was on the other side: not a name, not a key. That
 * is the shortest path to using this app as a spy tool — talk someone into typing a stranger's code
 * and the stranger is now "the parent", with a camera and a location feed.
 *
 * So a claim only produces a *proposal*: the parent's name and the fingerprint of the parent's key,
 * both of which the child reads on the screen and confirms. Only after that confirmation does the
 * phone store the key that every later command is checked against. If the relay answers without a
 * parent key, there is nothing to confirm and pairing does not happen — a pairing without a key is a
 * pairing with whoever holds the relay.
 *
 * Pure: the decision is testable without a phone.
 */
sealed interface PairStep {
    /** Show the parent's name and key fingerprint on this phone, and wait for a yes. */
    data class Confirm(val parentName: String, val fingerprint: String, val householdId: String, val parentJwk: String) : PairStep

    /** Nothing to confirm: the pairing does not happen and the screen says why. */
    data class Refused(val reason: String) : PairStep
}

object Pairing {

    const val NO_HOUSEHOLD = "no_household"
    const val NO_PARENT_KEY = "no_parent_key"
    const val BAD_PARENT_KEY = "bad_parent_key"

    /** The default name when the relay does not send one; the fingerprint is what matters. */
    const val UNKNOWN_PARENT = "جهاز الوالد"

    /**
     * [parentJwk] is the parent's public key as the relay reports it for this pairing. [parentName]
     * is whatever the parent's app called itself.
     */
    fun plan(householdId: String?, parentName: String?, parentJwk: String?): PairStep {
        val household = householdId?.trim().orEmpty()
        if (household.isEmpty()) return PairStep.Refused(NO_HOUSEHOLD)
        val jwk = parentJwk?.trim().orEmpty()
        if (jwk.isEmpty()) return PairStep.Refused(NO_PARENT_KEY)
        if (!looksLikeP256(jwk)) return PairStep.Refused(BAD_PARENT_KEY)
        val name = parentName?.trim().takeUnless { it.isNullOrEmpty() } ?: UNKNOWN_PARENT
        return PairStep.Confirm(
            parentName = name,
            fingerprint = CommandAuth.fingerprint(jwk),
            householdId = household,
            parentJwk = jwk,
        )
    }

    /** A key that cannot be a P-256 public key is refused here rather than failing later. */
    fun looksLikeP256(jwk: String): Boolean = runCatching {
        val obj = org.json.JSONObject(jwk)
        obj.getString("kty") == "EC" && obj.getString("crv") == "P-256" &&
            CommandAuth.b64uDecode(obj.getString("x")).size == 32 &&
            CommandAuth.b64uDecode(obj.getString("y")).size == 32
    }.getOrDefault(false)

    fun text(reason: String): String = when (reason) {
        NO_HOUSEHOLD -> "الربط ما اكتملش: السيرفر مردش ببيت صالح."
        NO_PARENT_KEY -> "الربط ما اكتملش: السيرفر مبعش مفتاح الوالد، فمفيش حاجة تتأكد إن اللي بيراقب هو والدك."
        BAD_PARENT_KEY -> "الربط ما اكتملش: مفتاح الوالد اللي وصل مش مفتاح صحيح."
        else -> "الربط ما اكتملش: $reason"
    }
}

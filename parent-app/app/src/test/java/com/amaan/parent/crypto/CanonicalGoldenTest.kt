package com.amaan.parent.crypto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the parent's canonical string to the same goldens the child test uses. The two apps keep
 * separate copies of the protocol, so this pair of tests is what keeps them byte-identical.
 */
class CanonicalGoldenTest {

    private val now = 1_766_500_000_000L
    private val device = "dev-child-1"
    private val audience = "amaan-backend-staging.elsayedabosama1.workers.dev"

    // Goldens captured from the PARENT implementation's CommandAuth.canonical() on 2 Jan 2027.
    // Both apps keep their own copy of the protocol; pinning each copy to the same literal is what
    // keeps them identical, and it works without one module seeing the other's classes.
    private val goldenNoPayload =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\n"
    private val goldenBlock =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\npackage=com.whatsapp&until=0"
    private val goldenGeofence =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\nlat=30.0444&lon=31.2357&radius_m=500"
    private val goldenInstagram =
        "amaan-cmd-1\namaan-backend-staging.elsayedabosama1.workers.dev\nc-1\nblock\ndev-child-1\n1766500000000\npackage=com.instagram&until=1766500600000"

    @Test
    fun theCanonicalStringStillMatchesTheGolden() {
        assertEquals(goldenNoPayload, CommandAuth.canonical(audience, "c-1", "block", device, now, null))
        assertEquals(goldenNoPayload, CommandAuth.canonical(audience, "c-1", "block", device, now, JSONObject()))
        assertEquals(
            goldenBlock,
            CommandAuth.canonical(
                audience, "c-1", "block", device, now,
                JSONObject().put("package", "com.whatsapp").put("until", 0L)
            )
        )
        assertEquals(
            goldenGeofence,
            CommandAuth.canonical(
                audience, "c-1", "block", device, now,
                JSONObject().put("lat", 30.0444).put("lon", 31.2357).put("radius_m", 500)
            )
        )
        assertEquals(
            goldenInstagram,
            CommandAuth.canonical(
                audience, "c-1", "block", device, now,
                JSONObject().put("package", "com.instagram").put("until", 1_766_500_600_000L)
            )
        )
    }

    @Test
    fun theAudienceOfARelayUrlIsTheHostWhateverThePathOrSlash() {
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev/"))
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev"))
        assertEquals("amaan-relay.example.workers.dev", CommandAuth.audienceOf("https://amaan-relay.example.workers.dev/x"))
    }
}

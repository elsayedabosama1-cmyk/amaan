package com.amaan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relay address is a build fact in a release build, and only a debug build may retype it.
 *
 * The bug these tests hold down: the child could change the relay address from her own screen, so
 * anyone holding the phone for a minute could point it at their own server and become "the parent".
 */
class RelayUrlTest {

    private val build = "https://amaan-relay.elsayedabosama1.workers.dev"

    @Test
    fun aReleaseBuildIgnoresWhateverIsStored() {
        assertEquals(build, RelayUrl.pinned(debug = false, buildUrl = build, stored = "https://evil.example.com"))
        assertEquals(build, RelayUrl.pinned(debug = false, buildUrl = build, stored = ""))
        assertEquals(build, RelayUrl.pinned(debug = false, buildUrl = build, stored = null))
    }

    @Test
    fun aDebugBuildMayPointSomewhereElseButOnlyAtAValidAddress() {
        assertEquals("https://localhost.example", RelayUrl.pinned(true, build, "https://localhost.example"))
        // An address that is not https is not used, and the build address stays.
        assertEquals(build, RelayUrl.pinned(true, build, "http://plain.example"))
        assertEquals(build, RelayUrl.pinned(true, build, "not a url"))
        assertEquals(build, RelayUrl.pinned(true, build, "  "))
    }

    @Test
    fun onlyADebugBuildMayShowTheField() {
        assertTrue(RelayUrl.editable(debug = true))
        assertFalse(RelayUrl.editable(debug = false))
    }

    @Test
    fun anAddressMustBeHttpsWithAHostAndNothingElse() {
        assertTrue(RelayUrl.valid("https://amaan-relay.example.workers.dev"))
        assertTrue(RelayUrl.valid("https://relay.example.com/amaan"))
        assertFalse(RelayUrl.valid("http://amaan-relay.example"))
        assertFalse(RelayUrl.valid("ftp://amaan-relay.example"))
        assertFalse(RelayUrl.valid("https://"))
        assertFalse(RelayUrl.valid("https://user:pass@relay.example"))
        assertFalse(RelayUrl.valid("https://relay.example/?x=1"))
        assertFalse(RelayUrl.valid("https://relay.example/#frag"))
        assertFalse(RelayUrl.valid("amaan-relay.example"))
        assertFalse(RelayUrl.valid(""))
    }

    @Test
    fun theRefusalSaysWhatIsWrong() {
        assertTrue(RelayUrl.refusal("http://x.example")!!.contains("https"))
        assertTrue(RelayUrl.refusal("https://user@x.example")!!.contains("اسم مستخدم"))
        assertTrue(RelayUrl.refusal("") != null)
        assertTrue(RelayUrl.refusal("https://x.example") == null)
    }
}

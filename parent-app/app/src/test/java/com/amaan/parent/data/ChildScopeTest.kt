package com.amaan.parent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One child's data never answers for another child. */
class ChildScopeTest {

    private val state = RepoState(
        appsByChild = mapOf("a" to listOf(AppEntry("com.a", "A")), "b" to listOf(AppEntry("com.b", "B"))),
        blockCommandsByChild = mapOf("a" to emptyList(), "b" to emptyList()),
        zones = mapOf("a" to ChildZone(30.0, 31.0, 300))
    )

    @Test
    fun appsAndZonesAreAnsweredPerChild() {
        assertEquals(listOf("com.a"), state.appsFor("a").map { it.packageName })
        assertEquals(listOf("com.b"), state.appsFor("b").map { it.packageName })
        assertTrue(state.appsFor("c").isEmpty())
        assertTrue(state.appsFor(null).isEmpty())
        assertEquals(ChildZone(30.0, 31.0, 300), state.zoneFor("a"))
        assertEquals(null, state.zoneFor("b"))
        assertEquals(null, state.zoneFor(null))
    }

    @Test
    fun aZoneMapSurvivesBeingStoredAndReadBack() {
        val zones = mapOf(
            "a" to ChildZone(30.123456, 31.654321, 500),
            "b" to ChildZone(-33.8, 151.2, 150)
        )
        val back = ChildZones.decode(ChildZones.encode(zones))
        assertEquals(zones, back)
    }

    @Test
    fun aBrokenStoredValueIsEmptyNotAGuess() {
        assertTrue(ChildZones.decode(null).isEmpty())
        assertTrue(ChildZones.decode("").isEmpty())
        assertTrue(ChildZones.decode("not json").isEmpty())
        assertTrue(ChildZones.decode("""{"a":{"lon":31.0}}""").isEmpty())
        assertTrue(ChildZones.decode("""{"a":{"lat":"x","lon":"y"}}""").isEmpty())
        assertEquals(300, ChildZones.decode("""{"a":{"lat":30.0,"lon":31.0}}""")["a"]?.radiusM)
    }
}

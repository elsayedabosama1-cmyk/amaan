package com.amaan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The list of commands already carried out.
 *
 * The bug these tests hold down: the list kept the last fifty ids and nothing else, so an id that
 * fell off the end could be run a second time if the relay re-served that old command.
 */
class CommandLedgerTest {

    private val now = 1_766_500_000_000L

    @Test
    fun anIdThatWasRememberedIsRecognised() {
        val entries = CommandLedger.remember(emptyList(), "c-1", now + 60_000L, now)
        assertTrue(CommandLedger.contains(entries, "c-1"))
        assertFalse(CommandLedger.contains(entries, "c-2"))
        assertFalse(CommandLedger.contains(entries, ""))
    }

    @Test
    fun anIdWhoseCommandCouldNoLongerBeValidIsForgotten() {
        val old = CommandLedger.remember(emptyList(), "c-old", now - 10 * 60_000L, now - 20 * 60_000L)
        // Ten minutes after that command expired it can never pass the signature check again, so
        // remembering it is no longer needed and the list can forget it.
        val later = CommandLedger.remember(old, "c-new", now + 60_000L, now)
        assertFalse(CommandLedger.contains(later, "c-old"))
        assertTrue(CommandLedger.contains(later, "c-new"))
    }

    @Test
    fun anIdWithNoExpirySurvivesUntilTheCapPushesItOut() {
        val entries = CommandLedger.remember(emptyList(), "c-no-exp", 0L, now)
        assertTrue(CommandLedger.contains(CommandLedger.prune(entries, now + 30L * 24 * 3600_000L), "c-no-exp"))
    }

    @Test
    fun theListIsCappedAndKeepsTheNewest() {
        var entries = emptyList<DoneEntry>()
        for (i in 1..(CommandLedger.CAP + 20)) {
            entries = CommandLedger.remember(entries, "c-$i", 0L, now)
        }
        assertEquals(CommandLedger.CAP, entries.size)
        assertTrue(CommandLedger.contains(entries, "c-${CommandLedger.CAP + 20}"))
        assertFalse(CommandLedger.contains(entries, "c-1"))
    }

    @Test
    fun theSameIdIsNotStoredTwice() {
        var entries = CommandLedger.remember(emptyList(), "c-1", now + 60_000L, now)
        entries = CommandLedger.remember(entries, "c-1", now + 60_000L, now)
        assertEquals(1, entries.size)
    }

    @Test
    fun theListSurvivesBeingWrittenDown() {
        val entries = listOf(DoneEntry("c-1", now + 60_000L), DoneEntry("c-2", 0L))
        assertEquals(entries, CommandLedger.decode(CommandLedger.encode(entries)))
        assertTrue(CommandLedger.decode(null).isEmpty())
        assertTrue(CommandLedger.decode("").isEmpty())
        assertTrue(CommandLedger.decode("garbage").isEmpty())
    }
}

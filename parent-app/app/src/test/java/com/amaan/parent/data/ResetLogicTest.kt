package com.amaan.parent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResetLogicTest {

    private fun prepared() = ResetRecord(
        phase = ResetPhase.PREPARED,
        oldDeviceId = "old-device",
        oldHouseholdId = "hh-old",
        startedAt = 1000L
    )

    @Test
    fun localWipeIsAllowedOnlyAfterTheRelayProvedTheOldIdentityIsGone() {
        assertFalse(ResetLogic.mayWipeLocal(ResetPhase.IDLE))
        assertFalse(ResetLogic.mayWipeLocal(ResetPhase.PREPARED))
        assertFalse(ResetLogic.mayWipeLocal(ResetPhase.FAILED))
        assertFalse(ResetLogic.mayWipeLocal(ResetPhase.LOCAL_WIPED))
        assertTrue(ResetLogic.mayWipeLocal(ResetPhase.SERVER_CONFIRMED))
    }

    @Test
    fun aFailedStepNeverWipesAndKeepsTheOldIdentity() {
        val afterNetwork = ResetLogic.advance(prepared(), ResetEvent.NetworkFailure, 2000L)
        assertEquals(ResetPhase.PREPARED, afterNetwork.phase)
        assertEquals("old-device", afterNetwork.oldDeviceId)
        assertEquals(1, afterNetwork.attempts)

        val afterRefusal = ResetLogic.advance(prepared(), ResetEvent.RevokeRejected(400, "not_a_child_device"), 2000L)
        assertEquals(ResetPhase.FAILED, afterRefusal.phase)
        assertFalse(ResetLogic.mayWipeLocal(afterRefusal.phase))
        assertEquals("old-device", afterRefusal.oldDeviceId)
    }

    @Test
    fun aStillActiveIdentityIsNotTreatedAsRevoked() {
        val record = ResetLogic.advance(prepared(), ResetEvent.StillActive, 2000L)
        assertEquals(ResetPhase.FAILED, record.phase)
        assertFalse(ResetLogic.mayWipeLocal(record.phase))
    }

    @Test
    fun aWipeBeforeProofIsIgnored() {
        val record = ResetLogic.advance(prepared(), ResetEvent.LocalWiped, 2000L)
        assertEquals(ResetPhase.PREPARED, record.phase)
        assertFalse(ResetLogic.mayWipeLocal(record.phase))
    }

    @Test
    fun theHappyPathRunsInOrder() {
        var record = prepared()
        record = ResetLogic.advance(record, ResetEvent.RevokeAccepted, 2000L)
        assertEquals(ResetPhase.PREPARED, record.phase)
        assertEquals(ResetStep.CONTACT_SERVER, ResetLogic.nextStep(record))

        record = ResetLogic.advance(record, ResetEvent.RevokedProof, 3000L)
        assertEquals(ResetPhase.SERVER_CONFIRMED, record.phase)
        assertEquals(ResetStep.WIPE_LOCAL, ResetLogic.nextStep(record))

        record = ResetLogic.advance(record, ResetEvent.LocalWiped, 4000L)
        assertEquals(ResetPhase.LOCAL_WIPED, record.phase)
        assertEquals(ResetStep.REGISTER, ResetLogic.nextStep(record))

        record = ResetLogic.advance(record, ResetEvent.Registered, 5000L)
        assertEquals(ResetPhase.REGISTERED, record.phase)
        assertEquals(ResetStep.FINISH, ResetLogic.nextStep(record))
    }

    @Test
    fun aResumeAfterTheWipeStartsAtRegisterNotAtTheServerStep() {
        val record = ResetLogic.advance(
            ResetLogic.advance(prepared(), ResetEvent.RevokedProof, 2000L),
            ResetEvent.LocalWiped,
            3000L
        )
        assertEquals(ResetStep.REGISTER, ResetLogic.nextStep(record))
        assertTrue(record.active)
    }

    @Test
    fun aFailedRegistrationStaysOnTheWipedStepAndCanBeRetried() {
        val record = ResetLogic.advance(
            ResetLogic.advance(prepared(), ResetEvent.RevokedProof, 2000L),
            ResetEvent.LocalWiped,
            3000L
        )
        val failed = ResetLogic.advance(record, ResetEvent.RegisterFailed(500, "server_error"), 4000L)
        assertEquals(ResetPhase.LOCAL_WIPED, failed.phase)
        assertEquals(ResetStep.REGISTER, ResetLogic.nextStep(failed))
        assertEquals(1, failed.attempts)
    }

    @Test
    fun refusalsStopAtTheAttemptLimit() {
        var record = prepared()
        repeat(ResetLogic.MAX_ATTEMPTS) {
            record = ResetLogic.advance(record, ResetEvent.NetworkFailure, 2000L)
        }
        assertEquals(ResetStep.REPORT, ResetLogic.nextStep(record))
        assertFalse(ResetLogic.mayWipeLocal(record.phase))
        assertTrue(ResetLogic.blockedMessage(record).isNotBlank())
    }

    @Test
    fun aNewHouseholdMeansTheChildrenMustBePairedAgain() {
        assertTrue(ResetLogic.needsRepair("hh-old", "hh-new"))
        assertFalse(ResetLogic.needsRepair("hh-old", "hh-old"))
        assertFalse(ResetLogic.needsRepair("", "hh-new"))
        val message = ResetLogic.doneMessage(prepared().copy(needsRepair = true))
        assertTrue(message.contains("ربط"))
        assertTrue(ResetLogic.doneMessage(prepared()).contains("نفس الأسرة"))
    }

    @Test
    fun aRecordFromTheFutureIsNotStaleButAnOldOneIs() {
        assertFalse(ResetLogic.isStale(prepared(), 1000L + 60_000L))
        assertTrue(ResetLogic.isStale(prepared(), 1000L + ResetLogic.STALE_AFTER_MS + 1L))
        assertFalse(ResetLogic.isStale(ResetRecord(), 9_999_999L))
    }

    @Test
    fun aRotatedIdentityStillNeedsTheRelaysProofBeforeTheLocalStep() {
        val record = prepared().copy(rotated = true, newDeviceId = "dev-new")
        // The state machine is unchanged by the rotation: no local step without the relay's proof.
        assertFalse(ResetLogic.mayWipeLocal(record.phase))
        val confirmed = ResetLogic.advance(record, ResetEvent.RevokedProof, 2000L)
        assertTrue(ResetLogic.mayWipeLocal(confirmed.phase))
        assertTrue("the record keeps the identity the relay made", confirmed.rotated)
        assertEquals("dev-new", confirmed.newDeviceId)
        // A rotation stays in the same household, so no re-pairing is needed.
        assertFalse(ResetLogic.needsRepair("hh-1", "hh-1"))
    }

    @Test
    fun aRefusedRotationLeavesTheRecordWhereItWas() {
        val record = prepared().copy(rotated = true, newDeviceId = "dev-new")
        val refused = ResetLogic.advance(record, ResetEvent.RevokeRejected(400, "bad_pubkey"), 2000L)
        assertEquals(ResetPhase.FAILED, refused.phase)
        assertFalse(ResetLogic.mayWipeLocal(refused.phase))
        assertTrue(refused.lastError!!.contains("bad_pubkey"))
    }
}

package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The protection section without a phone: how the relay's answer is read, what the parent is told in
 * each state, and that a notification fires once per real change and never for silence alone being
 * described as a removed app.
 */
class ProtectionLogicTest {

    private fun route(): JSONObject = JSONObject(
        """{
             "now": 1766400000000,
             "children": [
               {"device_id":"dev-a","name":"سارة","state":"protected","last_seen":1766399700000,
                "last_location":{"lat":30.05,"lon":31.24,"ts":1766399600000}},
               {"device_id":"dev-b","name":"منى","state":"paused","last_seen":1766392800000},
               {"device_id":"dev-c","state":"stopped"}
             ],
             "alerts": [
               {"id":"prot-1","device_id":"dev-b","state":"paused","from":"protected","ts":1766393000000},
               {"id":"prot-2","device_id":"dev-c","state":"stopped","from":null,"ts":1766390000000}
             ]
           }"""
    )

    @Test
    fun theRouteIsReadAsTheRelayWroteIt() {
        val p = ProtectionLogic.parse(route(), 0L)
        assertEquals(1766400000000L, p.now)
        assertEquals(3, p.children.size)
        assertEquals(ProtectionState.PROTECTED, p.forDevice("dev-a")?.state)
        assertEquals(ProtectionState.PAUSED, p.forDevice("dev-b")?.state)
        assertEquals(30.05, p.forDevice("dev-a")?.lastLat ?: 0.0, 0.0001)
        assertNull(p.forDevice("dev-b")?.lastLat)
        // A device the relay did not name gets a short name, never an invented one.
        assertTrue(p.forDevice("dev-c")?.name?.startsWith("جهاز") == true)
        assertEquals(2, p.alerts.size)
    }

    @Test
    fun anUnknownStateIsNotTreatedAsProtected() {
        assertEquals(ProtectionState.UNKNOWN, ProtectionState.of("weird"))
        assertEquals(ProtectionState.UNKNOWN, ProtectionState.of(null))
        assertEquals(ProtectionState.PAUSED, ProtectionState.of("PAUSED"))
        val empty = ProtectionLogic.parse(null, 123L)
        assertFalse(empty.known)
        assertEquals(ProtectionState.UNKNOWN, empty.worst())
    }

    @Test
    fun silenceIsNeverDescribedAsARemovedApp() {
        assertEquals("الجهاز مش متصل", ProtectionLogic.title(ProtectionState.PAUSED))
        assertEquals("الحماية متوقفة", ProtectionLogic.title(ProtectionState.STOPPED))
        assertEquals("محمي", ProtectionLogic.title(ProtectionState.PROTECTED))
        val paused = ProtectionLogic.detail(ProtectionState.PAUSED)
        assertTrue(paused.contains("مش دليل"))
        assertFalse(paused.contains("حذف التطبيق"))
        assertFalse(ProtectionLogic.detail(ProtectionState.STOPPED).contains("حذف التطبيق"))
    }

    @Test
    fun theWorstChildSetsTheSectionState() {
        val p = ProtectionLogic.parse(route(), 0L)
        assertEquals(ProtectionState.STOPPED, p.worst())
        val pausedOnly = p.copy(children = p.children.filter { it.state != ProtectionState.STOPPED })
        assertEquals(ProtectionState.PAUSED, pausedOnly.worst())
        val protectedOnly = pausedOnly.copy(children = pausedOnly.children.filter { it.state == ProtectionState.PROTECTED })
        assertEquals(ProtectionState.PROTECTED, protectedOnly.worst())
    }

    @Test
    fun theLastContactLineIsHonestAboutWhatIsKnown() {
        val now = 1766400000000L
        assertTrue(ProtectionLogic.lastSeenLine(now - 12 * 60_000L, now).contains("12 دقيقة"))
        assertEquals("مفيش اتصال مسجّل من الجهاز ده", ProtectionLogic.lastSeenLine(0L, now))
    }

    @Test
    fun aTransitionNotifiesOnceAndAStartingPointNeverDoes() {
        val p = ProtectionLogic.parse(route(), 0L)
        val started = p.alerts.first { it.id == "prot-2" }
        assertNull("a first-ever row is not a change", ProtectionLogic.alertText(started, "منى"))
        assertNull(ProtectionLogic.alertTitle(started))

        val changed = p.alerts.first { it.id == "prot-1" }
        val text = ProtectionLogic.alertText(changed, "منى")
        assertTrue(text != null && text.contains("منى"))
        assertEquals("انقطاع الاتصال بجهاز الطفل", ProtectionLogic.alertTitle(changed))

        val returned = ProtectionAlert("prot-3", "dev-b", ProtectionState.PROTECTED, ProtectionState.PAUSED, 1766394000000)
        assertEquals("رجعت الاتصال", ProtectionLogic.alertTitle(returned))

        val sameState = ProtectionAlert("prot-4", "dev-b", ProtectionState.PAUSED, ProtectionState.PAUSED, 1766395000000)
        assertNull(ProtectionLogic.alertText(sameState, "منى"))
        assertNull(ProtectionLogic.alertTitle(sameState))
    }

    @Test
    fun onlyNewTransitionsAreAnnounced() {
        val alerts = listOf(
            ProtectionAlert("a1", "dev-b", ProtectionState.PAUSED, ProtectionState.PROTECTED, 1000L),
            ProtectionAlert("a2", "dev-b", ProtectionState.PROTECTED, ProtectionState.PAUSED, 2000L),
            ProtectionAlert("a3", "dev-c", ProtectionState.STOPPED, null, 3000L)
        )
        assertEquals(listOf("a1", "a2"), ProtectionLogic.newAlerts(alerts, 0L).map { it.id })
        assertEquals(listOf("a2"), ProtectionLogic.newAlerts(alerts, 1000L).map { it.id })
        assertTrue(ProtectionLogic.newAlerts(alerts, 3000L).isEmpty())
    }

    @Test
    fun theAgeIsSpokenTheWayAParentWouldSayIt() {
        val now = 1766400000000L
        assertEquals("دلوقتي", ProtectionLogic.ago(now - 10_000L, now))
        assertEquals("قبل 5 دقيقة", ProtectionLogic.ago(now - 5 * 60_000L, now))
        assertEquals("قبل 3 ساعة", ProtectionLogic.ago(now - 3 * 3_600_000L, now))
        assertEquals("قبل 2 يوم", ProtectionLogic.ago(now - 2 * 86_400_000L, now))
        assertEquals("—", ProtectionLogic.ago(0L, now))
    }

    @Test
    fun anOldAnswerIsNeverShownAsTheCurrentState() {
        val now = 1766400000000L
        assertFalse(ProtectionLogic.stale(now - 30_000L, now))
        assertTrue(ProtectionLogic.stale(now - 10 * 60_000L, now))
        assertTrue("a state that never arrived is not fresh", ProtectionLogic.stale(0L, now))
        assertTrue(ProtectionLogic.staleTitle(ProtectionState.PROTECTED).contains("آخر حالة معروفة"))
        assertTrue(ProtectionLogic.staleDetail(now - 10 * 60_000L, now).contains("مش لحظية"))
    }

    @Test
    fun theStepsMatchTheStateAndProtectedHasNone() {
        assertTrue(ProtectionLogic.instructions(ProtectionState.PROTECTED).isEmpty())
        assertTrue(ProtectionLogic.instructions(ProtectionState.PAUSED).size >= 3)
        assertTrue(ProtectionLogic.instructions(ProtectionState.STOPPED).any { it.contains("ثبّته تاني") })
    }

    /* ------------------------------------------------------------ relinking (§6) */

    @Test
    fun aRelinkingDeviceCarriesItsOpenRequest() {
        val p = ProtectionLogic.parse(
            JSONObject(
                """{"now": 1766400000000, "children": [{
                     "device_id": "dev-a", "name": "سارة", "state": "relinking",
                     "last_seen": 1766390000000,
                     "relink": {"id": "rel-1", "status": "waiting", "since": 1766395000000,
                                "expires_at": 1766481400000, "claimed_at": 0,
                                "new_device_name": null, "same_key": null}
                   }], "alerts": []}"""
            ),
            0L
        )
        val child = p.forDevice("dev-a")!!
        assertEquals(ProtectionState.RELINKING, child.state)
        assertEquals("rel-1", child.relink?.id)
        assertEquals(RelinkStatus.WAITING, child.relink?.status)
    }

    @Test
    fun aDeviceWithNoRelinkHasNone() {
        val p = ProtectionLogic.parse(
            JSONObject(
                """{"now": 1, "children": [{"device_id": "dev-a", "state": "protected", "relink": null}], "alerts": []}"""
            ),
            0L
        )
        assertNull(p.forDevice("dev-a")?.relink)
    }

    @Test
    fun relinkingOutranksPausedButNeverStopped() {
        fun child(id: String, state: ProtectionState) = ProtectionChild(
            deviceId = id, name = id, state = state,
            lastSeenAt = 0L, lastLat = null, lastLon = null, lastLocationAt = 0L
        )
        val relinking = Protection(1L, listOf(child("a", ProtectionState.RELINKING)), emptyList())
        assertEquals(ProtectionState.RELINKING, relinking.worst())

        val withPaused = Protection(
            1L,
            listOf(child("a", ProtectionState.RELINKING), child("b", ProtectionState.PAUSED)),
            emptyList()
        )
        assertEquals(ProtectionState.RELINKING, withPaused.worst())

        val withStopped = Protection(
            1L,
            listOf(child("a", ProtectionState.RELINKING), child("b", ProtectionState.STOPPED)),
            emptyList()
        )
        assertEquals(ProtectionState.STOPPED, withStopped.worst())
    }

    @Test
    fun theRelinkStateSaysWhatToDoAndIsNeverAnnounced() {
        assertEquals("في انتظار إعادة الربط", ProtectionLogic.title(ProtectionState.RELINKING))
        assertTrue(ProtectionLogic.instructions(ProtectionState.RELINKING).any { it.contains("الكود") })
        // The parent asked for the relink: telling them what they just did is noise. The claim that
        // arrives later has its own notification.
        val alert = ProtectionAlert(
            id = "p1", deviceId = "dev-a",
            state = ProtectionState.RELINKING, from = ProtectionState.STOPPED, ts = 1L
        )
        assertNull(ProtectionLogic.alertText(alert, "سارة"))
        assertNull(ProtectionLogic.alertTitle(alert))
    }
}

package com.amaan.parent.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Blocking without a phone: the shapes the contract defines, the duration arithmetic, and the rule
 * that a block which is not in force is never shown as if it were.
 */
class BlockLogicTest {

    private val now = 1766556000000L

    @Test
    fun theAppListIsReadAsThePhoneReportedIt() {
        val json = JSONObject(
            """{"device_id":"dev-a","updated_at":1766550000000,
                "apps":[
                  {"package":"com.whatsapp","label":"WhatsApp"},
                  {"package":"com.instagram.android"},
                  {"package":""},
                  {"package":"com.whatsapp","label":"WhatsApp"}
                ]}"""
        )
        val apps = BlockLogic.parseApps(json)
        assertEquals(2, apps.size)
        assertEquals("WhatsApp", apps.first { it.packageName == "com.whatsapp" }.label)
        // No label means the package name is shown, never an invented one.
        assertEquals("com.instagram.android", apps.first { it.packageName == "com.instagram.android" }.label)
        assertTrue(BlockLogic.parseApps(null).isEmpty())
    }

    @Test
    fun commandsCarryTheirStateAndTheirEndTime() {
        val json = JSONObject(
            """{"commands":[
                 {"id":"cmd-1","type":"block","package":"com.whatsapp","label":"WhatsApp",
                  "until":1766559600000,"state":"active","created_at":1766556000000},
                 {"id":"cmd-2","type":"block","package":"com.instagram.android","until":null,
                  "state":"pending","created_at":1766555000000},
                 {"id":"cmd-3","type":"unblock","package":"com.whatsapp","state":"executed","created_at":1766554000000}
               ]}"""
        )
        val commands = BlockLogic.parseCommands(json)
        assertEquals(3, commands.size)
        assertEquals(BlockState.ACTIVE, commands.first { it.id == "cmd-1" }.state)
        assertNull(commands.first { it.id == "cmd-2" }.until)
        assertEquals(1766559600000L, commands.first { it.id == "cmd-1" }.until)
    }

    @Test
    fun aBlockIsOnlyInForceUntilItsTimeIsUp() {
        val active = BlockCommand("c1", "block", "com.whatsapp", null, now + 60_000L, BlockState.ACTIVE, null, now, now, now)
        val timedOut = BlockCommand("c2", "block", "com.tiktok", null, now - 120_000L, BlockState.ACTIVE, null, now, now, now)
        val open = BlockCommand("c3", "block", "com.instagram.android", null, null, BlockState.ACTIVE, null, now, now, now)
        val list = listOf(active, timedOut, open)

        assertEquals("c1", BlockLogic.activeBlock(list, "com.whatsapp", now)?.id)
        // The stored row still says active, but its time is up: it is not in force.
        assertNull(BlockLogic.activeBlock(list, "com.tiktok", now))
        assertEquals("c3", BlockLogic.activeBlock(list, "com.instagram.android", now)?.id)
        assertNull(BlockLogic.activeBlock(list, "com.unknown", now))
    }

    @Test
    fun aDurationIsAlwaysInTheFutureAndZeroMeansUntilCancelled() {
        assertEquals(now + 30 * 60_000L, BlockLogic.untilFor(30, now))
        assertEquals(now + 24 * 60 * 60_000L, BlockLogic.untilFor(1440, now))
        assertNull(BlockLogic.untilFor(null, now))
    }

    @Test
    fun theCommandBodyIsTheContractShape() {
        val block = BlockLogic.blockBody("dev-child", "com.whatsapp", now + 3_600_000L)
        assertEquals("dev-child", block.getString("device_id"))
        assertEquals("block", block.getString("type"))
        val payload = block.getJSONObject("payload")
        assertEquals("com.whatsapp", payload.getString("package"))
        assertEquals(now + 3_600_000L, payload.getLong("until"))

        val open = BlockLogic.blockBody("dev-child", "com.whatsapp", null)
        assertTrue("an open block sends until: null", open.getJSONObject("payload").isNull("until"))

        val unblock = BlockLogic.unblockBody("dev-child", "com.whatsapp")
        assertEquals("unblock", unblock.getString("type"))
        assertEquals("com.whatsapp", unblock.getJSONObject("payload").getString("package"))
        assertTrue("unblock carries no until", !unblock.getJSONObject("payload").has("until"))
    }

    @Test
    fun everyStateIsSaidInWordsTheParentCanActOn() {
        val pending = BlockCommand("c1", "block", "p", null, null, BlockState.PENDING, null, now, now, 0)
        val failed = BlockCommand("c2", "block", "q", null, null, BlockState.FAILED, "permission_missing", now, now, 0)
        val expired = BlockCommand("c3", "block", "r", null, now - 1000L, BlockState.EXPIRED, null, now, now, now)

        // A queued command is not a block: the phone has not received it yet.
        assertTrue("pending is not blocking", !BlockState.PENDING.blocking)
        assertTrue(BlockState.RECEIVED.blocking && BlockState.ACTIVE.blocking)
        assertNull(BlockLogic.activeBlock(listOf(pending), "p", now))
        assertTrue(BlockLogic.stateLabel(listOf(pending), "p", now).contains("في الطريق"))
        assertTrue(BlockLogic.stateLabel(listOf(failed), "q", now).contains("صلاحية الاستخدام"))
        assertEquals("الحجب خلص", BlockLogic.stateLabel(listOf(expired), "r", now))
        assertEquals("مش محجوب", BlockLogic.stateLabel(emptyList(), "p", now))
    }

    @Test
    fun theRefusalReasonsAreTranslatedAndUnknownOnesPassThrough() {
        assertEquals("التطبيق مش متثبت على الموبايل", BlockLogic.reasonLabel("app_uninstalled"))
        assertEquals("التطبيق ده محمي ومينفعش يتحجب", BlockLogic.reasonLabel("protected_package"))
        assertEquals("something_new", BlockLogic.reasonLabel("something_new"))
    }

    @Test
    fun searchFindsByLabelOrPackageAndNeverInvents() {
        val apps = listOf(AppEntry("com.whatsapp", "WhatsApp"), AppEntry("com.tiktok", "TikTok"))
        assertEquals(2, BlockLogic.searchable(apps, "").size)
        assertEquals(1, BlockLogic.searchable(apps, "whats").size)
        assertEquals(1, BlockLogic.searchable(apps, "tiktok").size)
        assertTrue(BlockLogic.searchable(apps, "facebook").isEmpty())
    }

    @Test
    fun theRemainingTimeIsSpokenNotComputed() {
        assertEquals("30 دقيقة", BlockLogic.remaining(now + 30 * 60_000L, now))
        assertEquals("2 ساعة", BlockLogic.remaining(now + 2 * 3_600_000L, now))
        assertEquals("لحد ما تلغيه", BlockLogic.remaining(null, now))
        assertEquals("خلص", BlockLogic.remaining(now - 1L, now))
    }
}

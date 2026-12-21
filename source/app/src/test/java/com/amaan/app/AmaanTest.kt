package com.amaan.app

import org.junit.Assert.*
import org.junit.Test

class AmaanTest {
    @Test fun routesStatus() {
        assertEquals(Command.Status, Router.route("حالة الموبايل"))
        assertEquals(Command.Status, Router.route("البطارية كام"))
    }

    @Test fun routesLocation() {
        assertEquals(Command.Location, Router.route("فين"))
        assertEquals(Command.Location, Router.route("ابنتي فين دلوقتي"))
    }

    @Test fun routesPhoto() {
        assertEquals(Command.Photo(false), Router.route("صورة"))
        assertEquals(Command.Photo(true), Router.route("صورة قدام"))
        assertEquals(Command.Photo(true), Router.route("سيلفي"))
    }

    @Test fun routesZone() {
        assertEquals(Command.SetZone(0.0, 0.0, 500f), Router.route("حدد نطاق 500"))
        assertEquals(Command.SetZone(0.0, 0.0, 500f), Router.route("حدد نطاق"))
        assertEquals(Command.ClearZone, Router.route("الغاء النطاق"))
    }

    @Test fun unknownIsHelp() {
        assertEquals(Command.Help, Router.route("إزيك"))
        assertEquals(Command.Help, Router.route(""))
    }

    @Test fun digitsFoldArabicIndic() {
        assertEquals("/pair 123456", Router.digitsFold("/pair ١٢٣٤٥٦"))
        assertEquals("/pair 123456", Router.digitsFold("/pair ۱۲۳۴۵۶"))
        assertEquals("/pair 123456", Router.digitsFold("/pair 123456"))
    }

    @Test fun statusFormatting() {
        val s = Status(batteryPct = 80, charging = true, locked = false, network = "واي فاي")
        val text = DeviceStatus.format("سارة", s)
        assertTrue(text.contains("80%"))
        assertTrue(text.contains("بيشحن"))
        assertTrue(text.contains("مفتوحة"))
        assertTrue(text.contains("واي فاي"))
    }
}

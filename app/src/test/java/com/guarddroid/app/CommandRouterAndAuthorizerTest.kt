package com.guarddroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandRouterAndAuthorizerTest {

    @Test
    fun parseRejectsShortOrMissingCode() {
        assertEquals(Command.NONE, CommandRouter.parse("abc RING", "abc"))
        assertEquals(Command.NONE, CommandRouter.parse("hello world", "FALCON77"))
        assertEquals(Command.NONE, CommandRouter.parse("myFALCON77x RING", "FALCON77"))
    }

    @Test
    fun parseMatchesAllCommands() {
        assertEquals(Command.LOCATE, CommandRouter.parse("FALCON77", "FALCON77"))
        assertEquals(Command.LOCATE, CommandRouter.parse("falcon77", "FALCON77"))
        assertEquals(Command.TRACK, CommandRouter.parse("FALCON77 TRACK", "FALCON77"))
        assertEquals(Command.TRACK_STOP, CommandRouter.parse("FALCON77 TRACK STOP", "FALCON77"))
        assertEquals(Command.TRACK_STOP, CommandRouter.parse("FALCON77 STOP TRACK", "FALCON77"))
        assertEquals(Command.WIFI_ON, CommandRouter.parse("FALCON77 WIFI ON", "FALCON77"))
        assertEquals(Command.WIFI_OFF, CommandRouter.parse("FALCON77 WIFI OFF", "FALCON77"))
        assertEquals(Command.DATA_ON, CommandRouter.parse("FALCON77 DATA ON", "FALCON77"))
        assertEquals(Command.DATA_OFF, CommandRouter.parse("FALCON77 DATA OFF", "FALCON77"))
        assertEquals(Command.LOC_ON, CommandRouter.parse("FALCON77 LOC ON", "FALCON77"))
        assertEquals(Command.LOC_ON, CommandRouter.parse("FALCON77 GPS ON", "FALCON77"))
        assertEquals(Command.LOC_OFF, CommandRouter.parse("FALCON77 LOC OFF", "FALCON77"))
        assertEquals(Command.WAKE, CommandRouter.parse("FALCON77 WAKE", "FALCON77"))
        assertEquals(Command.WAKE, CommandRouter.parse("FALCON77 ALL ON", "FALCON77"))
        assertEquals(Command.WAKE, CommandRouter.parse("FALCON77 4821 WAKE", "FALCON77"))
        assertEquals(Command.AIRPLANE_OFF, CommandRouter.parse("FALCON77 AIRPLANE OFF", "FALCON77"))
        assertEquals(Command.AIRPLANE_OFF, CommandRouter.parse("FALCON77 PESAWAT OFF", "FALCON77"))
        assertEquals(Command.RING, CommandRouter.parse("FALCON77 RING", "FALCON77"))
        assertEquals(Command.FLASH, CommandRouter.parse("FALCON77 FLASH", "FALCON77"))
        assertEquals(Command.FLASH, CommandRouter.parse("FALCON77 SENTER", "FALCON77"))
        assertEquals(Command.MSG, CommandRouter.parse("FALCON77 MSG HP ini hilang", "FALCON77"))
        assertEquals(Command.MSG, CommandRouter.parse("FALCON77 PESAN Hubungi saya", "FALCON77"))
        assertEquals(Command.STOP, CommandRouter.parse("FALCON77 STOP", "FALCON77"))
        assertEquals(Command.LOCK, CommandRouter.parse("FALCON77 LOCK", "FALCON77"))
        assertEquals(Command.STATUS, CommandRouter.parse("FALCON77 STATUS", "FALCON77"))
        assertEquals(Command.HELP, CommandRouter.parse("FALCON77 HELP", "FALCON77"))
    }

    @Test
    fun extractMessageStripsCodePinAndKeyword() {
        assertEquals(
            "HP ini hilang, hubungi 0812",
            CommandRouter.extractMessage("GARUDA947 4821 MSG HP ini hilang, hubungi 0812", "GARUDA947", "4821"),
        )
        assertEquals(
            "Tolong kembalikan",
            CommandRouter.extractMessage("GARUDA947 PESAN Tolong kembalikan", "GARUDA947"),
        )
    }

    @Test
    fun parseWithPinTokenStillRoutesCorrectly() {
        assertEquals(Command.TRACK, CommandRouter.parse("FALCON77 4821 TRACK", "FALCON77"))
        assertEquals(Command.TRACK_STOP, CommandRouter.parse("FALCON77 4821 TRACK STOP", "FALCON77"))
        assertEquals(Command.LOCATE, CommandRouter.parse("FALCON77 4821", "FALCON77"))
        assertTrue(CommandRouter.hasToken("FALCON77 4821 TRACK", "4821"))
        assertFalse(CommandRouter.hasToken("FALCON77 948210 TRACK", "4821"))
    }

    @Test
    fun sameNumberMatchesIndonesianAndInternationalFormats() {
        assertTrue(Authorizer.sameNumber("+62 812-3456-7890", "081234567890"))
        assertTrue(Authorizer.sameNumber("+6281234567890", "6281234567890"))
        assertFalse(Authorizer.sameNumber("+6281234567890", "+6281299999999"))
    }

    @Test
    fun geoParserExtractsCoordinatesAndComputesDistance() {
        val sms = "Peta: https://maps.google.com/?q=-6.175392,106.827153\nArah: https://maps.google.com/maps?daddr=-6.175392,106.827153"
        val c = GeoParser.extract(sms)
        assertNotNull(c)
        assertEquals(-6.175392, c!!.lat, 0.0001)
        assertEquals(106.827153, c.lon, 0.0001)

        assertNull(GeoParser.extract("Tidak ada koordinat di sini"))

        // Monas to Bundaran HI (~2.2 km south)
        val monas = GeoParser.Coord(-6.175392, 106.827153)
        val hi = GeoParser.Coord(-6.195026, 106.823051)
        val dist = GeoParser.distanceMeters(monas, hi)
        assertTrue("Expected ~2.2km, got $dist", dist in 1900.0..2500.0)
        assertEquals("Selatan", GeoParser.compassDirection(monas, hi))
        assertEquals("google.navigation:q=-6.175392,106.827153&mode=l", GeoParser.googleNavigationUri(monas, "l"))
    }
}

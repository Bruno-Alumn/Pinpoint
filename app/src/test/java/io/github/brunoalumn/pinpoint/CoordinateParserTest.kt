package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.CoordinateParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinateParserTest {
    private fun check(input: String, lat: Double, lng: Double, tolerance: Double = 1e-9) {
        val p = CoordinateParser.parse(input)
        assertNotNull("Not parsed: $input", p)
        assertEquals(input, lat, p!!.latLng.lat, tolerance)
        assertEquals(input, lng, p.latLng.lng, tolerance)
    }

    private fun rejects(vararg inputs: String) = inputs.forEach { assertNull("Should be rejected: $it", CoordinateParser.parse(it)) }

    @Test fun `decimal pairs`() {
        check("40.4168, -3.7038", 40.4168, -3.7038)
        check("40.4168,-3.7038", 40.4168, -3.7038)
        check("  40.4168   -3.7038 ", 40.4168, -3.7038)
        check("(40.4168; -3.7038)", 40.4168, -3.7038)
        check("+40.4168, +3.7038", 40.4168, 3.7038)
        check("40, -3", 40.0, -3.0)
        check("40.4168, \u22123.7038", 40.4168, -3.7038)
    }

    @Test fun `decimal commas`() {
        check("40,4168; -3,7038", 40.4168, -3.7038)
        check("40,4168 -3,7038", 40.4168, -3.7038)
        check("40,4168, -3,7038", 40.4168, -3.7038)
    }

    @Test fun `limits are inclusive`() {
        check("90, 180", 90.0, 180.0)
        check("-90, -180", -90.0, -180.0)
        check("0, 0", 0.0, 0.0)
    }

    @Test fun `out of range is rejected`() = rejects(
        "90.0001, 0", "-91, 10", "40, 180.5", "0, -181", "geo:95,10", "100°0'0\"N 3°0'0\"W",
        "https://www.google.com/maps/@95.0,10.0,15z",
    )

    @Test fun `degrees minutes seconds`() {
        val lat = 40 + 25 / 60.0 + 0.5 / 3600
        val lng = -(3 + 42 / 60.0 + 13.7 / 3600)
        check("40°25'00.5\"N 3°42'13.7\"W", lat, lng)
        check("40°25′00.5″ N, 3°42′13.7″ W", lat, lng)
        check("40° 25' 0.5'' N 3° 42' 13.7'' W", lat, lng)
        check("N 40°25'00.5\" W 3°42'13.7\"", lat, lng)
        check("3°42'13.7\"W 40°25'00.5\"N", lat, lng)
        check("40 25 0.5 N, 3 42 13.7 W", lat, lng)
        check("40°25'00.5\", -3°42'13.7\"", lat, lng)
        check("40º25'00.5\"N 3º42'13.7\"O", lat, lng)
    }

    @Test fun `degrees and decimal minutes`() {
        check("40°25.008'N 3°42.228'W", 40 + 25.008 / 60, -(3 + 42.228 / 60))
        check("40.4168N 3.7038W", 40.4168, -3.7038)
        check("40.4168° N, 3.7038° W", 40.4168, -3.7038)
        check("33.8568° S, 151.2153° E", -33.8568, 151.2153)
    }

    @Test fun `bad degrees are rejected`() = rejects(
        "40°60'0\"N 3°0'0\"W", "40°10'60\"N 3°0'0\"W", "40°N 41°N", "3°W 4°E", "40°25'N", "-40°N 3°W", "40 N 3 W 5 E",
    )

    @Test fun `text that is not a location is rejected`() = rejects(
        "", "   ", "Madrid", "40.4168", "12 34", "221 Baker Street", "1.2.3, 4", "40.4168, -3.7038, 12", "abc, def", "NaN, NaN", ",",
    )

    @Test fun `geo uris`() {
        check("geo:40.4168,-3.7038", 40.4168, -3.7038)
        check("geo:40.4168,-3.7038?z=15", 40.4168, -3.7038)
        check("geo:40.4168,-3.7038,650;u=35", 40.4168, -3.7038)
        check("GEO:40.4168,-3.7038", 40.4168, -3.7038)
        val p = CoordinateParser.parse("geo:0,0?q=40.4168,-3.7038(Puerta+del+Sol)")!!
        assertEquals(40.4168, p.latLng.lat, 1e-9)
        assertEquals("Puerta del Sol", p.label)
    }

    @Test fun `geo uri with only a query has no coordinates`() {
        val uri = "geo:0,0?q=Plaza%20Mayor%2C%20Madrid"
        assertNull(CoordinateParser.parse(uri))
        assertEquals("Plaza Mayor, Madrid", CoordinateParser.queryText(uri))
    }

    @Test fun `google maps links`() {
        check("https://www.google.com/maps/@40.4168,-3.7038,15z", 40.4168, -3.7038)
        check("https://maps.google.com/?q=40.4168,-3.7038", 40.4168, -3.7038)
        check("https://maps.google.com/maps?q=loc:40.4168,-3.7038&z=17", 40.4168, -3.7038)
        check("https://www.google.com/maps/search/?api=1&query=40.4168%2C-3.7038", 40.4168, -3.7038)
        check("https://www.google.com/maps/dir/?api=1&destination=40.4168,-3.7038", 40.4168, -3.7038)
        check("https://www.google.com/maps/search/40.4168,+-3.7038?entry=tts", 40.4168, -3.7038)
        check("https://www.google.com/maps/place/40.4168,-3.7038", 40.4168, -3.7038)
        check("https://maps.google.com/?ll=40.4168,-3.7038&z=12", 40.4168, -3.7038)
    }

    @Test fun `the pin wins over the camera position`() {
        val p = CoordinateParser.parse(
            "https://www.google.com/maps/place/Museo+del+Prado/@40.4200,-3.7000,17z/data=!3m1!4b1!4m6!3m5!1s0xd42:0x1!8m2!3d40.4137818!4d-3.6921271!16s",
        )!!
        assertEquals(40.4137818, p.latLng.lat, 1e-9)
        assertEquals(-3.6921271, p.latLng.lng, 1e-9)
        assertEquals("Museo del Prado", p.label)
    }

    @Test fun `place links written in degrees`() {
        check(
            "https://www.google.com/maps/place/40%C2%B025'00.5%22N+3%C2%B042'13.7%22W/",
            40 + 25 / 60.0 + 0.5 / 3600, -(3 + 42 / 60.0 + 13.7 / 3600),
        )
    }

    @Test fun `consent pages are unwrapped`() {
        check("https://consent.google.com/m?continue=https://www.google.com/maps/@40.4168,-3.7038,15z&gl=ES", 40.4168, -3.7038)
    }

    @Test fun `other map links`() {
        check("https://www.openstreetmap.org/#map=15/40.4168/-3.7038", 40.4168, -3.7038)
        check("https://www.openstreetmap.org/?mlat=40.4168&mlon=-3.7038#map=15/1/2", 40.4168, -3.7038)
        check("https://maps.apple.com/?ll=40.4168,-3.7038&q=Sol", 40.4168, -3.7038)
    }

    @Test fun `links without coordinates are rejected`() {
        rejects("https://maps.app.goo.gl/AbCdEf123", "https://example.com/", "https://www.google.com/maps/place/Madrid/")
        assertEquals("Madrid", CoordinateParser.queryText("https://www.google.com/maps/place/Madrid/"))
    }

    @Test fun `broken percent encoding does not crash`() {
        assertNull(CoordinateParser.parse("https://maps.google.com/?q=%E0%A4%A"))
    }

    @Test fun `locations inside shared text`() {
        val link = CoordinateParser.find("Meet here\nhttps://www.google.com/maps/@40.4168,-3.7038,15z")!!
        assertEquals(40.4168, link.latLng.lat, 1e-9)
        val plain = CoordinateParser.find("We are at 40.41680, -3.70380 by the fountain")!!
        assertEquals(-3.7038, plain.latLng.lng, 1e-9)
        assertNull(CoordinateParser.find("Call me at 10, or 11"))
        assertEquals("https://maps.app.goo.gl/AbC", CoordinateParser.firstUrl("Look: https://maps.app.goo.gl/AbC."))
    }
}

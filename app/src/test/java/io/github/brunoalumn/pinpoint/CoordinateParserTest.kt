package io.github.brunoalumn.pinpoint

import java.util.Locale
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

    @Test fun `integer fractions are rejected while decimal slashes and labeled pairs parse`() {
        rejects("12/25", "3/4", "20/04")
        check("40.4168 / -3.7038", 40.4168, -3.7038)
        check("loc:40.4168,-3.7038", 40.4168, -3.7038)
        check("lat: 40.4168, lon: -3.7038", 40.4168, -3.7038)
        check("lat=40.4168, lng=-3.7038", 40.4168, -3.7038)
        check("latitude: 40.4168; longitude: -3.7038", 40.4168, -3.7038)
        check("lon: -3.7038, lat: 40.4168", 40.4168, -3.7038)
        check("""{"lat": 40.4168, "lng": -3.7038}""", 40.4168, -3.7038)
    }

    @Test fun `dms preserves missing-minute slots, mixed hemispheres, slashes and rejects malformed tokens`() {
        check("40° 30\" N 3° 15\" W", 40 + 30 / 3600.0, -(3 + 15 / 3600.0))
        check("40° 30\", -3° 15\"", 40 + 30 / 3600.0, -(3 + 15 / 3600.0))
        check("40°25'00\"N / 3°42'14\"W", 40 + 25 / 60.0, -(3 + 42 / 60.0 + 14 / 3600.0))
        check("N40°25'00\" 3°42'14\"W", 40 + 25 / 60.0, -(3 + 42 / 60.0 + 14 / 3600.0))
        check("N40°25'00\" / 3°42'14\"W", 40 + 25 / 60.0, -(3 + 42 / 60.0 + 14 / 3600.0))
        rejects(
            "1.2.3 N 4.5.6 W",
            "40..5N 3W",
            "40.5° 25' N 3° W",
            "40° 25.5' 10\" N 3° W",
            "40°25'10\"5 N 3° W",
        )
    }

    @Test fun `bing, here, waze, generic lat-lon and dms query links parse`() {
        check("https://www.bing.com/maps?cp=40.4168~-3.7038&lvl=15", 40.4168, -3.7038)
        val bingPin = CoordinateParser.parse("https://www.bing.com/maps?sp=point.40.4168_-3.7038_Puerta%20del%20Sol&cp=1.0~2.0")!!
        assertEquals(40.4168, bingPin.latLng.lat, 1e-9)
        assertEquals(-3.7038, bingPin.latLng.lng, 1e-9)
        assertEquals("Puerta del Sol", bingPin.label)

        check("https://wego.here.com/?map=40.4168,-3.7038,15,normal", 40.4168, -3.7038)
        check("https://share.here.com/l/40.4168,-3.7038,Puerta+del+Sol", 40.4168, -3.7038)
        check("https://www.waze.com/live-map/directions?to=ll.40.4168%2C-3.7038", 40.4168, -3.7038)
        check("https://www.openstreetmap.org/?lat=40.4168&lon=-3.7038&zoom=15", 40.4168, -3.7038)
        check("https://example.org/map?lat=40.4168&lng=-3.7038", 40.4168, -3.7038)

        val dmsLat = 40 + 25 / 60.0 + 0.5 / 3600
        val dmsLng = -(3 + 42 / 60.0 + 13.7 / 3600)
        check("geo:0,0?q=40%C2%B025'00.5%22N+3%C2%B042'13.7%22W", dmsLat, dmsLng)
        check("https://maps.google.com/?q=40%C2%B025'00.5%22N+3%C2%B042'13.7%22W", dmsLat, dmsLng)

        assertEquals("Museo del Prado", CoordinateParser.queryText("https://maps.apple.com/place?name=Museo+del+Prado"))
        assertEquals("Museo del Prado", CoordinateParser.queryText("https://www.google.com/maps/search/Museo+del+Prado/"))
    }

    @Test fun `find skips invalid earlier pairs, handles unicode minus, embedded labeled and embedded dms`() {
        val skipped = CoordinateParser.find("v99.123, 200.456 — actually meet at 40.4168, \u22123.7038 please")!!
        assertEquals(40.4168, skipped.latLng.lat, 1e-9)
        assertEquals(-3.7038, skipped.latLng.lng, 1e-9)

        val labeled = CoordinateParser.find("Drop pin at lon: -3.7038, lat: 40.4168.")!!
        assertEquals(40.4168, labeled.latLng.lat, 1e-9)
        assertEquals(-3.7038, labeled.latLng.lng, 1e-9)

        val dmsSuffix = CoordinateParser.find("Landmark is at 40°25'00.5\"N 3°42'13.7\"W near the square.")!!
        assertEquals(40 + 25 / 60.0 + 0.5 / 3600, dmsSuffix.latLng.lat, 1e-9)
        assertEquals(-(3 + 42 / 60.0 + 13.7 / 3600), dmsSuffix.latLng.lng, 1e-9)

        val dmsPrefix = CoordinateParser.find("Meet at N 40°25'00.5\" W 3°42'13.7\".")!!
        assertEquals(40 + 25 / 60.0 + 0.5 / 3600, dmsPrefix.latLng.lat, 1e-9)
        assertEquals(-(3 + 42 / 60.0 + 13.7 / 3600), dmsPrefix.latLng.lng, 1e-9)
    }

    @Test fun `negative zero normalizes and detectSwapped suggests without relaxing parse`() {
        val zero = CoordinateParser.parse("-0.0, -0.0")!!
        assertEquals(0, zero.latLng.lat.compareTo(0.0))
        assertEquals(0, zero.latLng.lng.compareTo(0.0))

        // parse() strictly rejects out-of-range latitude while detectSwapped() offers a safe suggestion.
        assertNull(CoordinateParser.parse("139.6503, 35.6762"))
        val swapped = CoordinateParser.detectSwapped("139.6503, 35.6762")!!
        assertEquals(35.6762, swapped.lat, 1e-9)
        assertEquals(139.6503, swapped.lng, 1e-9)

        assertNull(CoordinateParser.detectSwapped("40.4168, -3.7038"))
        assertNull(CoordinateParser.detectSwapped("91, 10"))
        assertNull(CoordinateParser.detectSwapped("190.5, 10.0"))
        assertNull(CoordinateParser.detectSwapped("95.0, 95.0"))
    }

    @Test fun `unicode dashes, typographic spaces, quotes, prime-less ddm and comma decimals parse cleanly`() {
        check("40.4168, \u20133.7038", 40.4168, -3.7038)
        check("40.4168, \u20143.7038", 40.4168, -3.7038)
        check("40.4168\uFF0C\uFF0D3.7038", 40.4168, -3.7038)
        check("40.4168\u3000-3.7038", 40.4168, -3.7038)
        check("\u201C40.4168, -3.7038\u201D", 40.4168, -3.7038)
        check("\u00AB40.4168, -3.7038\u00BB", 40.4168, -3.7038)

        val dmsLat = 40 + 25 / 60.0 + 0.5 / 3600
        val dmsLng = -(3 + 42 / 60.0 + 13.7 / 3600)
        check("40°\u200925′\u200900.5″\u202FN 3°\u200942′\u200913.7″\u202FW", dmsLat, dmsLng)
        // Unmatched trailing curly double-quote is preserved as seconds, not stripped as a wrapper.
        check("40° 30\u201D, -3° 10\u201D", 40 + 30 / 3600.0, -(3 + 10 / 3600.0))

        val ddmLat = 40 + 25.008 / 60
        val ddmLng = -(3 + 42.228 / 60)
        check("40° 25.008 N, 3° 42.228 W", ddmLat, ddmLng)
        check("N 40° 25.008, W 003° 42.228", ddmLat, ddmLng)
        check("N40 25.008 W003 42.228", ddmLat, ddmLng)
        rejects("40.5° 25 N 3° W", "40° 60 N 3° W")

        // European comma-decimals in labeled and embedded prose without breaking standard lat, lng.
        check("lat: 40,4168; lon: -3,7038", 40.4168, -3.7038)
        check("lon: -3,7038; lat: 40,4168", 40.4168, -3.7038)
        val embeddedComma = CoordinateParser.find("Meet at 40,4168; -3,7038.")!!
        assertEquals(40.4168, embeddedComma.latLng.lat, 1e-9)
        assertEquals(-3.7038, embeddedComma.latLng.lng, 1e-9)
        val embeddedLabeledComma = CoordinateParser.find("Drop at lat: 40,4168; lon: -3,7038.")!!
        assertEquals(40.4168, embeddedLabeledComma.latLng.lat, 1e-9)
        assertEquals(-3.7038, embeddedLabeledComma.latLng.lng, 1e-9)

        // Swapped detection with Unicode en-dash and labeled out-of-range pairs (parse still rejects).
        assertNull(CoordinateParser.parse("lat: 139.6503, lon: 35.6762"))
        val swappedDash = CoordinateParser.detectSwapped("139.6503, \u201335.6762")!!
        assertEquals(-35.6762, swappedDash.lat, 1e-9)
        assertEquals(139.6503, swappedDash.lng, 1e-9)
        val swappedLabeled = CoordinateParser.detectSwapped("lat: 139.6503, lon: 35.6762")!!
        assertEquals(35.6762, swappedLabeled.lat, 1e-9)
        assertEquals(139.6503, swappedLabeled.lng, 1e-9)
    }

    @Test fun `O is east in German and Dutch`() {
        val before = Locale.getDefault()
        try {
            for (language in listOf("de", "nl")) {
                Locale.setDefault(Locale.forLanguageTag(language))
                check("52.5200° N, 13.4050° O", 52.52, 13.405)
            }
            Locale.setDefault(Locale.forLanguageTag("fr"))
            check("48.3904° N, 4.4861° O", 48.3904, -4.4861)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun directionsLinksLeadToTheirEnd() {
        check("https://www.google.com/maps/dir/40.4168,-3.7038/41.3874,2.1686/@40.9,-0.8,8z", 41.3874, 2.1686)
        val named = "https://www.google.com/maps/dir/Madrid/Toledo,+Spain/@40.1,-3.9,9z"
        val data = "/data=!3m1!4b1!4m13!4m12!1m5!1m1!1s0xd42:0x1!2m2!1d-3.7038!2d40.4168!1m5!1m1!1s0xd6a:0x2!2m2!1d-4.02!2d39.86"
        check(named + data, 39.86, -4.02)
        assertEquals("Toledo, Spain", CoordinateParser.parse(named + data)?.label)
        // Nothing tells where that is, and the camera is only somewhere on the way.
        assertNull(CoordinateParser.parseUrl(named))
        // Only the start has a position, or the start and a point the way was dragged through.
        val start = "/data=!3m1!4b1!4m9!4m8!1m5!1m1!1s0xd42:0x1!2m2!1d-3.7038!2d40.4168"
        assertNull(CoordinateParser.parseUrl("$named$start!1m0!3e0"))
        assertNull(CoordinateParser.parseUrl("$named$start!3m4!1m2!1d-3.9!2d40.1!3s0xd4:0x3!1m0!3e0"))
        assertEquals("Toledo, Spain", CoordinateParser.queryText("$named$start!1m0!3e0"))
        check("https://www.google.com/maps/dir/Madrid/39%C2%B051'36.0%22N+4%C2%B001'12.0%22W/@40.1,-3.9,9z", 39.86, -4.02)
        assertEquals("Toledo, Spain", CoordinateParser.queryText(named))
        assertEquals("Toledo", CoordinateParser.queryText("https://www.google.com/maps/dir//Toledo/@40.1,-3.9,9z"))
    }

    @Test
    fun mixedDmsAmbiguityGeoEdgeCasesMultiDataPinAmDirectionsAndCommaSwapped() {
        // 1. Ambiguous whitespace-only mixed prefix+suffix DMS is rejected; explicit/unambiguous splits parse cleanly.
        assertNull(CoordinateParser.parse("N 40 25 10 3 42 W"))
        check("N40,4168, 3,7038W", 40.4168, -3.7038)
        check("N40,4168 3,7038W", 40.4168, -3.7038)

        // 2. geo: edge cases (Null Island without q, geo:// prefix, q coordinate override, numeric q label suppression).
        val nullIsland = requireNotNull(CoordinateParser.parse("geo:0,0"))
        assertEquals(0.0, nullIsland.latLng.lat, 1e-9)
        assertEquals(0.0, nullIsland.latLng.lng, 1e-9)
        assertNull(nullIsland.label)

        check("geo://40.4168,-3.7038", 40.4168, -3.7038)

        val geoOverride = requireNotNull(CoordinateParser.parse("geo:40.4168,-3.7038?q=41.3874,2.1686(Barcelona)"))
        assertEquals(41.3874, geoOverride.latLng.lat, 1e-9)
        assertEquals(2.1686, geoOverride.latLng.lng, 1e-9)
        assertEquals("Barcelona", geoOverride.label)

        val geoNumericQ = requireNotNull(CoordinateParser.parse("geo:40.4168,-3.7038?q=40.4168,-3.7038"))
        assertNull(geoNumericQ.label)

        // 3. Last !3d!4d pin wins and directions path terminates before am=.
        val multiPin = requireNotNull(
            CoordinateParser.parseUrl("https://www.google.com/maps/place/Cafe/data=!3d40.0!4d-3.0!8m2!3d41.3874!4d2.1686"),
        )
        assertEquals(41.3874, multiPin.latLng.lat, 1e-9)
        assertEquals(2.1686, multiPin.latLng.lng, 1e-9)
        assertEquals("Cafe", multiPin.label)

        val amDir = requireNotNull(
            CoordinateParser.parseUrl("https://www.google.com/maps/dir/Madrid/41.3874,2.1686/am=t/@40.9,-0.8,8z"),
        )
        assertEquals(41.3874, amDir.latLng.lat, 1e-9)
        assertEquals(2.1686, amDir.latLng.lng, 1e-9)

        // 4. detectSwapped handles comma-decimals & labeled swapped pairs while rejecting already-valid/URI inputs.
        val swappedComma = requireNotNull(CoordinateParser.detectSwapped("139,6503; 35,6762"))
        assertEquals(35.6762, swappedComma.lat, 1e-9)
        assertEquals(139.6503, swappedComma.lng, 1e-9)

        val swappedLabeledComma = requireNotNull(CoordinateParser.detectSwapped("lat: 139,6503; lon: 35,6762"))
        assertEquals(35.6762, swappedLabeledComma.lat, 1e-9)
        assertEquals(139.6503, swappedLabeledComma.lng, 1e-9)

        assertNull(CoordinateParser.detectSwapped("lon: 139.6503, lat: 35.6762"))
        assertNull(CoordinateParser.detectSwapped("geo:139.6503,35.6762"))
        assertNull(CoordinateParser.detectSwapped("https://maps.google.com/?q=139.6503,35.6762"))
    }
}

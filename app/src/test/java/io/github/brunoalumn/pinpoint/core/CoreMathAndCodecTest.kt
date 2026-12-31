package io.github.brunoalumn.pinpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.util.Locale
import java.util.Random

class CoreMathAndCodecTest {

    // --- Geo & Mercator ---

    @Test fun `geo handles validity, antimeridian, poles and bad inputs`() {
        assertTrue(Geo.isValid(0.0, 0.0))
        assertTrue(Geo.isValid(-90.0, -180.0))
        assertTrue(Geo.isValid(90.0, 180.0))
        assertFalse(Geo.isValid(90.01, 0.0))
        assertFalse(Geo.isValid(0.0, 180.01))
        assertFalse(Geo.isValid(Double.NaN, 0.0))
        assertFalse(Geo.isValid(0.0, Double.POSITIVE_INFINITY))

        assertEquals(-179.0, Geo.normalizeLng(181.0), 1e-9)
        assertEquals(179.0, Geo.normalizeLng(-181.0), 1e-9)
        assertEquals(-180.0, Geo.normalizeLng(180.0), 1e-9)
        assertTrue(Geo.normalizeLng(Double.NaN).isNaN())

        val origin = LatLng(10.0, 20.0)
        assertEquals(origin, Geo.destination(origin, Double.NaN, 100.0))
        assertEquals(origin, Geo.destination(origin, 90.0, Double.POSITIVE_INFINITY))
        assertEquals(origin, Geo.destination(origin, 90.0, 0.0))

        // Interpolating across the antimeridian takes the short 2-degree path.
        val mid = Geo.interpolate(LatLng(0.0, 179.0), LatLng(0.0, -179.0), 0.5)
        assertEquals(-180.0, mid.lng, 1e-9)

        // Non-positive or non-finite maxStepM must not OOM or throw.
        assertTrue(Geo.between(origin, LatLng(15.0, 25.0), 0.0).isEmpty())
        assertTrue(Geo.between(origin, LatLng(15.0, 25.0), -10.0).isEmpty())
        assertTrue(Geo.between(origin, LatLng(15.0, 25.0), Double.NaN).isEmpty())
        assertTrue(Geo.between(origin, origin, 1000.0).isEmpty())
        assertTrue(Geo.between(LatLng(0.0, 0.0), LatLng(0.0, 10.0), 25_000.0).isNotEmpty())
    }

    @Test fun `mercator round-trips and guards invalid scale`() {
        val spots = listOf(LatLng(0.0, 0.0), LatLng(48.8566, 2.3522), LatLng(-33.8688, 151.2093), LatLng(Mercator.MAX_LAT, -180.0))
        for (p in spots) {
            val back = Mercator.toLatLng(Mercator.x(p.lng), Mercator.y(p.lat))
            assertEquals(p.lat, back.lat, 1e-6)
            assertEquals(Geo.normalizeLng(p.lng), back.lng, 1e-6)
        }
        assertEquals(0.0, Mercator.metersPerPixel(0.0, 0.0), 0.0)
        assertEquals(0.0, Mercator.metersPerPixel(0.0, -256.0), 0.0)
        assertEquals(0.0, Mercator.metersPerPixel(Double.NaN, 256.0), 0.0)
        assertTrue(Mercator.metersPerPixel(0.0, 256.0) > Mercator.metersPerPixel(60.0, 256.0))
    }

    // --- JoystickPhysics & LocationFuzz ---

    @Test fun `joystick physics ignores NaN and Infinity without poisoning state`() {
        val j = JoystickPhysics()
        j.stick(1.0, 0.0)
        assertEquals(90.0, j.heading, 1e-6)
        assertEquals(1.0, j.throttle, 1e-6)

        j.stick(Double.NaN, 0.5)
        j.stick(0.5, Double.POSITIVE_INFINITY)
        assertEquals(90.0, j.heading, 1e-6)
        assertEquals(1.0, j.throttle, 1e-6)

        val origin = LatLng(89.5, 10.0)
        assertEquals(origin, j.advance(origin, 10.0, Double.NaN))
        assertEquals(origin, j.advance(origin, 10.0, -5.0))
        assertEquals(origin, JoystickPhysics.offset(origin, Double.NaN, 50.0))
        assertEquals(origin, JoystickPhysics.offset(origin, 0.0, Double.POSITIVE_INFINITY))
        assertEquals(0.0, j.speed(Double.NaN), 0.0)
    }

    @Test fun `location fuzz ignores NaN and negative dt without poisoning`() {
        val fuzz = LocationFuzz(Random(42))
        fuzz.advance(1.0, indoors = true)
        val before = fuzz.offsetMeters
        fuzz.advance(Double.NaN, indoors = true)
        fuzz.advance(Double.POSITIVE_INFINITY, indoors = true)
        fuzz.advance(-10.0, indoors = false)
        assertEquals(before, fuzz.offsetMeters, 1e-12)
        assertTrue(fuzz.accuracy(5.0).isFinite())
        assertTrue(fuzz.altitude(100.0).isFinite())
        assertEquals(0.0, fuzz.speed(Double.NaN), 0.0)
        assertEquals(0.0, fuzz.speed(-3.0), 0.0)
        assertEquals(5.0, LocationFuzz.clampAccuracy(Double.NaN), 0.0)
        assertEquals(0.0, LocationFuzz.clampAltitude(Double.NaN), 0.0)
    }

    // --- Linger ---

    @Test fun `linger handles degenerate outlines, poles and antimeridian`() {
        val p = LatLng(40.0, -3.0)
        assertEquals(Double.POSITIVE_INFINITY, Linger.distanceTo(emptyList(), p), 0.0)
        assertEquals(Double.POSITIVE_INFINITY, Linger.distanceTo(listOf(p, LatLng(40.001, -3.0)), p), 0.0)
        assertEquals(0.0, Linger.area(emptyList()), 0.0)
        assertEquals(0.0, Linger.area(listOf(p, LatLng(40.001, -3.0))), 0.0)

        // Antimeridian building footprint should compute ~20m x 20m, not world-spanning area.
        val cross = listOf(
            LatLng(0.0, 179.9999),
            LatLng(0.0, -179.9999),
            LatLng(0.0002, -179.9999),
            LatLng(0.0002, 179.9999),
        )
        val area = Linger.area(cross)
        assertTrue("expected ~490 m², got $area", area in 300.0..700.0)
        assertEquals(0.0, Linger.distanceTo(cross, LatLng(0.0001, 180.0)), 1e-6)
        assertTrue(Linger.distanceTo(cross, LatLng(0.001, 180.0)) in 80.0..120.0)

        // Near pole should never produce invalid lat/lng or NaN.
        val poleLinger = Linger(null, LatLng(90.0, 0.0), Random(7))
        repeat(200) {
            poleLinger.step(2.0)
            assertTrue(Geo.isValid(poleLinger.position.lat, poleLinger.position.lng))
        }

        // Collinear degenerate polygon and non-finite dt do not hang or produce NaN.
        val collinear = Building(listOf(p, p, p))
        val l = Linger(collinear, p, Random(1))
        l.step(Double.NaN)
        l.step(-5.0)
        l.step(60.0)
        assertTrue(Geo.isValid(l.position.lat, l.position.lng))
    }

    // --- CoordinateParser ---

    @Test fun `coordinate parser handles trailing punctuation, prose geo URIs, fragments and recursion`() {
        val parenthesized = CoordinateParser.find("Meet here (https://maps.google.com/?q=48.8566,2.3522)")
        assertNotNull(parenthesized)
        assertEquals(48.8566, parenthesized!!.latLng.lat, 1e-6)
        assertEquals(2.3522, parenthesized.latLng.lng, 1e-6)

        val trailingDot = CoordinateParser.find("See https://maps.google.com/?q=48.8566,2.3522.")
        assertNotNull(trailingDot)
        assertEquals(48.8566, trailingDot!!.latLng.lat, 1e-6)

        val proseGeo = CoordinateParser.find("Meet me at geo:48.85,2.35 tomorrow!")
        assertNotNull(proseGeo)
        assertEquals(48.85, proseGeo!!.latLng.lat, 1e-6)
        assertEquals(2.35, proseGeo.latLng.lng, 1e-6)

        val fragmentGeo = CoordinateParser.parseGeo("geo:48.8566,2.3522?z=15#section")
        assertNotNull(fragmentGeo)
        assertEquals(48.8566, fragmentGeo!!.latLng.lat, 1e-6)

        val unicodeMinusGeo = CoordinateParser.parseGeo("geo:\u221233.8688,151.2093")
        assertNotNull(unicodeMinusGeo)
        assertEquals(-33.8688, unicodeMinusGeo!!.latLng.lat, 1e-6)

        // Nested consent continue URLs are depth-capped and never stack-overflow.
        var nested = "https://maps.google.com/?q=48.8566,2.3522"
        repeat(10) { nested = "https://consent.google.com/?continue=${java.net.URLEncoder.encode(nested, "UTF-8")}" }
        assertNull(CoordinateParser.parseUrl(nested))

        // Uppercase HTTP continue works within depth limit.
        val upperContinue = CoordinateParser.parseUrl("https://consent.google.com/?continue=HTTPS://maps.google.com/?q=48.8566,2.3522")
        assertNotNull(upperContinue)
        assertEquals(48.8566, upperContinue!!.latLng.lat, 1e-6)
    }

    // --- GpxCodec ---

    @Test fun `gpx codec guards non-finite numbers, illegal XML chars, DTDs and streaming size limit`() {
        val points = listOf(
            RoutePoint(48.8566, 2.3522, ele = Double.NaN, name = "A\uFFFE\uFFFFB"),
            RoutePoint(Double.NaN, 2.3522),
            RoutePoint(48.8570, 2.3530, ele = 42.5, name = "End"),
        )
        val xml = GpxCodec.write("Track\uFFFF", points)
        val parsed = GpxCodec.parse(xml)
        assertEquals("Track", parsed.name)
        assertEquals(2, parsed.track.size)
        assertNull(parsed.track[0].ele)
        assertEquals("AB", parsed.track[0].name)
        assertEquals(42.5, parsed.track[1].ele!!, 1e-6)

        // DTD / XXE is rejected.
        val xxe = """<?xml version="1.0"?><!DOCTYPE gpx [<!ENTITY x "1">]><gpx><wpt lat="1" lon="2"/></gpx>"""
        assertThrows(GpxException::class.java) { GpxCodec.parse(xxe) }

        // Streaming input larger than 32 MB fails cleanly without buffering the whole stream.
        val endless = object : InputStream() {
            override fun read(): Int = ' '.code
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(' '.code.toByte(), off, off + len)
                return len
            }
        }
        assertThrows(GpxException::class.java) { GpxCodec.parse(endless) }
    }

    // --- Trip, Timeline, RouteSimulator, TripBuilder ---

    @Test fun `trip fits validates legs and halts strictly and timeline handles zero-length segments`() {
        val a = RoutePoint(40.0, -3.0)
        val b = RoutePoint(40.001, -3.0)
        val path = listOf(a, a, b)

        // Malformed legs / halts rejected by fits().
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(1.0, 1.0)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 1), TripLeg(TravelMode.WALK, 1, 5)), listOf(1.0, 1.0)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 2)), listOf(1.0, 1.0), listOf(Halt(9, 5.0))).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 2)), listOf(1.0, 1.0), listOf(Halt(1, -1.0))).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 2)), listOf(1.0, 1.0), listOf(Halt(1, Double.NaN))).fits(path))

        // Zero-length segment [0..1] with a halt at 0 and 1 must not produce NaN.
        val valid = Trip(
            legs = listOf(TripLeg(TravelMode.WALK, 0, 2)),
            limits = listOf(Double.NaN, 1.5),
            halts = listOf(Halt(0, 5.0), Halt(1, 10.0)),
        )
        assertTrue(valid.fits(path))
        val tl = Timeline(path, valid)
        assertTrue(tl.seconds.isFinite() && tl.seconds > 15.0)
        assertEquals(0.0, tl.metersAt(Double.NaN), 0.0)
        assertEquals(0.0, tl.speedAt(Double.NaN), 0.0)
        assertEquals(0.0, tl.secondsAt(Double.NaN), 0.0)
        assertEquals(tl.meters, tl.metersAt(Double.POSITIVE_INFINITY), 1e-6)
        assertEquals(tl.seconds, tl.secondsAt(Double.POSITIVE_INFINITY), 1e-6)
        assertTrue(tl.secondsAt(0.0).isFinite())
        assertTrue(tl.metersAt(20.0).isFinite())
    }

    @Test fun `route simulator handles closed loop, duplicate-point timeline and non-finite dt`() {
        val a = RoutePoint(40.0, -3.0)
        val b = RoutePoint(40.001, -3.0)
        val closed = listOf(a, b, a)
        val closedTrip = Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 2)), listOf(10.0, 10.0))
        val sim = RouteSimulator(closed, LoopMode.LOOP, Timeline(closed, closedTrip))
        val fix1 = sim.step(Double.NaN, null)
        assertTrue(Geo.isValid(fix1.position.lat, fix1.position.lng))
        val fix2 = sim.step(-5.0, null)
        assertTrue(Geo.isValid(fix2.position.lat, fix2.position.lng))
        val fix3 = sim.step(1000.0, null)
        assertTrue(Geo.isValid(fix3.position.lat, fix3.position.lng))
        assertTrue(fix3.lap >= 1)

        // All-identical path with timeline must not divide by zero or produce NaN.
        val same = listOf(a, a)
        val sameTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(1.35))
        val sameSim = RouteSimulator(same, LoopMode.LOOP, Timeline(same, sameTrip))
        val sameFix = sameSim.step(5.0, null)
        assertTrue(Geo.isValid(sameFix.position.lat, sameFix.position.lng))
        assertEquals(0.0, sameFix.speedMps, 0.0)
    }

    @Test fun `trip builder handles antimeridian stops and empty ride safely`() {
        val line = listOf(RoutePoint(0.0, 179.999), RoutePoint(0.0, -179.999))
        val (out, marks) = TripBuilder.withStops(line, listOf(LatLng(0.0, 180.0)))
        assertEquals(3, out.size)
        assertEquals(listOf(1), marks)
        assertTrue(Geo.isValid(out[1].lat, out[1].lng))

        // Duplicate consecutive points in withStops do not produce NaN.
        val dup = listOf(RoutePoint(10.0, 10.0), RoutePoint(10.0, 10.0))
        val (dupOut, dupMarks) = TripBuilder.withStops(dup, listOf(LatLng(10.0, 10.0)))
        assertEquals(2, dupOut.size)
        assertEquals(listOf(0), dupMarks)

        // Empty ride with calls does not throw.
        val empty = TripBuilder().apply {
            ride(TripLeg(TravelMode.BUS, 0, 0), emptyList(), 0.0, 60.0, listOf(Call(LatLng(0.0, 0.0), 30.0, 40.0)))
        }.build()
        assertNull(empty)
    }

    @Test fun `route profile deduplicates co-located interior halts`() {
        val p0 = RoutePoint(40.0, -3.0)
        val p1 = RoutePoint(40.002, -3.0)
        val p2 = RoutePoint(40.004, -3.0)
        val path = listOf(p0, p1, p2)
        val trip = Trip(
            legs = listOf(TripLeg(TravelMode.DRIVE, 0, 2)),
            limits = listOf(12.0, 12.0),
            halts = listOf(Halt(1, 5.0), Halt(1, 15.0)),
        )
        val profile = RouteProfileBuilder.build(path, trip = trip, realistic = true)!!
        assertEquals(1, profile.speed.halts)
    }

    @Test fun `timeline ignores sub-metre micro-segments on straight road and simulator bridges sparse elevation`() {
        // Straight 600 m east highway with a tiny 0.1 m noisy jog in the middle.
        val o = LatLng(40.0, -3.0)
        val p0 = o.toRoutePoint()
        val p1 = Geo.destination(o, 90.0, 300.0).toRoutePoint()
        val p2 = Geo.destination(p1.latLng, 0.0, 0.1).toRoutePoint() // 0.1 m perpendicular micro-jog
        val p3 = Geo.destination(p2.latLng, 90.0, 300.0).toRoutePoint()
        val road = listOf(p0, p1, p2, p3)
        val trip = Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 3)), listOf(28.0, 28.0, 28.0))
        val tl = Timeline(road, trip)
        val midSpeed = tl.speedAt(tl.secondsAt(300.0))
        assertTrue("highway speed must not collapse on 0.1 m micro-segment (got $midSpeed m/s)", midSpeed > 20.0)

        // Sparse elevation bridging: [100.0, null, 200.0] interpolates midpoint smoothly to 150.0, ignoring NaN.
        val sparse = listOf(
            RoutePoint(0.0, 0.0, 100.0),
            RoutePoint(0.0, 0.01, null),
            RoutePoint(0.0, 0.02, 200.0),
        )
        val sim = RouteSimulator(sparse)
        val mid = sim.preview(0.5, 10.0)
        assertEquals(150.0, mid.elevation!!, 0.5)

        val nanEle = listOf(RoutePoint(0.0, 0.0, Double.NaN), RoutePoint(0.0, 0.01, 50.0))
        assertEquals(50.0, RouteSimulator(nanEle).preview(0.5, 10.0).elevation!!, 1e-6)
    }

    @Test fun `gpx codec strips UTF-8 BOM, parses KML tracks and waypoints, and guards bad KML`() {
        val gpxXml = """<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><trk><name>BOM Track</name><desc>${"x".repeat(50_000)}</desc><trkseg><trkpt lat="40.0" lon="-3.0"/><trkpt lat="40.1" lon="-3.1"/></trkseg></trk></gpx>"""
        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + gpxXml.toByteArray()
        val bomDoc = GpxCodec.parse(bomBytes)
        assertEquals("BOM Track", bomDoc.name)
        assertEquals(2, bomDoc.track.size)

        val kml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2">
              <Document>
                <name>City Trail</name>
                <Placemark>
                  <name>Start Cafe</name>
                  <Point><coordinates>-3.7038,40.4168,650.5</coordinates></Point>
                </Placemark>
                <Placemark>
                  <LineString>
                    <coordinates>
                      -3.7038,40.4168,650.5 -3.7000,40.4200,660.0 -3.6950,40.4250
                    </coordinates>
                  </LineString>
                </Placemark>
              </Document>
            </kml>
        """.trimIndent()
        val kmlDoc = GpxCodec.parseRouteFile(kml, hintName = "fallback.kml")
        assertEquals("Start Cafe", kmlDoc.waypoints.single().name)
        assertEquals("a place along the way does not name the route", "City Trail", kmlDoc.name)
        assertEquals(3, kmlDoc.track.size)
        assertEquals(650.5, kmlDoc.track[0].ele!!, 1e-6)
        assertNull(kmlDoc.track[2].ele)
        assertTrue(kmlDoc.isTrack)

        val gxKml = """
            <kml xmlns="http://www.opengis.net/kml/2.2" xmlns:gx="http://www.google.com/kml/ext/2.2">
              <Placemark>
                <gx:Track>
                  <gx:coord>-3.7038 40.4168 650</gx:coord>
                  <gx:coord>-3.7000 40.4200 660</gx:coord>
                </gx:Track>
              </Placemark>
            </kml>
        """.trimIndent()
        val gxDoc = GpxCodec.parseRouteFile(gxKml, hintName = "morning_run.kml")
        assertEquals("morning_run", gxDoc.name)
        assertEquals(2, gxDoc.track.size)
        assertEquals(660.0, gxDoc.track[1].ele!!, 1e-6)

        // KML with DTD/XXE or no coordinates is rejected; strict parse() still refuses KML.
        val xxeKml = """<!DOCTYPE kml [<!ENTITY x "1">]><kml><Placemark><Point><coordinates>1,2</coordinates></Point></Placemark></kml>"""
        assertThrows(GpxException::class.java) { GpxCodec.parseKml(xxeKml) }
        assertThrows(GpxException::class.java) { GpxCodec.parseKml("<kml><Document/></kml>") }
        assertThrows(GpxException::class.java) { GpxCodec.parse(kml) }

        // First-byte IOException during BOM peek must be wrapped as GpxException.
        val failingStream = object : InputStream() {
            override fun read(): Int = throw java.io.IOException("disk read error")
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw java.io.IOException("disk read error")
        }
        assertThrows(GpxException::class.java) { GpxCodec.parseRouteFile(failingStream) }
    }

    @Test fun `coordinate parser handles apple maps coordinate param, labels, plus signs and markdown links`() {
        val appleCoord = CoordinateParser.parseUrl("https://maps.apple.com/place?coordinate=40.4168,-3.7038&name=Puerta+del+Sol")
        assertNotNull(appleCoord)
        assertEquals(40.4168, appleCoord!!.latLng.lat, 1e-6)
        assertEquals(-3.7038, appleCoord.latLng.lng, 1e-6)
        assertEquals("Puerta del Sol", appleCoord.label)

        val appleLegacy = CoordinateParser.parseUrl("https://maps.apple.com/?ll=40.4168,-3.7038&q=Sol")
        assertEquals("Sol", appleLegacy!!.label)

        val geoLabelled = CoordinateParser.parseGeo("geo:40.4168,-3.7038?q=Plaza+Mayor")
        assertNotNull(geoLabelled)
        assertEquals("Plaza Mayor", geoLabelled!!.label)

        val plusAt = CoordinateParser.parseUrl("https://www.google.com/maps/@+40.4168,+3.7038,15z")
        assertNotNull(plusAt)
        assertEquals(40.4168, plusAt!!.latLng.lat, 1e-6)
        assertEquals(3.7038, plusAt.latLng.lng, 1e-6)

        val plusData = CoordinateParser.parseUrl("https://www.google.com/maps/place/Test/data=!3d+40.4168!4d+3.7038")
        assertNotNull(plusData)
        assertEquals(40.4168, plusData!!.latLng.lat, 1e-6)

        val mdLink = CoordinateParser.find("[map](https://maps.google.com/?q=48.8566,2.3522)")
        assertNotNull(mdLink)
        assertEquals(48.8566, mdLink!!.latLng.lat, 1e-6)
        assertEquals("https://maps.app.goo.gl/AbC", CoordinateParser.firstUrl("\"https://maps.app.goo.gl/AbC\""))
    }

    @Test fun `joystick physics clamps bad deadzone, guards invalid origin and caps huge dt`() {
        for (dz in listOf(Double.NaN, -0.5, 1.0, 2.5)) {
            val stick = JoystickPhysics(deadzone = dz)
            stick.stick(1.0, 0.0)
            assertTrue(stick.throttle.isFinite() && stick.throttle in 0.0..1.0)
            val moved = stick.advance(LatLng(40.0, -3.0), 10.0, 1e9)
            assertTrue(Geo.isValid(moved.lat, moved.lng))
        }
        val badOrigin = LatLng(Double.NaN, 0.0)
        assertEquals(badOrigin, JoystickPhysics.offset(badOrigin, 90.0, 50.0))
    }

    @Test fun `trip builder sanitizes NaN speeds, simulator saturates huge laps, and profile handles 1000 points and stray KML tags`() {
        // TripBuilder.road + build must never throw on NaN/negative speeds and keep limits > 0.
        val p0 = RoutePoint(40.0, -3.0)
        val p1 = RoutePoint(40.005, -3.0)
        val p2 = RoutePoint(40.010, -3.0)
        val planned = TripBuilder().apply {
            road(TravelMode.DRIVE, listOf(p0, p1, p2), listOf(Double.NaN, -5.0), emptySet())
        }.build()!!
        assertTrue(planned.trip.limits.all { it.isFinite() && it >= 0.3 })

        // RouteSimulator huge finite dt saturates lap at Int.MAX_VALUE instead of overflowing negative.
        val sim = RouteSimulator(listOf(p0, p1), LoopMode.LOOP)
        val hugeFix = sim.step(1e12, 100.0)
        assertTrue("lap must stay positive (got ${hugeFix.lap})", hugeFix.lap > 0)
        assertTrue(Geo.isValid(hugeFix.position.lat, hugeFix.position.lng))

        // RouteProfile handles 1000-point route, 2-identical-point route (null), and single-finite-ele fallback.
        val longPath = (0 until 1_000).map { i -> RoutePoint(40.0 + i * 0.0001, -3.0, ele = if (i == 0) 100.0 else Double.NaN) }
        val profile = RouteProfileBuilder.build(longPath, speedKmh = 20.0)!!
        assertEquals(RouteProfileBuilder.DEFAULT_SAMPLES, profile.points.size)
        assertNull(profile.elevation)
        assertEquals(ProfileMetric.SPEED, profile.preferredMetric(ProfileMetric.ELEVATION))
        assertNull(RouteProfileBuilder.build(listOf(p0, p0)))

        // KML <coordinates> with a stray nested tag still parses all subsequent tuples.
        val strayTagKml = """<kml><Placemark><LineString><coordinates>-3.7,40.4<br/> -3.6,40.5</coordinates></LineString></Placemark></kml>"""
        val doc = GpxCodec.parseKml(strayTagKml)
        assertEquals(2, doc.track.size)
    }

    @Test fun `gpx codec enforces xml depth limit, strips lone surrogates, backfills kml names and parses geojson`() {
        // XML nested deeper than MAX_XML_DEPTH is rejected cleanly without stack overflow.
        val deepXml = buildString {
            append("<gpx>")
            repeat(GpxCodec.MAX_XML_DEPTH + 10) { append("<a>") }
            repeat(GpxCodec.MAX_XML_DEPTH + 10) { append("</a>") }
            append("</gpx>")
        }
        val deepErr = assertThrows(GpxException::class.java) { GpxCodec.parse(deepXml) }
        assertTrue(deepErr.message.orEmpty().contains("deeply", ignoreCase = true))

        // Unpaired UTF-16 surrogates are stripped so GPX export round-trips cleanly.
        val brokenEmoji = "Walk \uD83D end"
        val validEmoji = "Walk \uD83D\uDEB6 end"
        val pts = listOf(RoutePoint(40.0, -3.0, name = brokenEmoji), RoutePoint(40.001, -3.0, name = validEmoji))
        val rt = GpxCodec.parse(GpxCodec.write(brokenEmoji, pts))
        assertEquals("Walk  end", rt.name)
        assertEquals("Walk  end", rt.track[0].name)
        assertEquals(validEmoji, rt.track[1].name)

        // KML Placemark where <name> follows <Point> backfills the waypoint name.
        val kmlPostName = """<kml><Placemark><Point><coordinates>-3.7,40.4,650</coordinates></Point><name>Sol</name></Placemark><Placemark><Point><coordinates>-3.6,40.5</coordinates></Point><name>Retiro</name></Placemark></kml>"""
        val kmlDoc = GpxCodec.parseKml(kmlPostName)
        assertEquals(listOf("Sol", "Retiro"), kmlDoc.waypoints.map { it.name })

        // GeoJSON FeatureCollection with BOM, LineString, MultiLineString, Point, and GeometryCollection.
        val geoJson = "\uFEFF" + """
            {
              "type": "FeatureCollection",
              "name": "Coast Loop",
              "features": [
                {
                  "type": "Feature",
                  "properties": { "name": "Beach Trail" },
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[-1.9812, 43.3183, 12.5], [-1.9850, 43.3200, 15.0]]
                  }
                },
                {
                  "type": "Feature",
                  "properties": { "title": "Lookout" },
                  "geometry": { "type": "Point", "coordinates": [-1.9900, 43.3220, 45.0] }
                },
                {
                  "type": "Feature",
                  "geometry": {
                    "type": "GeometryCollection",
                    "geometries": [
                      { "type": "MultiLineString", "coordinates": [[[-1.9900, 43.3220], [-1.9950, 43.3250]]] }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        assertTrue(GpxCodec.isGeoJson(geoJson))
        assertFalse(GpxCodec.isGeoJson("""{"format":"pinpoint-backup","version":2,"type":"FeatureCollection"}"""))

        val parsedGeo = GpxCodec.parseRouteFile(geoJson, hintName = "fallback.geojson")
        assertEquals("Beach Trail", parsedGeo.name)
        assertEquals(4, parsedGeo.track.size)
        assertEquals(43.3183, parsedGeo.track[0].lat, 1e-6)
        assertEquals(-1.9812, parsedGeo.track[0].lng, 1e-6)
        assertEquals(12.5, parsedGeo.track[0].ele!!, 1e-6)
        assertEquals("Lookout", parsedGeo.waypoints.single().name)

        // GeoJSON depth limit & non-GeoJSON rejection.
        val deepJson = "[".repeat(GpxCodec.MAX_JSON_DEPTH + 10) + "]".repeat(GpxCodec.MAX_JSON_DEPTH + 10)
        assertThrows(GpxException::class.java) { GpxCodec.parseGeoJson(deepJson) }
        assertThrows(GpxException::class.java) { GpxCodec.parseGeoJson("""{"format":"pinpoint-backup","version":2}""") }
    }

    @Test fun `geo between caps steps, interpolate clamps antimeridian and simulator sustains 2000 laps`() {
        val stepped = Geo.between(LatLng(0.0, 0.0), LatLng(0.0, 90.0), maxStepM = 1e-6)
        assertTrue(stepped.size <= Geo.MAX_BETWEEN_STEPS)

        // NaN t and pole/antimeridian interpolation stay valid.
        val badT = Geo.interpolate(LatLng(89.5, 179.9), LatLng(90.0, -179.9), Double.NaN)
        assertTrue(Geo.isValid(badT.lat, badT.lng))
        val crossMid = Geo.interpolate(LatLng(0.0, 179.9), LatLng(0.0, -179.9), 0.5)
        assertEquals(-180.0, crossMid.lng, 1e-9)

        // RouteSimulator filters invalid points and sustains 2,000+ LOOP & PING_PONG laps across the antimeridian.
        val a = RoutePoint(0.0, 179.999)
        val b = RoutePoint(0.0, -179.999)
        val withBad = listOf(a, RoutePoint(Double.NaN, 0.0), b)
        val loopSim = RouteSimulator(withBad, LoopMode.LOOP)
        var lastFix = loopSim.step(0.0, 10.0)
        repeat(2_000) {
            lastFix = loopSim.step(50.0, 10.0)
            assertTrue(Geo.isValid(lastFix.position.lat, lastFix.position.lng))
            assertTrue(lastFix.bearing.isFinite())
        }
        assertTrue("expected >200 laps, got ${lastFix.lap}", lastFix.lap > 200)

        val validPath = listOf(a, b)
        val ppTrip = Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 1)), listOf(20.0))
        val ppSim = RouteSimulator(validPath, LoopMode.PING_PONG, Timeline(validPath, ppTrip))
        repeat(2_000) {
            val f = ppSim.step(30.0, null)
            assertTrue(Geo.isValid(f.position.lat, f.position.lng))
            assertTrue(f.bearing.isFinite() && f.speedMps.isFinite())
        }

        // TripBuilder ignores NaN coordinates and NaN walk/ride timestamps safely.
        val planned = TripBuilder().apply {
            walk(listOf(a, RoutePoint(Double.NaN, 5.0), b), Double.NaN, Double.NaN)
        }.build()!!
        assertEquals(2, planned.path.size)
        assertTrue(planned.timeline.seconds.isFinite() && planned.timeline.seconds > 0.0)

        // RouteProfileBuilder filters invalid points instead of poisoning the chart with NaN.
        val dirtyProfile = RouteProfileBuilder.build(
            listOf(RoutePoint(40.0, -3.0, ele = 600.0), RoutePoint(Double.NaN, 0.0), RoutePoint(40.01, -3.0, ele = 650.0)),
            speedKmh = 12.0,
        )!!
        assertTrue(dirtyProfile.totalMeters.isFinite() && dirtyProfile.totalMeters > 1_000.0)
        assertTrue(dirtyProfile.hasElevation)
        assertEquals(50.0, dirtyProfile.elevation!!.gainM, 1e-6)
    }

    @Test fun `gpx kml and geojson decode utf16le and utf16be boms, indented geojson, duplicate times and antimeridian round trips`() {
        fun withBom(bom: ByteArray, text: String, charset: java.nio.charset.Charset): ByteArray =
            bom + text.toByteArray(charset)

        val gpxText = """<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><trk><name>UTF16 GPX</name><trkseg><trkpt lat="0.0" lon="179.9"><time>2026-01-01T10:00:00Z</time></trkpt><trkpt lat="0.0" lon="-179.9"><time>2026-01-01T10:00:00Z</time></trkpt><trkpt lat="0.1" lon="-179.8"><time>2026-01-01T09:59:00Z</time></trkpt></trkseg></trk></gpx>"""
        val kmlText = """<?xml version="1.0" encoding="UTF-8"?><kml><Document><name>UTF16 KML</name><Placemark><LineString><coordinates>179.9,0.0,10 -179.9,0.0,20</coordinates></LineString></Placemark></Document></kml>"""
        val geoText = """{"type":"Feature","properties":{"name":"UTF16 Geo"},"geometry":{"type":"LineString","coordinates":[[179.9,0.0,10],[-179.9,0.0,20]]}}"""

        val leBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val beBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

        for ((bom, cs) in listOf(leBom to Charsets.UTF_16LE, beBom to Charsets.UTF_16BE)) {
            val gpxDoc = GpxCodec.parseRouteFile(withBom(bom, gpxText, cs))
            assertEquals("UTF16 GPX", gpxDoc.name)
            assertEquals(3, gpxDoc.track.size)
            assertEquals(179.9, gpxDoc.track[0].lng, 1e-6)
            assertEquals(-179.9, gpxDoc.track[1].lng, 1e-6)

            val kmlDoc = GpxCodec.parseRouteFile(withBom(bom, kmlText, cs))
            assertEquals("UTF16 KML", kmlDoc.name)
            assertEquals(2, kmlDoc.track.size)

            val geoDoc = GpxCodec.parseRouteFile(withBom(bom, geoText, cs))
            assertEquals("UTF16 Geo", geoDoc.name)
            assertEquals(2, geoDoc.track.size)
            assertEquals(179.9, geoDoc.track[0].lng, 1e-6)
        }

        // Deeply indented GeoJSON (>64 bytes of leading whitespace) auto-detects as GeoJSON, not XML.
        val paddedGeo = " ".repeat(200) + "\n\n" + geoText
        val paddedDoc = GpxCodec.parseRouteFile(paddedGeo)
        assertEquals("UTF16 Geo", paddedDoc.name)
        assertEquals(2, paddedDoc.track.size)

        // Single-point GPX parses as non-track; empty GPX throws; antimeridian +/-180 export round-trips cleanly.
        val singleDoc = GpxCodec.parse("""<gpx><wpt lat="43.3183" lon="-1.9812"><name>Solo</name></wpt></gpx>""")
        assertFalse(singleDoc.isTrack)
        assertEquals(1, singleDoc.path.size)
        assertThrows(GpxException::class.java) { GpxCodec.parse("""<gpx><trk><trkseg></trkseg></trk></gpx>""") }

        val antimeridian = listOf(RoutePoint(0.0, 179.95, 5.0), RoutePoint(0.0, 180.0, 6.0), RoutePoint(0.0, -179.95, 7.0))
        val roundTripped = GpxCodec.parse(GpxCodec.write("Dateline", antimeridian))
        assertEquals(antimeridian, roundTripped.track)
    }

    @Test fun `fuzz poles and infinity, geo and trip non-finite guards, simulator huge-step wrap, 10k-tick linger and negative-zero gpx kml`() {
        // LocationFuzz at exact poles, antimeridian, and non-finite inputs.
        val fuzz = LocationFuzz(Random(7L))
        fuzz.advance(2.0, indoors = true)
        for (spot in listOf(LatLng(90.0, 0.0), LatLng(-90.0, 180.0), LatLng(0.0, 180.0), LatLng(0.0, -180.0))) {
            val moved = fuzz.position(spot)
            assertTrue("fuzz position $moved invalid for $spot", Geo.isValid(moved.lat, moved.lng))
        }
        assertEquals(5.0, LocationFuzz.clampAccuracy(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(5.0, LocationFuzz.clampAccuracy(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(5.0, LocationFuzz.clampAccuracy(Double.NaN), 0.0)
        assertEquals(0.0, LocationFuzz.clampAltitude(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, LocationFuzz.clampAltitude(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(0.0, fuzz.speed(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, fuzz.speed(Double.NaN), 0.0)

        // Geo.normalizeBearing, Geo.length, and Trip.fits reject non-finite inputs cleanly.
        assertEquals(0.0, Geo.normalizeBearing(Double.NaN), 0.0)
        assertEquals(0.0, Geo.normalizeBearing(Double.POSITIVE_INFINITY), 0.0)
        val dirtyLen = Geo.length(listOf(RoutePoint(0.0, 0.0), RoutePoint(Double.NaN, 0.0), RoutePoint(0.0, 0.01)))
        assertTrue(dirtyLen.isFinite() && dirtyLen >= 0.0)
        val goodPath = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01))
        val badPath = listOf(RoutePoint(Double.NaN, 0.0), RoutePoint(0.0, 0.01))
        val okTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(1.4))
        val nanLimitTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(Double.NaN))
        val infLimitTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(Double.POSITIVE_INFINITY))
        val zeroLimitTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(0.0))
        val negLimitTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(-1.0))
        assertTrue(okTrip.fits(goodPath))
        assertFalse(okTrip.fits(badPath))
        assertTrue(nanLimitTrip.fits(goodPath))
        assertFalse(infLimitTrip.fits(goodPath))
        assertFalse(zeroLimitTrip.fits(goodPath))
        assertFalse(negLimitTrip.fits(goodPath))

        // RouteSimulator huge dt/speed lap wrapping never overflows lap negative.
        val sim = RouteSimulator(goodPath, LoopMode.LOOP)
        val hugeFix = sim.step(1e15, 1e15)
        assertTrue(hugeFix.lap >= 1)
        assertTrue(Geo.isValid(hugeFix.position.lat, hugeFix.position.lng))

        // 10,000-tick Linger run stays finite and bounded within its zone.
        val center = LatLng(43.3183, -1.9812)
        val linger = Linger(building = null, from = center, random = Random(99L), areaRadiusM = 80.0, paceProfile = LingerPace.ACTIVE)
        repeat(10_000) {
            linger.step(0.5)
            val p = linger.position
            assertTrue(Geo.isValid(p.lat, p.lng))
            assertTrue(linger.bearing.isFinite() && linger.speedMps.isFinite())
            assertTrue("drifted outside 80m radius: ${Geo.distance(center, p)}", Geo.distance(center, p) <= 82.0)
        }

        // GPX and KML normalize -0.0 coordinates and elevation to +0.0 so RoutePoint equality matches cleanly.
        val gpxNegZero = GpxCodec.parse("""<gpx><trk><trkseg><trkpt lat="-0.0" lon="-0.0"><ele>-0.0</ele></trkpt><trkpt lat="0.01" lon="0.01"/></trkseg></trk></gpx>""")
        assertEquals(RoutePoint(0.0, 0.0, 0.0), gpxNegZero.track.first())
        val kmlNegZero = GpxCodec.parseKml("""<kml><Placemark><LineString><coordinates>-0.0,-0.0,-0.0 0.01,0.01,5</coordinates></LineString></Placemark></kml>""")
        assertEquals(RoutePoint(0.0, 0.0, 0.0), kmlNegZero.track.first())
    }

    @Test fun `gpx kml geojson handle oversized cdata comments nested geometry extreme elevation and linger bad origin`() {
        // Oversized XML comments, attributes, and CDATA stay bounded and parse cleanly.
        val hugeComment = "<!-- " + "c".repeat(4_000) + " -->"
        val hugeName = "N".repeat(3_000)
        val gpx = """
            <gpx version="1.1">$hugeComment
              <trk>
                <name><![CDATA[$hugeName]]></name>
                <trkseg>
                  <trkpt lat="40.0" lon="-3.0" extra="${"a".repeat(2_000)}"><ele>1e300</ele></trkpt>
                  <trkpt lat="40.01" lon="-3.01"><ele>-999999</ele></trkpt>
                  <trkpt lat="40.02" lon="-3.02"><ele>8848.86</ele></trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()
        val parsedGpx = GpxCodec.parse(gpx)
        assertEquals(3, parsedGpx.track.size)
        assertTrue(parsedGpx.name!!.length <= 1_024)
        assertNull("1e300 elevation must be discarded", parsedGpx.track[0].ele)
        assertNull("-999999 elevation must be discarded", parsedGpx.track[1].ele)
        assertEquals(8848.86, parsedGpx.track[2].ele!!, 1e-6)

        // KML & GeoJSON discard implausible elevations too while keeping realistic ones.
        val kml = GpxCodec.parseKml("""<kml><Placemark><LineString><coordinates>-3.0,40.0,1e200 -3.01,40.01,-400</coordinates></LineString></Placemark></kml>""")
        assertNull(kml.track[0].ele)
        assertEquals(-400.0, kml.track[1].ele!!, 1e-6)
        val geo = GpxCodec.parseGeoJson("""{"type":"LineString","coordinates":[[-3.0,40.0,1e250],[-3.01,40.01,650.5]]}""")
        assertNull(geo.track[0].ele)
        assertEquals(650.5, geo.track[1].ele!!, 1e-6)

        // Pathologically nested GeoJSON GeometryCollection exceeds MAX_JSON_DEPTH and throws GpxException (no SOE).
        val deepGeo = "{\"type\":\"GeometryCollection\",\"geometries\":[".repeat(40) +
            "{\"type\":\"Point\",\"coordinates\":[-3.0,40.0]}" +
            "]}".repeat(40)
        assertThrows(GpxException::class.java) { GpxCodec.parseGeoJson(deepGeo) }

        // Linger constructed with NaN origin/center recovers safely to finite coordinates.
        val badLinger = Linger(
            building = null,
            from = LatLng(Double.NaN, Double.POSITIVE_INFINITY),
            random = Random(11L),
            areaRadiusM = 50.0,
            center = LatLng(Double.NaN, 0.0),
        )
        repeat(100) {
            badLinger.step(1.0)
            assertTrue(Geo.isValid(badLinger.position.lat, badLinger.position.lng))
            assertTrue(badLinger.bearing.isFinite() && badLinger.speedMps.isFinite())
        }
    }

    @Test fun `10k-point route with 4k micro-segment cluster builds timeline, simulator, and profile linearly`() {
        // 4,000 coincident/micro-segment points + 6,000 regular driving points = 10,000 vertices.
        val path = ArrayList<RoutePoint>(10_000)
        for (i in 0 until 4_000) {
            path += RoutePoint(40.0 + i * 1e-9, -3.0, ele = 600.0)
        }
        for (i in 0 until 6_000) {
            val lat = 40.0001 + i * 0.00015
            val ele = 600.0 + (i % 200) * 0.5
            path += RoutePoint(lat, -3.0 + (i % 50) * 0.00001, ele = ele)
        }
        val halts = (1..200).map { k -> Halt(4_000 + k * 25, 10.0) }
        val trip = Trip(
            legs = listOf(TripLeg(TravelMode.DRIVE, 0, path.lastIndex)),
            limits = List(path.lastIndex) { 15.0 },
            halts = halts,
        )

        val t0 = System.nanoTime()
        val timeline = Timeline(path, trip)
        val sim = RouteSimulator(path, LoopMode.PING_PONG, timeline)
        val profile = RouteProfileBuilder.build(path, trip, realistic = true)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertTrue("10k-point route should stay fast O(N), took ${elapsedMs}ms", elapsedMs < 5_000L)
        assertTrue(timeline.meters > 50_000.0 && timeline.seconds.isFinite() && timeline.seconds > 2_000.0)
        val builtProfile = requireNotNull(profile)
        val builtEle = requireNotNull(builtProfile.elevation)
        assertTrue(builtProfile.hasElevation && builtEle.gainM.isFinite() && builtEle.gainM > 0.0)
        assertEquals(200, builtProfile.speed.halts)

        // Stepping, seeking, and scrubbing remain finite and valid across the whole 10k-point route.
        repeat(200) {
            val fix = sim.step(30.0, null)
            assertTrue(Geo.isValid(fix.position.lat, fix.position.lng))
            assertTrue(fix.bearing.isFinite() && fix.speedMps.isFinite())
        }
        for (frac in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val sample = requireNotNull(builtProfile.sampleAt(frac))
            assertTrue(Geo.isValid(sample.position.lat, sample.position.lng))
            assertTrue(sample.speedKmh.isFinite())
        }
    }

    @Test fun `coordinate parser handles 200kb redos fuzz payloads quickly and parses multi-segment path urls`() {
        val fuzzInputs = listOf(
            "https://www.google.com/maps" + "/place/".repeat(25_000),
            "N" + " 1".repeat(50_000) + "E",
            "1°".repeat(50_000),
            "lat: 1, ".repeat(25_000),
        )
        val t0 = System.nanoTime()
        for (payload in fuzzInputs) {
            assertNull(CoordinateParser.parse(payload))
            assertNull(CoordinateParser.detectSwapped(payload))
            assertNull(CoordinateParser.parseUrl(payload))
            assertNull(CoordinateParser.find(payload))
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("ReDoS fuzz suite must stay fast (< 1000ms), took ${elapsedMs}ms", elapsedMs < 1_000L)

        // Backtracking-free findPathPair parses multi-segment /dir/ and /place/ URLs cleanly.
        val dirUrl = requireNotNull(CoordinateParser.parseUrl("https://www.google.com/maps/dir/Start/Mid/40.4168,-3.7038"))
        assertEquals(40.4168, dirUrl.latLng.lat, 1e-6)
        assertEquals(-3.7038, dirUrl.latLng.lng, 1e-6)
        val placeUrl = requireNotNull(CoordinateParser.parseUrl("https://maps.google.com/maps/place/Madrid/40.4168,-3.7038,15z"))
        assertEquals(40.4168, placeUrl.latLng.lat, 1e-6)
        assertEquals(-3.7038, placeUrl.latLng.lng, 1e-6)
    }

    @Test fun `gpx kml and geojson handle multi-segment tracks, multigeometry, mixed dimensions and null properties`() {
        val multiGpx = """
            <gpx version="1.1">
              <trk><name>Multi</name>
                <trkseg></trkseg>
                <trkseg>
                  <trkpt lat="40.0" lon="-3.0"><ele>600</ele></trkpt>
                  <trkpt lat="999.0" lon="0.0"/>
                  <trkpt lat="40.01" lon="-3.0"/>
                </trkseg>
                <trkseg>
                  <trkpt lat="40.02" lon="-3.0"><ele>650</ele></trkpt>
                </trkseg>
              </trk>
              <trk>
                <trkseg><trkpt lat="40.03" lon="-3.0"/></trkseg>
              </trk>
            </gpx>
        """.trimIndent()
        val gpxDoc = GpxCodec.parse(multiGpx)
        assertEquals("Multi", gpxDoc.name)
        assertEquals(4, gpxDoc.track.size)
        assertEquals(600.0, requireNotNull(gpxDoc.track[0].ele), 1e-6)
        assertNull(gpxDoc.track[1].ele)
        assertEquals(650.0, requireNotNull(gpxDoc.track[2].ele), 1e-6)

        val multiKml = """
            <kml><Document><name>MultiKml</name>
              <Placemark><name>Combined</name>
                <MultiGeometry>
                  <LineString><coordinates>-3.0,40.0,10 -3.01,40.01,20</coordinates></LineString>
                  <LineString><coordinates>-3.02,40.02,30 -3.03,40.03,40</coordinates></LineString>
                  <Point><coordinates>-3.04,40.04,50</coordinates></Point>
                </MultiGeometry>
              </Placemark>
            </Document></kml>
        """.trimIndent()
        val kmlDoc = GpxCodec.parseKml(multiKml)
        assertEquals(4, kmlDoc.track.size)
        assertEquals(1, kmlDoc.waypoints.size)
        assertEquals("Combined", kmlDoc.waypoints.single().name)

        val mixedGeo = """
            {
              "type": "FeatureCollection",
              "features": [
                {"type": "Feature", "properties": null, "geometry": null},
                {
                  "type": "Feature",
                  "properties": {"name": "MixedLine"},
                  "geometry": {
                    "type": "MultiLineString",
                    "coordinates": [
                      [],
                      [[-3.0], [-3.0, 40.0], ["bad", 40.0], [-3.01, 40.01, 600.0]],
                      [[-3.02, 40.02, 650.0, 999.0], [null, 40.03]]
                    ]
                  }
                },
                {
                  "type": "Feature",
                  "properties": {"title": "Pins"},
                  "geometry": {"type": "MultiPoint", "coordinates": [[-3.05, 40.05], [-3.06, 40.06, 700.0]]}
                }
              ]
            }
        """.trimIndent()
        val geoDoc = GpxCodec.parseGeoJson(mixedGeo)
        assertEquals("MixedLine", geoDoc.name)
        assertEquals(3, geoDoc.track.size)
        assertNull(geoDoc.track[0].ele)
        assertEquals(600.0, requireNotNull(geoDoc.track[1].ele), 1e-6)
        assertEquals(650.0, requireNotNull(geoDoc.track[2].ele), 1e-6)
        assertEquals(2, geoDoc.waypoints.size)
    }

    @Test fun `route simulator ping-pong turnaround, lap wrap, pause-seek-resume continuity, and linger invalid-building momentum`() {
        // Eastbound 2-segment path along equator (~222 m total): bearing 90 deg forward, 270 deg returning.
        val path = listOf(
            RoutePoint(0.0, 0.0, ele = 100.0),
            RoutePoint(0.0, 0.001, ele = 150.0),
            RoutePoint(0.0, 0.002, ele = 200.0),
        )
        val sim = RouteSimulator(path, LoopMode.PING_PONG)
        val beforeApex = sim.seek(0.45, 10.0)
        assertEquals(90.0, beforeApex.bearing, 0.5)
        assertTrue(requireNotNull(beforeApex.elevation) in 180.0..200.0)

        // Pause -> seek exact 0.5 apex -> resume -> step across turnaround: 180-deg bearing flip with continuous elevation.
        sim.pause()
        val atApex = sim.seek(0.5, 10.0)
        assertEquals(0.0, atApex.speedMps, 0.0)
        assertEquals(200.0, requireNotNull(atApex.elevation), 1e-6)
        sim.resume()
        val afterApex = sim.step(1.0, 10.0)
        assertEquals(270.0, afterApex.bearing, 0.5)
        assertTrue(requireNotNull(afterApex.elevation) in 190.0..200.0)
        assertEquals(1, afterApex.lap)

        // Stepping past full lap wraps cleanly to lap 2 with forward 90-deg bearing.
        val lap2 = sim.step(sim.lapMeters / 10.0, 10.0)
        assertEquals(2, lap2.lap)
        assertEquals(270.0, lap2.bearing, 0.5) // same relative phase on lap 2
        val lap2Start = sim.seek(0.05, 10.0)
        assertEquals(90.0, lap2Start.bearing, 0.5)

        // Timeline PING_PONG turnaround with vertex Halt stays continuous and finite across reversal.
        val trip = Trip(
            legs = listOf(TripLeg(TravelMode.WALK, 0, 2)),
            limits = listOf(1.4, 1.4),
            halts = listOf(Halt(1, 5.0)),
        )
        val tlSim = RouteSimulator(path, LoopMode.PING_PONG, Timeline(path, trip))
        val tlApex = tlSim.seek(0.5, null)
        assertEquals(200.0, requireNotNull(tlApex.elevation), 1e-6)
        val tlReturn = tlSim.step(5.0, null)
        assertEquals(270.0, tlReturn.bearing, 0.5)
        assertTrue(tlReturn.speedMps > 0.0 && tlReturn.remainingSeconds.isFinite())

        // Linger with a 3-vertex building containing a NaN vertex falls back outdoors (indoors == false).
        val brokenBuilding = Building(
            outline = listOf(LatLng(40.0, -3.0), LatLng(Double.NaN, -3.0), LatLng(40.001, -3.001)),
            name = "Broken",
        )
        val outdoorFallback = Linger(brokenBuilding, LatLng(40.0, -3.0), Random(3L))
        assertFalse("building with <3 valid vertices must not report indoors", outdoorFallback.indoors)
        outdoorFallback.reconfigure(brokenBuilding, areaRadiusM = null, paceProfile = LingerPace.NATURAL)
        assertFalse(outdoorFallback.indoors)

        // Shrinking Area radius while moving outside preserves momentum (returning == true, speedMps > 0).
        val center = LatLng(43.3183, -1.9812)
        val outsideStart = Geo.destination(center, 90.0, 75.0)
        val walker = Linger(null, outsideStart, Random(5L), areaRadiusM = 100.0, paceProfile = LingerPace.ACTIVE, center = center)
        repeat(40) { walker.step(1.0) }
        walker.reconfigure(null, areaRadiusM = 20.0, paceProfile = LingerPace.ACTIVE, center = center)
        if (walker.returning) {
            assertTrue("shrunk-radius return should start moving back inside", walker.speedMps >= LingerPace.ACTIVE.minSpeedMps * 0.9)
            repeat(120) { walker.step(1.0) }
            assertFalse("walker should return inside 20m radius", walker.returning)
        }
    }

    @Test fun `turkish locale preserves kml parsing, uppercase url paths and query params, and vehicle labels`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val kml = """
                <kml><Document><name>Istanbul</name>
                  <Placemark><name>Bosphorus</name>
                    <LineString><coordinates>29.0,41.0,10 29.01,41.01,20</coordinates></LineString>
                  </Placemark>
                  <Placemark><name>Pier</name>
                    <Point><coordinates>29.02,41.02,5</coordinates></Point>
                  </Placemark>
                </Document></kml>
            """.trimIndent()
            val doc = GpxCodec.parseKml(kml)
            assertEquals(2, doc.track.size)
            assertEquals(1, doc.waypoints.size)
            assertEquals("Pier", doc.waypoints.single().name)

            val dirUrl = requireNotNull(CoordinateParser.parseUrl("https://www.google.com/maps/DIR/Start/41.0082,28.9784"))
            assertEquals(41.0082, dirUrl.latLng.lat, 1e-6)
            val destUrl = requireNotNull(CoordinateParser.parseUrl("https://www.google.com/maps/dir/?DESTINATION=41.0082,28.9784"))
            assertEquals(41.0082, destUrl.latLng.lat, 1e-6)
            val coordUrl = requireNotNull(CoordinateParser.parseUrl("https://maps.example.com/?COORDINATE=41.0082,28.9784"))
            assertEquals(41.0082, coordUrl.latLng.lat, 1e-6)

            assertEquals("train AVE", TripLeg(TravelMode.TRAIN, 0, 1, line = "AVE").vehicle)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun `antimeridian 180-degree route math stays exact across geo between, tripbuilder, timeline, simulator and profile`() {
        val midpoints = Geo.between(LatLng(0.0, 179.5), LatLng(0.0, -179.5), maxStepM = 25_000.0)
        assertTrue(midpoints.isNotEmpty())
        assertTrue(midpoints.all { kotlin.math.abs(it.lng) > 179.0 })

        val path = listOf(
            RoutePoint(0.0, 179.9, ele = 10.0),
            RoutePoint(0.0, 180.0, ele = 20.0),
            RoutePoint(0.0, -179.9, ele = 30.0),
        )
        val planned = requireNotNull(TripBuilder().apply {
            road(TravelMode.DRIVE, path, listOf(15.0, 15.0), emptySet())
        }.build())
        val totalM = planned.timeline.meters
        assertTrue("antimeridian route must be ~22.2 km (not 40,000 km), got $totalM", totalM in 20_000.0..25_000.0)

        val sim = RouteSimulator(planned.path, LoopMode.ONCE, planned.timeline)
        val midFix = sim.seek(0.5, null)
        assertEquals(90.0, midFix.bearing, 0.5)
        assertTrue(kotlin.math.abs(midFix.position.lng) > 179.9)
        assertEquals(20.0, requireNotNull(midFix.elevation), 1.0)

        val profile = requireNotNull(RouteProfileBuilder.build(planned.path, planned.trip, realistic = true))
        assertTrue(profile.totalMeters in 20_000.0..25_000.0)
        assertEquals(20.0, requireNotNull(profile.elevation).gainM, 1e-6)
        val sampleMid = requireNotNull(profile.sampleAt(0.5f))
        assertTrue(kotlin.math.abs(sampleMid.position.lng) > 179.9)
    }

    @Test fun `degenerate duplicate route finishes in once mode, collinear building falls back outdoors, and polar 89-99 physics stay finite`() {
        val spot = RoutePoint(43.3183, -1.9812)
        val degSim = RouteSimulator(listOf(spot, spot, spot), LoopMode.ONCE)
        degSim.pause()
        val pausedFix = degSim.step(1.0, 5.0)
        assertFalse(pausedFix.finished)
        degSim.resume()
        val doneFix = degSim.step(1.0, 5.0)
        assertTrue("all-duplicate ONCE route must finish cleanly", doneFix.finished)
        assertEquals(0.0, doneFix.remainingSeconds, 0.0)
        assertEquals(0.0, doneFix.speedMps, 0.0)

        // Collinear diagonal 0-area building falls back outdoors (indoors == false) instead of burning ray-casts.
        val collinear = Building(
            outline = listOf(LatLng(40.0, -3.0), LatLng(40.001, -3.001), LatLng(40.002, -3.002)),
            name = "FlatLine",
        )
        val linger = Linger(collinear, LatLng(40.0, -3.0), Random(19L))
        assertFalse("0-area collinear building must fall back outdoors", linger.indoors)
        repeat(100) {
            linger.step(0.5)
            assertTrue(Geo.isValid(linger.position.lat, linger.position.lng))
        }

        // Extreme polar latitudes (±89.99°) stay finite & valid across Geo, Linger, RouteSimulator, and LocationFuzz.
        val fuzz = LocationFuzz(Random(23L))
        fuzz.advance(2.0, indoors = false)
        for (lat in listOf(89.99, -89.99)) {
            val poleOrigin = LatLng(lat, 0.0)
            val crossed = Geo.destination(poleOrigin, if (lat > 0) 0.0 else 180.0, 5_000.0)
            assertTrue(Geo.isValid(crossed.lat, crossed.lng))
            val fuzzed = fuzz.position(poleOrigin)
            assertTrue(Geo.isValid(fuzzed.lat, fuzzed.lng))
            val polarLinger = Linger(null, poleOrigin, Random(29L), areaRadiusM = 50.0, center = poleOrigin)
            repeat(50) {
                polarLinger.step(1.0)
                assertTrue(Geo.isValid(polarLinger.position.lat, polarLinger.position.lng))
            }
            val polarSim = RouteSimulator(listOf(RoutePoint(lat, 0.0), RoutePoint(lat, 90.0)), LoopMode.PING_PONG)
            val fix = polarSim.step(10.0, 5.0)
            assertTrue(Geo.isValid(fix.position.lat, fix.position.lng) && fix.bearing.isFinite())
        }
    }

    @Test fun `gpx export strips xml 1-0 control chars lone surrogates and extreme elevation under comma-decimal de-DE locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val allControls = buildString {
                for (c in 0x00..0x1F) append(c.toChar())
                append('\uD800').append('A') // lone high surrogate (separated from low)
                append('\uDC00').append('B') // lone low surrogate
                append('\uFFFE')
                append('\uFFFF')
                append("Café 📍")
                append('\uD83D') // trailing lone high surrogate at end of string
            }
            val path = listOf(
                RoutePoint(43.3183, -1.9812, ele = 1e300, name = allControls),
                RoutePoint(43.3283, -1.9712, ele = 123.45, name = "End $allControls"),
            )
            val stops = listOf(RoutePoint(43.3183, -1.9812, ele = -999999.0, name = "Stop $allControls"))
            val xml = GpxCodec.write(allControls, path, stops)

            assertTrue("GPX coordinates must use dot decimal under de-DE", xml.contains("lat=\"43.3183\""))
            assertTrue("Valid elevation must use dot decimal under de-DE", xml.contains("<ele>123.45</ele>"))
            assertFalse("Extreme 1e300 elevation must be stripped on export", xml.contains("000000000"))

            val parsed = GpxCodec.parse(xml)
            assertEquals(2, parsed.track.size)
            assertEquals(1, parsed.waypoints.size)
            assertTrue(requireNotNull(parsed.name).contains("Café 📍"))
            assertNull(parsed.track[0].ele)
            assertEquals(123.45, requireNotNull(parsed.track[1].ele), 1e-6)
            assertNull(parsed.waypoints[0].ele)
            assertTrue(requireNotNull(parsed.waypoints[0].name).contains("Café 📍"))
        } finally {
            Locale.setDefault(original)
        }
    }
}

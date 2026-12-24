package io.github.brunoalumn.pinpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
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
}

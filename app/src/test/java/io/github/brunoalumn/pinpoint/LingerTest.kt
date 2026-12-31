package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Linger
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.net.Buildings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Random

class LingerTest {
    private val o = LatLng(43.3183, -1.9812)
    private fun at(east: Double, north: Double) = Geo.destination(Geo.destination(o, 90.0, east), 0.0, north)

    private val hall = Building(listOf(at(-20.0, -15.0), at(20.0, -15.0), at(20.0, 15.0), at(-20.0, 15.0)))
    /** An L, where a straight line between the two wings leaves the building. */
    private val corner = Building(listOf(at(-5.0, -5.0), at(40.0, -5.0), at(40.0, 5.0), at(5.0, 5.0), at(5.0, 40.0), at(-5.0, 40.0)))

    private fun outside(b: Building, p: LatLng) = Linger.distanceTo(b.outline, p)

    @Test fun `stays inside, rests and moves at a stroll`() {
        for (building in listOf(hall, corner)) for (seed in 1L..5L) {
            val l = Linger(building, o, Random(seed))
            var moving = 0
            val seen = HashSet<Pair<Int, Int>>()
            var before = l.position
            repeat(4 * 3600) {
                l.step(1.0)
                assertTrue("left the building", outside(building, l.position) < 0.05)
                assertTrue(l.indoors)
                assertTrue(l.speedMps == 0.0 || l.speedMps in 0.6..1.2)
                assertTrue(Geo.distance(before, l.position) <= 2.5)
                before = l.position
                if (l.speedMps > 0) moving++
                seen += (Geo.distance(o, l.position) / 5).toInt() to (Geo.bearing(o, l.position) / 90).toInt()
            }
            assertTrue("mostly still, $moving", moving in 60..4 * 3600 / 4)
            assertTrue("gets around", seen.size >= 4)
        }
    }

    @Test fun `walks in from the street`() {
        val l = Linger(hall, at(0.0, -40.0), Random(3))
        assertFalse(l.indoors)
        assertTrue(l.position.let { Geo.distance(it, at(0.0, -40.0)) } < 0.01)
        repeat(120) { l.step(1.0) }
        assertTrue(l.indoors)
    }

    @Test fun `without a building it stays close, and counts as outdoors`() {
        val l = Linger(null, o, Random(5))
        repeat(7200) {
            l.step(1.0)
            assertTrue(Geo.distance(o, l.position) <= 10.1)
            assertFalse(l.indoors)
        }
        l.step(1e9)
        assertTrue(Geo.distance(o, l.position) <= 10.1)
    }

    @Test fun `shops keep people moving`() {
        fun walked(b: Building) = (1L..6L).sumOf { seed ->
            val l = Linger(b, o, Random(seed))
            (1..3600).count { l.step(1.0); l.speedMps > 0 }
        }
        assertTrue(walked(hall.copy(lively = true)) > walked(hall) * 1.5)
    }

    @Test fun `indoor fixes are worse, but not wild`() {
        fun run(indoors: Boolean): Pair<Double, Double> {
            val f = LocationFuzz(Random(1))
            var far = 0.0
            var accuracy = 0.0
            repeat(3600) {
                f.advance(1.0, indoors)
                far = maxOf(far, Geo.distance(o, f.position(o)))
                accuracy += f.accuracy(5.0) / 3600
            }
            return far to accuracy
        }
        val (outFar, outAccuracy) = run(false)
        val (inFar, inAccuracy) = run(true)
        assertTrue(outFar <= 1.51)
        assertTrue("$inFar", inFar in 3.0..10.0)
        assertEquals(5.0, outAccuracy, 0.3)
        assertEquals(14.0, inAccuracy, 1.5)
    }

    @Test fun `a session lingers once the building is known`() {
        val s = MockSession()
        s.teleport("Office", o, linger = true)
        assertEquals(o, s.state.value.lingerAt)
        s.linger(at(500.0, 0.0), hall)
        assertEquals("an answer for another spot is ignored", MoveMode.PINNED, s.state.value.mode)
        s.linger(o, hall)
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertEquals("Lingering inside", s.state.value.modeLabel)
        repeat(1200) { assertTrue(s.tick(1.0)!!.indoors) }
        s.rename(o, "Arrasate kalea")
        assertEquals("Arrasate kalea", s.state.value.name)
        s.pause()
        assertNull("pausing hands back the real location", s.tick(1.0))
        s.resume()
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertNotNull(s.tick(1.0))
        s.teleport("Away", at(900.0, 0.0))
        assertNull(s.state.value.building)
        assertNull(s.state.value.lingerAt)
    }

    @Test fun `the joystick takes over from lingering`() {
        val s = MockSession()
        s.teleport("Office", o, linger = true)
        s.linger(o, hall)
        s.showJoystick(true)
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        s.stick(1.0, 0.0, true)
        assertEquals(MoveMode.JOYSTICK, s.state.value.mode)
        assertNull(s.state.value.building)
    }

    @Test fun `a route can end in lingering`() {
        val start = at(-120.0, 0.0)
        val path = listOf(RoutePoint(start.lat, start.lng), RoutePoint(o.lat, o.lng, name = "Office"))
        val s = MockSession()
        s.startRoute(SavedRoute("", "Home to Office", path = path, speedKmh = 36.0, linger = true))
        s.tick(5.0)
        assertNull(s.state.value.lingerAt)
        s.tick(20.0)
        val arrived = s.state.value.lingerAt!!
        s.linger(arrived, hall)
        assertEquals("Office", s.state.value.name)
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertNull(s.state.value.route)
        assertTrue(s.tick(1.0)!!.indoors)
    }

    private fun way(b: Building, tags: String) = """{"type":"way","tags":{$tags},"geometry":[""" +
        (b.outline + b.outline.first()).joinToString(",") { """{"lat":${it.lat},"lon":${it.lng}}""" } + "]}"

    @Test fun `picks the building at the spot`() = runBlocking {
        val shop = Building(listOf(at(-4.0, -4.0), at(4.0, -4.0), at(4.0, 4.0), at(-4.0, 4.0)))
        val next = Building(listOf(at(25.0, -4.0), at(35.0, -4.0), at(35.0, 4.0), at(25.0, 4.0)))
        val body = """{"elements":[${way(next, "\"building\":\"yes\"")},${way(hall, "\"building\":\"yes\"")},""" +
            """${way(shop, "\"building\":\"retail\",\"name\":\"Deli\"")},${way(shop, "\"building\":\"roof\"")}]}"""
        val found = Buildings { body }
        assertEquals("Deli", found.at(o)!!.name)
        assertTrue(found.at(o)!!.lively)
        assertFalse("the closest one, from the street", found.at(at(50.0, 0.0))!!.lively)
        assertNull(found.at(at(200.0, 0.0)))
        assertNull(Buildings { """{"elements":[]}""" }.at(o))
        assertEquals("a busy server is not the end", "Deli", Buildings { if ("overpass-api.de" in it) throw IOException() else body }.at(o)!!.name)
        assertThrows(IOException::class.java) { runBlocking { Buildings { throw IOException() }.at(o) } }
        assertThrows(IOException::class.java) { runBlocking { Buildings { "<html>" }.at(o) } }
        Unit
    }

    @Test fun `goes inside when the building turns up late`() {
        val s = MockSession()
        s.teleport("Office", o, linger = true)
        s.linger(o, null)
        assertEquals("Lingering nearby", s.state.value.modeLabel)
        repeat(100) { assertFalse(s.tick(1.0)!!.indoors) }
        s.linger(at(500.0, 0.0), hall)
        assertNull(s.state.value.building)
        s.linger(o, hall)
        assertEquals("Lingering inside", s.state.value.modeLabel)
        assertTrue(s.tick(1.0)!!.indoors)
    }

    @Test fun `reads a real answer from Overpass`() = runBlocking {
        val body = javaClass.getResource("/building.json")!!.readText()
        val hall = Buildings { body }.at(LatLng(43.32165, -1.9856))!!
        assertEquals("Donostiako Udaletxea", hall.name)
        val l = Linger(hall, LatLng(43.32165, -1.9856), Random(1))
        repeat(7200) {
            l.step(1.0)
            assertTrue(outside(hall, l.position) < 0.05)
        }
    }

    @Test fun `custom area wander stays inside radius outdoors and explores widely`() {
        for (radius in listOf(25.0, 150.0, 500.0)) {
            val l = Linger(building = null, from = o, random = Random(11), areaRadiusM = radius, paceProfile = LingerPace.ACTIVE, center = o)
            var maxDist = 0.0
            var moving = 0
            var before = l.position
            repeat(3600) {
                l.step(1.0)
                val d = Geo.distance(o, l.position)
                assertTrue("exceeded $radius m: $d", d <= radius + 0.5)
                assertFalse("area wander is outdoors", l.indoors)
                assertTrue(l.speedMps == 0.0 || l.speedMps in LingerPace.ACTIVE.minSpeedMps..LingerPace.ACTIVE.maxSpeedMps)
                assertTrue(Geo.distance(before, l.position) <= 2.5)
                before = l.position
                if (d > maxDist) maxDist = d
                if (l.speedMps > 0.0) moving++
            }
            assertTrue("should move actively", moving > 200)
            assertTrue("should explore beyond 35% of $radius m, got $maxDist", maxDist > radius * 0.35)
        }
    }

    @Test fun `shrinking wander radius walks smoothly back inside anchor circle`() {
        val outsideStart = at(120.0, 0.0)
        val l = Linger(building = null, from = outsideStart, random = Random(7), areaRadiusM = 50.0, paceProfile = LingerPace.ACTIVE, center = o)
        assertTrue(Geo.distance(outsideStart, l.position) < 0.05)
        repeat(180) { l.step(1.0) }
        assertTrue("walked back inside 50m circle", Geo.distance(o, l.position) <= 50.5)
    }

    @Test fun `active pace moves significantly more than calm pace`() {
        fun movingSeconds(pace: LingerPace) = (1L..5L).sumOf { seed ->
            val l = Linger(null, o, Random(seed), areaRadiusM = 120.0, paceProfile = pace, center = o)
            (1..3600).count { l.step(1.0); l.speedMps > 0.0 }
        }
        assertTrue(movingSeconds(LingerPace.ACTIVE) > movingSeconds(LingerPace.CALM) * 1.5)
    }

    @Test fun `linger config clamps radius, maps slider monotonically, and builds bounding box`() {
        assertEquals(LingerConfig.DEFAULT_RADIUS_M, LingerConfig.clampRadius(Double.NaN), 0.0)
        assertEquals(LingerConfig.MIN_RADIUS_M, LingerConfig.clampRadius(2.0), 0.0)
        assertEquals(LingerConfig.MAX_RADIUS_M, LingerConfig.clampRadius(99_999.0), 0.0)

        var prev = 0.0
        for (i in 0..20) {
            val r = LingerConfig.sliderToRadius(i / 20f)
            assertTrue("monotonic at $i: $r >= $prev", r >= prev)
            assertTrue(r in LingerConfig.MIN_RADIUS_M..LingerConfig.MAX_RADIUS_M)
            prev = r
        }
        for (preset in LingerConfig.RADIUS_PRESETS_M) {
            val roundTrip = LingerConfig.sliderToRadius(LingerConfig.radiusToSlider(preset))
            assertEquals(preset, roundTrip, 1e-6)
        }

        val box = LingerConfig.boundingBox(o, 200.0)
        assertEquals(4, box.size)
        box.forEach { pt -> assertEquals(250.0, Geo.distance(o, pt), 2.0) }
    }

    @Test fun `session starts area wander immediately offline and switches live between area and building`() {
        val s = MockSession()
        val areaCfg = LingerConfig(mode = LingerMode.AREA, radiusM = 150.0, pace = LingerPace.ACTIVE)
        s.teleport("Park", o, linger = true, lingerConfig = areaCfg)
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertEquals("Wandering area", s.state.value.modeLabel)
        assertEquals(150.0, s.state.value.lingerRadiusM)
        assertNull(s.state.value.lingerAt)

        // Stale building response is ignored while in Area mode.
        s.linger(o, hall)
        assertNull(s.state.value.building)
        assertEquals(150.0, s.state.value.lingerRadiusM)

        // Resize radius live without interrupting session or moving anchor.
        s.updateLinger(areaCfg.copy(radiusM = 300.0, pace = LingerPace.CALM))
        assertEquals(300.0, s.state.value.lingerRadiusM)
        assertEquals(o, s.state.value.origin)
        assertEquals(LingerPace.CALM, s.state.value.lingerConfig.pace)
        val fix = s.tick(1.0)!!
        assertFalse(fix.indoors)

        // Switch live from Area to Building -> requests building lookup at origin.
        s.updateLinger(LingerConfig(mode = LingerMode.BUILDING, radiusM = 300.0, pace = LingerPace.NATURAL))
        assertEquals(o, s.state.value.lingerAt)
        assertNull(s.state.value.lingerRadiusM)
        s.linger(o, hall)
        assertEquals("Lingering inside", s.state.value.modeLabel)
        assertNotNull(s.state.value.building)
        assertTrue(s.tick(1.0)!!.indoors)

        // Switch back from Building to Area -> drops building and sets radius immediately.
        s.updateLinger(LingerConfig(mode = LingerMode.AREA, radiusM = 75.0, pace = LingerPace.NATURAL))
        assertEquals("Wandering area", s.state.value.modeLabel)
        assertEquals(75.0, s.state.value.lingerRadiusM)
        assertNull(s.state.value.building)
    }

    @Test fun `route ending in area linger transitions immediately without building lookup`() {
        val start = at(-120.0, 0.0)
        val path = listOf(RoutePoint(start.lat, start.lng), RoutePoint(o.lat, o.lng, name = "Central Park"))
        val areaCfg = LingerConfig(mode = LingerMode.AREA, radiusM = 200.0, pace = LingerPace.NATURAL)
        val s = MockSession()
        s.startRoute(SavedRoute("", "Walk to Park", path = path, speedKmh = 36.0, linger = true), areaCfg)
        s.tick(20.0)
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertEquals("Central Park", s.state.value.name)
        assertEquals(200.0, s.state.value.lingerRadiusM)
        assertNull(s.state.value.lingerAt)
        assertNull(s.state.value.route)
        assertFalse(s.tick(1.0)!!.indoors)
    }

    @Test fun `rests go by the clock however rarely the phone looks, without jumps`() {
        val often = Linger(hall, o, Random(4))
        val rarely = Linger(hall, o, Random(4))
        repeat(8 * 3600) { often.advance(1.0) }
        var resting = 0.0
        var before = rarely.position
        repeat(8 * 3600 / 60) {
            rarely.advance(60.0)
            assertTrue(Geo.distance(before, rarely.position) <= 3.0)
            before = rarely.position
            if (rarely.speedMps == 0.0) resting++
        }
        assertTrue("gets going again, resting $resting of 480", resting in 100.0..470.0)
        assertTrue(Geo.distance(o, often.position) < 30)
    }

    @Test fun `a rest that ends while the phone sleeps is over when it wakes`() {
        val l = Linger(hall, o, Random(1))
        while (l.speedMps > 0.0 || l.position == o) l.advance(1.0)
        val here = l.position
        l.advance(3_600.0)
        assertTrue("sets off", l.speedMps > 0.0)
        assertTrue("without a jump", Geo.distance(here, l.position) <= 3.0)
    }

    @Test fun `finds a hall whose walls are far away`() = runBlocking {
        val terminal = Building(listOf(at(-150.0, -100.0), at(150.0, -100.0), at(150.0, 100.0), at(-150.0, 100.0)), "Terminal")
        val asked = mutableListOf<String>()
        val buildings = Buildings {
            asked += it
            if ("around%3A30%2C" in it || "around:30," in it) """{"elements":[]}"""
            else """{"elements":[${way(terminal, "\"building\":\"yes\",\"name\":\"Terminal\"")}]}"""
        }
        assertEquals("Terminal", buildings.at(o)!!.name)
        assertEquals(2, asked.size)
        assertNull("too far from it", buildings.at(at(300.0, 0.0)))
    }
}

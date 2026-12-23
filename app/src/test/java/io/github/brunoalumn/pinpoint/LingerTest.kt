package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Linger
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
}

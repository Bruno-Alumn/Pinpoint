package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.TravelProfile
import io.github.brunoalumn.pinpoint.net.Geocoder
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import io.github.brunoalumn.pinpoint.net.NoWay
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import io.github.brunoalumn.pinpoint.net.SharedLocationResolver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Client logic, with the network itself replaced. */
class NetworkTest {
    private val stops = listOf(RoutePoint(40.0, -3.0), RoutePoint(40.01, -3.01))
    private val answer = """{"code":"Ok","routes":[{"geometry":{"type":"LineString","coordinates":[[-3.0,40.0],[-3.005,40.006],[-3.01,40.01]]},"distance":1}]}"""

    @Test fun `snapped routes follow the answer and are asked for once`() = runTest {
        val urls = mutableListOf<String>()
        val planner = RoutePlanner { urls += it; answer }
        val plan = planner.plan(stops, TravelProfile.FOOT, snap = true)
        assertTrue(plan.snapped)
        assertEquals(RoutePoint(40.006, -3.005), plan.points[1])
        planner.plan(stops, TravelProfile.FOOT, snap = true)
        assertEquals(1, urls.size)
        assertTrue(urls[0], "/-3.0,40.0;-3.01,40.01?" in urls[0])
        planner.plan(stops, TravelProfile.CAR, snap = true)
        assertTrue(urls[1].startsWith("https://router.project-osrm.org/"))
    }

    @Test fun `offline refused and empty answers fall back to straight lines`() = runTest {
        val replies = listOf<suspend (String) -> String>(
            { throw IOException("offline") }, { "<html>" }, { """{"code":"NoRoute","routes":[]}""" },
        )
        for (reply in replies) {
            val plan = RoutePlanner(reply).plan(stops, TravelProfile.CAR, snap = true)
            assertFalse(plan.snapped)
            assertEquals(stops, plan.points)
        }
    }

    @Test fun `straight lines tell why they do not follow roads`() = runTest {
        suspend fun why(stops: List<RoutePoint> = this@NetworkTest.stops, reply: suspend (String) -> String) =
            RoutePlanner(reply).plan(stops, TravelProfile.CAR, snap = true).why
        assertNull(why { answer })
        assertEquals(NoWay.NO_ROAD, why { """{"code":"NoRoute","routes":[]}""" })
        assertEquals(NoWay.NO_ROAD, why { throw HttpStatusException(400) })
        assertEquals(NoWay.OUT_OF_REACH, why { throw IOException("offline") })
        assertEquals(NoWay.OUT_OF_REACH, why { throw HttpStatusException(503) })
        assertEquals(NoWay.OUT_OF_REACH, why { "<html>" })
        val many = List(RoutePlanner.MAX_STOPS + 1) { RoutePoint(40.0 + it / 1000.0, -3.0) }
        assertEquals(NoWay.TOO_MANY_STOPS, why(many) { error("asked the network") })
        assertNull(RoutePlanner { error("asked the network") }.plan(many, TravelProfile.CAR, snap = false).why)
    }

    @Test fun `a way that was out of reach is asked for again`() = runTest {
        var online = false
        val planner = RoutePlanner { if (online) answer else throw IOException("offline") }
        assertFalse(planner.plan(stops, TravelProfile.CAR, snap = true).snapped)
        online = true
        assertTrue(planner.plan(stops, TravelProfile.CAR, snap = true).snapped)
    }

    @Test fun `snap off never touches the network`() = runTest {
        val planner = RoutePlanner { error("asked the network") }
        assertEquals(stops, planner.plan(stops, TravelProfile.CAR, snap = false).points)
        assertEquals(1, planner.plan(stops.take(1), TravelProfile.CAR, snap = true).points.size)
    }

    @Test fun `short links are followed to the pin`() = runTest {
        val hops = mapOf(
            "https://maps.app.goo.gl/AbC" to "https://www.google.com/maps/place/Prado/@1,2,17z/data=!3d40.4137!4d-3.6921",
        )
        val found = SharedLocationResolver(Geocoder()) { hops[it] }.resolve("Museo del Prado\nhttps://maps.app.goo.gl/AbC")!!
        assertEquals(40.4137, found.latLng.lat, 1e-9)
        assertEquals("Prado", found.label)
    }

    @Test fun `unrelated links are never opened`() = runTest {
        val resolver = SharedLocationResolver(Geocoder()) { error("opened $it") }
        assertNull(resolver.resolve("https://example.com/maps"))
        assertNull(resolver.resolve("https://google.com.evil.example/maps"))
        assertNull(resolver.resolve("nothing here"))
    }

    @Test fun `redirect loops end`() = runTest {
        var loopHops = 0
        val selfLoop = SharedLocationResolver(Geocoder()) { loopHops++; it }
        assertNull(selfLoop.resolve("https://maps.app.goo.gl/loop"))
        assertEquals(1, loopHops)

        var chainHops = 0
        val longChain = SharedLocationResolver(Geocoder()) {
            chainHops++
            "https://maps.app.goo.gl/step$chainHops"
        }
        assertNull(longChain.resolve("https://maps.app.goo.gl/step0"))
        assertEquals(6, chainHops)
    }
}

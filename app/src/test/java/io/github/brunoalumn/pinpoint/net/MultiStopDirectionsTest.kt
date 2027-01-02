package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.TravelMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiStopDirectionsTest {

    private val a = LatLng(43.3183, -1.9812)
    private val b = LatLng(43.3210, -1.9700)
    private val c = LatLng(43.3250, -1.9580)

    @Test
    fun roadDirectionsSendsAllWaypointsAndConcatenatesLegSpeedsAndSummaries() = runTest {
        val urls = mutableListOf<String>()
        val multiLegOsrm = """
            {
              "code": "Ok",
              "routes": [{
                "geometry": {
                  "type": "LineString",
                  "coordinates": [
                    [-1.9812, 43.3183],
                    [-1.9756, 43.3196],
                    [-1.9700, 43.3210],
                    [-1.9640, 43.3230],
                    [-1.9580, 43.3250]
                  ]
                },
                "legs": [
                  {
                    "summary": "Avenida de la Libertad",
                    "annotation": { "speed": [11.0, 12.0] },
                    "steps": []
                  },
                  {
                    "summary": "Paseo de Zurriola",
                    "annotation": { "speed": [10.0, 13.0] },
                    "steps": []
                  }
                ]
              }]
            }
        """.trimIndent()

        val directions = Directions { url ->
            urls += url
            multiLegOsrm
        }
        val suggestions = directions.suggest(listOf(a, b, c), DirectionsMode.DRIVE)

        assertEquals(1, urls.size)
        assertTrue(urls[0], "/-1.9812,43.3183;-1.97,43.321;-1.958,43.325?" in urls[0])
        // Multi-stop OSRM requests omit alternatives=2 so public servers do not reject them.
        assertFalse(urls[0], "alternatives=2" in urls[0])

        assertEquals(1, suggestions.size)
        val s = suggestions.first()
        assertEquals(DirectionsMode.DRIVE, s.mode)
        assertEquals("Avenida de la Libertad · Paseo de Zurriola", s.via)
        assertEquals(5, s.planned.path.size)
        assertTrue("distance should span both legs", s.meters > 1_800.0)
        assertTrue("duration should be positive", s.seconds > 100.0)
    }

    @Test
    fun roadDirectionsCollapsesDuplicateConsecutiveWaypoints() = runTest {
        val urls = mutableListOf<String>()
        val directions = Directions { url ->
            urls += url
            """{"code":"Ok","routes":[]}"""
        }
        // Fewer than 2 waypoints returns empty without touching the network.
        assertTrue(directions.suggest(listOf(a), DirectionsMode.WALK).isEmpty())
        assertTrue(urls.isEmpty())

        // Duplicate middle collapses to 2 distinct stops (with alternatives=2).
        directions.suggest(listOf(a, a, b), DirectionsMode.WALK)
        assertEquals(1, urls.size)
        assertTrue(urls[0], "alternatives=2" in urls[0])
    }

    @Test
    fun transitMultiStopChainsLegsByArrivalTimeAndStitchesTimeline() = runTest {
        val urls = mutableListOf<String>()
        val leg1 = """
            {
              "itineraries": [{
                "startTime": "2026-12-25T10:00:00Z",
                "endTime": "2026-12-25T10:12:00Z",
                "legs": [
                  {
                    "mode": "WALK",
                    "from": {"name": "Start", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "Bus Stop A", "lat": 43.3190, "lon": -1.9790, "tz": "UTC"},
                    "startTime": "2026-12-25T10:00:00Z",
                    "endTime": "2026-12-25T10:03:00Z",
                    "legGeometry": {"points": "", "precision": 6}
                  },
                  {
                    "mode": "BUS",
                    "routeShortName": "25",
                    "from": {"name": "Bus Stop A", "lat": 43.3190, "lon": -1.9790, "tz": "UTC"},
                    "to": {"name": "Midpoint", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "startTime": "2026-12-25T10:04:00Z",
                    "endTime": "2026-12-25T10:12:00Z",
                    "legGeometry": {"points": "", "precision": 6}
                  }
                ]
              }]
            }
        """.trimIndent()
        val leg2 = """
            {
              "itineraries": [{
                "startTime": "2026-12-25T10:15:00Z",
                "endTime": "2026-12-25T10:25:00Z",
                "legs": [
                  {
                    "mode": "TRAM",
                    "routeShortName": "T1",
                    "from": {"name": "Midpoint", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "to": {"name": "Finish", "lat": 43.3250, "lon": -1.9100, "tz": "UTC"},
                    "startTime": "2026-12-25T10:15:00Z",
                    "endTime": "2026-12-25T10:25:00Z",
                    "legGeometry": {"points": "", "precision": 6}
                  }
                ]
              }]
            }
        """.trimIndent()

        val directions = Directions { url ->
            urls += url
            if (urls.size == 1) leg1 else leg2
        }
        val suggestions = directions.suggest(listOf(a, b, c), DirectionsMode.TRANSIT)

        assertEquals(2, urls.size)
        // Second transit leg requests departures at or after leg 1's 10:12:00Z arrival.
        assertTrue(urls[1], "time=2026-12-25T10:12:00Z" in urls[1])

        assertEquals(1, suggestions.size)
        val combined = suggestions.first()
        assertEquals("10:00", combined.departs)
        assertEquals("10:25", combined.arrives)
        assertEquals(listOf(TravelMode.WALK, TravelMode.BUS, TravelMode.TRAM), combined.planned.trip.legs.map { it.mode })
        assertEquals(25 * 60.0, combined.seconds, 90.0)
        // Waits at the intermediate stop for the 10:15 tram after leg 1 finishes.
        assertEquals("Waiting for tram T1", combined.planned.timeline.activityAt(14 * 60.0))
    }

    @Test
    fun transitMultiStopReturnsEmptyIfAnyLegHasNoConnection() = runTest {
        var calls = 0
        val directions = Directions {
            calls++
            if (calls == 1) """{"itineraries":[]}""" else error("Should not fetch second leg after empty first leg")
        }
        assertTrue(directions.suggest(listOf(a, b, c), DirectionsMode.TRANSIT).isEmpty())
        assertEquals(1, calls)
    }

    @Test
    fun transitMultiStopSkipsMalformedTimestampAndPrefersRideOverWalkOnly() = runTest {
        val leg1 = """
            {
              "itineraries": [
                {
                  "startTime": "not-a-timestamp",
                  "endTime": "2026-12-25T10:05:00Z",
                  "legs": [{
                    "mode": "BUS",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "startTime": "not-a-timestamp",
                    "endTime": "2026-12-25T10:05:00Z",
                    "legGeometry": {"points": "", "precision": 6}
                  }]
                },
                {
                  "startTime": "2026-12-25T10:00:00Z",
                  "endTime": "2026-12-25T10:06:00Z",
                  "legs": [{
                    "mode": "WALK",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "startTime": "2026-12-25T10:00:00Z",
                    "endTime": "2026-12-25T10:06:00Z",
                    "legGeometry": {"points": "", "precision": 6}
                  }]
                },
                {
                  "startTime": "2026-12-25T10:02:00Z",
                  "endTime": "2026-12-25T10:10:00Z",
                  "legs": [{
                    "mode": "BUS",
                    "routeShortName": "14",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "startTime": "2026-12-25T10:02:00Z",
                    "endTime": "2026-12-25T10:10:00Z",
                    "legGeometry": {"points": "", "precision": 6}
                  }]
                }
              ]
            }
        """.trimIndent()
        val leg2 = """
            {
              "itineraries": [{
                "startTime": "2026-12-25T10:12:00Z",
                "endTime": "2026-12-25T10:20:00Z",
                "legs": [{
                  "mode": "BUS",
                  "routeShortName": "28",
                  "from": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                  "to": {"name": "C", "lat": 43.3250, "lon": -1.9580, "tz": "UTC"},
                  "startTime": "2026-12-25T10:12:00Z",
                  "endTime": "2026-12-25T10:20:00Z",
                  "legGeometry": {"points": "", "precision": 6}
                }]
              }]
            }
        """.trimIndent()
        var call = 0
        val directions = Directions { if (++call == 1) leg1 else leg2 }
        val result = directions.suggest(listOf(a, b, c), DirectionsMode.TRANSIT)
        assertEquals(1, result.size)
        assertEquals(listOf(TravelMode.BUS, TravelMode.BUS), result.first().planned.trip.legs.map { it.mode })
        assertEquals("10:02", result.first().departs)
        assertEquals("10:20", result.first().arrives)
    }

    @Test
    fun transitMultiStopWalksBetweenStopsThatHaveNoRide() = runTest {
        fun leg(mode: String, from: String, to: String, start: String, end: String) = """
            {"startTime": "2026-12-25T$start:00Z", "endTime": "2026-12-25T$end:00Z", "legs": [{
              "mode": "$mode", "from": {"name": "", $from, "tz": "UTC"}, "to": {"name": "", $to, "tz": "UTC"},
              "startTime": "2026-12-25T$start:00Z", "endTime": "2026-12-25T$end:00Z", "legGeometry": {"points": "", "precision": 6}
            }]}
        """
        val a1 = "\"lat\": 43.3183, \"lon\": -1.9812"
        val b1 = "\"lat\": 43.3210, \"lon\": -1.9700"
        val c1 = "\"lat\": 43.3250, \"lon\": -1.9100"
        var calls = 0
        val directions = Directions {
            if (++calls == 1) """{"itineraries": [], "direct": [${leg("WALK", a1, b1, "10:00", "10:09")}]}"""
            else """{"itineraries": [${leg("TRAM", b1, c1, "10:15", "10:25")}], "direct": []}"""
        }
        val found = directions.suggest(listOf(a, b, c), DirectionsMode.TRANSIT).single()
        assertEquals(listOf(TravelMode.WALK, TravelMode.TRAM), found.planned.trip.legs.map { it.mode })
        assertEquals("10:25", found.arrives)
    }

    @Test
    fun httpStatusPropagationAndSub15mTransitLegCollapse() = runTest {
        // Road: 400 returns empty, 429/503 propagate.
        assertTrue(Directions { throw HttpStatusException(400) }.suggest(listOf(a, b), DirectionsMode.DRIVE).isEmpty())
        assertTrue(Directions { throw HttpStatusException(400) }.suggest(listOf(a, b, c), DirectionsMode.DRIVE).isEmpty())
        for (code in listOf(429, 503)) {
            val e2 = runCatching { Directions { throw HttpStatusException(code) }.suggest(listOf(a, b), DirectionsMode.DRIVE) }.exceptionOrNull()
            assertEquals(code, (e2 as? HttpStatusException)?.code)
            val e3 = runCatching { Directions { throw HttpStatusException(code) }.suggest(listOf(a, b, c), DirectionsMode.DRIVE) }.exceptionOrNull()
            assertEquals(code, (e3 as? HttpStatusException)?.code)
        }

        // Transit: 400/422 return empty (2-stop and 3-stop leg 2), 429/503 propagate.
        val validLeg1 = """
            {"itineraries":[{"startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:10:00Z","legs":[{
              "mode":"BUS","routeShortName":"14","from":{"name":"A","lat":43.3183,"lon":-1.9812,"tz":"UTC"},
              "to":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
              "startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:10:00Z","legGeometry":{"points":"","precision":6}
            }]}]}
        """.trimIndent()
        for (code in listOf(400, 422)) {
            assertTrue(Directions { throw HttpStatusException(code) }.suggest(listOf(a, b), DirectionsMode.TRANSIT).isEmpty())
            var call = 0
            assertTrue(
                Directions { if (++call == 1) validLeg1 else throw HttpStatusException(code) }
                    .suggest(listOf(a, b, c), DirectionsMode.TRANSIT).isEmpty(),
            )
        }
        for (code in listOf(429, 503)) {
            val e2 = runCatching { Directions { throw HttpStatusException(code) }.suggest(listOf(a, b), DirectionsMode.TRANSIT) }.exceptionOrNull()
            assertEquals(code, (e2 as? HttpStatusException)?.code)
            var call = 0
            val e3 = runCatching {
                Directions { if (++call == 1) validLeg1 else throw HttpStatusException(code) }
                    .suggest(listOf(a, b, c), DirectionsMode.TRANSIT)
            }.exceptionOrNull()
            assertEquals(code, (e3 as? HttpStatusException)?.code)
        }

        // All pairs < 15m -> 0 network calls and emptyList.
        val near5 = io.github.brunoalumn.pinpoint.core.Geo.destination(a, 90.0, 5.0)
        val near10 = io.github.brunoalumn.pinpoint.core.Geo.destination(a, 90.0, 10.0)
        var calls = 0
        assertTrue(Directions { calls++; "" }.suggest(listOf(a, near5, near10), DirectionsMode.TRANSIT).isEmpty())
        assertEquals(0, calls)

        // [a, near5, c] collapses the <15m first leg and delegates to single-pair transit (1 call, preserves multiple itineraries).
        val twoItineraries = """
            {"itineraries":[
              {"startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:15:00Z","legs":[{
                "mode":"BUS","routeShortName":"5","from":{"name":"A","lat":43.3183,"lon":-1.9812,"tz":"UTC"},
                "to":{"name":"C","lat":43.3250,"lon":-1.9580,"tz":"UTC"},
                "startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:15:00Z","legGeometry":{"points":"","precision":6}
              }]},
              {"startTime":"2026-12-25T10:05:00Z","endTime":"2026-12-25T10:20:00Z","legs":[{
                "mode":"TRAM","routeShortName":"T1","from":{"name":"A","lat":43.3183,"lon":-1.9812,"tz":"UTC"},
                "to":{"name":"C","lat":43.3250,"lon":-1.9580,"tz":"UTC"},
                "startTime":"2026-12-25T10:05:00Z","endTime":"2026-12-25T10:20:00Z","legGeometry":{"points":"","precision":6}
              }]}
            ]}
        """.trimIndent()
        var pairCalls = 0
        val collapsed = Directions { pairCalls++; twoItineraries }.suggest(listOf(a, near5, c), DirectionsMode.TRANSIT)
        assertEquals(1, pairCalls)
        assertEquals(2, collapsed.size)
    }

    @Test
    fun multiStopGraceWindowBoundaryUnsupportedModeAndHelperEdges() = runTest {
        val leg1 = """
            {"itineraries":[{"startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:10:00Z","legs":[{
              "mode":"BUS","routeShortName":"14","from":{"name":"A","lat":43.3183,"lon":-1.9812,"tz":"UTC"},
              "to":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
              "startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:10:00Z","legGeometry":{"points":"","precision":6}
            }]}]}
        """.trimIndent()
        val leg2Boundary = """
            {"itineraries":[
              {"startTime":"2026-12-25T10:08:59Z","endTime":"2026-12-25T10:18:00Z","legs":[{
                "mode":"BUS","routeShortName":"TooEarly","from":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
                "to":{"name":"C","lat":43.3250,"lon":-1.9580,"tz":"UTC"},
                "startTime":"2026-12-25T10:08:59Z","endTime":"2026-12-25T10:18:00Z","legGeometry":{"points":"","precision":6}
              }]},
              {"startTime":"2026-12-25T10:09:00Z","endTime":"2026-12-25T10:20:00Z","legs":[{
                "mode":"BUS","routeShortName":"OnBoundary","from":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
                "to":{"name":"C","lat":43.3250,"lon":-1.9580,"tz":"UTC"},
                "startTime":"2026-12-25T10:09:00Z","endTime":"2026-12-25T10:20:00Z","legGeometry":{"points":"","precision":6}
              }]}
            ]}
        """.trimIndent()
        var c1 = 0
        val stitched = Directions { if (++c1 == 1) leg1 else leg2Boundary }.suggest(listOf(a, b, c), DirectionsMode.TRANSIT).single()
        assertEquals("OnBoundary", stitched.planned.trip.legs.last().line)

        // When only -61s (10:08:59Z) is offered, leg 2 is rejected cleanly.
        val leg2TooEarlyOnly = """
            {"itineraries":[{"startTime":"2026-12-25T10:08:59Z","endTime":"2026-12-25T10:18:00Z","legs":[{
              "mode":"BUS","routeShortName":"TooEarly","from":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
              "to":{"name":"C","lat":43.3250,"lon":-1.9580,"tz":"UTC"},
              "startTime":"2026-12-25T10:08:59Z","endTime":"2026-12-25T10:18:00Z","legGeometry":{"points":"","precision":6}
            }]}]}
        """.trimIndent()
        var c2 = 0
        assertTrue(Directions { if (++c2 == 1) leg1 else leg2TooEarlyOnly }.suggest(listOf(a, b, c), DirectionsMode.TRANSIT).isEmpty())

        // Unsupported mode "AIRPLANE" itinerary is dropped while valid sibling survives.
        val mixedModes = """
            {"itineraries":[
              {"startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:15:00Z","legs":[{
                "mode":"AIRPLANE","routeShortName":"IB1","from":{"name":"A","lat":43.3183,"lon":-1.9812,"tz":"UTC"},
                "to":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
                "startTime":"2026-12-25T10:00:00Z","endTime":"2026-12-25T10:15:00Z","legGeometry":{"points":"","precision":6}
              }]},
              {"startTime":"2026-12-25T10:05:00Z","endTime":"2026-12-25T10:20:00Z","legs":[{
                "mode":"BUS","routeShortName":"25","from":{"name":"A","lat":43.3183,"lon":-1.9812,"tz":"UTC"},
                "to":{"name":"B","lat":43.3210,"lon":-1.9700,"tz":"UTC"},
                "startTime":"2026-12-25T10:05:00Z","endTime":"2026-12-25T10:20:00Z","legGeometry":{"points":"","precision":6}
              }]}
            ]}
        """.trimIndent()
        val survived = Directions { mixedModes }.suggest(listOf(a, b), DirectionsMode.TRANSIT).single()
        assertEquals("25", survived.planned.trip.legs.single().line)

        // Decode helper edges: ASCII < 63 terminates cleanly after valid point; precision 0 & 10 work.
        assertEquals(1, Directions.decode("_p~iF~ps|U!", 5).size)
        assertEquals(1, Directions.decode("??", 0).size)
        assertEquals(1, Directions.decode("??", 10).size)

        // parseRgbHex edges.
        assertEquals(0x0A0B0C, Directions.parseRgbHex("  #0a0B0c  "))
        assertEquals(0x000000, Directions.parseRgbHex("000000"))
        assertEquals(0xFFFFFF, Directions.parseRgbHex("FFFFFF"))
        assertEquals(null, Directions.parseRgbHex("#fff"))
        assertEquals(null, Directions.parseRgbHex("#FF112233"))

        // sanitizeRoadSpeed inclusive bounds & infinity rejection.
        assertEquals(Directions.MIN_ROAD_SPEED_MPS, Directions.sanitizeRoadSpeed(Directions.MIN_ROAD_SPEED_MPS, 5.0), 0.0)
        assertEquals(Directions.MAX_ROAD_SPEED_MPS, Directions.sanitizeRoadSpeed(Directions.MAX_ROAD_SPEED_MPS, 5.0), 0.0)
        assertEquals(5.0, Directions.sanitizeRoadSpeed(0.199, 5.0), 0.0)
        assertEquals(5.0, Directions.sanitizeRoadSpeed(80.001, 5.0), 0.0)
        assertEquals(5.0, Directions.sanitizeRoadSpeed(Double.POSITIVE_INFINITY, 5.0), 0.0)
        assertEquals(5.0, Directions.sanitizeRoadSpeed(Double.NEGATIVE_INFINITY, 5.0), 0.0)
    }
}

package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.TravelProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.nio.file.Files
import java.time.Instant
import java.util.Locale
import org.junit.Assert.fail

class NetClientsTest {

    @Test
    fun directionsDecodeHandlesInvalidPrecisionAndMalformedVarints() {
        assertTrue(Directions.decode("_p~iF~ps|U", -1).isEmpty())
        assertTrue(Directions.decode("_p~iF~ps|U", 11).isEmpty())
        assertTrue(Directions.decode("", 5).isEmpty())
        // 20 continuation bytes ('~' has bit 0x20 set) would previously wrap bit shifts past 64.
        assertTrue(Directions.decode("~".repeat(20), 5).isEmpty())
        // Truncated pair (valid lat, missing lng) stops cleanly without crashing.
        assertTrue(Directions.decode("?", 5).isEmpty())

        // Standard Google encoded polyline sample: (38.5, -120.2)
        val decoded = Directions.decode("_p~iF~ps|U", 5)
        assertEquals(1, decoded.size)
        assertEquals(38.5, decoded[0].lat, 1e-5)
        assertEquals(-120.2, decoded[0].lng, 1e-5)
    }

    @Test
    fun directionsReturnsEmptyOnHttp400AndThrowsOnMalformedJson() = runTest {
        val noWay = Directions { throw HttpStatusException(400) }
        assertTrue(noWay.suggest(LatLng(0.0, 0.0), LatLng(1.0, 1.0), DirectionsMode.DRIVE).isEmpty())

        val bad = Directions { "{not json" }
        var failed = false
        try {
            bad.suggest(LatLng(40.0, -3.0), LatLng(40.1, -3.1), DirectionsMode.DRIVE)
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun buildingsRetriesOnCaseInsensitiveRemarkAndFailsFastOnDnsError() = runTest {
        var calls = 0
        val fallback = Buildings {
            calls++
            if (calls == 1) """{"remark":"Runtime ERROR: timeout","elements":[]}"""
            else """{"elements":[]}"""
        }
        assertNull(fallback.at(LatLng(40.0, -3.0)))
        assertEquals("the second server, then the same one for a wider look", 3, calls)

        var dnsCalls = 0
        val offline = Buildings {
            dnsCalls++
            throw UnknownHostException("offline")
        }
        var caught = false
        try {
            offline.at(LatLng(40.0, -3.0))
        } catch (_: UnknownHostException) {
            caught = true
        }
        assertTrue(caught)
        assertEquals(1, dnsCalls)
    }

    @Test
    fun buildingsIgnoresOutlinesWithInvalidCoordinates() = runTest {
        val invalid = Buildings {
            """
            {
              "elements": [{
                "tags": {"building": "yes", "name": "Broken"},
                "geometry": [
                  {"lat": 999.0, "lon": 0.0},
                  {"lat": 40.0, "lon": -3.0},
                  {"lat": 40.001, "lon": -3.0},
                  {"lat": 999.0, "lon": 0.0}
                ]
              }]
            }
            """.trimIndent()
        }
        assertNull(invalid.at(LatLng(40.0, -3.0)))
    }

    @Test
    fun geocoderCachesNonEmptyResultsAndDoesNotCacheEmptyOnes() = runTest {
        var calls = 0
        val geocoder = Geocoder(
            fetch = {
                calls++
                if (calls == 1) "[]"
                else """[{"lat":"40.4168","lon":"-3.7038","name":"Madrid","display_name":"Madrid, Spain"}]"""
            },
            minIntervalMs = 0L,
        )
        assertTrue(geocoder.search("   ").isEmpty())
        assertEquals(0, calls)

        // First call returns empty — should NOT be cached permanently.
        assertTrue(geocoder.search("Madrid").isEmpty())
        assertEquals(1, calls)

        // Second call retries and caches the non-empty answer.
        val found = geocoder.search("Madrid")
        assertEquals(1, found.size)
        assertEquals("Madrid", found[0].name)
        assertEquals(2, calls)

        // Third call (case-insensitive) hits cache.
        assertEquals(1, geocoder.search(" madrid ").size)
        assertEquals(2, calls)
    }

    @Test
    fun sharedLocationResolverRejectsLookalikeOsmHostAndNonHttpSchemes() = runTest {
        val resolver = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) {
            error("Should not follow untrusted URL: $it")
        }
        assertNull(resolver.resolve("https://evilopenstreetmap.org/node/123"))
        assertNull(resolver.resolve("file://maps.google.com/maps?q=Madrid"))
        assertNull(resolver.resolve("javascript://google.com/%0aalert(1)"))

        // Redirecting to a geo: URI resolves directly without crashing on non-HTTP scheme.
        val geoRedirect = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) {
            "geo:43.3183,-1.9812"
        }
        val parsed = geoRedirect.resolve("Donostia\nhttps://maps.app.goo.gl/xyz")
        assertNotNull(parsed)
        assertEquals(43.3183, parsed!!.latLng.lat, 1e-6)
        assertEquals(-1.9812, parsed.latLng.lng, 1e-6)
        assertEquals("Donostia", parsed.label)
    }

    @Test
    fun directionsFiltersInvalidWaypointsAndClampsOverlappingMultiStopLegs() = runTest {
        val noNetwork = Directions { error("Should not call network for invalid waypoints") }
        assertTrue(
            noNetwork.suggest(
                listOf(LatLng(Double.NaN, 0.0), LatLng(95.0, 0.0), LatLng(43.3183, -1.9812)),
                DirectionsMode.DRIVE,
            ).isEmpty(),
        )

        val leg1 = """
            {
              "itineraries": [{
                "startTime": "2026-12-25T10:00:00Z",
                "endTime": "2026-12-25T10:10:00Z",
                "legs": [{
                  "mode": "BUS",
                  "routeShortName": "1",
                  "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                  "to": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                  "startTime": "2026-12-25T10:00:00Z",
                  "endTime": "2026-12-25T10:10:00Z",
                  "intermediateStops": [
                    {"name": "Bad", "lat": 999.0, "lon": 0.0, "arrival": "2026-12-25T10:05:00Z"}
                  ],
                  "legGeometry": {"points": "", "precision": 6}
                }]
              }]
            }
        """.trimIndent()
        // Leg 2 starts 30 s before leg 1 ends (within pickEarliestLeg's 60 s tolerance): must clamp monotonically.
        val leg2 = """
            {
              "itineraries": [{
                "startTime": "2026-12-25T10:09:30Z",
                "endTime": "2026-12-25T10:20:00Z",
                "legs": [{
                  "mode": "BUS",
                  "routeShortName": "2",
                  "from": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                  "to": {"name": "C", "lat": 43.3250, "lon": -1.9580, "tz": "UTC"},
                  "startTime": "2026-12-25T10:09:30Z",
                  "endTime": "2026-12-25T10:20:00Z",
                  "legGeometry": {"points": "", "precision": 6}
                }]
              }]
            }
        """.trimIndent()
        var call = 0
        val directions = Directions { if (++call == 1) leg1 else leg2 }
        val result = directions.suggest(
            listOf(LatLng(43.3183, -1.9812), LatLng(43.3210, -1.9700), LatLng(43.3250, -1.9580)),
            DirectionsMode.TRANSIT,
        )
        assertEquals(1, result.size)
        val combined = result.first()
        assertEquals(2, combined.planned.trip.legs.size)
        // Invalid intermediate stop (lat 999.0) was dropped, leaving 1 stop count on leg 1.
        assertEquals(1, combined.planned.trip.legs[0].stops)
        // Leg 2 waited until clamped 600 s departure (instead of overlapping backward at 570 s) and travelled to C.
        assertTrue("Expected total duration > 600 s, got ${combined.seconds}", combined.seconds > 600.0)
        assertTrue(combined.planned.trip.legs.all { it.seconds > 0.0 })
    }

    @Test
    fun routePlannerFiltersInvalidStopsHandlesNullGeometryAndCachesValidSnaps() = runTest {
        var calls = 0
        val noNet = RoutePlanner {
            calls++
            error("Should not call network with < 2 valid stops")
        }
        val onlyOneValid = noNet.plan(
            listOf(RoutePoint(Double.NaN, 0.0), RoutePoint(95.0, 0.0), RoutePoint(43.3183, -1.9812)),
            TravelProfile.FOOT,
            snap = true,
        )
        assertFalse(onlyOneValid.snapped)
        assertEquals(1, onlyOneValid.points.size)
        assertEquals(0, calls)

        // Null geometry falls back cleanly to a straight path instead of crashing.
        val nullGeom = RoutePlanner { """{"routes":[{"geometry":null}]}""" }
        val fallback = nullGeom.plan(
            listOf(RoutePoint(43.3183, -1.9812), RoutePoint(Double.NaN, -1.9), RoutePoint(43.3210, -1.9700)),
            TravelProfile.CAR,
            snap = true,
        )
        assertFalse(fallback.snapped)
        assertTrue(fallback.points.size >= 2)
        assertTrue(fallback.points.all { it.lat.isFinite() && it.lng.isFinite() })

        // Valid snapped response is cached across repeat calls.
        var snapCalls = 0
        val planner = RoutePlanner {
            snapCalls++
            """{"routes":[{"geometry":{"coordinates":[[-1.9812,43.3183],[-1.9700,43.3210]]}}]}"""
        }
        val stops = listOf(RoutePoint(43.3183, -1.9812), RoutePoint(43.3210, -1.9700))
        val first = planner.plan(stops, TravelProfile.BIKE, snap = true)
        val second = planner.plan(stops, TravelProfile.BIKE, snap = true)
        assertTrue(first.snapped)
        assertEquals(first.points, second.points)
        assertEquals(1, snapCalls)
    }

    @Test
    fun buildingsAndGeocoderRejectInvalidCoordsAndFailFastOnNoRouteToHost() = runTest {
        var calls = 0
        val b = Buildings {
            calls++
            throw NoRouteToHostException("airplane mode")
        }
        assertNull(b.at(LatLng(Double.NaN, 0.0)))
        assertNull(b.at(LatLng(91.0, 0.0)))
        assertEquals(0, calls)

        var caughtNoRoute = false
        try {
            b.at(LatLng(43.3183, -1.9812))
        } catch (_: NoRouteToHostException) {
            caughtNoRoute = true
        }
        assertTrue(caughtNoRoute)
        assertEquals(1, calls)

        var geoCalls = 0
        val geocoder = Geocoder(fetch = { geoCalls++; "{}" }, minIntervalMs = 0L)
        assertNull(geocoder.nameOf(LatLng(Double.POSITIVE_INFINITY, -1.9)))
        assertEquals(0, geoCalls)
    }

    @Test
    fun httpRedirectResolutionAndSharedLocationResolverHandleLoopsSpoofedHostsAndNonHttpSchemes() = runTest {
        // Relative and geo: redirects resolve cleanly; intent:// and javascript: return null instead of throwing.
        assertEquals(
            "https://maps.google.com/maps?q=43.3183,-1.9812",
            Http.resolveRedirectLocation("https://maps.google.com/short", "/maps?q=43.3183,-1.9812"),
        )
        assertEquals(
            "geo:43.3183,-1.9812",
            Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "geo:43.3183,-1.9812"),
        )
        assertNull(Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "intent://maps.google.com/#Intent;end"))
        assertNull(Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "comgooglemaps://?q=Madrid"))
        assertNull(Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "   "))

        // Userinfo-spoofed host must NOT be treated as a trusted map host.
        val noFollow = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) {
            error("Should not follow spoofed host: $it")
        }
        assertNull(noFollow.resolve("https://maps.google.com:80@evil.example/maps?q=Madrid"))

        // Redirect cycle breaks immediately instead of burning MAX_HOPS round-trips.
        var hops = 0
        val loopy = SharedLocationResolver(Geocoder(fetch = { "[]" }, minIntervalMs = 0L)) { url ->
            hops++
            if (url.endsWith("/a")) "https://maps.app.goo.gl/b" else "https://maps.app.goo.gl/a"
        }
        assertNull(loopy.resolve("https://maps.app.goo.gl/a"))
        assertEquals(2, hops)
    }

    @Test
    fun directionsSurvivesMissingIntermediateStopTimestampsNullGeometryAndNegativeDurations() = runTest {
        // 1. Intermediate stops with missing or malformed timestamps must NOT drop the whole transit suggestion.
        val transitWithMissingStopTimes = """
            {
              "itineraries": [{
                "startTime": "2026-12-25T10:00:00Z",
                "endTime": "2026-12-25T10:15:00Z",
                "legs": [{
                  "mode": "BUS",
                  "routeShortName": "5",
                  "from": {"name": "Origin", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                  "to": {"name": "Dest", "lat": 43.3250, "lon": -1.9650, "tz": "UTC"},
                  "startTime": "2026-12-25T10:00:00Z",
                  "endTime": "2026-12-25T10:15:00Z",
                  "intermediateStops": [
                    {"name": "PassThrough", "lat": 43.3200, "lon": -1.9750},
                    {"name": "BadTime", "lat": 43.3210, "lon": -1.9720, "arrival": "not-a-timestamp"},
                    {"name": "GoodStop", "lat": 43.3220, "lon": -1.9700, "arrival": "2026-12-25T10:07:00Z"}
                  ],
                  "legGeometry": null
                }]
              }]
            }
        """.trimIndent()
        val transitResult = Directions { transitWithMissingStopTimes }
            .suggest(LatLng(43.3183, -1.9812), LatLng(43.3250, -1.9650), DirectionsMode.TRANSIT)
        assertEquals(1, transitResult.size)
        // Only the valid intermediate stop (GoodStop) + final alight stop are counted (2 stops).
        assertEquals(2, transitResult.first().planned.trip.legs.first().stops)

        // 2. Transitous HTTP 422 returns empty (no route) instead of throwing offline IOException.
        val noCoverage = Directions { throw HttpStatusException(422) }
        assertTrue(noCoverage.suggest(LatLng(43.3183, -1.9812), LatLng(43.3250, -1.9650), DirectionsMode.TRANSIT).isEmpty())

        // 3. Multi-stop pickEarliestLeg rejects negative-duration itineraries (endTime < startTime).
        val legWithNegativeFirst = """
            {
              "itineraries": [
                {
                  "startTime": "2026-12-25T10:20:00Z",
                  "endTime": "2026-12-25T10:05:00Z",
                  "legs": [{
                    "mode": "BUS",
                    "routeShortName": "Bad",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "startTime": "2026-12-25T10:20:00Z",
                    "endTime": "2026-12-25T10:05:00Z"
                  }]
                },
                {
                  "startTime": "2026-12-25T10:00:00Z",
                  "endTime": "2026-12-25T10:10:00Z",
                  "legs": [{
                    "mode": "BUS",
                    "routeShortName": "Good1",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                    "startTime": "2026-12-25T10:00:00Z",
                    "endTime": "2026-12-25T10:10:00Z"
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
                  "routeShortName": "Good2",
                  "from": {"name": "B", "lat": 43.3210, "lon": -1.9700, "tz": "UTC"},
                  "to": {"name": "C", "lat": 43.3250, "lon": -1.9580, "tz": "UTC"},
                  "startTime": "2026-12-25T10:12:00Z",
                  "endTime": "2026-12-25T10:20:00Z"
                }]
              }]
            }
        """.trimIndent()
        var call = 0
        val multi = Directions { if (++call == 1) legWithNegativeFirst else leg2 }.suggest(
            listOf(LatLng(43.3183, -1.9812), LatLng(43.3210, -1.9700), LatLng(43.3250, -1.9580)),
            DirectionsMode.TRANSIT,
        )
        assertEquals(1, multi.size)
        assertEquals("Good1", multi.first().planned.trip.legs[0].line)

        // 4. OSRM response containing a route with null geometry skips it and returns valid alternatives.
        val roadWithNullAlt = """
            {
              "routes": [
                {"geometry": null, "legs": []},
                {
                  "geometry": {"coordinates": [[-1.9812, 43.3183], [-1.9700, 43.3210]]},
                  "legs": [{"summary": "Main St", "annotation": {"speed": [-5.0]}}]
                }
              ]
            }
        """.trimIndent()
        val roadResult = Directions { roadWithNullAlt }
            .suggest(LatLng(43.3183, -1.9812), LatLng(43.3210, -1.9700), DirectionsMode.DRIVE)
        assertEquals(1, roadResult.size)
        assertEquals("Main St", roadResult.first().via)
        // Invalid/zero OSRM speed annotations must fall back to cruise speed (finite > 0.0), not crawl at 0.3 m/s.
        assertTrue(roadResult.first().planned.trip.limits.all { it.isFinite() && it > 0.0 })
        assertTrue("Expected normal drive duration, got ${roadResult.first().seconds}s", roadResult.first().seconds < 300.0)
    }

    @Test
    fun sharedLocationResolverHandlesMultiUrlProseEmbeddedGeoAndAppleMapsAddress() = runTest {
        val geocoder = Geocoder(
            fetch = {
                """[{"lat":"40.4155","lon":"-3.7074","name":"Plaza Mayor","display_name":"Plaza Mayor, Madrid, Spain"}]"""
            },
            minIntervalMs = 0L,
        )

        // 1. Multi-URL prose: skips non-map website URL and follows the map short link.
        val multiUrl = SharedLocationResolver(geocoder) { url ->
            assertEquals("https://maps.app.goo.gl/xyz", url)
            "https://www.google.com/maps/place/Cafe/@43.3183,-1.9812,17z/data=!3d43.3183!4d-1.9812"
        }
        val fromProse = multiUrl.resolve("Menu: https://cafe.example/menu\nMap: https://maps.app.goo.gl/xyz)")
        assertNotNull(fromProse)
        assertEquals(43.3183, fromProse!!.latLng.lat, 1e-6)
        assertEquals("Cafe", fromProse.label)

        // 2. Embedded geo:0,0?q=... after leading prose resolves via geocoder.
        val geoProse = SharedLocationResolver(geocoder) { error("Should not HTTP-redirect a geo: URI") }
        val fromGeo = geoProse.resolve("Meet us here:\ngeo:0,0?q=Plaza+Mayor+Madrid")
        assertNotNull(fromGeo)
        assertEquals(40.4155, fromGeo!!.latLng.lat, 1e-6)
        assertEquals("Plaza Mayor Madrid", fromGeo.label)

        // 3. Apple Maps ?address= link without coordinates resolves via address fallback.
        val apple = SharedLocationResolver(geocoder) { null }
        val fromApple = apple.resolve("https://maps.apple.com/?address=Plaza%20Mayor%2C%20Madrid")
        assertNotNull(fromApple)
        assertEquals(40.4155, fromApple!!.latLng.lat, 1e-6)
        assertEquals("Plaza Mayor", fromApple.label)

        // 4. Leading comma query falls back to geocoder place name instead of empty label.
        val leadingComma = apple.resolve("https://maps.apple.com/?address=%2C%20Madrid")
        assertNotNull(leadingComma)
        assertEquals("Plaza Mayor", leadingComma!!.label)
    }

    @Test
    fun httpReadBoundedRejectsOversizedPayloadsAndSharedResolverBlocksBackslashAndHugeInput() = runTest {
        // Exact limit passes; 1 byte over limit throws IOException without unbounded buffering.
        val exact = Http.readBounded(ByteArrayInputStream(ByteArray(1024) { 7 }), maxBytes = 1024)
        assertEquals(1024, exact.size)
        var overflowed = false
        try {
            Http.readBounded(ByteArrayInputStream(ByteArray(1025) { 7 }), maxBytes = 1024)
        } catch (_: IOException) {
            overflowed = true
        }
        assertTrue(overflowed)

        // Backslash authority-parser differential and userinfo URLs must be rejected with 0 network calls.
        val strict = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) {
            error("Should not follow spoofed host: $it")
        }
        assertNull(strict.resolve("https://evil.example\\@maps.google.com/maps?q=Madrid"))
        assertNull(strict.resolve("https://user@maps.google.com/maps?q=Madrid"))

        // Oversized (>8 KB) shared text is truncated safely before regex scanning.
        val hugePayload = "a".repeat(9_000) + " https://maps.app.goo.gl/buried"
        assertNull(strict.resolve(hugePayload))
    }

    @Test
    fun geocoderReverseCachesQuantizedGridOfflineAndSharedResolverAllowsWazeBingHere() = runTest {
        var calls = 0
        var offline = false
        val geocoder = Geocoder(
            fetch = {
                calls++
                if (offline) throw UnknownHostException("offline")
                """{"lat":"43.3183","lon":"-1.9812","name":"La Concha","display_name":"La Concha, Donostia"}"""
            },
            minIntervalMs = 0L,
        )

        // First call populates quantized (~11 m) reverse cache; nearby spot hits cache even when offline.
        assertEquals("La Concha", geocoder.nameOf(LatLng(43.31831, -1.98121)))
        assertEquals(1, calls)
        offline = true
        assertEquals("La Concha", geocoder.nameOf(LatLng(43.31832, -1.98122)))
        assertEquals(1, calls)

        // Waze, Bing, and HERE short links are followed while lookalikes are rejected.
        val waze = SharedLocationResolver(geocoder) { url ->
            assertEquals("https://ul.waze.com/ul?preview_venue_id=123", url)
            "https://www.google.com/maps/@43.3183,-1.9812,17z"
        }
        val parsedWaze = waze.resolve("https://ul.waze.com/ul?preview_venue_id=123")
        assertNotNull(parsedWaze)
        assertEquals(43.3183, parsedWaze!!.latLng.lat, 1e-6)

        val here = SharedLocationResolver(geocoder) { url ->
            assertEquals("https://share.here.com/p/s-abc", url)
            "geo:40.4168,-3.7038"
        }
        val parsedHere = here.resolve("https://share.here.com/p/s-abc")
        assertNotNull(parsedHere)
        assertEquals(40.4168, parsedHere!!.latLng.lat, 1e-6)

        val strict = SharedLocationResolver(geocoder) { error("Should not follow lookalike host: $it") }
        assertNull(strict.resolve("https://evilwaze.com/ul?x=1"))
        assertNull(strict.resolve("https://bing.com.evil.example/maps"))
    }

    @Test
    fun httpParsesRetryAfterComputesRetryBackoffAndBlocksHttpsDowngrade() {
        val nowMs = Instant.parse("2026-10-21T07:28:00Z").toEpochMilli()

        // Delta-seconds and RFC-1123 HTTP-date Retry-After parsing.
        assertEquals(3_000L, Http.parseRetryAfterMs("3", nowMs))
        assertEquals(0L, Http.parseRetryAfterMs("0", nowMs))
        assertNull(Http.parseRetryAfterMs("-5", nowMs))
        assertNull(Http.parseRetryAfterMs("not-a-date", nowMs))
        assertNull(Http.parseRetryAfterMs("   ", nowMs))
        assertEquals(10_000L, Http.parseRetryAfterMs("Wed, 21 Oct 2026 07:28:10 GMT", nowMs))
        assertEquals(0L, Http.parseRetryAfterMs("Wed, 21 Oct 2026 07:27:00 GMT", nowMs))

        // Retry policy: only 429 and 500/502/503/504 retry; Retry-After capped at 5s and >15s bails fast.
        assertEquals(2_000L, Http.retryDelayMs(429, attempt = 0, retryAfterMs = 2_000L))
        assertEquals(Http.MAX_RETRY_DELAY_MS, Http.retryDelayMs(429, attempt = 0, retryAfterMs = 12_000L))
        assertNull(Http.retryDelayMs(429, attempt = 0, retryAfterMs = 30_000L))
        assertEquals(400L, Http.retryDelayMs(429, attempt = 0, retryAfterMs = null))
        assertEquals(1_000L, Http.retryDelayMs(503, attempt = 1, retryAfterMs = null))
        assertEquals(2_500L, Http.retryDelayMs(504, attempt = 2, retryAfterMs = null))
        assertEquals(400L, Http.retryDelayMs(500, attempt = 0, retryAfterMs = null))
        assertEquals(400L, Http.retryDelayMs(502, attempt = 0, retryAfterMs = null))
        assertNull(Http.retryDelayMs(400, attempt = 0))
        assertNull(Http.retryDelayMs(401, attempt = 0))
        assertNull(Http.retryDelayMs(403, attempt = 0))
        assertNull(Http.retryDelayMs(404, attempt = 0))
        assertNull(Http.retryDelayMs(422, attempt = 0))

        // Redirect scheme rules: block HTTPS -> HTTP downgrade; allow HTTPS -> HTTPS, HTTP -> HTTPS, HTTP -> HTTP, geo:.
        assertNull(Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "http://maps.google.com/?q=Madrid"))
        assertEquals(
            "https://maps.google.com/?q=Madrid",
            Http.resolveRedirectLocation("http://maps.app.goo.gl/abc", "https://maps.google.com/?q=Madrid"),
        )
        assertEquals(
            "https://maps.google.com/?q=Madrid",
            Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "https://maps.google.com/?q=Madrid"),
        )
        assertEquals(
            "http://localhost:8080/next",
            Http.resolveRedirectLocation("http://localhost:8080/start", "/next"),
        )
        assertEquals(
            "geo:43.3183,-1.9812",
            Http.resolveRedirectLocation("https://maps.app.goo.gl/abc", "geo:43.3183,-1.9812"),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun geocoderCancelledWaitersDoNotBurnRateLimitSlotsAndBuildingsFailsOverImmediately() = runTest {
        var calls = 0
        val geocoder = Geocoder(
            fetch = {
                calls++
                """[{"lat":"43.3183","lon":"-1.9812","name":"Donostia","display_name":"Donostia, Spain"}]"""
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 1_000L,
        )
        assertEquals(1, geocoder.search("Donostia").size)
        assertEquals(1, calls)

        // Cancel 3 queued searches before the 1s window expires; none should advance nextAllowedNs.
        val queued = listOf("Bilbao", "Madrid", "Sevilla").map { q -> launch { geocoder.search(q) } }
        advanceTimeBy(200L)
        runCurrent()
        queued.forEach { it.cancel() }
        queued.forEach { it.join() }
        assertEquals(1, calls)

        // At t = 1000 ms, the next real search must run immediately with zero extra penalty delay.
        advanceTimeBy(800L)
        runCurrent()
        val before = currentTime
        assertEquals(1, geocoder.search("Valencia").size)
        assertEquals(before, currentTime)
        assertEquals(2, calls)

        // Buildings rotates immediately from mirror 1 (503) to mirror 2 (429) to mirror 3 (200).
        val hosts = mutableListOf<String>()
        val buildings = Buildings { url ->
            hosts += url.substringAfter("https://").substringBefore('/')
            when (hosts.size) {
                1 -> throw HttpStatusException(503)
                2 -> throw HttpStatusException(429, retryAfterMs = 5_000L)
                else -> """{"elements":[]}"""
            }
        }
        assertNull(buildings.at(LatLng(43.3183, -1.9812)))
        assertEquals(3, hosts.take(3).distinct().size)
        assertEquals("the wider look goes straight to the one that answered", listOf(hosts[2]), hosts.drop(3))
    }

    @Test
    fun sharedLocationResolverUnwrapsEuConsentRedirectsAndBlocksUntrustedTargets() = runTest {
        val target = "https://www.google.com/maps/place/La+Concha/@43.3183,-1.9812,17z"
        val encoded = "https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FLa%2BConcha%2F%4043.3183%2C-1.9812%2C17z"
        val consent = "https://consent.google.com/ml?continue=$encoded&gl=ES"

        assertEquals(target, SharedLocationResolver.unwrapConsentUrl(consent))
        assertEquals(target, SharedLocationResolver.unwrapConsentUrl("https://consent.google.es/m?continue=$encoded"))
        assertNull(SharedLocationResolver.unwrapConsentUrl("https://consent.google.com/ml?continue=https%3A%2F%2Fevil.example%2Fmaps"))
        assertNull(SharedLocationResolver.unwrapConsentUrl("https://consent.google.com/ml?continue=http%3A%2F%2Fmaps.google.com%2F%3Fq%3DMadrid"))
        assertNull(SharedLocationResolver.unwrapConsentUrl("https://evil.example/ml?continue=$encoded"))
        assertNull(SharedLocationResolver.unwrapConsentUrl("https://consent.google.com/ml?continue=%ZZ"))

        val resolver = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) { url ->
            if (url == "https://maps.app.goo.gl/euShort") consent else null
        }
        val fromShort = requireNotNull(resolver.resolve("https://maps.app.goo.gl/euShort"))
        assertEquals(43.3183, fromShort.latLng.lat, 1e-5)
        assertEquals(-1.9812, fromShort.latLng.lng, 1e-5)
        assertEquals("La Concha", fromShort.label)

        val directConsent = requireNotNull(resolver.resolve(consent))
        assertEquals(43.3183, directConsent.latLng.lat, 1e-5)
        assertEquals(-1.9812, directConsent.latLng.lng, 1e-5)

        // Pre-allocation Content-Length guard accepts unknown (-1) and within-limit sizes, rejects oversized.
        Http.checkContentLength(-1L, maxBytes = 1024)
        Http.checkContentLength(1024L, maxBytes = 1024)
        var rejected = false
        try {
            Http.checkContentLength(1025L, maxBytes = 1024)
        } catch (_: IOException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun geocoderEnforcesNominatim429CooldownInlineRetryAndRapidCancellation() = runTest {
        // Pure cooldown policy bounds.
        assertEquals(5_000L, Geocoder.computeRateLimitCooldownMs(429, null))
        assertEquals(3_000L, Geocoder.computeRateLimitCooldownMs(429, 3_000L))
        assertEquals(2_000L, Geocoder.computeRateLimitCooldownMs(429, 500L))
        assertEquals(60_000L, Geocoder.computeRateLimitCooldownMs(429, 120_000L))
        assertEquals(2_000L, Geocoder.computeRateLimitCooldownMs(503, null))
        assertNull(Geocoder.computeRateLimitCooldownMs(400, 5_000L))
        assertNull(Geocoder.computeRateLimitCooldownMs(404, null))

        // 1. Short 429 Retry-After (3s <= 5s) retries once inline after waiting >= 3s.
        var shortCalls = 0
        val shortTimes = mutableListOf<Long>()
        val retrying = Geocoder(
            fetch = {
                shortTimes += currentTime
                if (++shortCalls == 1) throw HttpStatusException(429, retryAfterMs = 3_000L)
                """[{"lat":"43.3183","lon":"-1.9812","name":"Donostia","display_name":"Donostia, Spain"}]"""
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 1_000L,
        )
        val found = retrying.search("Donostia")
        assertEquals(1, found.size)
        assertEquals(2, shortCalls)
        assertTrue("Expected >= 3000 ms between 429 and retry, got ${shortTimes[1] - shortTimes[0]}", shortTimes[1] - shortTimes[0] >= 3_000L)

        // 2. Long 429 Retry-After (30s > 5s) fails fast AND advances shared cooldown for subsequent callers;
        // cancelling a waiter during that cooldown does not stack additional delay.
        var longCalls = 0
        var lastCallAt = -1L
        val throttled = Geocoder(
            fetch = {
                longCalls++
                lastCallAt = currentTime
                if (longCalls == 1) throw HttpStatusException(429, retryAfterMs = 30_000L)
                """{"lat":"43.3183","lon":"-1.9812","name":"La Concha","display_name":"La Concha, Donostia"}"""
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 1_000L,
        )
        val t0 = currentTime
        var threw429 = false
        try {
            throttled.search("RateLimited")
        } catch (e: SearchBusyException) {
            threw429 = (e.cause as? HttpStatusException)?.code == 429
        }
        assertTrue(threw429)
        assertEquals(1, longCalls)
        assertEquals(t0, currentTime) // failed fast without stalling 30s

        // Launch and cancel a lookup during the 30s cooldown: must not send any request or push cooldown further.
        val cancelledJob = launch { throttled.nameOf(LatLng(10.0, 10.0)) }
        advanceTimeBy(5_000L)
        runCurrent()
        cancelledJob.cancel()
        cancelledJob.join()
        assertEquals(1, longCalls)

        // Subsequent reverse geocode waits for the remaining 25s of the shared 30s cooldown, then succeeds.
        val name = throttled.nameOf(LatLng(43.3183, -1.9812))
        assertEquals("La Concha", name)
        assertEquals(2, longCalls)
        assertTrue("Expected shared 30s cooldown, got ${lastCallAt - t0}", lastCallAt - t0 >= 30_000L)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun elevationClearMemoryPreventsInFlightTileFromRepopulatingCachesAndDirectionsSkipsMalformedItinerary() = runTest {
        val dir = Files.createTempDirectory("pinpoint-ele-race").toFile()
        try {
            val disk = DiskTileCache(dir)
            val gate = CompletableDeferred<ByteArray>()
            val fetchStarted = CompletableDeferred<Unit>()
            var fetchCount = 0
            val fixedTile = object : ElevationTile {
                override val width = 2
                override val height = 2
                override fun heightAt(x: Int, y: Int): Double = 120.0
            }
            val elevation = Elevation(
                context = null,
                disk = disk,
                dispatcher = StandardTestDispatcher(testScheduler),
                fetchTile = {
                    val call = ++fetchCount
                    if (call == 1) {
                        fetchStarted.complete(Unit)
                        gate.await()
                    } else {
                        byteArrayOf(1, 2, 3, 4)
                    }
                },
                decodeTile = { if (it.isNotEmpty()) fixedTile else null },
            )
            val spot = LatLng(43.3183, -1.9812)
            val key = elevation.tileCoord(spot).key

            val inFlight = async { elevation.at(spot) }
            runCurrent()
            fetchStarted.await()

            // Clear cache while fetch #1 is suspended in flight.
            elevation.clearMemory()
            gate.complete(byteArrayOf(1, 2, 3, 4))

            assertEquals(120.0, requireNotNull(inFlight.await()), 1e-6)
            assertFalse("Stale in-flight tile must not repopulate disk after clearMemory()", disk.contains(key))

            // Second lookup must re-fetch rather than serving a stale in-memory entry.
            assertEquals(120.0, requireNotNull(elevation.at(spot)), 1e-6)
            assertEquals(2, fetchCount)
            assertTrue("Fresh post-clear fetch should cache normally", disk.contains(key))
        } finally {
            dir.deleteRecursively()
        }

        // Directions.transit() skips a single itinerary with malformed timestamps instead of aborting valid siblings.
        val mixedTransit = """
            {
              "itineraries": [
                {
                  "startTime": "not-a-timestamp",
                  "endTime": "2026-12-25T10:15:00Z",
                  "legs": [{
                    "mode": "BUS",
                    "routeShortName": "Broken",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3250, "lon": -1.9650, "tz": "UTC"},
                    "startTime": "bad",
                    "endTime": "2026-12-25T10:15:00Z"
                  }]
                },
                {
                  "startTime": "2026-12-25T10:00:00Z",
                  "endTime": "2026-12-25T10:15:00Z",
                  "legs": [{
                    "mode": "BUS",
                    "routeShortName": "Valid5",
                    "from": {"name": "A", "lat": 43.3183, "lon": -1.9812, "tz": "UTC"},
                    "to": {"name": "B", "lat": 43.3250, "lon": -1.9650, "tz": "UTC"},
                    "startTime": "2026-12-25T10:00:00Z",
                    "endTime": "2026-12-25T10:15:00Z"
                  }]
                }
              ]
            }
        """.trimIndent()
        val suggestions = Directions { mixedTransit }
            .suggest(LatLng(43.3183, -1.9812), LatLng(43.3250, -1.9650), DirectionsMode.TRANSIT)
        assertEquals(1, suggestions.size)
        assertEquals("Valid5", suggestions.first().planned.trip.legs.first().line)
    }

    @Test
    fun networkClientsGuardPolylineCapRoadSpeedsRouteColorsTileBoundsAndMalformedPayloads() = runTest {
        // 1. Directions.decode caps hostile multi-hundred-thousand-point polylines at MAX_POLYLINE_POINTS.
        val hugePolyline = "??".repeat(Directions.MAX_POLYLINE_POINTS + 5_000)
        val decoded = Directions.decode(hugePolyline, precision = 5)
        assertEquals(Directions.MAX_POLYLINE_POINTS, decoded.size)

        // 2. sanitizeRoadSpeed rejects extreme/non-finite OSRM annotations and preserves realistic speeds.
        assertEquals(10.0, Directions.sanitizeRoadSpeed(10.0, fallbackMps = 13.8), 1e-6)
        assertEquals(13.8, Directions.sanitizeRoadSpeed(1e9, fallbackMps = 13.8), 1e-6)
        assertEquals(13.8, Directions.sanitizeRoadSpeed(1e-5, fallbackMps = 13.8), 1e-6)
        assertEquals(13.8, Directions.sanitizeRoadSpeed(-5.0, fallbackMps = 13.8), 1e-6)
        assertEquals(13.8, Directions.sanitizeRoadSpeed(Double.NaN, fallbackMps = 13.8), 1e-6)

        // 3. parseRgbHex handles optional '#' prefix and rejects short, non-hex, and negative values.
        assertEquals(0xFF00AA, Directions.parseRgbHex("#FF00AA"))
        assertEquals(0x00FF00, Directions.parseRgbHex("00ff00"))
        assertNull(Directions.parseRgbHex("-00001"))
        assertNull(Directions.parseRgbHex("12345"))
        assertNull(Directions.parseRgbHex("#GGGGGG"))
        assertNull(Directions.parseRgbHex(null))

        // 4. Elevation decompression-bomb dimension guard allows 256..1024 and rejects <= 0 or > 1024.
        assertTrue(Elevation.isValidTileDimensions(256, 256))
        assertTrue(Elevation.isValidTileDimensions(1024, 1024))
        assertFalse(Elevation.isValidTileDimensions(0, 256))
        assertFalse(Elevation.isValidTileDimensions(-1, -1))
        assertFalse(Elevation.isValidTileDimensions(16384, 16384))
        assertEquals(2 * 1024 * 1024, Elevation.MAX_TILE_BYTES)

        // 5. Buildings handles malformed Overpass JSON (non-array elements, missing geometry, invalid coords) gracefully.
        val badOverpass = Buildings { """{"elements": "not-an-array"}""" }
        var threwBadOverpass = false
        try {
            badOverpass.at(LatLng(43.3183, -1.9812))
        } catch (_: IOException) {
            threwBadOverpass = true
        }
        assertTrue(threwBadOverpass)

        val emptyGeomOverpass = Buildings {
            """{"elements":[{"tags":{"building":"yes"},"geometry":[{"lat":999.0,"lon":0.0}]}]}"""
        }
        assertNull(emptyGeomOverpass.at(LatLng(43.3183, -1.9812)))

        // 6. Geocoder ignores non-numeric lat/lon hits and handles malformed JSON cleanly.
        val badCoordsGeo = Geocoder(
            fetch = {
                """[{"lat":"NaN","lon":"-1.9","name":"Bad1"},{"lat":"abc","lon":"def","name":"Bad2"},{"lat":"43.3183","lon":"-1.9812","name":"Good","display_name":"Good, City"}]"""
            },
            minIntervalMs = 0L,
        )
        val geoHits = badCoordsGeo.search("test")
        assertEquals(1, geoHits.size)
        assertEquals("Good", geoHits.first().name)
    }

    @Test
    fun networkUrlBuildersAndHostAllowlistsStaySafeUnderGermanAndTurkishLocales() = runTest {
        val original = Locale.getDefault()
        try {
            // 1. German comma-decimal locale: every network URL must format coordinates with '.' never ','.
            Locale.setDefault(Locale.GERMANY)
            val urls = mutableListOf<String>()
            val p1 = LatLng(43.3183, -1.9812)
            val p2 = LatLng(43.3250, -1.9650)

            Directions { url -> urls += url; """{"routes":[]}""" }.suggest(p1, p2, DirectionsMode.WALK)
            Directions { url -> urls += url; """{"itineraries":[]}""" }.suggest(p1, p2, DirectionsMode.TRANSIT)
            Geocoder(fetch = { url -> urls += url; "{}" }, minIntervalMs = 0L).nameOf(p1)
            Buildings { url -> urls += url; """{"elements":[]}""" }.at(p1)
            RoutePlanner { url -> urls += url; """{"routes":[]}""" }
                .plan(listOf(RoutePoint(p1.lat, p1.lng), RoutePoint(p2.lat, p2.lng)), TravelProfile.CAR, snap = true)

            assertEquals(6, urls.size)
            for (url in urls) {
                assertTrue("Expected dot-formatted latitude in $url", "43.3183" in url || "43.3183" in url.replace("%2C", ","))
                assertFalse("Unexpected German comma-decimal in $url", "43,3183" in url || "43%2C3183" in url)
            }

            // 2. Turkish locale (dotless 'ı'): uppercase host allowlists & consent unwrapping must still match.
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertTrue(SharedLocationResolver.isMapHost("https://MAPS.APPLE.COM/?ll=43.3183,-1.9812"))
            assertTrue(SharedLocationResolver.isMapHost("https://MAPS.GOOGLE.COM/maps?q=43.3183,-1.9812"))
            assertTrue(SharedLocationResolver.isMapHost("https://WWW.BING.COM/maps?cp=43.3183~-1.9812"))
            assertEquals(
                "https://MAPS.GOOGLE.COM/?q=43.3183,-1.9812",
                SharedLocationResolver.unwrapConsentUrl(
                    "https://CONSENT.GOOGLE.COM/ml?continue=https%3A%2F%2FMAPS.GOOGLE.COM%2F%3Fq%3D43.3183%2C-1.9812",
                ),
            )
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun aSharedMapLinkWithoutEncryptionIsOpenedWithIt() = runTest {
        val opened = ArrayList<String>()
        val resolver = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) { opened += it; "geo:43.3183,-1.9812" }
        assertNotNull(resolver.resolve("HTTP://goo.gl/maps/abc"))
        assertEquals(listOf("https://goo.gl/maps/abc"), opened)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aSearchDoesNotWaitOutALongPauseTheServerAskedFor() = runTest {
        var calls = 0
        val geocoder = Geocoder(
            fetch = { calls++; throw HttpStatusException(429, retryAfterMs = 60_000L) },
            nanoClock = { currentTime * 1_000_000L },
        )
        for (attempt in 1..3) {
            try {
                geocoder.search("Madrid $attempt")
                fail("Expected the search to be refused")
            } catch (_: SearchBusyException) {
            }
        }
        assertEquals("the server is left alone", 1, calls)
        assertEquals("and nobody waits", 0L, currentTime)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun geocoderCapsConsecutive429Propagates500FormatsFallbackNamesAndEvictsLru() = runTest {
        // 1. Consecutive 429s retry once after >= 2s virtual time then throw SearchBusyException with calls == 2.
        var busyCalls = 0
        val busyGeo = Geocoder(
            fetch = {
                busyCalls++
                throw HttpStatusException(429, retryAfterMs = 2_000L)
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 0L,
        )
        val t0 = currentTime
        var threwBusy = false
        try {
            busyGeo.search("Madrid")
        } catch (_: SearchBusyException) {
            threwBusy = true
        }
        assertTrue(threwBusy)
        assertEquals(2, busyCalls)
        assertTrue("Expected >= 2000ms retry delay, got ${currentTime - t0}", currentTime - t0 >= 2_000L)

        // 2. Non-rate-limit HTTP 500 propagates directly with 1 call and zero cooldown; malformed JSON -> IOException("Unexpected answer").
        var errCalls = 0
        val errGeo = Geocoder(
            fetch = {
                errCalls++
                when (errCalls) {
                    1 -> throw HttpStatusException(500)
                    2 -> "{not json"
                    else -> """[{"lat":"40.4","lon":"-3.7","name":"Sol","display_name":"Sol, Madrid"}]"""
                }
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 0L,
        )
        val before500 = currentTime
        var got500 = false
        try {
            errGeo.search("ServerErr")
        } catch (e: HttpStatusException) {
            got500 = e.code == 500
        }
        assertTrue(got500)
        assertEquals(1, errCalls)
        assertEquals(before500, currentTime)

        var badJsonMsg: String? = null
        try {
            errGeo.search("BadJson")
        } catch (e: IOException) {
            badJsonMsg = e.message
        }
        assertEquals("Unexpected answer", badJsonMsg)

        // 3. nameOf swallows IOException without caching null so subsequent online call succeeds.
        var online = false
        val revGeo = Geocoder(
            fetch = {
                if (!online) throw IOException("offline")
                """{"lat":"40.4","lon":"-3.7","name":"Sol","display_name":"Sol, Madrid"}"""
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 0L,
        )
        assertNull(revGeo.nameOf(LatLng(40.4, -3.7)))
        online = true
        assertEquals("Sol", revGeo.nameOf(LatLng(40.4, -3.7)))

        // 4. Fallback naming from display_name, blank fallback to "Unnamed place", and distinctBy deduplication.
        val fmtGeo = Geocoder(
            fetch = {
                """[
                    {"lat":"40.4","lon":"-3.7","name":"","display_name":"10, Downing, London"},
                    {"lat":"40.4","lon":"-3.7","name":"10 Downing","display_name":"10, Downing, London"},
                    {"lat":"40.5","lon":"-3.8","name":" ","display_name":""}
                ]"""
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 0L,
        )
        val formatted = fmtGeo.search("Downing")
        assertEquals(2, formatted.size)
        assertEquals(SearchResult("10 Downing", "London", LatLng(40.4, -3.7)), formatted[0])
        assertEquals(SearchResult("Unnamed place", "", LatLng(40.5, -3.8)), formatted[1])

        // 5. Search LRU capacity (40): 41st distinct query evicts q0 while keeping q40 cached.
        var lruCalls = 0
        val lruGeo = Geocoder(
            fetch = {
                lruCalls++
                """[{"lat":"40.4","lon":"-3.7","name":"Hit","display_name":"Hit"}]"""
            },
            nanoClock = { currentTime * 1_000_000L },
            minIntervalMs = 0L,
        )
        for (i in 0..40) lruGeo.search("q$i")
        assertEquals(41, lruCalls)
        lruGeo.search("q40")
        assertEquals("q40 should hit LRU cache", 41, lruCalls)
        lruGeo.search("q0")
        assertEquals("q0 should have been evicted from 40-entry LRU", 42, lruCalls)
    }

    @Test
    fun sharedLocationResolverBlocksNonMapRedirectTargetsAndRetriesCommaStrippedAddressLookup() = runTest {
        // 1. Untrusted non-map redirect target is dropped with 0 geocoder calls.
        val queries = mutableListOf<String>()
        val geocoder = Geocoder(
            fetch = { url ->
                queries += url
                when {
                    url.contains("Cafe") -> "[]"
                    url.contains("Calle") -> """[{"lat":"40.4168","lon":"-3.7038","name":"Calle Mayor 1","display_name":"Calle Mayor 1, Madrid"}]"""
                    else -> "[]"
                }
            },
            minIntervalMs = 0L,
        )
        val hijack = SharedLocationResolver(geocoder) { "https://evil.example/?q=Madrid" }
        assertNull(hijack.resolve("https://maps.app.goo.gl/hijack"))
        assertTrue(queries.isEmpty())

        // 2. Query-only map redirect falls back to two-attempt comma-stripped lookUp while keeping original label.
        val placeResolver = SharedLocationResolver(geocoder) { url ->
            if (url == "https://maps.app.goo.gl/place") {
                "https://www.google.com/maps/place/Cafe+Sol,+Calle+Mayor+1,+Madrid/"
            } else null
        }
        val place = requireNotNull(placeResolver.resolve("https://maps.app.goo.gl/place"))
        assertEquals(2, queries.size)
        assertTrue(queries[0].contains("Cafe"))
        assertFalse(queries[1].contains("Cafe"))
        assertEquals(40.4168, place.latLng.lat, 1e-6)
        assertEquals(-3.7038, place.latLng.lng, 1e-6)
        assertEquals("Cafe Sol", place.label)

        // 3. Malformed percent-encoding in Apple Maps ?address= falls back to raw string without throwing.
        queries.clear()
        val malformed = requireNotNull(placeResolver.resolve("https://maps.apple.com/?address=Calle%20Mayor%ZZ"))
        assertEquals(40.4168, malformed.latLng.lat, 1e-6)
        assertEquals(1, queries.size)
    }

    @Test
    fun sharedLocationResolverPrioritizesDedicatedMapLinksOverNonMapUrlsOnSameHost() = runTest {
        val followed = mutableListOf<String>()
        val resolver = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) { url ->
            followed += url
            when (url) {
                "https://maps.app.goo.gl/spot" -> "https://www.google.com/maps/@43.3183,-1.9812,17z"
                else -> null
            }
        }
        // meet.google.com precedes maps.app.goo.gl in shared message; dedicated map URL must be resolved first.
        val fromInvite = requireNotNull(
            resolver.resolve("Join call https://meet.google.com/abc-defg-hij then meet at https://maps.app.goo.gl/spot"),
        )
        assertEquals(43.3183, fromInvite.latLng.lat, 1e-6)
        assertEquals(-1.9812, fromInvite.latLng.lng, 1e-6)
        assertEquals(listOf("https://maps.app.goo.gl/spot"), followed)

        // Direct dedicated map link after generic www.google.com link resolves directly without network.
        followed.clear()
        val direct = requireNotNull(
            resolver.resolve("Notes https://www.google.com/search?q=coffee and https://maps.apple.com/?ll=40.4168,-3.7038"),
        )
        assertEquals(40.4168, direct.latLng.lat, 1e-6)
        assertEquals(-3.7038, direct.latLng.lng, 1e-6)
        assertTrue(followed.isEmpty())

        // However many other links come first, the map link is still among the few that are followed.
        followed.clear()
        val crowded = (1..6).joinToString(" ") { "https://docs.google.com/document/$it" }
        val late = requireNotNull(resolver.resolve("$crowded https://maps.app.goo.gl/spot"))
        assertEquals(43.3183, late.latLng.lat, 1e-6)
        assertEquals(listOf("https://maps.app.goo.gl/spot"), followed)

        // Offline IOException propagates when all candidate links fail with network errors.
        val offlineResolver = SharedLocationResolver(Geocoder(minIntervalMs = 0L)) { throw IOException("offline") }
        var threwIo = false
        try {
            offlineResolver.resolve("See https://meet.google.com/abc and https://maps.app.goo.gl/spot")
        } catch (_: IOException) {
            threwIo = true
        }
        assertTrue(threwIo)
    }
}

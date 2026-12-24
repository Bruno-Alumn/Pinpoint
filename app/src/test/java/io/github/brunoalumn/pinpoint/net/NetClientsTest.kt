package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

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
        assertEquals(2, calls)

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
}

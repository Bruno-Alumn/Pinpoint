package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.GpxCodec
import io.github.brunoalumn.pinpoint.core.GpxException
import io.github.brunoalumn.pinpoint.core.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxCodecTest {
    private fun gpx(body: String) =
        "<?xml version=\"1.0\"?><gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\">$body</gpx>"

    @Test fun `track points with elevation`() {
        val doc = GpxCodec.parse(gpx("""<trk><name>Hill</name><trkseg><trkpt lat="40.1" lon="-3.1"><ele>650.5</ele><time>2026-01-01T00:00:00Z</time></trkpt><trkpt lat="40.2" lon="-3.2"/></trkseg></trk>"""))
        assertEquals("Hill", doc.name)
        assertEquals(listOf(RoutePoint(40.1, -3.1, 650.5), RoutePoint(40.2, -3.2)), doc.track)
        assertTrue(doc.isTrack)
    }

    @Test fun `segments are joined`() {
        val doc = GpxCodec.parse(gpx("""<trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="2" lon="2"/></trkseg><trkseg><trkpt lat="3" lon="3"/></trkseg></trk>"""))
        assertEquals(3, doc.path.size)
    }

    @Test fun `route points and waypoints`() {
        val doc = GpxCodec.parse(gpx("""<wpt lat="5" lon="6"><name>Café</name></wpt><rte><name>Plan</name><rtept lat="1" lon="2"><name>Start</name></rtept><rtept lat="3" lon="4"/></rte>"""))
        assertEquals("Start", doc.route[0].name)
        assertEquals("Café", doc.waypoints.single().name)
        assertEquals("a route beats loose waypoints", doc.route, doc.path)
        assertFalse(doc.isTrack)
    }

    @Test fun `waypoints alone make a path`() {
        assertEquals(2, GpxCodec.parse(gpx("""<wpt lat="5" lon="6"/><wpt lat="7" lon="8"/>""")).path.size)
    }

    @Test fun `a prefixed namespace still parses`() {
        val doc = GpxCodec.parse("""<g:gpx xmlns:g="http://www.topografix.com/GPX/1/1"><g:trk><g:trkseg><g:trkpt lat="1" lon="2"/><g:trkpt lat="3" lon="4"/></g:trkseg></g:trk></g:gpx>""")
        assertEquals(2, doc.track.size)
    }

    @Test fun `bad points are skipped`() {
        val doc = GpxCodec.parse(gpx("""<trk><trkseg><trkpt lat="1" lon="2"/><trkpt lat="abc" lon="2"/><trkpt lat="95" lon="2"/><trkpt lon="2"/><trkpt lat="3" lon="4"><ele>high</ele></trkpt></trkseg></trk>"""))
        assertEquals(listOf(RoutePoint(1.0, 2.0), RoutePoint(3.0, 4.0)), doc.track)
    }

    @Test fun `a round trip keeps everything`() {
        val path = listOf(
            RoutePoint(40.41677512, -3.70379034, 657.25),
            RoutePoint(-0.00000123, 0.0),
            RoutePoint(-33.85678901, 151.21530012, -2.5, "Opera <House> & \"steps\""),
            RoutePoint(90.0, -180.0),
        )
        val stops = listOf(path[0].copy(name = "Ünïcode 東京"), path[2])
        val doc = GpxCodec.parse(GpxCodec.write("A & B <loop>", path, stops))
        assertEquals("A & B <loop>", doc.name)
        assertEquals(path, doc.track)
        assertEquals(stops, doc.waypoints)
    }

    @Test fun `numbers are never written with exponents`() {
        val xml = GpxCodec.write("n", listOf(RoutePoint(0.000001, -0.00002), RoutePoint(1.0, 1.0)))
        assertTrue(xml, "lat=\"0.000001\"" in xml && "lon=\"-0.00002\"" in xml)
    }

    @Test fun `control characters cannot break the file`() {
        assertEquals("ab", GpxCodec.parse(GpxCodec.write("a\u0001b", listOf(RoutePoint(1.0, 1.0), RoutePoint(2.0, 2.0)))).name)
    }

    @Test fun `malformed files are reported`() {
        for (bad in listOf("", "hello", "<gpx><trk>", gpx("<trk><trkseg><trkpt lat=\"1\" lon=\"2\"></trkseg></trk>"), "<gpx lat=1/>")) {
            assertThrows(GpxException::class.java) { GpxCodec.parse(bad) }
        }
    }

    @Test fun `other xml and empty gpx are refused`() {
        assertEquals("This file is not GPX.", assertThrows(GpxException::class.java) { GpxCodec.parse("<kml><trkpt lat=\"1\" lon=\"2\"/></kml>") }.message)
        assertEquals("This GPX file has no points.", assertThrows(GpxException::class.java) { GpxCodec.parse(gpx("")) }.message)
    }

    @Test fun `document types are refused`() {
        val bomb = """<!DOCTYPE gpx [<!ENTITY a "x"><!ENTITY b "&a;&a;">]><gpx><trk><name>&b;</name><trkseg><trkpt lat="1" lon="2"/><trkpt lat="3" lon="4"/></trkseg></trk></gpx>"""
        assertThrows(GpxException::class.java) { GpxCodec.parse(bomb) }
    }

    @Test fun `names are optional`() {
        assertNull(GpxCodec.parse(gpx("""<trk><trkseg><trkpt lat="1" lon="2"/><trkpt lat="3" lon="4"/></trkseg></trk>""")).name)
    }

    @Test fun `a JSON file too large to be read in memory is refused`() {
        val raw = """{"type":"LineString","coordinates":[[1,2],[3,4]]""" + " ".repeat(10 * 1024 * 1024) + "}"
        val e = assertThrows(GpxException::class.java) { GpxCodec.parseGeoJson(raw) }
        assertTrue(e.message.orEmpty().contains("10 MB"))
    }

    @Test
    fun aPlaceAlongTheWayDoesNotNameTheRoute() {
        val raw = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"name":"Cafe"},"geometry":{"type":"Point","coordinates":[2.0,48.0]}},
            {"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":[[2.0,48.0],[2.1,48.1]]}}]}"""
        assertEquals("Sunday walk", GpxCodec.parseRouteFile(raw, hintName = "Sunday walk.geojson").name)
        val single = """{"type":"Feature","properties":{"name":"Loop"},"geometry":{"type":"LineString","coordinates":[[2.0,48.0],[2.1,48.1]]}}"""
        assertEquals("Loop", GpxCodec.parseRouteFile(single, hintName = "x.geojson").name)
    }

    private fun repeatingStream(prefix: String, item: String, count: Int, suffix: String): java.io.InputStream {
        val pre = prefix.toByteArray()
        val mid = item.toByteArray()
        val suf = suffix.toByteArray()
        val total = pre.size.toLong() + mid.size.toLong() * count + suf.size.toLong()
        return object : java.io.InputStream() {
            private var pos = 0L
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) == 1) b[0].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= total) return -1
                var written = 0
                while (written < len && pos < total) {
                    val midEnd = pre.size.toLong() + mid.size.toLong() * count
                    when {
                        pos < pre.size -> {
                            val idx = pos.toInt()
                            val n = minOf(len - written, pre.size - idx)
                            System.arraycopy(pre, idx, b, off + written, n)
                            pos += n
                            written += n
                        }
                        pos < midEnd -> {
                            val idx = ((pos - pre.size) % mid.size).toInt()
                            val n = minOf(len - written, mid.size - idx, (midEnd - pos).toInt())
                            System.arraycopy(mid, idx, b, off + written, n)
                            pos += n
                            written += n
                        }
                        else -> {
                            val idx = (pos - midEnd).toInt()
                            val n = minOf(len - written, suf.size - idx)
                            System.arraycopy(suf, idx, b, off + written, n)
                            pos += n
                            written += n
                        }
                    }
                }
                return written
            }
        }
    }

    @Test fun `max points cap is enforced across gpx kml and geojson streams`() {
        val over = GpxCodec.MAX_POINTS + 1
        val gpxStream = repeatingStream(
            "<gpx><trk><trkseg>",
            "<trkpt lat=\"1\" lon=\"2\"/>",
            over,
            "</trkseg></trk></gpx>",
        )
        assertEquals(
            "This file has too many points.",
            assertThrows(GpxException::class.java) { GpxCodec.parse(gpxStream) }.message,
        )

        val kmlStream = repeatingStream(
            "<kml><Document><Placemark><LineString><coordinates>",
            "2,1 ",
            over,
            "</coordinates></LineString></Placemark></Document></kml>",
        )
        assertEquals(
            "This file has too many points.",
            assertThrows(GpxException::class.java) { GpxCodec.parseKml(kmlStream) }.message,
        )

        val geoJsonStream = repeatingStream(
            """{"type":"LineString","coordinates":[[2,1]""",
            ",[2,1]",
            GpxCodec.MAX_POINTS,
            "]}",
        )
        assertEquals(
            "This file has too many points.",
            assertThrows(GpxException::class.java) { GpxCodec.parseGeoJson(geoJsonStream) }.message,
        )
    }

    @Test fun `malformed geojson coordinates multipoint depth strings and write elevation bounds are handled`() {
        val multiPoint = """
            {
              "type": "Feature",
              "properties": {"name": "Stops"},
              "geometry": {
                "type": "MultiPoint",
                "coordinates": [
                  [-3.0, 40.0],
                  ["-3.0", "40.0"],
                  [true, false],
                  [181.0, 40.0],
                  [-3.0, -91.0],
                  {"lat": 1},
                  [1.0],
                  [-3.01, 40.01, "650"],
                  [-3.02, 40.02, 500.0]
                ]
              }
            }
        """.trimIndent()
        val parsed = GpxCodec.parseGeoJson(multiPoint)
        assertFalse(parsed.isTrack)
        assertEquals(3, parsed.waypoints.size)
        assertEquals(parsed.waypoints, parsed.path)
        assertNull(parsed.waypoints[1].ele)
        assertEquals(500.0, parsed.waypoints[2].ele!!, 1e-6)
        assertTrue(parsed.waypoints.all { it.name == "Stops" })

        assertEquals(
            "This GeoJSON file has no points.",
            assertThrows(GpxException::class.java) {
                GpxCodec.parseGeoJson("""{"type":"LineString","coordinates":"bad"}""")
            }.message,
        )
        assertEquals(
            "This GeoJSON file has no points.",
            assertThrows(GpxException::class.java) {
                GpxCodec.parseGeoJson("""{"type":"MultiPoint","coordinates":[["a","b"],[999,0]]}""")
            }.message,
        )

        // Brackets and escaped quotes inside string values do not trip the JSON depth guard,
        // while real nesting past MAX_JSON_DEPTH after "\\" does.
        val deepString = """{"type":"Feature","properties":{"name":"\"${"[".repeat(80)}${"]".repeat(80)}\""},"geometry":{"type":"LineString","coordinates":[[-3.0,40.0],[-3.1,40.1]]}}"""
        assertEquals(2, GpxCodec.parseGeoJson(deepString).path.size)
        val overNested = """{"type":"Feature","properties":{"a":"\\","b":""" +
            "[".repeat(GpxCodec.MAX_JSON_DEPTH + 1) + "]".repeat(GpxCodec.MAX_JSON_DEPTH + 1) +
            """},"geometry":{"type":"LineString","coordinates":[[-3.0,40.0],[-3.1,40.1]]}}"""
        val depthEx = assertThrows(GpxException::class.java) { GpxCodec.parseGeoJson(overNested) }
        assertTrue(depthEx.message.orEmpty().contains("deeply", ignoreCase = true))

        // Exact elevation boundary preservation (-12_000.0, 100_000.0), -0.0 normalization, and out-of-range stripping.
        val pts = listOf(
            RoutePoint(40.0, -3.0, -12_000.0),
            RoutePoint(40.1, -3.0, 100_000.0),
            RoutePoint(40.2, -3.0, -0.0),
            RoutePoint(40.3, -3.0, -12_000.01),
            RoutePoint(40.4, -3.0, 100_000.01),
            RoutePoint(40.5, -3.0, Double.POSITIVE_INFINITY),
            RoutePoint(40.6, -3.0, Double.NEGATIVE_INFINITY),
            RoutePoint(40.7, -3.0, Double.NaN),
        )
        val roundTripped = GpxCodec.parse(GpxCodec.write("Bounds", pts)).track
        assertEquals(-12_000.0, roundTripped[0].ele!!, 1e-6)
        assertEquals(100_000.0, roundTripped[1].ele!!, 1e-6)
        assertEquals(java.lang.Double.doubleToRawLongBits(0.0), java.lang.Double.doubleToRawLongBits(roundTripped[2].ele!!))
        for (i in 3..7) assertNull("point $i elevation should be stripped", roundTripped[i].ele)
    }
}

package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildingsTest {
    private val middle = LatLng(25.1975, 55.2790)

    private fun line(vararg at: Pair<Double, Double>) = at.joinToString(",", "[", "]") { (lat, lng) -> """{"lat":$lat,"lon":$lng}""" }
    private fun member(points: String) = """{"type":"way","role":"outer","geometry":$points}"""
    private fun mall(vararg pieces: String) =
        """{"elements":[{"type":"relation","tags":{"building":"retail","name":"Mall"},"members":[${pieces.joinToString(",") { member(it) }}]}]}"""

    private val sw = 25.1950 to 55.2750
    private val nw = 25.1995 to 55.2750
    private val ne = 25.1995 to 55.2825
    private val se = 25.1950 to 55.2825

    @Test
    fun aLargeBuildingDrawnInPiecesIsPutTogether() = runTest {
        // Out of order, and one of them drawn the other way round.
        val answer = mall(line(sw, nw), line(se, sw), line(ne, nw), line(ne, se))
        val queries = mutableListOf<String>()
        val found = Buildings {
            queries += it
            // The walls are far from the middle, so only the wider search sees them.
            if (queries.size == 1) """{"elements":[]}""" else answer
        }.at(middle)
        assertEquals("Mall", found?.name)
        assertEquals(setOf(sw, nw, ne, se), found?.outline?.map { it.lat to it.lng }?.toSet())
        assertEquals(4, found?.outline?.size)
        assertTrue("200" in queries.last())
        // Without the body, Overpass sends such a building without its walls.
        assertTrue(queries.all { "body" in it })
    }

    @Test
    fun anOutlineWithAPieceMissingIsLeftOut() = runTest {
        assertNull(Buildings { mall(line(sw, nw), line(nw, ne), line(ne, se)) }.at(middle))
    }

    @Test
    fun theHallAroundYouWinsOverAKioskInsideIt() = runTest {
        val kiosk = """{"type":"way","tags":{"building":"kiosk","name":"Kiosk"},"geometry":${line(
            25.1976 to 55.2791, 25.1977 to 55.2791, 25.1977 to 55.2792, 25.1976 to 55.2792, 25.1976 to 55.2791,
        )}}"""
        val hall = mall(line(sw, nw, ne, se, sw))
        var calls = 0
        assertEquals("Mall", Buildings { if (++calls == 1) """{"elements":[$kiosk]}""" else hall }.at(middle)?.name)
        assertEquals(2, calls)
        // Out in the open, or when the second search fails, the one near by has to do.
        for (second in listOf<() -> String>({ """{"elements":[]}""" }, { throw java.io.IOException() })) {
            calls = 0
            assertEquals("Kiosk", Buildings { if (++calls == 1) """{"elements":[$kiosk]}""" else second() }.at(middle)?.name)
        }
    }
}

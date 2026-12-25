package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ElevationTest {
    @get:Rule val folder = TemporaryFolder()

    private class ConstantTile(private val meters: Double) : ElevationTile {
        override val width: Int = 256
        override val height: Int = 256
        override fun heightAt(x: Int, y: Int): Double = meters
    }

    @Test
    fun enrichPathDeduplicatesTileFetchesWhenOfflineAndOnline() = runTest {
        // 40 points along a ~250 m line well inside a single z=12 (~7 km) Terrarium tile.
        val path = List(40) { i -> RoutePoint(40.4200 + i * 0.00005, -3.7000 + i * 0.00005) }

        // Offline: must attempt the unreachable tile only ONCE, not 40 times.
        val offlineCalls = AtomicInteger(0)
        val offlineElevation = Elevation(
            context = null,
            disk = DiskTileCache(folder.newFolder("ele-offline")),
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                offlineCalls.incrementAndGet()
                throw IOException("offline")
            },
            decodeTile = { ConstantTile(100.0) },
        )
        assertNull(offlineElevation.enrichPath(path))
        assertEquals(1, offlineCalls.get())

        // Online: must fetch the shared tile only ONCE and populate every route point.
        val onlineCalls = AtomicInteger(0)
        val disk = DiskTileCache(folder.newFolder("ele-online"))
        val onlineElevation = Elevation(
            context = null,
            disk = disk,
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                onlineCalls.incrementAndGet()
                byteArrayOf(1, 2, 3, 4)
            },
            decodeTile = { ConstantTile(250.0) },
        )
        val enriched = onlineElevation.enrichPath(path)
        assertNotNull(enriched)
        assertEquals(1, onlineCalls.get())
        assertEquals(path.size, enriched!!.size)
        assertTrue(enriched.all { it.ele == 250.0 })

        // Clearing disk + memory forces a fresh fetch on the next lookup.
        disk.clear()
        onlineElevation.clearMemory()
        val refetched = onlineElevation.at(path.first().latLng)
        assertEquals(250.0, refetched!!, 0.0)
        assertEquals(2, onlineCalls.get())
    }

    @Test
    fun enrichPathFetchesOnlyUniqueTilesAcrossMultiTileRoute() = runTest {
        // Route spanning ~25 km across multiple z=12 tiles (~10 km each).
        val path = List(30) { i -> RoutePoint(40.40 + i * 0.008, -3.70 + i * 0.008) }
        val urls = HashSet<String>()
        val calls = AtomicInteger(0)
        val elevation = Elevation(
            context = null,
            disk = DiskTileCache(folder.newFolder("ele-multi")),
            dispatcher = Dispatchers.Unconfined,
            fetchTile = { url ->
                synchronized(urls) { urls += url }
                calls.incrementAndGet()
                byteArrayOf(7, 8, 9)
            },
            decodeTile = { ConstantTile(650.0) },
        )

        val enriched = elevation.enrichPath(path)
        assertNotNull(enriched)
        assertTrue("expected multiple tiles, got ${urls.size}", urls.size >= 2)
        assertEquals("each unique tile should be fetched exactly once", urls.size, calls.get())
    }
}

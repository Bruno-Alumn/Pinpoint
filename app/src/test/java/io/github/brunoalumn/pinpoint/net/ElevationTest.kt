package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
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

    @Test
    fun elevationRejectsInvalidCoordsZeroDimTilesAndFastFailsOfflineWhileUsingDiskCache() = runTest {
        val zeroTile = object : ElevationTile {
            override val width: Int = 0
            override val height: Int = 0
            override fun heightAt(x: Int, y: Int): Double = error("Must not read pixels from 0x0 tile")
        }
        val netCalls = AtomicInteger(0)
        val broken = Elevation(
            context = null,
            disk = DiskTileCache(folder.newFolder("ele-invalid")),
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                netCalls.incrementAndGet()
                byteArrayOf(1)
            },
            decodeTile = { zeroTile },
        )
        assertNull(broken.at(LatLng(Double.NaN, 0.0)))
        assertEquals(0.0, broken.geoidOffset(LatLng(95.0, 0.0)), 0.0)
        assertEquals(0, netCalls.get())
        // Zero-dimension tile returns null cleanly instead of throwing.
        assertNull(broken.at(LatLng(40.4, -3.7)))

        // Offline fast-fail across 10+ tiles: pre-populate one tile on disk, then throw UnknownHostException on network.
        val disk = DiskTileCache(folder.newFolder("ele-offline-fastfail"))
        val cachedPoint = RoutePoint(40.40, -3.70)
        // Warm cache for the starting tile while online.
        val warmer = Elevation(
            context = null,
            disk = disk,
            dispatcher = Dispatchers.Unconfined,
            fetchTile = { byteArrayOf(42) },
            decodeTile = { ConstantTile(300.0) },
        )
        assertEquals(300.0, warmer.at(cachedPoint.latLng)!!, 0.0)

        // Now go offline on a 12-tile route: cached starting points still resolve while S3 fails fast on first DNS error.
        val offlineCalls = AtomicInteger(0)
        val offline = Elevation(
            context = null,
            disk = disk,
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                offlineCalls.incrementAndGet()
                throw UnknownHostException("offline")
            },
            decodeTile = { ConstantTile(300.0) },
        )
        val longRoute = buildList {
            add(RoutePoint(40.400, -3.700))
            add(RoutePoint(40.401, -3.701)) // same cached tile
            for (i in 1..12) add(RoutePoint(40.40 + i * 0.12, -3.70 + i * 0.12)) // 12 distinct uncached tiles
        }
        val partial = offline.enrichPath(longRoute)
        assertNotNull("Cached tile should still allow partial enrichment offline", partial)
        assertTrue("Expected offline DNS fast-fail (<= 3 workers), got ${offlineCalls.get()}", offlineCalls.get() <= 3)
    }

    @Test
    fun elevationHandlesPolarAntimeridianCoordsEvictsCorruptDiskTileAndSamplesDirectly() = runTest {
        val disk = DiskTileCache(folder.newFolder("ele-corrupt-polar"))
        val validBytes = byteArrayOf(1, 2, 3, 4)
        val corruptBytes = byteArrayOf(9, 9)
        var failNetwork = true
        val elevation = Elevation(
            context = null,
            disk = disk,
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                if (failNetwork) throw IOException("offline") else validBytes
            },
            decodeTile = { bytes -> if (bytes.contentEquals(validBytes)) ConstantTile(420.0) else null },
        )

        // Polar and antimeridian coordinates clamp cleanly into valid [0, 4095] z=12 tiles.
        for (edge in listOf(LatLng(90.0, 0.0), LatLng(-90.0, 0.0), LatLng(0.0, 180.0), LatLng(0.0, -180.0))) {
            val c = elevation.tileCoord(edge)
            assertTrue("tx out of range for $edge: ${c.tx}", c.tx in 0..4095)
            assertTrue("ty out of range for $edge: ${c.ty}", c.ty in 0..4095)
        }

        // Corrupt cached disk tile is evicted when decode fails offline so it doesn't waste space or keep failing.
        val spot = LatLng(0.0, 179.95)
        val key = elevation.tileCoord(spot).key
        disk.put(key, corruptBytes)
        assertNotNull(disk.get(key))
        assertNull(elevation.at(spot))
        assertNull("Corrupt disk tile should have been evicted", disk.get(key))

        // Once back online, direct-sampling enrichPath across the antimeridian succeeds cleanly.
        failNetwork = false
        val crossDateLine = listOf(RoutePoint(0.0, 179.95), RoutePoint(0.0, -179.95))
        val enriched = elevation.enrichPath(crossDateLine)
        assertNotNull(enriched)
        assertEquals(2, enriched!!.size)
        assertTrue(enriched.all { it.ele == 420.0 })
    }

    @Test
    fun landBelowSeaLevelKeepsItsHeightWhileTheSeaIsFlat() {
        fun at(lat: Double, lng: Double, meters: Double) = Elevation.surface(meters, LatLng(lat, lng))
        assertEquals("Ein Gedi", -420.0, at(31.45, 35.39, -420.0), 0.0)
        assertEquals("the Dead Sea itself", -440.0, at(31.5, 35.48, -700.0), 0.0)
        assertEquals("Badwater", -85.0, at(36.23, -116.77, -85.0), 0.0)
        assertEquals("Baku", -25.0, at(40.37, 49.84, -25.0), 0.0)
        assertEquals("out on the Caspian Sea", -29.0, at(39.0, 51.0, -900.0), 0.0)
        assertEquals("the Mediterranean", 0.0, at(32.5, 34.5, -900.0), 0.0)
        assertEquals("the Imperial Valley", -60.0, at(33.2, -115.7, -60.0), 0.0)
        assertEquals("off San Diego", 0.0, at(32.7, -117.35, -80.0), 0.0)
        assertEquals("the inlet beside Lake Assal", 0.0, at(11.55, 42.5, -150.0), 0.0)
        assertEquals("Rotterdam", -6.0, at(51.95, 4.57, -6.0), 0.0)
    }

    @Test
    fun elevationBilinearSamplesGridEvictsDecodedLruToDiskAndShortCircuitsEnrichPath() = runTest {
        // 1. Bilinear pixel-center sampling & axis orientation on a 2x2 grid.
        val gridTile = object : ElevationTile {
            override val width = 2
            override val height = 2
            override fun heightAt(x: Int, y: Int): Double = when {
                x == 0 && y == 0 -> 100.0
                x == 1 && y == 0 -> 200.0
                x == 0 && y == 1 -> 300.0
                else -> 500.0
            }
        }
        val n = (1 shl Elevation.ZOOM).toDouble()
        val sampleEle = Elevation(
            context = null,
            disk = DiskTileCache(folder.newFolder("ele-bilinear")),
            dispatcher = Dispatchers.Unconfined,
            fetchTile = { byteArrayOf(1) },
            decodeTile = { gridTile },
        )
        assertEquals(275.0, requireNotNull(sampleEle.at(Mercator.toLatLng((2000 + 0.5) / n, (1500 + 0.5) / n))), 1e-4)
        assertEquals(100.0, requireNotNull(sampleEle.at(Mercator.toLatLng((2000 + 0.05) / n, (1500 + 0.05) / n))), 1e-4)
        assertEquals(200.0, requireNotNull(sampleEle.at(Mercator.toLatLng((2000 + 0.75) / n, (1500 + 0.25) / n))), 1e-4)
        assertEquals(500.0, requireNotNull(sampleEle.at(Mercator.toLatLng((2000 + 0.95) / n, (1500 + 0.95) / n))), 1e-4)

        // 2. Decoded LRU eviction (capacity = 8) falls back to disk without re-fetching from network.
        val lruFetches = AtomicInteger(0)
        val lruDecodes = AtomicInteger(0)
        val lruEle = Elevation(
            context = null,
            disk = DiskTileCache(folder.newFolder("ele-lru")),
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                lruFetches.incrementAndGet()
                byteArrayOf(7, 8, 9)
            },
            decodeTile = {
                lruDecodes.incrementAndGet()
                ConstantTile(42.0)
            },
        )
        for (tx in 2000..(2000 + Elevation.MAX_DECODED_TILES)) {
            assertEquals(42.0, requireNotNull(lruEle.at(Mercator.toLatLng((tx + 0.5) / n, (1500 + 0.5) / n))), 1e-6)
        }
        assertEquals(Elevation.MAX_DECODED_TILES + 1, lruFetches.get())
        assertEquals(Elevation.MAX_DECODED_TILES + 1, lruDecodes.get())
        // Newest tile hits memory LRU (0 fetch, 0 decode).
        lruEle.at(Mercator.toLatLng((2000 + Elevation.MAX_DECODED_TILES + 0.5) / n, (1500 + 0.5) / n))
        assertEquals(Elevation.MAX_DECODED_TILES + 1, lruFetches.get())
        assertEquals(Elevation.MAX_DECODED_TILES + 1, lruDecodes.get())
        // Oldest tile was evicted from memory LRU, so it re-decodes from disk without a network fetch.
        lruEle.at(Mercator.toLatLng((2000 + 0.5) / n, (1500 + 0.5) / n))
        assertEquals(Elevation.MAX_DECODED_TILES + 1, lruFetches.get())
        assertEquals(Elevation.MAX_DECODED_TILES + 2, lruDecodes.get())

        // 3. enrichPath short-circuits & NoRouteToHostException stops multi-tile fanout promptly.
        val shortFetches = AtomicInteger(0)
        val shortEle = Elevation(
            context = null,
            disk = DiskTileCache(folder.newFolder("ele-short")),
            dispatcher = Dispatchers.Unconfined,
            fetchTile = {
                shortFetches.incrementAndGet()
                throw NoRouteToHostException("airplane mode")
            },
            decodeTile = { ConstantTile(10.0) },
        )
        assertNull(shortEle.enrichPath(listOf(RoutePoint(40.0, -3.0))))
        assertEquals(0, shortFetches.get())

        val alreadyElevated = listOf(RoutePoint(40.0, -3.0, 10.0), RoutePoint(40.01, -3.0, 20.0))
        assertSame(alreadyElevated, shortEle.enrichPath(alreadyElevated))
        assertEquals(0, shortFetches.get())

        val onlyOneValid = listOf(RoutePoint(Double.NaN, 0.0), RoutePoint(40.0, -3.0), RoutePoint(95.0, 0.0))
        assertNull(shortEle.enrichPath(onlyOneValid))
        assertEquals(0, shortFetches.get())

        val tenTileRoute = List(10) { i ->
            val p = Mercator.toLatLng((2010 + i + 0.5) / n, (1500 + 0.5) / n)
            RoutePoint(p.lat, p.lng)
        }
        assertNull(shortEle.enrichPath(tenTileRoute))
        assertTrue(
            "Expected NoRouteToHostException to cap fetches at ENRICH_CONCURRENCY, got ${shortFetches.get()}",
            shortFetches.get() <= Elevation.ENRICH_CONCURRENCY,
        )
    }
}

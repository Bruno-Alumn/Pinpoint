package io.github.brunoalumn.pinpoint.map

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineBounds
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.OfflineRegion
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class OfflineMapCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val madrid = LatLng(40.4168, -3.7038)

    private fun boundsAround(center: LatLng, zoom: Double, halfSpan: Double = 0.0005): OfflineBounds {
        val cx = Mercator.x(center.lng)
        val cy = Mercator.y(center.lat)
        return OfflineBounds(
            leftX = cx - halfSpan,
            topY = (cy - halfSpan).coerceIn(0.0, 1.0),
            rightX = cx + halfSpan,
            bottomY = (cy + halfSpan).coerceIn(0.0, 1.0),
            center = center,
            zoom = zoom,
        )
    }

    private fun pngHeaderBytes(size: Int = 64): ByteArray = ByteArray(size).also {
        it[0] = 0x89.toByte()
        it[1] = 0x50
        it[2] = 0x4E
        it[3] = 0x47
    }

    @Test
    fun lightAndDarkLayersShareVectorTilePathsAndDeduplicateDeepLevels() {
        val bounds = boundsAround(madrid, zoom = 16.0, halfSpan = 0.0001)
        val light = OfflineRegionPlanner.plan(bounds, MapLayer.STANDARD, OfflineDetail.MAX)
        val dark = OfflineRegionPlanner.plan(bounds, MapLayer.DARK, OfflineDetail.MAX)

        assertFalse(light.exceedsLimit)
        assertTrue(light.coversBothLightAndDark)
        assertTrue(dark.coversBothLightAndDark)
        assertEquals(light.tiles.map { it.path }, dark.tiles.map { it.path })
        assertTrue(light.tiles.all { it.z <= TileSource.CLEAN_LIGHT.deepest })
        assertTrue(light.tiles.all { it.path.startsWith("clean/") })
        assertEquals(light.tiles.size, light.tiles.map { it.path }.distinct().size)
    }

    @Test
    fun satelliteIncludesImageryAndLabelsWhileTerrainUsesTopo() {
        val bounds = boundsAround(madrid, zoom = 14.0, halfSpan = 0.0001)
        val sat = OfflineRegionPlanner.plan(bounds, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        val topo = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW)

        assertFalse(sat.exceedsLimit)
        assertTrue(sat.tiles.any { it.source == TileSource.IMAGERY })
        assertTrue(sat.tiles.any { it.source == TileSource.IMAGERY_LABELS })
        assertFalse(sat.coversBothLightAndDark)

        assertFalse(topo.exceedsLimit)
        assertTrue(topo.tiles.all { it.source == TileSource.TOPO })
        assertTrue(topo.tiles.all { it.path.startsWith("topo/") })
    }

    @Test
    fun planAccountsForFreshCachedTilesAndReDownloadsStaleTiles() {
        val now = AtomicLong(1_000_000L)
        val cache = DiskTileCache(folder.newFolder("cache"), maxBytes = 10L * 1024 * 1024, clock = now::get)
        val bounds = boundsAround(madrid, zoom = 14.0, halfSpan = 0.0001)

        val initial = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertEquals(0, initial.alreadyCached)
        assertEquals(initial.totalTiles, initial.toDownload)
        assertTrue(initial.estimatedDownloadBytes > 0L)

        // Cache half the tiles as fresh.
        val cachedHalf = initial.tiles.take(initial.tiles.size / 2)
        for (tile in cachedHalf) cache.put(tile.path, pngHeaderBytes(128))

        val mid = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertEquals(cachedHalf.size, mid.alreadyCached)
        assertEquals(initial.totalTiles - cachedHalf.size, mid.toDownload)
        assertTrue(mid.estimatedDownloadBytes < initial.estimatedDownloadBytes)

        // Advance clock past FRESH_MS: previously cached tiles now need refresh.
        now.addAndGet(OfflineMapCache.FRESH_MS + 1_000L)
        val stale = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertEquals(0, stale.alreadyCached)
        assertEquals(initial.totalTiles, stale.toDownload)
    }

    @Test
    fun hugeZoomedOutAreaExceedsLimitWithoutMaterializingTiles() {
        val wide = OfflineBounds(
            leftX = 0.1,
            topY = 0.2,
            rightX = 0.8,
            bottomY = 0.7,
            center = LatLng(10.0, 0.0),
            zoom = 4.0,
        )
        val plan = OfflineRegionPlanner.plan(wide, MapLayer.STANDARD, OfflineDetail.STREETS)
        assertTrue(plan.exceedsLimit)
        assertTrue(plan.totalTiles > plan.maxAllowedTiles)
        assertTrue(plan.tiles.isEmpty())
    }

    @Test
    fun antimeridianBoundsWrapTileXIntoValidRange() {
        val bounds = OfflineBounds(
            leftX = 0.9998,
            topY = 0.45,
            rightX = 1.0002,
            bottomY = 0.4504,
            center = LatLng(17.0, 179.99),
            zoom = 13.0,
        )
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW)
        assertFalse(plan.exceedsLimit)
        assertTrue(plan.tiles.isNotEmpty())
        for (tile in plan.tiles) {
            val n = 1 shl tile.z
            assertTrue("x=${tile.x} out of 0 until $n", tile.x in 0 until n)
            assertTrue("y=${tile.y} out of 0 until $n", tile.y in 0 until n)
        }
    }

    @Test
    fun uniqueTilePathsPreservesSharedTilesWithOverlappingRegion() {
        val b1 = boundsAround(madrid, zoom = 14.0, halfSpan = 0.0001)
        val b2 = boundsAround(LatLng(40.422, -3.7038), zoom = 14.0, halfSpan = 0.0001)
        val p1 = OfflineRegionPlanner.plan(b1, MapLayer.TERRAIN, OfflineDetail.OVERVIEW)
        val p2 = OfflineRegionPlanner.plan(b2, MapLayer.TERRAIN, OfflineDetail.OVERVIEW)

        val r1 = OfflineRegion("r1", "A", MapLayer.TERRAIN, OfflineDetail.OVERVIEW, b1, p1.minZoom, p1.maxZoom, p1.totalTiles, 100L, 1L)
        val r2 = OfflineRegion("r2", "B", MapLayer.TERRAIN, OfflineDetail.OVERVIEW, b2, p2.minZoom, p2.maxZoom, p2.totalTiles, 100L, 2L)

        val paths1 = p1.tiles.map { it.path }.toSet()
        val paths2 = p2.tiles.map { it.path }.toSet()
        val unique = OfflineRegionPlanner.uniqueTilePaths(r1, listOf(r2))

        assertEquals(paths1 - paths2, unique)
        // Deleting r1 when identical r1Copy exists deletes zero tiles.
        val r1Copy = r1.copy(id = "r1-copy")
        assertTrue(OfflineRegionPlanner.uniqueTilePaths(r1, listOf(r1Copy)).isEmpty())
        // Saving the same area again replaces it, but one next to it stays.
        assertEquals(listOf(r1Copy, r2), OfflineRegionPlanner.withRegion(listOf(r1, r2), r1Copy))
    }

    @Test
    fun downloaderStoresTilesSkipsCachedHandles404AndRetriesTransientIoError() = runTest {
        val cache = DiskTileCache(folder.newFolder("dl"), maxBytes = 10L * 1024 * 1024)
        val bounds = boundsAround(madrid, zoom = 14.0, halfSpan = 0.00005)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertTrue(plan.tiles.size >= 3)

        // Pre-populate tile[0] so it is skipped.
        cache.put(plan.tiles[0].path, pngHeaderBytes(80))
        val attemptsForRetryTile = AtomicInteger(0)
        val retryTarget = plan.tiles[1].path
        val notFoundTarget = plan.tiles[2].path

        val downloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.Unconfined,
            concurrency = 2,
            fetch = { key ->
                when (key.path) {
                    notFoundTarget -> throw HttpStatusException(404)
                    retryTarget -> {
                        if (attemptsForRetryTile.getAndIncrement() == 0) throw IOException("transient")
                        pngHeaderBytes(120)
                    }
                    else -> pngHeaderBytes(100)
                }
            },
        )

        val updates = ArrayList<OfflineDownloadProgress>()
        val final = downloader.download(plan, "Madrid") { updates += it }

        assertFalse(final.active)
        assertFalse(final.offlineAbort)
        assertEquals(plan.tiles.size, final.completed)
        assertEquals(0, final.failed)
        // tile[0] cached + tile[2] 404 => 2 skipped
        assertEquals(2, final.skipped)
        assertEquals("what the server does not have is not missing", 0, final.missing)
        assertEquals(plan.tiles.size - 2, final.downloaded)
        assertEquals(2, attemptsForRetryTile.get())
        assertTrue(cache.contains(retryTarget))
        assertFalse(cache.contains(notFoundTarget))
        assertTrue(updates.isNotEmpty())
        assertTrue(final.bytesDownloaded > 0L)
    }

    @Test
    fun downloaderAbortsEarlyWhenOfflineAndRejectsCorruptPayloads() = runTest {
        val cache = DiskTileCache(folder.newFolder("offline"), maxBytes = 10L * 1024 * 1024)
        val bounds = boundsAround(madrid, zoom = 12.0, halfSpan = 0.0004)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertFalse(plan.exceedsLimit)
        assertTrue("expected >= 10 tiles, got ${plan.tiles.size}", plan.tiles.size >= 10)

        val calls = AtomicInteger(0)
        val offlineDownloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.Unconfined,
            concurrency = 1,
            fetch = {
                calls.incrementAndGet()
                throw IOException("no network")
            },
        )
        val result = offlineDownloader.download(plan, "Offline") {}
        assertTrue(result.offlineAbort)
        assertEquals(0, result.downloaded)
        assertEquals(plan.tiles.size, result.missing)
        assertTrue("should stop early rather than fetching all ${plan.tiles.size} tiles", calls.get() < plan.tiles.size * 2)

        // Corrupt raster bytes must not be stored.
        val tinyBounds = boundsAround(madrid, zoom = 15.0, halfSpan = 0.00001)
        val tinyPlan = OfflineRegionPlanner.plan(tinyBounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        val corruptDownloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.Unconfined,
            concurrency = 1,
            fetch = { "<html>error</html>".toByteArray() },
        )
        val corruptResult = corruptDownloader.download(tinyPlan, "Corrupt") {}
        assertEquals(0, corruptResult.downloaded)
        assertEquals(tinyPlan.tiles.size, corruptResult.failed)
        assertEquals(0L, cache.sizeBytes)
    }

    @Test
    fun downloaderSupportsCooperativeCancellation() = runBlocking {
        val cache = DiskTileCache(folder.newFolder("cancel"), maxBytes = 10L * 1024 * 1024)
        val bounds = boundsAround(madrid, zoom = 12.0, halfSpan = 0.0004)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertFalse(plan.exceedsLimit)
        var cancelledSeen = false
        val started = CompletableDeferred<Unit>()
        val downloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.IO,
            concurrency = 1,
            fetch = {
                started.complete(Unit)
                kotlinx.coroutines.delay(5_000)
                pngHeaderBytes(64)
            },
        )
        val job = launch {
            try {
                downloader.download(plan, "Cancel") {}
            } catch (_: CancellationException) {
                cancelledSeen = true
            }
        }
        started.await()
        job.cancel()
        job.join()
        assertTrue(cancelledSeen)
    }

    @Test
    fun diskTileCacheStatsResizeAndSelectiveRemovalWorkAccurately() {
        val dir = folder.newFolder("stats")
        val cache = DiskTileCache(dir, maxBytes = 1000L)
        cache.put("clean/12/1/1", ByteArray(200) { 1 })
        cache.put("clean/12/1/2", ByteArray(200) { 2 })
        cache.put("imagery/12/1/1", ByteArray(150) { 3 })
        cache.put("imagery-labels/12/1/1", ByteArray(50) { 4 })
        cache.put("topo/12/1/1", ByteArray(100) { 5 })
        cache.put("elevation/12/1/1", ByteArray(100) { 6 })

        val stats = cache.stats()
        assertEquals(800L, stats.totalBytes)
        assertEquals(6, stats.tileCount)
        assertEquals(400L, CacheBucket.VECTOR.bytesIn(stats))
        assertEquals(2, stats.countFor(CacheBucket.VECTOR.prefixes))
        assertEquals(200L, CacheBucket.SATELLITE.bytesIn(stats))
        assertEquals(2, stats.countFor(CacheBucket.SATELLITE.prefixes))
        assertEquals(100L, CacheBucket.TERRAIN.bytesIn(stats))
        assertEquals(100L, CacheBucket.ELEVATION.bytesIn(stats))
        assertEquals(400L, cache.bytesOf(listOf("clean/12/1/1", "clean/12/1/2", "missing/0/0/0")))

        // Remove one specific key.
        assertEquals(1, cache.remove(listOf("clean/12/1/1", "nonexistent/0/0/0")))
        assertFalse(cache.contains("clean/12/1/1"))
        assertTrue(cache.contains("clean/12/1/2"))
        assertEquals(600L, cache.sizeBytes)

        // Clear Satellite bucket prefixes only.
        assertEquals(2, cache.clearPrefixes(CacheBucket.SATELLITE.prefixes))
        assertEquals(0L, CacheBucket.SATELLITE.bytesIn(cache.stats()))
        assertFalse(File(dir, "imagery").exists())
        assertEquals(400L, cache.sizeBytes)

        // Shrinking maxBytes immediately evicts least-recently-used tiles.
        cache.setMaxBytes(250L)
        assertTrue(cache.sizeBytes <= 250L)
        assertNotNull(cache.get("elevation/12/1/1"))
        assertNull(cache.get("clean/12/1/2"))
    }

    @Test
    fun downloaderAbortsMidDownloadWhenConnectionDropsAfterInitialSuccess() = runTest {
        val cache = DiskTileCache(folder.newFolder("drop"), maxBytes = 10L * 1024 * 1024)
        val bounds = boundsAround(madrid, zoom = 12.0, halfSpan = 0.0004)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertFalse(plan.exceedsLimit)
        assertTrue("expected >= 10 tiles, got ${plan.tiles.size}", plan.tiles.size >= 10)

        val seen = AtomicInteger(0)
        val downloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.Unconfined,
            concurrency = 1,
            fetch = {
                if (seen.incrementAndGet() <= 2) pngHeaderBytes(64) else throw IOException("signal lost")
            },
        )
        val result = downloader.download(plan, "MidDrop") {}
        assertTrue(result.offlineAbort)
        assertEquals(2, result.downloaded)
        assertEquals("including those never tried", plan.tiles.size - 2, result.missing)
        assertTrue("should abort early after streak instead of exhausting all ${plan.tiles.size} tiles", seen.get() < plan.tiles.size * 2)
    }

    @Test
    fun plannerHandlesNonFiniteBoundsAndDownloaderHandlesEmptyPlanCleanly() = runTest {
        val badBounds = OfflineBounds(
            leftX = Double.NaN,
            topY = 0.2,
            rightX = Double.POSITIVE_INFINITY,
            bottomY = 0.5,
            center = madrid,
            zoom = Double.NaN,
        )
        val plan = OfflineRegionPlanner.plan(badBounds, MapLayer.STANDARD, OfflineDetail.STREETS, maxAllowedTiles = 0)
        assertFalse(plan.exceedsLimit)
        assertEquals(0, plan.totalTiles)
        assertEquals(0, plan.toDownload)
        assertTrue(plan.tiles.isEmpty())
        assertEquals(1, plan.maxAllowedTiles)

        val cache = DiskTileCache(folder.newFolder("empty"), maxBytes = 1024L * 1024L)
        val downloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.Unconfined,
            fetch = { error("Should not fetch for empty plan") },
        )
        val emitted = ArrayList<OfflineDownloadProgress>()
        val result = downloader.download(plan, "Empty") { emitted += it }
        assertFalse(result.active)
        assertEquals(0, result.total)
        assertEquals(1f, result.fraction, 0.001f)
        assertEquals(1, emitted.size)
    }

    @Test
    fun downloaderFailsFastOn403Skips410AndRetries429PolitelyWithoutOfflineAbort() = runTest {
        val cache = DiskTileCache(folder.newFolder("http-codes"), maxBytes = 10L * 1024 * 1024)
        val bounds = boundsAround(madrid, zoom = 12.0, halfSpan = 0.0004)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertTrue(plan.tiles.size >= 8)

        val goneTile = plan.tiles[0].path
        val rateLimitedTile = plan.tiles[1].path
        val rateAttempts = AtomicInteger(0)
        val forbiddenAttempts = AtomicInteger(0)
        val sleeps = ArrayList<Long>()

        val downloader = OfflineTileDownloader(
            disk = cache,
            dispatcher = Dispatchers.Unconfined,
            concurrency = 1,
            fetch = { key ->
                when (key.path) {
                    goneTile -> throw HttpStatusException(410)
                    rateLimitedTile -> {
                        if (rateAttempts.getAndIncrement() == 0) {
                            throw HttpStatusException(429, retryAfterMs = 2_500L)
                        }
                        pngHeaderBytes(96)
                    }
                    else -> {
                        forbiddenAttempts.incrementAndGet()
                        throw HttpStatusException(403)
                    }
                }
            },
            sleep = { ms -> sleeps += ms },
        )

        val result = downloader.download(plan, "HttpCodes") {}
        // Even with >= 6 permanent 403 tiles, downloader must fail fast (1 attempt each) and NEVER flag offlineAbort.
        assertFalse(result.offlineAbort)
        assertEquals(plan.tiles.size, result.completed)
        assertEquals(1, result.skipped)
        assertEquals(1, result.downloaded)
        assertEquals(plan.tiles.size - 2, result.failed)
        assertEquals(plan.tiles.size - 2, forbiddenAttempts.get())
        assertEquals(2, rateAttempts.get())
        assertEquals(listOf(2_500L), sleeps)
    }

    @Test
    fun aDownloadKeepsThePartsOfItsAreaThatWereThereBefore() = runBlocking {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(92)
        val area = List(6) { TileKey(TileSource.IMAGERY, 14, 100 + it, 200) }
        val plan = OfflineRegionPlan(
            layer = MapLayer.SATELLITE,
            detail = OfflineDetail.OVERVIEW,
            bounds = OfflineBounds(0.5, 0.5, 0.501, 0.501, LatLng(0.0, 0.0), 14.0),
            minZoom = 14,
            maxZoom = 14,
            totalTiles = area.size,
            alreadyCached = 0,
            toDownload = area.size,
            estimatedDownloadBytes = 600L,
            exceedsLimit = false,
            tiles = area,
        )
        val disk = DiskTileCache(folder.newFolder("own-area"), maxBytes = 800L)
        // Three parts of the area first, so that they are the oldest, then other places.
        area.take(3).forEach { disk.put(it.path, png) }
        List(5) { TileKey(TileSource.IMAGERY, 14, 900 + it, 200) }.forEach { disk.put(it.path, png) }
        val fits = OfflineTileDownloader(disk, Dispatchers.IO, concurrency = 1, fetch = { png }).download(plan, "Area") {}
        assertEquals(0, fits.failed)
        assertTrue(area.all { disk.contains(it.path) })

        val small = DiskTileCache(folder.newFolder("too-small"), maxBytes = 400L)
        val cut = OfflineTileDownloader(small, Dispatchers.IO, concurrency = 1, fetch = { png }).download(plan, "Area") {}
        assertEquals("what no longer fits is reported missing", 2, cut.failed)
    }

    @Test
    fun onlySavedAreasCountAsSaved() {
        val bounds = boundsAround(madrid, zoom = 15.0)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.STANDARD, OfflineDetail.STREETS)
        fun region(layer: MapLayer, detail: OfflineDetail, at: OfflineBounds = bounds) =
            OfflineRegion("r", "A", layer, detail, at, plan.minZoom, plan.maxZoom, plan.totalTiles, 100L, 1L)
        // Whether it was browsed, and so is on the phone for now, makes no difference.
        assertFalse(OfflineRegionPlanner.isSaved(plan.copy(alreadyCached = plan.totalTiles, toDownload = 0), emptyList()))
        assertTrue(OfflineRegionPlanner.isSaved(plan, listOf(region(MapLayer.STANDARD, OfflineDetail.STREETS))))
        assertTrue("light and dark share theirs", OfflineRegionPlanner.isSaved(plan, listOf(region(MapLayer.DARK, OfflineDetail.STREETS))))
        assertFalse(OfflineRegionPlanner.isSaved(plan, listOf(region(MapLayer.TERRAIN, OfflineDetail.STREETS))))
        val elsewhere = boundsAround(LatLng(48.86, 2.33), zoom = 15.0)
        assertFalse(OfflineRegionPlanner.isSaved(plan, listOf(region(MapLayer.STANDARD, OfflineDetail.STREETS, elsewhere))))
        val tooLarge = OfflineRegionPlanner.plan(bounds, MapLayer.STANDARD, OfflineDetail.STREETS, maxAllowedTiles = 1)
        assertFalse(OfflineRegionPlanner.isSaved(tooLarge, listOf(region(MapLayer.STANDARD, OfflineDetail.STREETS))))
    }

    @Test
    fun withAllAreasTakenOnlyWhatTheyHoldCanBeSavedAgain() {
        fun region(id: String, at: OfflineBounds, detail: OfflineDetail = OfflineDetail.OVERVIEW) =
            OfflineRegion(id, id, MapLayer.TERRAIN, detail, at, 0, 0, 1, 100L, 1L)
        fun plan(at: OfflineBounds, detail: OfflineDetail = OfflineDetail.OVERVIEW, layer: MapLayer = MapLayer.TERRAIN) =
            OfflineRegionPlanner.plan(at, layer, detail)
        val areas = List(OfflineMapCache.MAX_SAVED_REGIONS) { boundsAround(LatLng(-60.0 + 5 * it, 10.0), zoom = 14.0, halfSpan = 0.00005) }
        val full = areas.mapIndexed { i, at -> region("r$i", at) }
        val elsewhere = boundsAround(madrid, zoom = 14.0, halfSpan = 0.00005)

        assertTrue(OfflineRegionPlanner.hasRoom(plan(elsewhere), full.drop(1)))
        assertFalse("one too many", OfflineRegionPlanner.hasRoom(plan(elsewhere), full))
        val tooMany = full + region("r24", elsewhere)
        assertFalse("still too many without one", OfflineRegionPlanner.hasRoom(plan(areas[3], OfflineDetail.STREETS), tooMany))
        assertTrue("the same again", OfflineRegionPlanner.hasRoom(plan(areas[3]), full))
        assertFalse("another layer", OfflineRegionPlanner.hasRoom(plan(areas[3], layer = MapLayer.SATELLITE), full))
        assertTrue("more of the same place", OfflineRegionPlanner.hasRoom(plan(areas[3], OfflineDetail.STREETS), full))
        val tooLarge = OfflineRegionPlanner.plan(areas[3], MapLayer.TERRAIN, OfflineDetail.STREETS, maxAllowedTiles = 1)
        assertFalse(OfflineRegionPlanner.hasRoom(tooLarge, full))

        val renewed = OfflineRegionPlanner.withRegion(full, region("new", areas[3], OfflineDetail.STREETS))
        assertEquals(full.size, renewed.size)
        assertEquals("new", renewed.first().id)
        assertFalse(renewed.any { it.id == "r3" })
        // Part of a saved area takes nothing's place, but is kept already.
        val large = full.drop(1) + region("large", areas[3], OfflineDetail.STREETS)
        assertTrue(OfflineRegionPlanner.hasRoom(plan(areas[3]), large.filterNot { it.id == "r3" } + region("x", elsewhere)))
        val part = large.filterNot { it.id == "r3" } + region("x", elsewhere)
        assertEquals(part, OfflineRegionPlanner.withRegion(part, region("part", areas[3])))
    }

    @Test
    fun updatingAnAreaKeepsItsPlaceAndNeverBringsBackARemovedOne() {
        fun region(id: String, missing: Int = 0) =
            OfflineRegion(id, id, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, boundsAround(madrid, 14.0, 0.00005), 0, 0, 1, 100L, 1L, missing)
        val saved = listOf(region("a"), region("b", missing = 4), region("c"))

        assertEquals(listOf(saved[0], region("b"), saved[2]), OfflineRegionPlanner.withUpdated(saved, region("b")))
        val removed = saved.filterNot { it.id == "b" }
        assertEquals(removed, OfflineRegionPlanner.withUpdated(removed, region("b")))
    }

    @Test
    fun oldTilesThatCouldNotBeRenewedAreNotMissing() = runTest {
        val now = AtomicLong(1_000_000L)
        val cache = DiskTileCache(folder.newFolder("old"), maxBytes = 10L * 1024 * 1024, clock = now::get)
        val bounds = boundsAround(madrid, zoom = 15.0, halfSpan = 0.00001)
        val tiles = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW).tiles
        tiles.drop(1).forEach { cache.put(it.path, pngHeaderBytes(80)) }
        now.addAndGet(OfflineMapCache.FRESH_MS + 1)
        val plan = OfflineRegionPlanner.plan(bounds, MapLayer.TERRAIN, OfflineDetail.OVERVIEW, cache)
        assertEquals(tiles.size, plan.toDownload)

        val result = OfflineTileDownloader(cache, Dispatchers.Unconfined, concurrency = 1, fetch = { throw HttpStatusException(403) })
            .download(plan, "Old") {}
        assertEquals(tiles.size, result.failed)
        assertEquals(1, result.missing)
    }

    @Test
    fun areasSavedByEarlierVersionsAreWhole() {
        val json = """{"id":"a","name":"A","bounds":{"leftX":0.1,"topY":0.1,"rightX":0.2,"bottomY":0.2,"center":{"lat":1.0,"lng":2.0},"zoom":12.0},"minZoom":9,"maxZoom":14,"tileCount":9,"bytes":5,"savedAt":7}"""
        assertEquals(0, kotlinx.serialization.json.Json.decodeFromString(OfflineRegion.serializer(), json).missing)
    }

    @Test
    fun anAreaWithMissingPartsDoesNotReplaceAWholeOne() {
        val at = boundsAround(madrid, 14.0, 0.00005)
        fun region(id: String, detail: OfflineDetail, missing: Int = 0) =
            OfflineRegion(id, id, MapLayer.TERRAIN, detail, at, 0, 0, 1, 100L, 1L, missing)
        val whole = region("whole", OfflineDetail.OVERVIEW)
        val broken = region("broken", OfflineDetail.OVERVIEW, missing = 2)
        val larger = region("larger", OfflineDetail.STREETS, missing = 5)

        assertEquals(listOf(larger, whole), OfflineRegionPlanner.withRegion(listOf(whole, broken), larger))
        assertEquals(listOf(larger.copy(missing = 0)), OfflineRegionPlanner.withRegion(listOf(whole, broken), larger.copy(missing = 0)))
        val full = List(OfflineMapCache.MAX_SAVED_REGIONS) { region("r$it", OfflineDetail.OVERVIEW) }
        assertEquals("no room next to whole ones", full, OfflineRegionPlanner.withRegion(full, larger))
    }

    @Test
    fun removingAnAreaLeavesOtherTilesThatAreBeingWrittenAlone() {
        val cache = DiskTileCache(folder.newFolder("busy"), maxBytes = 10L * 1024 * 1024)
        val keys = List(400) { "new/1/1/$it" }
        alongside({ cache.remove(listOf("old/1/1/1")) }) {
            keys.forEach { cache.put(it, pngHeaderBytes(80)) }
        }
        assertEquals(emptyList<String>(), keys.filterNot(cache::contains))
        cache.remove(keys.take(1))
        assertFalse(cache.contains(keys[0]))
    }

    /** Runs [other] over and over on a second thread for as long as [block] takes. */
    private fun alongside(other: () -> Unit, block: () -> Unit) {
        val done = AtomicBoolean(false)
        val thread = Thread { while (!done.get()) other() }.apply { isDaemon = true; start() }
        try {
            block()
        } finally {
            done.set(true)
            thread.join()
        }
    }

    @Test
    fun aTileWrittenWhileTheCacheOpensIsKept() {
        val tile = pngHeaderBytes(4 * 1024 * 1024)
        val lost = (1..40).filter { round ->
            val dir = folder.newFolder("open$round")
            val cache = DiskTileCache(dir, maxBytes = 10L * 1024 * 1024)
            val written = AtomicBoolean(false)
            // Opens it as soon as the unfinished file is there.
            val reader = Thread {
                while (!written.get() && dir.walkTopDown().none { it.name.endsWith(".tmp") }) Thread.onSpinWait()
                cache.contains("old/1/1/1")
            }.apply { isDaemon = true; start() }
            try {
                cache.put("new/1/1/1", tile)
            } finally {
                written.set(true)
                reader.join()
            }
            !cache.contains("new/1/1/1")
        }
        assertEquals(emptyList<Int>(), lost)
    }

    @Test
    fun aTileIsKeptWhenTheLastOneNextToItIsRemoved() {
        val cache = DiskTileCache(folder.newFolder("neighbours"), maxBytes = 10L * 1024 * 1024)
        alongside({
            cache.put("a/1/1/old", pngHeaderBytes(80))
            cache.remove(listOf("a/1/1/old"))
        }) {
            val lost = (1..1_000).filter {
                cache.put("a/1/1/$it", pngHeaderBytes(80))
                val kept = cache.contains("a/1/1/$it")
                cache.remove(listOf("a/1/1/$it"))
                !kept
            }
            assertEquals(emptyList<Int>(), lost)
        }
    }

    @Test
    fun plannerHandlesNegativeAntimeridianFullWorldAndInvertedBounds() {
        val posBounds = OfflineBounds(
            leftX = 0.9998,
            topY = 0.4998,
            rightX = 1.0002,
            bottomY = 0.5002,
            center = LatLng(0.0, 180.0),
            zoom = 11.0,
        )
        val negBounds = posBounds.copy(leftX = -0.0002, rightX = 0.0002)
        val posPlan = OfflineRegionPlanner.plan(posBounds, MapLayer.STANDARD, OfflineDetail.OVERVIEW)
        val negPlan = OfflineRegionPlanner.plan(negBounds, MapLayer.STANDARD, OfflineDetail.OVERVIEW)
        assertEquals(posPlan.tiles.map { it.path }.toSet(), negPlan.tiles.map { it.path }.toSet())
        assertTrue(negPlan.tiles.any { it.x == 0 })
        assertTrue(negPlan.tiles.any { it.x == (1 shl it.z) - 1 })

        // Full-world horizontal span deduplicates cleanly to 0 until n columns per zoom.
        val fullWorld = OfflineBounds(
            leftX = -0.2,
            topY = 0.4,
            rightX = 1.2,
            bottomY = 0.6,
            center = LatLng(0.0, 0.0),
            zoom = 2.0,
        )
        val worldPlan = OfflineRegionPlanner.plan(fullWorld, MapLayer.STANDARD, OfflineDetail.OVERVIEW)
        assertEquals(worldPlan.tiles.size, worldPlan.tiles.map { it.path }.toSet().size)
        val z2Tiles = worldPlan.tiles.filter { it.z == 2 }
        assertEquals(setOf(0, 1, 2, 3), z2Tiles.map { it.x }.toSet())

        // Inverted bounds clamp safely to a valid non-empty minimal plan.
        val inverted = OfflineBounds(
            leftX = 0.52,
            topY = 0.48,
            rightX = 0.48,
            bottomY = 0.44,
            center = LatLng(0.0, 0.0),
            zoom = 11.0,
        )
        val invPlan = OfflineRegionPlanner.plan(inverted, MapLayer.STANDARD, OfflineDetail.OVERVIEW)
        assertTrue(invPlan.totalTiles > 0)
        assertFalse(invPlan.exceedsLimit)
    }

    @Test
    fun savedRegionLimitsAllowSameBucketReplacementAndUnionCoverageAtCapacity() {
        val existing = (0 until OfflineMapCache.MAX_SAVED_REGIONS).map { i ->
            val lat = 10.0 + i * 2.0
            val b = boundsAround(LatLng(lat, 2.0), zoom = 12.0, halfSpan = 0.0002)
            val p = OfflineRegionPlanner.plan(b, MapLayer.STANDARD, OfflineDetail.OVERVIEW)
            OfflineRegion(
                id = "r$i",
                name = "Area $i",
                layer = MapLayer.STANDARD,
                detail = OfflineDetail.OVERVIEW,
                bounds = b,
                minZoom = p.minZoom,
                maxZoom = p.maxZoom,
                tileCount = p.totalTiles,
                bytes = 1_000L,
                savedAt = 1_000L,
                missing = 0,
            )
        }
        // DARK shares the VECTOR bucket with STANDARD: covering r0 has room and replaces r0 at 24/24.
        val coverBounds = boundsAround(LatLng(10.0, 2.0), zoom = 12.0, halfSpan = 0.0004)
        val darkPlan = OfflineRegionPlanner.plan(coverBounds, MapLayer.DARK, OfflineDetail.OVERVIEW)
        assertTrue(OfflineRegionPlanner.hasRoom(darkPlan, existing))
        val darkRegion = existing.first().copy(
            id = "dark-cover",
            layer = MapLayer.DARK,
            bounds = coverBounds,
            minZoom = darkPlan.minZoom,
            maxZoom = darkPlan.maxZoom,
            tileCount = darkPlan.totalTiles,
        )
        val afterDark = OfflineRegionPlanner.withRegion(existing, darkRegion)
        assertEquals(OfflineMapCache.MAX_SAVED_REGIONS, afterDark.size)
        assertTrue(afterDark.any { it.id == "dark-cover" })
        assertFalse(afterDark.any { it.id == "r0" })

        // SATELLITE is a different bucket: cannot replace STANDARD r0 when already at 24/24.
        val satPlan = OfflineRegionPlanner.plan(coverBounds, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        assertFalse(OfflineRegionPlanner.hasRoom(satPlan, existing))
    }

    @Test
    fun failedStaleTileUpdateDoesNotReportDownloaded() = runBlocking {
        var now = 1_000_000L
        val bounds = boundsAround(LatLng(48.8566, 2.3522), zoom = 12.0, halfSpan = 0.0002)
        val initialPlan = OfflineRegionPlanner.plan(bounds, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        val target = initialPlan.tiles.first()
        val smallDisk = DiskTileCache(folder.newFolder("stale_update"), maxBytes = 100L, clock = { now })
        assertTrue(smallDisk.put(target.path, pngHeaderBytes(80)))
        smallDisk.keepSaved(setOf(target.path))

        // Age the tile past FRESH_MS so the downloader attempts to refresh it.
        now += OfflineMapCache.FRESH_MS + 10_000L
        val stalePlan = OfflineRegionPlanner.plan(bounds, MapLayer.SATELLITE, OfflineDetail.OVERVIEW, smallDisk)
        assertTrue(stalePlan.toDownload >= 1)

        // Server returns a valid PNG larger than maxBytes (120 > 100), so disk.put rejects it while old copy stays.
        val downloader = OfflineTileDownloader(
            disk = smallDisk,
            fetch = { pngHeaderBytes(120) },
            validate = { _, bytes -> bytes.size >= 8 },
            sleep = {},
        )
        val singleTilePlan = stalePlan.copy(tiles = listOf(target), alreadyCached = 0, toDownload = 1)
        val result = downloader.download(singleTilePlan, "Paris") {}
        assertEquals("rejected stale update must not count as downloaded", 0, result.downloaded)
        assertEquals(1, result.failed)
    }
}

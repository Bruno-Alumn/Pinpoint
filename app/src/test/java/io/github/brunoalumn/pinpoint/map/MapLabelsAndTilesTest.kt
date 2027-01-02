package io.github.brunoalumn.pinpoint.map

import android.graphics.Bitmap
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.data.CameraPosition
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineBounds
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.OfflineRegion
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.hypot

class MapLabelsAndTilesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun streetLabelsTooCloseWrapsAcrossAntimeridian() {
        val world = 256.0 * 3.0 * (1 shl 16)
        val density = 3f
        val y = Mercator.y(0.0)
        // Two points just across ±180° (~20 m apart on the equator).
        val westOfLine = Mercator.x(179.9999)
        val eastOfLine = Mercator.x(-179.9999)

        assertTrue(streetLabelsTooClose(westOfLine, y, eastOfLine, y, world, density))
        // Points well separated across the map are not considered too close.
        assertFalse(streetLabelsTooClose(Mercator.x(179.0), y, Mercator.x(-179.0), y, world, density))
    }

    @Test
    fun mapLabelIdIsComputedOnceWithoutReallocating() {
        val label = MapLabel("Gran Via", LabelStyle.STREET, 0.489, 0.376, 12f)
        val first = label.id
        val second = label.id
        assertSame(first, second)
        assertTrue(first.contains("Gran Via"))
    }

    @Test
    fun relativeScreenOffsetWrapsAcrossAntimeridianWithoutTearing() {
        val worldPx = 256.0 * (1 shl 15)
        val center = LatLng(0.0, 179.999)
        val liveEast = LatLng(0.0, -179.999)
        val anchor = Offset(500f, 400f)

        val projected = relativeScreenOffset(
            anchor = anchor,
            anchorWorldX = Mercator.x(center.lng),
            anchorWorldY = Mercator.y(center.lat),
            target = liveEast,
            worldPx = worldPx,
        )

        val dx = projected.x - anchor.x
        // 0.002° east across ±180° is a small positive screen offset (~46.6 px), never ~-worldPx.
        assertTrue("Expected small positive dx across antimeridian, got $dx", dx in 10f..100f)
        assertEquals(anchor.y, projected.y, 1e-2f)
        assertTrue(abs(dx) < worldPx / 2.0)
    }

    @Test
    fun missingTileCacheEnforcesBoundedLruAndTtlExpiry() {
        var nowMs = 1_000L
        val cache = MissingTileCache(maxEntries = 3, ttlMs = 10_000L, clockMs = { nowMs })
        val k1 = TileKey(TileSource.CLEAN_LIGHT, 14, 1, 1)
        val k2 = TileKey(TileSource.CLEAN_LIGHT, 14, 2, 1)
        val k3 = TileKey(TileSource.CLEAN_LIGHT, 14, 3, 1)
        val k4 = TileKey(TileSource.CLEAN_LIGHT, 14, 4, 1)

        cache.mark(k1)
        cache.mark(k2)
        cache.mark(k3)
        assertEquals(3, cache.size)

        // Touch k1 so k2 becomes the least-recently-used entry.
        assertTrue(k1 in cache)
        cache.mark(k4)
        assertEquals(3, cache.size)
        assertTrue(k1 in cache)
        assertFalse(k2 in cache)
        assertTrue(k3 in cache)
        assertTrue(k4 in cache)

        // Advance time past TTL: entries expire and are evicted on lookup.
        nowMs += 9_999L
        assertTrue(k4 in cache)
        nowMs += 1L
        assertFalse(k4 in cache)
        assertFalse(k1 in cache)
        assertFalse(k3 in cache)
        assertEquals(0, cache.size)

        cache.mark(k1)
        assertEquals(1, cache.size)
        cache.clear()
        assertEquals(0, cache.size)
        assertFalse(k1 in cache)
    }

    @Test
    fun tileRetryActionHandlesMissingPermanent4xxRateLimitAndTransientErrors() {
        assertEquals(TileRetryAction.MarkMissing, TileLoader.tileRetryAction(404, 0))
        assertEquals(TileRetryAction.MarkMissing, TileLoader.tileRetryAction(410, 2))

        assertEquals(TileRetryAction.GiveUp, TileLoader.tileRetryAction(400, 0))
        assertEquals(TileRetryAction.GiveUp, TileLoader.tileRetryAction(401, 0))
        assertEquals(TileRetryAction.GiveUp, TileLoader.tileRetryAction(403, 0))
        assertEquals(TileRetryAction.GiveUp, TileLoader.tileRetryAction(422, 1))

        // HTTP 429 backs off politely, honors Retry-After, and caps at MAX_RATE_LIMIT_MS.
        assertEquals(TileRetryAction.Retry(5_000L), TileLoader.tileRetryAction(429, 0))
        assertEquals(TileRetryAction.Retry(20_000L), TileLoader.tileRetryAction(429, 0, retryAfterMs = 20_000L))
        assertEquals(
            TileRetryAction.Retry(TileLoader.MAX_RATE_LIMIT_MS),
            TileLoader.tileRetryAction(429, 0, retryAfterMs = 300_000L),
        )

        // HTTP 408, 5xx, and IOException (null) use bounded exponential retry backoff.
        assertEquals(TileRetryAction.Retry(2_000L), TileLoader.tileRetryAction(408, 0))
        assertEquals(TileRetryAction.Retry(5_000L), TileLoader.tileRetryAction(503, 1))
        assertEquals(TileRetryAction.Retry(30_000L), TileLoader.tileRetryAction(null, 99))
    }

    @Test
    fun mapStateClampFlingVelocityRejectsSpikesAndPreservesDirection() {
        val density = 3f
        assertNull(MapState.clampFlingVelocity(Offset(Float.NaN, 500f), density))
        assertNull(MapState.clampFlingVelocity(Offset(Float.POSITIVE_INFINITY, 0f), density))
        assertNull(MapState.clampFlingVelocity(Offset(100f, 100f), density)) // < 120 * 3 = 360

        val normal = Offset(1_200f, -900f)
        assertEquals(normal, MapState.clampFlingVelocity(normal, density))

        // Extreme VelocityTracker spike (3-4-5 triangle) clamps to MAX_FLING_DP_PER_SEC * density preserving ratio.
        val clamped = requireNotNull(MapState.clampFlingVelocity(Offset(300_000f, -400_000f), density))
        val maxMag = MapState.MAX_FLING_DP_PER_SEC * density
        assertEquals(maxMag.toDouble(), hypot(clamped.x.toDouble(), clamped.y.toDouble()), 1e-1)
        assertEquals(0.6, clamped.x / maxMag.toDouble(), 1e-3)
        assertEquals(-0.8, clamped.y / maxMag.toDouble(), 1e-3)

        // jumpTo settles cleanly across valid coordinates and ignores non-finite input.
        val state = MapState(CameraPosition(LatLng(40.4168, -3.7038), 14.0))
        state.layout(IntSize(1080, 2400), density)
        state.jumpTo(LatLng(43.3183, -1.9812), 16.0)
        assertEquals(43.3183, state.center.lat, 1e-3)
        assertEquals(-1.9812, state.center.lng, 1e-3)
        assertEquals(16.0, state.zoom, 1e-6)
        state.jumpTo(LatLng(Double.NaN, 0.0), 12.0)
        assertEquals(43.3183, state.center.lat, 1e-3)
    }

    @Test
    fun minimalCircularSpanAndFitHandleAntimeridianRoutesAndRejectInvalidCoords() {
        // Two points straddling ±180° produce a tiny arc centered right on ±180° (Mercator x = 0.0).
        val (crossCenter, crossSpan) = MapState.minimalCircularSpan(
            doubleArrayOf(Mercator.x(179.9), Mercator.x(-179.9)),
        )
        assertEquals(0.2 / 360.0, crossSpan, 1e-6)
        assertTrue("Expected center near 0.0/1.0, got $crossCenter", crossCenter < 1e-6 || crossCenter > 1.0 - 1e-6)

        // Multi-continent route spanning > 180° from first point is order-independent and uses minimal arc.
        val orderA = doubleArrayOf(Mercator.x(-0.1), Mercator.x(151.2), Mercator.x(174.8), Mercator.x(-179.0))
        val orderB = doubleArrayOf(Mercator.x(-179.0), Mercator.x(174.8), Mercator.x(-0.1), Mercator.x(151.2))
        val (centerA, spanA) = MapState.minimalCircularSpan(orderA)
        val (centerB, spanB) = MapState.minimalCircularSpan(orderB)
        assertEquals(spanA, spanB, 1e-9)
        assertEquals(centerA, centerB, 1e-9)
        assertTrue("Expected compact Pacific/Eurasia span (~0.503), got $spanA", spanA in 0.49..0.52)

        // Single point & empty input stay well-defined.
        assertEquals(0.0, MapState.minimalCircularSpan(doubleArrayOf(0.75)).second, 1e-9)
        assertEquals(0.0, MapState.minimalCircularSpan(DoubleArray(0)).second, 1e-9)

        // MapState.fit across ±180° zooms tightly around Fiji instead of zooming out to the whole globe,
        // and filters out-of-range coordinates like lat = 999.0.
        val state = MapState(CameraPosition(LatLng(0.0, 0.0), 3.0))
        state.layout(IntSize(1080, 2400), 3f)
        state.fit(listOf(LatLng(-17.8, 179.8), LatLng(999.0, 0.0), LatLng(-17.8, -179.8)))
        assertTrue("Expected tight antimeridian zoom >= 9.0, got ${state.zoom}", state.zoom >= 9.0)
        assertEquals(-17.8, state.center.lat, 0.2)
        assertTrue("Expected longitude near ±180°, got ${state.center.lng}", abs(state.center.lng) > 179.0)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tileLoaderRetryNowCancelsBackoffClearsMissingAndRequeuesLastWantedImmediately() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = DiskTileCache(tempFolder.newFolder("tiles-retry"), maxBytes = 4L * 1024 * 1024)
        val key404 = TileKey(TileSource.IMAGERY, 14, 10, 20)
        val keyOffline = TileKey(TileSource.IMAGERY, 14, 11, 20)
        val attempts404 = AtomicInteger(0)
        val attemptsOffline = AtomicInteger(0)

        val loader = TileLoader(
            disk = cache,
            mainDispatcher = dispatcher,
            diskWork = dispatcher,
            netWork = dispatcher,
            fetchBytes = { key ->
                when (key) {
                    key404 -> {
                        attempts404.incrementAndGet()
                        throw HttpStatusException(404)
                    }
                    keyOffline -> {
                        attemptsOffline.incrementAndGet()
                        throw IOException("offline")
                    }
                    else -> ByteArray(0)
                }
            },
        )
        try {
            loader.want(listOf(key404, keyOffline))
            runCurrent()
            assertEquals(1, attempts404.get())
            assertEquals(1, attemptsOffline.get())
            assertTrue(loader.offline)

            // Re-declaring the same tiles while 404 is cached & offline tile is sleeping must NOT re-fetch yet.
            loader.want(listOf(key404, keyOffline))
            runCurrent()
            assertEquals(1, attempts404.get())
            assertEquals(1, attemptsOffline.get())

            // Explicit retryNow() cancels sleeping retry timers, clears cached 404s, clears offline, and re-fetches immediately.
            val beforeArrivals = loader.arrivals
            loader.retryNow()
            assertFalse(loader.offline)
            assertEquals(beforeArrivals + 1, loader.arrivals)
            runCurrent()
            assertEquals(2, attempts404.get())
            assertEquals(2, attemptsOffline.get())
        } finally {
            loader.clearCache()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onlyPartsOfTheMapThatCannotBeShownCountAsOffline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 1_000L
        val cache = DiskTileCache(tempFolder.newFolder("tiles-stale"), maxBytes = 4L * 1024 * 1024, clock = { now })
        val old = TileKey(TileSource.IMAGERY, 14, 10, 20)
        val absent = TileKey(TileSource.IMAGERY, 14, 11, 20)
        cache.put(old.path, byteArrayOf(1))
        now += TileLoader.FRESH_MS + 1
        var failure: () -> Exception = { IOException("offline") }
        var fetches = 0
        // The Android stubs of unit tests have no way to make one.
        val picture = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null).let { it.javaClass.getMethod("allocateInstance", Class::class.java).invoke(it, Bitmap::class.java) as Bitmap }
        val loader = TileLoader(
            disk = cache,
            mainDispatcher = dispatcher,
            diskWork = dispatcher,
            netWork = dispatcher,
            fetchBytes = { fetches++; throw failure() },
            decodeBitmap = { picture },
        )
        try {
            for (kind in listOf<() -> Exception>({ IOException("offline") }, { HttpStatusException(503) })) {
                failure = kind
                fetches = 0
                val before = loader.arrivals
                loader.want(listOf(old))
                runCurrent()
                assertEquals("the old one is shown", before + 1, loader.arrivals)
                assertEquals("and a newer one asked for", 1, fetches)
                assertFalse("nothing is missing", loader.offline)
                loader.want(listOf(old, absent))
                runCurrent()
                assertTrue("a part is missing", loader.offline)
                loader.want(emptyList())
                assertFalse(loader.offline)
            }
        } finally {
            loader.clearCache()
        }
    }

    @Test
    fun mapStateRightInsetShiftsAnchorVisibleBoundsAndFitForRtlWideLayouts() {
        val state = MapState(CameraPosition(LatLng(40.4168, -3.7038), 14.0))
        state.layout(IntSize(1200, 800), 2f)

        // LTR wide rail on the left (400 px): anchor centers in [400..1200] -> x = 800.
        state.insets(top = 0f, bottom = 0f, left = 400f, right = 0f)
        assertEquals(800f, state.anchor.x, 1e-3f)
        val ltrBounds = requireNotNull(state.visibleBounds())

        // RTL wide rail on the right (400 px): anchor centers in [0..800] -> x = 400, same visible width.
        state.insets(top = 0f, bottom = 0f, left = 0f, right = 400f)
        assertEquals(400f, state.anchor.x, 1e-3f)
        val rtlBounds = requireNotNull(state.visibleBounds())
        assertEquals(ltrBounds.rightX - ltrBounds.leftX, rtlBounds.rightX - rtlBounds.leftX, 1e-9)

        // Non-finite / negative right inset is sanitized to 0.
        state.insets(top = 0f, bottom = 0f, left = 0f, right = Float.NaN)
        assertEquals(600f, state.anchor.x, 1e-3f)
        state.insets(top = 0f, bottom = 0f, left = 0f, right = -100f)
        assertEquals(600f, state.anchor.x, 1e-3f)

        // fit() accounts for right inset identically to left inset when choosing zoom.
        val route = listOf(LatLng(40.40, -3.72), LatLng(40.43, -3.68))
        val ltrState = MapState(CameraPosition(LatLng(40.4168, -3.7038), 10.0))
        ltrState.layout(IntSize(1200, 800), 2f)
        ltrState.insets(top = 0f, bottom = 0f, left = 420f, right = 0f)
        ltrState.fit(route)

        val rtlState = MapState(CameraPosition(LatLng(40.4168, -3.7038), 10.0))
        rtlState.layout(IntSize(1200, 800), 2f)
        rtlState.insets(top = 0f, bottom = 0f, left = 0f, right = 420f)
        rtlState.fit(route)

        assertEquals(ltrState.zoom, rtlState.zoom, 1e-6)
        assertEquals(ltrState.center.lat, rtlState.center.lat, 1e-6)
        assertEquals(ltrState.center.lng, rtlState.center.lng, 1e-6)
    }

    @Test
    fun offlineRegionPlannerNormalizesExtremeAndAntimeridianPolarBoundsWithoutOverflow() {
        // Extreme shifted leftX/rightX from corrupted/unwrapped bounds must normalize cleanly without Int overflow.
        val extreme = OfflineBounds(
            leftX = 1e12 + 0.500,
            topY = 0.375,
            rightX = 1e12 + 0.501,
            bottomY = 0.376,
            center = LatLng(40.4, 0.2),
            zoom = 14.0,
        )
        val extremePlan = OfflineRegionPlanner.plan(extreme, MapLayer.STANDARD, OfflineDetail.OVERVIEW)
        assertFalse(extremePlan.exceedsLimit)
        assertTrue("Expected non-empty tile plan for normalized bounds", extremePlan.tiles.isNotEmpty())
        assertTrue(extremePlan.tiles.all { it.x in 0 until (1 shl it.z) && it.y in 0 until (1 shl it.z) })

        // Antimeridian crossing (negative leftX to positive rightX) matches wrapped [0.99985..1.00015] identically.
        val negCross = OfflineBounds(
            leftX = -0.00015,
            topY = 0.49985,
            rightX = 0.00015,
            bottomY = 0.50015,
            center = LatLng(0.0, 180.0),
            zoom = 12.0,
        )
        val posCross = negCross.copy(leftX = 0.99985, rightX = 1.00015)
        val negPlan = OfflineRegionPlanner.plan(negCross, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        val posPlan = OfflineRegionPlanner.plan(posCross, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        assertFalse(negPlan.exceedsLimit)
        assertTrue(negPlan.tiles.isNotEmpty())
        assertEquals(posPlan.tiles.map { it.path }.toSet(), negPlan.tiles.map { it.path }.toSet())

        // North & South polar bounds extending past [0, 1] clamp symmetrically to valid tile rows without tripping exceedsLimit.
        val northPolar = OfflineBounds(
            leftX = 0.25,
            topY = -0.2,
            rightX = 0.2503,
            bottomY = 0.0003,
            center = LatLng(85.05, -90.0),
            zoom = 12.0,
        )
        val southPolar = OfflineBounds(
            leftX = 0.25,
            topY = 0.9997,
            rightX = 0.2503,
            bottomY = 1.2,
            center = LatLng(-85.05, -90.0),
            zoom = 12.0,
        )
        val northPlan = OfflineRegionPlanner.plan(northPolar, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        val southPlan = OfflineRegionPlanner.plan(southPolar, MapLayer.SATELLITE, OfflineDetail.OVERVIEW)
        assertFalse(northPlan.exceedsLimit)
        assertFalse(southPlan.exceedsLimit)
        assertTrue(northPlan.tiles.isNotEmpty())
        assertTrue(southPlan.tiles.isNotEmpty())
        assertTrue(northPlan.tiles.all { it.y in 0 until (1 shl it.z) })
        assertTrue(southPlan.tiles.all { it.y in 0 until (1 shl it.z) })
        assertTrue(northPlan.tiles.any { it.y == 0 })
        assertTrue(southPlan.tiles.any { it.y == (1 shl it.z) - 1 })
        assertEquals(northPlan.totalTiles, southPlan.totalTiles)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tileLoaderEvictsCorruptCachedVectorAndRasterTilesAndRecoversCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = DiskTileCache(tempFolder.newFolder("tiles-corrupt"), maxBytes = 4L * 1024 * 1024)
        val vecKey = TileKey(TileSource.CLEAN_LIGHT, 14, 8192, 6144)
        val rasterKey = TileKey(TileSource.IMAGERY, 14, 8193, 6144)
        val corruptMvt = byteArrayOf(0x1A, 0x7F) // truncated layer length-delimited frame
        val validMvt = byteArrayOf(
            0x1A, 0x07,
            0x0A, 0x05,
            'w'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'e'.code.toByte(), 'r'.code.toByte(),
        )
        val corruptPng = byteArrayOf(0x00, 0x01, 0x02, 0x03)

        // Seed disk cache with corrupt vector and corrupt raster tile bytes.
        cache.put(vecKey.data.path, corruptMvt)
        cache.put(rasterKey.path, corruptPng)
        assertNotNull(cache.get(vecKey.data.path))
        assertNotNull(cache.get(rasterKey.path))

        val vecFetches = AtomicInteger(0)
        val rasterFetches = AtomicInteger(0)
        var paintedVector: VectorTile? = null
        val loader = TileLoader(
            disk = cache,
            mainDispatcher = dispatcher,
            diskWork = dispatcher,
            netWork = dispatcher,
            paintWork = dispatcher,
            fetchBytes = { key ->
                when (key) {
                    vecKey.data -> {
                        vecFetches.incrementAndGet()
                        validMvt
                    }
                    rasterKey -> {
                        rasterFetches.incrementAndGet()
                        corruptPng
                    }
                    else -> ByteArray(0)
                }
            },
            paintTile = { _, tile, _ ->
                paintedVector = tile
                null
            },
            decodeBitmap = { null },
        )
        try {
            // Vector tile: corrupt cached bytes are evicted, valid tile is fetched, cached on disk, and handed to painter.
            loader.want(listOf(vecKey))
            runCurrent()
            assertEquals(1, vecFetches.get())
            assertNotNull(paintedVector)
            assertArrayEquals(validMvt, cache.get(vecKey.data.path)?.bytes)

            // Raster tile: corrupt cached bytes are evicted, network retries are bounded by MAX_CORRUPT_RETRIES.
            loader.want(listOf(rasterKey))
            advanceUntilIdle()
            assertNull(cache.get(rasterKey.path))
            assertEquals(TileLoader.MAX_CORRUPT_RETRIES, rasterFetches.get())
        } finally {
            loader.clearCache()
        }
    }

    @Test
    fun clipSegmentToRectHandlesInsideOutsideDiagonalMissAndExtremeZoomedSegments() {
        val out = FloatArray(4)

        // Fully inside rect: endpoints preserved exactly.
        assertTrue(clipSegmentToRect(10.0, 20.0, 300.0, 400.0, -72.0, -72.0, 1152.0, 2472.0, out))
        assertEquals(10f, out[0], 1e-4f)
        assertEquals(20f, out[1], 1e-4f)
        assertEquals(300f, out[2], 1e-4f)
        assertEquals(400f, out[3], 1e-4f)

        // Fully outside rect: rejected.
        assertFalse(clipSegmentToRect(-500.0, -500.0, -100.0, -100.0, -72.0, -72.0, 1152.0, 2472.0, out))

        // Diagonal whose bounding box overlaps [0, 100] x [0, 100] but the line itself misses the corner: rejected.
        assertFalse(clipSegmentToRect(-50.0, 80.0, 20.0, 150.0, 0.0, 0.0, 100.0, 100.0, out))

        // Extreme zoomed-in horizontal segment (±1e8 px): clipped cleanly to viewport margin without float precision loss.
        assertTrue(clipSegmentToRect(-1e8, 500.0, 1e8, 500.0, -72.0, -72.0, 1152.0, 2472.0, out))
        assertEquals(-72f, out[0], 1e-2f)
        assertEquals(500f, out[1], 1e-2f)
        assertEquals(1152f, out[2], 1e-2f)
        assertEquals(500f, out[3], 1e-2f)

        // Extreme zoomed-in diagonal segment (±1e8 px): clipped accurately to diagonal entry/exit corners.
        assertTrue(clipSegmentToRect(-1e8, -1e8, 1e8, 1e8, -72.0, -72.0, 1072.0, 1072.0, out))
        assertEquals(-72f, out[0], 1e-1f)
        assertEquals(-72f, out[1], 1e-1f)
        assertEquals(1072f, out[2], 1e-1f)
        assertEquals(1072f, out[3], 1e-1f)

        // Non-finite coordinates are rejected safely.
        assertFalse(clipSegmentToRect(Double.NaN, 0.0, 100.0, 100.0, 0.0, 0.0, 500.0, 500.0, out))
    }

    @Test
    fun favoriteClustersViewportCullsBeforeExclusionOnManySavedPins() {
        val madrid = LatLng(40.4168, -3.7038)
        val nearbyKept = LatLng(40.4170, -3.7038) // ~22 m north of madrid (outside 5 m exclusion)
        val excludedSpot = LatLng(40.41681, -3.7038) // ~1.1 m north of madrid (inside 5 m exclusion)
        val favorites = buildList {
            add(Place("ex1", "Excluded Pin", excludedSpot))
            add(Place("keep1", "Kept Neighbor", nearbyKept))
            // 248 worldwide off-screen favorites + 20 route stops.
            for (i in 0 until 248) {
                add(Place("far-$i", "Far $i", LatLng(-40.0 + (i % 80), -170.0 + (i % 160))))
            }
        }
        val excludedStops = List(20) { i ->
            if (i == 0) madrid else LatLng(40.50 + i * 0.01, -3.70)
        }
        val state = MapState(CameraPosition(madrid, 17.5))
        state.layout(IntSize(1080, 2400), 3f)
        val viewport = requireNotNull(FavoriteClusters.viewportOf(state, 3f))
        val projected = FavoriteClusters.project(favorites)

        val items = FavoriteClusters.layout(projected, viewport, excluded = excludedStops)
        val visibleIds = items.flatMap {
            when (it) {
                is FavoriteMapItem.Single -> listOf(it.place.id)
                is FavoriteMapItem.Cluster -> it.places.map { p -> p.id }
            }
        }
        assertEquals(listOf("keep1"), visibleIds)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offlineTileDownloaderCountsDiskWriteFailuresAndAbortsSiblingsPromptly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64) { 1 }
        val keys = List(12) { i -> TileKey(TileSource.IMAGERY, 14, 100 + i, 200) }
        val plan = OfflineRegionPlan(
            layer = MapLayer.SATELLITE,
            detail = OfflineDetail.OVERVIEW,
            bounds = OfflineBounds(0.5, 0.5, 0.501, 0.501, LatLng(0.0, 0.0), 14.0),
            minZoom = 14,
            maxZoom = 14,
            totalTiles = keys.size,
            alreadyCached = 0,
            toDownload = keys.size,
            estimatedDownloadBytes = keys.size * 72L,
            exceedsLimit = false,
            tiles = keys,
        )

        // 1. Disk cache budget smaller than tile size simulates ENOSPC/dropped write: must count as failed, not downloaded.
        val tinyDisk = DiskTileCache(tempFolder.newFolder("tiny-offline"), maxBytes = 10L)
        val enospcDownloader = OfflineTileDownloader(
            disk = tinyDisk,
            dispatcher = dispatcher,
            concurrency = 2,
            fetch = { validPng },
            sleep = { delay(it) },
        )
        val enospcResult = enospcDownloader.download(plan.copy(tiles = keys.take(4), totalTiles = 4), "Test") {}
        assertEquals(0, enospcResult.downloaded)
        assertEquals(0L, enospcResult.bytesDownloaded)
        assertEquals(4, enospcResult.failed)
        assertFalse(enospcResult.offlineAbort)

        // 2. Sibling worker stuck in a 15 s HTTP 429 sleep is cancelled immediately once OFFLINE_ABORT_STREAK trips.
        val normalDisk = DiskTileCache(tempFolder.newFolder("abort-offline"), maxBytes = 4L * 1024 * 1024)
        val abortDownloader = OfflineTileDownloader(
            disk = normalDisk,
            dispatcher = dispatcher,
            concurrency = 4,
            fetch = { key ->
                if (key == keys[0]) {
                    throw HttpStatusException(429, retryAfterMs = 15_000L)
                }
                throw IOException("network unreachable")
            },
            sleep = { delay(it) },
        )
        val startVirtualMs = currentTime
        val abortResult = abortDownloader.download(plan, "OfflineArea") {}
        val elapsedVirtualMs = currentTime - startVirtualMs
        assertTrue(abortResult.offlineAbort)
        assertTrue("Expected immediate sibling cancellation well below 15s 429 sleep, took ${elapsedVirtualMs}ms", elapsedVirtualMs < 5_000L)
    }

    @Test
    fun coincidentFavoritesRemainTappableWhenActivePinSitsOnClusterAndCycleCleanly() {
        val tower = LatLng(40.4168, -3.7038)
        val solo = LatLng(40.4173, -3.7038) // ~55 m away
        val f1 = Place("a", "Office 1F", tower)
        val f2 = Place("b", "Lobby Cafe", tower)
        val f3 = Place("c", "Rooftop Gym", tower)
        val soloPlace = Place("s", "Solo Pin", solo)

        val state = MapState(CameraPosition(tower, 18.5))
        state.layout(IntSize(1080, 2400), 3f)
        val vp = requireNotNull(FavoriteClusters.viewportOf(state, 3f))
        val projected = FavoriteClusters.project(listOf(f1, f2, f3, soloPlace))

        // Excluding both tower and solo suppresses the single pin at solo while keeping the 3-pin cluster at tower tappable.
        val items = FavoriteClusters.layout(projected, vp, excluded = listOf(tower, solo))
        assertEquals(1, items.size)
        val cluster = items.single() as FavoriteMapItem.Cluster
        assertEquals(listOf("a", "b", "c"), cluster.places.map { it.id })

        // Tapping the cluster center hits the cluster cleanly.
        val hit = FavoriteClusters.hitTest(items, cluster.x, cluster.y, reachPx = 72f)
        assertEquals(cluster, hit)
        assertTrue(FavoriteClusters.shouldSelectDirectly(cluster.places, state.zoom))

        // Repeated taps cycle deterministically a -> b -> c -> a using explicit favoriteId.
        val first = requireNotNull(FavoriteClusters.pickNext(cluster.places, FavoriteClusters.resolveSelectedId(cluster.places, null)))
        assertEquals("a", first.id)
        val second = requireNotNull(FavoriteClusters.pickNext(cluster.places, FavoriteClusters.resolveSelectedId(cluster.places, first.id)))
        assertEquals("b", second.id)
        val third = requireNotNull(FavoriteClusters.pickNext(cluster.places, FavoriteClusters.resolveSelectedId(cluster.places, second.id)))
        assertEquals("c", third.id)
        val wrapped = requireNotNull(FavoriteClusters.pickNext(cluster.places, FavoriteClusters.resolveSelectedId(cluster.places, third.id)))
        assertEquals("a", wrapped.id)

        // Without explicit favoriteId (e.g. after SavedState restore), (at, name) resolves "b" cleanly instead of sticking on "a".
        assertEquals(
            "b",
            FavoriteClusters.resolveSelectedId(cluster.places, activeFavoriteId = null, activePinAt = tower, activePinName = "Lobby Cafe"),
        )
        // Unknown favoriteId falls back cleanly to the first item in pickNext.
        assertEquals("a", FavoriteClusters.pickNext(cluster.places, currentSelectedId = "deleted-id")?.id)
    }

    @Test
    fun wrapSegmentNearAnchorKeepsAntimeridianAndTransPacificRoutesVisibleFromEveryEnd() {
        val anchorX = 540.0
        val anchorY = 1200.0
        val world = 256.0 * 3.0 * (1 shl 10)
        val wx = DoubleArray(2)
        val seg = FloatArray(4)

        // 1. Short 179.9° -> -179.9° hop across ±180° stays compact and clips cleanly across anchorX.
        val cx180 = Mercator.x(180.0)
        val xStart = MapState.wrap(Mercator.x(179.9) - cx180) * world + anchorX
        val xEnd = xStart + MapState.wrap(Mercator.x(-179.9) - Mercator.x(179.9)) * world
        wrapSegmentNearAnchor(xStart, xEnd, anchorX, world, wx)
        assertTrue(clipSegmentToRect(wx[0], anchorY, wx[1], anchorY, -72.0, -72.0, 1152.0, 2472.0, seg))
        assertTrue("Expected segment crossing center without tearing, got ${seg[0]}..${seg[2]}", seg[0] < anchorX && seg[2] > anchorX)
        assertTrue(abs(wx[1] - wx[0]) < world * 0.01)

        // 2. 286° eastbound trans-Pacific route (London -> Tokyo -> San Francisco -> New York):
        //    must clip at least one visible segment when centered on EVERY city (including New York,
        //    which previously drifted +worldPx off-screen without wrapSegmentNearAnchor).
        val cities = listOf(
            LatLng(51.5074, -0.1278), // London
            LatLng(35.6762, 139.6503), // Tokyo
            LatLng(37.7749, -122.4194), // San Francisco
            LatLng(40.7128, -74.0060), // New York
        )
        val xs = DoubleArray(cities.size) { Mercator.x(cities[it].lng) }
        val ys = DoubleArray(cities.size) { Mercator.y(cities[it].lat) }
        for (cam in cities) {
            val camX = Mercator.x(cam.lng)
            val camY = Mercator.y(cam.lat)
            var lastX = MapState.wrap(xs[0] - camX) * world + anchorX
            var lastY = (ys[0] - camY) * world + anchorY
            var visibleSegments = 0
            for (i in 1 until xs.size) {
                val nextX = lastX + MapState.wrap(xs[i] - xs[i - 1]) * world
                val nextY = (ys[i] - camY) * world + anchorY
                wrapSegmentNearAnchor(lastX, nextX, anchorX, world, wx)
                if (clipSegmentToRect(wx[0], lastY, wx[1], nextY, -72.0, -72.0, 1152.0, 2472.0, seg)) {
                    visibleSegments++
                }
                lastX = nextX
                lastY = nextY
            }
            assertTrue("Expected visible route segment when camera is at $cam", visibleSegments > 0)
        }
    }

    @Test
    fun offlineRegionDeletableTilePathsAndConcurrentCacheOpsStayConsistent() {
        val boundsA = OfflineBounds(0.4890, 0.3760, 0.4894, 0.3764, LatLng(40.4168, -3.7038), 13.0)
        val boundsB = OfflineBounds(0.4892, 0.3762, 0.4896, 0.3766, LatLng(40.4150, -3.7000), 13.0)
        val regionA = OfflineRegion("a", "Sol Light", MapLayer.STANDARD, OfflineDetail.OVERVIEW, boundsA, 10, 14, 10, 100L, 1L)
        val regionB = OfflineRegion("b", "Retiro Dark", MapLayer.DARK, OfflineDetail.OVERVIEW, boundsB, 10, 14, 10, 100L, 2L)

        // STANDARD and DARK share vector tiles (`clean/...`): unique paths exclude regionB's tiles AND active download paths.
        val uniqueWithoutProtected = OfflineRegionPlanner.deletableTilePaths(regionA, listOf(regionB))
        val tilesB = OfflineRegionPlanner.plan(boundsB, MapLayer.DARK, OfflineDetail.OVERVIEW).tiles.map { it.path }.toSet()
        assertTrue(uniqueWithoutProtected.none { it in tilesB })

        val protectedPath = uniqueWithoutProtected.firstOrNull()
        if (protectedPath != null) {
            val withProtected = OfflineRegionPlanner.deletableTilePaths(regionA, listOf(regionB), setOf(protectedPath))
            assertFalse("Protected active-download tile must not be scheduled for deletion", protectedPath in withProtected)
            assertEquals(uniqueWithoutProtected.size - 1, withProtected.size)
        }

        // Concurrent download + remove + clearPrefixes + setMaxBytes shrink stays crash-free with exact disk accounting.
        val cacheDir = tempFolder.newFolder("offline-concurrent")
        val disk = DiskTileCache(cacheDir, maxBytes = 64L * 1024)
        val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(512) { 7 }
        val keys = List(24) { i -> TileKey(TileSource.IMAGERY, 14, 200 + i, 300) }
        val plan = OfflineRegionPlan(
            layer = MapLayer.SATELLITE,
            detail = OfflineDetail.OVERVIEW,
            bounds = boundsA,
            minZoom = 14,
            maxZoom = 14,
            totalTiles = keys.size,
            alreadyCached = 0,
            toDownload = keys.size,
            estimatedDownloadBytes = keys.size * 520L,
            exceedsLimit = false,
            tiles = keys,
        )
        runBlocking {
            val downloader = OfflineTileDownloader(disk = disk, dispatcher = Dispatchers.IO, concurrency = 4, fetch = { validPng })
            val dlJob = launch(Dispatchers.IO) { downloader.download(plan, "Concurrent") {} }
            val mutJob = launch(Dispatchers.IO) {
                disk.remove(keys.take(6).map { it.path })
                disk.setMaxBytes(8L * 1024)
                disk.clearPrefixes(setOf("topo"))
            }
            dlJob.join()
            mutJob.join()
        }
        val diskBytes = cacheDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.sumOf { it.length() }
        assertEquals(diskBytes, disk.sizeBytes)
        assertTrue(disk.sizeBytes <= disk.maxBytes)
    }

    @Test
    fun resolvePinchFocusFallsBackCleanlyOnUnspecifiedOrNonFiniteCentroid() {
        val prev = Offset(400f, 600f)
        val cur = Offset(420f, 590f)

        assertEquals(cur, resolvePinchFocus(cur, prev))
        assertEquals(prev, resolvePinchFocus(Offset.Unspecified, prev))
        assertEquals(prev, resolvePinchFocus(Offset(Float.NaN, 500f), prev))
        assertEquals(prev, resolvePinchFocus(Offset(500f, Float.POSITIVE_INFINITY), prev))
    }

    @Test fun `a fade is finished even when a slow frame takes up the time that was left`() = runTest {
        var now = 0L
        val drawn = ArrayList<Long>()
        // Each frame is drawn right after its callback, and drawing the second one takes half a second.
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                now += 16
                return onFrame(now).also {
                    drawn += now
                    if (drawn.size == 2) now += 500
                }
            }
        }
        withContext(clock) { framesFor(192, { now }) {} }
        assertEquals(listOf(16L, 32L, 548L), drawn)
        assertTrue("one frame shows the end of the fade", drawn.last() >= 192)
    }

    @Test
    fun theTilesOnScreenAlwaysFitInMemory() {
        // A phone that gives apps 48 MB, with satellite pictures and names filling the screen.
        assertEquals(64 * 257, TileLoader.memoryKb(budgetKb = 9_830, wantedKb = 64L * 257))
        assertEquals(51_200, TileLoader.memoryKb(budgetKb = 51_200, wantedKb = 64L * 257))
        assertEquals("bounded all the same", 160 * 1024, TileLoader.memoryKb(budgetKb = 9_830, wantedKb = 5_000L * 1_025))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun whereThereIsNoCloseUpPictureTheOneAboveIsFetched() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val picture = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null).let { it.javaClass.getMethod("allocateInstance", Class::class.java).invoke(it, Bitmap::class.java) as Bitmap }
        val fetched = mutableListOf<Int>()
        val loader = TileLoader(
            disk = DiskTileCache(tempFolder.newFolder("tiles-deep"), maxBytes = 4L * 1024 * 1024),
            mainDispatcher = dispatcher,
            diskWork = dispatcher,
            netWork = dispatcher,
            // Pictures here end at level 16.
            fetchBytes = { tile ->
                fetched += tile.z
                if (tile.z > 16) throw HttpStatusException(404)
                byteArrayOf(1)
            },
            decodeBitmap = { picture },
        )
        try {
            val close = TileKey(TileSource.IMAGERY, 18, 4000, 8000)
            val before = loader.arrivals
            loader.want(listOf(close, close.copy(x = 4001)))
            runCurrent()
            assertEquals("the wider one is shared", listOf(18, 18, 17, 16), fetched)
            assertEquals(before + 1, loader.arrivals)
            loader.want(listOf(close))
            runCurrent()
            assertFalse("missing ones are not asked for again", fetched.drop(4).any { it > 16 })
        } finally {
            loader.clearCache()
        }
    }

    @Test
    fun oldLanguageCodesMeanTheirNewOnes() {
        assertEquals(listOf("he", "id", "yi", "fr"), listOf("iw", "in", "ji", "fr").map(::nameLanguage))
    }

    @Test
    fun aFramedRouteEndsClearOfTheMapButtons() {
        val state = MapState(CameraPosition(LatLng(48.8530, 2.3499), 14.0))
        state.layout(IntSize(1080, 2400), 2.625f)
        state.insets(top = 400f, bottom = 900f, left = 0f, right = 0f)
        val end = LatLng(48.8530, 2.3560)
        state.fit(listOf(LatLng(48.8606, 2.3376), end))
        val at = state.toScreen(end)
        assertTrue("${at.x}", at.x <= 1080 - MapState.CONTROLS_DP * 2.625f + 1f)
        assertTrue("still fills the width", at.x > 780f)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tileLoaderDeduplicatesSharedVectorFlightsRefreshesStaleDiskAndHandlesRefillAndDiskUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var clockMs = 10_000L
        val disk = DiskTileCache(tempFolder.newFolder("tiles-shared-flight"), maxBytes = 4L * 1024 * 1024, clock = { clockMs })
        val validMvtV1 = byteArrayOf(0x1A, 0x07, 0x0A, 0x05, 'w'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'e'.code.toByte(), 'r'.code.toByte())
        val validMvtV2 = byteArrayOf(0x1A, 0x07, 0x0A, 0x05, 'p'.code.toByte(), 'a'.code.toByte(), 'r'.code.toByte(), 'k'.code.toByte(), 's'.code.toByte())
        val corruptMvt = byteArrayOf(0x1A, 0x7F)
        val picture = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null).let { it.javaClass.getMethod("allocateInstance", Class::class.java).invoke(it, Bitmap::class.java) as Bitmap }

        val childA = TileKey(TileSource.CLEAN_LIGHT, 16, 400, 600)
        val childB = TileKey(TileSource.CLEAN_LIGHT, 16, 401, 600)
        assertEquals(childA.data, childB.data)

        val k404 = TileKey(TileSource.IMAGERY, 14, 1, 1)
        val kOff = TileKey(TileSource.IMAGERY, 14, 2, 1)

        var fetchCount = 0
        var attempts404 = 0
        var attemptsOff = 0
        var vectorMode = 0 // 0 = v1, 1 = corrupt, 2 = offline, 3 = v2
        val paintedKeys = mutableListOf<TileKey>()

        val loader = TileLoader(
            disk = disk,
            mainDispatcher = dispatcher,
            diskWork = dispatcher,
            netWork = dispatcher,
            paintWork = dispatcher,
            fetchBytes = { key ->
                when (key) {
                    childA.data -> {
                        fetchCount++
                        when (vectorMode) {
                            0 -> validMvtV1
                            1 -> corruptMvt
                            2 -> throw IOException("offline")
                            else -> validMvtV2
                        }
                    }
                    k404 -> {
                        attempts404++
                        throw HttpStatusException(404)
                    }
                    kOff -> {
                        attemptsOff++
                        throw IOException("offline")
                    }
                    else -> byteArrayOf(1)
                }
            },
            paintTile = { _, _, key ->
                paintedKeys += key
                picture
            },
            decodeBitmap = { picture },
        )
        try {
            // 1. Two children sharing z=14 data tile deduplicate into a single network fetch and paint both.
            loader.want(listOf(childA, childB))
            runCurrent()
            assertEquals(1, fetchCount)
            assertTrue(childA in paintedKeys && childB in paintedKeys)
            assertArrayEquals(validMvtV1, disk.get(childA.data.path)?.bytes)

            // 2. Stale disk tile: corrupt refresh and offline refresh never clobber valid disk bytes or flip offline.
            clockMs += TileLoader.FRESH_MS + 1L
            vectorMode = 1
            loader.onDiskUpdated(evictMemory = true)
            runCurrent()
            assertFalse(loader.offline)
            assertArrayEquals(validMvtV1, disk.get(childA.data.path)?.bytes)

            vectorMode = 2
            loader.onDiskUpdated(evictMemory = true)
            runCurrent()
            assertFalse(loader.offline)
            assertArrayEquals(validMvtV1, disk.get(childA.data.path)?.bytes)

            // Valid stale refresh replaces disk bytes cleanly.
            vectorMode = 3
            loader.onDiskUpdated(evictMemory = true)
            runCurrent()
            assertArrayEquals(validMvtV2, disk.get(childA.data.path)?.bytes)

            // 3. onDiskUpdated clears missing & immediately re-requests active tiles; refill retries when offline.
            loader.want(listOf(k404))
            runCurrent()
            assertEquals(1, attempts404)
            assertFalse(loader.offline)

            loader.refill()
            runCurrent()
            assertEquals("online refill preserves 404 missing cache", 1, attempts404)

            val arrivalsBefore = loader.arrivals
            loader.onDiskUpdated()
            runCurrent()
            assertTrue(loader.arrivals > arrivalsBefore)
            assertFalse(loader.offline)
            assertEquals("onDiskUpdated clears missing and re-requests wanted tiles", 2, attempts404)

            loader.want(listOf(k404, kOff))
            runCurrent()
            assertTrue(loader.offline)
            val before404 = attempts404
            val beforeOff = attemptsOff
            loader.refill()
            runCurrent()
            assertEquals("offline refill retries missing 404 tile immediately", before404 + 1, attempts404)
            assertEquals("offline refill retries failed tile immediately", beforeOff + 1, attemptsOff)
        } finally {
            loader.clearCache()
        }
    }
}

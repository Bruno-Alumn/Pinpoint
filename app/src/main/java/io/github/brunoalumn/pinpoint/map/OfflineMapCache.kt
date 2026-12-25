package io.github.brunoalumn.pinpoint.map

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.data.CacheStats
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineBounds
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.OfflineRegion
import io.github.brunoalumn.pinpoint.net.Http
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Logical storage buckets exposed in Settings › Storage & Offline Maps. */
enum class CacheBucket(
    val label: String,
    val detail: String,
    val prefixes: Set<String>,
    val layers: Set<MapLayer>,
) {
    VECTOR(
        label = "Vector map",
        detail = "Shared by Light & Dark layers",
        prefixes = setOf("clean"),
        layers = setOf(MapLayer.STANDARD, MapLayer.DARK),
    ),
    SATELLITE(
        label = "Satellite",
        detail = "Imagery and place labels",
        prefixes = setOf("imagery", "imagery-labels"),
        layers = setOf(MapLayer.SATELLITE),
    ),
    TERRAIN(
        label = "Terrain",
        detail = "Topographic contour tiles",
        prefixes = setOf("topo"),
        layers = setOf(MapLayer.TERRAIN),
    ),
    ELEVATION(
        label = "Elevation",
        detail = "Ground altitude & route profiles",
        prefixes = setOf("elevation"),
        layers = emptySet(),
    );

    fun bytesIn(stats: CacheStats): Long = stats.bytesFor(prefixes)
    fun countIn(stats: CacheStats): Int = stats.countFor(prefixes)
}

/** Pre-flight estimate and tile list for pre-caching a visible map area. */
@Immutable
data class OfflineRegionPlan(
    val layer: MapLayer,
    val detail: OfflineDetail,
    val bounds: OfflineBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val totalTiles: Int,
    val alreadyCached: Int,
    val toDownload: Int,
    val estimatedDownloadBytes: Long,
    val exceedsLimit: Boolean,
    val maxAllowedTiles: Int = OfflineMapCache.MAX_TILES_PER_DOWNLOAD,
    val tiles: List<TileKey> = emptyList(),
) {
    val coversBothLightAndDark: Boolean
        get() = layer == MapLayer.STANDARD || layer == MapLayer.DARK

    val zoomLabel: String
        get() = if (minZoom == maxZoom) "z$minZoom" else "z$minZoom–$maxZoom"
}

/** Live progress snapshot emitted during an offline region download. */
@Immutable
data class OfflineDownloadProgress(
    val layer: MapLayer,
    val detail: OfflineDetail,
    val regionName: String,
    val total: Int,
    val completed: Int,
    val downloaded: Int,
    val skipped: Int,
    val failed: Int,
    val bytesDownloaded: Long,
    val active: Boolean,
    val cancelled: Boolean = false,
    val offlineAbort: Boolean = false,
) {
    val fraction: Float
        get() = if (total <= 0) 1f else (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

/** Constants and helpers for offline region pre-caching and disk cache limits. */
object OfflineMapCache {
    const val DEFAULT_CACHE_LIMIT_MB = 100
    const val MIN_CACHE_LIMIT_MB = 30
    const val MAX_CACHE_LIMIT_MB = 1024
    const val MAX_TILES_PER_DOWNLOAD = 600
    const val MAX_SAVED_REGIONS = 24
    const val FRESH_MS = 14L * 24 * 60 * 60 * 1000
    val CACHE_LIMIT_OPTIONS_MB = listOf(50, 100, 250, 500)

    fun clampCacheLimitMb(mb: Int): Int = mb.coerceIn(MIN_CACHE_LIMIT_MB, MAX_CACHE_LIMIT_MB)

    fun limitBytes(mb: Int): Long = clampCacheLimitMb(mb).toLong() * 1024L * 1024L

    /** Approximate bytes per tile for pre-download size estimates. */
    fun estimatedTileBytes(source: TileSource, z: Int): Long = when (source) {
        TileSource.CLEAN_LIGHT, TileSource.CLEAN_DARK -> when {
            z <= 6 -> 24_000L
            z <= 11 -> 42_000L
            else -> 52_000L
        }
        TileSource.IMAGERY -> 24_000L
        TileSource.IMAGERY_LABELS -> 11_000L
        TileSource.TOPO -> 34_000L
    }

    /** Human-friendly layer name for offline UI (noting Light & Dark share vector tiles). */
    fun offlineLayerLabel(layer: MapLayer): String = when (layer) {
        MapLayer.STANDARD, MapLayer.DARK -> "Light & Dark"
        MapLayer.SATELLITE -> "Satellite"
        MapLayer.TERRAIN -> "Terrain"
    }

    /** Storage bucket for a map layer. */
    fun bucketFor(layer: MapLayer): CacheBucket = when (layer) {
        MapLayer.STANDARD, MapLayer.DARK -> CacheBucket.VECTOR
        MapLayer.SATELLITE -> CacheBucket.SATELLITE
        MapLayer.TERRAIN -> CacheBucket.TERRAIN
    }
}

/**
 * Pure planner that translates a visible [OfflineBounds], [MapLayer], and [OfflineDetail]
 * into deduplicated server tile keys and accurate pre-download estimates.
 */
object OfflineRegionPlanner {
    private data class SourceZoomSpec(val source: TileSource, val levels: List<Int>)

    fun plan(
        bounds: OfflineBounds,
        layer: MapLayer,
        detail: OfflineDetail,
        cache: DiskTileCache? = null,
        maxAllowedTiles: Int = OfflineMapCache.MAX_TILES_PER_DOWNLOAD,
    ): OfflineRegionPlan {
        val specs = layer.sources.map { source -> SourceZoomSpec(source, targetLevels(source, bounds.zoom, detail)) }
        val minZoom = specs.minOf { it.levels.min() }
        val maxZoom = specs.maxOf { it.levels.max() }

        // Compute upper-bound tile count analytically first so huge zoomed-out views never OOM.
        var analyticalCount = 0L
        for (spec in specs) {
            for (z in spec.levels) {
                analyticalCount += countTilesAtZoom(bounds, z)
                if (analyticalCount > maxAllowedTiles * 2L) break
            }
            if (analyticalCount > maxAllowedTiles * 2L) break
        }

        if (analyticalCount > maxAllowedTiles) {
            val capped = analyticalCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val avgBytes = specs.sumOf { OfflineMapCache.estimatedTileBytes(it.source, maxZoom) } / specs.size.coerceAtLeast(1)
            return OfflineRegionPlan(
                layer = layer,
                detail = detail,
                bounds = bounds,
                minZoom = minZoom,
                maxZoom = maxZoom,
                totalTiles = capped,
                alreadyCached = 0,
                toDownload = capped,
                estimatedDownloadBytes = capped.toLong() * avgBytes,
                exceedsLimit = true,
                maxAllowedTiles = maxAllowedTiles,
                tiles = emptyList(),
            )
        }

        val ordered = LinkedHashMap<String, TileKey>()
        val centerX = bounds.leftX + (bounds.rightX - bounds.leftX) / 2.0
        val centerY = (bounds.topY + bounds.bottomY) / 2.0
        for (spec in specs) {
            for (z in spec.levels) {
                val n = 1 shl z
                val xRange = xTileRange(bounds, n)
                val yRange = yTileRange(bounds, n)
                val mx = centerX * n - 0.5
                val my = centerY * n - 0.5
                val levelCoords = ArrayList<Pair<Int, Int>>()
                for (y in yRange) {
                    for (x in xRange) {
                        levelCoords += x to y
                    }
                }
                // Center-out at each zoom level so the focal area downloads first.
                levelCoords.sortBy { (x, y) -> max(abs(x - mx), abs(y - my)) }
                for ((x, y) in levelCoords) {
                    val dataKey = TileKey(spec.source, z, x.mod(n), y).data
                    ordered.putIfAbsent(dataKey.path, dataKey)
                }
            }
        }

        val tiles = ordered.values.toList()
        if (tiles.size > maxAllowedTiles) {
            val avgBytes = specs.sumOf { OfflineMapCache.estimatedTileBytes(it.source, maxZoom) } / specs.size.coerceAtLeast(1)
            return OfflineRegionPlan(
                layer = layer,
                detail = detail,
                bounds = bounds,
                minZoom = minZoom,
                maxZoom = maxZoom,
                totalTiles = tiles.size,
                alreadyCached = 0,
                toDownload = tiles.size,
                estimatedDownloadBytes = tiles.size.toLong() * avgBytes,
                exceedsLimit = true,
                maxAllowedTiles = maxAllowedTiles,
                tiles = emptyList(),
            )
        }

        var alreadyCached = 0
        var estimatedBytes = 0L
        for (tile in tiles) {
            val age = cache?.ageMs(tile.path)
            if (age != null && age < OfflineMapCache.FRESH_MS) {
                alreadyCached++
            } else {
                estimatedBytes += OfflineMapCache.estimatedTileBytes(tile.source, tile.z)
            }
        }

        return OfflineRegionPlan(
            layer = layer,
            detail = detail,
            bounds = bounds,
            minZoom = minZoom,
            maxZoom = maxZoom,
            totalTiles = tiles.size,
            alreadyCached = alreadyCached,
            toDownload = tiles.size - alreadyCached,
            estimatedDownloadBytes = estimatedBytes,
            exceedsLimit = false,
            maxAllowedTiles = maxAllowedTiles,
            tiles = tiles,
        )
    }

    /** Returns the disk cache keys belonging exclusively to [region] and not covered by [remaining]. */
    fun uniqueTilePaths(region: OfflineRegion, remaining: List<OfflineRegion>): Set<String> {
        val target = plan(region.bounds, region.layer, region.detail, cache = null).tiles.mapTo(HashSet()) { it.path }
        if (target.isEmpty()) return emptySet()
        for (other in remaining) {
            if (other.id == region.id) continue
            val otherPaths = plan(other.bounds, other.layer, other.detail, cache = null).tiles
            for (tile in otherPaths) target.remove(tile.path)
            if (target.isEmpty()) break
        }
        return target
    }

    /** Zoom levels to fetch on the server for [source] at camera [zoom] and [detail]. */
    internal fun targetLevels(source: TileSource, zoom: Double, detail: OfflineDetail): List<Int> {
        val base = source.level(zoom).coerceIn(source.minZoom, source.deepest)
        val deepest = when {
            source.palette != null -> when (detail) {
                OfflineDetail.OVERVIEW -> (base + 1).coerceAtMost(source.deepest)
                OfflineDetail.STREETS -> max(base + 2, min(14, source.deepest)).coerceAtMost(source.deepest)
                OfflineDetail.MAX -> source.deepest
            }
            else -> when (detail) {
                OfflineDetail.OVERVIEW -> (base + 1).coerceAtMost(source.deepest)
                OfflineDetail.STREETS -> (base + 2).coerceAtMost(source.deepest)
                OfflineDetail.MAX -> (base + 3).coerceAtMost(source.deepest)
            }
        }
        val levels = LinkedHashSet<Int>()
        // Include overview parent matching MapView.overview() so coarse map paints immediately offline.
        if (source.palette != null && base >= 6) {
            levels += (base - 3).coerceAtLeast(source.minZoom)
        }
        if (base > source.minZoom) {
            levels += (base - 1).coerceAtLeast(source.minZoom)
        }
        for (z in base..deepest) {
            levels += z
        }
        return levels.sorted()
    }

    private fun countTilesAtZoom(bounds: OfflineBounds, z: Int): Long {
        val n = 1 shl z
        val xSpan = (bounds.rightX - bounds.leftX).coerceAtLeast(0.0)
        val xCount = if (xSpan >= 1.0) {
            n.toLong()
        } else {
            val r = xTileRange(bounds, n)
            (r.last - r.first + 1L).coerceIn(1L, n.toLong())
        }
        val yRange = yTileRange(bounds, n)
        val yCount = (yRange.last - yRange.first + 1L).coerceAtLeast(1L)
        return xCount * yCount
    }

    private fun xTileRange(bounds: OfflineBounds, n: Int): IntRange {
        val span = (bounds.rightX - bounds.leftX).coerceAtLeast(0.0)
        if (span >= 1.0) return 0 until n
        val minX = floor(bounds.leftX * n).toInt()
        val maxX = floor((bounds.rightX * n - 1e-9).coerceAtLeast(bounds.leftX * n)).toInt()
        return minX..maxX
    }

    private fun yTileRange(bounds: OfflineBounds, n: Int): IntRange {
        val top = bounds.topY.coerceIn(0.0, 1.0)
        val bottom = bounds.bottomY.coerceIn(top, 1.0)
        val minY = floor(top * n).toInt().coerceIn(0, n - 1)
        val maxY = floor((bottom * n - 1e-9).coerceAtLeast(top * n)).toInt().coerceIn(minY, n - 1)
        return minY..maxY
    }
}

/** Downloads planned tiles politely into [disk] with live progress, retry, and cancellation. */
class OfflineTileDownloader(
    private val disk: DiskTileCache,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val concurrency: Int = 4,
    private val fetch: suspend (TileKey) -> ByteArray = { key ->
        Http.getBlocking(key.source.url(key.z, key.x, key.y), timeoutMs = 12_000)
    },
    private val validate: (TileSource, ByteArray) -> Boolean = ::isValidTilePayload,
) {
    suspend fun download(
        plan: OfflineRegionPlan,
        regionName: String,
        onProgress: (OfflineDownloadProgress) -> Unit,
    ): OfflineDownloadProgress {
        val tiles = plan.tiles
        if (plan.exceedsLimit || tiles.isEmpty()) {
            return OfflineDownloadProgress(
                layer = plan.layer,
                detail = plan.detail,
                regionName = regionName,
                total = 0,
                completed = 0,
                downloaded = 0,
                skipped = 0,
                failed = 0,
                bytesDownloaded = 0L,
                active = false,
            ).also(onProgress)
        }

        val total = tiles.size
        val completed = AtomicInteger(0)
        val downloaded = AtomicInteger(0)
        val skipped = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val bytesDownloaded = AtomicLong(0L)
        val consecutiveNetFailures = AtomicInteger(0)
        val abortedOffline = AtomicBoolean(false)
        val lastEmitMs = AtomicLong(0L)

        fun snapshot(active: Boolean, cancelled: Boolean = false): OfflineDownloadProgress = OfflineDownloadProgress(
            layer = plan.layer,
            detail = plan.detail,
            regionName = regionName,
            total = total,
            completed = completed.get(),
            downloaded = downloaded.get(),
            skipped = skipped.get(),
            failed = failed.get(),
            bytesDownloaded = bytesDownloaded.get(),
            active = active,
            cancelled = cancelled,
            offlineAbort = abortedOffline.get(),
        )

        onProgress(snapshot(active = true))

        fun maybeEmit() {
            val now = System.currentTimeMillis()
            val prev = lastEmitMs.get()
            if (now - prev >= 80L && lastEmitMs.compareAndSet(prev, now)) {
                onProgress(snapshot(active = true))
            }
        }

        return try {
            withContext(dispatcher) {
                val permits = Semaphore(concurrency.coerceAtLeast(1))
                coroutineScope {
                    tiles.map { tile ->
                        async {
                            permits.withPermit {
                                coroutineContext.ensureActive()
                                if (abortedOffline.get()) return@withPermit
                                val age = disk.ageMs(tile.path)
                                if (age != null && age < OfflineMapCache.FRESH_MS) {
                                    skipped.incrementAndGet()
                                    completed.incrementAndGet()
                                    maybeEmit()
                                    return@withPermit
                                }
                                var stored = false
                                var notFound = false
                                var networkError = false
                                for (attempt in 0..1) {
                                    coroutineContext.ensureActive()
                                    if (abortedOffline.get()) return@withPermit
                                    try {
                                        val bytes = fetch(tile)
                                        if (validate(tile.source, bytes)) {
                                            disk.put(tile.path, bytes)
                                            bytesDownloaded.addAndGet(bytes.size.toLong())
                                            downloaded.incrementAndGet()
                                            consecutiveNetFailures.set(0)
                                            stored = true
                                        }
                                        break
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: HttpStatusException) {
                                        if (e.code == 404) {
                                            notFound = true
                                            consecutiveNetFailures.set(0)
                                            break
                                        }
                                        networkError = true
                                    } catch (_: IOException) {
                                        networkError = true
                                    }
                                    if (attempt == 0) delay(250L)
                                }
                                if (notFound) {
                                    skipped.incrementAndGet()
                                } else if (!stored) {
                                    failed.incrementAndGet()
                                    if (networkError && downloaded.get() == 0 && consecutiveNetFailures.incrementAndGet() >= 6) {
                                        abortedOffline.set(true)
                                    }
                                }
                                completed.incrementAndGet()
                                maybeEmit()
                            }
                        }
                    }.awaitAll()
                }
            }
            snapshot(active = false).also(onProgress)
        } catch (e: CancellationException) {
            snapshot(active = false, cancelled = true).also(onProgress)
            throw e
        }
    }

    companion object {
        internal fun isValidTilePayload(source: TileSource, bytes: ByteArray): Boolean {
            if (bytes.isEmpty()) return false
            if (source.palette != null) {
                return try {
                    VectorTile.decode(bytes, Locale.getDefault().language)
                    true
                } catch (_: IllegalArgumentException) {
                    false
                }
            }
            // Raster tile: PNG, JPEG, or WebP magic signature.
            return isRasterImage(bytes)
        }

        private fun isRasterImage(bytes: ByteArray): Boolean {
            if (bytes.size < 4) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val isPng = b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47
            val isJpeg = b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF
            val isWebp = bytes.size >= 12 &&
                b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                bytes[8].toInt() == 'W'.code && bytes[9].toInt() == 'E'.code &&
                bytes[10].toInt() == 'B'.code && bytes[11].toInt() == 'P'.code
            return isPng || isJpeg || isWebp
        }
    }
}

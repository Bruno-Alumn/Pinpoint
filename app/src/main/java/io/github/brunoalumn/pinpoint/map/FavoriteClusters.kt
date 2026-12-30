package io.github.brunoalumn.pinpoint.map

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.data.Place
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/** Pre-projected favorite place in Mercator unit-square coordinates so pan/zoom frames skip log/tan math. */
@Immutable
data class ProjectedFavorite(
    val place: Place,
    val mx: Double,
    val my: Double,
    val label: String,
)

/** One rendered favorite pin or proximity cluster on the map canvas. */
@Immutable
sealed interface FavoriteMapItem {
    val x: Float
    val y: Float

    @Immutable
    data class Single(
        val place: Place,
        val label: String,
        override val x: Float,
        override val y: Float,
        val showLabel: Boolean,
    ) : FavoriteMapItem

    @Immutable
    data class Cluster(
        val places: List<Place>,
        val center: LatLng,
        override val x: Float,
        override val y: Float,
    ) : FavoriteMapItem
}

/** Snapshot of camera geometry used for pure, testable favorite clustering and hit-testing. */
@Immutable
data class FavoriteViewport(
    val cx: Double,
    val cy: Double,
    val worldPx: Double,
    val anchorX: Float,
    val anchorY: Float,
    val width: Float,
    val height: Float,
    val zoom: Double,
    val density: Float,
) {
    fun screenX(mx: Double): Float = (MapState.wrap(mx - cx) * worldPx + anchorX).toFloat()
    fun screenY(my: Double): Float = ((my - cy) * worldPx + anchorY).toFloat()
}

/**
 * Pure spatial layout, proximity clustering, label collision avoidance, and hit-testing
 * for saved favorite places drawn on the map.
 */
object FavoriteClusters {
    /** Minimum zoom where individual favorite name pills appear (keeps continental views calm). */
    const val LABEL_MIN_ZOOM = 11.5

    /** Zoom above which only nearly-identical spots cluster together. */
    const val TIGHT_CLUSTER_ZOOM = 17.5

    /** Favorites closer than this distance to an active pin/stop/waypoint step aside to avoid overlap. */
    const val EXCLUDE_METERS = 5.0

    /** Maximum spread (in meters) below which tapping a cluster selects directly instead of zooming further. */
    const val INSEPARABLE_METERS = 15.0

    /** Zoom ceiling above which cluster expansion cannot separate remaining pins further. */
    const val MAX_EXPAND_ZOOM = 18.4

    private const val MAX_LABEL_CHARS = 18
    private const val EXCLUDE_LAT_DEG = 0.0001 // ~11.1 m (> EXCLUDE_METERS = 5 m)

    fun project(favorites: List<Place>): List<ProjectedFavorite> =
        favorites.mapNotNull { place ->
            if (!Geo.isValid(place.at.lat, place.at.lng)) return@mapNotNull null
            ProjectedFavorite(
                place = place,
                mx = Mercator.x(place.at.lng),
                my = Mercator.y(place.at.lat),
                label = formatLabel(place.name),
            )
        }

    fun formatLabel(name: String): String {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return "Saved place"
        return if (clean.length <= MAX_LABEL_CHARS) clean else clean.take(MAX_LABEL_CHARS - 1).trimEnd() + "…"
    }

    fun viewportOf(state: MapState, density: Float): FavoriteViewport? {
        if (state.size.width <= 0 || state.size.height <= 0) return null
        val world = state.worldPx
        if (!world.isFinite() || world <= 0.0) return null
        val safeDensity = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val anchor = state.anchor
        return FavoriteViewport(
            cx = state.cx,
            cy = state.cy,
            worldPx = world,
            anchorX = anchor.x,
            anchorY = anchor.y,
            width = state.size.width.toFloat(),
            height = state.size.height.toFloat(),
            zoom = state.zoom,
            density = safeDensity,
        )
    }

    /**
     * Lays out visible favorites into crisp single pins and proximity clusters.
     *
     * @param excluded coordinates already occupied by an active pin, route stop, or directions endpoint.
     * @param labelSuppressedAt optional coordinate (e.g., live mock dot) whose immediate vicinity hides name pills.
     */
    fun layout(
        projected: List<ProjectedFavorite>,
        viewport: FavoriteViewport,
        excluded: List<LatLng> = emptyList(),
        labelSuppressedAt: LatLng? = null,
    ): List<FavoriteMapItem> {
        if (projected.isEmpty() || viewport.width <= 0f || viewport.height <= 0f) return emptyList()
        val d = viewport.density
        val margin = 64f * d
        val clusterRadius = (if (viewport.zoom < TIGHT_CLUSTER_ZOOM) 34f else 14f) * d
        val clusterRadiusSq = clusterRadius * clusterRadius

        class Bucket(
            val items: MutableList<ProjectedFavorite>,
            var sumX: Double,
            var sumY: Double,
            val refMx: Double,
            var sumDmx: Double,
            var sumMy: Double,
        ) {
            val x: Float get() = (sumX / items.size).toFloat()
            val y: Float get() = (sumY / items.size).toFloat()
            fun add(pf: ProjectedFavorite, sx: Float, sy: Float) {
                items.add(pf)
                sumX += sx
                sumY += sy
                sumDmx += MapState.wrap(pf.mx - refMx)
                sumMy += pf.my
            }
            fun centerLatLng(): LatLng {
                val n = items.size
                val avgMx = refMx + sumDmx / n
                val avgMy = (sumMy / n).coerceIn(0.0, 1.0)
                return Mercator.toLatLng(avgMx, avgMy)
            }
        }

    val buckets = ArrayList<Bucket>()
        val bucketGrid = HashMap<Long, MutableList<Bucket>>()
        val invCluster = 1f / clusterRadius.coerceAtLeast(1f)
        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL)
        val bucketCellKeys = HashMap<Bucket, Long>()

        fun isExcluded(at: LatLng): Boolean = excluded.isNotEmpty() && excluded.any { ex ->
            abs(ex.lat - at.lat) <= EXCLUDE_LAT_DEG && Geo.distance(ex, at) <= EXCLUDE_METERS
        }

        for (pf in projected) {
            val sx = viewport.screenX(pf.mx)
            val sy = viewport.screenY(pf.my)
            if (sx < -margin || sy < -margin || sx > viewport.width + margin || sy > viewport.height + margin) continue

            val cx = floor(sx * invCluster).toInt()
            val cy = floor(sy * invCluster).toInt()
            var target: Bucket? = null
            var bestDistSq = clusterRadiusSq
            for (ny in (cy - 1)..(cy + 1)) {
                for (nx in (cx - 1)..(cx + 1)) {
                    val cell = bucketGrid[cellKey(nx, ny)] ?: continue
                    for (b in cell) {
                        val dx = sx - b.x
                        val dy = sy - b.y
                        val distSq = dx * dx + dy * dy
                        if (distSq <= bestDistSq) {
                            bestDistSq = distSq
                            target = b
                        }
                    }
                }
            }
            if (target != null) {
                target.add(pf, sx, sy)
                val newKey = cellKey(floor(target.x * invCluster).toInt(), floor(target.y * invCluster).toInt())
                val oldKey = bucketCellKeys[target]
                if (oldKey != newKey) {
                    if (oldKey != null) bucketGrid[oldKey]?.remove(target)
                    bucketGrid.getOrPut(newKey) { ArrayList(2) }.add(target)
                    bucketCellKeys[target] = newKey
                }
            } else {
                val created = Bucket(
                    items = mutableListOf(pf),
                    sumX = sx.toDouble(),
                    sumY = sy.toDouble(),
                    refMx = pf.mx,
                    sumDmx = 0.0,
                    sumMy = pf.my,
                )
                buckets.add(created)
                val key = cellKey(cx, cy)
                bucketGrid.getOrPut(key) { ArrayList(2) }.add(created)
                bucketCellKeys[created] = key
            }
        }

        // Suppress only single-pin buckets that sit under an active pin/stop/waypoint; keep multi-pin
        // clusters tappable so co-located favorites remain reachable and cycleable on repeated taps.
        val visibleBuckets = if (excluded.isEmpty()) {
            buckets
        } else {
            buckets.filter { b -> b.items.size > 1 || !isExcluded(b.items[0].place.at) }
        }
        if (visibleBuckets.isEmpty()) return emptyList()

        // Reserve icon boxes first in a spatial hash grid so name pills never paint over star badges.
        val showAnyLabels = viewport.zoom >= LABEL_MIN_ZOOM
        val boxCellSize = 48f * d
        val invBoxCell = 1f / boxCellSize.coerceAtLeast(1f)
        val iconBoxes = ArrayList<ScreenBox>(visibleBuckets.size)
        val iconGrid = HashMap<Long, MutableList<Int>>()
        val labelGrid = HashMap<Long, MutableList<ScreenBox>>()
        if (showAnyLabels) {
            for (i in visibleBuckets.indices) {
                val b = visibleBuckets[i]
                val halfW = (if (b.items.size > 1) 24f else 12f) * d
                val halfH = 12f * d
                val box = ScreenBox(b.x - halfW, b.y - halfH, b.x + halfW, b.y + halfH)
                iconBoxes.add(box)
                val minCx = floor(box.left * invBoxCell).toInt()
                val maxCx = floor(box.right * invBoxCell).toInt()
                val minCy = floor(box.top * invBoxCell).toInt()
                val maxCy = floor(box.bottom * invBoxCell).toInt()
                for (gy in minCy..maxCy) {
                    for (gx in minCx..maxCx) {
                        iconGrid.getOrPut(cellKey(gx, gy)) { ArrayList(2) }.add(i)
                    }
                }
            }
        }

        fun overlapsIcons(candidate: ScreenBox, skipIndex: Int): Boolean {
            val minCx = floor(candidate.left * invBoxCell).toInt()
            val maxCx = floor(candidate.right * invBoxCell).toInt()
            val minCy = floor(candidate.top * invBoxCell).toInt()
            val maxCy = floor(candidate.bottom * invBoxCell).toInt()
            for (gy in minCy..maxCy) {
                for (gx in minCx..maxCx) {
                    val indices = iconGrid[cellKey(gx, gy)] ?: continue
                    for (idx in indices) {
                        if (idx != skipIndex && candidate.overlaps(iconBoxes[idx])) return true
                    }
                }
            }
            return false
        }

        fun overlapsLabels(candidate: ScreenBox): Boolean {
            val minCx = floor(candidate.left * invBoxCell).toInt()
            val maxCx = floor(candidate.right * invBoxCell).toInt()
            val minCy = floor(candidate.top * invBoxCell).toInt()
            val maxCy = floor(candidate.bottom * invBoxCell).toInt()
            for (gy in minCy..maxCy) {
                for (gx in minCx..maxCx) {
                    val boxes = labelGrid[cellKey(gx, gy)] ?: continue
                    for (box in boxes) {
                        if (candidate.overlaps(box)) return true
                    }
                }
            }
            return false
        }

        val out = ArrayList<FavoriteMapItem>(visibleBuckets.size)
        for (i in visibleBuckets.indices) {
            val b = visibleBuckets[i]
            if (b.items.size == 1) {
                val pf = b.items[0]
                val bx = b.x
                val by = b.y
                var showLabel = false
                if (showAnyLabels && (labelSuppressedAt == null || Geo.distance(labelSuppressedAt, pf.place.at) > EXCLUDE_METERS)) {
                    val estHalfW = (pf.label.length * 3.4f + 10f).coerceIn(22f, 66f) * d
                    val top = by + 13f * d
                    val bottom = top + 19f * d
                    val candidate = ScreenBox(bx - estHalfW, top, bx + estHalfW, bottom)
                    val onScreen = candidate.left >= 4f * d && candidate.right <= viewport.width - 4f * d &&
                        candidate.bottom <= viewport.height - 4f * d
                    if (onScreen && !overlapsIcons(candidate, skipIndex = i) && !overlapsLabels(candidate)) {
                        showLabel = true
                        val minCx = floor(candidate.left * invBoxCell).toInt()
                        val maxCx = floor(candidate.right * invBoxCell).toInt()
                        val minCy = floor(candidate.top * invBoxCell).toInt()
                        val maxCy = floor(candidate.bottom * invBoxCell).toInt()
                        for (gy in minCy..maxCy) {
                            for (gx in minCx..maxCx) {
                                labelGrid.getOrPut(cellKey(gx, gy)) { ArrayList(2) }.add(candidate)
                            }
                        }
                    }
                }
                out.add(FavoriteMapItem.Single(pf.place, pf.label, bx, by, showLabel))
            } else {
                out.add(
                    FavoriteMapItem.Cluster(
                        places = b.items.map { it.place },
                        center = b.centerLatLng(),
                        x = b.x,
                        y = b.y,
                    ),
                )
            }
        }
        return out
    }

    /** Returns the closest favorite marker or cluster within [reachPx] of a screen tap, or null. */
    fun hitTest(items: List<FavoriteMapItem>, tapX: Float, tapY: Float, reachPx: Float): FavoriteMapItem? {
        if (items.isEmpty() || !tapX.isFinite() || !tapY.isFinite() || !reachPx.isFinite() || reachPx <= 0f) return null
        var best: FavoriteMapItem? = null
        var bestDist = reachPx
        for (item in items) {
            // Cluster capsules are slightly wider horizontally, so allow extra horizontal hit room.
            val dx = tapX - item.x
            val dy = tapY - item.y
            val effectiveDist = if (item is FavoriteMapItem.Cluster) {
                hypot((abs(dx) - reachPx * 0.35f).coerceAtLeast(0f), dy)
            } else {
                hypot(dx, dy)
            }
            if (effectiveDist < bestDist) {
                bestDist = effectiveDist
                best = item
            }
        }
        return best
    }

    /**
     * Returns true when every pair of places in [places] lies within [INSEPARABLE_METERS] of one
     * another so zooming in further cannot meaningfully separate them.
     */
    fun isInseparable(places: List<Place>): Boolean {
        if (places.size <= 1) return true
        val first = places[0].at
        var maxFromFirst = 0.0
        for (i in 1 until places.size) {
            val d = Geo.distance(first, places[i].at)
            if (d > INSEPARABLE_METERS) return false
            if (d > maxFromFirst) maxFromFirst = d
        }
        // By the triangle inequality, if every place is within R/2 of first, all pairs are within R.
        if (maxFromFirst <= INSEPARABLE_METERS / 2.0) return true
        for (i in 1 until places.size) {
            for (j in i + 1 until places.size) {
                if (Geo.distance(places[i].at, places[j].at) > INSEPARABLE_METERS) return false
            }
        }
        return true
    }

    /**
     * Returns true when tapping [places] should select a place directly rather than trying to zoom
     * deeper (either all pins are co-located, or the camera is already at [MAX_EXPAND_ZOOM]).
     */
    fun shouldSelectDirectly(places: List<Place>, currentZoom: Double): Boolean =
        isInseparable(places) || !currentZoom.isFinite() || currentZoom >= MAX_EXPAND_ZOOM

    /**
     * Resolves which favorite in [places] is currently selected, preferring an explicit [activeFavoriteId]
     * over coordinate/name matching so co-located favorites cycle deterministically.
     */
    fun resolveSelectedId(
        places: List<Place>,
        activeFavoriteId: String?,
        activePinAt: LatLng? = null,
        activePinName: String? = null,
    ): String? {
        if (places.isEmpty()) return null
        if (activeFavoriteId != null && places.any { it.id == activeFavoriteId }) return activeFavoriteId
        if (activePinAt != null) {
            if (!activePinName.isNullOrBlank()) {
                places.firstOrNull {
                    it.name == activePinName &&
                        abs(it.at.lat - activePinAt.lat) <= EXCLUDE_LAT_DEG &&
                        Geo.distance(it.at, activePinAt) <= EXCLUDE_METERS
                }?.let { return it.id }
            }
            places.firstOrNull {
                abs(it.at.lat - activePinAt.lat) <= EXCLUDE_LAT_DEG &&
                    Geo.distance(it.at, activePinAt) <= EXCLUDE_METERS
            }?.let { return it.id }
        }
        return null
    }

    /**
     * Picks the next place in an inseparable cluster, cycling past [currentSelectedId] when present
     * so co-located favorites remain reachable on repeated taps.
     */
    fun pickNext(places: List<Place>, currentSelectedId: String? = null): Place? {
        if (places.isEmpty()) return null
        if (currentSelectedId == null) return places.first()
        val idx = places.indexOfFirst { it.id == currentSelectedId }
        return if (idx in places.indices) places[(idx + 1) % places.size] else places.first()
    }

    private data class ScreenBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(other: ScreenBox): Boolean =
            left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }
}

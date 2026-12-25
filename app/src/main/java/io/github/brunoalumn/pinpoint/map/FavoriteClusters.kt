package io.github.brunoalumn.pinpoint.map

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.data.Place
import kotlin.math.abs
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

    /** Maximum spread (in meters) below which tapping a cluster selects its first place instead of zooming further. */
    const val INSEPARABLE_METERS = 15.0

    private const val MAX_LABEL_CHARS = 18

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
        for (pf in projected) {
            if (excluded.any { Geo.distance(it, pf.place.at) <= EXCLUDE_METERS }) continue
            val sx = viewport.screenX(pf.mx)
            val sy = viewport.screenY(pf.my)
            if (sx < -margin || sy < -margin || sx > viewport.width + margin || sy > viewport.height + margin) continue

            var target: Bucket? = null
            var bestDistSq = clusterRadiusSq
            for (b in buckets) {
                val dx = sx - b.x
                val dy = sy - b.y
                val distSq = dx * dx + dy * dy
                if (distSq <= bestDistSq) {
                    bestDistSq = distSq
                    target = b
                }
            }
            if (target != null) {
                target.add(pf, sx, sy)
            } else {
                buckets.add(
                    Bucket(
                        items = mutableListOf(pf),
                        sumX = sx.toDouble(),
                        sumY = sy.toDouble(),
                        refMx = pf.mx,
                        sumDmx = 0.0,
                        sumMy = pf.my,
                    ),
                )
            }
        }

        if (buckets.isEmpty()) return emptyList()

        // Reserve icon boxes first so name pills never paint over another favorite's star badge.
        val showAnyLabels = viewport.zoom >= LABEL_MIN_ZOOM
        val iconBoxes = ArrayList<ScreenBox>(buckets.size)
        val labelBoxes = ArrayList<ScreenBox>()
        if (showAnyLabels) {
            for (b in buckets) {
                val halfW = (if (b.items.size > 1) 24f else 12f) * d
                val halfH = 12f * d
                iconBoxes.add(ScreenBox(b.x - halfW, b.y - halfH, b.x + halfW, b.y + halfH))
            }
        }

        val out = ArrayList<FavoriteMapItem>(buckets.size)
        for (i in buckets.indices) {
            val b = buckets[i]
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
                    if (onScreen && !overlapsAny(candidate, iconBoxes, skipIndex = i) && !overlapsAny(candidate, labelBoxes)) {
                        showLabel = true
                        labelBoxes.add(candidate)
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
     * Returns true when all places in a cluster are physically within [INSEPARABLE_METERS] of one
     * another so zooming in further cannot separate them.
     */
    fun isInseparable(places: List<Place>): Boolean {
        if (places.size <= 1) return true
        val first = places[0].at
        return places.all { Geo.distance(first, it.at) <= INSEPARABLE_METERS }
    }

    private data class ScreenBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(other: ScreenBox): Boolean =
            left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }

    private fun overlapsAny(box: ScreenBox, others: List<ScreenBox>, skipIndex: Int = -1): Boolean {
        for (i in others.indices) {
            if (i == skipIndex) continue
            if (box.overlaps(others[i])) return true
        }
        return false
    }
}

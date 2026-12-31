package io.github.brunoalumn.pinpoint.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.data.CameraPosition
import io.github.brunoalumn.pinpoint.data.OfflineBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** The camera. [center] sits at [anchor], the middle of the part of the map no panel covers. */
@Stable
class MapState(initial: CameraPosition) {
    /** World coordinates on the unit square. */
    var cx by mutableDoubleStateOf(Mercator.x(initial.center.lng))
        private set
    var cy by mutableDoubleStateOf(Mercator.y(initial.center.lat))
        private set
    var zoom by mutableDoubleStateOf(initial.zoom.takeIf { it.isFinite() }?.coerceIn(1.0, MAX_ZOOM) ?: 6.0)
        private set

    var size by mutableStateOf(IntSize.Zero)
        private set
    private var density by mutableFloatStateOf(1f)
    private var insetTop by mutableFloatStateOf(0f)
    private var insetBottom by mutableFloatStateOf(0f)
    private var insetLeft by mutableFloatStateOf(0f)
    private var insetRight by mutableFloatStateOf(0f)

    private var scope: CoroutineScope? = null
    private var animation: Job? = null

    val animating: Boolean get() = animation?.isActive == true
    var gesturing by mutableStateOf(false)
        private set

    internal fun setGesturing(active: Boolean) {
        gesturing = active
    }

    val topInsetPx: Float get() = insetTop
    val bottomInsetPx: Float get() = insetBottom

    val center: LatLng get() = Mercator.toLatLng(cx, cy)
    val camera: CameraPosition get() = CameraPosition(center, zoom)
    val worldPx: Double get() = worldPx(zoom)
    val anchor: Offset
        get() = Offset(
            ((insetLeft + size.width - insetRight) / 2f).coerceIn(0f, size.width.toFloat()),
            ((insetTop + size.height - insetBottom) / 2f).coerceIn(0f, size.height.toFloat()),
        )

    private fun worldPx(z: Double) = 256.0 * density * 2.0.pow(z)

    private val minZoom: Double
        get() = if (size.width <= 0 || size.height <= 0) 1.0 else max(1.0, log2(max(size.width, size.height) / (256.0 * density)))

    fun attach(scope: CoroutineScope) {
        this.scope = scope
    }

    fun layout(size: IntSize, density: Float) {
        this.size = size
        this.density = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        settle()
    }

    fun insets(top: Float, bottom: Float, left: Float, right: Float = 0f) {
        insetTop = top.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        insetBottom = bottom.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        insetLeft = left.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        insetRight = right.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    }

    fun toScreen(p: LatLng): Offset = toScreen(Mercator.x(p.lng), Mercator.y(p.lat))

    fun toScreen(x: Double, y: Double): Offset {
        val w = worldPx
        return Offset((wrap(x - cx) * w).toFloat() + anchor.x, ((y - cy) * w).toFloat() + anchor.y)
    }

    fun toLatLng(o: Offset): LatLng {
        val w = worldPx.coerceAtLeast(1.0)
        return Mercator.toLatLng(cx + (o.x - anchor.x) / w, (cy + (o.y - anchor.y) / w).coerceIn(0.0, 1.0))
    }

    fun metersPerPixel(): Double = Mercator.metersPerPixel(center.lat, worldPx)

    /**
     * Bounds of the visible unoccluded map viewport in Mercator unit-square coordinates,
     * or null when the map has not been laid out yet.
     */
    fun visibleBounds(): OfflineBounds? {
        if (size.width <= 0 || size.height <= 0) return null
        val w = worldPx
        if (!w.isFinite() || w <= 0.0) return null
        val visibleWidth = max(size.width - insetLeft - insetRight, size.width * 0.25f).coerceAtLeast(1f)
        val visibleHeight = max(size.height - insetTop - insetBottom, size.height * 0.25f).coerceAtLeast(1f)
        val halfW = (visibleWidth / 2.0) / w
        val halfH = (visibleHeight / 2.0) / w
        val leftX = cx - halfW
        val rightX = cx + halfW
        val topY = (cy - halfH).coerceIn(0.0, 1.0)
        val bottomY = (cy + halfH).coerceIn(topY, 1.0)
        return OfflineBounds(
            leftX = leftX,
            topY = topY,
            rightX = rightX,
            bottomY = bottomY,
            center = center,
            zoom = zoom,
        )
    }

    fun panBy(delta: Offset) {
        if (!delta.x.isFinite() || !delta.y.isFinite()) return
        val w = worldPx.coerceAtLeast(1.0)
        cx -= delta.x / w
        cy -= delta.y / w
        settle()
    }

    /** Zooms while keeping whatever is under [focus] where it is. */
    fun zoomBy(levels: Double, focus: Offset = anchor) {
        if (!levels.isFinite() || !focus.x.isFinite() || !focus.y.isFinite()) return
        val before = worldPx
        zoom = (zoom + levels).coerceIn(minZoom, MAX_ZOOM)
        val after = worldPx
        cx += (focus.x - anchor.x) * (1 / before - 1 / after)
        cy += (focus.y - anchor.y) * (1 / before - 1 / after)
        settle()
    }

    fun jumpTo(p: LatLng, zoom: Double = this.zoom) {
        if (!p.lat.isFinite() || !p.lng.isFinite() || !zoom.isFinite()) return
        stopAnimation()
        cx = Mercator.x(p.lng)
        cy = Mercator.y(p.lat)
        this.zoom = zoom
        settle()
    }

    fun stopAnimation() {
        animation?.cancel()
        animation = null
    }

    /** Goes up whenever the map is sent or dragged somewhere, so whoever has to wait can tell if it is still wanted. */
    var trips = 0
        private set

    /** A finger has begun to move the map. It wins over a flight that set off after it came down. */
    fun dragged() {
        trips++
        stopAnimation()
    }

    fun flyTo(p: LatLng, targetZoom: Double = zoom) {
        if (!p.lat.isFinite() || !p.lng.isFinite() || !targetZoom.isFinite()) return
        trips++
        val scope = scope ?: return jumpTo(p, targetZoom)
        if (size.width <= 0 || size.height <= 0) return jumpTo(p, targetZoom)
        stopAnimation()
        val x0 = cx
        val y0 = cy
        val z0 = zoom
        val dx = wrap(Mercator.x(p.lng) - x0)
        val dy = Mercator.y(p.lat) - y0
        val z1 = targetZoom.coerceIn(minZoom, MAX_ZOOM)
        // Far targets pull the camera back mid-flight, so there is something to see on the way.
        val screens = hypot(dx, dy) * worldPx(min(z0, z1)) / size.width
        val lift = if (screens > 1.5) log2(screens / 1.5).coerceAtMost(min(z0, z1) - minZoom).coerceAtLeast(0.0) else 0.0
        animation = scope.launch {
            Animatable(0f).animateTo(1f, tween((380 + lift * 70).toInt().coerceAtMost(1100), easing = FastOutSlowInEasing)) {
                val t = value.toDouble()
                cx = x0 + dx * t
                cy = y0 + dy * t
                zoom = z0 + (z1 - z0) * t - lift * sin(PI * t)
                settle()
            }
        }
    }

    fun animateZoom(levels: Double, focus: Offset) {
        if (!levels.isFinite()) return
        val scope = scope ?: return zoomBy(levels, focus)
        stopAnimation()
        animation = scope.launch {
            var done = 0.0
            Animatable(0f).animateTo(1f, tween(240, easing = FastOutSlowInEasing)) {
                val step = levels * value - done
                done += step
                zoomBy(step, focus)
            }
        }
    }

    fun fling(velocity: Offset) {
        val clamped = clampFlingVelocity(velocity, density) ?: return
        val scope = scope ?: return
        stopAnimation()
        animation = scope.launch {
            var last = Offset.Zero
            AnimationState(Offset.VectorConverter, Offset.Zero, clamped)
                .animateDecay(exponentialDecay(frictionMultiplier = 1.1f, absVelocityThreshold = 12f)) {
                    panBy(value - last)
                    last = value
                }
        }
    }

    /** Frames every point, never closer than street level. */
    fun fit(points: List<LatLng>) {
        if (points.isEmpty() || size.width <= 0 || size.height <= 0) return
        val valid = points.filter { Geo.isValid(it.lat, it.lng) }
        if (valid.isEmpty()) return
        val xs = DoubleArray(valid.size) { Mercator.x(valid[it].lng) }
        val (centerX, spanX) = minimalCircularSpan(xs)
        var minY = 1.0
        var maxY = 0.0
        for (p in valid) {
            val y = Mercator.y(p.lat)
            minY = min(minY, y)
            maxY = max(maxY, y)
        }
        val room = 0.78
        // Guard tight/landscape viewports where panel insets approach or exceed total size.
        val w = max(size.width - insetLeft - insetRight, size.width * 0.2f).coerceAtLeast(1f).let {
            // The ends of a route must not lie under the map's buttons.
            min(it * room, max(it - 2 * CONTROLS_DP * density, it * 0.5f).toDouble())
        }
        val h = max(size.height - insetTop - insetBottom, size.height * 0.2f).coerceAtLeast(1f) * room
        val z = min(
            log2(w / (256.0 * density * max(spanX, 1e-9))),
            log2(h / (256.0 * density * max(maxY - minY, 1e-9))),
        ).coerceIn(minZoom, 17.0)
        if (!z.isFinite()) return
        flyTo(Mercator.toLatLng(centerX, (minY + maxY) / 2), z)
    }

    /** Keeps the view inside the world vertically and wraps it horizontally. */
    private fun settle() {
        if (!cx.isFinite()) cx = 0.5
        if (!cy.isFinite()) cy = 0.5
        cx -= floor(cx)
        if (size.width <= 0 || size.height <= 0) return
        zoom = if (zoom.isFinite()) zoom.coerceIn(minZoom, MAX_ZOOM) else minZoom
        val w = worldPx
        val top = anchor.y / w
        val bottom = (size.height - anchor.y) / w
        cy = if (top + bottom >= 1) 0.5 else cy.coerceIn(top, 1 - bottom)
    }

    companion object {
        const val MAX_ZOOM = 20.5
        /** The width the buttons over the map take up at its edge. */
        internal const val CONTROLS_DP = 76
        internal const val MIN_FLING_DP_PER_SEC = 120f
        internal const val MAX_FLING_DP_PER_SEC = 8_000f

        /** Shortest signed way round the world. */
        fun wrap(dx: Double): Double = dx - floor(dx + 0.5)

        /**
         * Computes the shortest bounding arc containing all normalized longitudes in [xs] (mod 1.0),
         * returning `(centerX in [0, 1), spanWidth in [0, 1])` independent of point order.
         */
        internal fun minimalCircularSpan(xs: DoubleArray): Pair<Double, Double> {
            if (xs.isEmpty()) return 0.5 to 0.0
            val sorted = DoubleArray(xs.size) { i ->
                val v = xs[i]
                if (v.isFinite()) v - floor(v) else 0.0
            }
            sorted.sort()
            if (sorted.size == 1) return sorted[0] to 0.0
            var maxGap = (sorted[0] + 1.0) - sorted[sorted.lastIndex]
            var startAfterGap = sorted[0]
            for (i in 0 until sorted.lastIndex) {
                val gap = sorted[i + 1] - sorted[i]
                if (gap > maxGap) {
                    maxGap = gap
                    startAfterGap = sorted[i + 1]
                }
            }
            val span = (1.0 - maxGap).coerceIn(0.0, 1.0)
            val rawCenter = startAfterGap + span / 2.0
            val center = rawCenter - floor(rawCenter)
            return center to span
        }

        /** Rejects non-finite or sub-threshold fling velocities and clamps extreme spikes while preserving direction. */
        internal fun clampFlingVelocity(velocity: Offset, density: Float): Offset? {
            if (!velocity.x.isFinite() || !velocity.y.isFinite()) return null
            val safeDensity = if (density.isFinite() && density > 0f) density else 1f
            val mag = hypot(velocity.x.toDouble(), velocity.y.toDouble())
            if (!mag.isFinite() || mag < MIN_FLING_DP_PER_SEC * safeDensity) return null
            val cap = MAX_FLING_DP_PER_SEC * safeDensity
            if (mag <= cap) return velocity
            val scale = (cap / mag).toFloat()
            return Offset(velocity.x * scale, velocity.y * scale)
        }
    }
}

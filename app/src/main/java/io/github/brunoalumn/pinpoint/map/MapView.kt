package io.github.brunoalumn.pinpoint.map

import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.ui.theme.pinpointColorScheme
import io.github.brunoalumn.pinpoint.ui.theme.pinpointExtraColors
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Immutable
data class LiveMarker(val at: LatLng, val bearing: Double, val moving: Boolean, val paused: Boolean)

@Immutable
enum class DirectionMarkerKind { ORIGIN, STOP, DESTINATION }

/** A directions endpoint or numbered intermediate stop on the map. */
@Immutable
data class DirectionMarker(val at: LatLng, val kind: DirectionMarkerKind, val stopNumber: Int = 0)

/** Circular wander area rendered around the linger anchor on the map. */
@Immutable
data class WanderZone(
    val center: LatLng,
    val radiusM: Double,
    val label: String? = null,
    val preview: Boolean = false,
    /** Dashed target radius shown live while dragging the wander-radius slider. */
    val previewRadiusM: Double? = null,
    /** Label displayed on the preview ring while dragging (defaults to [label] otherwise). */
    val previewLabel: String? = null,
    /** True while the simulated walker is returning inside a shrunk wander zone. */
    val returning: Boolean = false,
)

/** What to draw on top of the tiles. */
@Immutable
data class MapMarkers(
    val path: List<RoutePoint> = emptyList(),
    val stops: List<RoutePoint> = emptyList(),
    val selectedStop: Int? = null,
    val pin: LatLng? = null,
    val crosshair: Boolean = false,
    /** How [path] is travelled, to tell its legs apart. */
    val trip: Trip? = null,
    /** Other ways to go, drawn faintly underneath. */
    val alternatives: List<List<RoutePoint>> = emptyList(),
    /** Origin, numbered intermediate stops, and destination of a suggested route. */
    val ends: List<DirectionMarker> = emptyList(),
    /** The outline of a building to highlight. */
    val building: List<LatLng> = emptyList(),
    /** Circular custom wander zone for outdoor Linger. */
    val wanderZone: WanderZone? = null,
    /** Where the phone really is. */
    val you: RealMarker? = null,
    /** Saved favorite places rendered as tappable star markers on the map. */
    val favorites: List<Place> = emptyList(),
)

/** The real position. It is not [live] while a mock position hides it, and then shows the last one known. */
@Immutable
data class RealMarker(val at: LatLng, val accuracyM: Double, val live: Boolean)

/** Map overlay colors derived strictly from Pinpoint's design tokens for the active map layer. */
private class MapStyle(layer: MapLayer) {
    val onDark: Boolean = layer.isDark
    val satellite: Boolean = layer == MapLayer.SATELLITE
    private val scheme = pinpointColorScheme(onDark)
    private val extra = pinpointExtraColors(onDark)

    val route: Color = scheme.primary
    val routeAlternative: Color = if (satellite) {
        Color(0xFFD5DAE3).copy(alpha = 0.68f)
    } else {
        scheme.onSurfaceVariant.copy(alpha = if (onDark) 0.56f else 0.52f)
    }
    val routeCasing: Color = when {
        satellite -> Color(0xFF0A0D10).copy(alpha = 0.90f)
        onDark -> scheme.surfaceContainerLowest.copy(alpha = 0.86f)
        else -> Color.White
    }
    val pin: Color = scheme.primary
    val stopFill: Color = scheme.primary
    val stopInk: Color = scheme.onPrimary
    val selectedStopFill: Color = extra.simulated
    val selectedStopInk: Color = Color.White
    val simulated: Color = extra.simulated
    val paused: Color = extra.paused
    val real: Color = extra.real
    val favoriteFill: Color = if (onDark) Color(0xFFD69116) else Color(0xFFC27B00)
    val pillFill: Color = scheme.surfaceContainer.copy(alpha = if (satellite) 0.96f else 0.94f)
    val pillBorder: Color = scheme.outlineVariant
    val pillInk: Color = scheme.onSurface
    val crosshairInk: Color = if (satellite) Color.White else scheme.onSurface
    val crosshairHalo: Color = when {
        satellite -> Color(0xFF0A0D10).copy(alpha = 0.88f)
        onDark -> scheme.surfaceContainerLowest.copy(alpha = 0.78f)
        else -> Color.White.copy(alpha = 0.92f)
    }
}

private val PinTickDirections = arrayOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, -1f))
private val CrosshairDirections = arrayOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))
private val PinOutlineStroke = Stroke(4.2f, join = StrokeJoin.Round)
private val PinHeadCenter = Offset(36f, 32f)
private val PinScalePivot = Offset(36f, 56f)

/** Pre-allocated drawing scratchpad so 60–120 Hz marker frames avoid per-frame Path/Stroke/Brush allocations. */
private class MarkerScratch(density: Float, style: MapStyle) {
    val linePath = Path()
    val buildingPath = Path()
    val clippedSegment = FloatArray(4)
    val wrappedSegmentX = DoubleArray(2)
    val liveConeReach = 50f * density
    val liveConePath = Path().apply {
        moveTo(0f, 0f)
        arcTo(ComposeRect(Offset.Zero, liveConeReach), -90f - 32f, 64f, false)
        close()
    }
    val liveConeSimulatedBrush = Brush.radialGradient(
        listOf(style.simulated.copy(alpha = if (style.onDark) 0.78f else 0.72f), style.simulated.copy(alpha = 0f)),
        Offset.Zero,
        liveConeReach,
    )
    val liveConePausedBrush = Brush.radialGradient(
        listOf(style.paused.copy(alpha = if (style.onDark) 0.78f else 0.72f), style.paused.copy(alpha = 0f)),
        Offset.Zero,
        liveConeReach,
    )
    val dotEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 9f * density))
    val solidCasing = Stroke(8.5f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val dottedCasing = Stroke(8.5f * density, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dotEffect)
    val solidLine = Stroke(5f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val dottedLine = Stroke(6f * density, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dotEffect)
    val buildingStroke = Stroke(2f * density, join = StrokeJoin.Round)
    val wanderStroke = Stroke(2.25f * density)
    val wanderPreviewStroke = Stroke(
        2.25f * density,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f * density, 6f * density)),
    )
    val returnVectorStroke = Stroke(
        2f * density,
        cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * density, 5f * density)),
    )
    val wanderCasing = Stroke(4.5f * density)
    val wanderLabelStyle = TextStyle(color = style.pillInk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold).tabular
    val intermediateStopStyle = TextStyle(color = style.stopInk, fontSize = 11.sp, fontWeight = FontWeight.Bold).tabular
    val stopStyle = TextStyle(color = style.stopInk, fontSize = 12.sp, fontWeight = FontWeight.Bold).tabular
    val stopCompactStyle = TextStyle(color = style.stopInk, fontSize = 9.sp, fontWeight = FontWeight.Bold).tabular
    val selectedStopStyle = TextStyle(color = style.selectedStopInk, fontSize = 12.sp, fontWeight = FontWeight.Bold).tabular
    val selectedStopCompactStyle = TextStyle(color = style.selectedStopInk, fontSize = 9.sp, fontWeight = FontWeight.Bold).tabular
    val realLocationStyle = TextStyle(style.pillInk, 11.5.sp, FontWeight.Medium)
    val favoriteLabelStyle = TextStyle(style.pillInk, 11.sp, FontWeight.Medium)
    val favoriteClusterStyle = TextStyle(color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold).tabular
    val thinStroke = Stroke(1f * density)
    val crosshairHaloRing = Stroke(3.2f * density)
    val crosshairInkRing = Stroke(1.2f * density)
    val scrubRing = Stroke(2.5f * density)
}

@Composable
fun MapView(
    state: MapState,
    layer: MapLayer,
    loader: TileLoader,
    markers: MapMarkers,
    live: () -> LiveMarker?,
    listener: MapGestureListener,
    modifier: Modifier = Modifier,
    scrubPreview: () -> LatLng? = { null },
    scrubPlanning: () -> Boolean = { false },
) {
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    LaunchedEffect(state, scope) { state.attach(scope) }

    LaunchedEffect(state, layer) {
        snapshotFlow { layer.sources.asReversed().flatMap { overview(visibleTiles(state, it)) } }
            .distinctUntilChanged()
            .collect(loader::want)
    }

    // Separate tile and label fade ticks so fading tiles never force 120 Hz label redraws and vice versa.
    var tileFrame by remember { mutableLongStateOf(0L) }
    var labelFrame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(loader) {
        snapshotFlow { loader.arrivals }.collectLatest {
            framesFor(FADE_NS + 32_000_000) { tileFrame = it }
        }
    }

    val style = remember(layer) { MapStyle(layer) }
    val scratch = remember(density, style) { MarkerScratch(density, style) }
    val lines = remember(markers.path, markers.trip, markers.alternatives, style) { strokes(markers, style) }
    val projectedFavorites = remember(markers.favorites) { FavoriteClusters.project(markers.favorites) }
    val excludedFavoriteCoords = remember(markers.pin, markers.ends, markers.stops) {
        buildList(markers.ends.size + markers.stops.size + 1) {
            markers.pin?.let(::add)
            for (end in markers.ends) add(end.at)
            for (stop in markers.stops) add(stop.latLng)
        }
    }
    val favoriteLayoutCache = remember { FavoriteLayoutCache() }
    val animatedWanderRadius = markers.wanderZone?.let { zone ->
        animateFloatAsState(
            targetValue = zone.radiusM.toFloat(),
            animationSpec = tween(durationMillis = 220),
            label = "wanderRadius",
        )
    }
    val text = rememberTextMeasurer(cacheSize = 64)
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val srcRect = remember { Rect() }
    val dstRect = remember { Rect() }

    val palette = layer.sources.first().palette
    val fontScale = LocalDensity.current.fontScale.coerceAtMost(1.4f)
    val pens = remember(density, fontScale) { LabelPens(density, fontScale) }
    var labels by remember { mutableStateOf(emptyList<MapLabel>()) }
    LaunchedEffect(state, layer, density, fontScale) {
        if (palette == null) {
            labels = emptyList()
            return@LaunchedEffect
        }
        val layout = LabelLayout(density, fontScale, nameLanguage(Locale.getDefault().language))
        snapshotFlow {
            loader.arrivals
            // Laid out for the widest view of each half step, so nothing collides within it.
            val view = visibleTiles(state, layer.sources.first())
            val tiles = view.mapNotNull { loader.shapesNear(it) }.distinctBy { it.first.path }
            Triple(tiles, view, floor(state.zoom * 2) / 2)
        }.distinctUntilChanged().collectLatest { (tiles, view, zoom) ->
            if (tiles.isEmpty()) return@collectLatest
            // During fast flings/zoom animations or active finger drags, briefly wait so intermediate frames skip label layout.
            if (state.animating || state.gesturing) delay(50)
            val fresh = withContext(Dispatchers.Default) { layout.place(tiles, view, zoom) }
            val known = labels.associateBy { it.id }
            val now = System.nanoTime()
            var needsFade = false
            fresh.forEach { l ->
                val prev = known[l.id]
                if (prev != null && prev.shownAt > 0L) {
                    l.shownAt = prev.shownAt
                    if (now - prev.shownAt < 260_000_000L) needsFade = true
                } else {
                    needsFade = true
                }
            }
            labels = fresh
            if (needsFade) {
                framesFor(260_000_000) { labelFrame = it }
            }
        }
    }

    Box(
        modifier
            .background(layer.background)
            .onSizeChanged { state.layout(it, density) }
            .pointerInput(state, listener) { mapGestures(state, listener) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            tileFrame
            loader.arrivals
            for (source in layer.sources) drawTiles(state, source, loader, paint, srcRect, dstRect)
        }
        if (palette != null) Canvas(Modifier.fillMaxSize()) {
            labelFrame
            drawLabels(state, labels, pens, palette, System.nanoTime())
        }
        Canvas(Modifier.fillMaxSize()) {
            val currentLive = live()
            drawBuilding(state, markers.building, style, paused = currentLive?.paused == true, scratch = scratch)
            markers.wanderZone?.let {
                drawWanderZone(
                    state = state,
                    zone = it,
                    displayRadiusM = animatedWanderRadius?.value?.toDouble()?.takeIf { r -> r > 0.0 } ?: it.radiusM,
                    live = currentLive,
                    style = style,
                    paused = currentLive?.paused == true,
                    text = text,
                    scratch = scratch,
                )
            }
            for (line in lines) drawLine(state, line, style, scratch)
            if (projectedFavorites.isNotEmpty()) {
                val vp = FavoriteClusters.viewportOf(state, density)
                if (vp != null) {
                    val items = favoriteLayoutCache.getOrCompute(
                        projected = projectedFavorites,
                        viewport = vp,
                        excluded = excludedFavoriteCoords,
                        labelSuppressedAt = currentLive?.at,
                    )
                    drawFavorites(items, style, text, scratch)
                }
            }
            markers.you?.let { drawYou(state, it, style, text, scratch) }
            drawEnds(state, markers.ends, style, text, scratch)
            drawStops(state, markers, style, text, scratch)
            currentLive?.let { drawLive(state, it, style, scratch) }
            scrubPreview()?.let {
                drawScrubPreview(
                    state.toScreen(it),
                    style,
                    paused = currentLive?.paused == true,
                    planning = scrubPlanning(),
                    scratch = scratch,
                )
            }
            markers.pin?.let { drawPin(state.toScreen(it), style) }
            if (markers.crosshair) drawCrosshair(state.anchor, style, scratch)
        }
    }
}

private const val FADE_NS = 160_000_000L

/**
 * Calls [onFrame] on each frame for [durationNs], and always on one that begins after that. A slow frame can take up all
 * the time that was left, and without another one a fade would stop halfway for good.
 */
internal suspend fun framesFor(durationNs: Long, clock: () -> Long = System::nanoTime, onFrame: (Long) -> Unit) {
    val until = clock() + durationNs
    do {
        val over = clock() >= until
        withFrameNanos(onFrame)
    } while (!over)
}

internal val MapLayer.background: Color
    get() = when (this) {
        MapLayer.STANDARD -> Color(Palette.LIGHT.ground)
        MapLayer.DARK -> Color(Palette.DARK.ground)
        MapLayer.TERRAIN -> Color(0xFFE4E7DE)
        MapLayer.SATELLITE -> pinpointColorScheme(dark = true).surfaceContainerLowest
    }

private class Grid(state: MapState, source: TileSource) {
    val z = source.level(state.zoom)
    val n = 1 shl z
    val tilePx = state.worldPx / n
    val left = state.cx * n - state.anchor.x / tilePx
    val top = state.cy * n - state.anchor.y / tilePx
    val xs = floor(left).toInt()..floor(left + state.size.width / tilePx).toInt()
    val ys = max(0, floor(top).toInt())..min(n - 1, floor(top + state.size.height / tilePx).toInt())
}

/** On-screen tiles, nearest the center first. */
private fun visibleTiles(state: MapState, source: TileSource): List<TileKey> {
    if (state.size.width <= 0 || state.size.height <= 0) return emptyList()
    val g = Grid(state, source)
    if (!g.tilePx.isFinite() || g.tilePx <= 0.0) return emptyList()
    val mx = state.cx * g.n - 0.5
    val my = state.cy * g.n - 0.5
    return g.ys.flatMap { y -> g.xs.map { x -> x to y } }
        .sortedBy { (x, y) -> max(abs(x - mx), abs(y - my)) }
        .map { (x, y) -> TileKey(source, g.z, x.mod(g.n), y) }
        .distinct()
}

/** Puts the few wide tiles that cover the view first, so there is a rough map to look at while the rest comes in. */
private fun overview(tiles: List<TileKey>): List<TileKey> {
    val wide = tiles.filter { it.source.palette != null && it.z >= 6 }
        .mapTo(LinkedHashSet()) { TileKey(it.source, it.z - 3, it.x shr 3, it.y shr 3) }
    return wide.toList() + tiles
}

private fun DrawScope.drawTiles(
    state: MapState,
    source: TileSource,
    loader: TileLoader,
    paint: Paint,
    src: Rect,
    dst: Rect,
) {
    if (state.size.width <= 0 || state.size.height <= 0) return
    val g = Grid(state, source)
    if (!g.tilePx.isFinite() || g.tilePx <= 0.0) return
    val now = System.nanoTime()
    drawIntoCanvas { canvas ->
        val c = canvas.nativeCanvas
        for (y in g.ys) for (x in g.xs) {
            val x0 = ((x - g.left) * g.tilePx).roundToInt()
            val x1 = ((x + 1 - g.left) * g.tilePx).roundToInt()
            val y0 = ((y - g.top) * g.tilePx).roundToInt()
            val y1 = ((y + 1 - g.top) * g.tilePx).roundToInt()
            val wx = x.mod(g.n)
            val tile = loader.peek(TileKey(source, g.z, wx, y))
            val alpha = if (tile == null) 0f else ((now - tile.arrivedAt).toFloat() / FADE_NS).coerceIn(0f, 1f)

            if (alpha < 1f) {
                // Until the exact tile is in, stand in a blurrier parent or the sharper children.
                paint.alpha = 255
                var up = 1
                var covered = false
                while (up <= TileLoader.STAND_IN_LEVELS && g.z - up >= 0 && !covered) {
                    val parent = loader.peek(TileKey(source, g.z - up, wx shr up, y shr up))
                    if (parent != null) {
                        val parts = 1 shl up
                        val w = parent.bitmap.width.toDouble() / parts
                        val px = wx and (parts - 1)
                        val py = y and (parts - 1)
                        src.set((px * w).toInt(), (py * w).toInt(), ((px + 1) * w).roundToInt().coerceAtLeast((px * w).toInt() + 1), ((py + 1) * w).roundToInt().coerceAtLeast((py * w).toInt() + 1))
                        dst.set(x0, y0, x1, y1)
                        c.drawBitmap(parent.bitmap, src, dst, paint)
                        covered = true
                    }
                    up++
                }
                if (!covered) for (cy in 0..1) for (cx in 0..1) {
                    val child = loader.peek(TileKey(source, g.z + 1, wx * 2 + cx, y * 2 + cy)) ?: continue
                    val mx = (x0 + x1) / 2
                    val my = (y0 + y1) / 2
                    dst.set(if (cx == 0) x0 else mx, if (cy == 0) y0 else my, if (cx == 0) mx else x1, if (cy == 0) my else y1)
                    c.drawBitmap(child.bitmap, null, dst, paint)
                }
            }
            if (tile != null) {
                paint.alpha = (alpha * 255).roundToInt()
                dst.set(x0, y0, x1, y1)
                c.drawBitmap(tile.bitmap, null, dst, paint)
            }
        }
    }
}

/** A path in world coordinates, projected once so that panning only has to scale and shift. */
private class WorldLine(points: List<RoutePoint>, val color: Color, val dotted: Boolean = false) {
    val xs = DoubleArray(points.size) { Mercator.x(points[it].lng) }
    val ys = DoubleArray(points.size) { Mercator.y(points[it].lat) }
    val minY: Double
    val maxY: Double

    init {
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (y in ys) {
            if (y < lo) lo = y
            if (y > hi) hi = y
        }
        minY = lo
        maxY = hi
    }
}

/**
 * Shifts horizontal segment endpoints `(x0, x1)` by an integer multiple of [worldPx] so the
 * segment midpoint sits within half a world of [anchorX]. Keeps long (> 180°) and trans-Pacific
 * routes visible in whichever world copy the camera pans to without tearing across ±180°.
 */
internal fun wrapSegmentNearAnchor(
    x0: Double,
    x1: Double,
    anchorX: Double,
    worldPx: Double,
    outX: DoubleArray,
) {
    if (worldPx.isFinite() && worldPx > 0.0 && x0.isFinite() && x1.isFinite() && anchorX.isFinite()) {
        val midOffset = ((x0 + x1) * 0.5 - anchorX) / worldPx
        val wraps = floor(midOffset + 0.5)
        if (wraps != 0.0) {
            val shift = -wraps * worldPx
            outX[0] = x0 + shift
            outX[1] = x1 + shift
            return
        }
    }
    outX[0] = x0
    outX[1] = x1
}

/**
 * Clips the segment `(x0, y0) -> (x1, y1)` against `[left, right] x [top, bottom]` in Double
 * precision (Liang–Barsky), writing `[cx0, cy0, cx1, cy1]` into [out] without heap allocations.
 * Returns false if the segment misses the rectangle or contains non-finite coordinates.
 */
internal fun clipSegmentToRect(
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
    left: Double,
    top: Double,
    right: Double,
    bottom: Double,
    out: FloatArray,
): Boolean {
    if (!x0.isFinite() || !y0.isFinite() || !x1.isFinite() || !y1.isFinite()) return false
    val dx = x1 - x0
    val dy = y1 - y0
    var t0 = 0.0
    var t1 = 1.0

    fun clip(p: Double, q: Double): Boolean {
        if (p == 0.0) return q >= 0.0
        val r = q / p
        if (p < 0.0) {
            if (r > t1) return false
            if (r > t0) t0 = r
        } else {
            if (r < t0) return false
            if (r < t1) t1 = r
        }
        return true
    }

    if (!clip(-dx, x0 - left)) return false
    if (!clip(dx, right - x0)) return false
    if (!clip(-dy, y0 - top)) return false
    if (!clip(dy, bottom - y0)) return false

    out[0] = (x0 + t0 * dx).toFloat()
    out[1] = (y0 + t0 * dy).toFloat()
    out[2] = (x0 + t1 * dx).toFloat()
    out[3] = (y0 + t1 * dy).toFloat()
    return true
}

private fun strokes(m: MapMarkers, style: MapStyle): List<WorldLine> {
    val main = style.route
    val others = m.alternatives.map { WorldLine(it, style.routeAlternative) }
    val trip = m.trip?.takeIf { it.fits(m.path) }
    // A closed loop or a single way of travelling is one line.
    if (trip == null || trip.legs.size < 2) return others + WorldLine(m.path, main)
    return others + trip.legs.map { leg ->
        val points = m.path.subList(leg.from, leg.to + 1)
        if (leg.mode == TravelMode.WALK) WorldLine(points, main, dotted = true) else WorldLine(points, leg.lineColor(style.onDark) ?: main)
    }
}

/** The operator's colour, unless it would vanish into the map. */
fun TripLeg.lineColor(onDark: Boolean): Color? = color?.let { Color(0xFF000000 or it.toLong()) }
    ?.takeIf { if (onDark) it.luminance() > 0.12f else it.luminance() in 0.02f..0.55f }

private fun DrawScope.drawLine(state: MapState, line: WorldLine, style: MapStyle, scratch: MarkerScratch) {
    if (line.xs.size < 2) return
    val world = state.worldPx
    val anchor = state.anchor
    val margin = 24.dp.toPx().toDouble()
    val left = -margin
    val top = -margin
    val right = size.width + margin
    val bottom = size.height + margin
    // O(1) vertical fast-reject skips scanning 1k–10k vertex routes when panned off-screen.
    val screenMinY = (line.minY - state.cy) * world + anchor.y
    val screenMaxY = (line.maxY - state.cy) * world + anchor.y
    if (screenMaxY < top || screenMinY > bottom) return

    val path = scratch.linePath
    val seg = scratch.clippedSegment
    val wx = scratch.wrappedSegmentX
    path.rewind()
    var last = 0
    var lastX = MapState.wrap(line.xs[0] - state.cx) * world + anchor.x
    var lastY = (line.ys[0] - state.cy) * world + anchor.y
    var penX = Float.NaN
    var penY = Float.NaN
    var drew = false
    for (i in 1 until line.xs.size) {
        val x = lastX + MapState.wrap(line.xs[i] - line.xs[last]) * world
        val y = (line.ys[i] - state.cy) * world + anchor.y
        // Dense tracks have many points per pixel when zoomed out.
        if (abs(x - lastX) + abs(y - lastY) < 1.5 && i < line.xs.size - 1) continue
        wrapSegmentNearAnchor(lastX, x, anchor.x.toDouble(), world, wx)
        if (clipSegmentToRect(wx[0], lastY, wx[1], y, left, top, right, bottom, seg)) {
            val cx0 = seg[0]
            val cy0 = seg[1]
            val cx1 = seg[2]
            val cy1 = seg[3]
            if (!drew || cx0 != penX || cy0 != penY) {
                path.moveTo(cx0, cy0)
            }
            path.lineTo(cx1, cy1)
            penX = cx1
            penY = cy1
            drew = true
        } else {
            penX = Float.NaN
            penY = Float.NaN
        }
        last = i
        lastX = x
        lastY = y
    }
    if (!drew) return
    drawPath(path, style.routeCasing, style = if (line.dotted) scratch.dottedCasing else scratch.solidCasing)
    drawPath(path, line.color, style = if (line.dotted) scratch.dottedLine else scratch.solidLine)
}

/** Projects [target] relative to an already-projected [anchor] so ±180° crossings never tear across the viewport. */
internal fun relativeScreenOffset(
    anchor: Offset,
    anchorWorldX: Double,
    anchorWorldY: Double,
    target: LatLng,
    worldPx: Double,
): Offset = Offset(
    (anchor.x + MapState.wrap(Mercator.x(target.lng) - anchorWorldX) * worldPx).toFloat(),
    (anchor.y + (Mercator.y(target.lat) - anchorWorldY) * worldPx).toFloat(),
)

/** Building footprint highlighted in Signal Orange while lingering (Amber while paused). */
private fun DrawScope.drawBuilding(
    state: MapState,
    outline: List<LatLng>,
    style: MapStyle,
    paused: Boolean,
    scratch: MarkerScratch,
) {
    if (outline.size < 3) return
    val world = state.worldPx
    val anchor = state.anchor
    val path = scratch.buildingPath
    path.rewind()
    var prevWx = Mercator.x(outline[0].lng)
    var prevX = MapState.wrap(prevWx - state.cx) * world + anchor.x
    val firstY = (Mercator.y(outline[0].lat) - state.cy) * world + anchor.y
    path.moveTo(prevX.toFloat(), firstY.toFloat())
    for (i in 1 until outline.size) {
        val wx = Mercator.x(outline[i].lng)
        val x = prevX + MapState.wrap(wx - prevWx) * world
        val y = (Mercator.y(outline[i].lat) - state.cy) * world + anchor.y
        path.lineTo(x.toFloat(), y.toFloat())
        prevWx = wx
        prevX = x
    }
    path.close()
    val color = if (paused) style.paused else style.simulated
    drawPath(path, color.copy(alpha = if (style.onDark) 0.22f else 0.16f))
    drawPath(path, color, style = scratch.buildingStroke)
}

/** Custom circular wander zone: Signal Orange while active, Amber while paused, dashed Teal in preview. */
private fun DrawScope.drawWanderZone(
    state: MapState,
    zone: WanderZone,
    displayRadiusM: Double,
    live: LiveMarker?,
    style: MapStyle,
    paused: Boolean,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    val mpp = Mercator.metersPerPixel(zone.center.lat, state.worldPx)
    if (!mpp.isFinite() || mpp <= 0.0) return
    val radiusPx = (displayRadiusM / mpp).toFloat()
    val previewRadiusPx = zone.previewRadiusM?.let { (it / mpp).toFloat() }?.takeIf { it.isFinite() && it >= 2f }
    val maxRadiusPx = max(if (radiusPx.isFinite()) radiusPx else 0f, previewRadiusPx ?: 0f)
    if (maxRadiusPx < 2f) return
    val o = state.toScreen(zone.center)
    val pad = 40f
    if (o.x + maxRadiusPx < -pad || o.x - maxRadiusPx > size.width + pad || o.y + maxRadiusPx < -pad || o.y - maxRadiusPx > size.height + pad) {
        return
    }
    val color = when {
        zone.preview -> style.pin
        paused -> style.paused
        else -> style.simulated
    }
    if (radiusPx.isFinite() && radiusPx >= 2f) {
        val fillAlpha = when {
            zone.preview -> if (style.onDark) 0.16f else 0.10f
            previewRadiusPx != null -> if (style.onDark) 0.12f else 0.08f
            else -> if (style.onDark) 0.20f else 0.13f
        }
        drawCircle(color.copy(alpha = fillAlpha), radiusPx, o)
        if (style.satellite) {
            drawCircle(Color(0xFF0A0D10).copy(alpha = 0.65f), radiusPx, o, style = scratch.wanderCasing)
        }
        drawCircle(color, radiusPx, o, style = if (zone.preview) scratch.wanderPreviewStroke else scratch.wanderStroke)
        if (!zone.preview && radiusPx >= 18.dp.toPx()) {
            drawCircle(Color.White.copy(alpha = 0.9f), 3.75.dp.toPx(), o)
            drawCircle(color, 2.25.dp.toPx(), o)
        }
    }
    if (previewRadiusPx != null) {
        val previewColor = style.pin
        drawCircle(previewColor.copy(alpha = if (style.onDark) 0.14f else 0.09f), previewRadiusPx, o)
        if (style.satellite) {
            drawCircle(Color(0xFF0A0D10).copy(alpha = 0.55f), previewRadiusPx, o, style = scratch.wanderCasing)
        }
        drawCircle(previewColor, previewRadiusPx, o, style = scratch.wanderPreviewStroke)
    }

    // Subtle dashed return-to-zone vector when the simulated dot is outside the active ring.
    if (!zone.preview && live != null && radiusPx.isFinite() && radiusPx >= 2f) {
        val outside = zone.returning || Geo.distance(zone.center, live.at) > zone.radiusM + 2.0
        if (outside) {
            val liveScreen = relativeScreenOffset(
                anchor = o,
                anchorWorldX = Mercator.x(zone.center.lng),
                anchorWorldY = Mercator.y(zone.center.lat),
                target = live.at,
                worldPx = state.worldPx,
            )
            val dx = liveScreen.x - o.x
            val dy = liveScreen.y - o.y
            val distPx = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (distPx > radiusPx + 4.dp.toPx() && distPx.isFinite()) {
                val ux = dx / distPx
                val uy = dy / distPx
                val rim = Offset(o.x + ux * radiusPx, o.y + uy * radiusPx)
                val vectorColor = color.copy(alpha = if (style.onDark) 0.85f else 0.78f)
                drawLine(
                    color = vectorColor,
                    start = liveScreen,
                    end = rim,
                    strokeWidth = scratch.returnVectorStroke.width,
                    cap = StrokeCap.Round,
                    pathEffect = scratch.returnVectorStroke.pathEffect,
                )
                drawCircle(Color.White.copy(alpha = 0.92f), 4.dp.toPx(), rim)
                drawCircle(vectorColor, 2.5.dp.toPx(), rim)
            }
        }
    }

    val pillRadiusPx = previewRadiusPx ?: radiusPx
    val labelText = if (previewRadiusPx != null) zone.previewLabel ?: zone.label else zone.label
    val pillBorderColor = if (previewRadiusPx != null) style.pin else color
    if (labelText != null && pillRadiusPx.isFinite() && pillRadiusPx >= 28.dp.toPx() && pillRadiusPx < size.maxDimension * 0.9f) {
        val marginY = 16.dp.toPx()
        val minY = max(marginY, state.topInsetPx + marginY)
        val maxY = max(minY, size.height - state.bottomInsetPx - marginY)
        val topEdge = o.y - pillRadiusPx
        val bottomEdge = o.y + pillRadiusPx
        val pillY = when {
            topEdge in minY..maxY -> topEdge
            bottomEdge in minY..maxY -> bottomEdge
            topEdge < minY && bottomEdge > maxY -> minY
            else -> null
        }
        if (pillY != null && o.x in -60f..(size.width + 60f)) {
            val measured = text.measure(labelText, scratch.wanderLabelStyle)
            val padX = 7.dp.toPx()
            val padY = 2.5.dp.toPx()
            val boxW = measured.size.width + padX * 2
            val boxH = measured.size.height + padY * 2
            val corner = Offset(
                (o.x - boxW / 2f).coerceIn(8.dp.toPx(), (size.width - boxW - 8.dp.toPx()).coerceAtLeast(8.dp.toPx())),
                pillY - boxH / 2f,
            )
            val radius = CornerRadius(boxH / 2f)
            drawRoundRect(style.pillFill, corner, Size(boxW, boxH), radius)
            drawRoundRect(pillBorderColor.copy(alpha = 0.72f), corner, Size(boxW, boxH), radius, style = scratch.thinStroke)
            drawText(measured, topLeft = corner + Offset(padX, padY))
        }
    }
}

/** Memoizes [FavoriteClusters.layout] across 60–120 Hz canvas redraws when camera & inputs are unchanged. */
private class FavoriteLayoutCache {
    private var lastProjected: List<ProjectedFavorite>? = null
    private var lastViewport: FavoriteViewport? = null
    private var lastExcluded: List<LatLng>? = null
    private var lastSuppressedAt: LatLng? = null
    private var lastResult: List<FavoriteMapItem> = emptyList()

    fun getOrCompute(
        projected: List<ProjectedFavorite>,
        viewport: FavoriteViewport,
        excluded: List<LatLng>,
        labelSuppressedAt: LatLng?,
    ): List<FavoriteMapItem> {
        val sameSuppress = viewport.zoom < FavoriteClusters.LABEL_MIN_ZOOM ||
            sameSpot(labelSuppressedAt, lastSuppressedAt)
        if (projected === lastProjected &&
            excluded === lastExcluded &&
            viewport == lastViewport &&
            sameSuppress
        ) {
            return lastResult
        }
        val computed = FavoriteClusters.layout(projected, viewport, excluded, labelSuppressedAt)
        lastProjected = projected
        lastViewport = viewport
        lastExcluded = excluded
        lastSuppressedAt = labelSuppressedAt
        lastResult = computed
        return computed
    }

    private fun sameSpot(a: LatLng?, b: LatLng?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        return abs(a.lat - b.lat) < 1e-5 && abs(a.lng - b.lng) < 1e-5
    }
}

/** Distinct origin (hollow Teal ring), numbered intermediate stops, and destination (solid Teal badge). */
private fun DrawScope.drawEnds(
    state: MapState,
    ends: List<DirectionMarker>,
    style: MapStyle,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    for (marker in ends) {
        val o = state.toScreen(marker.at)
        if (o.x < -60 || o.y < -60 || o.x > size.width + 60 || o.y > size.height + 60) continue
        when (marker.kind) {
            DirectionMarkerKind.ORIGIN -> drawOriginEnd(o, style)
            DirectionMarkerKind.STOP -> drawIntermediateEnd(o, marker.stopNumber, style, text, scratch)
            DirectionMarkerKind.DESTINATION -> drawDestinationEnd(o, style)
        }
    }
}

private fun DrawScope.drawIntermediateEnd(
    o: Offset,
    number: Int,
    style: MapStyle,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    val label = text.measure(number.toString(), scratch.intermediateStopStyle)
    val r = maxOf(11.dp.toPx(), maxOf(label.size.width, label.size.height) / 2f + 4.dp.toPx())
    drawCircle(Color.Black.copy(alpha = 0.24f), r + 1.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, r, o)
    drawCircle(style.stopFill, r - 2.dp.toPx(), o)
    drawText(label, topLeft = o - Offset(label.size.width / 2f, label.size.height / 2f))
}

private fun DrawScope.drawOriginEnd(o: Offset, style: MapStyle) {
    drawCircle(Color.Black.copy(alpha = 0.22f), 9.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 8.5.dp.toPx(), o)
    drawCircle(style.route, 6.25.dp.toPx(), o)
    drawCircle(Color.White, 3.25.dp.toPx(), o)
}

private fun DrawScope.drawDestinationEnd(o: Offset, style: MapStyle) {
    drawCircle(style.route.copy(alpha = 0.2f), 13.dp.toPx(), o)
    drawCircle(Color.Black.copy(alpha = 0.24f), 10.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 9.dp.toPx(), o)
    drawCircle(style.route, 6.75.dp.toPx(), o)
    drawCircle(Color.White, 2.dp.toPx(), o)
}

private fun DrawScope.drawStops(
    state: MapState,
    markers: MapMarkers,
    style: MapStyle,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    markers.stops.forEachIndexed { i, stop ->
        val o = state.toScreen(stop.latLng)
        if (o.x < -60 || o.y < -60 || o.x > size.width + 60 || o.y > size.height + 60) return@forEachIndexed
        val selected = i == markers.selectedStop
        val labelStyle = when {
            selected && i > 98 -> scratch.selectedStopCompactStyle
            selected -> scratch.selectedStopStyle
            i > 98 -> scratch.stopCompactStyle
            else -> scratch.stopStyle
        }
        val label = text.measure((i + 1).toString(), labelStyle)
        val r = maxOf((if (selected) 14.5.dp else 12.dp).toPx(), maxOf(label.size.width, label.size.height) / 2f + 4.dp.toPx())
        if (selected) {
            drawCircle(style.selectedStopFill.copy(alpha = 0.26f), r + 5.dp.toPx(), o)
        }
        drawCircle(Color.Black.copy(alpha = 0.26f), r + 1.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
        drawCircle(Color.White, r, o)
        drawCircle(if (selected) style.selectedStopFill else style.stopFill, r - 2.25.dp.toPx(), o)
        drawText(label, topLeft = o - Offset(label.size.width / 2f, label.size.height / 2f))
    }
}

/** The familiar GPS blue dot. While mocking it turns hollow and carries a themed pill label. */
private fun DrawScope.drawYou(state: MapState, you: RealMarker, style: MapStyle, text: TextMeasurer, scratch: MarkerScratch) {
    val o = state.toScreen(you.at)
    if (you.live) {
        val halo = (you.accuracyM / Mercator.metersPerPixel(you.at.lat, state.worldPx)).toFloat()
        // Below the size of the dot it says nothing, and beyond the screen it is only a tint.
        if (halo > 14.dp.toPx() && halo < size.maxDimension) {
            drawCircle(style.real.copy(alpha = if (style.onDark) 0.18f else 0.12f), halo, o)
            drawCircle(style.real.copy(alpha = 0.34f), halo, o, style = scratch.thinStroke)
        }
    }
    drawCircle(Color.Black.copy(alpha = 0.22f), 10.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 9.5.dp.toPx(), o)
    drawCircle(style.real, 6.75.dp.toPx(), o)
    if (!you.live) {
        drawCircle(Color.White, 3.75.dp.toPx(), o)
        val label = text.measure("Real location", scratch.realLocationStyle)
        val pad = Offset(9.dp.toPx(), 4.dp.toPx())
        val corner = o + Offset(-label.size.width / 2f - pad.x, 14.dp.toPx())
        val box = Size(label.size.width + pad.x * 2, label.size.height + pad.y * 2)
        val radius = CornerRadius(box.height / 2)
        drawRoundRect(style.pillFill, corner, box, radius)
        drawRoundRect(style.pillBorder, corner, box, radius, style = scratch.thinStroke)
        drawText(label, topLeft = corner + pad)
    }
}

/** Live mock position: Signal Orange while broadcasting, Amber while paused. */
private fun DrawScope.drawLive(state: MapState, m: LiveMarker, style: MapStyle, scratch: MarkerScratch) {
    val o = state.toScreen(m.at)
    val color = if (m.paused) style.paused else style.simulated
    if (m.moving) {
        translate(o.x, o.y) {
            rotate(m.bearing.toFloat(), Offset.Zero) {
                drawPath(
                    scratch.liveConePath,
                    if (m.paused) scratch.liveConePausedBrush else scratch.liveConeSimulatedBrush,
                )
            }
        }
    } else if (!m.paused) {
        val pulseR = 23.dp.toPx()
        drawCircle(color.copy(alpha = if (style.onDark) 0.22f else 0.16f), pulseR, o)
        drawCircle(color.copy(alpha = 0.4f), pulseR, o, style = scratch.thinStroke)
    } else {
        drawCircle(color.copy(alpha = 0.16f), 17.dp.toPx(), o)
    }
    drawCircle(Color.Black.copy(alpha = 0.3f), 11.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 10.5.dp.toPx(), o)
    drawCircle(color, 7.5.dp.toPx(), o)
}

/** Target ring gliding along the route polyline while the user drags the route scrubber or inspects the profile. */
private fun DrawScope.drawScrubPreview(o: Offset, style: MapStyle, paused: Boolean, planning: Boolean, scratch: MarkerScratch) {
    val accent = when {
        planning -> style.pin
        paused -> style.paused
        else -> style.simulated
    }
    drawCircle(accent.copy(alpha = if (style.onDark) 0.24f else 0.18f), 19.dp.toPx(), o)
    drawCircle(Color.Black.copy(alpha = 0.25f), 11.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 10.5.dp.toPx(), o)
    drawCircle(accent, 8.dp.toPx(), o, style = scratch.scrubRing)
    drawCircle(accent, 3.25.dp.toPx(), o)
}

/** Five-point star centered at (0, 0) with unit outer radius, pre-built to avoid per-frame Path allocations. */
private val StarShape = Path().apply {
    val outer = 1f
    val inner = 0.42f
    for (i in 0 until 10) {
        val angle = Math.toRadians(-90.0 + i * 36.0)
        val r = if (i % 2 == 0) outer else inner
        val px = (kotlin.math.cos(angle) * r).toFloat()
        val py = (kotlin.math.sin(angle) * r).toFloat()
        if (i == 0) moveTo(px, py) else lineTo(px, py)
    }
    close()
}

private fun DrawScope.drawFavorites(
    items: List<FavoriteMapItem>,
    style: MapStyle,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    for (item in items) {
        when (item) {
            is FavoriteMapItem.Single -> drawFavoriteSingle(item, style, text, scratch)
            is FavoriteMapItem.Cluster -> drawFavoriteCluster(item, style, text, scratch)
        }
    }
}

private fun DrawScope.drawFavoriteSingle(
    item: FavoriteMapItem.Single,
    style: MapStyle,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    val o = Offset(item.x, item.y)
    drawCircle(Color.Black.copy(alpha = 0.24f), 11.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 10.5.dp.toPx(), o)
    drawCircle(style.favoriteFill, 8.5.dp.toPx(), o)
    val starScale = 5.4.dp.toPx()
    translate(o.x, o.y) {
        scale(starScale, Offset.Zero) {
            drawPath(StarShape, Color.White)
        }
    }
    if (item.showLabel) {
        val label = text.measure(item.label, scratch.favoriteLabelStyle)
        val padX = 7.dp.toPx()
        val padY = 2.5.dp.toPx()
        val boxW = label.size.width + padX * 2
        val boxH = label.size.height + padY * 2
        val corner = Offset(o.x - boxW / 2f, o.y + 13.dp.toPx())
        val radius = CornerRadius(boxH / 2f)
        drawRoundRect(style.pillFill, corner, Size(boxW, boxH), radius)
        drawRoundRect(style.pillBorder, corner, Size(boxW, boxH), radius, style = scratch.thinStroke)
        drawText(label, topLeft = corner + Offset(padX, padY))
    }
}

private fun DrawScope.drawFavoriteCluster(
    item: FavoriteMapItem.Cluster,
    style: MapStyle,
    text: TextMeasurer,
    scratch: MarkerScratch,
) {
    val o = Offset(item.x, item.y)
    val countText = if (item.places.size > 99) "99+" else item.places.size.toString()
    val measured = text.measure(countText, scratch.favoriteClusterStyle)
    val h = maxOf(23.dp.toPx(), measured.size.height + 8.dp.toPx())
    val starR = 4.6.dp.toPx()
    val padX = 8.dp.toPx()
    val gap = 4.dp.toPx()
    val w = (padX * 2 + starR * 2 + gap + measured.size.width).coerceAtLeast(maxOf(36.dp.toPx(), h))
    val outerCorner = Offset(o.x - w / 2f, o.y - h / 2f)
    val outerSize = Size(w, h)
    val outerRadius = CornerRadius(h / 2f)
    val shadowPad = 1.dp.toPx()
    drawRoundRect(
        Color.Black.copy(alpha = 0.26f),
        outerCorner + Offset(-shadowPad, shadowPad),
        Size(w + shadowPad * 2, h + shadowPad * 2),
        CornerRadius((h + shadowPad * 2) / 2f),
    )
    drawRoundRect(Color.White, outerCorner, outerSize, outerRadius)
    val border = 2.dp.toPx()
    val innerSize = Size(w - border * 2, h - border * 2)
    drawRoundRect(
        style.favoriteFill,
        outerCorner + Offset(border, border),
        innerSize,
        CornerRadius(innerSize.height / 2f),
    )
    val contentW = starR * 2 + gap + measured.size.width
    val contentStartX = o.x - contentW / 2f
    translate(contentStartX + starR, o.y) {
        scale(starR, Offset.Zero) {
            drawPath(StarShape, Color.White)
        }
    }
    drawText(
        measured,
        topLeft = Offset(contentStartX + starR * 2 + gap, o.y - measured.size.height / 2f),
    )
}

/** Precision Reticle Pin matching ic_launcher_foreground.xml: 32 wide, tip at (36, 56). */
private val PinShape = PathParser().parsePathString(
    "M36,16 C27.163,16 20,23.163 20,32 C20,42.15 30.68,51.74 34.91,55.55 Q36,56.53 37.09,55.55 " +
        "C41.32,51.74 52,42.15 52,32 C52,23.163 44.837,16 36,16 Z",
).toPath().apply { fillType = PathFillType.NonZero }

private fun DrawScope.drawPin(tip: Offset, style: MapStyle) {
    val s = 0.92.dp.toPx()
    drawOval(Color.Black.copy(alpha = 0.26f), tip - Offset(6.5.dp.toPx(), 2.5.dp.toPx()), Size(13.dp.toPx(), 5.dp.toPx()))
    translate(tip.x - 36f, tip.y - 56f) {
        scale(s, PinScalePivot) {
            // Subtle precision reticle ticks echoing the launcher icon.
            for (d in PinTickDirections) {
                drawLine(Color.White.copy(alpha = 0.9f), PinHeadCenter + d * 18.5f, PinHeadCenter + d * 23f, 4.2f, StrokeCap.Round)
                drawLine(style.pin, PinHeadCenter + d * 18.5f, PinHeadCenter + d * 23f, 2.2f, StrokeCap.Round)
            }
            drawPath(PinShape, Color.White, style = PinOutlineStroke)
            drawPath(PinShape, style.pin)
            // Concentric reticle ring + center dot inside pin head.
            drawCircle(Color.White, 8.2f, PinHeadCenter)
            drawCircle(style.pin, 3.6f, PinHeadCenter)
        }
    }
}

private fun DrawScope.drawCrosshair(o: Offset, style: MapStyle, scratch: MarkerScratch) {
    val inner = 9.dp.toPx()
    val outer = 18.dp.toPx()
    val ring = 11.5.dp.toPx()
    val haloWidth = 4.2.dp.toPx()
    val inkWidth = 1.9.dp.toPx()
    drawCircle(style.crosshairHalo, ring, o, style = scratch.crosshairHaloRing)
    drawCircle(style.crosshairInk.copy(alpha = 0.45f), ring, o, style = scratch.crosshairInkRing)
    for (d in CrosshairDirections) {
        drawLine(style.crosshairHalo, o + d * inner, o + d * outer, haloWidth, StrokeCap.Round)
    }
    for (d in CrosshairDirections) {
        drawLine(style.crosshairInk, o + d * inner, o + d * outer, inkWidth, StrokeCap.Round)
    }
    drawCircle(style.crosshairHalo, 4.75.dp.toPx(), o)
    drawCircle(style.pin, 3.25.dp.toPx(), o)
}

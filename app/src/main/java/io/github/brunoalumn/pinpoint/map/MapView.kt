package io.github.brunoalumn.pinpoint.map

import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.ui.theme.Accent
import io.github.brunoalumn.pinpoint.ui.theme.Simulated
import io.github.brunoalumn.pinpoint.ui.theme.You
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class LiveMarker(val at: LatLng, val bearing: Double, val moving: Boolean, val paused: Boolean)

/** What to draw on top of the tiles. */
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
    /** Both ends of a suggested route. */
    val ends: List<LatLng> = emptyList(),
    /** The outline of a building to highlight. */
    val building: List<LatLng> = emptyList(),
    /** Where the phone really is. */
    val you: RealMarker? = null,
)

/** The real position. It is not [live] while a mock position hides it, and then shows the last one known. */
data class RealMarker(val at: LatLng, val accuracyM: Double, val live: Boolean)

@Composable
fun MapView(
    state: MapState,
    layer: MapLayer,
    loader: TileLoader,
    markers: MapMarkers,
    live: () -> LiveMarker?,
    listener: MapGestureListener,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    LaunchedEffect(state, scope) { state.attach(scope) }

    LaunchedEffect(state, layer) {
        snapshotFlow { layer.sources.asReversed().flatMap { overview(visibleTiles(state, it)) } }
            .distinctUntilChanged()
            .collect(loader::want)
    }

    // Keeps frames coming while freshly arrived tiles fade in.
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(loader) {
        snapshotFlow { loader.arrivals }.collect {
            val until = System.nanoTime() + FADE_NS + 32_000_000
            while (System.nanoTime() < until) withFrameNanos { frame = it }
        }
    }

    val lines = remember(markers.path, markers.trip, markers.alternatives, layer.isDark) { strokes(markers, layer.isDark) }
    val text = rememberTextMeasurer(cacheSize = 32)
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }

    val palette = layer.sources.first().palette
    val fontScale = LocalDensity.current.fontScale.coerceAtMost(1.4f)
    val pens = remember(density, fontScale) { LabelPens(density, fontScale) }
    var labels by remember { mutableStateOf(emptyList<MapLabel>()) }
    LaunchedEffect(state, layer, density, fontScale) {
        if (palette == null) {
            labels = emptyList()
            return@LaunchedEffect
        }
        val layout = LabelLayout(density, fontScale, Locale.getDefault().language)
        snapshotFlow {
            loader.arrivals
            // Laid out for the widest view of each half step, so nothing collides within it.
            val view = visibleTiles(state, layer.sources.first())
            val tiles = view.mapNotNull { loader.shapesNear(it) }.distinctBy { it.first.path }
            Triple(tiles, view, floor(state.zoom * 2) / 2)
        }.distinctUntilChanged().conflate().collect { (tiles, view, zoom) ->
            if (tiles.isEmpty()) return@collect
            val fresh = withContext(Dispatchers.Default) { layout.place(tiles, view, zoom) }
            val known = labels.associateBy { it.id }
            fresh.forEach { l -> known[l.id]?.let { l.shownAt = it.shownAt } }
            labels = fresh
            val until = System.nanoTime() + 260_000_000
            while (System.nanoTime() < until) withFrameNanos { frame = it }
        }
    }

    Box(
        modifier
            .background(layer.background)
            .onSizeChanged { state.layout(it, density) }
            .pointerInput(state, listener) { mapGestures(state, listener) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            frame
            loader.arrivals
            for (source in layer.sources) drawTiles(state, source, loader, paint)
        }
        if (palette != null) Canvas(Modifier.fillMaxSize()) {
            frame
            drawLabels(state, labels, pens, palette, System.nanoTime())
        }
        Canvas(Modifier.fillMaxSize()) {
            drawBuilding(state, markers.building, layer.isDark)
            for (line in lines) drawLine(state, line, layer.isDark)
            markers.you?.let { drawYou(state, it, layer.isDark, text) }
            for (at in markers.ends) drawEnd(state.toScreen(at))
            drawStops(state, markers, text)
            live()?.let { drawLive(state, it, layer.isDark) }
            markers.pin?.let { drawPin(state.toScreen(it)) }
            if (markers.crosshair) drawCrosshair(state.anchor, layer.isDark)
        }
    }
}

private const val FADE_NS = 160_000_000L

private val MapLayer.background: Color
    get() = when (this) {
        MapLayer.STANDARD -> Color(Palette.LIGHT.ground)
        MapLayer.DARK -> Color(Palette.DARK.ground)
        MapLayer.TERRAIN -> Color(0xFFE4E7DE)
        MapLayer.SATELLITE -> Color(0xFF0B0D12)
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
    if (state.size.width == 0) return emptyList()
    val g = Grid(state, source)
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

private fun DrawScope.drawTiles(state: MapState, source: TileSource, loader: TileLoader, paint: Paint) {
    if (state.size.width == 0) return
    val g = Grid(state, source)
    val now = System.nanoTime()
    val src = Rect()
    val dst = Rect()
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
                while (up <= 6 && g.z - up >= 0 && !covered) {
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
}

private fun strokes(m: MapMarkers, onDark: Boolean): List<WorldLine> {
    val main = if (onDark) Color(0xFF4A8BFF) else Accent
    val faint = if (onDark) Color(0xFF6B7488) else Color(0xFF98A1B3)
    val others = m.alternatives.map { WorldLine(it, faint) }
    val trip = m.trip?.takeIf { it.fits(m.path) }
    // A closed loop or a single way of travelling is one line.
    if (trip == null || trip.legs.size < 2) return others + WorldLine(m.path, main)
    return others + trip.legs.map { leg ->
        val points = m.path.subList(leg.from, leg.to + 1)
        if (leg.mode == TravelMode.WALK) WorldLine(points, main, dotted = true) else WorldLine(points, leg.lineColor(onDark) ?: main)
    }
}

/** The operator's colour, unless it would vanish into the map. */
fun TripLeg.lineColor(onDark: Boolean): Color? = color?.let { Color(0xFF000000 or it.toLong()) }
    ?.takeIf { if (onDark) it.luminance() > 0.12f else it.luminance() in 0.02f..0.55f }

private fun DrawScope.drawLine(state: MapState, line: WorldLine, onDark: Boolean) {
    if (line.xs.size < 2) return
    val world = state.worldPx
    val anchor = state.anchor
    val margin = 24f
    val path = Path()
    var last = 0
    var lastX = MapState.wrap(line.xs[0] - state.cx) * world + anchor.x
    var lastY = (line.ys[0] - state.cy) * world + anchor.y
    var penDown = false
    for (i in 1 until line.xs.size) {
        val x = lastX + MapState.wrap(line.xs[i] - line.xs[last]) * world
        val y = (line.ys[i] - state.cy) * world + anchor.y
        // Dense tracks have many points per pixel when zoomed out.
        if (abs(x - lastX) + abs(y - lastY) < 1.5f && i < line.xs.size - 1) continue
        val visible = max(x, lastX) > -margin && min(x, lastX) < size.width + margin &&
            max(y, lastY) > -margin && min(y, lastY) < size.height + margin
        if (visible) {
            if (!penDown) path.moveTo(lastX.toFloat(), lastY.toFloat())
            path.lineTo(x.toFloat(), y.toFloat())
        }
        penDown = visible
        last = i
        lastX = x
        lastY = y
    }
    val casing = if (onDark) Color(0xFF101216).copy(alpha = 0.8f) else Color.White
    // Zero-length dashes with round caps make dots.
    val dots = if (line.dotted) PathEffect.dashPathEffect(floatArrayOf(0.1f, 9.dp.toPx())) else null
    drawPath(path, casing, style = Stroke(8.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dots))
    drawPath(path, line.color, style = Stroke((if (line.dotted) 6 else 5).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dots))
}

private fun DrawScope.drawBuilding(state: MapState, outline: List<LatLng>, onDark: Boolean) {
    if (outline.size < 3) return
    val path = Path().apply {
        outline.forEachIndexed { i, p -> state.toScreen(p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
        close()
    }
    val color = if (onDark) Color(0xFF7FAAFF) else Accent
    drawPath(path, color.copy(alpha = 0.18f))
    drawPath(path, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
}

private fun DrawScope.drawEnd(o: Offset) {
    drawCircle(Color.Black.copy(alpha = 0.25f), 9.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 8.dp.toPx(), o)
    drawCircle(Color(0xFF12151D), 4.5.dp.toPx(), o)
}

private fun DrawScope.drawStops(state: MapState, markers: MapMarkers, text: TextMeasurer) {
    markers.stops.forEachIndexed { i, stop ->
        val o = state.toScreen(stop.latLng)
        if (o.x < -60 || o.y < -60 || o.x > size.width + 60 || o.y > size.height + 60) return@forEachIndexed
        val selected = i == markers.selectedStop
        val r = (if (selected) 15.dp else 12.dp).toPx()
        drawCircle(Color.Black.copy(alpha = 0.25f), r + 2.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
        drawCircle(Color.White, r, o)
        drawCircle(if (selected) Color(0xFF0B0D12) else Accent, r - 2.dp.toPx(), o)
        val label = text.measure(
            (i + 1).toString(),
            TextStyle(Color.White, if (i > 98) 9.sp else 12.sp, FontWeight.Bold),
        )
        drawText(label, topLeft = o - Offset(label.size.width / 2f, label.size.height / 2f))
    }
}

/** The familiar blue dot. While mocking it turns hollow and says what it is, to tell it from the mock position. */
private fun DrawScope.drawYou(state: MapState, you: RealMarker, onDark: Boolean, text: TextMeasurer) {
    val o = state.toScreen(you.at)
    if (you.live) {
        val halo = (you.accuracyM / Mercator.metersPerPixel(you.at.lat, state.worldPx)).toFloat()
        // Below the size of the dot it says nothing, and beyond the screen it is only a tint.
        if (halo > 14.dp.toPx() && halo < size.maxDimension) {
            drawCircle(You.copy(alpha = if (onDark) 0.18f else 0.12f), halo, o)
            drawCircle(You.copy(alpha = 0.3f), halo, o, style = Stroke(1.dp.toPx()))
        }
    }
    drawCircle(Color.Black.copy(alpha = 0.22f), 10.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 9.5.dp.toPx(), o)
    drawCircle(You, 6.75.dp.toPx(), o)
    if (!you.live) {
        drawCircle(Color.White, 3.75.dp.toPx(), o)
        val label = text.measure("Real location", TextStyle(if (onDark) Color.White else Color(0xFF1C1E22), 11.5.sp, FontWeight.Medium))
        val pad = Offset(8.dp.toPx(), 3.dp.toPx())
        val corner = o + Offset(-label.size.width / 2f - pad.x, 14.dp.toPx())
        val box = Size(label.size.width + pad.x * 2, label.size.height + pad.y * 2)
        drawRoundRect(if (onDark) Color(0xE6202329) else Color(0xE6FFFFFF), corner, box, CornerRadius(box.height / 2))
        drawText(label, topLeft = corner + pad)
    }
}

private fun DrawScope.drawLive(state: MapState, m: LiveMarker, onDark: Boolean) {
    val o = state.toScreen(m.at)
    val color = if (m.paused) Color(0xFF8A93A5) else Simulated
    if (m.moving) {
        val beam = if (onDark) Color(0xFFFFB27A) else color
        val reach = 50.dp.toPx()
        val cone = Path().apply {
            moveTo(o.x, o.y)
            arcTo(ComposeRect(o, reach), -90f - 32f, 64f, false)
            close()
        }
        rotate(m.bearing.toFloat(), o) {
            drawPath(cone, Brush.radialGradient(listOf(beam.copy(alpha = 0.85f), beam.copy(alpha = 0f)), o, reach))
        }
    } else if (!m.paused) {
        drawCircle(color.copy(alpha = 0.2f), 24.dp.toPx(), o)
    }
    drawCircle(Color.Black.copy(alpha = 0.3f), 11.5.dp.toPx(), o + Offset(0f, 1.dp.toPx()))
    drawCircle(Color.White, 10.5.dp.toPx(), o)
    drawCircle(color, 7.5.dp.toPx(), o)
}

/** The launcher icon's pin: 42 wide, tip at (54, 81). */
private val PinShape = PathParser().parsePathString(
    "M54,26 C42.4,26 33,35.4 33,47 C33,61.6 49.6,77.4 53,80.5 C53.6,81 54.4,81 55,80.5 " +
        "C58.4,77.4 75,61.6 75,47 C75,35.4 65.6,26 54,26 Z",
).toPath().apply { fillType = PathFillType.NonZero }

private fun DrawScope.drawPin(tip: Offset) {
    val s = 0.78.dp.toPx()
    drawOval(Color.Black.copy(alpha = 0.3f), tip - Offset(6.dp.toPx(), 2.5.dp.toPx()), Size(12.dp.toPx(), 5.dp.toPx()))
    translate(tip.x - 54f, tip.y - 81f) {
        scale(s, Offset(54f, 81f)) {
            drawPath(PinShape, Color.White, style = Stroke(4.5f, join = StrokeJoin.Round))
            drawPath(PinShape, Accent)
            drawCircle(Color.White, 8.5f, Offset(54f, 47f))
        }
    }
}

private fun DrawScope.drawCrosshair(o: Offset, onDark: Boolean) {
    val ink = if (onDark) Color.White else Color(0xFF12151D)
    val halo = if (onDark) Color(0xFF0B0D12).copy(alpha = 0.7f) else Color.White.copy(alpha = 0.9f)
    val inner = 9.dp.toPx()
    val outer = 19.dp.toPx()
    for ((width, color) in listOf(4.5.dp.toPx() to halo, 2.dp.toPx() to ink)) {
        for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) {
            drawLine(color, o + d * inner, o + d * outer, width, StrokeCap.Round)
        }
    }
    drawCircle(halo, 4.5.dp.toPx(), o)
    drawCircle(Accent, 3.25.dp.toPx(), o)
}

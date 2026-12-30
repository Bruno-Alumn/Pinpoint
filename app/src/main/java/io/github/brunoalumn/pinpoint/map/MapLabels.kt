package io.github.brunoalumn.pinpoint.map

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

enum class LabelStyle(val sp: Float, val bold: Boolean, val spaced: Boolean = false, val gapDp: Float) {
    COUNTRY(14f, true, spaced = true, gapDp = 30f),
    CITY(15f, true, gapDp = 34f),
    TOWN(13f, true, gapDp = 26f),
    VILLAGE(12f, false, gapDp = 22f),
    DISTRICT(11.5f, true, spaced = true, gapDp = 34f),
    WATER(12f, false, gapDp = 24f),
    STREET(11.5f, false, gapDp = 10f),
    NUMBER(10f, false, gapDp = 5f),
}

/** A name on the map, at world coordinates [x] and [y], turned by [angle] degrees. */
class MapLabel(val text: String, val style: LabelStyle, val x: Double, val y: Double, val angle: Float) {
    /** When it was first drawn, so it can fade in. */
    var shownAt = 0L
    val id: String = "$style $text ${(x * 4096).toInt()} ${(y * 4096).toInt()}"
}

/** Antimeridian-safe spacing check for repeated labels of the same street name. */
internal fun streetLabelsTooClose(
    ax: Double,
    ay: Double,
    bx: Double,
    by: Double,
    world: Double,
    density: Float,
): Boolean = hypot(MapState.wrap(ax - bx), ay - by) * world < 320.0 * density

/** Measures and draws names. One for the layout thread and one for the screen, as paints cannot be shared. */
class LabelPens(private val density: Float, private val fontScale: Float) {
    private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val pens = LabelStyle.entries.associateWith { s ->
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = s.sp * density * fontScale
            typeface = if (s.bold) bold else Typeface.DEFAULT
            letterSpacing = if (s.spaced) 0.08f else 0.01f
            textAlign = Paint.Align.CENTER
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 3f * density
        }
    }

    operator fun get(style: LabelStyle): Paint = pens.getValue(style)
}

/** Uniform spatial grid for fast O(1) average label collision checks instead of O(N²) full scans. */
private class SpatialGrid(private val cell: Float) {
    private val buckets = HashMap<Long, ArrayList<RectF>>(128)

    private fun key(gx: Int, gy: Int): Long = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)

    fun collides(box: RectF): Boolean {
        val x0 = floor(box.left / cell).toInt()
        val x1 = floor(box.right / cell).toInt()
        val y0 = floor(box.top / cell).toInt()
        val y1 = floor(box.bottom / cell).toInt()
        for (gy in y0..y1) {
            for (gx in x0..x1) {
                val list = buckets[key(gx, gy)] ?: continue
                for (i in list.indices) {
                    if (RectF.intersects(list[i], box)) return true
                }
            }
        }
        return false
    }

    fun add(box: RectF) {
        val x0 = floor(box.left / cell).toInt()
        val x1 = floor(box.right / cell).toInt()
        val y0 = floor(box.top / cell).toInt()
        val y1 = floor(box.bottom / cell).toInt()
        for (gy in y0..y1) {
            for (gx in x0..x1) {
                val k = key(gx, gy)
                (buckets[k] ?: ArrayList<RectF>(4).also { buckets[k] = it }).add(box)
            }
        }
    }
}

/** Decides which names fit at a zoom level. Keeps plenty of space between them. */
class LabelLayout(private val density: Float, fontScale: Float, private val language: String) {
    private val pens = LabelPens(density, fontScale)

    private class Candidate(val text: String, val style: LabelStyle, val rank: Int, val x: Double, val y: Double, val angle: Float, val width: Float)

    /** Looks only at names within [view], the squares on screen. A zoomed-in tile holds far more than that. */
    fun place(tiles: List<Pair<TileKey, VectorTile>>, view: List<TileKey>, zoom: Double): List<MapLabel> {
        val world = 256.0 * density * 2.0.pow(zoom)
        val found = ArrayList<Candidate>()
        for ((key, tile) in tiles) collect(key, tile, Area(key, view), zoom, world, found)
        found.sortWith(compareBy({ it.rank }, { it.text }, { it.x }))

        val taken = SpatialGrid((96f * density).coerceAtLeast(32f))
        val streets = HashMap<String, MutableList<Candidate>>()
        val names = HashSet<String>()
        val placed = ArrayList<MapLabel>()
        // Screen offsets from any fixed point nearby keep their precision.
        val x0 = found.firstOrNull()?.x ?: 0.0
        val y0 = found.firstOrNull()?.y ?: 0.0
        for (c in found) {
            if (c.style == LabelStyle.STREET) {
                val same = streets.getOrPut(c.text) { mutableListOf() }
                if (same.any { streetLabelsTooClose(it.x, it.y, c.x, c.y, world, density) }) continue
                val boxes = boxes(c, x0, y0, world)
                if (boxes.any { taken.collides(it) }) continue
                for (b in boxes) taken.add(b)
                same += c
            } else {
                // Neighbouring tiles repeat the names near their shared edge.
                if (c.style != LabelStyle.NUMBER && !names.add("${c.style} ${c.text}")) continue
                val boxes = boxes(c, x0, y0, world)
                if (boxes.any { taken.collides(it) }) {
                    names -= "${c.style} ${c.text}"
                    continue
                }
                for (b in boxes) taken.add(b)
            }
            placed += MapLabel(c.text, c.style, c.x, c.y, c.angle)
        }
        return placed
    }

    /** The room a name needs. A slanted one is covered by a row of small squares. */
    private fun boxes(c: Candidate, x0: Double, y0: Double, world: Double): List<RectF> {
        val x = (MapState.wrap(c.x - x0) * world).toFloat()
        val y = ((c.y - y0) * world).toFloat()
        val gap = c.style.gapDp * density / 2
        val half = pens[c.style].textSize * 0.6f + gap
        if (c.angle == 0f) return listOf(RectF(x - c.width / 2 - gap, y - half, x + c.width / 2 + gap, y + half))
        val steps = (c.width / half).toInt().coerceAtLeast(1)
        val a = c.angle * PI / 180
        return (0..steps).map {
            val d = c.width * (it.toFloat() / steps - 0.5f)
            val px = x + (cos(a) * d).toFloat()
            val py = y + (sin(a) * d).toFloat()
            RectF(px - half, py - half, px + half, py + half)
        }
    }

    private fun name(f: Feature) = f.text("name:$language") ?: f.text("name:latin") ?: f.text("name")

    /** The part of [tile] that [view] covers, in tile units. */
    private class Area(tile: TileKey, view: List<TileKey>) {
        private var x0 = Double.MAX_VALUE
        private var y0 = Double.MAX_VALUE
        private var x1 = -Double.MAX_VALUE
        private var y1 = -Double.MAX_VALUE

        init {
            for (v in view) {
                val dz = v.z - tile.z
                if (dz < 0 || dz >= 30) continue
                val n = 1 shl dz
                if (v.x / n != tile.x || v.y / n != tile.y) continue
                val unit = VectorTile.EXTENT.toDouble() / n
                val x = (v.x - tile.x * n) * unit
                val y = (v.y - tile.y * n) * unit
                x0 = minOf(x0, x)
                y0 = minOf(y0, y)
                x1 = maxOf(x1, x + unit)
                y1 = maxOf(y1, y + unit)
            }
        }

        fun has(x: Double, y: Double) = x in x0..x1 && y in y0..y1
        fun touches(f: Feature) = f.maxX >= x0 && f.minX <= x1 && f.maxY >= y0 && f.minY <= y1
    }

    private fun collect(key: TileKey, tile: VectorTile, area: Area, zoom: Double, world: Double, out: MutableList<Candidate>) {
        val n = (1 shl key.z.coerceIn(0, 29)).toDouble()
        fun wx(units: Double) = (key.x + units / VectorTile.EXTENT) / n
        fun wy(units: Double) = (key.y + units / VectorTile.EXTENT) / n
        fun point(f: Feature, text: String, style: LabelStyle, rank: Int) {
            if (f.points.size < 2 || !area.has(f.points[0].toDouble(), f.points[1].toDouble())) return
            val shown = if (style.spaced) text.uppercase() else text
            out += Candidate(shown, style, rank, wx(f.points[0].toDouble()), wy(f.points[1].toDouble()), 0f, pens[style].measureText(shown))
        }

        for (f in tile["place"]) {
            val rank = f.number("rank") ?: 99
            val (style, order) = when (f.kind) {
                "country" -> if (zoom < 6.5) LabelStyle.COUNTRY to 0 else continue
                "city" -> if (zoom in 4.0..14.0 && rank <= zoom * 1.7) LabelStyle.CITY to 100 else continue
                "town" -> if (zoom in 9.0..15.0) LabelStyle.TOWN to 200 else continue
                "village" -> if (zoom in 11.0..16.0) LabelStyle.VILLAGE to 300 else continue
                "suburb" -> if (zoom in 12.0..16.0) LabelStyle.DISTRICT to 400 else continue
                "quarter", "neighbourhood" -> if (zoom in 14.0..16.5) LabelStyle.DISTRICT to 500 else continue
                "hamlet", "isolated_dwelling" -> if (zoom >= 13.5) LabelStyle.VILLAGE to 600 else continue
                else -> continue
            }
            point(f, name(f) ?: continue, style, order + rank.coerceIn(0, 99))
        }
        for (f in tile["water_name"]) {
            val from = when (f.kind) {
                "ocean" -> 1.0
                "sea" -> 4.0
                "bay", "strait" -> 8.0
                // The deepest tiles name every fountain and garden pond.
                else -> if (key.z < 14) 11.0 else continue
            }
            if (zoom < from || f.type != Feature.POINT) continue
            point(f, name(f) ?: continue, LabelStyle.WATER, 450)
        }
        if (zoom >= 14) for (f in tile["transportation_name"]) {
            val (from, order) = STREETS[f.kind] ?: continue
            if (zoom < from || f.type != Feature.LINE) continue
            if (!area.touches(f) || f.kind == "path" && f.sub != "pedestrian") continue
            street(f, name(f) ?: continue, order, area, world / n / VectorTile.EXTENT, ::wx, ::wy, out)
        }
        if (zoom >= 18) for (f in tile["housenumber"]) point(f, f.text("housenumber") ?: continue, LabelStyle.NUMBER, 900)
    }

    /** Puts a name on every stretch of the street that is long and straight enough to carry it, a good way apart. */
    private fun street(f: Feature, text: String, rank: Int, area: Area, px: Double, wx: (Double) -> Double, wy: (Double) -> Double, out: MutableList<Candidate>) {
        if (px <= 0.0) return
        val width = pens[LabelStyle.STREET].measureText(text)
        val need = width / px
        // Fast bounding-box reject skips short residential segments without allocating distance arrays.
        if (hypot((f.maxX - f.minX).toDouble(), (f.maxY - f.minY).toDouble()) < need * 0.9) return
        for (part in f.parts.indices) {
            val from = f.parts[part]
            val count = f.end(part) - from
            if (count < 2) continue
            val along = DoubleArray(count)
            for (i in 1 until count) {
                along[i] = along[i - 1] + hypot(f.points[(from + i) * 2] - f.points[(from + i - 1) * 2].toDouble(), f.points[(from + i) * 2 + 1] - f.points[(from + i - 1) * 2 + 1].toDouble())
            }
            val total = along.last()
            if (total < need * 1.15) continue
            fun at(d: Double): Pair<Double, Double> {
                var i = 1
                while (i < count - 1 && along[i] < d) i++
                val t = ((d - along[i - 1]) / (along[i] - along[i - 1]).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
                val a = (from + i - 1) * 2
                val b = (from + i) * 2
                return f.points[a] + (f.points[b] - f.points[a]) * t to f.points[a + 1] + (f.points[b + 1] - f.points[a + 1]) * t
            }
            val spots = (total * px / (160 * density)).toInt().coerceIn(1, 200) * 2 - 1
            for (i in 0 until spots) {
                val middle = total * (i + 1) / (spots + 1)
                if (middle < need / 2 || middle > total - need / 2) continue
                val (mx, my) = at(middle)
                if (!area.has(mx, my)) continue
                val (ax, ay) = at(middle - need / 2)
                val (bx, by) = at(middle + need / 2)
                if (hypot(bx - ax, by - ay) < need * 0.985) continue
                var angle = (atan2(by - ay, bx - ax) * 180 / PI).toFloat()
                if (angle > 90) angle -= 180 else if (angle < -90) angle += 180
                out += Candidate(text, LabelStyle.STREET, rank, wx((ax + bx) / 2), wy((ay + by) / 2), if (abs(angle) < 0.5f) 0f else angle, width)
            }
        }
    }

    private companion object {
        /** From which zoom each kind of street is named, and which goes first. */
        val STREETS = mapOf(
            "motorway" to (14.0 to 700), "trunk" to (14.0 to 700), "primary" to (14.0 to 710), "secondary" to (14.5 to 720),
            "tertiary" to (15.0 to 730), "minor" to (15.5 to 740), "path" to (17.0 to 750), "service" to (17.5 to 760),
        )
    }
}

private const val FADE_NS = 220_000_000f

fun DrawScope.drawLabels(state: MapState, labels: List<MapLabel>, pens: LabelPens, palette: Palette, now: Long) = drawIntoCanvas { canvas ->
    val c = canvas.nativeCanvas
    val margin = 160 * density
    for (l in labels) {
        val o = state.toScreen(l.x, l.y)
        if (o.x < -margin || o.y < -margin || o.x > size.width + margin || o.y > size.height + margin) continue
        if (l.shownAt == 0L) l.shownAt = now
        val alpha = ((now - l.shownAt) / FADE_NS).coerceIn(0f, 1f)
        val pen = pens[l.style]
        val y = o.y - (pen.ascent() + pen.descent()) / 2
        if (l.angle != 0f) {
            c.save()
            c.rotate(l.angle, o.x, o.y)
        }
        pen.style = Paint.Style.STROKE
        pen.color = palette.halo
        pen.alpha = (pen.alpha * alpha).toInt()
        c.drawText(l.text, o.x, y, pen)
        pen.style = Paint.Style.FILL
        pen.color = when (l.style) {
            LabelStyle.WATER -> palette.waterInk
            LabelStyle.CITY, LabelStyle.TOWN, LabelStyle.COUNTRY -> palette.ink
            else -> palette.softInk
        }
        pen.alpha = (pen.alpha * alpha).toInt()
        c.drawText(l.text, o.x, y, pen)
        if (l.angle != 0f) c.restore()
    }
}

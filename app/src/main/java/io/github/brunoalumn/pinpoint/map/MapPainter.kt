package io.github.brunoalumn.pinpoint.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap

/** The colours of a drawn map. Few and quiet, so whatever Pinpoint puts on top stands out. */
enum class Palette(
    val ground: Int,
    val water: Int,
    val green: Int,
    val wood: Int,
    val sand: Int,
    val built: Int,
    val building: Int,
    val road: Int,
    val casing: Int,
    val major: Int,
    val majorCasing: Int,
    val path: Int,
    val rail: Int,
    val border: Int,
    val ink: Int,
    val softInk: Int,
    val waterInk: Int,
    val halo: Int,
) {
    LIGHT(
        ground = 0xFFF4F3EF.toInt(), water = 0xFFB9DDF0.toInt(), green = 0xFFDCEDD0.toInt(), wood = 0xFFD2E6C6.toInt(),
        sand = 0xFFF5EED6.toInt(), built = 0xFFEEECE7.toInt(), building = 0xFFE6E3DC.toInt(),
        road = 0xFFFFFFFF.toInt(), casing = 0xFFE2DFD8.toInt(), major = 0xFFFFE9B3.toInt(), majorCasing = 0xFFF0D08A.toInt(),
        path = 0xFFD9D4CA.toInt(), rail = 0xFFD3D0CA.toInt(), border = 0xFFB9B4C4.toInt(),
        ink = 0xFF3A3F4A.toInt(), softInk = 0xFF7C828E.toInt(), waterInk = 0xFF5B93B5.toInt(), halo = 0xE6FFFFFF.toInt(),
    ),
    DARK(
        ground = 0xFF15181D.toInt(), water = 0xFF11344D.toInt(), green = 0xFF1B2C22.toInt(), wood = 0xFF1A2E22.toInt(),
        sand = 0xFF24231E.toInt(), built = 0xFF181B21.toInt(), building = 0xFF1F232B.toInt(),
        road = 0xFF31353E.toInt(), casing = 0xFF121417.toInt(), major = 0xFF4A4B4E.toInt(), majorCasing = 0xFF121417.toInt(),
        path = 0xFF2F333B.toInt(), rail = 0xFF2C3038.toInt(), border = 0xFF50566A.toInt(),
        ink = 0xFFDDE1E9.toInt(), softInk = 0xFF8D95A5.toInt(), waterInk = 0xFF5F93B4.toInt(), halo = 0xD915181D.toInt(),
    ),
}

/** Draws one square of the map, at display level [level], out of the vector [tile] that covers it. */
class MapPainter(private val palette: Palette, private val tile: VectorTile, private val key: TileKey) {
    private val level = key.z
    private val zoomedIn = 1 shl (key.z - key.data.z).coerceIn(0, 20)
    private val scale = SIZE.toFloat() * zoomedIn / VectorTile.EXTENT
    private val dx = -(key.x - key.data.x * zoomedIn).toFloat() * SIZE
    private val dy = -(key.y - key.data.y * zoomedIn).toFloat() * SIZE

    // Single reusable native Path eliminates thousands of JNI Path allocations per dense tile.
    private val tmpPath = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun paint(): Bitmap {
        val bitmap = createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.drawColor(palette.ground)
        bitmap.setHasAlpha(false)

        val landuse = tile["landuse"]
        val landcover = tile["landcover"]
        c.areas(landuse, palette.built) { it.kind == "residential" || it.kind == "suburb" }
        c.areas(landcover, palette.wood) { it.kind == "wood" }
        // Private gardens and road verges are only noise.
        c.areas(landcover, palette.green) { it.kind == "grass" && it.sub != "garden" && (it.sub != "grass" || level >= 16) }
        c.areas(landcover, palette.sand) { it.kind == "sand" }
        c.areas(landuse, palette.green) { it.kind in GREEN_USE }
        if (level in 7..12) c.areas(tile["park"], palette.green) { it.kind == "national_park" }
        c.areas(tile["water"], palette.water) { it.brunnel != "tunnel" && (it.kind != "swimming_pool" || level >= 17) }
        if (level >= 8) c.lines(tile["waterway"], palette.water, if (level < 13) 1f else 1.8f) {
            it.brunnel != "tunnel" && (it.kind == "river" || it.kind == "canal" || level >= 15)
        }
        val aeroway = tile["aeroway"]
        c.areas(aeroway, palette.built)
        c.lines(aeroway, palette.road, width(AIR)) { it.kind == "runway" || it.kind == "taxiway" }
        if (level >= 15) c.areas(tile["building"], palette.building)
        roads(c)
        val boundary = tile["boundary"]
        c.lines(boundary, palette.border, 1.1f) { it.number("admin_level") == 2 && it.number("maritime") != 1 }
        if (level in 5..9) c.lines(boundary, palette.border, 0.7f, BORDER_DASH) {
            it.number("admin_level") == 4 && it.number("maritime") != 1
        }
        return bitmap
    }

    private fun roads(c: Canvas) {
        val transport = tile["transportation"]
        if (transport.isEmpty()) return
        c.areas(transport, palette.road) { it.sub == "pedestrian" }
        if (level >= 13) {
            c.lines(transport, palette.rail, if (level < 16) 1f else 1.6f) {
                it.kind == "rail" && it.brunnel != "tunnel" && (it.text("service") == null || level >= 16)
            }
        }
        if (level >= 16) {
            c.lines(transport, palette.path, width(PATH), PATH_DASH) {
                it.kind == "path" && it.brunnel != "tunnel"
            }
        }

        // Single-pass rank bucketing avoids 14+ repeated list filter passes per tile.
        val openBuckets = arrayOfNulls<ArrayList<Feature>>(RANKS.size)
        val bridgeBuckets = if (level >= 13) arrayOfNulls<ArrayList<Feature>>(RANKS.size) else null
        for (f in transport) {
            if (f.type != Feature.LINE || f.brunnel == "tunnel") continue
            val idx = KIND_TO_RANK[f.kind] ?: continue
            if (level < RANKS[idx].from) continue
            (openBuckets[idx] ?: ArrayList<Feature>().also { openBuckets[idx] = it }).add(f)
            if (bridgeBuckets != null && f.brunnel == "bridge") {
                (bridgeBuckets[idx] ?: ArrayList<Feature>().also { bridgeBuckets[idx] = it }).add(f)
            }
        }
        c.streets(openBuckets)
        // Bridges go over whatever they cross.
        if (bridgeBuckets != null) c.streets(bridgeBuckets)
    }

    private fun Canvas.streets(buckets: Array<ArrayList<Feature>?>) {
        if (level >= 12) {
            val extraCasing = if (level < 15) 1f else 1.6f
            for (i in RANKS.indices) {
                val list = buckets[i] ?: continue
                val rank = RANKS[i]
                lines(list, if (rank.major) palette.majorCasing else palette.casing, width(rank.widths) + extraCasing)
            }
        }
        for (i in RANKS.indices) {
            val list = buckets[i] ?: continue
            val rank = RANKS[i]
            lines(list, if (rank.major) palette.major else if (level < 12) palette.casing else palette.road, width(rank.widths))
        }
    }

    private inline fun Canvas.areas(features: List<Feature>, color: Int, accept: (Feature) -> Boolean = { true }) {
        fill.color = color
        for (f in features) {
            if (f.type == Feature.AREA && accept(f) && visible(f, 2f)) {
                drawPath(fillPath(f, close = true), fill)
            }
        }
    }

    private inline fun Canvas.lines(
        features: List<Feature>,
        color: Int,
        widthDp: Float,
        dash: DashPathEffect? = null,
        accept: (Feature) -> Boolean = { true },
    ) {
        if (widthDp <= 0f) return
        val widthPx = widthDp * DP
        stroke.color = color
        stroke.strokeWidth = widthPx
        stroke.strokeCap = if (dash == null) Paint.Cap.ROUND else Paint.Cap.BUTT
        stroke.pathEffect = dash
        for (f in features) {
            if (f.type == Feature.LINE && accept(f) && visible(f, widthPx)) {
                drawPath(fillPath(f, close = false), stroke)
            }
        }
    }

    private fun visible(f: Feature, margin: Float) =
        f.maxX * scale + dx > -margin && f.minX * scale + dx < SIZE + margin && f.maxY * scale + dy > -margin && f.minY * scale + dy < SIZE + margin

    private fun fillPath(f: Feature, close: Boolean): Path {
        tmpPath.rewind()
        for (part in f.parts.indices) {
            val start = f.parts[part]
            val stop = f.end(part)
            for (i in start until stop) {
                val x = f.points[i * 2] * scale + dx
                val y = f.points[i * 2 + 1] * scale + dy
                if (i == start) tmpPath.moveTo(x, y) else tmpPath.lineTo(x, y)
            }
            if (close) tmpPath.close()
        }
        return tmpPath
    }

    /** Interpolates a width in dp between the levels it is given for. */
    private fun width(stops: List<Pair<Int, Float>>): Float {
        if (level <= stops.first().first) return stops.first().second
        val next = stops.indexOfFirst { it.first >= level }
        if (next < 0) return stops.last().second
        val (z0, w0) = stops[next - 1]
        val (z1, w1) = stops[next]
        return w0 + (w1 - w0) * (level - z0) / (z1 - z0)
    }

    private class Rank(val kinds: Set<String>, val from: Int, val major: Boolean, val widths: List<Pair<Int, Float>>)

    companion object {
        /** Pixels along one side of a painted square, and how many of them make a dp on screen. */
        const val SIZE = 512
        const val TILE_DP = 192.0
        private const val DP = (SIZE / TILE_DP).toFloat()

        private val BORDER_DASH = DashPathEffect(floatArrayOf(3f * DP, 3f * DP), 0f)
        private val PATH_DASH = DashPathEffect(floatArrayOf(4f * DP, 3f * DP), 0f)

        private val GREEN_USE = setOf("pitch", "cemetery", "playground", "zoo", "stadium", "track")
        private val AIR = listOf(10 to 1f, 13 to 5f, 16 to 24f, 19 to 90f)
        private val PATH = listOf(16 to 1f, 19 to 2.4f)

        /** Drawn in this order, so the bigger road wins at a junction. */
        private val RANKS = listOf(
            Rank(setOf("service", "track"), 16, false, listOf(16 to 1.6f, 17 to 3f, 19 to 9f)),
            Rank(setOf("minor", "busway", "raceway"), 14, false, listOf(14 to 1.2f, 15 to 2.6f, 16 to 4.6f, 17 to 8f, 19 to 20f)),
            Rank(setOf("tertiary"), 12, false, listOf(12 to .8f, 14 to 2.2f, 15 to 4f, 17 to 10f, 19 to 23f)),
            Rank(setOf("secondary"), 11, false, listOf(11 to .7f, 13 to 1.8f, 15 to 5f, 17 to 11f, 19 to 25f)),
            Rank(setOf("primary"), 9, false, listOf(9 to .7f, 12 to 1.6f, 15 to 6f, 17 to 13f, 19 to 28f)),
            Rank(setOf("trunk"), 7, true, listOf(7 to .8f, 12 to 2f, 15 to 6f, 17 to 13f, 19 to 28f)),
            Rank(setOf("motorway"), 6, true, listOf(6 to .8f, 12 to 2.4f, 15 to 7f, 17 to 14f, 19 to 30f)),
        )

        private val KIND_TO_RANK: Map<String, Int> = buildMap {
            RANKS.forEachIndexed { idx, rank ->
                for (k in rank.kinds) put(k, idx)
            }
        }
    }
}

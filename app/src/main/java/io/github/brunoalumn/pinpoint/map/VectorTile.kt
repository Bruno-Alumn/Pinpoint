package io.github.brunoalumn.pinpoint.map

/** One shape of a vector tile, in tile units from 0 to [VectorTile.EXTENT]. */
class Feature(
    val type: Int,
    /** x and y in turn. */
    val points: ShortArray,
    /** Where each ring or line begins in [points], counted in points. */
    val parts: IntArray,
    private val tags: Map<String, Any>,
) {
    val kind: String = tags["class"] as? String ?: ""
    val sub: String = tags["subclass"] as? String ?: ""
    val brunnel: String = tags["brunnel"] as? String ?: ""

    var minX = Short.MAX_VALUE.toInt(); private set
    var minY = Short.MAX_VALUE.toInt(); private set
    var maxX = Short.MIN_VALUE.toInt(); private set
    var maxY = Short.MIN_VALUE.toInt(); private set

    init {
        for (i in points.indices step 2) {
            val x = points[i].toInt()
            val y = points[i + 1].toInt()
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
    }

    fun text(key: String): String? = (tags[key] as? String)?.takeIf { it.isNotBlank() }
    fun number(key: String): Int? = (tags[key] as? Number)?.toInt()

    /** The end of part [i] in [points], counted in points. */
    fun end(i: Int): Int = if (i + 1 < parts.size) parts[i + 1] else points.size / 2

    companion object {
        const val POINT = 1
        const val LINE = 2
        const val AREA = 3
    }
}

/** A decoded Mapbox Vector Tile, holding only the layers Pinpoint draws. */
class VectorTile(private val layers: Map<String, List<Feature>>) {
    /** A rough size in memory, for the cache. */
    val weightKb: Int = layers.values.sumOf { l -> l.sumOf { it.points.size * 2 + 120 } } / 1024 + 1

    operator fun get(layer: String): List<Feature> = layers[layer].orEmpty()

    companion object {
        const val EXTENT = 4096
        private const val MAX_FEATURE_POINTS = 131_072

        private val WANTED = setOf(
            "landcover", "landuse", "park", "water", "waterway", "aeroway", "building", "transportation",
            "boundary", "place", "water_name", "transportation_name", "housenumber",
        )

        /** What is read of a shape. Tiles carry its name in dozens of languages, and most of the time went into those. */
        private val TAGS = setOf("class", "subclass", "brunnel", "admin_level", "maritime", "rank", "service", "housenumber", "name", "name:latin")

        /**
         * Lightweight structural check that verifies MVT protobuf framing and layer headers without
         * allocating feature geometries or strings (used when bulk-caching offline vector tiles).
         */
        fun isValid(bytes: ByteArray): Boolean {
            if (bytes.isEmpty()) return false
            return try {
                val tile = Proto(bytes, 0, bytes.size)
                var sawLayer = false
                while (tile.next()) {
                    if (tile.field == 3) {
                        val layer = tile.sub()
                        var hasName = false
                        while (layer.next()) {
                            if (layer.field == 1 && layer.length > 0) hasName = true
                        }
                        if (!hasName) return false
                        sawLayer = true
                    }
                }
                sawLayer
            } catch (_: IndexOutOfBoundsException) {
                false
            }
        }

        /** Throws [IllegalArgumentException] when [bytes] are not a vector tile. */
        fun decode(bytes: ByteArray, language: String = "en"): VectorTile = try {
            val layers = HashMap<String, List<Feature>>()
            val tile = Proto(bytes, 0, bytes.size)
            while (tile.next()) if (tile.field == 3) layer(tile.sub(), "name:$language")?.let { (name, features) -> layers[name] = features }
            VectorTile(layers)
        } catch (e: IndexOutOfBoundsException) {
            throw IllegalArgumentException("Broken vector tile", e)
        }

        private fun layer(p: Proto, localName: String): Pair<String, List<Feature>>? {
            var name = ""
            var extent = EXTENT
            val keys = ArrayList<String>()
            val values = ArrayList<Any>()
            val raw = ArrayList<Proto>()
            while (p.next()) when (p.field) {
                1 -> {
                    name = p.string()
                    if (name !in WANTED) return null
                }
                2 -> raw += p.sub()
                3 -> keys += p.string()
                4 -> values += value(p.sub())
                5 -> extent = p.varint.toInt()
            }
            if (name !in WANTED) return null
            val wanted = BooleanArray(keys.size) { keys[it] in TAGS || keys[it] == localName }
            return name to raw.mapNotNull { feature(it, keys, wanted, values, EXTENT.toDouble() / extent.coerceAtLeast(1)) }
        }

        private fun value(p: Proto): Any {
            var v: Any = ""
            while (p.next()) v = when (p.field) {
                1 -> p.string()
                2 -> Float.fromBits(p.varint.toInt())
                3 -> Double.fromBits(p.varint)
                6 -> unzigzag(p.varint)
                7 -> p.varint != 0L
                else -> p.varint
            }
            return v
        }

        private fun feature(p: Proto, keys: List<String>, wanted: BooleanArray, values: List<Any>, scale: Double): Feature? {
            var type = 0
            val tags = HashMap<String, Any>(8)
            var geometry: Proto? = null
            while (p.next()) when (p.field) {
                2 -> p.sub().let {
                    while (it.more) {
                        val k = it.read().toInt()
                        if (!it.more) throw IndexOutOfBoundsException()
                        val v = it.read().toInt()
                        if (k in wanted.indices && wanted[k] && v in values.indices) {
                            tags[keys[k]] = values[v]
                        }
                    }
                }
                3 -> type = p.varint.toInt()
                4 -> geometry = p.sub()
            }
            val g = geometry ?: return null
            var points = ShortArray(32)
            var used = 0
            var parts = IntArray(2)
            var partCount = 0
            var x = 0
            var y = 0
            while (g.more) {
                val command = g.read().toInt()
                val id = command and 7
                val count = command ushr 3
                when (id) {
                    1, 2 -> {
                        // Each MoveTo/LineTo point requires at least two varint bytes (dx, dy).
                        if (count > g.remaining / 2 || (used / 2) + count > MAX_FEATURE_POINTS) {
                            throw IndexOutOfBoundsException()
                        }
                        repeat(count) {
                            x += unzigzag(g.read()).toInt()
                            y += unzigzag(g.read()).toInt()
                            if (id == 1) {
                                if (partCount == parts.size) parts = parts.copyOf(partCount * 2)
                                parts[partCount++] = used / 2
                            }
                            if (used + 2 > points.size) points = points.copyOf(points.size * 2)
                            points[used++] = short(x * scale)
                            points[used++] = short(y * scale)
                        }
                    }
                    7 -> Unit // ClosePath consumes no parameters.
                    else -> throw IndexOutOfBoundsException()
                }
            }
            if (used == 0 || partCount == 0) return null
            return Feature(type, points.copyOf(used), parts.copyOf(partCount), tags)
        }

        private fun short(v: Double) = v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        private fun unzigzag(v: Long): Long = (v ushr 1) xor -(v and 1)
    }
}

/** Just enough of a protocol buffer reader. Fixed-width values are left in [varint] as raw bits. */
private class Proto(private val b: ByteArray, private var at: Int, private val end: Int) {
    var field = 0; private set
    var varint = 0L; private set
    private var start = 0
    private var stop = 0

    val more: Boolean get() = at < end
    val remaining: Int get() = (end - at).coerceAtLeast(0)
    val length: Int get() = (stop - start).coerceAtLeast(0)

    fun next(): Boolean {
        if (at >= end) return false
        val key = read().toInt()
        field = key ushr 3
        when (key and 7) {
            0 -> varint = read()
            1 -> varint = fixed(8)
            2 -> {
                val raw = read()
                if (raw < 0L || raw > (end - at).toLong()) throw IndexOutOfBoundsException()
                val n = raw.toInt()
                start = at
                stop = at + n
                at = stop
            }
            5 -> varint = fixed(4)
            else -> throw IndexOutOfBoundsException()
        }
        return true
    }

    fun read(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (at >= end) throw IndexOutOfBoundsException()
            val c = b[at++].toInt()
            result = result or ((c and 0x7F).toLong() shl shift)
            if (c >= 0) return result
            shift += 7
        }
        throw IndexOutOfBoundsException()
    }

    private fun fixed(n: Int): Long {
        if (n > end - at) throw IndexOutOfBoundsException()
        var v = 0L
        for (i in 0 until n) v = v or ((b[at++].toLong() and 0xFF) shl (8 * i))
        return v
    }

    fun string() = String(b, start, stop - start, Charsets.UTF_8)
    fun sub() = Proto(b, start, stop)
}

/** The language as the map names it. Older Android versions still use codes that have since been replaced. */
internal fun nameLanguage(code: String): String = when (code) {
    "iw" -> "he"
    "in" -> "id"
    "ji" -> "yi"
    else -> code
}

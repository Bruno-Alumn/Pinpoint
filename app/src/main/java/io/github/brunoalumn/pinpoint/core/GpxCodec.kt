package io.github.brunoalumn.pinpoint.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.io.SequenceInputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory

class GpxException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class GpxDocument(
    val name: String? = null,
    val track: List<RoutePoint> = emptyList(),
    val route: List<RoutePoint> = emptyList(),
    val waypoints: List<RoutePoint> = emptyList(),
) {
    /** The richest line in the file: a recorded track, then a planned route, then loose waypoints. */
    val path: List<RoutePoint>
        get() = track.takeIf { it.size > 1 } ?: route.takeIf { it.size > 1 } ?: waypoints.ifEmpty { route.ifEmpty { track } }

    val isTrack: Boolean get() = track.size > 1
}

object GpxCodec {
    private const val MAX_BYTES = 32 * 1024 * 1024

    /** JSON is read as a whole, which takes many times its size in memory. */
    private const val MAX_JSON_BYTES = 10 * 1024 * 1024
    internal const val MAX_POINTS = 200_000
    internal const val MAX_XML_DEPTH = 64
    internal const val MAX_JSON_DEPTH = 64
    private const val MAX_TEXT_CHARS = 1_024
    private const val SNIFF_LIMIT = 4_096

    private val JSON = Json { ignoreUnknownKeys = true; isLenient = false }
    private val GEOJSON_TYPES = setOf(
        "FeatureCollection",
        "Feature",
        "LineString",
        "MultiLineString",
        "Point",
        "MultiPoint",
        "GeometryCollection",
    )
    private val GEOJSON_TYPE_HINT = Regex(
        """"type"\s*:\s*"(?:FeatureCollection|Feature|LineString|MultiLineString|Point|MultiPoint|GeometryCollection)"""",
    )
    private val BACKUP_HINT = Regex(""""format"\s*:\s*"pinpoint-backup"""")

    private enum class Format { GPX, KML, GEOJSON, ANY }

    fun parse(input: InputStream): GpxDocument = parseXmlStream(BoundedInputStream(input, MAX_BYTES), Format.GPX, null)

    fun parse(text: String): GpxDocument = parse(text.toByteArray(StandardCharsets.UTF_8))

    fun parse(bytes: ByteArray): GpxDocument {
        if (bytes.size > MAX_BYTES) throw GpxException("This GPX file is larger than 32 MB.")
        return parseXmlStream(ByteArrayInputStream(bytes), Format.GPX, null)
    }

    fun parseKml(input: InputStream): GpxDocument = parseXmlStream(BoundedInputStream(input, MAX_BYTES), Format.KML, null)

    fun parseKml(text: String): GpxDocument = parseKml(text.toByteArray(StandardCharsets.UTF_8))

    fun parseKml(bytes: ByteArray): GpxDocument {
        if (bytes.size > MAX_BYTES) throw GpxException("This KML file is larger than 32 MB.")
        return parseXmlStream(ByteArrayInputStream(bytes), Format.KML, null)
    }

    fun parseGeoJson(input: InputStream, hintName: String? = null): GpxDocument =
        parseGeoJsonStream(BoundedInputStream(input, MAX_BYTES), hintName)

    fun parseGeoJson(text: String, hintName: String? = null): GpxDocument =
        parseGeoJson(text.toByteArray(StandardCharsets.UTF_8), hintName)

    fun parseGeoJson(bytes: ByteArray, hintName: String? = null): GpxDocument {
        return parseGeoJsonStream(ByteArrayInputStream(bytes), hintName)
    }

    /** Fast non-throwing heuristic for distinguishing GeoJSON route files from Pinpoint backups. */
    fun isGeoJson(raw: String): Boolean {
        val trimmed = raw.removePrefix("\uFEFF").trimStart()
        if (!trimmed.startsWith("{")) return false
        if (BACKUP_HINT.containsMatchIn(trimmed)) return false
        return GEOJSON_TYPE_HINT.containsMatchIn(trimmed)
    }

    /** Parses a GPX, KML, or GeoJSON route file, falling back to [hintName] if the file carries no title. */
    fun parseRouteFile(input: InputStream, hintName: String? = null): GpxDocument {
        val bounded = BoundedInputStream(input, MAX_BYTES)
        val (charset, clean) = try {
            detectCharsetAndStripBom(bounded)
        } catch (e: TooLargeException) {
            throw GpxException("This file is larger than 32 MB.", e)
        } catch (e: IOException) {
            throw GpxException("This file could not be read.", e)
        }
        val (firstNonWs, replay) = try {
            sniffFirstNonWhitespace(clean, charset)
        } catch (e: TooLargeException) {
            throw GpxException("This file is larger than 32 MB.", e)
        } catch (e: IOException) {
            throw GpxException("This file could not be read.", e)
        }
        return if (firstNonWs == '{'.code || firstNonWs == '['.code) {
            parseGeoJsonStream(replay, hintName, charset)
        } else {
            parseXmlStream(replay, Format.ANY, hintName, charset)
        }
    }

    fun parseRouteFile(text: String, hintName: String? = null): GpxDocument =
        parseRouteFile(text.toByteArray(StandardCharsets.UTF_8), hintName)

    fun parseRouteFile(bytes: ByteArray, hintName: String? = null): GpxDocument {
        if (bytes.size > MAX_BYTES) throw GpxException("This file is larger than 32 MB.")
        return parseRouteFile(ByteArrayInputStream(bytes), hintName)
    }

    private fun sniffFirstNonWhitespace(input: InputStream, charset: Charset): Pair<Int, InputStream> {
        val isUtf16 = charset == StandardCharsets.UTF_16LE || charset == StandardCharsets.UTF_16BE
        val maxBytes = if (isUtf16) SNIFF_LIMIT * 2 else SNIFF_LIMIT
        val buf = ByteArray(maxBytes)
        var count = 0
        var first = -1
        if (isUtf16) {
            while (count + 1 < maxBytes) {
                val b0 = input.read()
                if (b0 < 0) break
                buf[count++] = b0.toByte()
                val b1 = input.read()
                if (b1 < 0) break
                buf[count++] = b1.toByte()
                val ch = if (charset == StandardCharsets.UTF_16LE) (b1 shl 8) or b0 else (b0 shl 8) or b1
                if (ch != ' '.code && ch != '\t'.code && ch != '\r'.code && ch != '\n'.code) {
                    first = ch
                    break
                }
            }
        } else {
            while (count < maxBytes) {
                val b = input.read()
                if (b < 0) break
                buf[count++] = b.toByte()
                if (b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) {
                    first = b
                    break
                }
            }
        }
        val replay = if (count == 0) input else SequenceInputStream(ByteArrayInputStream(buf, 0, count), input)
        return first to replay
    }

    private fun parseGeoJsonStream(stream: InputStream, hintName: String?, presetCharset: Charset? = null): GpxDocument {
        val raw = try {
            val (charset, clean) = if (presetCharset != null) presetCharset to stream else detectCharsetAndStripBom(stream)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            while (true) {
                val n = clean.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_JSON_BYTES) throw GpxException("This GeoJSON file is larger than 10 MB.")
            }
            out.toString(charset.name())
        } catch (e: TooLargeException) {
            throw GpxException("This GeoJSON file is larger than 10 MB.", e)
        } catch (e: IOException) {
            throw GpxException("This file could not be read.", e)
        }
        if (!checkJsonDepth(raw, MAX_JSON_DEPTH)) {
            throw GpxException("This file is nested too deeply.")
        }
        val root = try {
            JSON.parseToJsonElement(raw)
        } catch (e: SerializationException) {
            throw GpxException("This file is not valid GeoJSON.", e)
        } catch (e: IllegalArgumentException) {
            throw GpxException("This file is not valid GeoJSON.", e)
        }
        val obj = root as? JsonObject ?: throw GpxException("This file is not valid GeoJSON.")
        val rootType = (obj["type"] as? JsonPrimitive)?.contentOrNull
        if (rootType !in GEOJSON_TYPES) throw GpxException("This file is not valid GeoJSON.")

        val collector = GeoJsonCollector()
        try {
            collector.visit(obj, inheritedName = null, depth = 0)
        } catch (e: TooManyPointsException) {
            throw GpxException("This file has too many points.", e)
        } catch (e: TooDeepException) {
            throw GpxException("This file is nested too deeply.", e)
        }
        val doc = collector.document(cleanHint(hintName))
        if (doc.path.isEmpty()) throw GpxException("This GeoJSON file has no points.")
        return doc
    }

    private class GeoJsonCollector {
        private var documentName: String? = null
        private var trackName: String? = null
        private val track = ArrayList<RoutePoint>()
        private val waypoints = ArrayList<RoutePoint>()
        private var totalPoints = 0

        fun document(fallbackName: String?): GpxDocument =
            GpxDocument(trackName ?: documentName ?: fallbackName, track, emptyList(), waypoints)

        fun visit(obj: JsonObject, inheritedName: String?, depth: Int) {
            if (depth > MAX_JSON_DEPTH) throw TooDeepException()
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: return
            val ownName = extractTitle(obj)
            when (type) {
                "FeatureCollection" -> {
                    if (ownName != null && documentName == null) documentName = ownName
                    val features = obj["features"] as? JsonArray ?: return
                    for (el in features) {
                        val f = el as? JsonObject ?: continue
                        visit(f, ownName ?: inheritedName, depth + 1)
                    }
                }
                "Feature" -> {
                    val propName = (obj["properties"] as? JsonObject)?.let(::extractTitle) ?: ownName ?: inheritedName
                    // The name of one place in a collection is not that of the route.
                    if (propName != null && documentName == null && depth == 0) documentName = propName
                    val geom = obj["geometry"] as? JsonObject ?: return
                    visit(geom, propName, depth + 1)
                }
                "GeometryCollection" -> {
                    val geoms = obj["geometries"] as? JsonArray ?: return
                    for (el in geoms) {
                        val g = el as? JsonObject ?: continue
                        visit(g, ownName ?: inheritedName, depth + 1)
                    }
                }
                "LineString" -> {
                    val label = ownName ?: inheritedName
                    val coords = obj["coordinates"] as? JsonArray ?: return
                    var added = false
                    for (el in coords) {
                        parsePosition(el)?.let {
                            countPoint()
                            track += it
                            added = true
                        }
                    }
                    if (added && label != null && trackName == null) trackName = label
                }
                "MultiLineString" -> {
                    val label = ownName ?: inheritedName
                    val lines = obj["coordinates"] as? JsonArray ?: return
                    var added = false
                    for (lineEl in lines) {
                        val line = lineEl as? JsonArray ?: continue
                        for (ptEl in line) {
                            parsePosition(ptEl)?.let {
                                countPoint()
                                track += it
                                added = true
                            }
                        }
                    }
                    if (added && label != null && trackName == null) trackName = label
                }
                "Point" -> {
                    val label = ownName ?: inheritedName
                    parsePosition(obj["coordinates"])?.let {
                        countPoint()
                        waypoints += if (label != null) it.copy(name = label) else it
                    }
                }
                "MultiPoint" -> {
                    val label = ownName ?: inheritedName
                    val pts = obj["coordinates"] as? JsonArray ?: return
                    for (ptEl in pts) {
                        parsePosition(ptEl)?.let {
                            countPoint()
                            waypoints += if (label != null) it.copy(name = label) else it
                        }
                    }
                }
            }
        }

        private fun extractTitle(obj: JsonObject): String? {
            val raw = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: (obj["title"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            return raw?.trim()?.take(80)?.ifEmpty { null }
        }

        private fun parsePosition(el: JsonElement?): RoutePoint? {
            val arr = el as? JsonArray ?: return null
            if (arr.size < 2) return null
            val lon = (arr[0] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
            val lat = (arr[1] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
            if (!Geo.isValid(lat, lon)) return null
            val ele = sanitizeElevation((arr.getOrNull(2) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull)
            return RoutePoint(normZero(lat), normZero(lon), ele)
        }

        private fun countPoint() {
            if (++totalPoints > MAX_POINTS) throw TooManyPointsException()
        }
    }

    /** O(N) iterative nesting depth guard so deeply nested JSON cannot stack-overflow the parser. */
    private fun checkJsonDepth(raw: String, maxDepth: Int): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in raw.indices) {
            val c = raw[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> if (++depth > maxDepth) return false
                '}', ']' -> if (depth > 0) depth--
            }
        }
        return true
    }

    private fun parseXmlStream(
        stream: InputStream,
        format: Format,
        hintName: String?,
        presetCharset: Charset? = null,
    ): GpxDocument {
        val handler = Handler(format)
        try {
            val (charset, cleanStream) = if (presetCharset != null) presetCharset to stream else detectCharsetAndStripBom(stream)
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                setFeatureSafely(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeatureSafely("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeatureSafely("http://xml.org/sax/features/external-general-entities", false)
                setFeatureSafely("http://xml.org/sax/features/external-parameter-entities", false)
                setFeatureSafely("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
            val reader = factory.newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = handler
            // Neither GPX nor KML needs a DTD, and refusing one rules out entity-expansion tricks.
            try {
                reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            } catch (_: SAXException) {
                // Some SAX implementations reject optional properties; DTD features & entityResolver still guard.
            }
            val source = if (charset == StandardCharsets.UTF_8) {
                InputSource(cleanStream)
            } else {
                InputSource(InputStreamReader(cleanStream, charset))
            }
            reader.parse(source)
        } catch (e: TooLargeException) {
            throw GpxException("This ${formatLabel(format)} is larger than 32 MB.", e)
        } catch (e: TooManyPointsException) {
            throw GpxException("This file has too many points.", e)
        } catch (e: TooDeepException) {
            throw GpxException("This file is nested too deeply.", e)
        } catch (e: SAXException) {
            if (e.exception is TooLargeException || e.cause is TooLargeException) {
                throw GpxException("This ${formatLabel(format)} is larger than 32 MB.", e)
            }
            if (e.exception is TooManyPointsException || e.cause is TooManyPointsException) {
                throw GpxException("This file has too many points.", e)
            }
            if (e.exception is TooDeepException || e.cause is TooDeepException) {
                throw GpxException("This file is nested too deeply.", e)
            }
            val msg = when (format) {
                Format.GPX -> "This file is not valid GPX."
                Format.KML -> "This file is not valid KML."
                Format.GEOJSON -> "This file is not valid GeoJSON."
                Format.ANY -> "This file is not valid GPX, KML, or GeoJSON."
            }
            throw GpxException(msg, e)
        } catch (e: IOException) {
            throw GpxException("This file could not be read.", e)
        } catch (e: ParserConfigurationException) {
            throw GpxException("This file could not be read.", e)
        }
        when (format) {
            Format.GPX -> if (!handler.sawGpx) throw GpxException("This file is not GPX.")
            Format.KML -> if (!handler.sawKml) throw GpxException("This file is not KML.")
            Format.GEOJSON -> throw GpxException("This file is not GeoJSON.")
            Format.ANY -> if (!handler.sawGpx && !handler.sawKml) throw GpxException("This file is not GPX, KML, or GeoJSON.")
        }
        val doc = handler.document(cleanHint(hintName))
        if (doc.path.isEmpty()) {
            val msg = when {
                handler.sawKml -> "This KML file has no points."
                else -> "This GPX file has no points."
            }
            throw GpxException(msg)
        }
        return doc
    }

    private fun formatLabel(format: Format): String = when (format) {
        Format.GPX -> "GPX file"
        Format.KML -> "KML file"
        Format.GEOJSON -> "GeoJSON file"
        Format.ANY -> "file"
    }

    private fun detectCharsetAndStripBom(input: InputStream): Pair<Charset, InputStream> {
        val pb = PushbackInputStream(input, 3)
        val bom = ByteArray(3)
        var n = 0
        while (n < 3) {
            val r = pb.read(bom, n, 3 - n)
            if (r < 0) break
            n += r
        }
        val b0 = if (n >= 1) bom[0].toInt() and 0xFF else -1
        val b1 = if (n >= 2) bom[1].toInt() and 0xFF else -1
        val b2 = if (n >= 3) bom[2].toInt() and 0xFF else -1
        return when {
            n >= 3 && b0 == 0xEF && b1 == 0xBB && b2 == 0xBF -> StandardCharsets.UTF_8 to pb
            n >= 2 && b0 == 0xFF && b1 == 0xFE -> {
                if (n == 3) pb.unread(bom, 2, 1)
                StandardCharsets.UTF_16LE to pb
            }
            n >= 2 && b0 == 0xFE && b1 == 0xFF -> {
                if (n == 3) pb.unread(bom, 2, 1)
                StandardCharsets.UTF_16BE to pb
            }
            else -> {
                if (n > 0) pb.unread(bom, 0, n)
                StandardCharsets.UTF_8 to pb
            }
        }
    }

    private fun cleanHint(hintName: String?): String? = hintName
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.replace(Regex("""\.(gpx|kml|geojson|json)$""", RegexOption.IGNORE_CASE), "")
        ?.trim()
        ?.take(80)
        ?.ifEmpty { null }

    private fun SAXParserFactory.setFeatureSafely(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: ParserConfigurationException) {
        } catch (_: SAXException) {
        }
    }

    private class TooLargeException : IOException("GPX file exceeds size limit")
    private class TooManyPointsException : SAXException("File exceeds maximum point count")
    private class TooDeepException : SAXException("File exceeds maximum nesting depth")

    private class BoundedInputStream(input: InputStream, private val maxBytes: Int) : FilterInputStream(input) {
        private var readSoFar = 0

        override fun read(): Int {
            val b = super.read()
            if (b >= 0 && ++readSoFar > maxBytes) throw TooLargeException()
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                readSoFar += n
                if (readSoFar > maxBytes) throw TooLargeException()
            }
            return n
        }
    }

    fun write(name: String, path: List<RoutePoint>, stops: List<RoutePoint> = emptyList()): String =
        buildString((path.size + stops.size).coerceAtMost(MAX_POINTS) * 72 + 256) {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"Pinpoint\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("  <metadata><name>").append(escape(name)).append("</name></metadata>\n")
            stops.forEach { point("wpt", it, "  ") }
            append("  <trk>\n    <name>").append(escape(name)).append("</name>\n    <trkseg>\n")
            path.forEach { point("trkpt", it, "      ") }
            append("    </trkseg>\n  </trk>\n</gpx>\n")
        }

    private fun StringBuilder.point(tag: String, p: RoutePoint, indent: String) {
        if (!Geo.isValid(p.lat, p.lng)) return
        val ele = sanitizeElevation(p.ele)
        append(indent).append('<').append(tag)
            .append(" lat=\"").append(number(p.lat, 8)).append("\" lon=\"").append(number(p.lng, 8)).append('"')
        if (ele == null && p.name == null) {
            append("/>\n")
            return
        }
        append('>')
        ele?.let { append("<ele>").append(number(it, 2)).append("</ele>") }
        p.name?.let { append("<name>").append(escape(it)).append("</name>") }
        append("</").append(tag).append(">\n")
    }

    // xs:decimal forbids exponents, which Double.toString would produce near zero.
    private fun number(v: Double, scale: Int): String {
        val d = BigDecimal.valueOf(v).setScale(scale, RoundingMode.HALF_EVEN)
        return if (d.signum() == 0) "0" else d.stripTrailingZeros().toPlainString()
    }

    private fun escape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                        append(c)
                        append(s[i + 1])
                        i += 2
                        continue
                    }
                    // Drop unpaired high surrogate so exported XML stays well-formed.
                }
                c.isLowSurrogate() -> Unit
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '"' -> append("&quot;")
                c == '\uFFFE' || c == '\uFFFF' -> Unit
                c < ' ' && c != '\n' && c != '\t' -> Unit
                else -> append(c)
            }
            i++
        }
    }

    private class Handler(private val format: Format) : DefaultHandler2() {
        var sawGpx = false
        var sawKml = false
        private val stack = ArrayDeque<String>()
        private val text = StringBuilder()
        private val coordToken = StringBuilder()
        private var documentName: String? = null
        private var trackName: String? = null
        private var placemarkName: String? = null
        private var placemarkWaypointStart = -1
        private var placemarkTrackStart = 0
        private val track = ArrayList<RoutePoint>()
        private val route = ArrayList<RoutePoint>()
        private val waypoints = ArrayList<RoutePoint>()
        private var point: RoutePoint? = null
        private var totalPoints = 0
        private var inKmlLineCoords = false
        private var inKmlPointCoords = false
        private var inKmlGxCoord = false

        fun document(fallbackName: String?) = GpxDocument(trackName ?: documentName ?: fallbackName, track, route, waypoints)

        override fun startDTD(name: String?, publicId: String?, systemId: String?) =
            throw SAXException("DTDs are not allowed")

        override fun resolveEntity(publicId: String?, systemId: String?) =
            InputSource(ByteArrayInputStream(ByteArray(0)))

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            if (stack.size >= MAX_XML_DEPTH) throw TooDeepException()
            val tag = tag(localName, qName)
            if (stack.isEmpty()) {
                if (tag == "gpx") sawGpx = true
                if (tag == "kml") sawKml = true
            }
            val parent = stack.lastOrNull()
            stack.addLast(tag)
            text.setLength(0)

            if (sawGpx && format != Format.KML && tag in POINTS) {
                val lat = attributes.getValue("lat")?.trim()?.toDoubleOrNull()
                val lon = attributes.getValue("lon")?.trim()?.toDoubleOrNull()
                // A bad point is dropped; the rest of the track is still worth having.
                point = if (lat != null && lon != null && Geo.isValid(lat, lon)) RoutePoint(normZero(lat), normZero(lon)) else null
            } else if (sawKml && format != Format.GPX) {
                when (tag) {
                    "placemark" -> {
                        placemarkName = null
                        placemarkWaypointStart = waypoints.size
                        placemarkTrackStart = track.size
                    }
                    "coordinates" -> {
                        coordToken.setLength(0)
                        inKmlLineCoords = parent == "linestring"
                        inKmlPointCoords = parent == "point"
                    }
                    "coord" -> {
                        if (parent == "track") inKmlGxCoord = true
                    }
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inKmlLineCoords || inKmlPointCoords) {
                // Stream KML coordinate tuples directly without buffering megabytes in one StringBuilder.
                for (i in start until start + length) {
                    val c = ch[i]
                    if (c <= ' ') {
                        flushKmlCoordTuple()
                    } else if (coordToken.length < 128) {
                        coordToken.append(c)
                    }
                }
                return
            }
            val current = stack.lastOrNull()
            if (current == "name" || current == "ele" || inKmlGxCoord) {
                val room = MAX_TEXT_CHARS - text.length
                if (room > 0) text.appendRange(ch, start, start + minOf(length, room))
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = tag(localName, qName)
            if (stack.isNotEmpty()) stack.removeLast()
            val parent = stack.lastOrNull()
            if (tag == "coordinates" && (inKmlLineCoords || inKmlPointCoords)) {
                flushKmlCoordTuple()
                inKmlLineCoords = false
                inKmlPointCoords = false
                text.setLength(0)
                return
            }
            val value = text.toString().trim()
            text.setLength(0)

            if (sawGpx && format != Format.KML) {
                when {
                    tag == "ele" && parent in POINTS -> point = point?.copy(ele = sanitizeElevation(value.toDoubleOrNull()))
                    tag == "name" && value.isNotEmpty() -> when (parent) {
                        in POINTS -> point = point?.copy(name = value)
                        "metadata", "gpx" -> documentName = documentName ?: value
                        "trk", "rte" -> trackName = trackName ?: value
                    }
                    tag in POINTS -> {
                        point?.let {
                            countPoint()
                            when (tag) {
                                "trkpt" -> track += it
                                "rtept" -> route += it
                                else -> waypoints += it
                            }
                        }
                        point = null
                    }
                }
            } else if (sawKml && format != Format.GPX) {
                when {
                    tag == "coord" && inKmlGxCoord -> {
                        inKmlGxCoord = false
                        parseKmlGxCoord(value)?.let {
                            countPoint()
                            track += it
                        }
                    }
                    tag == "name" && value.isNotEmpty() -> when (parent) {
                        "placemark" -> {
                            placemarkName = value
                            if (placemarkWaypointStart >= 0) {
                                for (i in placemarkWaypointStart until waypoints.size) {
                                    if (waypoints[i].name == null) waypoints[i] = waypoints[i].copy(name = value)
                                }
                            }
                        }
                        "document", "folder", "kml" -> documentName = documentName ?: value
                    }
                    tag == "placemark" -> {
                        // A place along the way does not name the route.
                        if (track.size > placemarkTrackStart) trackName = trackName ?: placemarkName
                        placemarkName = null
                        placemarkWaypointStart = -1
                    }
                }
            }
        }

        private fun flushKmlCoordTuple() {
            if (coordToken.isEmpty()) return
            val raw = coordToken.toString()
            coordToken.setLength(0)
            val parts = raw.split(',')
            if (parts.size < 2) return
            val lon = parts[0].toDoubleOrNull() ?: return
            val lat = parts[1].toDoubleOrNull() ?: return
            if (!Geo.isValid(lat, lon)) return
            val ele = sanitizeElevation(parts.getOrNull(2)?.toDoubleOrNull())
            countPoint()
            if (inKmlLineCoords) {
                track += RoutePoint(normZero(lat), normZero(lon), ele)
            } else if (inKmlPointCoords) {
                waypoints += RoutePoint(normZero(lat), normZero(lon), ele, placemarkName)
            }
        }

        private fun parseKmlGxCoord(raw: String): RoutePoint? {
            if (raw.isEmpty()) return null
            val parts = raw.split(Regex("\\s+"))
            if (parts.size < 2) return null
            val lon = parts[0].toDoubleOrNull() ?: return null
            val lat = parts[1].toDoubleOrNull() ?: return null
            if (!Geo.isValid(lat, lon)) return null
            val ele = sanitizeElevation(parts.getOrNull(2)?.toDoubleOrNull())
            return RoutePoint(normZero(lat), normZero(lon), ele)
        }

        private fun countPoint() {
            if (++totalPoints > MAX_POINTS) throw TooManyPointsException()
        }

        private fun tag(localName: String?, qName: String?): String =
            (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')).lowercase(Locale.ROOT)
    }

    private const val MIN_ELEVATION_M = -12_000.0
    private const val MAX_ELEVATION_M = 100_000.0

    private fun normZero(v: Double): Double = if (v == 0.0) 0.0 else v

    private fun sanitizeElevation(v: Double?): Double? =
        v?.takeIf { it.isFinite() && it in MIN_ELEVATION_M..MAX_ELEVATION_M }?.let(::normZero)

    private val POINTS = setOf("trkpt", "rtept", "wpt")
}

package io.github.brunoalumn.pinpoint.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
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

    fun parse(input: InputStream): GpxDocument = parseStream(BoundedInputStream(input, MAX_BYTES))

    fun parse(text: String): GpxDocument = parse(text.toByteArray())

    fun parse(bytes: ByteArray): GpxDocument {
        if (bytes.size > MAX_BYTES) throw GpxException("This GPX file is larger than 32 MB.")
        return parseStream(ByteArrayInputStream(bytes))
    }

    private fun parseStream(stream: InputStream): GpxDocument {
        val handler = Handler()
        try {
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                setFeatureSafely("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeatureSafely("http://xml.org/sax/features/external-general-entities", false)
                setFeatureSafely("http://xml.org/sax/features/external-parameter-entities", false)
                setFeatureSafely("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
            val reader = factory.newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = handler
            // GPX has no use for a DTD, and refusing one rules out entity-expansion tricks.
            try {
                reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            } catch (_: SAXException) {
                // Some SAX implementations reject optional properties; DTD features & entityResolver still guard.
            }
            reader.parse(InputSource(stream))
        } catch (e: TooLargeException) {
            throw GpxException("This GPX file is larger than 32 MB.", e)
        } catch (e: SAXException) {
            if (e.exception is TooLargeException || e.cause is TooLargeException) {
                throw GpxException("This GPX file is larger than 32 MB.", e)
            }
            throw GpxException("This file is not valid GPX.", e)
        } catch (e: IOException) {
            throw GpxException("This file could not be read.", e)
        } catch (e: ParserConfigurationException) {
            throw GpxException("This file could not be read.", e)
        }
        if (!handler.sawGpx) throw GpxException("This file is not GPX.")
        val doc = handler.document()
        if (doc.path.isEmpty()) throw GpxException("This GPX file has no points.")
        return doc
    }

    private fun SAXParserFactory.setFeatureSafely(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: ParserConfigurationException) {
        } catch (_: SAXException) {
        }
    }

    private class TooLargeException : IOException("GPX file exceeds size limit")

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

    fun write(name: String, path: List<RoutePoint>, stops: List<RoutePoint> = emptyList()): String = buildString {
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
        val ele = p.ele?.takeIf { it.isFinite() }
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
        for (c in s) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c == '\uFFFE' || c == '\uFFFF' -> Unit
            c < ' ' && c != '\n' && c != '\t' -> Unit
            else -> append(c)
        }
    }

    private class Handler : DefaultHandler2() {
        var sawGpx = false
        private val stack = ArrayDeque<String>()
        private val text = StringBuilder()
        private var documentName: String? = null
        private var trackName: String? = null
        private val track = ArrayList<RoutePoint>()
        private val route = ArrayList<RoutePoint>()
        private val waypoints = ArrayList<RoutePoint>()
        private var point: RoutePoint? = null

        fun document() = GpxDocument(trackName ?: documentName, track, route, waypoints)

        override fun startDTD(name: String?, publicId: String?, systemId: String?) =
            throw SAXException("DTDs are not allowed")

        override fun resolveEntity(publicId: String?, systemId: String?) =
            InputSource(ByteArrayInputStream(ByteArray(0)))

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val tag = tag(localName, qName)
            if (stack.isEmpty() && tag == "gpx") sawGpx = true
            stack.addLast(tag)
            text.setLength(0)
            if (tag in POINTS) {
                val lat = attributes.getValue("lat")?.trim()?.toDoubleOrNull()
                val lon = attributes.getValue("lon")?.trim()?.toDoubleOrNull()
                // A bad point is dropped; the rest of the track is still worth having.
                point = if (lat != null && lon != null && Geo.isValid(lat, lon)) RoutePoint(lat, lon) else null
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.appendRange(ch, start, start + length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = tag(localName, qName)
            if (stack.isNotEmpty()) stack.removeLast()
            val parent = stack.lastOrNull()
            val value = text.toString().trim()
            text.setLength(0)
            when {
                tag == "ele" && parent in POINTS -> point = point?.copy(ele = value.toDoubleOrNull()?.takeIf { it.isFinite() })
                tag == "name" && value.isNotEmpty() -> when (parent) {
                    in POINTS -> point = point?.copy(name = value)
                    "metadata", "gpx" -> documentName = documentName ?: value
                    "trk", "rte" -> trackName = trackName ?: value
                }
                tag in POINTS -> {
                    point?.let {
                        when (tag) {
                            "trkpt" -> track += it
                            "rtept" -> route += it
                            else -> waypoints += it
                        }
                    }
                    point = null
                }
            }
        }

        private fun tag(localName: String?, qName: String?): String =
            (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')).lowercase()
    }

    private val POINTS = setOf("trkpt", "rtept", "wpt")
}

package io.github.brunoalumn.pinpoint.core

import java.net.URLDecoder

/** A location found in text, with the name that came along with it, if any. */
data class ParsedLocation(val latLng: LatLng, val label: String? = null)

/**
 * Turns whatever people paste into a coordinate: decimal pairs, degrees-minutes-seconds,
 * `geo:` URIs and map links. Returns null rather than guessing when the input is ambiguous.
 */
object CoordinateParser {
    private const val NUM = """[+-]?\d{1,3}(?:\.\d+)?"""
    private val DECIMAL_PAIR = Regex("""^($NUM)\s*([,;/\s])\s*($NUM)$""")
    private val DECIMAL_COMMA_PAIR = Regex("""^([+-]?\d{1,3},\d+)\s*(?:[;/\s]|,\s)\s*([+-]?\d{1,3},\d+)$""")
    private val LEADING_PAIR = Regex("""^\s*(?:loc:)?\s*($NUM)\s*,\s*($NUM)\s*(?:\((.*)\))?\s*$""")
    private val DEGREES = Regex(
        """([+-]?)(\d{1,3}(?:\.\d+)?)\s*°\s*(?:(\d{1,2}(?:\.\d+)?)\s*'\s*)?(?:(\d{1,2}(?:\.\d+)?)\s*")?""",
    )
    private val NUMBER = Regex("""\d+(?:\.\d+)?""")
    private val URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val GEO = Regex("""geo:\S.*""", RegexOption.IGNORE_CASE)
    private val EMBEDDED_PAIR = Regex("""(?<![\d.])([+-]?\d{1,2}\.\d{3,})\s*,\s*([+-]?\d{1,3}\.\d{3,})(?![\d.])""")

    private val DATA_PIN = Regex("""!3d([+-]?\d+(?:\.\d+)?)!4d([+-]?\d+(?:\.\d+)?)""")
    private val AT = Regex("""@($NUM),($NUM)""")
    private val PATH_PAIR = Regex("""/(?:place|search|dir)/(?:[^?#]*/)?($NUM),\s*($NUM)(?=[/?#]|$)""")
    private val OSM_HASH = Regex("""#map=[\d.]+/($NUM)/($NUM)""")
    private val PLACE_NAME = Regex("""/place/([^/@?#]+)""")
    private val PAIR_PARAMS = listOf("q", "query", "ll", "destination", "daddr", "center", "cbll", "sll")

    /** Parses text that should be nothing but a location. */
    fun parse(input: String): ParsedLocation? {
        val text = input.trim().replace('\u2212', '-').replace('\u00A0', ' ')
        if (text.isEmpty()) return null
        if (text.startsWith("geo:", ignoreCase = true)) return parseGeo(text)
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) return parseUrl(text)
        val bare = text.trim('(', ')', '[', ']', ' ', ',')
        return (parseDecimal(bare) ?: parseDms(bare))?.let { ParsedLocation(it) }
    }

    /** Finds a location inside free text, such as the body of a share. */
    fun find(text: String): ParsedLocation? {
        parse(text)?.let { return it }
        GEO.find(text)?.let { m ->
            val raw = m.value.substringBefore('\n').trim()
            parseGeo(raw)?.let { return it }
            val token = raw.substringBefore(' ').substringBefore('\t').trimEnd('.', ',', ')', '>', ';')
            if (token != raw) parseGeo(token)?.let { return it }
        }
        URL.findAll(text).forEach { m ->
            val cleaned = m.value.trimEnd('.', ',', ')', '>', ';')
            parseUrl(cleaned)?.let { return it }
        }
        text.lineSequence().forEach { line -> parse(line)?.let { return it } }
        return EMBEDDED_PAIR.find(URL.replace(text, " "))?.let { pair(it.groupValues[1], it.groupValues[2]) }
            ?.let { ParsedLocation(it) }
    }

    fun firstUrl(text: String): String? = URL.find(text)?.value?.trimEnd('.', ',', ')', '>')

    fun parseGeo(uri: String): ParsedLocation? {
        val clean = uri.trim().replace('\u2212', '-').replace('\u00A0', ' ')
        if (!clean.startsWith("geo:", ignoreCase = true)) return null
        val body = clean.substring(4).removePrefix("//").substringBefore('#')
        val head = body.substringBefore('?').substringBefore(';')
        val query = queryParams(body.substringAfter('?', ""))
        // geo:0,0?q=lat,lng(Label) is Android's way of asking for a labelled pin.
        query["q"]?.let { q -> parseLabelledPair(q)?.let { return it } }
        val parts = head.split(',')
        if (parts.size < 2) return null
        val at = pair(parts[0].trim(), parts[1].trim()) ?: return null
        if (at.lat == 0.0 && at.lng == 0.0 && query["q"] != null) return null
        return ParsedLocation(at)
    }

    /** The free-text query of a `geo:0,0?q=...` URI or map link that carries no coordinates. */
    fun queryText(uri: String): String? {
        val params = queryParams(uri.substringAfter('?', "").substringBefore('#'))
        val q = params["q"] ?: params["query"] ?: params["destination"] ?: params["daddr"]
        val text = q ?: PLACE_NAME.find(uri)?.groupValues?.get(1)?.let(::decode)
        return text?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun parseUrl(url: String): ParsedLocation? = parseUrl(url, 0)

    private fun parseUrl(url: String, depth: Int): ParsedLocation? {
        if (depth > MAX_URL_DEPTH) return null
        val params = queryParams(url.substringAfter('?', "").substringBefore('#'))
        // Consent pages wrap the real link.
        params["continue"]
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            ?.let { return parseUrl(it, depth + 1) }

        val decoded = decode(url)
        val label = PLACE_NAME.find(url)?.groupValues?.get(1)?.let(::decode)
            ?.takeIf { parseDecimal(it) == null && parseDms(it) == null }

        // The !3d!4d pair is the pin itself; @lat,lng is only where the camera was.
        DATA_PIN.findAll(decoded).lastOrNull()?.let { m ->
            pair(m.groupValues[1], m.groupValues[2])?.let { return ParsedLocation(it, label) }
        }
        val mlat = params["mlat"]
        val mlon = params["mlon"]
        if (mlat != null && mlon != null) pair(mlat, mlon)?.let { return ParsedLocation(it, label) }
        for (key in PAIR_PARAMS) {
            params[key]?.let { v -> parseLabelledPair(v)?.let { return it.copy(label = it.label ?: label) } }
        }
        for (re in listOf(PATH_PAIR, AT, OSM_HASH)) {
            re.find(decoded)?.let { m ->
                pair(m.groupValues[1], m.groupValues[2])?.let { return ParsedLocation(it, label) }
            }
        }
        return PLACE_NAME.find(url)?.groupValues?.get(1)?.let { parseDms(decode(it)) }?.let { ParsedLocation(it) }
    }

    private fun parseLabelledPair(value: String): ParsedLocation? {
        val m = LEADING_PAIR.find(value) ?: return null
        val at = pair(m.groupValues[1], m.groupValues[2]) ?: return null
        return ParsedLocation(at, m.groupValues[3].trim().takeIf { it.isNotEmpty() })
    }

    private fun parseDecimal(text: String): LatLng? {
        DECIMAL_PAIR.find(text)?.let { m ->
            val (a, separator, b) = m.destructured
            // Two bare integers split by a space look more like a street number than a place.
            if (separator.isBlank() && '.' !in a && '.' !in b) return null
            return pair(a, b)
        }
        DECIMAL_COMMA_PAIR.find(text)?.let { m ->
            return pair(m.groupValues[1].replace(',', '.'), m.groupValues[2].replace(',', '.'))
        }
        return null
    }

    private fun parseDms(input: String): LatLng? {
        val text = input.replace('\u2212', '-').replace('\u00A0', ' ').uppercase()
            .replace('º', '°').replace('˚', '°')
            .replace(Regex("[′’‘ʹ´]"), "'")
            .replace(Regex("[″”“ʺ]"), "\"")
            .replace("''", "\"")
            .trim()
        if (text.any { it !in "0123456789.,;+-°'\" \tNSEWO" }) return null
        val letters = text.withIndex().filter { it.value in "NSEWO" }
        return when (letters.size) {
            0 -> parseSignedDegrees(text)
            2 -> {
                val prefixed = letters[0].index == 0
                val cut = if (prefixed) letters[1].index else letters[0].index + 1
                val first = parseHalf(text.substring(0, cut)) ?: return null
                val second = parseHalf(text.substring(cut)) ?: return null
                when {
                    first.isLat && !second.isLat -> checked(first.value, second.value)
                    !first.isLat && second.isLat -> checked(second.value, first.value)
                    else -> null
                }
            }
            else -> null
        }
    }

    private class Half(val value: Double, val isLat: Boolean)

    private fun parseHalf(raw: String): Half? {
        val letter = raw.single { it in "NSEWO" }
        var body = raw.replace(letter.toString(), "").trim(' ', ',', ';', '\t')
        if (body.any { it == '-' || it == '+' }) return null
        if (body.count { it == ',' } == 1) body = body.replace(',', '.')
        val numbers = NUMBER.findAll(body).map { it.value.toDouble() }.toList()
        val value = degrees(numbers) ?: return null
        val negative = letter == 'S' || letter == 'W' || letter == 'O'
        return Half(if (negative) -value else value, letter == 'N' || letter == 'S')
    }

    private fun parseSignedDegrees(text: String): LatLng? {
        val matches = DEGREES.findAll(text).toList()
        if (matches.size != 2) return null
        if (DEGREES.replace(text, "").any { it !in " ,;" }) return null
        val (a, b) = matches.map { m ->
            val value = degrees(m.groupValues.drop(2).filter { it.isNotEmpty() }.map { it.toDouble() }) ?: return null
            if (m.groupValues[1] == "-") -value else value
        }
        return checked(a, b)
    }

    private fun degrees(parts: List<Double>): Double? {
        if (parts.isEmpty() || parts.size > 3) return null
        val minutes = parts.getOrElse(1) { 0.0 }
        val seconds = parts.getOrElse(2) { 0.0 }
        if (minutes >= 60 || seconds >= 60) return null
        return parts[0] + minutes / 60 + seconds / 3600
    }

    private fun pair(lat: String, lng: String): LatLng? =
        checked(lat.toDoubleOrNull() ?: return null, lng.toDoubleOrNull() ?: return null)

    private fun checked(lat: Double, lng: Double): LatLng? =
        if (Geo.isValid(lat, lng)) LatLng(lat, lng) else null

    private fun queryParams(query: String): Map<String, String> =
        query.split('&').filter { '=' in it }
            .associate { decode(it.substringBefore('=')).lowercase() to decode(it.substringAfter('=')) }

    private fun decode(s: String): String =
        try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: IllegalArgumentException) {
            s
        }

    private const val MAX_URL_DEPTH = 5
}

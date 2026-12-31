package io.github.brunoalumn.pinpoint.core

import java.net.URLDecoder
import java.util.Locale
import kotlin.math.abs

/** A location found in text, with the name that came along with it, if any. */
data class ParsedLocation(val latLng: LatLng, val label: String? = null)

/**
 * Turns whatever people paste into a coordinate: decimal pairs, degrees-minutes-seconds,
 * `geo:` URIs and map links. Returns null rather than guessing when the input is ambiguous.
 */
object CoordinateParser {
    private const val NUM = """[+-]?\d{1,3}(?:\.\d+)?"""
    private const val NUM_ANY = """[+-]?\d{1,3}(?:[.,]\d+)?"""
    private val UNICODE_SPACES = Regex("""[\u00A0\u2007\u2009\u200A\u202F\u3000]""")
    private val UNICODE_MINUS = Regex("""[\u2212\uFE63\uFF0D]""")
    private val UNICODE_DASH_BEFORE_DIGIT = Regex("""[\u2010-\u2014](?=\d)""")
    private val PRIME_CHARS = Regex("[′’‘ʹ´]")
    private val DOUBLE_PRIME_CHARS = Regex("[″”“ʺ]")
    private val DECIMAL_PAIR = Regex("""^($NUM)\s*([,;/\s])\s*($NUM)$""")
    private val DECIMAL_COMMA_PAIR = Regex("""^([+-]?\d{1,3},\d+)\s*(?:[;/\s]|,\s)\s*([+-]?\d{1,3},\d+)$""")
    private val LABELED_LAT_LON = Regex(
        """^"?(?:lat|latitude)"?\s*[:=\s]\s*($NUM_ANY)\s*[,;/\s]\s*"?(?:lon|lng|long|longitude)"?\s*[:=\s]\s*($NUM_ANY)$""",
        RegexOption.IGNORE_CASE,
    )
    private val LABELED_LON_LAT = Regex(
        """^"?(?:lon|lng|long|longitude)"?\s*[:=\s]\s*($NUM_ANY)\s*[,;/\s]\s*"?(?:lat|latitude)"?\s*[:=\s]\s*($NUM_ANY)$""",
        RegexOption.IGNORE_CASE,
    )
    private val EMBEDDED_LABELED_LAT_LON = Regex(
        """\b(?:lat|latitude)"?\s*[:=]\s*($NUM_ANY)\s*[,;/\s]\s*"?(?:lon|lng|long|longitude)"?\s*[:=]\s*($NUM_ANY)(?!(?:\d|[.,]\d))""",
        RegexOption.IGNORE_CASE,
    )
    private val EMBEDDED_LABELED_LON_LAT = Regex(
        """\b(?:lon|lng|long|longitude)"?\s*[:=]\s*($NUM_ANY)\s*[,;/\s]\s*"?(?:lat|latitude)"?\s*[:=]\s*($NUM_ANY)(?!(?:\d|[.,]\d))""",
        RegexOption.IGNORE_CASE,
    )
    private val LEADING_PAIR = Regex("""^\s*(?:loc:|ll\.)?\s*($NUM)\s*,\s*($NUM)\s*(?:\((.*)\))?\s*$""", RegexOption.IGNORE_CASE)
    private val BING_SP = Regex("""^point\.($NUM)_($NUM)(?:_(.*))?$""", RegexOption.IGNORE_CASE)
    private val HERE_MAP = Regex("""^\s*($NUM)\s*,\s*($NUM)(?:,.*)?$""")

    private val UNIT_DMS = Regex(
        """^(\d{1,3}(?:\.\d+)?)\s*°(?:\s*(\d{1,2}(?:\.\d+)?)\s*'(?:\s*(\d{1,2}(?:\.\d+)?)\s*"?)?|\s*(\d{1,2}(?:\.\d+)?)\s*"|\s+(\d{1,2}(?:\.\d+)?))?$""",
    )
    private val PLAIN_DMS = Regex(
        """^(\d{1,3}(?:\.\d+)?)(?:\s+(\d{1,2}(?:\.\d+)?))?(?:\s+(\d{1,2}(?:\.\d+)?))?$""",
    )
    private val SIGNED_DEGREES = Regex(
        """([+-]?)(\d{1,3}(?:[.,]\d+)?)\s*°(?:\s*(\d{1,2}(?:[.,]\d+)?)\s*'(?:\s*(\d{1,2}(?:[.,]\d+)?)\s*"?)?|\s*(\d{1,2}(?:[.,]\d+)?)\s*")?""",
    )
    private val URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val GEO = Regex("""geo:\S.*""", RegexOption.IGNORE_CASE)
    private val EMBEDDED_PAIR = Regex("""(?<![\d.])([+-]?\d{1,2}\.\d{3,})\s*,\s*([+-]?\d{1,3}\.\d{3,})(?!(?:\d|\.\d))""")
    private val EMBEDDED_COMMA_PAIR = Regex("""(?<![\d.,])([+-]?\d{1,2},\d{3,})\s*;\s*([+-]?\d{1,3},\d{3,})(?!(?:\d|[.,]\d))""")
    private val EMBEDDED_DMS_SUFFIX = Regex(
        """\d{1,3}(?:[.,]\d+)?\s*[°º˚][^A-Za-z\r\n]{0,20}[NSEWO]\b\s*[,;/\s]\s*\d{1,3}(?:[.,]\d+)?\s*[°º˚][^A-Za-z\r\n]{0,20}[NSEWO]\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EMBEDDED_DMS_PREFIX = Regex(
        """\b[NSEWO]\s*\d{1,3}(?:[.,]\d+)?\s*[°º˚][^A-Za-z\r\n]{0,20}[,;/\s]\s*[NSEWO]\s*\d{1,3}(?:[.,]\d+)?\s*[°º˚][^A-Za-z\r\n]{0,20}""",
        RegexOption.IGNORE_CASE,
    )

    private val DATA_PIN = Regex("""!3d\s*([+-]?\d+(?:\.\d+)?)!4d\s*([+-]?\d+(?:\.\d+)?)""")
    private val DATA_STOP = Regex("""!1d\s*([+-]?\d+(?:\.\d+)?)!2d\s*([+-]?\d+(?:\.\d+)?)""")
    private val AT = Regex("""@\s*($NUM)\s*,\s*($NUM)""")
    private val PATH_PAIR_SEGMENT = Regex("""^($NUM),\s*($NUM)(?:,.*)?$""")
    private val PATH_PREFIXES = setOf("place", "search", "dir", "l")
    private val OSM_HASH = Regex("""#map=[\d.]+/\s*($NUM)/\s*($NUM)""")
    private val PLACE_NAME = Regex("""/place/([^/@?#]+)""")
    private val SEARCH_NAME = Regex("""/search/([^/@?#]+)""")
    private val PAIR_PARAMS = listOf("q", "query", "coordinate", "ll", "destination", "daddr", "to", "center", "cbll", "sll")
    private val URL_TRIM_CHARS = charArrayOf('.', ',', ')', '>', ';', ']', '"', '\'')

    /** Parses text that should be nothing but a location. */
    fun parse(input: String): ParsedLocation? {
        if (input.length > MAX_PARSE_CHARS) return null
        val text = normalizeBase(input)
        if (text.isEmpty()) return null
        if (text.startsWith("geo:", ignoreCase = true)) return parseGeo(text)
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) return parseUrl(text)
        val bare = stripWrappers(text)
        return (parseLabeledDecimal(bare) ?: parseDecimal(bare) ?: parseDms(bare))?.let { ParsedLocation(it) }
    }

    /**
     * Detects an unlabeled `(lng, lat)` decimal pair that [parse] rejected because the first value
     * exceeds ±90° latitude, returning the swapped `LatLng(lat, lng)` suggestion without altering
     * [parse]'s strict rejection contract. Requires at least one decimal point to avoid false hints.
     */
    fun detectSwapped(input: String): LatLng? {
        if (input.length > MAX_PARSE_CHARS) return null
        val text = normalizeBase(input)
        if (text.isEmpty() || text.startsWith("geo:", true) || text.startsWith("http://", true) || text.startsWith("https://", true)) {
            return null
        }
        if (parse(text) != null) return null
        val bare = stripWrappers(text)
        val (rawA, rawB) = extractRawDecimalPair(bare)
            ?: LABELED_LAT_LON.find(bare)?.let { it.groupValues[1].replace(',', '.') to it.groupValues[2].replace(',', '.') }
            ?: return null
        if ('.' !in rawA && '.' !in rawB) return null
        val a = rawA.toDoubleOrNull() ?: return null
        val b = rawB.toDoubleOrNull() ?: return null
        if (!a.isFinite() || !b.isFinite()) return null
        if (abs(a) <= 90.0 || abs(a) > 180.0 || abs(b) > 90.0) return null
        return checked(b, a)
    }

    /** Finds a location inside free text, such as the body of a share. */
    fun find(text: String): ParsedLocation? {
        val bounded = if (text.length > MAX_FIND_CHARS) text.substring(0, MAX_FIND_CHARS) else text
        val normalized = normalizeInput(bounded)
        parse(normalized)?.let { return it }
        GEO.find(normalized)?.let { m ->
            val raw = m.value.substringBefore('\n').trim()
            parseGeo(raw)?.let { return it }
            val token = raw.substringBefore(' ').substringBefore('\t').trimEnd(*URL_TRIM_CHARS)
            if (token != raw) parseGeo(token)?.let { return it }
        }
        URL.findAll(normalized).forEach { m ->
            val cleaned = m.value.trimEnd(*URL_TRIM_CHARS)
            parseUrl(cleaned)?.let { return it }
        }
        normalized.lineSequence().forEach { line -> parse(line)?.let { return it } }
        val withoutUrls = URL.replace(normalized, " ")
        EMBEDDED_LABELED_LAT_LON.findAll(withoutUrls).firstNotNullOfOrNull { m ->
            pair(m.groupValues[1].replace(',', '.'), m.groupValues[2].replace(',', '.'))
        }?.let { return ParsedLocation(it) }
        EMBEDDED_LABELED_LON_LAT.findAll(withoutUrls).firstNotNullOfOrNull { m ->
            pair(m.groupValues[2].replace(',', '.'), m.groupValues[1].replace(',', '.'))
        }?.let { return ParsedLocation(it) }
        for (re in listOf(EMBEDDED_DMS_SUFFIX, EMBEDDED_DMS_PREFIX)) {
            re.findAll(withoutUrls).firstNotNullOfOrNull { m ->
                parseDms(m.value.trimEnd('.', ',', ';', ')', ']', ' '))
            }?.let { return ParsedLocation(it) }
        }
        EMBEDDED_PAIR.findAll(withoutUrls).firstNotNullOfOrNull { m ->
            pair(m.groupValues[1], m.groupValues[2])
        }?.let { return ParsedLocation(it) }
        return EMBEDDED_COMMA_PAIR.findAll(withoutUrls).firstNotNullOfOrNull { m ->
            pair(m.groupValues[1].replace(',', '.'), m.groupValues[2].replace(',', '.'))
        }?.let { ParsedLocation(it) }
    }

    fun firstUrl(text: String): String? = URL.find(text)?.value?.trimEnd(*URL_TRIM_CHARS)

    fun parseGeo(uri: String): ParsedLocation? {
        if (uri.length > MAX_PARSE_CHARS) return null
        val clean = normalizeBase(uri)
        if (!clean.startsWith("geo:", ignoreCase = true)) return null
        val body = clean.substring(4).removePrefix("//").substringBefore('#')
        val head = body.substringBefore('?').substringBefore(';')
        val query = queryParams(body.substringAfter('?', ""))
        // geo:0,0?q=lat,lng(Label) is Android's way of asking for a labelled pin.
        query["q"]?.let { q ->
            (parseLabelledPair(q) ?: parseDms(q)?.let(::ParsedLocation))?.let { return it }
        }
        val parts = head.split(',')
        if (parts.size < 2) return null
        val at = pair(parts[0].trim(), parts[1].trim()) ?: return null
        if (at.lat == 0.0 && at.lng == 0.0 && query["q"] != null) return null
        val label = query["q"]?.trim()?.takeIf { it.isNotEmpty() && parseDecimal(it) == null && parseDms(it) == null }
        return ParsedLocation(at, label)
    }

    /** The free-text query of a `geo:0,0?q=...` URI or map link that carries no coordinates. */
    fun queryText(uri: String): String? {
        val params = queryParams(uri.substringAfter('?', "").substringBefore('#'))
        val q = params["q"] ?: params["query"] ?: params["name"] ?: params["address"] ?: params["destination"] ?: params["daddr"]
        val text = q
            ?: directionsEnd(uri)
            ?: PLACE_NAME.find(uri)?.groupValues?.get(1)?.let(::decode)
            ?: SEARCH_NAME.find(uri)?.groupValues?.get(1)?.let(::decode)
        return text?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun parseUrl(url: String): ParsedLocation? = parseUrl(url, 0)

    private fun parseUrl(url: String, depth: Int): ParsedLocation? {
        if (depth > MAX_URL_DEPTH || url.length > MAX_PARSE_CHARS) return null
        val params = queryParams(url.substringAfter('?', "").substringBefore('#'))
        // Consent pages wrap the real link.
        params["continue"]
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            ?.let { return parseUrl(it, depth + 1) }

        val decoded = decode(url)
        val pathLabel = PLACE_NAME.find(url)?.groupValues?.get(1)?.let(::decode)?.trim()
            ?.takeIf { it.isNotEmpty() && parseDecimal(it) == null && parseDms(it) == null }
        val paramLabel = (params["name"] ?: params["q"])?.trim()
            ?.takeIf { it.isNotEmpty() && parseLabelledPair(it) == null && parseDecimal(it) == null && parseDms(it) == null }
        val label = pathLabel ?: paramLabel

        // The !3d!4d pair is the pin itself; @lat,lng is only where the camera was.
        DATA_PIN.findAll(decoded).lastOrNull()?.let { m ->
            pair(m.groupValues[1], m.groupValues[2])?.let { return ParsedLocation(it, label) }
        }
        val mlat = params["mlat"]
        val mlon = params["mlon"]
        if (mlat != null && mlon != null) pair(mlat, mlon)?.let { return ParsedLocation(it, label) }
        // Bing Maps pin (sp=point.lat_lng_Label) takes priority over viewport center (cp=lat~lng).
        params["sp"]?.let { sp ->
            BING_SP.find(sp)?.let { m ->
                pair(m.groupValues[1], m.groupValues[2])?.let { at ->
                    val spLabel = m.groupValues[3].trim().takeIf { it.isNotEmpty() }
                    return ParsedLocation(at, spLabel ?: label)
                }
            }
        }
        for (key in PAIR_PARAMS) {
            params[key]?.let { v ->
                (parseLabelledPair(v) ?: parseDms(v)?.let(::ParsedLocation))
                    ?.let { return it.copy(label = it.label ?: label) }
            }
        }
        // Bing Maps center (cp=lat~lng).
        params["cp"]?.let { cp ->
            val parts = cp.split('~')
            if (parts.size >= 2) pair(parts[0].trim(), parts[1].trim())?.let { return ParsedLocation(it, label) }
        }
        // HERE WeGo (?map=lat,lng,zoom,mode).
        params["map"]?.let { mapParam ->
            HERE_MAP.find(mapParam)?.let { m ->
                pair(m.groupValues[1], m.groupValues[2])?.let { return ParsedLocation(it, label) }
            }
        }
        // Generic / OSM ?lat=&lon= or ?lat=&lng= query parameters.
        val qLat = params["lat"]
        val qLon = params["lon"] ?: params["lng"]
        if (qLat != null && qLon != null) pair(qLat, qLon)?.let { return ParsedLocation(it, label) }
        // Directions lead to their end. The other places are the start and stops, and the camera is somewhere between them.
        directionsEnd(url)?.let { end ->
            (parseDecimal(end) ?: parseDms(end))?.let { return ParsedLocation(it) }
            // Places without a position are listed too, so the last position is the end's only if no other place follows.
            DATA_STOP.findAll(decoded).lastOrNull()?.takeIf { decoded.indexOf("!1m", it.range.last) < 0 }?.let { m ->
                pair(m.groupValues[2], m.groupValues[1])?.let { return ParsedLocation(it, end) }
            }
            return null
        }
        findPathPair(decoded)?.let { return ParsedLocation(it, label) }
        for (re in listOf(AT, OSM_HASH)) {
            re.find(decoded)?.let { m ->
                pair(m.groupValues[1], m.groupValues[2])?.let { return ParsedLocation(it, label) }
            }
        }
        return PLACE_NAME.find(url)?.groupValues?.get(1)?.let { parseDms(decode(it)) }?.let { ParsedLocation(it) }
    }

    /** The last place of a `/dir/start/stop/end/@camera/data=...` link, as text or as coordinates. */
    private fun directionsEnd(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val from = path.indexOf("/dir/", ignoreCase = true).takeIf { it >= 0 } ?: return null
        return path.substring(from + 5).split('/')
            .takeWhile { !it.startsWith("@") && !it.startsWith("data=", ignoreCase = true) && !it.startsWith("am=", ignoreCase = true) }
            .lastOrNull { it.isNotBlank() }?.let(::decode)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Linear O(N) backtracking-free scan for `/place/.../lat,lng`, `/search/...`, `/dir/...`, `/l/...` URLs. */
    private fun findPathPair(decoded: String): LatLng? {
        val pathOnly = decoded.substringBefore('?').substringBefore('#')
        val afterScheme = pathOnly.indexOf("://").let { idx ->
            if (idx >= 0) pathOnly.indexOf('/', idx + 3) else pathOnly.indexOf('/')
        }
        if (afterScheme < 0) return null
        val segments = pathOnly.substring(afterScheme + 1).split('/')
        var seenPrefix = false
        for (seg in segments) {
            if (seenPrefix) {
                PATH_PAIR_SEGMENT.matchEntire(seg)?.let { m ->
                    pair(m.groupValues[1], m.groupValues[2])?.let { return it }
                }
            }
            if (seg.lowercase(Locale.ROOT) in PATH_PREFIXES) seenPrefix = true
        }
        return null
    }

    private fun parseLabelledPair(value: String): ParsedLocation? {
        val m = LEADING_PAIR.find(value) ?: return null
        val at = pair(m.groupValues[1], m.groupValues[2]) ?: return null
        return ParsedLocation(at, m.groupValues[3].trim().takeIf { it.isNotEmpty() })
    }

    private fun parseLabeledDecimal(text: String): LatLng? {
        LABELED_LAT_LON.find(text)?.let { m ->
            return pair(m.groupValues[1].replace(',', '.'), m.groupValues[2].replace(',', '.'))
        }
        LABELED_LON_LAT.find(text)?.let { m ->
            return pair(m.groupValues[2].replace(',', '.'), m.groupValues[1].replace(',', '.'))
        }
        return null
    }

    private fun parseDecimal(text: String): LatLng? {
        val (a, b) = extractRawDecimalPair(text) ?: return null
        return pair(a, b)
    }

    private fun extractRawDecimalPair(text: String): Pair<String, String>? {
        DECIMAL_PAIR.find(text)?.let { m ->
            val (a, separator, b) = m.destructured
            // Two bare integers split by space or '/' look like a street number, date, or fraction.
            if ((separator.isBlank() || separator == "/") && '.' !in a && '.' !in b) return null
            return a to b
        }
        DECIMAL_COMMA_PAIR.find(text)?.let { m ->
            return m.groupValues[1].replace(',', '.') to m.groupValues[2].replace(',', '.')
        }
        return null
    }

    private fun parseDms(input: String): LatLng? {
        if (input.length > MAX_DMS_CHARS) return null
        val text = normalizeInput(input).uppercase(Locale.ROOT)
            .replace('º', '°').replace('˚', '°')
            .replace(PRIME_CHARS, "'")
            .replace(DOUBLE_PRIME_CHARS, "\"")
            .replace("''", "\"")
            .trim()
        if (text.isEmpty() || text.any { it !in "0123456789.,;/+-°'\" \tNSEWO" }) return null
        val letters = text.withIndex().filter { it.value in "NSEWO" }
        return when (letters.size) {
            0 -> parseSignedDegrees(text)
            2 -> {
                val firstAtStart = letters[0].index == 0
                val secondAtEnd = letters[1].index == text.lastIndex
                if (firstAtStart && secondAtEnd) {
                    parseMixedPrefixSuffix(text)
                } else {
                    val cut = if (firstAtStart) letters[1].index else letters[0].index + 1
                    combineHalves(parseHalf(text.substring(0, cut)), parseHalf(text.substring(cut)))
                }
            }
            else -> null
        }
    }

    /** Handles mixed prefix+suffix DMS like `N40°25'00" 3°42'14"W` without guessing on ambiguous inputs. */
    private fun parseMixedPrefixSuffix(text: String): LatLng? {
        // Explicit separator (; / or non-decimal comma) splits unambiguously.
        for (i in 1 until text.lastIndex) {
            val ch = text[i]
            val isExplicitSep = ch == ';' || ch == '/' ||
                (ch == ',' && !(text[i - 1].isDigit() && text[i + 1].isDigit()))
            if (isExplicitSep) {
                return combineHalves(parseHalf(text.substring(0, i)), parseHalf(text.substring(i + 1)))
            }
        }
        var match: LatLng? = null
        var count = 0
        for (i in 1 until text.lastIndex) {
            if (text[i].isWhitespace() && !text[i - 1].isWhitespace()) {
                val candidate = combineHalves(parseHalf(text.substring(0, i)), parseHalf(text.substring(i + 1)))
                if (candidate != null) {
                    match = candidate
                    count++
                    if (count > 1) return null
                }
            }
        }
        return match
    }

    private fun combineHalves(first: Half?, second: Half?): LatLng? {
        if (first == null || second == null) return null
        return when {
            first.isLat && !second.isLat -> checked(first.value, second.value)
            !first.isLat && second.isLat -> checked(second.value, first.value)
            else -> null
        }
    }

    private class Half(val value: Double, val isLat: Boolean)

    private fun parseHalf(raw: String): Half? {
        val letterCount = raw.count { it in "NSEWO" }
        if (letterCount != 1) return null
        val letter = raw.first { it in "NSEWO" }
        var body = raw.replace(letter.toString(), "").trim(' ', ',', ';', '/', '\t')
        if (body.isEmpty() || body.any { it == '-' || it == '+' || it == '/' || it == ';' }) return null
        if (body.count { it == ',' } == 1 && '.' !in body) body = body.replace(',', '.')
        if (',' in body) return null

        val value = if ('°' in body || '\'' in body || '"' in body) {
            val m = UNIT_DMS.matchEntire(body) ?: return null
            val min = m.groupValues[2].ifEmpty { m.groupValues[5] }
            val sec = m.groupValues[3].ifEmpty { m.groupValues[4] }
            degreesFromSlots(m.groupValues[1], min, sec) ?: return null
        } else {
            val m = PLAIN_DMS.matchEntire(body) ?: return null
            degreesFromSlots(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: return null
        }
        val negative = letter == 'S' || letter == 'W' || (letter == 'O' && !oIsEast())
        return Half(if (negative) -value else value, letter == 'N' || letter == 'S')
    }

    /** Ost and Oost in German and Dutch, but Oeste, Ouest and Ovest elsewhere. */
    private fun oIsEast(): Boolean = Locale.getDefault().language in setOf("de", "nl")

    private fun parseSignedDegrees(text: String): LatLng? {
        val matches = SIGNED_DEGREES.findAll(text).toList()
        if (matches.size != 2) return null
        if (SIGNED_DEGREES.replace(text, "").any { it !in " ,;/" }) return null
        val values = matches.map { m ->
            val deg = m.groupValues[2].replace(',', '.')
            val min = m.groupValues[3].replace(',', '.')
            val sec = m.groupValues[4].ifEmpty { m.groupValues[5] }.replace(',', '.')
            val value = degreesFromSlots(deg, min, sec) ?: return null
            if (m.groupValues[1] == "-") -value else value
        }
        return checked(values[0], values[1])
    }

    private fun degreesFromSlots(degStr: String, minStr: String, secStr: String): Double? {
        val hasMin = minStr.isNotEmpty()
        val hasSec = secStr.isNotEmpty()
        if ('.' in degStr && (hasMin || hasSec)) return null
        if (hasMin && '.' in minStr && hasSec) return null
        val deg = degStr.toDoubleOrNull() ?: return null
        val min = if (hasMin) minStr.toDoubleOrNull() ?: return null else 0.0
        val sec = if (hasSec) secStr.toDoubleOrNull() ?: return null else 0.0
        if (min >= 60.0 || sec >= 60.0) return null
        return deg + min / 60.0 + sec / 3600.0
    }

    private fun normalizeInput(input: String): String = input
        .replace(UNICODE_SPACES, " ")
        .replace('\uFF0C', ',')
        .replace('\uFF1B', ';')
        .replace(UNICODE_MINUS, "-")
        .replace(UNICODE_DASH_BEFORE_DIGIT, "-")

    private fun normalizeBase(input: String): String = normalizeInput(input).trim()

    private fun stripWrappers(text: String): String {
        val wrappers = charArrayOf('(', ')', '[', ']', '{', '}', ' ', ',', ';')
        fun peel(raw: String): String {
            var s = raw.trim(*wrappers)
            while (s.length >= 2 && ((s.startsWith('“') && s.endsWith('”')) || (s.startsWith('«') && s.endsWith('»')))) {
                s = s.substring(1, s.length - 1).trim(*wrappers)
            }
            return s
        }
        var s = peel(text)
        if (s.startsWith("loc:", ignoreCase = true)) {
            s = peel(s.substring(4))
        }
        return s
    }

    private fun pair(lat: String, lng: String): LatLng? =
        checked(lat.toDoubleOrNull() ?: return null, lng.toDoubleOrNull() ?: return null)

    private fun checked(lat: Double, lng: Double): LatLng? {
        if (!Geo.isValid(lat, lng)) return null
        return LatLng(if (lat == 0.0) 0.0 else lat, if (lng == 0.0) 0.0 else lng)
    }

    private fun queryParams(query: String): Map<String, String> =
        query.split('&').filter { '=' in it }
            .associate { decode(it.substringBefore('=')).lowercase(Locale.ROOT) to decode(it.substringAfter('=')) }

    private fun decode(s: String): String =
        try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: IllegalArgumentException) {
            s
        }

    internal const val MAX_PARSE_CHARS = 4_096
    internal const val MAX_FIND_CHARS = 16_384
    internal const val MAX_DMS_CHARS = 128
    private const val MAX_URL_DEPTH = 5
}

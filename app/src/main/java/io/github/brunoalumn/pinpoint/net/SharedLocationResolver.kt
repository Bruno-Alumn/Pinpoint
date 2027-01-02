package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.ParsedLocation
import java.io.IOException
import java.net.MalformedURLException
import java.net.URL
import java.net.URLDecoder
import java.util.Locale

/**
 * Finds the location in text shared from another app. Google Maps shares a short link with no
 * coordinates in it, so its redirects have to be followed to reach the pin.
 */
class SharedLocationResolver(
    private val geocoder: Geocoder,
    private val redirectOf: suspend (String) -> String? = Http::redirectOf,
) {
    /** Throws [IOException] if the answer needs a connection that is not there. */
    suspend fun resolve(text: String): ParsedLocation? {
        val input = if (text.length > MAX_INPUT_CHARS) text.substring(0, MAX_INPUT_CHARS) else text
        CoordinateParser.find(input)?.let { return it }

        // Handle both standalone and prose-embedded geo:0,0?q=... URIs.
        GEO_URI.find(input)?.value?.substringBefore('\n')?.trim()?.let { geo ->
            extractQueryText(geo)?.let { query ->
                lookUp(query)?.let { return it }
            }
        }

        // Collect map-host URLs in prose, prioritizing dedicated map hosts/paths ahead of generic *.google.* links.
        val candidates = URL_TOKEN.findAll(input)
            .map { it.value.trimEnd('.', ',', ')', '>', ';', ']', '"', '\'') }
            .filter(::isMapHost)
            // Android refuses plain http, and all of these hosts answer to https.
            .map { it.replaceFirst(PLAIN_HTTP, "https://") }
            .distinct()
            .sortedBy { if (isDedicatedMapUrl(it)) 0 else 1 }
            .take(MAX_CANDIDATE_URLS)
            .toList()
        if (candidates.isEmpty()) return null

        var lastError: IOException? = null
        for (candidate in candidates) {
            try {
                resolveCandidate(candidate, input)?.let { return it }
            } catch (e: IOException) {
                lastError = e
            }
        }
        lastError?.let { throw it }
        return null
    }

    private suspend fun resolveCandidate(startUrl: String, input: String): ParsedLocation? {
        var url = startUrl
        val visited = hashSetOf(url)
        unwrapConsentUrl(url)?.let { unwrapped ->
            url = unwrapped
            CoordinateParser.parse(url)?.let { return it.copy(label = it.label ?: titleOf(input)) }
            visited.add(url)
        }
        var hops = 0
        while (isMapHost(url) && hops++ < MAX_HOPS) {
            val next = redirectOf(url) ?: break
            url = unwrapConsentUrl(next) ?: next
            CoordinateParser.parse(url)?.let { return it.copy(label = it.label ?: titleOf(input)) }
            if (!visited.add(url)) break
        }
        if (!isMapHost(url) && !url.startsWith("geo:", ignoreCase = true)) return null
        return extractQueryText(url)?.let { lookUp(it) }
    }

    private suspend fun lookUp(query: String): ParsedLocation? {
        // "Name, Street 1, 28001 City" often fails as a whole; the address alone may not.
        val attempts = listOf(query, query.substringAfter(", ", "")).filter { it.isNotBlank() }.distinct()
        for (attempt in attempts) {
            geocoder.search(attempt).firstOrNull()?.let {
                val label = query.substringBefore(',').trim().ifEmpty { it.name }
                return ParsedLocation(it.at, label)
            }
        }
        return null
    }

    private fun extractQueryText(uri: String): String? {
        CoordinateParser.queryText(uri)?.let { return it }
        // Apple Maps links may carry ?address=... without coordinates or ?q=.
        val query = uri.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        val address = query.split('&')
            .firstOrNull { it.substringBefore('=').equals("address", ignoreCase = true) }
            ?.substringAfter('=', "")
            ?: return null
        return try {
            URLDecoder.decode(address, "UTF-8").trim().takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
            address.trim().takeIf { it.isNotEmpty() }
        }
    }

    private fun titleOf(text: String): String? =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && "://" !in it }?.take(80)

    internal companion object {
        const val MAX_HOPS = 6
        const val MAX_CANDIDATE_URLS = 4
        const val MAX_INPUT_CHARS = 8_192
        val GOOGLE = Regex("""(?:[a-z0-9-]+\.)*google\.[a-z]{2,3}(?:\.[a-z]{2})?""")
        val CONSENT_GOOGLE = Regex("""consent\.google\.[a-z]{2,3}(?:\.[a-z]{2})?""")
        val URL_TOKEN = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        val PLAIN_HTTP = Regex("^http://", RegexOption.IGNORE_CASE)
        val GEO_URI = Regex("""geo:\S.*""", RegexOption.IGNORE_CASE)

        internal fun isDedicatedMapUrl(url: String): Boolean {
            val parsed = try {
                URL(url.trim())
            } catch (_: MalformedURLException) {
                return false
            }
            val host = parsed.host.lowercase(Locale.ROOT)
            val path = parsed.path.lowercase(Locale.ROOT)
            return host == "goo.gl" || host.endsWith(".goo.gl") || host == "g.co" || host == "g.page" ||
                host.startsWith("maps.") || host == "osm.org" ||
                host == "openstreetmap.org" || host.endsWith(".openstreetmap.org") ||
                host == "waze.com" || host.endsWith(".waze.com") ||
                host == "share.here.com" || host == "wego.here.com" ||
                path.startsWith("/maps")
        }

        internal fun isMapHost(url: String): Boolean {
            val trimmed = url.trim()
            if ('\\' in trimmed) return false
            val parsed = try {
                URL(trimmed)
            } catch (_: MalformedURLException) {
                return false
            }
            if (!parsed.protocol.equals("http", ignoreCase = true) && !parsed.protocol.equals("https", ignoreCase = true)) {
                return false
            }
            if (parsed.userInfo != null) return false
            val host = parsed.host.lowercase(Locale.ROOT)
            return host == "goo.gl" || host.endsWith(".goo.gl") || host == "g.co" || host == "g.page" ||
                GOOGLE.matches(host) || host == "maps.apple.com" || host == "maps.apple" ||
                host == "osm.org" || host == "openstreetmap.org" || host.endsWith(".openstreetmap.org") ||
                host == "waze.com" || host.endsWith(".waze.com") ||
                host == "bing.com" || host == "www.bing.com" ||
                host == "share.here.com" || host == "wego.here.com"
        }

        /**
         * Unwraps EU/EEA `consent.google.*` interstitial URLs by extracting and validating their
         * `continue=` target, requiring HTTPS and a trusted map host.
         */
        internal fun unwrapConsentUrl(url: String): String? {
            val trimmed = url.trim()
            if ('\\' in trimmed) return null
            val parsed = try {
                URL(trimmed)
            } catch (_: MalformedURLException) {
                return null
            }
            if (!parsed.protocol.equals("https", ignoreCase = true) && !parsed.protocol.equals("http", ignoreCase = true)) {
                return null
            }
            if (parsed.userInfo != null) return null
            val host = parsed.host.lowercase(Locale.ROOT)
            if (!CONSENT_GOOGLE.matches(host)) return null
            val query = parsed.query ?: return null
            val rawTarget = query.split('&')
                .firstOrNull { it.substringBefore('=').equals("continue", ignoreCase = true) }
                ?.substringAfter('=', "")
                ?.takeIf { it.isNotBlank() }
                ?: return null
            val decoded = try {
                URLDecoder.decode(rawTarget, "UTF-8").trim()
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (decoded.isEmpty() || '\\' in decoded) return null
            val target = try {
                URL(decoded)
            } catch (_: MalformedURLException) {
                return null
            }
            if (!target.protocol.equals("https", ignoreCase = true)) return null
            return decoded.takeIf(::isMapHost)
        }
    }
}

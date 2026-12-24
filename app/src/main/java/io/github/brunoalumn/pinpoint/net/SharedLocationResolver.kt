package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.ParsedLocation
import java.io.IOException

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
        CoordinateParser.find(text)?.let { return it }

        if (text.trim().startsWith("geo:", ignoreCase = true)) {
            return CoordinateParser.queryText(text.trim())?.let { lookUp(it) }
        }
        var url = CoordinateParser.firstUrl(text) ?: return null
        var hops = 0
        while (isMapHost(url) && hops++ < MAX_HOPS) {
            url = redirectOf(url) ?: break
            CoordinateParser.parse(url)?.let { return it.copy(label = it.label ?: titleOf(text)) }
        }
        if (!isMapHost(url) && !url.startsWith("geo:", ignoreCase = true)) return null
        return CoordinateParser.queryText(url)?.let { lookUp(it) }
    }

    private suspend fun lookUp(query: String): ParsedLocation? {
        // "Name, Street 1, 28001 City" often fails as a whole; the address alone may not.
        val attempts = listOf(query, query.substringAfter(", ", "")).filter { it.isNotBlank() }
        for (attempt in attempts) {
            geocoder.search(attempt).firstOrNull()?.let {
                return ParsedLocation(it.at, query.substringBefore(',').trim())
            }
        }
        return null
    }

    private fun titleOf(text: String): String? =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && "://" !in it }?.take(80)

    private fun isMapHost(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return false
        val host = lower.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore(':')
        return host == "goo.gl" || host.endsWith(".goo.gl") || host == "g.co" || host == "g.page" ||
            GOOGLE.matches(host) || host == "maps.apple.com" || host == "maps.apple" ||
            host == "osm.org" || host == "openstreetmap.org" || host.endsWith(".openstreetmap.org")
    }

    private companion object {
        const val MAX_HOPS = 6
        val GOOGLE = Regex("""(?:[a-z0-9-]+\.)*google\.[a-z]{2,3}(?:\.[a-z]{2})?""")
    }
}

package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import java.text.Normalizer
import java.util.Locale

@Immutable
data class TagSummary(val tag: String, val count: Int)

@Immutable
enum class LibrarySort(val label: String) {
    RECENT("Recent"),
    NAME_ASC("A–Z"),
    NAME_DESC("Z–A"),
}

@Immutable
sealed interface FavoriteTagFilter {
    data object All : FavoriteTagFilter
    @Immutable
    data class Tag(val name: String) : FavoriteTagFilter
    data object Untagged : FavoriteTagFilter
}

/** Pure tag hygiene and instant search/filter matching across the Library and Search screens. */
object LibraryFilter {
    const val MAX_TAG_LENGTH = 24
    const val MAX_TAGS_PER_PLACE = 6
    val DEFAULT_TAGS: List<String> = listOf("Home", "Work", "Travel", "Food", "Errands")

    private val WHITESPACE = Regex("\\s+")
    private val TOKEN_SPLIT = Regex("\\s+")

    private const val RANK_EXACT = 0
    private const val RANK_PREFIX = 1
    private const val RANK_WORD_PREFIX = 2
    private const val RANK_NAME_SUBSTRING = 3
    private const val RANK_SECONDARY = 4
    private const val RANK_METADATA = 5

    /** Cleans one raw tag (strips leading '#', collapses spaces, caps length). Returns null if empty. */
    fun normalizeTag(raw: String): String? {
        val cleaned = raw
            .trim()
            .trimStart('#')
            .trim()
            .replace(WHITESPACE, " ")
            .take(MAX_TAG_LENGTH)
            .trim()
        return cleaned.ifEmpty { null }
    }

    /** Normalizes, deduplicates (case-insensitively, keeping first-seen casing), and caps a tag list. */
    fun normalizeTags(raw: Iterable<String>): List<String> {
        val seen = LinkedHashMap<String, String>()
        for (item in raw) {
            val clean = normalizeTag(item) ?: continue
            val key = clean.lowercase(Locale.ROOT)
            if (!seen.containsKey(key)) {
                seen[key] = clean
                if (seen.size >= MAX_TAGS_PER_PLACE) break
            }
        }
        return seen.values.toList()
    }

    /** Parses a user-entered tag string (supporting comma-separated entry) into normalized tags. */
    fun parseTagInput(input: String): List<String> =
        normalizeTags(input.split(','))

    /** Collects distinct tags across [favorites], sorted by frequency descending then alphabetically. */
    fun collectTags(favorites: List<Place>): List<TagSummary> {
        val labels = LinkedHashMap<String, String>()
        val counts = LinkedHashMap<String, Int>()
        for (place in favorites) {
            val perPlace = HashSet<String>()
            for (raw in place.tags) {
                val clean = normalizeTag(raw) ?: continue
                val key = clean.lowercase(Locale.ROOT)
                if (perPlace.add(key)) {
                    labels.putIfAbsent(key, clean)
                    counts[key] = (counts[key] ?: 0) + 1
                }
            }
        }
        return counts.entries
            .map { (key, count) ->
                val label = labels.getValue(key)
                TagSummary(label, count) to fold(label)
            }
            .sortedWith(compareByDescending<Pair<TagSummary, String>> { it.first.count }.thenBy { it.second })
            .map { it.first }
    }

    /** Returns user tags first (by frequency), followed by curated defaults not yet present. */
    fun suggestedTags(favorites: List<Place>): List<String> {
        val existing = collectTags(favorites).map { it.tag }
        val keys = existing.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val extras = DEFAULT_TAGS.filter { keys.add(it.lowercase(Locale.ROOT)) }
        return existing + extras
    }

    /** Whether showing an "Untagged" chip is useful (both tagged and untagged favorites exist). */
    fun hasUntagged(favorites: List<Place>): Boolean {
        var sawTagged = false
        var sawUntagged = false
        for (place in favorites) {
            if (place.tags.isEmpty()) sawUntagged = true else sawTagged = true
            if (sawTagged && sawUntagged) return true
        }
        return false
    }

    fun untaggedCount(favorites: List<Place>): Int = favorites.count { it.tags.isEmpty() }

    /** Resolves [filter] back to [FavoriteTagFilter.All] if its selected bucket no longer exists. */
    fun reconcileFilter(favorites: List<Place>, filter: FavoriteTagFilter): FavoriteTagFilter = when (filter) {
        FavoriteTagFilter.All -> FavoriteTagFilter.All
        FavoriteTagFilter.Untagged -> if (hasUntagged(favorites)) filter else FavoriteTagFilter.All
        is FavoriteTagFilter.Tag -> {
            val target = normalizeTag(filter.name)?.lowercase(Locale.ROOT)
            if (target != null && favorites.any { p -> p.tags.any { normalizeTag(it)?.lowercase(Locale.ROOT) == target } }) {
                filter
            } else {
                FavoriteTagFilter.All
            }
        }
    }

    fun sortFavorites(favorites: List<Place>, sort: LibrarySort): List<Place> = when (sort) {
        LibrarySort.RECENT -> favorites
        LibrarySort.NAME_ASC -> favorites.map { it to fold(it.name) }
            .sortedWith(compareBy<Pair<Place, String>> { it.second }.thenByDescending { it.first.savedAt }.thenBy { it.first.id })
            .map { it.first }
        LibrarySort.NAME_DESC -> favorites.map { it to fold(it.name) }
            .sortedWith(compareByDescending<Pair<Place, String>> { it.second }.thenByDescending { it.first.savedAt }.thenBy { it.first.id })
            .map { it.first }
    }

    fun sortRoutes(routes: List<SavedRoute>, sort: LibrarySort): List<SavedRoute> = when (sort) {
        LibrarySort.RECENT -> routes
        LibrarySort.NAME_ASC -> routes.map { it to fold(it.name) }
            .sortedWith(compareBy<Pair<SavedRoute, String>> { it.second }.thenByDescending { it.first.savedAt }.thenBy { it.first.id })
            .map { it.first }
        LibrarySort.NAME_DESC -> routes.map { it to fold(it.name) }
            .sortedWith(compareByDescending<Pair<SavedRoute, String>> { it.second }.thenByDescending { it.first.savedAt }.thenBy { it.first.id })
            .map { it.first }
    }

    fun sortRoutines(routines: List<Routine>, sort: LibrarySort): List<Routine> = when (sort) {
        LibrarySort.RECENT -> routines
        LibrarySort.NAME_ASC -> routines.map { it to fold(it.name) }
            .sortedWith(compareBy<Pair<Routine, String>> { it.second }.thenBy { it.first.id })
            .map { it.first }
        LibrarySort.NAME_DESC -> routines.map { it to fold(it.name) }
            .sortedWith(compareByDescending<Pair<Routine, String>> { it.second }.thenBy { it.first.id })
            .map { it.first }
    }

    fun filterFavorites(
        favorites: List<Place>,
        query: String,
        filter: FavoriteTagFilter = FavoriteTagFilter.All,
    ): List<Place> {
        val targetTag = if (filter is FavoriteTagFilter.Tag) normalizeTag(filter.name)?.lowercase(Locale.ROOT) else null
        val tokens = tokenize(query)
        if (tokens.isEmpty()) {
            return favorites.filter { place -> matchesTagFilter(place, filter, targetTag) }
        }
        val foldedQuery = tokens.joinToString(" ")
        val digitTokens = BooleanArray(tokens.size) { i -> tokens[i].any { it in '0'..'9' } }
        val scored = ArrayList<Scored<Place>>()
        for (place in favorites) {
            if (!matchesTagFilter(place, filter, targetTag)) continue
            val rank = scoreFavorite(place, foldedQuery, tokens, digitTokens)
            if (rank >= 0) scored += Scored(place, rank)
        }
        return finishScored(scored)
    }

    fun filterRoutes(routes: List<SavedRoute>, query: String): List<SavedRoute> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return routes
        val foldedQuery = tokens.joinToString(" ")
        val scored = ArrayList<Scored<SavedRoute>>()
        for (route in routes) {
            val rank = scoreRoute(route, foldedQuery, tokens)
            if (rank >= 0) scored += Scored(route, rank)
        }
        return finishScored(scored)
    }

    fun filterRoutines(routines: List<Routine>, query: String): List<Routine> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return routines
        val foldedQuery = tokens.joinToString(" ")
        val scored = ArrayList<Scored<Routine>>()
        for (routine in routines) {
            val rank = scoreRoutine(routine, foldedQuery, tokens)
            if (rank >= 0) scored += Scored(routine, rank)
        }
        return finishScored(scored)
    }

    fun filterHistory(history: List<HistoryEntry>, query: String): List<HistoryEntry> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return history
        val foldedQuery = tokens.joinToString(" ")
        val digitTokens = BooleanArray(tokens.size) { i -> tokens[i].any { it in '0'..'9' } }
        val scored = ArrayList<Scored<HistoryEntry>>()
        for (entry in history) {
            val rank = scoreHistory(entry, foldedQuery, tokens, digitTokens)
            if (rank >= 0) scored += Scored(entry, rank)
        }
        return finishScored(scored)
    }

    private fun matchesTagFilter(place: Place, filter: FavoriteTagFilter, targetTag: String?): Boolean = when (filter) {
        FavoriteTagFilter.All -> true
        FavoriteTagFilter.Untagged -> place.tags.isEmpty()
        is FavoriteTagFilter.Tag -> targetTag != null && place.tags.any { normalizeTag(it)?.lowercase(Locale.ROOT) == targetTag }
    }

    private fun scoreFavorite(
        place: Place,
        foldedQuery: String,
        tokens: List<String>,
        digitTokens: BooleanArray,
    ): Int {
        val name = fold(place.name)
        var foldedTags: List<String>? = null
        var coords: String? = null
        var allInName = true
        var anyTagHit = false
        for (i in tokens.indices) {
            val tok = tokens[i]
            if (name.contains(tok)) continue
            allInName = false
            val tagTok = if (tok.startsWith('#')) tok.substring(1) else null
            val tags = foldedTags ?: place.tags.map(::fold).also { foldedTags = it }
            val tagHit = tags.any { tag ->
                if (tagTok != null) tag.startsWith(tagTok) else tag.contains(tok)
            }
            if (tagHit) {
                anyTagHit = true
                continue
            }
            if (digitTokens[i]) {
                val c = coords ?: formatCoords(place.at).also { coords = it }
                if (c.contains(tok)) continue
            }
            return -1
        }
        return rankFromFlags(name, foldedQuery, tokens, allInName, secondaryHit = anyTagHit)
    }

    private fun scoreRoute(route: SavedRoute, foldedQuery: String, tokens: List<String>): Int {
        val name = fold(route.name)
        var stops: String? = null
        var meta: String? = null
        var allInName = true
        var anyStopHit = false
        for (tok in tokens) {
            if (name.contains(tok)) continue
            allInName = false
            val stopHay = stops ?: fold(route.stops.mapNotNull { it.name }.joinToString(" ")).also { stops = it }
            if (stopHay.contains(tok)) {
                anyStopHit = true
                continue
            }
            val metaHay = meta ?: routeMeta(route).also { meta = it }
            if (metaHay.contains(tok)) continue
            return -1
        }
        return rankFromFlags(name, foldedQuery, tokens, allInName, secondaryHit = anyStopHit)
    }

    private fun routeMeta(route: SavedRoute): String {
        val loopText = when (route.loop) {
            LoopMode.ONCE -> ""
            LoopMode.LOOP -> "loop"
            LoopMode.PING_PONG -> "both ways back and forth ping-pong ping pong"
        }
        return fold("${route.profile.label} $loopText ${if (route.realisticTrip != null) "realistic" else ""}")
    }

    private fun scoreRoutine(routine: Routine, foldedQuery: String, tokens: List<String>): Int {
        val name = fold(routine.name)
        var steps: String? = null
        var allInName = true
        var anyStepHit = false
        for (tok in tokens) {
            if (name.contains(tok)) continue
            allInName = false
            val stepHay = steps ?: fold(routine.steps.joinToString(" ") { it.name }).also { steps = it }
            if (stepHay.contains(tok)) {
                anyStepHit = true
                continue
            }
            return -1
        }
        return rankFromFlags(name, foldedQuery, tokens, allInName, secondaryHit = anyStepHit)
    }

    private fun scoreHistory(
        entry: HistoryEntry,
        foldedQuery: String,
        tokens: List<String>,
        digitTokens: BooleanArray,
    ): Int {
        val name = fold(entry.name)
        val route = entry.route
        var routeName: String? = null
        var routeProfile: String? = null
        var coords: String? = null
        var allInName = true
        var anyRouteHit = false
        for (i in tokens.indices) {
            val tok = tokens[i]
            if (name.contains(tok)) continue
            allInName = false
            if (route != null) {
                val rName = routeName ?: fold(route.name).also { routeName = it }
                if (rName.contains(tok)) {
                    anyRouteHit = true
                    continue
                }
                val rProfile = routeProfile ?: fold(route.profile.label).also { routeProfile = it }
                if (rProfile.contains(tok)) continue
            }
            if (digitTokens[i]) {
                val c = coords ?: formatCoords(entry.at).also { coords = it }
                if (c.contains(tok)) continue
            }
            return -1
        }
        return rankFromFlags(name, foldedQuery, tokens, allInName, secondaryHit = anyRouteHit)
    }

    private fun rankFromFlags(
        foldedName: String,
        foldedQuery: String,
        tokens: List<String>,
        allInName: Boolean,
        secondaryHit: Boolean,
    ): Int {
        if (foldedName == foldedQuery) return RANK_EXACT
        if (foldedName.startsWith(foldedQuery)) return RANK_PREFIX
        if (allInName) {
            return if (tokens.all { matchesWordStart(foldedName, it) }) RANK_WORD_PREFIX else RANK_NAME_SUBSTRING
        }
        return if (secondaryHit) RANK_SECONDARY else RANK_METADATA
    }

    private fun matchesWordStart(haystack: String, token: String): Boolean {
        var idx = haystack.indexOf(token)
        while (idx >= 0) {
            if (idx == 0 || !haystack[idx - 1].isLetterOrDigit()) return true
            idx = haystack.indexOf(token, idx + 1)
        }
        return false
    }

    private class Scored<T>(val item: T, val rank: Int)

    private fun <T> finishScored(scored: List<Scored<T>>): List<T> {
        if (scored.size <= 1) return scored.map { it.item }
        return scored.sortedBy { it.rank }.map { it.item }
    }

    /** Accent- and case-insensitive folding with a zero-Normalizer fast path for ASCII strings. */
    internal fun fold(input: String): String {
        var allAscii = true
        for (i in input.indices) {
            if (input[i].code >= 0x80) {
                allAscii = false
                break
            }
        }
        if (allAscii) return input.lowercase(Locale.ROOT)
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
        val sb = StringBuilder(normalized.length)
        for (i in normalized.indices) {
            val ch = normalized[i]
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            when (ch) {
                'ø', 'Ø' -> sb.append('o')
                'ł', 'Ł' -> sb.append('l')
                'đ', 'Đ', 'ð', 'Ð' -> sb.append('d')
                'ß', 'ẞ' -> sb.append("ss")
                'æ', 'Æ' -> sb.append("ae")
                'œ', 'Œ' -> sb.append("oe")
                'þ', 'Þ' -> sb.append("th")
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString()
    }

    private fun formatCoords(at: LatLng): String =
        String.format(Locale.US, "%.5f, %.5f", at.lat, at.lng)

    private fun tokenize(query: String): List<String> =
        fold(query.trim()).split(TOKEN_SPLIT).filter { it.isNotEmpty() }
}

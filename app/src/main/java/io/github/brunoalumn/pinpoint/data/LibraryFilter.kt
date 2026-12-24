package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import java.util.Locale

@Immutable
data class TagSummary(val tag: String, val count: Int)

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
            .map { (key, count) -> TagSummary(labels.getValue(key), count) }
            .sortedWith(compareByDescending<TagSummary> { it.count }.thenBy { it.tag.lowercase(Locale.ROOT) })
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
            val target = filter.name.lowercase(Locale.ROOT)
            if (favorites.any { p -> p.tags.any { it.lowercase(Locale.ROOT) == target } }) filter
            else FavoriteTagFilter.All
        }
    }

    fun filterFavorites(
        favorites: List<Place>,
        query: String,
        filter: FavoriteTagFilter = FavoriteTagFilter.All,
    ): List<Place> {
        val tokens = tokenize(query)
        return favorites.filter { place ->
            val matchesTag = when (filter) {
                FavoriteTagFilter.All -> true
                FavoriteTagFilter.Untagged -> place.tags.isEmpty()
                is FavoriteTagFilter.Tag -> place.tags.any { it.equals(filter.name, ignoreCase = true) }
            }
            matchesTag && (tokens.isEmpty() || matchesAll(tokens, buildFavoriteHaystack(place)))
        }
    }

    fun filterRoutes(routes: List<SavedRoute>, query: String): List<SavedRoute> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return routes
        return routes.filter { route ->
            val loopText = when (route.loop) {
                LoopMode.ONCE -> ""
                LoopMode.LOOP -> "loop"
                LoopMode.PING_PONG -> "ping-pong ping pong"
            }
            val stopNames = route.stops.mapNotNull { it.name }.joinToString(" ")
            val haystack = listOf(
                route.name,
                route.profile.label,
                loopText,
                if (route.realisticTrip != null) "realistic" else "",
                stopNames,
            ).joinToString(" ").lowercase(Locale.ROOT)
            matchesAll(tokens, haystack)
        }
    }

    fun filterRoutines(routines: List<Routine>, query: String): List<Routine> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return routines
        return routines.filter { routine ->
            val stepNames = routine.steps.joinToString(" ") { it.name }
            val haystack = "${routine.name} $stepNames".lowercase(Locale.ROOT)
            matchesAll(tokens, haystack)
        }
    }

    fun filterHistory(history: List<HistoryEntry>, query: String): List<HistoryEntry> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return history
        return history.filter { entry ->
            val haystack = buildString {
                append(entry.name)
                append(' ')
                append(formatCoords(entry.at))
                entry.route?.let { r ->
                    append(' ')
                    append(r.name)
                    append(' ')
                    append(r.profile.label)
                }
            }.lowercase(Locale.ROOT)
            matchesAll(tokens, haystack)
        }
    }

    private fun buildFavoriteHaystack(place: Place): String = buildString {
        append(place.name)
        for (tag in place.tags) {
            append(' ')
            append(tag)
            append(" #")
            append(tag)
        }
        append(' ')
        append(formatCoords(place.at))
    }.lowercase(Locale.ROOT)

    private fun formatCoords(at: LatLng): String =
        String.format(Locale.US, "%.5f, %.5f", at.lat, at.lng)

    private fun tokenize(query: String): List<String> =
        query.trim().lowercase(Locale.ROOT).split(TOKEN_SPLIT).filter { it.isNotEmpty() }

    private fun matchesAll(tokens: List<String>, haystack: String): Boolean =
        tokens.all { haystack.contains(it) }
}

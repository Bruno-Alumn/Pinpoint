package io.github.brunoalumn.pinpoint.auto

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.data.Place
import java.util.Locale

/** One logical stop inside a [RoutineTemplate]. Reusing [key] reuses the same matched favorite. */
@Immutable
data class TemplateSlot(
    val key: String,
    val label: String,
    val keywords: List<String>,
    val by: Travel = Travel.TELEPORT,
    val minutes: Int = 30,
    val until: Int? = null,
    val linger: Boolean = true,
)

/** A curated starter blueprint for building common routines quickly. */
@Immutable
data class RoutineTemplate(
    val id: String,
    val name: String,
    val summary: String,
    val atEnd: AtEnd,
    val schedule: Schedule?,
    val slots: List<TemplateSlot>,
)

/** Result of instantiating a [RoutineTemplate] against the user's saved favorites. */
@Immutable
data class TemplateDraft(
    val routine: Routine,
    val matchedPlaces: List<String>,
    val missingCount: Int,
)

/** Built-in routine templates and safe routine duplication helpers. */
object RoutineTemplates {
    private const val MAX_NAME_LENGTH = 80
    private val COPY_SUFFIX = Regex("""\s+\(Copy(?:\s+\d+)?\)$""", RegexOption.IGNORE_CASE)

    val all: List<RoutineTemplate> = listOf(
        RoutineTemplate(
            id = "workday",
            name = "Workday commute",
            summary = "Home → Work → Home",
            atEnd = AtEnd.STAY,
            schedule = Schedule(minute = 8 * 60, days = (1..5).toSet(), on = true),
            slots = listOf(
                TemplateSlot(
                    key = "home",
                    label = "Home",
                    keywords = listOf("home", "house", "apartment", "flat"),
                    by = Travel.TELEPORT,
                    minutes = 20,
                    linger = true,
                ),
                TemplateSlot(
                    key = "work",
                    label = "Work",
                    keywords = listOf("work", "office", "hq", "studio", "campus"),
                    by = Travel.DRIVE,
                    until = 17 * 60 + 30,
                    linger = true,
                ),
                TemplateSlot(
                    key = "home",
                    label = "Home",
                    keywords = listOf("home", "house", "apartment", "flat"),
                    by = Travel.DRIVE,
                    minutes = 0,
                    linger = true,
                ),
            ),
        ),
        RoutineTemplate(
            id = "workday_gym",
            name = "Workday + Gym",
            summary = "Home → Work → Gym → Home",
            atEnd = AtEnd.STAY,
            schedule = Schedule(minute = 7 * 60 + 45, days = setOf(1, 3, 5), on = true),
            slots = listOf(
                TemplateSlot(
                    key = "home",
                    label = "Home",
                    keywords = listOf("home", "house", "apartment", "flat"),
                    by = Travel.TELEPORT,
                    minutes = 15,
                    linger = true,
                ),
                TemplateSlot(
                    key = "work",
                    label = "Work",
                    keywords = listOf("work", "office", "hq", "studio", "campus"),
                    by = Travel.TRANSIT,
                    until = 17 * 60 + 15,
                    linger = true,
                ),
                TemplateSlot(
                    key = "gym",
                    label = "Gym",
                    keywords = listOf("gym", "fitness", "workout", "club", "sport"),
                    by = Travel.WALK,
                    minutes = 60,
                    linger = true,
                ),
                TemplateSlot(
                    key = "home",
                    label = "Home",
                    keywords = listOf("home", "house", "apartment", "flat"),
                    by = Travel.TRANSIT,
                    minutes = 0,
                    linger = true,
                ),
            ),
        ),
        RoutineTemplate(
            id = "weekend",
            name = "Weekend outing",
            summary = "Home → Café → Errands → Home",
            atEnd = AtEnd.STAY,
            schedule = Schedule(minute = 10 * 60 + 30, days = setOf(6, 7), on = true),
            slots = listOf(
                TemplateSlot(
                    key = "home",
                    label = "Home",
                    keywords = listOf("home", "house", "apartment", "flat"),
                    by = Travel.TELEPORT,
                    minutes = 20,
                    linger = true,
                ),
                TemplateSlot(
                    key = "food",
                    label = "Café or food",
                    keywords = listOf("food", "cafe", "café", "coffee", "brunch", "restaurant", "lunch"),
                    by = Travel.WALK,
                    minutes = 90,
                    linger = true,
                ),
                TemplateSlot(
                    key = "errands",
                    label = "Errands",
                    keywords = listOf("errands", "shop", "market", "store", "park", "mall"),
                    by = Travel.WALK,
                    minutes = 45,
                    linger = true,
                ),
                TemplateSlot(
                    key = "home",
                    label = "Home",
                    keywords = listOf("home", "house", "apartment", "flat"),
                    by = Travel.WALK,
                    minutes = 0,
                    linger = true,
                ),
            ),
        ),
        RoutineTemplate(
            id = "city_loop",
            name = "City walk loop",
            summary = "Start → Stop 1 → Stop 2  ·  Repeats continuously",
            atEnd = AtEnd.REPEAT,
            schedule = null,
            slots = listOf(
                TemplateSlot(
                    key = "start",
                    label = "Start",
                    keywords = listOf("travel", "park", "center", "downtown", "home"),
                    by = Travel.TELEPORT,
                    minutes = 10,
                    linger = false,
                ),
                TemplateSlot(
                    key = "stop1",
                    label = "Stop 1",
                    keywords = listOf("food", "cafe", "coffee", "park", "travel"),
                    by = Travel.WALK,
                    minutes = 15,
                    linger = true,
                ),
                TemplateSlot(
                    key = "stop2",
                    label = "Stop 2",
                    keywords = listOf("errands", "park", "travel", "food", "shop"),
                    by = Travel.WALK,
                    minutes = 15,
                    linger = true,
                ),
            ),
        ),
    )

    /** Builds a draft [Routine] from [template], automatically filling slots that match [favorites] by tag or name. */
    fun instantiate(template: RoutineTemplate, favorites: List<Place>): TemplateDraft {
        val resolvedByKey = LinkedHashMap<String, Place?>()
        val usedIds = HashSet<String>()
        val matchedNames = ArrayList<String>()

        for (slot in template.slots) {
            if (slot.key in resolvedByKey) continue
            val match = findFavorite(slot.keywords, favorites, usedIds)
            resolvedByKey[slot.key] = match
            if (match != null) {
                usedIds += match.id
                matchedNames += match.name
            }
        }

        val steps = template.slots.map { slot ->
            val found = resolvedByKey[slot.key]
            Step(
                place = found?.let { Place("", it.name, it.at) },
                by = slot.by,
                linger = slot.linger,
                minutes = slot.minutes,
                until = slot.until,
                hint = if (found == null) slot.label else null,
            )
        }
        val routine = Routine(
            id = "",
            name = template.name,
            steps = steps,
            atEnd = template.atEnd,
            schedule = template.schedule,
        )
        return TemplateDraft(
            routine = routine,
            matchedPlaces = matchedNames,
            missingCount = routine.missingStepCount,
        )
    }

    /** Returns the distinct favorite names that [template] would auto-fill from [favorites]. */
    fun matchedPlaces(template: RoutineTemplate, favorites: List<Place>): List<String> =
        instantiate(template, favorites).matchedPlaces

    /**
     * Creates a copy of [source] with a unique "(Copy)" name and cleared [Routine.id].
     * Any active schedule is paused on the copy so duplicating never creates a duplicate alarm collision.
     */
    fun duplicate(source: Routine, existingNames: Collection<String>): Routine {
        val taken = existingNames.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
        val base = source.name.trim().replace(COPY_SUFFIX, "").ifEmpty { "Routine" }
        var suffix = " (Copy)"
        var n = 2
        while (composeCopyName(base, suffix).lowercase(Locale.ROOT) in taken) {
            suffix = " (Copy $n)"
            n++
        }
        val copyName = composeCopyName(base, suffix)
        return source.copy(
            id = "",
            name = copyName,
            schedule = source.schedule?.let { if (it.on) it.copy(on = false) else it },
        )
    }

    private fun composeCopyName(base: String, suffix: String): String {
        val room = (MAX_NAME_LENGTH - suffix.length).coerceAtLeast(1)
        return base.take(room).trimEnd() + suffix
    }

    private fun findFavorite(keywords: List<String>, favorites: List<Place>, usedIds: Set<String>): Place? {
        if (favorites.isEmpty() || keywords.isEmpty()) return null
        val available = favorites.filter { it.id !in usedIds }
        if (available.isEmpty()) return null
        // 1. Prefer exact case-insensitive tag match (honoring keyword priority order).
        for (kw in keywords) {
            available.firstOrNull { fav -> fav.tags.any { it.equals(kw, ignoreCase = true) } }?.let { return it }
        }
        // 2. Fall back to favorite name match (exact first, then as a whole word, as "Network Rail" is no "Work").
        for (kw in keywords) {
            available.firstOrNull { it.name.trim().equals(kw, ignoreCase = true) }?.let { return it }
        }
        for (kw in keywords) {
            val word = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(kw)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            available.firstOrNull { word.containsMatchIn(it.name) }?.let { return it }
        }
        return null
    }
}

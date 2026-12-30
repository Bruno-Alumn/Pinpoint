package io.github.brunoalumn.pinpoint.auto

import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.data.Library
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.Place

/** Something another app, or a computer over adb, can ask of Pinpoint. */
sealed interface Command {
    data class Run(val routine: Routine) : Command
    data object Pause : Command
    data object Resume : Command
    data object Stop : Command
    data class Invalid(val reason: String) : Command

    companion object {
        const val PREFIX = "io.github.brunoalumn.pinpoint.action."
        private const val MAX_EXTRA_LENGTH = 2_048

        /** [extra] looks up what was sent along: "to", "by", "linger" and "name". */
        fun parse(action: String?, library: Library, extra: (String) -> String?): Command {
            if (action == null || !action.startsWith(PREFIX)) return Invalid("Unknown action")
            return when (action.removePrefix(PREFIX)) {
                "TELEPORT" -> visit(library, extra) { Travel.TELEPORT }
                "GO" -> visit(library, extra) { by ->
                    val raw = by?.trim()?.takeIf { it.isNotEmpty() } ?: "walk"
                    Travel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                }
                "ROUTINE" -> {
                    val name = extra("name")?.trim().orEmpty()
                    if (name.isEmpty()) return Invalid("Missing routine name")
                    if (name.length > MAX_EXTRA_LENGTH) return Invalid("Routine name is too long")
                    val routine = matchByName(library.routines, name) { it.name }
                    when {
                        routine == null -> Invalid("No routine is called \"$name\"")
                        routine.steps.isEmpty() -> Invalid("Routine \"${routine.name}\" has no steps")
                        !routine.isReady -> Invalid("Routine \"${routine.name}\" has unfilled steps")
                        else -> Run(routine)
                    }
                }
                "PAUSE" -> Pause
                "RESUME" -> Resume
                "STOP" -> Stop
                else -> Invalid("Unknown action")
            }
        }

        private fun visit(library: Library, extra: (String) -> String?, travel: (String?) -> Travel?): Command {
            val to = extra("to")?.trim().orEmpty()
            if (to.length > MAX_EXTRA_LENGTH) return Invalid("Destination is too long")
            val place = matchByName(library.favorites, to) { it.name }
                ?: CoordinateParser.parse(to)?.let { Place("", it.label ?: "Dropped pin", it.latLng) }
                ?: return Invalid("\"$to\" is neither a favorite nor coordinates")
            val by = travel(extra("by")) ?: return Invalid("Travel by drive, transit, walk or cycle")
            val linger = extra("linger")?.trim().equals("true", ignoreCase = true)
            return Run(Routine(name = place.name, steps = listOf(Step(place, by = by, linger = linger))))
        }

        private inline fun <T> matchByName(items: List<T>, query: String, nameOf: (T) -> String): T? {
            if (query.isEmpty()) return null
            items.firstOrNull { nameOf(it).equals(query, ignoreCase = true) }?.let { return it }
            val folded = LibraryFilter.fold(query)
            if (folded.isEmpty()) return null
            return items.firstOrNull { LibraryFilter.fold(nameOf(it)) == folded }
        }
    }
}

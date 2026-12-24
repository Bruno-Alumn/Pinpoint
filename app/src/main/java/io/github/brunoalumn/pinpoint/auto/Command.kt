package io.github.brunoalumn.pinpoint.auto

import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.data.Library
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
        val NAMES = listOf("TELEPORT", "GO", "ROUTINE", "PAUSE", "RESUME", "STOP")

        /** [extra] looks up what was sent along: "to", "by", "linger" and "name". */
        fun parse(action: String?, library: Library, extra: (String) -> String?): Command = when (action?.removePrefix(PREFIX)) {
            "TELEPORT" -> visit(library, extra) { Travel.TELEPORT }
            "GO" -> visit(library, extra) { by ->
                val raw = by?.trim()?.takeIf { it.isNotEmpty() } ?: "walk"
                Travel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
            }
            "ROUTINE" -> {
                val name = extra("name")?.trim().orEmpty()
                val routine = library.routines.firstOrNull { it.name.equals(name, ignoreCase = true) }
                when {
                    routine == null -> Invalid("No routine is called \"$name\"")
                    routine.steps.isEmpty() -> Invalid("Routine \"${routine.name}\" has no steps")
                    else -> Run(routine)
                }
            }
            "PAUSE" -> Pause
            "RESUME" -> Resume
            "STOP" -> Stop
            else -> Invalid("Unknown action")
        }

        private fun visit(library: Library, extra: (String) -> String?, travel: (String?) -> Travel?): Command {
            val to = extra("to")?.trim().orEmpty()
            val place = library.favorites.firstOrNull { it.name.equals(to, ignoreCase = true) }
                ?: CoordinateParser.parse(to)?.let { Place("", it.label ?: "Dropped pin", it.latLng) }
                ?: return Invalid("\"$to\" is neither a favorite nor coordinates")
            val by = travel(extra("by")) ?: return Invalid("Travel by drive, transit, walk or cycle")
            val linger = extra("linger")?.trim().equals("true", ignoreCase = true)
            return Run(Routine(name = place.name, steps = listOf(Step(place, by = by, linger = linger))))
        }
    }
}

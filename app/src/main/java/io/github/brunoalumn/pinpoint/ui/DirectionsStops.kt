package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.map.DirectionMarker
import io.github.brunoalumn.pinpoint.map.DirectionMarkerKind

/** Pure multi-stop waypoint manipulation and display helpers for Directions. */
internal object DirectionsStops {
    const val MAX_STOPS = 6

    fun default(): List<Endpoint?> = listOf(null, null)

    fun normalize(waypoints: List<Endpoint?>): List<Endpoint?> = when {
        waypoints.size >= 2 -> waypoints.take(MAX_STOPS)
        waypoints.size == 1 -> listOf(waypoints[0], null)
        else -> default()
    }

    fun resolveOnOpen(
        tab: PanelTab,
        pin: Pin?,
        mapCenter: LatLng,
        favoriteAtCenter: String?,
        here: Endpoint?,
        current: List<Endpoint?>,
        following: Boolean,
    ): List<Endpoint?> {
        val base = normalize(current)
        val focusedLive = here != null && pin == null && following
        if (tab == PanelTab.PIN && !focusedLive) {
            val dest = pin?.let { Endpoint(it.name, it.at) } ?: Endpoint(favoriteAtCenter, mapCenter)
            val origin = (here ?: base.firstOrNull())?.takeIf { Geo.distance(it.at, dest.at) > 5.0 }
            return listOf(origin, dest)
        }
        if (here != null && (base.firstOrNull() == null || focusedLive)) {
            val dest = base.lastOrNull()?.takeIf { Geo.distance(it.at, here.at) > 5.0 }
            return if (focusedLive) {
                listOf(here, dest)
            } else {
                listOf(here) + base.drop(1).dropLast(1) + dest
            }
        }
        return base
    }

    /** True when another intermediate stop can be inserted without stacking empty rows. */
    fun canAddStop(waypoints: List<Endpoint?>): Boolean {
        val base = normalize(waypoints)
        if (base.size >= MAX_STOPS) return false
        return base.subList(1, base.lastIndex).none { it == null }
    }

    /**
     * Adds an intermediate stop slot right before the destination when a destination is already
     * set (preserving destination & "Linger on arrival"), or appends at the end otherwise.
     */
    fun addStop(waypoints: List<Endpoint?>): List<Endpoint?> {
        val base = normalize(waypoints)
        if (!canAddStop(base)) return base
        val out = base.toMutableList()
        val insertAt = if (out.last() != null) out.lastIndex else out.size
        out.add(insertAt, null)
        return out
    }

    fun setAt(waypoints: List<Endpoint?>, index: Int, endpoint: Endpoint): List<Endpoint?> {
        val base = normalize(waypoints)
        if (index !in base.indices) return base
        return base.mapIndexed { i, existing -> if (i == index) endpoint else existing }
    }

    /** Map tap fills the first empty slot (origin, empty intermediate stop, or destination), else moves destination. */
    fun tapAt(waypoints: List<Endpoint?>, endpoint: Endpoint): List<Endpoint?> {
        val base = normalize(waypoints)
        val emptyIndex = base.indexOfFirst { it == null }
        val targetIndex = if (emptyIndex >= 0) emptyIndex else base.lastIndex
        return setAt(base, targetIndex, endpoint)
    }

    fun removeAt(waypoints: List<Endpoint?>, index: Int): List<Endpoint?> {
        val base = normalize(waypoints)
        if (base.size <= 2 || index !in base.indices) return base
        return base.filterIndexed { i, _ -> i != index }
    }

    fun move(waypoints: List<Endpoint?>, fromIndex: Int, toIndex: Int): List<Endpoint?> {
        val base = normalize(waypoints)
        if (fromIndex !in base.indices || toIndex !in base.indices || fromIndex == toIndex) return base
        val out = base.toMutableList()
        val item = out.removeAt(fromIndex)
        out.add(toIndex, item)
        return out
    }

    fun reverse(waypoints: List<Endpoint?>): List<Endpoint?> = normalize(waypoints).reversed()

    fun unnamed(waypoints: List<Endpoint?>): List<LatLng> = waypoints.mapNotNull { end -> end?.at?.takeIf { end.name == null } }

    fun namingOrder(waypoints: List<Endpoint?>, newest: LatLng? = null): List<LatLng> =
        (listOfNotNull(newest) + unnamed(waypoints).filter { it != newest }).distinct()

    fun nameMatching(waypoints: List<Endpoint?>, at: LatLng, name: String): List<Endpoint?> =
        waypoints.map { end -> if (end != null && end.at == at && end.name == null) end.copy(name = name) else end }

    fun readyCoords(waypoints: List<Endpoint?>): List<LatLng>? {
        val base = normalize(waypoints)
        val coords = base.mapNotNull { it?.at }
        return if (coords.size == base.size) coords else null
    }

    fun totalDirectMeters(waypoints: List<Endpoint?>): Double {
        val coords = waypoints.mapNotNull { it?.at }
        var sum = 0.0
        for (i in 0 until coords.lastIndex) sum += Geo.distance(coords[i], coords[i + 1])
        return sum
    }

    fun intermediateStopCount(waypoints: List<Endpoint?>): Int = (waypoints.size - 2).coerceAtLeast(0)

    fun slotHint(index: Int, size: Int): String = when {
        index == 0 -> "Choose where to start"
        index == size - 1 -> "Choose where to go"
        size <= 3 -> "Choose a stop"
        else -> "Choose stop $index"
    }

    fun idlePrompt(waypoints: List<Endpoint?>): Pair<String, String> {
        val base = normalize(waypoints)
        val hasOrigin = base.first() != null
        val hasDest = base.last() != null
        val hasEmptyMiddle = base.subList(1, base.lastIndex).any { it == null }
        return when {
            !hasOrigin && !hasDest -> "Choose two places" to "Tap the map, or tap a line above to search"
            !hasOrigin -> "Choose where to start" to "Tap the map, or tap a line above to search"
            hasEmptyMiddle -> "Choose a stop" to "Tap the map, or tap the empty stop above to search"
            else -> "Choose where to go" to "Tap the map, or tap a line above to search"
        }
    }

    fun routeName(waypoints: List<Endpoint?>, unnamed: String): String {
        val base = normalize(waypoints)
        val origin = base.first()?.name ?: unnamed
        val dest = base.last()?.name ?: unnamed
        val middles = base.subList(1, base.lastIndex)
        return when (middles.size) {
            0 -> "$origin to $dest"
            1 -> {
                val mid = middles.first()?.name
                if (mid != null) "$origin to $dest via $mid" else "$origin to $dest (1 stop)"
            }
            else -> "$origin to $dest (${middles.size} stops)"
        }
    }

    /** Readable option headline for road modes: highlights intermediate stops when present. */
    fun roadOptionTitle(waypoints: List<Endpoint?>, modeLabel: String, suggestionVia: String): String {
        val base = normalize(waypoints)
        val middles = base.subList(1, base.lastIndex).filterNotNull()
        if (middles.isEmpty()) return if (suggestionVia.isBlank()) modeLabel else "Via $suggestionVia"
        val names = middles.mapNotNull { it.name?.takeIf(String::isNotBlank) }
        return when {
            names.isEmpty() -> "${middles.size} ${if (middles.size == 1) "stop" else "stops"}"
            names.size == 1 && middles.size == 1 -> "Via ${names[0]}"
            names.size == 2 && middles.size == 2 -> "Via ${names[0]}, ${names[1]}"
            else -> "Via ${names[0]} + ${middles.size - 1} more"
        }
    }

    fun mapMarkers(waypoints: List<Endpoint?>): List<DirectionMarker> = buildList {
        val last = waypoints.lastIndex
        waypoints.forEachIndexed { i, end ->
            if (end != null) {
                val kind = when (i) {
                    0 -> DirectionMarkerKind.ORIGIN
                    last -> DirectionMarkerKind.DESTINATION
                    else -> DirectionMarkerKind.STOP
                }
                add(DirectionMarker(end.at, kind, stopNumber = if (kind == DirectionMarkerKind.STOP) i else 0))
            }
        }
    }
}

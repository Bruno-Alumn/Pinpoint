package io.github.brunoalumn.pinpoint.core

import kotlinx.serialization.Serializable

/**
 * A way of getting around and how it handles. Speeds are m/s and accelerations m/s².
 * [lateral] is how hard it may corner; null means bends do not slow it down.
 */
@Serializable
enum class TravelMode(
    val label: String,
    val cruise: Double,
    val accel: Double,
    val brake: Double,
    val lateral: Double? = null,
    /** Seconds spent at a stop with the doors open. Zero for anything that is not a ride. */
    val dwell: Double = 0.0,
) {
    WALK("Walk", 1.35, 0.8, 1.2),
    CYCLE("Cycle", 4.5, 0.7, 1.4, 1.8),
    DRIVE("Drive", 14.0, 1.7, 2.2, 2.5),
    BUS("Bus", 11.0, 1.0, 1.2, 1.5, 15.0),
    TRAM("Tram", 11.0, 1.0, 1.1, 1.0, 18.0),
    METRO("Metro", 18.0, 1.0, 1.0, null, 25.0),
    TRAIN("Train", 28.0, 0.5, 0.6, null, 40.0),
    FERRY("Ferry", 8.0, 0.15, 0.2, null, 60.0),
    CABLE("Cable car", 5.0, 0.4, 0.4, null, 20.0);

    val isRide: Boolean get() = dwell > 0
}

/** One stretch of a trip in a single vehicle or on foot, between two points of the path. */
@Serializable
data class TripLeg(
    val mode: TravelMode,
    val from: Int,
    val to: Int,
    val line: String? = null,
    val towards: String? = null,
    val board: String? = null,
    val alight: String? = null,
    val stops: Int = 0,
    /** The operator's colour as 0xRRGGBB. */
    val color: Int? = null,
    val seconds: Double = 0.0,
    /** Local time of day at the stop, such as "12:53". */
    val departs: String? = null,
) {
    /** "bus 25", or "metro" for a line without a name. */
    val vehicle: String get() = listOfNotNull(mode.label.lowercase(), line?.takeIf { it.isNotBlank() }).joinToString(" ")
}

/** Standing still at a point of the path. */
@Serializable
data class Halt(val at: Int, val seconds: Double)

/** How a path is travelled: the speed limit of every segment, and where to stop for how long. */
@Serializable
data class Trip(val legs: List<TripLeg>, val limits: List<Double>, val halts: List<Halt> = emptyList()) {
    fun fits(path: List<RoutePoint>): Boolean = path.size > 1 && limits.size == path.size - 1 &&
        legs.isNotEmpty() && legs.first().from == 0 && legs.last().to == path.lastIndex
}

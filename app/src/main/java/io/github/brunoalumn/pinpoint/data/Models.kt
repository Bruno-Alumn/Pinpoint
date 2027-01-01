package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.core.Trip
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode { SYSTEM, DARK, LIGHT }

@Serializable
enum class MapLayer { STANDARD, DARK, SATELLITE, TERRAIN }

@Serializable
enum class Units { METRIC, IMPERIAL }

/** Who the road snapping plans for, and the pace that goes with it. */
@Serializable
enum class TravelProfile(val label: String, val defaultKmh: Double) {
    FOOT("Walk", 5.0),
    BIKE("Cycle", 20.0),
    CAR("Drive", 60.0),
}

/** The four paces shared by the joystick and the route player. */
enum class Pace(val label: String, val kmh: Double) {
    WALK("Walk", 5.0),
    JOG("Jog", 10.0),
    CYCLE("Cycle", 20.0),
    DRIVE("Drive", 60.0);

    companion object {
        fun nearest(kmh: Double): Pace = when {
            kmh <= 7 -> WALK
            kmh <= 14 -> JOG
            kmh <= 35 -> CYCLE
            else -> DRIVE
        }
    }
}

@Immutable
@Serializable
data class Place(
    val id: String,
    val name: String,
    val at: LatLng,
    val savedAt: Long = 0,
    val tags: List<String> = emptyList(),
)

@Immutable
@Serializable
data class SavedRoute(
    val id: String,
    val name: String,
    /** Stops placed by hand. Empty for an imported track. */
    val stops: List<RoutePoint> = emptyList(),
    /** An imported track, kept as recorded. Hand-placed stops continue from its end. */
    val track: List<RoutePoint> = emptyList(),
    /** The full line to travel: the track, then the (possibly snapped) legs between stops. */
    val path: List<RoutePoint>,
    val snap: Boolean = false,
    val profile: TravelProfile = TravelProfile.FOOT,
    val loop: LoopMode = LoopMode.ONCE,
    val speedKmh: Double = 5.0,
    val savedAt: Long = 0,
    /** How a suggested route is travelled. Null for hand-made and imported ones. */
    val trip: Trip? = null,
    /** Follows [trip] when there is one, instead of holding [speedKmh]. */
    val realistic: Boolean = true,
    /** Wander around the building at the end after arriving. */
    val linger: Boolean = false,
) {
    val realisticTrip: Trip? get() = trip?.takeIf { realistic && it.fits(path) }
}

/** One past session: a place, or a route when [route] is set. */
@Immutable
@Serializable
data class HistoryEntry(
    val id: String,
    val name: String,
    val at: LatLng,
    val usedAt: Long,
    val route: SavedRoute? = null,
)

@Immutable
@Serializable
data class Library(
    val favorites: List<Place> = emptyList(),
    val routes: List<SavedRoute> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val routines: List<Routine> = emptyList(),
)

/** A customizable quick-access speed preset for the floating joystick. */
@Immutable
@Serializable
data class JoystickSpeedPreset(
    val id: String,
    val label: String,
    val kmh: Double,
)

@Immutable
@Serializable
data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** Null follows the theme: Dark in dark mode, Standard in light mode. */
    val layer: MapLayer? = null,
    val units: Units = Units.METRIC,
    val accuracyM: Double = 5.0,
    val autoAltitude: Boolean = true,
    val altitudeM: Double = 0.0,
    val jitter: Boolean = true,
    val stillIntervalMs: Long = 1000,
    val movingIntervalMs: Long = 500,
    /** Whether other apps may control Pinpoint. */
    val commands: Boolean = false,
    /** Check GitHub Releases quietly once a day. */
    val autoCheckUpdates: Boolean = true,
    /** Maximum disk space reserved for cached map and elevation tiles, in megabytes. */
    val mapCacheLimitMb: Int = 100,
    /** Custom quick-access speed presets shown on the floating joystick. */
    val joystickPresets: List<JoystickSpeedPreset> = JoystickSpeedPresets.DEFAULTS,
    /** Show saved favorite places as tappable star pins on the map. */
    val showFavoritesOnMap: Boolean = true,
    /** Default behavior for Linger (building footprint or custom outdoor area radius + pace). */
    val linger: LingerConfig = LingerConfig(),
)

/** How deeply to pre-cache tiles for a visible map area. */
@Immutable
@Serializable
enum class OfflineDetail(val label: String) {
    OVERVIEW("Overview"),
    STREETS("Streets"),
    MAX("Maximum"),
}

/**
 * Visible map viewport in unit-square Web Mercator coordinates ([0, 1] vertically;
 * horizontally unwrapped so [rightX] >= [leftX] even across the antimeridian).
 */
@Immutable
@Serializable
data class OfflineBounds(
    val leftX: Double,
    val topY: Double,
    val rightX: Double,
    val bottomY: Double,
    val center: LatLng,
    val zoom: Double,
)

/** Metadata for a map area the user pre-cached for offline viewing. */
@Immutable
@Serializable
data class OfflineRegion(
    val id: String,
    val name: String,
    val layer: MapLayer = MapLayer.STANDARD,
    val detail: OfflineDetail = OfflineDetail.STREETS,
    val bounds: OfflineBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val tileCount: Int,
    val bytes: Long,
    val savedAt: Long,
    /** How many map parts could not be downloaded, though the server has them. */
    val missing: Int = 0,
)

@Immutable
@Serializable
data class CameraPosition(val center: LatLng, val zoom: Double)

@Immutable
@Serializable
data class JoystickPrefs(
    val x: Int? = null,
    val y: Int? = null,
    val speedKmh: Double = 5.0,
    val collapsed: Boolean = false,
)

@Immutable
@Serializable
data class Prefs(
    val settings: Settings = Settings(),
    val lastPlace: Place? = null,
    /** Whether [lastPlace] was lingered in. */
    val lastLinger: Boolean = false,
    /** Whether the last active session was explicitly paused (real GPS in use) before process death. */
    val lastPaused: Boolean = false,
    /** Where a paused route holds its position, or how far a route or the joystick had got lately. Null while [lastPlace] is still right. */
    val held: Place? = null,
    /** How far along its route [held] is. Null when no route is under way. */
    val heldAlong: RouteProgress? = null,
    /**
     * Whether other apps were last being given a mock position. Cleared when Pinpoint starts without a session to
     * bring back. Up to 1.15.3 it was not, and stored as "injecting", so that name is not to be trusted.
     */
    @SerialName("mocking")
    val injecting: Boolean = false,
    /** The routine under way, if any. */
    val run: RoutineRun? = null,
    /** When the alarm for the next routine is due. */
    val alarmAt: Long? = null,
    val camera: CameraPosition? = null,
    /** Whether the location permission has been asked for once. After that only a tap on "My location" asks. */
    val askedLocation: Boolean = false,
    val joystick: JoystickPrefs = JoystickPrefs(),
    val offlineRegions: List<OfflineRegion> = emptyList(),
)

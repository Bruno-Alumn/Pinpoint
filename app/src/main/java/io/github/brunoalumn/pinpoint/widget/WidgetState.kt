package io.github.brunoalumn.pinpoint.widget

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.routineDetail
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.ui.Format
import kotlin.math.roundToInt

enum class WidgetStatus { ACTIVE, PAUSED, READY, EMPTY }

enum class WidgetLayoutMode { COMPACT, MEDIUM, TALL }

enum class WidgetActionOutcome { HANDLED, OPEN_APP, IGNORED }

@Immutable
data class WidgetHeaderChrome(
    val showPinIcon: Boolean,
    val showBadge: Boolean,
    val showPrimaryPillLabel: Boolean,
    val compactText: Boolean,
    val showFavoriteTags: Boolean = true,
)

@Immutable
sealed interface WidgetPrimaryAction {
    data object Pause : WidgetPrimaryAction
    data object Resume : WidgetPrimaryAction
    data object TeleportLast : WidgetPrimaryAction
    data class TeleportFavorite(val id: String) : WidgetPrimaryAction
    data object OpenApp : WidgetPrimaryAction
}

@Immutable
data class WidgetFavoriteItem(
    val id: String,
    val name: String,
    val tag: String?,
    val active: Boolean,
)

@Immutable
data class WidgetSnapshot(
    val status: WidgetStatus,
    val badgeLabel: String,
    val title: String,
    val subtitle: String,
    val primaryAction: WidgetPrimaryAction,
    val showStop: Boolean,
    val routeProgress: Int?,
    val favorites: List<WidgetFavoriteItem>,
    val hasMoreFavorites: Boolean,
    val contentDescription: String,
    val compactSubtitle: String = subtitle,
)

/**
 * Coarse structural projection of app state so pinned home-screen widgets only re-render
 * when visible information changes, never on high-frequency GPS ticks.
 */
@Immutable
data class WidgetSyncKey(
    val run: RunState,
    val mode: MoveMode,
    val modeLabel: String,
    val name: String,
    val activeFavoriteId: String?,
    val routeProgressBucket: Int?,
    val routeRemainingBucket: Int?,
    val routeFinished: Boolean,
    val joystickSpeedRounded: Int,
    val joystickCruise: Boolean,
    val lingerRadiusRounded: Int?,
    val lingerPending: Boolean,
    val lingerReturning: Boolean,
    val lastPlaceId: String?,
    val lastPlaceName: String?,
    val lastPlaceAt: LatLng? = null,
    val lastLinger: Boolean,
    val idleLingerMode: LingerMode,
    val idleLingerRadiusRounded: Int,
    val units: Units,
    val routineStatus: String?,
    val topFavorites: List<Pair<String, String>>,
    val topFavoriteTags: List<String?>,
    val favoriteCount: Int,
    val fontScaleTenths: Int = 10,
    val routeLap: Int? = null,
)

object WidgetState {
    const val MAX_FAVORITES = 4
    private const val ACTIVE_MATCH_RADIUS_M = 30.0
    private const val PROGRESS_STEP_PCT = 2
    private const val REMAINING_BUCKET_M = 100.0
    /** The bar and the space above it. */
    private const val PROGRESS_DP = 12
    private val MULTI_SPACE = Regex("\\s+")

    fun resolveSizeDp(
        minWidthDp: Int,
        minHeightDp: Int,
        maxWidthDp: Int,
        maxHeightDp: Int,
        landscape: Boolean,
        defaultWidthDp: Int = 280,
        defaultHeightDp: Int = 120,
    ): Pair<Int, Int> {
        val width = if (landscape) {
            maxWidthDp.takeIf { it > 0 } ?: minWidthDp.takeIf { it > 0 } ?: defaultWidthDp
        } else {
            minWidthDp.takeIf { it > 0 } ?: maxWidthDp.takeIf { it > 0 } ?: defaultWidthDp
        }
        val height = if (landscape) {
            minHeightDp.takeIf { it > 0 } ?: maxHeightDp.takeIf { it > 0 } ?: defaultHeightDp
        } else {
            maxHeightDp.takeIf { it > 0 } ?: minHeightDp.takeIf { it > 0 } ?: defaultHeightDp
        }
        return width to height
    }

    /** The layout with the most rows that still fit. The heights are those of the layout files. */
    fun layoutMode(minWidthDp: Int, minHeightDp: Int, fontScale: Float = 1f): WidgetLayoutMode = when {
        minHeightDp < mediumHeight(fontScale) || minWidthDp < 180 -> WidgetLayoutMode.COMPACT
        minHeightDp < tallHeight(fontScale) -> WidgetLayoutMode.MEDIUM
        else -> WidgetLayoutMode.TALL
    }

    /** Whether a route's bar fits too. Without it, the favorites stay whole and the text still says how far along it is. */
    fun roomForProgress(mode: WidgetLayoutMode, minHeightDp: Int, fontScale: Float = 1f): Boolean = when (mode) {
        WidgetLayoutMode.COMPACT -> false
        WidgetLayoutMode.MEDIUM -> minHeightDp >= mediumHeight(fontScale) + PROGRESS_DP
        WidgetLayoutMode.TALL -> minHeightDp >= tallHeight(fontScale) + PROGRESS_DP
    }

    /** Whether a second line fits below the title. In a single row with large text it would be cut in half. */
    fun roomForSubtitle(mode: WidgetLayoutMode, minHeightDp: Int, fontScale: Float = 1f): Boolean =
        mode != WidgetLayoutMode.COMPACT || minHeightDp >= 54 + 36 * (scaleOf(fontScale) - 1f)

    private fun mediumHeight(fontScale: Float) = 114 + 50 * (scaleOf(fontScale) - 1f)
    private fun tallHeight(fontScale: Float) = 190 + 95 * (scaleOf(fontScale) - 1f)

    private fun scaleOf(fontScale: Float) = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2f) else 1f

    /** The places for favorites to use, in order. With large text one takes a whole row, as two would show only a few letters. */
    fun favoriteSlots(minWidthDp: Int, mode: WidgetLayoutMode, fontScale: Float = 1f): List<Int> {
        val oneInARow = minWidthDp / scaleOf(fontScale) < 160
        return when (mode) {
            WidgetLayoutMode.COMPACT -> emptyList()
            WidgetLayoutMode.MEDIUM -> if (minWidthDp / scaleOf(fontScale) >= 290) listOf(0, 1, 2) else if (oneInARow) listOf(0) else listOf(0, 1)
            WidgetLayoutMode.TALL -> if (oneInARow) listOf(0, 2) else listOf(0, 1, 2, 3)
        }
    }

    /**
     * Adapts header chrome for narrow 2x1 / 3x1 launcher cells and large (1.5x–2x) font scales
     * so the place name and subtitle stay readable instead of getting squeezed behind the badge
     * and "Teleport" pill label.
     */
    fun headerChrome(widthDp: Int, fontScale: Float = 1f): WidgetHeaderChrome {
        val scale = scaleOf(fontScale)
        val effectiveWidthDp = (widthDp / scale).roundToInt()
        val showTags = scale < 1.4f
        return when {
            effectiveWidthDp < 190 -> WidgetHeaderChrome(
                showPinIcon = false,
                showBadge = false,
                showPrimaryPillLabel = false,
                compactText = true,
                showFavoriteTags = showTags,
            )
            effectiveWidthDp < 240 -> WidgetHeaderChrome(
                showPinIcon = true,
                showBadge = false,
                showPrimaryPillLabel = false,
                compactText = true,
                showFavoriteTags = showTags,
            )
            else -> WidgetHeaderChrome(
                showPinIcon = true,
                showBadge = true,
                showPrimaryPillLabel = true,
                compactText = false,
                showFavoriteTags = showTags,
            )
        }
    }

    fun subtitleForWidth(snapshot: WidgetSnapshot, widthDp: Int, fontScale: Float = 1f): String =
        if (headerChrome(widthDp, fontScale).compactText) snapshot.compactSubtitle else snapshot.subtitle

    fun headerContentDescription(snapshot: WidgetSnapshot): String =
        "${snapshot.contentDescription}. Open Pinpoint"

    fun favoriteContentDescription(fav: WidgetFavoriteItem): String =
        if (fav.active) "${fav.name}, active" else "Teleport to favorite ${fav.name}"

    internal fun executeAction(
        action: String?,
        favoriteId: String?,
        sessionActive: Boolean,
        hasMockAccess: () -> Boolean,
        startLast: () -> Boolean,
        firstFavorite: () -> Place?,
        findFavorite: (String) -> Place?,
        teleportPlace: (Place) -> Boolean,
        pauseSession: () -> Unit,
        resumeSession: () -> Unit,
        stopSession: () -> Unit,
    ): WidgetActionOutcome = when (action) {
        PinpointWidget.ACTION_TELEPORT_LAST -> {
            if (!hasMockAccess()) {
                WidgetActionOutcome.OPEN_APP
            } else if (startLast() || firstFavorite()?.let(teleportPlace) == true) {
                WidgetActionOutcome.HANDLED
            } else {
                WidgetActionOutcome.OPEN_APP
            }
        }
        PinpointWidget.ACTION_TELEPORT_FAVORITE -> {
            if (!hasMockAccess()) {
                WidgetActionOutcome.OPEN_APP
            } else {
                val place = favoriteId?.let(findFavorite)
                if (place != null && teleportPlace(place)) WidgetActionOutcome.HANDLED else WidgetActionOutcome.OPEN_APP
            }
        }
        PinpointWidget.ACTION_PAUSE -> {
            pauseSession()
            WidgetActionOutcome.HANDLED
        }
        PinpointWidget.ACTION_RESUME -> {
            if (!hasMockAccess()) {
                if (sessionActive) stopSession()
                WidgetActionOutcome.OPEN_APP
            } else if (sessionActive) {
                resumeSession()
                WidgetActionOutcome.HANDLED
            } else if (startLast() || firstFavorite()?.let(teleportPlace) == true) {
                WidgetActionOutcome.HANDLED
            } else {
                WidgetActionOutcome.OPEN_APP
            }
        }
        PinpointWidget.ACTION_STOP -> {
            stopSession()
            WidgetActionOutcome.HANDLED
        }
        else -> WidgetActionOutcome.IGNORED
    }

    fun snapshot(
        state: MockState,
        prefs: Prefs,
        favorites: List<Place>,
        routineStatus: String? = null,
    ): WidgetSnapshot {
        val units = prefs.settings.units
        val activeAt = activeAnchor(state)
        val topFavorites = favorites.take(MAX_FAVORITES).map { place ->
            WidgetFavoriteItem(
                id = place.id,
                name = cleanSingleLine(place.name).ifEmpty { Format.coordinates(place.at, digits = 4) },
                tag = place.tags.firstOrNull()?.let(::cleanSingleLine)?.takeIf { it.isNotEmpty() },
                active = state.active && activeAt != null && isSameSpot(activeAt, place.at),
            )
        }
        val hasMore = favorites.size > MAX_FAVORITES
        val progress = routeProgressPercent(state)
        val routine = routineStatus?.let { routineDetail(cleanSingleLine(it), cleanSingleLine(state.name)) }

        return when (state.run) {
            RunState.RUNNING -> {
                val title = cleanSingleLine(state.name).ifEmpty { "Mock location" }
                val subtitle = activeSubtitle(state, units, routine)
                WidgetSnapshot(
                    status = WidgetStatus.ACTIVE,
                    badgeLabel = "LIVE",
                    title = title,
                    subtitle = subtitle,
                    primaryAction = WidgetPrimaryAction.Pause,
                    showStop = true,
                    routeProgress = progress,
                    favorites = topFavorites,
                    hasMoreFavorites = hasMore,
                    contentDescription = "Pinpoint live at $title. $subtitle",
                    compactSubtitle = activeCompactSubtitle(state, units, routine, subtitle),
                )
            }
            RunState.PAUSED -> {
                val title = cleanSingleLine(state.name).ifEmpty { "Mock location" }
                val subtitle = pausedSubtitle(state, progress, routine)
                WidgetSnapshot(
                    status = WidgetStatus.PAUSED,
                    badgeLabel = "PAUSED",
                    title = title,
                    subtitle = subtitle,
                    primaryAction = WidgetPrimaryAction.Resume,
                    showStop = true,
                    routeProgress = progress,
                    favorites = topFavorites,
                    hasMoreFavorites = hasMore,
                    contentDescription = "Pinpoint paused at $title. $subtitle",
                    compactSubtitle = pausedCompactSubtitle(state, progress, routine, subtitle),
                )
            }
            RunState.IDLE -> {
                val last = prefs.lastPlace
                val firstFav = favorites.firstOrNull()
                val lingerSettings = prefs.settings.linger.sanitized()
                when {
                    last != null -> {
                        val title = cleanSingleLine(last.name).ifEmpty { Format.coordinates(last.at, digits = 4) }
                        val subtitle = when {
                            !prefs.lastLinger -> "Last place · Ready"
                            lingerSettings.mode == LingerMode.AREA ->
                                "Last place · Area · ${Format.radius(lingerSettings.radiusM, units)}"
                            else -> "Last place · Linger"
                        }
                        val compactSub = when {
                            !prefs.lastLinger -> "Ready"
                            lingerSettings.mode == LingerMode.AREA ->
                                "Area · ${Format.radius(lingerSettings.radiusM, units)}"
                            else -> "Linger"
                        }
                        WidgetSnapshot(
                            status = WidgetStatus.READY,
                            badgeLabel = "READY",
                            title = title,
                            subtitle = subtitle,
                            primaryAction = WidgetPrimaryAction.TeleportLast,
                            showStop = false,
                            routeProgress = null,
                            favorites = topFavorites,
                            hasMoreFavorites = hasMore,
                            contentDescription = "Pinpoint ready. Tap Teleport to go to $title",
                            compactSubtitle = compactSub,
                        )
                    }
                    firstFav != null -> {
                        val title = cleanSingleLine(firstFav.name).ifEmpty { Format.coordinates(firstFav.at, digits = 4) }
                        val firstTag = firstFav.tags.firstOrNull()?.let(::cleanSingleLine)?.takeIf { it.isNotEmpty() }
                        val subtitle = firstTag?.let { "$it · Ready" } ?: "Favorite · Ready"
                        WidgetSnapshot(
                            status = WidgetStatus.READY,
                            badgeLabel = "READY",
                            title = title,
                            subtitle = subtitle,
                            primaryAction = WidgetPrimaryAction.TeleportFavorite(firstFav.id),
                            showStop = false,
                            routeProgress = null,
                            favorites = topFavorites,
                            hasMoreFavorites = hasMore,
                            contentDescription = "Pinpoint ready. Tap Teleport to go to $title",
                            compactSubtitle = firstTag ?: "Ready",
                        )
                    }
                    else -> WidgetSnapshot(
                        status = WidgetStatus.EMPTY,
                        badgeLabel = "OFF",
                        title = "Pinpoint",
                        subtitle = "Open app to pick a place",
                        primaryAction = WidgetPrimaryAction.OpenApp,
                        showStop = false,
                        routeProgress = null,
                        favorites = emptyList(),
                        hasMoreFavorites = false,
                        contentDescription = "Pinpoint inactive. Tap to open app and choose a place",
                        compactSubtitle = "Pick a place",
                    )
                }
            }
        }
    }

    /** How long after the last refresh the next one may come. Only progress along a route can wait. */
    fun refreshGapMs(shown: WidgetSyncKey?, next: WidgetSyncKey, screenOn: Boolean): Long {
        val progressOnly = shown != null &&
            shown.copy(routeProgressBucket = next.routeProgressBucket, routeRemainingBucket = next.routeRemainingBucket) == next
        return when {
            !progressOnly -> 0L
            screenOn -> 3_000L
            else -> 30_000L
        }
    }

    fun syncKey(
        state: MockState,
        prefs: Prefs,
        favorites: List<Place>,
        routineStatus: String? = null,
        fontScale: Float = 1f,
    ): WidgetSyncKey {
        val activeAt = activeAnchor(state)
        val top = favorites.take(MAX_FAVORITES)
        val matchedFavId = if (state.active && activeAt != null) {
            top.firstOrNull { isSameSpot(activeAt, it.at) }?.id
        } else {
            null
        }
        val pct = routeProgressPercent(state)
        val quantizedPct = pct?.let { ((it / PROGRESS_STEP_PCT) * PROGRESS_STEP_PCT).coerceIn(0, 100) }
        val remainingBucket = state.route?.let { r ->
            if (r.remaining.isFinite()) (r.remaining.coerceAtLeast(0.0) / REMAINING_BUCKET_M).roundToInt() else 0
        }
        val speedRounded = if (state.joystick.speedKmh.isFinite()) (state.joystick.speedKmh * 10.0).roundToInt() else 0
        val idleLinger = prefs.settings.linger.sanitized()
        val fontTenths = if (fontScale.isFinite()) (fontScale.coerceIn(0.5f, 3f) * 10f).roundToInt() else 10
        return WidgetSyncKey(
            run = state.run,
            mode = state.mode,
            modeLabel = state.modeLabel,
            name = state.name,
            activeFavoriteId = matchedFavId,
            routeProgressBucket = quantizedPct,
            routeRemainingBucket = remainingBucket,
            routeFinished = state.route?.finished == true,
            joystickSpeedRounded = speedRounded,
            joystickCruise = state.joystick.cruise,
            lingerRadiusRounded = state.lingerRadiusM?.takeIf { it.isFinite() }?.roundToInt(),
            lingerPending = state.lingerAt != null,
            lingerReturning = state.lingerReturning,
            lastPlaceId = prefs.lastPlace?.id,
            lastPlaceName = prefs.lastPlace?.name,
            lastPlaceAt = prefs.lastPlace?.at,
            lastLinger = prefs.lastLinger,
            idleLingerMode = idleLinger.mode,
            idleLingerRadiusRounded = idleLinger.radiusM.roundToInt(),
            units = prefs.settings.units,
            routineStatus = routineStatus,
            topFavorites = top.map { it.id to it.name },
            topFavoriteTags = top.map { it.tags.firstOrNull() },
            favoriteCount = favorites.size,
            fontScaleTenths = fontTenths,
            routeLap = state.route?.lap,
        )
    }

    internal fun routeProgressPercent(state: MockState): Int? {
        if (state.mode != MoveMode.ROUTE) return null
        val route = state.route ?: return null
        if (route.finished) return 100
        val total = route.travelled + route.remaining
        if (!total.isFinite() || total <= 0.0 || !route.travelled.isFinite()) return 0
        return ((route.travelled / total) * 100.0).roundToInt().coerceIn(0, 100)
    }

    private fun activeSubtitle(state: MockState, units: Units, routineStatus: String?): String {
        val cleanRoutine = routineStatus?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanRoutine != null) return cleanRoutine
        return when (state.mode) {
            MoveMode.ROUTE -> {
                val route = state.route
                when {
                    route == null -> state.modeLabel
                    route.finished -> "Arrived"
                    else -> {
                        val pct = routeProgressPercent(state) ?: 0
                        val rem = Format.distance(route.remaining, units)
                        val lapPrefix = if (route.lap > 1) "Lap ${route.lap} · " else ""
                        "${state.modeLabel} · $lapPrefix$pct% · $rem left"
                    }
                }
            }
            MoveMode.JOYSTICK -> {
                val speed = Format.speedFine(state.joystick.speedKmh, units)
                if (state.joystick.cruise) "Cruise · $speed" else "Joystick · $speed"
            }
            MoveMode.LINGER -> {
                val radiusText = state.lingerRadiusM?.let { Format.radius(it, units) }
                when {
                    state.lingerReturning && radiusText != null -> "Walking back · $radiusText"
                    state.lingerReturning -> "Walking back"
                    radiusText != null -> "${state.modeLabel} · $radiusText"
                    else -> state.modeLabel
                }
            }
            MoveMode.PINNED -> state.modeLabel
        }
    }

    private fun pausedSubtitle(state: MockState, progress: Int?, routineStatus: String?): String {
        val cleanRoutine = routineStatus?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanRoutine != null) return "Paused · $cleanRoutine"
        return when (state.mode) {
            MoveMode.ROUTE -> {
                val lapPrefix = state.route?.lap?.takeIf { it > 1 }?.let { "Lap $it · " }.orEmpty()
                if (progress != null) "Paused · $lapPrefix$progress%" else "Paused on route"
            }
            MoveMode.LINGER, MoveMode.JOYSTICK, MoveMode.PINNED -> "Paused · Real GPS active"
        }
    }

    private fun activeCompactSubtitle(
        state: MockState,
        units: Units,
        routineStatus: String?,
        fallback: String,
    ): String {
        val cleanRoutine = routineStatus?.let(::cleanSingleLine)?.takeIf { it.isNotEmpty() }
        if (cleanRoutine != null) return cleanRoutine
        return when (state.mode) {
            MoveMode.ROUTE -> {
                val route = state.route
                when {
                    route == null -> fallback
                    route.finished -> "Arrived"
                    else -> {
                        val pct = routeProgressPercent(state) ?: 0
                        if (route.lap > 1) "Lap ${route.lap} · $pct%"
                        else "$pct% · ${Format.distance(route.remaining, units)}"
                    }
                }
            }
            MoveMode.LINGER -> {
                val radiusText = state.lingerRadiusM?.let { Format.radius(it, units) }
                when {
                    state.lingerReturning && radiusText != null -> "Walking back · $radiusText"
                    state.lingerReturning -> "Walking back"
                    radiusText != null -> "Area · $radiusText"
                    else -> fallback
                }
            }
            else -> fallback
        }
    }

    private fun pausedCompactSubtitle(
        state: MockState,
        progress: Int?,
        routineStatus: String?,
        fallback: String,
    ): String {
        val cleanRoutine = routineStatus?.let(::cleanSingleLine)?.takeIf { it.isNotEmpty() }
        if (cleanRoutine != null) return "Paused · $cleanRoutine"
        return when (state.mode) {
            MoveMode.ROUTE -> {
                val lapPrefix = state.route?.lap?.takeIf { it > 1 }?.let { "Lap $it · " }.orEmpty()
                if (progress != null) "Paused · $lapPrefix$progress%" else "Paused"
            }
            MoveMode.LINGER, MoveMode.PINNED, MoveMode.JOYSTICK -> "Paused · Real GPS"
        }
    }

    private fun cleanSingleLine(value: String): String =
        value.trim().replace(MULTI_SPACE, " ")

    private fun activeAnchor(state: MockState): LatLng? = when (state.mode) {
        MoveMode.LINGER -> state.origin ?: state.position
        else -> state.position ?: state.origin
    }

    private fun isSameSpot(a: LatLng, b: LatLng): Boolean {
        val dist = Geo.distance(a, b)
        return dist.isFinite() && dist <= ACTIVE_MATCH_RADIUS_M
    }
}

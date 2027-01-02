package io.github.brunoalumn.pinpoint.ui

import android.content.ClipData
import android.os.Build
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.auto.routineDetail
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RouteFix
import io.github.brunoalumn.pinpoint.core.RouteProfileBuilder
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.BuildingLookupState
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RouteStatus
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.net.NoWay
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import io.github.brunoalumn.pinpoint.ui.theme.tabularLtr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Lightweight wall-clock ticker for ETA arrival displays (refreshes every 15 s while visible). */
@Composable
internal fun rememberClockMillis(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000L)
        }
    }
    return now
}

@Composable
private fun TabRow(vm: MainViewModel) = Segmented(
    listOf(PanelTab.PIN to "Pin", PanelTab.ROUTE to "Route"),
    vm.tab,
    vm::choose,
    Modifier.fillMaxWidth(),
    mapOf(PanelTab.PIN to Icons.Rounded.Place, PanelTab.ROUTE to Icons.Rounded.Route),
)

/**
 * Low-frequency projection of [MockState] for [PinPanel], [RouteEditorPanel], and [ActiveSession]
 * so 2–5 Hz position/bearing jitter ticks never recompose static dock controls.
 */
@Immutable
internal data class DockSessionState(
    val active: Boolean,
    val injecting: Boolean,
    val paused: Boolean,
    val mode: MoveMode,
    val modeLabel: String,
    val name: String,
    val buildingLookup: BuildingLookupState,
    val hasBuilding: Boolean,
    val lingerActive: Boolean,
    val lingerRadiusM: Double?,
    val lingerReturning: Boolean,
    val moving: Boolean,
    val formattedSpeed: String?,
) {
    companion object {
        fun from(s: MockState, units: Units): DockSessionState {
            val returningToZone = s.lingerReturning || (
                s.mode == MoveMode.LINGER &&
                    s.origin != null &&
                    s.lingerRadiusM != null &&
                    s.position != null &&
                    Geo.distance(s.origin, s.position) > s.lingerRadiusM + 2.0
                )
            val speed = if (s.speedMps > 0.0 && s.mode != MoveMode.LINGER) {
                if (s.mode == MoveMode.JOYSTICK) Format.speedFine(s.speedMps * 3.6, units)
                else Format.speed(s.speedMps * 3.6, units)
            } else {
                null
            }
            return DockSessionState(
                active = s.active,
                injecting = s.injecting,
                paused = s.run == RunState.PAUSED,
                mode = s.mode,
                modeLabel = s.modeLabel,
                name = s.name,
                buildingLookup = s.buildingLookup,
                hasBuilding = s.building != null,
                lingerActive = s.active && (s.mode == MoveMode.LINGER || s.lingerAt != null),
                lingerRadiusM = s.lingerRadiusM,
                lingerReturning = returningToZone,
                moving = s.speedMps > 0.0,
                formattedSpeed = speed,
            )
        }
    }
}

private fun currentInjectingPosition(vm: MainViewModel): io.github.brunoalumn.pinpoint.core.LatLng? =
    vm.session.state.value.let { if (it.injecting) it.position else null }

/** Unified active-session bar promoted above planning controls so live spoofing is unmistakable. */
@Composable
private fun ActiveSession(vm: MainViewModel, session: DockSessionState, units: Units, modifier: Modifier = Modifier) {
    val paused = session.paused
    val routine by vm.runner.status.collectAsStateWithLifecycle()
    val doing = routine?.text?.let { routineDetail(it, session.name) }
    val detail = when {
        paused && session.mode != MoveMode.ROUTE -> "Paused · Real location in use"
        paused && session.mode == MoveMode.ROUTE -> "Paused · Holding position"
        doing != null -> doing
        (session.lingerActive && session.mode != MoveMode.LINGER) || session.buildingLookup == BuildingLookupState.SEARCHING ->
            "Finding building outline…"
        session.mode == MoveMode.LINGER -> {
            val movement = when {
                !session.moving -> "Resting"
                else -> "Walking"
            }
            val radius = session.lingerRadiusM
            when {
                session.lingerReturning -> if (session.hasBuilding) "Walking back inside" else "Walking back"
                radius != null -> "$movement within ${Format.radius(radius, units)}"
                session.hasBuilding -> "$movement inside"
                else -> "$movement nearby"
            }
        }
        session.formattedSpeed != null -> "${session.modeLabel} · ${session.formattedSpeed}"
        else -> session.modeLabel
    }
    LiveSessionBar(
        title = session.name,
        detail = detail,
        paused = paused,
        onRecenter = vm::focusMock,
        onTogglePause = { if (paused) vm.session.resume() else vm.session.pause() },
        onStop = vm::stop,
        modifier = modifier,
        onSkip = if (routine?.staying == true) vm.runner::skip else null,
    )
}

@Composable
internal fun PinPanel(vm: MainViewModel, session: DockSessionState, settings: Settings) {
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val library by vm.store.library.collectAsStateWithLifecycle()
    val target by remember { derivedStateOf { vm.target } }
    val pin = vm.pin
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    val lingeringNow = session.lingerActive

    // Focused live dock: keep chrome compact around LiveSessionBar while centered on the active mock dot.
    if (session.injecting && pin == null && vm.following && allowed) {
        ActiveSession(vm, session, settings.units)
        if (lingeringNow) {
            LingerControls(
                config = settings.linger,
                open = vm.lingerOptionsOpen,
                onToggleOpen = { vm.lingerOptionsOpen = !vm.lingerOptionsOpen },
                buildingLookup = session.buildingLookup,
                hasBuilding = session.hasBuilding,
                paused = session.paused,
                units = settings.units,
                previewRadiusM = vm.lingerRadiusPreviewM,
                onPreviewRadius = vm::previewLingerRadius,
                onChange = vm::updateLinger,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        EvenRow(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            PinpointChip("Directions", false, vm::openDirections, icon = Icons.Rounded.Directions)
            PinpointChip("Draw route", false, { vm.choose(PanelTab.ROUTE) }, icon = Icons.Rounded.Route)
        }
        return
    }

    if (session.active) {
        ActiveSession(vm, session, settings.units, Modifier.padding(bottom = 10.dp))
        if (lingeringNow) {
            LingerControls(
                config = settings.linger,
                open = vm.lingerOptionsOpen,
                onToggleOpen = { vm.lingerOptionsOpen = !vm.lingerOptionsOpen },
                buildingLookup = session.buildingLookup,
                hasBuilding = session.hasBuilding,
                paused = session.paused,
                units = settings.units,
                previewRadiusM = vm.lingerRadiusPreviewM,
                onPreviewRadius = vm::previewLingerRadius,
                onChange = vm::updateLinger,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
    }
    TabRow(vm)

    val favorite = remember(library.favorites, target, pin?.favoriteId) {
        pin?.favoriteId?.let { id -> library.favorites.firstOrNull { it.id == id } } ?: vm.store.favoriteAt(target)
    }
    val saved = favorite != null
    Row(Modifier.padding(top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (vm.opening) {
                    CircularProgressIndicator(
                        Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    when {
                        vm.opening -> "Opening shared location…"
                        pin == null -> "Map center"
                        else -> pin.name ?: "Dropped pin"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .clip(MaterialTheme.shapes.extraSmall)
                    .heightIn(min = 44.dp)
                    .clickable(onClickLabel = "Copy coordinates", role = Role.Button) {
                        scope.launch {
                            clipboard.setClipEntry(ClipData.newPlainText("Coordinates", Format.coordinates(target)).toClipEntry())
                            // From Android 13 the system shows its own confirmation.
                            if (Build.VERSION.SDK_INT < 33) vm.notices.trySend(Notice("Coordinates copied"))
                        }
                    }
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    Format.coordinates(target),
                    style = MaterialTheme.typography.bodyMedium.tabularLtr,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            if (favorite != null && favorite.tags.isNotEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .clickable(onClickLabel = "Edit favorite tags", role = Role.Button) {
                            vm.editingFavoriteId = favorite.id
                        }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        favorite.tags.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        PlainIconButton(
            if (saved) Icons.Rounded.Star else Icons.Rounded.StarBorder,
            if (saved) "Remove from favorites" else "Add to favorites",
            vm::toggleFavorite,
            tint = if (saved) MaterialTheme.extra.star else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (pin != null) PlainIconButton(Icons.Rounded.Close, "Clear pin", vm::clearPin)
    }

    if (allowed) {
        val fontScale = LocalDensity.current.fontScale
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val primaryLabel = if (session.active) "Move here" else "Teleport"
            val lingerIcon = if (settings.linger.mode == LingerMode.AREA) Icons.Rounded.Radar else Icons.Rounded.Apartment
            if (shouldStackPinActions(maxWidth.value, fontScale)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        primaryLabel,
                        Icons.Rounded.NearMe,
                        { vm.teleport() },
                        Modifier.fillMaxWidth(),
                        enabled = !vm.opening,
                        maxLines = 2,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SecondaryButton(
                            "Linger",
                            { vm.teleport(linger = true) },
                            Modifier.weight(1f),
                            icon = lingerIcon,
                            enabled = !vm.opening,
                            maxLines = 2,
                        )
                        TonalIconButton(Icons.Rounded.Directions, "Directions", vm::openDirections, enabled = !vm.opening)
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    PrimaryButton(
                        primaryLabel,
                        Icons.Rounded.NearMe,
                        { vm.teleport() },
                        Modifier.weight(1f),
                        enabled = !vm.opening,
                    )
                    SecondaryButton(
                        "Linger",
                        { vm.teleport(linger = true) },
                        icon = lingerIcon,
                        enabled = !vm.opening,
                    )
                    TonalIconButton(Icons.Rounded.Directions, "Directions", vm::openDirections, enabled = !vm.opening)
                }
            }
        }
    } else {
        SetupCard(vm.access, context)
    }
}

/** Shown in place of the main action until Android accepts mock fixes from Pinpoint. */
@Composable
fun SetupCard(access: MockAccess, context: android.content.Context, modifier: Modifier = Modifier) {
    var developer by remember { mutableStateOf(access.developerOptionsEnabled()) }
    LifecycleResumeEffect(access) {
        developer = access.developerOptionsEnabled()
        onPauseOrDispose { }
    }
    Column(modifier.fillMaxWidth().padding(4.dp)) {
        Text(
            if (developer) "One step before your first teleport" else "Step 1 of 2 · Enable Developer options",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            if (developer) {
                "In Developer options, tap \"Select mock location app\" and choose Pinpoint."
            } else {
                "Open About phone and tap \"Build number\" seven times. Then return to choose Pinpoint under \"Select mock location app\"."
            },
            Modifier.padding(top = 4.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (developer) {
            PrimaryButton("Open Developer options", null, { MockAccess.openDeveloperOptions(context) }, Modifier.fillMaxWidth(), maxLines = 2)
        } else {
            PrimaryButton("Open About phone", null, { MockAccess.openAboutPhone(context) }, Modifier.fillMaxWidth(), maxLines = 2)
            SecondaryButton(
                "Open Developer options",
                { MockAccess.openDeveloperOptions(context) },
                Modifier.fillMaxWidth().padding(top = 8.dp),
                maxLines = 2,
            )
        }
    }
}

@Composable
fun RoutePanel(vm: MainViewModel, mock: MockState, settings: Settings) {
    val route = mock.route
    if (route != null) {
        Player(vm, route, mock, settings)
    } else {
        RouteEditorPanel(vm, DockSessionState.from(mock, settings.units), settings)
    }
}

@Composable
internal fun RouteEditorPanel(vm: MainViewModel, session: DockSessionState, settings: Settings) {
    val draft = vm.draft
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importGpx) }
    val export = rememberExporter(vm)
    val addReal = rememberWithReal(vm, vm::addStopHere)
    // While mocking, a route carries on from the mock position without collecting 2–5 Hz ticks in composition.
    val addHere = { currentInjectingPosition(vm)?.let(vm::addStopHere) ?: addReal() }

    if (session.active) ActiveSession(vm, session, settings.units, Modifier.padding(bottom = 10.dp))
    TabRow(vm)

    val selected = vm.selectedStop
    val nowMillis = rememberClockMillis()
    val is24Hour = DateFormat.is24HourFormat(context)
    val draftEta = if (draft.playable && draft.loop == LoopMode.ONCE) {
        Format.arrivalTime(draft.seconds, nowMillis, is24Hour)
    } else null
    Row(Modifier.padding(top = 10.dp, bottom = 8.dp).heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                when {
                    selected != null -> "Stop ${selected + 1} of ${draft.stops.size}"
                    draft.playable -> listOfNotNull(
                        Format.distance(draft.meters, settings.units),
                        Format.duration(draft.seconds),
                        draftEta?.let { "ETA $it" },
                    ).joinToString("  ·  ")
                    draft.isEmpty -> "Tap the map to add stops"
                    else -> "Tap to add another stop"
                },
                style = MaterialTheme.typography.titleMedium.tabular,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    selected != null -> "Drag it on the map to move it"
                    draft.isEmpty -> "Or get directions between two places"
                    else -> routeDetail(draft, vm.planning, vm.noWay)
                },
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected != null) {
            PlainIconButton(Icons.Rounded.DeleteOutline, "Remove stop", { vm.removeStop(selected) }, tint = MaterialTheme.colorScheme.error)
            PlainIconButton(Icons.Rounded.Close, "Done editing stop", { vm.selectStop(null) })
        } else if (vm.noWay == NoWay.OUT_OF_REACH) {
            PlainIconButton(Icons.Rounded.Refresh, "Look up roads again", vm::retryWay, tint = MaterialTheme.colorScheme.primary)
        }
    }

    // Consistent compact toolbar that wraps cleanly on narrow panes or with large text.
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PinpointChip("Add here", false, addHere, icon = Icons.Rounded.MyLocation)
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlainIconButton(Icons.AutoMirrored.Rounded.Undo, "Undo last stop", vm::undoStop, enabled = !draft.isEmpty)
            PlainIconButton(Icons.Rounded.SwapVert, "Reverse route", vm::reverseRoute, enabled = draft.playable)
            PlainIconButton(Icons.Rounded.BookmarkAdd, "Save route", { naming = true }, enabled = draft.playable && !vm.planning)
            Box {
                PlainIconButton(Icons.Rounded.MoreVert, "More route actions", { menu = true })
                PinpointMenu(menu, { menu = false }) {
                    MenuItem("Directions", Icons.Rounded.Directions) { menu = false; vm.openDirections() }
                    MenuItem("Import route", Icons.Rounded.FileOpen) { menu = false; open.launch(arrayOf("*/*")) }
                    MenuItem("Export GPX", Icons.Rounded.SaveAlt, draft.playable && !vm.planning) {
                        menu = false
                        export(draft.toRoute(draft.name ?: vm.suggestedName()))
                    }
                    MenuItem("Clear route", Icons.Rounded.DeleteOutline, !draft.isEmpty) { menu = false; vm.clearRoute() }
                }
            }
        }
    }

    if (draft.playable) {
        val profile = remember(draft.path, draft.trip, draft.realistic, draft.speedKmh) {
            RouteProfileBuilder.build(draft.path, draft.trip, draft.realistic, draft.speedKmh)
        }
        DisposableEffect(Unit) {
            onDispose { vm.cancelScrub() }
        }
        if (profile != null) {
            RouteProfileSection(
                profile = profile,
                open = vm.routeProfileOpen,
                onToggleOpen = vm::toggleRouteProfile,
                selectedMetric = vm.profileMetric,
                onSelectMetric = vm::selectProfileMetric,
                units = settings.units,
                accentColor = MaterialTheme.colorScheme.primary,
                loadingElevation = vm.loadingElevation,
                elevationFailed = vm.elevationFailed,
                onRetryElevation = vm::retryElevation,
                onScrub = { _, pt -> vm.previewDraftPoint(pt.position) },
                onScrubEnd = { vm.cancelScrub() },
                onScrubCancel = vm::cancelScrub,
            )
        }
    }

    if (!draft.isEmpty) RouteOptions(
        vm = vm,
        kmh = draft.speedKmh,
        loop = draft.loop,
        units = settings.units,
        snap = draft.snap.takeIf { draft.track.isEmpty() || draft.stops.isNotEmpty() },
        realistic = draft.realistic.takeIf { draft.trip != null },
        linger = draft.linger,
        lingerConfig = settings.linger,
    )

    if (draft.isEmpty) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton("Directions", Icons.Rounded.Directions, vm::openDirections, Modifier.weight(1f), maxLines = 2)
            TonalIconButton(Icons.Rounded.FileOpen, "Import route", { open.launch(arrayOf("*/*")) })
        }
    } else if (allowed) {
        PrimaryButton("Start route", Icons.Rounded.PlayArrow, vm::playDraft, Modifier.fillMaxWidth(), enabled = draft.playable && !vm.planning, maxLines = 2)
    } else {
        SetupCard(vm.access, context)
    }

    if (naming) NameDialog("Save route", draft.name ?: vm.suggestedName(), { naming = false }) { name, _ -> vm.saveRoute(name) }
}

@Composable
private fun Player(vm: MainViewModel, r: RouteStatus, mock: MockState, settings: Settings) {
    val routine by vm.runner.status.collectAsStateWithLifecycle()
    val units = settings.units
    val extra = MaterialTheme.extra
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val nowMillis = rememberClockMillis()
    val is24Hour = DateFormat.is24HourFormat(context)
    val paused = mock.run == RunState.PAUSED
    val away = !r.playing && !r.finished && mock.mode == MoveMode.JOYSTICK
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var scrubLegAnchor by remember { mutableStateOf<Float?>(null) }
    var preview by remember { mutableStateOf<RouteFix?>(null) }
    val total = (r.travelled + r.remaining).coerceAtLeast(0.0)
    val liveProgress = if (total > 0.0) (r.travelled / total).toFloat().coerceIn(0f, 1f) else 0f

    LaunchedEffect(
        r.route.id,
        r.route.name,
        r.route.path.size,
        r.route.path.firstOrNull(),
        r.route.path.lastOrNull(),
        r.route.loop,
        r.route.realistic,
        r.route.speedKmh,
    ) {
        scrubbing = null
        scrubLegAnchor = null
        preview = null
        vm.cancelScrub()
    }
    DisposableEffect(Unit) {
        onDispose { vm.cancelScrub() }
    }

    val shownProgress = scrubbing ?: liveProgress
    val shownTravelled = preview?.travelled ?: r.travelled
    val shownRemaining = preview?.remaining ?: r.remaining
    val shownEta = preview?.remainingSeconds ?: r.etaSeconds
    val shownActivity = preview?.activity ?: r.activity
    val shownFinished = if (scrubbing != null) preview?.finished == true else r.finished
    val statusAccent = when {
        shownFinished -> extra.live
        paused -> extra.paused
        else -> extra.simulated
    }
    val etaClock = if (shouldShowArrivalClock(shownFinished, shownEta, paused, away)) {
        Format.arrivalTime(shownEta, nowMillis, is24Hour)
    } else null

    val fontScale = LocalDensity.current.fontScale
    Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LiveBeaconDot(
                color = statusAccent,
                active = !paused && !shownFinished,
                outerSize = 14.dp,
                innerSize = 8.dp,
            )
            Text(
                r.route.name,
                Modifier.weight(1f).padding(start = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                maxLines = if (fontScale >= 1.35f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            PlainIconButton(Icons.Rounded.Place, "Browse map", vm::browseMap)
        }
        val statusInk = MaterialTheme.extra.inkFor(statusAccent, MaterialTheme.colorScheme)
        val statusText = when {
            scrubbing != null -> listOfNotNull(
                "Jump to ${(shownProgress * 100f).roundToInt()}%",
                shownActivity,
            ).joinToString("  ·  ")
            // A paused joystick gives the real location back, wherever the route is.
            paused && mock.mode == MoveMode.JOYSTICK -> "Paused · Real location in use"
            r.finished -> "Arrived"
            away -> "Joystick in control"
            paused -> "Paused · Holding position"
            else -> listOfNotNull(shownActivity, "${Format.distance(shownRemaining, units)} left").joinToString("  ·  ")
        }
        val etaText = when {
            shownFinished && scrubbing == null -> Format.distance(r.travelled, units)
            else -> listOfNotNull(
                Format.duration(shownEta),
                etaClock?.let { "ETA $it" },
            ).joinToString("  ·  ")
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            if (fontScale >= 1.35f || maxWidth < 300.dp) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        etaText,
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = if (scrubbing != null) statusInk else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        statusText,
                        Modifier.weight(1f).padding(end = 10.dp),
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        etaText,
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = if (scrubbing != null) statusInk else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        ThinSlider(
            value = shownProgress,
            onChange = { next ->
                val starting = scrubbing == null
                scrubbing = next
                preview = vm.previewScrub(next.toDouble())
                if (starting) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            },
            label = "Route progress",
            valueText = "${(shownProgress * 100f).roundToInt()} percent",
            modifier = Modifier.fillMaxWidth(),
            onDone = {
                val target = scrubbing
                scrubbing = null
                preview = null
                if (target != null) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.commitScrub(target.toDouble())
                }
            },
            accentColor = statusAccent,
            enabled = total > 0.0,
        )
        val middle = playerMiddleLabel(
            scrubbing = scrubbing != null,
            remainingMeters = shownRemaining,
            units = units,
            loop = r.route.loop,
            lap = r.lap,
            progress = shownProgress,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (middle != null && (fontScale >= 1.35f || maxWidth < 300.dp)) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            Format.distance(shownTravelled, units),
                            style = MaterialTheme.typography.labelSmall.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            Format.distance(total, units),
                            Modifier.padding(start = 8.dp),
                            style = MaterialTheme.typography.labelSmall.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        middle,
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = if (scrubbing != null) statusInk else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        Format.distance(shownTravelled, units),
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (middle != null) {
                        Text(
                            middle,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall.tabular,
                            color = if (scrubbing != null) statusInk else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Text(
                        Format.distance(total, units),
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    val effectivePath = remember(r.route.path, vm.activeRouteElevation) {
        vm.activeRouteElevation?.takeIf { it.first === r.route.path }?.second ?: r.route.path
    }
    LaunchedEffect(r.route.path) {
        if (vm.routeProfileOpen && vm.profileMetric == io.github.brunoalumn.pinpoint.core.ProfileMetric.ELEVATION) {
            vm.fetchElevationIfNeeded()
        }
    }
    val profile = remember(effectivePath, r.route.trip, r.route.realistic, r.route.speedKmh) {
        RouteProfileBuilder.build(effectivePath, r.route.trip, r.route.realistic, r.route.speedKmh)
    }
    if (profile != null) {
        val chartLiveProgress = RouteProfileBuilder.chartFractionForLap(liveProgress, r.route.loop, profile.totalMeters, total)
        val chartExternalScrub = scrubbing?.let {
            RouteProfileBuilder.chartFractionForLap(it, r.route.loop, profile.totalMeters, total)
        }
        val chartReturning = r.route.loop == LoopMode.PING_PONG && (scrubLegAnchor ?: shownProgress) > 0.5f
        RouteProfileSection(
            profile = profile,
            open = vm.routeProfileOpen,
            onToggleOpen = vm::toggleRouteProfile,
            selectedMetric = vm.profileMetric,
            onSelectMetric = vm::selectProfileMetric,
            units = units,
            accentColor = statusAccent,
            loadingElevation = vm.loadingElevation,
            elevationFailed = vm.elevationFailed,
            onRetryElevation = vm::retryElevation,
            liveProgress = chartLiveProgress,
            returning = chartReturning,
            externalScrubFraction = chartExternalScrub,
            onScrub = { chartFrac, _ ->
                val anchor = scrubLegAnchor ?: liveProgress.also { scrubLegAnchor = it }
                val lapFrac = RouteProfileBuilder.lapFractionFromChart(chartFrac, anchor, r.route.loop, profile.totalMeters, total)
                scrubbing = lapFrac
                preview = vm.previewScrub(lapFrac.toDouble())
            },
            onScrubEnd = { chartFrac ->
                val anchor = scrubLegAnchor ?: liveProgress
                val lapFrac = RouteProfileBuilder.lapFractionFromChart(chartFrac, anchor, r.route.loop, profile.totalMeters, total)
                scrubbing = null
                scrubLegAnchor = null
                preview = null
                vm.commitScrub(lapFrac.toDouble())
            },
            onScrubCancel = {
                scrubbing = null
                scrubLegAnchor = null
                preview = null
                vm.cancelScrub()
            },
        )
    }

    RouteOptions(
        vm = vm,
        kmh = r.route.speedKmh,
        loop = r.route.loop,
        units = units,
        snap = null,
        realistic = r.route.realistic.takeIf { r.route.trip != null },
        linger = r.route.linger,
        lingerConfig = settings.linger,
        accentColor = statusAccent,
    )

    LeadRow(Modifier.fillMaxWidth()) {
        if (r.playing) {
            SecondaryButton("Pause", vm.session::pause, icon = Icons.Rounded.Pause, maxLines = 2)
        } else {
            PrimaryButton(
                if (r.finished) "Play again" else "Resume",
                Icons.Rounded.PlayArrow,
                vm.session::resumeRoute,
                maxLines = 2,
            )
        }
        if (routine?.staying == true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PlainIconButton(Icons.Rounded.SkipNext, "Go to next step", vm.runner::skip)
                PrimaryButton(
                    text = "Stop",
                    icon = Icons.Rounded.Stop,
                    onClick = vm::stop,
                    modifier = Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        } else {
            PrimaryButton(
                text = "Stop",
                icon = Icons.Rounded.Stop,
                onClick = vm::stop,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

/** Speed, looping and road snapping, or a suggested trip's own pace, folded into one line so the map keeps its room. */
@Composable
private fun RouteOptions(
    vm: MainViewModel,
    kmh: Double,
    loop: LoopMode,
    units: Units,
    snap: Boolean?,
    realistic: Boolean?,
    linger: Boolean,
    lingerConfig: LingerConfig = LingerConfig(),
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val open = vm.routeOptionsOpen
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button, onClickLabel = if (open) "Hide options" else "Show options") { vm.routeOptionsOpen = !open }
            .heightIn(min = 48.dp)
            .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            listOfNotNull(
                if (realistic == true) "Realistic pace" else "${Pace.nearest(kmh).label} ${Format.speed(kmh, units)}",
                when (loop) {
                    LoopMode.ONCE -> "Once"
                    LoopMode.LOOP -> "Loop"
                    LoopMode.PING_PONG -> "Both ways"
                },
                if (snap == true) "On roads" else null,
                if (linger && loop == LoopMode.ONCE) "Linger" else null,
            ).joinToString("  ·  "),
            Modifier.weight(1f).padding(horizontal = 10.dp),
            style = MaterialTheme.typography.bodyMedium.tabular,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(22.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AnimatedVisibility(open, enter = PinpointMotion.expandEnter, exit = PinpointMotion.expandExit) {
        Column(Modifier.padding(top = 10.dp)) {
            if (realistic != true) PaceControl(kmh, vm::setSpeed, units, accentColor = accentColor)
            // A trip has nothing to say about getting back to where it began.
            LoopControl(loop, vm::setLoop, if (realistic == null) LoopMode.entries else listOf(LoopMode.ONCE, LoopMode.PING_PONG))
            if (snap != null) PinpointSwitchRow("Snap to roads", snap, vm::setSnap, horizontalPadding = 6.dp)
            if (realistic != null) PinpointSwitchRow("Realistic pace", realistic, vm::setRealistic, detail = "Real speeds, corners, waits and stops", horizontalPadding = 6.dp)
            if (loop == LoopMode.ONCE) PinpointSwitchRow(
                "Linger on arrival",
                linger,
                vm::setLingerOnArrival,
                detail = if (lingerConfig.mode == LingerMode.AREA) {
                    "Wander within ${Format.radius(lingerConfig.radiusM, units)} at the end"
                } else {
                    "Wander around the building at the end"
                },
                horizontalPadding = 6.dp,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun LoopControl(loop: LoopMode, onChange: (LoopMode) -> Unit, modes: List<LoopMode>) = Segmented(
    listOf(LoopMode.ONCE to "Once", LoopMode.LOOP to "Loop", LoopMode.PING_PONG to "Both ways").filter { it.first in modes },
    loop,
    onChange,
    Modifier.fillMaxWidth(),
    mapOf(LoopMode.ONCE to Icons.AutoMirrored.Rounded.TrendingFlat, LoopMode.LOOP to Icons.Rounded.Repeat, LoopMode.PING_PONG to Icons.Rounded.SwapHoriz),
)

@Composable
fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, onClick: () -> Unit) =
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        onClick = onClick,
        leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) },
        enabled = enabled,
    )

/** Stacks PinPanel primary actions onto two rows at large font scales or narrow widths so labels never clip. */
internal fun shouldStackPinActions(availableWidthDp: Float, fontScale: Float): Boolean {
    val safeWidth = if (availableWidthDp.isFinite()) availableWidthDp else 360f
    val safeScale = if (fontScale.isFinite()) fontScale else 1f
    return safeScale >= 1.45f || safeWidth < 300f || (safeScale >= 1.25f && safeWidth < 250f * safeScale)
}

/** Only shows a ticking wall-clock ETA while the route is actively moving toward an arrival. */
internal fun shouldShowArrivalClock(
    finished: Boolean,
    etaSeconds: Double,
    paused: Boolean,
    away: Boolean,
): Boolean = !finished && etaSeconds.isFinite() && etaSeconds > 0.0 && !paused && !away

/** Center status label beneath the Route Player progress slider. */
internal fun playerMiddleLabel(
    scrubbing: Boolean,
    remainingMeters: Double,
    units: Units,
    loop: LoopMode,
    lap: Int,
    progress: Float,
): String? = when {
    scrubbing -> "${Format.distance(remainingMeters, units)} left"
    loop == LoopMode.PING_PONG -> {
        val leg = if (progress.isFinite() && progress > 0.5f) "Returning" else "Outbound"
        "Lap $lap · $leg"
    }
    loop == LoopMode.LOOP -> "Lap $lap"
    else -> null
}

/** Sanitizes a route name into a safe export filename stem (no dotfiles, bounded length). */
internal fun sanitizeExportFileName(name: String): String {
    var cleaned = name
        .replace(Regex("[^\\p{L}\\p{N} ._-]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trimStart('.')
        .trim()
        .take(64)
    if (cleaned.isNotEmpty() && Character.isHighSurrogate(cleaned.last())) {
        cleaned = cleaned.dropLast(1)
    }
    cleaned = cleaned.trimEnd('.', ' ')
    return cleaned.ifEmpty { "route" }
}

/** Asks where to save a route, then writes it there. */
@Composable
fun rememberExporter(vm: MainViewModel): (SavedRoute) -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val route = vm.exporting
        vm.exporting = null
        if (uri != null) {
            // The route is gone if Android ended Pinpoint while the picker was open.
            if (route != null) vm.exportGpx(uri, route) else vm.abandonExport(uri)
        }
    }
    return { route ->
        vm.exporting = route
        launcher.launch("${sanitizeExportFileName(route.name)}.gpx")
    }
}

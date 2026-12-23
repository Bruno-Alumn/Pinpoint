package io.github.brunoalumn.pinpoint.ui

import android.content.ClipData
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RouteStatus
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlinx.coroutines.launch

@Composable
private fun TabRow(vm: MainViewModel, trailing: @Composable () -> Unit = {}) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Segmented(
            listOf(PanelTab.PIN to "Pin", PanelTab.ROUTE to "Route"), vm.tab, vm::choose, Modifier.weight(1f),
            mapOf(PanelTab.PIN to Icons.Rounded.Place, PanelTab.ROUTE to Icons.Rounded.Route),
        )
        trailing()
    }

@Composable
fun PinPanel(vm: MainViewModel, mock: MockState, settings: Settings) {
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val library by vm.store.library.collectAsStateWithLifecycle()
    val target by remember { derivedStateOf { vm.target } }
    val pin = vm.pin
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    TabRow(vm)
    if (mock.active) ActiveStrip(vm, mock, settings.units)
    // The map is centered on the mock position, so there is nothing new to go to.
    if (mock.injecting && pin == null && vm.following && allowed) return
    Row(Modifier.padding(top = if (mock.active) 8.dp else 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text(
                when {
                    vm.opening -> "Opening shared location"
                    pin == null -> "Map center"
                    else -> pin.name ?: "Dropped pin"
                },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                Format.coordinates(target),
                Modifier.clip(MaterialTheme.shapes.extraSmall).clickable(onClickLabel = "Copy coordinates", role = Role.Button) {
                    scope.launch {
                        clipboard.setClipEntry(ClipData.newPlainText("Coordinates", Format.coordinates(target)).toClipEntry())
                        // From Android 13 the system shows its own confirmation.
                        if (Build.VERSION.SDK_INT < 33) vm.notices.trySend(Notice("Coordinates copied"))
                    }
                }.padding(vertical = 3.dp),
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        val saved = remember(library.favorites, target) { vm.store.favoriteAt(target) != null }
        PlainIconButton(
            if (saved) Icons.Rounded.Star else Icons.Rounded.StarBorder,
            if (saved) "Remove from favorites" else "Add to favorites",
            vm::toggleFavorite,
            tint = if (saved) MaterialTheme.extra.star else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (pin != null) PlainIconButton(Icons.Rounded.Close, "Clear pin", vm::clearPin)
    }
    if (allowed) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                if (mock.active) "Move here" else "Teleport here", Icons.Rounded.NearMe, { vm.teleport() },
                Modifier.weight(1f), enabled = !vm.opening,
            )
            TonalIconButton(Icons.Rounded.Apartment, "Linger here", { vm.teleport(linger = true) }, enabled = !vm.opening)
            if (pin != null) TonalIconButton(Icons.Rounded.Directions, "Directions", vm::openDirections)
        }
    } else {
        SetupCard(vm.access, context)
    }
}

/** Shown in place of the main action until Android accepts mock fixes from Pinpoint. */
@Composable
fun SetupCard(access: MockAccess, context: android.content.Context, modifier: Modifier = Modifier) {
    val developer = remember(access.allowed.collectAsStateWithLifecycle().value, context) { access.developerOptionsEnabled() }
    Column(
        modifier.fillMaxWidth().padding(6.dp),
    ) {
        Text("One step before your first teleport", style = MaterialTheme.typography.titleSmall)
        Text(
            if (developer) {
                "In Developer options, tap \"Select mock location app\" and choose Pinpoint."
            } else {
                "Turn on Developer options: in About phone, tap \"Build number\" seven times. Then choose Pinpoint under \"Select mock location app\"."
            },
            Modifier.padding(top = 4.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrimaryButton("Open Developer Options", null, { MockAccess.openDeveloperOptions(context) }, Modifier.fillMaxWidth())
        if (!developer) QuietButton("Open About phone", { MockAccess.openAboutPhone(context) }, Modifier.fillMaxWidth().padding(top = 6.dp))
    }
}

/** What is being mocked right now, with its controls. */
@Composable
private fun ActiveStrip(vm: MainViewModel, mock: MockState, units: Units) {
    val paused = mock.run == RunState.PAUSED
    val routine by vm.runner.status.collectAsStateWithLifecycle()
    Row(Modifier.padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.padding(start = 8.dp, end = 12.dp).size(9.dp).clip(CircleShape)
                .background(if (paused) MaterialTheme.colorScheme.outline else MaterialTheme.extra.simulated),
        )
        Column(Modifier.weight(1f).clip(MaterialTheme.shapes.extraSmall).clickable(onClickLabel = "Show on map") { vm.centerOnMock() }) {
            Text(mock.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    paused && mock.mode != MoveMode.ROUTE -> "Paused, real location in use"
                    routine != null -> routine?.text.orEmpty()
                    mock.lingerAt != null -> "Finding the building"
                    mock.mode == MoveMode.LINGER -> "${mock.modeLabel}, ${if (mock.speedMps > 0) "walking around" else "standing still"}"
                    mock.speedMps > 0 -> "${mock.modeLabel} at ${Format.speed(mock.speedMps * 3.6, units)}"
                    else -> mock.modeLabel
                },
                style = MaterialTheme.typography.bodySmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (routine?.staying == true) {
            PlainIconButton(Icons.Rounded.SkipNext, "Go to the next step", vm.runner::skip, tint = MaterialTheme.colorScheme.onSurface)
        }
        if (paused) {
            PlainIconButton(Icons.Rounded.PlayArrow, "Resume", vm.session::resume, tint = MaterialTheme.colorScheme.onSurface)
        } else {
            PlainIconButton(Icons.Rounded.Pause, "Pause", vm.session::pause, tint = MaterialTheme.colorScheme.onSurface)
        }
        PlainIconButton(Icons.Rounded.Stop, "Stop", vm.session::stop, tint = MaterialTheme.colorScheme.error)
    }
}

@Composable
fun RoutePanel(vm: MainViewModel, mock: MockState, settings: Settings) {
    val route = mock.route
    if (route != null) {
        TabRow(vm)
        Player(vm, route, settings.units)
    } else {
        Editor(vm, mock, settings)
    }
}

@Composable
private fun Editor(vm: MainViewModel, mock: MockState, settings: Settings) {
    val draft = vm.draft
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importGpx) }
    val export = rememberExporter(vm)
    val addReal = rememberWithReal(vm, vm::addStopHere)
    // While mocking, a route carries on from the mock position.
    val addHere = { mock.position?.takeIf { mock.injecting }?.let(vm::addStopHere) ?: addReal() }

    TabRow(vm) {
        Box {
            PlainIconButton(Icons.Rounded.MoreVert, "Route options", { menu = true }, Modifier.padding(start = 4.dp))
            DropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                MenuItem("Directions", Icons.Rounded.Directions) { menu = false; vm.openDirections() }
                MenuItem("Import GPX", Icons.Rounded.FileOpen) { menu = false; open.launch(arrayOf("*/*")) }
                MenuItem("Export GPX", Icons.Rounded.SaveAlt, draft.playable) {
                    menu = false
                    export(draft.toRoute(draft.name ?: vm.suggestedName()))
                }
                MenuItem("Save route", Icons.Rounded.BookmarkAdd, draft.playable) { menu = false; naming = true }
                MenuItem("Reverse", Icons.Rounded.SwapVert, draft.playable) { menu = false; vm.reverseRoute() }
                MenuItem("Clear", Icons.Rounded.DeleteOutline, !draft.isEmpty) { menu = false; vm.clearRoute() }
            }
        }
    }

    if (mock.active) ActiveStrip(vm, mock, settings.units)
    Row(Modifier.padding(top = 10.dp, bottom = 8.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            val selected = vm.selectedStop
            Text(
                when {
                    selected != null -> "Stop ${selected + 1} of ${draft.stops.size}"
                    draft.playable -> "${Format.distance(draft.meters, settings.units)}  ·  ${Format.duration(draft.seconds)}"
                    draft.isEmpty -> "Tap the map to add stops"
                    else -> "Tap to add another stop"
                },
                style = MaterialTheme.typography.titleMedium.tabular,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    selected != null -> "Drag it on the map to move it"
                    draft.isEmpty -> "Or get directions between two places"
                    vm.planning -> "Finding the way"
                    draft.stops.size + draft.track.size < 2 -> "1 stop"
                    draft.snap && draft.stops.isNotEmpty() && !draft.snapped -> "Straight lines, no road route found"
                    draft.track.isNotEmpty() -> draft.name ?: "Imported track"
                    draft.snapped -> "${draft.stops.size} stops along roads"
                    else -> "${draft.stops.size} stops in straight lines"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val selected = vm.selectedStop
        if (selected != null) {
            PlainIconButton(Icons.Rounded.DeleteOutline, "Remove stop", { vm.removeStop(selected) }, tint = MaterialTheme.colorScheme.error)
            PlainIconButton(Icons.Rounded.Close, "Done", { vm.selectStop(null) })
        } else if (!draft.isEmpty) {
            PlainIconButton(Icons.Rounded.MyLocation, "Add current location as a stop", addHere)
            PlainIconButton(Icons.AutoMirrored.Rounded.Undo, "Undo last stop", vm::undoStop)
        }
    }

    if (!draft.isEmpty) RouteOptions(
        vm, draft.speedKmh, draft.loop, settings.units,
        snap = draft.snap.takeIf { draft.track.isEmpty() || draft.stops.isNotEmpty() },
        realistic = draft.realistic.takeIf { draft.trip != null },
        linger = draft.linger,
    )
    if (draft.isEmpty) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Directions", Icons.Rounded.Directions, vm::openDirections, Modifier.weight(1f))
            TonalIconButton(Icons.Rounded.MyLocation, "Add current location as a stop", addHere)
            TonalIconButton(Icons.Rounded.FileOpen, "Import GPX", { open.launch(arrayOf("*/*")) })
        }
    } else if (allowed) {
        PrimaryButton("Start route", Icons.Rounded.PlayArrow, vm::play, Modifier.fillMaxWidth(), enabled = draft.playable && !vm.planning)
    } else {
        SetupCard(vm.access, context)
    }

    if (naming) NameDialog("Save route", draft.name ?: vm.suggestedName(), { naming = false }) { name, _ -> vm.saveRoute(name) }
}

@Composable
private fun Player(vm: MainViewModel, r: RouteStatus, units: Units) {
    val away = !r.playing && !r.finished && vm.session.state.collectAsStateWithLifecycle().value.mode == MoveMode.JOYSTICK
    Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)) {
        Text(r.route.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 2.dp, bottom = 10.dp)) {
            Text(
                when {
                    r.finished -> "Arrived"
                    away -> "Joystick in control"
                    else -> listOfNotNull(r.activity, "${Format.distance(r.remaining, units)} left").joinToString("  ·  ")
                },
                Modifier.weight(1f).padding(end = 12.dp),
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    if (r.route.loop != LoopMode.ONCE) append("Lap ${r.lap}  ·  ")
                    append(if (r.finished) Format.distance(r.travelled, units) else Format.duration(r.etaSeconds))
                },
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            { (r.travelled / (r.travelled + r.remaining).coerceAtLeast(1.0)).toFloat() },
            Modifier.fillMaxWidth().height(5.dp),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
    RouteOptions(vm, r.route.speedKmh, r.route.loop, units, snap = null, realistic = r.route.realistic.takeIf { r.route.trip != null }, linger = r.route.linger)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton(
            if (r.playing) "Pause" else if (r.finished) "Play again" else "Resume",
            if (r.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            { if (r.playing) vm.session.pause() else vm.session.resumeRoute() },
            Modifier.weight(1f),
        )
        QuietButton("Stop", vm.session::stop, Modifier.height(50.dp), Icons.Rounded.Stop)
    }
}

/** Speed, looping and road snapping, or a suggested trip's own pace, folded into one line so the map keeps its room. */
@Composable
private fun RouteOptions(vm: MainViewModel, kmh: Double, loop: LoopMode, units: Units, snap: Boolean?, realistic: Boolean?, linger: Boolean) {
    val open = vm.routeOptionsOpen
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClickLabel = if (open) "Hide options" else "Show options") { vm.routeOptionsOpen = !open }
            .padding(start = 14.dp, end = 10.dp)
            .height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            listOfNotNull(
                if (realistic == true) "Realistic pace" else "${Pace.nearest(kmh).label} ${Format.speed(kmh, units)}",
                when (loop) {
                    LoopMode.ONCE -> "Once"
                    LoopMode.LOOP -> "Loop"
                    LoopMode.PING_PONG -> "Ping-pong"
                },
                snap?.let { if (it) "On roads" else "Straight" },
                if (linger && loop == LoopMode.ONCE) "Linger" else null,
            ).joinToString("  ·  "),
            Modifier.weight(1f).padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodyMedium.tabular, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(22.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AnimatedVisibility(open) {
        Column(Modifier.padding(top = 10.dp)) {
            if (realistic != true) PaceControl(kmh, vm::setSpeed, units)
            // A trip has nothing to say about getting back to where it began.
            LoopControl(loop, vm::setLoop, if (realistic == null) LoopMode.entries else listOf(LoopMode.ONCE, LoopMode.PING_PONG))
            if (snap != null) OptionSwitch("Snap to roads", null, snap, vm::setSnap)
            if (realistic != null) OptionSwitch("Realistic pace", "Real speeds, corners, waits and stops", realistic, vm::setRealistic)
            if (loop == LoopMode.ONCE) OptionSwitch("Linger on arrival", "Wander around the building at the end", linger, vm::setLingerOnArrival)
        }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun OptionSwitch(title: String, detail: String?, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().padding(top = 4.dp).clip(MaterialTheme.shapes.small)
        .toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null, Modifier.padding(vertical = 4.dp))
}

@Composable
private fun LoopControl(loop: LoopMode, onChange: (LoopMode) -> Unit, modes: List<LoopMode>) = Segmented(
    listOf(LoopMode.ONCE to "Once", LoopMode.LOOP to "Loop", LoopMode.PING_PONG to "Ping-pong").filter { it.first in modes },
    loop, onChange, Modifier.fillMaxWidth(),
    mapOf(LoopMode.ONCE to Icons.AutoMirrored.Rounded.TrendingFlat, LoopMode.LOOP to Icons.Rounded.Repeat, LoopMode.PING_PONG to Icons.Rounded.SwapHoriz),
)

@Composable
fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, onClick: () -> Unit) =
    DropdownMenuItem({ Text(text, fontSize = 15.sp) }, onClick, leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) }, enabled = enabled)

/** Asks where to save a route, then writes it there. */
@Composable
fun rememberExporter(vm: MainViewModel): (SavedRoute) -> Unit {
    var pending by remember { mutableStateOf<SavedRoute?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val route = pending
        pending = null
        if (uri != null && route != null) vm.exportGpx(uri, route)
    }
    return { route ->
        pending = route
        val file = route.name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().ifEmpty { "route" }
        launcher.launch("$file.gpx")
    }
}

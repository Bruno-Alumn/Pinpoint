package io.github.brunoalumn.pinpoint.ui

import android.text.format.DateFormat
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.DirectionsBoat
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Train
import androidx.compose.material.icons.rounded.Tram
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.Suggestion
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.pinpointColorScheme
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import io.github.brunoalumn.pinpoint.ui.theme.tabularLtr
import java.util.Locale

private val TravelMode.icon: ImageVector
    get() = when (this) {
        TravelMode.WALK -> Icons.AutoMirrored.Rounded.DirectionsWalk
        TravelMode.CYCLE -> Icons.AutoMirrored.Rounded.DirectionsBike
        TravelMode.DRIVE -> Icons.Rounded.DirectionsCar
        TravelMode.BUS -> Icons.Rounded.DirectionsBus
        TravelMode.TRAM, TravelMode.CABLE -> Icons.Rounded.Tram
        TravelMode.METRO, TravelMode.TRAIN -> Icons.Rounded.Train
        TravelMode.FERRY -> Icons.Rounded.DirectionsBoat
    }

/** Multi-stop origin, intermediate stops, and destination bar that replaces the top bar during Directions. */
@Composable
fun DirectionsBar(vm: MainViewModel, modifier: Modifier = Modifier, waypointsMaxHeight: Dp = 176.dp) {
    val waypoints = vm.waypoints
    val firstEmpty = waypoints.indexOfFirst { it == null }
    val multiStop = waypoints.size > 2
    val glyphColumnWidth = waypointGlyphColumnWidth(LocalDensity.current.fontScale)
    Panel(modifier, MaterialTheme.shapes.extraLarge) {
        Column(Modifier.animateContentSize(PinpointMotion.dockSizeSpec)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(
                    Modifier.padding(start = 2.dp, top = 1.dp, bottom = 1.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PlainIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Close directions", vm::closeDirections)
                    PlainIconButton(
                        Icons.Rounded.SwapVert,
                        if (multiStop) "Reverse stop order" else "Swap start and destination",
                        vm::reverseDirections,
                    )
                }
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(max = waypointsMaxHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(end = 6.dp),
                ) {
                    waypoints.forEachIndexed { index, end ->
                        WaypointRow(
                            index = index,
                            total = waypoints.size,
                            end = end,
                            activeEmpty = end == null && index == firstEmpty,
                            showActions = multiStop,
                            onPick = { vm.pickWaypoint(index) },
                            onMoveUp = { vm.moveDirectionsStop(index, index - 1) },
                            onMoveDown = { vm.moveDirectionsStop(index, index + 1) },
                            onRemove = { vm.removeDirectionsStop(index) },
                        )
                        if (index < waypoints.lastIndex) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = glyphColumnWidth + 2.dp, end = 6.dp)
                                    .height(1.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant),
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DirectionsBarFooter(vm, waypoints)
        }
    }
}

@Composable
private fun WaypointRow(
    index: Int,
    total: Int,
    end: Endpoint?,
    activeEmpty: Boolean,
    showActions: Boolean,
    onPick: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val hint = DirectionsStops.slotHint(index, total)
    val fontScale = LocalDensity.current.fontScale
    val glyphColumnWidth = waypointGlyphColumnWidth(fontScale)
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WaypointTimelineGlyph(
            index = index,
            total = total,
            filled = end != null,
            fontScale = fontScale,
            modifier = Modifier.width(glyphColumnWidth).fillMaxHeight(),
        )
        Row(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(MaterialTheme.shapes.small)
                .clickable(onClickLabel = hint, role = Role.Button, onClick = onPick)
                .padding(start = 6.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isCoords = end != null && end.name == null
            Text(
                if (end == null) hint else end.name ?: Format.coordinates(end.at, 5),
                style = if (isCoords) MaterialTheme.typography.bodyLarge.tabularLtr else MaterialTheme.typography.bodyLarge.tabular,
                color = when {
                    end != null -> MaterialTheme.colorScheme.onSurface
                    activeEmpty -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showActions) {
            val stopLabel = end?.name ?: hint
            if (index > 0) {
                StopRowIcon(Icons.Rounded.KeyboardArrowUp, "Move $stopLabel up", onMoveUp)
            }
            if (index < total - 1) {
                StopRowIcon(Icons.Rounded.KeyboardArrowDown, "Move $stopLabel down", onMoveDown)
            }
            StopRowIcon(Icons.Rounded.Close, "Remove $stopLabel", onRemove)
        }
    }
}

private fun waypointBadgeSize(fontScale: Float): Dp = (18f * fontScale.coerceIn(1f, 1.5f)).dp

private fun waypointGlyphColumnWidth(fontScale: Float): Dp = waypointBadgeSize(fontScale) + 6.dp

@Composable
private fun WaypointTimelineGlyph(index: Int, total: Int, filled: Boolean, fontScale: Float, modifier: Modifier) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary
    val badgeSize = waypointBadgeSize(fontScale)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .width(1.5.dp)
                .weight(1f)
                .background(if (index > 0) lineColor else Color.Transparent),
        )
        Box(Modifier.size(badgeSize + 2.dp), contentAlignment = Alignment.Center) {
            when {
                index == 0 -> Box(Modifier.size(11.dp).border(2.5.dp, primary, CircleShape))
                index == total - 1 -> Icon(Icons.Rounded.Place, null, Modifier.size(18.dp), tint = primary)
                filled -> Box(
                    Modifier.size(badgeSize).clip(CircleShape).background(primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        index.toString(),
                        style = MaterialTheme.typography.labelSmall.tabular.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 10.sp,
                        ),
                        color = MaterialTheme.colorScheme.onPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                else -> Box(
                    Modifier.size(badgeSize).clip(CircleShape).border(1.5.dp, primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        index.toString(),
                        style = MaterialTheme.typography.labelSmall.tabular.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 10.sp,
                        ),
                        color = primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        Box(
            Modifier
                .width(1.5.dp)
                .weight(1f)
                .background(if (index < total - 1) lineColor else Color.Transparent),
        )
    }
}

@Composable
private fun StopRowIcon(icon: ImageVector, label: String, onClick: () -> Unit) = Box(
    Modifier
        .size(44.dp)
        .clip(CircleShape)
        .semantics { contentDescription = label }
        .clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DirectionsBarFooter(vm: MainViewModel, waypoints: List<Endpoint?>) {
    val canAdd = DirectionsStops.canAddStop(waypoints)
    val stopCount = DirectionsStops.intermediateStopCount(waypoints)
    val hasEmptyMiddle = stopCount > 0 && waypoints.subList(1, waypoints.lastIndex).any { it == null }
    val addLabel = when {
        waypoints.size >= DirectionsStops.MAX_STOPS -> "Up to ${DirectionsStops.MAX_STOPS} stops"
        hasEmptyMiddle -> "Fill empty stop first"
        else -> "Add stop"
    }
    val statusText = if (stopCount > 0) {
        if (hasEmptyMiddle) "Tap map or stop" else "$stopCount ${if (stopCount == 1) "stop" else "stops"}"
    } else {
        null
    }
    val stack = LocalDensity.current.fontScale >= 1.45f && statusText != null
    if (stack) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canAdd, onClickLabel = "Add intermediate stop", role = Role.Button, onClick = vm::addDirectionsStop)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    Icons.Rounded.Add,
                    null,
                    Modifier.size(16.dp),
                    tint = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                )
                Text(
                    addLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                statusText,
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium.tabular,
                color = if (hasEmptyMiddle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 44.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canAdd, onClickLabel = "Add intermediate stop", role = Role.Button, onClick = vm::addDirectionsStop)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    Icons.Rounded.Add,
                    null,
                    Modifier.size(16.dp),
                    tint = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                )
                Text(
                    addLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (statusText != null) {
                Text(
                    statusText,
                    Modifier.padding(start = 8.dp, end = 4.dp),
                    style = MaterialTheme.typography.labelMedium.tabular,
                    color = if (hasEmptyMiddle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun DirectionsPanel(vm: MainViewModel, settings: Settings) {
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val waypoints = vm.waypoints
    val stopCount = DirectionsStops.intermediateStopCount(waypoints)
    Segmented(
        DirectionsMode.entries.map { it to it.label },
        vm.directionsMode,
        vm::travelBy,
        Modifier.fillMaxWidth(),
        mapOf(
            DirectionsMode.DRIVE to Icons.Rounded.DirectionsCar,
            DirectionsMode.TRANSIT to Icons.Rounded.DirectionsBus,
            DirectionsMode.WALK to TravelMode.WALK.icon,
            DirectionsMode.CYCLE to TravelMode.CYCLE.icon,
        ),
    )
    when (val state = vm.directions) {
        DirectionsState.Idle -> {
            val (title, detail) = DirectionsStops.idlePrompt(waypoints)
            Message(title, detail, Icons.Rounded.Directions, MaterialTheme.colorScheme.primary)
            val startHere = rememberWithReal(vm, vm::startFrom)
            if (waypoints.firstOrNull() == null) SecondaryButton(
                if (vm.locating) "Finding you…" else "Start from current location",
                startHere,
                Modifier.fillMaxWidth(),
                Icons.Rounded.MyLocation,
                maxLines = 2,
            )
        }
        DirectionsState.Loading -> Row(
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 4.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    Modifier.size(20.dp),
                    strokeWidth = 2.25.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (vm.directionsMode == DirectionsMode.TRANSIT) "Checking timetables…" else "Finding routes…",
                    style = MaterialTheme.typography.titleMedium,
                )
                val modeLower = vm.directionsMode.label.lowercase(Locale.ROOT)
                Text(
                    if (stopCount > 0) "Connecting ${waypoints.size} stops by $modeLower"
                    else "Planning $modeLower route",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        DirectionsState.Offline, DirectionsState.Busy -> {
            if (state == DirectionsState.Busy) Message("Directions are busy", "Try again in a minute", Icons.Rounded.HourglassEmpty, live = true)
            else Message("Directions are out of reach", "Check your connection, then try again", Icons.Rounded.CloudOff, live = true)
            SecondaryButton("Try again", vm::findDirections, Modifier.fillMaxWidth())
        }
        is DirectionsState.Found -> {
            if (state.options.isEmpty()) {
                if (vm.directionsMode == DirectionsMode.TRANSIT) {
                    Message(
                        "No public transport found",
                        if (stopCount > 0) "No timetable connects all stops right now" else "It may not run at this time or between these places",
                        Icons.Rounded.DirectionsBus,
                        MaterialTheme.extra.paused,
                        live = true,
                    )
                } else {
                    Message(
                        "No way found",
                        if (stopCount > 0) "No road or path connects all these stops" else "No road or path connects these two places",
                        Icons.Rounded.Route,
                        MaterialTheme.extra.paused,
                        live = true,
                    )
                }
                return
            }
            // Only nest scroll when there are more than 3 options so compact landscape docks don't trap scroll above Start.
            val nowMillis = rememberClockMillis()
            val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
            val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
            val compactHeight = windowHeight < 500.dp
            val optionsModifier = if (state.options.size > 3) {
                Modifier
                    .padding(top = 8.dp, bottom = 6.dp)
                    .heightIn(max = if (compactHeight) 116.dp else 176.dp)
                    .verticalScroll(rememberScrollState())
                    .selectableGroup()
            } else {
                Modifier
                    .padding(top = 8.dp, bottom = 6.dp)
                    .selectableGroup()
            }
            Column(
                optionsModifier,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.options.forEachIndexed { i, s ->
                    Option(
                        s = s,
                        waypoints = waypoints,
                        on = i == vm.chosen,
                        best = i == 0 && state.options.size > 1,
                        units = settings.units,
                        nowMillis = nowMillis,
                        is24Hour = is24Hour,
                    ) { vm.chooseSuggestion(i) }
                }
            }
            // From the first one on, as those that are still to leave may be further down the list.
            if (state.options.any { it.hasLeft(nowMillis) }) {
                SecondaryButton("Find later departures", vm::findDirections, Modifier.fillMaxWidth().padding(bottom = 8.dp), Icons.Rounded.Refresh, maxLines = 2)
            }
            val stackCredit = LocalDensity.current.fontScale >= 1.45f
            if (stackCredit) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PinpointChip(
                        label = "Linger on arrival",
                        selected = vm.draft.linger,
                        onClick = { vm.setLingerAfterDirections(!vm.draft.linger) },
                        icon = if (settings.linger.mode == LingerMode.AREA) Icons.Rounded.Radar else Icons.Rounded.Apartment,
                        accent = MaterialTheme.extra.simulated,
                        role = Role.Switch,
                    )
                    Credit(vm.directionsMode)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PinpointChip(
                        label = "Linger on arrival",
                        selected = vm.draft.linger,
                        onClick = { vm.setLingerAfterDirections(!vm.draft.linger) },
                        icon = if (settings.linger.mode == LingerMode.AREA) Icons.Rounded.Radar else Icons.Rounded.Apartment,
                        accent = MaterialTheme.extra.simulated,
                        role = Role.Switch,
                    )
                    Credit(vm.directionsMode, Modifier.weight(1f, fill = false).padding(start = 8.dp))
                }
            }
            if (allowed) {
                val fontScale = LocalDensity.current.fontScale
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (shouldStackPinActions(maxWidth.value, fontScale)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton("Start", Icons.Rounded.PlayArrow, { vm.useSuggestion(play = true) }, Modifier.fillMaxWidth(), maxLines = 2)
                            SecondaryButton("Customize", { vm.useSuggestion(play = false) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Tune, maxLines = 2)
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PrimaryButton("Start", Icons.Rounded.PlayArrow, { vm.useSuggestion(play = true) }, Modifier.weight(1f))
                            SecondaryButton("Customize", { vm.useSuggestion(play = false) }, icon = Icons.Rounded.Tune)
                        }
                    }
                }
            } else {
                SetupCard(vm.access, LocalContext.current)
            }
        }
    }
}

@Composable
private fun Message(
    title: String,
    detail: String,
    icon: ImageVector? = null,
    accent: Color? = null,
    live: Boolean = false,
) = Row(
    Modifier
        .fillMaxWidth()
        .then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
        .padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    if (icon != null) {
        val fill = accent?.copy(alpha = if (MaterialTheme.extra.dark) 0.18f else 0.12f)
            ?: MaterialTheme.colorScheme.surfaceContainerHigh
        val stroke = accent?.copy(alpha = 0.35f) ?: MaterialTheme.colorScheme.outlineVariant
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(fill)
                .border(1.dp, stroke, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = accent ?: MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Option(
    s: Suggestion,
    waypoints: List<Endpoint?>,
    on: Boolean,
    best: Boolean,
    units: Units,
    nowMillis: Long,
    is24Hour: Boolean,
    onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.medium
    val stopCount = DirectionsStops.intermediateStopCount(waypoints)
    val rowBg by animateColorAsState(
        if (on) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
        label = "optionBg",
    )
    val rowBorder by animateColorAsState(
        if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.38f) else Color.Transparent,
        label = "optionBorder",
    )
    val stackDuration = LocalDensity.current.fontScale >= 1.5f
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(rowBg)
            .border(1.dp, rowBorder, shape)
            .selectable(on, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (stackDuration) {
                Text(
                    Format.duration(s.seconds),
                    Modifier.padding(bottom = 2.dp),
                    style = MaterialTheme.typography.titleMedium.tabular,
                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (s.mode == DirectionsMode.TRANSIT) {
                Legs(s.planned.trip.legs)
                val first = s.planned.trip.legs.firstOrNull { it.mode.isRide }
                val left = s.hasLeft(nowMillis)
                val stopBadge = if (stopCount > 0) "$stopCount ${if (stopCount == 1) "stop" else "stops"}" else null
                Detail(
                    listOfNotNull(
                        if (left) "Left" else null,
                        "${Format.clock(s.departs, is24Hour)} to ${Format.clock(s.arrives, is24Hour)}",
                        stopBadge,
                        if (!left && stopCount == 0 && first != null) "${Format.clock(first.departs, is24Hour)} from ${first.board}" else null,
                    ).joinToString("  ·  "),
                )
            } else {
                Text(
                    DirectionsStops.roadOptionTitle(waypoints, s.mode.label, s.via),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val eta = Format.arrivalTime(s.seconds, nowMillis, is24Hour)
                Detail(listOfNotNull(Format.distance(s.meters, units), eta?.let { "ETA $it" }, if (best) "Fastest" else null).joinToString("  ·  "))
            }
        }
        if (!stackDuration) {
            Text(
                Format.duration(s.seconds),
                Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.titleMedium.tabular,
                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun Detail(text: String) = Text(
    text,
    Modifier.padding(top = 2.dp),
    style = MaterialTheme.typography.bodySmall.tabular,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
)

/** Walk, bus 25, walk: the shape of a journey at a glance. */
@Composable
private fun Legs(legs: List<TripLeg>) {
    val darkInk = pinpointColorScheme(dark = false).onSurface
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (leg in legs) {
            // A few steps across a platform are not worth a mention.
            if (!leg.mode.isRide && leg.seconds < 60) continue
            if (leg.mode.isRide) {
                val fill = leg.color?.let { Color(0xFF000000 or it.toLong()) } ?: MaterialTheme.colorScheme.primary
                val ink = if (fill.luminance() > 0.18f) darkInk else Color.White
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(fill)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(leg.mode.icon, leg.mode.label, Modifier.size(14.dp), tint = ink)
                    if (!leg.line.isNullOrBlank()) Text(
                        leg.line,
                        Modifier.padding(start = 4.dp),
                        color = ink,
                        style = MaterialTheme.typography.labelMedium.tabular,
                        maxLines = 1,
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(leg.mode.icon, leg.mode.label, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "${(leg.seconds / 60).toInt().coerceAtLeast(1)}",
                        style = MaterialTheme.typography.labelMedium.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Credit(mode: DirectionsMode, modifier: Modifier = Modifier) {
    val uri = LocalUriHandler.current
    val (text, url) = when (mode) {
        DirectionsMode.TRANSIT -> "Timetables: Transitous" to "https://transitous.org/sources/"
        DirectionsMode.DRIVE -> "No live traffic · OSRM" to "https://project-osrm.org/"
        else -> "Routes: FOSSGIS · OSM" to "https://routing.openstreetmap.de/about.html"
    }
    Box(
        modifier
            .heightIn(min = 44.dp)
            .clip(MaterialTheme.shapes.extraSmall)
            .clickable(role = Role.Button, onClickLabel = "Open routing source") { uri.openUri(url) }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

package io.github.brunoalumn.pinpoint.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsBoat
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Train
import androidx.compose.material.icons.rounded.Tram
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.Suggestion
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.pinpointColorScheme
import io.github.brunoalumn.pinpoint.ui.theme.tabular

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

/** Compact origin-to-destination bar that takes the top bar's place during Directions. */
@Composable
fun DirectionsBar(vm: MainViewModel, modifier: Modifier) = Panel(
    modifier.height(DirectionsBarHeight),
    MaterialTheme.shapes.extraLarge,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Connected origin ring → subtle vertical line → destination pin.
        Column(
            Modifier.padding(start = 16.dp, end = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(Modifier.size(11.dp).border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape))
            Box(Modifier.width(1.5.dp).height(16.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
            Icon(Icons.Rounded.Place, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f)) {
            EndRow(vm.ends.first, "Choose where to start", Modifier.weight(1f)) { vm.pickEnd(origin = true) }
            Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            EndRow(vm.ends.second, "Choose where to go", Modifier.weight(1f)) { vm.pickEnd(origin = false) }
        }
        Column(Modifier.padding(end = 4.dp)) {
            PlainIconButton(Icons.Rounded.Close, "Close directions", vm::closeDirections)
            PlainIconButton(Icons.Rounded.SwapVert, "Swap start and destination", vm::swapEnds)
        }
    }
}

@Composable
private fun EndRow(end: Endpoint?, hint: String, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().clickable(onClickLabel = hint, role = Role.Button, onClick = onClick).padding(end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(
        if (end == null) hint else end.name ?: Format.coordinates(end.at, 5),
        style = MaterialTheme.typography.bodyLarge.tabular,
        color = if (end == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun DirectionsPanel(vm: MainViewModel, settings: Settings) {
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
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
            Message(
                if (vm.ends.first == null && vm.ends.second == null) "Choose two places" else if (vm.ends.first == null) "Choose where to start" else "Choose where to go",
                "Tap the map, or tap a line above to search",
            )
            val startHere = rememberWithReal(vm, vm::startFrom)
            if (vm.ends.first == null) SecondaryButton(
                if (vm.locating) "Finding you…" else "Start from current location",
                startHere,
                Modifier.fillMaxWidth(),
                Icons.Rounded.MyLocation,
            )
        }
        DirectionsState.Loading -> Box(Modifier.fillMaxWidth().height(72.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
        }
        DirectionsState.Offline -> {
            Message("Directions are out of reach", "Check your connection, then try again")
            SecondaryButton("Try again", vm::findDirections, Modifier.fillMaxWidth())
        }
        is DirectionsState.Found -> {
            if (state.options.isEmpty()) {
                if (vm.directionsMode == DirectionsMode.TRANSIT) {
                    Message("No public transport found", "It may not run now, or walking may be quicker")
                } else {
                    Message("No way found", "No road or path connects these two places")
                }
                return
            }
            // Cap suggestion list height so the live map retains comfortable breathing room on phones.
            val nowMillis = rememberClockMillis()
            val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
            Column(
                Modifier
                    .padding(top = 8.dp, bottom = 6.dp)
                    .heightIn(max = 176.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.options.forEachIndexed { i, s ->
                    Option(s, i == vm.chosen, i == 0 && state.options.size > 1, settings.units, nowMillis, is24Hour) { vm.chooseSuggestion(i) }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PinpointChip(
                    label = "Linger on arrival",
                    selected = vm.draft.linger,
                    onClick = { vm.setLingerOnArrival(!vm.draft.linger) },
                    icon = Icons.Rounded.Apartment,
                    accent = MaterialTheme.extra.simulated,
                    role = Role.Switch,
                )
                Credit(vm.directionsMode, Modifier.weight(1f, fill = false).padding(start = 8.dp))
            }
            if (allowed) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    PrimaryButton("Start", Icons.Rounded.PlayArrow, { vm.useSuggestion(play = true) }, Modifier.weight(1f))
                    SecondaryButton("Customize", { vm.useSuggestion(play = false) }, icon = Icons.Rounded.Tune)
                }
            } else {
                SetupCard(vm.access, LocalContext.current)
            }
        }
    }
}

@Composable
private fun Message(title: String, detail: String) = Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Option(s: Suggestion, on: Boolean, best: Boolean, units: Units, nowMillis: Long, is24Hour: Boolean, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (on) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .then(
                if (on) Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), shape)
                else Modifier,
            )
            .selectable(on, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (s.mode == DirectionsMode.TRANSIT) {
                Legs(s.planned.trip.legs)
                val first = s.planned.trip.legs.firstOrNull { it.mode.isRide }
                Detail(
                    if (first != null) "${s.departs} to ${s.arrives}  ·  ${first.departs} from ${first.board}"
                    else "${s.departs} to ${s.arrives}",
                )
            } else {
                Text(
                    if (s.via.isBlank()) s.mode.label else "Via ${s.via}",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val eta = Format.arrivalTime(s.seconds, nowMillis, is24Hour)
                Detail(listOfNotNull(Format.distance(s.meters, units), eta?.let { "ETA $it" }, if (best) "Fastest" else null).joinToString("  ·  "))
            }
        }
        Text(
            Format.duration(s.seconds),
            Modifier.padding(start = 12.dp),
            style = MaterialTheme.typography.titleMedium.tabular,
            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun Detail(text: String) = Text(
    text,
    Modifier.padding(top = 2.dp),
    style = MaterialTheme.typography.bodySmall.tabular,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1,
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
                val ink = if (fill.luminance() > 0.4f) darkInk else Color.White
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
    Text(
        text,
        modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .clickable(onClickLabel = "Open routing source") { uri.openUri(url) }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

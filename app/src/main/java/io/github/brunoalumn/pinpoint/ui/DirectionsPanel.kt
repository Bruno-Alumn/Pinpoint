package io.github.brunoalumn.pinpoint.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.Suggestion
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

/** Takes the search bar's place: where from, and where to. */
@Composable
fun DirectionsBar(vm: MainViewModel, modifier: Modifier) = Panel(modifier.height(108.dp), RoundedCornerShape(26.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            EndRow("From", vm.ends.first, "Choose where to start", Modifier.weight(1f)) { vm.pickEnd(origin = true) }
            Box(Modifier.padding(start = 48.dp).fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            EndRow("To", vm.ends.second, "Choose where to go", Modifier.weight(1f)) { vm.pickEnd(origin = false) }
        }
        Column(Modifier.padding(end = 6.dp)) {
            PlainIconButton(Icons.Rounded.Close, "Close directions", vm::closeDirections)
            PlainIconButton(Icons.Rounded.SwapVert, "Swap start and destination", vm::swapEnds)
        }
    }
}

@Composable
private fun EndRow(label: String, end: Endpoint?, hint: String, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().clickable(onClickLabel = hint, role = Role.Button, onClick = onClick).padding(start = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        if (label == "From") {
            Box(Modifier.size(12.dp).border(3.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
        } else {
            Icon(Icons.Rounded.Place, null, tint = MaterialTheme.colorScheme.secondary)
        }
    }
    Text(
        if (end == null) hint else end.name ?: Format.coordinates(end.at, 5),
        Modifier.padding(start = 12.dp),
        style = MaterialTheme.typography.bodyLarge.tabular,
        color = if (end == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun DirectionsPanel(vm: MainViewModel, settings: Settings) {
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    Segmented(
        DirectionsMode.entries.map { it to it.label }, vm.directionsMode, vm::travelBy, Modifier.fillMaxWidth(),
        mapOf(
            DirectionsMode.DRIVE to Icons.Rounded.DirectionsCar, DirectionsMode.TRANSIT to Icons.Rounded.DirectionsBus,
            DirectionsMode.WALK to TravelMode.WALK.icon, DirectionsMode.CYCLE to TravelMode.CYCLE.icon,
        ),
    )
    when (val state = vm.directions) {
        DirectionsState.Idle -> {
            Message(
                if (vm.ends.first == null && vm.ends.second == null) "Choose two places" else if (vm.ends.first == null) "Choose where to start" else "Choose where to go",
                "Tap the map, or tap a line above to search",
            )
            val startHere = rememberWithReal(vm, vm::startFrom)
            if (vm.ends.first == null) QuietButton(
                if (vm.locating) "Finding you" else "Start from current location", startHere, Modifier.fillMaxWidth(), Icons.Rounded.MyLocation,
            )
        }
        DirectionsState.Loading -> Box(Modifier.fillMaxWidth().height(76.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
        }
        DirectionsState.Offline -> {
            Message("Directions are out of reach", "Check your connection, then try again")
            QuietButton("Try again", vm::findDirections, Modifier.fillMaxWidth())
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
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                state.options.forEachIndexed { i, s -> Option(s, i == vm.chosen, i == 0 && state.options.size > 1, settings.units) { vm.chooseSuggestion(i) } }
            }
            Credit(vm.directionsMode)
            if (allowed) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Start", Icons.Rounded.PlayArrow, { vm.useSuggestion(play = true) }, Modifier.weight(1f))
                    QuietButton("Options", { vm.useSuggestion(play = false) }, Modifier.height(50.dp), Icons.Rounded.Tune)
                }
            } else {
                SetupCard(vm.access, LocalContext.current)
            }
        }
    }
}

@Composable
private fun Message(title: String, detail: String) = Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 14.dp, bottom = 12.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Option(s: Suggestion, on: Boolean, best: Boolean, units: Units, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
        .background(if (on) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
        .selectable(on, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 60.dp)
        .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        if (s.mode == DirectionsMode.TRANSIT) {
            Legs(s.planned.trip.legs)
            val first = s.planned.trip.legs.first { it.mode.isRide }
            Detail("${s.departs} to ${s.arrives}  ·  ${first.departs} from ${first.board}")
        } else {
            Text(
                if (s.via.isBlank()) s.mode.label else "Via ${s.via}",
                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Detail(listOfNotNull(Format.distance(s.meters, units), if (best) "Fastest" else null).joinToString("  ·  "))
        }
    }
    Text(Format.duration(s.seconds), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium.tabular)
}

@Composable
private fun Detail(text: String) = Text(
    text, Modifier.padding(top = 2.dp),
    style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1, overflow = TextOverflow.Ellipsis,
)

/** Walk, bus 25, walk: the shape of a journey at a glance. */
@Composable
private fun Legs(legs: List<TripLeg>) = Row(
    Modifier.horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    for (leg in legs) {
        // A few steps across a platform are not worth a mention.
        if (!leg.mode.isRide && leg.seconds < 60) continue
        if (leg.mode.isRide) {
            val fill = leg.color?.let { Color(0xFF000000 or it.toLong()) } ?: MaterialTheme.colorScheme.primary
            val ink = if (fill.luminance() > 0.4f) Color(0xFF12151D) else Color.White
            Row(
                Modifier.clip(RoundedCornerShape(7.dp)).background(fill)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(7.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(leg.mode.icon, leg.mode.label, Modifier.size(15.dp), tint = ink)
                if (!leg.line.isNullOrBlank()) Text(leg.line, Modifier.padding(start = 4.dp), color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(leg.mode.icon, leg.mode.label, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${(leg.seconds / 60).toInt().coerceAtLeast(1)}", style = MaterialTheme.typography.labelMedium.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Credit(mode: DirectionsMode) {
    val uri = LocalUriHandler.current
    val (text, url) = when (mode) {
        DirectionsMode.TRANSIT -> "Sets off right away. Timetables: Transitous" to "https://transitous.org/sources/"
        DirectionsMode.DRIVE -> "Without live traffic. Routes: OSRM, OpenStreetMap" to "https://project-osrm.org/"
        else -> "Routes: FOSSGIS, OpenStreetMap" to "https://routing.openstreetmap.de/about.html"
    }
    Text(
        text,
        Modifier.padding(start = 6.dp, bottom = 10.dp).clip(MaterialTheme.shapes.extraSmall).clickable(onClickLabel = "Open source") { uri.openUri(url) }.padding(6.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

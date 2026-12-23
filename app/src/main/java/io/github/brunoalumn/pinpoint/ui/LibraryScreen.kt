package io.github.brunoalumn.pinpoint.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra

@Composable
fun ScreenHeader(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(64.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    PlainIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
    Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
    trailing()
}

@Composable
fun LibraryScreen(vm: MainViewModel, units: Units) {
    val library by vm.store.library.collectAsStateWithLifecycle()
    val shelf = vm.shelf
    val running by vm.runner.status.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Place?>(null) }
    var renaming by remember { mutableStateOf<SavedRoute?>(null) }
    val export = rememberExporter(vm)

    Column(Modifier.statusBarsPadding()) {
        ScreenHeader("Library", { vm.screen = Screen.MAP }) {
            if (shelf == Shelf.RECENT && library.history.isNotEmpty()) {
                AccentTextButton("Clear", vm::clearHistory)
            }
            if (shelf == Shelf.ROUTINES) AccentTextButton("New", { vm.editRoutine(null) })
        }
        Segmented(Shelf.entries.map { it to it.label }, shelf, { vm.shelf = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        LazyColumn(contentPadding = PaddingValues(top = 10.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp)) {
            when (shelf) {
                Shelf.FAVORITES -> {
                    if (library.favorites.isEmpty()) item {
                        EmptyState(Icons.Rounded.StarBorder, "No favorites yet", "Tap the star next to any place on the map to keep it here.")
                    }
                    items(library.favorites, key = { it.id }) { place ->
                        ListRow(
                            Icons.Rounded.Star, place.name, Format.coordinates(place.at), { vm.show(place.name, place.at) },
                            Modifier.animateItem(), tint = MaterialTheme.extra.star, clickLabel = "Show on map",
                        ) {
                            PlainIconButton(Icons.Rounded.NearMe, "Teleport to ${place.name}", { vm.teleportTo(place.name, place.at) }, tint = MaterialTheme.colorScheme.secondary)
                            RowMenu(place.name) { close ->
                                MenuItem("Edit", Icons.Rounded.Edit) { close(); editing = place }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeFavorite(place.id) }
                            }
                        }
                    }
                }
                Shelf.ROUTES -> {
                    if (library.routes.isEmpty()) item {
                        EmptyState(Icons.Rounded.Route, "No saved routes yet", "Draw or import a route on the map, then save it from the route menu.")
                    }
                    items(library.routes, key = { it.id }) { route ->
                        ListRow(
                            Icons.Rounded.Route, route.name, describe(route, units), { vm.openRoute(route) },
                            Modifier.animateItem(), clickLabel = "Show on map",
                        ) {
                            PlainIconButton(Icons.Rounded.PlayArrow, "Play ${route.name}", { vm.openRoute(route, play = true) }, tint = MaterialTheme.colorScheme.secondary)
                            RowMenu(route.name) { close ->
                                MenuItem("Rename", Icons.Rounded.Edit) { close(); renaming = route }
                                MenuItem("Export GPX", Icons.Rounded.SaveAlt) { close(); export(route) }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeRoute(route.id) }
                            }
                        }
                    }
                }
                Shelf.ROUTINES -> {
                    if (library.routines.isEmpty()) item {
                        EmptyState(Icons.Rounded.EventRepeat, "No routines yet", "Chain places together, such as home, work and the gym, and let Pinpoint live the day for you.")
                        QuietButton("New routine", { vm.editRoutine(null) }, Modifier.fillMaxWidth().padding(horizontal = 40.dp))
                    }
                    items(library.routines, key = { it.id }) { r ->
                        val now = running?.takeIf { it.routine.id == r.id }
                        ListRow(
                            Icons.Rounded.EventRepeat, r.name, now?.text ?: describe(r), { vm.editRoutine(r) },
                            Modifier.animateItem(), clickLabel = "Edit",
                            tint = if (now != null) MaterialTheme.extra.live else MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            if (now != null) {
                                PlainIconButton(Icons.Rounded.Stop, "Stop ${r.name}", vm.runner::cancel, tint = MaterialTheme.colorScheme.error)
                            } else {
                                PlainIconButton(Icons.Rounded.PlayArrow, "Run ${r.name}", { vm.startRoutine(r) }, tint = MaterialTheme.colorScheme.secondary)
                            }
                            RowMenu(r.name) { close ->
                                MenuItem("Edit", Icons.Rounded.Edit) { close(); vm.editRoutine(r) }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeRoutine(r.id) }
                            }
                        }
                    }
                }
                Shelf.RECENT -> {
                    if (library.history.isEmpty()) item {
                        EmptyState(Icons.Rounded.History, "Nothing here yet", "Places and routes you use show up here.")
                    }
                    items(library.history, key = { it.id }) { entry ->
                        val route = entry.route
                        ListRow(
                            if (route == null) Icons.Rounded.Place else Icons.Rounded.Route,
                            entry.name,
                            "${ago(entry.usedAt)}  ·  ${route?.let { describe(it, units) } ?: Format.coordinates(entry.at, 5)}",
                            { vm.openHistory(entry) }, Modifier.animateItem(), clickLabel = "Show on map",
                        ) {
                            PlainIconButton(
                                if (route == null) Icons.Rounded.NearMe else Icons.Rounded.PlayArrow,
                                if (route == null) "Teleport to ${entry.name}" else "Play ${entry.name}",
                                { vm.replay(entry) }, tint = MaterialTheme.colorScheme.secondary,
                            )
                            RowMenu(entry.name) { close ->
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.store.removeHistory(entry.id) }
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { place ->
        NameDialog("Edit favorite", place.name, { editing = null }, place.at) { name, at ->
            vm.store.updateFavorite(place.id, name, at ?: place.at)
        }
    }
    renaming?.let { route ->
        NameDialog("Rename route", route.name, { renaming = null }) { name, _ -> vm.store.renameRoute(route.id, name) }
    }
}

@Composable
private fun RowMenu(name: String, items: @Composable (close: () -> Unit) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    PlainIconButton(Icons.Rounded.MoreVert, "Options for $name", { open = true })
    DropdownMenu(open, { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { items { open = false } }
}

private fun describe(r: Routine): String {
    val schedule = r.schedule?.takeIf { it.on }?.let { "${Format.days(it.days)} at ${Format.minuteOfDay(it.minute)}" }
    return listOfNotNull(schedule, if (r.steps.size == 1) "1 step" else "${r.steps.size} steps").joinToString("  ·  ")
}

@Composable
private fun describe(route: SavedRoute, units: Units): String {
    val meters = remember(route.path) { Geo.length(route.path) }
    return listOfNotNull(
        Format.distance(meters, units),
        if (route.realisticTrip != null) "Realistic pace" else Format.speed(route.speedKmh, units),
        when (route.loop) {
            LoopMode.ONCE -> null
            LoopMode.LOOP -> "Loop"
            LoopMode.PING_PONG -> "Ping-pong"
        },
    ).joinToString("  ·  ")
}

private fun ago(time: Long): String {
    val now = System.currentTimeMillis()
    return if (now - time < DateUtils.MINUTE_IN_MILLIS) "Now"
    else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

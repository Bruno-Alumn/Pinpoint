package io.github.brunoalumn.pinpoint.ui

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.FavoriteTagFilter
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val SHELF_TABS = listOf(Shelf.FAVORITES, Shelf.RECENT, Shelf.ROUTES, Shelf.ROUTINES)

/** Low-frequency projection of [MockState] so 2–5 Hz motion ticks never recompose LibraryScreen. */
@Immutable
internal data class LibraryMockState(
    val injecting: Boolean,
    val paused: Boolean,
    val activeRouteId: String?,
    val origin: LatLng?,
    val stationaryPosition: LatLng?,
) {
    companion object {
        fun from(s: MockState): LibraryMockState = LibraryMockState(
            injecting = s.injecting,
            paused = s.run == RunState.PAUSED,
            activeRouteId = s.route?.route?.id?.takeIf { it.isNotEmpty() },
            origin = s.origin.takeIf { s.injecting },
            stationaryPosition = s.position.takeIf { s.injecting && s.speedMps <= 0.0 },
        )
    }
}

private fun initialLibraryMock(vm: MainViewModel): LibraryMockState = LibraryMockState.from(vm.session.state.value)

@Composable
fun ScreenHeader(title: String, onBack: () -> Unit, shortTitle: String = title, trailing: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp).heightIn(min = 60.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    PlainIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
    FittingText(
        listOf(title, shortTitle),
        Modifier.weight(1f).padding(start = 6.dp).semantics(mergeDescendants = true) { heading() },
        color = LocalContentColor.current,
        style = MaterialTheme.typography.titleLarge,
    )
    trailing()
}

@Composable
fun LibraryScreen(vm: MainViewModel, units: Units) {
    val library by vm.store.library.collectAsStateWithLifecycle()
    val shelf = vm.shelf
    val running by vm.runner.status.collectAsStateWithLifecycle()
    val mock by remember(vm) {
        vm.session.state.map(LibraryMockState::from).distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(vm) { initialLibraryMock(vm) })
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var previewingId by rememberSaveable { mutableStateOf<String?>(null) }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var untaggedOnly by rememberSaveable { mutableStateOf(false) }

    val activeSelectedTag = selectedTag
    val rawTagFilter = when {
        untaggedOnly -> FavoriteTagFilter.Untagged
        activeSelectedTag != null -> FavoriteTagFilter.Tag(activeSelectedTag)
        else -> FavoriteTagFilter.All
    }
    val tagFilter = remember(library.favorites, rawTagFilter) {
        LibraryFilter.reconcileFilter(library.favorites, rawTagFilter)
    }
    LaunchedEffect(tagFilter) {
        if (tagFilter == FavoriteTagFilter.All && (selectedTag != null || untaggedOnly)) {
            selectedTag = null
            untaggedOnly = false
        }
    }

    val tagSummaries = remember(library.favorites) { LibraryFilter.collectTags(library.favorites) }
    val untaggedCount = remember(library.favorites) { LibraryFilter.untaggedCount(library.favorites) }
    val showUntagged = untaggedCount > 0
    val routeLengthCache = remember { HashMap<String, Pair<List<RoutePoint>, Double>>() }

    val filteredFavorites = remember(shelf, library.favorites, filterQuery, tagFilter) {
        if (shelf == Shelf.FAVORITES) LibraryFilter.filterFavorites(library.favorites, filterQuery, tagFilter) else emptyList()
    }
    val filteredRoutes = remember(shelf, library.routes, filterQuery) {
        if (shelf == Shelf.ROUTES) LibraryFilter.filterRoutes(library.routes, filterQuery) else emptyList()
    }
    val filteredRoutines = remember(shelf, library.routines, filterQuery) {
        if (shelf == Shelf.ROUTINES) LibraryFilter.filterRoutines(library.routines, filterQuery) else emptyList()
    }
    val filteredHistory = remember(shelf, library.history, filterQuery) {
        if (shelf == Shelf.RECENT) LibraryFilter.filterHistory(library.history, filterQuery) else emptyList()
    }

    val shelfSize = when (shelf) {
        Shelf.FAVORITES -> library.favorites.size
        Shelf.ROUTES -> library.routes.size
        Shelf.ROUTINES -> library.routines.size
        Shelf.RECENT -> library.history.size
    }
    val showFilterBar = shelfSize >= FILTER_FROM || filterQuery.isNotEmpty()
    val is24Hour = is24HourClock()

    val export = rememberExporter(vm)
    val importGpx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importGpx) }
    val paused = mock.paused

    val clearFilters = {
        filterQuery = ""
        selectedTag = null
        untaggedOnly = false
    }

    val inRail = LocalInSideRail.current
    val bottomPadding = if (inRail) 16.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp

    Column(Modifier.then(if (inRail) Modifier else Modifier.statusBarsPadding()).imePadding()) {
        ScreenHeader("Library", { vm.screen = Screen.MAP }) {
            when (shelf) {
                Shelf.RECENT -> if (library.history.isNotEmpty()) AccentTextButton("Clear", vm::clearHistory)
                Shelf.ROUTES -> AccentTextButton("Import", { importGpx.launch(arrayOf("*/*")) })
                Shelf.ROUTINES -> AccentTextButton("New", { vm.editRoutine(null) })
                Shelf.FAVORITES -> Unit
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            // Beside the map there is just enough room for all four.
            horizontalArrangement = Arrangement.spacedBy(if (inRail) 6.dp else 8.dp),
        ) {
            SHELF_TABS.forEach { tab ->
                PinpointChip(
                    label = tab.label,
                    selected = shelf == tab,
                    onClick = { vm.shelf = tab },
                    modifier = Modifier.revealed(shelf == tab),
                    role = Role.Tab,
                    horizontalPadding = if (inRail) 10.dp else null,
                )
            }
        }
        if (showFilterBar) {
            LibraryFilterBar(
                query = filterQuery,
                placeholder = when (shelf) {
                    Shelf.FAVORITES -> "Filter favorites or tags"
                    Shelf.ROUTES -> "Filter saved routes"
                    Shelf.ROUTINES -> "Filter routines"
                    Shelf.RECENT -> "Filter recent history"
                },
                onQueryChange = { filterQuery = it },
                onClear = { filterQuery = "" },
            )
        }
        val showTagFilterRow = shelf == Shelf.FAVORITES && tagSummaries.isNotEmpty()
        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding)) {
            if (showTagFilterRow) {
                item(key = "tagFilterRow") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup()
                            .padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PinpointChip(
                            label = "All · ${library.favorites.size}",
                            selected = tagFilter is FavoriteTagFilter.All,
                            onClick = {
                                selectedTag = null
                                untaggedOnly = false
                            },
                            modifier = Modifier.revealed(tagFilter is FavoriteTagFilter.All),
                            role = Role.RadioButton,
                        )
                        for (summary in tagSummaries) {
                            val active = tagFilter is FavoriteTagFilter.Tag && tagFilter.name.equals(summary.tag, ignoreCase = true)
                            PinpointChip(
                                label = "${summary.tag} · ${summary.count}",
                                selected = active,
                                onClick = {
                                    if (active) {
                                        selectedTag = null
                                        untaggedOnly = false
                                    } else {
                                        selectedTag = summary.tag
                                        untaggedOnly = false
                                    }
                                },
                                modifier = Modifier.revealed(active),
                                role = Role.RadioButton,
                            )
                        }
                        if (showUntagged) {
                            val active = tagFilter is FavoriteTagFilter.Untagged
                            PinpointChip(
                                label = "Untagged · $untaggedCount",
                                selected = active,
                                onClick = {
                                    if (active) {
                                        untaggedOnly = false
                                    } else {
                                        selectedTag = null
                                        untaggedOnly = true
                                    }
                                },
                                modifier = Modifier.revealed(active),
                                role = Role.RadioButton,
                            )
                        }
                    }
                }
            }
            when (shelf) {
                Shelf.FAVORITES -> {
                    if (library.favorites.isEmpty()) item {
                        EmptyState(
                            Icons.Rounded.StarBorder,
                            "No favorites yet",
                            "Tap the star next to any place on the map to keep it here.",
                        )
                    } else if (filteredFavorites.isEmpty()) item {
                        FilteredEmptyState("No matching favorites", clearFilters)
                    }
                    items(filteredFavorites, key = { it.id }) { place ->
                        val activeHere = mock.injecting && (
                            mock.stationaryPosition?.let { Geo.distance(it, place.at) <= 5.0 } == true ||
                                mock.origin?.let { Geo.distance(it, place.at) <= 5.0 } == true
                            )
                        val about = favoriteDetail(place, (tagFilter as? FavoriteTagFilter.Tag)?.name)
                        val detail = if (activeHere) {
                            val aboutText = if (place.tags.isEmpty()) "\u2066$about\u2069" else about
                            underWay(paused, aboutText)
                        } else about
                        ListRow(
                            icon = Icons.Rounded.Star,
                            title = place.name,
                            detail = detail,
                            onClick = { vm.show(place.name, place.at) },
                            modifier = Modifier.animateItem(),
                            tint = MaterialTheme.extra.star,
                            clickLabel = "Show on map",
                            detailLines = 2,
                            detailLtr = place.tags.isEmpty() && !activeHere,
                        ) {
                            if (activeHere) {
                                LiveBeaconDot(
                                    color = if (paused) MaterialTheme.extra.paused else MaterialTheme.extra.simulated,
                                    active = !paused,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                            PlainIconButton(Icons.Rounded.NearMe, "Teleport to ${place.name}", { vm.teleportTo(place.name, place.at) }, tint = MaterialTheme.colorScheme.secondary)
                            RowMenu(place.name) { close ->
                                MenuItem("Edit favorite", Icons.Rounded.Edit) { close(); vm.editingFavoriteId = place.id }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeFavorite(place.id) }
                            }
                        }
                    }
                }
                Shelf.ROUTES -> {
                    if (library.routes.isEmpty()) item {
                        EmptyState(
                            Icons.Rounded.Route,
                            "No saved routes yet",
                            "Draw a route on the map, or import a GPX, KML or GeoJSON file, then save it.",
                            action = {
                                SecondaryButton("Import route", { importGpx.launch(arrayOf("*/*")) }, icon = Icons.Rounded.FileOpen)
                            },
                        )
                    } else if (filteredRoutes.isEmpty()) item {
                        FilteredEmptyState("No matching routes", clearFilters)
                    }
                    items(filteredRoutes, key = { it.id }) { route ->
                        val activeRoute = route.id.isNotEmpty() && mock.activeRouteId == route.id
                        val statusColor = if (paused) MaterialTheme.extra.paused else MaterialTheme.extra.simulated
                        val routeDesc = describe(route, units, routeLengthCache)
                        val routeDetail = if (activeRoute) underWay(paused, routeDesc) else routeDesc
                        ListRow(
                            Icons.Rounded.Route, route.name, routeDetail, { vm.openRoute(route) },
                            Modifier.animateItem(),
                            tint = if (activeRoute) statusColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            clickLabel = "Show on map",
                            detailLines = 2,
                        ) {
                            if (activeRoute) {
                                LiveBeaconDot(
                                    color = statusColor,
                                    active = !paused,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                            PlainIconButton(Icons.Rounded.PlayArrow, "Play ${route.name}", { vm.openRoute(route, play = true) }, tint = MaterialTheme.colorScheme.secondary)
                            RowMenu(route.name) { close ->
                                MenuItem("Rename", Icons.Rounded.Edit) { close(); renamingId = route.id }
                                MenuItem("Export GPX", Icons.Rounded.SaveAlt) { close(); export(route) }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeRoute(route.id) }
                            }
                        }
                    }
                }
                Shelf.ROUTINES -> {
                    if (library.routines.isEmpty()) item {
                        EmptyState(
                            Icons.Rounded.EventRepeat,
                            "No routines yet",
                            "A routine moves between places, such as home, work and the gym, at the times you set.",
                            action = {
                                SecondaryButton("New routine", { vm.editRoutine(null) }, icon = Icons.Rounded.Add)
                            },
                        )
                        RoutineTemplateList(library.favorites, vm::applyRoutineTemplate)
                    } else if (filteredRoutines.isEmpty()) item {
                        FilteredEmptyState("No matching routines", clearFilters)
                    }
                    items(filteredRoutines, key = { it.id }) { r ->
                        val now = running?.takeIf { it.routine.id == r.id }
                        val statusColor = if (paused) MaterialTheme.extra.paused else MaterialTheme.extra.live
                        ListRow(
                            Icons.Rounded.EventRepeat, r.name, now?.let { routineUnderWay(paused, it.text) } ?: describe(r, is24Hour), { vm.editRoutine(r) },
                            Modifier.animateItem(), clickLabel = "Edit", detailLines = 2,
                            tint = if (now != null) statusColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            if (now != null) {
                                LiveBeaconDot(
                                    color = statusColor,
                                    active = !paused,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                                PlainIconButton(Icons.Rounded.Stop, "Stop ${r.name}", vm.runner::cancel, tint = MaterialTheme.colorScheme.error)
                            } else {
                                PlainIconButton(Icons.Rounded.PlayArrow, "Run ${r.name}", { vm.startRoutine(r) }, tint = MaterialTheme.colorScheme.secondary)
                            }
                            RowMenu(r.name) { close ->
                                MenuItem("Edit", Icons.Rounded.Edit) { close(); vm.editRoutine(r) }
                                MenuItem("Preview timeline", Icons.Rounded.Schedule) { close(); previewingId = r.id }
                                MenuItem("Duplicate", Icons.Rounded.ContentCopy) { close(); vm.duplicateRoutine(r.id) }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeRoutine(r.id) }
                            }
                        }
                    }
                }
                Shelf.RECENT -> {
                    if (library.history.isEmpty()) item {
                        EmptyState(Icons.Rounded.History, "Nothing here yet", "Places and routes you use show up here.")
                    } else if (filteredHistory.isEmpty()) item {
                        FilteredEmptyState("No matching history", clearFilters)
                    }
                    items(filteredHistory, key = { it.id }) { entry ->
                        val route = entry.route
                        val fav = remember(library.favorites, entry.at, route) {
                            if (route == null) vm.store.favoriteAt(entry.at) else null
                        }
                        ListRow(
                            if (route == null) Icons.Rounded.Place else Icons.Rounded.Route,
                            entry.name,
                            "${ago(entry.usedAt)}  ·  ${route?.let { describe(it, units, routeLengthCache) } ?: "\u2066${Format.coordinates(entry.at, 5)}\u2069"}",
                            { vm.openHistory(entry) }, Modifier.animateItem(), clickLabel = "Show on map", detailLines = 2,
                        ) {
                            PlainIconButton(
                                if (route == null) Icons.Rounded.NearMe else Icons.Rounded.PlayArrow,
                                if (route == null) "Teleport to ${entry.name}" else "Play ${entry.name}",
                                { vm.replay(entry) }, tint = MaterialTheme.colorScheme.secondary,
                            )
                            RowMenu(entry.name) { close ->
                                if (route == null) {
                                    if (fav == null) {
                                        MenuItem("Save to favorites", Icons.Rounded.StarBorder) {
                                            close()
                                            val saved = vm.store.addFavorite(entry.name, entry.at)
                                            vm.notices.trySend(Notice("Saved to favorites", "Add tags") { vm.editingFavoriteId = saved.id })
                                        }
                                    } else {
                                        MenuItem("Edit favorite", Icons.Rounded.Edit) {
                                            close()
                                            vm.editingFavoriteId = fav.id
                                        }
                                        MenuItem("Remove favorite", Icons.Rounded.Star) {
                                            close()
                                            vm.removeFavorite(fav.id)
                                        }
                                    }
                                }
                                MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.removeHistory(entry.id) }
                            }
                        }
                    }
                }
            }
        }
    }

    library.routes.firstOrNull { it.id == renamingId }?.let { route ->
        NameDialog("Rename route", route.name, { renamingId = null }) { name, _ -> vm.renameRoute(route.id, name) }
    }
    library.routines.firstOrNull { it.id == previewingId }?.let { r ->
        RoutinePreviewSheet(
            routine = r,
            units = units,
            onDismiss = { previewingId = null },
            onEdit = {
                previewingId = null
                vm.editRoutine(r)
            },
            onRun = {
                previewingId = null
                vm.startRoutine(r)
            },
        )
    }
}

@Composable
private fun LibraryFilterBar(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val keyboard = LocalFocusManager.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .heightIn(min = 44.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        placeholder,
                        Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
                    textStyle = MaterialTheme.typography.bodyMedium.tabular.copy(color = MaterialTheme.colorScheme.onSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions { keyboard.clearFocus() },
                )
            }
            if (query.isNotEmpty()) {
                PlainIconButton(Icons.Rounded.Close, "Clear filter", onClear)
            }
        }
    }
}

/** The detail of the place or route in use. Its dot says nothing to screen readers, so the words have to. */
internal fun underWay(paused: Boolean, about: String) = "${if (paused) "Paused" else "Active"}  ·  $about"

/** What a routine is doing already tells that it runs, but not that it is paused. */
internal fun routineUnderWay(paused: Boolean, doing: String) = if (paused) underWay(true, doing) else doing

@Composable
private fun FilteredEmptyState(title: String, onClear: () -> Unit) {
    Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        EmptyState(
            Icons.Rounded.SearchOff,
            title,
            "Try a different search or clear your filters.",
            action = { SecondaryButton("Clear filters", onClear) },
        )
    }
}

@Composable
internal fun RowMenu(name: String, items: @Composable (close: () -> Unit) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    PlainIconButton(Icons.Rounded.MoreVert, "Options for $name", { open = true })
    PinpointMenu(open, { open = false }) { items { open = false } }
}

/** Shorter lists fit on the screen, where there is nothing to filter. */
private const val FILTER_FROM = 8

private fun describe(r: Routine, is24Hour: Boolean): String {
    r.schedule?.takeIf { it.on }?.let { return Format.schedule(it, is24Hour) }
    return if (r.steps.size == 1) "1 step" else "${r.steps.size} steps"
}

/** Memoizes [Geo.length] per saved route ID & path identity so LazyColumn scrolling skips repeated O(N) scans. */
internal fun cachedRouteLengthMeters(
    cache: MutableMap<String, Pair<List<RoutePoint>, Double>>,
    route: SavedRoute,
): Double {
    val key = route.id.takeIf { it.isNotEmpty() } ?: return Geo.length(route.path)
    val hit = cache[key]
    if (hit != null && hit.first === route.path) return hit.second
    val meters = Geo.length(route.path)
    if (cache.size > 512) cache.clear()
    cache[key] = route.path to meters
    return meters
}

@Composable
private fun describe(
    route: SavedRoute,
    units: Units,
    lengthCache: MutableMap<String, Pair<List<RoutePoint>, Double>>,
): String {
    val meters = remember(route.id, route.path) { cachedRouteLengthMeters(lengthCache, route) }
    return listOfNotNull(
        Format.distance(meters, units),
        if (route.realisticTrip != null) "Realistic pace" else Format.speed(route.speedKmh, units),
        when (route.loop) {
            LoopMode.ONCE -> null
            LoopMode.LOOP -> "Loop"
            LoopMode.PING_PONG -> "Both\u00A0ways"
        },
    ).joinToString("  ·  ")
}

private fun ago(time: Long): String {
    val now = System.currentTimeMillis()
    return if (now - time < DateUtils.MINUTE_IN_MILLIS) "Now"
    else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

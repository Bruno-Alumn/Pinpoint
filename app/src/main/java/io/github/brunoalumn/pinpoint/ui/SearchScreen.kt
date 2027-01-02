package io.github.brunoalumn.pinpoint.ui

import android.content.ClipboardManager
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private fun initialMockAvailable(vm: MainViewModel): Boolean =
    vm.session.state.value.let { it.injecting && it.position != null }

private fun currentMockPosition(vm: MainViewModel): LatLng? = vm.session.state.value.position

@Composable
fun SearchScreen(vm: MainViewModel) {
    val library by vm.store.library.collectAsStateWithLifecycle()
    val prefs by vm.store.prefs.collectAsStateWithLifecycle()
    val units = prefs.settings.units
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    var field by remember { mutableStateOf(TextFieldValue(vm.query, TextRange(0, vm.query.length))) }
    val origin = remember { vm.map.center }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(vm.query) {
        if (vm.query != field.text) field = TextFieldValue(vm.query, TextRange(vm.query.length))
    }

    val mockAvailable by remember(vm) {
        vm.session.state.map { it.injecting && it.position != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(vm) { initialMockAvailable(vm) })
    val picking = vm.picking
    // The screen may be closed, or choosing something else, by the time there is a fix.
    val pickReal = rememberWithReal(vm) { if (picking != null && vm.picking === picking) vm.show(null, it) }

    val typed = vm.typedLocation
    val link = CoordinateParser.firstUrl(vm.query)
    val swapped = remember(vm.query, typed, link) {
        if (typed == null && link == null) CoordinateParser.detectSwapped(vm.query) else null
    }
    val matchingFavorites = remember(library.favorites, vm.query, typed, link) {
        if (vm.query.isNotBlank() && typed == null && link == null) {
            LibraryFilter.filterFavorites(library.favorites, vm.query)
        } else {
            emptyList()
        }
    }
    val matchingRecent = remember(library.history, vm.query, matchingFavorites, typed, link, picking) {
        if (vm.query.isNotBlank() && typed == null && link == null) {
            filterSearchRecent(library.history, vm.query, matchingFavorites, picking != null)
        } else {
            emptyList()
        }
    }
    // Enter takes the first answer on the list.
    val submit = {
        val state = vm.search
        when {
            typed != null -> vm.show(typed.label, typed.latLng)
            swapped != null -> vm.show(null, swapped)
            link != null -> vm.openText(vm.query)
            matchingFavorites.isNotEmpty() -> matchingFavorites.first().let { vm.show(it.name, it.at) }
            matchingRecent.isNotEmpty() -> vm.openHistory(matchingRecent.first())
            state is SearchState.Found && state.results.isNotEmpty() -> state.results.first().let { vm.show(it.name, it.at) }
            else -> {
                if (state is SearchState.Idle) vm.submitQuery()
                keyboard.clearFocus()
            }
        }
    }
    // Reads the clipboard only on explicit tap so Android 13+ never flashes an unsolicited paste toast.
    val pasteFromClipboard: () -> Unit = {
        val clip = context.getSystemService(ClipboardManager::class.java)
            ?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()
            ?.trim()
        if (!clip.isNullOrEmpty()) {
            field = TextFieldValue(clip, TextRange(clip.length))
            vm.onQuery(clip)
        } else {
            vm.notices.trySend(Notice("Clipboard is empty"))
        }
    }

    val inRail = LocalInSideRail.current
    val bottomPadding = if (inRail) 12.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp

    Column(Modifier.then(if (inRail) Modifier else Modifier.statusBarsPadding()).imePadding()) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).heightIn(min = 52.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                PlainIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", vm::closeScreen)
                val searchHint = vm.picking?.hint ?: "Place, coordinates or map link"
                Box(Modifier.weight(1f).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                    if (field.text.isEmpty()) Text(
                        searchHint,
                        Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BasicTextField(
                        field,
                        {
                            val changed = it.text != field.text
                            field = it
                            if (changed) vm.onQuery(it.text)
                        },
                        Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = searchHint },
                        textStyle = MaterialTheme.typography.bodyLarge.tabular.copy(color = MaterialTheme.colorScheme.onSurface),
                        singleLine = true,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions { submit() },
                    )
                }
                if (field.text.isNotEmpty()) {
                    PlainIconButton(Icons.Rounded.Close, "Clear", {
                        field = TextFieldValue("")
                        vm.onQuery("")
                        focus.requestFocus()
                    })
                } else {
                    val fontScale = LocalDensity.current.fontScale
                    if (fontScale >= 1.45f || (inRail && fontScale >= 1.3f)) {
                        PlainIconButton(Icons.Rounded.ContentPaste, "Paste from clipboard", pasteFromClipboard)
                    } else {
                        PinpointChip(
                            label = "Paste",
                            selected = false,
                            onClick = pasteFromClipboard,
                            modifier = Modifier.padding(end = 4.dp),
                            icon = Icons.Rounded.ContentPaste,
                            horizontalPadding = 10.dp,
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (vm.search is SearchState.Loading) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }

        LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding)) {
            when {
                typed != null -> item {
                    PlaceRow(
                        typed.label ?: Format.coordinates(typed.latLng),
                        "Coordinates",
                        typed.latLng,
                        vm,
                        titleLtr = typed.label == null,
                    )
                }
                link != null -> item {
                    ListRow(Icons.Rounded.Link, "Open map link", link, { vm.openText(vm.query) })
                }
                vm.query.isBlank() -> {
                    if (vm.picking != null && inRail) item {
                        Text(
                            "Search above or tap the map",
                            Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 2.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (vm.picking != null) item {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PinpointChip(
                                label = if (vm.locating) "Finding…" else if (mockAvailable) "Real" else "Current",
                                selected = vm.locating,
                                onClick = pickReal,
                                icon = Icons.Rounded.MyLocation,
                                accent = MaterialTheme.extra.real,
                            )
                            if (mockAvailable) {
                                PinpointChip(
                                    label = "Mock",
                                    selected = false,
                                    onClick = { currentMockPosition(vm)?.let { vm.show(null, it) } },
                                    icon = Icons.Rounded.NearMe,
                                    accent = MaterialTheme.extra.simulated,
                                )
                            }
                            PinpointChip(
                                label = "Map center",
                                selected = false,
                                onClick = { vm.show(null, vm.map.center) },
                                icon = Icons.Rounded.CenterFocusWeak,
                            )
                        }
                    }
                    if (library.favorites.isNotEmpty()) {
                        item { SectionLabel("Favorites") }
                        items(library.favorites.take(5), key = { "f" + it.id }) {
                            PlaceRow(it.name, favoriteDetail(it), it.at, vm, star = true, detailLtr = it.tags.isEmpty())
                        }
                    }
                    // Only places can be picked, so past routes are no use there.
                    val recent = library.history.filter { vm.picking == null || it.route == null }.take(12)
                    if (recent.isNotEmpty()) {
                        item { SectionLabel("Recent") }
                        items(recent, key = { "h" + it.id }) { entry ->
                            val route = entry.route
                            ListRow(
                                if (route == null) Icons.Rounded.History else Icons.Rounded.Route,
                                entry.name,
                                if (route == null) Format.coordinates(entry.at) else "Route",
                                { vm.openHistory(entry) },
                                detailLtr = route == null,
                            ) {
                                if (vm.picking == null) PlainIconButton(
                                    if (route == null) Icons.Rounded.NearMe else Icons.Rounded.PlayArrow,
                                    if (route == null) "Teleport to ${entry.name}" else "Play ${entry.name}",
                                    { vm.replay(entry) }, tint = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    }
                    if (library.favorites.isEmpty() && library.history.isEmpty()) item {
                        EmptyState(
                            Icons.Rounded.TravelExplore, "Go anywhere",
                            "Type a city or address, paste coordinates, or share a pin from Google Maps to Pinpoint.",
                        )
                    }
                }
                else -> {
                    if (swapped != null) item {
                        ListRow(
                            icon = Icons.Rounded.SwapHoriz,
                            title = "Swap to \u2066${Format.coordinates(swapped)}\u2069?",
                            detail = "Latitude and longitude looked reversed",
                            onClick = { vm.show(null, swapped) },
                            tint = MaterialTheme.colorScheme.primary,
                            clickLabel = "Show swapped coordinates on map",
                        )
                    }
                    if (matchingFavorites.isNotEmpty()) {
                        item { SectionLabel("Favorites") }
                        items(matchingFavorites, key = { "mf" + it.id }) {
                            PlaceRow(it.name, favoriteDetail(it), it.at, vm, star = true, detailLtr = it.tags.isEmpty())
                        }
                    }
                    if (matchingRecent.isNotEmpty()) {
                        item { SectionLabel("Recent") }
                        items(matchingRecent, key = { "mr" + it.id }) { entry ->
                            val route = entry.route
                            ListRow(
                                if (route == null) Icons.Rounded.History else Icons.Rounded.Route,
                                entry.name,
                                if (route == null) Format.coordinates(entry.at) else "Route",
                                { vm.openHistory(entry) },
                                detailLtr = route == null,
                            ) {
                                if (vm.picking == null) PlainIconButton(
                                    if (route == null) Icons.Rounded.NearMe else Icons.Rounded.PlayArrow,
                                    if (route == null) "Teleport to ${entry.name}" else "Play ${entry.name}",
                                    { vm.replay(entry) }, tint = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    }
                    val hasLocalMatches = matchingFavorites.isNotEmpty() || matchingRecent.isNotEmpty() || swapped != null
                    when (val state = vm.search) {
                        SearchState.Loading -> if (!hasLocalMatches) item {
                            LoadingRowsSkeleton(count = 3, modifier = Modifier.padding(top = 4.dp))
                        }
                        is SearchState.Found -> {
                            if (state.results.isEmpty() && !hasLocalMatches) item {
                                Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                                    EmptyState(Icons.Rounded.SearchOff, "No places found", "Check the spelling, or try the city name on its own.")
                                }
                            } else if (state.results.isNotEmpty() && hasLocalMatches) {
                                item { SectionLabel("Places") }
                            }
                            itemsIndexed(
                                state.results,
                                key = { i, r -> "$i:${r.at.lat},${r.at.lng}:${r.name}" },
                            ) { _, r -> PlaceRow(r.name, detail(r.detail, origin, r.at, units), r.at, vm, detailLines = 2) }
                        }
                        SearchState.Offline, SearchState.Busy -> item {
                            val busy = state == SearchState.Busy
                            Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                                if (!hasLocalMatches) {
                                    EmptyState(
                                        if (busy) Icons.Rounded.HourglassEmpty else Icons.Rounded.CloudOff,
                                        if (busy) "Search is busy" else "Search needs a connection",
                                        if (busy) "Try again in a minute." else "Coordinates, favorites and history work offline.",
                                        action = { SecondaryButton("Try again", vm::retrySearch) },
                                    )
                                } else {
                                    SectionLabel(if (busy) "Search is busy" else "Online search unavailable")
                                    SecondaryButton("Try again", vm::retrySearch, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
}

private fun detail(text: String, from: LatLng, to: LatLng, units: Units): String =
    listOf(Format.distance(Geo.distance(from, to), units), text).filter { it.isNotEmpty() }.joinToString("  ·  ")

/** What tells favorites apart: the user's own tags, the one being filtered by first, or else where they are. */
internal fun favoriteDetail(place: Place, activeTag: String? = null): String =
    place.tags.sortedByDescending { it.equals(activeTag, ignoreCase = true) }
        .joinToString(", ").ifEmpty { Format.coordinates(place.at) }

@Composable
private fun PlaceRow(
    name: String,
    detail: String,
    at: LatLng,
    vm: MainViewModel,
    star: Boolean = false,
    detailLines: Int = 1,
    titleLtr: Boolean = false,
    detailLtr: Boolean = false,
) = ListRow(
    icon = if (star) Icons.Rounded.Star else Icons.Rounded.Place,
    title = name,
    detail = detail,
    onClick = { vm.show(name, at) },
    tint = if (star) MaterialTheme.extra.star else MaterialTheme.colorScheme.onSurfaceVariant,
    clickLabel = "Show on map",
    detailLines = detailLines,
    titleLtr = titleLtr,
    detailLtr = detailLtr,
) {
    if (vm.picking == null) PlainIconButton(Icons.Rounded.NearMe, "Teleport to $name", { vm.teleportTo(name, at) }, tint = MaterialTheme.colorScheme.secondary)
}

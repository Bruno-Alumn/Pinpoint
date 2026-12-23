package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.theme.extra

@Composable
fun SearchScreen(vm: MainViewModel) {
    val library by vm.store.library.collectAsStateWithLifecycle()
    val prefs by vm.store.prefs.collectAsStateWithLifecycle()
    val units = prefs.settings.units
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    var field by remember { mutableStateOf(TextFieldValue(vm.query, TextRange(0, vm.query.length))) }
    val origin = remember { vm.map.center }
    LaunchedEffect(Unit) { focus.requestFocus() }

    val mock by vm.session.state.collectAsStateWithLifecycle()
    val picking = vm.picking
    // The screen may be closed, or choosing something else, by the time there is a fix.
    val pickReal = rememberWithReal(vm) { if (picking != null && vm.picking === picking) vm.show(null, it) }

    val typed = vm.typedLocation
    val link = CoordinateParser.firstUrl(vm.query)
    // Enter takes the first answer on the list.
    val submit = {
        val state = vm.search
        when {
            typed != null -> vm.show(typed.label, typed.latLng)
            link != null -> vm.openText(vm.query)
            state is SearchState.Found && state.results.isNotEmpty() -> state.results.first().let { vm.show(it.name, it.at) }
            else -> keyboard.clearFocus()
        }
    }

    Column(Modifier.statusBarsPadding().imePadding()) {
        Row(Modifier.padding(horizontal = 6.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            PlainIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", vm::closeScreen)
            Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (field.text.isEmpty()) Text(
                    vm.picking?.hint ?: "Place, coordinates or map link",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BasicTextField(
                    field,
                    {
                        val changed = it.text != field.text
                        field = it
                        if (changed) vm.onQuery(it.text)
                    },
                    Modifier.fillMaxWidth().focusRequester(focus),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions { submit() },
                )
            }
            if (field.text.isNotEmpty()) PlainIconButton(Icons.Rounded.Close, "Clear", {
                field = TextFieldValue("")
                vm.onQuery("")
                focus.requestFocus()
            })
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (vm.search is SearchState.Loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), trackColor = MaterialTheme.colorScheme.outlineVariant)
            } else {
                androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        LazyColumn(contentPadding = PaddingValues(top = 6.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp)) {
            when {
                typed != null -> item {
                    PlaceRow(typed.label ?: Format.coordinates(typed.latLng), "Coordinates", typed.latLng, vm)
                }
                link != null -> item {
                    ListRow(Icons.Rounded.Link, "Open map link", link, { vm.openText(vm.query) })
                }
                vm.query.isBlank() -> {
                    if (vm.picking != null) item {
                        ListRow(
                            Icons.Rounded.MyLocation, if (mock.injecting) "Real location" else "Current location",
                            if (vm.locating) "Finding you" else if (mock.injecting) "Where this phone last was" else "Where this phone is now", pickReal,
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                        val at = mock.position
                        if (mock.injecting && at != null) ListRow(Icons.Rounded.NearMe, "Mock location", mock.name, { vm.show(null, at) })
                        val center = vm.map.center
                        ListRow(Icons.Rounded.CenterFocusWeak, "Map center", Format.coordinates(center), { vm.show(null, center) })
                    }
                    if (library.favorites.isNotEmpty()) {
                        item { SectionLabel("Favorites") }
                        items(library.favorites.take(5), key = { "f" + it.id }) {
                            PlaceRow(it.name, Format.coordinates(it.at), it.at, vm, star = true)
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
                else -> when (val state = vm.search) {
                    is SearchState.Found -> {
                        if (state.results.isEmpty()) item {
                            EmptyState(Icons.Rounded.SearchOff, "No places found", "Check the spelling, or try the city name on its own.")
                        }
                        items(state.results) { PlaceRow(it.name, detail(it.detail, origin, it.at, units), it.at, vm) }
                    }
                    SearchState.Offline -> item {
                        EmptyState(Icons.Rounded.CloudOff, "Search needs a connection", "Coordinates, favorites and history work offline.")
                        QuietButton("Try again", vm::retrySearch, Modifier.fillMaxWidth().padding(horizontal = 40.dp))
                    }
                    else -> Unit
                }
            }
        }
    }
}

private fun detail(text: String, from: LatLng, to: LatLng, units: Units): String =
    listOf(Format.distance(Geo.distance(from, to), units), text).filter { it.isNotEmpty() }.joinToString("  ·  ")

@Composable
private fun PlaceRow(name: String, detail: String, at: LatLng, vm: MainViewModel, star: Boolean = false) = ListRow(
    if (star) Icons.Rounded.Star else Icons.Rounded.Place, name, detail, { vm.show(name, at) },
    tint = if (star) MaterialTheme.extra.star else MaterialTheme.colorScheme.onSurfaceVariant,
    clickLabel = "Show on map",
) {
    if (vm.picking == null) PlainIconButton(Icons.Rounded.NearMe, "Teleport to $name", { vm.teleportTo(name, at) }, tint = MaterialTheme.colorScheme.secondary)
}

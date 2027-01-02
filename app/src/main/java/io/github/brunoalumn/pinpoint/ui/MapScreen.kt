package io.github.brunoalumn.pinpoint.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.brunoalumn.pinpoint.auto.RoutineStatus
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.data.FavoriteTagFilter
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.map.FavoriteClusters
import io.github.brunoalumn.pinpoint.map.FavoriteMapItem
import io.github.brunoalumn.pinpoint.map.LiveMarker
import io.github.brunoalumn.pinpoint.map.MapGestureListener
import io.github.brunoalumn.pinpoint.map.MapMarkers
import io.github.brunoalumn.pinpoint.map.MapView
import io.github.brunoalumn.pinpoint.map.RealMarker
import io.github.brunoalumn.pinpoint.map.WanderZone
import io.github.brunoalumn.pinpoint.map.background
import io.github.brunoalumn.pinpoint.map.credits
import io.github.brunoalumn.pinpoint.map.isDark
import io.github.brunoalumn.pinpoint.map.label
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.ui.theme.extra
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val LocationPermissions = arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)

/** Discrete content mode of the bottom dock so transitions crossfade cleanly without resetting state. */
internal enum class DockMode { DIRECTIONS, PIN, ROUTE_EDITOR, ROUTE_PLAYER }

internal fun resolveDockMode(directionsOpen: Boolean, tab: PanelTab, hasActiveRoute: Boolean): DockMode = when {
    directionsOpen -> DockMode.DIRECTIONS
    tab == PanelTab.PIN -> DockMode.PIN
    hasActiveRoute -> DockMode.ROUTE_PLAYER
    else -> DockMode.ROUTE_EDITOR
}

/**
 * Low-frequency projection of [MockState] for map chrome so 2–5 Hz telemetry ticks
 * (position, speed, ETA) never recompose MapView, layerBackdrop glass, or top/side bars.
 */
@Immutable
private data class MapChromeState(
    val active: Boolean,
    val injecting: Boolean,
    val joystickVisible: Boolean,
    val building: List<LatLng>,
    val lingerOrigin: LatLng?,
    val lingerRadiusM: Double?,
    val lingerReturning: Boolean,
    val routePath: List<RoutePoint>?,
    val routeLoop: LoopMode?,
    val routeTrip: Trip?,
    val routeStops: List<RoutePoint>?,
) {
    companion object {
        fun from(s: MockState): MapChromeState {
            val r = s.route?.route
            return MapChromeState(
                active = s.active,
                injecting = s.injecting,
                joystickVisible = s.joystick.visible,
                building = s.building?.outline.orEmpty(),
                lingerOrigin = s.origin.takeIf { s.mode == MoveMode.LINGER && s.lingerRadiusM != null },
                lingerRadiusM = s.lingerRadiusM.takeIf { s.mode == MoveMode.LINGER },
                lingerReturning = s.lingerReturning && s.mode == MoveMode.LINGER,
                routePath = r?.path,
                routeLoop = r?.loop,
                routeTrip = r?.trip,
                routeStops = r?.stops,
            )
        }
    }
}

private fun initialMapChrome(vm: MainViewModel): MapChromeState = MapChromeState.from(vm.session.state.value)

private fun initialHasActiveRoute(vm: MainViewModel): Boolean = vm.session.state.value.route != null

private fun initialDockSession(vm: MainViewModel, units: Units): DockSessionState =
    DockSessionState.from(vm.session.state.value, units)

private fun initialLivePill(vm: MainViewModel, units: Units): LivePillSnapshot =
    LivePillSnapshot.from(vm.session.state.value, vm.runner.status.value, units)

private fun initialFavorites(vm: MainViewModel): List<Place> = vm.store.library.value.favorites

/** An action on the real location, which asks for the permission first if it has to. */
@Composable
fun rememberWithReal(vm: MainViewModel, then: (LatLng) -> Unit): () -> Unit {
    val latest by rememberUpdatedState(then)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) vm.withReal { latest(it) }
        else vm.notices.trySend(Notice("Pinpoint needs the location permission for this"))
    }
    return { if (vm.real.allowed) vm.withReal { latest(it) } else ask.launch(LocationPermissions) }
}

@Composable
fun MapScreen(
    vm: MainViewModel,
    settings: Settings,
    layer: MapLayer,
    fold: FoldPosture = FoldPosture.Flat,
    onTopBarHeightChanged: (Dp) -> Unit = {},
    onPillStackHeightChanged: (Dp) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val chrome by remember(vm) {
        vm.session.state.map(MapChromeState::from).distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(vm) { initialMapChrome(vm) })

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(chrome.active) {
        if (chrome.active && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    // Real-location permission is deferred until the user explicitly requests Locate or Current location.
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) vm.findMe()
    }
    val real by vm.real.fix.collectAsStateWithLifecycle()
    val locate = {
        // A second tap goes from the mock position to the real one.
        val shown = chrome.injecting && vm.following && vm.centerOnReal()
        if (!shown && !vm.centerOnMock()) {
            if (vm.real.allowed) vm.findMe() else location.launch(LocationPermissions)
        }
    }

    val live = rememberLiveMarker(vm, settings.movingIntervalMs)
    LaunchedEffect(vm) {
        snapshotFlow { live.value?.at }.collect { at ->
            if (at != null && vm.following && !vm.map.animating && !vm.map.gesturing) vm.map.jumpTo(at)
        }
    }

    val favorites by remember(vm) {
        vm.store.library.map { it.favorites }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(vm) { initialFavorites(vm) })
    val reconciledMapTag = remember(favorites, vm.mapFavoriteTag) {
        reconcileMapFavoriteTag(favorites, vm.mapFavoriteTag)
    }
    LaunchedEffect(reconciledMapTag) {
        if (vm.mapFavoriteTag != reconciledMapTag) vm.mapFavoriteTag = reconciledMapTag
    }
    val shownFavorites = remember(favorites, settings.showFavoritesOnMap, reconciledMapTag) {
        if (!settings.showFavoritesOnMap) emptyList()
        else if (reconciledMapTag == null) favorites
        else LibraryFilter.filterFavorites(favorites, "", FavoriteTagFilter.Tag(reconciledMapTag))
    }
    val projectedFavorites = remember(shownFavorites) { FavoriteClusters.project(shownFavorites) }
    val directionEnds = if (vm.directionsOpen) DirectionsStops.mapMarkers(vm.waypoints) else emptyList()
    val shownStops = if (vm.directionsOpen) emptyList()
        else if (chrome.routePath != null) chrome.routeStops.orEmpty()
        else if (vm.tab == PanelTab.ROUTE) vm.draft.stops else emptyList()
    val activePin = vm.pin?.at?.takeIf { vm.tab == PanelTab.PIN }
    val excludedFavoriteCoords = remember(activePin, directionEnds, shownStops) {
        buildList(directionEnds.size + shownStops.size + 1) {
            activePin?.let(::add)
            for (e in directionEnds) add(e.at)
            for (s in shownStops) add(s.latLng)
        }
    }
    val latestProjected = rememberUpdatedState(projectedFavorites)
    val latestExcluded = rememberUpdatedState(excludedFavoriteCoords)

    val stopReach = with(density) { 24.dp.toPx() }
    val listener = remember(vm, density) {
        object : MapGestureListener {
            private fun stopAt(at: Offset): Int? = vm.draft.stops.indices
                .map { it to (vm.map.toScreen(vm.draft.stops[it].latLng) - at).getDistance() }
                .filter { it.second < stopReach }.minByOrNull { it.second }?.first

            private fun favoriteAt(at: Offset): FavoriteMapItem? {
                val projected = latestProjected.value
                if (projected.isEmpty()) return null
                val vp = FavoriteClusters.viewportOf(vm.map, density.density) ?: return null
                val items = FavoriteClusters.layout(projected, vp, latestExcluded.value)
                return FavoriteClusters.hitTest(items, at.x, at.y, stopReach)
            }

            private fun handleFavorite(item: FavoriteMapItem, onSingle: (Place) -> Unit) {
                when (item) {
                    is FavoriteMapItem.Single -> onSingle(item.place)
                    is FavoriteMapItem.Cluster -> {
                        if (FavoriteClusters.shouldSelectDirectly(item.places, vm.map.zoom)) {
                            val currentPin = vm.pin
                            val currentId = FavoriteClusters.resolveSelectedId(
                                places = item.places,
                                activeFavoriteId = currentPin?.favoriteId,
                                activePinAt = currentPin?.at,
                                activePinName = currentPin?.name,
                            )
                            FavoriteClusters.pickNext(item.places, currentId)?.let(onSingle)
                        } else {
                            vm.expandFavoriteCluster(item.places)
                        }
                    }
                }
            }

            private val editing
                get() = vm.screen == Screen.MAP && vm.picking == null && !vm.opening &&
                    !vm.directionsOpen && vm.tab == PanelTab.ROUTE && vm.session.state.value.route == null

            override fun onTap(at: Offset) {
                val hit = if (editing) stopAt(at) else null
                val action = resolveMapTapAction(
                    picking = vm.picking != null,
                    screen = vm.screen,
                    opening = vm.opening,
                    directionsOpen = vm.directionsOpen,
                    tab = vm.tab,
                    routeActive = vm.session.state.value.route != null,
                    hitStop = hit != null,
                ) ?: return
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                when (action) {
                    MapTapAction.PICK_PLACE -> {
                        favoriteAt(at)?.let { return handleFavorite(it) { place -> vm.show(place.name, place.at) } }
                        vm.show(null, vm.map.toLatLng(at))
                    }
                    MapTapAction.DIRECTIONS_END -> {
                        favoriteAt(at)?.let { return handleFavorite(it) { place -> vm.tapEnd(place.at, place.name) } }
                        vm.tapEnd(vm.map.toLatLng(at))
                    }
                    MapTapAction.SELECT_STOP -> if (hit != null) vm.selectStop(hit)
                    MapTapAction.ADD_STOP -> {
                        favoriteAt(at)?.let { return handleFavorite(it) { place -> vm.addStop(place.at, place.name) } }
                        vm.addStop(vm.map.toLatLng(at))
                    }
                    MapTapAction.DROP_PIN -> {
                        favoriteAt(at)?.let { return handleFavorite(it) { place -> vm.selectFavoriteOnMap(place) } }
                        vm.dropPinAt(vm.map.toLatLng(at))
                    }
                }
            }

            override fun grab(at: Offset): Int? = if (editing) stopAt(at) else null
            override fun onDrag(handle: Int, to: Offset) = vm.moveStop(handle, vm.map.toLatLng(to), done = false)
            override fun onDragEnd(handle: Int) {
                vm.draft.stops.getOrNull(handle)?.let { vm.moveStop(handle, it.latLng, done = true) }
            }
            override fun onMapMoved() = vm.onMapMoved()
        }
    }

    val glass = rememberLayerBackdrop()
    val busy = layer == MapLayer.SATELLITE || layer == MapLayer.TERRAIN || layer.isDark != MaterialTheme.extra.dark
    val glassValue = remember(glass, busy) { Glass(glass, busy) }
    CompositionLocalProvider(LocalGlass provides glassValue) { BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = isWideLayout(maxWidth)
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val rtl = direction == LayoutDirection.Rtl
        val start = safe.calculateStartPadding(direction)
        val end = safe.calculateEndPadding(direction)
        val top = safe.calculateTopPadding()
        // The map stays put when the keyboard of another screen opens on top of it.
        val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding().coerceAtMost(48.dp)
        var panel by remember { mutableStateOf(0.dp) }
        var topBarHeight by remember { mutableStateOf(TopBarHeight) }
        val panelWidth = if (wide) sidePanelContentWidth(maxWidth, start, fold, rtl) else maxWidth - start - end - 24.dp
        val mapStart = rightPaneStart(maxWidth, start, fold, rtl)
        val railChromeOccluded = isMapRailChromeOccluded(vm.screen)

        // The crosshair glides with the panel (or centers in the upper half in tabletop posture).
        val coverage = with(density) { mapBottomInset(maxWidth, maxHeight, bottom, panel, fold).toPx() }
        val covered by animateFloatAsState(coverage, tween(200), label = "covered")
        val header = topBarHeight.coerceAtLeast(if (vm.directionsOpen) directionsBarHeight(vm.waypoints.size) else TopBarHeight) + 12.dp
        val topTargetPx = with(density) { (if (wide) top else top + header).toPx() }
        val topCovered by animateFloatAsState(topTargetPx, tween(200), label = "topCovered")
        val settled by rememberUpdatedState(panel > 0.dp && covered == coverage && topCovered == topTargetPx)
        val paneInsetPx = with(density) { (if (wide) mapStart else 0.dp).toPx() }
        SideEffect {
            vm.map.insets(
                top = topCovered,
                bottom = covered,
                left = if (rtl) 0f else paneInsetPx,
                right = if (rtl) paneInsetPx else 0f,
            )
        }
        LaunchedEffect(vm.suggestion, vm.directionsOpen) {
            val shown = vm.suggestion?.takeIf { vm.directionsOpen } ?: return@LaunchedEffect
            // The list is about to change height. The room for the map is known once it settles.
            delay(80)
            snapshotFlow { settled }.first { it }
            vm.map.fit(shown.planned.path.map { it.latLng })
        }

        val activePath = chrome.routePath
        val options = (vm.directions as? DirectionsState.Found)?.options.orEmpty().takeIf { vm.directionsOpen }.orEmpty()
        val path = if (vm.directionsOpen) {
            vm.suggestion?.planned?.path.orEmpty()
        } else if (activePath != null) {
            remember(activePath, chrome.routeLoop) {
                val open = activePath.size > 1 && Geo.distance(activePath.last().latLng, activePath.first().latLng) > 1
                if (chrome.routeLoop == LoopMode.LOOP && open) activePath + activePath.first() else activePath
            }
        } else if (vm.tab == PanelTab.ROUTE) vm.draft.path else emptyList()

        val lingerOrigin = chrome.lingerOrigin
        val lingerRadius = chrome.lingerRadiusM
        val previewRadius = vm.lingerRadiusPreviewM
        val wanderZone = if (lingerOrigin != null && lingerRadius != null) {
            WanderZone(
                center = lingerOrigin,
                radiusM = lingerRadius,
                label = Format.radius(lingerRadius, settings.units),
                previewRadiusM = previewRadius,
                previewLabel = previewRadius?.let { Format.radius(it, settings.units) },
                returning = chrome.lingerReturning,
            )
        } else null

        MapView(
            state = vm.map,
            layer = layer,
            loader = vm.tiles,
            markers = MapMarkers(
                path = path,
                trip = if (vm.directionsOpen) vm.suggestion?.planned?.trip else if (activePath != null) chrome.routeTrip else vm.draft.trip,
                alternatives = remember(options, vm.chosen) { options.filterIndexed { i, _ -> i != vm.chosen }.map { it.planned.path } },
                ends = directionEnds,
                stops = shownStops,
                selectedStop = vm.selectedStop,
                building = chrome.building,
                wanderZone = wanderZone,
                pin = activePin,
                crosshair = vm.tab == PanelTab.PIN && vm.pin == null && !vm.following,
                you = real?.let { RealMarker(it.at, it.accuracyM, live = !chrome.injecting) },
                favorites = shownFavorites,
            ),
            live = { live.value },
            scrubPreview = { vm.scrubPreview },
            scrubPlanning = { chrome.routePath == null },
            listener = listener,
            // A layer of its own, so the glass reuses the drawn map instead of drawing it again.
            modifier = Modifier.fillMaxSize().layerBackdrop(glass).graphicsLayer(),
        )

        val scrim = if (layer.isDark) Color(0xFF121417) else Color(0xFFF4F3EF)
        Box(
            Modifier.fillMaxWidth().height(top + if (layer == MapLayer.SATELLITE) 28.dp else 20.dp)
                .background(Brush.verticalGradient(listOf(scrim.copy(alpha = if (layer == MapLayer.SATELLITE) 0.78f else 0.72f), scrim.copy(alpha = 0f)))),
        )

        val bar = Modifier
            .padding(start = start + 12.dp, end = if (wide) 0.dp else end + 12.dp, top = top + 8.dp)
            .then(if (wide) Modifier.width(panelWidth) else Modifier.fillMaxWidth())
            .occludedFromAccessibilityAndFocus(railChromeOccluded)
            .onSizeChanged {
                val measured = with(density) { it.height.toDp() }
                topBarHeight = measured
                onTopBarHeightChanged(measured)
            }
        AnimatedContent(
            targetState = vm.directionsOpen,
            modifier = bar,
            transitionSpec = { PinpointMotion.barSwap(targetState) },
            label = "topMapBar",
        ) { inDirections ->
            if (inDirections) {
                DirectionsBar(vm, Modifier.fillMaxWidth(), directionsWaypointsMaxHeight(maxHeight))
            } else {
                TopMapBar(vm, Modifier.fillMaxWidth())
            }
        }

        val showLivePill = chrome.active && vm.directionsOpen
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(
                    start = if (wide) mapStart + 12.dp else start + 16.dp,
                    end = end + 16.dp,
                    top = top + if (wide) 12.dp else header + 8.dp,
                )
                .onSizeChanged { onPillStackHeightChanged(with(density) { it.height.toDp() }) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedVisibility(showLivePill, enter = PinpointMotion.pillEnter, exit = PinpointMotion.pillExit) {
                LiveDirectionsPill(vm, settings.units)
            }
            val activeDownload = vm.offlineDownload?.takeIf { it.active && !vm.layersSheetOpen }
            AnimatedVisibility(activeDownload != null, enter = PinpointMotion.pillEnter, exit = PinpointMotion.pillExit) {
                activeDownload?.let { progress ->
                    OfflineDownloadPill(
                        progress = progress,
                        onClick = { vm.layersSheetOpen = true },
                        onCancel = vm::cancelOfflineDownload,
                    )
                }
            }
            val activeMapTag = reconciledMapTag?.takeIf { settings.showFavoritesOnMap }
            AnimatedVisibility(activeMapTag != null, enter = PinpointMotion.pillEnter, exit = PinpointMotion.pillExit) {
                activeMapTag?.let { tag ->
                    FavoriteTagFilterPill(
                        tag = tag,
                        count = shownFavorites.size,
                        onClear = { vm.mapFavoriteTag = null },
                    )
                }
            }
            AnimatedVisibility(vm.tiles.offline, enter = PinpointMotion.pillEnter, exit = PinpointMotion.pillExit) {
                Panel(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, shape = CircleShape) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .heightIn(min = 44.dp)
                            .clickable(role = Role.Button, onClickLabel = "Retry loading map tiles", onClick = vm.tiles::retryNow)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Offline · Tap to retry",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        // BottomEnd on wide/square foldables keeps Layers/Joystick/Locate within easy right-thumb reach,
        // and clears the horizontal crease above the bottom dock in half-folded tabletop posture.
        val simulatedAccent = MaterialTheme.extra.simulated
        val controlsBottom = mapControlsBottomPadding(maxWidth, maxHeight, bottom, panel, fold)
        val horizontalControls = useHorizontalMapControls(maxWidth, maxHeight, top, header, controlsBottom)
        val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        Panel(
            Modifier.align(Alignment.BottomEnd)
                .padding(end = end + 12.dp, bottom = controlsBottom),
            shape = RoundedCornerShape(24.dp),
        ) {
            if (horizontalControls) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MapButton(
                        Icons.Rounded.Layers,
                        "Map layers & offline map",
                        { vm.layersSheetOpen = true },
                        on = vm.offlineDownload?.active == true || (settings.showFavoritesOnMap && reconciledMapTag != null),
                        activeTint = MaterialTheme.colorScheme.primary,
                    )
                    VerticalDivider(Modifier.height(24.dp), color = dividerColor)
                    MapButton(
                        Icons.Rounded.SportsEsports,
                        "Joystick",
                        vm::toggleJoystick,
                        on = chrome.joystickVisible,
                        activeTint = simulatedAccent,
                    )
                    VerticalDivider(Modifier.height(24.dp), color = dividerColor)
                    Box(contentAlignment = Alignment.Center) {
                        MapButton(
                            Icons.Rounded.MyLocation,
                            if (!chrome.injecting) "My location" else if (vm.following && real != null) "Show my real location" else "Center on mock location",
                            locate,
                            on = vm.following && chrome.injecting,
                            activeTint = simulatedAccent,
                        )
                        if (vm.locating) CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 2.dp)
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    MapButton(
                        Icons.Rounded.Layers,
                        "Map layers & offline map",
                        { vm.layersSheetOpen = true },
                        on = vm.offlineDownload?.active == true || (settings.showFavoritesOnMap && reconciledMapTag != null),
                        activeTint = MaterialTheme.colorScheme.primary,
                    )
                    HorizontalDivider(Modifier.width(24.dp), color = dividerColor)
                    MapButton(
                        Icons.Rounded.SportsEsports,
                        "Joystick",
                        vm::toggleJoystick,
                        on = chrome.joystickVisible,
                        activeTint = simulatedAccent,
                    )
                    HorizontalDivider(Modifier.width(24.dp), color = dividerColor)
                    Box(contentAlignment = Alignment.Center) {
                        MapButton(
                            Icons.Rounded.MyLocation,
                            if (!chrome.injecting) "My location" else if (vm.following && real != null) "Show my real location" else "Center on mock location",
                            locate,
                            on = vm.following && chrome.injecting,
                            activeTint = simulatedAccent,
                        )
                        if (vm.locating) CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }

        val links = TextLinkStyles(SpanStyle())
        val creditsBottom = mapCreditsBottomPadding(maxWidth, maxHeight, bottom, panel, fold)
        Text(
            buildAnnotatedString {
                layer.credits.forEachIndexed { i, credit ->
                    if (i > 0) append(" ")
                    withLink(LinkAnnotation.Url(credit.url, links)) { append(credit.text) }
                }
            },
            Modifier
                .align(Alignment.BottomStart)
                .padding(
                    start = if (wide) mapStart + 6.dp else start + 14.dp,
                    bottom = (creditsBottom - 2.dp).coerceAtLeast(0.dp),
                    end = end + if (horizontalControls) 166.dp else 68.dp,
                )
                // Keeps the names of places underneath from running through the words.
                .background(
                    if (layer == MapLayer.SATELLITE) Color.Black.copy(alpha = 0.62f) else layer.background.copy(alpha = 0.9f),
                    RoundedCornerShape(6.dp),
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
            style = TextStyle(
                fontSize = 10.sp,
                lineHeight = 13.sp,
                color = when {
                    layer == MapLayer.SATELLITE -> Color(0xFFE4E7EE)
                    layer.isDark -> Color(0xFFB5BCC9)
                    else -> Color(0xFF565B65)
                },
                shadow = Shadow(scrim, blurRadius = if (layer == MapLayer.SATELLITE) 8f else 6f),
            ),
        )

        Panel(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = start + 12.dp, bottom = bottom + 12.dp)
                .width(panelWidth)
                .heightIn(max = dockMaxHeight(maxWidth, maxHeight, top, bottom, header, fold))
                .occludedFromAccessibilityAndFocus(railChromeOccluded)
                .onSizeChanged { panel = with(density) { it.height.toDp() } },
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            BottomDockContent(vm, settings)
        }
    } }

    if (vm.layersSheetOpen) LayerSheet(
        vm = vm,
        selected = settings.layer,
        activeLayer = layer,
        settings = settings,
        favorites = favorites,
        activeTag = reconciledMapTag,
        onDismiss = { vm.layersSheetOpen = false },
        onSelect = { choice -> vm.updateSettings { it.copy(layer = choice) } },
        onToggleFavorites = { on -> vm.updateSettings { it.copy(showFavoritesOnMap = on) } },
        onSelectTag = { tag -> vm.mapFavoriteTag = tag },
        onManageCache = {
            vm.openSettings(SettingsSection.STORAGE)
        },
    )
    if (vm.askOverlay) AlertDialog(
        onDismissRequest = { vm.askOverlay = false },
        shape = MaterialTheme.shapes.large,
        icon = { Icon(Icons.Rounded.SportsEsports, null, tint = MaterialTheme.extra.simulated) },
        title = { Text("Let the joystick float") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("To steer from inside other apps, Pinpoint needs Android's \"Display over other apps\" permission. Turn it on for Pinpoint, then come back.")
            }
        },
        confirmButton = {
            AccentTextButton("Open settings", {
                vm.waitForOverlayPermission()
                MockAccess.openOverlaySettings(context)
            })
        },
        dismissButton = { AccentTextButton("Not now", { vm.askOverlay = false }) },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}

/** Isolated collector so high-frequency route/speed ticks only recompose the bottom dock. */
@Composable
private fun BottomDockContent(vm: MainViewModel, settings: Settings) {
    val hasActiveRoute by remember(vm) {
        vm.session.state.map { it.route != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(vm) { initialHasActiveRoute(vm) })
    val mode = resolveDockMode(vm.directionsOpen, vm.tab, hasActiveRoute)
    AnimatedContent(
        targetState = mode,
        // In here rather than on the panel, whose shadow it would cut off.
        modifier = Modifier.animateContentSize(PinpointMotion.dockSizeSpec),
        transitionSpec = { PinpointMotion.modeCrossfade() },
        label = "bottomDockMode",
    ) { target ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) {
            when (target) {
                DockMode.DIRECTIONS -> DirectionsPanel(vm, settings)
                DockMode.PIN -> {
                    val session by remember(vm, settings.units) {
                        vm.session.state.map { DockSessionState.from(it, settings.units) }.distinctUntilChanged()
                    }.collectAsStateWithLifecycle(initialValue = remember(vm, settings.units) { initialDockSession(vm, settings.units) })
                    PinPanel(vm, session, settings)
                }
                DockMode.ROUTE_EDITOR -> {
                    val session by remember(vm, settings.units) {
                        vm.session.state.map { DockSessionState.from(it, settings.units) }.distinctUntilChanged()
                    }.collectAsStateWithLifecycle(initialValue = remember(vm, settings.units) { initialDockSession(vm, settings.units) })
                    RouteEditorPanel(vm, session, settings)
                }
                DockMode.ROUTE_PLAYER -> {
                    val mock by vm.session.state.collectAsStateWithLifecycle()
                    RoutePanel(vm, mock, settings)
                }
            }
        }
    }
}

/** Low-frequency projection for the floating Directions pill so 2–5 Hz ticks don't recompose it unnecessarily. */
@Immutable
internal data class LivePillSnapshot(val label: String, val paused: Boolean) {
    companion object {
        fun from(mock: MockState, routine: RoutineStatus?, units: Units): LivePillSnapshot =
            LivePillSnapshot(livePillLabel(mock, routine, units), mock.run == RunState.PAUSED)
    }
}

/** Isolated collector for the floating live pill shown during Directions. */
@Composable
private fun LiveDirectionsPill(vm: MainViewModel, units: Units) {
    val pill by remember(vm, units) {
        combine(vm.session.state, vm.runner.status) { mock, routine ->
            LivePillSnapshot.from(mock, routine, units)
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(vm, units) { initialLivePill(vm, units) })
    LiveSessionPill(
        label = pill.label,
        paused = pill.paused,
        onClick = vm::focusMock,
        onStop = vm::stop,
    )
}

private fun livePillLabel(mock: MockState, routine: RoutineStatus?, units: Units): String {
    val status = when {
        mock.run == RunState.PAUSED -> "Paused"
        routine != null -> routine.text
        mock.speedMps > 0 -> if (mock.mode == MoveMode.JOYSTICK) Format.speedFine(mock.speedMps * 3.6, units) else Format.speed(mock.speedMps * 3.6, units)
        else -> mock.modeLabel
    }
    return if (mock.name.isBlank() || routine != null) status else "$status · ${mock.name}"
}

/** Fills in the frames between fixes without recomposing MapScreen, so the dot glides instead of hopping. */
@Composable
private fun rememberLiveMarker(vm: MainViewModel, intervalMs: Long): androidx.compose.runtime.State<LiveMarker?> {
    val shown = remember { mutableStateOf<LiveMarker?>(null) }
    val latestInterval by rememberUpdatedState(intervalMs)
    LaunchedEffect(vm) {
        vm.session.state
            .map { s -> s.position?.let { LiveMarker(it, s.bearing, s.speedMps > 0, s.run == RunState.PAUSED) } to s.speedMps }
            .distinctUntilChanged()
            .collectLatest { (end, speedMps) ->
                if (end == null) {
                    shown.value = null
                    return@collectLatest
                }
                val from = shown.value
                // Anything the current speed cannot explain is a teleport.
                val near = from != null && Geo.distance(from.at, end.at) < maxOf(60.0, speedMps * 4)
                if (from == null || !near) {
                    shown.value = end
                    return@collectLatest
                }
                if (from.at == end.at && from.bearing == end.bearing) {
                    shown.value = end
                    return@collectLatest
                }
                var turn = (end.bearing - from.bearing) % 360
                if (turn > 180) turn -= 360 else if (turn < -180) turn += 360
                Animatable(0f).animateTo(1f, tween(latestInterval.toInt() + 40, easing = LinearEasing)) {
                    val quick = (value * 2.5f).coerceAtMost(1f)
                    shown.value = end.copy(at = Geo.interpolate(from.at, end.at, value.toDouble()), bearing = from.bearing + turn * quick)
                }
            }
    }
    return shown
}

/** Top map chrome: standalone search pill beside distinct Library and Settings glass pills. */
@Composable
private fun TopMapBar(vm: MainViewModel, modifier: Modifier) = Row(
    modifier,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Panel(Modifier.weight(1f).heightIn(min = TopBarHeight), CircleShape) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = TopBarHeight)
                .clickable(role = Role.Button, onClickLabel = "Search or paste a place") { vm.screen = Screen.SEARCH }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            FittingText(
                listOf("Search or paste…", "Search"),
                Modifier.padding(start = 10.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
    TopIconPill(Icons.Rounded.BookmarkBorder, "Library") { vm.screen = Screen.LIBRARY }
    TopIconPill(Icons.Rounded.Settings, "Settings") { vm.screen = Screen.SETTINGS }
}

@Composable
private fun TopIconPill(icon: ImageVector, label: String, onClick: () -> Unit) = Panel(Modifier.size(TopBarHeight), CircleShape) {
    Box(
        Modifier.fillMaxSize().clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun FavoriteTagFilterPill(tag: String, count: Int, onClear: () -> Unit) = Panel(shape = CircleShape) {
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClickLabel = "Clear favorite tag filter", onClick = onClear)
            .padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.Star, null, Modifier.size(14.dp), tint = MaterialTheme.extra.star)
        Text(
            "$tag · $count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            Icons.Rounded.Close,
            null,
            Modifier.size(15.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LayerSheet(
    vm: MainViewModel,
    selected: MapLayer?,
    activeLayer: MapLayer,
    settings: Settings,
    favorites: List<Place>,
    activeTag: String?,
    onDismiss: () -> Unit,
    onSelect: (MapLayer?) -> Unit,
    onToggleFavorites: (Boolean) -> Unit,
    onSelectTag: (String?) -> Unit,
    onManageCache: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val tagSummaries = remember(favorites) { LibraryFilter.collectTags(favorites) }
    val filteredCount = remember(favorites, activeTag) {
        if (activeTag == null) favorites.size
        else LibraryFilter.filterFavorites(favorites, "", FavoriteTagFilter.Tag(activeTag)).size
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 520.dp,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box {
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
                Text("Map layer", Modifier.padding(horizontal = 20.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                val fontScale = LocalDensity.current.fontScale
                val allLayers: List<Pair<String, MapLayer?>> = listOf("Auto" to null) + MapLayer.entries.map { it.label to it }
                BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    val cols = layerGridColumns(maxWidth.value, fontScale)
                    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        allLayers.chunked(cols).forEach { rowItems ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                rowItems.forEach { (label, tileLayer) ->
                                    LayerTile(label, tileLayer, selected == tileLayer, Modifier.weight(1f)) { onSelect(tileLayer) }
                                }
                                repeat(cols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                Text(
                    "Auto follows your light or dark theme.",
                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(
                    Modifier.padding(horizontal = 20.dp).padding(bottom = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                val favDetail = when {
                    favorites.isEmpty() -> "Save places to see tappable stars on the map"
                    !settings.showFavoritesOnMap -> "Hidden · ${favorites.size} saved"
                    activeTag != null -> "Showing $filteredCount tagged $activeTag"
                    // The tags below carry the numbers.
                    tagSummaries.isNotEmpty() -> null
                    else -> "Showing ${favorites.size} saved ${if (favorites.size == 1) "place" else "places"}"
                }
                PinpointSwitchRow(
                    title = "Favorites on map",
                    checked = settings.showFavoritesOnMap,
                    onCheckedChange = onToggleFavorites,
                    detail = favDetail,
                    horizontalPadding = 20.dp,
                )
                AnimatedVisibility(
                    visible = settings.showFavoritesOnMap && tagSummaries.isNotEmpty(),
                    enter = PinpointMotion.expandEnter,
                    exit = PinpointMotion.expandExit,
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PinpointChip(
                            label = "All · ${favorites.size}",
                            selected = activeTag == null,
                            onClick = { onSelectTag(null) },
                            modifier = Modifier.revealed(activeTag == null),
                            role = Role.RadioButton,
                        )
                        for (summary in tagSummaries) {
                            val on = activeTag?.equals(summary.tag, ignoreCase = true) == true
                            PinpointChip(
                                label = "${summary.tag} · ${summary.count}",
                                selected = on,
                                onClick = { onSelectTag(if (on) null else summary.tag) },
                                modifier = Modifier.revealed(on),
                                role = Role.RadioButton,
                            )
                        }
                    }
                }
                HorizontalDivider(
                    Modifier.padding(horizontal = 20.dp).padding(top = 6.dp, bottom = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                OfflineAreaSheetSection(
                    vm = vm,
                    activeLayer = activeLayer,
                    settings = settings,
                    onManageCache = onManageCache,
                )
            }
            // Over the whole title, without the host's margin above, so that no halves of letters show.
            Snackbars(LocalSnackbars.current, Modifier.align(Alignment.TopCenter).fillMaxWidth().offset(y = (-12).dp))
        }
    }
}

@Composable
private fun LayerTile(name: String, layer: MapLayer?, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val borderColor by animateColorAsState(
        if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        label = "layerBorder",
    )
    val textColor by animateColorAsState(
        if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "layerLabel",
    )
    Column(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .selectable(on, role = Role.RadioButton) {
                if (!on) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val previewPath = remember { Path() }
        val clipPath = remember { Path() }
        Box(
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clip(MaterialTheme.shapes.small)
                .border(width = if (on) 2.dp else 1.dp, color = borderColor, shape = MaterialTheme.shapes.small),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                if (layer == null) {
                    preview(MapLayer.DARK, previewPath)
                    clipPath.rewind()
                    clipPath.moveTo(size.width, 0f)
                    clipPath.lineTo(size.width, size.height)
                    clipPath.lineTo(0f, size.height)
                    clipPath.close()
                    drawContext.canvas.save()
                    drawContext.canvas.clipPath(clipPath)
                    preview(MapLayer.STANDARD, previewPath)
                    drawContext.canvas.restore()
                } else {
                    preview(layer, previewPath)
                }
            }
            if (on) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
        Text(
            name,
            Modifier.padding(top = 6.dp),
            style = if (on) MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp) else MaterialTheme.typography.labelMedium,
            color = textColor,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Column count (5, 3, or 2) for the map-layer preview grid so labels stay legible across widths and font scales. */
internal fun layerGridColumns(availableWidthDp: Float, fontScale: Float): Int {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val safeWidth = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else 320f
    return when {
        (safeWidth - 32f) / 5f >= 64f * safeScale -> 5
        (safeWidth - 16f) / 3f >= 68f * safeScale -> 3
        else -> 2
    }
}

internal enum class MapTapAction { PICK_PLACE, DIRECTIONS_END, SELECT_STOP, ADD_STOP, DROP_PIN }

internal fun resolveMapTapAction(
    picking: Boolean,
    screen: Screen,
    opening: Boolean,
    directionsOpen: Boolean,
    tab: PanelTab,
    routeActive: Boolean,
    hitStop: Boolean,
): MapTapAction? {
    if (opening) return null
    if (picking && screen == Screen.SEARCH) return MapTapAction.PICK_PLACE
    if (screen != Screen.MAP) return null
    if (directionsOpen) return MapTapAction.DIRECTIONS_END
    val editing = tab == PanelTab.ROUTE && !routeActive
    return when {
        editing && hitStop -> MapTapAction.SELECT_STOP
        editing -> MapTapAction.ADD_STOP
        tab == PanelTab.PIN -> MapTapAction.DROP_PIN
        else -> null
    }
}

private val PreviewColors = mapOf(
    MapLayer.STANDARD to arrayOf(Color(0xFFF4F3EF), Color(0xFFB9DDF0), Color(0xFFDCEDD0), Color(0xFFFFFFFF), Color(0xFFFFE0A0)),
    MapLayer.DARK to arrayOf(Color(0xFF121417), Color(0xFF0F2A3D), Color(0xFF1A261F), Color(0xFF31353E), Color(0xFF4A4B4E)),
    MapLayer.SATELLITE to arrayOf(Color(0xFF4C5A3C), Color(0xFF1B3346), Color(0xFF2F4527), Color(0xFF9A927E), Color(0xFFB9B09A)),
    MapLayer.TERRAIN to arrayOf(Color(0xFFE3E8CF), Color(0xFF9CC7E0), Color(0xFFB5D29A), Color(0xFFB98A5A), Color(0xFFE07A3C)),
)
private val TerrainContourStroke = Stroke(1.5f)

/** A small abstract of each layer's look: ground, water, a park and two roads. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.preview(layer: MapLayer, path: Path) {
    val c = PreviewColors.getValue(layer)
    val w = size.width
    val h = size.height
    drawRect(c[0])
    path.rewind()
    path.moveTo(w * .55f, 0f)
    path.quadraticTo(w * .6f, h * .45f, w, h * .4f)
    path.lineTo(w, 0f)
    path.close()
    drawPath(path, c[1])
    path.rewind()
    path.moveTo(0f, h * .6f)
    path.quadraticTo(w * .35f, h * .6f, w * .3f, h)
    path.lineTo(0f, h)
    path.close()
    drawPath(path, c[2])
    if (layer == MapLayer.TERRAIN) for (i in 0..2) {
        drawCircle(c[3], w * (.12f + .11f * i), Offset(w * .32f, h * .38f), style = TerrainContourStroke)
    } else {
        drawLine(c[3], Offset(w * .15f, 0f), Offset(w * .6f, h), 5f)
    }
    drawLine(c[4], Offset(0f, h * .42f), Offset(w, h * .74f), 7f)
}

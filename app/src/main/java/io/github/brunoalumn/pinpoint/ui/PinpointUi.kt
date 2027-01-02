package io.github.brunoalumn.pinpoint.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.map.isDark
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow

/** Shared top-bar height so MapScreen insets, DirectionsBar and SnackbarHost stay in lockstep. */
internal val TopBarHeight = 52.dp

/** Estimated height of [DirectionsBar] for a given waypoint count (rows capped at 4 before scrolling). */
internal fun directionsBarHeight(stopCount: Int): Dp {
    val rows = stopCount.coerceIn(2, 4)
    return (rows * 44 + (rows - 1) + 39).dp
}

/** Maximum scrollable height of the [DirectionsBar] waypoints list so short landscape viewports keep map room. */
internal fun directionsWaypointsMaxHeight(viewportHeight: Dp): Dp =
    if (viewportHeight < 480.dp) 116.dp else 176.dp

/** Resolves the active map layer when the user chooses Auto (null). */
internal fun activeMapLayer(preferred: MapLayer?, appDark: Boolean): MapLayer =
    preferred ?: if (appDark) MapLayer.DARK else MapLayer.STANDARD

/** True when an overlay screen (Search, Library, Routine, Settings) is docked inside the wide-screen floating rail. */
internal val LocalInSideRail = compositionLocalOf { false }

/**
 * Whether the status bar sits over a dark backdrop (so system status icons should be light).
 * On the map—and on wide layouts where docked overlay panels sit below the status bar—this
 * follows the active map layer; on full-screen phone overlays it follows the app theme.
 */
internal fun isStatusBarDark(appDark: Boolean, layer: MapLayer, screen: Screen, wide: Boolean): Boolean =
    if (screen == Screen.MAP || wide) layer.isDark else appDark

/**
 * Whether the bottom navigation bar / gesture pill sits over a dark backdrop (so system nav icons stay light).
 * Mirrors [isStatusBarDark]: follows the map layer on the map and wide layouts (where the map fills
 * the bottom edge behind the floating chrome) and the app theme on full-screen phone overlays.
 */
internal fun isNavBarDark(appDark: Boolean, layer: MapLayer, screen: Screen, wide: Boolean): Boolean =
    if (screen == Screen.MAP || wide) layer.isDark else appDark

/** Separating hinge bounds for half-open book (vertical) or tabletop (horizontal) foldables. */
@Composable
private fun rememberFoldPosture(): FoldPosture {
    val activity = LocalActivity.current ?: return FoldPosture.Flat
    val layout by remember(activity) { WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity) }.collectAsStateWithLifecycle(null)
    val fold = layout?.displayFeatures?.filterIsInstance<FoldingFeature>()
        ?.firstOrNull { it.isSeparating } ?: return FoldPosture.Flat
    return with(LocalDensity.current) {
        when (fold.orientation) {
            FoldingFeature.Orientation.VERTICAL -> FoldPosture(
                verticalLeft = fold.bounds.left.toDp(),
                verticalRight = fold.bounds.right.toDp(),
            )
            FoldingFeature.Orientation.HORIZONTAL -> FoldPosture(
                horizontalTop = fold.bounds.top.toDp(),
                horizontalBottom = fold.bounds.bottom.toDp(),
            )
            else -> FoldPosture.Flat
        }
    }
}

/** Shared breakpoint and side-pane width for unfolded foldables (near-square) and tablets. */
internal fun isWideLayout(maxWidth: Dp): Boolean = maxWidth >= 600.dp

/**
 * Half open like a book, the pane takes the left page up to the hinge, less its margins on both
 * sides, so nothing lies across the fold.
 */
internal fun sidePaneWidth(maxWidth: Dp, hinge: Dp? = null): Dp =
    hinge?.minus(24.dp)?.takeIf { it >= 280.dp && it < maxWidth - 280.dp } ?: (maxWidth * 0.45f).coerceIn(330.dp, 400.dp)

/** Whether the full map screen sits behind a phone overlay and should be hidden from TalkBack & keyboard focus. */
internal fun isMapPaneOccluded(screen: Screen, wide: Boolean): Boolean = !wide && screen != Screen.MAP

/** Whether the map's start-side bar and bottom dock sit behind a docked screen rail and should be hidden from focus. */
internal fun isMapRailChromeOccluded(screen: Screen): Boolean = screen != Screen.MAP

@Composable
fun PinpointUi(
    vm: MainViewModel,
    settings: Settings,
    dark: Boolean,
    onSystemBarsDark: (statusDark: Boolean, navDark: Boolean) -> Unit = { _, _ -> },
) {
    val snackbars = remember { SnackbarHostState() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(vm.screen) {
        if (vm.screen != Screen.SEARCH) focusManager.clearFocus(force = true)
    }
    LaunchedEffect(vm) {
        // The latest one replaces the one before.
        vm.notices.receiveAsFlow().collectLatest { notice ->
            val duration = if (notice.action != null) SnackbarDuration.Long else SnackbarDuration.Short
            var acted = false
            try {
                acted = snackbars.showSnackbar(notice.text, notice.action, duration = duration) == SnackbarResult.ActionPerformed
            } finally {
                if (!acted) notice.onGone()
            }
            if (acted) notice.onAction()
        }
    }
    BackHandler(vm.screen == Screen.MAP && vm.canStepBack) { vm.stepBack() }
    BackHandler(vm.screen != Screen.MAP) { vm.closeScreen() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = isWideLayout(maxWidth)
        val fold = rememberFoldPosture()
        val direction = LocalLayoutDirection.current
        val rtl = direction == LayoutDirection.Rtl
        val safePadding = WindowInsets.safeDrawing.asPaddingValues()
        val startInset = safePadding.calculateStartPadding(direction)
        val endInset = safePadding.calculateEndPadding(direction)
        val railWidth = sideRailFrameWidth(maxWidth, startInset, fold, rtl)
        val mapStart = rightPaneStart(maxWidth, startInset, fold, rtl)
        var mapTopBarHeight by remember { mutableStateOf(TopBarHeight) }
        var mapPillStackHeight by remember { mutableStateOf(0.dp) }
        val activeLayer = activeMapLayer(settings.layer, dark)
        val statusBarDark = isStatusBarDark(dark, activeLayer, vm.screen, wide)
        val navBarDark = isNavBarDark(dark, activeLayer, vm.screen, wide)
        LaunchedEffect(statusBarDark, navBarDark) { onSystemBarsDark(statusBarDark, navBarDark) }

        Box(Modifier.fillMaxSize().occludedFromAccessibilityAndFocus(isMapPaneOccluded(vm.screen, wide))) {
            CompositionLocalProvider(LocalSnackbars provides snackbars) {
                MapScreen(
                    vm = vm,
                    settings = settings,
                    layer = activeLayer,
                    fold = fold,
                    onTopBarHeightChanged = { mapTopBarHeight = it },
                    onPillStackHeightChanged = { mapPillStackHeight = it },
                )
            }
        }

        // On unfolded foldables & tablets, Search/Library/Routines/Settings dock on the left rail
        // as a single matte-ceramic floating card so the live interactive map remains visible on the right.
        // Out here it outlasts picking a place, which takes the editor off the screen.
        val editor = rememberSaveable(vm.editorVisit, saver = RoutineEditorState.Saver) { RoutineEditorState.of(vm.routine) }
        for (screen in listOf(Screen.LIBRARY, Screen.ROUTINE, Screen.SEARCH, Screen.SETTINGS)) {
            AnimatedVisibility(
                vm.screen == screen,
                modifier = if (wide) Modifier.align(Alignment.CenterStart).fillMaxHeight().width(railWidth) else Modifier.fillMaxSize(),
                enter = PinpointMotion.screenEnter(wide, rtl),
                exit = PinpointMotion.screenExit(wide, rtl),
            ) {
                CompositionLocalProvider(LocalInSideRail provides wide) {
                    ScreenFrame(
                        wide = wide,
                        modifier = Modifier
                            .occludedFromAccessibilityAndFocus(vm.screen != screen)
                            .semantics { isTraversalGroup = true },
                    ) {
                        when (screen) {
                            Screen.SEARCH -> SearchScreen(vm)
                            Screen.LIBRARY -> LibraryScreen(vm, settings.units)
                            Screen.ROUTINE -> RoutineScreen(vm, settings.units, editor)
                            else -> SettingsScreen(vm, settings)
                        }
                    }
                }
            }
        }

        // Keep snackbars clear of floating map status pills, right-edge buttons, and landscape display cutouts.
        val pillClearance = if (mapPillStackHeight > 0.dp) mapPillStackHeight + 8.dp else 0.dp
        val phoneMapSnackbarTop = (
            maxOf(mapTopBarHeight, if (vm.directionsOpen) directionsBarHeight(vm.waypoints.size) else TopBarHeight) +
                pillClearance + 16.dp
            ).coerceAtMost((maxHeight - 96.dp).coerceAtLeast(0.dp))
        val place = when {
            wide -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(start = mapStart + 12.dp, end = endInset + 72.dp, bottom = 16.dp)
            vm.screen == Screen.MAP -> Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(start = startInset + 12.dp, end = endInset + 12.dp, top = phoneMapSnackbarTop)
            else -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(start = startInset + 12.dp, end = endInset + 12.dp)
        }
        // An open sheet is a window above this one and shows them itself.
        if (!vm.layersSheetOpen) Snackbars(snackbars, place)
    }

    if (vm.editingFavoriteId != null) FavoriteEditorHost(vm)
    if (vm.pendingBackup != null) BackupRestoreHost(vm, settings)
}

/** The messages on show, for sheets, which would cover them otherwise. */
internal val LocalSnackbars = staticCompositionLocalOf { SnackbarHostState() }

@Composable
internal fun Snackbars(state: SnackbarHostState, modifier: Modifier = Modifier) = SnackbarHost(state, modifier.widthIn(max = 480.dp)) {
    Snackbar(
        it,
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        actionColor = MaterialTheme.colorScheme.inversePrimary,
    )
}

/**
 * Fills the screen, or is a floating card on a [wide] one. One and the same layout for both, so that folding the
 * phone keeps what is inside: scroll position, filters, open dialogs and the keyboard.
 */
@Composable
private fun ScreenFrame(wide: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Panel(
        modifier = modifier.then(
            if (wide) {
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp)
            } else {
                Modifier.fillMaxSize()
            },
        ),
        shape = if (wide) MaterialTheme.shapes.extraLarge else RectangleShape,
        useGlass = false,
        floating = wide,
    ) {
        Box(
            Modifier.fillMaxSize().then(if (wide) Modifier else Modifier.windowInsetsPadding(bars.only(WindowInsetsSides.Horizontal))),
            propagateMinConstraints = wide,
        ) {
            content()
        }
    }
}

@Composable
private fun BackupRestoreHost(vm: MainViewModel, settings: Settings) {
    val doc = vm.pendingBackup ?: return
    val library by vm.store.library.collectAsStateWithLifecycle()
    RestoreBackupDialog(
        document = doc,
        currentLibrary = library,
        currentSettings = settings,
        onDismiss = vm::dismissPendingBackup,
        onRestore = vm::applyPendingBackup,
    )
}

@Composable
private fun FavoriteEditorHost(vm: MainViewModel) {
    val library by vm.store.library.collectAsStateWithLifecycle()
    val editingFavorite = vm.editingFavoriteId?.let { id -> library.favorites.firstOrNull { it.id == id } }
    LaunchedEffect(vm.editingFavoriteId, editingFavorite) {
        if (vm.editingFavoriteId != null && editingFavorite == null) {
            vm.editingFavoriteId = null
        }
    }
    if (editingFavorite != null) {
        val suggested = remember(library.favorites) { LibraryFilter.suggestedTags(library.favorites) }
        FavoriteDialog(
            place = editingFavorite,
            suggestedTags = suggested,
            onDismiss = { vm.editingFavoriteId = null },
        ) { name, at, tags ->
            vm.editFavorite(editingFavorite.id, name, at, tags)
        }
    }
}

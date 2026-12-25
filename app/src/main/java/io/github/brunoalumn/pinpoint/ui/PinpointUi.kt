package io.github.brunoalumn.pinpoint.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.map.isDark
import kotlinx.coroutines.flow.receiveAsFlow

/** Shared top-bar heights so MapScreen insets, DirectionsBar and SnackbarHost stay in lockstep. */
internal val TopBarHeight = 52.dp
internal val DirectionsBarHeight = 128.dp

/** Estimated height of [DirectionsBar] for a given waypoint count (rows capped at 4 before scrolling). */
internal fun directionsBarHeight(stopCount: Int): Dp {
    val rows = stopCount.coerceIn(2, 4)
    return (rows * 44 + (rows - 1) + 39).dp
}

/** Resolves the active map layer when the user chooses Auto (null). */
internal fun activeMapLayer(preferred: MapLayer?, appDark: Boolean): MapLayer =
    preferred ?: if (appDark) MapLayer.DARK else MapLayer.STANDARD

/**
 * Whether the status bar sits over a dark backdrop (so system status icons should be light).
 * On the map—and on wide layouts where docked overlay panels sit below the status bar—this
 * follows the active map layer; on full-screen phone overlays it follows the app theme.
 */
internal fun isStatusBarDark(appDark: Boolean, layer: MapLayer, screen: Screen, wide: Boolean): Boolean =
    if (screen == Screen.MAP || wide) layer.isDark else appDark

/** Where a half-folded book-style hinge splits the window, or null when the screen is flat. */
@Composable
private fun rememberHinge(): Dp? {
    val activity = LocalActivity.current ?: return null
    val layout by remember(activity) { WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity) }.collectAsStateWithLifecycle(null)
    val fold = layout?.displayFeatures?.filterIsInstance<FoldingFeature>()
        ?.firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL } ?: return null
    return with(LocalDensity.current) { fold.bounds.left.toDp() }
}

/** Shared breakpoint and side-pane width for unfolded foldables (near-square) and tablets. */
internal fun isWideLayout(maxWidth: Dp): Boolean = maxWidth >= 600.dp

/**
 * Half open like a book, the pane takes the left page up to the hinge, less its margins on both
 * sides, so nothing lies across the fold.
 */
internal fun sidePaneWidth(maxWidth: Dp, hinge: Dp? = null): Dp =
    hinge?.minus(24.dp)?.takeIf { it >= 280.dp && it < maxWidth - 280.dp } ?: (maxWidth * 0.45f).coerceIn(330.dp, 400.dp)

@Composable
fun PinpointUi(
    vm: MainViewModel,
    settings: Settings,
    dark: Boolean,
    onStatusBarDark: (Boolean) -> Unit = {},
) {
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        vm.notices.receiveAsFlow().collect { notice ->
            snackbars.currentSnackbarData?.dismiss()
            val result = snackbars.showSnackbar(notice.text, notice.action, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) notice.onAction()
        }
    }
    BackHandler(vm.screen == Screen.MAP && vm.canStepBack) { vm.stepBack() }
    BackHandler(vm.screen != Screen.MAP) { vm.closeScreen() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = isWideLayout(maxWidth)
        val hinge = rememberHinge()
        val paneWidth = sidePaneWidth(maxWidth, hinge)
        val startInset = WindowInsets.safeDrawing.asPaddingValues().calculateLeftPadding(LocalLayoutDirection.current)
        // Matches the search bar and panel on the map, which keep clear of the inset themselves.
        val railWidth = (if (hinge != null) paneWidth else paneWidth + startInset) + 24.dp
        val activeLayer = activeMapLayer(settings.layer, dark)
        val statusBarDark = isStatusBarDark(dark, activeLayer, vm.screen, wide)
        LaunchedEffect(statusBarDark) { onStatusBarDark(statusBarDark) }

        MapScreen(vm, settings, activeLayer, hinge)

        // On unfolded foldables & tablets, Search/Library/Routines/Settings dock on the left rail
        // as a single matte-ceramic floating card so the live interactive map remains visible on the right.
        for (screen in listOf(Screen.LIBRARY, Screen.ROUTINE, Screen.SEARCH, Screen.SETTINGS)) {
            AnimatedVisibility(
                vm.screen == screen,
                modifier = if (wide) Modifier.align(Alignment.CenterStart).fillMaxHeight().width(railWidth) else Modifier.fillMaxSize(),
                enter = if (wide) fadeIn() + slideInHorizontally { -it / 3 } else fadeIn() + slideInVertically { it / 24 },
                exit = if (wide) fadeOut() + slideOutHorizontally { -it / 3 } else fadeOut() + slideOutVertically { it / 24 },
            ) {
                val content = @Composable {
                    when (screen) {
                        Screen.SEARCH -> SearchScreen(vm)
                        Screen.LIBRARY -> LibraryScreen(vm, settings.units)
                        Screen.ROUTINE -> RoutineScreen(vm, settings.units)
                        else -> SettingsScreen(vm, settings)
                    }
                }
                if (wide) {
                    Panel(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical + WindowInsetsSides.Left))
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
                        shape = MaterialTheme.shapes.extraLarge,
                        useGlass = false,
                        content = content,
                    )
                } else {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
                }
            }
        }

        // Keep snackbars centered inside the visible map viewport on wide screens and clear of top bars on phones.
        val place = when {
            wide -> Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(start = railWidth + 12.dp, end = 12.dp, top = 12.dp)
            vm.screen == Screen.MAP -> Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = (if (vm.directionsOpen) directionsBarHeight(vm.waypoints.size) else TopBarHeight) + 16.dp)
            else -> Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
        }
        SnackbarHost(
            snackbars,
            place.widthIn(max = 480.dp),
        ) {
            Snackbar(
                it,
                shape = MaterialTheme.shapes.medium,
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                actionColor = MaterialTheme.colorScheme.inversePrimary,
            )
        }
    }

    if (vm.editingFavoriteId != null) FavoriteEditorHost(vm)
    if (vm.pendingBackup != null) BackupRestoreHost(vm, settings)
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
    if (editingFavorite != null) {
        val suggested = remember(library.favorites) { LibraryFilter.suggestedTags(library.favorites) }
        FavoriteDialog(
            place = editingFavorite,
            suggestedTags = suggested,
            onDismiss = { vm.editingFavoriteId = null },
        ) { name, at, tags ->
            vm.store.updateFavorite(editingFavorite.id, name, at, tags)
        }
    }
}

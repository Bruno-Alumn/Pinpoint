package io.github.brunoalumn.pinpoint.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.Settings
import kotlinx.coroutines.flow.receiveAsFlow

/** Shared breakpoint and side-pane width for unfolded foldables (near-square) and tablets. */
internal fun isWideLayout(maxWidth: Dp): Boolean = maxWidth >= 600.dp

internal fun sidePaneWidth(maxWidth: Dp): Dp = (maxWidth * 0.45f).coerceIn(330.dp, 400.dp)

@Composable
fun PinpointUi(vm: MainViewModel, settings: Settings, dark: Boolean) {
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        vm.notices.receiveAsFlow().collect { notice ->
            snackbars.currentSnackbarData?.dismiss()
            val result = snackbars.showSnackbar(notice.text, notice.action, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) notice.onAction()
        }
    }
    BackHandler(vm.screen == Screen.MAP && vm.directionsOpen) { vm.closeDirections() }
    BackHandler(vm.screen != Screen.MAP) { vm.closeScreen() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = isWideLayout(maxWidth)
        val paneWidth = sidePaneWidth(maxWidth)
        val startInset = WindowInsets.safeDrawing.asPaddingValues().calculateLeftPadding(LocalLayoutDirection.current)
        val railWidth = paneWidth + startInset + 24.dp

        MapScreen(vm, settings, settings.layer ?: if (dark) MapLayer.DARK else MapLayer.STANDARD)

        // On unfolded foldables & tablets, Search/Library/Routines/Settings dock on the left rail
        // so the live interactive map remains visible on the right half of the square screen.
        for (screen in listOf(Screen.LIBRARY, Screen.ROUTINE, Screen.SEARCH, Screen.SETTINGS)) {
            AnimatedVisibility(
                vm.screen == screen,
                modifier = if (wide) Modifier.align(Alignment.CenterStart).fillMaxHeight().width(railWidth) else Modifier.fillMaxSize(),
                enter = if (wide) fadeIn() + slideInHorizontally { -it / 3 } else fadeIn() + slideInVertically { it / 24 },
                exit = if (wide) fadeOut() + slideOutHorizontally { -it / 3 } else fadeOut() + slideOutVertically { it / 24 },
            ) {
                Box(Modifier.fillMaxSize()) {
                    Surface(
                        Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                        tonalElevation = if (wide) 2.dp else 0.dp,
                    ) {
                        Box(if (wide) Modifier.fillMaxSize().padding(start = startInset) else Modifier.fillMaxSize()) {
                            when (screen) {
                                Screen.SEARCH -> SearchScreen(vm)
                                Screen.LIBRARY -> LibraryScreen(vm, settings.units)
                                Screen.ROUTINE -> RoutineScreen(vm)
                                else -> SettingsScreen(vm, settings)
                            }
                        }
                    }
                    if (wide) {
                        Box(
                            Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .width(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                    }
                }
            }
        }

        // Keep snackbars centered inside the visible map viewport on wide screens.
        val place = when {
            wide -> Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(start = railWidth + 12.dp, end = 12.dp, top = 12.dp)
            vm.screen == Screen.MAP -> Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = if (vm.directionsOpen) 124.dp else 70.dp)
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
}

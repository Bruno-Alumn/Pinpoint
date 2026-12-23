package io.github.brunoalumn.pinpoint.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.Settings
import kotlinx.coroutines.flow.receiveAsFlow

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

    Box(Modifier.fillMaxSize()) {
        MapScreen(vm, settings, settings.layer ?: if (dark) MapLayer.DARK else MapLayer.STANDARD)
        for (screen in listOf(Screen.LIBRARY, Screen.ROUTINE, Screen.SEARCH, Screen.SETTINGS)) {
            AnimatedVisibility(
                vm.screen == screen,
                enter = fadeIn() + slideInVertically { it / 24 },
                exit = fadeOut() + slideOutVertically { it / 24 },
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (screen) {
                        Screen.SEARCH -> SearchScreen(vm)
                        Screen.LIBRARY -> LibraryScreen(vm, settings.units)
                        Screen.ROUTINE -> RoutineScreen(vm)
                        else -> SettingsScreen(vm, settings)
                    }
                }
            }
        }
        // On the map it drops in under the search bar, where it covers no controls.
        val place = if (vm.screen == Screen.MAP) {
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = if (vm.directionsOpen) 124.dp else 70.dp)
        } else {
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding()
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

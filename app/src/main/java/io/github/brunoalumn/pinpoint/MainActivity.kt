package io.github.brunoalumn.pinpoint

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.data.ThemeMode
import io.github.brunoalumn.pinpoint.ui.MainViewModel
import io.github.brunoalumn.pinpoint.ui.PinpointUi
import io.github.brunoalumn.pinpoint.ui.activeMapLayer
import io.github.brunoalumn.pinpoint.ui.isNavBarDark
import io.github.brunoalumn.pinpoint.ui.isStatusBarDark
import io.github.brunoalumn.pinpoint.ui.theme.PinpointTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A rotation or Recents relaunch redelivers the old launch intent; only a fresh start should act on it.
        val launchIntent = intent
        if (savedInstanceState == null && launchIntent != null && (launchIntent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            vm.onIntent(launchIntent)
        }
        setContent {
            val prefs by vm.store.prefs.collectAsStateWithLifecycle()
            val dark = when (prefs.settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }
            val initialLayer = activeMapLayer(prefs.settings.layer, dark)
            var statusBarDark by remember {
                mutableStateOf(isStatusBarDark(dark, initialLayer, vm.screen, wide = false))
            }
            var navBarDark by remember {
                mutableStateOf(isNavBarDark(dark, initialLayer, vm.screen, wide = false))
            }
            LaunchedEffect(statusBarDark, navBarDark) {
                val statusStyle = if (statusBarDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                val navStyle = if (navBarDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusStyle, navStyle)
            }
            PinpointTheme(dark) {
                PinpointUi(vm, prefs.settings, dark) { statusDark, navDark ->
                    statusBarDark = statusDark
                    navBarDark = navDark
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            vm.onIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    override fun onPause() {
        vm.onPause()
        super.onPause()
    }

    override fun onStop() {
        vm.saveCamera()
        vm.onStop()
        super.onStop()
    }
}

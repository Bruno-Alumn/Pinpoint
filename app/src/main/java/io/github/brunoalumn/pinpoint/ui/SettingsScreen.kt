package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.BuildConfig
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.ThemeMode
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val SOURCE_URL = "https://github.com/Bruno-Alumn/Pinpoint"

@Composable
fun SettingsScreen(vm: MainViewModel, settings: Settings) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val set = vm::updateSettings

    Column(Modifier.statusBarsPadding()) {
        ScreenHeader("Settings", { vm.screen = Screen.MAP })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
            Group("Setup") {
                if (allowed) {
                    StatusRow("Mock location app", "Pinpoint is selected", true) { MockAccess.openDeveloperOptions(context) }
                } else {
                    SetupCard(vm.access, context, Modifier.padding(10.dp))
                }
                Line()
                var overlay by remember { mutableStateOf(vm.access.canDrawOverlays()) }
                LifecycleResumeEffect(Unit) {
                    overlay = vm.access.canDrawOverlays()
                    onPauseOrDispose { }
                }
                StatusRow("Floating joystick", if (overlay) "Allowed over other apps" else "Needs \"Display over other apps\"", overlay) {
                    MockAccess.openOverlaySettings(context)
                }
            }

            Group("Location") {
                SliderRow(
                    "Accuracy", settings.accuracyM.toFloat(),
                    LocationFuzz.MIN_ACCURACY_M.toFloat()..LocationFuzz.MAX_ACCURACY_M.toFloat(),
                    { Format.meters(it.roundToInt().toDouble(), settings.units) },
                ) { v -> set { it.copy(accuracyM = v.roundToInt().toDouble()) } }
                Line()
                SwitchRow("Natural jitter", "Drifts up to 1.5 m like a real receiver", settings.jitter) { v -> set { it.copy(jitter = v) } }
                Line()
                SwitchRow("Automatic altitude", "Matches the ground height at each spot", settings.autoAltitude) { v -> set { it.copy(autoAltitude = v) } }
                if (!settings.autoAltitude) {
                    AltitudeField(settings.altitudeM) { v -> set { it.copy(altitudeM = v) } }
                }
                Line()
                ChoiceRow(
                    "Updates while moving", listOf(1000L to "1 Hz", 500L to "2 Hz", 200L to "5 Hz"), settings.movingIntervalMs,
                ) { v -> set { it.copy(movingIntervalMs = v) } }
                Line()
                ChoiceRow(
                    "Updates while still", listOf(5000L to "5 s", 2000L to "2 s", 1000L to "1 s"), settings.stillIntervalMs,
                ) { v -> set { it.copy(stillIntervalMs = v) } }
            }

            Group("Display") {
                ChoiceRow(
                    "Theme", listOf(ThemeMode.SYSTEM to "System", ThemeMode.DARK to "Dark", ThemeMode.LIGHT to "Light"), settings.theme,
                ) { v -> set { it.copy(theme = v) } }
                Line()
                ChoiceRow("Units", listOf(Units.METRIC to "Metric", Units.IMPERIAL to "Imperial"), settings.units) { v -> set { it.copy(units = v) } }
            }

            Group("Automation") {
                SwitchRow("Commands from other apps", "Lets apps like Tasker, or a computer over adb, move your location and run routines", settings.commands) { v ->
                    set { it.copy(commands = v) }
                }
                if (settings.commands) {
                    Line()
                    TextRow("How to send commands", "Every action and an example of each", onClick = { uri.openUri("$SOURCE_URL#automation") })
                    Line()
                    val power = remember { context.getSystemService(PowerManager::class.java) }
                    var free by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
                    LifecycleResumeEffect(Unit) {
                        free = power.isIgnoringBatteryOptimizations(context.packageName)
                        onPauseOrDispose { }
                    }
                    StatusRow("Start from the background", if (free) "Allowed" else "Set battery use to unrestricted for Pinpoint", free) {
                        MockAccess.openAppSettings(context)
                    }
                }
            }

            Group("Storage") {
                var bytes by remember { mutableLongStateOf(0L) }
                LaunchedEffect(Unit) { bytes = withContext(Dispatchers.IO) { vm.mapCacheBytes() } }
                TextRow("Map cache", "${Format.bytes(bytes)} of 30 MB") {
                    AccentTextButton("Clear", { scope.launch { vm.clearMapCache(); bytes = 0 } }, bytes > 0)
                }
            }

            Group("About") {
                TextRow("Pinpoint ${BuildConfig.VERSION_NAME}", "No ads, no accounts, no analytics")
                Line()
                SwitchRow("Check for updates", "Checks GitHub Releases quietly once a day", settings.autoCheckUpdates) { v ->
                    set { it.copy(autoCheckUpdates = v) }
                }
                Line()
                UpdateRow(vm)
                Line()
                TextRow("Source code", "GPL-3.0, on GitHub", onClick = { uri.openUri(SOURCE_URL) })
                Line()
                TextRow(
                    "Map data", "OpenStreetMap contributors, Esri, OpenTopoMap, OSRM, Nominatim, Overpass, Transitous, Terrain Tiles",
                    onClick = { uri.openUri("https://www.openstreetmap.org/copyright") },
                )
            }
        }
    }
}

@Composable
private fun UpdateRow(vm: MainViewModel) {
    when (val state = vm.updateState) {
        UpdateState.Idle -> TextRow("App updates", "Signed releases from GitHub") {
            AccentTextButton("Check", { vm.checkForUpdates(manual = true) })
        }
        UpdateState.Checking -> TextRow("App updates", "Checking GitHub Releases…") {
            AccentTextButton("Checking", {}, enabled = false)
        }
        UpdateState.UpToDate -> TextRow("App updates", "You are on the latest version") {
            AccentTextButton("Check", { vm.checkForUpdates(manual = true) })
        }
        is UpdateState.Available -> TextRow(
            "Pinpoint ${state.update.version} available",
            if (state.update.apkSize > 0) "Signed APK (${Format.bytes(state.update.apkSize)})" else "Signed APK from GitHub",
        ) {
            AccentTextButton("Update", { vm.downloadAndInstallUpdate(state.update) })
        }
        is UpdateState.Downloading -> {
            val pct = if (state.total > 0) ((state.downloaded * 100) / state.total).coerceIn(0, 100) else -1
            val detail = if (pct >= 0) "Downloading… $pct%" else "Downloading ${Format.bytes(state.downloaded)}…"
            TextRow("Pinpoint ${state.update.version}", detail) {
                AccentTextButton("Wait", {}, enabled = false)
            }
        }
        is UpdateState.ReadyToInstall -> TextRow("Pinpoint ${state.update.version} ready", "Tap Install to update in place") {
            AccentTextButton("Install", { vm.installDownloadedApk(state.apk) })
        }
        is UpdateState.Error -> TextRow("App updates", state.message) {
            AccentTextButton("Retry", { vm.checkForUpdates(manual = true) })
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(
        title, Modifier.padding(start = 4.dp, top = 22.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { Column(content = content) }
}

@Composable
private fun Line() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun TextRow(title: String, detail: String, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    trailing()
}

@Composable
private fun StatusRow(title: String, detail: String, ok: Boolean, onClick: () -> Unit) = TextRow(title, detail, onClick) {
    if (ok) {
        Icon(Icons.Rounded.CheckCircle, "Ready", Modifier.size(22.dp), tint = MaterialTheme.extra.live)
    } else {
        Text("Set up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!on) }.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null)
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, onChange: (Float) -> Unit) {
    var live by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(show(live), style = MaterialTheme.typography.titleSmall.tabular)
        }
        ThinSlider(live, { live = it }, title, range = range, onDone = { onChange(live) })
    }
}

@Composable
private fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) =
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(10.dp))
        Segmented(options, selected, onSelect, Modifier.fillMaxWidth())
    }

@Composable
private fun AltitudeField(meters: Double, onChange: (Double) -> Unit) {
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf(meters.roundToInt().toString()) }
    val value = text.trim().replace(',', '.').toDoubleOrNull()
        ?.takeIf { it in LocationFuzz.MIN_ALTITUDE_M..LocationFuzz.MAX_ALTITUDE_M }
    OutlinedTextField(
        text,
        {
            text = it
            it.trim().replace(',', '.').toDoubleOrNull()?.takeIf { v -> v in LocationFuzz.MIN_ALTITUDE_M..LocationFuzz.MAX_ALTITUDE_M }?.let(onChange)
        },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp),
        label = { Text("Altitude in meters") },
        singleLine = true,
        isError = value == null,
        supportingText = if (value == null) ({ Text("From -500 to 20000") }) else null,
        textStyle = MaterialTheme.typography.bodyLarge.tabular,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions { focus.clearFocus() },
    )
}

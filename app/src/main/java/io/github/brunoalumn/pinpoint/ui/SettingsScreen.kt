package io.github.brunoalumn.pinpoint.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.BuildConfig
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.data.BackupSelection
import io.github.brunoalumn.pinpoint.data.PinpointBackup
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.ThemeMode
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import io.github.brunoalumn.pinpoint.ui.theme.tabularLtr
import io.github.brunoalumn.pinpoint.widget.PinpointWidget
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val SOURCE_URL = "https://github.com/Bruno-Alumn/Pinpoint"
private const val FEET_PER_M = 3.28084

@Composable
fun SettingsScreen(vm: MainViewModel, settings: Settings) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val allowed by vm.access.allowed.collectAsStateWithLifecycle()
    val library by vm.store.library.collectAsStateWithLifecycle()
    val prefs by vm.store.prefs.collectAsStateWithLifecycle()
    val set = vm::updateSettings
    var showExportDialog by rememberSaveable { mutableStateOf(false) }
    var pendingExportSelection by rememberSaveable(
        stateSaver = listSaver(
            save = { s ->
                if (s == null) emptyList() else listOf(s.favorites, s.routes, s.routines, s.settings)
            },
            restore = { list ->
                if (list.size == 4) BackupSelection(list[0], list[1], list[2], list[3]) else null
            },
        ),
    ) { mutableStateOf<BackupSelection?>(null) }
    val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val selection = pendingExportSelection
        pendingExportSelection = null
        if (uri != null && selection != null) vm.exportBackup(uri, selection)
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.loadBackup(uri)
    }

    val scroll = rememberScrollState()
    val sectionTops = remember { mutableStateMapOf<SettingsSection, Int>() }
    fun Modifier.marks(section: SettingsSection) = onPlaced { sectionTops[section] = it.positionInParent().y.roundToInt() }
    val target = vm.settingsTarget
    val targetTop = sectionTops[target]
    LaunchedEffect(target, targetTop) {
        if (targetTop != null) {
            scroll.scrollTo(targetTop)
            vm.settingsTarget = null
        }
    }

    val inRail = LocalInSideRail.current
    Column(Modifier.then(if (inRail) Modifier else Modifier.statusBarsPadding()).imePadding()) {
        ScreenHeader("Settings", { vm.screen = Screen.MAP })
        Column(
            Modifier
                .verticalScroll(scroll)
                .then(if (inRail) Modifier else Modifier.navigationBarsPadding())
                .padding(bottom = if (inRail) 16.dp else 24.dp),
        ) {
            var overlay by remember { mutableStateOf(vm.access.canDrawOverlays()) }
            var notificationsOk by remember { mutableStateOf(vm.access.canPostNotifications()) }
            var exactAlarmsOk by remember { mutableStateOf(vm.access.canScheduleExactAlarms()) }
            var batteryFree by remember { mutableStateOf(vm.access.isBatteryUnrestricted()) }
            var widgetCount by remember { mutableIntStateOf(PinpointWidget.activeCount(context)) }
            LifecycleResumeEffect(Unit) {
                overlay = vm.access.canDrawOverlays()
                notificationsOk = vm.access.canPostNotifications()
                exactAlarmsOk = vm.access.canScheduleExactAlarms()
                batteryFree = vm.access.isBatteryUnrestricted()
                widgetCount = PinpointWidget.activeCount(context)
                onPauseOrDispose { }
            }
            val hasScheduledRoutines = remember(library.routines) { library.routines.any { it.schedule?.on == true } }
            Group("Setup", topPadding = 8.dp) {
                if (!allowed) SetupCard(vm.access, context, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                SetupRows(
                    complete = allowed,
                    listOfNotNull(
                        SetupItem("Mock location app", "Pinpoint is selected", true) { MockAccess.openDeveloperOptions(context) }
                            .takeIf { allowed },
                        SetupItem("Floating joystick", if (overlay) "Allowed over other apps" else "Needs \"Display over other apps\"", overlay) {
                            MockAccess.openOverlaySettings(context)
                        },
                        SetupItem("Notifications", if (notificationsOk) "Allowed" else "Show what is being mocked, with Pause and Stop", notificationsOk) {
                            MockAccess.openNotificationSettings(context)
                        }.takeIf { Build.VERSION.SDK_INT >= 33 },
                        SetupItem("Exact alarms", if (exactAlarmsOk) "Allowed" else "Start scheduled routines on time", exactAlarmsOk) {
                            MockAccess.openExactAlarmSettings(context)
                        }.takeIf { Build.VERSION.SDK_INT >= 31 && hasScheduledRoutines },
                        SetupItem("Unrestricted battery", if (batteryFree) "Allowed" else "Keep going with the screen off", batteryFree) {
                            MockAccess.openAppSettings(context)
                        },
                    ),
                )
            }

            Group("Location") {
                SliderRow(
                    "Accuracy", settings.accuracyM.toFloat(),
                    LocationFuzz.MIN_ACCURACY_M.toFloat()..LocationFuzz.MAX_ACCURACY_M.toFloat(),
                    { Format.meters(it.roundToInt().toDouble(), settings.units) },
                ) { v -> set { it.copy(accuracyM = v.roundToInt().toDouble()) } }
                Line()
                PinpointSwitchRow(
                    title = "Natural jitter",
                    checked = settings.jitter,
                    onCheckedChange = { v -> set { it.copy(jitter = v) } },
                    detail = if (settings.units == Units.METRIC) "Drifts up to 1.5 m like a real receiver" else "Drifts up to 5 ft like a real receiver",
                )
                Line()
                PinpointSwitchRow(
                    title = "Automatic altitude",
                    checked = settings.autoAltitude,
                    onCheckedChange = { v -> set { it.copy(autoAltitude = v) } },
                    detail = "Matches the ground height at each spot",
                )
                AnimatedVisibility(
                    visible = !settings.autoAltitude,
                    enter = PinpointMotion.expandEnter,
                    exit = PinpointMotion.expandExit,
                ) {
                    AltitudeField(settings.altitudeM, settings.units) { v -> set { it.copy(altitudeM = v) } }
                }
                Line()
                ChoiceRow(
                    title = "Updates while moving",
                    options = listOf(1000L to "1 s", 500L to "0.5 s", 200L to "0.2 s"),
                    selected = settings.movingIntervalMs,
                    detail = "Shorter is smoother but uses more battery",
                ) { v -> set { it.copy(movingIntervalMs = v) } }
                Line()
                ChoiceRow(
                    title = "Updates while still",
                    options = listOf(5000L to "5 s", 2000L to "2 s", 1000L to "1 s"),
                    selected = settings.stillIntervalMs,
                    detail = "How often apps hear from a place you stay at",
                ) { v -> set { it.copy(stillIntervalMs = v) } }
            }

            Group("Linger") {
                LingerSettingsContent(
                    config = settings.linger,
                    units = settings.units,
                    onChange = { next -> set { it.copy(linger = next.sanitized()) } },
                )
            }

            Group("Joystick") {
                JoystickPresetsContent(
                    presets = settings.joystickPresets,
                    units = settings.units,
                    onChange = { next -> set { it.copy(joystickPresets = next) } },
                )
            }

            Group("Display") {
                ChoiceRow(
                    title = "Theme",
                    options = listOf(ThemeMode.SYSTEM to "System", ThemeMode.DARK to "Dark", ThemeMode.LIGHT to "Light"),
                    selected = settings.theme,
                ) { v -> set { it.copy(theme = v) } }
                Line()
                ChoiceRow(
                    title = "Units",
                    options = listOf(Units.METRIC to "Metric", Units.IMPERIAL to "Imperial"),
                    selected = settings.units,
                ) { v -> set { it.copy(units = v) } }
                Line()
                val widgetPinSupported = remember { PinpointWidget.isPinSupported(context) }
                if (widgetPinSupported) {
                    ActionTextRow(
                        title = "Home screen widget",
                        detail = when {
                            widgetCount == 1 -> "1 widget on your home screen"
                            widgetCount > 1 -> "$widgetCount widgets on your home screen"
                            else -> "Teleport, pause and stop without opening Pinpoint"
                        },
                        actionLabel = if (widgetCount > 0) "Add another" else "Add",
                        onClick = vm::pinHomeWidget,
                    )
                } else {
                    TextRow(
                        title = "Home screen widget",
                        detail = when {
                            widgetCount == 1 -> "1 widget on your home screen"
                            widgetCount > 1 -> "$widgetCount widgets on your home screen"
                            else -> "Add it from your launcher's list of widgets"
                        },
                    )
                }
            }

            Group("Automation") {
                PinpointSwitchRow(
                    title = "Commands from other apps",
                    checked = settings.commands,
                    onCheckedChange = { v -> set { it.copy(commands = v) } },
                    detail = "Lets apps like Tasker, or a computer over adb, move your location and run routines",
                )
                AnimatedVisibility(
                    visible = settings.commands,
                    enter = PinpointMotion.expandEnter,
                    exit = PinpointMotion.expandExit,
                ) {
                    Column {
                        Line()
                        TextRow("How to send commands", "Every action and an example of each", onClick = { uri.openUri("$SOURCE_URL#automation") })
                    }
                }
            }

            Group("Backup") {
                val backupDetail = remember(library) { PinpointBackup.librarySummary(library) }
                ActionTextRow(
                    title = "Export backup",
                    detail = backupDetail,
                    actionLabel = "Export",
                    enabled = !vm.backupBusy,
                    onClick = { showExportDialog = true },
                )
                Line()
                val launchImport = { openBackup.launch(arrayOf("application/json", "text/plain", "*/*")) }
                ActionTextRow(
                    title = "Import backup",
                    detail = "Restore favorites, routes, routines or settings from a backup file",
                    actionLabel = if (vm.backupBusy) "Working…" else "Import",
                    enabled = !vm.backupBusy,
                    onClick = launchImport,
                )
            }

            Group("Offline maps", Modifier.marks(SettingsSection.STORAGE)) {
                StorageAndOfflineContent(
                    vm = vm,
                    settings = settings,
                    regions = vm.shownRegions(prefs.offlineRegions),
                    onClearBucket = { bucket -> scope.launch { vm.clearCacheBucket(bucket) } },
                    onClear = { scope.launch { vm.clearMapCache() } },
                )
            }

            Group("About", Modifier.marks(SettingsSection.ABOUT)) {
                TextRow("Pinpoint ${BuildConfig.VERSION_NAME}", "No ads, no accounts, no analytics")
                Line()
                PinpointSwitchRow(
                    title = "Check for updates",
                    checked = settings.autoCheckUpdates,
                    onCheckedChange = { v -> set { it.copy(autoCheckUpdates = v) } },
                    detail = "Asks GitHub once a day",
                )
                Line()
                UpdateRow(vm)
                Line()
                TextRow("Source code", "GPL-3.0, on GitHub", onClick = { uri.openUri(SOURCE_URL) })
                Line()
                TextRow(
                    "Map data", "OpenStreetMap contributors, OpenFreeMap, OpenMapTiles, Esri, OpenTopoMap, OSRM, Nominatim, Overpass, Transitous, Terrain Tiles",
                    onClick = { uri.openUri("https://www.openstreetmap.org/copyright") },
                )
            }
        }
    }

    if (showExportDialog) {
        ExportBackupDialog(
            library = library,
            onDismiss = { showExportDialog = false },
            onExport = { selection ->
                pendingExportSelection = selection
                createBackup.launch(PinpointBackup.suggestedFileName(System.currentTimeMillis()))
            },
        )
    }
}

@Composable
private fun UpdateRow(vm: MainViewModel) {
    val updates = vm.updates
    val announce = updates.state !is UpdateState.Downloading
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
    ) {
        when (val state = updates.state) {
            UpdateState.Idle -> TextRow("App updates", "Signed releases from GitHub", stackTrailing = true) {
                RowAction("Check", { updates.check() })
            }
            UpdateState.Checking -> TextRow("App updates", "Checking GitHub Releases…", stackTrailing = true) {
                RowAction("Checking", {}, enabled = false)
            }
            UpdateState.UpToDate -> TextRow("App updates", "You are on the latest version", stackTrailing = true) {
                RowAction("Check", { updates.check() })
            }
            is UpdateState.Available -> TextRow(
                "Pinpoint ${state.update.version} available",
                if (state.update.apkSize > 0) "Signed APK (${Format.bytes(state.update.apkSize)})" else "Signed APK from GitHub",
                stackTrailing = true,
            ) {
                RowAction("Update", { updates.download(state.update) })
            }
            is UpdateState.Downloading -> TextRow(
                "Pinpoint ${state.update.version}",
                state.percent?.takeIf { it >= 0 }?.let { "Downloading… $it%" } ?: "Downloading…",
                stackTrailing = true,
            ) {
                RowAction("Cancel", updates::cancelDownload)
            }
            is UpdateState.ReadyToInstall -> {
                val session by vm.session.state.collectAsStateWithLifecycle()
                TextRow(
                    "Pinpoint ${state.update.version} ready",
                    when {
                        !session.injecting -> "Tap Install to update in place"
                        // Before Android 11 there is no telling whether the update or the user ended the session.
                        Build.VERSION.SDK_INT < 30 -> "Installing ends the mock location"
                        else -> "The mock location carries on once it is installed"
                    },
                    stackTrailing = true,
                ) {
                    RowAction("Install", { updates.install(state.apk) })
                }
            }
            is UpdateState.Error -> TextRow("App updates", state.message, stackTrailing = true) {
                RowAction("Retry", { state.update?.let(updates::download) ?: updates.check() })
            }
        }
    }
}

@Composable
private fun Group(title: String, modifier: Modifier = Modifier, topPadding: Dp = 24.dp, content: @Composable ColumnScope.() -> Unit) {
    Text(
        title, modifier.padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
    Column(Modifier.fillMaxWidth(), content = content)
}

@Composable
private fun Line() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun TextRow(
    title: String,
    detail: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    clickLabel: String? = null,
    stackTrailing: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    val fontScale = LocalDensity.current.fontScale
    val base = modifier
        .fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick) else Modifier)
        .heightIn(min = 64.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp)
    if (stackTrailing) {
        BoxWithConstraints(base, contentAlignment = Alignment.CenterStart) {
            if (fontScale >= 1.45f || maxWidth < 300.dp) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(title, style = MaterialTheme.typography.bodyLarge)
                        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        trailing()
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                        Text(title, style = MaterialTheme.typography.bodyLarge)
                        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    trailing()
                }
            }
        }
    } else {
        Row(base, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            trailing()
        }
    }
}

/** Single-focus-stop clickable row with a styled trailing action label that stacks cleanly at large font scales. */
@Composable
private fun ActionTextRow(
    title: String,
    detail: String?,
    actionLabel: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val fontScale = LocalDensity.current.fontScale
    val actionColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (fontScale >= 1.45f || maxWidth < 300.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    actionLabel,
                    Modifier.align(Alignment.End).padding(top = 2.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = actionColor,
                )
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(actionLabel, style = MaterialTheme.typography.labelLarge, color = actionColor)
            }
        }
    }
}

@Composable
private fun StatusRow(title: String, detail: String, ok: Boolean, onClick: () -> Unit) =
    TextRow(title, detail, onClick = onClick, stackTrailing = !ok) {
        if (ok) {
            Icon(Icons.Rounded.CheckCircle, "Ready", Modifier.size(22.dp), tint = MaterialTheme.extra.live)
        } else {
            Text("Set up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
        }
    }

private class SetupItem(val title: String, val detail: String, val ok: Boolean, val open: () -> Unit)

/** What is still to be done stays in view. The rest is one line until someone wants to change it. */
@Composable
private fun ColumnScope.SetupRows(complete: Boolean, items: List<SetupItem>) {
    val (ready, open) = items.partition { it.ok }
    open.forEachIndexed { i, item ->
        if (i > 0) Line()
        StatusRow(item.title, item.detail, false, item.open)
    }
    if (ready.isEmpty()) return
    if (open.isNotEmpty()) Line()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "ready")
    TextRow(
        title = if (complete && open.isEmpty()) "All set" else "Ready",
        // Once open, the rows below say the same.
        detail = ready.takeIf { !expanded }
            ?.mapIndexed { i, it -> if (i == 0) it.title else it.title.replaceFirstChar(Char::lowercase) }?.joinToString(", "),
        modifier = Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        onClick = { expanded = !expanded },
        clickLabel = if (expanded) "Hide ready items" else "Show ready items",
    ) {
        Icon(
            Icons.Rounded.ExpandMore,
            null,
            Modifier.size(22.dp).rotate(turn),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AnimatedVisibility(visible = expanded, enter = PinpointMotion.expandEnter, exit = PinpointMotion.expandExit) {
        Column {
            for (item in ready) {
                Line()
                StatusRow(item.title, item.detail, true, item.open)
            }
        }
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, onChange: (Float) -> Unit) {
    var live by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(show(live), style = MaterialTheme.typography.titleSmall.tabular)
        }
        ThinSlider(live, { live = it }, title, show(live), range = range, onDone = { onChange(live) })
    }
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    detail: String? = null,
    onSelect: (T) -> Unit,
) = Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    if (!detail.isNullOrEmpty()) {
        Text(
            detail,
            Modifier.padding(top = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Spacer(Modifier.height(10.dp))
    Segmented(options, selected, onSelect, Modifier.fillMaxWidth())
}

@Composable
private fun AltitudeField(meters: Double, units: Units, onChange: (Double) -> Unit) {
    val focus = LocalFocusManager.current
    val imperial = units == Units.IMPERIAL
    val formatted = (if (imperial) meters * FEET_PER_M else meters).roundToInt().toString()
    var text by rememberSaveable(units) { mutableStateOf(formatted) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(formatted, focused) {
        if (!focused && text != formatted) text = formatted
    }
    val parsedMeters = text.trim().replace(',', '.').toDoubleOrNull()
        ?.let { if (imperial) it / FEET_PER_M else it }
        ?.takeIf { it in LocationFuzz.MIN_ALTITUDE_M..LocationFuzz.MAX_ALTITUDE_M }
    val minDisplay = (if (imperial) LocationFuzz.MIN_ALTITUDE_M * FEET_PER_M else LocationFuzz.MIN_ALTITUDE_M).roundToInt()
    val maxDisplay = (if (imperial) LocationFuzz.MAX_ALTITUDE_M * FEET_PER_M else LocationFuzz.MAX_ALTITUDE_M).roundToInt()
    val unitSuffix = if (imperial) "ft" else "m"

    PinpointTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.trim().replace(',', '.').toDoubleOrNull()
                ?.let { if (imperial) it / FEET_PER_M else it }
                ?.takeIf { it in LocationFuzz.MIN_ALTITUDE_M..LocationFuzz.MAX_ALTITUDE_M }
                ?.let(onChange)
        },
        label = "Altitude ($unitSuffix)",
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 14.dp)
            .onFocusChanged { focused = it.isFocused },
        isError = parsedMeters == null,
        supportingText = if (parsedMeters == null) "From $minDisplay to $maxDisplay $unitSuffix" else null,
        textStyle = MaterialTheme.typography.bodyLarge.tabularLtr,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions { focus.clearFocus() },
    )
}

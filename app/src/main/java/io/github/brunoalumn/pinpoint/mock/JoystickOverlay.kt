package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.brunoalumn.pinpoint.data.JoystickSpeedPreset
import io.github.brunoalumn.pinpoint.data.JoystickSpeedPresets
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.ThemeMode
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.Format
import io.github.brunoalumn.pinpoint.ui.ThinSlider
import io.github.brunoalumn.pinpoint.ui.theme.PinpointTheme
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Minimal slice of [MockState] needed by the joystick overlay so GPS ticks never recompose idle chrome. */
@Immutable
internal data class JoystickUiState(
    val run: RunState,
    val mode: MoveMode,
    val bearingDeg: Int,
    val moving: Boolean,
    val speedKmh: Double,
    val cruise: Boolean,
) {
    companion object {
        fun from(s: MockState) = JoystickUiState(
            run = s.run,
            mode = s.mode,
            bearingDeg = if (s.bearing.isFinite()) s.bearing.roundToInt().mod(360) else 0,
            moving = s.speedMps > 0.0,
            speedKmh = s.joystick.speedKmh,
            cruise = s.joystick.cruise,
        )
    }
}

@Immutable
private data class JoystickPrefsUi(
    val theme: ThemeMode,
    val units: Units,
    val collapsed: Boolean,
    val presets: List<JoystickSpeedPreset>,
) {
    companion object {
        fun from(prefs: Prefs) = JoystickPrefsUi(
            theme = prefs.settings.theme,
            units = prefs.settings.units,
            collapsed = prefs.joystick.collapsed,
            presets = JoystickSpeedPresets.sanitize(prefs.settings.joystickPresets),
        )
    }
}

/** The thumbstick that floats above other apps. */
class JoystickOverlay(
    private val context: Context,
    private val session: MockSession,
    private val store: PinpointStore,
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private var systemDark by mutableStateOf(isNightMode(context.resources.configuration))
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Pinpoint joystick"
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun show() {
        if (view != null) return
        systemDark = isNightMode(context.resources.configuration)
        val saved = store.prefs.value.joystick
        val bounds = safeBounds()
        val density = context.resources.displayMetrics.density
        params.x = (saved.x ?: (bounds.left + (16 * density).toInt())).coerceIn(bounds.left, bounds.right)
        params.y = (saved.y ?: (bounds.top + (bounds.height() * 0.28).toInt())).coerceIn(bounds.top, bounds.bottom)

        val owner = OverlayOwner().also { it.start() }
        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent { JoystickUi() }
            // Expanding from the mini dot near an edge would otherwise hang off the screen.
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (r - l != or - ol || b - t != ob - ot) post(::keepOnScreen)
            }
        }
        try {
            windows.addView(view, params)
        } catch (_: RuntimeException) {
            // The overlay permission can be withdrawn between the check and here.
            owner.stop()
            session.showJoystick(false)
            return
        }
        this.view = view
        this.owner = owner
    }

    fun hide() {
        val view = view ?: return
        this.view = null
        try {
            windows.removeView(view)
        } catch (_: RuntimeException) {
            // Window was already detached (e.g. overlay permission revoked or display removed).
        }
        owner?.stop()
        owner = null
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        systemDark = isNightMode(newConfig)
        keepOnScreen()
    }

    fun keepOnScreen() {
        moveTo(params.x, params.y)
    }

    private fun moveTo(x: Int, y: Int) {
        val view = view ?: return
        val bounds = safeBounds()
        val maxX = (bounds.right - view.width).coerceAtLeast(bounds.left)
        val maxY = (bounds.bottom - view.height).coerceAtLeast(bounds.top)
        val nx = x.coerceIn(bounds.left, maxX)
        val ny = y.coerceIn(bounds.top, maxY)
        if (nx == params.x && ny == params.y) return
        params.x = nx
        params.y = ny
        try {
            windows.updateViewLayout(view, params)
        } catch (_: RuntimeException) {
            // Overlay detached or permission revoked mid-drag.
            hide()
            session.showJoystick(false)
        }
    }

    private fun savePosition() = store.updatePrefs { it.copy(joystick = it.joystick.copy(x = params.x, y = params.y)) }

    private fun safeBounds(): Rect = if (Build.VERSION.SDK_INT >= 30) {
        val metrics = windows.currentWindowMetrics
        val b = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        Rect(b.left + insets.left, b.top + insets.top, (b.right - insets.right).coerceAtLeast(b.left + insets.left), (b.bottom - insets.bottom).coerceAtLeast(b.top + insets.top))
    } else {
        @Suppress("DEPRECATION")
        val p = Point().also { windows.defaultDisplay.getRealSize(it) }
        Rect(0, 0, p.x, p.y)
    }

    /** Raw screen coordinates, because local ones shift as the window moves under the finger. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun Modifier.dragWindow(onTap: () -> Unit = {}): Modifier {
        val drag = remember { WindowDrag() }
        return pointerInteropFilter { e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drag.start(e, params)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - drag.fingerX
                    val dy = e.rawY - drag.fingerY
                    if (!drag.moved && hypot(dx, dy) > SLOP_DP * context.resources.displayMetrics.density) drag.moved = true
                    if (drag.moved) moveTo((drag.windowX + dx).roundToInt(), (drag.windowY + dy).roundToInt())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (drag.moved) savePosition() else onTap()
                    true
                }
                else -> true
            }
        }
    }

    private class WindowDrag {
        var fingerX = 0f
        var fingerY = 0f
        var windowX = 0
        var windowY = 0
        var moved = false

        fun start(e: MotionEvent, params: WindowManager.LayoutParams) {
            fingerX = e.rawX
            fingerY = e.rawY
            windowX = params.x
            windowY = params.y
            moved = false
        }
    }

    private fun currentUiState(): JoystickUiState = JoystickUiState.from(session.state.value)

    private fun currentPrefsUi(): JoystickPrefsUi = JoystickPrefsUi.from(store.prefs.value)

    @Composable
    private fun JoystickUi() {
        val uiStateFlow = remember(session) {
            session.state.map(JoystickUiState::from).distinctUntilChanged()
        }
        val initialUi = remember(session) { currentUiState() }
        val state by uiStateFlow.collectAsStateWithLifecycle(initialValue = initialUi)
        val prefsFlow = remember(store) {
            store.prefs.map(JoystickPrefsUi::from).distinctUntilChanged()
        }
        val initialPrefs = remember(store) { currentPrefsUi() }
        val prefsUi by prefsFlow.collectAsStateWithLifecycle(initialValue = initialPrefs)
        val dark = when (prefsUi.theme) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
        }
        PinpointTheme(dark = dark) {
            val collapse: (Boolean) -> Unit = { c -> store.updatePrefs { it.copy(joystick = it.joystick.copy(collapsed = c)) } }
            if (prefsUi.collapsed) {
                MiniDot(state, prefsUi.units) { collapse(false) }
            } else {
                Expanded(state, prefsUi.units, prefsUi.presets) { collapse(true) }
            }
        }
    }

    @Composable
    private fun MiniDot(state: JoystickUiState, units: Units, onExpand: () -> Unit) {
        val colors = MaterialTheme.colorScheme
        val extra = MaterialTheme.extra
        val paused = state.run == RunState.PAUSED
        val active = state.cruise || state.moving
        val signalColor = if (paused) extra.paused else extra.simulated
        val shade = Color.Black.copy(alpha = if (extra.dark) 0.45f else 0.16f)
        val speedLabel = Format.speedFine(state.speedKmh, units)
        Surface(
            Modifier
                .padding(4.dp)
                .size(52.dp)
                .shadow(if (extra.dark) 8.dp else 10.dp, CircleShape, clip = false, ambientColor = shade, spotColor = shade)
                .semantics { contentDescription = "Expand joystick, $speedLabel"; role = Role.Button }
                .dragWindow(onExpand),
            shape = CircleShape,
            color = colors.surfaceContainer.copy(alpha = 0.96f),
            border = BorderStroke(1.5.dp, if (active || paused) signalColor else colors.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Navigation, null,
                    Modifier.size(23.dp).rotate(state.bearingDeg.toFloat()),
                    tint = if (active || paused) signalColor else colors.onSurface,
                )
            }
        }
    }

    @Composable
    private fun Expanded(
        state: JoystickUiState,
        units: Units,
        presets: List<JoystickSpeedPreset>,
        onCollapse: () -> Unit,
    ) {
        val haptics = LocalHapticFeedback.current
        val colors = MaterialTheme.colorScheme
        val extra = MaterialTheme.extra
        val kmh = JoystickSpeedPresets.clampKmh(state.speedKmh)
        val paused = state.run == RunState.PAUSED
        val accent = if (paused) extra.paused else extra.simulated
        val setSpeed: (Double) -> Unit = { v ->
            val clamped = JoystickSpeedPresets.clampKmh(v)
            session.setJoystickSpeed(clamped)
            store.updatePrefs { it.copy(joystick = it.joystick.copy(speedKmh = clamped)) }
        }
        val stepSpeed: (Int) -> Unit = { delta ->
            val liveKmh = session.state.value.joystick.speedKmh
            val next = JoystickSpeedPresets.nudge(liveKmh, delta, units)
            if (next != liveKmh) setSpeed(next)
        }
        val activePreset = JoystickSpeedPresets.activePreset(kmh, presets)
        val canStepDown = JoystickSpeedPresets.nudge(kmh, -1, units) < kmh - 0.01
        val canStepUp = JoystickSpeedPresets.nudge(kmh, 1, units) > kmh + 0.01
        val shade = Color.Black.copy(alpha = if (extra.dark) 0.45f else 0.16f)

        Surface(
            Modifier
                .padding(4.dp)
                .width(WIDTH_DP.dp)
                .shadow(if (extra.dark) 10.dp else 12.dp, MaterialTheme.shapes.large, clip = false, ambientColor = shade, spotColor = shade),
            shape = MaterialTheme.shapes.large,
            color = colors.surfaceContainer.copy(alpha = 0.96f),
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                Modifier.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.weight(1f).height(36.dp).dragWindow().semantics { contentDescription = "Drag joystick" },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Icon(
                            Icons.Rounded.DragIndicator, null,
                            Modifier.padding(start = 4.dp).size(20.dp).rotate(90f),
                            tint = colors.onSurfaceVariant,
                        )
                    }
                    SmallButton(Icons.Rounded.CloseFullscreen, "Minimize joystick", onClick = onCollapse)
                    SmallButton(Icons.Rounded.Close, "Close joystick") { session.showJoystick(false) }
                }
                Stick(state, Modifier.padding(vertical = 4.dp))
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(colors.surfaceContainerHigh)
                            .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StepButton(
                            icon = Icons.Rounded.Remove,
                            label = "Decrease speed",
                            enabled = canStepDown,
                            onStep = { stepSpeed(-1) },
                        )
                        Column(
                            Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                activePreset?.label ?: "Custom",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = if (activePreset != null) accent else colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                Format.speedFine(kmh, units),
                                color = colors.onSurface,
                                maxLines = 1,
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp).tabular,
                            )
                        }
                        StepButton(
                            icon = Icons.Rounded.Add,
                            label = "Increase speed",
                            enabled = canStepUp,
                            onStep = { stepSpeed(1) },
                        )
                    }
                    val cruise = state.cruise
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (cruise) accent else colors.surfaceContainerHigh)
                            .border(1.dp, if (cruise) accent else colors.outlineVariant, MaterialTheme.shapes.small)
                            .clickable(role = Role.Switch) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                session.setCruise(!cruise)
                            }
                            .semantics { contentDescription = if (cruise) "Cruise lock, on" else "Cruise lock, off" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (cruise) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            null,
                            Modifier.size(19.dp),
                            tint = if (cruise) Color.White else colors.onSurface,
                        )
                    }
                }
                ThinSlider(
                    value = JoystickSpeedPresets.toSlider(kmh),
                    onChange = { setSpeed(JoystickSpeedPresets.fromSlider(it, units)) },
                    label = "Speed",
                    modifier = Modifier.height(34.dp).padding(horizontal = 4.dp),
                    accentColor = accent,
                )
                PresetGrid(
                    presets = presets,
                    activeId = activePreset?.id,
                    units = units,
                    paused = paused,
                    onSelect = { preset ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        setSpeed(preset.kmh)
                    },
                )
            }
        }
    }

    @Composable
    private fun StepButton(
        icon: ImageVector,
        label: String,
        enabled: Boolean,
        onStep: () -> Unit,
    ) {
        val currentOnStep by rememberUpdatedState(onStep)
        val currentEnabled by rememberUpdatedState(enabled)
        val haptics = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.32f)
        Box(
            Modifier
                .width(34.dp)
                .height(40.dp)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                    onClick(label = label) {
                        if (currentEnabled) {
                            currentOnStep()
                            true
                        } else {
                            false
                        }
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!currentEnabled) return@awaitEachGesture
                        down.consume()
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnStep()
                        val repeatJob = scope.launch {
                            delay(STEP_REPEAT_INITIAL_MS)
                            while (currentEnabled) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnStep()
                                delay(STEP_REPEAT_INTERVAL_MS)
                            }
                        }
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            repeatJob.cancel()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(16.dp), tint = tint)
        }
    }

    @Composable
    private fun PresetGrid(
        presets: List<JoystickSpeedPreset>,
        activeId: String?,
        units: Units,
        paused: Boolean,
        onSelect: (JoystickSpeedPreset) -> Unit,
    ) {
        val columns = if (presets.size == 2 || presets.size == 4) 2 else 3
        val rows = presets.chunked(columns)
        Column(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (row in rows) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (preset in row) {
                        PresetChip(
                            preset = preset,
                            active = preset.id == activeId,
                            units = units,
                            paused = paused,
                            compact = columns == 3,
                            onClick = { onSelect(preset) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(columns - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    @Composable
    private fun PresetChip(
        preset: JoystickSpeedPreset,
        active: Boolean,
        units: Units,
        paused: Boolean,
        compact: Boolean,
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
    ) {
        val colors = MaterialTheme.colorScheme
        val extra = MaterialTheme.extra
        val accent = if (paused) extra.paused else extra.simulated
        val fill = when {
            active && paused -> extra.pausedContainer
            active -> extra.simulatedContainer
            else -> colors.surfaceContainerHigh
        }
        val stroke = if (active) accent else colors.outlineVariant
        val labelInk = when {
            active && paused -> extra.onPausedContainer
            active -> extra.onSimulatedContainer
            else -> colors.onSurface
        }
        val speedInk = if (active) labelInk.copy(alpha = 0.88f) else colors.onSurfaceVariant
        val shape = MaterialTheme.shapes.extraSmall
        val speedText = Format.speedNumber(preset.kmh, units)
        val fullSpeed = Format.speedFine(preset.kmh, units)

        val chipModifier = modifier
            .height(if (compact) 38.dp else 32.dp)
            .clip(shape)
            .background(fill)
            .border(1.dp, stroke, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "${preset.label}, $fullSpeed"
                selected = active
            }
            .padding(horizontal = if (compact) 4.dp else 7.dp)

        if (compact) {
            Column(
                chipModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    preset.label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = labelInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    speedText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp).tabular,
                    color = speedInk,
                    maxLines = 1,
                )
            }
        } else {
            Row(
                chipModifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    preset.label,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = labelInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    speedText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp).tabular,
                    color = speedInk,
                    maxLines = 1,
                )
            }
        }
    }

    @Composable
    private fun SmallButton(icon: ImageVector, label: String, onClick: () -> Unit) = Box(
        Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }

    @Composable
    private fun Stick(state: JoystickUiState, modifier: Modifier) {
        val scope = rememberCoroutineScope()
        val haptics = LocalHapticFeedback.current
        val colors = MaterialTheme.colorScheme
        val extra = MaterialTheme.extra
        val knob = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
        val moving = state.mode == MoveMode.JOYSTICK && state.moving
        val knobActive = moving || state.cruise
        val wellColor = colors.surfaceContainerHigh
        val wellBorder = colors.outlineVariant
        val deadzoneRing = colors.outlineVariant.copy(alpha = 0.55f)
        val northColor = colors.onSurfaceVariant.copy(alpha = 0.65f)
        val idleKnob = colors.surfaceContainerHighest
        val idleRim = colors.outline.copy(alpha = 0.55f)
        val activeColor = if (state.run == RunState.PAUSED) extra.paused else extra.simulated
        val tipPath = remember { Path() }
        Box(
            modifier
                .size(STICK_DP.dp)
                .semantics { contentDescription = "Joystick" }
                .pointerInput(Unit) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val reach = size.width / 2f - KNOB_DP.dp.toPx() / 2f
                    fun move(at: Offset) {
                        val raw = at - center
                        val d = raw.getDistance()
                        val o = if (d > reach) raw * (reach / d) else raw
                        scope.launch { knob.snapTo(o) }
                        session.stick((o.x / reach).toDouble(), (-o.y / reach).toDouble(), held = true)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        move(down.position)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            move(change.position)
                        }
                        session.stick(0.0, 0.0, held = false)
                        scope.launch { knob.animateTo(Offset.Zero, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) }
                    }
                }
                .drawBehind {
                    val r = size.minDimension / 2
                    drawCircle(wellColor, r)
                    drawCircle(
                        if (knobActive) activeColor.copy(alpha = 0.45f) else wellBorder,
                        r - 0.5.dp.toPx(),
                        style = Stroke(1.dp.toPx()),
                    )
                    // Subtle center ring hints at the deadzone rest boundary.
                    drawCircle(deadzoneRing, r * 0.46f, style = Stroke(1.dp.toPx()))
                    // North, so "up" has a meaning at a glance.
                    drawCircle(northColor, 2.25.dp.toPx(), Offset(center.x, 8.dp.toPx()))
                    if (moving) rotate(state.bearingDeg.toFloat()) {
                        tipPath.rewind()
                        tipPath.moveTo(center.x, 2.5.dp.toPx())
                        tipPath.lineTo(center.x - 6.5.dp.toPx(), 12.dp.toPx())
                        tipPath.lineTo(center.x + 6.5.dp.toPx(), 12.dp.toPx())
                        tipPath.close()
                        drawPath(tipPath, activeColor)
                    }
                    val k = KNOB_DP.dp.toPx() / 2
                    val at = center + knob.value
                    drawCircle(Color.Black.copy(alpha = if (extra.dark) 0.35f else 0.16f), k + 1.dp.toPx(), at + Offset(0f, 2.dp.toPx()))
                    drawCircle(if (knobActive) activeColor else idleKnob, k, at)
                    drawCircle(
                        if (knobActive) Color.White.copy(alpha = 0.28f) else idleRim,
                        k - 0.75.dp.toPx(),
                        at,
                        style = Stroke(1.5.dp.toPx()),
                    )
                },
        )
    }

    private class OverlayOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry get() = saved.savedStateRegistry

        fun start() {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private companion object {
        const val WIDTH_DP = 204
        const val STICK_DP = 124
        const val KNOB_DP = 50
        const val SLOP_DP = 6
        const val STEP_REPEAT_INITIAL_MS = 340L
        const val STEP_REPEAT_INTERVAL_MS = 95L

        fun isNightMode(config: Configuration): Boolean =
            (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

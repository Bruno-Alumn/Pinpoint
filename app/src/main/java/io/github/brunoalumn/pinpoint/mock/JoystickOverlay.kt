package io.github.brunoalumn.pinpoint.mock

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.RequestDisallowInterceptTouchEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
    private val main = Handler(Looper.getMainLooper())
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private var miniAnchor: Pair<Int, Int>? = null
    private var draggedWhileExpanded = false
    private var systemDark by mutableStateOf(isNightMode(context.resources.configuration))
    private var maxHeightDp by mutableIntStateOf(520)
    @SuppressLint("RtlHardcoded")
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Physical LEFT matches MotionEvent.rawX and WindowMetrics.bounds in both LTR and RTL locales.
        gravity = Gravity.TOP or Gravity.LEFT
        title = "Pinpoint joystick"
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private val permissionCheck = Runnable { endWithoutPermission() }

    /** Withdrawing the permission only hides the window. Without this, a locked stick would go on moving with nothing to stop it. */
    private val permissionWatch = AppOpsManager.OnOpChangedListener { _, _ ->
        main.post(permissionCheck)
    }

    private fun stopWatching() {
        ops.stopWatchingMode(permissionWatch)
        main.removeCallbacks(permissionCheck)
    }

    private fun endWithoutPermission() {
        if (view == null || Settings.canDrawOverlays(context)) return
        hide()
        session.showJoystick(false)
    }

    fun show() {
        if (view != null) return
        systemDark = isNightMode(context.resources.configuration)
        val saved = store.prefs.value.joystick
        val bounds = safeBounds()
        refreshMaxHeightDp(bounds)
        val density = context.resources.displayMetrics.density
        val fontScale = context.resources.configuration.fontScale
        val (estW, estH) = estimatedSizePx(saved.collapsed, density, fontScale)
        val rawX = saved.x ?: (bounds.left + (16 * density).toInt())
        val rawY = saved.y ?: (bounds.top + (bounds.height() * 0.28).toInt())
        val (clampedX, clampedY) = clampOverlayPosition(
            x = rawX,
            y = rawY,
            viewW = estW,
            viewH = estH,
            boundsLeft = bounds.left,
            boundsTop = bounds.top,
            boundsRight = bounds.right,
            boundsBottom = bounds.bottom,
        )
        params.x = clampedX
        params.y = clampedY
        miniAnchor = null
        draggedWhileExpanded = false

        val owner = OverlayOwner().also { it.start() }
        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent { JoystickUi() }
            // Expanding from the mini dot near an edge would otherwise hang off the screen.
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (r - l != or - ol || b - t != ob - ot) post(::keepOnScreen)
            }
            // Recover cleanly if Android detaches the overlay window (e.g. overlay permission revoked mid-session).
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    if (this@JoystickOverlay.view === v) {
                        this@JoystickOverlay.view = null
                        stopWatching()
                        this@JoystickOverlay.owner?.stop()
                        this@JoystickOverlay.owner = null
                        miniAnchor = null
                        draggedWhileExpanded = false
                        session.showJoystick(false)
                    }
                }
            })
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
        ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, context.packageName, permissionWatch)
        // In case it was withdrawn just before the watch began.
        endWithoutPermission()
    }

    fun hide() {
        val view = view ?: return
        this.view = null
        stopWatching()
        miniAnchor = null
        draggedWhileExpanded = false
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
        val bounds = safeBounds()
        refreshMaxHeightDp(bounds)
        miniAnchor = reclampMiniAnchor(
            anchor = miniAnchor,
            density = context.resources.displayMetrics.density,
            boundsLeft = bounds.left,
            boundsTop = bounds.top,
            boundsRight = bounds.right,
            boundsBottom = bounds.bottom,
        )
        keepOnScreen()
        // WindowManager insets/metrics can settle one frame after Service.onConfigurationChanged on rotation/fold.
        view?.post {
            val settled = safeBounds()
            refreshMaxHeightDp(settled)
            miniAnchor = reclampMiniAnchor(
                anchor = miniAnchor,
                density = context.resources.displayMetrics.density,
                boundsLeft = settled.left,
                boundsTop = settled.top,
                boundsRight = settled.right,
                boundsBottom = settled.bottom,
            )
            keepOnScreen()
        }
    }

    private fun refreshMaxHeightDp(bounds: Rect = safeBounds()) {
        val d = context.resources.displayMetrics.density.takeIf { it.isFinite() && it > 0f } ?: 1f
        maxHeightDp = ((bounds.height() / d) - 8f).roundToInt().coerceAtLeast(180)
    }

    fun keepOnScreen() {
        moveTo(params.x, params.y)
    }

    private fun moveTo(x: Int, y: Int, overrideW: Int? = null, overrideH: Int? = null) {
        val view = view ?: return
        if (!Settings.canDrawOverlays(context)) {
            hide()
            session.showJoystick(false)
            return
        }
        val bounds = safeBounds()
        val (estW, estH) = estimatedSizePx(
            store.prefs.value.joystick.collapsed,
            context.resources.displayMetrics.density,
            context.resources.configuration.fontScale,
        )
        val viewW = overrideW ?: if (view.width > 0) view.width else estW
        val viewH = overrideH ?: if (view.height > 0) view.height else estH
        val (nx, ny) = clampOverlayPosition(
            x = x,
            y = y,
            viewW = viewW,
            viewH = viewH,
            boundsLeft = bounds.left,
            boundsTop = bounds.top,
            boundsRight = bounds.right,
            boundsBottom = bounds.bottom,
        )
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
        val usable = Point().also { windows.defaultDisplay.getSize(it) }
        val topInset = (24f * context.resources.displayMetrics.density).roundToInt().coerceIn(0, usable.y)
        Rect(0, topInset, usable.x, usable.y)
    }

    /** Raw screen coordinates, because local ones shift as the window moves under the finger. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun Modifier.dragWindow(onTap: () -> Unit = {}): Modifier {
        val drag = remember { WindowDrag() }
        val currentOnTap by rememberUpdatedState(onTap)
        // The panel scrolls when it is taller than the screen, and would take over every drag up or down.
        val keepFromScrolling = remember { RequestDisallowInterceptTouchEvent() }
        return pointerInteropFilter(keepFromScrolling) { e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    keepFromScrolling(true)
                    drag.start(e, params)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (drag.activePointerId == MotionEvent.INVALID_POINTER_ID) return@pointerInteropFilter true
                    val idx = e.findPointerIndex(drag.activePointerId)
                    if (idx < 0) return@pointerInteropFilter true
                    val rawX = if (Build.VERSION.SDK_INT >= 29) e.getRawX(idx) else if (idx == 0) e.rawX else return@pointerInteropFilter true
                    val rawY = if (Build.VERSION.SDK_INT >= 29) e.getRawY(idx) else if (idx == 0) e.rawY else return@pointerInteropFilter true
                    val dx = rawX - drag.fingerX
                    val dy = rawY - drag.fingerY
                    if (!drag.moved && hypot(dx, dy) > SLOP_DP * context.resources.displayMetrics.density) {
                        drag.moved = true
                        if (!store.prefs.value.joystick.collapsed) {
                            draggedWhileExpanded = true
                            miniAnchor = null
                        }
                    }
                    if (drag.moved) moveTo((drag.windowX + dx).roundToInt(), (drag.windowY + dy).roundToInt())
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (e.getPointerId(e.actionIndex) == drag.activePointerId) {
                        if (drag.moved) savePosition()
                        drag.reset()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (drag.activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        if (drag.moved) savePosition() else currentOnTap()
                        drag.reset()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (drag.moved) savePosition()
                    drag.reset()
                    true
                }
                else -> true
            }
        }
    }

    private class WindowDrag {
        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var fingerX = 0f
        var fingerY = 0f
        var windowX = 0
        var windowY = 0
        var moved = false

        fun start(e: MotionEvent, params: WindowManager.LayoutParams) {
            activePointerId = e.getPointerId(0)
            fingerX = e.rawX
            fingerY = e.rawY
            windowX = params.x
            windowY = params.y
            moved = false
        }

        fun reset() {
            activePointerId = MotionEvent.INVALID_POINTER_ID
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
            val collapse: (Boolean) -> Unit = { c ->
                if (!c) {
                    miniAnchor = params.x to params.y
                    draggedWhileExpanded = false
                } else {
                    val (targetX, targetY) = resolveCollapsePosition(
                        expandedX = params.x,
                        expandedY = params.y,
                        savedMiniAnchor = miniAnchor,
                        draggedWhileExpanded = draggedWhileExpanded,
                    )
                    miniAnchor = null
                    draggedWhileExpanded = false
                    val (estW, estH) = estimatedSizePx(collapsed = true, density = context.resources.displayMetrics.density)
                    moveTo(targetX, targetY, overrideW = estW, overrideH = estH)
                    savePosition()
                }
                store.updatePrefs { it.copy(joystick = it.joystick.copy(collapsed = c)) }
            }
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
                .semantics {
                    contentDescription = "Expand joystick, $speedLabel"
                    role = Role.Button
                    onClick(label = "Expand joystick") {
                        onExpand()
                        true
                    }
                }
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
        val fontScale = LocalDensity.current.fontScale
        val layout = layoutSpec(presets.size, fontScale)

        Surface(
            Modifier
                .padding(4.dp)
                .width(layout.widthDp.dp)
                .heightIn(max = maxHeightDp.dp)
                .shadow(if (extra.dark) 10.dp else 12.dp, MaterialTheme.shapes.large, clip = false, ambientColor = shade, spotColor = shade),
            shape = MaterialTheme.shapes.large,
            color = colors.surfaceContainer.copy(alpha = 0.96f),
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.weight(1f).height(40.dp).dragWindow().semantics { contentDescription = "Drag joystick" },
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
                            .heightIn(min = 40.dp)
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
                            Modifier
                                .weight(1f)
                                .padding(vertical = 3.dp)
                                .semantics(mergeDescendants = true) {},
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                activePreset?.label ?: "Custom",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = if (activePreset != null) extra.inkFor(accent, colors) else colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                // A word joiner, so that a line never ends inside "km/h".
                                Format.speedFine(kmh, units).replace("/", "/\u2060"),
                                color = colors.onSurface,
                                // With large text the unit moves to a second line instead of being cut off.
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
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
                    val cruiseFill = when {
                        cruise && paused -> extra.pausedContainer
                        cruise -> extra.simulatedContainer
                        else -> colors.surfaceContainerHigh
                    }
                    val cruiseInk = when {
                        cruise && paused -> extra.onPausedContainer
                        cruise -> extra.onSimulatedContainer
                        else -> colors.onSurface
                    }
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(cruiseFill)
                            .border(1.dp, if (cruise) accent else colors.outlineVariant, MaterialTheme.shapes.small)
                            .toggleable(value = cruise, role = Role.Switch) { next ->
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                session.setCruise(next)
                            }
                            .semantics { contentDescription = "Cruise lock" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (cruise) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            null,
                            Modifier.size(19.dp),
                            tint = cruiseInk,
                        )
                    }
                }
                ThinSlider(
                    value = JoystickSpeedPresets.toSlider(kmh),
                    onChange = { setSpeed(JoystickSpeedPresets.fromSlider(it, units)) },
                    label = "Speed",
                    valueText = Format.speedFine(kmh, units),
                    modifier = Modifier.padding(horizontal = 4.dp),
                    accentColor = accent,
                )
                PresetGrid(
                    presets = presets,
                    activeId = activePreset?.id,
                    units = units,
                    paused = paused,
                    layout = layout,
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
                .size(44.dp)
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
        layout: JoystickLayoutSpec,
        onSelect: (JoystickSpeedPreset) -> Unit,
    ) {
        val columns = layout.presetColumns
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
                            compact = layout.compactChips,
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
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(fill)
            .border(1.dp, stroke, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "${preset.label}, $fullSpeed"
                selected = active
            }
            .padding(horizontal = if (compact) 5.dp else 7.dp, vertical = 4.dp)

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
        Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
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
        DisposableEffect(Unit) {
            onDispose { session.stick(0.0, 0.0, held = false) }
        }
        val stickState = when {
            state.run == RunState.PAUSED -> "Paused"
            state.cruise -> "Cruising"
            moving -> "Moving"
            else -> "Stopped"
        }
        Box(
            modifier
                .size(STICK_DP.dp)
                .semantics {
                    contentDescription = "Joystick"
                    stateDescription = stickState
                    fun go(label: String, x: Double, y: Double) = CustomAccessibilityAction(label) {
                        session.stick(x, y, held = true)
                        true
                    }
                    customActions = listOf(
                        go("Go north", 0.0, 1.0),
                        go("Go east", 1.0, 0.0),
                        go("Go south", 0.0, -1.0),
                        go("Go west", -1.0, 0.0),
                        CustomAccessibilityAction("Stop moving") {
                            session.setCruise(false)
                            session.stick(0.0, 0.0, held = false)
                            true
                        },
                    )
                }
                .pointerInput(Unit) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val reach = size.width / 2f - KNOB_DP.dp.toPx() / 2f
                    fun move(at: Offset) {
                        if (reach <= 0f) return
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
                        try {
                            move(down.position)
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                move(change.position)
                            }
                        } finally {
                            session.stick(0.0, 0.0, held = false)
                        }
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

    internal data class JoystickLayoutSpec(
        val widthDp: Int,
        val presetColumns: Int,
        val compactChips: Boolean,
    )

    internal companion object {
        /** Leaves room for "10.5 km/h" between the two step buttons. */
        const val WIDTH_DP = 220
        const val WIDE_WIDTH_DP = 244
        const val STICK_DP = 124
        const val KNOB_DP = 50
        const val SLOP_DP = 6
        const val STEP_REPEAT_INITIAL_MS = 340L
        const val STEP_REPEAT_INTERVAL_MS = 95L

        internal fun layoutSpec(presetCount: Int, fontScale: Float): JoystickLayoutSpec {
            val scale = if (fontScale.isFinite()) fontScale.coerceIn(0.8f, 3f) else 1f
            val largeFont = scale >= 1.35f
            val cols = if (largeFont || presetCount == 2 || presetCount == 4) 2 else 3
            return JoystickLayoutSpec(
                widthDp = if (largeFont) WIDE_WIDTH_DP else WIDTH_DP,
                presetColumns = cols,
                compactChips = cols == 3 || largeFont,
            )
        }

        internal fun estimatedSizePx(collapsed: Boolean, density: Float, fontScale: Float = 1f): Pair<Int, Int> {
            val d = if (density.isFinite() && density > 0f) density else 1f
            if (collapsed) {
                val s = (60 * d).roundToInt()
                return s to s
            }
            val scale = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2.5f) else 1f
            val wDp = if (scale >= 1.35f) WIDE_WIDTH_DP + 8 else WIDTH_DP + 8
            val hDp = (356f + ((scale - 1f) * 90f)).roundToInt()
            return (wDp * d).roundToInt() to (hDp * d).roundToInt()
        }

        internal fun reclampMiniAnchor(
            anchor: Pair<Int, Int>?,
            density: Float,
            boundsLeft: Int,
            boundsTop: Int,
            boundsRight: Int,
            boundsBottom: Int,
        ): Pair<Int, Int>? {
            val (x, y) = anchor ?: return null
            val (estW, estH) = estimatedSizePx(collapsed = true, density = density)
            return clampOverlayPosition(
                x = x,
                y = y,
                viewW = estW,
                viewH = estH,
                boundsLeft = boundsLeft,
                boundsTop = boundsTop,
                boundsRight = boundsRight,
                boundsBottom = boundsBottom,
            )
        }

        internal fun resolveCollapsePosition(
            expandedX: Int,
            expandedY: Int,
            savedMiniAnchor: Pair<Int, Int>?,
            draggedWhileExpanded: Boolean,
        ): Pair<Int, Int> =
            if (!draggedWhileExpanded && savedMiniAnchor != null) savedMiniAnchor else expandedX to expandedY

        internal fun clampOverlayPosition(
            x: Int,
            y: Int,
            viewW: Int,
            viewH: Int,
            boundsLeft: Int,
            boundsTop: Int,
            boundsRight: Int,
            boundsBottom: Int,
        ): Pair<Int, Int> {
            val safeW = viewW.coerceAtLeast(0)
            val safeH = viewH.coerceAtLeast(0)
            val maxX = (boundsRight - safeW).coerceAtLeast(boundsLeft)
            val maxY = (boundsBottom - safeH).coerceAtLeast(boundsTop)
            return x.coerceIn(boundsLeft, maxX) to y.coerceIn(boundsTop, maxY)
        }

        fun isNightMode(config: Configuration): Boolean =
            (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

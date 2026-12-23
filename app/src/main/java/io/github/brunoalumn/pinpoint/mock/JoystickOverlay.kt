package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.Format
import io.github.brunoalumn.pinpoint.ui.SpeedScale
import io.github.brunoalumn.pinpoint.ui.ThinSlider
import io.github.brunoalumn.pinpoint.ui.theme.Accent
import io.github.brunoalumn.pinpoint.ui.theme.PinpointTheme
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The thumbstick that floats above other apps. */
class JoystickOverlay(
    private val context: Context,
    private val session: MockSession,
    private val store: PinpointStore,
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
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
        val saved = store.prefs.value.joystick
        val screen = screenSize()
        val density = context.resources.displayMetrics.density
        params.x = saved.x ?: (16 * density).toInt()
        params.y = saved.y ?: (screen.y * 0.34).toInt()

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
        windows.removeView(view)
        owner?.stop()
        owner = null
    }

    fun keepOnScreen() {
        moveTo(params.x, params.y)
    }

    private fun moveTo(x: Int, y: Int) {
        val view = view ?: return
        val screen = screenSize()
        val nx = x.coerceIn(0, (screen.x - view.width).coerceAtLeast(0))
        val ny = y.coerceIn(0, (screen.y - view.height).coerceAtLeast(0))
        if (nx == params.x && ny == params.y) return
        params.x = nx
        params.y = ny
        windows.updateViewLayout(view, params)
    }

    private fun savePosition() = store.updatePrefs { it.copy(joystick = it.joystick.copy(x = params.x, y = params.y)) }

    private fun screenSize(): Point = if (Build.VERSION.SDK_INT >= 30) {
        windows.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
    } else {
        @Suppress("DEPRECATION")
        Point().also { windows.defaultDisplay.getRealSize(it) }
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

    @Composable
    private fun JoystickUi() = PinpointTheme(dark = true) {
        val state by session.state.collectAsStateWithLifecycle()
        val prefs by store.prefs.collectAsStateWithLifecycle()
        val collapse: (Boolean) -> Unit = { c -> store.updatePrefs { it.copy(joystick = it.joystick.copy(collapsed = c)) } }
        if (prefs.joystick.collapsed) {
            MiniDot(state) { collapse(false) }
        } else {
            Expanded(state, prefs.settings.units) { collapse(true) }
        }
    }

    @Composable
    private fun MiniDot(state: MockState, onExpand: () -> Unit) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(Color(0xE610131A))
                .border(1.5.dp, if (state.joystick.cruise) Accent else Color(0xFF3A4050), CircleShape)
                .semantics { contentDescription = "Expand joystick"; role = Role.Button }
                .dragWindow(onExpand),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Navigation, null,
                Modifier.size(24.dp).rotate(state.bearing.toFloat()),
                tint = if (state.speedMps > 0) Color(0xFF7FAAFF) else Color.White,
            )
        }
    }

    @Composable
    private fun Expanded(state: MockState, units: Units, onCollapse: () -> Unit) {
        val haptics = LocalHapticFeedback.current
        val kmh = state.joystick.speedKmh
        val setSpeed: (Double) -> Unit = { v ->
            session.setJoystickSpeed(v)
            store.updatePrefs { it.copy(joystick = it.joystick.copy(speedKmh = v)) }
        }
        Column(
            Modifier
                .width(WIDTH_DP.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xE610131A))
                .border(1.dp, Color(0xFF2B3040), RoundedCornerShape(22.dp))
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f).height(36.dp).dragWindow().semantics { contentDescription = "Drag to move" },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Icon(Icons.Rounded.DragIndicator, null, Modifier.padding(start = 4.dp).size(20.dp).rotate(90f), tint = Muted)
                }
                SmallButton(Icons.Rounded.Remove, "Collapse", onClick = onCollapse)
                SmallButton(Icons.Rounded.Close, "Close joystick") { session.showJoystick(false) }
            }
            Stick(state, Modifier.padding(vertical = 6.dp))
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val pace = Pace.nearest(kmh)
                Column(
                    Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF222631))
                        .clickable(onClickLabel = "Next speed") {
                            setSpeed(Pace.entries[(pace.ordinal + 1) % Pace.entries.size].kmh)
                        }
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(pace.label, fontSize = 11.sp, lineHeight = 13.sp, color = Muted)
                    Text(
                        Format.speed(kmh, units), color = Color.White, maxLines = 1, lineHeight = 17.sp,
                        style = MaterialTheme.typography.labelLarge.tabular,
                    )
                }
                val cruise = state.joystick.cruise
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (cruise) Accent else Color(0xFF222631))
                        .clickable(role = Role.Switch) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            session.setCruise(!cruise)
                        }
                        .semantics { contentDescription = if (cruise) "Cruise lock, on" else "Cruise lock, off" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (cruise) Icons.Rounded.Lock else Icons.Rounded.LockOpen, null, Modifier.size(20.dp), tint = Color.White)
                }
            }
            ThinSlider(SpeedScale.toSlider(kmh), { setSpeed(SpeedScale.toKmh(it)) }, "Speed", Modifier.padding(horizontal = 4.dp))
        }
    }

    @Composable
    private fun SmallButton(icon: ImageVector, label: String, onClick: () -> Unit) = Box(
        Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(20.dp), tint = Muted) }

    @Composable
    private fun Stick(state: MockState, modifier: Modifier) {
        val scope = rememberCoroutineScope()
        val haptics = LocalHapticFeedback.current
        val knob = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
        val moving = state.mode == MoveMode.JOYSTICK && state.speedMps > 0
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
                    drawCircle(Color(0xFF1A1E28), r)
                    drawCircle(Color(0xFF343A4A), r - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
                    // North, so "up" has a meaning at a glance.
                    drawCircle(Color(0xFF5A6377), 2.dp.toPx(), Offset(center.x, 9.dp.toPx()))
                    if (moving) rotate(state.bearing.toFloat()) {
                        val tip = Path().apply {
                            moveTo(center.x, 3.dp.toPx())
                            lineTo(center.x - 7.dp.toPx(), 13.dp.toPx())
                            lineTo(center.x + 7.dp.toPx(), 13.dp.toPx())
                            close()
                        }
                        drawPath(tip, Color(0xFF7FAAFF))
                    }
                    val k = KNOB_DP.dp.toPx() / 2
                    val at = center + knob.value
                    drawCircle(Color.Black.copy(alpha = 0.35f), k + 1.dp.toPx(), at + Offset(0f, 2.dp.toPx()))
                    drawCircle(if (moving) Accent else Color(0xFF3A4152), k, at)
                    drawCircle(Color.White.copy(alpha = 0.18f), k - 0.75.dp.toPx(), at, style = Stroke(1.5.dp.toPx()))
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
        const val WIDTH_DP = 172
        const val STICK_DP = 132
        const val KNOB_DP = 54
        const val SLOP_DP = 6
        val Muted = Color(0xFF98A1B3)
    }
}

package io.github.brunoalumn.pinpoint.map

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.log2

interface MapGestureListener {
    fun onTap(at: Offset)

    /** Called when a finger lands. A non-null handle claims the drag for that marker. */
    fun grab(at: Offset): Int?
    fun onDrag(handle: Int, to: Offset)
    fun onDragEnd(handle: Int)

    /** The user moved the map, so it should stop following anything. */
    fun onMapMoved()
}

/**
 * Pan, fling, pinch around the fingers, double-tap to zoom in, double-tap and drag to zoom with
 * one thumb, and two-finger tap to zoom out.
 */
suspend fun PointerInputScope.mapGestures(state: MapState, listener: MapGestureListener) = coroutineScope {
    val slop = viewConfiguration.touchSlop
    val doubleTapMs = 260L
    val tapSpread = 40.dp.toPx()
    val fingerLift = 28.dp.toPx()
    var pendingTap: Job? = null
    var lastTapAt = 0L
    var lastTap = Offset.Unspecified

    awaitEachGesture {
        val down = awaitFirstDown()
        val wasMoving = state.animating
        state.stopAnimation()
        val second = lastTap != Offset.Unspecified &&
            down.uptimeMillis - lastTapAt < doubleTapMs && (down.position - lastTap).getDistance() < tapSpread
        if (second) pendingTap?.cancel()
        lastTap = Offset.Unspecified

        val handle = if (second) null else listener.grab(down.position)
        val tracker = VelocityTracker().apply { addPointerInputChange(down) }
        var travelled = Offset.Zero
        var pastSlop = false
        var fingers = 1
        var pinched = false
        var upAt = down.uptimeMillis
        var centroid = down.position
        var cancelled = false

        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            upAt = event.changes.first().uptimeMillis
            if (pressed.isEmpty()) {
                // Compose reports a cancelled touch, such as one that became the back gesture, as a lift that is already consumed.
                cancelled = event.changes.all { it.isConsumed }
                break
            }
            fingers = maxOf(fingers, pressed.size)

            if (pressed.size > 1) {
                val focus = event.calculateCentroid(useCurrent = false)
                if (focus != Offset.Unspecified) {
                    val scale = event.calculateZoom()
                    val pan = event.calculatePan()
                    travelled += pan
                    if (pinched || scale !in 0.995f..1.005f || travelled.getDistance() > slop) {
                        pinched = true
                        if (!pastSlop) listener.onMapMoved()
                        pastSlop = true
                        state.panBy(pan)
                        if (scale > 0f) state.zoomBy(log2(scale.toDouble()), event.calculateCentroid())
                    }
                    centroid = focus
                }
                tracker.resetTracking()
            } else {
                val change = pressed[0]
                val delta = change.positionChange()
                travelled += delta
                if (!pastSlop && travelled.getDistance() > slop) {
                    pastSlop = true
                    if (handle == null) listener.onMapMoved()
                }
                if (pastSlop) when {
                    // Lifted above the fingertip, so the marker stays visible while it moves.
                    handle != null && fingers == 1 -> listener.onDrag(handle, change.position - Offset(0f, fingerLift))
                    second && fingers == 1 -> state.zoomBy(delta.y / 120.0 / density, down.position)
                    else -> {
                        state.panBy(delta)
                        tracker.addPointerInputChange(change)
                    }
                }
            }
            event.changes.forEach { it.consume() }
        }

        val quick = upAt - down.uptimeMillis < 300
        when {
            handle != null && pastSlop && fingers == 1 -> listener.onDragEnd(handle)
            cancelled -> Unit
            pastSlop -> if (!second || fingers > 1) {
                val limit = viewConfiguration.maximumFlingVelocity
                val v = tracker.calculateVelocity(Velocity(limit, limit))
                if (!pinched) state.fling(Offset(v.x, v.y))
            }
            fingers == 2 && quick -> state.animateZoom(-1.0, centroid)
            second && quick -> state.animateZoom(1.0, down.position)
            // A tap that only stopped a fling was not meant to drop a pin.
            quick && !wasMoving -> {
                lastTapAt = upAt
                lastTap = down.position
                pendingTap = launch {
                    delay(doubleTapMs)
                    listener.onTap(down.position)
                }
            }
        }
    }
}

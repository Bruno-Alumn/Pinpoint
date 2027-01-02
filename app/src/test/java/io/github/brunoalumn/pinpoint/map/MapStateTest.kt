package io.github.brunoalumn.pinpoint.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.CameraPosition
import kotlin.coroutines.CoroutineContext
import kotlin.math.log2
import kotlin.math.pow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStateTest {
    private val madrid = LatLng(40.4168, -3.7038)
    private val paris = LatLng(48.8566, 2.3522)

    @Test
    fun fitNeverProducesNanWhenInsetsExceedViewport() {
        val state = MapState(CameraPosition(madrid, 10.0))
        state.layout(IntSize(1080, 1200), density = 3f)
        // Simulate landscape / split-screen where top + bottom panel insets exceed height.
        state.insets(top = 400f, bottom = 900f, left = 1100f)

        state.fit(listOf(madrid, paris))

        assertTrue(state.zoom.isFinite())
        assertTrue(state.cx.isFinite())
        assertTrue(state.cy.isFinite())
        assertTrue(state.zoom in 1.0..MapState.MAX_ZOOM)
    }

    @Test
    fun fitIgnoresNonFinitePointsAndEmptyLists() {
        val state = MapState(CameraPosition(madrid, 12.0))
        state.layout(IntSize(1080, 2400), density = 3f)
        val before = state.camera

        state.fit(listOf(LatLng(Double.NaN, 0.0), LatLng(0.0, Double.POSITIVE_INFINITY)))
        assertEquals(before.zoom, state.zoom, 1e-6)

        state.fit(listOf(LatLng(Double.NaN, 0.0), madrid, paris))
        assertTrue(state.zoom.isFinite())
        assertTrue(state.center.lat.isFinite())
        assertTrue(state.center.lng.isFinite())
    }

    @Test
    fun nonFiniteCameraMutationsAreIgnored() {
        val state = MapState(CameraPosition(madrid, 14.0))
        state.layout(IntSize(1080, 2400), density = 3f)
        val beforeCx = state.cx
        val beforeCy = state.cy
        val beforeZoom = state.zoom

        state.panBy(Offset(Float.NaN, 10f))
        state.zoomBy(Double.NaN)
        state.jumpTo(LatLng(Double.NaN, -3.0), 15.0)
        state.jumpTo(madrid, Double.POSITIVE_INFINITY)

        assertEquals(beforeCx, state.cx, 1e-9)
        assertEquals(beforeCy, state.cy, 1e-9)
        assertEquals(beforeZoom, state.zoom, 1e-9)
    }

    @Test
    fun screenAndLatLngRoundTripMatchesCenter() {
        val state = MapState(CameraPosition(paris, 15.0))
        state.layout(IntSize(1080, 2400), density = 3f)
        state.insets(top = 180f, bottom = 600f, left = 0f)

        val screen = state.toScreen(paris)
        val back = state.toLatLng(screen)
        assertEquals(paris.lat, back.lat, 1e-4)
        assertEquals(paris.lng, back.lng, 1e-4)
    }

    @Test
    fun wrapNormalizesShortestSignedDeltaAcrossAntimeridian() {
        assertEquals(0.2, MapState.wrap(1.2), 1e-9)
        assertEquals(-0.2, MapState.wrap(0.8), 1e-9)
        assertEquals(0.2, MapState.wrap(-0.8), 1e-9)
    }

    @Test
    fun visibleBoundsReturnsNullBeforeLayoutAndRespectsInsetsAfterLayout() {
        val state = MapState(CameraPosition(madrid, 14.0))
        assertEquals(null, state.visibleBounds())

        state.layout(IntSize(1080, 2400), density = 3f)
        state.insets(top = 200f, bottom = 700f, left = 0f)
        val phoneBounds = state.visibleBounds()
        assertTrue(phoneBounds != null)
        assertTrue(phoneBounds!!.rightX > phoneBounds.leftX)
        assertTrue(phoneBounds.bottomY > phoneBounds.topY)
        assertEquals(madrid.lat, phoneBounds.center.lat, 1e-5)
        assertEquals(madrid.lng, phoneBounds.center.lng, 1e-5)

        // Wide pane narrows visible width, shrinking leftX..rightX span.
        state.insets(top = 100f, bottom = 100f, left = 450f)
        val wideBounds = state.visibleBounds()!!
        assertTrue((wideBounds.rightX - wideBounds.leftX) < (phoneBounds.rightX - phoneBounds.leftX))
    }

    @Test
    fun beingSentOrDraggedElsewhereIsNoticed() {
        val state = MapState(CameraPosition(madrid, 10.0))
        val before = state.trips
        state.flyTo(madrid, 12.0)
        val sent = state.trips
        assertTrue(sent > before)
        state.dragged()
        assertTrue(state.trips > sent)
    }

    @Test
    fun aDragStopsAFlightThatSetOffUnderTheFinger() {
        val state = MapState(CameraPosition(madrid, 10.0))
        state.layout(IntSize(1080, 1200), density = 3f)
        // Flights are started but never get a frame.
        state.attach(CoroutineScope(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }))
        state.flyTo(paris, 15.0)
        assertTrue(state.animating)
        state.dragged()
        assertFalse(state.animating)
    }

    @Test
    fun zoomByPreservesOffCenterFocusPanByWrapsAndClampsAndLayoutSanitizesDensity() {
        // 1. Off-center zoomBy keeps the geographic point under the focus finger invariant.
        val state = MapState(CameraPosition(madrid, 12.0))
        state.layout(IntSize(1080, 2400), density = 3f)
        state.insets(top = 100f, bottom = 300f, left = 0f)
        val focus = Offset(220f, 640f)
        val before = state.toLatLng(focus)

        state.zoomBy(+2.5, focus)
        assertEquals(14.5, state.zoom, 1e-6)
        val afterIn = state.toLatLng(focus)
        assertEquals(before.lat, afterIn.lat, 1e-5)
        assertEquals(before.lng, afterIn.lng, 1e-5)

        state.zoomBy(-1.5, focus)
        assertEquals(13.0, state.zoom, 1e-6)
        val afterOut = state.toLatLng(focus)
        assertEquals(before.lat, afterOut.lat, 1e-5)
        assertEquals(before.lng, afterOut.lng, 1e-5)

        // 2. Zoom clamps, non-finite focus guard, and synchronous unattached animateZoom fallback.
        state.zoomBy(100.0, focus)
        assertEquals(MapState.MAX_ZOOM, state.zoom, 1e-6)
        state.zoomBy(-100.0, focus)
        assertTrue(state.zoom >= 1.0)

        val snapZoom = state.zoom
        val snapCx = state.cx
        val snapCy = state.cy
        state.zoomBy(1.0, Offset(Float.NaN, 0f))
        assertEquals(snapZoom, state.zoom, 0.0)
        assertEquals(snapCx, state.cx, 0.0)
        assertEquals(snapCy, state.cy, 0.0)

        val beforeAnimFocus = state.toLatLng(focus)
        val beforeAnimZoom = state.zoom
        state.animateZoom(1.0, focus)
        assertEquals(beforeAnimZoom + 1.0, state.zoom, 1e-6)
        assertEquals(beforeAnimFocus.lat, state.toLatLng(focus).lat, 1e-5)
        assertEquals(beforeAnimFocus.lng, state.toLatLng(focus).lng, 1e-5)
        state.animateZoom(Double.NaN, focus)
        assertEquals(beforeAnimZoom + 1.0, state.zoom, 1e-6)

        // 3. panBy wraps cleanly across ±180° antimeridian and clamps vertically at poles.
        state.jumpTo(LatLng(0.0, 179.9), 10.0)
        state.panBy(Offset(-400f, 0f))
        assertTrue(state.cx in 0.0..<1.0)
        assertTrue("Expected wrap to west hemisphere, got ${state.center.lng}", state.center.lng < -179.0)
        state.panBy(Offset(800f, 0f))
        assertTrue("Expected wrap back to east hemisphere, got ${state.center.lng}", state.center.lng > 179.0)

        state.panBy(Offset(0f, 1e7f))
        val minCy = state.anchor.y / state.worldPx
        val maxCy = 1.0 - (2400f - state.anchor.y) / state.worldPx
        assertTrue(state.cy in minCy - 1e-9..maxCy + 1e-9)
        assertTrue(state.center.lat.isFinite())

        state.panBy(Offset(0f, -1e7f))
        assertTrue(state.cy in minCy - 1e-9..maxCy + 1e-9)
        assertTrue(state.center.lat.isFinite())

        // 4. layout sanitizes invalid density (NaN / <= 0) to 1f and enforces minZoom.
        val raw = MapState(CameraPosition(madrid, 1.0))
        raw.layout(IntSize(1080, 2400), Float.NaN)
        assertEquals(256.0 * 2.0.pow(raw.zoom), raw.worldPx, 1e-4)
        assertTrue(raw.zoom >= log2(2400.0 / 256.0) - 1e-6)

        raw.layout(IntSize(1080, 2400), 0f)
        assertEquals(256.0 * 2.0.pow(raw.zoom), raw.worldPx, 1e-4)
        assertTrue(raw.zoom >= log2(2400.0 / 256.0) - 1e-6)
    }
}

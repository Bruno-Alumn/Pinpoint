package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.JoystickPhysics
import io.github.brunoalumn.pinpoint.core.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class JoystickPhysicsTest {
    private val stick = JoystickPhysics(deadzone = 0.1)

    @Test fun `the deadzone ignores small nudges`() {
        stick.stick(0.05, 0.05)
        assertFalse(stick.moving)
        stick.stick(0.1, 0.0)
        assertFalse(stick.moving)
        stick.stick(0.11, 0.0)
        assertTrue(stick.moving)
        assertTrue("motion starts gently", stick.throttle < 0.02)
    }

    @Test fun `angles become compass headings`() {
        for ((x, y, heading) in listOf(
            Triple(0.0, 1.0, 0.0), Triple(1.0, 1.0, 45.0), Triple(1.0, 0.0, 90.0),
            Triple(0.0, -1.0, 180.0), Triple(-1.0, 0.0, 270.0), Triple(-1.0, 1.0, 315.0),
        )) {
            stick.stick(x, y)
            assertEquals(heading, stick.heading, 1e-9)
        }
    }

    @Test fun `throttle runs from the deadzone to the rim`() {
        stick.stick(0.55, 0.0)
        assertEquals(0.5, stick.throttle, 1e-9)
        stick.stick(1.0, 0.0)
        assertEquals(1.0, stick.throttle, 1e-9)
        stick.stick(1.0, 1.0)
        assertEquals("corners are no faster", 1.0, stick.throttle, 1e-9)
    }

    @Test fun `ground speed is the same at every latitude`() {
        for (lat in listOf(0.0, 40.4168, -60.0, 78.2, 85.0)) {
            for ((x, y) in listOf(0.0 to 1.0, 1.0 to 0.0, sqrt(0.5) to sqrt(0.5))) {
                stick.stick(x, y)
                val from = LatLng(lat, 15.0)
                val to = stick.advance(from, 5 / 3.6, 10.0)
                assertEquals("at $lat", 5 / 3.6 * 10, Geo.distance(from, to), 0.01)
                assertEquals("at $lat", stick.heading, Geo.bearing(from, to), 0.05)
            }
        }
    }

    @Test fun `longitude spreads out away from the equator`() {
        stick.stick(1.0, 0.0)
        val equator = stick.advance(LatLng(0.0, 0.0), 10.0, 10.0).lng
        val north = stick.advance(LatLng(60.0, 0.0), 10.0, 10.0).lng
        assertEquals(100 / 111_195.08, equator, 1e-9)
        assertEquals(2.0, north / equator, 1e-6)
    }

    @Test fun `poles and the antimeridian are safe`() {
        stick.stick(0.0, 1.0)
        var p = LatLng(88.9999, 0.0)
        repeat(100) { p = stick.advance(p, 100.0, 10.0) }
        assertTrue(Geo.isValid(p.lat, p.lng) && p.lat <= JoystickPhysics.MAX_LAT)
        stick.stick(1.0, 0.0)
        val wrapped = stick.advance(LatLng(0.0, 179.9999), 100.0, 1.0)
        assertTrue(wrapped.lng < -179.99)
        assertEquals("a pin nearer the pole is not dragged back", 89.9, stick.advance(LatLng(89.9, 0.0), 1.0, 1.0).lat, 1e-9)
    }

    @Test fun `letting go stops`() {
        stick.stick(0.0, 1.0)
        stick.stick(0.0, 0.0)
        assertFalse(stick.moving)
        val here = LatLng(1.0, 1.0)
        assertEquals(here, stick.advance(here, 10.0, 10.0))
    }

    @Test fun `cruise keeps heading and pace after letting go`() {
        stick.stick(0.55, 0.0)
        stick.lockCruise(true, stickHeld = true)
        stick.stick(0.0, 0.0)
        assertEquals(90.0, stick.heading, 1e-9)
        assertEquals(0.5, stick.throttle, 1e-9)
        stick.stick(0.0, -1.0)
        stick.stick(0.0, 0.0)
        assertEquals("steering while locked sets a new heading", 180.0, stick.heading, 1e-9)
        stick.lockCruise(false)
        assertFalse(stick.moving)
    }

    @Test fun `cruise from rest sets off in the last heading`() {
        stick.stick(1.0, 0.0)
        stick.stick(0.0, 0.0)
        stick.lockCruise(true)
        assertEquals(1.0, stick.throttle, 0.0)
        assertEquals(90.0, stick.heading, 1e-9)
    }

    @Test fun `unlocking with the stick held keeps moving`() {
        stick.stick(1.0, 0.0)
        stick.lockCruise(true, stickHeld = true)
        stick.lockCruise(false, stickHeld = true)
        assertTrue(stick.moving)
        stick.halt()
        assertFalse(stick.moving || stick.cruise)
    }
}

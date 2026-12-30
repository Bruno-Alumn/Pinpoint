package io.github.brunoalumn.pinpoint.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JoystickSpeedPresetsTest {

    @Test
    fun clampAndCleanLabelHandleEdgeCases() {
        assertEquals(0.5, JoystickSpeedPresets.clampKmh(-10.0), 0.0)
        assertEquals(0.5, JoystickSpeedPresets.clampKmh(0.1), 0.0)
        assertEquals(200.0, JoystickSpeedPresets.clampKmh(999.0), 0.0)
        assertEquals(5.0, JoystickSpeedPresets.clampKmh(Double.NaN), 0.0)
        assertEquals(5.0, JoystickSpeedPresets.clampKmh(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(9.5, JoystickSpeedPresets.clampKmh(9.49999999), 0.0)

        assertEquals("Custom", JoystickSpeedPresets.cleanLabel("   "))
        assertEquals("City Cruise", JoystickSpeedPresets.cleanLabel("  City   Cruise  "))
        assertEquals(16, JoystickSpeedPresets.cleanLabel("A very long preset name indeed").length)
    }

    @Test
    fun sanitizeEnforcesBoundsDeduplicatesIdsAndFallsBackToDefaults() {
        assertEquals(JoystickSpeedPresets.DEFAULTS, JoystickSpeedPresets.sanitize(emptyList()))
        assertEquals(
            JoystickSpeedPresets.DEFAULTS,
            JoystickSpeedPresets.sanitize(listOf(JoystickSpeedPreset("only", "Only", 5.0))),
        )

        val messy = listOf(
            JoystickSpeedPreset("", "  ", -5.0),
            JoystickSpeedPreset("dup", "Fast", 500.0),
            JoystickSpeedPreset("dup", "Hatch", 9.54),
            JoystickSpeedPreset("a", "A", 12.0),
            JoystickSpeedPreset("b", "B", 24.0),
            JoystickSpeedPreset("c", "C", 45.0),
            JoystickSpeedPreset("overflow", "Overflow", 90.0),
        )
        val clean = JoystickSpeedPresets.sanitize(messy)
        assertEquals(JoystickSpeedPresets.MAX_PRESETS, clean.size)
        assertEquals(clean.size, clean.map { it.id }.toSet().size)
        assertEquals("Custom", clean[0].label)
        assertEquals(0.5, clean[0].kmh, 0.0)
        assertEquals(200.0, clean[1].kmh, 0.0)
        assertEquals(9.5, clean[2].kmh, 0.0)
        assertTrue(clean.none { it.label == "Overflow" })
    }

    @Test
    fun activePresetMatchesWithinToleranceAndReturnsNullForCustomSpeeds() {
        val presets = listOf(
            JoystickSpeedPreset("walk", "Walk", 5.0),
            JoystickSpeedPreset("hatch", "Hatch", 9.5),
            JoystickSpeedPreset("drive", "Drive", 60.0),
        )
        assertEquals("walk", JoystickSpeedPresets.activePreset(5.0, presets)?.id)
        assertEquals("hatch", JoystickSpeedPresets.activePreset(9.5, presets)?.id)
        assertEquals("hatch", JoystickSpeedPresets.activePreset(9.6, presets)?.id)
        assertNull(JoystickSpeedPresets.activePreset(7.0, presets))
        assertNull(JoystickSpeedPresets.activePreset(5.5, presets))
        assertNull(JoystickSpeedPresets.activePreset(Double.NaN, presets))
    }

    @Test
    fun metricNudgeUsesAdaptiveZonesAndReversesCleanlyAcrossBoundaries() {
        // Fine zone (0.5..15): 0.5 km/h steps.
        assertEquals(5.5, JoystickSpeedPresets.nudge(5.0, 1, Units.METRIC), 0.0)
        assertEquals(4.5, JoystickSpeedPresets.nudge(5.0, -1, Units.METRIC), 0.0)
        assertEquals(15.0, JoystickSpeedPresets.nudge(14.5, 1, Units.METRIC), 0.0)
        assertEquals(14.5, JoystickSpeedPresets.nudge(15.0, -1, Units.METRIC), 0.0)

        // Mid zone (15..50): 1 km/h steps.
        assertEquals(16.0, JoystickSpeedPresets.nudge(15.0, 1, Units.METRIC), 0.0)
        assertEquals(15.0, JoystickSpeedPresets.nudge(16.0, -1, Units.METRIC), 0.0)
        assertEquals(50.0, JoystickSpeedPresets.nudge(49.0, 1, Units.METRIC), 0.0)
        assertEquals(49.0, JoystickSpeedPresets.nudge(50.0, -1, Units.METRIC), 0.0)

        // Highway zone (50..200): 5 km/h steps.
        assertEquals(55.0, JoystickSpeedPresets.nudge(50.0, 1, Units.METRIC), 0.0)
        assertEquals(50.0, JoystickSpeedPresets.nudge(55.0, -1, Units.METRIC), 0.0)

        // Off-grid speed snaps cleanly to the next grid point.
        assertEquals(12.5, JoystickSpeedPresets.nudge(12.2, 1, Units.METRIC), 0.0)
        assertEquals(12.0, JoystickSpeedPresets.nudge(12.2, -1, Units.METRIC), 0.0)

        // Endpoints clamp safely.
        assertEquals(0.5, JoystickSpeedPresets.nudge(0.5, -1, Units.METRIC), 0.0)
        assertEquals(200.0, JoystickSpeedPresets.nudge(200.0, 1, Units.METRIC), 0.0)
    }

    @Test
    fun exhaustiveWalkUpAndDownIsStrictlyMonotonicInMetricAndImperial() {
        for (units in Units.entries) {
            val minKmh = JoystickSpeedPresets.nudge(0.5, -5, units)
            val maxKmh = JoystickSpeedPresets.nudge(200.0, 5, units)
            var cur = minKmh
            val upPath = mutableListOf(cur)
            var guard = 0
            while (cur < maxKmh - 0.01 && guard++ < 500) {
                val next = JoystickSpeedPresets.nudge(cur, 1, units)
                assertTrue("[$units] expected $next > $cur", next > cur)
                cur = next
                upPath += cur
            }
            assertEquals("[$units] reached max", maxKmh, cur, 0.01)

            val downPath = mutableListOf(cur)
            guard = 0
            while (cur > minKmh + 0.01 && guard++ < 500) {
                val prev = JoystickSpeedPresets.nudge(cur, -1, units)
                assertTrue("[$units] expected $prev < $cur", prev < cur)
                cur = prev
                downPath += cur
            }
            assertEquals("[$units] reached min", minKmh, cur, 0.01)
            assertEquals("[$units] exact round-trip path", upPath.reversed(), downPath)
        }
    }

    @Test
    fun nonlinearSliderGivesWalkingAndJoggingGenerousTravel() {
        assertEquals(0f, JoystickSpeedPresets.toSlider(0.5), 1e-5f)
        assertEquals(1f, JoystickSpeedPresets.toSlider(200.0), 1e-5f)
        // 15 km/h should sit well past 30% of the slider so slow speeds feel effortless.
        val pos15 = JoystickSpeedPresets.toSlider(15.0)
        assertTrue("15 km/h slider pos=$pos15 should be > 0.30", pos15 > 0.30f)

        assertEquals(0.5, JoystickSpeedPresets.fromSlider(0f, Units.METRIC), 0.0)
        assertEquals(200.0, JoystickSpeedPresets.fromSlider(1f, Units.METRIC), 0.0)
        assertEquals(0.5, JoystickSpeedPresets.fromSlider(Float.NaN, Units.METRIC), 0.0)

        for (target in listOf(0.5, 5.0, 9.5, 15.0, 20.0, 60.0, 120.0, 200.0)) {
            val roundTrip = JoystickSpeedPresets.fromSlider(JoystickSpeedPresets.toSlider(target), Units.METRIC)
            assertEquals("Round trip $target", target, roundTrip, 0.5)
        }
    }

    @Test
    fun crudAndReorderMaintainInvariants() {
        var list = JoystickSpeedPresets.DEFAULTS
        assertTrue(JoystickSpeedPresets.isDefault(list))

        list = JoystickSpeedPresets.addPreset(list, "Hatch", 9.5, "hatch")
        assertEquals(5, list.size)
        assertFalse(JoystickSpeedPresets.isDefault(list))
        assertEquals("Hatch", list.last().label)
        assertEquals(9.5, list.last().kmh, 0.0)

        list = JoystickSpeedPresets.addPreset(list, "Highway", 110.0, "hw")
        assertEquals(6, list.size)
        // Capped at MAX_PRESETS.
        assertEquals(6, JoystickSpeedPresets.addPreset(list, "Extra", 150.0, "ex").size)

        list = JoystickSpeedPresets.updatePreset(list, "hatch", "Egg Walk", 10.5)
        assertEquals("Egg Walk", list.first { it.id == "hatch" }.label)
        assertEquals(10.5, list.first { it.id == "hatch" }.kmh, 0.0)

        list = JoystickSpeedPresets.movePreset(list, 4, 1)
        assertEquals("hatch", list[1].id)

        // Removing down to MIN_PRESETS stops at 2.
        repeat(6) { list = JoystickSpeedPresets.removePreset(list, list.last().id) }
        assertEquals(JoystickSpeedPresets.MIN_PRESETS, list.size)
    }

    @Test
    fun parseDisplaySpeedSupportsMetricImperialAndCommaDecimals() {
        assertEquals(9.5, JoystickSpeedPresets.parseDisplaySpeedToKmh("9.5", Units.METRIC)!!, 0.0)
        assertEquals(9.5, JoystickSpeedPresets.parseDisplaySpeedToKmh("9,5", Units.METRIC)!!, 0.0)
        assertNull(JoystickSpeedPresets.parseDisplaySpeedToKmh("0.2", Units.METRIC))
        assertNull(JoystickSpeedPresets.parseDisplaySpeedToKmh("250", Units.METRIC))
        assertNull(JoystickSpeedPresets.parseDisplaySpeedToKmh("abc", Units.METRIC))

        val mph6 = JoystickSpeedPresets.parseDisplaySpeedToKmh("6", Units.IMPERIAL)
        assertNotNull(mph6)
        assertEquals(9.7, mph6!!, 0.1)
        assertNull(JoystickSpeedPresets.parseDisplaySpeedToKmh("130", Units.IMPERIAL))

        // Quick suggestions filter out speeds already covered by presets.
        val withHatch = JoystickSpeedPresets.DEFAULTS + JoystickSpeedPreset("h", "Hatch", 9.5)
        assertTrue(JoystickSpeedPresets.availableSuggestions(withHatch).none { it.id == "hatch" })

        // Extreme delta values (Int.MIN_VALUE / Int.MAX_VALUE) clamp cleanly without overflow or spin.
        assertEquals(0.5, JoystickSpeedPresets.nudge(50.0, Int.MIN_VALUE, Units.METRIC), 0.0)
        assertEquals(200.0, JoystickSpeedPresets.nudge(50.0, Int.MAX_VALUE, Units.METRIC), 0.0)
    }
}

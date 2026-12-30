package io.github.brunoalumn.pinpoint.data

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Custom speed presets, fine-step nudging, and nonlinear low-speed slider scaling
 * for the floating joystick.
 */
object JoystickSpeedPresets {
    const val MIN_KMH = 0.5
    const val MAX_KMH = 200.0
    const val MIN_PRESETS = 2
    const val MAX_PRESETS = 6
    const val MAX_LABEL_LENGTH = 16
    const val KM_PER_MILE = 1.609344

    /** Slider exponent (> 2 gives walking and jogging speeds generous travel). */
    private const val SLIDER_EXPONENT = 2.4
    private const val ACTIVE_MATCH_TOLERANCE_KMH = 0.15

    val DEFAULTS: List<JoystickSpeedPreset> = listOf(
        JoystickSpeedPreset("walk", "Walk", 5.0),
        JoystickSpeedPreset("jog", "Jog", 10.0),
        JoystickSpeedPreset("cycle", "Cycle", 20.0),
        JoystickSpeedPreset("drive", "Drive", 60.0),
    )

    /** One-tap starter suggestions shown when adding a custom preset in Settings. */
    val QUICK_SUGGESTIONS: List<JoystickSpeedPreset> = listOf(
        JoystickSpeedPreset("creep", "Creep", 1.5),
        JoystickSpeedPreset("stroll", "Stroll", 3.5),
        JoystickSpeedPreset("hatch", "Hatch", 9.5),
        JoystickSpeedPreset("scooter", "Scooter", 25.0),
        JoystickSpeedPreset("city", "City", 40.0),
        JoystickSpeedPreset("highway", "Highway", 110.0),
    )

    fun clampKmh(kmh: Double): Double {
        if (!kmh.isFinite()) return 5.0
        val clamped = kmh.coerceIn(MIN_KMH, MAX_KMH)
        return (clamped * 10.0).roundToInt() / 10.0
    }

    fun cleanLabel(label: String): String =
        label.trim().replace(Regex("\\s+"), " ").take(MAX_LABEL_LENGTH).ifEmpty { "Custom" }

    fun sanitize(presets: List<JoystickSpeedPreset>): List<JoystickSpeedPreset> {
        if (presets.isEmpty()) return DEFAULTS
        val usedIds = HashSet<String>()
        val cleaned = ArrayList<JoystickSpeedPreset>(presets.size.coerceAtMost(MAX_PRESETS))
        for ((index, raw) in presets.withIndex()) {
            if (cleaned.size >= MAX_PRESETS) break
            val baseId = raw.id.trim().take(40).ifEmpty { "preset_${index + 1}" }
            var id = baseId
            var suffix = 2
            while (!usedIds.add(id)) {
                id = "${baseId}_$suffix"
                suffix++
            }
            cleaned += JoystickSpeedPreset(
                id = id,
                label = cleanLabel(raw.label),
                kmh = clampKmh(raw.kmh),
            )
        }
        return if (cleaned.size < MIN_PRESETS) DEFAULTS else cleaned
    }

    fun isDefault(presets: List<JoystickSpeedPreset>): Boolean {
        val normalized = sanitize(presets)
        if (normalized.size != DEFAULTS.size) return false
        return normalized.indices.all { i ->
            normalized[i].label == DEFAULTS[i].label && abs(normalized[i].kmh - DEFAULTS[i].kmh) < 0.05
        }
    }

    /** Returns the preset matching [kmh], or null when dialed to a custom intermediate speed. */
    fun activePreset(kmh: Double, presets: List<JoystickSpeedPreset>): JoystickSpeedPreset? {
        if (!kmh.isFinite() || presets.isEmpty()) return null
        return presets
            .minByOrNull { abs(it.kmh - kmh) }
            ?.takeIf { abs(it.kmh - kmh) <= ACTIVE_MATCH_TOLERANCE_KMH }
    }

    /**
     * Nudges [kmh] up (`delta > 0`) or down (`delta < 0`) by an adaptive unit-aware step:
     * - Metric: 0.5 km/h up to 15, 1 km/h up to 50, 5 km/h above 50.
     * - Imperial: 0.5 mph up to 10, 1 mph up to 30, 5 mph above 30.
     *
     * Stepping up then back down across zone boundaries is exact and reversible.
     */
    fun nudge(kmh: Double, delta: Int, units: Units): Double {
        val currentKmh = clampKmh(kmh)
        if (delta == 0) return currentKmh
        val steps = abs(delta.coerceIn(-500, 500))
        val up = delta > 0
        var display = toDisplaySpeed(currentKmh, units)
        for (i in 0 until steps) {
            val next = stepDisplayOnce(display, up, units)
            if (next == display) break
            display = next
        }
        return when (units) {
            Units.METRIC -> clampKmh(display)
            Units.IMPERIAL -> clampKmh(display * KM_PER_MILE)
        }
    }

    fun toSlider(kmh: Double): Float {
        val normalized = ((clampKmh(kmh) - MIN_KMH) / (MAX_KMH - MIN_KMH)).coerceIn(0.0, 1.0)
        return normalized.pow(1.0 / SLIDER_EXPONENT).toFloat()
    }

    fun fromSlider(t: Float, units: Units = Units.METRIC): Double {
        val clampedT = if (t.isFinite()) t.coerceIn(0f, 1f).toDouble() else 0.0
        val rawKmh = MIN_KMH + (MAX_KMH - MIN_KMH) * clampedT.pow(SLIDER_EXPONENT)
        return when (units) {
            Units.METRIC -> clampKmh(quantizeDisplay(rawKmh, Units.METRIC))
            Units.IMPERIAL -> {
                val rawMph = rawKmh / KM_PER_MILE
                val quantizedMph = quantizeDisplay(rawMph, Units.IMPERIAL)
                clampKmh(quantizedMph * KM_PER_MILE)
            }
        }
    }

    fun minDisplaySpeed(units: Units): Double = when (units) {
        Units.METRIC -> MIN_KMH
        Units.IMPERIAL -> 0.5
    }

    fun maxDisplaySpeed(units: Units): Double = when (units) {
        Units.METRIC -> MAX_KMH
        Units.IMPERIAL -> 124.0
    }

    fun toDisplaySpeed(kmh: Double, units: Units): Double {
        val clamped = clampKmh(kmh)
        return when (units) {
            Units.METRIC -> clamped
            Units.IMPERIAL -> ((clamped / KM_PER_MILE) * 10.0).roundToInt() / 10.0
        }
    }

    fun parseDisplaySpeedToKmh(raw: String, units: Units): Double? {
        val value = raw.trim().replace(',', '.').toDoubleOrNull() ?: return null
        if (!value.isFinite()) return null
        val min = minDisplaySpeed(units)
        val max = maxDisplaySpeed(units)
        if (value < min - 1e-6 || value > max + 1e-6) return null
        val kmh = when (units) {
            Units.METRIC -> value
            Units.IMPERIAL -> value * KM_PER_MILE
        }
        return clampKmh(kmh)
    }

    fun addPreset(
        presets: List<JoystickSpeedPreset>,
        label: String,
        kmh: Double,
        id: String,
    ): List<JoystickSpeedPreset> {
        val current = sanitize(presets)
        if (current.size >= MAX_PRESETS) return current
        val next = JoystickSpeedPreset(
            id = id.trim().ifEmpty { "custom_${current.size + 1}" },
            label = cleanLabel(label),
            kmh = clampKmh(kmh),
        )
        return sanitize(current + next)
    }

    fun updatePreset(
        presets: List<JoystickSpeedPreset>,
        id: String,
        label: String,
        kmh: Double,
    ): List<JoystickSpeedPreset> {
        val current = sanitize(presets)
        val updated = current.map {
            if (it.id == id) it.copy(label = cleanLabel(label), kmh = clampKmh(kmh)) else it
        }
        return sanitize(updated)
    }

    fun removePreset(presets: List<JoystickSpeedPreset>, id: String): List<JoystickSpeedPreset> {
        val current = sanitize(presets)
        if (current.size <= MIN_PRESETS) return current
        val remaining = current.filterNot { it.id == id }
        return if (remaining.size < MIN_PRESETS) current else remaining
    }

    fun movePreset(
        presets: List<JoystickSpeedPreset>,
        fromIndex: Int,
        toIndex: Int,
    ): List<JoystickSpeedPreset> {
        val current = sanitize(presets)
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return current
        val mutable = current.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    /** Suggestions whose speed is not already covered by [presets]. */
    fun availableSuggestions(presets: List<JoystickSpeedPreset>): List<JoystickSpeedPreset> =
        QUICK_SUGGESTIONS.filter { suggestion ->
            presets.none { abs(it.kmh - suggestion.kmh) <= ACTIVE_MATCH_TOLERANCE_KMH }
        }

    private fun stepDisplayOnce(current: Double, up: Boolean, units: Units): Double {
        val min = minDisplaySpeed(units)
        val max = maxDisplaySpeed(units)
        val fineCutoff = if (units == Units.METRIC) 15.0 else 10.0
        val midCutoff = if (units == Units.METRIC) 50.0 else 30.0
        val eps = 1e-4

        if (up) {
            if (current >= max - eps) return max
            val step = when {
                current < fineCutoff - eps -> 0.5
                current < midCutoff - eps -> 1.0
                else -> 5.0
            }
            val next = (floor((current + eps) / step) + 1.0) * step
            return next.coerceAtMost(max)
        } else {
            if (current <= min + eps) return min
            val step = when {
                current <= fineCutoff + eps -> 0.5
                current <= midCutoff + eps -> 1.0
                else -> 5.0
            }
            val next = (ceil((current - eps) / step) - 1.0) * step
            return next.coerceAtLeast(min)
        }
    }

    private fun quantizeDisplay(value: Double, units: Units): Double {
        val min = minDisplaySpeed(units)
        val max = maxDisplaySpeed(units)
        val fineCutoff = if (units == Units.METRIC) 15.0 else 10.0
        val midCutoff = if (units == Units.METRIC) 50.0 else 30.0
        val clamped = value.coerceIn(min, max)
        val step = when {
            clamped <= fineCutoff -> 0.5
            clamped <= midCutoff -> 1.0
            else -> 5.0
        }
        return ((clamped / step).roundToInt() * step).coerceIn(min, max)
    }
}

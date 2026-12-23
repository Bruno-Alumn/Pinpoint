package io.github.brunoalumn.pinpoint.core

import java.util.Random
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The small wander a real receiver shows while standing still. The offset follows a
 * mean-reverting random walk, so consecutive fixes are correlated instead of scattering.
 */
class LocationFuzz(private val random: Random = Random()) {
    private var east = 0.0
    private var north = 0.0
    private var accuracyWave = 0.0
    private var altitudeWave = 0.0

    /** Current distance from the true position, in metres. */
    val offsetMeters: Double get() = hypot(east, north)

    fun advance(dtSeconds: Double) {
        val keep = exp(-dtSeconds.coerceAtLeast(0.0) / CORRELATION_S)
        val kick = sqrt(1 - keep * keep)
        east = east * keep + SIGMA_M * kick * random.nextGaussian()
        north = north * keep + SIGMA_M * kick * random.nextGaussian()
        val r = hypot(east, north)
        if (r > MAX_OFFSET_M) {
            east *= MAX_OFFSET_M / r
            north *= MAX_OFFSET_M / r
        }
        accuracyWave = (accuracyWave * keep + kick * random.nextGaussian()).coerceIn(-2.0, 2.0)
        altitudeWave = (altitudeWave * keep + kick * random.nextGaussian()).coerceIn(-2.0, 2.0)
    }

    fun position(from: LatLng): LatLng =
        JoystickPhysics.offset(from, Math.toDegrees(atan2(east, north)), offsetMeters)

    /** Within 12 percent of [base], and always inside the range Pinpoint lets you set. */
    fun accuracy(base: Double): Double = clampAccuracy(base * (1 + 0.06 * accuracyWave))

    fun altitude(base: Double): Double = clampAltitude(base + 0.4 * altitudeWave)

    /** Within 4 percent of [base]. Standing still stays exactly still. */
    fun speed(base: Double): Double = base * (1 + 0.02 * altitudeWave)

    companion object {
        const val MAX_OFFSET_M = 1.5
        private const val SIGMA_M = 0.6
        private const val CORRELATION_S = 8.0

        const val MIN_ACCURACY_M = 1.0
        const val MAX_ACCURACY_M = 100.0
        const val MIN_ALTITUDE_M = -500.0
        const val MAX_ALTITUDE_M = 20_000.0

        fun clampAccuracy(m: Double) = if (m.isNaN()) 5.0 else m.coerceIn(MIN_ACCURACY_M, MAX_ACCURACY_M)
        fun clampAltitude(m: Double) = if (m.isNaN()) 0.0 else m.coerceIn(MIN_ALTITUDE_M, MAX_ALTITUDE_M)
    }
}

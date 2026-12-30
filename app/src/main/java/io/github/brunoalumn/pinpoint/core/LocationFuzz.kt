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
    private var speedWave = 0.0

    // Indoors the signal bounces: the error grows, and changes slowly.
    private var driftEast = 0.0
    private var driftNorth = 0.0
    private var roof = 0.0

    /** Current distance from the true position, in metres. */
    val offsetMeters: Double get() = hypot(east + roof * driftEast, north + roof * driftNorth)

    fun advance(dtSeconds: Double, indoors: Boolean = false) {
        if (!dtSeconds.isFinite() || dtSeconds <= 0.0) return
        val dt = dtSeconds
        val keep = exp(-dt / CORRELATION_S)
        val kick = sqrt((1.0 - keep * keep).coerceAtLeast(0.0))
        east = east * keep + SIGMA_M * kick * random.nextGaussian()
        north = north * keep + SIGMA_M * kick * random.nextGaussian()
        val r = hypot(east, north)
        if (r > MAX_OFFSET_M) {
            east *= MAX_OFFSET_M / r
            north *= MAX_OFFSET_M / r
        }
        val hold = exp(-dt / DRIFT_CORRELATION_S)
        val push = DRIFT_SIGMA_M * sqrt((1.0 - hold * hold).coerceAtLeast(0.0))
        driftEast = (driftEast * hold + push * random.nextGaussian()).coerceIn(-DRIFT_MAX_M, DRIFT_MAX_M)
        driftNorth = (driftNorth * hold + push * random.nextGaussian()).coerceIn(-DRIFT_MAX_M, DRIFT_MAX_M)
        roof += ((if (indoors) 1.0 else 0.0) - roof) * (1 - exp(-dt / 6))
        accuracyWave = (accuracyWave * keep + kick * random.nextGaussian()).coerceIn(-2.0, 2.0)
        val altKeep = exp(-dt / ALTITUDE_CORRELATION_S)
        val altKick = sqrt((1.0 - altKeep * altKeep).coerceAtLeast(0.0))
        altitudeWave = (altitudeWave * altKeep + altKick * random.nextGaussian()).coerceIn(-2.0, 2.0)
        speedWave = (speedWave * keep + kick * random.nextGaussian()).coerceIn(-2.0, 2.0)
    }

    fun position(from: LatLng): LatLng =
        JoystickPhysics.offset(from, Math.toDegrees(atan2(east + roof * driftEast, north + roof * driftNorth)), offsetMeters)

    /** Within 12 percent of [base] outdoors, about three times that indoors, and always inside the range Pinpoint lets you set. */
    fun accuracy(base: Double): Double = clampAccuracy(base * (1 + roof * (1.8 + 0.4 * accuracyWave)) * (1 + 0.06 * accuracyWave))

    /** Smooth vertical drift: within 0.8 m outdoors, widening gently to ~1.8 m indoors. */
    fun altitude(base: Double): Double = clampAltitude(base + (0.4 + 0.5 * roof) * altitudeWave)

    /** Within 4 percent of [base]. Standing still stays exactly still. */
    fun speed(base: Double): Double = if (!base.isFinite() || base <= 0.0) 0.0 else base * (1 + 0.02 * speedWave)

    companion object {
        const val MAX_OFFSET_M = 1.5
        private const val SIGMA_M = 0.6
        private const val CORRELATION_S = 8.0
        private const val ALTITUDE_CORRELATION_S = 25.0
        private const val DRIFT_SIGMA_M = 2.6
        private const val DRIFT_MAX_M = 6.0
        private const val DRIFT_CORRELATION_S = 50.0

        const val MIN_ACCURACY_M = 1.0
        const val MAX_ACCURACY_M = 100.0
        const val MIN_ALTITUDE_M = -500.0
        const val MAX_ALTITUDE_M = 20_000.0

        fun clampAccuracy(m: Double) = if (!m.isFinite()) 5.0 else m.coerceIn(MIN_ACCURACY_M, MAX_ACCURACY_M)
        fun clampAltitude(m: Double) = if (!m.isFinite()) 0.0 else m.coerceIn(MIN_ALTITUDE_M, MAX_ALTITUDE_M)
    }
}

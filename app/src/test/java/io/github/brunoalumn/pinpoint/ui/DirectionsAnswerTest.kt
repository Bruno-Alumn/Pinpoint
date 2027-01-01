package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import io.github.brunoalumn.pinpoint.net.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DirectionsAnswerTest {
    private fun leaving(at: Long?): Suggestion {
        val line = listOf(RoutePoint(48.85, 2.29), RoutePoint(48.86, 2.30))
        val trip = TripBuilder().apply { road(TravelMode.DRIVE, line, listOf(10.0), emptySet()) }.build()!!
        return Suggestion(DirectionsMode.TRANSIT, trip, startsAt = at)
    }

    @Test
    fun aBusyServerIsNotBlamedOnTheConnection() {
        for (code in listOf(429, 500, 502, 503, 504)) assertEquals(DirectionsState.Busy, failedDirections(HttpStatusException(code)))
        assertEquals(DirectionsState.Offline, failedDirections(HttpStatusException(404)))
        assertEquals(DirectionsState.Offline, failedDirections(IOException("offline")))
    }

    @Test
    fun aJourneyHasLeftOnceItsMinuteIsOver() {
        val at = 1_800_000_000_000
        assertFalse(leaving(at).hasLeft(at - 1))
        assertFalse(leaving(at).hasLeft(at + 59_999))
        assertTrue(leaving(at).hasLeft(at + 60_000))
        assertFalse(leaving(null).hasLeft(Long.MAX_VALUE))
    }

    @Test
    fun openingDirectionsAgainOnlyAsksForWhatIsOutdated() {
        val now = 1_800_000_000_000
        assertTrue(DirectionsState.Offline.isOutdated(now))
        assertTrue(DirectionsState.Busy.isOutdated(now))
        assertTrue(DirectionsState.Found(listOf(leaving(now - 60_000), leaving(now + 60_000))).isOutdated(now))
        assertFalse(DirectionsState.Found(listOf(leaving(now), leaving(now + 60_000))).isOutdated(now))
        // Roads do not run to a timetable.
        assertFalse(DirectionsState.Found(listOf(leaving(null))).isOutdated(now))
        assertFalse(DirectionsState.Found(emptyList()).isOutdated(now))
        assertFalse(DirectionsState.Idle.isOutdated(now))
        assertFalse(DirectionsState.Loading.isOutdated(now))
    }

    @Test
    fun reopeningDirectionsAsksAfterRestartAndOnEmptyTimetablesOnly() {
        val now = 1_800_000_000_000
        for (mode in DirectionsMode.entries) {
            assertTrue(DirectionsState.Idle.asksOnOpen(mode, now))
            assertFalse(DirectionsState.Loading.asksOnOpen(mode, now))
            assertTrue(DirectionsState.Offline.asksOnOpen(mode, now))
            assertTrue(DirectionsState.Busy.asksOnOpen(mode, now))
            assertFalse(DirectionsState.Found(listOf(leaving(null))).asksOnOpen(mode, now))
        }
        assertTrue(DirectionsState.Found(emptyList()).asksOnOpen(DirectionsMode.TRANSIT, now))
        assertFalse(DirectionsState.Found(emptyList()).asksOnOpen(DirectionsMode.WALK, now))
        assertFalse(DirectionsState.Found(emptyList()).asksOnOpen(DirectionsMode.CYCLE, now))
        assertFalse(DirectionsState.Found(emptyList()).asksOnOpen(DirectionsMode.DRIVE, now))
        // A departed journey further down the list still triggers a fresh lookup.
        assertTrue(
            DirectionsState.Found(listOf(leaving(now + 60_000), leaving(now - 60_000)))
                .asksOnOpen(DirectionsMode.TRANSIT, now),
        )
        assertFalse(
            DirectionsState.Found(listOf(leaving(now), leaving(now + 60_000)))
                .asksOnOpen(DirectionsMode.TRANSIT, now),
        )
    }

    @Test
    fun failedDirectionsDistinguishesBusyBoundariesFromOffline() {
        assertEquals(DirectionsState.Offline, failedDirections(HttpStatusException(428)))
        assertEquals(DirectionsState.Busy, failedDirections(HttpStatusException(429)))
        assertEquals(DirectionsState.Offline, failedDirections(HttpStatusException(499)))
        assertEquals(DirectionsState.Busy, failedDirections(HttpStatusException(500)))
        assertEquals(DirectionsState.Busy, failedDirections(HttpStatusException(599)))
    }
}

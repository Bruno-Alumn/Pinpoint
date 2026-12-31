package io.github.brunoalumn.pinpoint.data

import androidx.lifecycle.SavedStateHandle
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.ui.SavedUiState
import io.github.brunoalumn.pinpoint.ui.UiStateBundle
import io.github.brunoalumn.pinpoint.ui.toDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DraftTrackFileTest {
    @get:Rule val folder = TemporaryFolder()

    private val track = List(10_000) { RoutePoint(48.0 + it * 1e-5, 2.0 + it * 1e-5, ele = 30.0 + it % 50) }
    private val stop = RoutePoint(48.2, 2.2, name = "Café")
    private val route = SavedRoute(
        id = "", name = "River loop", stops = listOf(stop), track = track, path = track + stop,
        snap = true, loop = LoopMode.PING_PONG, speedKmh = 7.5, linger = true,
    )

    private fun file() = File(folder.root, "drafts/draft-track.json")

    @Test
    fun `long track with added stops survives a new process`() {
        assertTrue(DraftTrackFile(file()).save("a", route))
        assertEquals(false, DraftTrackFile(file()).load("a")?.snapped)
        DraftTrackFile(file()).save("a", route, snapped = true)
        assertEquals(true, DraftTrackFile(file()).load("a")?.snapped)
        val restored = DraftTrackFile(file()).load("a")?.route
        assertEquals(route, restored)

        val draft = requireNotNull(restored).toDraft()
        assertEquals(route.path, draft.path)
        assertEquals(route.stops, draft.stops)
        assertEquals("River loop", draft.name)
        assertEquals(route, draft.toRoute("River loop"))
    }

    @Test
    fun `a file from another session is not restored`() {
        val drafts = DraftTrackFile(file())
        drafts.save("a", route)
        assertNull(drafts.load("b"))
        drafts.save("b", route.copy(name = "Newer"))
        assertNull(drafts.load("a"))
        assertEquals("Newer", drafts.load("b")?.route?.name)
    }

    @Test
    fun `damaged missing and cleared files restore nothing`() {
        val drafts = DraftTrackFile(file())
        assertNull(drafts.load("a"))
        drafts.save("a", route)
        file().writeText(file().readText().dropLast(200))
        assertNull(drafts.load("a"))
        drafts.save("a", route.copy(path = listOf(RoutePoint(91.0, 0.0), stop)))
        assertNull(drafts.load("a"))
        drafts.save("a", route)
        drafts.clear()
        assertNull(drafts.load("a"))
    }

    @Test
    fun `a failed write leaves no partial file`() {
        val blocked = File(folder.newFile("blocked"), "draft.json")
        assertFalse(DraftTrackFile(blocked).save("a", route))
        assertFalse(DraftTrackFile(file()).save("a", route.copy(speedKmh = Double.NaN)))
        assertFalse(File(file().path + ".tmp").exists())
    }

    @Test
    fun `saved state carries only the token`() {
        val handle = SavedStateHandle()
        UiStateBundle.save(handle, SavedUiState(draftHasTrack = true, draftTrackToken = "a"))
        assertEquals("a", UiStateBundle.restore(handle)?.draftTrackToken)
        UiStateBundle.save(handle, SavedUiState())
        assertNull(UiStateBundle.restore(handle)?.draftTrackToken)
    }

    @Test
    fun `a drawn route of many stops survives a new process`() {
        val many = List(70) { RoutePoint(48.0 + it * 0.01, 2.0) }
        val drawn = SavedRoute(id = "r", name = "Tour", stops = many, path = many)
        DraftTrackFile(file()).save("a", drawn)
        assertEquals(drawn, DraftTrackFile(file()).load("a")?.route)
    }
}

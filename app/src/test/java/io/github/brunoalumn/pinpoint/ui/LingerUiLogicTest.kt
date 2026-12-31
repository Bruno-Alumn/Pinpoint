package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.BuildingLookupState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LingerUiLogicTest {

    private fun summary(config: LingerConfig, lookup: BuildingLookupState = BuildingLookupState.IDLE, inside: Boolean = false, preview: Double? = null) =
        LingerUiLogic.collapsedSummary(config, lookup, inside, preview, Units.METRIC)

    @Test
    fun summarySaysWhereToStayAndHowFastInPlainWords() {
        val area = LingerConfig(mode = LingerMode.AREA, radiusM = 100.0, pace = LingerPace.NATURAL)
        assertEquals("Stays within 100 m  ·  Natural pace", summary(area))
        // Dragging the slider shows the new radius before it is saved.
        assertEquals("Stays within 500 m  ·  Natural pace", summary(area, preview = 500.0))
        val building = LingerConfig(mode = LingerMode.BUILDING, pace = LingerPace.CALM)
        assertEquals("Stays inside  ·  Calm pace", summary(building, BuildingLookupState.FOUND, inside = true))
        assertEquals("Looking for the building", summary(building, BuildingLookupState.SEARCHING))
        assertEquals("No connection  ·  Try an area", summary(building, BuildingLookupState.OFFLINE))
        assertEquals("No building here  ·  Try an area", summary(building, BuildingLookupState.NOT_FOUND))
    }

    @Test
    fun buildingFallbackBannerAppearsOnlyForOfflineOrNotFoundWithoutOutline() {
        val building = LingerConfig(mode = LingerMode.BUILDING)
        val area = LingerConfig(mode = LingerMode.AREA, radiusM = 200.0)

        val offlineBanner = requireNotNull(
            LingerUiLogic.buildingFallbackBanner(building, BuildingLookupState.OFFLINE, hasBuilding = false),
        )
        assertTrue(offlineBanner.first.contains("connection"))
        assertTrue(offlineBanner.second.contains("area"))

        val notFoundBanner = requireNotNull(
            LingerUiLogic.buildingFallbackBanner(building, BuildingLookupState.NOT_FOUND, hasBuilding = false),
        )
        assertTrue(notFoundBanner.first.contains("No building", ignoreCase = true))

        // Hidden when a building outline is present, while searching, or when already in Area mode.
        assertNull(LingerUiLogic.buildingFallbackBanner(building, BuildingLookupState.FOUND, hasBuilding = true))
        assertNull(LingerUiLogic.buildingFallbackBanner(building, BuildingLookupState.OFFLINE, hasBuilding = true))
        assertNull(LingerUiLogic.buildingFallbackBanner(building, BuildingLookupState.SEARCHING, hasBuilding = false))
        assertNull(LingerUiLogic.buildingFallbackBanner(area, BuildingLookupState.OFFLINE, hasBuilding = false))
        assertNull(LingerUiLogic.buildingFallbackBanner(area, BuildingLookupState.NOT_FOUND, hasBuilding = false))
    }

    @Test
    fun radiusChipToneMatchesLiveDockVsSettingsContext() {
        assertEquals(RadiusChipTone.SIMULATED, LingerUiLogic.radiusChipTone(isLiveDock = true, paused = false))
        assertEquals(RadiusChipTone.PAUSED, LingerUiLogic.radiusChipTone(isLiveDock = true, paused = true))
        assertEquals(RadiusChipTone.PRIMARY, LingerUiLogic.radiusChipTone(isLiveDock = false, paused = false))
        assertEquals(RadiusChipTone.PRIMARY, LingerUiLogic.radiusChipTone(isLiveDock = false, paused = true))
    }

    @Test
    fun reconcileMapFavoriteTagClearsStaleTagAfterRestoreAndPreservesValidTag() {
        val favorites = listOf(
            Place("1", "Home", LatLng(40.4, -3.7), tags = listOf("Home")),
            Place("2", "Cafe", LatLng(40.5, -3.6), tags = listOf("Food")),
        )
        assertEquals("Home", reconcileMapFavoriteTag(favorites, "Home"))
        assertNull(reconcileMapFavoriteTag(favorites, "Work"))
        assertNull(reconcileMapFavoriteTag(emptyList(), "Home"))
        assertNull(reconcileMapFavoriteTag(favorites, null))
    }
}

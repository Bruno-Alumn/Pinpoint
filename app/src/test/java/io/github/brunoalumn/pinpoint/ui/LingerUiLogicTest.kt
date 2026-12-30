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

    @Test
    fun areaSummaryReflectsPreviewRadiusPaceAndReturningState() {
        val area = LingerConfig(mode = LingerMode.AREA, radiusM = 100.0, pace = LingerPace.NATURAL)
        assertEquals(
            "Area  ·  100 m  ·  Natural",
            LingerUiLogic.collapsedSummary(
                config = area,
                buildingLookup = BuildingLookupState.IDLE,
                hasBuilding = false,
                returning = false,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
        // Live drag preview overrides the displayed radius without changing persisted config.
        assertEquals(
            "Area  ·  500 m  ·  Natural",
            LingerUiLogic.collapsedSummary(
                config = area,
                buildingLookup = BuildingLookupState.IDLE,
                hasBuilding = false,
                returning = false,
                previewRadiusM = 500.0,
                units = Units.METRIC,
            ),
        )
        // Returning after shrinking the zone replaces pace with a clear returning cue.
        assertEquals(
            "Area  ·  100 m  ·  Returning",
            LingerUiLogic.collapsedSummary(
                config = area,
                buildingLookup = BuildingLookupState.IDLE,
                hasBuilding = false,
                returning = true,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
    }

    @Test
    fun buildingSummaryDistinguishesSearchingFoundOfflineNotFoundAndReturning() {
        val building = LingerConfig(mode = LingerMode.BUILDING, pace = LingerPace.CALM)

        assertEquals(
            "Building  ·  Finding outline…",
            LingerUiLogic.collapsedSummary(
                config = building,
                buildingLookup = BuildingLookupState.SEARCHING,
                hasBuilding = false,
                returning = false,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
        assertEquals(
            "Building  ·  Calm",
            LingerUiLogic.collapsedSummary(
                config = building,
                buildingLookup = BuildingLookupState.FOUND,
                hasBuilding = true,
                returning = false,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
        assertEquals(
            "Building  ·  Returning inside",
            LingerUiLogic.collapsedSummary(
                config = building,
                buildingLookup = BuildingLookupState.FOUND,
                hasBuilding = true,
                returning = true,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
        assertEquals(
            "Offline  ·  Switch to Area",
            LingerUiLogic.collapsedSummary(
                config = building,
                buildingLookup = BuildingLookupState.OFFLINE,
                hasBuilding = false,
                returning = false,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
        assertEquals(
            "No building  ·  Switch to Area",
            LingerUiLogic.collapsedSummary(
                config = building,
                buildingLookup = BuildingLookupState.NOT_FOUND,
                hasBuilding = false,
                returning = false,
                previewRadiusM = null,
                units = Units.METRIC,
            ),
        )
    }

    @Test
    fun buildingFallbackBannerAppearsOnlyForOfflineOrNotFoundWithoutOutline() {
        val building = LingerConfig(mode = LingerMode.BUILDING)
        val area = LingerConfig(mode = LingerMode.AREA, radiusM = 200.0)

        val offlineBanner = requireNotNull(
            LingerUiLogic.buildingFallbackBanner(building, BuildingLookupState.OFFLINE, hasBuilding = false),
        )
        assertTrue(offlineBanner.first.contains("Offline", ignoreCase = true))
        assertTrue(offlineBanner.second.contains("offline", ignoreCase = true))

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

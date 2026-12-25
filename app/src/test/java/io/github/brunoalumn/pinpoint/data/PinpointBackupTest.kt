package io.github.brunoalumn.pinpoint.data

import io.github.brunoalumn.pinpoint.auto.AtEnd
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.core.Halt
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.ui.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.time.ZoneOffset
import java.util.Locale

class PinpointBackupTest {
    @get:Rule val folder = TemporaryFolder()

    private val madrid = LatLng(40.4168, -3.7038)
    private val paris = LatLng(48.8566, 2.3522)
    private val tokyo = LatLng(35.6762, 139.6503)

    private fun sampleRoute(id: String = "r1", name: String = "Commute", from: LatLng = madrid, to: LatLng = paris): SavedRoute {
        val path = listOf(RoutePoint(from.lat, from.lng, ele = 650.0, name = "Start"), RoutePoint(to.lat, to.lng, ele = 35.0, name = "End"))
        val trip = Trip(
            legs = listOf(TripLeg(mode = TravelMode.DRIVE, from = 0, to = 1, seconds = 120.0)),
            limits = listOf(14.0),
            halts = listOf(Halt(at = 1, seconds = 5.0)),
        )
        return SavedRoute(
            id = id,
            name = name,
            stops = path,
            path = path,
            snap = true,
            profile = TravelProfile.CAR,
            loop = LoopMode.ONCE,
            speedKmh = 60.0,
            savedAt = 2_000L,
            trip = trip,
            realistic = true,
            linger = true,
        )
    }

    private fun sampleRoutine(id: String = "rt1", name: String = "Workday"): Routine = Routine(
        id = id,
        name = name,
        steps = listOf(
            Step(place = Place("p1", "Home", madrid, tags = listOf("Home")), by = Travel.TELEPORT, linger = true, until = 8 * 60 + 30),
            Step(place = Place("p2", "Office", paris, tags = listOf("Work")), by = Travel.TRANSIT, linger = true, minutes = 480),
        ),
        atEnd = AtEnd.STAY,
        schedule = Schedule(minute = 8 * 60, days = setOf(1, 2, 3, 4, 5), on = true),
    )

    @Test fun `full backup round-trips favorites routes routines and settings`() {
        val library = Library(
            favorites = listOf(Place("f1", "Sol", madrid, 1_000L, listOf("Home", "Travel"))),
            routes = listOf(sampleRoute()),
            history = listOf(HistoryEntry("h1", "Transient", tokyo, 9_000L)),
            routines = listOf(sampleRoutine()),
        )
        val settings = Settings(
            theme = ThemeMode.DARK,
            layer = MapLayer.SATELLITE,
            units = Units.IMPERIAL,
            accuracyM = 12.0,
            autoAltitude = false,
            altitudeM = 125.0,
            jitter = false,
            stillIntervalMs = 2000L,
            movingIntervalMs = 200L,
            commands = true,
            autoCheckUpdates = false,
            mapCacheLimitMb = 250,
            joystickPresets = listOf(
                JoystickSpeedPreset("stroll", "Stroll", 3.5),
                JoystickSpeedPreset("hatch", "Hatch", 9.5),
                JoystickSpeedPreset("highway", "Highway", 110.0),
            ),
            showFavoritesOnMap = false,
        )

        val doc = PinpointBackup.create(library, settings, appVersion = "1.7.0", exportedAt = 1_766_620_800_000L)
        val json = PinpointBackup.encode(doc)
        assertTrue(json.contains("\"format\": \"pinpoint-backup\""))
        assertTrue(json.contains("\"version\": 1"))
        // Ephemeral history is intentionally excluded from portable backups.
        assertFalse(json.contains("Transient"))

        val parsed = PinpointBackup.parse(ByteArrayInputStream(json.toByteArray()))
        assertEquals("1.7.0", parsed.appVersion)
        assertEquals(1_766_620_800_000L, parsed.exportedAt)
        assertEquals(library.favorites, parsed.favorites)
        assertEquals(library.routes, parsed.routes)
        assertEquals(library.routines, parsed.routines)
        assertEquals(settings, parsed.settings)
    }

    @Test fun `selective export omits unchecked categories`() {
        val library = Library(
            favorites = listOf(Place("f1", "Sol", madrid, 1_000L)),
            routes = listOf(sampleRoute()),
            routines = listOf(sampleRoutine()),
        )
        val doc = PinpointBackup.create(
            library = library,
            settings = Settings(units = Units.IMPERIAL),
            appVersion = "1.7.0",
            selection = BackupSelection(favorites = true, routes = false, routines = false, settings = false),
        )
        val parsed = PinpointBackup.parse(PinpointBackup.encode(doc))
        assertEquals(1, parsed.favorites.size)
        assertTrue(parsed.routes.isEmpty())
        assertTrue(parsed.routines.isEmpty())
        assertNull(parsed.settings)
        assertEquals("1 favorite", PinpointBackup.documentSummary(parsed))
    }

    @Test fun `invalid wrong-format future-version empty and oversized files are rejected`() {
        fun expectError(raw: String, expectedFragment: String) {
            try {
                PinpointBackup.parse(raw)
                fail("Expected BackupException containing '$expectedFragment'")
            } catch (e: BackupException) {
                assertTrue("Got '${e.message}'", e.message.orEmpty().contains(expectedFragment, ignoreCase = true))
            }
        }

        expectError("not json at all", "not a valid Pinpoint backup")
        expectError("{}", "not a Pinpoint backup")
        expectError("""{"format":"other","version":1}""", "not a Pinpoint backup")
        expectError("""{"format":"pinpoint-backup","version":0}""", "not a valid Pinpoint backup")
        expectError("""{"format":"pinpoint-backup","version":99}""", "newer version")
        expectError("""{"format":"pinpoint-backup","version":1}""", "nothing to restore")

        val tooLarge = ByteArray(PinpointBackup.MAX_BYTES + 16) { ' '.code.toByte() }
        try {
            PinpointBackup.parse(ByteArrayInputStream(tooLarge))
            fail("Expected size guard to reject > 10 MB stream")
        } catch (e: BackupException) {
            assertTrue(e.message.orEmpty().contains("10 MB"))
        }
    }

    @Test fun `parse sanitizes malformed coordinates trips schedules and settings`() {
        val raw = """
        {
          "format": "pinpoint-backup",
          "version": 1,
          "favorites": [
            {"id":"a","name":"  Home   Spot ","at":{"lat":40.4168,"lng":-3.7038},"tags":["#Home","home","Work"]},
            {"id":"dup","name":"Same Spot","at":{"lat":40.4168001,"lng":-3.7038},"tags":["Travel"]},
            {"id":"bad","name":"Impossible","at":{"lat":999.0,"lng":0.0}}
          ],
          "routes": [
            {"id":"short","name":"Too Short","path":[{"lat":40.0,"lng":-3.0}]},
            {
              "id":"ok",
              "name":"Valid Route",
              "path":[{"lat":40.4168,"lng":-3.7038,"ele":999999.0},{"lat":48.8566,"lng":2.3522}],
              "speedKmh":999.0,
              "trip":{"legs":[{"mode":"DRIVE","from":0,"to":5}],"limits":[10.0]}
            }
          ],
          "routines": [
            {"id":"empty","name":"Empty","steps":[]},
            {
              "id":"validRt",
              "name":"",
              "steps":[{"place":{"id":"p1","name":"Sol","at":{"lat":40.4168,"lng":-3.7038}},"minutes":-10,"until":1500}],
              "schedule":{"minute":-60,"days":[0,1,6,9],"on":true}
            }
          ],
          "settings": {
            "accuracyM": 500.0,
            "altitudeM": -99999.0,
            "stillIntervalMs": 2300,
            "movingIntervalMs": 150,
            "joystickPresets": [
              {"id": "", "label": "  ", "kmh": -5.0},
              {"id": "hw", "label": "Highway", "kmh": 999.0}
            ]
          }
        }
        """.trimIndent()

        val doc = PinpointBackup.parse(raw)
        // Bad favorite dropped, proximity duplicate merged with unioned tags.
        assertEquals(1, doc.favorites.size)
        assertEquals("Home Spot", doc.favorites[0].name)
        assertEquals(listOf("Home", "Work", "Travel"), doc.favorites[0].tags)

        // Short route dropped, valid route speed clamped and mismatched trip stripped.
        assertEquals(1, doc.routes.size)
        assertEquals(200.0, doc.routes[0].speedKmh, 0.0)
        assertEquals(20_000.0, doc.routes[0].path[0].ele!!, 0.0)
        assertNull(doc.routes[0].trip)

        // Empty routine dropped, valid routine sanitized & named from step.
        assertEquals(1, doc.routines.size)
        assertEquals("Sol", doc.routines[0].name)
        assertEquals(0, doc.routines[0].steps[0].minutes)
        assertEquals(60, doc.routines[0].steps[0].until)
        assertEquals(23 * 60, doc.routines[0].schedule?.minute)
        assertEquals(setOf(1, 6), doc.routines[0].schedule?.days)

        // Settings clamped to valid UI ranges.
        val s = doc.settings!!
        assertEquals(100.0, s.accuracyM, 0.0)
        assertEquals(-500.0, s.altitudeM, 0.0)
        assertEquals(2000L, s.stillIntervalMs)
        assertEquals(200L, s.movingIntervalMs)
        assertEquals(2, s.joystickPresets.size)
        assertEquals("Custom", s.joystickPresets[0].label)
        assertEquals(0.5, s.joystickPresets[0].kmh, 0.0)
        assertEquals(200.0, s.joystickPresets[1].kmh, 0.0)
    }

    @Test fun `merge mode adds new items merges favorite tags and skips duplicates`() {
        val current = Library(
            favorites = listOf(
                Place("f1", "Dropped pin", madrid, 100L, listOf("Home")),
            ),
            routes = listOf(sampleRoute("r1", "Local Commute", madrid, paris)),
            history = listOf(HistoryEntry("h1", "Keep History", tokyo, 500L)),
            routines = listOf(sampleRoutine("rt1", "Workday")),
        )
        val backup = BackupDocument(
            format = PinpointBackup.FORMAT,
            version = 1,
            favorites = listOf(
                Place("other-id", "Puerta del Sol", LatLng(40.4168001, -3.7038), 200L, listOf("Travel")),
                Place("f2", "Eiffel Tower", paris, 300L, listOf("Travel")),
            ),
            routes = listOf(
                sampleRoute("different-id", "Same Path", madrid, paris),
                sampleRoute("r2", "Paris to Tokyo", paris, tokyo),
            ),
            routines = listOf(
                sampleRoutine("different-rt", "Workday"),
                sampleRoutine("rt2", "Weekend"),
            ),
            settings = Settings(units = Units.IMPERIAL),
        )

        var nextId = 1
        val plan = PinpointBackup.plan(
            currentLibrary = current,
            currentSettings = Settings(units = Units.METRIC),
            backup = backup,
            selection = BackupSelection(favorites = true, routes = true, routines = true, settings = true),
            mode = BackupMode.MERGE,
            newId = { "gen${nextId++}" },
        )

        assertTrue(plan.hasChanges)
        assertEquals(1, plan.favoritesAdded)
        assertEquals(1, plan.favoritesUpdated)
        assertEquals(1, plan.routesAdded)
        assertEquals(1, plan.routinesAdded)
        assertTrue(plan.settingsApplied)

        // Existing history untouched; placeholder name upgraded & tags merged.
        assertEquals(current.history, plan.library.history)
        assertEquals(2, plan.library.favorites.size)
        assertEquals("Puerta del Sol", plan.library.favorites[0].name)
        assertEquals(listOf("Home", "Travel"), plan.library.favorites[0].tags)
        assertEquals("Eiffel Tower", plan.library.favorites[1].name)
        assertEquals(2, plan.library.routes.size)
        assertEquals(2, plan.library.routines.size)
        assertEquals(Units.IMPERIAL, plan.settings.units)
        assertTrue(plan.previewSummary().contains("+1 favorite"))
        assertTrue(plan.previewSummary().contains("updates 1 favorite"))
        assertTrue(plan.appliedNotice().contains("Restored"))
    }

    @Test fun `replace mode only replaces selected categories and preserves history`() {
        val current = Library(
            favorites = listOf(Place("old", "Old Place", tokyo, 100L)),
            routes = listOf(sampleRoute("rOld", "Keep Me", madrid, tokyo)),
            history = listOf(HistoryEntry("h1", "Recent Spot", madrid, 900L)),
            routines = listOf(sampleRoutine("rtOld", "Keep Routine")),
        )
        val backup = BackupDocument(
            format = PinpointBackup.FORMAT,
            version = 1,
            favorites = listOf(Place("f1", "New Madrid", madrid, 200L, listOf("Travel"))),
            routes = listOf(sampleRoute("rNew", "Other Route", paris, tokyo)),
            routines = emptyList(),
            settings = Settings(theme = ThemeMode.LIGHT),
        )

        val plan = PinpointBackup.plan(
            currentLibrary = current,
            currentSettings = Settings(theme = ThemeMode.DARK),
            backup = backup,
            selection = BackupSelection(favorites = true, routes = false, routines = true, settings = false),
            mode = BackupMode.REPLACE,
        )

        assertTrue(plan.hasChanges)
        assertEquals(listOf("New Madrid"), plan.library.favorites.map { it.name })
        // Unselected routes, empty-in-backup routines, history, and unselected settings all remain intact.
        assertEquals(current.routes, plan.library.routes)
        assertEquals(current.routines, plan.library.routines)
        assertEquals(current.history, plan.library.history)
        assertEquals(ThemeMode.DARK, plan.settings.theme)
        assertEquals(1, plan.favoritesReplaced)
        assertFalse(plan.settingsApplied)
    }

    @Test fun `store applyBackup persists across restart and restoreSnapshot undoes cleanly`() {
        var now = 1_000L
        var ids = 0
        fun openStore() = PinpointStore(folder.root, { it.run() }, { now++ }, { "id${ids++}" })

        val store = openStore()
        store.addFavorite("Initial", tokyo, listOf("Travel"))
        store.updateSettings { it.copy(units = Units.METRIC, accuracyM = 5.0) }

        val backup = PinpointBackup.parse(
            PinpointBackup.encode(
                BackupDocument(
                    format = PinpointBackup.FORMAT,
                    version = 1,
                    favorites = listOf(Place("f1", "Madrid", madrid, 100L, listOf("Home"))),
                    routes = listOf(sampleRoute()),
                    routines = listOf(sampleRoutine()),
                    settings = Settings(units = Units.IMPERIAL, accuracyM = 15.0),
                ),
            ),
        )

        val (plan, snapshot) = store.applyBackup(backup, BackupSelection(), BackupMode.REPLACE)
        assertTrue(plan.hasChanges)

        // Reload from disk and verify backup persisted.
        val reloaded = openStore()
        assertEquals(listOf("Madrid"), reloaded.library.value.favorites.map { it.name })
        assertEquals(1, reloaded.library.value.routes.size)
        assertEquals(1, reloaded.library.value.routines.size)
        assertEquals(Units.IMPERIAL, reloaded.prefs.value.settings.units)
        assertEquals(15.0, reloaded.prefs.value.settings.accuracyM, 0.0)

        // Undo via snapshot restores exact prior library and settings.
        reloaded.restoreSnapshot(snapshot)
        val afterUndo = openStore()
        assertEquals(listOf("Initial"), afterUndo.library.value.favorites.map { it.name })
        assertTrue(afterUndo.library.value.routes.isEmpty())
        assertTrue(afterUndo.library.value.routines.isEmpty())
        assertEquals(Units.METRIC, afterUndo.prefs.value.settings.units)
        assertEquals(5.0, afterUndo.prefs.value.settings.accuracyM, 0.0)
    }

    @Test fun `file name and backup date formatting are stable`() {
        val millis = 1_766_620_800_000L // 2025-12-25T00:00:00Z
        assertEquals("pinpoint-backup-2025-12-25.json", PinpointBackup.suggestedFileName(millis, ZoneOffset.UTC))
        assertEquals("Dec 25, 2025", Format.backupDate(millis, ZoneOffset.UTC, Locale.US))
        assertNull(Format.backupDate(0L, ZoneOffset.UTC, Locale.US))
        assertNotNull(PinpointBackup.librarySummary(Library()))
    }

    @Test fun `linger config round trips and clamps out of range radius in backups`() {
        val encoded = PinpointBackup.encode(
            BackupDocument(
                format = PinpointBackup.FORMAT,
                version = 1,
                settings = Settings(
                    linger = LingerConfig(mode = LingerMode.AREA, radiusM = 250.0, pace = LingerPace.ACTIVE),
                ),
            ),
        )
        val decoded = PinpointBackup.parse(encoded)
        assertEquals(LingerMode.AREA, decoded.settings!!.linger.mode)
        assertEquals(250.0, decoded.settings.linger.radiusM, 0.0)
        assertEquals(LingerPace.ACTIVE, decoded.settings.linger.pace)

        val clamped = PinpointBackup.sanitizeSettings(
            Settings(linger = LingerConfig(mode = LingerMode.AREA, radiusM = 50_000.0, pace = LingerPace.CALM)),
        )
        assertEquals(LingerConfig.MAX_RADIUS_M, clamped.linger.radiusM, 0.0)
    }
}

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
import java.io.ByteArrayOutputStream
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
        val json = encoded(doc)
        assertTrue(json.contains("\"format\":\"pinpoint-backup\""))
        assertTrue(json.contains("\"version\":1"))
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
        val parsed = PinpointBackup.parse(encoded(doc))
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
            fail("Expected size guard to reject an oversized stream")
        } catch (e: BackupException) {
            assertTrue(e.message.orEmpty().contains("32 MB"))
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
        assertEquals(300.0, doc.routes[0].speedKmh, 0.0)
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
            encoded(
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
        reloaded.recordPlace("Since then", madrid)
        reloaded.restoreSnapshot(snapshot)
        val afterUndo = openStore()
        assertEquals("Since then", afterUndo.library.value.history.first().name)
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
        val encoded = encoded(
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

    @Test fun `legacy partial backups migrate cleanly and single corrupt items are salvaged`() {
        // Older v1.5 backup omitting tags, joystickPresets, mapCacheLimitMb, showFavoritesOnMap, linger.
        val legacyJson = """
        {
          "format": "pinpoint-backup",
          "version": 1,
          "appVersion": "1.5.0",
          "favorites": [
            {"id": "ok1", "name": "Legacy Home", "at": {"lat": 40.4168, "lng": -3.7038}},
            {"id": "corrupt", "name": null, "at": {}},
            {"id": "ok2", "name": "Legacy Work", "at": {"lat": 48.8566, "lng": 2.3522}}
          ],
          "routes": [
            {"id": "badRoute", "name": "Broken"},
            {"id": "okRoute", "name": "Morning", "path": [{"lat": 40.4168, "lng": -3.7038}, {"lat": 48.8566, "lng": 2.3522}]}
          ],
          "routines": [
            {"id": "badDays", "name": "Bad Schedule", "steps": [{"place": {"id": "p", "name": "Home", "at": {"lat": 40.4168, "lng": -3.7038}}}], "schedule": {"minute": 480, "days": [0, 99], "on": true}}
          ],
          "settings": {
            "theme": "DARK",
            "units": "IMPERIAL",
            "accuracyM": 8.0
          }
        }
        """.trimIndent()

        // Feed through a chunked stream that occasionally returns 0 bytes before EOF.
        val bytes = legacyJson.toByteArray()
        var offset = 0
        var zeroTurn = true
        val chunked = object : java.io.InputStream() {
            override fun read(): Int = if (offset < bytes.size) bytes[offset++].toInt() and 0xff else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (offset >= bytes.size) return -1
                if (zeroTurn) {
                    zeroTurn = false
                    return 0
                }
                zeroTurn = true
                val n = minOf(len, 16, bytes.size - offset)
                System.arraycopy(bytes, offset, b, off, n)
                offset += n
                return n
            }
        }

        val doc = PinpointBackup.parse(chunked)
        assertEquals(listOf("Legacy Home", "Legacy Work"), doc.favorites.map { it.name })
        assertEquals(1, doc.routes.size)
        assertEquals("Morning", doc.routes[0].name)
        assertEquals(1, doc.routines.size)
        assertFalse("schedule with no valid days must be turned off", doc.routines[0].schedule!!.on)
        assertTrue(doc.routines[0].schedule!!.days.isEmpty())

        val s = doc.settings!!
        assertEquals(ThemeMode.DARK, s.theme)
        assertEquals(Units.IMPERIAL, s.units)
        assertEquals(LingerConfig(), s.linger)
        assertEquals(JoystickSpeedPresets.DEFAULTS, s.joystickPresets)
        assertTrue(s.showFavoritesOnMap)

        // Long.MIN_VALUE interval must not overflow abs().
        val safeIntervals = PinpointBackup.sanitizeSettings(
            Settings(stillIntervalMs = Long.MIN_VALUE, movingIntervalMs = Long.MIN_VALUE),
        )
        assertEquals(1000L, safeIntervals.stillIntervalMs)
        assertEquals(200L, safeIntervals.movingIntervalMs)
    }

    @Test fun `full v1_14 round trip preserves all fields and salvages partially corrupt settings`() {
        val routeStep = Step(route = sampleRoute("rs", "Bike"), by = Travel.CYCLE, linger = true, minutes = 15)
        val routine = Routine(
            id = "rtFull",
            name = "Full Day",
            steps = listOf(
                Step(place = Place("p1", "Home", madrid, tags = listOf("Home")), by = Travel.TELEPORT, linger = true, minutes = 20),
                routeStep,
            ),
            atEnd = AtEnd.REPEAT,
            schedule = Schedule(minute = 7 * 60 + 30, days = setOf(1, 3, 5), on = true),
        )
        val fullSettings = Settings(
            theme = ThemeMode.DARK,
            layer = MapLayer.TERRAIN,
            units = Units.IMPERIAL,
            accuracyM = 7.5,
            autoAltitude = false,
            altitudeM = 320.0,
            jitter = true,
            stillIntervalMs = 5000L,
            movingIntervalMs = 200L,
            commands = true,
            autoCheckUpdates = false,
            mapCacheLimitMb = 500,
            joystickPresets = listOf(
                JoystickSpeedPreset("p1", "Slow", 2.5),
                JoystickSpeedPreset("p2", "Fast", 85.0),
            ),
            showFavoritesOnMap = false,
            linger = LingerConfig(mode = LingerMode.AREA, radiusM = 350.0, pace = LingerPace.ACTIVE),
        )
        val lib = Library(
            favorites = listOf(Place("f1", "Sol", madrid, 500L, listOf("Home", "Travel"))),
            routes = listOf(sampleRoute()),
            routines = listOf(routine),
        )
        val raw = encoded(PinpointBackup.create(lib, fullSettings, appVersion = "1.14.0", exportedAt = 1_766_700_000L))
        val parsed = PinpointBackup.parse(raw)
        val store = PinpointStore(folder.root, { it.run() })
        val (plan, _) = store.applyBackup(parsed, BackupSelection(), BackupMode.REPLACE)
        assertTrue(plan.hasChanges)

        val reloaded = PinpointStore(folder.root, { it.run() })
        assertEquals("a file never lets other apps in", fullSettings.copy(commands = false), reloaded.prefs.value.settings)
        reloaded.updateSettings { it.copy(commands = true) }
        reloaded.applyBackup(parsed.copy(settings = fullSettings.copy(commands = false)), BackupSelection(), BackupMode.REPLACE)
        assertTrue("nor shuts them out", reloaded.prefs.value.settings.commands)
        assertEquals(lib.favorites, reloaded.library.value.favorites)
        assertEquals(lib.routes, reloaded.library.value.routes)
        assertEquals(lib.routines, reloaded.library.value.routines)

        // Corrupt sub-object inside settings + future unknown keys: valid sibling settings survive!
        val partialCorruptSettings = """
        {
          "format": "pinpoint-backup",
          "version": 1,
          "settings": {
            "theme": "DARK",
            "units": "IMPERIAL",
            "mapCacheLimitMb": 250,
            "showFavoritesOnMap": false,
            "futureFlag": 123,
            "linger": "not-an-object",
            "joystickPresets": [{"broken": true}]
          }
        }
        """.trimIndent()
        val salvaged = PinpointBackup.parse(partialCorruptSettings).settings!!
        assertEquals(ThemeMode.DARK, salvaged.theme)
        assertEquals(Units.IMPERIAL, salvaged.units)
        assertEquals(250, salvaged.mapCacheLimitMb)
        assertFalse(salvaged.showFavoritesOnMap)
        assertEquals(LingerConfig(), salvaged.linger)
        assertEquals(JoystickSpeedPresets.DEFAULTS, salvaged.joystickPresets)
    }

    @Test fun `parse rejects deeply nested json DoS and reports accurate skipped salvage counts`() {
        // 50,000 nested brackets under the size limit must fail cleanly with BackupException (no StackOverflowError).
        val nested = "[".repeat(50_000) + "]".repeat(50_000)
        try {
            PinpointBackup.parse(nested)
            fail("Expected BackupException on deeply nested JSON")
        } catch (e: BackupException) {
            assertTrue(e.message.orEmpty().contains("not a valid Pinpoint backup", ignoreCase = true))
        }

        // Clean backup reports zero skipped data.
        val cleanDoc = PinpointBackup.parse(
            encoded(
                BackupDocument(
                    format = PinpointBackup.FORMAT,
                    version = 1,
                    favorites = listOf(Place("f1", "Sol", madrid, 100L)),
                    settings = Settings(units = Units.IMPERIAL),
                ),
            ),
        )
        assertFalse(cleanDoc.hasSkippedData)
        assertEquals(0, cleanDoc.skippedItems)
        assertEquals(0, cleanDoc.skippedSettings)
        assertNull(cleanDoc.skippedSummary())

        // Partially damaged backup reports exact skipped item & setting counts.
        val partial = """
        {
          "format": "pinpoint-backup",
          "version": 1,
          "favorites": [
            {"id": "ok", "name": "Sol", "at": {"lat": 40.4168, "lng": -3.7038}},
            {"id": "badJson", "name": null, "at": {}},
            {"id": "badCoord", "name": "Out", "at": {"lat": 999.0, "lng": 0.0}}
          ],
          "settings": {
            "theme": "DARK",
            "linger": "broken-linger"
          }
        }
        """.trimIndent()
        val parsed = PinpointBackup.parse(partial)
        assertEquals(1, parsed.favorites.size)
        assertTrue(parsed.hasSkippedData)
        assertEquals(2, parsed.skippedItems)
        assertEquals(1, parsed.skippedSettings)
        val summary = parsed.skippedSummary()!!
        assertTrue(summary.contains("2 damaged items"))
        assertTrue(summary.contains("1 invalid setting"))
    }

    @Test fun `parse strips utf8 bom, preserves distinct colliding-id items, guards repeating newId and caps oversized lists`() {
        val bomJson = "\uFEFF" + """
        {
          "format": "pinpoint-backup",
          "version": 1,
          "favorites": [
            {"id": "dup-1", "name": "Madrid", "at": {"lat": 40.4168, "lng": -3.7038}},
            {"id": "dup-1", "name": "Tokyo", "at": {"lat": 35.6762, "lng": 139.6503}}
          ],
          "routes": [
            {"id": "dup-r", "name": "Route A", "path": [{"lat": 40.4168, "lng": -3.7038}, {"lat": 48.8566, "lng": 2.3522}]},
            {"id": "dup-r", "name": "Route B", "path": [{"lat": 35.6762, "lng": 139.6503}, {"lat": 48.8566, "lng": 2.3522}]}
          ],
          "routines": [
            {"id": "dup-rt", "name": "Weekday", "steps": [{"place": {"id": "p1", "name": "Madrid", "at": {"lat": 40.4168, "lng": -3.7038}}}]},
            {"id": "dup-rt", "name": "Weekend", "steps": [{"place": {"id": "p2", "name": "Tokyo", "at": {"lat": 35.6762, "lng": 139.6503}}}]}
          ]
        }
        """.trimIndent()

        val doc = PinpointBackup.parse(bomJson)
        assertEquals(2, doc.favorites.size)
        assertEquals(2, doc.routes.size)
        assertEquals(2, doc.routines.size)

        // MERGE against existing library that ALSO uses colliding IDs keeps all distinct items with unique non-blank IDs.
        val current = Library(
            favorites = listOf(Place("dup-1", "Paris", paris)),
            routes = listOf(sampleRoute("dup-r", "Local", paris, madrid)),
            routines = listOf(sampleRoutine("dup-rt", "Existing")),
        )
        // Repeating/blank newId lambda must not infinite-loop; UUID fallback assigns distinct IDs.
        val merged = PinpointBackup.plan(
            currentLibrary = current,
            currentSettings = Settings(),
            backup = doc,
            selection = BackupSelection(),
            mode = BackupMode.MERGE,
            newId = { "   " },
        )
        assertEquals(3, merged.library.favorites.size)
        assertEquals(3, merged.library.favorites.map { it.id }.toSet().size)
        assertTrue(merged.library.favorites.all { it.id.isNotBlank() })
        assertEquals(3, merged.library.routes.size)
        assertEquals(3, merged.library.routes.map { it.id }.toSet().size)
        assertEquals(3, merged.library.routines.size)
        assertEquals(3, merged.library.routines.map { it.id }.toSet().size)

        // Re-importing the exact same backup in MERGE mode is idempotent.
        val repeat = PinpointBackup.plan(merged.library, merged.settings, doc, BackupSelection(), BackupMode.MERGE)
        assertFalse(repeat.hasChanges)

        // Oversized favorites array is capped at MAX_FAVORITES and excess is reported in skippedItems.
        val hugeFavs = (0 until PinpointBackup.MAX_FAVORITES + 5).joinToString(",") { i ->
            val lat = -60.0 + (i / 100) * 0.5
            val lng = -100.0 + (i % 100) * 0.5
            """{"id":"f$i","name":"P$i","at":{"lat":$lat,"lng":$lng}}"""
        }
        val capped = PinpointBackup.parse("""{"format":"pinpoint-backup","version":1,"favorites":[$hugeFavs]}""")
        assertEquals(PinpointBackup.MAX_FAVORITES, capped.favorites.size)
        assertEquals(5, capped.skippedItems)
    }

    @Test fun `parse stream decodes utf16le and utf16be bom backup files`() {
        val raw = encoded(
            BackupDocument(
                format = PinpointBackup.FORMAT,
                version = 1,
                favorites = listOf(Place("f1", "San Sebastián", madrid, 100L, listOf("Travel"))),
                routes = listOf(sampleRoute()),
                routines = listOf(sampleRoutine()),
                settings = Settings(units = Units.IMPERIAL),
            ),
        )
        val leBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + raw.toByteArray(Charsets.UTF_16LE)
        val beBytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + raw.toByteArray(Charsets.UTF_16BE)

        for (bytes in listOf(leBytes, beBytes)) {
            val doc = PinpointBackup.parse(ByteArrayInputStream(bytes))
            assertEquals("San Sebastián", doc.favorites.single().name)
            assertEquals(1, doc.routes.size)
            assertEquals(1, doc.routines.size)
            assertEquals(Units.IMPERIAL, doc.settings?.units)
        }
    }

    @Test fun `backup tolerates unknown future enum values and extra keys, and preserves full speed and 7-day stay ranges`() {
        // Forward-compatibility: unknown JSON keys and future enum names degrade cleanly via coerceInputValues.
        val futureJson = """
            {
              "format": "pinpoint-backup",
              "version": 1,
              "futureHeaderFlag": true,
              "favorites": [
                {"id": "f1", "name": "Madrid", "at": {"lat": 40.4168, "lng": -3.7038}, "futurePinColor": "#ff00ff"}
              ],
              "routes": [
                {
                  "id": "r1",
                  "name": "TGV",
                  "path": [{"lat": 40.4168, "lng": -3.7038}, {"lat": 48.8566, "lng": 2.3522}],
                  "profile": "ROCKET",
                  "loop": "SPIRAL",
                  "speedKmh": 300.0,
                  "trip": {
                    "legs": [{"mode": "HYPERLOOP", "from": 0, "to": 1, "seconds": 600.0}],
                    "limits": [80.0],
                    "halts": []
                  }
                }
              ],
              "routines": [
                {
                  "id": "rt1",
                  "name": "Week",
                  "atEnd": "HIBERNATE",
                  "steps": [
                    {"place": {"id": "p1", "name": "Madrid", "at": {"lat": 40.4168, "lng": -3.7038}}, "by": "TELEPORT_V2", "minutes": 10080}
                  ]
                }
              ],
              "settings": {
                "theme": "OLED_FUTURE",
                "layer": "VECTOR_3D",
                "units": "NAUTICAL",
                "linger": {"mode": "CAMPUS", "radiusM": 150.0, "pace": "SPRINT"},
                "unknownSetting": 42
              }
            }
        """.trimIndent()

        val parsed = PinpointBackup.parse(futureJson)
        assertEquals(0, parsed.skippedItems)
        assertEquals(0, parsed.skippedSettings)
        assertEquals(1, parsed.favorites.size)
        val route = parsed.routes.single()
        assertEquals(TravelProfile.FOOT, route.profile)
        assertEquals(LoopMode.ONCE, route.loop)
        assertEquals(300.0, route.speedKmh, 0.0)
        assertEquals(TravelMode.WALK, route.trip?.legs?.single()?.mode)

        val routine = parsed.routines.single()
        assertEquals(AtEnd.STAY, routine.atEnd)
        assertEquals(Travel.TELEPORT, routine.steps.single().by)
        assertEquals(Step.MAX_STAY_MINUTES, routine.steps.single().minutes)

        val settings = requireNotNull(parsed.settings)
        assertEquals(ThemeMode.SYSTEM, settings.theme)
        assertNull(settings.layer)
        assertEquals(Units.METRIC, settings.units)
        assertEquals(LingerMode.BUILDING, settings.linger.mode)
        assertEquals(LingerPace.NATURAL, settings.linger.pace)
        assertEquals(150.0, settings.linger.radiusM, 0.0)

        // Slow 0.5 km/h crawl and 300 km/h rail round-trip faithfully without truncation.
        val slowRoute = sampleRoute(id = "slow", name = "Crawl").copy(speedKmh = 0.5)
        val encoded = encoded(BackupDocument(PinpointBackup.FORMAT, 1, routes = listOf(slowRoute)))
        assertEquals(0.5, PinpointBackup.parse(encoded).routes.single().speedKmh, 0.0)
    }

    @Test fun `backup normalizes negative-zero coordinates so merge deduplicates identically`() {
        val negZeroJson = """
            {
              "format": "pinpoint-backup",
              "version": 1,
              "favorites": [
                {"id": "f0", "name": "Null Island", "at": {"lat": -0.0, "lng": -0.0}}
              ],
              "routes": [
                {
                  "id": "r0",
                  "name": "Equator",
                  "path": [
                    {"lat": -0.0, "lng": -0.0, "ele": -0.0},
                    {"lat": 0.01, "lng": 0.01, "ele": 10.0}
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = PinpointBackup.parse(negZeroJson)
        val fav = parsed.favorites.single()
        val pt0 = parsed.routes.single().path.first()
        val posZeroBits = java.lang.Double.doubleToRawLongBits(0.0)
        assertEquals(posZeroBits, java.lang.Double.doubleToRawLongBits(fav.at.lat))
        assertEquals(posZeroBits, java.lang.Double.doubleToRawLongBits(fav.at.lng))
        assertEquals(posZeroBits, java.lang.Double.doubleToRawLongBits(pt0.lat))
        assertEquals(posZeroBits, java.lang.Double.doubleToRawLongBits(pt0.lng))
        assertEquals(posZeroBits, java.lang.Double.doubleToRawLongBits(requireNotNull(pt0.ele)))

        // Merging against an existing library with +0.0 coordinates produces zero phantom duplicates.
        val existingLib = Library(
            favorites = listOf(Place("existing-f", "Null Island", LatLng(0.0, 0.0))),
            routes = listOf(
                SavedRoute(
                    "existing-r",
                    "Equator",
                    path = listOf(RoutePoint(0.0, 0.0, ele = 0.0), RoutePoint(0.01, 0.01, ele = 10.0)),
                ),
            ),
        )
        val plan = PinpointBackup.plan(existingLib, Settings(), parsed, BackupSelection(), BackupMode.MERGE)
        assertFalse("merging normalized -0.0 backup into +0.0 library must be a no-op", plan.hasChanges)
        assertEquals(0, plan.favoritesAdded)
        assertEquals(0, plan.routesAdded)
    }

    @Test fun `backup merge spatial index scales to 1500 favorites and matches antimeridian and polar duplicates`() {
        val existingFavs = ArrayList<Place>(1_500)
        existingFavs += Place("anti-1", "Dateline East", LatLng(0.0, 179.99999), tags = listOf("East"))
        existingFavs += Place("pole-1", "North Pole", LatLng(89.5, 10.0), tags = listOf("Arctic"))
        for (i in 2 until 1_500) {
            existingFavs += Place("e$i", "Existing $i", LatLng(-40.0 + (i / 50) * 0.2, -100.0 + (i % 50) * 0.2))
        }

        val incomingFavs = ArrayList<Place>(1_500)
        // ~2.2 m across the antimeridian from Dateline East -> must match and merge tags.
        incomingFavs += Place("anti-2", "Dateline West", LatLng(0.0, -179.99999), tags = listOf("West"))
        // ~0.1 m near North Pole -> must match via polar bucket and merge tags.
        incomingFavs += Place("pole-2", "North Pole 2", LatLng(89.5, 10.0001), tags = listOf("Ice"))
        for (i in 2 until 1_500) {
            incomingFavs += Place("n$i", "New $i", LatLng(10.0 + (i / 50) * 0.2, 20.0 + (i % 50) * 0.2))
        }

        val t0 = System.nanoTime()
        val plan = PinpointBackup.plan(
            currentLibrary = Library(favorites = existingFavs),
            currentSettings = Settings(),
            backup = BackupDocument(PinpointBackup.FORMAT, 1, favorites = incomingFavs),
            selection = BackupSelection(favorites = true, routes = false, routines = false, settings = false),
            mode = BackupMode.MERGE,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertTrue("1500x1500 backup merge should stay fast O(N), took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertEquals(2, plan.favoritesUpdated)
        assertEquals(1_498, plan.favoritesAdded)
        assertEquals(2_998, plan.library.favorites.size)
        assertEquals(listOf("East", "West"), plan.library.favorites[0].tags)
        assertEquals(listOf("Arctic", "Ice"), plan.library.favorites[1].tags)
    }

    private fun encoded(doc: BackupDocument) = String(bytes(doc), Charsets.UTF_8)

    private fun bytes(doc: BackupDocument) = ByteArrayOutputStream().also { out -> PinpointBackup.write(doc) { out } }.toByteArray()

    private fun track(id: String, points: Int): SavedRoute {
        val path = List(points) { RoutePoint(40.0 + id.hashCode() % 10 + it * 0.00001234567, -3.0 - it * 0.00001234567, ele = 600.0 + it % 100) }
        return SavedRoute(id, "Track $id", track = path, path = path)
    }

    @Test fun `whatever can be imported and exported can be restored`() {
        val routes = List(4) { track("r$it", 10_000) } + track("long", 150_000)
        val doc = PinpointBackup.create(Library(routes = routes), Settings(), "1", exportedAt = 1L)
        val file = bytes(doc)
        assertTrue("large enough to be read directly", file.size > 10 * 1024 * 1024)
        assertEquals(routes, PinpointBackup.parse(file.inputStream()).routes)
        val marked = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + file
        assertEquals("with a byte order mark", routes, PinpointBackup.parse(marked.inputStream()).routes)
        val names = List(100) { Place("p$it", "\"家", LatLng(40.0 + it * 0.01, -3.0)) }
        val wide = PinpointBackup.create(Library(favorites = names, routes = listOf(track("wide", 70_000))), Settings(), "1", exportedAt = 1L)
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + encoded(wide).toByteArray(Charsets.UTF_16LE)
        assertTrue(utf16.size > 10 * 1024 * 1024)
        assertEquals("in UTF-16", names, PinpointBackup.parse(utf16.inputStream()).favorites)
    }

    @Test fun `a backup that could not be read again is not exported`() {
        val huge = track("a", 200_000)
        val doc = PinpointBackup.create(Library(routes = List(4) { huge.copy(id = "r$it") }), Settings(), "1", exportedAt = 1L)
        try {
            PinpointBackup.write(doc) { throw AssertionError("The file is opened, which empties it") }
            fail("Expected the size to be refused")
        } catch (e: BackupException) {
            assertTrue(e.message.orEmpty().contains("32 MB"))
        }
    }

    @Test fun `a large backup from a newer version says so`() {
        val head = """{"format":"pinpoint-backup","version":7,"favorites":{"""
        val raw = head + "\"x\":1" + " ".repeat(11 * 1024 * 1024) + "}}"
        try {
            PinpointBackup.parse(raw.byteInputStream())
            fail("Expected the version to be refused")
        } catch (e: BackupException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("newer version"))
        }
    }

    @Test fun `an older version of a routine edited since does not start by itself`() {
        val daily = sampleRoutine("rt", "Commute").copy(schedule = Schedule(minute = 480, on = true))
        val edited = daily.copy(name = "Commute, later", schedule = Schedule(minute = 540, on = true))
        val backup = BackupDocument(format = PinpointBackup.FORMAT, version = 1, routines = listOf(daily))
        fun merge(library: Library) = PinpointBackup.plan(library, Settings(), backup, BackupSelection(), BackupMode.MERGE)

        val merged = merge(Library(routines = listOf(edited)))
        assertEquals(listOf(true, false), merged.library.routines.map { it.schedule?.on })
        assertFalse(merge(merged.library).hasChanges)
        // Without the edited one there is nothing to clash with.
        assertEquals(true, merge(Library()).library.routines.single().schedule?.on)
    }

    @Test fun `parse handles escaped quotes and brackets in strings and salvages wrong-type containers`() {
        val open80 = "[".repeat(80)
        val close80 = "]".repeat(80)
        val validWithDeepString = """
            {
              "format": "pinpoint-backup",
              "version": 1,
              "note": "\"$open80\\\\$close80\"",
              "favorites": [{"id": "f1", "name": "Sol", "at": {"lat": 40.4168, "lng": -3.7038}}]
            }
        """.trimIndent()
        val parsed = PinpointBackup.parse(validWithDeepString)
        assertEquals(1, parsed.favorites.size)
        assertEquals(0, parsed.skippedItems)

        // Escaped backslash before closing quote exits string state, so real deep nesting trips the depth guard.
        val overDepth = """{"format":"pinpoint-backup","version":1,"a":"\\","b":""" +
            "[".repeat(PinpointBackup.MAX_JSON_DEPTH + 1) +
            "]".repeat(PinpointBackup.MAX_JSON_DEPTH + 1) + "}"
        val ex = org.junit.Assert.assertThrows(BackupException::class.java) { PinpointBackup.parse(overDepth) }
        assertTrue(ex.message.orEmpty().contains("not a valid Pinpoint backup", ignoreCase = true))

        // Wrong-type containers alongside valid siblings are skipped without losing valid data.
        val wrongContainers = """
            {
              "format": "pinpoint-backup",
              "version": 1,
              "favorites": "not-an-array",
              "routes": 42,
              "settings": [1, 2, 3],
              "routines": [{"id": "rt1", "name": "Day", "steps": [{"place": {"id": "p", "name": "Home", "at": {"lat": 40.4, "lng": -3.7}}}]}]
            }
        """.trimIndent()
        val salvaged = PinpointBackup.parse(wrongContainers)
        assertEquals(1, salvaged.routines.size)
        assertTrue(salvaged.favorites.isEmpty())
        assertTrue(salvaged.routes.isEmpty())
        assertNull(salvaged.settings)
        assertEquals(2, salvaged.skippedItems)
        assertEquals(1, salvaged.skippedSettings)
        assertTrue(salvaged.hasSkippedData)

        // All-corrupt settings object drops settings cleanly while keeping valid favorites.
        val corruptSettings = """
            {
              "format": "pinpoint-backup",
              "version": 1,
              "favorites": [{"id": "f1", "name": "Sol", "at": {"lat": 40.4168, "lng": -3.7038}}],
              "settings": {"accuracyM": "bad", "linger": "bad"}
            }
        """.trimIndent()
        val salvagedSettings = PinpointBackup.parse(corruptSettings)
        assertEquals(1, salvagedSettings.favorites.size)
        assertNull(salvagedSettings.settings)
        assertEquals(2, salvagedSettings.skippedSettings)
    }

    @Test fun `replace mode deduplicates colliding and blank ids and sanitizeStep enforces dual-target and clamps`() {
        val dupFavs = listOf(
            Place("", "A", madrid),
            Place("dup", "B", LatLng(40.42, -3.71)),
            Place("dup", "C", LatLng(40.43, -3.72)),
        )
        val dupRoutes = listOf(
            sampleRoute("", "R1"),
            sampleRoute("dup", "R2"),
            sampleRoute("dup", "R3"),
        )
        val dupRoutines = listOf(
            sampleRoutine("", "RT1"),
            sampleRoutine("dup", "RT2"),
            sampleRoutine("dup", "RT3"),
        )
        val backup = BackupDocument(
            format = PinpointBackup.FORMAT,
            version = 1,
            favorites = dupFavs,
            routes = dupRoutes,
            routines = dupRoutines,
        )
        val planned = PinpointBackup.plan(
            Library(),
            Settings(),
            backup,
            BackupSelection(),
            BackupMode.REPLACE,
            newId = { "   " },
        )
        assertEquals(3, planned.favoritesReplaced)
        assertEquals(3, planned.routesReplaced)
        assertEquals(3, planned.routinesReplaced)
        assertEquals(3, planned.library.favorites.map { it.id }.filter { it.isNotBlank() }.toSet().size)
        assertEquals(3, planned.library.routes.map { it.id }.filter { it.isNotBlank() }.toSet().size)
        assertEquals(3, planned.library.routines.map { it.id }.filter { it.isNotBlank() }.toSet().size)
        assertEquals("dup", planned.library.favorites[1].id)
        assertEquals("dup", planned.library.routes[1].id)
        assertEquals("dup", planned.library.routines[1].id)

        // sanitizeStep: valid route+place keeps route and clamps minutes/until/clears hint; invalid route falls back to valid place; both invalid drops step.
        val rawRoutine = """
            {
              "format": "pinpoint-backup",
              "version": 1,
              "routines": [{
                "id": "rt-dual",
                "name": "Dual",
                "steps": [
                  {
                    "place": {"id": "p1", "name": "Home", "at": {"lat": 40.4, "lng": -3.7}},
                    "route": {"id": "r1", "name": "Walk", "path": [{"lat": 40.4, "lng": -3.7}, {"lat": 40.41, "lng": -3.71}]},
                    "minutes": 999999,
                    "until": -15,
                    "hint": "Draft"
                  },
                  {
                    "place": {"id": "p2", "name": "Work", "at": {"lat": 40.45, "lng": -3.69}},
                    "route": {"id": "r-bad", "name": "Bad", "path": [{"lat": 40.4, "lng": -3.7}]}
                  },
                  {
                    "place": {"id": "p-bad", "name": "Bad", "at": {"lat": 999.0, "lng": 0.0}},
                    "route": {"id": "r-bad2", "name": "Bad2", "path": [{"lat": 40.4, "lng": -3.7}]}
                  }
                ]
              }]
            }
        """.trimIndent()
        val parsed = PinpointBackup.parse(rawRoutine)
        val steps = parsed.routines.single().steps
        assertEquals(2, steps.size)
        assertNotNull(steps[0].route)
        assertNull(steps[0].place)
        assertEquals(Step.MAX_STAY_MINUTES, steps[0].minutes)
        assertEquals(1425, steps[0].until)
        assertNull(steps[0].hint)
        assertNull(steps[1].route)
        assertNotNull(steps[1].place)
        assertEquals("Work", steps[1].place!!.name)
    }
}

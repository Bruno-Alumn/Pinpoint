package io.github.brunoalumn.pinpoint.data

import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProgress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DataStoreAndCacheTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `pinpoint store coalesces rapid bursts into a single disk write`() {
        val queued = ArrayList<Runnable>()
        val executions = AtomicInteger(0)
        val store = PinpointStore(folder.root, { r -> queued += Runnable { executions.incrementAndGet(); r.run() } })

        repeat(25) { i ->
            store.updateSettings { it.copy(accuracyM = 5.0 + i) }
        }
        assertEquals("burst should enqueue a single flush task", 1, queued.size)
        queued.forEach { it.run() }
        assertEquals(1, executions.get())

        val reloaded = PinpointStore(folder.root, { it.run() })
        assertEquals(29.0, reloaded.prefs.value.settings.accuracyM, 0.0)
    }

    @Test fun `pinpoint store handles concurrent saves and empty-path routes safely`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val store = PinpointStore(folder.root, pool)
            // Empty-path route must not throw NoSuchElementException.
            store.recordRoute(SavedRoute("r", "Empty", path = emptyList()))
            assertTrue(store.library.value.history.isEmpty())

            val latch = CountDownLatch(40)
            repeat(40) { i ->
                pool.execute {
                    try {
                        store.addFavorite("Place $i", LatLng(40.0 + i * 0.01, -3.0))
                        store.updateSettings { it.copy(altitudeM = i.toDouble()) }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))

            val reloaded = PinpointStore(folder.root, { it.run() })
            assertEquals(40, reloaded.library.value.favorites.size)
            assertFalse(File(folder.root, "library.json.damaged").exists())
            assertFalse(File(folder.root, "prefs.json.damaged").exists())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `disk tile cache prunes empty dirs, cleans tmp files and handles clear races`() {
        val dir = folder.newFolder("tiles")
        // Stray .tmp file left from a crash should be cleaned on first load.
        val stray = File(dir, "osm/1/0/tile123.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(50))
        }
        val cache = DiskTileCache(dir, maxBytes = 200)
        assertEquals(0L, cache.sizeBytes)
        assertFalse(stray.exists())

        cache.put("osm/1/0/0", ByteArray(120) { 1 })
        cache.put("osm/2/5/9", ByteArray(120) { 2 })
        // First tile was evicted; its empty parent folders should be pruned.
        assertNull(cache.get("osm/1/0/0"))
        assertFalse(File(dir, "osm/1/0").exists())
        assertNotNull(cache.get("osm/2/5/9"))
        assertEquals(120L, cache.sizeBytes)

        // Deleting a file externally should be recovered cleanly on get().
        assertTrue(File(dir, "osm/2/5/9").delete())
        assertNull(cache.get("osm/2/5/9"))
        assertEquals(0L, cache.sizeBytes)

        // Concurrent puts and clears must never leave negative size or throw.
        val pool = Executors.newFixedThreadPool(4)
        try {
            val latch = CountDownLatch(4)
            repeat(3) { worker ->
                pool.execute {
                    try {
                        repeat(30) { i ->
                            cache.put("v/$worker/$i", ByteArray(40) { i.toByte() })
                            cache.get("v/$worker/$i")
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            pool.execute {
                try {
                    repeat(15) {
                        cache.clear()
                        Thread.yield()
                    }
                } finally {
                    latch.countDown()
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertTrue(cache.sizeBytes >= 0L)
            cache.clear()
            assertEquals(0L, cache.sizeBytes)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `pinpoint store replaces prior damaged quarantine file on repeated corruption`() {
        val dir = folder.newFolder("corrupt")
        val libFile = File(dir, "library.json")
        val damagedFile = File(dir, "library.json.damaged")
        damagedFile.writeText("old-damaged")
        libFile.writeText("{corrupt-json")

        val store = PinpointStore(dir, { it.run() })
        assertTrue(store.library.value.favorites.isEmpty())
        assertFalse(libFile.exists())
        assertTrue(damagedFile.exists())
        assertEquals("{corrupt-json", damagedFile.readText())
    }

    @Test fun `disk tile cache setMaxBytes avoids unnecessary work when unchanged or growing`() {
        val dir = folder.newFolder("lazy-limit")
        val cache = DiskTileCache(dir, maxBytes = 1000L)
        cache.setMaxBytes(1000L)
        assertEquals(1000L, cache.maxBytes)
        cache.setMaxBytes(2000L)
        assertEquals(2000L, cache.maxBytes)
        cache.put("clean/12/0/0", ByteArray(600) { 1 })
        cache.put("clean/12/0/1", ByteArray(600) { 2 })
        assertEquals(1200L, cache.sizeBytes)
        cache.setMaxBytes(700L)
        assertTrue(cache.sizeBytes <= 700L)
    }

    @Test fun `disk tile cache clearPrefixes handles concurrent puts without negative size`() {
        val dir = folder.newFolder("tiles_prefixes")
        val cache = DiskTileCache(dir, maxBytes = 4096)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val latch = CountDownLatch(3)
            repeat(2) { w ->
                pool.execute {
                    try {
                        repeat(30) { i ->
                            cache.put("clean/$w/$i", ByteArray(32) { i.toByte() })
                            cache.put("topo/$w/$i", ByteArray(32) { i.toByte() })
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            pool.execute {
                try {
                    repeat(15) {
                        cache.clearPrefixes(setOf("clean"))
                        Thread.yield()
                    }
                } finally {
                    latch.countDown()
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertTrue(cache.sizeBytes >= 0L)
            cache.clearPrefixes(setOf("clean", "topo"))
            assertEquals(0L, cache.sizeBytes)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `disk tile cache rejects unsafe keys and zero-byte tiles and evicts over-budget on startup`() {
        val dir = folder.newFolder("tiles_hardening")
        val cache = DiskTileCache(dir, maxBytes = 400)

        // Path traversal and empty keys/values are rejected safely.
        cache.put("../escape", ByteArray(20) { 1 })
        cache.put("/abs/tile", ByteArray(20) { 1 })
        cache.put("clean/../bad", ByteArray(20) { 1 })
        cache.put("clean/1/0/0", ByteArray(0))
        assertEquals(0L, cache.sizeBytes)
        assertNull(cache.get("../escape"))
        assertFalse(cache.contains("clean/1/0/0"))

        // Populate 300 bytes + a 0-byte corrupt file on disk, then reopen with a tighter 150-byte cap.
        cache.put("clean/1/0/0", ByteArray(100) { 1 })
        cache.put("clean/1/0/1", ByteArray(100) { 2 })
        cache.put("clean/1/0/2", ByteArray(100) { 3 })
        val zeroByte = File(dir, "clean/1/0/corrupt").apply { parentFile?.mkdirs(); writeBytes(ByteArray(0)) }

        val reopened = DiskTileCache(dir, maxBytes = 150)
        assertTrue("startup must evict down to limit (got ${reopened.sizeBytes})", reopened.sizeBytes <= 150L)
        assertFalse("0-byte corrupt tile must be deleted on startup", zeroByte.exists())

        // If a cached tile becomes 0-byte externally, get() purges it and returns null.
        val survivor = listOf("clean/1/0/0", "clean/1/0/1", "clean/1/0/2").first { reopened.contains(it) }
        File(dir, survivor).writeBytes(ByteArray(0))
        assertNull(reopened.get(survivor))
        assertFalse(reopened.contains(survivor))
        assertEquals(0L, reopened.sizeBytes)
    }

    @Test fun `library filter scales cleanly across 1000 favorites for names, tags and coordinates`() {
        val favorites = (0 until 1_000).map { i ->
            val tags = when (i % 4) {
                0 -> listOf("Home", "Favorite")
                1 -> listOf("Work")
                2 -> listOf("Coffee", "Food")
                else -> emptyList()
            }
            Place("id$i", "Spot Number $i", LatLng(40.0 + i * 0.001, -3.0 - i * 0.001), savedAt = i.toLong(), tags = tags)
        }

        val byName = LibraryFilter.filterFavorites(favorites, "number 999")
        assertEquals(listOf("id999"), byName.map { it.id })

        val byHashTag = LibraryFilter.filterFavorites(favorites, "#work")
        assertEquals(250, byHashTag.size)

        val byCoord = LibraryFilter.filterFavorites(favorites, "40.50000")
        assertEquals(listOf("id500"), byCoord.map { it.id })

        val untagged = LibraryFilter.filterFavorites(favorites, "", FavoriteTagFilter.Untagged)
        assertEquals(250, untagged.size)
    }

    @Test fun `atomic undo helpers restore exact positions, tags, schedules and dedupe re-saved twins`() {
        var now = 100L
        var ids = 0
        val store = PinpointStore(folder.root, { it.run() }, { now++ }, { "u${ids++}" })
        val madrid = LatLng(40.4168, -3.7038)
        val paris = LatLng(48.8566, 2.3522)
        val tokyo = LatLng(35.6762, 139.6503)

        // Favorite atomic delete + co-located re-save + Undo deduplicates and restores tags/index.
        val first = store.addFavorite("Madrid", madrid, listOf("Work", "Spain"))
        store.addFavorite("Paris", paris)
        val removedFav = store.removeFavoriteForUndo(first.id)!!
        assertEquals(1, removedFav.index)
        store.addFavorite("Dropped pin", madrid)
        store.restoreFavorite(removedFav.item, removedFav.index)
        store.restoreFavorite(removedFav.item, 0) // Idempotent repeat
        assertEquals(listOf("Paris", "Madrid"), store.library.value.favorites.map { it.name })
        assertEquals(listOf("Work", "Spain"), store.library.value.favorites[1].tags)

        // Route atomic delete + same-path re-save + Undo deduplicates and restores index.
        val path = listOf(RoutePoint(madrid.lat, madrid.lng), RoutePoint(paris.lat, paris.lng))
        val r1 = store.saveRoute(SavedRoute("", "Commute", path = path))
        store.saveRoute(SavedRoute("", "Other", path = listOf(RoutePoint(tokyo.lat, tokyo.lng), RoutePoint(paris.lat, paris.lng))))
        val removedRoute = store.removeRouteForUndo(r1.id)!!
        assertEquals(1, removedRoute.index)
        store.saveRoute(SavedRoute("", "Duplicate", path = path))
        store.restoreRoute(removedRoute.item, removedRoute.index)
        assertEquals(listOf("Other", "Commute"), store.library.value.routes.map { it.name })

        // Routine atomic delete + Undo preserves schedule and index.
        val sched = Schedule(minute = 8 * 60 + 30, days = setOf(1, 3, 5), on = true)
        val rt1 = store.saveRoutine(Routine("", "Weekday", steps = listOf(Step(place = first)), schedule = sched))
        store.saveRoutine(Routine("", "Weekend", steps = listOf(Step(place = first))))
        val removedRoutine = store.removeRoutineForUndo(rt1.id)!!
        assertEquals(0, removedRoutine.index)
        store.restoreRoutine(removedRoutine.item, removedRoutine.index)
        assertEquals(listOf("Weekday", "Weekend"), store.library.value.routines.map { it.name })
        assertEquals(sched, store.library.value.routines[0].schedule)

        // Single history delete + Undo restores exact index and dedupes re-recorded twins.
        store.recordPlace("Tokyo", tokyo)
        store.recordPlace("Paris", paris)
        store.recordPlace("Madrid", madrid)
        val targetHist = store.library.value.history[1] // Paris
        val removedHist = store.removeHistoryForUndo(targetHist.id)!!
        assertEquals(1, removedHist.index)
        store.recordPlace("Paris newer", paris)
        store.restoreHistoryEntry(removedHist.item, removedHist.index)
        assertEquals(listOf("Madrid", "Paris", "Tokyo"), store.library.value.history.map { it.name })
    }

    @Test fun `pinpoint store persists lastPaused without redundant disk flushes`() {
        val queued = ArrayList<Runnable>()
        val store = PinpointStore(folder.root, { r -> queued += r })
        assertFalse(store.prefs.value.lastPaused)

        // Setting same value is a no-op (zero disk flush).
        store.setLastPaused(false)
        assertEquals(0, queued.size)

        store.setLastPaused(true)
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertTrue(PinpointStore(folder.root, { it.run() }).prefs.value.lastPaused)

        store.setLastPaused(true)
        assertEquals(0, queued.size)

        store.setLastPaused(false)
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertFalse(PinpointStore(folder.root, { it.run() }).prefs.value.lastPaused)
    }

    @Test fun `pinpoint store salvages schema-drifted library, cleans orphan tmp and guards NaN or blank ids`() {
        val dir = folder.newFolder("salvage")
        val orphanTmp = File(dir, "library.json.tmp").apply { writeText("half-written") }
        File(dir, "library.json").writeText(
            """
            {
              "favorites": [
                {"id": "ok1", "name": "Madrid", "at": {"lat": 40.4168, "lng": -3.7038}, "savedAt": 100, "tags": ["Home"]},
                {"id": "broken", "name": null, "at": {}},
                {"id": "badCoord", "name": "Mars", "at": {"lat": 999.0, "lng": 0.0}}
              ],
              "routes": [
                {"id": "r1", "name": "Walk", "path": [{"lat": 40.0, "lng": -3.0}, {"lat": 40.01, "lng": -3.01}]},
                {"id": "rBad", "name": "Broken"}
              ]
            }
            """.trimIndent(),
        )

        val store = PinpointStore(dir, { it.run() })
        assertFalse("orphan .tmp must be cleaned on startup", orphanTmp.exists())
        assertTrue("original damaged file preserved for rescue", File(dir, "library.json.damaged").exists())
        assertEquals(listOf("Madrid"), store.library.value.favorites.map { it.name })
        assertEquals(listOf("Walk"), store.library.value.routes.map { it.name })

        // Invalid NaN/out-of-range mutations are safely ignored and NaN settings never crash save().
        store.addFavorite("Bad", LatLng(Double.NaN, 0.0))
        store.recordPlace("Bad", LatLng(95.0, 0.0))
        assertEquals(1, store.library.value.favorites.size)
        assertTrue(store.library.value.history.isEmpty())
        store.updateSettings { it.copy(accuracyM = Double.NaN) }
        assertFalse("failed serialization must clean temp file", File(dir, "prefs.json.tmp").exists())
        store.updateSettings { it.copy(accuracyM = 12.0) }

        // Whitespace routine ID is trimmed and replaced with a fresh generated ID.
        val savedRt = store.saveRoutine(Routine("   ", "Trimmed", steps = listOf(Step(place = store.library.value.favorites.first()))))
        assertTrue(savedRt.id.isNotBlank())

        // Reopen cleanly from the repaired library.json.
        val reopened = PinpointStore(dir, { it.run() })
        assertEquals(listOf("Madrid"), reopened.library.value.favorites.map { it.name })
        assertEquals(12.0, reopened.prefs.value.settings.accuracyM, 0.0)
    }

    @Test fun `disk tile cache concurrent put and setMaxBytes shrink strictly honors budget`() {
        val dir = folder.newFolder("tiles_shrink_race")
        val cache = DiskTileCache(dir, maxBytes = 1_000L)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val latch = CountDownLatch(4)
            repeat(3) { w ->
                pool.execute {
                    try {
                        repeat(40) { i ->
                            cache.put("clean/$w/$i", ByteArray(250) { i.toByte() })
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            pool.execute {
                try {
                    repeat(20) { i ->
                        cache.setMaxBytes(if (i % 2 == 0) 150L else 600L)
                        Thread.yield()
                    }
                    cache.setMaxBytes(150L)
                } finally {
                    latch.countDown()
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertTrue(
                "sizeBytes (${cache.sizeBytes}) must never exceed maxBytes (${cache.maxBytes})",
                cache.sizeBytes <= cache.maxBytes,
            )
            cache.clear()
            assertEquals(0L, cache.sizeBytes)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `pinpoint store salvages prefs on corrupt field and coerces future enum values in offlineRegions`() {
        val dir = folder.newFolder("prefs_salvage")
        File(dir, "prefs.json").writeText(
            """
            {
              "settings": {
                "theme": "DARK",
                "units": "IMPERIAL",
                "accuracyM": 18.0,
                "commands": true,
                "corruptField": {"bad": [1,2]}
              },
              "lastPlace": {"id": "last", "name": "Donostia", "at": {"lat": 43.3183, "lng": -1.9812}},
              "lastPaused": true,
              "mocking": true,
              "held": {"id": "last", "name": "Trip", "at": {"lat": 1.5, "lng": 2.5}},
              "heldAlong": {"distance": 0.25, "time": 0.5},
              "camera": "not-an-object",
              "offlineRegions": [
                {
                  "id": "reg1",
                  "name": "Bay",
                  "layer": "FUTURE_LAYER",
                  "detail": "ULTRA_8K",
                  "bounds": {"leftX": 0.49, "topY": 0.36, "rightX": 0.50, "bottomY": 0.37, "center": {"lat": 43.3183, "lng": -1.9812}, "zoom": 13.0},
                  "minZoom": 10,
                  "maxZoom": 14,
                  "tileCount": 20,
                  "bytes": 50000,
                  "savedAt": 1000
                },
                {"id": "brokenRegion", "bounds": "bad"}
              ]
            }
            """.trimIndent(),
        )

        val store = PinpointStore(dir, { it.run() })
        assertTrue("damaged prefs.json should be quarantined for rescue", File(dir, "prefs.json.damaged").exists())
        val prefs = store.prefs.value
        assertEquals(ThemeMode.DARK, prefs.settings.theme)
        assertEquals(Units.IMPERIAL, prefs.settings.units)
        assertEquals(18.0, prefs.settings.accuracyM, 0.0)
        assertTrue(prefs.settings.commands)
        assertEquals("Donostia", prefs.lastPlace?.name)
        assertTrue(prefs.lastPaused)
        assertTrue(prefs.injecting)
        assertEquals(LatLng(1.5, 2.5), prefs.held?.at)
        assertEquals(RouteProgress(0.25, 0.5), prefs.heldAlong)
        assertNull(prefs.camera)
        assertEquals(1, prefs.offlineRegions.size)
        assertEquals(MapLayer.STANDARD, prefs.offlineRegions.single().layer)
        assertEquals(OfflineDetail.STREETS, prefs.offlineRegions.single().detail)

        // Repaired prefs.json reloads cleanly on next startup.
        val reopened = PinpointStore(dir, { it.run() })
        assertEquals(ThemeMode.DARK, reopened.prefs.value.settings.theme)
        assertEquals("Donostia", reopened.prefs.value.lastPlace?.name)
        assertEquals(1, reopened.prefs.value.offlineRegions.size)
    }

    @Test fun `disk tile cache cold-start put on full directory never evicts newly written tile`() {
        val dir = folder.newFolder("cold_full_put")
        // Pre-populate 4 tiles (400 bytes each = 1,600 bytes) with a future mtime so a cold put() loses mtime ties.
        val futureTime = System.currentTimeMillis() + 60_000L
        val sub = File(dir, "clean/10").apply { mkdirs() }
        for (i in 0 until 4) {
            val f = File(sub, "$i.png")
            f.writeBytes(ByteArray(400) { i.toByte() })
            f.setLastModified(futureTime)
        }

        // Open a brand-new cold cache (loaded = false) with a 1,000-byte budget and immediately put() a new 400-byte tile.
        val cache = DiskTileCache(dir, maxBytes = 1_000L)
        val freshBytes = ByteArray(400) { 0x7A }
        cache.put("clean/10/fresh.png", freshBytes)

        val got = cache.get("clean/10/fresh.png")
        assertNotNull("newly written tile must survive cold-start eviction", got)
        assertEquals(400, got!!.bytes.size)
        assertEquals(0x7A.toByte(), got.bytes[0])
        assertTrue("sizeBytes (${cache.sizeBytes}) must stay within budget (${cache.maxBytes})", cache.sizeBytes <= cache.maxBytes)

        val diskTotal = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        assertEquals("sizeBytes must match actual bytes on disk", diskTotal, cache.sizeBytes)
    }

    @Test fun `pinpoint store cleans tmp on live save failure and retries, and disk tile cache keeps exact size under same-key race`() {
        // 1. Live PinpointStore save() failure (target blocked by non-empty dir -> renameTo fails) deletes .tmp and retries cleanly.
        val storeDir = folder.newFolder("write_fail_retry")
        val store = PinpointStore(storeDir, { it.run() })
        val madrid = LatLng(40.4168, -3.7038)
        val paris = LatLng(48.8566, 2.3522)
        val tokyo = LatLng(35.6762, 139.6503)
        store.addFavorite("Madrid", madrid)
        val libFile = File(storeDir, "library.json")
        assertTrue(libFile.isFile)

        // Replace library.json with a non-empty directory so atomic renameTo(libFile) fails.
        assertTrue(libFile.delete())
        assertTrue(libFile.mkdir())
        File(libFile, "blocker").writeText("locked")
        store.addFavorite("Paris", paris)
        assertFalse("failed save must not leave orphan library.json.tmp", File(storeDir, "library.json.tmp").exists())

        // Unblock library.json and save another edit: all 3 favorites persist cleanly.
        libFile.deleteRecursively()
        store.addFavorite("Tokyo", tokyo)
        assertFalse(File(storeDir, "library.json.tmp").exists())
        val reloaded = PinpointStore(storeDir, { it.run() })
        assertEquals(listOf("Tokyo", "Paris", "Madrid"), reloaded.library.value.favorites.map { it.name })

        // 2. Concurrent same-key variable-size put() keeps sizeBytes strictly equal to actual file bytes on disk.
        val tileDir = folder.newFolder("same_key_size_race")
        val cache = DiskTileCache(tileDir, maxBytes = 10_000L)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val latch = CountDownLatch(4)
            repeat(4) { worker ->
                pool.execute {
                    try {
                        repeat(50) { i ->
                            val size = if ((worker + i) % 2 == 0) 120 else 480
                            cache.put("clean/10/shared.png", ByteArray(size) { (worker + i).toByte() })
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            val diskFiles = tileDir.walkTopDown().filter { it.isFile }.toList()
            assertTrue("no orphan .tmp files allowed", diskFiles.none { it.name.endsWith(".tmp") })
            val diskTotal = diskFiles.sumOf { it.length() }
            assertEquals("sizeBytes must match actual winning file length on disk", diskTotal, cache.sizeBytes)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `applyBackup replace clears stale persisted prefs run when routine is removed or changed`() {
        val dir = folder.newFolder("backup_run_clear")
        val store = PinpointStore(dir, { it.run() })
        val home = Place("p1", "Home", LatLng(40.4168, -3.7038))
        val work = Place("p2", "Work", LatLng(40.4268, -3.7038))
        val oldRoutine = store.saveRoutine(Routine("rt-old", "Old", steps = listOf(Step(home, minutes = 30))))
        store.updatePrefs { it.copy(run = RoutineRun(oldRoutine, step = 0, until = 999_999L)) }
        assertNotNull(store.prefs.value.run)

        // REPLACE backup removes rt-old and installs rt-new -> stale prefs.run must be cleared atomically.
        val newRoutine = Routine("rt-new", "New", steps = listOf(Step(work, minutes = 45)))
        val replaceBackup = BackupDocument(
            format = PinpointBackup.FORMAT,
            version = 1,
            routines = listOf(newRoutine),
        )
        store.applyBackup(replaceBackup, BackupSelection(favorites = false, routes = false, routines = true, settings = false), BackupMode.REPLACE)
        assertNull("stale prefs.run must be cleared after routine REPLACE", store.prefs.value.run)
        assertNull(PinpointStore(dir, { it.run() }).prefs.value.run)

        // MERGE backup that leaves rt-new untouched preserves its active prefs.run.
        store.updatePrefs { it.copy(run = RoutineRun(newRoutine, step = 0, until = 888_888L)) }
        val mergeBackup = BackupDocument(
            format = PinpointBackup.FORMAT,
            version = 1,
            routines = listOf(Routine("rt-extra", "Extra", steps = listOf(Step(home, minutes = 10)))),
        )
        store.applyBackup(mergeBackup, BackupSelection(favorites = false, routes = false, routines = true, settings = false), BackupMode.MERGE)
        assertEquals("rt-new", store.prefs.value.run?.routine?.id)
    }

    @Test fun `library filter handles 1000 favorites and 150 routes quickly across tags search and sorting`() {
        val favorites = (0 until 1_000).map { i ->
            val name = when (i) {
                0 -> "Álvaro Plaza"
                1 -> "Beta Park"
                else -> "Café Spot $i"
            }
            val tags = if (i % 5 == 0) emptyList() else listOf("Tag${i % 10}", "City")
            Place("f$i", name, LatLng(40.0 + i * 0.001, -3.0 - i * 0.001), savedAt = i.toLong(), tags = tags)
        }
        val routes = (0 until 150).map { i ->
            SavedRoute(
                id = "r$i",
                name = if (i == 0) "Élite Loop" else "Route $i",
                path = listOf(RoutePoint(40.0, -3.0), RoutePoint(40.01 + i * 0.0001, -3.01)),
                savedAt = i.toLong(),
            )
        }

        val t0 = System.nanoTime()
        val tags = LibraryFilter.collectTags(favorites)
        val filteredFavs = LibraryFilter.filterFavorites(favorites, "cafe 99")
        val sortedFavs = LibraryFilter.sortFavorites(favorites, LibrarySort.NAME_ASC)
        val filteredRoutes = LibraryFilter.filterRoutes(routes, "elite")
        val sortedRoutes = LibraryFilter.sortRoutes(routes, LibrarySort.NAME_ASC)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertTrue("1000 favorites + 150 routes filter/sort took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertEquals("City", tags.first().tag)
        assertEquals(800, tags.first().count)
        assertTrue(filteredFavs.any { it.id == "f99" })
        assertEquals("Álvaro Plaza", sortedFavs.first().name)
        assertEquals("Beta Park", sortedFavs[1].name)
        assertEquals(listOf("r0"), filteredRoutes.map { it.id })
        assertEquals("Élite Loop", sortedRoutes.first().name)
    }

    @Test
    fun areasSavedForOfflineUseAreTheLastToGo() = runBlocking {
        val dir = File.createTempFile("tiles", "saved").apply { delete(); mkdirs() }
        try {
            val cache = DiskTileCache(dir, maxBytes = 400, initiallySaved = { setOf("clean/1/0/0", "clean/1/0/1") })
            val tile = ByteArray(100) { 1 }
            for (key in listOf("clean/1/0/0", "clean/1/0/1", "clean/9/1/1", "clean/9/1/2", "clean/9/1/3", "clean/9/1/4")) cache.put(key, tile)
            assertTrue(cache.contains("clean/1/0/0") && cache.contains("clean/1/0/1"))
            assertFalse(cache.contains("clean/9/1/1"))
            cache.keepingArriving(setOf("clean/5/0/0", "clean/5/0/1")) {
                cache.put("clean/5/0/0", tile)
                cache.put("clean/5/0/1", tile)
                cache.put("clean/9/1/5", tile)
            }
            assertTrue(cache.contains("clean/5/0/0") && cache.contains("clean/5/0/1"))
            // Once the area is deleted, its parts are like any other.
            cache.keepSaved(emptySet())
            cache.put("clean/9/1/6", tile)
            cache.put("clean/9/1/7", tile)
            cache.put("clean/9/1/8", tile)
            assertFalse(cache.contains("clean/5/0/0") && cache.contains("clean/5/0/1"))
            assertTrue(cache.sizeBytes <= 400)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun droppedPinsInSavedRoutinesGetTheirNameLate() {
        val store = PinpointStore(folder.newFolder("names"), { it.run() })
        val pin = Place("", "Dropped pin", LatLng(48.85, 2.35))
        val other = Place("", "Dropped pin", LatLng(48.86, 2.36))
        val auto = store.saveRoutine(Routine(name = "Dropped pin, Dropped pin", steps = listOf(Step(place = pin), Step(place = other))))
        val own = store.saveRoutine(Routine(name = "Evenings", steps = listOf(Step(place = pin))))
        store.nameSteps(pin, "Rue de Rivoli")
        val routines = store.library.value.routines.associateBy { it.id }
        assertEquals("Rue de Rivoli, Dropped pin", routines.getValue(auto.id).name)
        assertEquals(listOf("Rue de Rivoli", "Dropped pin"), routines.getValue(auto.id).steps.map { it.name })
        assertEquals("Evenings", routines.getValue(own.id).name)
        assertEquals("Rue de Rivoli", routines.getValue(own.id).steps.single().name)
    }

    @Test
    fun savedAreasStayWhenTheyFillTheCache() = runBlocking {
        val dir = File.createTempFile("tiles", "full").apply { delete(); mkdirs() }
        try {
            val area = setOf("clean/1/0/0", "clean/1/0/1", "clean/1/1/0")
            val cache = DiskTileCache(dir, maxBytes = 300, initiallySaved = { area })
            val tile = ByteArray(100) { 1 }
            area.forEach { cache.put(it, tile) }
            // Nothing passing by finds a place, on disk either.
            cache.put("clean/9/1/1", tile)
            assertFalse(cache.contains("clean/9/1/1"))
            assertFalse(File(dir, "clean/9/1/1").exists())
            cache.keepingArriving(setOf("clean/5/0/0")) { cache.put("clean/5/0/0", tile) }
            assertFalse(cache.contains("clean/5/0/0"))
            // An area stays protected after its download, while it is being named.
            cache.setMaxBytes(400)
            cache.keepingArriving(setOf("clean/5/0/0")) {
                cache.keepingArriving(setOf("clean/5/0/0")) { cache.put("clean/5/0/0", tile) }
                cache.put("clean/9/1/1", tile)
                assertTrue(cache.contains("clean/5/0/0"))
            }
            cache.setMaxBytes(100)
            assertTrue(area.all(cache::contains))
            assertEquals(300L, cache.stats().savedBytes)
            // The same after a restart.
            assertTrue(DiskTileCache(dir, maxBytes = 100, initiallySaved = { area }).let { again -> area.all(again::contains) })

            cache.setMaxBytes(1000)
            cache.put("clean/9/1/1", tile)
            cache.put("topo/1/0/0", tile)
            assertEquals(1, cache.clearPrefixes(setOf("clean")))
            cache.clear()
            assertEquals(3, cache.stats().tileCount)
            cache.keepSaved(emptySet())
            cache.clear()
            assertEquals(0L, cache.sizeBytes)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `disk tile cache spares arriving tiles on clear, isolates prefix clears, and unwinds arriving on failure`() = runBlocking {
        val dir = folder.newFolder("tiles_arriving_prefix")
        val cache = DiskTileCache(dir, maxBytes = 10_000L)
        val tile = ByteArray(120) { 7 }

        // Clearing an unrelated prefix does not abort arriving or other-prefix tiles.
        cache.put("elevation/1/0/0", tile)
        cache.keepingArriving(setOf("clean/1/0/0")) {
            cache.put("clean/1/0/0", tile)
            assertEquals(1, cache.clearPrefixes(setOf("elevation")))
            assertTrue("arriving vector tile must survive unrelated prefix clear", cache.contains("clean/1/0/0"))
            // Full clear with no saved areas yet still spares arriving tiles instead of wiping the directory.
            cache.put("topo/1/0/0", tile)
            cache.clear()
            assertTrue("arriving vector tile must survive clear()", cache.contains("clean/1/0/0"))
            assertFalse("unsaved non-arriving tile is cleared", cache.contains("topo/1/0/0"))
            // Arriving-only tiles are not counted in savedBytes until keepSaved promotes them.
            assertEquals(0L, cache.stats().savedBytes)
            assertEquals(120L, cache.stats().totalBytes)
        }

        // Exception inside keepingArriving still removes arriving protection in finally.
        val thrown = runCatching {
            cache.keepingArriving(setOf("clean/2/0/0")) {
                cache.put("clean/2/0/0", tile)
                throw IllegalStateException("simulated download failure")
            }
        }.isFailure
        assertTrue(thrown)
        cache.clear()
        assertEquals("aborted arriving keys must not leak eviction immunity", 0L, cache.sizeBytes)

        // Concurrent clearPrefixes on one bucket never drops in-flight puts on another bucket.
        val pool = Executors.newFixedThreadPool(3)
        try {
            val done = CountDownLatch(2)
            val lost = java.util.concurrent.atomic.AtomicInteger(0)
            pool.execute {
                try {
                    repeat(60) { i ->
                        cache.put("elevation/1/0/$i", tile)
                        cache.clearPrefixes(setOf("elevation"))
                    }
                } finally {
                    done.countDown()
                }
            }
            pool.execute {
                try {
                    repeat(60) { i ->
                        val key = "clean/5/0/$i"
                        cache.put(key, tile)
                        if (!cache.contains(key)) lost.incrementAndGet()
                    }
                } finally {
                    done.countDown()
                }
            }
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals("clearing elevation must never invalidate clean writes", 0, lost.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `disk tile cache removeUnsaved, quota enforcement for partial saved areas, and concurrent remove-put consistency`() = runBlocking {
        val dir = folder.newFolder("tiles_v1524")
        val cache = DiskTileCache(dir, maxBytes = 300L)
        val tile = ByteArray(100) { 3 }

        // 1. Partial saved region quota: brand-new missing tiles cannot push total above limitBytes,
        // while an in-place refresh of an already-cached saved tile is still spared.
        assertTrue(cache.put("clean/1/0/0", tile))
        assertTrue(cache.put("clean/1/0/1", tile))
        assertTrue(cache.put("clean/1/0/2", tile))
        cache.keepSaved(setOf("clean/1/0/0", "clean/1/0/1", "clean/1/0/2", "clean/1/0/missing"))
        assertFalse("new missing tile in savedKeys must not exceed budget", cache.put("clean/1/0/missing", tile))
        assertEquals(300L, cache.sizeBytes)
        assertFalse(cache.contains("clean/1/0/missing"))
        assertTrue("in-place refresh of cached saved tile succeeds", cache.put("clean/1/0/0", ByteArray(110) { 9 }))
        assertEquals(310L, cache.sizeBytes)

        // 2. removeUnsaved spares saved and arriving keys while deleting unprotected keys.
        cache.setMaxBytes(1_000L)
        assertTrue(cache.put("clean/1/0/free", tile))
        cache.keepingArriving(setOf("clean/1/0/arriving")) {
            assertTrue(cache.put("clean/1/0/arriving", tile))
            val removed = cache.removeUnsaved(listOf("clean/1/0/0", "clean/1/0/arriving", "clean/1/0/free"))
            assertEquals(1, removed)
            assertTrue("saved tile spared", cache.contains("clean/1/0/0"))
            assertTrue("arriving tile spared", cache.contains("clean/1/0/arriving"))
            assertFalse("unprotected tile deleted", cache.contains("clean/1/0/free"))
        }

        // 3. Concurrent remove() and put() on the same key must never leave phantom metadata without a backing file.
        val raceDir = folder.newFolder("tiles_race_unlink")
        val raceCache = DiskTileCache(raceDir, maxBytes = 100_000L)
        val pool = Executors.newFixedThreadPool(2)
        val phantom = java.util.concurrent.atomic.AtomicInteger(0)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            val f1 = pool.submit {
                repeat(200) { i ->
                    val k = "clean/10/0/${i % 4}"
                    raceCache.put(k, ByteArray(64) { i.toByte() })
                }
                stop.set(true)
            }
            val f2 = pool.submit {
                while (!stop.get()) {
                    for (j in 0 until 4) raceCache.remove(listOf("clean/10/0/$j"))
                }
            }
            f1.get(10, TimeUnit.SECONDS)
            f2.get(10, TimeUnit.SECONDS)
            // After quiescence, every key present in index must have a readable backing file on disk.
            for (j in 0 until 4) {
                val k = "clean/10/0/$j"
                if (raceCache.contains(k) && raceCache.get(k) == null) phantom.incrementAndGet()
            }
            assertEquals("no phantom metadata entries after concurrent remove/put", 0, phantom.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun pinpointStoreRestoreHistoryMergesDedupesCapsAndSalvagePrefsDropsOrphanHeldAlongAndBadRun() {
        var clockMs = 100L
        val storeDir = folder.newFolder("store-restore-salvage")
        val store = PinpointStore(storeDir, { it.run() }, clock = { clockMs })

        val paris = LatLng(48.8566, 2.3522)
        val parisNear = LatLng(48.85661, 2.3522) // ~1.1 m away
        val madrid = LatLng(40.4168, -3.7038)
        val tokyo = LatLng(35.6762, 139.6503)
        val tripPath = listOf(RoutePoint(40.0, -3.0), RoutePoint(40.01, -3.0))

        clockMs = 200L
        store.recordPlace("Paris", paris)
        clockMs = 150L
        store.recordRoute(SavedRoute("rt1", "Trip", path = tripPath))

        // 1. restoreHistory merges, deduplicates nearby places and same-path routes, and sorts newest first.
        store.restoreHistory(
            listOf(
                HistoryEntry("old-paris", "Old Paris", parisNear, usedAt = 100L),
                HistoryEntry("new-madrid", "Madrid", madrid, usedAt = 300L),
                HistoryEntry("dup-trip", "Trip Copy", tripPath.first().latLng, usedAt = 120L, route = SavedRoute("rt2", "Trip Copy", path = tripPath)),
                HistoryEntry("old-tokyo", "Tokyo", tokyo, usedAt = 50L),
            ),
        )
        assertEquals(listOf("Madrid", "Paris", "Trip", "Tokyo"), store.library.value.history.map { it.name })

        // Merging 40 live + 30 restored distinct entries caps strictly at MAX_HISTORY with highest usedAt retained.
        store.clearHistory()
        for (i in 1..40) {
            clockMs = i.toLong() * 10L
            store.recordPlace("Live-$i", LatLng(10.0 + i * 0.1, 10.0))
        }
        val extra = (41..70).map { i ->
            HistoryEntry("rest-$i", "Rest-$i", LatLng(20.0 + i * 0.1, 20.0), usedAt = i.toLong() * 10L)
        }
        store.restoreHistory(extra)
        val capped = store.library.value.history
        assertEquals(PinpointStore.MAX_HISTORY, capped.size)
        assertEquals(700L, capped.first().usedAt)
        assertEquals(210L, capped.last().usedAt)

        // 2. applyBackup preserves synthetic id="" RoutineRun on REPLACE, but clears saved RoutineRun whose steps changed.
        val home = Place("h", "Home", madrid)
        val work = Place("w", "Work", paris)
        val syntheticRun = RoutineRun(Routine(id = "", name = "Ad-hoc", steps = listOf(Step(home))), step = 0, until = 999L)
        store.updatePrefs { it.copy(run = syntheticRun) }
        store.applyBackup(
            BackupDocument(format = PinpointBackup.FORMAT, version = PinpointBackup.CURRENT_VERSION, exportedAt = 1L, routines = emptyList()),
            BackupSelection(favorites = false, routes = false, routines = true, settings = false),
            BackupMode.REPLACE,
        )
        assertEquals(syntheticRun, store.prefs.value.run)

        val savedRoutine = store.saveRoutine(Routine(id = "rt-saved", name = "Daily", steps = listOf(Step(home))))
        store.updatePrefs { it.copy(run = RoutineRun(savedRoutine, step = 0, until = 999L)) }
        val modifiedRoutine = savedRoutine.copy(steps = listOf(Step(work)))
        store.applyBackup(
            BackupDocument(format = PinpointBackup.FORMAT, version = PinpointBackup.CURRENT_VERSION, exportedAt = 2L, routines = listOf(modifiedRoutine)),
            BackupSelection(favorites = false, routes = false, routines = true, settings = false),
            BackupMode.REPLACE,
        )
        assertNull("changing steps of active saved routine must clear prefs.run", store.prefs.value.run)

        // 3. salvagePrefs drops orphan heldAlong, out-of-bounds run.step, invalid offlineRegions, and corrupt camera while keeping valid fields.
        val salvageDir = folder.newFolder("store-salvage")
        File(salvageDir, "prefs.json").writeText(
            """
            {
              "camera": "bad",
              "askedLocation": true,
              "held": {"id":"last","name":"Broken","at":{"lat":999.0,"lng":0.0}},
              "heldAlong": {"distance":0.5,"time":0.5},
              "run": {
                "routine": {"id":"r1","name":"Bad","steps":[{"place":{"id":"p","name":"Home","at":{"lat":40.0,"lng":-3.0}}}]},
                "step": 5
              },
              "offlineRegions": [
                {
                  "id":"reg1","name":"Broken","layer":"STANDARD","detail":"STREETS",
                  "bounds":{"minX":0.1,"minY":0.1,"maxX":0.2,"maxY":0.2,"center":{"lat":999.0,"lng":0.0},"zoom":12.0},
                  "minZoom":10,"maxZoom":14,"tileCount":5,"bytes":100,"savedAt":1000
                }
              ]
            }
            """.trimIndent(),
        )
        val salvaged = PinpointStore(salvageDir, { it.run() })
        assertTrue(salvaged.prefs.value.askedLocation)
        assertNull(salvaged.prefs.value.camera)
        assertNull(salvaged.prefs.value.held)
        assertNull(salvaged.prefs.value.heldAlong)
        assertNull(salvaged.prefs.value.run)
        assertTrue(salvaged.prefs.value.offlineRegions.isEmpty())
    }
}

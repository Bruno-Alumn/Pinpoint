package io.github.brunoalumn.pinpoint.data

import io.github.brunoalumn.pinpoint.core.LatLng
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
}

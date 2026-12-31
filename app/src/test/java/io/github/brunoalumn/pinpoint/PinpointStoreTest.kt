package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PinpointStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_000L
    private var ids = 0
    private lateinit var store: PinpointStore

    private val madrid = LatLng(40.4168, -3.7038)
    private val paris = LatLng(48.8566, 2.3522)
    private fun open() = PinpointStore(folder.root, { it.run() }, { now++ }, { "id${ids++}" })
    private fun route(name: String, vararg p: LatLng) =
        SavedRoute("", name, path = p.map { RoutePoint(it.lat, it.lng) }, loop = LoopMode.PING_PONG, speedKmh = 20.0)

    @Before fun setUp() {
        store = open()
    }

    @Test fun `everything survives a restart`() {
        store.addFavorite("Home", madrid)
        store.saveRoute(route("Trip", madrid, paris))
        store.recordPlace("Paris", paris)
        store.recordRoute(route("Trip", madrid, paris))
        store.updateSettings { it.copy(accuracyM = 12.0, layer = MapLayer.TERRAIN) }
        val again = open()
        assertEquals(store.library.value, again.library.value)
        assertEquals(store.prefs.value, again.prefs.value)
        assertEquals(LoopMode.PING_PONG, again.library.value.routes.single().loop)
        assertEquals("Trip", again.library.value.history.first().route?.name)
    }

    @Test fun `saving the same spot renames the favorite`() {
        val first = store.addFavorite("Sol", madrid)
        val second = store.addFavorite("Puerta del Sol", LatLng(40.41680001, -3.7038))
        assertEquals(first.id, second.id)
        assertEquals("Puerta del Sol", store.library.value.favorites.single().name)
        assertNotNull(store.favoriteAt(madrid))
        assertNull(store.favoriteAt(paris))
    }

    @Test fun `favorites can be edited removed and restored`() {
        store.addFavorite("A", madrid)
        val b = store.addFavorite("B", paris)
        store.updateFavorite(b.id, "  Le   Paris ", LatLng(48.86, 2.35))
        assertEquals("Le Paris", store.library.value.favorites[0].name)
        assertEquals(48.86, store.library.value.favorites[0].at.lat, 0.0)
        val removed = store.library.value.favorites[1]
        store.removeFavorite(removed.id)
        store.restoreFavorite(removed, 1)
        store.restoreFavorite(removed, 0)
        assertEquals(listOf("Le Paris", "A"), store.library.value.favorites.map { it.name })
    }

    @Test fun `moving a favorite onto another merges them`() {
        store.addFavorite("A", madrid)
        val b = store.addFavorite("B", paris)
        store.updateFavorite(b.id, "B", madrid)
        assertEquals("B", store.library.value.favorites.single().name)
    }

    @Test fun `blank and endless names are tidied`() {
        assertEquals("Unnamed", store.addFavorite("   ", madrid).name)
        assertEquals(80, store.addFavorite("x".repeat(500), paris).name.length)
    }

    @Test fun `favorite tags persist normalize and survive legacy decoding`() {
        val saved = store.addFavorite("Office", madrid, listOf(" #Work ", "work", "Daily"))
        assertEquals(listOf("Work", "Daily"), saved.tags)

        // Updating name/coords with tags=null keeps existing tags (e.g. reverse geocoder rename).
        store.updateFavorite(saved.id, "Main Office", madrid)
        assertEquals(listOf("Work", "Daily"), store.library.value.favorites.single().tags)

        // Saving the same spot again without tags preserves existing tags.
        store.addFavorite("HQ", madrid)
        assertEquals(listOf("Work", "Daily"), store.library.value.favorites.single().tags)

        // Explicit tag update persists across restart.
        store.setFavoriteTags(saved.id, listOf("Travel", "Spain"))
        val reloaded = open()
        assertEquals(listOf("Travel", "Spain"), reloaded.library.value.favorites.single().tags)

        // Removing and restoring preserves tags.
        val snapshot = reloaded.library.value.favorites.single()
        reloaded.removeFavorite(snapshot.id)
        reloaded.restoreFavorite(snapshot, 0)
        assertEquals(listOf("Travel", "Spain"), reloaded.library.value.favorites.single().tags)

        // Legacy v1.4.0 library.json without a tags field decodes cleanly with empty tags.
        File(folder.root, "library.json").writeText(
            """{"favorites":[{"id":"legacy","name":"Old Spot","at":{"lat":40.4168,"lng":-3.7038},"savedAt":100}]}""",
        )
        val upgraded = open()
        val legacy = upgraded.library.value.favorites.single()
        assertEquals("Old Spot", legacy.name)
        assertTrue(legacy.tags.isEmpty())
    }

    @Test fun `the same route is stored once`() {
        val first = store.saveRoute(route("Trip", madrid, paris))
        val renamed = store.saveRoute(route("Holiday", madrid, paris))
        assertEquals(first.id, renamed.id)
        store.saveRoute(first.copy(name = "Changed", speedKmh = 60.0))
        assertEquals(60.0, store.library.value.routes.single().speedKmh, 0.0)
        val other = store.saveRoute(route("Back", paris, madrid))
        assertNotEquals(first.id, other.id)
        store.renameRoute(other.id, "Return")
        assertEquals(listOf("Return", "Changed"), store.library.value.routes.map { it.name })
        store.removeRoute(first.id)
        assertEquals("Return", store.library.value.routes.single().name)
    }

    @Test fun `history moves repeats to the top`() {
        store.recordPlace("Madrid", madrid)
        store.recordPlace("Paris", paris)
        store.recordPlace("Madrid again", madrid)
        assertEquals(listOf("Madrid again", "Paris"), store.library.value.history.map { it.name })
        store.recordRoute(route("Trip", madrid, paris))
        store.recordRoute(route("Trip", madrid, paris))
        assertEquals("a route starting there is a separate entry", 3, store.library.value.history.size)
    }

    @Test fun `history is capped and can be cleared and restored`() {
        repeat(PinpointStore.MAX_HISTORY + 20) { store.recordPlace("P$it", LatLng(it * 0.1, 0.0)) }
        val full = store.library.value.history
        assertEquals(PinpointStore.MAX_HISTORY, full.size)
        assertEquals("P69", full.first().name)
        store.clearHistory()
        assertTrue(store.library.value.history.isEmpty())
        store.restoreHistory(full)
        assertEquals(full, store.library.value.history)
    }

    @Test fun `a very large damaged file is set aside whole`() {
        val good = """{"favorites":[{"id":"a","name":"Office","at":{"lat":40.0,"lng":-3.0}}],"routes":[1]"""
        File(folder.root, "library.json").writeText(good + " ".repeat(11 * 1024 * 1024) + "}")
        assertTrue(open().library.value.favorites.isEmpty())
        assertTrue(File(folder.root, "library.json.damaged").length() > 11 * 1024 * 1024)
        File(folder.root, "library.json").writeText("$good}")
        assertEquals("Office", open().library.value.favorites.single().name)
    }

    @Test fun `a damaged file is set aside`() {
        store.addFavorite("Home", madrid)
        File(folder.root, "library.json").writeText("{\"favorites\":[{")
        val again = open()
        assertTrue(again.library.value.favorites.isEmpty())
        assertTrue(File(folder.root, "library.json.damaged").exists())
        again.addFavorite("New", paris)
        assertEquals(1, open().library.value.favorites.size)
    }

    @Test fun `unknown fields and values are tolerated`() {
        File(folder.root, "prefs.json").writeText("""{"settings":{"accuracyM":9.0,"layer":"HOLOGRAM","future":1}}""")
        val settings = open().prefs.value.settings
        assertEquals(9.0, settings.accuracyM, 0.0)
        assertEquals(Settings().layer, settings.layer)
    }

    @Test fun `the tile cache evicts the least recently used`() {
        val dir = folder.newFolder("tiles")
        val cache = DiskTileCache(dir, maxBytes = 300) { now }
        cache.put("osm/1/0/0", ByteArray(100) { 1 })
        cache.put("osm/1/0/1", ByteArray(100) { 2 })
        cache.put("osm/1/1/0", ByteArray(100) { 3 })
        assertNotNull(cache.get("osm/1/0/0"))
        cache.put("osm/1/1/1", ByteArray(100) { 4 })
        assertNull("oldest unused goes first", cache.get("osm/1/0/1"))
        assertEquals(1, cache.get("osm/1/0/0")!!.bytes[0].toInt())
        assertEquals(300, cache.sizeBytes)
        cache.put("osm/1/1/1", ByteArray(50))
        assertEquals("replacing does not double count", 250, cache.sizeBytes)
        assertEquals("size is rebuilt from disk", 250, DiskTileCache(dir, 300).sizeBytes)
        cache.put("huge", ByteArray(301))
        assertNull(cache.get("huge"))
        cache.clear()
        assertEquals(0, cache.sizeBytes)
        assertNull(cache.get("osm/1/0/0"))
    }

    @Test fun `long tracks in the history never crowd out the library`() {
        val path = List(100_000) { RoutePoint(40.0 + it * 0.00001234567, -3.0, ele = 600.0) }
        open().apply {
            addFavorite("Home", LatLng(1.0, 1.0))
            recordRoute(route("Stroll", madrid, paris))
            repeat(6) { recordRoute(SavedRoute("", "Track $it", track = path, path = path.map { p -> p.copy(lng = -3.0 - it) })) }
            recordPlace("Office", LatLng(2.0, 2.0))
        }
        val history = open().library.value.history
        assertEquals("Home", open().library.value.favorites.single().name)
        assertEquals(listOf("Office", "Track 5", "Track 4", "Stroll"), history.map { it.name })
        assertFalse(File(folder.root, "library.json.damaged").exists())
    }
}

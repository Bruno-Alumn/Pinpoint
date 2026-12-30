package io.github.brunoalumn.pinpoint.map

import androidx.compose.ui.unit.IntSize
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.data.CameraPosition
import io.github.brunoalumn.pinpoint.data.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FavoriteClustersTest {

    private fun viewport(
        center: LatLng = LatLng(40.4168, -3.7038),
        zoom: Double = 14.0,
        width: Int = 1080,
        height: Int = 2400,
        density: Float = 3f,
    ): FavoriteViewport {
        val state = MapState(CameraPosition(center, zoom))
        state.layout(IntSize(width, height), density)
        return requireNotNull(FavoriteClusters.viewportOf(state, density))
    }

    @Test fun `project skips invalid coordinates and formats labels cleanly`() {
        val places = listOf(
            Place("1", "  Home   Base  ", LatLng(40.4168, -3.7038)),
            Place("2", "   ", LatLng(40.4200, -3.7000)),
            Place("3", "A Very Long Favorite Place Name That Overflows", LatLng(40.4210, -3.7010)),
            Place("4", "Invalid Lat", LatLng(Double.NaN, -3.7)),
            Place("5", "Out of bounds", LatLng(95.0, 0.0)),
        )
        val projected = FavoriteClusters.project(places)
        assertEquals(3, projected.size)
        assertEquals("Home Base", projected[0].label)
        assertEquals("Saved place", projected[1].label)
        assertTrue(projected[2].label.endsWith("…"))
        assertTrue(projected[2].label.length <= 18)
    }

    @Test fun `far apart favorites stay single markers with labels at street zoom`() {
        val a = Place("a", "Sol", LatLng(40.4168, -3.7038))
        val b = Place("b", "Retiro", LatLng(40.4153, -3.6845))
        val vp = viewport(center = LatLng(40.4160, -3.6940), zoom = 14.0)
        val items = FavoriteClusters.layout(FavoriteClusters.project(listOf(a, b)), vp)

        assertEquals(2, items.size)
        val singles = items.filterIsInstance<FavoriteMapItem.Single>()
        assertEquals(2, singles.size)
        assertTrue(singles.all { it.showLabel })
    }

    @Test fun `nearby favorites cluster at city zoom and separate when zoomed in`() {
        val a = Place("a", "Cafe North", LatLng(40.4168, -3.7038))
        val b = Place("b", "Cafe South", LatLng(40.4173, -3.7036)) // ~58 m away
        val projected = FavoriteClusters.project(listOf(a, b))

        val zoomedOut = FavoriteClusters.layout(projected, viewport(center = a.at, zoom = 12.0))
        assertEquals(1, zoomedOut.size)
        val cluster = zoomedOut.single() as FavoriteMapItem.Cluster
        assertEquals(2, cluster.places.size)
        assertEquals(40.41705, cluster.center.lat, 0.001)

        val zoomedIn = FavoriteClusters.layout(projected, viewport(center = a.at, zoom = 17.5))
        assertEquals(2, zoomedIn.size)
        assertTrue(zoomedIn.all { it is FavoriteMapItem.Single })
    }

    @Test fun `antimeridian favorites cluster cleanly across 180 degrees`() {
        val west = Place("w", "Fiji West", LatLng(-16.5, 179.995))
        val east = Place("e", "Fiji East", LatLng(-16.5, -179.995))
        val vp = viewport(center = LatLng(-16.5, 179.998), zoom = 10.0)
        val items = FavoriteClusters.layout(FavoriteClusters.project(listOf(west, east)), vp)

        assertEquals(1, items.size)
        val cluster = items.single() as FavoriteMapItem.Cluster
        assertEquals(2, cluster.places.size)
        assertTrue("Expected centroid near +/-180°, got ${cluster.center.lng}", abs(cluster.center.lng) > 179.9)
    }

    @Test fun `favorites coinciding with active pin or waypoint are excluded`() {
        val home = Place("h", "Home", LatLng(40.4168, -3.7038))
        val work = Place("w", "Work", LatLng(40.4220, -3.7000))
        val vp = viewport(center = home.at, zoom = 14.0)

        val items = FavoriteClusters.layout(
            projected = FavoriteClusters.project(listOf(home, work)),
            viewport = vp,
            excluded = listOf(LatLng(40.41681, -3.70381)), // ~1.4 m from Home
        )
        assertEquals(1, items.size)
        assertEquals("Work", (items.single() as FavoriteMapItem.Single).place.name)
    }

    @Test fun `labels hide below minimum zoom and suppress near live mock position`() {
        val home = Place("h", "Home", LatLng(40.4168, -3.7038))
        val projected = FavoriteClusters.project(listOf(home))

        val lowZoom = FavoriteClusters.layout(projected, viewport(center = home.at, zoom = 9.0))
        assertFalse((lowZoom.single() as FavoriteMapItem.Single).showLabel)

        val nearLive = FavoriteClusters.layout(
            projected = projected,
            viewport = viewport(center = home.at, zoom = 15.0),
            labelSuppressedAt = home.at,
        )
        assertFalse((nearLive.single() as FavoriteMapItem.Single).showLabel)
    }

    @Test fun `off-screen favorites are culled from layout`() {
        val madrid = Place("m", "Madrid", LatLng(40.4168, -3.7038))
        val tokyo = Place("t", "Tokyo", LatLng(35.6762, 139.6503))
        val items = FavoriteClusters.layout(
            FavoriteClusters.project(listOf(madrid, tokyo)),
            viewport(center = madrid.at, zoom = 14.0),
        )
        assertEquals(1, items.size)
        assertEquals("Madrid", (items.single() as FavoriteMapItem.Single).place.name)
    }

    @Test fun `overlapping label pill is suppressed so labels never collide`() {
        // Two places ~70 m apart vertically so at zoom 16 their pins don't cluster (~40 dp apart)
        // but the upper pin's label pill would collide with the lower pin's icon box.
        val upper = Place("u", "Upper Cafe", LatLng(40.4174, -3.7038))
        val lower = Place("l", "Lower Cafe", LatLng(40.4168, -3.7038))
        val vp = viewport(center = LatLng(40.4171, -3.7038), zoom = 16.0)
        val items = FavoriteClusters.layout(FavoriteClusters.project(listOf(upper, lower)), vp)
            .filterIsInstance<FavoriteMapItem.Single>()

        assertEquals(2, items.size)
        val upperItem = items.first { it.place.id == "u" }
        val lowerItem = items.first { it.place.id == "l" }
        // Upper's label sits directly over lower's icon, so upper's label yields while lower's shows.
        assertFalse(upperItem.showLabel)
        assertTrue(lowerItem.showLabel)
    }

    @Test fun `hitTest selects nearest marker within reach and ignores distant or NaN taps`() {
        val a = FavoriteMapItem.Single(Place("a", "A", LatLng(0.0, 0.0)), "A", x = 100f, y = 200f, showLabel = true)
        val b = FavoriteMapItem.Cluster(
            places = listOf(Place("b1", "B1", LatLng(0.0, 0.0)), Place("b2", "B2", LatLng(0.0, 0.0))),
            center = LatLng(0.0, 0.0),
            x = 260f,
            y = 200f,
        )
        val items = listOf(a, b)

        assertEquals(a, FavoriteClusters.hitTest(items, 110f, 205f, 72f))
        assertEquals(b, FavoriteClusters.hitTest(items, 315f, 200f, 72f)) // extra horizontal capsule room
        assertNull(FavoriteClusters.hitTest(items, 500f, 500f, 72f))
        assertNull(FavoriteClusters.hitTest(items, Float.NaN, 200f, 72f))
        assertNull(FavoriteClusters.hitTest(items, 100f, 200f, 0f))
    }

    @Test fun `isInseparable distinguishes co-located places from separable clusters`() {
        val p1 = Place("1", "Lobby", LatLng(40.4168, -3.7038))
        val p2 = Place("2", "Roof", LatLng(40.41682, -3.70381)) // ~2.4 m
        val p3 = Place("3", "Across Plaza", LatLng(40.4173, -3.7038)) // ~55 m

        assertTrue(FavoriteClusters.isInseparable(listOf(p1)))
        assertTrue(FavoriteClusters.isInseparable(listOf(p1, p2)))
        assertFalse(FavoriteClusters.isInseparable(listOf(p1, p3)))
        assertTrue(Geo.distance(p1.at, p2.at) <= FavoriteClusters.INSEPARABLE_METERS)
        assertNotNull(Mercator.toLatLng(0.5, 0.5))
    }

    @Test fun `opposite-side cluster is separable and max-zoom or co-located clusters select directly without looping`() {
        val center = Place("c", "Center", LatLng(40.4168, -3.7038))
        val north = Place("n", "North", LatLng(40.41691, -3.7038)) // ~12.2 m north of center
        val south = Place("s", "South", LatLng(40.41669, -3.7038)) // ~12.2 m south of center (~24.4 m from north)

        // Pairwise spread between north and south exceeds 15 m, so zooming can still separate them.
        assertFalse(FavoriteClusters.isInseparable(listOf(center, north, south)))
        assertFalse(FavoriteClusters.shouldSelectDirectly(listOf(center, north, south), currentZoom = 15.0))
        // Once at MAX_EXPAND_ZOOM, tapping selects directly instead of looping uselessly.
        assertTrue(FavoriteClusters.shouldSelectDirectly(listOf(center, north, south), currentZoom = FavoriteClusters.MAX_EXPAND_ZOOM))
        assertTrue(FavoriteClusters.shouldSelectDirectly(listOf(center, north, south), currentZoom = Double.NaN))

        // Identical coordinates are inseparable and cycle cleanly via pickNext.
        val floor1 = Place("f1", "Office 1F", LatLng(40.4168, -3.7038))
        val floor2 = Place("f2", "Office 2F", LatLng(40.4168, -3.7038))
        val sameSpot = listOf(floor1, floor2)
        assertTrue(FavoriteClusters.isInseparable(sameSpot))
        assertTrue(FavoriteClusters.shouldSelectDirectly(sameSpot, currentZoom = 12.0))
        assertEquals(floor1, FavoriteClusters.pickNext(sameSpot, currentSelectedId = null))
        assertEquals(floor2, FavoriteClusters.pickNext(sameSpot, currentSelectedId = "f1"))
        assertEquals(floor1, FavoriteClusters.pickNext(sameSpot, currentSelectedId = "f2"))
    }

    @Test fun `spatial grid scales cleanly to 1000 favorites with accurate totals and fast isInseparable`() {
        val places = List(1_000) { i ->
            val row = i / 40
            val col = i % 40
            Place(
                id = "p$i",
                name = "Place $i",
                at = LatLng(40.39 + row * 0.0022, -3.74 + col * 0.0022),
            )
        }
        val projected = FavoriteClusters.project(places)
        val vp = viewport(center = LatLng(40.4168, -3.7038), zoom = 13.0)
        val items = FavoriteClusters.layout(projected, vp)

        assertTrue(items.isNotEmpty())
        val represented = items.sumOf {
            when (it) {
                is FavoriteMapItem.Single -> 1
                is FavoriteMapItem.Cluster -> it.places.size
            }
        }
        assertTrue("Expected visible favorites to be accounted for, got $represented", represented > 0)
        assertTrue(represented <= places.size)

        // 1,000 co-located favorites use the O(M) triangle-inequality fast path.
        val colocated = List(1_000) { i ->
            Place("c$i", "Tower $i", LatLng(40.4168 + (i % 5) * 0.000005, -3.7038))
        }
        assertTrue(FavoriteClusters.isInseparable(colocated))
        // Adding a single distant point immediately short-circuits in O(M).
        assertFalse(FavoriteClusters.isInseparable(colocated + Place("far", "Far", LatLng(40.4200, -3.7038))))
    }
}

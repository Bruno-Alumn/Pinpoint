package io.github.brunoalumn.pinpoint.data

import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFilterTest {
    private val madrid = LatLng(40.4168, -3.7038)
    private val paris = LatLng(48.8566, 2.3522)
    private val tokyo = LatLng(35.6762, 139.6503)

    @Test fun `normalizeTag cleans hashes whitespace and length`() {
        assertNull(LibraryFilter.normalizeTag("   "))
        assertNull(LibraryFilter.normalizeTag("###  "))
        assertEquals("Work", LibraryFilter.normalizeTag("  ##Work  "))
        assertEquals("Coffee Shop", LibraryFilter.normalizeTag("  #Coffee   Shop "))
        assertEquals(LibraryFilter.MAX_TAG_LENGTH, LibraryFilter.normalizeTag("a".repeat(50))!!.length)
    }

    @Test fun `normalizeTags deduplicates case-insensitively and caps count`() {
        val cleaned = LibraryFilter.normalizeTags(
            listOf(" #Work ", "work", "WORK", "Home", " ", "Travel", "Food", "Errands", "Gym", "Extra"),
        )
        assertEquals(listOf("Work", "Home", "Travel", "Food", "Errands", "Gym"), cleaned)
        assertEquals(LibraryFilter.MAX_TAGS_PER_PLACE, cleaned.size)
    }

    @Test fun `parseTagInput handles comma-separated tags`() {
        assertEquals(listOf("Home", "work", "Daily"), LibraryFilter.parseTagInput("#Home, work,  Daily , home"))
    }

    @Test fun `collectTags counts distinct places per tag and sorts by frequency then name`() {
        val favorites = listOf(
            Place("1", "Office", madrid, tags = listOf("Work", "Daily", "work")),
            Place("2", "Cafe", paris, tags = listOf("Food", "work")),
            Place("3", "Apartment", tokyo, tags = listOf("Home")),
        )
        assertEquals(
            listOf(TagSummary("Work", 2), TagSummary("Daily", 1), TagSummary("Food", 1), TagSummary("Home", 1)),
            LibraryFilter.collectTags(favorites),
        )
    }

    @Test fun `suggestedTags puts user tags first then remaining defaults`() {
        val favorites = listOf(
            Place("1", "Studio", madrid, tags = listOf("Custom", "work")),
        )
        assertEquals(
            listOf("Custom", "work", "Home", "Travel", "Food", "Errands"),
            LibraryFilter.suggestedTags(favorites),
        )
    }

    @Test fun `hasUntagged and reconcileFilter handle mixed and empty sets`() {
        val mixed = listOf(
            Place("1", "Office", madrid, tags = listOf("Work")),
            Place("2", "Park", paris, tags = emptyList()),
        )
        assertTrue(LibraryFilter.hasUntagged(mixed))
        assertEquals(1, LibraryFilter.untaggedCount(mixed))
        assertEquals(FavoriteTagFilter.Tag("work"), LibraryFilter.reconcileFilter(mixed, FavoriteTagFilter.Tag("work")))
        assertEquals(FavoriteTagFilter.All, LibraryFilter.reconcileFilter(mixed, FavoriteTagFilter.Tag("Missing")))
        assertEquals(FavoriteTagFilter.Untagged, LibraryFilter.reconcileFilter(mixed, FavoriteTagFilter.Untagged))

        val allTagged = listOf(Place("1", "Office", madrid, tags = listOf("Work")))
        assertFalse(LibraryFilter.hasUntagged(allTagged))
        assertEquals(FavoriteTagFilter.All, LibraryFilter.reconcileFilter(allTagged, FavoriteTagFilter.Untagged))
    }

    @Test fun `filterFavorites matches tags query tokens and coordinates`() {
        val favorites = listOf(
            Place("1", "Headquarters", madrid, tags = listOf("Work", "Spain")),
            Place("2", "Boulangerie", paris, tags = listOf("Food")),
            Place("3", "Shibuya Crossing", tokyo, tags = emptyList()),
        )

        assertEquals(listOf("1"), LibraryFilter.filterFavorites(favorites, "work").map { it.id })
        assertEquals(listOf("1"), LibraryFilter.filterFavorites(favorites, "#spain head").map { it.id })
        assertEquals(listOf("2"), LibraryFilter.filterFavorites(favorites, "48.856").map { it.id })
        assertEquals(listOf("3"), LibraryFilter.filterFavorites(favorites, "", FavoriteTagFilter.Untagged).map { it.id })
        assertEquals(listOf("2"), LibraryFilter.filterFavorites(favorites, "boul", FavoriteTagFilter.Tag("food")).map { it.id })
        assertTrue(LibraryFilter.filterFavorites(favorites, "tokyo", FavoriteTagFilter.Tag("Work")).isEmpty())
    }

    @Test fun `filterRoutes matches name profile loop and stop names`() {
        val routes = listOf(
            SavedRoute(
                id = "r1",
                name = "Morning Run",
                stops = listOf(RoutePoint(madrid.lat, madrid.lng, name = "Retiro Park")),
                path = listOf(RoutePoint(madrid.lat, madrid.lng)),
                profile = TravelProfile.FOOT,
                loop = LoopMode.LOOP,
            ),
            SavedRoute(
                id = "r2",
                name = "Airport Commute",
                path = listOf(RoutePoint(paris.lat, paris.lng)),
                profile = TravelProfile.CAR,
                loop = LoopMode.PING_PONG,
            ),
        )

        assertEquals(listOf("r1"), LibraryFilter.filterRoutes(routes, "retiro").map { it.id })
        assertEquals(listOf("r1"), LibraryFilter.filterRoutes(routes, "walk loop").map { it.id })
        assertEquals(listOf("r2"), LibraryFilter.filterRoutes(routes, "drive ping").map { it.id })
        assertEquals(2, LibraryFilter.filterRoutes(routes, "   ").size)
    }

    @Test fun `filterRoutines matches routine name and step names`() {
        val routines = listOf(
            Routine(
                "1",
                "Weekday",
                steps = listOf(Step(place = Place("p1", "Home", madrid)), Step(place = Place("p2", "Gym", paris))),
            ),
            Routine("2", "Weekend", steps = listOf(Step(place = Place("p3", "Beach", tokyo)))),
        )
        assertEquals(listOf("1"), LibraryFilter.filterRoutines(routines, "gym").map { it.id })
        assertEquals(listOf("2"), LibraryFilter.filterRoutines(routines, "weekend beach").map { it.id })
        assertTrue(LibraryFilter.filterRoutines(routines, "office").isEmpty())
    }

    @Test fun `filterHistory matches place name coordinates and route entries`() {
        val savedRoute = SavedRoute("r1", "Canal Ride", path = listOf(RoutePoint(paris.lat, paris.lng)), profile = TravelProfile.BIKE)
        val history = listOf(
            HistoryEntry("h1", "Sol", madrid, usedAt = 100),
            HistoryEntry("h2", "Canal Ride", paris, usedAt = 200, route = savedRoute),
        )
        assertEquals(listOf("h1"), LibraryFilter.filterHistory(history, "40.416").map { it.id })
        assertEquals(listOf("h2"), LibraryFilter.filterHistory(history, "cycle canal").map { it.id })
    }

    @Test fun `filter matching is diacritic and accent insensitive across all library types`() {
        val favorites = listOf(
            Place("1", "San Sebastián", madrid, tags = listOf("Café", "España")),
            Place("2", "Zürich Hauptbahnhof", paris, tags = listOf("Travel")),
            Place("3", "København & Łódź", tokyo, tags = emptyList()),
        )
        assertEquals(listOf("1"), LibraryFilter.filterFavorites(favorites, "San Sebastian").map { it.id })
        assertEquals(listOf("1"), LibraryFilter.filterFavorites(favorites, "san sebastián").map { it.id })
        assertEquals(listOf("1"), LibraryFilter.filterFavorites(favorites, "#cafe espana").map { it.id })
        assertEquals(listOf("2"), LibraryFilter.filterFavorites(favorites, "zurich").map { it.id })
        assertEquals(listOf("3"), LibraryFilter.filterFavorites(favorites, "kobenhavn lodz").map { it.id })

        val routes = listOf(
            SavedRoute(
                id = "r1",
                name = "Málaga Walk",
                stops = listOf(RoutePoint(madrid.lat, madrid.lng, name = "Café Central")),
                path = listOf(RoutePoint(madrid.lat, madrid.lng)),
            ),
        )
        assertEquals(listOf("r1"), LibraryFilter.filterRoutes(routes, "malaga cafe").map { it.id })

        val routines = listOf(
            Routine("rt1", "São Paulo Commute", steps = listOf(Step(place = Place("p1", "Estación Norte", madrid)))),
        )
        assertEquals(listOf("rt1"), LibraryFilter.filterRoutines(routines, "sao paulo estacion").map { it.id })

        val history = listOf(HistoryEntry("h1", "Café de París", paris, usedAt = 100))
        assertEquals(listOf("h1"), LibraryFilter.filterHistory(history, "cafe paris").map { it.id })
    }

    @Test fun `search ranks exact then prefix then word-start then substring then tag with stable ties`() {
        val favorites = listOf(
            Place("tag", "Downtown Office", madrid, tags = listOf("Sol")),
            Place("sub", "Hotel Insolito", paris),
            Place("word1", "Puerta del Sol", tokyo),
            Place("prefix", "Solaris Tower", madrid),
            Place("word2", "Plaza del Sol", paris),
            Place("exact", "Sol", madrid),
        )

        val ranked = LibraryFilter.filterFavorites(favorites, "sol").map { it.id }
        assertEquals(listOf("exact", "prefix", "word1", "word2", "sub", "tag"), ranked)

        // Blank query preserves raw storage order.
        assertEquals(favorites.map { it.id }, LibraryFilter.filterFavorites(favorites, "   ").map { it.id })
    }

    @Test fun `library sorting is accent-aware and deterministic, and tag filter normalizes hashes`() {
        val favorites = listOf(
            Place("z", "Zürich", paris, savedAt = 10),
            Place("a2", "Ávila", madrid, savedAt = 30),
            Place("a1", "Alicante", madrid, savedAt = 20, tags = listOf("Work")),
            Place("b", "Barcelona", madrid, savedAt = 40),
        )
        assertEquals(listOf("a1", "a2", "b", "z"), LibraryFilter.sortFavorites(favorites, LibrarySort.NAME_ASC).map { it.id })
        assertEquals(listOf("z", "b", "a2", "a1"), LibraryFilter.sortFavorites(favorites, LibrarySort.NAME_DESC).map { it.id })
        assertEquals(favorites.map { it.id }, LibraryFilter.sortFavorites(favorites, LibrarySort.RECENT).map { it.id })

        assertEquals(
            listOf("a1"),
            LibraryFilter.filterFavorites(favorites, "", FavoriteTagFilter.Tag(" #work ")).map { it.id },
        )
        assertEquals(
            FavoriteTagFilter.Tag(" #work "),
            LibraryFilter.reconcileFilter(favorites, FavoriteTagFilter.Tag(" #work ")),
        )
    }

    @Test fun `fold expands european ligatures and letters across library search and sorting`() {
        val favorites = listOf(
            Place("de", "Hauptstraße", madrid),
            Place("fr", "Sacré-Cœur", paris),
            Place("dk", "Næstved", tokyo),
            Place("is1", "Þingvellir", madrid),
            Place("is2", "Reyðarfjörður", paris),
            Place("ny", "New York", tokyo),
        )
        assertEquals(listOf("de"), LibraryFilter.filterFavorites(favorites, "hauptstrasse").map { it.id })
        assertEquals(listOf("fr"), LibraryFilter.filterFavorites(favorites, "sacre coeur").map { it.id })
        assertEquals(listOf("dk"), LibraryFilter.filterFavorites(favorites, "naestved").map { it.id })
        assertEquals(listOf("is1"), LibraryFilter.filterFavorites(favorites, "thingvellir").map { it.id })
        assertEquals(listOf("is2"), LibraryFilter.filterFavorites(favorites, "reydarfjordur").map { it.id })

        val sorted = LibraryFilter.sortFavorites(listOf(favorites[5], favorites[2]), LibrarySort.NAME_ASC)
        assertEquals(listOf("dk", "ny"), sorted.map { it.id })
    }
}

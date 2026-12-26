package com.aissist.app

import com.aissist.app.data.api.InterestDto
import com.aissist.app.data.db.ItemEntity
import com.aissist.app.ui.digest.NO_INTEREST
import com.aissist.app.ui.digest.filterItems
import com.aissist.app.ui.digest.interestFilters
import com.aissist.app.ui.digest.stableShuffle
import com.aissist.app.ui.digest.youTubeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DigestLogicTest {
    private fun item(id: String, interestId: Int?, category: String = "science", interestTitle: String? = null) = ItemEntity(
        id = id, runId = 1, digestDate = "2026-12-27", interestId = interestId, interestTitle = interestTitle,
        title = "t$id", summary = "", whyRelevant = "", category = category, url = null, sourceName = null,
        imageUrl = null, eventStart = null, eventEnd = null, location = null, relevance = 0.5, urgency = "fyi",
        rank = 0, createdAt = "",
    )

    private val items = (1..12).map { item("id%02d".format(it), interestId = if (it % 3 == 0) 2 else 1) }

    @Test fun shuffleIsStableAndIgnoresOtherItems() {
        val a = stableShuffle(items, "2026-12-27")
        assertEquals(a, stableShuffle(items.reversed(), "2026-12-27"))
        // Removing an item (hidden, filtered) keeps everyone else's relative order.
        val without = stableShuffle(items.filter { it.id != a[3].id }, "2026-12-27")
        assertEquals(a.filter { it.id != a[3].id }, without)
        assertNotEquals(a.map { it.id }, items.map { it.id })
        assertNotEquals(a.map { it.id }, stableShuffle(items, "2026-12-28").map { it.id })
    }

    @Test fun filtersCountItemsAndPutEmptyInterestsLast() {
        val interests = listOf(
            InterestDto(id = 3, title = "Garden", sourceType = "knowledge"),
            InterestDto(id = 1, title = "Papers", sourceType = "arxiv"),
            InterestDto(id = 2, title = "Live music", sourceType = "web_search"),
            InterestDto(id = 4, title = "Off", sourceType = "rss", enabled = false),
        )
        val withOrphan = items + item("x", interestId = null, category = "news") + item("y", interestId = 9, interestTitle = "Old one")
        val f = interestFilters(withOrphan, interests)
        assertEquals(listOf("Papers", "Live music", "Old one", "Other", "Garden"), f.map { it.title })
        assertEquals(listOf(8, 4, 1, 1, 0), f.map { it.count })
        assertEquals("garden", f.last().category) // no items: category from the source type
        assertEquals(NO_INTEREST, f.first { it.title == "Other" }.key)
        assertEquals(4, filterItems(withOrphan, 2).size)
        assertEquals(1, filterItems(withOrphan, NO_INTEREST).size)
        assertEquals(withOrphan.size, filterItems(withOrphan, null).size)
    }

    @Test fun offlineFiltersComeFromTheItems() {
        val f = interestFilters(listOf(item("a", 5, interestTitle = "Jazz"), item("b", 5, interestTitle = "Jazz")), emptyList())
        assertEquals(listOf("Jazz"), f.map { it.title })
        assertEquals(2, f.single().count)
    }

    @Test fun youTubeIds() {
        assertEquals("abc123XYZ_-", youTubeId("https://www.youtube.com/watch?v=abc123XYZ_-&t=42s"))
        assertEquals("abc123XYZ_-", youTubeId("https://m.youtube.com/watch?feature=share&v=abc123XYZ_-"))
        assertEquals("abc123XYZ_-", youTubeId("https://youtu.be/abc123XYZ_-?si=x"))
        assertEquals("abc123XYZ_-", youTubeId("https://www.youtube.com/shorts/abc123XYZ_-"))
        assertEquals("abc123XYZ_-", youTubeId("https://youtube.com/live/abc123XYZ_-"))
        assertEquals("abc123XYZ_-", youTubeId("https://music.youtube.com/watch?v=abc123XYZ_-"))
        assertNull(youTubeId("https://www.youtube.com/@SomeArtist"))
        assertNull(youTubeId("https://www.youtube.com/watch?v=short"))
        assertNull(youTubeId("https://vimeo.com/12345"))
        assertNull(youTubeId("not a url"))
    }
}

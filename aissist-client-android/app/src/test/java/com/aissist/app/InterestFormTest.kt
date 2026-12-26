package com.aissist.app

import com.aissist.app.data.api.AppJson
import com.aissist.app.data.api.InterestDto
import com.aissist.app.ui.interests.InterestForm
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InterestFormTest {
    private fun JsonObject.strings(key: String) = this[key]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test fun webSearchConfig() {
        val c = InterestForm(title = "Jazz", sourceType = "web_search", query = " jazz gigs ",
            domains = "haaretz.co.il, timeout.com\nbarby.co.il", horizonDays = "3").toConfig()
        assertEquals("jazz gigs", c["query"]!!.jsonPrimitive.content)
        assertEquals(listOf("haaretz.co.il", "timeout.com", "barby.co.il"), c.strings("domains"))
        assertEquals(3, c["horizon_days"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun webSearchOmitsEmptyFields() {
        val c = InterestForm(title = "Jazz", sourceType = "web_search", horizonDays = "soon").toConfig()
        assertEquals(emptySet<String>(), c.keys)
    }

    @Test fun rssUrlsSplitOnNewlinesAndCommas() {
        val c = InterestForm(title = "News", sourceType = "rss", urls = "https://a.org/rss\n\nhttps://b.org/feed, https://c.org/x").toConfig()
        assertEquals(listOf("https://a.org/rss", "https://b.org/feed", "https://c.org/x"), c.strings("urls"))
    }

    @Test fun arxivQueryWinsOverCategories() {
        val withQuery = InterestForm(title = "x", sourceType = "arxiv", query = "cat:q-bio.GN", categories = "cs.LG").toConfig()
        assertEquals(setOf("query"), withQuery.keys)
        val structured = InterestForm(title = "x", sourceType = "arxiv", categories = "q-bio.GN q-bio.PE",
            keywords = "gut microbiome, lipid nanoparticle").toConfig()
        assertEquals(listOf("q-bio.GN", "q-bio.PE"), structured.strings("categories"))
        // Keywords are phrases: spaces are kept, commas separate.
        assertEquals(listOf("gut microbiome", "lipid nanoparticle"), structured.strings("keywords"))
    }

    @Test fun validation() {
        assertNotNull(InterestForm(title = " ").validate())
        assertNotNull(InterestForm(title = "x", sourceType = "rss").validate())
        assertNotNull(InterestForm(title = "x", sourceType = "rss", urls = "a.org/rss").validate())
        assertNull(InterestForm(title = "x", sourceType = "rss", urls = "https://a.org/rss").validate())
        assertNotNull(InterestForm(title = "x", sourceType = "arxiv").validate())
        assertNull(InterestForm(title = "x", sourceType = "arxiv", keywords = "microbiome").validate())
        assertNotNull(InterestForm(title = "x", sourceType = "pubmed").validate())
        assertNull(InterestForm(title = "x", sourceType = "knowledge").validate())
        assertNull(InterestForm(title = "x", sourceType = "web_search").validate())
    }

    @Test fun roundTripsThroughServerJson() {
        val json = """{"id": 4, "title": "Seminars", "description": "talks", "source_type": "web_search",
            "source_config": {"query": "seminar", "domains": ["weizmann.ac.il", "tau.ac.il"], "horizon_days": 7},
            "max_items": 2, "enabled": false, "position": 3}"""
        val dto = AppJson.decodeFromString(InterestDto.serializer(), json)
        val form = InterestForm.from(dto)
        assertEquals("weizmann.ac.il, tau.ac.il", form.domains)
        assertEquals("7", form.horizonDays)
        assertEquals(2, form.maxItems)
        assertFalse(form.enabled)
        assertEquals(dto.sourceConfig, form.toConfig())
        val patch = form.toPatch()
        assertEquals("Seminars", patch.title)
        assertEquals(dto.sourceConfig, patch.sourceConfig)
    }

    @Test fun ignoresUnexpectedConfigShapes() {
        val dto = InterestDto(id = 1, title = "t", sourceType = "rss",
            sourceConfig = JsonObject(mapOf("urls" to JsonPrimitive("https://single.org/rss"), "query" to JsonArray(emptyList()))))
        val form = InterestForm.from(dto)
        assertEquals("", form.urls)
        assertEquals("", form.query)
    }
}

package com.aissist.app

import com.aissist.app.data.api.AppJson
import com.aissist.app.data.api.DigestSummaryDto
import com.aissist.app.data.api.FeedbackBatchDto
import com.aissist.app.data.api.FeedbackEventDto
import com.aissist.app.data.api.FeedbackInDto
import com.aissist.app.data.api.InstructionDto
import com.aissist.app.data.api.InstructionInDto
import com.aissist.app.data.api.ItemsPageDto
import com.aissist.app.data.db.chips
import com.aissist.app.data.db.links
import com.aissist.app.data.db.toEntity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** server_sample.json is written by aissist-server/scripts/export_client_fixture.py from the server's own models. */
class ApiModelsTest {
    private val sample: JsonObject by lazy {
        val text = javaClass.classLoader!!.getResource("server_sample.json")!!.readText()
        AppJson.parseToJsonElement(text).jsonObject
    }

    @Test fun decodesItemsPage() {
        val page = AppJson.decodeFromJsonElement(ItemsPageDto.serializer(), sample["items_page"]!!)
        assertEquals(2, page.items.size)
        assertEquals("2026-12-25T04:31:00+00:00", page.nextSince)
        val gig = page.items[0]
        assertEquals(7, gig.runId)
        assertEquals("2026-12-25", gig.digestDate)
        assertEquals("Live music", gig.interestTitle)
        assertEquals("2026-12-25T21:00:00+02:00", gig.eventStart)
        assertEquals(0.86, gig.relevance, 1e-9)
        assertEquals(1, gig.feedback.rating)
        assertEquals(listOf("More like this"), gig.feedback.reasonChips)
        assertEquals(5300L, gig.feedback.dwellMs)
        val garden = page.items[1]
        assertNull(garden.url)
        assertNull(garden.interestId)
        assertEquals(0, garden.feedback.rating)
    }

    @Test fun itemEntityKeepsFeedback() {
        val page = AppJson.decodeFromJsonElement(ItemsPageDto.serializer(), sample["items_page"]!!)
        val e = page.items[0].toEntity()
        assertEquals(1, e.rating)
        assertEquals("great", e.comment)
        assertEquals(listOf("More like this"), e.chips())
        assertTrue(e.seen && e.opened)
        assertFalse(e.linkClicked)
        assertEquals(emptyList<String>(), page.items[1].toEntity().chips())
    }

    @Test fun itemExtrasSurviveTheCache() {
        val page = AppJson.decodeFromJsonElement(ItemsPageDto.serializer(), sample["items_page"]!!)
        val gig = page.items[0]
        assertEquals("About the band", gig.detailsTitle)
        assertEquals(1, gig.links.size)
        assertEquals("video", gig.links[0].kind)
        val e = gig.toEntity()
        assertEquals(gig.links, e.links())
        assertEquals("A trio from Jaffa playing old Bessarabian tunes.", e.details)
        val plain = page.items[1].toEntity()
        assertNull(plain.linksJson)
        assertEquals(emptyList<Any>(), plain.links())
        assertEquals(emptyList<Any>(), plain.copy(linksJson = "not json").links())
    }

    @Test fun decodesRequests() {
        val list = AppJson.decodeFromJsonElement(ListSerializer(InstructionDto.serializer()), sample["instructions"]!!)
        val r = list.single()
        assertEquals("Live music", r.interestTitle)
        assertTrue(r.enabled)
        // A global request leaves interest_id out entirely.
        val body = AppJson.encodeToJsonElement(InstructionInDto.serializer(), InstructionInDto("Add the abstract")).jsonObject
        assertEquals(setOf("text"), body.keys)
    }

    @Test fun decodesDigestWithWeather() {
        val d = AppJson.decodeFromJsonElement(DigestSummaryDto.serializer(), sample["digest_summary"]!!)
        assertEquals("done", d.status)
        assertEquals(2, d.nItems)
        val w = d.weather!!
        assertEquals("cloudy", w.icon)
        assertEquals(1.5, w.tmin!!, 1e-9)
        assertEquals("Tel Aviv", w.location)
        assertEquals(1, w.flags.size)
    }

    @Test fun toleratesNewAndNullFields() {
        val json = """{"date": "2026-12-25", "headline": null, "weather": null, "n_items": 0,
            "status": "running", "brand_new_field": {"x": 1}}"""
        val d = AppJson.decodeFromString(DigestSummaryDto.serializer(), json)
        assertNull(d.headline)
        assertNull(d.weather)
    }

    @Test fun feedbackOmitsUnsetFields() {
        val batch = FeedbackBatchDto(listOf(
            FeedbackInDto(itemId = "abc", rating = -1, stateAt = "2026-12-25T08:00:00Z"),
            FeedbackInDto(itemId = "def", events = listOf(FeedbackEventDto(id = "evt-12345678", type = "opened", at = "2026-12-25T08:01:00Z"))),
        ))
        val json = AppJson.encodeToJsonElement(FeedbackBatchDto.serializer(), batch).jsonObject
        assertEquals(batch, AppJson.decodeFromJsonElement(FeedbackBatchDto.serializer(), json))
        val first = AppJson.encodeToJsonElement(FeedbackInDto.serializer(), batch.items[0]).jsonObject
        assertEquals("abc", first["item_id"]!!.jsonPrimitive.content)
        assertEquals("-1", first["rating"]!!.jsonPrimitive.content)
        // Unset fields are left out of the payload (the server reads missing and null as "no change").
        assertFalse("comment" in first)
        assertFalse("reason_chips" in first)
        assertFalse("events" in first)
        val second = AppJson.encodeToJsonElement(FeedbackInDto.serializer(), batch.items[1]).jsonObject
        assertEquals("opened", second["events"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
    }
}

package com.aissist

import com.aissist.data.Digest
import com.aissist.data.InterestResult
import com.aissist.data.InterestResult.Companion.EMPTY
import com.aissist.data.InterestResult.Companion.FAILED
import com.aissist.data.InterestResult.Companion.OK
import com.aissist.data.InterestResult.Companion.PENDING
import com.aissist.data.ItemEntity
import com.aissist.data.RunEntity
import com.aissist.data.RunSummary
import com.aissist.engine.AppJson
import com.aissist.ui.common.Fmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class RunSummaryTest {
    private fun r(status: String, n: Int = 0, message: String? = null, id: String = status) =
        InterestResult(id, "Title $id", status = status, nItems = n, message = message)

    private fun digest(status: String = "done", n: Int = 0, results: List<InterestResult> = emptyList(), error: String? = null) =
        Digest(runId = "r", date = "2026-12-27", trigger = "manual", status = status, startedAt = 0, nItems = n, results = results, error = error)

    @Test fun interestsLine() {
        assertNull(RunSummary.interestsLine(emptyList()))
        assertEquals("All 2 interests worked", RunSummary.interestsLine(listOf(r(OK, 2, id = "a"), r(EMPTY, id = "b"))))
        assertEquals("2 of 3 interests worked · 1 failed", RunSummary.interestsLine(listOf(r(OK, id = "a"), r(EMPTY, id = "b"), r(FAILED, id = "c"))))
        assertEquals("All 1 interest failed", RunSummary.interestsLine(listOf(r(FAILED))))
        assertEquals("1 of 3 interests done · 1 failed", RunSummary.interestsLine(listOf(r(FAILED, id = "a"), r(PENDING, id = "b"), r(PENDING, id = "c"))))
    }

    @Test fun finishedMessages() {
        assertEquals("Refresh done: 12 new items · 1 interest failed",
            RunSummary.finishedMessage(digest(n = 12, results = listOf(r(OK, 12, id = "a"), r(FAILED, id = "b")))))
        assertEquals("Refresh done: 1 new item", RunSummary.finishedMessage(digest(n = 1)))
        assertEquals("Refresh done: nothing new", RunSummary.finishedMessage(digest(n = 0)))
        assertEquals("Refresh failed: no key", RunSummary.finishedMessage(digest(status = "failed", error = "no key\nmore")))
    }

    @Test fun resultTextAndTrigger() {
        assertEquals("3 items", RunSummary.resultText(r(OK, 3)))
        assertEquals("failed: timeout", RunSummary.resultText(r(FAILED, message = "timeout")))
        assertEquals("nothing new", RunSummary.resultText(r(EMPTY)))
        assertEquals("working…", RunSummary.resultText(r(PENDING)))
        assertEquals("Automatic", RunSummary.triggerLabel("scheduled"))
        assertEquals("Triggered by you", RunSummary.triggerLabel("manual"))
    }

    @Test fun oldRunsAreSummarizedFromTheirItems() {
        fun item(id: String, interest: String?, title: String?) =
            ItemEntity(id = id, runId = "r", digestDate = "2026-12-27", interestId = interest, interestTitle = title, title = id)
        val items = listOf(item("1", "a", "Jazz"), item("2", "b", "Papers"), item("3", "b", "Papers"))
        val rows = RunSummary.resultsOrFromItems(digest(n = 3), items)
        assertEquals(listOf("Papers" to 2, "Jazz" to 1), rows.map { it.title to it.nItems })
        assertEquals(listOf("b", "a"), rows.map { it.interestId })
        // Recorded results win.
        val recorded = listOf(r(FAILED))
        assertEquals(recorded, RunSummary.resultsOrFromItems(digest(results = recorded), items))
    }

    @Test fun runsFromOlderVersionsStillDecode() {
        // A run synced by a phone without per-interest results.
        val old = AppJson.decodeFromString(RunEntity.serializer(), """{"id": "x", "digestDate": "2026-12-27", "status": "done"}""")
        assertEquals(emptyList<InterestResult>(), old.results)
        val withResults = old.copy(results = listOf(r(OK, 2)))
        assertEquals(withResults, AppJson.decodeFromString(RunEntity.serializer(), AppJson.encodeToString(RunEntity.serializer(), withResults)))
    }

    @Test fun dayAndTimeAndDuration() {
        val zone = ZoneId.of("Asia/Jerusalem")
        val today = LocalDate.of(2026, 12, 27)
        val at = today.atTime(14, 7).atZone(zone).toInstant().toEpochMilli()
        assertEquals("Today 14:07", Fmt.dayAndTime(at, zone, today, Locale.ENGLISH))
        assertEquals("Yesterday 14:07", Fmt.dayAndTime(at, zone, today.plusDays(1), Locale.ENGLISH))
        assertEquals("Sun 27 Dec 14:07", Fmt.dayAndTime(at, zone, today.plusDays(3), Locale.ENGLISH))
        assertEquals("45 s", Fmt.duration(45_000))
        assertEquals("1 min 11 s", Fmt.duration(71_000))
        assertEquals("2 min", Fmt.duration(120_000))
        assertEquals("12 min", Fmt.duration(12 * 60_000 + 20_000))
    }
}

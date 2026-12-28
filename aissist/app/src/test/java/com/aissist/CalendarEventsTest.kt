package com.aissist

import com.aissist.data.CalendarEvents
import com.aissist.data.CalendarInfo
import com.aissist.data.CalendarTarget
import com.aissist.data.EventWhen
import com.aissist.data.GOOGLE_ACCOUNT
import com.aissist.data.ItemEntity
import com.aissist.data.LOCAL_ACCOUNT
import com.aissist.engine.feedbackLine
import com.aissist.engine.parseIsoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class CalendarEventsTest {
    private val zone = ZoneId.of("Asia/Jerusalem")

    private fun item(start: String?, end: String? = null, category: String = "music") = ItemEntity(
        id = "i1", runId = "r", digestDate = "2026-12-28", title = "Klezmer night at Levontin 7",
        summary = "Three bands, one late set.", url = "https://example.org/gig", category = category,
        eventStart = start, eventEnd = end, location = "Levontin 7, Tel Aviv", interestTitle = "Live music",
    )

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun timedEventWithEnd() {
        val e = CalendarEvents.from(item("2026-12-30T21:00:00+02:00", "2026-12-30T23:30:00+02:00"), zone)!!
        assertEquals(ms("2026-12-30T19:00:00Z"), e.startMs)
        assertEquals(ms("2026-12-30T21:30:00Z"), e.endMs)
        assertFalse(e.allDay)
        assertEquals("Asia/Jerusalem", e.timezone)
        assertEquals(60, e.reminderMinutes)
        assertEquals("Klezmer night at Levontin 7", e.title)
        assertEquals("Levontin 7, Tel Aviv", e.location)
        assertEquals("Three bands, one late set.\n\nhttps://example.org/gig\n\nAdded from aissist · Live music", e.description)
    }

    @Test fun missingOrBackwardsEndGetsADefaultLength() {
        val gig = CalendarEvents.from(item("2026-12-30T21:00:00+02:00"), zone)!!
        assertEquals(2 * 3_600_000L, gig.endMs - gig.startMs)
        val talk = CalendarEvents.from(item("2026-12-30T12:00:00+02:00", "2026-12-30T11:00:00+02:00", category = "science"), zone)!!
        assertEquals(3_600_000L, talk.endMs - talk.startMs)
    }

    @Test fun timeWithoutOffsetIsReadInTheUsersZone() {
        val e = CalendarEvents.from(item("2026-12-30T21:00:00"), zone)!!
        assertEquals(ms("2026-12-30T19:00:00Z"), e.startMs)
    }

    @Test fun dateOnlyIsAnAllDayEvent() {
        val e = CalendarEvents.from(item("2026-12-30"), zone)!!
        assertTrue(e.allDay)
        assertEquals("UTC", e.timezone)
        assertNull(e.reminderMinutes)
        assertEquals(ms("2026-12-30T00:00:00Z"), e.startMs)
        assertEquals(ms("2026-12-31T00:00:00Z"), e.endMs)
        // Several days: the end date is included.
        val fest = CalendarEvents.from(item("2027-01-08", "2027-01-10"), zone)!!
        assertEquals(ms("2027-01-08T00:00:00Z"), fest.startMs)
        assertEquals(ms("2027-01-11T00:00:00Z"), fest.endMs)
        // Older versions stored a date as local midnight without an offset.
        assertTrue(CalendarEvents.from(item("2026-12-30T00:00:00"), zone)!!.allDay)
    }

    @Test fun noUsableDateMeansNoEvent() {
        assertNull(CalendarEvents.from(item(null), zone))
        assertNull(CalendarEvents.from(item("next friday"), zone))
    }

    @Test fun onlyUpcomingEventsCanBeAdded() {
        val now = Instant.parse("2026-12-30T22:00:00Z") // 00:00 on the 31st in Israel
        assertTrue(CalendarEvents.canAdd(item("2026-12-31T20:00:00+02:00"), now, zone))
        assertFalse(CalendarEvents.canAdd(item("2026-12-30T21:00:00+02:00"), now, zone)) // ended at 23:00
        assertFalse(CalendarEvents.canAdd(item(null), now, zone))
    }

    @Test fun eventWhenParsing() {
        assertEquals(EventWhen.On(LocalDate.of(2026, 12, 30)), EventWhen.parse("2026-12-30", zone))
        assertEquals(EventWhen.At(Instant.parse("2026-12-30T19:00:00Z")), EventWhen.parse("2026-12-30T19:00:00Z", zone))
        assertNull(EventWhen.parse("  ", zone))
    }

    @Test fun pipelineKeepsADateWithoutATime() {
        assertEquals(LocalDate.of(2026, 12, 30) to "2026-12-30", parseIsoTime("2026-12-30"))
        assertEquals("2026-12-30T21:00:00+02:00", parseIsoTime("2026-12-30T21:00:00+02:00")?.second)
    }

    private val main = CalendarInfo(1, "me@example.com", "me@example.com", GOOGLE_ACCOUNT, isPrimary = true)
    private val family = CalendarInfo(2, "Family", "me@example.com", GOOGLE_ACCOUNT)
    private val phone = CalendarInfo(3, "aissist", "Phone", LOCAL_ACCOUNT)
    private val aissist = CalendarInfo(4, "Aissist ", "me@example.com", GOOGLE_ACCOUNT)

    @Test fun findsTheAissistCalendarPreferringGoogle() {
        assertEquals(aissist, CalendarEvents.findAissist(listOf(main, phone, aissist, family)))
        assertEquals(phone, CalendarEvents.findAissist(listOf(main, phone)))
        assertNull(CalendarEvents.findAissist(listOf(main, family)))
    }

    @Test fun resolvesTheTarget() {
        val all = listOf(main, family, aissist)
        assertEquals(aissist, CalendarEvents.resolve(CalendarTarget.Auto, all))
        assertEquals(family, CalendarEvents.resolve(CalendarTarget.Fixed(2), all))
        // A picked calendar that is gone falls back to the aissist one.
        assertEquals(aissist, CalendarEvents.resolve(CalendarTarget.Fixed(99), all))
        assertNull(CalendarEvents.resolve(CalendarTarget.Fixed(99), listOf(main)))
        assertNull(CalendarEvents.resolve(CalendarTarget.Auto, listOf(main, family)))
        assertNull(CalendarEvents.resolve(CalendarTarget.App, all))
    }

    @Test fun chooserOrderAndSuggestion() {
        assertEquals(listOf(aissist, phone, main, family), CalendarEvents.forChooser(listOf(phone, family, main, aissist)))
        assertEquals(main, CalendarEvents.suggested(listOf(family, main)))
        assertEquals(aissist, CalendarEvents.suggested(listOf(family, main, aissist)))
    }

    @Test fun targetSettingRoundTrips() {
        for (t in listOf(CalendarTarget.Auto, CalendarTarget.App, CalendarTarget.Fixed(42))) {
            assertEquals(t, CalendarTarget.decode(t.encode()))
        }
        assertEquals(CalendarTarget.Auto, CalendarTarget.decode("id:oops"))
    }

    @Test fun settingsSummary() {
        assertEquals("Aissist · me@example.com", CalendarEvents.targetSummary(CalendarTarget.Auto, listOf(main, aissist)))
        assertEquals("No calendar named “aissist” yet. Tap to set one up", CalendarEvents.targetSummary(CalendarTarget.Auto, listOf(main)))
        assertEquals("Family · me@example.com", CalendarEvents.targetSummary(CalendarTarget.Fixed(2), listOf(main, family)))
        assertEquals("me@example.com", CalendarEvents.targetSummary(CalendarTarget.Fixed(1), listOf(main)))
        assertEquals("The calendar you picked is gone. Tap to pick another", CalendarEvents.targetSummary(CalendarTarget.Fixed(9), listOf(main)))
        assertTrue(CalendarEvents.targetSummary(CalendarTarget.Auto, null).contains("calendar access"))
        assertEquals("You pick a calendar in the Calendar app each time", CalendarEvents.targetSummary(CalendarTarget.App, null))
    }

    @Test fun addingToTheCalendarIsAFeedbackSignal() {
        val liked = item("2026-12-30").copy(calendarAt = 5, linkClickedAt = 4)
        assertEquals("• Klezmer night at Levontin 7 (added to calendar)", feedbackLine(liked))
    }
}

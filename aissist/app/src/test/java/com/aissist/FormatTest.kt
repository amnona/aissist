package com.aissist

import com.aissist.ui.common.Fmt
import com.aissist.ui.common.ImpressionTracker
import com.aissist.ui.common.visibleFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class FormatTest {
    private val zone = ZoneId.of("Asia/Jerusalem")
    private val today = LocalDate.of(2026, 12, 25) // a Friday
    private fun t(start: String?, end: String? = null) = Fmt.eventTime(start, end, today, zone, Locale.ENGLISH)

    @Test fun eventTimeRelativeDays() {
        assertEquals("Tonight · 21:00", t("2026-12-25T21:00:00+02:00"))
        assertEquals("Today · 10:30", t("2026-12-25T10:30:00+02:00"))
        assertEquals("Tomorrow · 19:30–22:00", t("2026-12-26T19:30:00+02:00", "2026-12-26T22:00:00+02:00"))
        assertEquals("Tue · 20:00", t("2026-12-29T20:00:00+02:00"))
        assertEquals("Sat 9 Jan · 10:00 → Mon 11 Jan", t("2027-01-09T10:00:00+02:00", "2027-01-11T18:00:00+02:00"))
    }

    @Test fun eventTimeConvertsToLocalZone() {
        // 19:00 UTC is 21:00 in Israel (UTC+2 in winter).
        assertEquals("Tonight · 21:00", t("2026-12-25T19:00:00Z"))
        // A time without an offset is read in the user's zone.
        assertEquals("Tonight · 18:00", t("2026-12-25T18:00:00"))
    }

    @Test fun eventTimeForADateWithoutATime() {
        assertEquals("Today", t("2026-12-25"))
        assertEquals("Tomorrow", t("2026-12-26"))
        assertEquals("Tue", t("2026-12-29"))
        assertEquals("Sat 9 Jan → Mon 11 Jan", t("2027-01-09", "2027-01-11"))
        assertEquals("Tue 29 Dec → Thu 31 Dec", t("2026-12-29", "2026-12-31"))
        assertEquals("Tomorrow → Sun 27 Dec", t("2026-12-26", "2026-12-27"))
        // Older versions stored a date as local midnight.
        assertEquals("Tomorrow", t("2026-12-26T00:00:00"))
        // A timed start with an end date.
        assertEquals("Sat 9 Jan · 10:00 → Mon 11 Jan", t("2027-01-09T10:00:00+02:00", "2027-01-11"))
    }

    @Test fun eventTimeHandlesMissingOrBadInput() {
        assertNull(t(null))
        assertNull(t(""))
        assertNull(t("next friday"))
        assertEquals("Tonight · 21:00", t("2026-12-25T21:00:00+02:00", "garbage"))
    }

    @Test fun relativeDayAndHeader() {
        assertEquals("Today", Fmt.relativeDay("2026-12-25", today, Locale.ENGLISH))
        assertEquals("Yesterday", Fmt.relativeDay("2026-12-24", today, Locale.ENGLISH))
        assertEquals("Mon 21 Dec", Fmt.relativeDay("2026-12-21", today, Locale.ENGLISH))
        assertEquals("30 Dec 2025", Fmt.relativeDay("2025-12-30", today, Locale.ENGLISH))
        assertEquals("FRIDAY" to "25 December", Fmt.dayHeader("2026-12-25", Locale.ENGLISH))
    }

    @Test fun temps() {
        assertEquals("17° / 2°", Fmt.temps(1.5, 17.2))
        assertNull(Fmt.temps(null, 17.0))
    }

    @Test fun visibleFractionClipsToViewport() {
        assertEquals(1f, visibleFraction(100, 200, 0, 1000), 1e-6f)
        assertEquals(0.5f, visibleFraction(-100, 200, 0, 1000), 1e-6f)
        assertEquals(0.25f, visibleFraction(950, 200, 0, 1000), 1e-6f)
        assertEquals(0f, visibleFraction(1200, 200, 0, 1000), 1e-6f)
        assertEquals(0f, visibleFraction(0, 0, 0, 1000), 1e-6f)
    }

    @Test fun impressionNeedsContinuousVisibility() {
        val tr = ImpressionTracker(thresholdMs = 1500)
        assertTrue(tr.update(setOf("a", "b"), 0).isEmpty())
        assertTrue(tr.update(setOf("a"), 1000).isEmpty()) // b scrolled away: its timer resets
        assertEquals(listOf("a"), tr.update(setOf("a", "b"), 1500))
        assertTrue(tr.update(setOf("a", "b"), 2000).isEmpty()) // a is reported only once
        assertTrue(tr.update(setOf("b"), 2999).isEmpty())
        assertEquals(listOf("b"), tr.update(setOf("b"), 3000)) // b visible again since 1500
    }

    @Test fun impressionSkipsAlreadyReported() {
        val tr = ImpressionTracker(thresholdMs = 1500)
        tr.markReported(listOf("a"))
        tr.update(setOf("a"), 0)
        assertTrue(tr.update(setOf("a"), 5000).isEmpty())
    }
}

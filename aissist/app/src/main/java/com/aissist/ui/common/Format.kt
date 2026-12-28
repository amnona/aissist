package com.aissist.ui.common

import com.aissist.data.EventWhen
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Pure formatting helpers (unit-tested). */
object Fmt {
    private fun at(value: String?, zone: ZoneId) = (EventWhen.parse(value, zone) as? EventWhen.At)?.instant?.atZone(zone)

    private fun day(d: LocalDate, today: LocalDate, locale: Locale): String = when {
        d == today -> "Today"
        d == today.plusDays(1) -> "Tomorrow"
        d.isAfter(today) && d.isBefore(today.plusDays(7)) -> d.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
        else -> d.format(DateTimeFormatter.ofPattern("EEE d MMM", locale))
    }

    /**
     * "Tonight · 21:00", "Tomorrow · 19:30–22:00", "Sat · 20:00", "Sat 3 Jan · 10:00 → Mon 5 Jan";
     * for a date without a time: "Tomorrow", "Sat 3 Jan → Mon 5 Jan".
     */
    fun eventTime(
        start: String?,
        end: String?,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        val dayMonth = DateTimeFormatter.ofPattern("EEE d MMM", locale)
        val endWhen = EventWhen.parse(end, zone)
        val s = when (val w = EventWhen.parse(start, zone)) {
            null -> return null
            is EventWhen.On -> {
                val last = when (endWhen) {
                    is EventWhen.On -> endWhen.date
                    is EventWhen.At -> endWhen.instant.atZone(zone).toLocalDate()
                    null -> null
                }
                if (last == null || !last.isAfter(w.date)) return day(w.date, today, locale)
                // A range names both dates ("Sat 2 Jan → Sun 3 Jan"), except "Today"/"Tomorrow".
                val first = if (w.date == today || w.date == today.plusDays(1)) day(w.date, today, locale) else w.date.format(dayMonth)
                return "$first → ${last.format(dayMonth)}"
            }
            is EventWhen.At -> w.instant.atZone(zone)
        }
        val hhmm = DateTimeFormatter.ofPattern("HH:mm", locale)
        val d = s.toLocalDate()
        val dayText = day(d, today, locale).let { if (d == today && s.hour >= 17) "Tonight" else it }
        val e = at(end, zone)
        val endPart = when {
            e != null && e.toLocalDate() == d -> "–" + e.format(hhmm)
            e != null -> " → " + e.format(dayMonth)
            endWhen is EventWhen.On && endWhen.date.isAfter(d) -> " → " + endWhen.date.format(dayMonth)
            else -> ""
        }
        return "$dayText · ${s.format(hhmm)}$endPart"
    }

    /** ("FRIDAY", "25 December") */
    fun dayHeader(date: String, locale: Locale = Locale.getDefault()): Pair<String, String> {
        val d = runCatching { LocalDate.parse(date) }.getOrElse { LocalDate.now() }
        return d.dayOfWeek.getDisplayName(TextStyle.FULL, locale).uppercase(locale) to
            d.format(DateTimeFormatter.ofPattern("d MMMM", locale))
    }

    /** "Today", "Yesterday", "Mon 22 Dec" */
    fun relativeDay(date: String, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): String {
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
        return when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "EEE d MMM" else "d MMM yyyy", locale))
        }
    }

    fun greeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }

    fun temps(tmin: Double?, tmax: Double?): String? =
        if (tmin == null || tmax == null) null else "${Math.round(tmax)}° / ${Math.round(tmin)}°"

    /** "just now", "5 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long, now: Long = System.currentTimeMillis()): String {
        val s = (now - ms).coerceAtLeast(0) / 1000
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86_400 -> "${s / 3600} h ago"
            s < 2 * 86_400 -> "yesterday"
            else -> "${s / 86_400} days ago"
        }
    }

    /** "Today 14:07", "Yesterday 06:31", "Mon 22 Dec 06:31", "30 Dec 2025 06:31". */
    fun dayAndTime(ms: Long, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone), locale: Locale = Locale.getDefault()): String {
        val t = java.time.Instant.ofEpochMilli(ms).atZone(zone)
        return relativeDay(t.toLocalDate().toString(), today, locale) + " " + t.format(DateTimeFormatter.ofPattern("HH:mm", locale))
    }

    /** "45 s", "1 min 11 s", "12 min". */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "$s s"
            s < 600 && s % 60 != 0L -> "${s / 60} min ${s % 60} s"
            else -> "${Math.round(s / 60.0)} min"
        }
    }

    fun usd(v: Double): String = if (v < 0.995) "${Math.round(v * 100)}¢" else "$%.2f".format(v)
}

/** Fraction (0..1) of a list item inside the viewport. */
fun visibleFraction(itemOffset: Int, itemSize: Int, viewportStart: Int, viewportEnd: Int): Float {
    if (itemSize <= 0) return 0f
    val visible = min(itemOffset + itemSize, viewportEnd) - max(itemOffset, viewportStart)
    return visible.coerceAtLeast(0).toFloat() / itemSize
}

/**
 * Passive "seen" signal: an item counts as seen once it has been continuously visible
 * (≥60% of it on screen) for [thresholdMs]. Each id is reported once.
 */
class ImpressionTracker(private val thresholdMs: Long = 1500) {
    private val visibleSince = HashMap<String, Long>()
    private val reported = HashSet<String>()

    fun update(visible: Set<String>, nowMs: Long): List<String> {
        visibleSince.keys.retainAll(visible)
        val out = ArrayList<String>()
        for (id in visible) {
            if (id in reported) continue
            val since = visibleSince.getOrPut(id) { nowMs }
            if (nowMs - since >= thresholdMs) {
                reported += id
                out += id
            }
        }
        return out
    }

    fun markReported(ids: Collection<String>) {
        reported += ids
    }
}

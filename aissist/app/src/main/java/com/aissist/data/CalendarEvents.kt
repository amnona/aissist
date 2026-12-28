package com.aissist.data

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * "Add to calendar", the parts that don't need Android (unit-tested). DeviceCalendar does the
 * writing, through Android's calendar store, which Google Calendar syncs to the user's account.
 */

/** When an event happens: a moment, or a whole day when only the date is known. */
sealed interface EventWhen {
    data class At(val instant: Instant) : EventWhen
    data class On(val date: LocalDate) : EventWhen

    companion object {
        /**
         * Reads an item's event_start/event_end. A time without an offset is read in [zone]. A local
         * midnight without an offset counts as a date: older versions stored dates that way.
         */
        fun parse(value: String?, zone: ZoneId): EventWhen? {
            val v = value?.trim()?.ifEmpty { null } ?: return null
            runCatching { OffsetDateTime.parse(v) }.getOrNull()?.let { return At(it.toInstant()) }
            runCatching { LocalDateTime.parse(v) }.getOrNull()?.let {
                return if (it.toLocalTime() == LocalTime.MIDNIGHT) On(it.toLocalDate()) else At(it.atZone(zone).toInstant())
            }
            runCatching { LocalDate.parse(v) }.getOrNull()?.let { return On(it) }
            return null
        }
    }
}

/** An event to add, built from an item. All-day events run from UTC midnight to UTC midnight, as Android requires. */
data class CalendarEvent(
    val title: String,
    val description: String,
    val location: String?,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    /** The event's time zone ("UTC" for all-day events). */
    val timezone: String,
    /** A reminder this many minutes before the start, or none. */
    val reminderMinutes: Int?,
)

/** A calendar on this phone that aissist can add events to. */
data class CalendarInfo(
    val id: Long,
    val name: String,
    val accountName: String,
    val accountType: String,
    val isPrimary: Boolean = false,
    val color: Int? = null,
    val visible: Boolean = true,
    val syncEvents: Boolean = true,
) {
    val isGoogle: Boolean get() = accountType == GOOGLE_ACCOUNT
    val isAissist: Boolean get() = name.trim().equals(AISSIST_CALENDAR, ignoreCase = true)

    /** The account line under the name ("Phone only" for a calendar that doesn't sync anywhere). */
    val accountLabel: String
        get() = when {
            accountType == LOCAL_ACCOUNT -> "Phone only"
            accountName.isBlank() || accountName == name -> ""
            else -> accountName
        }
}

const val GOOGLE_ACCOUNT = "com.google"
const val LOCAL_ACCOUNT = "LOCAL"
const val AISSIST_CALENDAR = "aissist"

/** Where "Add to calendar" puts events. A setting of this phone. */
sealed interface CalendarTarget {
    /** The calendar named "aissist", once there is one (the default). */
    data object Auto : CalendarTarget

    /** Open the Calendar app's new-event form and pick the calendar there. */
    data object App : CalendarTarget

    data class Fixed(val calendarId: Long) : CalendarTarget

    fun encode(): String? = when (this) {
        Auto -> null
        App -> "app"
        is Fixed -> "id:$calendarId"
    }

    companion object {
        fun decode(v: String?): CalendarTarget = when {
            v == "app" -> App
            v != null && v.startsWith("id:") -> v.removePrefix("id:").toLongOrNull()?.let(::Fixed) ?: Auto
            else -> Auto
        }
    }
}

/** What happened when the user tapped "Add to calendar". */
sealed interface CalendarResult {
    data class Added(val itemId: String, val eventId: Long, val calendarName: String) : CalendarResult

    /** It is already in a calendar on this phone: show the event. */
    data class AlreadyIn(val eventId: Long, val startMs: Long) : CalendarResult

    /** No calendar to use yet (no "aissist" calendar): let the user pick one. */
    data class Choose(val itemId: String, val calendars: List<CalendarInfo>) : CalendarResult

    /** Use the Calendar app's form (no calendar access, or the user prefers it). */
    data class Form(val event: CalendarEvent) : CalendarResult

    data class Failed(val message: String) : CalendarResult
}

object CalendarEvents {
    /** Reminder for events with a time. */
    const val REMINDER_MINUTES = 60

    /** Opens the "Create new calendar" page of Google Calendar on the web. */
    const val CREATE_CALENDAR_URL = "https://calendar.google.com/calendar/r/settings/createcalendar"

    /** How long an event without an end time is taken to last. */
    fun defaultMinutes(category: String): Long = if (category == "music" || category == "event") 120 else 60

    /** The calendar event for an item, or null if it has no usable date. */
    fun from(item: ItemEntity, zone: ZoneId): CalendarEvent? {
        val start = EventWhen.parse(item.eventStart, zone) ?: return null
        val end = EventWhen.parse(item.eventEnd, zone)
        val description = description(item)
        return when (start) {
            is EventWhen.On -> {
                val lastDay = when (end) {
                    is EventWhen.On -> end.date
                    is EventWhen.At -> end.instant.atZone(zone).toLocalDate()
                    null -> start.date
                }.takeIf { !it.isBefore(start.date) } ?: start.date
                CalendarEvent(
                    item.title, description, item.location,
                    startMs = utcMidnight(start.date), endMs = utcMidnight(lastDay.plusDays(1)),
                    allDay = true, timezone = "UTC", reminderMinutes = null,
                )
            }
            is EventWhen.At -> {
                val endAt = (end as? EventWhen.At)?.instant?.takeIf { it.isAfter(start.instant) }
                    ?: start.instant.plus(Duration.ofMinutes(defaultMinutes(item.category)))
                CalendarEvent(
                    item.title, description, item.location,
                    startMs = start.instant.toEpochMilli(), endMs = endAt.toEpochMilli(),
                    allDay = false, timezone = zone.id, reminderMinutes = REMINDER_MINUTES,
                )
            }
        }
    }

    /** Show the button only for events that haven't ended yet. */
    fun canAdd(item: ItemEntity, now: Instant, zone: ZoneId): Boolean =
        from(item, zone)?.let { it.endMs > now.toEpochMilli() } ?: false

    fun description(item: ItemEntity): String = buildString {
        if (item.summary.isNotBlank()) append(item.summary.trim())
        item.url?.let {
            if (isNotEmpty()) append("\n\n")
            append(it)
        }
        if (isNotEmpty()) append("\n\n")
        append("Added from aissist")
        item.interestTitle?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
    }

    private fun utcMidnight(d: LocalDate): Long = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** The calendar named "aissist" (any case), preferring one that syncs to Google. */
    fun findAissist(calendars: List<CalendarInfo>): CalendarInfo? =
        calendars.filter { it.isAissist }
            .sortedWith(compareByDescending<CalendarInfo> { it.isGoogle }.thenByDescending { it.syncEvents }.thenByDescending { it.visible })
            .firstOrNull()

    /** The calendar to add to now, or null when the user has to choose (or chose the Calendar app). */
    fun resolve(target: CalendarTarget, calendars: List<CalendarInfo>): CalendarInfo? = when (target) {
        is CalendarTarget.Fixed -> calendars.firstOrNull { it.id == target.calendarId } ?: findAissist(calendars)
        CalendarTarget.Auto -> findAissist(calendars)
        CalendarTarget.App -> null
    }

    /** The order the chooser lists them: aissist first, then Google calendars (main one first), then the rest. */
    fun forChooser(calendars: List<CalendarInfo>): List<CalendarInfo> = calendars.sortedWith(
        compareByDescending<CalendarInfo> { it.isAissist }
            .thenByDescending { it.isGoogle }
            .thenBy { it.accountName.lowercase() }
            .thenByDescending { it.isPrimary }
            .thenBy { it.name.lowercase() },
    )

    /** What the chooser selects at first: the aissist calendar, else the main Google calendar. */
    fun suggested(calendars: List<CalendarInfo>): CalendarInfo? =
        findAissist(calendars) ?: calendars.firstOrNull { it.isGoogle && it.isPrimary } ?: calendars.firstOrNull()

    private fun CalendarInfo.label(): String = listOf(name.trim(), accountLabel).filter { it.isNotBlank() }.joinToString(" · ")

    /** The Settings line. [calendars] is null when the app may not read calendars. */
    fun targetSummary(target: CalendarTarget, calendars: List<CalendarInfo>?): String = when {
        target == CalendarTarget.App -> "You pick a calendar in the Calendar app each time"
        calendars == null && target is CalendarTarget.Fixed -> "The calendar you picked (allow calendar access to use it)"
        calendars == null -> "Your Google calendar named “aissist” (asks for calendar access first)"
        target is CalendarTarget.Fixed -> calendars.firstOrNull { it.id == target.calendarId }?.label()
            ?: findAissist(calendars)?.let { "${it.label()} (the calendar you picked is gone)" }
            ?: "The calendar you picked is gone. Tap to pick another"
        else -> findAissist(calendars)?.label() ?: "No calendar named “aissist” yet. Tap to set one up"
    }
}

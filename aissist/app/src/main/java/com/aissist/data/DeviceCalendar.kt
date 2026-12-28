package com.aissist.data

import android.Manifest
import android.accounts.Account
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Android's calendar store. Events added here to a Google calendar are uploaded by the Google
 * Calendar sync, so they show up in Google Calendar everywhere. Needs READ/WRITE_CALENDAR.
 */
object DeviceCalendar {
    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun hasPermission(context: Context): Boolean =
        PERMISSIONS.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    /** Calendars the user can add events to (read-only ones such as holidays are left out). */
    fun writable(context: Context): List<CalendarInfo> {
        val projection = arrayOf(
            Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE,
            Calendars.IS_PRIMARY, Calendars.CALENDAR_COLOR, Calendars.VISIBLE, Calendars.SYNC_EVENTS,
        )
        val out = ArrayList<CalendarInfo>()
        context.contentResolver.query(
            Calendars.CONTENT_URI, projection,
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ?", arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null,
        )?.use { c ->
            while (c.moveToNext()) {
                val account = c.getString(2).orEmpty()
                out += CalendarInfo(
                    id = c.getLong(0),
                    name = c.getString(1)?.trim()?.ifBlank { null } ?: account,
                    accountName = account,
                    accountType = c.getString(3).orEmpty(),
                    isPrimary = !c.isNull(4) && c.getInt(4) == 1,
                    color = if (c.isNull(5)) null else c.getInt(5),
                    visible = c.isNull(6) || c.getInt(6) == 1,
                    syncEvents = c.isNull(7) || c.getInt(7) == 1,
                )
            }
        }
        return out
    }

    /** Adds the event (and its reminder) and returns the event's id. */
    fun insert(context: Context, calendarId: Long, e: CalendarEvent): Long {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, e.title)
            put(Events.DESCRIPTION, e.description)
            e.location?.let { put(Events.EVENT_LOCATION, it) }
            put(Events.DTSTART, e.startMs)
            put(Events.DTEND, e.endMs)
            put(Events.ALL_DAY, if (e.allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, e.timezone)
            put(Events.HAS_ALARM, if (e.reminderMinutes != null) 1 else 0)
        }
        val uri = resolver.insert(Events.CONTENT_URI, values) ?: error("The calendar didn't accept the event")
        val id = ContentUris.parseId(uri)
        e.reminderMinutes?.let { minutes ->
            runCatching {
                resolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
                    put(Reminders.EVENT_ID, id)
                    put(Reminders.MINUTES, minutes)
                    put(Reminders.METHOD, Reminders.METHOD_ALERT)
                })
            }
        }
        return id
    }

    /** False once the user deleted the event (it may linger, marked deleted, until the next sync). */
    fun exists(context: Context, eventId: Long): Boolean =
        context.contentResolver.query(
            ContentUris.withAppendedId(Events.CONTENT_URI, eventId), arrayOf(Events._ID, Events.DELETED), null, null, null,
        )?.use { c -> c.moveToFirst() && (c.isNull(1) || c.getInt(1) == 0) } ?: false

    fun delete(context: Context, eventId: Long): Boolean =
        context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), null, null) > 0

    /** A calendar made on the web can arrive hidden or not synced on the phone; events in it would not upload. */
    fun showAndSync(context: Context, calendar: CalendarInfo) {
        if (calendar.visible && calendar.syncEvents) return
        runCatching {
            context.contentResolver.update(
                ContentUris.withAppendedId(Calendars.CONTENT_URI, calendar.id),
                ContentValues().apply {
                    put(Calendars.VISIBLE, 1)
                    put(Calendars.SYNC_EVENTS, 1)
                },
                null, null,
            )
        }
    }

    /** Asks Google's calendar sync to run now, e.g. to pick up a calendar just created on the web. */
    fun requestSync(calendars: List<CalendarInfo>) {
        val extras = Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        calendars.filter { it.isGoogle && it.accountName.isNotBlank() }.map { it.accountName }.distinct().forEach { name ->
            runCatching { ContentResolver.requestSync(Account(name, GOOGLE_ACCOUNT), CalendarContract.AUTHORITY, extras) }
        }
    }

    /** The Calendar app's new-event form, filled in; the user picks the calendar and saves. */
    fun insertIntent(e: CalendarEvent): Intent {
        // The form reads all-day times in the phone's zone, not UTC.
        fun local(ms: Long) = if (!e.allDay) ms
        else Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return Intent(Intent.ACTION_INSERT, Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, local(e.startMs))
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, local(e.endMs))
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.allDay)
            .putExtra(Events.TITLE, e.title)
            .putExtra(Events.DESCRIPTION, e.description)
            .apply { e.location?.let { putExtra(Events.EVENT_LOCATION, it) } }
    }

    /** Opens the event in the Calendar app. */
    fun viewIntent(eventId: Long, startMs: Long): Intent =
        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(Events.CONTENT_URI, eventId))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
}

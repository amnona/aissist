package com.aissist.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aissist.data.CalendarEvents
import com.aissist.data.CalendarInfo
import com.aissist.data.CalendarTarget
import com.aissist.data.DeviceCalendar
import kotlinx.coroutines.delay

/**
 * Returns a function that runs [onReady] with its key once the app may use the calendar, asking for
 * access first if needed. [onReady] also runs if the user says no: the caller then falls back to the
 * Calendar app's form, which needs no access.
 */
@Composable
fun rememberCalendarAccess(onReady: (String) -> Unit): (String) -> Unit {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onReady)
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val key = pending
        pending = null
        if (key != null) latest(key)
    }
    return remember(launcher, context) {
        { key: String ->
            if (DeviceCalendar.hasPermission(context)) {
                latest(key)
            } else {
                pending = key
                launcher.launch(DeviceCalendar.PERMISSIONS)
            }
        }
    }
}

/** Opens a calendar screen; false if there is no app for it. */
fun startCalendarActivity(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}

private fun icon(inCalendar: Boolean) = if (inCalendar) Icons.Filled.EventAvailable else Icons.Outlined.CalendarMonth
private fun label(inCalendar: Boolean) = if (inCalendar) "In your calendar" else "Add to calendar"

/** The detail view's button: "Add to calendar", then "In your calendar" (opens the event). */
@Composable
fun CalendarChip(inCalendar: Boolean, accent: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    AssistChip(
        onClick = onClick,
        label = { Text(label(inCalendar)) },
        leadingIcon = {
            Icon(icon(inCalendar), null, Modifier.size(AssistChipDefaults.IconSize),
                tint = if (inCalendar) accent else LocalContentColor.current)
        },
        modifier = modifier,
    )
}

/** The card's small calendar button. */
@Composable
fun CalendarIconButton(inCalendar: Boolean, accent: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon(inCalendar), label(inCalendar), Modifier.size(20.dp),
            tint = if (inCalendar) accent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Picks the calendar for "Add to calendar": for one item ([forItem]), or as the Settings choice.
 * While there is no calendar named "aissist" it says how to make one, and keeps looking for it
 * when the user comes back (a calendar made on the web reaches the phone with the next sync).
 */
@Composable
fun CalendarChooserDialog(
    calendars: List<CalendarInfo>,
    forItem: Boolean,
    current: CalendarTarget = CalendarTarget.Auto,
    reload: suspend () -> List<CalendarInfo>,
    requestSync: (List<CalendarInfo>) -> Unit,
    onPick: (target: CalendarTarget, remember: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var list by remember { mutableStateOf(CalendarEvents.forChooser(calendars)) }
    val aissist = CalendarEvents.findAissist(list)
    var touched by remember { mutableStateOf(false) }
    var choice by remember {
        mutableStateOf(
            if (!forItem) current
            else CalendarEvents.suggested(list)?.let { CalendarTarget.Fixed(it.id) } ?: CalendarTarget.App,
        )
    }
    var rememberIt by remember { mutableStateOf(false) }
    var looks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        looks++
        onPauseOrDispose { }
    }
    LaunchedEffect(looks) {
        if (looks == 0 || list.isEmpty() || CalendarEvents.findAissist(list) != null) return@LaunchedEffect
        requestSync(list)
        repeat(20) {
            delay(3_000)
            val fresh = CalendarEvents.forChooser(reload())
            if (fresh.isNotEmpty()) list = fresh
            val found = CalendarEvents.findAissist(fresh) ?: return@repeat
            if (!touched) choice = if (forItem) CalendarTarget.Fixed(found.id) else CalendarTarget.Auto
            return@LaunchedEffect
        }
    }
    fun pick(t: CalendarTarget) {
        choice = t
        touched = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.CalendarMonth, null) },
        title = { Text(if (forItem) "Add to which calendar?" else "Calendar for events") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    list.isEmpty() -> Text(
                        "aissist can't see your calendars (calendar access is off), so it opens the Calendar app's form instead.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    aissist == null -> {
                        Text(
                            "To keep aissist's events in their own calendar, create one named “aissist” in Google Calendar on the web: " +
                                "Other calendars → + → Create new calendar (the phone app can't create calendars). " +
                                "aissist uses it as soon as it reaches this phone.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = { openUrl(context, CalendarEvents.CREATE_CALENDAR_URL) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Create it in Google Calendar")
                        }
                    }
                }
                if (!forItem) {
                    ChoiceRow(
                        selected = choice == CalendarTarget.Auto,
                        title = "Automatic",
                        subtitle = if (aissist != null) "Your “aissist” calendar" else "The calendar named “aissist”, once you make it",
                        onClick = { pick(CalendarTarget.Auto) },
                    )
                }
                list.forEach { cal ->
                    ChoiceRow(
                        selected = choice == CalendarTarget.Fixed(cal.id),
                        title = cal.name,
                        subtitle = listOfNotNull("Main calendar".takeIf { cal.isPrimary }, cal.accountLabel.ifBlank { null }).joinToString(" · "),
                        color = cal.color?.let { Color(it) },
                        onClick = { pick(CalendarTarget.Fixed(cal.id)) },
                    )
                }
                ChoiceRow(
                    selected = choice == CalendarTarget.App,
                    title = "Choose in the Calendar app",
                    subtitle = if (forItem) "Opens its new-event form" else "Opens its new-event form each time",
                    onClick = { pick(CalendarTarget.App) },
                )
                val pickedAissist = (choice as? CalendarTarget.Fixed)?.calendarId == aissist?.id
                if (forItem && !pickedAissist) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(rememberIt, role = Role.Checkbox) { rememberIt = it }
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = rememberIt, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text("Use it from now on", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(choice, rememberIt) }) { Text(if (forItem) "Add" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ChoiceRow(selected: Boolean, title: String, subtitle: String, onClick: () -> Unit, color: Color? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        if (color != null) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

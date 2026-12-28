package com.aissist.sync

import com.aissist.data.ItemEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The plaintext of one synced record, before encryption. d = deleted (tombstone). */
@Serializable
data class Envelope(val k: String, val u: Long, val d: Boolean = false, val v: JsonElement? = null)

/**
 * Two copies of an item: content comes from the newer copy; feedback is merged field by field so
 * a 👍 on one phone and "seen" on another both survive.
 */
fun mergeItems(a: ItemEntity, b: ItemEntity): ItemEntity {
    val newer = if (b.updatedAt > a.updatedAt) b else a
    val older = if (newer === b) a else b
    val state = if ((b.stateAt ?: -1) > (a.stateAt ?: -1)) b else a
    fun minOf(x: Long?, y: Long?): Long? = listOfNotNull(x, y).minOrNull()
    return newer.copy(
        rating = state.rating,
        comment = state.comment,
        reasonChips = state.reasonChips,
        stateAt = state.stateAt,
        seenAt = minOf(newer.seenAt, older.seenAt),
        openedAt = minOf(newer.openedAt, older.openedAt),
        linkClickedAt = minOf(newer.linkClickedAt, older.linkClickedAt),
        dismissedAt = minOf(newer.dismissedAt, older.dismissedAt),
        calendarAt = minOf(newer.calendarAt, older.calendarAt),
        openCount = maxOf(a.openCount, b.openCount),
        dwellMs = maxOf(a.dwellMs, b.dwellMs),
        updatedAt = maxOf(a.updatedAt, b.updatedAt),
    )
}

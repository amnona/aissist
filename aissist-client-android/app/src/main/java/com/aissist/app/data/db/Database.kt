package com.aissist.app.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.aissist.app.data.api.AppJson
import com.aissist.app.data.api.ItemDto
import com.aissist.app.data.api.ItemLinkDto
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.flow.Flow

const val CHIP_SEP = "\u001F"

/** An item as shown on this device, including the local feedback state. */
@Entity(tableName = "items", indices = [Index("digestDate")])
data class ItemEntity(
    @PrimaryKey val id: String,
    val runId: Int,
    val digestDate: String,
    val interestId: Int?,
    val interestTitle: String?,
    val title: String,
    val summary: String,
    val whyRelevant: String,
    val category: String,
    val url: String?,
    val sourceName: String?,
    val imageUrl: String?,
    val eventStart: String?,
    val eventEnd: String?,
    val location: String?,
    val relevance: Double,
    val urgency: String,
    val rank: Int,
    val createdAt: String,
    val rating: Int = 0,
    val comment: String? = null,
    val reasonChips: String = "",
    val seen: Boolean = false,
    val opened: Boolean = false,
    val linkClicked: Boolean = false,
    val dismissed: Boolean = false,
    // Added in schema 2: extras that a standing request asked for.
    val detailsTitle: String? = null,
    val details: String? = null,
    val linksJson: String? = null,
)

private val LinkList = ListSerializer(ItemLinkDto.serializer())

fun ItemEntity.links(): List<ItemLinkDto> =
    linksJson?.let { runCatching { AppJson.decodeFromString(LinkList, it) }.getOrNull() }.orEmpty()

fun ItemEntity.chips(): List<String> = if (reasonChips.isEmpty()) emptyList() else reasonChips.split(CHIP_SEP)

fun ItemDto.toEntity() = ItemEntity(
    id = id, runId = runId, digestDate = digestDate, interestId = interestId, interestTitle = interestTitle,
    title = title, summary = summary, whyRelevant = whyRelevant, category = category, url = url,
    sourceName = sourceName, imageUrl = imageUrl, eventStart = eventStart, eventEnd = eventEnd,
    location = location, relevance = relevance, urgency = urgency, rank = rank, createdAt = createdAt,
    rating = feedback.rating, comment = feedback.comment, reasonChips = feedback.reasonChips.joinToString(CHIP_SEP),
    seen = feedback.seen, opened = feedback.opened, linkClicked = feedback.linkClicked, dismissed = feedback.dismissed,
    detailsTitle = detailsTitle, details = details,
    linksJson = links.takeIf { it.isNotEmpty() }?.let { AppJson.encodeToString(LinkList, it) },
)

@Entity(tableName = "digests")
data class DigestEntity(
    @PrimaryKey val date: String,
    val headline: String?,
    val weatherJson: String?,
    val nItems: Int,
    val status: String,
)

/** Feedback waiting to be uploaded (one serialized FeedbackInDto per row). */
@Entity(tableName = "outbox")
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemId: String,
    val payload: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface ItemDao {
    @Query("SELECT * FROM items WHERE digestDate = :date ORDER BY runId DESC, rank ASC")
    fun forDate(date: String): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items ORDER BY digestDate DESC, runId DESC, rank ASC")
    fun all(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<ItemEntity>): List<Long>

    @Query("UPDATE items SET rating = :rating WHERE id = :id")
    suspend fun setRating(id: String, rating: Int)

    @Query("UPDATE items SET comment = :comment, reasonChips = :chips WHERE id = :id")
    suspend fun setComment(id: String, comment: String?, chips: String)

    @Query("UPDATE items SET seen = 1 WHERE id = :id")
    suspend fun markSeen(id: String)

    @Query("UPDATE items SET opened = 1, seen = 1 WHERE id = :id")
    suspend fun markOpened(id: String)

    @Query("UPDATE items SET linkClicked = 1 WHERE id = :id")
    suspend fun markLinkClicked(id: String)

    @Query("UPDATE items SET dismissed = 1 WHERE id = :id")
    suspend fun markDismissed(id: String)

    @Query("DELETE FROM items")
    suspend fun clear()
}

@Dao
interface DigestDao {
    @Upsert
    suspend fun upsertAll(digests: List<DigestEntity>)

    @Query("SELECT * FROM digests ORDER BY date DESC")
    fun all(): Flow<List<DigestEntity>>

    @Query("SELECT * FROM digests WHERE date = :date")
    fun observe(date: String): Flow<DigestEntity?>

    @Query("DELETE FROM digests")
    suspend fun clear()
}

@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(entry: OutboxEntity): Long

    @Query("SELECT * FROM outbox ORDER BY id LIMIT :limit")
    suspend fun batch(limit: Int): List<OutboxEntity>

    @Query("DELETE FROM outbox WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM outbox")
    fun count(): Flow<Int>

    @Query("DELETE FROM outbox")
    suspend fun clear()
}

@Database(
    entities = [ItemEntity::class, DigestEntity::class, OutboxEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun items(): ItemDao
    abstract fun digests(): DigestDao
    abstract fun outbox(): OutboxDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "aissist.db")
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}

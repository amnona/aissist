package com.aissist.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import com.aissist.engine.AppJson
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject

class Converters {
    private val strings: KSerializer<List<String>> = ListSerializer(String.serializer())
    private val links: KSerializer<List<ItemLink>> = ListSerializer(ItemLink.serializer())
    private val results: KSerializer<List<InterestResult>> = ListSerializer(InterestResult.serializer())

    @TypeConverter fun fromJson(v: JsonObject): String = v.toString()
    @TypeConverter fun toJson(v: String): JsonObject =
        runCatching { AppJson.decodeFromString(JsonObject.serializer(), v) }.getOrElse { JsonObject(emptyMap()) }

    @TypeConverter fun fromStrings(v: List<String>): String = AppJson.encodeToString(strings, v)
    @TypeConverter fun toStrings(v: String): List<String> = runCatching { AppJson.decodeFromString(strings, v) }.getOrElse { emptyList() }

    @TypeConverter fun fromLinks(v: List<ItemLink>): String = AppJson.encodeToString(links, v)
    @TypeConverter fun toLinks(v: String): List<ItemLink> = runCatching { AppJson.decodeFromString(links, v) }.getOrElse { emptyList() }

    @TypeConverter fun fromResults(v: List<InterestResult>): String = AppJson.encodeToString(results, v)
    @TypeConverter fun toResults(v: String): List<InterestResult> =
        runCatching { AppJson.decodeFromString(results, v) }.getOrElse { emptyList() }

    @TypeConverter fun fromWeather(v: WeatherToday?): String? = v?.let { AppJson.encodeToString(WeatherToday.serializer(), it) }
    @TypeConverter fun toWeather(v: String?): WeatherToday? =
        v?.let { runCatching { AppJson.decodeFromString(WeatherToday.serializer(), it) }.getOrNull() }
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profile WHERE id = 'me'")
    suspend fun get(): UserProfile?

    @Query("SELECT * FROM profile WHERE id = 'me'")
    fun observe(): Flow<UserProfile?>

    @Upsert
    suspend fun upsert(p: UserProfile)
}

@Dao
interface InterestDao {
    @Query("SELECT * FROM interests ORDER BY position, createdAt")
    fun observe(): Flow<List<Interest>>

    @Query("SELECT * FROM interests ORDER BY position, createdAt")
    suspend fun list(): List<Interest>

    @Query("SELECT * FROM interests WHERE id = :id")
    suspend fun get(id: String): Interest?

    @Upsert
    suspend fun upsert(i: Interest)

    @Query("DELETE FROM interests WHERE id = :id")
    suspend fun delete(id: String)
}

/** Items per run, for runs and for items whose run row is missing (e.g. not synced yet). */
data class RunCount(val runId: String, val digestDate: String, val n: Int, val firstAt: Long)

@Dao
interface ItemDao {
    @Query("SELECT * FROM items ORDER BY digestDate DESC, createdAt DESC, rank ASC")
    fun observeAll(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE runId = :runId ORDER BY rank ASC")
    fun forRun(runId: String): Flow<List<ItemEntity>>

    @Query("SELECT runId, MIN(digestDate) AS digestDate, COUNT(*) AS n, MIN(createdAt) AS firstAt FROM items GROUP BY runId")
    fun countsByRun(): Flow<List<RunCount>>

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    @Upsert
    suspend fun upsert(item: ItemEntity)

    @Upsert
    suspend fun upsertAll(items: List<ItemEntity>)

    @Query("SELECT * FROM items WHERE interestId = :interestId AND createdAt >= :since ORDER BY createdAt DESC")
    suspend fun forInterestSince(interestId: String, since: Long): List<ItemEntity>

    /** Rated, commented or put-in-the-calendar items, comments first, newest first. */
    @Query(
        "SELECT * FROM items WHERE interestId = :interestId AND (rating != 0 OR comment IS NOT NULL OR calendarAt IS NOT NULL) " +
            "ORDER BY (comment IS NULL), COALESCE(stateAt, updatedAt) DESC LIMIT :limit"
    )
    suspend fun feedbackExamples(interestId: String, limit: Int): List<ItemEntity>

    @Query(
        "SELECT * FROM items WHERE rating != 0 OR comment IS NOT NULL OR openedAt IS NOT NULL " +
            "OR seenAt IS NOT NULL OR dismissedAt IS NOT NULL OR calendarAt IS NOT NULL ORDER BY updatedAt DESC LIMIT :limit"
    )
    suspend fun withFeedback(limit: Int): List<ItemEntity>

    @Query(
        "SELECT COUNT(*) FROM items WHERE updatedAt > :since AND (rating != 0 OR comment IS NOT NULL " +
            "OR openedAt IS NOT NULL OR dismissedAt IS NOT NULL OR calendarAt IS NOT NULL)"
    )
    suspend fun feedbackCountSince(since: Long): Int

    @Query("SELECT dedupeKey FROM items")
    suspend fun dedupeKeys(): List<String>

    @Query("SELECT COUNT(*) FROM items")
    suspend fun count(): Int

    @Query("SELECT id FROM items")
    suspend fun ids(): List<String>
}

@Dao
interface RunDao {
    @Query("SELECT * FROM runs ORDER BY digestDate DESC, startedAt DESC")
    fun observeAll(): Flow<List<RunEntity>>

    @Query("SELECT * FROM runs WHERE digestDate = :date ORDER BY startedAt DESC")
    suspend fun onDate(date: String): List<RunEntity>

    @Query("SELECT * FROM runs WHERE status = 'done' ORDER BY startedAt DESC LIMIT 1")
    suspend fun lastDone(): RunEntity?

    @Query("SELECT * FROM runs ORDER BY startedAt DESC LIMIT 1")
    suspend fun latest(): RunEntity?

    @Query("SELECT * FROM runs WHERE status = 'running'")
    suspend fun running(): List<RunEntity>

    @Query("SELECT * FROM runs WHERE id = :id")
    suspend fun get(id: String): RunEntity?

    @Query("SELECT COALESCE(SUM(costUsd), 0) FROM runs WHERE startedAt >= :since")
    suspend fun costSince(since: Long): Double

    @Upsert
    suspend fun upsert(r: RunEntity)

    @Query("SELECT id FROM runs")
    suspend fun ids(): List<String>
}

@Dao
interface InstructionDao {
    @Query("SELECT * FROM instructions ORDER BY createdAt")
    suspend fun list(): List<Instruction>

    @Query("SELECT * FROM instructions WHERE id = :id")
    suspend fun get(id: String): Instruction?

    @Query("SELECT * FROM instructions WHERE interestId = :interestId")
    suspend fun forInterest(interestId: String): List<Instruction>

    @Upsert
    suspend fun upsert(i: Instruction)

    @Query("DELETE FROM instructions WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface TasteDao {
    @Query("SELECT * FROM taste_profiles ORDER BY createdAt DESC LIMIT 1")
    suspend fun latest(): TasteProfileVersion?

    @Query("SELECT * FROM taste_profiles WHERE id = :id")
    suspend fun get(id: String): TasteProfileVersion?

    @Query("SELECT COUNT(*) FROM taste_profiles")
    suspend fun count(): Int

    @Upsert
    suspend fun upsert(v: TasteProfileVersion)

    @Query("SELECT id FROM taste_profiles")
    suspend fun ids(): List<String>
}

@Dao
interface PendingSyncDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun mark(p: PendingSync)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markAll(p: List<PendingSync>)

    @Query("SELECT * FROM pending_sync ORDER BY at LIMIT :limit")
    suspend fun batch(limit: Int): List<PendingSync>

    /** Only clears the mark if the row did not change again while it was uploading. */
    @Query("DELETE FROM pending_sync WHERE `key` = :key AND at = :at")
    suspend fun clear(key: String, at: Long)

    @Query("SELECT COUNT(*) FROM pending_sync")
    fun count(): Flow<Int>

    @Query("SELECT * FROM pending_sync WHERE `key` = :key")
    suspend fun get(key: String): PendingSync?
}

/** Items this phone put into a calendar (local only). */
@Dao
interface CalendarLinkDao {
    @Query("SELECT * FROM calendar_links")
    fun observeAll(): Flow<List<CalendarLink>>

    @Query("SELECT * FROM calendar_links")
    suspend fun all(): List<CalendarLink>

    @Query("SELECT * FROM calendar_links WHERE itemId = :itemId")
    suspend fun get(itemId: String): CalendarLink?

    @Upsert
    suspend fun upsert(link: CalendarLink)

    @Query("DELETE FROM calendar_links WHERE itemId = :itemId")
    suspend fun delete(itemId: String)
}

@Database(
    entities = [
        UserProfile::class, Interest::class, ItemEntity::class, RunEntity::class,
        Instruction::class, TasteProfileVersion::class, PendingSync::class, CalendarLink::class,
    ],
    version = 3,
    exportSchema = true,
    // Keep every migration: the phone's data must survive app updates.
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profile(): ProfileDao
    abstract fun interests(): InterestDao
    abstract fun items(): ItemDao
    abstract fun runs(): RunDao
    abstract fun instructions(): InstructionDao
    abstract fun taste(): TasteDao
    abstract fun pending(): PendingSyncDao
    abstract fun calendarLinks(): CalendarLinkDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "aissist-local.db").build()
    }
}

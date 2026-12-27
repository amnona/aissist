package com.aissist.data

import com.aissist.engine.EngineStore

/** Record types that cloud sync knows about ("type/id"). */
object RecordType {
    const val PROFILE = "profile"
    const val INTEREST = "interest"
    const val ITEM = "item"
    const val RUN = "run"
    const val REQUEST = "request"
    const val TASTE = "taste"
    const val SECRET = "secret"
}

/**
 * The engine's storage, backed by Room. Every local write is also noted in pending_sync so
 * cloud sync can upload it; [onChange] then asks for a sync soon.
 */
class RoomStore(val db: AppDatabase, private val onChange: () -> Unit = {}) : EngineStore {

    suspend fun markDirty(type: String, id: String) {
        db.pending().mark(PendingSync("$type/$id", System.currentTimeMillis()))
        onChange()
    }

    suspend fun markDirty(keys: List<String>) {
        if (keys.isEmpty()) return
        val now = System.currentTimeMillis()
        db.pending().markAll(keys.map { PendingSync(it, now) })
        onChange()
    }

    override suspend fun profile(): UserProfile = db.profile().get() ?: UserProfile()
    override suspend fun tasteProfile(): TasteProfileVersion? = db.taste().latest()
    override suspend fun interests(): List<Interest> = db.interests().list()
    override suspend fun shownKeys(): Set<String> = db.items().dedupeKeys().toSet()
    override suspend fun itemsForInterestSince(interestId: String, since: Long) = db.items().forInterestSince(interestId, since)
    override suspend fun feedbackExamples(interestId: String, limit: Int) = db.items().feedbackExamples(interestId, limit)
    override suspend fun itemsWithFeedback(limit: Int) = db.items().withFeedback(limit)
    override suspend fun feedbackCountSince(since: Long) = db.items().feedbackCountSince(since)
    override suspend fun instructions(): List<Instruction> = db.instructions().list()
    override suspend fun lastDoneRun(): RunEntity? = db.runs().lastDone()
    override suspend fun runsOn(date: String): List<RunEntity> = db.runs().onDate(date)
    override suspend fun runningRuns(): List<RunEntity> = db.runs().running()

    override suspend fun saveRun(run: RunEntity) {
        db.runs().upsert(run)
        markDirty(RecordType.RUN, run.id)
    }

    override suspend fun saveItems(items: List<ItemEntity>) {
        db.items().upsertAll(items)
        markDirty(items.map { "${RecordType.ITEM}/${it.id}" })
    }

    override suspend fun saveTasteProfile(v: TasteProfileVersion) {
        db.taste().upsert(v)
        markDirty(RecordType.TASTE, v.id)
    }

    suspend fun saveProfile(p: UserProfile) {
        db.profile().upsert(p)
        markDirty(RecordType.PROFILE, p.id)
    }

    suspend fun saveInterest(i: Interest) {
        db.interests().upsert(i)
        markDirty(RecordType.INTEREST, i.id)
    }

    suspend fun deleteInterest(id: String) {
        db.interests().delete(id)
        markDirty(RecordType.INTEREST, id)
    }

    suspend fun saveItem(item: ItemEntity) {
        db.items().upsert(item)
        markDirty(RecordType.ITEM, item.id)
    }

    suspend fun saveInstruction(i: Instruction) {
        db.instructions().upsert(i)
        markDirty(RecordType.REQUEST, i.id)
    }

    suspend fun deleteInstruction(id: String) {
        db.instructions().delete(id)
        markDirty(RecordType.REQUEST, id)
    }
}

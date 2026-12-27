package com.aissist.engine

import com.aissist.data.Instruction
import com.aissist.data.Interest
import com.aissist.data.ItemEntity
import com.aissist.data.RunEntity
import com.aissist.data.TasteProfileVersion
import com.aissist.data.UserProfile

/** Everything the engine reads and writes. Room implements it in the app; tests use a fake. */
interface EngineStore {
    suspend fun profile(): UserProfile
    suspend fun tasteProfile(): TasteProfileVersion?
    suspend fun interests(): List<Interest>
    suspend fun shownKeys(): Set<String>
    suspend fun itemsForInterestSince(interestId: String, since: Long): List<ItemEntity>
    suspend fun feedbackExamples(interestId: String, limit: Int): List<ItemEntity>
    suspend fun itemsWithFeedback(limit: Int): List<ItemEntity>
    suspend fun feedbackCountSince(since: Long): Int
    suspend fun instructions(): List<Instruction>
    suspend fun lastDoneRun(): RunEntity?
    suspend fun runsOn(date: String): List<RunEntity>
    suspend fun runningRuns(): List<RunEntity>
    suspend fun saveRun(run: RunEntity)
    suspend fun saveItems(items: List<ItemEntity>)
    suspend fun saveTasteProfile(v: TasteProfileVersion)
}

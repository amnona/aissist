package com.aissist

import androidx.work.WorkInfo
import com.aissist.data.ItemEntity
import com.aissist.data.Digest
import com.aissist.data.InterestResult
import com.aissist.data.Repository
import com.aissist.data.RunCount
import com.aissist.data.RunEntity
import com.aissist.engine.AppJson
import com.aissist.sync.Envelope
import com.aissist.sync.SyncCrypto
import com.aissist.sync.SyncKeys
import com.aissist.sync.Winner
import com.aissist.sync.lww
import com.aissist.sync.mergeItems
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.AEADBadTagException

class SyncTest {
    @Test fun passphraseWrapsTheDataKey() {
        val dataKey = SyncCrypto.randomBytes(32)
        val salt = SyncCrypto.randomBytes(16)
        val kek = SyncCrypto.deriveKek("correct horse battery".toCharArray(), salt, 1000)
        val wrapped = SyncCrypto.seal(kek, dataKey, SyncCrypto.wrapAad("uid1"))
        val again = SyncCrypto.deriveKek("correct horse battery".toCharArray(), salt, 1000)
        assertArrayEquals(dataKey, SyncCrypto.open(again, wrapped, SyncCrypto.wrapAad("uid1")))

        val wrong = SyncCrypto.deriveKek("wrong horse battery".toCharArray(), salt, 1000)
        expectBadTag { SyncCrypto.open(wrong, wrapped, SyncCrypto.wrapAad("uid1")) }
        // Bound to the account: a wrapped key copied to another account doesn't open.
        expectBadTag { SyncCrypto.open(again, wrapped, SyncCrypto.wrapAad("uid2")) }
    }

    @Test fun recordsAreEncryptedAndBoundToTheirDocument() {
        val keys = SyncKeys(SyncCrypto.randomBytes(32))
        val id = keys.docId("item/abc")
        assertEquals(40, id.length)
        assertEquals(id, keys.docId("item/abc"))
        assertNotEquals(id, keys.docId("item/abd"))
        assertNotEquals(id, SyncKeys(SyncCrypto.randomBytes(32)).docId("item/abc")) // ids depend on the key

        val env = Envelope("item/abc", 42, v = JsonPrimitive("secret title"))
        val plain = AppJson.encodeToString(Envelope.serializer(), env).encodeToByteArray()
        val sealed = keys.encrypt(id, plain)
        assertTrue(!String(sealed, Charsets.ISO_8859_1).contains("secret title"))
        assertNotEquals(sealed.toList(), keys.encrypt(id, plain).toList()) // fresh nonce each time
        assertEquals(env, AppJson.decodeFromString(Envelope.serializer(), keys.decrypt(id, sealed).decodeToString()))
        expectBadTag { keys.decrypt(keys.docId("item/other"), sealed) } // moved to another document
        expectBadTag { SyncKeys(SyncCrypto.randomBytes(32)).decrypt(id, sealed) }
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        expectBadTag { keys.decrypt(id, tampered) }
    }

    private fun expectBadTag(block: () -> Unit) {
        try {
            block()
            fail("expected AEADBadTagException")
        } catch (_: AEADBadTagException) {
        }
    }

    @Test fun lastWriterWins() {
        assertEquals(Winner.REMOTE, lww(null, 1))
        assertEquals(Winner.REMOTE, lww(1, 2))
        assertEquals(Winner.LOCAL, lww(3, 2))
        assertEquals(Winner.SAME, lww(2, 2))
    }

    @Test fun itemFeedbackFromTwoPhonesIsMerged() {
        val base = ItemEntity(id = "i", runId = "r", digestDate = "2026-12-25", title = "Gig", createdAt = 1, updatedAt = 1)
        // Phone A: rated 👍 at 10 and saw it at 5. Phone B: opened it at 7 (seen at 7), dwell 4 s, later.
        val a = base.copy(rating = 1, stateAt = 10, seenAt = 5, openCount = 1, dwellMs = 1000, updatedAt = 10)
        val b = base.copy(seenAt = 7, openedAt = 7, openCount = 2, dwellMs = 4000, updatedAt = 12)
        val m = mergeItems(a, b)
        assertEquals(m, mergeItems(b, a)) // order doesn't matter
        assertEquals(1, m.rating)
        assertEquals(10L, m.stateAt)
        assertEquals(5L, m.seenAt) // earliest
        assertEquals(7L, m.openedAt)
        assertEquals(2, m.openCount)
        assertEquals(4000L, m.dwellMs)
        assertEquals(12L, m.updatedAt)
        // A newer rating replaces the older one together with its comment.
        val c = base.copy(rating = -1, comment = "too far", reasonChips = listOf("Too far"), stateAt = 20, updatedAt = 20)
        val m2 = mergeItems(m, c)
        assertEquals(-1, m2.rating)
        assertEquals("too far", m2.comment)
        assertEquals(listOf("Too far"), m2.reasonChips)
        assertEquals(mergeItems(m2, m2), m2)
        // "Added to calendar" on one phone survives a later change on the other.
        val d = base.copy(calendarAt = 15, updatedAt = 15)
        val e = base.copy(seenAt = 30, updatedAt = 30)
        assertEquals(15L, mergeItems(d, e).calendarAt)
        assertEquals(15L, mergeItems(e, d).calendarAt)
    }

    @Test fun oneDigestPerRunNewestFirst() {
        val hour = 3_600_000L
        val now = 100 * hour
        val runs = listOf(
            RunEntity(id = "a", digestDate = "2026-12-25", status = "failed", startedAt = 1 * hour, error = "boom", costUsd = 0.01),
            RunEntity(id = "b", digestDate = "2026-12-25", status = "done", startedAt = 2 * hour, headline = "Hi", costUsd = 0.02),
            RunEntity(id = "c", digestDate = "2026-12-26", status = "running", startedAt = 90 * hour, // killed hours ago
                results = listOf(InterestResult("i1", "Jazz", status = InterestResult.OK, nItems = 2), InterestResult("i2", "Papers"))),
            RunEntity(id = "d", digestDate = "2026-12-27", status = "running", startedAt = now - 60_000),
        )
        val counts = listOf(RunCount("b", "2026-12-25", 4, 2 * hour), RunCount("srv-2026-12-20", "2026-12-20", 2, 0))
        val d = Repository.buildDigests(runs, counts, now)
        assertEquals(listOf("d", "c", "b", "a", "srv-2026-12-20"), d.map { it.runId })
        assertEquals("running", d[0].status)
        assertEquals("failed", d[1].status) // stale
        assertEquals(listOf(InterestResult.OK, InterestResult.FAILED), d[1].results.map { it.status })
        assertEquals("Hi", d[2].headline)
        assertEquals(4, d[2].nItems)
        assertEquals(0.02, d[2].costUsd, 1e-9)
        assertEquals("boom", d[3].error)
        // A finished run's own count holds until its item rows show up.
        val justDone = Repository.buildDigests(listOf(RunEntity(id = "e", digestDate = "2026-12-27", status = "done", nItems = 10)), emptyList(), now)
        assertEquals(10, justDone.single().nItems)
        assertEquals(0, d[3].nItems)
        assertEquals("done", d[4].status) // items without a run row
        assertEquals(2, d[4].nItems)
    }

    private fun digest(id: String, at: Long, status: String = "done") =
        Digest(runId = id, date = "2026-12-27", trigger = "manual", status = status, startedAt = at)

    @Test fun todayShowsTheNewestFinishedRefresh() {
        val list = listOf(digest("new", 30, "running"), digest("prev", 20), digest("old", 10))
        val s = Repository.refreshStateOf(list, listOf(WorkInfo.State.RUNNING), requestedAt = 25)
        assertEquals("prev", s.current?.runId)
        assertEquals("new", s.running?.runId)
        assertFalse(s.queued)

        // Asked for, job not started: queued.
        val waiting = Repository.refreshStateOf(list.drop(1), listOf(WorkInfo.State.ENQUEUED), requestedAt = 25)
        assertTrue(waiting.queued)
        assertEquals("prev", waiting.current?.runId)
        // The job started (syncing first) but its run is not there yet: still "starting".
        assertTrue(Repository.refreshStateOf(list.drop(1), listOf(WorkInfo.State.RUNNING), requestedAt = 25).queued)
        // The run finished while the job wraps up: not queued again.
        val finished = listOf(digest("new", 30), digest("prev", 20))
        val after = Repository.refreshStateOf(finished, listOf(WorkInfo.State.RUNNING), requestedAt = 25)
        assertFalse(after.queued)
        assertEquals("new", after.current?.runId)
        assertFalse(Repository.refreshStateOf(finished, listOf(WorkInfo.State.SUCCEEDED), requestedAt = 25).busy)
    }
}

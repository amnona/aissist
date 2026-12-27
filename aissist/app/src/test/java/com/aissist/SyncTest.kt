package com.aissist

import com.aissist.data.ItemEntity
import com.aissist.data.Repository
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
    }

    @Test fun digestsCombineRunsAndCounts() {
        val runs = listOf(
            RunEntity(id = "a", digestDate = "2026-12-25", status = "failed", startedAt = 1, error = "boom", costUsd = 0.01),
            RunEntity(id = "b", digestDate = "2026-12-25", status = "done", startedAt = 2, headline = "Hi", costUsd = 0.02),
            RunEntity(id = "c", digestDate = "2026-12-26", status = "failed", startedAt = 3, error = "no key"),
        )
        val d = Repository.buildDigests(runs, mapOf("2026-12-25" to 4, "2026-12-20" to 2))
        assertEquals(listOf("2026-12-26", "2026-12-25", "2026-12-20"), d.map { it.date })
        assertEquals("failed", d[0].status)
        assertEquals("no key", d[0].error)
        assertEquals("Hi", d[1].headline)
        assertEquals("done", d[1].status)
        assertEquals(null, d[1].error)
        assertEquals(0.03, d[1].costUsd, 1e-9)
        assertEquals(4, d[1].nItems)
        assertEquals("done", d[2].status) // imported items without a run
    }
}

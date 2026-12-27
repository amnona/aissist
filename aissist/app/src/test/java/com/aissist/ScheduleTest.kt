package com.aissist

import com.aissist.data.RunEntity
import com.aissist.data.TasteProfileVersion
import com.aissist.data.UserProfile
import com.aissist.engine.isDigestDue
import com.aissist.engine.isProfileDue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class ScheduleTest {
    private val user = UserProfile(timezone = "Asia/Jerusalem", dailyRunTime = "06:30")
    private val before = Instant.parse("2026-12-25T04:00:00Z") // 06:00 in Jerusalem
    private val after = Instant.parse("2026-12-25T05:00:00Z") // 07:00 in Jerusalem

    private fun run(status: String, trigger: String = "scheduled", ago: Duration = Duration.ofMinutes(1)) =
        RunEntity(id = status + ago, digestDate = "2026-12-25", trigger = trigger, status = status,
            startedAt = after.minus(ago).toEpochMilli())

    @Test fun digestDueRules() {
        assertFalse(isDigestDue(user, emptyList(), before))
        assertTrue(isDigestDue(user, emptyList(), after))
        assertFalse(isDigestDue(user, listOf(run("done")), after))
        // A manual refresh earlier today does not replace the scheduled digest.
        assertTrue(isDigestDue(user, listOf(run("done", trigger = "manual")), after))
        assertFalse(isDigestDue(user, listOf(run("failed", ago = Duration.ofMinutes(5))), after))
        val oldFail = run("failed", ago = Duration.ofHours(2))
        assertTrue(isDigestDue(user, listOf(oldFail), after))
        assertFalse(isDigestDue(user, listOf(oldFail, oldFail.copy(id = "b"), oldFail.copy(id = "c")), after))
        assertTrue(isDigestDue(user, listOf(run("running", ago = Duration.ofHours(5))), after)) // stale
        assertFalse(isDigestDue(user, listOf(run("running", ago = Duration.ofMinutes(10))), after))
    }

    @Test fun profileDueRules() {
        val night = Instant.parse("2026-12-25T01:00:00Z") // 03:00 local
        assertFalse(isProfileDue(user, null, 3, night))
        assertTrue(isProfileDue(user, null, 10, night))
        val earlierToday = TasteProfileVersion(id = "t", text = "x", createdAt = Instant.parse("2026-12-25T00:30:00Z").toEpochMilli())
        assertFalse(isProfileDue(user, earlierToday, 50, night))
        val yesterday = earlierToday.copy(createdAt = Instant.parse("2026-12-24T00:30:00Z").toEpochMilli())
        assertTrue(isProfileDue(user, yesterday, 50, night))
    }
}

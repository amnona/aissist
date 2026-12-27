package com.aissist.engine

import com.aissist.data.RunEntity
import com.aissist.data.TasteProfileVersion
import com.aissist.data.UserProfile
import com.aissist.engine.sources.EngineConfig
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/*
 * One rule decides when the daily digest runs: the local run time has passed and today has no
 * scheduled run yet. It also covers catch-up after the phone was off, time-zone changes and
 * edits to the run time.
 */

const val MAX_FAILED_PER_DAY = 3
val RETRY_AFTER: Duration = Duration.ofMinutes(30)
val STALE_RUNNING: Duration = Duration.ofHours(2)

fun runTimeOf(p: UserProfile): LocalTime = runCatching { LocalTime.parse(p.dailyRunTime) }.getOrDefault(LocalTime.of(6, 30))

fun isDigestDue(p: UserProfile, runsToday: List<RunEntity>, now: Instant): Boolean {
    val local = ZonedDateTime.ofInstant(now, zoneOf(p))
    if (local.toLocalTime().isBefore(runTimeOf(p))) return false
    val scheduled = runsToday.filter { it.trigger == "scheduled" }
    fun age(r: RunEntity) = Duration.between(Instant.ofEpochMilli(r.startedAt), now)
    for (r in scheduled) {
        if (r.status == "done") return false
        if (r.status == "running" && age(r) < STALE_RUNNING) return false
    }
    val failed = scheduled.filter { it.status == "failed" }
    if (failed.size >= MAX_FAILED_PER_DAY) return false
    if (failed.isNotEmpty() && failed.minOf { age(it) } < RETRY_AFTER) return false
    return true
}

fun isProfileDue(p: UserProfile, latest: TasteProfileVersion?, nNew: Int, now: Instant, config: EngineConfig = EngineConfig.from(p)): Boolean {
    if (nNew < config.profileMinNewFeedback) return false
    val zone = zoneOf(p)
    val local = ZonedDateTime.ofInstant(now, zone)
    if (local.hour < config.profileRefreshHour) return false
    if (latest == null) return true
    return ZonedDateTime.ofInstant(Instant.ofEpochMilli(latest.createdAt), zone).toLocalDate().isBefore(local.toLocalDate())
}

"""In-process scheduler.

Every few minutes a tick checks each user: if their local run time has passed and today has
no scheduled run yet, start one. This one rule also covers catch-up after the machine slept,
time-zone changes and edits to the run time, with no per-user job bookkeeping. The same tick
refreshes taste profiles once a night when enough new feedback has arrived.
"""

from __future__ import annotations

import asyncio
import logging
from datetime import UTC, datetime, time, timedelta
from zoneinfo import ZoneInfo

from sqlmodel import select

from . import db
from .config import get_settings
from .context import new_feedback_count
from .models import Run, User, as_utc, utcnow
from .pipeline import run_digest
from .profile import refresh_profile

log = logging.getLogger(__name__)

MAX_FAILED_PER_DAY = 3
RETRY_AFTER = timedelta(minutes=30)
STALE_RUNNING = timedelta(hours=2)


def _run_time(user: User) -> time:
    hh, mm = (int(x) for x in user.daily_run_time.split(":"))
    return time(hh, mm)


def is_digest_due(user: User, runs_today: list[Run], now_utc: datetime) -> bool:
    local = now_utc.astimezone(ZoneInfo(user.timezone))
    if local.time() < _run_time(user):
        return False
    scheduled = [r for r in runs_today if r.trigger == "scheduled"]
    now = now_utc.astimezone(UTC)

    def age(r: Run) -> timedelta:
        started = as_utc(r.started_at)
        assert started is not None
        return now - started

    for r in scheduled:
        if r.status == "done":
            return False
        if r.status == "running" and age(r) < STALE_RUNNING:
            return False
    failed = [r for r in scheduled if r.status == "failed"]
    if len(failed) >= MAX_FAILED_PER_DAY:
        return False
    if failed and min(age(r) for r in failed) < RETRY_AFTER:
        return False
    return True


def is_profile_due(user: User, n_new: int, now_utc: datetime) -> bool:
    settings = get_settings()
    if n_new < settings.aissist_profile_min_new_feedback:
        return False
    tz = ZoneInfo(user.timezone)
    local = now_utc.astimezone(tz)
    if local.hour < settings.aissist_profile_refresh_hour:
        return False
    if user.taste_profile_updated_at is None:
        return True
    last = as_utc(user.taste_profile_updated_at)
    assert last is not None
    last_local = last.astimezone(tz)
    return last_local.date() < local.date()


def mark_interrupted_runs() -> int:
    """Runs left 'running' by a crash or restart can never finish; mark them failed."""
    with db.session() as s:
        stale = s.exec(select(Run).where(Run.status == "running")).all()
        for r in stale:
            r.status, r.error, r.finished_at = "failed", "interrupted (server restarted)", utcnow()
            s.add(r)
        s.commit()
        return len(stale)


class Scheduler:
    def __init__(self) -> None:
        self._task: asyncio.Task[None] | None = None
        self.jobs: set[asyncio.Task[object]] = set()

    def spawn(self, coro: object, name: str) -> asyncio.Task[object]:
        task: asyncio.Task[object] = asyncio.create_task(coro, name=name)  # type: ignore[arg-type]
        self.jobs.add(task)

        def _done(t: asyncio.Task[object]) -> None:
            self.jobs.discard(t)
            if not t.cancelled() and t.exception() is not None:
                log.error("background job %s failed: %r", name, t.exception())

        task.add_done_callback(_done)
        return task

    async def tick(self) -> None:
        now = datetime.now(UTC)
        with db.session() as s:
            users = s.exec(select(User)).all()
            plans: list[tuple[User, bool, bool]] = []
            for u in users:
                today = now.astimezone(ZoneInfo(u.timezone)).date()
                runs = list(s.exec(select(Run).where(Run.user_id == u.id, Run.digest_date == today)).all())
                plans.append((u, is_digest_due(u, runs, now), is_profile_due(u, new_feedback_count(s, u), now)))
        for u, digest_due, profile_due in plans:
            assert u.id is not None
            if digest_due:
                log.info("starting scheduled digest for %s", u.name)
                self.spawn(run_digest(u.id, "scheduled"), f"digest-{u.id}")
            elif profile_due:  # never at the same time as that user's digest
                log.info("refreshing taste profile for %s", u.name)
                self.spawn(refresh_profile(u.id), f"profile-{u.id}")

    async def _loop(self) -> None:
        interval = get_settings().aissist_tick_minutes * 60
        await asyncio.sleep(5)
        while True:
            try:
                await self.tick()
            except Exception:  # noqa: BLE001
                log.exception("scheduler tick failed")
            await asyncio.sleep(interval)

    def start(self) -> None:
        n = mark_interrupted_runs()
        if n:
            log.info("marked %d interrupted runs as failed", n)
        self._task = asyncio.create_task(self._loop(), name="aissist-scheduler")

    async def stop(self) -> None:
        if self._task:
            self._task.cancel()
        for t in list(self.jobs):
            t.cancel()

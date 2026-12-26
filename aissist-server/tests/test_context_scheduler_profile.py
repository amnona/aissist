from __future__ import annotations

from datetime import UTC, date, datetime, timedelta

from sqlmodel import select

from aissist import db
from aissist.context import curation_prompt, new_feedback_count, user_context
from aissist.models import Feedback, Item, Run, TasteProfileVersion, User, utcnow
from aissist.profile import refresh_profile
from aissist.scheduler import is_digest_due, is_profile_due, mark_interrupted_runs
from aissist.sources import Candidate

from .conftest import FakeLLM, make_interest, make_user


def add_items_with_feedback(user, interest, n: int, comment_every: int = 10) -> None:
    with db.session() as s:
        run = Run(user_id=user.id, digest_date=date.today(), status="done")
        s.add(run)
        s.commit()
        s.refresh(run)
        for k in range(n):
            item = Item(user_id=user.id, run_id=run.id, interest_id=interest.id, digest_date=date.today(),
                        title=f"Gig number {k}", dedupe_key=f"d{k}")
            s.add(item)
            s.flush()
            s.add(Feedback(item_id=item.id, user_id=user.id, rating=1 if k % 2 else -1,
                           comment=f"reason {k}" if k % comment_every == 0 else None,
                           first_seen_at=utcnow(), opened_at=utcnow() if k % 3 == 0 else None))
        s.commit()


def test_user_context_is_bounded_and_prioritizes_comments():
    user = make_user(about="Microbiome researcher who loves klezmer.", taste_profile="## Overall\nSmall venues.")
    interest = make_interest(user, title="Jazz")
    add_items_with_feedback(user, interest, 400)
    with db.session() as s:
        ctx = user_context(s, user, interest)
    assert "Microbiome researcher" in ctx and "Small venues." in ctx
    examples = ctx.split("# Feedback on earlier items")[1].split("# Reading behaviour")[0]
    lines = [ln for ln in examples.splitlines() if ln.startswith(("👍", "👎"))]
    assert len(lines) == 25
    assert all("reason" in ln for ln in lines[:25])  # commented items come first (40 have comments)
    assert "Last 30 days: 400 shown" in ctx
    assert len(ctx) < 20000


def test_curation_prompt_contains_candidates_and_rules():
    user = User(name="u", token_hash="h", language="Hebrew")
    interest = make_interest(make_user(), max_items=2)
    c = Candidate(title="A paper", url="https://x.example/1", summary="abstract", id="c1")
    system, prompt = curation_prompt(interest, user, "Today is X", "# Learned taste profile\n...", [c], "notes here")
    assert "at most 2 item(s)" in system and "Write in Hebrew" in system
    assert '"id": "c1"' in prompt and "# Research notes\nnotes here" in prompt


def _user(run_time="06:30", tz="Asia/Jerusalem") -> User:
    return User(id=1, name="u", token_hash="h", timezone=tz, daily_run_time=run_time)


def test_digest_due_rules():
    u = _user()
    before = datetime(2026, 12, 25, 4, 0, tzinfo=UTC)  # 06:00 in Jerusalem
    after = datetime(2026, 12, 25, 5, 0, tzinfo=UTC)  # 07:00 in Jerusalem
    assert not is_digest_due(u, [], before)
    assert is_digest_due(u, [], after)
    assert not is_digest_due(u, [Run(user_id=1, digest_date=date(2026, 12, 25), status="done")], after)
    # A manual refresh earlier today does not replace the scheduled digest.
    assert is_digest_due(u, [Run(user_id=1, digest_date=date(2026, 12, 25), trigger="manual", status="done")], after)
    recent_fail = Run(user_id=1, digest_date=date(2026, 12, 25), status="failed", started_at=after - timedelta(minutes=5))
    old_fail = Run(user_id=1, digest_date=date(2026, 12, 25), status="failed", started_at=after - timedelta(hours=2))
    assert not is_digest_due(u, [recent_fail], after)
    assert is_digest_due(u, [old_fail], after)
    assert not is_digest_due(u, [old_fail, old_fail, old_fail], after)
    stale = Run(user_id=1, digest_date=date(2026, 12, 25), status="running", started_at=after - timedelta(hours=5))
    assert is_digest_due(u, [stale], after)


def test_profile_due_rules():
    u = _user()
    night = datetime(2026, 12, 25, 1, 0, tzinfo=UTC)  # 03:00 local
    assert not is_profile_due(u, 3, night)
    assert is_profile_due(u, 10, night)
    u.taste_profile_updated_at = datetime(2026, 12, 25, 0, 30, tzinfo=UTC)  # 02:30 local today
    assert not is_profile_due(u, 50, night)


def test_mark_interrupted_runs():
    user = make_user()
    with db.session() as s:
        s.add(Run(user_id=user.id, digest_date=date.today(), status="running"))
        s.commit()
    assert mark_interrupted_runs() == 1
    with db.session() as s:
        assert s.exec(select(Run)).one().status == "failed"


async def test_refresh_profile_saves_versions_and_resets_counter():
    user = make_user()
    interest = make_interest(user, title="Jazz")
    add_items_with_feedback(user, interest, 12)
    with db.session() as s:
        assert new_feedback_count(s, s.get(User, user.id)) == 12
    llm = FakeLLM(lambda p: [])
    text = await refresh_profile(user.id, llm=llm)  # type: ignore[arg-type]
    assert text and "Likes small jazz gigs" in text
    assert "Gig number 11" in llm.prompts[0] and "- Jazz (rss)" in llm.prompts[0]
    with db.session() as s:
        u = s.get(User, user.id)
        assert u.taste_profile == text and new_feedback_count(s, u) == 0
        assert len(s.exec(select(TasteProfileVersion)).all()) == 1
    assert await refresh_profile(user.id, llm=llm) is None  # nothing new → unchanged  # type: ignore[arg-type]

"""Condenses all feedback into a compact taste profile (the long-term memory)."""

from __future__ import annotations

import logging

from sqlalchemy import or_
from sqlmodel import select

from . import context, db
from .config import get_settings
from .llm import LLMClient
from .models import Feedback, Interest, Item, TasteProfileVersion, User, utcnow

log = logging.getLogger(__name__)

MAX_FEEDBACK_LINES = 300

PROFILE_SYSTEM = """You maintain the taste profile of one person for "aissist", a daily personal \
heads-up service (events, live music, papers, news, weather, garden...). The profile is given to \
the curator every day, so it must be compact, specific and actionable.

Write the updated profile in {language}, at most ~450 words, as markdown with these sections:
## Overall
## One section per interest (use the interest title): concrete likes, dislikes, patterns \
(artists, venues, genres, topics, methods, authors, sources)
## Logistics & timing (distances, days, times, prices, formats that work or don't)
## Avoid
Only state what the evidence supports. Keep points from the current profile that are still valid, \
update ones contradicted by newer feedback, and drop stale guesses. Written comments outweigh \
thumbs; thumbs outweigh passive signals ("seen, not opened" is a weak negative; "opened link" or \
long reading time is a weak positive)."""


def _line(fb: Feedback, item: Item, interest_title: str | None) -> str:
    mark = {1: "👍", -1: "👎"}.get(fb.rating, "·")
    bits = [f"[{item.digest_date}] {mark} ({interest_title or 'other'}) {item.title}"]
    if fb.comment:
        bits.append(f"— “{fb.comment.strip()}”")
    if fb.reason_chips:
        bits.append(f"[{', '.join(fb.reason_chips)}]")
    passive = []
    if fb.link_clicked_at:
        passive.append("opened link")
    elif fb.opened_at:
        passive.append("read details")
    elif fb.first_seen_at and not fb.rating:
        passive.append("seen, not opened")
    if fb.dismissed_at:
        passive.append("dismissed")
    if fb.dwell_ms >= 15000:
        passive.append(f"read {fb.dwell_ms // 1000}s")
    if passive:
        bits.append(f"({', '.join(passive)})")
    return " ".join(bits)


def build_profile_prompt(user: User) -> tuple[str, str, int]:
    assert user.id is not None
    with db.session() as s:
        interests = s.exec(select(Interest).where(Interest.user_id == user.id)
                           .order_by(Interest.position)).all()
        titles = {i.id: i.title for i in interests}
        rows = s.exec(
            select(Feedback, Item).join(Item, Item.id == Feedback.item_id)  # type: ignore[arg-type]
            .where(Feedback.user_id == user.id)
            .where(or_(Feedback.rating != 0, Feedback.comment.is_not(None),  # type: ignore[union-attr]
                       Feedback.opened_at.is_not(None), Feedback.first_seen_at.is_not(None),  # type: ignore[union-attr]
                       Feedback.dismissed_at.is_not(None)))  # type: ignore[union-attr]
            .order_by(Feedback.updated_at.desc()).limit(MAX_FEEDBACK_LINES)  # type: ignore[attr-defined]
        ).all()
        stats = {i.title: context.passive_stats(s, user.id, i.id).line() for i in interests}
    lines = [
        "# Current profile", user.taste_profile.strip() or "(empty: first version)", "",
        "# About the user (their own words)", user.about.strip() or "(nothing)", "",
        "# Interests",
        *[f"- {i.title} ({i.source_type}): {i.description}" for i in interests], "",
        "# Reading behaviour per interest",
        *[f"- {t}: {line}" for t, line in stats.items()], "",
        f"# Feedback, most recent first ({len(rows)} items)",
        *[_line(fb, item, titles.get(item.interest_id)) for fb, item in rows],
    ]
    return PROFILE_SYSTEM.format(language=user.language), "\n".join(lines), len(rows)


async def refresh_profile(user_id: int, *, force: bool = False, llm: LLMClient | None = None) -> str | None:
    settings = get_settings()
    with db.session() as s:
        user = s.get(User, user_id)
        if user is None:
            raise ValueError(f"no user {user_id}")
        n_new = context.new_feedback_count(s, user)
    if not force and n_new < settings.aissist_profile_min_new_feedback:
        log.info("user %s: only %d new feedback events; profile unchanged", user_id, n_new)
        return None
    system, prompt, n = build_profile_prompt(user)
    if n == 0 and not force:
        return None
    own = llm is None
    llm = llm or LLMClient()
    try:
        text, usage = await llm.chat_text(system=system, user=prompt, model=settings.aissist_profile_model,
                                          max_tokens=2500)
    finally:
        if own:
            await llm.aclose()
    if not text:
        return None
    with db.session() as s:
        user = s.get(User, user_id)
        assert user is not None
        user.taste_profile = text
        user.taste_profile_updated_at = utcnow()
        s.add(user)
        s.add(TasteProfileVersion(user_id=user_id, text=text, model=settings.aissist_profile_model,
                                  feedback_count=n))
        s.commit()
    log.info("user %s: taste profile refreshed from %d feedback items ($%.4f)", user_id, n, usage.cost_usd)
    return text

"""Builds the bounded, per-user context that goes into every curation prompt.

The context grows in *meaning* (the taste profile keeps getting refined) but stays
bounded in *size*: profile + last N rated examples + passive stats + recent titles.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import case, func, or_
from sqlmodel import Session, select

from .models import Feedback, Instruction, Interest, Item, User, as_utc, utcnow
from .sources.base import Candidate
from .sources.weather import WeatherInfo

MAX_EXAMPLES = 25
MAX_IGNORED = 15
MAX_RECENT_TITLES = 60
MAX_REQUESTS = 20
SECTION_LIMITS = {"profile": 4000, "examples": 4500, "ignored": 1500, "recent": 3000, "about": 1500}


def _clip(text: str, limit: int) -> str:
    return text if len(text) <= limit else text[: limit - 1].rsplit("\n", 1)[0] + "\n…"


def local_now(user: User) -> datetime:
    return datetime.now(ZoneInfo(user.timezone))


def today_context(user: User, weather: WeatherInfo | None) -> str:
    now = local_now(user)
    where = user.location_name or (f"{user.lat:.3f},{user.lon:.3f}" if user.lat is not None else "unknown")
    lines = [
        f"Today is {now:%A, %d %B %Y}; local time {now:%H:%M} ({user.timezone}).",
        f"User location: {where}.",
        f"Write everything in {user.language}.",
    ]
    if weather:
        lines.append(weather.summary_text())
    return "\n".join(lines)


@dataclass
class PassiveStats:
    shown: int = 0
    seen: int = 0
    opened: int = 0
    clicked: int = 0
    liked: int = 0
    disliked: int = 0
    dismissed: int = 0

    def line(self) -> str:
        if not self.shown:
            return "No items shown for this interest in the last 30 days."
        return (f"Last 30 days: {self.shown} shown, {self.seen} seen, {self.opened} opened, "
                f"{self.clicked} links clicked, {self.liked} 👍, {self.disliked} 👎, {self.dismissed} dismissed.")


def _feedback_line(fb: Feedback, item: Item) -> str:
    mark = {1: "👍", -1: "👎"}.get(fb.rating, "•")
    s = f"{mark} {item.title}"
    if fb.comment:
        s += f" — “{fb.comment.strip()}”"
    if fb.reason_chips:
        s += f" [{', '.join(fb.reason_chips)}]"
    passive = []
    if fb.link_clicked_at:
        passive.append("opened link")
    elif fb.opened_at:
        passive.append("read details")
    if passive:
        s += f" ({', '.join(passive)})"
    return s


def feedback_examples(s: Session, user_id: int, interest_id: int | None,
                      limit: int = MAX_EXAMPLES) -> list[str]:
    q = (
        select(Feedback, Item)
        .join(Item, Item.id == Feedback.item_id)  # type: ignore[arg-type]
        .where(Feedback.user_id == user_id)
        .where(or_(Feedback.rating != 0, Feedback.comment.is_not(None)))  # type: ignore[union-attr]
    )
    if interest_id is not None:
        q = q.where(Item.interest_id == interest_id)
    q = q.order_by(case((Feedback.comment.is_(None), 1), else_=0),  # type: ignore[union-attr]
                   Feedback.updated_at.desc()).limit(limit)  # type: ignore[attr-defined]
    return [_feedback_line(fb, item) for fb, item in s.exec(q).all()]


def passive_stats(s: Session, user_id: int, interest_id: int | None, days: int = 30) -> PassiveStats:
    cutoff = utcnow() - timedelta(days=days)
    q = select(Item, Feedback).join(Feedback, Feedback.item_id == Item.id, isouter=True)  # type: ignore[arg-type]
    q = q.where(Item.user_id == user_id, Item.created_at >= cutoff)
    if interest_id is not None:
        q = q.where(Item.interest_id == interest_id)
    st = PassiveStats()
    for _item, fb in s.exec(q).all():
        st.shown += 1
        if fb is None:
            continue
        st.seen += fb.first_seen_at is not None
        st.opened += fb.opened_at is not None
        st.clicked += fb.link_clicked_at is not None
        st.liked += fb.rating > 0
        st.disliked += fb.rating < 0
        st.dismissed += fb.dismissed_at is not None
    return st


def ignored_titles(s: Session, user_id: int, interest_id: int | None, days: int = 30,
                   limit: int = MAX_IGNORED) -> list[str]:
    """Seen but never opened or rated: weak negative signal."""
    cutoff = utcnow() - timedelta(days=days)
    q = (
        select(Item.title)
        .join(Feedback, Feedback.item_id == Item.id)  # type: ignore[arg-type]
        .where(Item.user_id == user_id, Item.created_at >= cutoff)
        .where(Feedback.first_seen_at.is_not(None), Feedback.opened_at.is_(None))  # type: ignore[union-attr]
        .where(Feedback.rating == 0, Feedback.comment.is_(None))  # type: ignore[union-attr]
        .order_by(Item.created_at.desc()).limit(limit)  # type: ignore[attr-defined]
    )
    if interest_id is not None:
        q = q.where(Item.interest_id == interest_id)
    return list(s.exec(q).all())


def recent_titles(s: Session, user_id: int, interest_id: int | None, days: int = 14,
                  limit: int = MAX_RECENT_TITLES) -> list[str]:
    cutoff = utcnow() - timedelta(days=days)
    q = select(Item.title).where(Item.user_id == user_id, Item.created_at >= cutoff)
    if interest_id is not None:
        q = q.where(Item.interest_id == interest_id)
    q = q.order_by(Item.created_at.desc()).limit(limit)  # type: ignore[attr-defined]
    return list(s.exec(q).all())


def standing_requests(s: Session, user_id: int, interest_id: int | None) -> list[str]:
    """Enabled requests for this interest: the global ones plus those limited to it."""
    q = select(Instruction.text).where(Instruction.user_id == user_id, Instruction.enabled == True)  # noqa: E712
    q = q.where(or_(Instruction.interest_id.is_(None), Instruction.interest_id == interest_id))  # type: ignore[union-attr]
    return list(s.exec(q.order_by(Instruction.created_at).limit(MAX_REQUESTS)).all())  # type: ignore[arg-type]


def user_context(s: Session, user: User, interest: Interest) -> str:
    assert user.id is not None
    parts: list[str] = []
    if user.about.strip():
        parts += ["# About the user", _clip(user.about.strip(), SECTION_LIMITS["about"]), ""]
    parts += ["# Learned taste profile",
              _clip(user.taste_profile.strip(), SECTION_LIMITS["profile"]) if user.taste_profile.strip()
              else "(nothing learned yet: rely on the interest description)", ""]
    ex = feedback_examples(s, user.id, interest.id)
    parts += ["# Feedback on earlier items for this interest (most informative first)",
              _clip("\n".join(ex), SECTION_LIMITS["examples"]) if ex else "(none yet)", ""]
    parts += ["# Reading behaviour", passive_stats(s, user.id, interest.id).line(), ""]
    ign = ignored_titles(s, user.id, interest.id)
    if ign:
        parts += ["# Seen but not opened (weak negative signal)",
                  _clip("\n".join(f"- {t}" for t in ign), SECTION_LIMITS["ignored"]), ""]
    rec = recent_titles(s, user.id, interest.id)
    if rec:
        parts += ["# Already shown in the last 14 days (never repeat these)",
                  _clip("\n".join(f"- {t}" for t in rec), SECTION_LIMITS["recent"]), ""]
    return "\n".join(parts).strip()


CURATOR_SYSTEM = """You are aissist, a personal "heads-up" curator. Every morning you pick the few \
items from today's material that this specific person would genuinely want to know about, and \
describe them vividly and accurately.

Rules:
- Use ONLY the candidates and research notes provided. Never invent events, papers, people, dates, \
venues or URLs.
- Base every item on exactly one candidate: set candidate_id to its id and copy its url exactly. \
If there are no candidates (interest type "knowledge"), set candidate_id and url to null and draw \
on general knowledge plus today's date, season and weather.
- Quality over quantity: return at most {max_items} item(s), and an empty list when nothing is a \
good match. Never repeat something already shown.
- Learn from the feedback: favour what the user liked and the reasons they gave; avoid what they \
disliked, dismissed or ignored.
- Events must be today or later; drop past events. Take dates and times from the candidate; if the \
time is unknown leave event_start null. Use ISO 8601 with the local offset.
- Write in {language}. Title ≤ 80 characters, specific (names, places). Summary: 2–3 concrete \
sentences (what, who, when, where). why_relevant: one short line tying it to the user's taste.
- relevance is calibrated: 0.9+ only for near-perfect matches, below 0.4 means don't include it.
- urgency: "today" if it happens or needs action today, "soon" if within ~7 days, else "fyi".
- details_title, details and enrich_query stay null unless a standing request asks for them."""

REQUESTS_RULES = """
Standing requests: the user asked for extra content on some kinds of items (listed under "# Standing requests"). For each item a request fits:
- If the requested text is in the candidate or research notes (e.g. an abstract, a programme), put it in details (verbatim or lightly trimmed, up to ~1200 characters) with a short details_title such as "Abstract".
- If it needs something that is not in the material (e.g. a video or recording of the artist, a paper's abstract that was not given), set enrich_query to a short, specific web search query that would find it (names, venue, title). Otherwise leave enrich_query null.
- Never make the requested content up."""


def curation_prompt(interest: Interest, user: User, today_ctx: str, user_ctx: str,
                    candidates: list[Candidate], notes: str,
                    requests: list[str] | None = None) -> tuple[str, str]:
    system = CURATOR_SYSTEM.format(max_items=interest.max_items, language=user.language)
    if requests:
        system += "\n" + REQUESTS_RULES
    lines = [
        "# Today", today_ctx, "",
        user_ctx, "",
        f"# Interest: {interest.title}   (source type: {interest.source_type})",
        interest.description.strip() or "(no extra description)", "",
    ]
    if requests:
        lines += ["# Standing requests (apply each one to the items it fits)"]
        lines += [f"- {r.strip()}" for r in requests]
        lines.append("")
    if notes.strip():
        lines += ["# Research notes", _clip(notes.strip(), 8000), ""]
    if candidates:
        lines.append(f"# Candidates ({len(candidates)})")
        lines += [json.dumps(c.prompt_dict(), ensure_ascii=False) for c in candidates]
    else:
        lines.append("# Candidates\n(none)")
    lines += ["", f"Return JSON with up to {interest.max_items} item(s), or an empty list."]
    return system, "\n".join(lines)


def new_feedback_count(s: Session, user: User) -> int:
    since = as_utc(user.taste_profile_updated_at) or datetime(1970, 1, 1, tzinfo=UTC)
    q = select(func.count()).select_from(Feedback).where(
        Feedback.user_id == user.id, Feedback.updated_at > since,
        or_(Feedback.rating != 0, Feedback.comment.is_not(None),  # type: ignore[union-attr]
            Feedback.opened_at.is_not(None), Feedback.dismissed_at.is_not(None)),  # type: ignore[union-attr]
    )
    return int(s.exec(q).one())

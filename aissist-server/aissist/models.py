"""Database tables. All datetimes are timezone-aware UTC; digest_date is the user's local date."""

from __future__ import annotations

import uuid
from datetime import UTC, date, datetime

from sqlalchemy import JSON, Column, UniqueConstraint
from sqlmodel import Field, SQLModel

SOURCE_TYPES = ("web_search", "rss", "arxiv", "pubmed", "weather_alerts", "knowledge")
CATEGORIES = ("music", "science", "event", "weather", "garden", "news", "other")
URGENCIES = ("today", "soon", "fyi")
LINK_KINDS = ("video", "audio", "article", "tickets", "other")


def utcnow() -> datetime:
    return datetime.now(UTC)


def as_utc(dt: datetime | None) -> datetime | None:
    """Aware UTC datetime; naive values (e.g. from older SQLite rows) are taken as UTC."""
    if dt is None:
        return None
    return dt.replace(tzinfo=UTC) if dt.tzinfo is None else dt.astimezone(UTC)


def iso(dt: datetime | None) -> str | None:
    """ISO 8601 string with an explicit +00:00 offset."""
    d = as_utc(dt)
    return d.isoformat() if d else None


class User(SQLModel, table=True):
    id: int | None = Field(default=None, primary_key=True)
    name: str = Field(index=True, unique=True)
    token_hash: str = Field(index=True, unique=True)
    timezone: str = "UTC"
    location_name: str | None = None
    lat: float | None = None
    lon: float | None = None
    language: str = "English"
    daily_run_time: str = "06:30"  # HH:MM, user's local time
    about: str = ""  # free text the user writes about themselves
    taste_profile: str = ""  # LLM-condensed summary of all feedback
    taste_profile_updated_at: datetime | None = None
    created_at: datetime = Field(default_factory=utcnow)


class Interest(SQLModel, table=True):
    id: int | None = Field(default=None, primary_key=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    title: str
    description: str = ""
    source_type: str = "web_search"
    source_config: dict = Field(default_factory=dict, sa_column=Column(JSON, nullable=False))
    max_items: int = 3
    enabled: bool = True
    position: int = 0
    created_at: datetime = Field(default_factory=utcnow)
    updated_at: datetime = Field(default_factory=utcnow)


class Run(SQLModel, table=True):
    id: int | None = Field(default=None, primary_key=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    digest_date: date = Field(index=True)
    trigger: str = "scheduled"  # scheduled | manual | cli
    status: str = "running"  # running | done | failed
    started_at: datetime = Field(default_factory=utcnow)
    finished_at: datetime | None = None
    error: str | None = None
    headline: str | None = None
    weather: dict | None = Field(default=None, sa_column=Column(JSON))
    model: str | None = None
    prompt_tokens: int = 0
    completion_tokens: int = 0
    cost_usd: float = 0.0
    n_items: int = 0


class Item(SQLModel, table=True):
    id: str = Field(default_factory=lambda: uuid.uuid4().hex, primary_key=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    run_id: int = Field(foreign_key="run.id", index=True)
    interest_id: int | None = Field(default=None, foreign_key="interest.id", index=True)
    digest_date: date = Field(index=True)
    title: str
    summary: str = ""
    why_relevant: str = ""
    category: str = "other"
    url: str | None = None
    source_name: str | None = None
    image_url: str | None = None
    event_start: str | None = None  # ISO 8601 with offset, as given by the source
    event_end: str | None = None
    location: str | None = None
    details_title: str | None = None  # e.g. "Abstract": extra content a standing request asked for
    details: str | None = None
    links: list | None = Field(default=None, sa_column=Column(JSON))  # [{label, url, kind}], all from real sources
    relevance: float = 0.5
    urgency: str = "fyi"
    rank: int = 0
    dedupe_key: str = Field(index=True)
    created_at: datetime = Field(default_factory=utcnow, index=True)


class Instruction(SQLModel, table=True):
    """A standing request about what to add to items, e.g. "for seminars, include the abstract".

    interest_id None means it applies to every interest (the text itself usually says which items).
    """

    id: int | None = Field(default=None, primary_key=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    interest_id: int | None = Field(default=None, foreign_key="interest.id", index=True)
    source_item_id: str | None = None  # the item it was written on, if any
    text: str
    enabled: bool = True
    created_at: datetime = Field(default_factory=utcnow)
    updated_at: datetime = Field(default_factory=utcnow)


class Feedback(SQLModel, table=True):
    """Aggregated feedback state, one row per item."""

    id: int | None = Field(default=None, primary_key=True)
    item_id: str = Field(foreign_key="item.id", unique=True, index=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    rating: int = 0  # -1, 0, +1
    comment: str | None = None
    reason_chips: list = Field(default_factory=list, sa_column=Column(JSON, nullable=False))
    state_at: datetime | None = None  # client time of the last rating/comment change
    first_seen_at: datetime | None = None
    opened_at: datetime | None = None
    open_count: int = 0
    link_clicked_at: datetime | None = None
    dismissed_at: datetime | None = None
    dwell_ms: int = 0
    updated_at: datetime = Field(default_factory=utcnow, index=True)


class FeedbackEvent(SQLModel, table=True):
    """Raw passive events. The client-generated id makes uploads idempotent."""

    id: str = Field(primary_key=True)
    item_id: str = Field(foreign_key="item.id", index=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    type: str  # seen | opened | link_clicked | dismissed
    at: datetime
    dwell_ms: int | None = None
    received_at: datetime = Field(default_factory=utcnow)


class TasteProfileVersion(SQLModel, table=True):
    id: int | None = Field(default=None, primary_key=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    text: str
    model: str | None = None
    feedback_count: int = 0
    created_at: datetime = Field(default_factory=utcnow)


class ShownKey(SQLModel, table=True):
    """Every dedupe key ever shown to a user, so items are never repeated."""

    __table_args__ = (UniqueConstraint("user_id", "dedupe_key"),)
    id: int | None = Field(default=None, primary_key=True)
    user_id: int = Field(foreign_key="user.id", index=True)
    dedupe_key: str = Field(index=True)
    created_at: datetime = Field(default_factory=utcnow)

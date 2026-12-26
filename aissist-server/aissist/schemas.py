"""API request/response models and the LLM structured-output models."""

from __future__ import annotations

import copy
import re
from datetime import date, datetime
from typing import Any, Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import BaseModel, Field, field_validator

SourceType = Literal["web_search", "rss", "arxiv", "pubmed", "weather_alerts", "knowledge"]
Category = Literal["music", "science", "event", "weather", "garden", "news", "other"]
Urgency = Literal["today", "soon", "fyi"]
EventType = Literal["seen", "opened", "link_clicked", "dismissed"]
LinkKind = Literal["video", "audio", "article", "tickets", "other"]

_HHMM = re.compile(r"^([01]\d|2[0-3]):[0-5]\d$")


# ---------------------------------------------------------------- users


class UserOut(BaseModel):
    id: int
    name: str
    timezone: str
    location_name: str | None
    lat: float | None
    lon: float | None
    language: str
    daily_run_time: str
    about: str


class UserPatch(BaseModel):
    timezone: str | None = None
    location_name: str | None = None
    lat: float | None = Field(default=None, ge=-90, le=90)
    lon: float | None = Field(default=None, ge=-180, le=180)
    language: str | None = None
    daily_run_time: str | None = None
    about: str | None = Field(default=None, max_length=4000)

    @field_validator("timezone")
    @classmethod
    def _tz(cls, v: str | None) -> str | None:
        if v is not None:
            try:
                ZoneInfo(v)
            except (ZoneInfoNotFoundError, ValueError) as e:
                raise ValueError(f"unknown timezone {v!r}") from e
        return v

    @field_validator("daily_run_time")
    @classmethod
    def _hhmm(cls, v: str | None) -> str | None:
        if v is not None and not _HHMM.match(v):
            raise ValueError("daily_run_time must be HH:MM (24h)")
        return v


# ---------------------------------------------------------------- interests


def validate_source_config(source_type: str, cfg: dict[str, Any]) -> dict[str, Any]:
    cfg = dict(cfg or {})
    if source_type == "rss":
        urls = cfg.get("urls") or ([cfg["url"]] if cfg.get("url") else [])
        urls = [u.strip() for u in urls if isinstance(u, str) and u.strip()]
        if not urls:
            raise ValueError("rss interests need source_config.url (or urls)")
        for u in urls:
            if not u.startswith(("http://", "https://")):
                raise ValueError(f"not an http(s) URL: {u}")
        cfg.pop("url", None)
        cfg["urls"] = urls
    elif source_type == "arxiv":
        if not (cfg.get("query") or cfg.get("categories") or cfg.get("keywords")):
            raise ValueError("arxiv interests need source_config.query, categories or keywords")
    elif source_type == "pubmed":
        if not cfg.get("query"):
            raise ValueError("pubmed interests need source_config.query")
    return cfg


class InterestIn(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(default="", max_length=4000)
    source_type: SourceType = "web_search"
    source_config: dict[str, Any] = Field(default_factory=dict)
    max_items: int = Field(default=3, ge=1, le=10)
    enabled: bool = True
    position: int | None = None


class InterestPatch(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=200)
    description: str | None = Field(default=None, max_length=4000)
    source_type: SourceType | None = None
    source_config: dict[str, Any] | None = None
    max_items: int | None = Field(default=None, ge=1, le=10)
    enabled: bool | None = None
    position: int | None = None


class InterestOut(BaseModel):
    id: int
    title: str
    description: str
    source_type: str
    source_config: dict[str, Any]
    max_items: int
    enabled: bool
    position: int


# ---------------------------------------------------------------- items / digests


class FeedbackState(BaseModel):
    rating: int = 0
    comment: str | None = None
    reason_chips: list[str] = Field(default_factory=list)
    seen: bool = False
    opened: bool = False
    link_clicked: bool = False
    dismissed: bool = False
    dwell_ms: int = 0


class ItemLink(BaseModel):
    label: str = Field(description="short label, e.g. 'Live at Zappa 2025 (YouTube)'")
    url: str = Field(description="the exact URL from the search results")
    kind: LinkKind = Field(description="video | audio | article | tickets | other")


class ItemOut(BaseModel):
    id: str
    run_id: int
    digest_date: date
    interest_id: int | None
    interest_title: str | None
    title: str
    summary: str
    why_relevant: str
    category: str
    url: str | None
    source_name: str | None
    image_url: str | None
    event_start: str | None
    event_end: str | None
    location: str | None
    details_title: str | None = None
    details: str | None = None
    links: list[ItemLink] = Field(default_factory=list)
    relevance: float
    urgency: str
    rank: int
    created_at: str
    feedback: FeedbackState


class DigestSummary(BaseModel):
    date: date
    headline: str | None
    weather: dict[str, Any] | None
    n_items: int
    status: str


class DigestOut(DigestSummary):
    items: list[ItemOut]


class ItemsPage(BaseModel):
    items: list[ItemOut]
    next_since: str | None


class RunOut(BaseModel):
    id: int
    digest_date: date
    trigger: str
    status: str
    started_at: str
    finished_at: str | None
    error: str | None
    headline: str | None
    n_items: int
    cost_usd: float


# ---------------------------------------------------------------- feedback


class FeedbackEventIn(BaseModel):
    id: str = Field(min_length=8, max_length=64, description="client-generated unique id")
    type: EventType
    at: datetime
    dwell_ms: int | None = Field(default=None, ge=0, le=24 * 3600 * 1000)


class FeedbackIn(BaseModel):
    item_id: str
    rating: Literal[-1, 0, 1] | None = None
    comment: str | None = Field(default=None, max_length=4000)
    reason_chips: list[str] | None = None
    state_at: datetime | None = Field(
        default=None, description="client time of this rating/comment change (newest wins)"
    )
    events: list[FeedbackEventIn] = Field(default_factory=list)


class FeedbackBatch(BaseModel):
    items: list[FeedbackIn] = Field(max_length=500)


class FeedbackResult(BaseModel):
    accepted: int
    unknown_item_ids: list[str]


# ---------------------------------------------------------------- standing requests


class InstructionIn(BaseModel):
    text: str = Field(min_length=3, max_length=1000)
    interest_id: int | None = Field(default=None, description="limit to one interest; null = all interests")
    source_item_id: str | None = None


class InstructionPatch(BaseModel):
    text: str | None = Field(default=None, min_length=3, max_length=1000)
    interest_id: int | None = None
    enabled: bool | None = None


class InstructionOut(BaseModel):
    id: int
    text: str
    interest_id: int | None
    interest_title: str | None
    source_item_id: str | None
    enabled: bool
    created_at: str


# ---------------------------------------------------------------- misc


class TasteProfileOut(BaseModel):
    text: str
    updated_at: str | None
    new_feedback_since_update: int
    versions: int


class GeocodeResult(BaseModel):
    name: str
    country: str | None = None
    admin1: str | None = None
    lat: float
    lon: float
    timezone: str | None = None


class CandidateOut(BaseModel):
    id: str
    title: str
    url: str | None
    published: str | None
    source_name: str | None


class PreviewOut(BaseModel):
    candidates: list[CandidateOut]
    items: list[dict[str, Any]]
    note: str | None = None


# ---------------------------------------------------------------- LLM outputs


class CuratedItem(BaseModel):
    candidate_id: str | None = Field(
        description="id of the candidate this item is based on (e.g. 'c3'), or null if no candidate"
    )
    title: str = Field(description="short, specific, catchy title")
    summary: str = Field(description="2-3 sentences: what it is, when, where, key facts")
    why_relevant: str = Field(description="one line explaining why this matches the user's taste")
    category: Category
    url: str | None = Field(description="the candidate's URL, copied exactly; null if none")
    source_name: str | None = Field(description="publisher / venue / feed name")
    image_url: str | None = Field(description="the candidate's image URL if given, else null")
    event_start: str | None = Field(description="ISO 8601 start time with offset if it is an event, else null")
    event_end: str | None = Field(description="ISO 8601 end time with offset, else null")
    location: str | None = Field(description="venue / place, else null")
    relevance: float = Field(description="0.0-1.0 how strongly this matches the user")
    urgency: Urgency = Field(description="today = happens or matters today; soon = within a week; fyi = no deadline")
    details_title: str | None = Field(
        default=None, description="heading for details, e.g. 'Abstract'; null unless a standing request asks for extra text")
    details: str | None = Field(
        default=None, description="extra text a standing request asks for (e.g. the abstract), taken from the material; else null")
    enrich_query: str | None = Field(
        default=None, description="if a standing request fits this item but needs something not in the material "
                    "(e.g. a video of the artist), a short web search query that would find it; else null")


class CuratedList(BaseModel):
    items: list[CuratedItem]


class Enrichment(BaseModel):
    details_title: str | None = Field(description="heading for details, e.g. 'Abstract', or null")
    details: str | None = Field(description="the requested text, from the search results only; else null")
    links: list[ItemLink] = Field(description="requested links found in the search results (at most 3)")


class DigestOrder(BaseModel):
    headline: str = Field(description="one short line (max ~110 chars) teasing today's most notable items")
    order: list[str] = Field(description="all item keys, most important first")


def strict_schema(model: type[BaseModel]) -> dict[str, Any]:
    """JSON Schema accepted by strict structured-output modes.

    Inlines $refs, makes every property required, forbids extra properties,
    turns Optional[X] into type [X, "null"] and drops keywords some providers reject.
    """
    raw = model.model_json_schema()
    defs = raw.pop("$defs", {})

    def resolve(node: Any) -> Any:
        if isinstance(node, dict):
            if "$ref" in node:
                name = node["$ref"].split("/")[-1]
                target = copy.deepcopy(defs[name])
                extra = {k: v for k, v in node.items() if k != "$ref"}
                target.update(extra)
                return resolve(target)
            out: dict[str, Any] = {}
            for k, v in node.items():
                if k in ("title", "default", "minimum", "maximum", "minLength", "maxLength", "format"):
                    continue
                if k == "properties":  # keys here are field names, not schema keywords
                    out[k] = {name: resolve(sub) for name, sub in v.items()}
                else:
                    out[k] = resolve(v)
            if "anyOf" in out:
                variants = out["anyOf"]
                non_null = [v for v in variants if v.get("type") != "null"]
                has_null = len(non_null) < len(variants)
                if has_null and len(non_null) == 1 and set(non_null[0]) <= {"type", "enum", "description"}:
                    merged = dict(non_null[0])
                    t = merged.get("type")
                    merged["type"] = [t, "null"] if isinstance(t, str) else t
                    if "enum" in merged:
                        merged["enum"] = [*merged["enum"], None]
                    if "description" in out:
                        merged["description"] = out["description"]
                    out = merged
            if out.get("type") == "object" and "properties" in out:
                out["required"] = list(out["properties"].keys())
                out["additionalProperties"] = False
            return out
        if isinstance(node, list):
            return [resolve(v) for v in node]
        return node

    return resolve(raw)

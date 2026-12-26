"""Shared types and helpers for source fetchers."""

from __future__ import annotations

import hashlib
import html
import re
from dataclasses import dataclass, field
from datetime import date, datetime
from typing import TYPE_CHECKING, Any
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

import httpx

from ..llm import Usage

if TYPE_CHECKING:
    from ..config import Settings
    from ..llm import LLMClient
    from ..models import User
    from .weather import WeatherInfo

USER_AGENT = "aissist/0.1 (personal daily digest; +https://github.com/aissist)"


class SourceError(RuntimeError):
    pass


@dataclass
class Candidate:
    title: str
    url: str | None = None
    summary: str = ""
    published: str | None = None  # ISO string for the prompt
    source_name: str | None = None
    image_url: str | None = None
    published_dt: datetime | None = None  # aware UTC, for filtering
    id: str = ""  # assigned by the pipeline ("c1", "c2", ...)

    @property
    def dedupe_key(self) -> str:
        return make_dedupe_key(self.url, self.title)

    def prompt_dict(self) -> dict[str, Any]:
        d: dict[str, Any] = {"id": self.id, "title": self.title}
        if self.url:
            d["url"] = self.url
        if self.published:
            d["published"] = self.published
        if self.source_name:
            d["source"] = self.source_name
        if self.image_url:
            d["image_url"] = self.image_url
        if self.summary:
            d["summary"] = self.summary
        return d


@dataclass
class SourceResult:
    candidates: list[Candidate]
    notes: str = ""  # extra material for the prompt (web-search notes, forecast, ...)
    usage: Usage = field(default_factory=Usage)


@dataclass
class FetchContext:
    http: httpx.AsyncClient
    llm: LLMClient
    settings: Settings
    user: User
    since: datetime  # aware UTC: fetch things newer than this
    today: date  # user's local date
    weather: WeatherInfo | None = None
    avoid_titles: list[str] = field(default_factory=list)
    taste_excerpt: str = ""


_TRACKING = re.compile(r"^(utm_.*|fbclid|gclid|mc_cid|mc_eid|ref|ref_src|igshid|si)$", re.I)


def normalize_url(url: str) -> str:
    try:
        parts = urlsplit(url.strip())
    except ValueError:
        return url.strip()
    host = parts.netloc.lower()
    if host.startswith("www."):
        host = host[4:]
    query = urlencode([(k, v) for k, v in parse_qsl(parts.query) if not _TRACKING.match(k)])
    path = parts.path.rstrip("/") or "/"
    return urlunsplit(("https" if parts.scheme in ("http", "https") else parts.scheme, host, path, query, ""))


def _norm_title(title: str) -> str:
    return re.sub(r"[^\w]+", " ", title.lower()).strip()


def make_dedupe_key(url: str | None, title: str) -> str:
    if url:
        return "u:" + hashlib.sha1(normalize_url(url).encode()).hexdigest()[:24]
    return "t:" + hashlib.sha1(_norm_title(title).encode()).hexdigest()[:24]


_TAG = re.compile(r"<[^>]+>")
_WS = re.compile(r"\s+")


def html_to_text(s: str | None, limit: int | None = None) -> str:
    if not s:
        return ""
    text = _WS.sub(" ", html.unescape(_TAG.sub(" ", s))).strip()
    if limit and len(text) > limit:
        text = text[: limit - 1].rsplit(" ", 1)[0] + "…"
    return text


def host_of(url: str | None) -> str | None:
    if not url:
        return None
    host = urlsplit(url).netloc.lower()
    return host[4:] if host.startswith("www.") else host or None

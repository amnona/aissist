"""RSS / Atom feeds."""

from __future__ import annotations

import asyncio
import re
from datetime import UTC, datetime, timedelta
from typing import TYPE_CHECKING, Any

import feedparser
import httpx

from .base import USER_AGENT, Candidate, FetchContext, SourceError, SourceResult, host_of, html_to_text

if TYPE_CHECKING:
    from ..models import Interest

_IMG = re.compile(r"<img[^>]+src=[\"']([^\"']+)[\"']", re.I)


def _entry_datetime(e: Any) -> datetime | None:
    st = e.get("published_parsed") or e.get("updated_parsed")
    if not st:
        return None
    try:
        return datetime(*st[:6], tzinfo=UTC)  # feedparser normalizes to UTC
    except (TypeError, ValueError):
        return None


def _entry_image(e: Any) -> str | None:
    for key in ("media_content", "media_thumbnail"):
        for m in e.get(key) or []:
            url = m.get("url")
            if url and (m.get("medium") in (None, "image") or key == "media_thumbnail"):
                return url
    for link in (e.get("links") or []) + (e.get("enclosures") or []):
        if str(link.get("type", "")).startswith("image/") and link.get("href"):
            return link["href"]
    html = e.get("summary") or ""
    for c in e.get("content") or []:
        html += c.get("value", "")
    m = _IMG.search(html)
    return m.group(1) if m else None


def parse_feed(content: bytes | str, feed_url: str) -> list[Candidate]:
    feed = feedparser.parse(content)
    source = html_to_text(feed.feed.get("title")) or host_of(feed_url)
    out: list[Candidate] = []
    for e in feed.entries[:150]:
        title = html_to_text(e.get("title"))
        link = e.get("link")
        if not title and not link:
            continue
        body = e.get("summary") or ""
        if not body and e.get("content"):
            body = e["content"][0].get("value", "")
        dt = _entry_datetime(e)
        out.append(Candidate(
            title=title or link,
            url=link,
            summary=html_to_text(body, 700),
            published=dt.isoformat() if dt else None,
            published_dt=dt,
            source_name=source,
            image_url=_entry_image(e),
        ))
    return out


async def fetch_feed(http: httpx.AsyncClient, url: str) -> list[Candidate]:
    r = await http.get(url, headers={"User-Agent": USER_AGENT}, follow_redirects=True, timeout=25)
    r.raise_for_status()
    return parse_feed(r.content, url)


async def fetch_rss(interest: Interest, ctx: FetchContext) -> SourceResult:
    cfg = interest.source_config or {}
    urls = cfg.get("urls") or ([cfg["url"]] if cfg.get("url") else [])
    if not urls:
        raise SourceError("rss interest has no url")
    results = await asyncio.gather(*(fetch_feed(ctx.http, u) for u in urls), return_exceptions=True)
    cands: list[Candidate] = []
    errors: list[str] = []
    for url, res in zip(urls, results, strict=True):
        if isinstance(res, BaseException):
            errors.append(f"{url}: {res}")
        else:
            cands.extend(res)
    if errors and not cands:
        raise SourceError("; ".join(errors))
    cutoff = ctx.since - timedelta(hours=6)
    fresh = [c for c in cands if c.published_dt is None or c.published_dt >= cutoff]
    fresh.sort(key=lambda c: c.published_dt or datetime.min.replace(tzinfo=UTC), reverse=True)
    notes = ("Some feeds failed: " + "; ".join(errors)) if errors else ""
    return SourceResult(candidates=fresh, notes=notes)

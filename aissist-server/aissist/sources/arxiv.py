"""arXiv API (Atom)."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import TYPE_CHECKING, Any

import feedparser

from .base import USER_AGENT, Candidate, FetchContext, SourceResult, html_to_text

if TYPE_CHECKING:
    from ..models import Interest

ARXIV_API = "https://export.arxiv.org/api/query"


def _term(field: str, value: str) -> str:
    value = value.strip()
    return f'{field}:"{value}"' if " " in value else f"{field}:{value}"


def build_query(cfg: dict[str, Any]) -> str:
    if cfg.get("query"):
        return str(cfg["query"])
    parts = []
    cats = [c for c in cfg.get("categories") or [] if c]
    kws = [k for k in cfg.get("keywords") or [] if k]
    if cats:
        parts.append("(" + " OR ".join(_term("cat", c) for c in cats) + ")")
    if kws:
        parts.append("(" + " OR ".join(_term("all", k) for k in kws) + ")")
    return " AND ".join(parts)


def parse_arxiv(text: str, cutoff: datetime | None) -> list[Candidate]:
    feed = feedparser.parse(text)
    out: list[Candidate] = []
    for e in feed.entries:
        st = e.get("published_parsed")
        dt = datetime(*st[:6], tzinfo=UTC) if st else None
        if cutoff and dt and dt < cutoff:
            continue
        authors = [a.get("name", "") for a in e.get("authors") or []]
        author_str = ", ".join(authors[:6]) + (" et al." if len(authors) > 6 else "")
        cat = (e.get("arxiv_primary_category") or {}).get("term") or ""
        abstract = html_to_text(e.get("summary"), 900)
        out.append(Candidate(
            title=html_to_text(e.get("title")),
            url=e.get("link"),
            summary=f"{author_str}. {abstract}" if author_str else abstract,
            published=dt.isoformat() if dt else None,
            published_dt=dt,
            source_name=f"arXiv {cat}".strip(),
        ))
    return out


async def fetch_arxiv(interest: Interest, ctx: FetchContext) -> SourceResult:
    cfg = interest.source_config or {}
    query = build_query(cfg)
    params = {
        "search_query": query,
        "sortBy": "submittedDate",
        "sortOrder": "descending",
        "max_results": int(cfg.get("max_results", 60)),
    }
    r = await ctx.http.get(ARXIV_API, params=params, headers={"User-Agent": USER_AGENT}, timeout=40)
    r.raise_for_status()
    # Papers appear 1-2 days after submission, so look a bit further back than the last run.
    cutoff = ctx.since - timedelta(days=2)
    return SourceResult(candidates=parse_arxiv(r.text, cutoff))

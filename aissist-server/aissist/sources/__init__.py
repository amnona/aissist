"""Source fetchers: each turns one Interest into a list of real Candidates."""

from __future__ import annotations

from collections.abc import Awaitable, Callable
from typing import TYPE_CHECKING

from .base import Candidate, FetchContext, SourceError, SourceResult, make_dedupe_key, normalize_url

if TYPE_CHECKING:
    from ..models import Interest

Fetcher = Callable[["Interest", FetchContext], Awaitable[SourceResult]]


def _registry() -> dict[str, Fetcher]:
    from .arxiv import fetch_arxiv
    from .pubmed import fetch_pubmed
    from .rss import fetch_rss
    from .weather import fetch_weather_alerts
    from .web_search import fetch_web_search

    async def fetch_knowledge(interest: Interest, ctx: FetchContext) -> SourceResult:
        return SourceResult(candidates=[])

    return {
        "rss": fetch_rss,
        "arxiv": fetch_arxiv,
        "pubmed": fetch_pubmed,
        "weather_alerts": fetch_weather_alerts,
        "web_search": fetch_web_search,
        "knowledge": fetch_knowledge,
    }


async def fetch_for_interest(interest: Interest, ctx: FetchContext) -> SourceResult:
    fetchers = _registry()
    fetcher = fetchers.get(interest.source_type)
    if fetcher is None:
        raise SourceError(f"unknown source type {interest.source_type!r}")
    return await fetcher(interest, ctx)


__all__ = [
    "Candidate",
    "FetchContext",
    "SourceError",
    "SourceResult",
    "fetch_for_interest",
    "make_dedupe_key",
    "normalize_url",
]

"""Web search through OpenRouter's openrouter:web_search server tool.

Step 1 (here): a search-enabled model researches the interest and writes notes; its url
citations become the candidates. Step 2 (the pipeline's normal curation call) picks and
describes items from those candidates only, so every URL is one the search actually found.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from .base import Candidate, FetchContext, SourceResult, host_of

if TYPE_CHECKING:
    from ..models import Interest

SEARCH_INSTRUCTIONS = (
    "You are a meticulous research assistant for a personal daily digest. Use web search to find "
    "specific, real, current items. Report only what you actually found in search results, each "
    "with its exact source URL. Never guess dates, venues or links. Prefer specific pages (an event "
    "page, an article, a paper) over generic home pages."
)


def build_search_prompt(interest: Interest, ctx: FetchContext) -> str:
    cfg = interest.source_config or {}
    user = ctx.user
    where = user.location_name or (f"{user.lat:.3f},{user.lon:.3f}" if user.lat is not None else "unknown")
    lines = [
        f"Today is {ctx.today:%A, %d %B %Y}. The user lives in {where} (timezone {user.timezone}).",
        "",
        f"Interest: {interest.title}",
    ]
    if interest.description:
        lines.append(f"Details: {interest.description}")
    if cfg.get("query"):
        lines.append(f"Search hint: {cfg['query']}")
    if cfg.get("domains"):
        lines.append("Preferred sites: " + ", ".join(cfg["domains"]))
    if ctx.taste_excerpt:
        lines += ["", "What we know about the user's taste:", ctx.taste_excerpt]
    horizon = int(cfg.get("horizon_days", 7))
    lines += [
        "",
        f"Find items that are NEW (published in the last 3 days) or happening between today and "
        f"the next {horizon} days. Aim for up to {max(interest.max_items * 3, 6)} candidates.",
        "For each item give: title, exact date and time (if any), venue/place (if any), one or two "
        "sentences of concrete detail, and its URL.",
    ]
    if ctx.avoid_titles:
        lines += ["", "Already shown to the user (skip these):"]
        lines += [f"- {t}" for t in ctx.avoid_titles[:40]]
    return "\n".join(lines)


async def fetch_web_search(interest: Interest, ctx: FetchContext) -> SourceResult:
    cfg = interest.source_config or {}
    res = await ctx.llm.web_search(
        prompt=build_search_prompt(interest, ctx),
        instructions=SEARCH_INSTRUCTIONS,
        allowed_domains=cfg.get("domains") or None,
        max_results=cfg.get("max_results"),
    )
    cands = [
        Candidate(title=c.title or c.url, url=c.url, summary=c.content, source_name=host_of(c.url))
        for c in res.citations
    ]
    return SourceResult(candidates=cands, notes=res.text, usage=res.usage)

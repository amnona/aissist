"""Standing requests that need more than the fetched material.

The curation call marks an item with `enrich_query` when one of the user's standing requests
fits it but the requested thing (e.g. a video of the artist, a seminar's abstract) is not in
the candidate. Here each such item gets one web search, then a strict-JSON call picks the
requested links and text out of the results. As everywhere else, a link survives only if its
URL is one the search actually returned.
"""

from __future__ import annotations

import asyncio
import json
import logging
from typing import Any

from .config import Settings
from .llm import LLMClient, LLMError, SearchResult, Usage
from .models import User
from .schemas import Enrichment
from .sources.base import host_of, normalize_url

log = logging.getLogger(__name__)

MAX_LINKS = 3
MAX_DETAILS = 2000

SEARCH_INSTRUCTIONS = (
    "You are a research assistant adding requested extras to one item of a personal daily digest. "
    "Use web search to find exactly what the user asked for, for this specific item. Report only what "
    "you actually found, each with its exact URL. Prefer official sources: the artist's or speaker's own "
    "pages and channels, the venue, the publisher. For videos, find pages of this specific artist "
    "(e.g. YouTube), recent ones first. If you cannot find it, say so."
)

EXTRACT_SYSTEM = """You attach the extras a user asked for to one item of their daily digest.
Use ONLY the research notes and the found URLs given.
- links: at most {max_links}, each url copied exactly from "Found URLs", and only when it is what a \
request asks for (e.g. a video of this artist, not of someone else). Empty list if none fits.
- details: requested text (e.g. an abstract) taken from the notes, up to ~1200 characters, with a \
short details_title such as "Abstract"; otherwise both null.
- Write labels and details in {language}. Never invent anything."""


def _item_block(item: dict[str, Any]) -> list[str]:
    lines = [f"Title: {item['title']}"]
    if item.get("summary"):
        lines.append(f"Summary: {item['summary']}")
    for key, label in (("event_start", "When"), ("location", "Where"), ("url", "Source")):
        if item.get(key):
            lines.append(f"{label}: {item[key]}")
    return lines


def search_prompt(item: dict[str, Any], requests: list[str]) -> str:
    return "\n".join([
        "# Item", *_item_block(item), "",
        "# The user's requests for items like this", *[f"- {r}" for r in requests], "",
        f"Suggested search: {item['enrich_query']}",
    ])


def extract_prompt(item: dict[str, Any], requests: list[str], res: SearchResult) -> str:
    found = [json.dumps({"url": c.url, "title": c.title, "snippet": c.content[:300]}, ensure_ascii=False)
             for c in res.citations[:12]]
    return "\n".join([
        "# Item", *_item_block(item), "",
        "# Requests", *[f"- {r}" for r in requests], "",
        "# Research notes", res.text.strip()[:6000] or "(none)", "",
        "# Found URLs", *(found or ["(none)"]),
    ])


def apply_enrichment(item: dict[str, Any], enr: Enrichment, res: SearchResult) -> None:
    """Merge the extracted extras into the item, keeping only URLs the search returned."""
    allowed = {normalize_url(c.url): c.url for c in res.citations}
    links: list[dict[str, str]] = list(item.get("links") or [])
    taken = {normalize_url(x["url"]) for x in links}
    if item.get("url"):
        taken.add(normalize_url(item["url"]))
    for link in enr.links:
        key = normalize_url(link.url)
        real = allowed.get(key)
        if real is None:
            log.info("dropping extra link not in the search results: %s", link.url)
            continue
        if key in taken:
            continue
        taken.add(key)
        links.append({"label": link.label.strip()[:120] or (host_of(real) or real), "url": real, "kind": link.kind})
        if len(links) >= MAX_LINKS:
            break
    item["links"] = links or None
    if enr.details and enr.details.strip() and not item.get("details"):
        item["details"] = enr.details.strip()[:MAX_DETAILS]
        item["details_title"] = (enr.details_title or "Details").strip()[:60]


async def enrich_item(llm: LLMClient, user: User, settings: Settings, item: dict[str, Any],
                      requests: list[str]) -> Usage:
    usage = Usage()
    try:
        res = await llm.web_search(prompt=search_prompt(item, requests), instructions=SEARCH_INSTRUCTIONS,
                                   max_results=settings.aissist_enrich_max_results, max_output_tokens=2500)
        usage.add(res.usage)
        if not res.citations:
            return usage
        enr, u = await llm.chat_json(
            system=EXTRACT_SYSTEM.format(max_links=MAX_LINKS, language=user.language),
            user=extract_prompt(item, requests, res), schema=Enrichment, name="item_extras", max_tokens=2000)
        usage.add(u)
        apply_enrichment(item, enr, res)
    except LLMError as e:
        usage.add(e.usage)
        log.warning("enrichment failed for %r: %s", item.get("title"), e)
    return usage


async def enrich_items(llm: LLMClient, user: User, settings: Settings, items: list[dict[str, Any]],
                       requests_by_interest: dict[int | None, list[str]]) -> Usage:
    """One search for each of the first N items (in digest order) that asked for one."""
    targets = [it for it in items if it.get("enrich_query") and requests_by_interest.get(it["interest_id"])]
    targets = targets[: settings.aissist_max_enrichments]
    sem = asyncio.Semaphore(settings.aissist_max_concurrency)
    total = Usage()

    async def one(it: dict[str, Any]) -> None:
        async with sem:
            total.add(await enrich_item(llm, user, settings, it, requests_by_interest[it["interest_id"]]))

    await asyncio.gather(*(one(it) for it in targets))
    return total

"""The daily run for one user: fetch → dedupe → curate (LLM) → guard → order → store."""

from __future__ import annotations

import asyncio
import json
import logging
import re
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from typing import Any
from urllib.parse import urljoin
from zoneinfo import ZoneInfo

import httpx
from sqlmodel import select

from . import context, db
from .config import get_settings
from .enrich import enrich_items
from .llm import LLMClient, LLMError, Usage
from .models import Interest, Item, Run, ShownKey, User, as_utc, utcnow
from .schemas import CuratedItem, CuratedList, DigestOrder
from .sources import Candidate, FetchContext, SourceResult, fetch_for_interest, make_dedupe_key, normalize_url
from .sources.base import USER_AGENT
from .sources.weather import WeatherInfo, fetch_weather

log = logging.getLogger(__name__)

_locks: dict[int, asyncio.Lock] = {}
URGENCY_ORDER = {"today": 0, "soon": 1, "fyi": 2}
MIN_RELEVANCE = 0.3


@dataclass
class InterestOutcome:
    interest: Interest
    items: list[dict[str, Any]] = field(default_factory=list)
    candidates: list[Candidate] = field(default_factory=list)
    error: str | None = None
    note: str | None = None
    usage: Usage = field(default_factory=Usage)


def local_today(user: User) -> date:
    return datetime.now(ZoneInfo(user.timezone)).date()


def _parse_iso(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None


def _text_or_none(value: str | None, limit: int) -> str | None:
    value = (value or "").strip()
    return value[:limit] if value else None


def guard_items(curated: list[CuratedItem], candidates: list[Candidate], interest: Interest,
                today: date, *, allow_extras: bool = False) -> list[dict[str, Any]]:
    """Keep only items backed by a real candidate; fix URLs; drop past events and weak picks.

    allow_extras: the user has standing requests for this interest, so the requested details
    text and the enrichment search query are kept (otherwise they are dropped as noise).
    """
    by_id = {c.id: c for c in candidates}
    by_url = {normalize_url(c.url): c for c in candidates if c.url}
    used: set[str] = set()
    out: list[dict[str, Any]] = []
    for it in curated:
        # An exact URL match is stronger evidence than the id (models sometimes mis-number).
        cand = by_url.get(normalize_url(it.url)) if it.url else None
        if cand is None:
            cand = by_id.get(it.candidate_id or "")
        if interest.source_type == "knowledge" and not candidates:
            url, image, source = None, None, it.source_name
            key = make_dedupe_key(None, f"{interest.id}:{it.title}")
        elif cand is None:
            log.info("dropping item not backed by a candidate: %r (%s)", it.title, it.url)
            continue
        else:
            if cand.id in used:
                continue
            used.add(cand.id)
            url, image, source = cand.url, cand.image_url, cand.source_name or it.source_name
            key = cand.dedupe_key
        relevance = max(0.0, min(1.0, float(it.relevance)))
        if relevance < MIN_RELEVANCE:
            continue
        start, end = _parse_iso(it.event_start), _parse_iso(it.event_end)
        last = end or start
        if last is not None and last.date() < today:
            log.info("dropping past event %r (%s)", it.title, last)
            continue
        out.append({
            "interest_id": interest.id,
            "title": it.title.strip()[:200],
            "summary": it.summary.strip(),
            "why_relevant": it.why_relevant.strip(),
            "category": it.category,
            "url": url,
            "source_name": source,
            "image_url": image,
            "event_start": start.isoformat() if start else None,
            "event_end": end.isoformat() if end else None,
            "location": (it.location or None),
            "relevance": relevance,
            "urgency": it.urgency,
            "dedupe_key": key,
            "details_title": _text_or_none(it.details_title, 60) if allow_extras and it.details else None,
            "details": _text_or_none(it.details, 2000) if allow_extras else None,
            "enrich_query": _text_or_none(it.enrich_query, 300) if allow_extras else None,
        })
    out.sort(key=lambda d: d["relevance"], reverse=True)
    return out[: interest.max_items]


def default_order(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return sorted(items, key=lambda d: (URGENCY_ORDER.get(d["urgency"], 3), -d["relevance"]))


def fallback_headline(items: list[dict[str, Any]]) -> str:
    if not items:
        return "A quiet day: nothing new matched your interests."
    if len(items) == 1:
        return items[0]["title"]
    return f"{len(items)} things for you today · {items[0]['title']}"


EDITOR_SYSTEM = """You are aissist's editor. Order today's items for the user's morning digest \
(most important and time-sensitive first, mixing topics so the top is varied) and write one short, \
warm, specific headline (max ~110 characters) that teases the two or three best items. \
Write the headline in {language}. Return every key exactly once."""


async def final_pass(llm: LLMClient, user: User, today_ctx: str,
                     items: list[dict[str, Any]], titles: dict[int | None, str]) -> tuple[str, list[dict[str, Any]], Usage]:
    if len(items) < 2:
        return fallback_headline(items), items, Usage()
    keyed = {f"k{i + 1}": it for i, it in enumerate(items)}
    lines = [json.dumps({"key": k, "interest": titles.get(it["interest_id"]), "title": it["title"],
                         "why": it["why_relevant"], "urgency": it["urgency"],
                         "relevance": round(it["relevance"], 2), "event_start": it["event_start"]},
                        ensure_ascii=False) for k, it in keyed.items()]
    prompt = (f"{today_ctx}\n\n# Taste profile (excerpt)\n{user.taste_profile[:1500] or '(none yet)'}\n\n"
              f"# Items\n" + "\n".join(lines))
    try:
        res, usage = await llm.chat_json(system=EDITOR_SYSTEM.format(language=user.language), user=prompt,
                                         schema=DigestOrder, name="digest_order", max_tokens=1500)
    except LLMError as e:
        log.warning("final pass failed: %s", e)
        ordered = default_order(items)
        return fallback_headline(ordered), ordered, e.usage
    seen: set[str] = set()
    ordered = []
    for k in res.order:
        if k in keyed and k not in seen:
            seen.add(k)
            ordered.append(keyed[k])
    ordered += default_order([it for k, it in keyed.items() if k not in seen])
    headline = res.headline.strip() or fallback_headline(ordered)
    return headline[:200], ordered, usage


_OG = re.compile(r"<meta\s[^>]*(?:property|name)\s*=\s*[\"'](?:og:image|twitter:image)(?::src)?[\"'][^>]*>", re.I)
_CONTENT = re.compile(r"content\s*=\s*[\"']([^\"']+)[\"']", re.I)


async def fetch_og_image(http: httpx.AsyncClient, url: str) -> str | None:
    try:
        buf = b""
        async with http.stream("GET", url, headers={"User-Agent": USER_AGENT}, timeout=8,
                               follow_redirects=True) as r:
            if r.status_code >= 400 or "html" not in r.headers.get("content-type", ""):
                return None
            async for chunk in r.aiter_bytes():
                buf += chunk
                if len(buf) > 300_000 or b"</head>" in buf.lower():
                    break
        html = buf.decode("utf-8", errors="ignore")
        m = _OG.search(html)
        if not m:
            return None
        c = _CONTENT.search(m.group(0))
        return urljoin(str(r.url), c.group(1).strip()) if c else None
    except (httpx.HTTPError, ValueError):
        return None


async def enrich_images(http: httpx.AsyncClient, items: list[dict[str, Any]],
                        source_types: dict[int | None, str]) -> None:
    targets = [it for it in items if it["url"] and not it["image_url"]
               and source_types.get(it["interest_id"]) in ("web_search", "rss")]
    sem = asyncio.Semaphore(6)

    async def one(it: dict[str, Any]) -> None:
        async with sem:
            it["image_url"] = await fetch_og_image(http, it["url"])

    await asyncio.gather(*(one(it) for it in targets))


async def process_interest(interest: Interest, user: User, fctx: FetchContext, shown: set[str],
                           today_ctx: str, llm: LLMClient, *, dry_run: bool,
                           show_prompt: Callable[[str], None] | None) -> InterestOutcome:
    out = InterestOutcome(interest=interest)
    try:
        if dry_run and interest.source_type == "web_search":
            res = SourceResult(candidates=[], notes="(dry run: the paid web search was not executed)")
        else:
            res = await fetch_for_interest(interest, fctx)
    except LLMError as e:
        out.error, out.usage = f"{interest.title}: search failed: {e}", e.usage
        return out
    except Exception as e:  # noqa: BLE001 - one bad source must not kill the run
        out.error = f"{interest.title}: fetch failed: {e}"
        return out
    out.usage.add(res.usage)
    seen_keys: set[str] = set()
    cands: list[Candidate] = []
    for c in res.candidates:
        k = c.dedupe_key
        if k in shown or k in seen_keys:
            continue
        seen_keys.add(k)
        cands.append(c)
    cands = cands[: fctx.settings.aissist_max_candidates]
    for i, c in enumerate(cands, 1):
        c.id = f"c{i}"
    out.candidates = cands
    if not cands and interest.source_type != "knowledge" and not dry_run:
        out.note = f"{interest.title}: no new candidates"
        return out
    with db.session() as s:
        user_ctx = context.user_context(s, user, interest)
        assert user.id is not None
        requests = context.standing_requests(s, user.id, interest.id)
    system, prompt = context.curation_prompt(interest, user, today_ctx, user_ctx, cands, res.notes, requests)
    if show_prompt:
        show_prompt(f"\n{'=' * 30} {interest.title} {'=' * 30}\n[system]\n{system}\n\n[user]\n{prompt}\n")
    if dry_run:
        return out
    try:
        curated, usage = await llm.chat_json(system=system, user=prompt, schema=CuratedList,
                                             name="curated_items")
    except LLMError as e:
        out.error = f"{interest.title}: curation failed: {e}"
        out.usage.add(e.usage)
        return out
    out.usage.add(usage)
    out.items = guard_items(curated.items, cands, interest, fctx.today, allow_extras=bool(requests))
    return out


async def run_digest(user_id: int, trigger: str = "scheduled", *, dry_run: bool = False,
                     show_prompt: Callable[[str], None] | None = None, llm: LLMClient | None = None,
                     http: httpx.AsyncClient | None = None,
                     interest_ids: list[int] | None = None) -> Run | None:
    lock = _locks.setdefault(user_id, asyncio.Lock())
    if lock.locked():
        log.info("run for user %s already in progress; skipping", user_id)
        return None
    async with lock:
        own_llm, own_http = llm is None, http is None
        llm = llm or LLMClient()
        http = http or httpx.AsyncClient(timeout=30, follow_redirects=True, headers={"User-Agent": USER_AGENT})
        try:
            return await _run(user_id, trigger, dry_run=dry_run, show_prompt=show_prompt, llm=llm,
                              http=http, interest_ids=interest_ids)
        finally:
            if own_llm:
                await llm.aclose()
            if own_http:
                await http.aclose()


async def _run(user_id: int, trigger: str, *, dry_run: bool, show_prompt: Callable[[str], None] | None,
               llm: LLMClient, http: httpx.AsyncClient, interest_ids: list[int] | None) -> Run | None:
    settings = get_settings()
    with db.session() as s:
        user = s.get(User, user_id)
        if user is None:
            raise ValueError(f"no user {user_id}")
        q = select(Interest).where(Interest.user_id == user_id, Interest.enabled == True)  # noqa: E712
        if interest_ids:
            q = q.where(Interest.id.in_(interest_ids))  # type: ignore[union-attr]
        interests = list(s.exec(q.order_by(Interest.position, Interest.id)).all())
        last_done = s.exec(select(Run).where(Run.user_id == user_id, Run.status == "done")
                           .order_by(Run.started_at.desc())).first()  # type: ignore[attr-defined]
        shown = set(s.exec(select(ShownKey.dedupe_key).where(ShownKey.user_id == user_id)).all())
        today = local_today(user)
        run = Run(user_id=user_id, digest_date=today, trigger=trigger, model=settings.aissist_model)
        if not dry_run:
            s.add(run)
            s.commit()
            s.refresh(run)

    now = utcnow()
    since = as_utc(last_done.started_at) if last_done else now - timedelta(days=2)
    assert since is not None
    since = max(min(since, now - timedelta(days=1)), now - timedelta(days=7))

    try:
        weather: WeatherInfo | None = None
        if user.lat is not None and user.lon is not None:
            try:
                weather = await fetch_weather(http, user.lat, user.lon, user.timezone, user.location_name)
            except Exception as e:  # noqa: BLE001
                log.warning("weather fetch failed: %s", e)
        today_ctx = context.today_context(user, weather)
        titles = {i.id: i.title for i in interests}
        source_types = {i.id: i.source_type for i in interests}
        sem = asyncio.Semaphore(settings.aissist_max_concurrency)

        async def one(interest: Interest) -> InterestOutcome:
            with db.session() as s:
                avoid = context.recent_titles(s, user_id, interest.id)
            fctx = FetchContext(http=http, llm=llm, settings=settings, user=user, since=since, today=today,
                                weather=weather, avoid_titles=avoid,
                                taste_excerpt=user.taste_profile[:800])
            async with sem:
                return await process_interest(interest, user, fctx, shown, today_ctx, llm,
                                              dry_run=dry_run, show_prompt=show_prompt)

        outcomes = await asyncio.gather(*(one(i) for i in interests))
        usage = Usage()
        errors: list[str] = []
        items: list[dict[str, Any]] = []
        keys: set[str] = set()
        for o in outcomes:
            usage.add(o.usage)
            if o.error:
                errors.append(o.error)
                log.warning(o.error)
            for it in o.items:
                if it["dedupe_key"] not in keys:
                    keys.add(it["dedupe_key"])
                    items.append(it)
        if dry_run:
            if show_prompt:
                for o in outcomes:
                    show_prompt(f"[{o.interest.title}] candidates={len(o.candidates)}"
                                f"{' error=' + o.error if o.error else ''}{' note=' + o.note if o.note else ''}")
            return None

        headline, ordered, u = await final_pass(llm, user, today_ctx, items, titles)
        usage.add(u)
        with db.session() as s:
            requests_by_interest = {i.id: context.standing_requests(s, user_id, i.id) for i in interests}
        usage.add(await enrich_items(llm, user, settings, ordered, requests_by_interest))
        await enrich_images(http, ordered, source_types)

        with db.session() as s:
            run = s.get(Run, run.id)
            assert run is not None
            for rank, it in enumerate(ordered):
                fields = {k: v for k, v in it.items() if k != "enrich_query"}
                s.add(Item(user_id=user_id, run_id=run.id, digest_date=today, rank=rank, **fields))
                s.add(ShownKey(user_id=user_id, dedupe_key=it["dedupe_key"]))
            run.headline = headline
            run.weather = weather.today_json() if weather else None
            run.n_items = len(ordered)
            run.prompt_tokens, run.completion_tokens = usage.prompt_tokens, usage.completion_tokens
            run.cost_usd = round(usage.cost_usd, 6)
            run.error = "\n".join(errors)[:4000] or None
            all_failed = bool(interests) and len(errors) == len(interests)
            run.status = "failed" if all_failed else "done"
            run.finished_at = utcnow()
            s.add(run)
            s.commit()
            s.refresh(run)
            log.info("run %s for user %s: %s, %d items, $%.4f", run.id, user_id, run.status,
                     run.n_items, run.cost_usd)
            return run
    except Exception as e:
        if not dry_run:
            with db.session() as s:
                r = s.get(Run, run.id)
                if r is not None:
                    r.status, r.error, r.finished_at = "failed", f"{type(e).__name__}: {e}"[:4000], utcnow()
                    s.add(r)
                    s.commit()
        raise


async def preview_interest(user_id: int, interest_id: int) -> tuple[list[Candidate], list[dict[str, Any]], str | None]:
    """Fetch and curate one interest without saving anything (for the app's Preview button)."""
    settings = get_settings()
    with db.session() as s:
        user = s.get(User, user_id)
        interest = s.get(Interest, interest_id)
        if user is None or interest is None or interest.user_id != user_id:
            raise ValueError("interest not found")
        shown = set(s.exec(select(ShownKey.dedupe_key).where(ShownKey.user_id == user_id)).all())
        avoid = context.recent_titles(s, user_id, interest_id)
    async with LLMClient() as llm, httpx.AsyncClient(timeout=30, follow_redirects=True) as http:
        weather = None
        if user.lat is not None and user.lon is not None:
            try:
                weather = await fetch_weather(http, user.lat, user.lon, user.timezone, user.location_name)
            except Exception:  # noqa: BLE001
                weather = None
        now = utcnow()
        fctx = FetchContext(http=http, llm=llm, settings=settings, user=user, since=now - timedelta(days=2),
                            today=local_today(user), weather=weather, avoid_titles=avoid,
                            taste_excerpt=user.taste_profile[:800])
        o = await process_interest(interest, user, fctx, shown, context.today_context(user, weather), llm,
                                   dry_run=False, show_prompt=None)
    return o.candidates, o.items, o.error or o.note

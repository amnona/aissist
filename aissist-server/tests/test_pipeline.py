from __future__ import annotations

from datetime import UTC, date, datetime, timedelta
from email.utils import format_datetime

import httpx
import respx
from sqlmodel import select

from aissist import db
from aissist.llm import Citation
from aissist.models import Interest, Item, Run, ShownKey
from aissist.pipeline import guard_items, run_digest
from aissist.sources import Candidate

from .conftest import FakeLLM, curated, make_interest, make_user

FEED_URL = "https://feeds.example.com/rss.xml"


def fresh_feed() -> str:
    now = datetime.now(UTC)
    items = [
        ("Microbes and LNPs", "https://news.example.com/a1?utm_source=rss", now - timedelta(hours=3)),
        ("Jazz quartet tonight", "https://news.example.com/a2", now - timedelta(hours=1)),
        ("Garden robots", "https://news.example.com/a3", now - timedelta(hours=2)),
    ]
    body = "".join(f"<item><title>{t}</title><link>{u.replace('&', '&amp;')}</link>"
                   f"<description>About {t}.</description><pubDate>{format_datetime(d)}</pubDate></item>"
                   for t, u, d in items)
    return f'<?xml version="1.0"?><rss version="2.0"><channel><title>Example News</title>{body}</channel></rss>'


def test_guard_items_enforces_candidates_urls_and_dates():
    interest = Interest(id=1, user_id=1, title="i", source_type="rss", max_items=5)
    cands = [Candidate(title="A", url="https://a.example/1", image_url="https://a.example/1.jpg", id="c1"),
             Candidate(title="B", url="https://b.example/2", id="c2")]
    today = date(2026, 12, 25)
    out = guard_items([
        curated(candidate_id="c1", title="Real", url="https://a.example/1", relevance=0.9),
        curated(candidate_id=None, title="Hallucinated", url="https://fake.example/x"),
        curated(candidate_id="c2", title="Wrong URL", url="https://evil.example/", relevance=0.7),
        curated(candidate_id="c1", title="Duplicate of c1"),
        curated(candidate_id="c2", title="Weak", relevance=0.1),
    ], cands, interest, today)
    assert [o["title"] for o in out] == ["Real", "Wrong URL"]
    assert out[0]["image_url"] == "https://a.example/1.jpg"
    assert out[1]["url"] == "https://b.example/2"  # replaced with the candidate's real URL

    past = guard_items([curated(candidate_id="c1", event_start="2026-12-20T20:00:00+02:00")], cands, interest, today)
    assert past == []
    multi_day = guard_items([curated(candidate_id="c1", event_start="2026-12-20T10:00:00+02:00",
                                     event_end="2026-12-28T18:00:00+02:00")], cands, interest, today)
    assert len(multi_day) == 1


def test_guard_items_knowledge_has_no_urls():
    interest = Interest(id=3, user_id=1, title="garden", source_type="knowledge", max_items=2)
    out = guard_items([curated(candidate_id=None, title="Cover the peppers", url="https://made.up/",
                               category="garden", urgency="today")], [], interest, date(2026, 12, 25))
    assert len(out) == 1 and out[0]["url"] is None


@respx.mock
async def test_run_digest_end_to_end_with_dedupe():
    user = make_user()
    rss = make_interest(user, max_items=3)
    web = make_interest(user, title="Live jazz", source_type="web_search", source_config={"query": "jazz TLV"})
    respx.get(FEED_URL).respond(200, text=fresh_feed())
    respx.get(url__startswith="https://news.example.com/").respond(
        200, headers={"content-type": "text/html"},
        text='<html><head><meta property="og:image" content="/og/pic.jpg"></head></html>')
    respx.get(url__startswith="https://venue.example/").respond(200, headers={"content-type": "text/html"}, text="<html></html>")

    def curate(prompt: str):
        if "Live jazz" in prompt.split("# Interest:")[1][:40]:
            return [curated(candidate_id="c1", title="Quartet at the club", category="music", urgency="today",
                            url="https://venue.example/e/1")]
        # candidate_id is wrong on purpose (c1 is the jazz item); the exact URL must win.
        return [curated(candidate_id="c1", title="Microbes and LNPs", url="https://news.example.com/a1"),
                curated(candidate_id=None, title="Invented paper", url="https://nowhere.example/p")]

    llm = FakeLLM(curate, citations=[Citation(url="https://venue.example/e/1", title="Quartet live")])
    async with httpx.AsyncClient() as http:
        run = await run_digest(user.id, "cli", llm=llm, http=http)  # type: ignore[arg-type]
    assert run is not None and run.status == "done", run and run.error
    assert run.headline == "Test headline" and run.n_items == 2
    assert run.cost_usd > 0
    with db.session() as s:
        items = s.exec(select(Item).where(Item.run_id == run.id).order_by(Item.rank)).all()
        assert {i.title for i in items} == {"Microbes and LNPs", "Quartet at the club"}
        lnp = next(i for i in items if i.interest_id == rss.id)
        assert lnp.url == "https://news.example.com/a1?utm_source=rss"  # candidate URL kept verbatim
        assert lnp.image_url == "https://news.example.com/og/pic.jpg"  # og:image enrichment, made absolute
        assert next(i for i in items if i.interest_id == web.id).url == "https://venue.example/e/1"
        assert len(s.exec(select(ShownKey)).all()) == 2
    # The web-search prompt should include the user's location/date context.
    assert "Interest: Live jazz" in llm.search_prompts[0]

    # Second run: the curated candidate is now "shown" and must not reach the LLM again.
    llm2 = FakeLLM(lambda p: [])
    async with httpx.AsyncClient() as http:
        run2 = await run_digest(user.id, "cli", llm=llm2, http=http)  # type: ignore[arg-type]
    assert run2 is not None and run2.n_items == 0
    rss_prompt = next(p for p in llm2.prompts if "# Interest: Science news" in p)
    assert "news.example.com/a1" not in rss_prompt.split("# Candidates")[1]
    assert "Jazz quartet tonight" in rss_prompt  # unseen candidates still offered
    assert "Microbes and LNPs" in rss_prompt.split("# Already shown")[1]  # and the old title is listed


@respx.mock
async def test_failing_source_does_not_kill_the_run():
    user = make_user()
    make_interest(user)
    make_interest(user, title="Garden", source_type="knowledge", source_config={})
    respx.get(FEED_URL).respond(500)
    llm = FakeLLM(lambda p: [curated(candidate_id=None, title="Prune the roses", category="garden")])
    async with httpx.AsyncClient() as http:
        run = await run_digest(user.id, "cli", llm=llm, http=http)  # type: ignore[arg-type]
    assert run is not None and run.status == "done" and run.n_items == 1
    assert "fetch failed" in (run.error or "")


async def test_dry_run_saves_nothing_and_calls_no_llm():
    user = make_user()
    make_interest(user, title="Garden", source_type="knowledge", source_config={})
    printed: list[str] = []
    llm = FakeLLM(lambda p: [])
    async with httpx.AsyncClient() as http:
        r = await run_digest(user.id, "cli", dry_run=True, show_prompt=printed.append, llm=llm, http=http)  # type: ignore[arg-type]
    assert r is None and llm.prompts == []
    assert any("[system]" in p and "Learned taste profile" in p for p in printed)
    with db.session() as s:
        assert s.exec(select(Run)).all() == []

from __future__ import annotations

import json
from datetime import UTC, date, datetime

import httpx
import respx

from aissist.config import get_settings
from aissist.models import Interest, User
from aissist.sources import FetchContext, make_dedupe_key, normalize_url
from aissist.sources.arxiv import build_query, parse_arxiv
from aissist.sources.pubmed import parse_efetch
from aissist.sources.rss import fetch_rss, parse_feed
from aissist.sources.weather import fetch_weather_alerts, parse_forecast

from .conftest import FakeLLM, fixture_text


def test_normalize_url_strips_tracking_www_and_slash():
    a = normalize_url("http://www.Example.com/a/b/?utm_source=rss&id=3#frag")
    b = normalize_url("https://example.com/a/b?id=3")
    assert a == b
    assert make_dedupe_key("https://example.com/x?utm_medium=x", "t1") == make_dedupe_key("https://example.com/x", "t2")
    assert make_dedupe_key(None, "Hello,  World!") == make_dedupe_key(None, "hello world")


def test_parse_feed_extracts_images_text_and_dates():
    cands = parse_feed(fixture_text("feed.xml"), "https://news.example.com/rss")
    assert len(cands) == 3
    first = cands[0]
    assert first.title == "Gut microbes & lipid nanoparticles: a new delivery route"
    assert first.summary == "Researchers show that gut bacteria change how LNPs are absorbed."
    assert first.image_url == "https://news.example.com/img/lnp.jpg"
    assert first.source_name == "Example Science News"
    assert first.published_dt == datetime(2026, 12, 24, 8, 0, tzinfo=UTC)
    assert cands[1].image_url == "https://news.example.com/img/jazz.png"  # from <img> in description


async def test_fetch_rss_filters_by_since():
    interest = Interest(user_id=1, title="x", source_type="rss",
                        source_config={"urls": ["https://news.example.com/rss"]})
    async with httpx.AsyncClient() as http:
        with respx.mock:
            respx.get("https://news.example.com/rss").respond(200, text=fixture_text("feed.xml"))
            ctx = FetchContext(http=http, llm=FakeLLM(lambda p: []), settings=get_settings(), user=User(name="u", token_hash="h"),
                               since=datetime(2026, 12, 23, tzinfo=UTC), today=date(2026, 12, 25))
            res = await fetch_rss(interest, ctx)
    titles = [c.title for c in res.candidates]
    assert "An old story from last month" not in titles
    assert titles[0].startswith("Jazz quartet")  # newest first


def test_arxiv_query_and_parse():
    assert build_query({"categories": ["q-bio.GN"], "keywords": ["gut microbiome", "LNP"]}) == \
        '(cat:q-bio.GN) AND (all:"gut microbiome" OR all:LNP)'
    cands = parse_arxiv(fixture_text("arxiv.xml"), cutoff=datetime(2026, 12, 20, tzinfo=UTC))
    assert len(cands) == 1
    c = cands[0]
    assert c.title == "Strain-level dynamics of the human gut microbiome"
    assert c.url == "http://arxiv.org/abs/2612.01234v1"
    assert c.source_name == "arXiv q-bio.GN"
    assert c.summary.startswith("A. Researcher, B. Scientist.")


def test_pubmed_parse():
    cands = parse_efetch(fixture_text("pubmed_efetch.xml"))
    assert len(cands) == 1
    c = cands[0]
    assert c.title == "Microbiome-derived lipids shape tumour immunity"
    assert c.url == "https://pubmed.ncbi.nlm.nih.gov/40000001/"
    assert c.source_name == "Nature Microbiology"
    assert "They modulate T cells." in c.summary and c.summary.startswith("Levi D, Cohen R.")


async def test_weather_flags_and_alert_candidates():
    w = parse_forecast(json.loads(fixture_text("openmeteo.json")), "Tel Aviv")
    assert [d.icon for d in w.days] == ["cloudy", "storm", "clear"]
    assert any("frost" in f for f in w.days[0].flags)
    assert {"thunderstorms"} <= set(w.days[1].flags)
    assert any("heavy rain" in f for f in w.days[1].flags) and any("gusts" in f for f in w.days[1].flags)
    assert w.days[2].flags == []
    assert w.today_json()["location"] == "Tel Aviv"
    interest = Interest(user_id=1, title="weather", source_type="weather_alerts", source_config={})
    ctx = FetchContext(http=None, llm=None, settings=get_settings(), user=User(name="u", token_hash="h"),  # type: ignore[arg-type]
                       since=datetime(2026, 12, 23, tzinfo=UTC), today=date(2026, 12, 25), weather=w)
    res = await fetch_weather_alerts(interest, ctx)
    assert len(res.candidates) == 3 and res.candidates[1].url is None
    assert "⚠" in res.candidates[1].summary

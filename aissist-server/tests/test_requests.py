"""Standing requests: storage, API, prompt assembly, and the enrichment step."""

from __future__ import annotations

from datetime import date

import httpx
import pytest
import respx
from fastapi.testclient import TestClient
from sqlalchemy import inspect, text
from sqlmodel import select

from aissist import api as api_module
from aissist import context, db
from aissist.enrich import apply_enrichment
from aissist.llm import Citation, SearchResult
from aissist.models import Instruction, Item
from aissist.pipeline import guard_items, run_digest
from aissist.schemas import Enrichment, ItemLink
from aissist.sources import Candidate

from .conftest import FakeLLM, curated, make_interest, make_user
from .test_pipeline import FEED_URL, fresh_feed

AUTH = {"Authorization": "Bearer tok-dana"}
YT = "https://www.youtube.com/watch?v=abc123XYZ"


@pytest.fixture
def client():
    with TestClient(api_module.create_app(enable_scheduler=False)) as c:
        yield c


def add_request(user, text: str, interest_id: int | None = None, enabled: bool = True) -> Instruction:
    with db.session() as s:
        r = Instruction(user_id=user.id, text=text, interest_id=interest_id, enabled=enabled)
        s.add(r)
        s.commit()
        s.refresh(r)
        return r


def test_missing_columns_are_added_to_an_existing_database():
    engine = db.get_engine()
    with engine.begin() as conn:
        conn.execute(text('ALTER TABLE item DROP COLUMN "links"'))
        conn.execute(text('ALTER TABLE item DROP COLUMN "details"'))
    assert sorted(db.add_missing_columns(engine)) == ["item.details", "item.links"]
    cols = {c["name"] for c in inspect(engine).get_columns("item")}
    assert {"details", "links", "details_title"} <= cols
    assert db.add_missing_columns(engine) == []


def test_requests_api_crud_and_ownership(client):
    dana = make_user()
    music = make_interest(dana, title="Live music", source_type="web_search", source_config={})
    other = make_user(name="eli", token="tok-eli")
    elis = make_interest(other, title="Eli's", source_type="knowledge", source_config={})

    r = client.post("/api/v1/instructions", headers=AUTH,
                    json={"text": "For seminars, include the abstract if available"})
    assert r.status_code == 201 and r.json()["interest_id"] is None and r.json()["enabled"] is True
    r = client.post("/api/v1/instructions", headers=AUTH,
                    json={"text": "Add a YouTube video of the artist", "interest_id": music.id})
    assert r.status_code == 201 and r.json()["interest_title"] == "Live music"
    scoped_id = r.json()["id"]
    assert client.post("/api/v1/instructions", headers=AUTH,
                       json={"text": "sneaky", "interest_id": elis.id}).status_code == 404
    assert client.post("/api/v1/instructions", headers=AUTH, json={"text": "x"}).status_code == 422

    listed = client.get("/api/v1/instructions", headers=AUTH).json()
    assert len(listed) == 2
    assert client.get("/api/v1/instructions", headers={"Authorization": "Bearer tok-eli"}).json() == []

    r = client.patch(f"/api/v1/instructions/{scoped_id}", headers=AUTH, json={"enabled": False})
    assert r.status_code == 200 and r.json()["enabled"] is False
    assert client.patch(f"/api/v1/instructions/{scoped_id}", headers={"Authorization": "Bearer tok-eli"},
                        json={"enabled": True}).status_code == 404

    # Deleting the interest takes its scoped request with it; the global one stays.
    assert client.delete(f"/api/v1/interests/{music.id}", headers=AUTH).status_code == 204
    assert [x["interest_id"] for x in client.get("/api/v1/instructions", headers=AUTH).json()] == [None]
    gid = client.get("/api/v1/instructions", headers=AUTH).json()[0]["id"]
    assert client.delete(f"/api/v1/instructions/{gid}", headers=AUTH).status_code == 204
    assert client.get("/api/v1/instructions", headers=AUTH).json() == []


def test_requests_reach_only_the_right_prompts():
    user = make_user()
    music = make_interest(user, title="Live music", source_type="web_search", source_config={})
    papers = make_interest(user, title="Papers")
    add_request(user, "For seminars, include the abstract")
    add_request(user, "Add a YouTube video of the artist", interest_id=music.id)
    add_request(user, "Disabled one", interest_id=music.id, enabled=False)
    with db.session() as s:
        assert context.standing_requests(s, user.id, music.id) == [
            "For seminars, include the abstract", "Add a YouTube video of the artist"]
        assert context.standing_requests(s, user.id, papers.id) == ["For seminars, include the abstract"]

    system, prompt = context.curation_prompt(papers, user, "today", "ctx", [], "", ["For seminars, include the abstract"])
    assert "# Standing requests" in prompt and "- For seminars, include the abstract" in prompt
    assert "enrich_query" in system and "Never make the requested content up" in system
    system, prompt = context.curation_prompt(papers, user, "today", "ctx", [], "", [])
    assert "# Standing requests" not in prompt and "Never make the requested content up" not in system


def test_extras_are_dropped_without_requests():
    interest = make_interest(make_user(), title="Papers")
    cands = [Candidate(title="A", url="https://a.example/1", id="c1")]
    item = curated(candidate_id="c1", url="https://a.example/1", details="filler", details_title="More",
                   enrich_query="something")
    plain = guard_items([item], cands, interest, date(2026, 12, 25))[0]
    assert plain["details"] is None and plain["enrich_query"] is None and plain["details_title"] is None
    asked = guard_items([item], cands, interest, date(2026, 12, 25), allow_extras=True)[0]
    assert asked["details"] == "filler" and asked["details_title"] == "More" and asked["enrich_query"] == "something"


def test_apply_enrichment_keeps_only_searched_urls():
    item = {"title": "Quartet", "url": "https://venue.example/e/1", "links": None, "details": None}
    res = SearchResult(text="notes", citations=[Citation(url=YT, title="Quartet live"),
                                                 Citation(url="https://venue.example/e/1")])
    enr = Enrichment(details_title="Abstract", details="  The talk covers LNPs.  ", links=[
        ItemLink(label="Quartet live (YouTube)", url="https://youtube.com/watch?v=abc123XYZ&utm_source=x", kind="video"),
        ItemLink(label="Invented", url="https://www.youtube.com/watch?v=fake", kind="video"),
        ItemLink(label="Same as the item", url="https://venue.example/e/1", kind="article"),
    ])
    apply_enrichment(item, enr, res)
    assert item["links"] == [{"label": "Quartet live (YouTube)", "url": YT, "kind": "video"}]
    assert item["details"] == "The talk covers LNPs." and item["details_title"] == "Abstract"


@respx.mock
async def test_run_enriches_items_a_request_asked_for(client):
    user = make_user()
    rss = make_interest(user, max_items=3)
    add_request(user, "For music shows, add a YouTube video of the artist")
    respx.get(FEED_URL).respond(200, text=fresh_feed())
    respx.get(url__startswith="https://news.example.com/").respond(200, headers={"content-type": "text/html"},
                                                                   text="<html></html>")

    def curate(prompt: str):
        assert "- For music shows, add a YouTube video of the artist" in prompt
        return [curated(candidate_id="c2", title="Jazz quartet tonight", url="https://news.example.com/a2",
                        category="music", enrich_query="jazz quartet live youtube"),
                curated(candidate_id="c1", title="Microbes and LNPs", url="https://news.example.com/a1")]

    def enrich(prompt: str) -> Enrichment:
        assert "Jazz quartet tonight" in prompt and YT in prompt
        return Enrichment(details_title=None, details=None, links=[
            ItemLink(label="Live in 2025", url=YT, kind="video"),
            ItemLink(label="Made up", url="https://www.youtube.com/watch?v=nope", kind="video")])

    llm = FakeLLM(curate, citations=[Citation(url=YT, title="Quartet live 2025")], enrich=enrich)
    async with httpx.AsyncClient() as http:
        run = await run_digest(user.id, "cli", llm=llm, http=http)  # type: ignore[arg-type]
    assert run is not None and run.status == "done", run and run.error
    assert len(llm.search_prompts) == 1 and "jazz quartet live youtube" in llm.search_prompts[0]
    with db.session() as s:
        items = {i.title: i for i in s.exec(select(Item).where(Item.run_id == run.id)).all()}
    assert items["Jazz quartet tonight"].links == [{"label": "Live in 2025", "url": YT, "kind": "video"}]
    assert items["Microbes and LNPs"].links is None
    assert all(i.interest_id == rss.id for i in items.values())

    digest = client.get("/api/v1/digest", headers=AUTH).json()
    jazz = next(i for i in digest["items"] if i["title"] == "Jazz quartet tonight")
    assert jazz["links"] == [{"label": "Live in 2025", "url": YT, "kind": "video"}]
    assert next(i for i in digest["items"] if i["title"] == "Microbes and LNPs")["links"] == []

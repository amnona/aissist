from __future__ import annotations

from datetime import date

import pytest
from fastapi.testclient import TestClient
from sqlmodel import select

from aissist import api as api_module
from aissist import db
from aissist.models import Feedback, Item, Run

from .conftest import make_interest, make_user

AUTH = {"Authorization": "Bearer tok-dana"}


@pytest.fixture
def client():
    with TestClient(api_module.create_app(enable_scheduler=False)) as c:
        yield c


def seed_digest(user, n: int = 3, day: date = date(2026, 12, 25)) -> list[Item]:
    interest = make_interest(user)
    with db.session() as s:
        run = Run(user_id=user.id, digest_date=day, status="done", headline="Big day", n_items=n,
                  weather={"description": "clear sky", "icon": "clear", "tmax": 20})
        s.add(run)
        s.commit()
        s.refresh(run)
        items = [Item(user_id=user.id, run_id=run.id, interest_id=interest.id, digest_date=day, title=f"Item {k}",
                      rank=k, dedupe_key=f"k{k}-{day}", category="science") for k in range(n)]
        s.add_all(items)
        s.commit()
        return items


def test_health_needs_no_auth(client):
    assert client.get("/api/v1/health").json()["status"] == "ok"


def test_auth(client):
    make_user()
    assert client.get("/api/v1/me").status_code == 401
    assert client.get("/api/v1/me", headers={"Authorization": "Bearer nope"}).status_code == 401
    me = client.get("/api/v1/me", headers=AUTH).json()
    assert me["name"] == "dana" and me["daily_run_time"] == "06:30"


def test_patch_me_validates(client):
    make_user()
    assert client.patch("/api/v1/me", headers=AUTH, json={"timezone": "Mars/Base"}).status_code == 422
    assert client.patch("/api/v1/me", headers=AUTH, json={"daily_run_time": "25:00"}).status_code == 422
    r = client.patch("/api/v1/me", headers=AUTH, json={"daily_run_time": "07:15", "about": "I love jazz",
                                                       "lat": 32.08, "lon": 34.78, "location_name": "Tel Aviv"})
    assert r.status_code == 200 and r.json()["daily_run_time"] == "07:15" and r.json()["about"] == "I love jazz"


def test_interest_crud(client):
    make_user()
    bad = client.post("/api/v1/interests", headers=AUTH, json={"title": "Feed", "source_type": "rss"})
    assert bad.status_code == 422
    r = client.post("/api/v1/interests", headers=AUTH, json={
        "title": "Feed", "source_type": "rss", "source_config": {"url": "https://x.example/rss"}})
    assert r.status_code == 201
    created = r.json()
    assert created["source_config"] == {"urls": ["https://x.example/rss"]} and created["position"] == 0
    r2 = client.post("/api/v1/interests", headers=AUTH, json={"title": "Jazz", "description": "small clubs"})
    assert r2.json()["position"] == 1 and r2.json()["source_type"] == "web_search"
    p = client.patch(f"/api/v1/interests/{created['id']}", headers=AUTH, json={"enabled": False, "max_items": 5})
    assert p.json()["enabled"] is False and p.json()["max_items"] == 5
    assert [i["title"] for i in client.get("/api/v1/interests", headers=AUTH).json()] == ["Feed", "Jazz"]
    assert client.delete(f"/api/v1/interests/{created['id']}", headers=AUTH).status_code == 204
    assert len(client.get("/api/v1/interests", headers=AUTH).json()) == 1


def test_interests_are_private(client):
    make_user()
    other = make_user("omer", "tok-omer")
    theirs = make_interest(other)
    assert client.patch(f"/api/v1/interests/{theirs.id}", headers=AUTH, json={"title": "x"}).status_code == 404


def test_digest_and_feedback_roundtrip(client):
    user = make_user()
    items = seed_digest(user)
    d = client.get("/api/v1/digest", headers=AUTH).json()
    assert d["headline"] == "Big day" and d["n_items"] == 3 and d["weather"]["icon"] == "clear"
    assert [i["title"] for i in d["items"]] == ["Item 0", "Item 1", "Item 2"]
    assert d["items"][0]["interest_title"] == "Science news"

    batch = {"items": [{
        "item_id": items[0].id, "rating": 1, "comment": "  great venue ", "reason_chips": ["More like this"],
        "state_at": "2026-12-25T08:00:00Z",
        "events": [{"id": "ev-seen-0001", "type": "seen", "at": "2026-12-25T07:00:00Z"},
                   {"id": "ev-open-0001", "type": "opened", "at": "2026-12-25T07:01:00Z", "dwell_ms": 30000}],
    }, {"item_id": "does-not-exist", "rating": -1}]}
    r = client.post("/api/v1/feedback", headers=AUTH, json=batch).json()
    assert r == {"accepted": 1, "unknown_item_ids": ["does-not-exist"]}
    # Re-uploading the same batch must not double count.
    client.post("/api/v1/feedback", headers=AUTH, json=batch)
    # An older rating change must not override the newer one.
    client.post("/api/v1/feedback", headers=AUTH, json={"items": [
        {"item_id": items[0].id, "rating": -1, "state_at": "2026-12-25T07:30:00Z"}]})
    with db.session() as s:
        fb = s.exec(select(Feedback).where(Feedback.item_id == items[0].id)).one()
        assert fb.rating == 1 and fb.comment == "great venue" and fb.open_count == 1 and fb.dwell_ms == 30000
    state = client.get("/api/v1/digest?date=2026-12-25", headers=AUTH).json()["items"][0]["feedback"]
    assert state["rating"] == 1 and state["seen"] and state["opened"] and not state["link_clicked"]


def test_feedback_cannot_touch_other_users_items(client):
    make_user()
    other = make_user("omer", "tok-omer")
    theirs = seed_digest(other)
    r = client.post("/api/v1/feedback", headers=AUTH, json={"items": [{"item_id": theirs[0].id, "rating": 1}]})
    assert r.json()["accepted"] == 0


def test_items_incremental_sync(client):
    user = make_user()
    seed_digest(user, n=5)
    page = client.get("/api/v1/items?limit=2", headers=AUTH).json()
    assert len(page["items"]) == 2
    rest = client.get("/api/v1/items", headers=AUTH, params={"since": page["next_since"]}).json()
    assert len(rest["items"]) == 3
    assert client.get("/api/v1/items", headers=AUTH, params={"since": rest["next_since"]}).json()["items"] == []
    digests = client.get("/api/v1/digests", headers=AUTH).json()
    assert digests[0]["date"] == "2026-12-25" and digests[0]["n_items"] == 5


def test_manual_run_limits(client, monkeypatch):
    user = make_user()
    started: list[int] = []

    async def fake_run(user_id, trigger, **kw):
        started.append(user_id)

    monkeypatch.setattr(api_module, "run_digest", fake_run)
    assert client.post("/api/v1/runs", headers=AUTH).status_code == 202
    today = api_module.local_today(user)
    with db.session() as s:
        s.add_all([Run(user_id=user.id, digest_date=today, trigger="manual", status="done") for _ in range(3)])
        s.commit()
    assert client.post("/api/v1/runs", headers=AUTH).status_code == 429
    with db.session() as s:
        s.add(Run(user_id=user.id, digest_date=today, trigger="scheduled", status="running"))
        s.commit()
    assert client.post("/api/v1/runs", headers=AUTH).status_code == 409
    assert client.get("/api/v1/runs/latest", headers=AUTH).json()["status"] == "running"


def test_taste_profile_endpoint(client):
    make_user(taste_profile="## Overall\nLikes jazz")
    tp = client.get("/api/v1/taste-profile", headers=AUTH).json()
    assert tp["text"].startswith("## Overall") and tp["versions"] == 0

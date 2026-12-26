from __future__ import annotations

from collections.abc import Callable
from pathlib import Path
from typing import Any

import pytest

from aissist import db
from aissist.auth import hash_token
from aissist.config import get_settings
from aissist.llm import Citation, SearchResult, Usage
from aissist.models import Interest, User
from aissist.schemas import CuratedItem, CuratedList, DigestOrder, Enrichment

FIXTURES = Path(__file__).parent / "fixtures"


@pytest.fixture(autouse=True)
def _env(tmp_path, monkeypatch):
    monkeypatch.setenv("OPENROUTER_API_KEY", "test-key")
    monkeypatch.setenv("AISSIST_DB", str(tmp_path / "test.db"))
    monkeypatch.setenv("AISSIST_ENABLE_SCHEDULER", "false")
    get_settings.cache_clear()
    db.configure(f"sqlite:///{tmp_path / 'test.db'}")
    yield
    get_settings.cache_clear()


def fixture_text(name: str) -> str:
    return (FIXTURES / name).read_text()


def make_user(name: str = "dana", token: str = "tok-dana", **kw: Any) -> User:
    with db.session() as s:
        u = User(name=name, token_hash=hash_token(token), timezone=kw.pop("timezone", "Asia/Jerusalem"), **kw)
        s.add(u)
        s.commit()
        s.refresh(u)
        return u


def make_interest(user: User, **kw: Any) -> Interest:
    with db.session() as s:
        i = Interest(user_id=user.id, title=kw.pop("title", "Science news"),
                     description=kw.pop("description", "microbiome and LNP research"),
                     source_type=kw.pop("source_type", "rss"),
                     source_config=kw.pop("source_config", {"urls": ["https://feeds.example.com/rss.xml"]}),
                     **kw)
        s.add(i)
        s.commit()
        s.refresh(i)
        return i


def curated(**kw: Any) -> CuratedItem:
    base = dict(candidate_id="c1", title="T", summary="S", why_relevant="W", category="science", url=None,
                source_name=None, image_url=None, event_start=None, event_end=None, location=None,
                relevance=0.8, urgency="fyi", details_title=None, details=None, enrich_query=None)
    base.update(kw)
    return CuratedItem(**base)


class FakeLLM:
    """Stands in for LLMClient. `curate` maps (prompt) -> list[CuratedItem]."""

    def __init__(self, curate: Callable[[str], list[CuratedItem]], headline: str = "Test headline",
                 citations: list[Citation] | None = None, enrich: Callable[[str], Enrichment] | None = None):
        self.curate = curate
        self.enrich = enrich
        self.headline = headline
        self.citations = citations or []
        self.prompts: list[str] = []
        self.search_prompts: list[str] = []

    async def chat_json(self, *, system: str, user: str, schema: type, name: str, **kw: Any):
        self.prompts.append(user)
        if schema is CuratedList:
            return CuratedList(items=self.curate(user)), Usage(10, 5, 0.001, 1)
        if schema is DigestOrder:
            keys = [ln.split('"key": "')[1].split('"')[0] for ln in user.splitlines() if '"key": "' in ln]
            return DigestOrder(headline=self.headline, order=list(reversed(keys))), Usage(5, 5, 0.0005, 1)
        if schema is Enrichment and self.enrich is not None:
            return self.enrich(user), Usage(4, 4, 0.0004, 1)
        raise AssertionError(schema)

    async def chat_text(self, *, system: str, user: str, **kw: Any):
        self.prompts.append(user)
        return "## Overall\nLikes small jazz gigs.", Usage(10, 10, 0.002, 1)

    async def web_search(self, *, prompt: str, **kw: Any) -> SearchResult:
        self.search_prompts.append(prompt)
        return SearchResult(text="Found a gig.", citations=self.citations, usage=Usage(3, 3, 0.007, 1))

    async def aclose(self) -> None:
        pass

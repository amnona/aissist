from __future__ import annotations

import json

import httpx
import pytest
import respx

from aissist.llm import LLMClient, LLMError, parse_responses_output
from aissist.schemas import CuratedList

BASE = "https://openrouter.ai/api/v1"

VALID = {"items": [{"candidate_id": "c1", "title": "Gig", "summary": "Tonight.", "why_relevant": "jazz",
                    "category": "music", "url": "https://x.example/gig", "source_name": "x", "image_url": None,
                    "event_start": None, "event_end": None, "location": None, "relevance": 0.9,
                    "urgency": "today"}]}


def chat_response(content: str, cost: float = 0.001) -> dict:
    return {"choices": [{"message": {"role": "assistant", "content": content}}],
            "usage": {"prompt_tokens": 100, "completion_tokens": 50, "cost": cost}}


@respx.mock
async def test_chat_json_sends_strict_schema_and_parses():
    route = respx.post(f"{BASE}/chat/completions").respond(200, json=chat_response(json.dumps(VALID)))
    async with LLMClient(retry_delay=0) as llm:
        out, usage = await llm.chat_json(system="s", user="u", schema=CuratedList, name="curated_items")
    assert out.items[0].title == "Gig"
    assert usage.cost_usd == pytest.approx(0.001) and usage.prompt_tokens == 100
    body = json.loads(route.calls[0].request.content)
    rf = body["response_format"]
    assert rf["type"] == "json_schema" and rf["json_schema"]["strict"] is True
    assert rf["json_schema"]["schema"]["additionalProperties"] is False
    assert body["provider"] == {"require_parameters": True}
    # Current Claude endpoints reject temperature; with require_parameters it would leave no endpoint.
    assert "temperature" not in body
    assert route.calls[0].request.headers["authorization"] == "Bearer test-key"


@respx.mock
async def test_temperature_is_sent_only_when_asked_for():
    route = respx.post(f"{BASE}/chat/completions").respond(200, json=chat_response("hello"))
    async with LLMClient(retry_delay=0) as llm:
        await llm.chat_text(system="s", user="u")
        await llm.chat_text(system="s", user="u", temperature=0.2)
    assert "temperature" not in json.loads(route.calls[0].request.content)
    assert json.loads(route.calls[1].request.content)["temperature"] == 0.2


@respx.mock
async def test_chat_json_retries_once_on_invalid_json():
    route = respx.post(f"{BASE}/chat/completions").mock(side_effect=[
        httpx.Response(200, json=chat_response("not json at all")),
        httpx.Response(200, json=chat_response("```json\n" + json.dumps(VALID) + "\n```")),
    ])
    async with LLMClient(retry_delay=0) as llm:
        out, usage = await llm.chat_json(system="s", user="u", schema=CuratedList, name="c")
    assert route.call_count == 2 and len(out.items) == 1
    assert usage.calls == 2 and usage.cost_usd == pytest.approx(0.002)
    second = json.loads(route.calls[1].request.content)
    assert second["messages"][-1]["role"] == "user" and "not valid JSON" in second["messages"][-1]["content"]


@respx.mock
async def test_chat_json_gives_up_after_two_invalid_outputs():
    respx.post(f"{BASE}/chat/completions").respond(200, json=chat_response('{"items": [{"title": 1}]}'))
    async with LLMClient(retry_delay=0) as llm:
        with pytest.raises(LLMError) as ei:
            await llm.chat_json(system="s", user="u", schema=CuratedList, name="c")
    assert ei.value.usage.calls == 2


@respx.mock
async def test_transient_http_errors_are_retried():
    route = respx.post(f"{BASE}/chat/completions").mock(side_effect=[
        httpx.Response(503, text="busy"), httpx.Response(200, json=chat_response(json.dumps(VALID)))])
    async with LLMClient(retry_delay=0) as llm:
        out, _ = await llm.chat_json(system="s", user="u", schema=CuratedList, name="c")
    assert route.call_count == 2 and out.items


async def test_missing_key_is_a_clear_error(monkeypatch):
    from aissist.config import get_settings
    monkeypatch.setenv("OPENROUTER_API_KEY", "")
    get_settings.cache_clear()
    async with LLMClient() as llm:
        with pytest.raises(LLMError, match="OPENROUTER_API_KEY"):
            await llm.chat_text(system="s", user="u")


RESPONSES_OUTPUT = {
    "output": [
        {"type": "web_search_call", "id": "ws_1", "status": "completed",
         "action": {"sources": [{"url": "https://venue.example/events/42", "title": "Quartet live"}]}},
        {"type": "message", "role": "assistant", "content": [{
            "type": "output_text", "text": "The quartet plays tonight at 21:00.",
            "annotations": [
                {"type": "url_citation", "url": "https://venue.example/events/42", "title": "Quartet live",
                 "content": "Doors 20:30, show 21:00", "start_index": 0, "end_index": 10},
                {"type": "url_citation", "url": "https://paper.example/abs/1", "title": "Paper"},
            ]}]},
    ],
    "usage": {"input_tokens": 1000, "output_tokens": 200, "cost": 0.012},
}


def test_parse_responses_output_collects_text_and_unique_citations():
    text, cites = parse_responses_output(RESPONSES_OUTPUT)
    assert text == "The quartet plays tonight at 21:00."
    assert [c.url for c in cites] == ["https://venue.example/events/42", "https://paper.example/abs/1"]
    assert cites[0].content == "Doors 20:30, show 21:00"


@respx.mock
async def test_web_search_uses_server_tool():
    route = respx.post(f"{BASE}/responses").respond(200, json=RESPONSES_OUTPUT)
    async with LLMClient(retry_delay=0) as llm:
        res = await llm.web_search(prompt="find gigs", allowed_domains=["venue.example"])
    body = json.loads(route.calls[0].request.content)
    assert body["tools"][0]["type"] == "openrouter:web_search"
    assert body["tools"][0]["parameters"]["allowed_domains"] == ["venue.example"]
    assert len(res.citations) == 2 and res.usage.cost_usd == pytest.approx(0.012)


@respx.mock
async def test_web_search_falls_back_to_legacy_plugin():
    respx.post(f"{BASE}/responses").respond(400, json={"error": {"message": "unsupported"}})
    chat = respx.post(f"{BASE}/chat/completions").respond(200, json={
        "choices": [{"message": {"content": "notes", "annotations": [
            {"type": "url_citation", "url_citation": {"url": "https://a.example/1", "title": "A"}}]}}]})
    async with LLMClient(retry_delay=0) as llm:
        res = await llm.web_search(prompt="find")
    assert json.loads(chat.calls[0].request.content)["plugins"][0]["id"] == "web"
    assert [c.url for c in res.citations] == ["https://a.example/1"]

"""Thin OpenRouter client (plain HTTP, so every OpenRouter-specific field is available).

- chat_json(): Chat Completions with strict json_schema output, validated with pydantic.
- chat_text(): plain completion (used for the taste profile).
- web_search(): Responses API with the openrouter:web_search server tool; returns the
  model's research notes plus the url citations. Falls back to the legacy web plugin.
"""

from __future__ import annotations

import asyncio
import json
import logging
import re
from dataclasses import dataclass, field
from typing import Any, TypeVar

import httpx
from pydantic import BaseModel, ValidationError

from .config import Settings, get_settings
from .schemas import strict_schema

log = logging.getLogger(__name__)
T = TypeVar("T", bound=BaseModel)


class LLMError(RuntimeError):
    def __init__(self, message: str, status: int | None = None, usage: Usage | None = None):
        super().__init__(message)
        self.status = status
        self.usage = usage or Usage()


@dataclass
class Usage:
    prompt_tokens: int = 0
    completion_tokens: int = 0
    cost_usd: float = 0.0
    calls: int = 0

    def add(self, other: Usage) -> Usage:
        self.prompt_tokens += other.prompt_tokens
        self.completion_tokens += other.completion_tokens
        self.cost_usd += other.cost_usd
        self.calls += other.calls
        return self

    @classmethod
    def from_response(cls, data: dict[str, Any]) -> Usage:
        u = data.get("usage") or {}
        return cls(
            prompt_tokens=int(u.get("prompt_tokens") or u.get("input_tokens") or 0),
            completion_tokens=int(u.get("completion_tokens") or u.get("output_tokens") or 0),
            cost_usd=float(u.get("cost") or 0.0),
            calls=1,
        )


@dataclass
class Citation:
    url: str
    title: str = ""
    content: str = ""


@dataclass
class SearchResult:
    text: str
    citations: list[Citation] = field(default_factory=list)
    usage: Usage = field(default_factory=Usage)


def _message_text(data: dict[str, Any]) -> str:
    try:
        content = data["choices"][0]["message"].get("content")
    except (KeyError, IndexError, TypeError):
        return ""
    if isinstance(content, list):
        return "".join(p.get("text", "") for p in content if isinstance(p, dict))
    return content or ""


_FENCE = re.compile(r"^```(?:json)?\s*|\s*```$", re.MULTILINE)


def parse_json_text(text: str) -> Any:
    text = (text or "").strip()
    if text.startswith("```"):
        text = _FENCE.sub("", text).strip()
    if not text.startswith(("{", "[")):
        start, end = text.find("{"), text.rfind("}")
        if start == -1 or end <= start:
            raise ValueError("no JSON object in model output")
        text = text[start : end + 1]
    return json.loads(text)


def _add_citation(out: dict[str, Citation], url: Any, title: Any = "", content: Any = "") -> None:
    if not isinstance(url, str) or not url.startswith(("http://", "https://")):
        return
    c = out.get(url)
    if c is None:
        out[url] = Citation(url=url, title=str(title or ""), content=str(content or "")[:800])
    else:  # keep the richest version
        c.title = c.title or str(title or "")
        if len(str(content or "")) > len(c.content):
            c.content = str(content)[:800]


def _collect_urls(node: Any, out: dict[str, Citation]) -> None:
    """Find any {url,title,...} dicts (e.g. inside web_search_call results)."""
    if isinstance(node, dict):
        if isinstance(node.get("url"), str):
            _add_citation(out, node["url"], node.get("title"),
                          node.get("content") or node.get("snippet") or node.get("text"))
        for v in node.values():
            _collect_urls(v, out)
    elif isinstance(node, list):
        for v in node:
            _collect_urls(v, out)


def parse_responses_output(data: dict[str, Any]) -> tuple[str, list[Citation]]:
    """Text + citations from a Responses API result."""
    cites: dict[str, Citation] = {}
    texts: list[str] = []
    for item in data.get("output") or []:
        if not isinstance(item, dict):
            continue
        if item.get("type") == "message":
            for part in item.get("content") or []:
                if not isinstance(part, dict):
                    continue
                if part.get("type") in ("output_text", "text") and part.get("text"):
                    texts.append(part["text"])
                for a in part.get("annotations") or []:
                    if isinstance(a, dict) and a.get("type") == "url_citation":
                        inner = a.get("url_citation") if isinstance(a.get("url_citation"), dict) else a
                        _add_citation(cites, inner.get("url"), inner.get("title"), inner.get("content"))
        elif "search" in str(item.get("type", "")):
            _collect_urls(item, cites)
    text = "\n".join(texts) or str(data.get("output_text") or "")
    return text, list(cites.values())


def parse_chat_citations(data: dict[str, Any]) -> tuple[str, list[Citation]]:
    """Text + citations from a Chat Completions result (legacy web plugin)."""
    cites: dict[str, Citation] = {}
    try:
        msg = data["choices"][0]["message"]
    except (KeyError, IndexError, TypeError):
        return "", []
    for a in msg.get("annotations") or []:
        if isinstance(a, dict) and a.get("type") == "url_citation":
            inner = a.get("url_citation") if isinstance(a.get("url_citation"), dict) else a
            _add_citation(cites, inner.get("url"), inner.get("title"), inner.get("content"))
    return _message_text(data), list(cites.values())


class LLMClient:
    def __init__(self, settings: Settings | None = None, http: httpx.AsyncClient | None = None,
                 retry_delay: float = 2.0):
        self.s = settings or get_settings()
        self._http = http
        self._own_http = http is None
        self.retry_delay = retry_delay

    @property
    def http(self) -> httpx.AsyncClient:
        if self._http is None:
            self._http = httpx.AsyncClient(timeout=httpx.Timeout(240.0, connect=15.0))
        return self._http

    async def aclose(self) -> None:
        if self._own_http and self._http is not None:
            await self._http.aclose()
            self._http = None

    async def __aenter__(self) -> LLMClient:
        return self

    async def __aexit__(self, *exc: object) -> None:
        await self.aclose()

    async def _post(self, path: str, payload: dict[str, Any]) -> dict[str, Any]:
        if not self.s.openrouter_api_key:
            raise LLMError("OPENROUTER_API_KEY is not set (put it in aissist-server/.env)")
        url = self.s.openrouter_base_url.rstrip("/") + path
        headers = {
            "Authorization": f"Bearer {self.s.openrouter_api_key}",
            "X-Title": "aissist",
            "HTTP-Referer": "https://github.com/aissist",
        }
        last: str = ""
        for attempt in range(3):
            try:
                r = await self.http.post(url, json=payload, headers=headers)
            except httpx.TransportError as e:
                last = f"transport error: {e}"
                await asyncio.sleep(self.retry_delay * (attempt + 1))
                continue
            if r.status_code in (408, 429, 500, 502, 503, 504):
                last = f"HTTP {r.status_code}: {r.text[:300]}"
                await asyncio.sleep(self.retry_delay * (attempt + 1) * 2)
                continue
            if r.status_code >= 400:
                raise LLMError(f"OpenRouter HTTP {r.status_code}: {r.text[:500]}", status=r.status_code)
            try:
                data = r.json()
            except ValueError as e:
                raise LLMError(f"OpenRouter returned non-JSON: {r.text[:300]}") from e
            if data.get("error") and not (data.get("choices") or data.get("output")):
                err = data["error"]
                msg = err.get("message") if isinstance(err, dict) else str(err)
                code = err.get("code") if isinstance(err, dict) else None
                raise LLMError(f"OpenRouter error: {msg}", status=code if isinstance(code, int) else None)
            return data
        raise LLMError(f"OpenRouter request failed after retries ({last})")

    async def chat_json(self, *, system: str, user: str, schema: type[T], name: str,
                        model: str | None = None, max_tokens: int = 6000,
                        temperature: float | None = None) -> tuple[T, Usage]:
        model = model or self.s.aissist_model
        messages: list[dict[str, str]] = [
            {"role": "system", "content": system},
            {"role": "user", "content": user},
        ]
        usage = Usage()
        last_err: Exception | None = None
        for _ in range(2):
            payload: dict[str, Any] = {
                "model": model,
                "messages": messages,
                "max_tokens": max_tokens,
                "response_format": {
                    "type": "json_schema",
                    "json_schema": {"name": name, "strict": True, "schema": strict_schema(schema)},
                },
                "provider": {"require_parameters": True},
                "usage": {"include": True},
            }
            if temperature is not None:
                # Only when asked for: current Claude endpoints reject it, and with
                # require_parameters an unsupported parameter leaves no endpoint at all.
                payload["temperature"] = temperature
            try:
                data = await self._post("/chat/completions", payload)
            except LLMError as e:
                e.usage.add(usage)
                raise
            usage.add(Usage.from_response(data))
            content = _message_text(data)
            try:
                return schema.model_validate(parse_json_text(content)), usage
            except (ValueError, ValidationError) as e:
                last_err = e
                log.warning("invalid structured output from %s: %s", model, str(e)[:200])
                messages = [
                    *messages,
                    {"role": "assistant", "content": content or "(empty)"},
                    {"role": "user", "content": "That was not valid JSON for the required schema "
                     f"({str(e)[:300]}). Reply again with only the JSON object."},
                ]
        raise LLMError(f"invalid structured output after retry: {last_err}", usage=usage)

    async def chat_text(self, *, system: str, user: str, model: str | None = None,
                        max_tokens: int = 3000, temperature: float | None = None) -> tuple[str, Usage]:
        payload: dict[str, Any] = {
            "model": model or self.s.aissist_model,
            "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "max_tokens": max_tokens,
            "usage": {"include": True},
        }
        if temperature is not None:
            payload["temperature"] = temperature
        data = await self._post("/chat/completions", payload)
        return _message_text(data).strip(), Usage.from_response(data)

    async def web_search(self, *, prompt: str, instructions: str | None = None,
                         model: str | None = None, max_results: int | None = None,
                         engine: str | None = None, allowed_domains: list[str] | None = None,
                         max_output_tokens: int = 4000) -> SearchResult:
        model = model or self.s.aissist_search_model
        engine = engine or self.s.aissist_search_engine
        n = max_results or self.s.aissist_search_max_results
        params: dict[str, Any] = {"engine": engine, "max_results": n}
        if allowed_domains:
            params["allowed_domains"] = allowed_domains
        payload: dict[str, Any] = {
            "model": model,
            "input": prompt,
            "tools": [{"type": "openrouter:web_search", "parameters": params}],
            "max_output_tokens": max_output_tokens,
        }
        if instructions:
            payload["instructions"] = instructions
        try:
            data = await self._post("/responses", payload)
            text, cites = parse_responses_output(data)
            return SearchResult(text=text, citations=cites, usage=Usage.from_response(data))
        except LLMError as e:
            # 401/402 (auth, credits) won't be fixed by the fallback.
            if e.status in (401, 402):
                raise
            log.warning("web_search server tool failed (%s); falling back to legacy web plugin", e)
        plugin: dict[str, Any] = {"id": "web", "engine": engine, "max_results": n}
        if allowed_domains:
            plugin["include_domains"] = allowed_domains
        messages = [{"role": "user", "content": prompt}]
        if instructions:
            messages.insert(0, {"role": "system", "content": instructions})
        data = await self._post("/chat/completions", {
            "model": model, "messages": messages, "max_tokens": max_output_tokens,
            "plugins": [plugin], "usage": {"include": True},
        })
        text, cites = parse_chat_citations(data)
        return SearchResult(text=text, citations=cites, usage=Usage.from_response(data))

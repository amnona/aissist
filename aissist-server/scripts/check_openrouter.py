"""Check the OpenRouter setup with three cheap real calls (a few cents in total).

    conda activate aissist-server && python scripts/check_openrouter.py

1. strict JSON output on AISSIST_MODEL
2. the openrouter:web_search server tool on AISSIST_SEARCH_MODEL (prints the citation shape)
3. a full search → curate round trip, like the pipeline does
"""

from __future__ import annotations

import asyncio
import json
import sys
from datetime import date

from aissist.config import get_settings
from aissist.llm import LLMClient, LLMError
from aissist.schemas import CuratedList


async def main() -> int:
    s = get_settings()
    if not s.openrouter_api_key:
        print("Set OPENROUTER_API_KEY in aissist-server/.env first.")
        return 1
    ok = True
    async with LLMClient() as llm:
        print(f"1) strict JSON with {s.aissist_model} ...")
        try:
            out, u = await llm.chat_json(
                system="Return exactly one item about the candidate.",
                user='Candidates:\n{"id": "c1", "title": "Test concert", "url": "https://example.com/c"}',
                schema=CuratedList, name="curated_items")
            print(f"   OK: {out.items[0].title!r}  ${u.cost_usd:.5f}")
        except LLMError as e:
            ok = False
            print(f"   FAILED: {e}")

        print(f"2) web search with {s.aissist_search_model} (engine={s.aissist_search_engine}) ...")
        try:
            res = await llm.web_search(prompt=f"Today is {date.today():%d %B %Y}. Find two science news "
                                              "stories published today, with their URLs.", max_results=4)
            print(f"   OK: {len(res.citations)} citations, ${res.usage.cost_usd:.5f}")
            for c in res.citations[:4]:
                print(f"   - {c.title[:70]}  {c.url}")
            if not res.citations:
                ok = False
                print("   WARNING: no citations parsed. Raw text:\n" + res.text[:800])
        except LLMError as e:
            ok = False
            res = None
            print(f"   FAILED: {e}")

        if res and res.citations:
            print("3) curate the search results ...")
            cands = "\n".join(json.dumps({"id": f"c{i}", "title": c.title, "url": c.url})
                              for i, c in enumerate(res.citations, 1))
            try:
                out, u = await llm.chat_json(
                    system="Pick the single most interesting candidate. Copy its url exactly.",
                    user=f"Notes:\n{res.text[:3000]}\n\nCandidates:\n{cands}", schema=CuratedList,
                    name="curated_items")
                urls = {c.url for c in res.citations}
                for it in out.items:
                    print(f"   {it.title!r} url_in_citations={it.url in urls}")
            except LLMError as e:
                ok = False
                print(f"   FAILED: {e}")
    print("\nAll good." if ok else "\nSome checks failed: see above. Try another model via AISSIST_MODEL / AISSIST_SEARCH_MODEL.")
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))

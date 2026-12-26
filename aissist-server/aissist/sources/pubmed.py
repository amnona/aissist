"""PubMed via NCBI E-utilities (esearch + efetch)."""

from __future__ import annotations

import math
import xml.etree.ElementTree as ET
from typing import TYPE_CHECKING

from ..models import utcnow
from .base import USER_AGENT, Candidate, FetchContext, SourceResult, html_to_text

if TYPE_CHECKING:
    from ..models import Interest

EUTILS = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils"


def _text(el: ET.Element | None) -> str:
    return " ".join("".join(el.itertext()).split()) if el is not None else ""


def parse_efetch(xml_text: str) -> list[Candidate]:
    root = ET.fromstring(xml_text)
    out: list[Candidate] = []
    for art in root.iter("PubmedArticle"):
        pmid = art.findtext(".//MedlineCitation/PMID") or ""
        title = _text(art.find(".//ArticleTitle"))
        abstract = " ".join(_text(t) for t in art.findall(".//Abstract/AbstractText"))
        journal = art.findtext(".//Journal/Title") or art.findtext(".//MedlineJournalInfo/MedlineTA")
        authors = []
        for a in art.findall(".//AuthorList/Author"):
            last, init = a.findtext("LastName"), a.findtext("Initials")
            if last:
                authors.append(f"{last} {init or ''}".strip())
        author_str = ", ".join(authors[:6]) + (" et al." if len(authors) > 6 else "")
        y = art.findtext(".//PubDate/Year") or art.findtext(".//ArticleDate/Year")
        m = art.findtext(".//PubDate/Month") or art.findtext(".//ArticleDate/Month")
        summary = html_to_text(f"{author_str}. {abstract}" if author_str else abstract, 900)
        if not pmid or not title:
            continue
        out.append(Candidate(
            title=title,
            url=f"https://pubmed.ncbi.nlm.nih.gov/{pmid}/",
            summary=summary,
            published=" ".join(p for p in (m, y) if p) or None,
            source_name=journal or "PubMed",
        ))
    return out


async def fetch_pubmed(interest: Interest, ctx: FetchContext) -> SourceResult:
    cfg = interest.source_config or {}
    days = max(2, min(14, math.ceil((utcnow() - ctx.since).total_seconds() / 86400) + 1))
    params: dict[str, str | int] = {
        "db": "pubmed", "term": cfg["query"], "reldate": days, "datetype": "edat",
        "retmax": int(cfg.get("max_results", 40)), "retmode": "json", "sort": "pub_date",
    }
    if ctx.settings.pubmed_api_key:
        params["api_key"] = ctx.settings.pubmed_api_key
    headers = {"User-Agent": USER_AGENT}
    r = await ctx.http.get(f"{EUTILS}/esearch.fcgi", params=params, headers=headers, timeout=30)
    r.raise_for_status()
    ids = r.json().get("esearchresult", {}).get("idlist", [])
    if not ids:
        return SourceResult(candidates=[])
    fparams: dict[str, str] = {"db": "pubmed", "id": ",".join(ids), "retmode": "xml"}
    if ctx.settings.pubmed_api_key:
        fparams["api_key"] = ctx.settings.pubmed_api_key
    r2 = await ctx.http.get(f"{EUTILS}/efetch.fcgi", params=fparams, headers=headers, timeout=60)
    r2.raise_for_status()
    return SourceResult(candidates=parse_efetch(r2.text))

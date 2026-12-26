"""Settings, read from environment variables and aissist-server/.env."""

from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict

SERVER_DIR = Path(__file__).resolve().parent.parent


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=(SERVER_DIR / ".env", ".env"),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # OpenRouter
    openrouter_api_key: str = ""
    openrouter_base_url: str = "https://openrouter.ai/api/v1"
    # Curation (one call per interest per day) and the final ordering/headline pass.
    aissist_model: str = "anthropic/claude-haiku-5.5"
    # Model that drives the openrouter:web_search server tool.
    aissist_search_model: str = "anthropic/claude-haiku-5.5"
    # Model that condenses feedback into the taste profile (runs rarely).
    aissist_profile_model: str = "anthropic/claude-sonnet-5.6"
    # Web search engine for the server tool: auto | native | exa | firecrawl | parallel | perplexity
    aissist_search_engine: str = "exa"
    aissist_search_max_results: int = 8
    # Standing requests ("for concerts, add a video of the artist") can need one extra web search
    # per item. At most this many items per run get one; each costs roughly 1-2 cents.
    aissist_max_enrichments: int = 6
    aissist_enrich_max_results: int = 5

    # Storage / serving
    aissist_db: str = str(SERVER_DIR / "aissist.db")
    aissist_host: str = "127.0.0.1"
    aissist_port: int = 8000
    # URL the phone uses to reach the server (put in the setup QR code),
    # e.g. https://mymac.tailnet-name.ts.net
    aissist_public_url: str = "http://127.0.0.1:8000"

    # Behaviour
    aissist_enable_scheduler: bool = True
    aissist_tick_minutes: int = 5
    aissist_max_concurrency: int = 4
    aissist_max_candidates: int = 50
    aissist_manual_runs_per_day: int = 3
    aissist_profile_min_new_feedback: int = 10
    aissist_profile_refresh_hour: int = 2  # local hour after which the nightly profile refresh may run

    # Optional NCBI key (raises PubMed rate limits)
    pubmed_api_key: str = ""


@lru_cache
def get_settings() -> Settings:
    return Settings()

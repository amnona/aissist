"""Write the Android client's JSON test fixture from the server's own response models.

The Android unit test ApiModelsTest decodes this file, so a renamed or retyped field on the
server shows up as a failing client test. Re-run after changing schemas.py:

    conda activate aissist-server && python scripts/export_client_fixture.py
"""
import json
from datetime import date
from pathlib import Path

from aissist.schemas import DigestSummary, FeedbackState, InstructionOut, ItemLink, ItemOut, ItemsPage
from aissist.sources.weather import parse_forecast

SERVER = Path(__file__).resolve().parents[1]
OUT = SERVER.parent / "aissist-client-android/app/src/test/resources/server_sample.json"


def main() -> None:
    weather = parse_forecast(json.loads((SERVER / "tests/fixtures/openmeteo.json").read_text()), "Tel Aviv").today_json()
    gig = ItemOut(
        id="a" * 32, run_id=7, digest_date=date(2026, 12, 25), interest_id=3, interest_title="Live music",
        title="Klezmer night at Levontin 7", summary="A rare small-venue set.",
        why_relevant="You liked the last two klezmer gigs.", category="music", url="https://example.org/gig",
        source_name="example.org", image_url=None, event_start="2026-12-25T21:00:00+02:00", event_end=None,
        location="Levontin 7, Tel Aviv", relevance=0.86, urgency="today", rank=0,
        details_title="About the band", details="A trio from Jaffa playing old Bessarabian tunes.",
        links=[ItemLink(label="Live at Levontin 2025 (YouTube)", url="https://www.youtube.com/watch?v=abc123XYZ",
                        kind="video")],
        created_at="2026-12-25T04:31:00+00:00",
        feedback=FeedbackState(rating=1, comment="great", reason_chips=["More like this"], seen=True, opened=True,
                               dwell_ms=5300),
    )
    garden = gig.model_copy(update=dict(
        id="b" * 32, interest_id=None, interest_title=None, url=None, category="garden", event_start=None,
        location=None, urgency="fyi", rank=1, feedback=FeedbackState(), details_title=None, details=None, links=[],
    ))
    out = {
        "items_page": json.loads(ItemsPage(items=[gig, garden], next_since="2026-12-25T04:31:00+00:00").model_dump_json()),
        "instructions": [json.loads(InstructionOut(
            id=4, text="For music shows, add a YouTube video of the artist", interest_id=3, interest_title="Live music",
            source_item_id="a" * 32, enabled=True, created_at="2026-12-26T18:00:00+00:00").model_dump_json())],
        "digest_summary": json.loads(DigestSummary(date=date(2026, 12, 25), headline="Rare klezmer gig tonight",
                                                   weather=weather, n_items=2, status="done").model_dump_json()),
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(out, indent=2) + "\n")
    print(f"wrote {OUT}")


if __name__ == "__main__":
    main()

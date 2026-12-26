# aissist-server

Once a day, for each user, the server collects fresh material for every interest (RSS feeds, arXiv, PubMed, an Open-Meteo forecast, web search). An LLM on OpenRouter picks and describes the few items worth knowing about today, and the server stores them for the Android app. The app sends feedback back (👍/👎, reasons, what was read), and that feedback shapes later runs.

**Every item comes from real fetched material.** The LLM chooses among real candidates, and the server drops any item whose URL isn't one it fetched or that web search cited.

## Setup

```sh
cd aissist-server
conda env create -f environment.yml   # the aissist-server env, with the package installed in editable mode
conda activate aissist-server
cp .env.example .env                  # add OPENROUTER_API_KEY and AISSIST_PUBLIC_URL
python scripts/check_openrouter.py    # 3 cheap real calls to confirm the models work
pytest                                # offline tests
```

After pulling changes that add dependencies: `conda env update -f environment.yml --prune`. The commands below assume the env is active.

Create a user, give them interests, and try a run:

```sh
aissist user create amnon --tz Asia/Jerusalem             # prints the token and a QR code for the app
aissist interests import examples/interests.example.yaml --user amnon
aissist run --user amnon --dry-run --show-prompt          # fetch and print the prompts; no LLM calls, nothing saved
aissist run --user amnon                                  # real run: prints the items and the cost
aissist serve                                             # REST API and daily scheduler
```

Standing requests (the app's *Your requests* screen) can also be managed here:

```sh
aissist requests add "For seminars, include the abstract if available" --user amnon
aissist requests add "Add a YouTube video of the artist" --user amnon --interest 1   # one interest only
aissist requests list --user amnon
aissist requests remove 2 --user amnon
```

API docs: `http://127.0.0.1:8000/docs`.

## Reaching it from the phone (Tailscale)

The server binds to `127.0.0.1:8000`. Tailscale puts it on your tailnet over HTTPS:

```sh
tailscale serve --bg 8000          # → https://<machine>.<tailnet>.ts.net
```

Set `AISSIST_PUBLIC_URL` to that URL before running `aissist user create` (or `aissist user rotate-token`), so the QR code points the app at it. Install Tailscale on the phone, scan the QR code, and the app sets itself up. Building and installing the app: [aissist-client-android/README.md](../aissist-client-android/README.md).

## Running it permanently

- **macOS:** `sh deploy/install-launchd.sh` (LaunchAgent, restarts automatically, logs in `logs/`). If the Mac sleeps through the run time, the digest runs as soon as it wakes.
- **Raspberry Pi / Linux:** `deploy/aissist.service` (systemd).
- **Backups:** `deploy/backup.sh` from cron (SQLite online backup, keeps 14).

## How a daily run works (`aissist/pipeline.py`)

1. **Today-context:** date, location, a 3-day forecast with warnings (frost, heat, storms, heavy rain).
2. **Per interest, in parallel:** fetch candidates; drop anything this user was already shown; one curation call with strict JSON output. The prompt holds the bounded user context below plus the candidates.
3. **URL guard:** keep only items that match a real candidate; drop past events and weak picks.
4. **Editor pass:** order items across interests and write the one-line headline.
5. **Requested extras** (`enrich.py`): the user's standing requests ("for music shows, add a YouTube video of the artist", "for seminars, include the abstract") go into each curation prompt. Text that is already in the candidate goes straight into the item's `details`. When the request needs something that isn't there, the curation call returns a search query; the first `AISSIST_MAX_ENRICHMENTS` such items (in digest order) each get one web search plus a strict-JSON extraction. A link is kept only if its URL is one that search returned.
6. Add `og:image` thumbnails where missing.

| source_type | fetches | config |
|---|---|---|
| `web_search` | OpenRouter `openrouter:web_search` tool; its citations become the candidates | `query`, `domains`, `horizon_days` |
| `rss` | RSS/Atom entries since the last run | `urls` |
| `arxiv` | arXiv API, newest first | `query` or `categories` + `keywords` |
| `pubmed` | NCBI E-utilities, recent papers with abstracts | `query` |
| `weather_alerts` | Open-Meteo forecast; only notable weather becomes an item | — |
| `knowledge` | nothing; uses general knowledge plus date, season and weather (e.g. garden tasks) | — |

## The feedback loop (`context.py`, `profile.py`)

Each curation prompt gets a **bounded** context:

- **Taste profile.** About 450 words of markdown condensed from all feedback. It is rebuilt nightly by `AISSIST_PROFILE_MODEL` once ≥10 new feedback events have arrived, and every version is kept.
- The **last 25 rated items** for this interest. Items with written comments come first.
- **Reading behaviour** over the last 30 days: shown, seen, opened, clicked, liked, disliked.
- Titles that were **seen but never opened**, as a weak negative signal.
- Everything **shown in the last 14 days**, so nothing repeats.

So the context gets more informative over time without growing without limit. `aissist profile show --user X` prints the current profile, and the app shows it under "What aissist knows about me".

## Scheduler

Every 5 minutes, the server checks each user. If their local `daily_run_time` has passed and today has no scheduled run, a run starts. A failed run is retried up to 3 times, 30 minutes apart. The same rule handles a machine that slept, time-zone changes and edits to the run time. Users can also refresh manually (`POST /runs`, 3 per day).

## Costs

With `anthropic/claude-haiku-5.5`, a web search (Exa, 8 results) measured about $0.016, model tokens included. A curation call is about $0.001–0.002 per interest, plus one editor call per digest. For the example interests (3 web searches, 8 interests in all) that is about 6–7 cents per user per day, or roughly $2 a month. Most of it is web search: lowering `AISSIST_SEARCH_MAX_RESULTS` or using fewer web-search interests brings it down. Standing requests that need a lookup add one smaller search per matching item (5 results, roughly 1–2 cents each), capped by `AISSIST_MAX_ENRICHMENTS` (default 6) per run. `aissist run` prints the actual cost, and every Run row stores it.

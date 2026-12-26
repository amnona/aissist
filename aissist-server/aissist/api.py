"""REST API for the aissist app. All routes except /health need a Bearer token."""

from __future__ import annotations

import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import date, datetime
from typing import Any

import httpx
from fastapi import APIRouter, Depends, FastAPI, HTTPException, Query, Request, status
from sqlalchemy import func
from sqlmodel import Session, select

from . import __version__, db
from .auth import current_user
from .config import get_settings
from .context import new_feedback_count
from .db import get_session
from .models import (
    Feedback,
    FeedbackEvent,
    Instruction,
    Interest,
    Item,
    Run,
    TasteProfileVersion,
    User,
    as_utc,
    iso,
    utcnow,
)
from .pipeline import local_today, preview_interest, run_digest
from .profile import refresh_profile
from .scheduler import Scheduler
from .schemas import (
    CandidateOut,
    DigestOut,
    DigestSummary,
    FeedbackBatch,
    FeedbackIn,
    FeedbackResult,
    FeedbackState,
    GeocodeResult,
    InstructionIn,
    InstructionOut,
    InstructionPatch,
    InterestIn,
    InterestOut,
    InterestPatch,
    ItemLink,
    ItemOut,
    ItemsPage,
    PreviewOut,
    RunOut,
    TasteProfileOut,
    UserOut,
    UserPatch,
    validate_source_config,
)
from .sources.base import USER_AGENT
from .sources.weather import geocode

log = logging.getLogger(__name__)


def _min_dt(a: datetime | None, b: datetime) -> datetime:
    a = as_utc(a)
    return b if a is None or b < a else a


# ---------------------------------------------------------------- converters


def user_out(u: User) -> UserOut:
    assert u.id is not None
    return UserOut(id=u.id, name=u.name, timezone=u.timezone, location_name=u.location_name, lat=u.lat,
                   lon=u.lon, language=u.language, daily_run_time=u.daily_run_time, about=u.about)


def interest_out(i: Interest) -> InterestOut:
    assert i.id is not None
    return InterestOut(id=i.id, title=i.title, description=i.description, source_type=i.source_type,
                       source_config=i.source_config or {}, max_items=i.max_items, enabled=i.enabled,
                       position=i.position)


def feedback_state(fb: Feedback | None) -> FeedbackState:
    if fb is None:
        return FeedbackState()
    return FeedbackState(rating=fb.rating, comment=fb.comment, reason_chips=list(fb.reason_chips or []),
                         seen=fb.first_seen_at is not None, opened=fb.opened_at is not None,
                         link_clicked=fb.link_clicked_at is not None, dismissed=fb.dismissed_at is not None,
                         dwell_ms=fb.dwell_ms)


def item_outs(s: Session, items: list[Item]) -> list[ItemOut]:
    if not items:
        return []
    ids = [i.id for i in items]
    fbs = {f.item_id: f for f in s.exec(select(Feedback).where(Feedback.item_id.in_(ids))).all()}  # type: ignore[attr-defined]
    interest_ids = {i.interest_id for i in items if i.interest_id is not None}
    titles = {i.id: i.title for i in s.exec(select(Interest).where(Interest.id.in_(interest_ids))).all()}  # type: ignore[union-attr]
    return [
        ItemOut(id=i.id, run_id=i.run_id, digest_date=i.digest_date, interest_id=i.interest_id,
                interest_title=titles.get(i.interest_id), title=i.title, summary=i.summary,
                why_relevant=i.why_relevant, category=i.category, url=i.url, source_name=i.source_name,
                image_url=i.image_url, event_start=i.event_start, event_end=i.event_end, location=i.location,
                details_title=i.details_title, details=i.details, links=item_links(i.links),
                relevance=i.relevance, urgency=i.urgency, rank=i.rank, created_at=iso(i.created_at) or "",
                feedback=feedback_state(fbs.get(i.id)))
        for i in items
    ]


def item_links(raw: list | None) -> list[ItemLink]:
    out: list[ItemLink] = []
    for d in raw or []:
        try:
            out.append(ItemLink.model_validate(d))
        except ValueError:
            continue  # a malformed stored link must not break the whole digest
    return out


def run_out(r: Run) -> RunOut:
    assert r.id is not None
    return RunOut(id=r.id, digest_date=r.digest_date, trigger=r.trigger, status=r.status,
                  started_at=iso(r.started_at) or "", finished_at=iso(r.finished_at), error=r.error,
                  headline=r.headline, n_items=r.n_items, cost_usd=r.cost_usd)


def digest_summaries(s: Session, user_id: int, limit: int) -> list[DigestSummary]:
    runs = s.exec(select(Run).where(Run.user_id == user_id)
                  .order_by(Run.digest_date.desc(), Run.started_at.desc())).all()  # type: ignore[attr-defined]
    counts = dict(s.exec(select(Item.digest_date, func.count()).where(Item.user_id == user_id)
                         .group_by(Item.digest_date)).all())
    by_date: dict[date, list[Run]] = {}
    for r in runs:
        by_date.setdefault(r.digest_date, []).append(r)
    out: list[DigestSummary] = []
    for d, rs in list(by_date.items())[:limit]:
        done = [r for r in rs if r.status == "done"]
        best = next((r for r in done if r.n_items > 0), done[0] if done else None)
        weather = next((r.weather for r in rs if r.weather), None)
        out.append(DigestSummary(date=d, headline=best.headline if best else None, weather=weather,
                                 n_items=int(counts.get(d, 0)), status=rs[0].status))
    return out


def apply_feedback(s: Session, user: User, fin: FeedbackIn, seen_event_ids: set[str]) -> bool:
    item = s.get(Item, fin.item_id)
    if item is None or item.user_id != user.id:
        return False
    fb = s.exec(select(Feedback).where(Feedback.item_id == item.id)).first()
    if fb is None:
        assert user.id is not None
        fb = Feedback(item_id=item.id, user_id=user.id)
    if fin.rating is not None or fin.comment is not None or fin.reason_chips is not None:
        state_at = as_utc(fin.state_at) or utcnow()
        if fb.state_at is None or state_at >= as_utc(fb.state_at):
            if fin.rating is not None:
                fb.rating = fin.rating
            if fin.comment is not None:
                fb.comment = fin.comment.strip() or None
            if fin.reason_chips is not None:
                fb.reason_chips = list(dict.fromkeys(c.strip() for c in fin.reason_chips if c.strip()))[:12]
            fb.state_at = state_at
    for ev in fin.events:
        if ev.id in seen_event_ids or s.get(FeedbackEvent, ev.id) is not None:
            continue  # already applied: uploads are idempotent
        seen_event_ids.add(ev.id)
        at = as_utc(ev.at)
        assert at is not None
        assert user.id is not None
        s.add(FeedbackEvent(id=ev.id, item_id=item.id, user_id=user.id, type=ev.type, at=at, dwell_ms=ev.dwell_ms))
        if ev.type == "seen":
            fb.first_seen_at = _min_dt(fb.first_seen_at, at)
        elif ev.type == "opened":
            fb.opened_at = _min_dt(fb.opened_at, at)
            fb.first_seen_at = _min_dt(fb.first_seen_at, at)
            fb.open_count += 1
        elif ev.type == "link_clicked":
            fb.link_clicked_at = _min_dt(fb.link_clicked_at, at)
        elif ev.type == "dismissed":
            fb.dismissed_at = _min_dt(fb.dismissed_at, at)
        fb.dwell_ms += ev.dwell_ms or 0
    fb.updated_at = utcnow()
    s.add(fb)
    return True


# ---------------------------------------------------------------- routes

router = APIRouter(prefix="/api/v1")


@router.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok", "version": __version__}


@router.get("/me", response_model=UserOut)
def get_me(user: User = Depends(current_user)) -> UserOut:
    return user_out(user)


@router.patch("/me", response_model=UserOut)
def patch_me(patch: UserPatch, user: User = Depends(current_user), s: Session = Depends(get_session)) -> UserOut:
    for k, v in patch.model_dump(exclude_unset=True).items():
        setattr(user, k, v)
    s.add(user)
    s.commit()
    s.refresh(user)
    return user_out(user)


@router.get("/geocode", response_model=list[GeocodeResult])
async def get_geocode(request: Request, q: str = Query(min_length=2, max_length=100),
                      user: User = Depends(current_user)) -> list[GeocodeResult]:
    try:
        rows = await geocode(request.app.state.http, q)
    except httpx.HTTPError as e:
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, f"geocoding failed: {e}") from e
    return [GeocodeResult(**r) for r in rows if r.get("lat") is not None]


@router.get("/interests", response_model=list[InterestOut])
def list_interests(user: User = Depends(current_user), s: Session = Depends(get_session)) -> list[InterestOut]:
    rows = s.exec(select(Interest).where(Interest.user_id == user.id).order_by(Interest.position, Interest.id)).all()
    return [interest_out(i) for i in rows]


def _owned_interest(s: Session, user: User, interest_id: int) -> Interest:
    i = s.get(Interest, interest_id)
    if i is None or i.user_id != user.id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "interest not found")
    return i


@router.post("/interests", response_model=InterestOut, status_code=status.HTTP_201_CREATED)
def create_interest(body: InterestIn, user: User = Depends(current_user),
                    s: Session = Depends(get_session)) -> InterestOut:
    try:
        cfg = validate_source_config(body.source_type, body.source_config)
    except ValueError as e:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, str(e)) from e
    position = body.position
    if position is None:
        position = int(s.exec(select(func.coalesce(func.max(Interest.position), -1) + 1)
                              .where(Interest.user_id == user.id)).one())
    assert user.id is not None
    i = Interest(user_id=user.id, title=body.title.strip(), description=body.description.strip(),
                 source_type=body.source_type, source_config=cfg, max_items=body.max_items,
                 enabled=body.enabled, position=position)
    s.add(i)
    s.commit()
    s.refresh(i)
    return interest_out(i)


@router.patch("/interests/{interest_id}", response_model=InterestOut)
def patch_interest(interest_id: int, body: InterestPatch, user: User = Depends(current_user),
                   s: Session = Depends(get_session)) -> InterestOut:
    i = _owned_interest(s, user, interest_id)
    data = body.model_dump(exclude_unset=True)
    source_type = data.get("source_type", i.source_type)
    if "source_type" in data or "source_config" in data:
        try:
            data["source_config"] = validate_source_config(source_type, data.get("source_config", i.source_config))
        except ValueError as e:
            raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, str(e)) from e
    for k, v in data.items():
        setattr(i, k, v.strip() if isinstance(v, str) and k in ("title", "description") else v)
    i.updated_at = utcnow()
    s.add(i)
    s.commit()
    s.refresh(i)
    return interest_out(i)


@router.delete("/interests/{interest_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_interest(interest_id: int, user: User = Depends(current_user), s: Session = Depends(get_session)) -> None:
    i = _owned_interest(s, user, interest_id)
    # Keep past items and their feedback (they still teach the profile); just detach them.
    for item in s.exec(select(Item).where(Item.interest_id == i.id)).all():
        item.interest_id = None
        s.add(item)
    # Requests limited to this interest go with it (detaching would make them apply everywhere).
    for ins in s.exec(select(Instruction).where(Instruction.interest_id == i.id)).all():
        s.delete(ins)
    s.delete(i)
    s.commit()


@router.post("/interests/{interest_id}/preview", response_model=PreviewOut)
async def preview(interest_id: int, user: User = Depends(current_user),
                  s: Session = Depends(get_session)) -> PreviewOut:
    _owned_interest(s, user, interest_id)
    assert user.id is not None
    try:
        cands, items, note = await preview_interest(user.id, interest_id)
    except ValueError as e:
        raise HTTPException(status.HTTP_404_NOT_FOUND, str(e)) from e
    return PreviewOut(
        candidates=[CandidateOut(id=c.id, title=c.title, url=c.url, published=c.published,
                                 source_name=c.source_name) for c in cands],
        items=[{k: v for k, v in it.items() if k not in ("dedupe_key", "enrich_query")} for it in items],
        note=note,
    )


@router.get("/digests", response_model=list[DigestSummary])
def list_digests(limit: int = Query(30, ge=1, le=365), user: User = Depends(current_user),
                 s: Session = Depends(get_session)) -> list[DigestSummary]:
    assert user.id is not None
    return digest_summaries(s, user.id, limit)


@router.get("/digest", response_model=DigestOut)
def get_digest(date_: date | None = Query(None, alias="date"), user: User = Depends(current_user),
               s: Session = Depends(get_session)) -> DigestOut:
    assert user.id is not None
    summaries = digest_summaries(s, user.id, 365)
    if date_ is None:
        pick = next((d for d in summaries if d.n_items > 0 or d.status == "running"), None) or (
            summaries[0] if summaries else None)
        if pick is None:
            return DigestOut(date=local_today(user), headline=None, weather=None, n_items=0,
                             status="none", items=[])
    else:
        pick = next((d for d in summaries if d.date == date_), None) or DigestSummary(
            date=date_, headline=None, weather=None, n_items=0, status="none")
    items = s.exec(select(Item).where(Item.user_id == user.id, Item.digest_date == pick.date)
                   .order_by(Item.run_id.desc(), Item.rank)).all()  # type: ignore[attr-defined]
    return DigestOut(**pick.model_dump(), items=item_outs(s, list(items)))


@router.get("/items", response_model=ItemsPage)
def list_items(since: datetime | None = None, limit: int = Query(200, ge=1, le=500),
               user: User = Depends(current_user), s: Session = Depends(get_session)) -> ItemsPage:
    q = select(Item).where(Item.user_id == user.id)
    if since is not None:
        q = q.where(Item.created_at > as_utc(since))
    items = list(s.exec(q.order_by(Item.created_at, Item.id).limit(limit)).all())
    next_since = iso(items[-1].created_at) if items else iso(since)
    return ItemsPage(items=item_outs(s, items), next_since=next_since)


@router.post("/feedback", response_model=FeedbackResult)
def post_feedback(batch: FeedbackBatch, user: User = Depends(current_user),
                  s: Session = Depends(get_session)) -> FeedbackResult:
    unknown: list[str] = []
    accepted = 0
    seen_ids: set[str] = set()
    for fin in batch.items:
        if apply_feedback(s, user, fin, seen_ids):
            accepted += 1
        else:
            unknown.append(fin.item_id)
    s.commit()
    return FeedbackResult(accepted=accepted, unknown_item_ids=unknown)


@router.get("/runs/latest", response_model=RunOut | None)
def latest_run(user: User = Depends(current_user), s: Session = Depends(get_session)) -> RunOut | None:
    r = s.exec(select(Run).where(Run.user_id == user.id).order_by(Run.started_at.desc())).first()  # type: ignore[attr-defined]
    return run_out(r) if r else None


@router.post("/runs", status_code=status.HTTP_202_ACCEPTED)
async def start_run(request: Request, user: User = Depends(current_user), s: Session = Depends(get_session)) -> dict[str, Any]:
    assert user.id is not None
    today = local_today(user)
    runs = s.exec(select(Run).where(Run.user_id == user.id, Run.digest_date == today)).all()
    if any(r.status == "running" for r in runs):
        raise HTTPException(status.HTTP_409_CONFLICT, "a run is already in progress")
    if sum(r.trigger == "manual" for r in runs) >= get_settings().aissist_manual_runs_per_day:
        raise HTTPException(status.HTTP_429_TOO_MANY_REQUESTS, "daily manual refresh limit reached")
    request.app.state.scheduler.spawn(run_digest(user.id, "manual"), f"manual-{user.id}")
    return {"status": "started"}


def instruction_out(ins: Instruction, titles: dict[int, str]) -> InstructionOut:
    assert ins.id is not None
    return InstructionOut(id=ins.id, text=ins.text, interest_id=ins.interest_id,
                          interest_title=titles.get(ins.interest_id) if ins.interest_id is not None else None,
                          source_item_id=ins.source_item_id, enabled=ins.enabled,
                          created_at=iso(ins.created_at) or "")


def _interest_titles(s: Session, user: User) -> dict[int, str]:
    rows = s.exec(select(Interest).where(Interest.user_id == user.id)).all()
    return {i.id: i.title for i in rows if i.id is not None}


@router.get("/instructions", response_model=list[InstructionOut])
def list_instructions(user: User = Depends(current_user), s: Session = Depends(get_session)) -> list[InstructionOut]:
    rows = s.exec(select(Instruction).where(Instruction.user_id == user.id)
                  .order_by(Instruction.created_at.desc())).all()  # type: ignore[attr-defined]
    titles = _interest_titles(s, user)
    return [instruction_out(r, titles) for r in rows]


@router.post("/instructions", response_model=InstructionOut, status_code=status.HTTP_201_CREATED)
def create_instruction(body: InstructionIn, user: User = Depends(current_user),
                       s: Session = Depends(get_session)) -> InstructionOut:
    if body.interest_id is not None:
        _owned_interest(s, user, body.interest_id)
    if body.source_item_id is not None:
        item = s.get(Item, body.source_item_id)
        if item is None or item.user_id != user.id:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "item not found")
    assert user.id is not None
    ins = Instruction(user_id=user.id, text=body.text.strip(), interest_id=body.interest_id,
                      source_item_id=body.source_item_id)
    s.add(ins)
    s.commit()
    s.refresh(ins)
    return instruction_out(ins, _interest_titles(s, user))


def _owned_instruction(s: Session, user: User, instruction_id: int) -> Instruction:
    ins = s.get(Instruction, instruction_id)
    if ins is None or ins.user_id != user.id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "request not found")
    return ins


@router.patch("/instructions/{instruction_id}", response_model=InstructionOut)
def patch_instruction(instruction_id: int, body: InstructionPatch, user: User = Depends(current_user),
                      s: Session = Depends(get_session)) -> InstructionOut:
    ins = _owned_instruction(s, user, instruction_id)
    data = body.model_dump(exclude_unset=True)
    if data.get("interest_id") is not None:
        _owned_interest(s, user, data["interest_id"])
    for k, v in data.items():
        if k == "enabled" and v is None:
            continue
        setattr(ins, k, v.strip() if isinstance(v, str) else v)
    ins.updated_at = utcnow()
    s.add(ins)
    s.commit()
    s.refresh(ins)
    return instruction_out(ins, _interest_titles(s, user))


@router.delete("/instructions/{instruction_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_instruction(instruction_id: int, user: User = Depends(current_user),
                       s: Session = Depends(get_session)) -> None:
    s.delete(_owned_instruction(s, user, instruction_id))
    s.commit()


@router.get("/taste-profile", response_model=TasteProfileOut)
def taste_profile(user: User = Depends(current_user), s: Session = Depends(get_session)) -> TasteProfileOut:
    versions = s.exec(select(func.count()).select_from(TasteProfileVersion)
                      .where(TasteProfileVersion.user_id == user.id)).one()
    return TasteProfileOut(text=user.taste_profile, updated_at=iso(user.taste_profile_updated_at),
                           new_feedback_since_update=new_feedback_count(s, user), versions=int(versions))


@router.post("/taste-profile/refresh", status_code=status.HTTP_202_ACCEPTED)
async def refresh_taste_profile(request: Request, user: User = Depends(current_user)) -> dict[str, str]:
    assert user.id is not None
    request.app.state.scheduler.spawn(refresh_profile(user.id, force=True), f"profile-{user.id}")
    return {"status": "started"}


# ---------------------------------------------------------------- app


def create_app(*, enable_scheduler: bool | None = None) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        db.get_engine()
        app.state.http = httpx.AsyncClient(timeout=20, headers={"User-Agent": USER_AGENT})
        app.state.scheduler = Scheduler()
        run_sched = get_settings().aissist_enable_scheduler if enable_scheduler is None else enable_scheduler
        if run_sched:
            app.state.scheduler.start()
        try:
            yield
        finally:
            await app.state.scheduler.stop()
            await app.state.http.aclose()

    app = FastAPI(title="aissist", version=__version__, lifespan=lifespan)
    app.include_router(router)
    return app


app = create_app()

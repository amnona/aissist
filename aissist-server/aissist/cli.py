"""`aissist` admin CLI: users, interests, manual runs, taste profiles, serving."""

from __future__ import annotations

import asyncio
import logging
from pathlib import Path
from urllib.parse import urlencode

import typer
import yaml
from sqlmodel import select

from . import db
from .auth import hash_token, new_token
from .config import get_settings
from .models import Instruction, Interest, Run, User, iso
from .schemas import InterestIn, UserPatch, validate_source_config

app = typer.Typer(help="aissist server administration", no_args_is_help=True)
user_app = typer.Typer(help="Manage users", no_args_is_help=True)
interests_app = typer.Typer(help="Manage a user's interests", no_args_is_help=True)
profile_app = typer.Typer(help="Taste profiles", no_args_is_help=True)
requests_app = typer.Typer(help="Standing requests (extras to add to items)", no_args_is_help=True)
app.add_typer(user_app, name="user")
app.add_typer(interests_app, name="interests")
app.add_typer(profile_app, name="profile")
app.add_typer(requests_app, name="requests")


def _logging(verbose: bool = False) -> None:
    logging.basicConfig(level=logging.DEBUG if verbose else logging.INFO,
                        format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)


def _get_user(name: str) -> User:
    with db.session() as s:
        u = s.exec(select(User).where(User.name == name)).first()
    if u is None:
        typer.secho(f"no user named {name!r}", fg="red", err=True)
        raise typer.Exit(1)
    return u


def _print_setup(token: str) -> None:
    url = get_settings().aissist_public_url
    link = "aissist://setup?" + urlencode({"url": url, "token": token})
    typer.secho("\nToken (shown only once):", bold=True)
    typer.echo(f"  {token}")
    typer.secho("\nSetup link for the app:", bold=True)
    typer.echo(f"  {link}")
    try:
        import qrcode

        qr = qrcode.QRCode(border=1)
        qr.add_data(link)
        qr.make(fit=True)
        typer.echo("\nScan with the phone camera (opens the aissist app):")
        qr.print_ascii(invert=True)
    except Exception as e:  # noqa: BLE001
        typer.echo(f"(could not render QR code: {e})")
    if "127.0.0.1" in url or "localhost" in url:
        typer.secho("Note: AISSIST_PUBLIC_URL is local-only; set it to your Tailscale URL so the phone can connect.",
                    fg="yellow")


@user_app.command("create")
def user_create(
    name: str,
    tz: str = typer.Option("UTC", help="IANA time zone, e.g. Asia/Jerusalem"),
    lat: float | None = typer.Option(None),
    lon: float | None = typer.Option(None),
    location: str | None = typer.Option(None, help="Display name, e.g. 'Tel Aviv, Israel'"),
    language: str = typer.Option("English"),
    run_time: str = typer.Option("06:30", help="Daily run time HH:MM, local"),
    about: str = typer.Option("", help="A few sentences about the user"),
) -> None:
    """Create a user and print their token and setup QR code."""
    UserPatch(timezone=tz, daily_run_time=run_time, lat=lat, lon=lon)  # validates
    token = new_token()
    with db.session() as s:
        if s.exec(select(User).where(User.name == name)).first():
            typer.secho(f"user {name!r} already exists", fg="red", err=True)
            raise typer.Exit(1)
        s.add(User(name=name, token_hash=hash_token(token), timezone=tz, lat=lat, lon=lon,
                   location_name=location, language=language, daily_run_time=run_time, about=about))
        s.commit()
    typer.secho(f"Created user {name}.", fg="green")
    _print_setup(token)


@user_app.command("list")
def user_list() -> None:
    with db.session() as s:
        for u in s.exec(select(User)).all():
            n = len(s.exec(select(Interest).where(Interest.user_id == u.id)).all())
            last = s.exec(select(Run).where(Run.user_id == u.id).order_by(Run.started_at.desc())).first()  # type: ignore[attr-defined]
            last_s = f"last run {last.digest_date} {last.status} ({last.n_items} items)" if last else "no runs"
            typer.echo(f"{u.id:3d}  {u.name:15s} {u.timezone:20s} run {u.daily_run_time}  "
                       f"{n} interests  {last_s}")


@user_app.command("rotate-token")
def user_rotate_token(name: str) -> None:
    """Issue a new token (the old one stops working)."""
    u = _get_user(name)
    token = new_token()
    with db.session() as s:
        u = s.get(User, u.id)
        assert u is not None
        u.token_hash = hash_token(token)
        s.add(u)
        s.commit()
    _print_setup(token)


@interests_app.command("import")
def interests_import(path: Path, user: str = typer.Option(..., "--user"),
                     replace: bool = typer.Option(False, help="Delete the user's existing interests first")) -> None:
    """Import interests from a YAML file (a list, or a mapping with an `interests` list)."""
    u = _get_user(user)
    data = yaml.safe_load(path.read_text())
    rows = data.get("interests", []) if isinstance(data, dict) else data
    profile = data.get("user", {}) if isinstance(data, dict) else {}
    with db.session() as s:
        if replace:
            for i in s.exec(select(Interest).where(Interest.user_id == u.id)).all():
                s.delete(i)
        start = len(s.exec(select(Interest).where(Interest.user_id == u.id)).all())
        for n, row in enumerate(rows):
            body = InterestIn(**row)
            cfg = validate_source_config(body.source_type, body.source_config)
            s.add(Interest(user_id=u.id, title=body.title, description=body.description,
                           source_type=body.source_type, source_config=cfg, max_items=body.max_items,
                           enabled=body.enabled, position=start + n if body.position is None else body.position))
        if profile:
            patch = UserPatch(**profile).model_dump(exclude_unset=True)
            dbu = s.get(User, u.id)
            assert dbu is not None
            for k, v in patch.items():
                setattr(dbu, k, v)
            s.add(dbu)
        s.commit()
    typer.secho(f"Imported {len(rows)} interests for {user}.", fg="green")


@interests_app.command("list")
def interests_list(user: str = typer.Option(..., "--user")) -> None:
    u = _get_user(user)
    with db.session() as s:
        for i in s.exec(select(Interest).where(Interest.user_id == u.id).order_by(Interest.position)).all():
            flag = "" if i.enabled else " (disabled)"
            typer.echo(f"{i.id:3d}  [{i.source_type:14s}] {i.title}{flag}  max={i.max_items}  {i.source_config}")


@requests_app.command("list")
def requests_list(user: str = typer.Option(..., "--user")) -> None:
    u = _get_user(user)
    with db.session() as s:
        titles = {i.id: i.title for i in s.exec(select(Interest).where(Interest.user_id == u.id)).all()}
        rows = s.exec(select(Instruction).where(Instruction.user_id == u.id).order_by(Instruction.id)).all()
    if not rows:
        typer.echo("(no standing requests)")
    for r in rows:
        scope = titles.get(r.interest_id, "?") if r.interest_id is not None else "all interests"
        typer.echo(f"{r.id:>3}  {'on ' if r.enabled else 'off'}  [{scope}]  {r.text}")


@requests_app.command("add")
def requests_add(text: str, user: str = typer.Option(..., "--user"),
                 interest: int | None = typer.Option(None, "--interest", help="limit to this interest id")) -> None:
    u = _get_user(user)
    assert u.id is not None
    with db.session() as s:
        if interest is not None:
            i = s.get(Interest, interest)
            if i is None or i.user_id != u.id:
                typer.secho(f"no interest {interest} for {user}", fg="red", err=True)
                raise typer.Exit(1)
        r = Instruction(user_id=u.id, text=text.strip(), interest_id=interest)
        s.add(r)
        s.commit()
        s.refresh(r)
    typer.echo(f"added request {r.id}")


@requests_app.command("remove")
def requests_remove(request_id: int, user: str = typer.Option(..., "--user")) -> None:
    u = _get_user(user)
    with db.session() as s:
        r = s.get(Instruction, request_id)
        if r is None or r.user_id != u.id:
            typer.secho(f"no request {request_id} for {user}", fg="red", err=True)
            raise typer.Exit(1)
        s.delete(r)
        s.commit()
    typer.echo(f"removed request {request_id}")


@app.command("run")
def run(user: str = typer.Option(..., "--user"),
        dry_run: bool = typer.Option(False, help="Fetch and build prompts, but call no LLM and save nothing"),
        show_prompt: bool = typer.Option(False, help="Print the assembled prompts"),
        interest: list[int] = typer.Option(None, help="Only these interest ids"),
        verbose: bool = typer.Option(False, "-v")) -> None:
    """Run the daily digest for a user now."""
    _logging(verbose)
    from .pipeline import run_digest

    u = _get_user(user)
    assert u.id is not None
    printer = typer.echo if (show_prompt or dry_run) else None
    r = asyncio.run(run_digest(u.id, "cli", dry_run=dry_run, show_prompt=printer, interest_ids=interest or None))
    if r is None:
        if not dry_run:
            typer.echo("A run for this user is already in progress.")
        return
    typer.secho(f"\nRun {r.id}: {r.status}, {r.n_items} items, ${r.cost_usd:.4f} "
                f"({r.prompt_tokens} in / {r.completion_tokens} out tokens)", bold=True)
    typer.echo(f"Headline: {r.headline}")
    if r.error:
        typer.secho(f"Problems:\n{r.error}", fg="yellow")
    from .models import Item

    with db.session() as s:
        for it in s.exec(select(Item).where(Item.run_id == r.id).order_by(Item.rank)).all():
            typer.echo(f"\n[{it.category}/{it.urgency} {it.relevance:.2f}] {it.title}\n  {it.summary}\n"
                       f"  → {it.why_relevant}\n  {it.url or ''}")


@profile_app.command("refresh")
def profile_refresh(user: str = typer.Option(..., "--user"),
                    force: bool = typer.Option(False, help="Refresh even with little new feedback")) -> None:
    _logging()
    from .profile import refresh_profile

    u = _get_user(user)
    assert u.id is not None
    text = asyncio.run(refresh_profile(u.id, force=force))
    typer.echo(text or "Not enough new feedback; profile unchanged (use --force).")


@profile_app.command("show")
def profile_show(user: str = typer.Option(..., "--user")) -> None:
    u = _get_user(user)
    typer.echo(f"Updated: {iso(u.taste_profile_updated_at) or 'never'}\n")
    typer.echo(u.taste_profile or "(empty)")


@app.command("serve")
def serve(host: str | None = None, port: int | None = None,
          scheduler: bool = typer.Option(True, help="Run the daily scheduler in this process")) -> None:
    """Run the REST server (and the scheduler)."""
    import os

    import uvicorn

    _logging()
    s = get_settings()
    if not scheduler:
        os.environ["AISSIST_ENABLE_SCHEDULER"] = "false"
        get_settings.cache_clear()
    uvicorn.run("aissist.api:app", host=host or s.aissist_host, port=port or s.aissist_port,
                proxy_headers=True, log_config=None)


if __name__ == "__main__":
    app()

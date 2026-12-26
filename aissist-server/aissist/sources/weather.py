"""Open-Meteo forecast: today-context for every run, plus the weather_alerts source."""

from __future__ import annotations

from dataclasses import asdict, dataclass, field
from typing import TYPE_CHECKING, Any

import httpx

from .base import USER_AGENT, Candidate, FetchContext, SourceResult

if TYPE_CHECKING:
    from ..models import Interest

FORECAST_API = "https://api.open-meteo.com/v1/forecast"
GEOCODE_API = "https://geocoding-api.open-meteo.com/v1/search"

WMO: dict[int, tuple[str, str]] = {  # code -> (description, icon key for the app)
    0: ("clear sky", "clear"), 1: ("mainly clear", "clear"), 2: ("partly cloudy", "partly_cloudy"),
    3: ("overcast", "cloudy"), 45: ("fog", "fog"), 48: ("freezing fog", "fog"),
    51: ("light drizzle", "drizzle"), 53: ("drizzle", "drizzle"), 55: ("dense drizzle", "drizzle"),
    56: ("freezing drizzle", "drizzle"), 57: ("freezing drizzle", "drizzle"),
    61: ("light rain", "rain"), 63: ("rain", "rain"), 65: ("heavy rain", "rain"),
    66: ("freezing rain", "rain"), 67: ("heavy freezing rain", "rain"),
    71: ("light snow", "snow"), 73: ("snow", "snow"), 75: ("heavy snow", "snow"), 77: ("snow grains", "snow"),
    80: ("light showers", "rain"), 81: ("showers", "rain"), 82: ("violent showers", "rain"),
    85: ("snow showers", "snow"), 86: ("heavy snow showers", "snow"),
    95: ("thunderstorm", "storm"), 96: ("thunderstorm with hail", "storm"), 99: ("severe thunderstorm with hail", "storm"),
}


@dataclass
class WeatherDay:
    date: str
    code: int
    description: str
    icon: str
    tmax: float | None
    tmin: float | None
    precip_mm: float | None
    precip_prob: int | None
    gust_kmh: float | None
    uv: float | None
    sunrise: str | None = None
    sunset: str | None = None
    flags: list[str] = field(default_factory=list)

    def line(self) -> str:
        bits = [f"{self.date}: {self.description}"]
        if self.tmin is not None and self.tmax is not None:
            bits.append(f"{self.tmin:.0f}–{self.tmax:.0f}°C")
        if self.precip_mm:
            bits.append(f"rain {self.precip_mm:.1f} mm ({self.precip_prob or 0}%)")
        if self.gust_kmh:
            bits.append(f"gusts {self.gust_kmh:.0f} km/h")
        if self.uv is not None:
            bits.append(f"UV {self.uv:.0f}")
        s = ", ".join(bits)
        if self.flags:
            s += "  ⚠ " + "; ".join(self.flags)
        return s


def compute_flags(d: WeatherDay) -> list[str]:
    flags = []
    if d.tmin is not None and d.tmin <= 2:
        flags.append(f"frost risk (min {d.tmin:.0f}°C)")
    if d.tmax is not None and d.tmax >= 35:
        flags.append(f"heat (max {d.tmax:.0f}°C)")
    if d.precip_mm is not None and d.precip_mm >= 20:
        flags.append(f"heavy rain ({d.precip_mm:.0f} mm)")
    if d.gust_kmh is not None and d.gust_kmh >= 60:
        flags.append(f"strong wind gusts ({d.gust_kmh:.0f} km/h)")
    if d.code >= 95:
        flags.append("thunderstorms")
    if d.code in (71, 73, 75, 77, 85, 86):
        flags.append("snow")
    if d.code in (56, 57, 66, 67, 48):
        flags.append("ice")
    if d.uv is not None and d.uv >= 9:
        flags.append(f"very high UV ({d.uv:.0f})")
    return flags


@dataclass
class WeatherInfo:
    location: str
    days: list[WeatherDay]

    def summary_text(self) -> str:
        return f"Forecast for {self.location}:\n" + "\n".join("- " + d.line() for d in self.days)

    def today_json(self) -> dict[str, Any] | None:
        if not self.days:
            return None
        d = asdict(self.days[0])
        d["location"] = self.location
        return d


def parse_forecast(data: dict[str, Any], location: str) -> WeatherInfo:
    daily = data.get("daily") or {}
    days: list[WeatherDay] = []
    for i, day in enumerate(daily.get("time") or []):
        def g(key: str, i: int = i) -> Any:
            vals = daily.get(key) or []
            return vals[i] if i < len(vals) else None
        code = int(g("weather_code") or 0)
        desc, icon = WMO.get(code, ("unknown", "cloudy"))
        d = WeatherDay(
            date=day, code=code, description=desc, icon=icon,
            tmax=g("temperature_2m_max"), tmin=g("temperature_2m_min"),
            precip_mm=g("precipitation_sum"), precip_prob=g("precipitation_probability_max"),
            gust_kmh=g("wind_gusts_10m_max"), uv=g("uv_index_max"),
            sunrise=g("sunrise"), sunset=g("sunset"),
        )
        d.flags = compute_flags(d)
        days.append(d)
    return WeatherInfo(location=location, days=days)


async def fetch_weather(http: httpx.AsyncClient, lat: float, lon: float, tz: str,
                        location: str | None = None, days: int = 3) -> WeatherInfo:
    params = {
        "latitude": lat, "longitude": lon, "timezone": tz, "forecast_days": days,
        "daily": ",".join([
            "weather_code", "temperature_2m_max", "temperature_2m_min", "precipitation_sum",
            "precipitation_probability_max", "wind_gusts_10m_max", "uv_index_max", "sunrise", "sunset",
        ]),
    }
    r = await http.get(FORECAST_API, params=params, headers={"User-Agent": USER_AGENT}, timeout=20)
    r.raise_for_status()
    return parse_forecast(r.json(), location or f"{lat:.2f},{lon:.2f}")


async def geocode(http: httpx.AsyncClient, q: str, language: str = "en") -> list[dict[str, Any]]:
    r = await http.get(GEOCODE_API, params={"name": q, "count": 8, "language": language, "format": "json"},
                       headers={"User-Agent": USER_AGENT}, timeout=15)
    r.raise_for_status()
    return [
        {"name": x.get("name"), "country": x.get("country"), "admin1": x.get("admin1"),
         "lat": x.get("latitude"), "lon": x.get("longitude"), "timezone": x.get("timezone")}
        for x in r.json().get("results") or []
    ]


async def fetch_weather_alerts(interest: Interest, ctx: FetchContext) -> SourceResult:
    if ctx.weather is None:
        return SourceResult(candidates=[], notes="No location set for this user, so no forecast is available.")
    cands = [
        Candidate(
            title=f"Forecast {d.date}: {d.description}"
                  + (f", {d.tmin:.0f}–{d.tmax:.0f}°C" if d.tmin is not None and d.tmax is not None else ""),
            url=None,
            summary=d.line(),
            published=d.date,
            source_name="Open-Meteo",
        )
        for d in ctx.weather.days
    ]
    note = ("Write an item only for notable conditions (flags marked ⚠, unusual heat/cold, storms, "
            "a sudden change, or a perfect day for the user's outdoor plans). Ordinary weather → no item.")
    return SourceResult(candidates=cands, notes=note)

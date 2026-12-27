package com.aissist.engine.sources

import com.aissist.data.Place
import com.aissist.data.WeatherToday
import com.aissist.engine.AppJson
import com.aissist.engine.Http
import com.aissist.engine.arr
import com.aissist.engine.getOk
import com.aissist.engine.obj
import com.aissist.engine.str
import com.aissist.engine.string
import com.aissist.engine.urlWithParams
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale

const val FORECAST_API = "https://api.open-meteo.com/v1/forecast"
const val GEOCODE_API = "https://geocoding-api.open-meteo.com/v1/search"

/** WMO weather code -> (description, icon key for the app). */
val WMO: Map<Int, Pair<String, String>> = mapOf(
    0 to ("clear sky" to "clear"), 1 to ("mainly clear" to "clear"), 2 to ("partly cloudy" to "partly_cloudy"),
    3 to ("overcast" to "cloudy"), 45 to ("fog" to "fog"), 48 to ("freezing fog" to "fog"),
    51 to ("light drizzle" to "drizzle"), 53 to ("drizzle" to "drizzle"), 55 to ("dense drizzle" to "drizzle"),
    56 to ("freezing drizzle" to "drizzle"), 57 to ("freezing drizzle" to "drizzle"),
    61 to ("light rain" to "rain"), 63 to ("rain" to "rain"), 65 to ("heavy rain" to "rain"),
    66 to ("freezing rain" to "rain"), 67 to ("heavy freezing rain" to "rain"),
    71 to ("light snow" to "snow"), 73 to ("snow" to "snow"), 75 to ("heavy snow" to "snow"), 77 to ("snow grains" to "snow"),
    80 to ("light showers" to "rain"), 81 to ("showers" to "rain"), 82 to ("violent showers" to "rain"),
    85 to ("snow showers" to "snow"), 86 to ("heavy snow showers" to "snow"),
    95 to ("thunderstorm" to "storm"), 96 to ("thunderstorm with hail" to "storm"), 99 to ("severe thunderstorm with hail" to "storm"),
)

private fun f0(v: Double) = String.format(Locale.US, "%.0f", v)
private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

data class WeatherDay(
    val date: String,
    val code: Int,
    val description: String,
    val icon: String,
    val tmax: Double?,
    val tmin: Double?,
    val precipMm: Double?,
    val precipProb: Double?,
    val gustKmh: Double?,
    val uv: Double?,
    val sunrise: String? = null,
    val sunset: String? = null,
    val flags: List<String> = emptyList(),
) {
    fun line(): String {
        val bits = mutableListOf("$date: $description")
        if (tmin != null && tmax != null) bits += "${f0(tmin)}–${f0(tmax)}°C"
        if (precipMm != null && precipMm != 0.0) bits += "rain ${f1(precipMm)} mm (${f0(precipProb ?: 0.0)}%)"
        if (gustKmh != null && gustKmh != 0.0) bits += "gusts ${f0(gustKmh)} km/h"
        if (uv != null) bits += "UV ${f0(uv)}"
        var s = bits.joinToString(", ")
        if (flags.isNotEmpty()) s += "  ⚠ " + flags.joinToString("; ")
        return s
    }
}

fun computeFlags(d: WeatherDay): List<String> {
    val flags = mutableListOf<String>()
    if (d.tmin != null && d.tmin <= 2) flags += "frost risk (min ${f0(d.tmin)}°C)"
    if (d.tmax != null && d.tmax >= 35) flags += "heat (max ${f0(d.tmax)}°C)"
    if (d.precipMm != null && d.precipMm >= 20) flags += "heavy rain (${f0(d.precipMm)} mm)"
    if (d.gustKmh != null && d.gustKmh >= 60) flags += "strong wind gusts (${f0(d.gustKmh)} km/h)"
    if (d.code >= 95) flags += "thunderstorms"
    if (d.code in setOf(71, 73, 75, 77, 85, 86)) flags += "snow"
    if (d.code in setOf(56, 57, 66, 67, 48)) flags += "ice"
    if (d.uv != null && d.uv >= 9) flags += "very high UV (${f0(d.uv)})"
    return flags
}

data class WeatherInfo(val location: String, val days: List<WeatherDay>) {
    fun summaryText(): String = "Forecast for $location:\n" + days.joinToString("\n") { "- " + it.line() }

    fun today(): WeatherToday? = days.firstOrNull()?.let {
        WeatherToday(
            date = it.date, code = it.code, description = it.description, icon = it.icon, tmax = it.tmax, tmin = it.tmin,
            precipProb = it.precipProb, location = location, flags = it.flags,
        )
    }
}

fun parseForecast(data: JsonObject, location: String): WeatherInfo {
    val daily = data["daily"].obj() ?: return WeatherInfo(location, emptyList())
    val times = daily["time"].arr().orEmpty()
    fun num(key: String, i: Int): Double? = (daily[key].arr()?.getOrNull(i) as? JsonPrimitive)?.doubleOrNull
    fun txt(key: String, i: Int): String? = daily[key].arr()?.getOrNull(i).str()
    val days = times.mapIndexed { i, t ->
        val code = num("weather_code", i)?.toInt() ?: 0
        val (desc, icon) = WMO[code] ?: ("unknown" to "cloudy")
        val d = WeatherDay(
            date = t.str().orEmpty(), code = code, description = desc, icon = icon,
            tmax = num("temperature_2m_max", i), tmin = num("temperature_2m_min", i),
            precipMm = num("precipitation_sum", i), precipProb = num("precipitation_probability_max", i),
            gustKmh = num("wind_gusts_10m_max", i), uv = num("uv_index_max", i),
            sunrise = txt("sunrise", i), sunset = txt("sunset", i),
        )
        d.copy(flags = computeFlags(d))
    }
    return WeatherInfo(location, days)
}

suspend fun fetchWeather(http: Http, lat: Double, lon: Double, tz: String, location: String?, days: Int = 3): WeatherInfo {
    val url = urlWithParams(
        FORECAST_API,
        mapOf(
            "latitude" to lat, "longitude" to lon, "timezone" to tz, "forecast_days" to days,
            "daily" to listOf(
                "weather_code", "temperature_2m_max", "temperature_2m_min", "precipitation_sum",
                "precipitation_probability_max", "wind_gusts_10m_max", "uv_index_max", "sunrise", "sunset",
            ).joinToString(","),
        ),
    )
    val r = http.getOk(url, timeoutMs = 20_000)
    return parseForecast(AppJson.parseToJsonElement(r.body).jsonObject, location ?: String.format(Locale.US, "%.2f,%.2f", lat, lon))
}

suspend fun geocode(http: Http, q: String, language: String = "en"): List<Place> {
    val url = urlWithParams(GEOCODE_API, mapOf("name" to q, "count" to 8, "language" to language, "format" to "json"))
    val r = http.getOk(url, timeoutMs = 15_000)
    return AppJson.parseToJsonElement(r.body).jsonObject["results"].arr().orEmpty().mapNotNull { el ->
        val x = el.obj() ?: return@mapNotNull null
        val lat = x.string("latitude")?.toDoubleOrNull() ?: return@mapNotNull null
        val lon = x.string("longitude")?.toDoubleOrNull() ?: return@mapNotNull null
        Place(x.string("name") ?: return@mapNotNull null, x.string("country"), x.string("admin1"), lat, lon, x.string("timezone"))
    }
}

fun fetchWeatherAlerts(ctx: FetchContext): SourceResult {
    val w = ctx.weather ?: return SourceResult(emptyList(), notes = "No location is set, so no forecast is available.")
    val cands = w.days.map { d ->
        Candidate(
            title = "Forecast ${d.date}: ${d.description}" + if (d.tmin != null && d.tmax != null) ", ${f0(d.tmin)}–${f0(d.tmax)}°C" else "",
            summary = d.line(),
            published = d.date,
            sourceName = "Open-Meteo",
        )
    }
    val note = "Write an item only for notable conditions (flags marked ⚠, unusual heat/cold, storms, " +
        "a sudden change, or a perfect day for the user's outdoor plans). Ordinary weather → no item."
    return SourceResult(cands, notes = note)
}

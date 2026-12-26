package com.aissist.app.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Biotech
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dehaze
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Grain
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Thunderstorm
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector

data class CategoryStyle(val key: String, val label: String, val icon: ImageVector, val light: Color, val dark: Color)

object Categories {
    val all = listOf(
        CategoryStyle("music", "Music", Icons.Filled.MusicNote, Color(0xFFC2185B), Color(0xFFFF8AB8)),
        CategoryStyle("event", "Events", Icons.Filled.Event, Color(0xFFD84315), Color(0xFFFFAB80)),
        CategoryStyle("science", "Science", Icons.Filled.Science, Color(0xFF3949AB), Color(0xFFA4B0FF)),
        CategoryStyle("news", "News", Icons.AutoMirrored.Filled.Article, Color(0xFF455A64), Color(0xFFB7C9D3)),
        CategoryStyle("weather", "Weather", Icons.Filled.WbSunny, Color(0xFF0277BD), Color(0xFF8AD3FF)),
        CategoryStyle("garden", "Garden", Icons.Filled.LocalFlorist, Color(0xFF2E7D32), Color(0xFF9ED9A1)),
        CategoryStyle("other", "Other", Icons.Filled.AutoAwesome, Color(0xFF7B1FA2), Color(0xFFDDA2F0)),
    )

    fun of(key: String): CategoryStyle = all.firstOrNull { it.key == key } ?: all.last()
}

@Composable
fun isDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
fun CategoryStyle.accent(): Color = if (isDark()) dark else light

data class SourceStyle(val key: String, val label: String, val icon: ImageVector, val help: String)

object Sources {
    val all = listOf(
        SourceStyle("web_search", "Web search", Icons.Filled.TravelExplore,
            "aissist searches the web every morning for new or upcoming things matching the description."),
        SourceStyle("rss", "RSS feeds", Icons.Filled.RssFeed, "New entries from one or more RSS/Atom feeds."),
        SourceStyle("arxiv", "arXiv", Icons.AutoMirrored.Filled.MenuBook, "New preprints from arXiv categories and keywords."),
        SourceStyle("pubmed", "PubMed", Icons.Filled.Biotech, "New papers on PubMed matching a query."),
        SourceStyle("weather_alerts", "Weather", Icons.Filled.WbSunny,
            "The forecast for your location. Only notable weather becomes an item."),
        SourceStyle("knowledge", "Seasonal tips", Icons.Filled.AutoAwesome,
            "No fetching: suggestions from the date, season and weather (e.g. garden tasks)."),
    )

    fun of(key: String): SourceStyle = all.firstOrNull { it.key == key } ?: all.first()
}

fun weatherIcon(key: String): ImageVector = when (key) {
    "clear" -> Icons.Filled.WbSunny
    "partly_cloudy" -> Icons.Filled.WbCloudy
    "fog" -> Icons.Filled.Dehaze
    "drizzle" -> Icons.Filled.Grain
    "rain" -> Icons.Filled.WaterDrop
    "snow" -> Icons.Filled.AcUnit
    "storm" -> Icons.Filled.Thunderstorm
    else -> Icons.Filled.Cloud
}

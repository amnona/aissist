package com.aissist.app.ui.interests

import com.aissist.app.data.api.InterestDto
import com.aissist.app.data.api.InterestInDto
import com.aissist.app.data.api.InterestPatchDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Editable form state for an interest, and its mapping to/from the server's source_config. */
data class InterestForm(
    val title: String = "",
    val description: String = "",
    val sourceType: String = "web_search",
    val query: String = "",
    val domains: String = "",
    val horizonDays: String = "",
    val urls: String = "",
    val categories: String = "",
    val keywords: String = "",
    val maxItems: Int = 3,
    val enabled: Boolean = true,
) {
    fun toConfig(): JsonObject = buildJsonObject {
        when (sourceType) {
            "web_search" -> {
                if (query.isNotBlank()) put("query", query.trim())
                val d = split(domains, WORDS)
                if (d.isNotEmpty()) putJsonArray("domains") { d.forEach { add(it) } }
                horizonDays.trim().toIntOrNull()?.let { put("horizon_days", it) }
            }
            "rss" -> putJsonArray("urls") { split(urls, WORDS).forEach { add(it) } }
            "arxiv" -> if (query.isNotBlank()) put("query", query.trim()) else {
                val cats = split(categories, WORDS)
                val kws = split(keywords, PHRASES)
                if (cats.isNotEmpty()) putJsonArray("categories") { cats.forEach { add(it) } }
                if (kws.isNotEmpty()) putJsonArray("keywords") { kws.forEach { add(it) } }
            }
            "pubmed" -> put("query", query.trim())
        }
    }

    /** A user-facing problem, or null if the form can be saved. */
    fun validate(): String? = when {
        title.isBlank() -> "Give the interest a title"
        sourceType == "rss" && split(urls, WORDS).isEmpty() -> "Add at least one feed URL"
        sourceType == "rss" && split(urls, WORDS).any { !it.startsWith("http://") && !it.startsWith("https://") } ->
            "Feed URLs must start with http:// or https://"
        sourceType == "arxiv" && query.isBlank() && categories.isBlank() && keywords.isBlank() ->
            "Add arXiv categories, keywords or a query"
        sourceType == "pubmed" && query.isBlank() -> "Add a PubMed query"
        else -> null
    }

    fun toCreate() = InterestInDto(title.trim(), description.trim(), sourceType, toConfig(), maxItems, enabled)

    fun toPatch() = InterestPatchDto(
        title = title.trim(), description = description.trim(), sourceType = sourceType,
        sourceConfig = toConfig(), maxItems = maxItems, enabled = enabled,
    )

    companion object {
        private val WORDS = Regex("[,\\s]+")
        private val PHRASES = Regex("[,\\n]+")

        private fun split(s: String, sep: Regex) = s.split(sep).map { it.trim() }.filter { it.isNotEmpty() }

        fun from(dto: InterestDto): InterestForm {
            val c = dto.sourceConfig
            fun str(key: String) = (c[key] as? JsonPrimitive)?.contentOrNull ?: ""
            fun arr(key: String) = (c[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            return InterestForm(
                title = dto.title,
                description = dto.description,
                sourceType = dto.sourceType,
                query = str("query"),
                domains = arr("domains").joinToString(", "),
                horizonDays = str("horizon_days"),
                urls = arr("urls").joinToString("\n"),
                categories = arr("categories").joinToString(", "),
                keywords = arr("keywords").joinToString(", "),
                maxItems = dto.maxItems,
                enabled = dto.enabled,
            )
        }
    }
}

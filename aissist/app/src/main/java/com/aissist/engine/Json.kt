package com.aissist.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Tolerant of unknown fields; omits nulls when writing. */
val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    encodeDefaults = true
}

/**
 * Builders for JSON Schemas accepted by strict structured-output modes: every property is
 * required, no extra properties, and optional values are typed ["string", "null"].
 */
object Schema {
    fun obj(vararg props: Pair<String, JsonObject>, description: String? = null): JsonObject = buildJsonObject {
        put("type", "object")
        description?.let { put("description", it) }
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        putJsonArray("required") { props.forEach { add(JsonPrimitive(it.first)) } }
        put("additionalProperties", false)
    }

    fun str(description: String? = null) = typed("string", description)
    fun strOrNull(description: String? = null) = typed(listOf("string", "null"), description)
    fun num(description: String? = null) = typed("number", description)

    fun enumOf(values: List<String>, description: String? = null, nullable: Boolean = false): JsonObject = buildJsonObject {
        if (nullable) putJsonArray("type") { add(JsonPrimitive("string")); add(JsonPrimitive("null")) } else put("type", "string")
        putJsonArray("enum") {
            values.forEach { add(JsonPrimitive(it)) }
            if (nullable) add(JsonNull)
        }
        description?.let { put("description", it) }
    }

    fun arr(items: JsonObject, description: String? = null): JsonObject = buildJsonObject {
        put("type", "array")
        put("items", items)
        description?.let { put("description", it) }
    }

    private fun typed(type: Any, description: String?): JsonObject = buildJsonObject {
        when (type) {
            is String -> put("type", type)
            is List<*> -> putJsonArray("type") { type.forEach { add(JsonPrimitive(it as String)) } }
        }
        description?.let { put("description", it) }
    }
}

// Small accessors for loosely-typed JSON (OpenRouter responses, interest source configs).
fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.arr(): JsonArray? = this as? JsonArray
fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.contentOrNull != null }?.contentOrNull
fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
fun JsonObject.int(key: String): Int? = string(key)?.toDoubleOrNull()?.toInt()
fun JsonObject.strings(key: String): List<String> = when (val v = this[key]) {
    is JsonArray -> v.mapNotNull { it.str()?.trim()?.takeIf(String::isNotEmpty) }
    is JsonPrimitive -> listOfNotNull(v.contentOrNull?.trim()?.takeIf(String::isNotEmpty))
    else -> emptyList()
}

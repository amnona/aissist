package com.aissist.engine

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

// ---------------------------------------------------------------- URLs and dedupe keys

private val TRACKING = Regex("^(utm_.*|fbclid|gclid|mc_cid|mc_eid|ref|ref_src|igshid|si)$", RegexOption.IGNORE_CASE)
private val URL_PARTS = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#.*)?$")

/** Canonical form of a URL for comparisons: https, no www., no tracking parameters or fragment. */
fun normalizeUrl(url: String): String {
    val m = URL_PARTS.matchEntire(url.trim()) ?: return url.trim()
    val scheme = m.groupValues[1].lowercase()
    var host = m.groupValues[2].lowercase()
    if (host.startsWith("www.")) host = host.removePrefix("www.")
    val path = m.groupValues[3].trimEnd('/').ifEmpty { "/" }
    val query = m.groupValues[4].split('&').mapNotNull { pair ->
        if (pair.isEmpty()) return@mapNotNull null
        val k = decode(pair.substringBefore('='))
        val v = decode(pair.substringAfter('=', ""))
        if (v.isEmpty() || TRACKING.matches(k)) null else "${encode(k)}=${encode(v)}"
    }.joinToString("&")
    val s = if (scheme == "http" || scheme == "https") "https" else scheme
    return "$s://$host$path" + (if (query.isNotEmpty()) "?$query" else "")
}

private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
private fun encode(s: String) = URLEncoder.encode(s, "UTF-8")

fun hostOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val host = URL_PARTS.matchEntire(url.trim())?.groupValues?.get(2)?.lowercase()?.substringAfter('@')?.substringBefore(':')
    return host?.removePrefix("www.")?.ifEmpty { null }
}

private val NON_WORD = Regex("[^\\p{L}\\p{N}_]+")

fun normTitle(title: String): String = NON_WORD.replace(title.lowercase(), " ").trim()

fun sha1Hex(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** Same URL (or, without one, the same title) means the same thing: it is never shown twice. */
fun makeDedupeKey(url: String?, title: String): String =
    if (!url.isNullOrBlank()) "u:" + sha1Hex(normalizeUrl(url)).take(24) else "t:" + sha1Hex(normTitle(title)).take(24)

// ---------------------------------------------------------------- HTML to plain text

private val TAG = Regex("<[^>]+>")
private val WS = Regex("\\s+")
private val ENTITY = Regex("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]*);")

/** Named HTML entities that feeds use but XML does not define. */
val HTML_ENTITIES: Map<String, Int> = mapOf(
    "nbsp" to 160, "iexcl" to 161, "cent" to 162, "pound" to 163, "euro" to 8364, "yen" to 165, "sect" to 167,
    "copy" to 169, "laquo" to 171, "raquo" to 187, "reg" to 174, "deg" to 176, "plusmn" to 177, "micro" to 181,
    "para" to 182, "middot" to 183, "frac12" to 189, "frac14" to 188, "frac34" to 190, "times" to 215, "divide" to 247,
    "ndash" to 8211, "mdash" to 8212, "lsquo" to 8216, "rsquo" to 8217, "sbquo" to 8218, "ldquo" to 8220,
    "rdquo" to 8221, "bdquo" to 8222, "bull" to 8226, "hellip" to 8230, "prime" to 8242, "trade" to 8482,
    "larr" to 8592, "rarr" to 8594, "uarr" to 8593, "darr" to 8595, "le" to 8804, "ge" to 8805, "ne" to 8800,
    "alpha" to 945, "beta" to 946, "gamma" to 947, "delta" to 948, "mu" to 956, "pi" to 960, "sigma" to 963,
    "agrave" to 224, "aacute" to 225, "acirc" to 226, "atilde" to 227, "auml" to 228, "aring" to 229, "aelig" to 230,
    "ccedil" to 231, "egrave" to 232, "eacute" to 233, "ecirc" to 234, "euml" to 235, "igrave" to 236,
    "iacute" to 237, "icirc" to 238, "iuml" to 239, "ntilde" to 241, "ograve" to 242, "oacute" to 243,
    "ocirc" to 244, "otilde" to 245, "ouml" to 246, "oslash" to 248, "ugrave" to 249, "uacute" to 250,
    "ucirc" to 251, "uuml" to 252, "yacute" to 253, "yuml" to 255, "szlig" to 223, "Agrave" to 192,
    "Aacute" to 193, "Auml" to 196, "Eacute" to 201, "Ouml" to 214, "Uuml" to 220, "Ccedil" to 199, "Ntilde" to 209,
    "shy" to 173, "zwnj" to 8204, "zwj" to 8205, "lrm" to 8206, "rlm" to 8207, "thinsp" to 8201, "ensp" to 8194,
    "emsp" to 8195,
)
private val XML_ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")

fun unescapeHtml(s: String): String = ENTITY.replace(s) { m ->
    val e = m.groupValues[1]
    when {
        e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let(::codePoint) ?: m.value
        e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::codePoint) ?: m.value
        else -> XML_ENTITIES[e] ?: HTML_ENTITIES[e]?.let(::codePoint) ?: m.value
    }
}

private fun codePoint(cp: Int): String = runCatching { String(Character.toChars(cp)) }.getOrDefault("")

fun htmlToText(s: String?, limit: Int? = null): String {
    if (s.isNullOrEmpty()) return ""
    val text = WS.replace(unescapeHtml(TAG.replace(s, " ")), " ").trim()
    return if (limit != null && text.length > limit) clipWords(text, limit) else text
}

/** At most [limit] characters, cut at a word boundary, ending with an ellipsis. */
fun clipWords(text: String, limit: Int): String {
    if (text.length <= limit) return text
    val head = text.take(limit - 1)
    val cut = head.lastIndexOf(' ')
    return (if (cut > 0) head.substring(0, cut) else head) + "…"
}

/** At most [limit] characters, cut at a line break, ending with an ellipsis line. */
fun clipLines(text: String, limit: Int): String {
    if (text.length <= limit) return text
    val head = text.take(limit - 1)
    val cut = head.lastIndexOf('\n')
    return (if (cut > 0) head.substring(0, cut) else head) + "\n…"
}

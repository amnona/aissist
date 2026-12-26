package com.aissist.app.data.api

import java.net.URI
import java.net.URLDecoder

/** Pure helpers (no Android types) so they are unit-testable on the JVM. */
object Links {
    data class SetupLink(val url: String, val token: String)

    fun normalizeBaseUrl(raw: String): String {
        var u = raw.trim()
        if (u.isEmpty()) return u
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        if (!u.endsWith("/")) u += "/"
        return u
    }

    /** Parses `aissist://setup?url=...&token=...` (printed as a QR code by `aissist user create`). */
    fun parseSetupLink(link: String): SetupLink? {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("aissist", ignoreCase = true) || !uri.host.equals("setup", ignoreCase = true)) return null
        val params = (uri.rawQuery ?: return null).split("&").mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i) to URLDecoder.decode(part.substring(i + 1), "UTF-8")
        }.toMap()
        val url = params["url"]?.takeIf { it.isNotBlank() } ?: return null
        val token = params["token"]?.takeIf { it.isNotBlank() } ?: return null
        return SetupLink(normalizeBaseUrl(url), token)
    }
}

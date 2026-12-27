package com.aissist.engine

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

private val DOCTYPE = Regex("<!DOCTYPE[^>\\[]*(\\[[^]]*])?>", RegexOption.IGNORE_CASE)
private val NAMED_ENTITY = Regex("&([a-zA-Z][a-zA-Z0-9]*);")
private val BARE_AMP = Regex("&(?!#?[a-zA-Z0-9]+;)")
private val XML_NAMED = setOf("amp", "lt", "gt", "quot", "apos")

/**
 * Parses real-world feeds, which are often not quite XML: HTML entities such as &nbsp; are turned
 * into character references, stray "&" are escaped, and DOCTYPEs (and so external entities) dropped.
 */
fun parseXml(text: String): Document {
    var s = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    s = DOCTYPE.replace(s, "")
    s = NAMED_ENTITY.replace(s) { m ->
        val name = m.groupValues[1]
        if (name in XML_NAMED) m.value else HTML_ENTITIES[name]?.let { "&#$it;" } ?: "&amp;$name;"
    }
    s = BARE_AMP.replace(s, "&amp;")
    val f = DocumentBuilderFactory.newInstance()
    f.isNamespaceAware = true
    runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
    runCatching { f.isExpandEntityReferences = false }
    return f.newDocumentBuilder().parse(InputSource(StringReader(s)))
}

private fun Node.name(): String = localName ?: nodeName.substringAfter(':')

fun Element.children(name: String? = null): List<Element> {
    val out = ArrayList<Element>()
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n is Element && (name == null || n.name() == name)) out += n
    }
    return out
}

fun Element.child(name: String): Element? = children(name).firstOrNull()

/** First direct child with this local name and namespace prefix-insensitive match. */
fun Element.childNs(name: String, nsContains: String): Element? =
    children(name).firstOrNull { (it.namespaceURI ?: "").contains(nsContains) }

fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.ifEmpty { null }

fun Element.descendants(name: String): List<Element> {
    val out = ArrayList<Element>()
    fun walk(e: Element) {
        for (c in e.children()) {
            if (c.name() == name) out += c
            walk(c)
        }
    }
    walk(this)
    return out
}

fun Element.attr(name: String): String? = getAttribute(name).ifEmpty { null }

fun Element.localName(): String = name()

// ---------------------------------------------------------------- dates in feeds

private val RFC822 = listOf(
    "EEE, d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss zzz", "EEE, d MMM yyyy HH:mm Z", "EEE, d MMM yyyy HH:mm zzz",
    "d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm:ss zzz", "EEE, d MMM yy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss Z",
).map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

/** RSS (RFC 822), Atom/ISO 8601 or a bare date, as an Instant; null if unparseable. */
fun parseFeedDate(raw: String?): Instant? {
    val s = raw?.trim()?.replace(Regex("\\s+"), " ")?.ifEmpty { null } ?: return null
    runCatching { return OffsetDateTime.parse(s).toInstant() }
    runCatching { return Instant.parse(s) }
    runCatching { return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }
    val fixed = s.replace(" UT", " UTC").replace(Regex(" (GMT|UTC)$"), " +0000")
    for (f in RFC822) runCatching { return ZonedDateTime.parse(fixed, f).toInstant() }
    runCatching { return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC) }
    runCatching { return LocalDate.parse(s.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC) }
    return null
}

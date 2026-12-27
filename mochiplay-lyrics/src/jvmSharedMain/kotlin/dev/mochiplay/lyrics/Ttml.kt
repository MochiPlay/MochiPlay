package dev.mochiplay.lyrics

import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Read a paragraph at a time. No DTD, network entity, layout, script or style processing. */
internal actual fun readTtml(source: String): Sheet {
    if (source.contains("<!DOCTYPE")) return Sheet(emptyList())
    val handler = TtmlHandler()
    return try {
        val parser = SAXParserFactory.newInstance().newSAXParser()
        parser.parse(InputSource(StringReader(source)), handler)
        Sheet(handler.cues, handler.duration)
    } catch (_: SAXException) {
        Sheet(emptyList())
    }
}

private sealed interface Part
private class Literal(val text: StringBuilder = StringBuilder()) : Part
private class Element(name: String, attributes: Attributes, parent: Element?) : Part {
    val tag = name.substringAfterLast(':')
    val lang: String? = attributes["lang"] ?: parent?.lang
    val agent: String? = attributes["agent"] ?: parent?.agent
    val preserveSpace: Boolean = attributes["space"]?.let { it == "preserve" } ?: parent?.preserveSpace ?: false
    val role = attributes["role"]?.substringAfterLast(':')
    val start = attributes["begin"]?.let(::parseClock)
    val end = attributes["end"]?.let(::parseClock) ?: attributes["dur"]?.let(::parseClock)?.let { (start ?: 0L) + it }
    val children = mutableListOf<Part>()
}

private operator fun Attributes.get(key: String): String? {
    for (index in 0 until length) {
        if (getQName(index).substringAfterLast(':') == key) return getValue(index)
    }
    return null
}

private class TtmlHandler : DefaultHandler() {
    val cues = mutableListOf<Cue>()
    var duration: Long? = null
    private val stack = ArrayDeque<Element>()
    private var paragraph: Element? = null

    override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External entity")

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        if (stack.size >= 128) throw SAXException("Invalid TTML nesting")
        val parent = stack.lastOrNull()
        val element = Element(qName, attributes, parent)
        if (element.tag == "body" || element.tag == "tt") duration = element.end ?: duration
        if (paragraph != null) parent?.children?.add(element)
        else if (element.tag == "p") paragraph = element
        stack.addLast(element)
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (paragraph == null) return
        val parts = stack.last().children
        val last = parts.lastOrNull() as? Literal ?: Literal().also { parts.add(it) }
        last.text.append(ch, start, length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String) {
        val element = stack.removeLast()
        if (element === paragraph) {
            element.emit(cues, LyricsVoice.Lead, null, null)
            paragraph = null
        }
    }
}

private val whitespace = Regex("[ \\t\\n\\r]+")

/** Keep punctuation and meaningful spaces; discard XML pretty-print indentation. */
private fun StringBuilder.appendLiteral(part: Literal, preserve: Boolean) {
    val value = part.text.toString()
    when {
        preserve -> append(value)
        value.isBlank() && ('\n' in value || '\r' in value) -> Unit
        else -> {
            val normalized = value.replace(whitespace, " ")
            if (lastOrNull()?.isWhitespace() == true) append(normalized.trimStart()) else append(normalized)
        }
    }
}

private fun Element.annotation(): String? = buildString {
    fun collect(node: Element) {
        for (part in node.children) when (part) {
            is Literal -> appendLiteral(part, node.preserveSpace)
            is Element -> if (part.tag == "br") append('\n') else collect(part)
        }
    }
    collect(this@annotation)
}.trim().ifEmpty { null }

/** Nested backing parts are independent intervals, including those ending after the lead. */
private fun Element.emit(out: MutableList<Cue>, inheritedVoice: LyricsVoice, parentStart: Long?, parentEnd: Long?) {
    val voice = if (role == "x-bg") LyricsVoice.Background else inheritedVoice
    val text = StringBuilder()
    val spans = mutableListOf<TimedSpan>()
    val otherParts = mutableListOf<Element>()
    var translation: Element? = null
    var romanization: Element? = null
    fun collect(node: Element) {
        for (part in node.children) when (part) {
            is Literal -> text.appendLiteral(part, node.preserveSpace)
            is Element -> when {
                part.tag == "br" -> text.append('\n')
                part.role == "x-translation" -> translation = part
                part.role == "x-roman" || part.role == "x-romanization" || part.role == "x-transliteration" -> romanization = part
                part.role == "x-bg" || (part.agent != null && part.agent != agent) -> otherParts.add(part)
                else -> {
                    val startOffset = text.length
                    val before = spans.size
                    collect(part)
                    if (before == spans.size && part.start != null && text.length > startOffset) {
                        spans += TimedSpan(startOffset, text.length, part.start, part.end)
                    }
                }
            }
        }
    }
    collect(this)
    val from = start ?: spans.minOfOrNull { it.startMs } ?: parentStart
    val until = end ?: spans.takeIf { it.all { span -> span.endMs != null } }?.maxOfOrNull { it.endMs!! } ?: parentEnd
    val content = text.toString().trim()
    if (content.isNotEmpty()) {
        val trim = text.indexOfFirst { !it.isWhitespace() }
        val ranges = spans.mapNotNull { span ->
            val a = (span.start - trim).coerceAtLeast(0)
            val b = (span.end - trim).coerceAtMost(content.length)
            if (a < b) span.copy(start = a, end = b) else null
        }
        out += Cue(content, from, until, ranges, lang, agent, voice, translation?.annotation(), translation?.lang,
            romanization?.annotation(), romanization?.lang)
    }
    for (part in otherParts) part.emit(out, voice, from, until)
}

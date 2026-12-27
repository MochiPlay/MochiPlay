package dev.mochiplay.lyrics

import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Read a paragraph at a time plus Apple Music iTunesMetadata translations/transliterations. No DTD/network entity. */
internal actual fun readTtml(source: String): Sheet {
    if (source.contains("<!DOCTYPE")) return Sheet(emptyList())
    val handler = TtmlHandler()
    return try {
        val parser = SAXParserFactory.newInstance().newSAXParser()
        parser.parse(InputSource(StringReader(source)), handler)
        val bestTranslation = selectLocalizedTrack(handler.translations, Locale.getDefault())
        val bestTransliteration = selectLocalizedTrack(handler.transliterations, Locale.getDefault())
        val resolved = if (bestTranslation == null && bestTransliteration == null) {
            handler.cues
        } else {
            handler.cues.map { cue ->
                val key = cue.itunesKey
                val tr = if (key != null) bestTranslation?.lines?.get(key) else null
                val ro = if (key != null) bestTransliteration?.lines?.get(key) else null
                val finalTr = cue.translation ?: tr?.takeUnless { it.equals(cue.text, ignoreCase = true) }
                val finalTrLang = if (cue.translation != null) cue.translationLanguage else bestTranslation?.lang
                val finalRo = cue.romanization ?: ro?.takeUnless { it.equals(cue.text, ignoreCase = true) }
                val finalRoLang = if (cue.romanization != null) cue.romanizationLanguage else bestTransliteration?.lang
                cue.copy(
                    translation = finalTr,
                    translationLanguage = finalTrLang,
                    romanization = finalRo,
                    romanizationLanguage = finalRoLang,
                )
            }
        }
        Sheet(resolved, handler.duration)
    } catch (_: SAXException) {
        Sheet(emptyList())
    }
}

private class LocalizedTrackData(
    val lang: String?,
    val type: String?,
    val lines: MutableMap<String, String> = mutableMapOf(),
)

private fun selectLocalizedTrack(tracks: List<LocalizedTrackData>, locale: Locale): LocalizedTrackData? {
    val usable = tracks.filter { !it.type.equals("replacement", ignoreCase = true) && it.lines.isNotEmpty() }
    if (usable.isEmpty()) return null
    val fullTag = locale.toLanguageTag().lowercase()
    val lang = locale.language.lowercase()
    val script = locale.script.lowercase()
    val country = locale.country.lowercase()

    // Exact BCP-47 match
    usable.firstOrNull { it.lang?.lowercase() == fullTag }?.let { return it }
    // Simplified/Traditional Chinese heuristic matching Apple Music preferences
    if (lang == "zh") {
        val wantTrad = script == "hant" || country in setOf("tw", "hk", "mo")
        val preferred = if (wantTrad) listOf("zh-hant", "zh-tw", "zh-hk", "zh") else listOf("zh-hans", "zh-cn", "zh-sg", "zh")
        for (p in preferred) {
            usable.firstOrNull { it.lang?.lowercase() == p || it.lang?.lowercase()?.startsWith("$p-") == true }?.let { return it }
        }
    }
    // Language prefix match (e.g., "en-US" -> "en")
    usable.firstOrNull { it.lang?.lowercase()?.substringBefore('-') == lang }?.let { return it }
    // Fallback to the first available localized track
    return usable.first()
}

private sealed interface Part
private class Literal(val text: StringBuilder = StringBuilder()) : Part
private class Element(name: String, attributes: Attributes, parent: Element?) : Part {
    val tag = name.substringAfterLast(':')
    val lang: String? = attributes["lang"] ?: parent?.lang
    val agent: String? = attributes["agent"] ?: parent?.agent
    val itunesKey: String? = attributes["key"]
    val forKey: String? = attributes["for"]
    val type: String? = attributes["type"]
    val explicitText: String? = attributes["text"]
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
    val translations = mutableListOf<LocalizedTrackData>()
    val transliterations = mutableListOf<LocalizedTrackData>()
    var duration: Long? = null
    private val stack = ArrayDeque<Element>()
    private var paragraph: Element? = null
    private var activeLocalizedTrack: LocalizedTrackData? = null
    private var localizedText: Element? = null

    override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External entity")

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        if (stack.size >= 128) throw SAXException("Invalid TTML nesting")
        val parent = stack.lastOrNull()
        val element = Element(qName, attributes, parent)
        if (element.tag == "body" || element.tag == "tt") duration = element.end ?: duration
        when {
            paragraph != null -> parent?.children?.add(element)
            localizedText != null -> parent?.children?.add(element)
            element.tag == "p" -> paragraph = element
            element.tag == "translation" && parent?.tag == "translations" -> {
                val track = LocalizedTrackData(element.lang, element.type)
                translations += track
                activeLocalizedTrack = track
            }
            element.tag == "transliteration" && parent?.tag == "transliterations" -> {
                val track = LocalizedTrackData(element.lang, element.type)
                transliterations += track
                activeLocalizedTrack = track
            }
            element.tag == "text" && activeLocalizedTrack != null && !element.forKey.isNullOrBlank() -> {
                localizedText = element
            }
        }
        stack.addLast(element)
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (paragraph == null && localizedText == null) return
        val parts = stack.last().children
        val last = parts.lastOrNull() as? Literal ?: Literal().also { parts.add(it) }
        last.text.append(ch, start, length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String) {
        val element = stack.removeLast()
        when {
            element === paragraph -> {
                element.emit(cues, LyricsVoice.Lead, null, null, element.itunesKey)
                paragraph = null
            }
            element === localizedText -> {
                val key = element.forKey
                val value = element.explicitText?.trim()?.ifEmpty { null } ?: element.annotation()
                if (!key.isNullOrBlank() && !value.isNullOrBlank()) {
                    activeLocalizedTrack?.lines?.putIfAbsent(key, value)
                }
                localizedText = null
            }
            element.tag == "translation" || element.tag == "transliteration" -> {
                if (activeLocalizedTrack != null) activeLocalizedTrack = null
            }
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
private fun Element.emit(
    out: MutableList<Cue>,
    inheritedVoice: LyricsVoice,
    parentStart: Long?,
    parentEnd: Long?,
    inheritedKey: String?,
) {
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
    val key = itunesKey ?: inheritedKey
    if (content.isNotEmpty()) {
        val trim = text.indexOfFirst { !it.isWhitespace() }
        val ranges = spans.mapNotNull { span ->
            val a = (span.start - trim).coerceAtLeast(0)
            val b = (span.end - trim).coerceAtMost(content.length)
            if (a < b) span.copy(start = a, end = b) else null
        }
        out += Cue(
            content, from, until, ranges, lang, agent, voice,
            translation?.annotation(), translation?.lang,
            romanization?.annotation(), romanization?.lang,
            itunesKey = if (voice == LyricsVoice.Lead) key else null,
        )
    }
    for (part in otherParts) part.emit(out, voice, from, until, null)
}

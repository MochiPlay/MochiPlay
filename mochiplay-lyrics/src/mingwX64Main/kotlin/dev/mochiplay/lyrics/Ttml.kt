package dev.mochiplay.lyrics

/** Native TTML reader with bounded, non-networked XML parsing. */
internal actual fun readTtml(source: String, preferredLanguage: String?): Sheet {
    if (source.length > MAX_XML_LENGTH) return Sheet(emptyList())
    return try {
        val root = XmlReader(source).read()
        val cues = mutableListOf<Cue>()
        var duration: Long? = null
        val translations = mutableListOf<LocalizedTrack>()
        val transliterations = mutableListOf<LocalizedTrack>()

        fun visit(node: XmlNode) {
            if (node.tag == "tt" || node.tag == "body") duration = node.end ?: duration
            when {
                node.tag == "p" -> node.emit(cues, LyricsVoice.Lead, null, null, node.attr("key"), preferredLanguage)
                node.tag == "translation" && node.parent?.tag == "translations" ->
                    translations += node.localizedTrack()
                node.tag == "transliteration" && node.parent?.tag == "transliterations" ->
                    transliterations += node.localizedTrack()
                else -> node.children.filterIsInstance<XmlNode>().forEach(::visit)
            }
        }
        visit(root)
        localizedSheet(cues, duration, translations, transliterations, preferredLanguage)
    } catch (_: XmlException) {
        Sheet(emptyList())
    }
}

private const val MAX_XML_LENGTH = 4 * 1024 * 1024
private const val MAX_XML_DEPTH = 128
private const val MAX_XML_NODES = 100_000

private sealed interface XmlPart
private class XmlText(val value: String) : XmlPart
private class XmlNode(
    rawTag: String,
    private val attributes: Map<String, String>,
    val parent: XmlNode?,
) : XmlPart {
    val tag = rawTag.substringAfterLast(':')
    val children = mutableListOf<XmlPart>()
    val language: String? = attr("lang") ?: parent?.language
    val agent: String? = attr("agent") ?: parent?.agent
    val preserveSpace: Boolean = attr("space") == "preserve" || attr("space") == null && parent?.preserveSpace == true
    val role: String? = attr("role")?.substringAfterLast(':')
    val start: Long? = attr("begin")?.let(::parseClock)
    val end: Long? = attr("end")?.let(::parseClock) ?: attr("dur")?.let(::parseClock)?.let { (start ?: 0L) + it }

    fun attr(name: String): String? = attributes.entries.firstOrNull { it.key.substringAfterLast(':') == name }?.value
}

private fun XmlNode.localizedTrack(): LocalizedTrack {
    val tag = if (this.tag == "translation") attr("lang") ?: parent?.attr("lang") else language
    val track = LocalizedTrack(tag, attr("type")?.lowercase())
    fun collect(node: XmlNode) {
        for (child in node.children.filterIsInstance<XmlNode>()) {
            if (child.tag == "text") {
                val key = child.attr("for")
                val value = child.attr("text")?.trim()?.ifEmpty { null } ?: child.annotation()
                if (!key.isNullOrBlank() && !value.isNullOrBlank() && key !in track.lines) track.lines[key] = value
            } else collect(child)
        }
    }
    collect(this)
    return track
}

private val whitespace = Regex("[ \\t\\n\\r]+")

private fun StringBuilder.appendText(value: String, preserve: Boolean) {
    when {
        preserve -> append(value)
        value.isBlank() && ('\n' in value || '\r' in value) -> Unit
        else -> {
            val normalized = value.replace(whitespace, " ")
            if (lastOrNull()?.isWhitespace() == true) append(normalized.trimStart()) else append(normalized)
        }
    }
}

private fun XmlNode.annotation(): String? = buildString {
    fun collect(node: XmlNode) {
        for (part in node.children) when (part) {
            is XmlText -> appendText(part.value, node.preserveSpace)
            is XmlNode -> if (part.tag == "br") append('\n') else collect(part)
        }
    }
    collect(this@annotation)
}.trim().ifEmpty { null }

private fun XmlNode.emit(
    out: MutableList<Cue>,
    inheritedVoice: LyricsVoice,
    parentStart: Long?,
    parentEnd: Long?,
    inheritedKey: String?,
    preferredLanguage: String?,
) {
    val voice = if (role == "x-bg") LyricsVoice.Background else inheritedVoice
    val text = StringBuilder()
    val spans = mutableListOf<TimedSpan>()
    val otherParts = mutableListOf<XmlNode>()
    var translation: XmlNode? = null
    var romanization: XmlNode? = null
    fun collect(node: XmlNode) {
        for (part in node.children) when (part) {
            is XmlText -> text.appendText(part.value, node.preserveSpace)
            is XmlNode -> when {
                part.tag == "br" -> text.append('\n')
                part.role == "x-translation" -> {
                    val rank = translationRank(part.attr("lang"), preferredLanguage)
                    if (rank > 0 && (translation == null || rank > translationRank(translation?.attr("lang"), preferredLanguage))) {
                        translation = part
                    }
                }
                part.role == "x-roman" || part.role == "x-romanization" || part.role == "x-transliteration" -> romanization = part
                part.role == "x-bg" || (part.agent != null && part.agent != agent) -> otherParts += part
                else -> {
                    val offset = text.length
                    val spanCount = spans.size
                    collect(part)
                    if (spanCount == spans.size && part.start != null && text.length > offset) {
                        spans += TimedSpan(offset, text.length, part.start, part.end)
                    }
                }
            }
        }
    }
    collect(this)
    val from = start ?: spans.minOfOrNull { it.startMs } ?: parentStart
    val until = end ?: spans.takeIf { it.all { span -> span.endMs != null } }?.maxOfOrNull { it.endMs!! } ?: parentEnd
    val content = text.toString().trim()
    val key = attr("key") ?: inheritedKey
    if (content.isNotEmpty()) {
        val trim = text.indexOfFirst { !it.isWhitespace() }
        val ranges = spans.mapNotNull { span ->
            val first = (span.start - trim).coerceAtLeast(0)
            val last = (span.end - trim).coerceAtMost(content.length)
            if (first < last) span.copy(start = first, end = last) else null
        }
        out += Cue(
            content, from, until, ranges, language, agent, voice,
            translation?.annotation(), translation?.attr("lang"),
            romanization?.annotation(), romanization?.language,
            itunesKey = if (voice == LyricsVoice.Lead) key else null,
        )
    }
    for (part in otherParts) part.emit(out, voice, from, until, null, preferredLanguage)
}

private class XmlException : Exception()

private class XmlReader(private val source: String) {
    private var offset = 0
    private var nodes = 0

    fun read(): XmlNode {
        skipMisc()
        val root = readElement(null, 0)
        skipMisc()
        if (offset != source.length) throw XmlException()
        return root
    }

    private fun readElement(parent: XmlNode?, depth: Int): XmlNode {
        if (depth >= MAX_XML_DEPTH || ++nodes > MAX_XML_NODES || !take("<")) throw XmlException()
        if (peek("!") || peek("?") || peek("/")) throw XmlException()
        val tag = name()
        val attributes = linkedMapOf<String, String>()
        while (true) {
            spaces()
            when {
                take("/>") -> return XmlNode(tag, attributes, parent)
                take(">") -> break
                else -> {
                    val key = name()
                    spaces()
                    if (!take("=")) throw XmlException()
                    spaces()
                    val quote = source.getOrNull(offset)?.takeIf { it == '\'' || it == '"' } ?: throw XmlException()
                    offset++
                    val end = source.indexOf(quote, offset).takeIf { it >= 0 } ?: throw XmlException()
                    attributes[key] = entities(source.substring(offset, end))
                    offset = end + 1
                }
            }
        }
        val node = XmlNode(tag, attributes, parent)
        while (offset < source.length) {
            when {
                take("<!--") -> skipUntil("-->")
                take("<![CDATA[") -> node.children += XmlText(rawUntil("]]>"))
                take("<?") -> skipUntil("?>")
                peek("<!") -> throw XmlException()
                take("</") -> {
                    val closing = name()
                    spaces()
                    if (!take(">") || closing != tag) throw XmlException()
                    return node
                }
                peek("<") -> node.children += readElement(node, depth + 1)
                else -> {
                    val end = source.indexOf('<', offset).let { if (it < 0) source.length else it }
                    if (end > offset) node.children += XmlText(entities(source.substring(offset, end)))
                    offset = end
                }
            }
        }
        throw XmlException()
    }

    private fun skipMisc() {
        while (true) {
            spaces()
            when {
                take("<!--") -> skipUntil("-->")
                take("<?") -> skipUntil("?>")
                else -> return
            }
        }
    }

    private fun name(): String {
        val start = offset
        while (offset < source.length && (source[offset].isLetterOrDigit() || source[offset] in "_:.-")) offset++
        if (offset == start) throw XmlException()
        return source.substring(start, offset)
    }

    private fun spaces() { while (offset < source.length && source[offset].isWhitespace()) offset++ }
    private fun peek(value: String): Boolean = source.startsWith(value, offset)
    private fun take(value: String): Boolean = peek(value).also { if (it) offset += value.length }
    private fun skipUntil(value: String) { rawUntil(value) }
    private fun rawUntil(value: String): String {
        val end = source.indexOf(value, offset).takeIf { it >= 0 } ?: throw XmlException()
        return source.substring(offset, end).also { offset = end + value.length }
    }
}

private fun entities(value: String): String {
    if ('&' !in value) return value
    return buildString(value.length) {
        var index = 0
        while (index < value.length) {
            if (value[index] != '&') {
                append(value[index++])
                continue
            }
            val end = value.indexOf(';', index + 1).takeIf { it in (index + 2)..(index + 12) } ?: throw XmlException()
            val entity = value.substring(index + 1, end)
            val codePoint = when {
                entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)
                entity.startsWith('#') -> entity.drop(1).toIntOrNull()
                else -> null
            }
            when (entity) {
                "amp" -> append('&')
                "lt" -> append('<')
                "gt" -> append('>')
                "quot" -> append('"')
                "apos" -> append('\'')
                else -> appendCodePoint(codePoint ?: throw XmlException())
            }
            index = end + 1
        }
    }
}

private fun StringBuilder.appendCodePoint(value: Int) {
    if (value !in 1..0x10FFFF || value in 0xD800..0xDFFF) throw XmlException()
    if (value <= 0xFFFF) append(value.toChar()) else {
        val code = value - 0x10000
        append((0xD800 + (code shr 10)).toChar())
        append((0xDC00 + (code and 0x3FF)).toChar())
    }
}

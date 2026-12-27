package dev.mochiplay.applemusic.lyrics

import kotlin.time.Duration

fun isTtml(raw: String): Boolean = raw.removePrefix("\uFEFF").trimStart().startsWith('<')

fun ttmlSidecar(raw: String): String {
    if (!isTtml(raw)) return ""
    val doc = try { parseTtml(raw) } catch (_: IllegalArgumentException) { return "" }
    return if (doc.rootTag == "tt" && doc.timing != TimingMode.NONE && doc.lines.any { it.hasBegin }) raw else ""
}

internal fun String.collapseSpace(): String = buildString {
    var space = false
    for (c in this@collapseSpace) {
        if (c.isWhitespace()) space = isNotEmpty() else {
            if (space) append(' ')
            space = false
            append(c)
        }
    }
}

fun parseTtml(raw: String): Document {
    val text = raw.removePrefix("\uFEFF").trim()
    if (!isTtml(text)) return Document(
        timing = TimingMode.NONE,
        lines = text.lines().mapNotNull { it.trim().takeIf(String::isNotEmpty)?.let { row -> Line(row) } },
        plainText = true, rawPlainText = text, rootTag = "",
    )
    val root = LyricsXml(text).parse()
    val agents = root.find("agent").mapNotNull { node ->
        val id = node.attr("xml:id")
        if (id.isEmpty()) null else Agent(id, node.attr("type"))
    }
    val (persons, groups) = agents.partition { it.type.equals("person", true) }
    var first = persons.firstOrNull()?.id.orEmpty()
    val lines = root.find("body").flatMap { it.find("p") }.mapNotNull { p ->
        val (content, translation) = p.inlineContent()
        val agent = p.attr("ttm:agent")
        if (first.isEmpty()) first = agent
        if (content.text.isEmpty() && content.words.isEmpty()) return@mapNotNull null
        val begin = p.timestamp("begin") ?: content.segments.firstOrNull { it.hasBegin }?.start
        val end = p.timestamp("end")
        val start = begin ?: Duration.ZERO
        Line(
            content.mainText, content.text, p.attr("itunes:key"), agent,
            other = agent.isNotEmpty() && agent != first && groups.none { it.id == agent },
            start = start, end = end ?: Duration.ZERO, hasBegin = begin != null, hasEnd = end != null,
            words = content.words,
            background = content.background.map {
                if (it.start == Duration.ZERO && it.end == Duration.ZERO) it.copy(start = start, end = maxOf(start, end ?: start)) else it
            },
            inlineTranslation = translation, segments = content.segments,
        )
    }
    val timing = when (root.attr("itunes:timing").trim().lowercase()) {
        "none" -> TimingMode.NONE
        "word" -> TimingMode.WORD
        "line" -> TimingMode.LINE
        else -> if (lines.any { it.sung }) TimingMode.WORD else TimingMode.LINE
    }
    val (replacements, translations) = root.tracks("translation").partition { it.type.equals("replacement", true) }
    return Document(
        timing, lines, root.attr("xml:lang"), agents,
        root.find("songwriter").map { it.rawText().collapseSpace() }.filter(String::isNotEmpty),
        translations, replacements, root.tracks("transliteration"), rootTag = root.tag,
    )
}

private fun XmlNode.tracks(kind: String): List<LocalizedTrack> = find(kind + "s").flatMap { it.find(kind) }.mapNotNull { track ->
    val lines = mutableMapOf<String, LocalizedLine>()
    for (item in track.find("text")) {
        val key = item.attr("for").ifEmpty { item.attr("itunes:for") }
        if (key.isNotEmpty() && key !in lines) lines[key] = item.inlineContent().first
    }
    if (lines.isEmpty()) null else LocalizedTrack(track.attr("xml:lang"), track.attr("type"), lines)
}

private fun XmlNode.timestamp(name: String) = attr(name).takeIf(String::isNotEmpty)?.let(::parseTimestamp)
private fun XmlNode.hasTimedSpan(): Boolean = children.any {
    (it.tag == "span" && it.attr("begin").isNotEmpty()) || it.hasTimedSpan()
}

private fun XmlNode.inlineContent(): Pair<LocalizedLine, String> {
    val explicit = attr("text")
    if (explicit.isNotEmpty()) return LocalizedLine(explicit.collapseSpace(), segments = listOf(TextSegment(explicit))) to ""
    val segments = mutableListOf<TextSegment>()
    val words = mutableListOf<Word>()
    val backing = mutableListOf<Word>()
    val translations = mutableListOf<String>()
    fun walk(parent: XmlNode, inBackground: Boolean) {
        for (child in parent.children) {
            val role = child.attr("ttm:role").lowercase()
            val bg = inBackground || role == "x-bg"
            val target = if (bg) backing else words
            val text = child.text
            if (text != null) {
                segments += TextSegment(text, background = bg)
                val last = target.lastOrNull()
                if (last != null && text.any { it in " \r\n\t" } && !last.text.endsWith(' ')) {
                    target[target.lastIndex] = last.copy(text = last.text + ' ')
                }
                continue
            }
            if (role == "x-translation") {
                translations += child.attr("text").ifEmpty { child.rawText() }
                continue
            }
            val timed = child.tag == "span" && child.attr("begin").isNotEmpty()
            if ((!timed && role != "x-bg") || child.hasTimedSpan()) {
                walk(child, bg)
                continue
            }
            val value = child.attr("text").ifEmpty { child.rawText() }
            val start = if (timed) child.timestamp("begin")!! else Duration.ZERO
            val end = if (timed) child.timestamp("end")?.coerceAtLeast(start) else null
            val word = if (timed) value else value.collapseSpace()
            if (timed || word.isNotEmpty()) target += Word(start, end ?: Duration.ZERO, word)
            segments += TextSegment(value, start, end ?: Duration.ZERO, timed, end != null, bg)
        }
    }
    walk(this, false)
    for (list in listOf(words, backing)) {
        if (list.isNotEmpty()) list[list.lastIndex] = list.last().copy(text = list.last().text.trimEnd())
    }
    val full = segments.joinToString("") { it.text }.collapseSpace()
    val main = segments.filterNot { it.background }.joinToString("") { it.text }.collapseSpace()
    if (main.isNotEmpty() && backing.isNotEmpty()) {
        backing[0] = backing.first().copy(text = backing.first().text.trimStart('(', '（'))
        backing[backing.lastIndex] = backing.last().copy(text = backing.last().text.trimEnd(')', '）'))
    }
    val line = if (main.isEmpty()) LocalizedLine(full, full, backing, emptyList(), segments)
        else LocalizedLine(full, main, words, backing, segments)
    return line to translations.joinToString(" ").collapseSpace()
}

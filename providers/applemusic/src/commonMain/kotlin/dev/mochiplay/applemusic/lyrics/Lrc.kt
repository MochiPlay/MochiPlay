package dev.mochiplay.applemusic.lyrics

import kotlin.time.Duration

fun formatLrcTime(time: Duration): String {
    val cs = time.inWholeMilliseconds.coerceAtLeast(0) / 10
    fun two(n: Long) = n.toString().padStart(2, '0')
    return "${two(cs / 6000)}:${two(cs / 100 % 60)}.${two(cs % 100)}"
}

fun formatLrcTimeRaw(raw: String): String = formatLrcTime(parseTimestamp(raw))
fun formatLineStamp(time: Duration): String = "[${formatLrcTime(time)}]"
fun toLrc(raw: String, opts: LrcOptions = LrcOptions()): String = formatLrc(parseTtml(raw), opts)

fun formatLrc(doc: Document, opts: LrcOptions = LrcOptions()): String {
    if (doc.plainText) return doc.rawPlainText
    if (doc.timing == TimingMode.NONE) return doc.lines.map { it.fullText.ifEmpty { it.text } }
        .filter { it.isNotEmpty() }.joinToString("\n")
    val replacements = if (opts.applyReplacements) doc.replacements.select(opts.language) else emptyMap()
    val translations = if (opts.translation) doc.translations.select(opts.language) else emptyMap()
    val scripts = if (opts.pronunciation) doc.transliterations.select(opts.scriptLanguage) else emptyMap()
    val out = mutableListOf<String>()
    for (line in doc.lines.sortedBy { it.start }) {
        val rep = replacements[line.key]?.takeIf { it.text.isNotEmpty() }
        val text = rep?.text ?: line.fullText
        if (text.isEmpty()) continue
        require(line.hasBegin) { "no synchronised lyrics" }
        val prefix = formatLineStamp(line.start)
        out += prefix + formatSegments(text, rep?.segments ?: line.segments, opts.wordTiming)
        if (opts.translation) {
            val tr = translations[line.key]?.text.orEmpty().ifEmpty { line.inlineTranslation }
            if (tr.isNotEmpty() && !tr.equals(text, true)) out += prefix + tr
        }
        val script = scripts[line.key]
        if (script != null && script.text.isNotEmpty() && !script.text.equals(text, true)) {
            out += prefix + formatSegments(script.text, script.segments, opts.wordTiming)
        }
    }
    return out.joinToString("\n")
}

private fun formatSegments(fallback: String, segments: List<TextSegment>, timed: Boolean): String {
    val last = if (timed) segments.indexOfLast { it.hasBegin } else -1
    if (last < 0) return fallback
    var at = Duration.ZERO
    var end: Duration? = null
    val head = buildString {
        for (i in 0..last) {
            val part = segments[i]
            if (part.hasBegin) {
                // Backing vocals may begin earlier than the previous lead syllable.
                at = maxOf(at, part.start)
                append('<').append(formatLrcTime(at)).append('>')
                if (part.hasEnd) end = maxOf(end ?: at, part.end)
            }
            append(part.text)
        }
    }
    val tail = segments.subList(last + 1, segments.size).joinToString("") { it.text }
    return buildString {
        append(head.collapseSpace())
        end?.let { append('<').append(formatLrcTime(maxOf(at, it))).append('>') }
        if (tail.isNotBlank()) {
            if (head.lastOrNull()?.isWhitespace() == true || tail.first().isWhitespace()) append(' ')
            append(tail.collapseSpace())
        }
    }
}

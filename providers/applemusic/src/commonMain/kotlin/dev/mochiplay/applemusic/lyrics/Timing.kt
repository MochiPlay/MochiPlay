package dev.mochiplay.applemusic.lyrics

import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** Parses clock time and decimal h, m, s and ms offsets without floating point rounding. */
fun parseTimestamp(raw: String): Duration {
    val text = raw.trim()
    var total = 0L
    fun component(value: String, unit: Long, decimal: Boolean) {
        val number = value.trim()
        val whole = number.substringBefore('.')
        val fraction = number.substringAfter('.', "")
        require((whole.isNotEmpty() || fraction.isNotEmpty()) && (decimal || '.' !in number) &&
            whole.all { it in '0'..'9' } && fraction.all { it in '0'..'9' }) { "lyrics: invalid timestamp: $raw" }
        val int = whole.ifEmpty { "0" }.toLong()
        require(int <= (Long.MAX_VALUE - total) / unit) { "lyrics: timestamp overflow" }
        total += int * unit
        var scale = unit
        for (digit in fraction) {
            scale /= 10
            if (scale == 0L) break
            val add = scale * (digit - '0')
            require(add <= Long.MAX_VALUE - total) { "lyrics: timestamp overflow" }
            total += add
        }
    }
    when {
        text.endsWith("ms") -> component(text.dropLast(2), 1_000_000, true)
        text.endsWith('h') -> component(text.dropLast(1), 3_600_000_000_000, true)
        text.endsWith('m') -> component(text.dropLast(1), 60_000_000_000, true)
        else -> {
            val parts = text.removeSuffix("s").split(':', limit = 4)
            require(parts.size <= 3) { "lyrics: invalid timestamp: $raw" }
            if (parts.size == 3) component(parts[0], 3_600_000_000_000, false)
            if (parts.size >= 2) component(parts[parts.size - 2], 60_000_000_000, false)
            component(parts.last(), 1_000_000_000, true)
        }
    }
    return total.nanoseconds
}

internal fun List<LocalizedTrack>.select(language: String): Map<String, LocalizedLine> {
    val prefix = language.trim().lowercase()
    fun match(tag: String) = firstOrNull {
        val lang = it.lang.trim().lowercase()
        lang == tag || lang.startsWith("$tag-")
    }
    val track = if (prefix.isEmpty()) firstOrNull() else match(prefix) ?: match(prefix.substringBefore('-'))
    return track?.lines.orEmpty()
}

fun resolveLines(doc: Document, language: String = ""): List<ResolvedLine> {
    val replacements = doc.replacements.select(language)
    val translations = doc.translations.select(language)
    val scripts = doc.transliterations.select("")
    val lines = doc.lines.mapNotNull { line ->
        val rep = replacements[line.key]?.takeIf { it.mainText.isNotEmpty() }
        val words = rep?.words ?: line.words
        val text = (rep?.mainText ?: line.text).trim().ifEmpty { words.joinToString("") { it.text }.trim() }
        if (text.isEmpty()) return@mapNotNull null
        val translation = translations[line.key]?.text.orEmpty().ifEmpty { line.inlineTranslation }
        val script = scripts[line.key]?.takeUnless { it.mainText.isBlank() || it.mainText.trim().equals(text, true) }
        ResolvedLine(
            text, line.key, line.agent, line.other, line.start, line.end,
            translation.takeUnless { it.equals(text, true) }.orEmpty(), script?.mainText.orEmpty().trim(),
            words, script?.words.orEmpty(), rep?.background ?: line.background, words.isNotEmpty(),
        )
    }.sortedBy { it.at }
    return lines.mapIndexed { i, line ->
        val end = if (line.end > line.at) line.end else minOf(
            line.at + 6.seconds, lines.getOrNull(i + 1)?.at ?: Long.MAX_VALUE.nanoseconds,
        )
        line.copy(
            end = end,
            words = line.words.ifEmpty { spreadWords(line.text, line.at, end) },
            pronounced = line.pronounced.ifEmpty { spreadWords(line.pronunciation, line.at, end) },
            behind = line.behind.map { if (it.start == Duration.ZERO && it.end == Duration.ZERO) it.copy(start = line.at, end = end) else it },
        )
    }
}

private fun isKana(c: Int) = c in 0x3041..0x3096 || c in 0x309D..0x309F || c in 0x30A1..0x30FA ||
    c in 0x30FD..0x30FF || c in 0x31F0..0x31FF || c in 0xFF66..0xFF9D && c != 0xFF70

private fun isCjk(c: Int) = isKana(c) || c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF ||
    c in 0xF900..0xFAFF || c in 0x20000..0x323AF || c in 0xAC00..0xD7A3 || c in 0x1100..0x11FF || c in 0x3131..0x318E

/** Reserve the final 15% of the interval for the gap before the next line. */
fun spreadWords(text: String, start: Duration, end: Duration): List<Word> {
    val tokens = mutableListOf<String>()
    var from = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val pair = c.isHighSurrogate() && text.getOrNull(i + 1)?.isLowSurrogate() == true
        val code = if (pair) 0x10000 + (c.code - 0xD800) * 1024 + text[i + 1].code - 0xDC00 else c.code
        val next = i + if (pair) 2 else 1
        if (c.isWhitespace() || isCjk(code)) {
            if (from < i) tokens += text.substring(from, i) + if (c.isWhitespace()) " " else ""
            if (!c.isWhitespace()) tokens += text.substring(i, next)
            from = next
        }
        i = next
    }
    if (from < i) tokens += text.substring(from)
    val lengths = tokens.map { token -> token.count { !it.isWhitespace() && !it.isLowSurrogate() } }
    val total = lengths.sum().coerceAtLeast(1).toLong()
    val diff = (end - start).inWholeNanoseconds.coerceAtLeast(0)
    val span = diff / 100 * 85 + diff % 100 * 85 / 100
    var at = start
    return tokens.mapIndexed { index, token ->
        val weight = lengths[index]
        val duration = (span / total * weight + span % total * weight / total).nanoseconds
        Word(at, at + duration, token).also { at = it.end }
    }
}

fun detectLanguage(lines: List<ResolvedLine>): String = if (lines.any { line -> line.text.any { isKana(it.code) } }) "ja" else ""

fun isStill(lines: List<ResolvedLine>): Boolean = lines.size > 1 && lines.last().at == Duration.ZERO

fun indexAt(lines: List<ResolvedLine>, pos: Duration): Int {
    var low = 0
    var high = lines.size
    while (low < high) {
        val mid = low + (high - low) / 2
        if (lines[mid].at <= pos) low = mid + 1 else high = mid
    }
    return low - 1
}

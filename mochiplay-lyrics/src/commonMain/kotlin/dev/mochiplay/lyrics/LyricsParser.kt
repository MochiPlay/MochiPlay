package dev.mochiplay.lyrics

/** Format adapters produce raw cues. Resolve missing endpoints only after sorting all voices. */
internal data class Cue(
    val text: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val spans: List<TimedSpan> = emptyList(),
    val language: String? = null,
    val agent: String? = null,
    val voice: LyricsVoice = LyricsVoice.Lead,
    val translation: String? = null,
    val translationLanguage: String? = null,
    val romanization: String? = null,
    val romanizationLanguage: String? = null,
    val itunesKey: String? = null,
)

internal data class TimedSpan(val start: Int, val end: Int, val startMs: Long, val endMs: Long?)
internal data class Sheet(val cues: List<Cue>, val durationMs: Long? = null, val offsetMs: Long = 0)
internal expect fun readTtml(source: String, preferredLanguage: String?): Sheet
internal expect fun graphemeBoundaries(text: String): IntArray

object LyricsParser {
    private val root = Regex("""<(?:[\w.-]+:)?tt(?:\s|>)""")
    private val tag = Regex("""\[(\d{1,6}:[0-5]?\d(?:[.:]\d{1,3})?)]""")
    private val marker = Regex("""<(\d{1,6}:[0-5]?\d(?:[.:]\d{1,3})?)>""")
    private val offset = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val length = Regex("""\[length:\s*([\d:.]+)\s*]""", RegexOption.IGNORE_CASE)

    /**
     * Parse once per source revision. Sidecars are matched by exact timestamp and occurrence,
     * or line order for plain text. No time-proximity heuristic is applied to the main sheet.
     * [preserveWordSpacing] keeps timed whitespace and covers the full line for consumers
     * that derive character offsets by concatenating words rather than using the UI ranges.
     */
    fun parse(
        text: String,
        trackId: String = "",
        revision: String = "",
        durationMs: Long? = null,
        format: LyricsFormat = LyricsFormat.Auto,
        translation: String? = null,
        romanization: String? = null,
        preferredLanguage: String? = null,
        preserveWordSpacing: Boolean = false,
    ): LyricsDocument {
        val sheet = read(text, format, preferredLanguage)
        val duration = durationMs?.takeIf { it > 0 } ?: sheet.durationMs?.takeIf { it > 0 }
        val translations = translation?.let { Sidecar(read(it, LyricsFormat.Auto, preferredLanguage)) }
        val pronunciations = romanization?.let { Sidecar(read(it, LyricsFormat.Auto, preferredLanguage)) }
        val sorted = sheet.cues.sortedBy { it.startMs }
        val agents = sheet.cues.mapNotNull { it.agent }.distinct()
        val cjk = sheet.cues.mapNotNull { cjkHint(it.text) }.distinct().singleOrNull()
        val lines = buildList {
            var next = 0
            for ((index, cue) in sorted.withIndex()) {
                val start = cue.startMs
                if (next <= index) {
                    next = index + 1
                    while (next < sorted.size && sorted[next].startMs == start) next++
                }
                // A timestamp without text marks the previous line's end, not a visible row.
                if (cue.text.isBlank()) continue
                val end = start?.let {
                    cue.endMs ?: sorted.getOrNull(next)?.startMs ?: duration?.takeIf { it > start } ?: Long.MAX_VALUE
                }
                if (end != null && (end <= start || end <= 0)) continue
                val translated = translations?.take(start)?.takeIf { translationRank(it.language, preferredLanguage) > 0 }
                val phonetic = pronunciations?.take(start)
                add(
                    LyricsLine(
                        text = cue.text,
                        startMs = start?.coerceAtLeast(0),
                        endMs = end,
                        words = if (start != null && end != null) cue.words(start.coerceAtLeast(0), end, preserveWordSpacing) else emptyList(),
                        language = lyricsLanguage(cue.text, cue.language, cjk),
                        agent = cue.agent,
                        side = if (cue.agent != null && agents.indexOf(cue.agent) % 2 == 1) LyricsSide.Right else LyricsSide.Left,
                        voice = cue.voice,
                        translation = translated?.text ?: cue.translation,
                        translationLanguage = lyricsLanguage(translated?.text ?: cue.translation.orEmpty(),
                            if (translated != null) translated.language else cue.translationLanguage, null),
                        romanization = phonetic?.text ?: cue.romanization,
                        romanizationLanguage = lyricsLanguage(phonetic?.text ?: cue.romanization.orEmpty(),
                            if (phonetic != null) phonetic.language else cue.romanizationLanguage, null),
                    ),
                )
            }
        }
        return LyricsDocument(trackId, revision, duration, sheet.offsetMs, lines)
    }

    private class Sidecar(sheet: Sheet) {
        private val rows = sheet.cues.filter { it.text.isNotBlank() }.groupBy { it.startMs }
            .mapValues { it.value.iterator() }
        fun take(start: Long?): Cue? = (rows[start] ?: rows[null])?.let { if (it.hasNext()) it.next() else null }
    }

    private fun read(text: String, format: LyricsFormat, preferredLanguage: String?): Sheet {
        val source = text.removePrefix("\uFEFF").trim()
        return when {
            format == LyricsFormat.Ttml || format == LyricsFormat.Auto && source.startsWith('<') && root.containsMatchIn(source) -> readTtml(source, preferredLanguage)
            format == LyricsFormat.Lrc || format == LyricsFormat.Auto && tag.containsMatchIn(source) -> lrc(source)
            else -> Sheet(source.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.map { Cue(it) }.toList())
        }
    }

    private fun lrc(source: String): Sheet {
        // LRC offset is a playback advance: a positive value displays the cue earlier.
        val advance = offset.find(source)?.groupValues?.get(1)?.toIntOrNull()?.toLong() ?: 0L
        val duration = length.find(source)?.groupValues?.get(1)?.let { parseClock(it) }
        val cues = buildList {
            for (row in source.lineSequence()) {
                val times = mutableListOf<Long>()
                var pos = 0
                while (pos < row.length) {
                    if (row[pos].isWhitespace()) { pos++; continue }
                    val match = tag.matchAt(row, pos) ?: break
                    times += lrcTime(match.groupValues[1])
                    pos = match.range.last + 1
                }
                if (times.isEmpty()) continue
                val body = row.substring(pos).trimEnd()
                val spans = mutableListOf<TimedSpan>()
                val text = StringBuilder()
                var from = 0
                // Enhanced LRC may use the square-bracket timestamp for the first word.
                var wordStart: Long? = if (marker.containsMatchIn(body)) times.first() else null
                fun appendUntil(to: Int, end: Long?) {
                    val start = text.length
                    text.append(body, from, to)
                    wordStart?.let { if (start < text.length) spans += TimedSpan(start, text.length, it, end) }
                }
                for (match in marker.findAll(body)) {
                    val time = lrcTime(match.groupValues[1])
                    appendUntil(match.range.first, time)
                    wordStart = time
                    from = match.range.last + 1
                }
                appendUntil(body.length, null)
                val content = text.toString()
                for (time in times) {
                    val shift = time - times.first() - advance
                    add(
                        Cue(
                            text = content,
                            startMs = time - advance,
                            endMs = spans.lastOrNull()?.endMs?.takeIf { it > times.first() }?.plus(shift),
                            spans = spans.map { it.copy(startMs = it.startMs + shift, endMs = it.endMs?.plus(shift)) },
                        ),
                    )
                }
            }
        }
        return Sheet(cues, duration, advance)
    }

    private fun lrcTime(time: String): Long {
        val minutes = time.substringBefore(':').toLong()
        val seconds = time.substringAfter(':').replace(':', '.')
        return minutes * 60_000 + seconds.substringBefore('.').toLong() * 1000 + fractionMs(seconds)
    }
}

private fun fractionMs(time: String) = time.substringAfter('.', "").take(3).padEnd(3, '0').toLong()

/** Absolute media time used by timed-lyrics TTML. Accept clocks, offsets and decimal seconds. */
internal fun parseClock(raw: String): Long? {
    val time = raw.trim()
    if (':' !in time) {
        val unit = time.takeLastWhile { it.isLetter() }
        val scale = when (unit) {
            "ms" -> 1
            "", "s" -> 1000
            "m" -> 60_000
            "h" -> 3_600_000
            else -> return null
        }
        val value = time.dropLast(unit.length).toDoubleOrNull() ?: return null
        return (value * scale).takeIf { it in 0.0..Long.MAX_VALUE.toDouble() }?.let { (it + 0.5).toLong() }
    }
    val parts = time.split(':')
    if (parts.size !in 2..3) return null
    val hours = if (parts.size == 3) parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null else 0
    val minutes = parts[parts.lastIndex - 1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val seconds = parts.last()
    if (!seconds.substringAfter('.', "").all { it in '0'..'9' }) return null
    val whole = seconds.substringBefore('.').toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    return hours * 3_600_000L + minutes * 60_000L + whole * 1000L + fractionMs(seconds)
}

private fun IntArray.lowerBound(value: Int): Int {
    var low = 0
    var high = size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (this[middle] < value) low = middle + 1 else high = middle
    }
    return low
}

private fun Cue.words(startMs: Long, endMs: Long, preserveWordSpacing: Boolean): List<LyricsWord> {
    if (spans.isEmpty()) return emptyList()
    val boundaries = graphemeBoundaries(text)
    return buildList {
        for ((i, span) in spans.withIndex()) {
            val startTime = maxOf(span.startMs, startMs)
            val endTime = minOf(span.endMs ?: spans.getOrNull(i + 1)?.startMs ?: endMs, endMs)
            if (endTime <= startTime || endTime == Long.MAX_VALUE) continue
            var from = span.start
            var to = span.end
            if (!preserveWordSpacing) {
                while (from < to && text[from].isWhitespace()) from++
                while (to > from && text[to - 1].isWhitespace()) to--
                if (from == to) continue
            }
            // A timing mark inside a combining sequence must not split that grapheme.
            // Include untimed separators before this span without adding synthetic timestamps.
            val first = if (preserveWordSpacing) lastOrNull()?.endGrapheme ?: 0 else boundaries.lowerBound(from)
            val last = boundaries.lowerBound(to)
            if (first < last) add(LyricsWord(startTime, endTime, boundaries[first], boundaries[last], first, last))
        }
        if (preserveWordSpacing && isNotEmpty()) {
            val tail = last()
            if (tail.endOffset < text.length) {
                this[lastIndex] = LyricsWord(tail.startMs, tail.endMs, tail.startOffset, text.length,
                    tail.startGrapheme, boundaries.lastIndex)
            }
        }
    }
}

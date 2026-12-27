package dev.mochiplay.applemusic.lyrics

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.Duration

/** The platform supplies local file access and must bound reads to [limit] bytes. */
fun interface SidecarReader {
    suspend fun read(path: String, limit: Int): ByteArray?
}

suspend fun readPlayback(
    id: String,
    paths: List<String> = emptyList(),
    language: String = "",
    reader: SidecarReader? = null,
    catalog: (suspend (String) -> String)? = null,
): List<ResolvedLine> {
    val limit = 4 * 1024 * 1024
    if (reader != null) for (path in paths) {
        val dot = path.lastIndexOf('.').takeIf { it > path.lastIndexOfAny(charArrayOf('/', '\\')) }
        val stem = if (dot == null) path else path.substring(0, dot)
        for (ext in listOf(".ttml", ".lrc")) {
            currentCoroutineContext().ensureActive()
            val raw = reader.read(stem + ext, limit)?.takeIf { it.size <= limit }?.decodeToString() ?: continue
            val lines = try { parsePlayback(raw, language, allowPlain = false) } catch (_: IllegalArgumentException) { continue }
            if (lines.isNotEmpty()) return lines
        }
    }
    currentCoroutineContext().ensureActive()
    return if (catalog != null) parsePlayback(catalog(id), language) else emptyList()
}

fun parsePlayback(raw: String, language: String = "", allowPlain: Boolean = true): List<ResolvedLine> {
    if (isTtml(raw)) {
        val doc = parseTtml(raw)
        if (!allowPlain && (doc.rootTag != "tt" || doc.lines.none { it.hasBegin } || doc.timing == TimingMode.NONE)) return emptyList()
        return resolveLines(doc, language)
    }
    val timed = parseLrc(raw)
    if (timed.isNotEmpty() || !allowPlain) return timed
    return raw.removePrefix("\uFEFF").lines().mapNotNull { it.trim().takeIf(String::isNotEmpty)?.let { row -> ResolvedLine(row) } }
}

private val wordStamp = Regex("""<(\d+:\d+(?:\.\d+)?)>""")

private fun timestampOrNull(raw: String): Duration? = try { parseTimestamp(raw) } catch (_: IllegalArgumentException) { null }

fun parseLrc(raw: String): List<ResolvedLine> {
    val lines = mutableListOf<ResolvedLine>()
    for (row in raw.removePrefix("\uFEFF").lineSequence()) {
        var pos = 0
        val starts = mutableListOf<Duration>()
        while (row.getOrNull(pos) == '[') {
            val end = row.indexOf(']', pos + 1)
            if (end == -1) break
            val stamp = row.substring(pos + 1, end)
            if (':' !in stamp) break
            starts += timestampOrNull(stamp) ?: break
            pos = end + 1
        }
        if (starts.isEmpty()) continue
        val body = row.substring(pos)
        val text = wordStamp.replace(body, "").trim()
        if (text.isEmpty()) continue
        val words = if (starts.size == 1) lrcWords(body) else emptyList()
        for (start in starts) lines += ResolvedLine(text, at = start, end = words.lastOrNull()?.end ?: Duration.ZERO,
            words = words, sung = words.isNotEmpty())
    }
    return lines.sortedBy { it.at }
}

private fun lrcWords(body: String): List<Word> {
    val words = mutableListOf<Word>()
    var pos = 0
    var at = Duration.ZERO
    for (mark in wordStamp.findAll(body)) {
        val next = timestampOrNull(mark.groupValues[1]) ?: return emptyList()
        if (next < at) return emptyList()
        val text = body.substring(pos, mark.range.first)
        if (text.isNotBlank()) {
            if (pos == 0) return emptyList()
            words += Word(at, next, text)
        }
        at = next
        pos = mark.range.last + 1
    }
    // Without a final end marker retain line sync instead of guessing the last duration.
    return if (body.substring(pos).isBlank()) words else emptyList()
}

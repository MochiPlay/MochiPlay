package dev.mochiplay.applemusic.subtitles

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

const val KIND_CC = "cc"
const val KIND_CLCP = "clcp"
const val KIND_WEBVTT = "webvtt"
const val KIND_TX3G = "tx3g"

data class Cue(val start: Duration, val end: Duration, val text: String)

data class Track(
    val language: String = "",
    val name: String = "",
    val kind: String = "",
    val forced: Boolean = false,
    val cues: List<Cue> = emptyList(),
)

/** Trim text, coalesce repeated captions across segment boundaries, and trim overlaps. */
fun normalizeCues(cues: List<Cue>): List<Cue> {
    val sorted = cues.mapNotNull { cue ->
        val text = cue.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        val start = maxOf(Duration.ZERO, cue.start)
        val end = if (cue.end > start) cue.end else start + 2.seconds
        if (text.isEmpty() || !end.isFinite()) null else Cue(start, end, text)
    }.sortedWith(compareBy(Cue::start, Cue::end))
    val result = mutableListOf<Cue>()
    for (cue in sorted) {
        val last = result.lastOrNull()
        if (last != null) {
            if (last.text == cue.text && cue.start <= last.end + 50.milliseconds) {
                if (cue.end > last.end) result[result.lastIndex] = last.copy(end = cue.end)
                continue
            }
            if (last.start < cue.start && cue.start < last.end) {
                result[result.lastIndex] = last.copy(end = cue.start)
            }
        }
        result += cue
    }
    return result
}

fun formatSrt(cues: List<Cue>): String = formatCues(cues, webVtt = false)

fun formatWebVtt(cues: List<Cue>): String = formatCues(cues, webVtt = true)

private fun formatCues(cues: List<Cue>, webVtt: Boolean): String = buildString {
    val clean = normalizeCues(cues)
    if (clean.isEmpty()) return@buildString
    val separator = if (webVtt) '.' else ','
    if (webVtt) append("WEBVTT\n\n")
    clean.forEachIndexed { index, cue ->
        if (!webVtt) appendLine(index + 1)
        append(timestamp(cue.start, separator)).append(" --> ").appendLine(timestamp(cue.end, separator))
        appendLine(cue.text).appendLine()
    }
}

private fun timestamp(time: Duration, separator: Char): String {
    val ms = time.inWholeMilliseconds
    val hours = (ms / 3_600_000).toString().padStart(2, '0')
    val minutes = (ms / 60_000 % 60).toString().padStart(2, '0')
    val seconds = (ms / 1_000 % 60).toString().padStart(2, '0')
    return "$hours:$minutes:$seconds$separator" + (ms % 1000).toString().padStart(3, '0')
}

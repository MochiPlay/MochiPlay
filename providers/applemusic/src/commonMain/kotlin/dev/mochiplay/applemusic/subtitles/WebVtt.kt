package dev.mochiplay.applemusic.subtitles

import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/** Without a paired media origin, cue times remain local even when a timestamp map is present. */
data class WebVttOptions(
    val mediaOrigin: Duration? = null,
    val maxDuration: Duration = Duration.ZERO,
)

fun mergeWebVttSegments(segments: List<String>, options: WebVttOptions = WebVttOptions()): List<Cue> =
    normalizeCues(segments.flatMap { parseWebVtt(it, options) })

fun parseWebVtt(body: String, options: WebVttOptions = WebVttOptions()): List<Cue> {
    val lines = body.removePrefix("\uFEFF").lines()
    val base = options.mediaOrigin?.let { (it.toDouble(DurationUnit.SECONDS) * 90_000).roundToLong() }
    val limit = options.maxDuration.inWholeMilliseconds.takeIf { it > 0 } ?: Long.MAX_VALUE
    val cues = mutableListOf<Cue>()
    var map: TimestampMap? = null
    var i = 0
    while (i < lines.size) {
        val line = lines[i++].trim()
        when {
            line.isEmpty() || line.startsWith("WEBVTT") || line.startsWith("Kind:") ||
                line.startsWith("Language:") -> continue
            line.startsWith("X-TIMESTAMP-MAP") -> {
                map = parseMap(line) ?: map
                continue
            }
            isMetadata(line) -> {
                while (i < lines.size && lines[i].isNotBlank()) i++
                continue
            }
        }
        // Cue identifiers and unknown headers are skipped until a timing line is reached.
        val (localStart, localEnd) = timing(line) ?: continue
        // Some Apple tracks put a single blank line before the payload. Don't consume
        // a new cue (including its optional identifier) or a metadata block instead.
        if (i + 1 < lines.size && lines[i].isBlank() && lines[i + 1].isNotBlank() &&
            !isMetadata(lines[i + 1].trim()) && timing(lines[i + 1]) == null &&
            (i + 2 >= lines.size || timing(lines[i + 2]) == null)
        ) i++
        val text = buildString {
            while (i < lines.size && lines[i].isNotBlank()) {
                val clean = cleanLine(lines[i++])
                if (clean.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(clean)
                }
            }
        }
        if (text.isEmpty()) continue
        val start = if (map != null && base != null) map.rebase(localStart, base) else localStart
        val end = if (map != null && base != null) map.rebase(localEnd, base) else localEnd
        val from = maxOf(0L, start)
        val to = minOf(limit, end)
        if (from < to) cues += Cue(from.milliseconds, to.milliseconds, text)
    }
    return normalizeCues(cues)
}

private fun isMetadata(line: String): Boolean =
    line.startsWith("NOTE") || line.startsWith("STYLE") || line.startsWith("REGION")

private val vttTag = Regex("<[^>]+>")

private fun cleanLine(line: String): String = vttTag.replace(line, "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&nbsp;", " ").replace("&lrm;", "").replace("&rlm;", "").trim()

private fun timing(line: String): Pair<Long, Long>? {
    val arrow = line.indexOf("-->")
    if (arrow < 0) return null
    val start = timestampMs(line.substring(0, arrow).trim()) ?: return null
    val end = timestampMs(line.substring(arrow + 3).trimStart().takeWhile { !it.isWhitespace() }) ?: return null
    return start to end
}

private const val MAX_TIMESTAMP_MS = Long.MAX_VALUE / 1_000_000

private fun timestampMs(raw: String): Long? {
    val fields = raw.replace(',', '.').split(':', limit = 4)
    if (fields.size !in 2..3) return null
    fun digits(value: String) = value.isNotEmpty() && value.all { it in '0'..'9' }
    val fraction = fields.last().substringAfter('.', "0")
    if (!digits(fraction)) return null
    var total = 0L
    for (i in fields.indices) {
        val field = if (i == fields.lastIndex) fields[i].substringBefore('.') else fields[i]
        if (!digits(field)) return null
        val value = field.toLongOrNull() ?: return null
        if (value > MAX_TIMESTAMP_MS / 1000 - total * 60) return null
        total = total * 60 + value
    }
    val ms = total * 1000 + fraction.take(3).padEnd(3, '0').toInt()
    return ms.takeIf { it <= MAX_TIMESTAMP_MS }
}

private const val MPEGTS_MOD = 1L shl 33

private data class TimestampMap(val localMs: Long, val mpegTs: Long) {
    fun rebase(cueMs: Long, origin: Long): Long {
        // Use the nearest signed difference on the wrapping 33-bit, 90 kHz clock.
        val ticks = mpegTs % MPEGTS_MOD + (cueMs - localMs) * 90 - origin % MPEGTS_MOD
        val delta = ((ticks + MPEGTS_MOD / 2) and (MPEGTS_MOD - 1)) - MPEGTS_MOD / 2
        return (delta + if (delta < 0) -45 else 45) / 90
    }
}

private fun parseMap(line: String): TimestampMap? {
    var local: Long? = null
    var mpegTs: Long? = null
    for (part in line.substringAfter('=', "").split(',')) {
        val value = part.substringAfter(':', "").trim()
        when (part.substringBefore(':').trim().uppercase()) {
            "LOCAL" -> local = timestampMs(value) ?: local
            "MPEGTS" -> mpegTs = value.toLongOrNull() ?: mpegTs
        }
    }
    return TimestampMap(local ?: return null, mpegTs ?: return null)
}

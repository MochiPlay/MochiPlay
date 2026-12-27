package dev.mochiplay.lyrics

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The running clock invalidates only word/dot draw passes. The list reads [focus] at boundaries. */
internal class Timeline(document: LyricsDocument, initial: LyricsPlayback) {
    class Row(val line: LyricsLine?, val start: Long, val end: Long)
    data class Focus(val anchor: Int, val singing: Set<Int>)

    val rows = buildList {
        // Scan the union of all voices, not the tail of whichever voice most recently began.
        var coveredUntil = 0L
        for (line in document.lines) {
            val start = line.startMs ?: -1L
            val end = line.endMs ?: -1L
            if (start - coveredUntil >= 3_000) add(Row(null, coveredUntil, start))
            add(Row(line, start, end))
            coveredUntil = maxOf(coveredUntil, end)
        }
        val duration = document.durationMs
        if (document.isSynced && duration != null && duration - coveredUntil >= 3_000) {
            add(Row(null, coveredUntil, duration))
        }
    }
    val time = mutableLongStateOf(0)
    var focus by mutableStateOf(Focus(0, emptySet()))
        private set

    private val duration = document.durationMs ?: Long.MAX_VALUE
    private val prefixEnd = LongArray(rows.size)
    private var nextStart = 0
    private var nextChange = 0L
    private var serial = initial.seekSerial

    init {
        for (i in rows.indices) prefixEnd[i] = maxOf(rows[i].end, if (i == 0) 0 else prefixEnd[i - 1])
        if (document.isSynced) update(initial)
    }

    /** Plain lines and gaps need no frames until the next cue. */
    fun untilFrameMs(): Long {
        val now = time.longValue
        if (now >= duration) return Long.MAX_VALUE
        for (i in focus.singing) {
            val line = rows[i].line
            if (line == null || line.words.isNotEmpty()) return 0L
        }
        return minOf(nextChange, duration) - now
    }

    fun update(sample: LyricsPlayback) {
        val now = sample.positionAt().coerceAtMost(duration)
        val last = time.longValue
        time.longValue = now
        val seek = serial != sample.seekSerial || now < last || now - last > 1_500
        if (!seek && now < nextChange) return
        serial = sample.seekSerial

        val active = mutableSetOf<Int>()
        if (seek) {
            // Binary-search the first interval that may still be open before this seek.
            var lo = 0
            var hi = rows.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (prefixEnd[mid] <= now) lo = mid + 1 else hi = mid
            }
            nextStart = lo
        } else {
            for (i in focus.singing) if (now < rows[i].end) active += i
        }
        while (nextStart < rows.size && rows[nextStart].start <= now) {
            if (now < rows[nextStart].end) active += nextStart
            nextStart++
        }
        nextChange = rows.getOrNull(nextStart)?.start ?: Long.MAX_VALUE
        for (i in active) nextChange = minOf(nextChange, rows[i].end)
        // Keep simultaneous parts together; don't jump down to a backing syllable on its entrance.
        val anchor = active.firstOrNull { rows[it].line?.voice != LyricsVoice.Background }
            ?: active.firstOrNull()
            ?: if (seek) (nextStart - 1).coerceAtLeast(0) else focus.anchor
        focus = Focus(anchor, active)
    }
}

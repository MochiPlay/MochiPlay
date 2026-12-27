package dev.mochiplay.applemusic.subtitles

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** One Field 1 pair. Sequence order breaks ties between packets with identical PTS. */
data class Cea608Packet(val pts: Duration, val seq: Int, val b1: Int, val b2: Int)

fun decodeCea608(packets: List<Cea608Packet>): List<Cue> = decodeCea608Bounded(packets, null)

internal fun decodeCea608Bounded(packets: List<Cea608Packet>, maxEnd: Duration?): List<Cue> {
    if (packets.isEmpty()) return emptyList()
    val sorted = packets.sortedWith(compareBy(Cea608Packet::pts, Cea608Packet::seq))
    val decoder = Cea608Decoder()
    for (packet in sorted) decoder.feed(packet.pts, packet.b1, packet.b2)
    val lastPts = sorted.last().pts
    return if (maxEnd == null) decoder.flush(lastPts + 3.seconds) else decoder.finishRun(lastPts, maxEnd)
}

private const val ROWS = 15
private const val COLS = 32
private const val SPECIAL = "®°½¿™¢£♪à èâêîôû"
private const val EXTENDED_12 = "ÁÉÓÚÜü‘¡*'—©℠•“”ÀÂÇÈÊËëÎÏïÔÙùÛ«»"
private const val EXTENDED_13 = "ÃãÍÌìÒòÕõ{}\\^_|~ÄäÖöß¥¤│ÅåØø┌┐└┘"
private val pacRows = intArrayOf(10, 0, 2, 11, 13, 4, 6, 8)

private fun basicChar(value: Int): Char = when (value) {
    0x2a -> 'á'
    0x5c -> 'é'
    0x5e -> 'í'
    0x5f -> 'ó'
    0x60 -> 'ú'
    0x7b -> 'ç'
    0x7c -> '÷'
    0x7d -> 'Ñ'
    0x7e -> 'ñ'
    0x7f -> '█'
    else -> value.toChar()
}

private class Screen {
    val rows = Array(ROWS) { CharArray(COLS) { ' ' } }

    fun clear() = rows.forEach { it.fill(' ') }

    fun rollUp(base: Int, count: Int) {
        val top = maxOf(0, base - count + 1)
        for (i in 0 until top) rows[i].fill(' ')
        for (i in top until base) rows[i + 1].copyInto(rows[i])
        rows[base].fill(' ')
    }

    fun text(): String = buildString {
        for (row in rows) {
            val line = row.concatToString().trim()
            if (line.isEmpty()) continue
            if (isNotEmpty()) append('\n')
            append(line)
        }
    }
}

/** Stateful CC1 decoder. Feed pairs in presentation order, then flush at the media end. */
class Cea608Decoder {
    private enum class Mode { POP_ON, PAINT_ON, ROLL_UP }

    private var displayed = Screen()
    private var pending = Screen()
    private var mode = Mode.POP_ON
    private val target get() = if (mode == Mode.POP_ON) pending else displayed
    private var rollRows = 2
    private var row = ROWS - 1
    private var column = 0
    private var cc2 = false
    private var lastControl = -1
    private var activeText = ""
    private var activeStart = Duration.ZERO
    private val cues = mutableListOf<Cue>()

    fun feed(pts: Duration, b1: Int, b2: Int) {
        val first = b1 and 0x7f
        val second = b2 and 0x7f
        if (first == 0 && second == 0) return
        if (first in 0x10..0x1f) {
            // Each control is normally sent twice. Only suppress its immediate duplicate.
            val control = (first shl 8) or second
            if (control == lastControl) {
                lastControl = -1
                return
            }
            lastControl = control
            cc2 = first and 8 != 0
            if (!cc2) handleControl(pts, first, second)
            return
        }
        lastControl = -1
        if (cc2 || first in 1..15) return
        if (first >= 0x20) write(basicChar(first))
        if (second >= 0x20) write(basicChar(second))
        if (mode != Mode.POP_ON) update(pts)
    }

    fun flush(endTime: Duration): List<Cue> {
        closeCue(if (endTime > activeStart) endTime else activeStart + 2.seconds)
        return normalizeCues(cues)
    }

    /** A seek gap is a hard boundary; never create a default-length cue past that point. */
    internal fun finishRun(lastPts: Duration, maxEnd: Duration): List<Cue> {
        closeCue(minOf(maxEnd, if (lastPts > activeStart) lastPts else lastPts + 3.seconds))
        return normalizeCues(cues)
    }

    private fun closeCue(end: Duration) {
        if (activeText.isNotEmpty() && end > activeStart) cues += Cue(activeStart, end, activeText)
        activeText = ""
    }

    private fun update(pts: Duration) {
        val text = displayed.text()
        if (text == activeText) return
        closeCue(pts)
        activeText = text
        activeStart = pts
    }

    private fun write(char: Char) {
        target.rows[row][column] = char
        if (column < COLS - 1) column++
    }

    private fun handleControl(pts: Duration, first: Int, second: Int) {
        if (second >= 0x40) {
            // Preamble address code: the high row bit selects the second of a pair of rows.
            val high = (second shr 5) and 1
            if (first == 0x10 && high == 1) return
            row = pacRows[first and 7] + high
            column = if (second and 0x10 == 0) 0 else ((second shr 1) and 7) * 4
            return
        }
        when (first) {
            0x11 -> when (second) {
                in 0x20..0x2f -> write(' ') // Mid-row styles occupy one cell.
                in 0x30..0x3f -> {
                    write(SPECIAL[second - 0x30])
                    if (mode != Mode.POP_ON) update(pts)
                }
            }
            0x12, 0x13 -> if (second in 0x20..0x3f) {
                // Extended glyphs replace their preceding ASCII approximation.
                if (column > 0) column--
                val table = if (first == 0x12) EXTENDED_12 else EXTENDED_13
                write(table[second - 0x20])
                if (mode != Mode.POP_ON) update(pts)
            }
            0x14 -> command(pts, second)
            0x17 -> if (second in 0x21..0x23) column = minOf(COLS - 1, column + second - 0x20)
        }
    }

    private fun command(pts: Duration, code: Int) {
        when (code) {
            0x20 -> mode = Mode.POP_ON
            0x21 -> if (column > 0) {
                column--
                target.rows[row][column] = ' '
            }
            0x24 -> {
                target.rows[row].fill(' ', column)
                if (mode != Mode.POP_ON) update(pts)
            }
            in 0x25..0x27 -> {
                mode = Mode.ROLL_UP
                rollRows = code - 0x23
                if (row < rollRows - 1) row = ROWS - 1
                column = 0
            }
            0x29 -> mode = Mode.PAINT_ON
            0x2c -> {
                displayed.clear()
                update(pts)
            }
            0x2d -> if (mode == Mode.ROLL_UP) {
                displayed.rollUp(row, rollRows)
                column = 0
                update(pts)
            }
            0x2e -> pending.clear()
            0x2f -> {
                mode = Mode.POP_ON
                val previous = displayed
                displayed = pending
                pending = previous
                update(pts)
            }
        }
    }
}

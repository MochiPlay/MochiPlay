package dev.mochiplay.lyrics

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import kotlin.math.round

internal expect fun DrawScope.drawSweep(layout: TextLayoutResult, brush: Brush, shadow: Shadow?, bounds: Rect)

/** Keep one shaped, accessible paragraph. Only the draw pass observes playback frames. */
@Composable
internal fun SingingText(
    line: LyricsLine,
    time: LongState,
    active: Boolean,
    textStyle: TextStyle,
    style: LyricsStyle,
    text: AnnotatedString = AnnotatedString(line.text),
) {
    if (!active || line.words.isEmpty()) {
        BasicText(text, Modifier.fillMaxWidth(), style = textStyle)
        return
    }
    var result by remember(line, text, textStyle) { mutableStateOf<TextLayoutResult?>(null) }
    val measurer = rememberTextMeasurer()
    val highlight = remember(line, text, time, textStyle, style, measurer) {
        Modifier.drawWithCache {
            val layout = result ?: return@drawWithCache onDrawWithContent { drawContent() }
            val karaoke = KaraokeLayout(line, layout, style, measurer, 30.dp.toPx(), 2.dp.toPx(), 5.dp.toPx())
            onDrawWithContent { with(karaoke) { drawLyrics(time.longValue) } }
        }
    }
    BasicText(
        text,
        Modifier.fillMaxWidth().then(highlight),
        style = textStyle,
        onTextLayout = { result = it },
    )
}

/** A physical fragment has two coordinates: its clip on screen, and distance in singing order.
 * They differ after wrapping, in RTL runs and at untimed spaces/punctuation. */
private class Fragment(
    val word: Int,
    val letter: Int,
    val rtl: Boolean,
    val offset: Float,
    val left: Float,
    var right: Float,
    val onset: Long,
    val note: HeldNote?,
    val glyph: TextLayoutResult?,
) {
    var clipLeft = left
    var clipRight = right
    var scalePivot = 0f
    var scaleDelta = 0f
}

private class VisualLine(val top: Float, val baseline: Float, val bottom: Float) {
    val fragments = mutableListOf<Fragment>()
}

internal class KaraokeLayout(
    private val line: LyricsLine,
    private val layout: TextLayoutResult,
    private val style: LyricsStyle,
    measurer: TextMeasurer,
    feather: Float,
    private val lift: Float,
    private val glow: Float,
) {
    private val lit = style.color.copy(alpha = style.color.alpha * if (style.highContrast) 1f else 0.94f)
    private val unlit = style.color.copy(alpha = style.color.alpha * if (style.highContrast) 0.72f else 0.18f)
    private val forward = listOf(lit, unlit)
    private val reverse = listOf(unlit, lit)
    private val rows = Array(layout.lineCount) { index ->
        // Expanding every clip vertically draws neighboring wrapped lines twice.
        VisualLine(layout.getLineTop(index), layout.getLineBaseline(index), layout.getLineBottom(index))
    }
    private val sweep: Sweep
    private val edgeCache = FloatArray(line.words.size) { Float.NaN }
    private var edgePosition = Long.MIN_VALUE

    init {
        val boundaries = graphemeBoundaries(line.text)
        val widths = FloatArray(line.words.size)
        line.words.forEachIndexed { index, word ->
            val count = word.endGrapheme - word.startGrapheme
            val note = if (style.reduceMotion) null else HeldNote.forWord(line, word)
            for (glyph in word.startGrapheme until word.endGrapheme) {
                val from = boundaries[glyph]
                val char = line.text[from]
                if (char == '\n' || char == '\r') continue
                val rowIndex = layout.getLineForOffset(from)
                if (from >= layout.getLineEnd(rowIndex, visibleEnd = true)) continue
                val row = rows[rowIndex]
                val box = layout.getBoundingBox(from)
                if (box.width <= 0f) continue
                val rtl = layout.getBidiRunDirection(from) == ResolvedTextDirection.Rtl
                val letter = glyph - word.startGrapheme
                val split = char in '\u3400'..'\u9FFF' || char in '\u3040'..'\u30FF' || char in '\uAC00'..'\uD7AF'
                val onset = word.startMs + if (split) (word.endMs - word.startMs) * letter / count else 0L
                val previous = row.fragments.lastOrNull()
                if (note == null && !rtl && previous != null && !previous.rtl && previous.word == index &&
                    previous.onset == onset && box.left >= previous.left) {
                    previous.right = maxOf(previous.right, box.right)
                    widths[index] = previous.offset + previous.right - previous.left
                } else {
                    // Measure only eligible held letters. An isolated glyph can glow outside its
                    // bounds without bleeding the adjacent letters through a paragraph clip.
                    val isolated = note?.let {
                        measurer.measure(
                            layout.layoutInput.text.subSequence(from, boundaries[glyph + 1]),
                            layout.layoutInput.style,
                        )
                    }
                    row.fragments += Fragment(index, letter, rtl, widths[index], box.left, box.right, onset, note, isolated)
                    widths[index] += box.width
                }
            }
        }
        sweep = Sweep(line.words, widths, feather)
        for (row in rows) {
            val parts = row.fragments
            if (parts.isEmpty()) continue
            // Untimed punctuation follows the nearest timed fragment. Do not add its pixels to
            // the word's duration or cut a glyph at the edge of the paragraph.
            parts.sortBy { it.left }
            parts.first().clipLeft = -glow
            for (i in 1 until parts.size) {
                val boundary = round((parts[i - 1].right + parts[i].left) * 0.5f)
                parts[i - 1].clipRight = boundary
                parts[i].clipLeft = boundary
            }
            parts.last().clipRight = layout.size.width + glow
            // Only the physical run can grow. Sweep offsets include all previous rows of a
            // wrapped word, so using them as a scale origin would push later rows off screen.
            var start = 0
            while (start < parts.size) {
                val first = parts[start]
                var end = start + 1
                while (end < parts.size && parts[end].word == first.word) end++
                val note = first.note
                if (note != null) {
                    val last = parts[end - 1]
                    val width = last.right - first.left
                    val roomLeft = (first.left - first.clipLeft.coerceAtLeast(0f)).coerceAtLeast(0f)
                    val roomRight = (last.clipRight.coerceAtMost(layout.size.width.toFloat()) - last.right).coerceAtLeast(0f)
                    val growth = minOf(width * note.scaleDelta, roomLeft + roomRight)
                    if (growth > 0f) {
                        val left = minOf(roomLeft, maxOf(growth / 2, growth - roomRight))
                        for (i in start until end) {
                            parts[i].scalePivot = first.left + width * left / growth
                            parts[i].scaleDelta = growth / width
                        }
                    }
                }
                start = end
            }
        }
    }

    private fun edge(word: Int, position: Long): Float {
        if (position != edgePosition) {
            edgeCache.fill(Float.NaN)
            edgePosition = position
        }
        val cached = edgeCache[word]
        if (!cached.isNaN()) return cached
        return sweep.edge(word, position).also { edgeCache[word] = it }
    }

    fun DrawScope.drawLyrics(position: Long) {
        // A wrapped word can have many fragments. Reuse its sweep within a frame instead of
        // repeatedly walking the connected timestamp chain for every grapheme fragment.
        for (row in rows) {
            val parts = row.fragments
            if (parts.isEmpty()) {
                clipRect(top = row.top, bottom = row.bottom) { drawText(layout, color = unlit) }
                continue
            }
            var i = 0
            while (i < parts.size) {
                val part = parts[i++]
                val end = line.words[part.word].endMs
                val elapsed = position - part.onset
                val raised = !style.reduceMotion && elapsed >= 1_200
                val sung = position >= end
                val distance = edge(part.word, position) - sweep.offsets[part.word] - part.offset
                val half = sweep.feather * 0.5f
                val color = when {
                    style.reduceMotion -> if (elapsed >= 0) lit else unlit
                    distance <= -half -> unlit
                    distance >= part.right - part.left + half -> lit
                    else -> null
                }
                val amount = if (style.reduceMotion) 0f else syllableLift(elapsed)
                val strength = part.note?.strength(elapsed, part.letter) ?: 0f
                val zoom = 1f + strength * part.scaleDelta
                val shadow = if (strength > 0.01f) Shadow(
                    color = lit.copy(alpha = lit.alpha * strength * 0.5f),
                    blurRadius = glow,
                ) else null

                // Collapse settled runs: long CJK lines need just a prefix, the moving letters
                // and a suffix, not a full paragraph draw per syllable on every frame.
                var right = part.clipRight
                if (color != null && (style.reduceMotion || (raised && sung) || elapsed < 0)) {
                    while (i < parts.size) {
                        val next = parts[i]
                        val age = position - next.onset
                        if (style.reduceMotion) {
                            if ((age >= 0) != (color == lit)) break
                        } else if (color == lit) {
                            if (age < 1_200 || position < line.words[next.word].endMs ||
                                edge(next.word, position) < sweep.offsets[next.word] + next.offset + next.right - next.left + half) break
                        } else if (age >= 0 || edge(next.word, position) > sweep.offsets[next.word] + next.offset - half) break
                        right = next.clipRight
                        i++
                    }
                }
                val isolated = if (strength > 0f) part.glyph else null
                val center = (part.left + part.right) * 0.5f
                val origin = if (isolated == null) Offset.Zero else Offset(
                    center - isolated.size.width * 0.5f, row.baseline - isolated.firstBaseline,
                )
                val edge = if (part.rtl) part.right - distance else part.left + distance
                withTransform({
                    translate(0f, -lift * amount)
                    if (isolated == null) {
                        clipRect(part.clipLeft, row.top, right, row.bottom)
                    } else {
                        scale(zoom, zoom, Offset(part.scalePivot, row.baseline))
                    }
                    translate(origin.x, origin.y)
                }) {
                    val source = isolated ?: layout
                    if (color != null) {
                        drawText(source, color = color, shadow = shadow)
                    } else {
                        val x = edge - origin.x
                        val brush = Brush.horizontalGradient(if (part.rtl) reverse else forward, x - half, x + half)
                        val bounds = if (isolated == null) Rect(part.clipLeft, row.top, right, row.bottom)
                        else Rect(-glow * 3, -glow * 3, source.size.width + glow * 3, source.size.height + glow * 3)
                        drawSweep(source, brush, shadow, bounds)
                    }
                }
            }
        }
    }
}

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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import kotlin.math.round

/** Keep one shaped, accessible paragraph. Only the draw pass observes playback frames. */
@Composable
internal fun SingingText(
    line: LyricsLine,
    time: LongState,
    active: Boolean,
    textStyle: TextStyle,
    style: LyricsStyle,
) {
    if (!active || line.words.isEmpty()) {
        BasicText(line.text, Modifier.fillMaxWidth(), style = textStyle)
        return
    }
    var result by remember(line, textStyle) { mutableStateOf<TextLayoutResult?>(null) }
    val measurer = rememberTextMeasurer()
    val highlight = remember(line, time, textStyle, style, measurer) {
        Modifier.drawWithCache {
            val layout = result ?: return@drawWithCache onDrawWithContent { drawContent() }
            val karaoke = KaraokeLayout(line, layout, style, measurer, 30.dp.toPx(), 2.dp.toPx(), 5.dp.toPx())
            onDrawWithContent { with(karaoke) { drawLyrics(time.longValue) } }
        }
    }
    BasicText(
        line.text,
        Modifier.fillMaxWidth().then(highlight),
        style = textStyle.copy(color = Color.Transparent),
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
}

private class VisualLine(val top: Float, val baseline: Float, val bottom: Float) {
    val fragments = mutableListOf<Fragment>()
}

private class KaraokeLayout(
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
                        measurer.measure(line.text.substring(from, boundaries[glyph + 1]), layout.layoutInput.style)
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
        }
    }

    fun DrawScope.drawLyrics(position: Long) {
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
                val distance = sweep.edge(part.word, position) - sweep.offsets[part.word] - part.offset
                val half = sweep.feather * 0.5f
                val color = when {
                    style.reduceMotion -> if (elapsed >= 0) lit else unlit
                    distance <= -half -> unlit
                    distance >= part.right - part.left + half -> lit
                    else -> null
                }
                val amount = if (style.reduceMotion) 0f else syllableLift(elapsed)
                val strength = part.note?.strength(elapsed, part.letter) ?: 0f
                val zoom = 1f + strength * (part.note?.scaleDelta ?: 0f)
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
                                sweep.edge(next.word, position) < sweep.offsets[next.word] + next.offset + next.right - next.left + half) break
                        } else if (age >= 0 || sweep.edge(next.word, position) > sweep.offsets[next.word] + next.offset - half) break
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
                        // Expand the letter spacing around the word's center as its glyphs grow.
                        val width = sweep.offsets[part.word + 1] - sweep.offsets[part.word]
                        val start = part.left - part.offset
                        val pivot = when {
                            start < width * 0.07f -> 0f
                            start + width * 1.07f > layout.size.width -> width
                            else -> width * 0.5f
                        }
                        val shift = (center - start - pivot) * (zoom - 1f)
                        translate(shift, 0f)
                        scale(zoom, zoom, Offset(center, row.baseline))
                    }
                    translate(origin.x, origin.y)
                }) {
                    val source = isolated ?: layout
                    if (color != null) {
                        drawText(source, color = color, shadow = shadow)
                    } else {
                        val x = edge - origin.x
                        val brush = Brush.horizontalGradient(if (part.rtl) reverse else forward, x - half, x + half)
                        // The layout's transparent BasicText color would otherwise zero the brush alpha.
                        drawText(source, brush = brush, alpha = 1f, shadow = shadow)
                    }
                }
            }
        }
    }
}

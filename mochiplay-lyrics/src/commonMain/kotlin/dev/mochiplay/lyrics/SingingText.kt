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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Keep the original paragraph shaping, font fallback, accessibility text and line breaks. */
@Composable
internal fun SingingText(
    line: LyricsLine,
    time: LongState,
    active: Boolean,
    textStyle: TextStyle,
    style: LyricsStyle,
) {
    var result by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val highlight = if (!active || line.words.isEmpty()) Modifier else Modifier.drawWithCache {
        val layout = result ?: return@drawWithCache onDrawWithContent { drawContent() }
        val words = line.words.map { WordGeometry(it, layout) }
        val lit = style.color
        val unlit = lit.copy(alpha = lit.alpha * if (style.highContrast) .73f else .47f)
        val forward = listOf(lit, unlit)
        val reverse = listOf(unlit, lit)
        val feather = textStyle.fontSize.toPx() * .14f
        val maxLift = if (style.reduceMotion) 0f else 1.55.dp.toPx()
        val started = Path()
        val complete = Path()
        // Only the draw phase observes the clock. Geometry lives for the measured paragraph.
        onDrawWithContent {
            val position = time.longValue
            started.reset()
            complete.reset()
            for (word in words) {
                if (position >= word.timing.startMs) started.addPath(word.mask)
                if (position >= word.timing.endMs) complete.addPath(word.mask)
            }
            clipPath(started, ClipOp.Difference) { drawText(layout, color = unlit) }
            if (!complete.isEmpty) clipPath(complete) { drawText(layout, color = lit) }
            for (word in words) {
                val stamp = word.timing
                if (position < stamp.startMs || position >= stamp.endMs) continue
                val duration = stamp.endMs - stamp.startMs
                val progress = (position - stamp.startMs).toFloat() / duration
                val lift = maxLift * sin(PI.toFloat() * progress) * (duration / 550f).coerceAtMost(1f)
                // Advance in logical reading order, including wraps and opposite-direction runs.
                var distance = progress * (word.width + feather * 2) - feather
                for (run in word.runs) {
                    val bounds = run.bounds
                    val edge = if (run.rtl) bounds.right - distance else bounds.left + distance
                    translate(top = -lift) {
                        clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
                            when {
                                distance <= -feather -> drawText(layout, color = unlit)
                                distance >= bounds.width + feather -> drawText(layout, color = lit)
                                else -> drawText(
                                    layout,
                                    brush = Brush.horizontalGradient(if (run.rtl) reverse else forward,
                                        startX = edge - feather, endX = edge + feather),
                                )
                            }
                        }
                    }
                    distance -= bounds.width
                }
            }
        }
    }
    BasicText(
        line.text,
        Modifier.fillMaxWidth().then(highlight),
        style = textStyle,
        onTextLayout = { result = it },
    )
}

private class WordGeometry(val timing: LyricsWord, layout: TextLayoutResult) {
    class Run(val bounds: Rect, val rtl: Boolean)
    val runs = mutableListOf<Run>()
    val mask = Path()
    var width = 0f
        private set

    init {
        val text = layout.layoutInput.text.text
        var from = timing.startOffset
        while (from < timing.endOffset) {
            if (text[from] == '\n' || text[from] == '\r') { from++; continue }
            val direction = layout.getBidiRunDirection(from)
            val lineEnd = minOf(timing.endOffset, layout.getLineEnd(layout.getLineForOffset(from)))
            var to = from + 1
            while (to < lineEnd && text[to] != '\n' && text[to] != '\r' && layout.getBidiRunDirection(to) == direction) to++
            // Use the shaped selection geometry, not per-code-point width estimates. This also
            // handles ligatures, combining marks and platform-specific surrogate-pair metrics.
            val bounds = layout.getPathForRange(from, to).getBounds()
            if (!bounds.isEmpty) {
                runs += Run(bounds, direction == ResolvedTextDirection.Rtl)
                mask.addRect(bounds)
                width += bounds.width
            }
            from = to
        }
    }
}

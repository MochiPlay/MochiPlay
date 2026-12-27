package dev.mochiplay.lyrics

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import kotlin.time.TimeSource

// The mingw paragraph backend only forwards solid colors to Skia. A text brush
// falls back to the layout color, dropping the sweep (or the entire glyph).
internal actual fun DrawScope.drawSweep(layout: TextLayoutResult, brush: Brush, shadow: Shadow?, bounds: Rect) {
    val canvas = drawContext.canvas.skiaCanvas
    canvas.saveLayer(bounds.left, bounds.top, bounds.right, bounds.bottom, null)
    try {
        drawText(layout, color = Color.White, shadow = shadow)
        drawRect(brush, topLeft = bounds.topLeft, size = bounds.size, blendMode = BlendMode.SrcIn)
    } finally {
        canvas.restore()
    }
}

private val lyricsClockOrigin = TimeSource.Monotonic.markNow()

actual fun lyricsNowNanos(): Long = lyricsClockOrigin.elapsedNow().inWholeNanoseconds

/**
 * Returns UTF-16 boundaries for extended grapheme clusters used by timed ranges.
 * This covers combining marks, variation selectors, emoji modifiers, keycaps,
 * regional-indicator flags and ZWJ emoji sequences without platform allocation.
 */
internal actual fun graphemeBoundaries(text: String): IntArray {
    if (text.isEmpty()) return intArrayOf(0)
    val boundaries = IntArray(text.length + 1)
    var count = 1
    var index = 0
    var regionalIndicators = 0
    while (index < text.length) {
        val first = codePointAt(text, index)
        index += codePointWidth(first)
        regionalIndicators = if (isRegionalIndicator(first)) 1 else 0
        while (index < text.length) {
            val cp = codePointAt(text, index)
            when {
                isExtend(cp) || cp == 0x20E3 -> index += codePointWidth(cp)
                cp == 0x200D -> {
                    index += 1
                    if (index < text.length) {
                        val next = codePointAt(text, index)
                        index += codePointWidth(next)
                    }
                }
                isRegionalIndicator(cp) && regionalIndicators % 2 == 1 -> {
                    index += codePointWidth(cp)
                    regionalIndicators++
                }
                else -> break
            }
        }
        boundaries[count++] = index
    }
    return boundaries.copyOf(count)
}

private fun codePointAt(text: String, index: Int): Int {
    val first = text[index].code
    if (first !in 0xD800..0xDBFF || index + 1 >= text.length) return first
    val second = text[index + 1].code
    if (second !in 0xDC00..0xDFFF) return first
    return 0x10000 + ((first - 0xD800) shl 10) + second - 0xDC00
}

private fun codePointWidth(codePoint: Int): Int = if (codePoint > 0xFFFF) 2 else 1
private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF
private fun isExtend(codePoint: Int): Boolean =
    codePoint in 0x0300..0x036F ||
        codePoint in 0x0483..0x0489 ||
        codePoint in 0x0591..0x05BD || codePoint == 0x05BF || codePoint in 0x05C1..0x05C2 ||
        codePoint in 0x0610..0x061A || codePoint in 0x064B..0x065F || codePoint == 0x0670 ||
        codePoint in 0x06D6..0x06ED ||
        codePoint in 0x0900..0x0903 || codePoint in 0x093A..0x094F || codePoint in 0x0951..0x0957 ||
        codePoint in 0x0981..0x0983 || codePoint in 0x09BC..0x09CD ||
        codePoint in 0x0E31..0x0E4E || codePoint in 0x0EB1..0x0ECD ||
        codePoint in 0x1AB0..0x1AFF || codePoint in 0x1DC0..0x1DFF ||
        codePoint in 0x20D0..0x20FF || codePoint in 0x3099..0x309A ||
        codePoint in 0xFF9E..0xFF9F || codePoint in 0xFE00..0xFE0F ||
        codePoint in 0xFE20..0xFE2F || codePoint in 0x1F3FB..0x1F3FF ||
        codePoint in 0xE0100..0xE01EF

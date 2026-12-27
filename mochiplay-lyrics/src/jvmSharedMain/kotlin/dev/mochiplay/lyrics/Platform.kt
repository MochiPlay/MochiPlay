package dev.mochiplay.lyrics

import java.text.BreakIterator
import java.util.Locale

actual fun lyricsNowNanos(): Long = System.nanoTime()

internal actual fun graphemeBoundaries(text: String): IntArray {
    val result = IntArray(text.length + 1)
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    var count = 1
    var index = iterator.next()
    while (index != BreakIterator.DONE) {
        // Older Android iterators may split emoji modifiers or ZWJ sequences.
        val isJoined = index < text.length && (text[index - 1] == '\u200D' || text[index] == '\u200D' ||
            Character.codePointAt(text, index) in 0x1F3FB..0x1F3FF)
        if (!isJoined) result[count++] = index
        index = iterator.next()
    }
    return result.copyOf(count)
}

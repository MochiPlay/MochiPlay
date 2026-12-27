package dev.mochiplay.lyrics

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FloatSpringSpec

// Evaluate from media time, never from an animator's wall clock. Seeking into a held note
// therefore produces the same frame as playing through it, also after a pause or speed change.
private val liftSpring = FloatSpringSpec(dampingRatio = 0.93f, stiffness = 25f)
private val emphasisEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

internal fun syllableLift(elapsedMs: Long): Float = when {
    elapsedMs <= 0 -> 0f
    elapsedMs >= 1_200 -> 1f
    else -> liftSpring.getValueFromNanos(elapsedMs * 1_000_000, 0f, 1f, 0f).coerceIn(0f, 1f)
}

/** A bounded wave for a sustained short Latin word. Leave connected scripts and CJK intact. */
internal class HeldNote private constructor(private val duration: Long, count: Int) {
    val scaleDelta = 0.14f * ((duration - 1_000) / 1_000f).coerceIn(0f, 1f)
    private val stagger = minOf(400f, duration * 0.4f / count)
    private val attack = minOf(duration * 0.6f, 1_800f)

    fun strength(elapsedMs: Long, letter: Int): Float {
        val age = elapsedMs - stagger * letter
        if (age <= 0 || elapsedMs >= duration) return 0f
        val rise = emphasisEase.transform((age / attack).coerceAtMost(1f))
        val release = ((duration - elapsedMs) / (attack * 0.55f)).coerceAtMost(1f)
        return rise * (1f - emphasisEase.transform(1f - release))
    }

    companion object {
        fun forWord(line: LyricsLine, word: LyricsWord): HeldNote? {
            val duration = word.endMs - word.startMs
            val count = word.endGrapheme - word.startGrapheme
            if (line.voice == LyricsVoice.Background || duration < 1_000 || count !in 1..7) return null
            // Keep unmarked punctuation and neighboring syllables in the shaped paragraph.
            if (word.startOffset > 0 && !line.text[word.startOffset - 1].isWhitespace()) return null
            if (word.endOffset < line.text.length && !line.text[word.endOffset].isWhitespace()) return null
            val token = line.text.substring(word.startOffset, word.endOffset)
            val latin = token.all { it in 'A'..'Z' || it in 'a'..'z' || it in '\u00C0'..'\u024F' ||
                it in '\u0300'..'\u036F' || it in "'’-.,!?" }
            if (!latin || token.none { it.isLetter() }) return null
            return HeldNote(duration, count)
        }
    }
}

/** Neighboring timestamps share a single feather across their boundary, including at a wrap. */
internal class Sweep(private val words: List<LyricsWord>, widths: FloatArray, val feather: Float) {
    val offsets = FloatArray(words.size + 1)
    private val connected = BooleanArray(words.size + 1)

    init {
        for (i in words.indices) {
            offsets[i + 1] = offsets[i] + widths[i]
            connected[i] = i > 0 && words[i - 1].endMs == words[i].startMs
        }
    }

    fun edge(index: Int, position: Long): Float {
        val word = words[index]
        // A feather can extend into the next or previous short syllable. Follow the
        // actual active timestamp within that range, not a second easing per letter.
        var active = index
        if (position < word.startMs) {
            while (connected[active] && position < words[active].startMs &&
                offsets[index] - offsets[active] < feather / 2) active--
        } else {
            while (connected[active + 1] && position >= words[active].endMs &&
                offsets[active + 1] - offsets[index + 1] < feather / 2) active++
        }
        val stamp = words[active]
        if (position < stamp.startMs) return Float.NEGATIVE_INFINITY
        if (position >= stamp.endMs) return Float.POSITIVE_INFINITY
        val progress = (position - stamp.startMs).toFloat() / (stamp.endMs - stamp.startMs)
        val start = offsets[active] - if (connected[active]) 0f else feather / 2
        val end = offsets[active + 1] + if (connected[active + 1]) 0f else feather / 2
        return start + progress * (end - start)
    }
}

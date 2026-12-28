package dev.mochiplay.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordSpacingTest {
    private fun LyricsLine.tokens() = words.map { text.substring(it.startOffset, it.endOffset) }

    @Test
    fun keepTimedWhitespaceAndWordEdgesWithoutChangingDisplayRanges() {
        val ttml = """<tt xml:space="preserve"><body><p begin="1s" end="5s"><span begin="1s" end="2s">Hello </span><span begin="2s" end="3s">  </span><span begin="3s" end="5s"> world</span></p></body></tt>"""
        val line = LyricsParser.parse(ttml, preserveWordSpacing = true).lines.single()
        assertEquals(listOf("Hello ", "  ", " world"), line.tokens())
        assertEquals(listOf(1000L to 2000L, 2000L to 3000L, 3000L to 5000L), line.words.map { it.startMs to it.endMs })
        assertEquals(line.text, line.tokens().joinToString(""))
        assertEquals(listOf("Hello", "world"), LyricsParser.parse(ttml).lines.single().tokens())
    }

    @Test
    fun includeUntimedPunctuationAndSeparatorsExactlyOnce() {
        val ttml = """<tt><body><p begin="1s" end="4s">(<span begin="1s" end="2s">Hello</span>, <span begin="2s" end="3s">世界</span>!)</p></body></tt>"""
        val line = LyricsParser.parse(ttml, preserveWordSpacing = true).lines.single()
        assertEquals("(Hello, 世界!)", line.tokens().joinToString(""))
        assertEquals(listOf(1000L to 2000L, 2000L to 3000L), line.words.map { it.startMs to it.endMs })
    }

    @Test
    fun enhancedLrcRetainsSpacingWithoutInventingWordTimings() {
        val lines = LyricsParser.parse(
            "[00:01]Hello <00:02>world!<00:03>\n[00:04]夜<00:05>空<00:06>\n[00:07]Line only",
            preserveWordSpacing = true,
        ).lines
        assertEquals(listOf("Hello ", "world!"), lines[0].tokens())
        assertEquals(listOf("夜", "空"), lines[1].tokens())
        assertTrue(lines[2].words.isEmpty())
    }
}

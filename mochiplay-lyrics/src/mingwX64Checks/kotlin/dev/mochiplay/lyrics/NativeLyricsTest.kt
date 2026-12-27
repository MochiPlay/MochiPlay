package dev.mochiplay.lyrics

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeLyricsTest {
    @Test
    fun parsesNamespacedTtmlWithTimingAndAnnotations() {
        val document = LyricsParser.parse(
            """
            <?xml version="1.0"?>
            <tt xmlns:ttm="urn:ttm" xmlns:itunes="urn:itunes" dur="5s">
              <body><div>
                <p begin="1s" end="3s" itunes:key="L1" xml:lang="en">
                  <span begin="1s" end="2s">Rock &amp; </span><span begin="2s" end="3s"><![CDATA[roll]]></span>
                  <span ttm:role="x-translation" xml:lang="zh">摇滚</span>
                </p>
              </div></body>
            </tt>
            """.trimIndent(),
            format = LyricsFormat.Ttml,
        )

        assertEquals(5_000, document.durationMs)
        assertEquals(1, document.lines.size)
        val line = document.lines.single()
        assertEquals("Rock & roll", line.text)
        assertEquals("摇滚", line.translation)
        assertEquals(2, line.words.size)
        assertEquals(1_000, line.words[0].startMs)
        assertEquals(3_000, line.words[1].endMs)
    }

    @Test
    fun rejectsDoctypeAndKeepsEmojiClustersWhole() {
        assertTrue(LyricsParser.parse("<!DOCTYPE tt><tt/>", format = LyricsFormat.Ttml).lines.isEmpty())
        assertContentEquals(intArrayOf(0, 7, 11), graphemeBoundaries("👩🏽‍🚀🇨🇳"))
    }

    @Test
    fun monotonicClockDoesNotMoveBackwards() {
        val first = lyricsNowNanos()
        val second = lyricsNowNanos()
        assertTrue(second >= first)
    }
}

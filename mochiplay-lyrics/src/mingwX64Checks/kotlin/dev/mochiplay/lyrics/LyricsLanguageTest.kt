package dev.mochiplay.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricsLanguageTest {
    @Test
    fun firstWordUsesLineTimeAndHanInheritsOnlyFromTheSameTrack() {
        val doc = LyricsParser.parse(
            "[00:01]夜<00:01.50>の空<00:02>\n[00:02]東京\n[00:04]Stay",
            translation = "[00:01]夜空\n[00:02]东京\n[00:04]留下",
            romanization = "[00:01]Yoru no sora",
        )
        val line = doc.lines.first()
        assertEquals(listOf(1000L, 1500L), line.words.map { it.startMs })
        assertEquals(listOf(1500L, 2000L), line.words.map { it.endMs })
        assertEquals(listOf("夜", "の空"), line.words.map { line.text.substring(it.startOffset, it.endOffset) })
        assertEquals(listOf("ja", "ja", null), doc.lines.map { it.language })
        assertNull(line.translationLanguage)
        assertNull(line.romanizationLanguage)
        assertEquals(0, doc.lines[1].words.size)
    }

    @Test
    fun explicitRegionsAndBackingVocalsSurviveWordTiming() {
        val doc = LyricsParser.parse("""<tt xml:lang="ja-JP" xmlns:ttm="urn:ttm"><body><div>
            <p begin="0s" end="3s"><span begin="0s" end="1s">風</span><span begin="1s" end="3s">の音</span>
            <span ttm:role="x-bg" begin="1s" end="3s"><span begin="1s" end="3s">響</span></span>
            <span ttm:role="x-translation" xml:lang="zh-Hant-HK">風聲</span></p>
            <p begin="3s" end="4s" xml:lang="zh-Hans">风声</p></div></body></tt>""")
        assertEquals(listOf("ja-JP", "ja-JP", "zh-Hans"), doc.lines.map { it.language })
        assertEquals("zh-Hant-HK", doc.lines.first().translationLanguage)
        assertEquals(LyricsVoice.Background, doc.lines[1].voice)
        assertEquals(listOf(2, 1, 0), doc.lines.map { it.words.size })
        val timeline = Timeline(doc, LyricsPlayback(1200, false))
        assertEquals(setOf(0, 1), timeline.focus.singing)
        timeline.update(LyricsPlayback(3100, false, seekSerial = 1))
        assertEquals(setOf(2), timeline.focus.singing)
        timeline.update(LyricsPlayback(500, true, isBuffering = true, seekSerial = 2, sampledAtNanos = 0))
        assertEquals(500L, timeline.time.longValue)
        assertEquals(setOf(0), timeline.focus.singing)
    }
}

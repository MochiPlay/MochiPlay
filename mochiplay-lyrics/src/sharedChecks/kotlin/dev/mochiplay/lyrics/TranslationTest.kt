package dev.mochiplay.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class TranslationTest {
    private val song = """
        <tt xml:lang="ja" xmlns:itunes="urn:itunes" xmlns:ttm="urn:ttm">
          <head><metadata><iTunesMetadata><translations>
            <translation xml:lang="en-US"><text for="L1">Night sky</text></translation>
            <translation xml:lang="zh-CN" type="replacement"><text for="L1">替换</text></translation>
            <translation xml:lang="zh-Hant"><text for="L1">夜裡的天空</text></translation>
            <translation xml:lang="zh-Hant-HK"><text for="L1" text="夜晚嘅天空"/></translation>
            <translation xml:lang="zh-Hans"><text for="L1"><span>夜里的天空</span></text></translation>
          </translations><transliterations>
            <transliteration xml:lang="ja-Latn"><text for="L1">yozora</text></transliteration>
          </transliterations></iTunesMetadata></metadata></head>
          <body><div><p itunes:key="L1" begin="1s" end="3s"><span begin="1s" end="2s">夜</span><span begin="2s" end="3s">空</span></p>
          <p itunes:key="L2" begin="3s" end="4s">光<span ttm:role="x-translation" xml:lang="en">Light</span><span ttm:role="x-translation" xml:lang="zh-CN">光芒</span></p></div></body>
        </tt>
    """.trimIndent()

    @Test
    fun switchesUsingTheAppLocaleWithoutChangingTimingOrPronunciation() {
        for ((tag, expected) in listOf("en" to "Night sky", "zh-CN" to "夜里的天空", "zh_HK" to "夜晚嘅天空", "zh-TW" to "夜裡的天空")) {
            val result = LyricsParser.parse(song, preferredLanguage = tag)
            val lead = result.lines.first()
            assertEquals(expected, lead.translation, tag)
            assertEquals("yozora", lead.romanization)
            assertEquals("夜空", lead.text)
            assertEquals(listOf(1000L, 2000L), lead.words.map { it.startMs })
            assertEquals(when (tag) { "en" -> "Light"; "zh-CN" -> "光芒"; else -> null }, result.lines.last().translation)
        }
    }

    @Test
    fun untaggedTranslationsAreNotAMatchForAnExplicitLocale() {
        val ttml = """<tt xml:lang="ja" xmlns:ttm="urn:ttm"><body><p begin="1s" end="3s">夜空<span ttm:role="x-translation">Night sky</span></p></body></tt>"""
        assertFalse(LyricsParser.parse(ttml, preferredLanguage = "fr").hasTranslation)
        assertFalse(LyricsParser.parse("[00:01]夜空", translation = "[00:01]Night sky", preferredLanguage = "fr").hasTranslation)
        assertEquals("Night sky", LyricsParser.parse(ttml).lines.single().translation)
    }

    @Test
    fun wrongLanguageDoesNotEnableTranslation() {
        val result = LyricsParser.parse(song, preferredLanguage = "fr-FR")
        assertFalse(result.hasTranslation)
        assertNull(result.lines.first().translationLanguage)
        assertEquals("yozora", result.lines.first().romanization)
    }
}

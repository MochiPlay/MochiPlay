package dev.mochiplay.applemusic.lyrics

import kotlin.time.Duration

enum class TimingMode { WORD, LINE, NONE }

data class Agent(val id: String, val type: String)

data class Word(val start: Duration, val end: Duration, val text: String)

data class TextSegment(
    val text: String,
    val start: Duration = Duration.ZERO,
    val end: Duration = Duration.ZERO,
    val hasBegin: Boolean = false,
    val hasEnd: Boolean = false,
    val background: Boolean = false,
)

data class LocalizedLine(
    val text: String,
    val mainText: String = text,
    val words: List<Word> = emptyList(),
    val background: List<Word> = emptyList(),
    val segments: List<TextSegment> = emptyList(),
)

data class LocalizedTrack(val lang: String, val type: String, val lines: Map<String, LocalizedLine>)

data class Line(
    val text: String,
    val fullText: String = text,
    val key: String = "",
    val agent: String = "",
    val other: Boolean = false,
    val start: Duration = Duration.ZERO,
    val end: Duration = Duration.ZERO,
    val hasBegin: Boolean = false,
    val hasEnd: Boolean = false,
    val words: List<Word> = emptyList(),
    val background: List<Word> = emptyList(),
    val inlineTranslation: String = "",
    val segments: List<TextSegment> = emptyList(),
) {
    val sung: Boolean get() = words.isNotEmpty()
}

data class Document(
    val timing: TimingMode,
    val lines: List<Line>,
    val language: String = "",
    val agents: List<Agent> = emptyList(),
    val songwriters: List<String> = emptyList(),
    val translations: List<LocalizedTrack> = emptyList(),
    val replacements: List<LocalizedTrack> = emptyList(),
    val transliterations: List<LocalizedTrack> = emptyList(),
    val plainText: Boolean = false,
    val rawPlainText: String = "",
    val rootTag: String = "tt",
)

data class ResolvedLine(
    val text: String,
    val key: String = "",
    val agent: String = "",
    val other: Boolean = false,
    val at: Duration = Duration.ZERO,
    val end: Duration = Duration.ZERO,
    val translation: String = "",
    val pronunciation: String = "",
    val words: List<Word> = emptyList(),
    val pronounced: List<Word> = emptyList(),
    val behind: List<Word> = emptyList(),
    val sung: Boolean = false,
)

data class LrcOptions(
    val wordTiming: Boolean = false,
    val translation: Boolean = false,
    val pronunciation: Boolean = false,
    val language: String = "",
    val scriptLanguage: String = "",
    val applyReplacements: Boolean = false,
)

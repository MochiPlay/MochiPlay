package dev.mochiplay.lyrics

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

enum class LyricsFormat { Auto, Plain, Lrc, Ttml }
enum class LyricsSide { Left, Right }
enum class LyricsVoice { Lead, Background }

/** Ranges are half-open. Offsets address the original UTF-16 string used by Compose. */
@Immutable
class LyricsWord internal constructor(
    val startMs: Long,
    val endMs: Long,
    val startOffset: Int,
    val endOffset: Int,
    val startGrapheme: Int,
    val endGrapheme: Int,
)

/** Untimed lines have no start or end. Equal timestamps do not imply equal lines. */
@Immutable
class LyricsLine internal constructor(
    val text: String,
    val startMs: Long?,
    val endMs: Long?,
    val words: List<LyricsWord>,
    val language: String?,
    val agent: String?,
    val side: LyricsSide,
    val voice: LyricsVoice,
    val translation: String?,
    val translationLanguage: String?,
    val romanization: String?,
    val romanizationLanguage: String?,
)

@Immutable
class LyricsDocument internal constructor(
    val trackId: String,
    val revision: String,
    val durationMs: Long?,
    /** Original LRC offset. The line and word times already include the adjustment. */
    val offsetMs: Long,
    val lines: List<LyricsLine>,
) {
    val isSynced = lines.any { it.startMs != null }
    val hasWordTiming = lines.any { it.words.isNotEmpty() }
    val hasTranslation = lines.any { it.translation != null }
    val hasRomanization = lines.any { it.romanization != null }
}

/** Monotonic clock used for [LyricsPlayback] samples; not wall time or frame-clock time. */
expect fun lyricsNowNanos(): Long

/** Supply a new sample on seek, speed, transport-state or media changes. */
@Immutable
data class LyricsPlayback(
    val positionMs: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean = false,
    val speed: Float = 1f,
    val seekSerial: Long = 0,
    val sampledAtNanos: Long = lyricsNowNanos(),
) {
    internal val advancing: Boolean get() = isPlaying && !isBuffering && speed > 0f && speed.isFinite()

    fun positionAt(nowNanos: Long = lyricsNowNanos()): Long {
        if (!advancing) return positionMs.coerceAtLeast(0)
        val elapsedMs = (nowNanos - sampledAtNanos).coerceAtLeast(0) / 1_000_000.0
        return (positionMs + elapsedMs * speed).toLong().coerceAtLeast(0)
    }
}

@Immutable
data class LyricsStyle(
    val showTranslation: Boolean = true,
    val showRomanization: Boolean = false,
    // Apple Music 7.1.0 `lyrics_line_text_size = 34sp`
    val fontSize: TextUnit = 34.sp,
    val fontFamily: FontFamily? = null,
    val color: Color = Color.White,
    val reduceMotion: Boolean = false,
    val highContrast: Boolean = false,
    val fonts: LyricsFonts? = null,
)

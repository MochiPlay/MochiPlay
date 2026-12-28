package dev.mochiplay.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.hchen.superlyricapi.Publisher
import com.hchen.superlyricapi.SuperLyric
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import dev.mochiplay.lyrics.LyricsFormat
import dev.mochiplay.lyrics.LyricsParser
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.LyricsData
import dev.mochiplay.provider.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Publishes the process-owned playback session's lyrics without depending on a mounted player UI. */
internal class AndroidLyricPublisher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var serviceActive by mutableStateOf(false)

    fun connect(store: AppStore) {
        if (watcher != null) return
        watcher = scope.launch {
            snapshotFlow {
                if (!serviceActive) return@snapshotFlow null
                val track = store.current?.takeIf {
                    store.playback.ref == it.ref && store.playback.error == null && store.can(Action.LYRICS, it)
                } ?: return@snapshotFlow null
                val lyrics = store.lyrics.takeIf { store.lyricsLoadedForRef == track.ref }
                    ?: return@snapshotFlow null
                Source(track, lyrics, store.playback.durationMs, store.language)
            }.collectLatest { source ->
                val lyric = try {
                    withContext(Dispatchers.Default) { source?.toLyric() }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    android.util.Log.w(TAG, "Cannot prepare lyrics for publication", t)
                    null
                }
                deliver(lyric)
            }
        }
    }

    fun serviceStarted() {
        serviceActive = true
    }

    fun serviceStopped() {
        serviceActive = false
    }

    private suspend fun deliver(lyric: Lyric?) = withContext(Dispatchers.IO) {
        try {
            if (lyric == null) {
                SuperLyric.publisher().clear()
            } else {
                when (val result = SuperLyric.publisher().publish(lyric)) {
                    Publisher.PublishResult.OK, Publisher.PublishResult.SERVICE_UNAVAILABLE -> Unit
                    else -> android.util.Log.w(TAG, "SuperLyric rejected ${lyric.id}: $result")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "SuperLyric publication failed", t)
        }
    }

    private data class Source(
        val track: Track,
        val lyrics: LyricsData,
        val playbackDurationMs: Long,
        val language: String,
    ) {
        fun toLyric(): Lyric? {
            val raw = lyrics
            val duration = playbackDurationMs.takeIf { it > 0 } ?: track.durationMs.takeIf { it > 0 } ?: 0L
            val revision = "${raw.text.hashCode()}_${raw.translation?.hashCode() ?: 0}_${raw.romanization?.hashCode() ?: 0}"
            val document = LyricsParser.parse(
                text = raw.text,
                trackId = track.id,
                revision = revision,
                durationMs = duration.takeIf { it > 0 },
                format = LyricsFormat.Auto,
                translation = raw.translation,
                romanization = raw.romanization,
                preferredLanguage = language,
                preserveWordSpacing = true,
            )
            val lines = document.lines.mapNotNull { line ->
                val start = line.startMs ?: return@mapNotNull null
                val end = line.endMs?.takeIf { it >= start } ?: return@mapNotNull null
                val words = line.words.mapNotNull { word ->
                    if (word.startOffset !in 0..line.text.length || word.endOffset !in 0..line.text.length ||
                        word.startOffset >= word.endOffset || word.endMs < word.startMs
                    ) return@mapNotNull null
                    Word(line.text.substring(word.startOffset, word.endOffset), word.startMs, word.endMs)
                }.takeIf { it.isNotEmpty() }
                Line(
                    line.text,
                    start,
                    end,
                    words,
                    line.translation?.takeIf { it.isNotBlank() },
                    line.romanization?.takeIf { it.isNotBlank() },
                )
            }
            if (lines.isEmpty()) return null
            val ref = track.ref
            val lyricId = listOf(ref.provider, ref.namespace, ref.id).joinToString(":")
            return Lyric(lyricId, track.title, track.artist, track.album, duration, lines)
        }
    }

    private companion object {
        const val TAG = "AndroidLyricPublisher"
    }
}

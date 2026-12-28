package dev.mochiplay.app

import dev.mochiplay.provider.MediaRef
import dev.mochiplay.provider.PlayRequest
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.PlaybackSession
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Track
import kotlinx.coroutines.flow.StateFlow

internal interface CrossfadePlayback : PlaybackSession {
    /** Track currently draining on the outgoing deck during a crossfade, or null when idle. */
    val outgoingRef: StateFlow<MediaRef?>
    fun crossfade(request: PlayRequest, durationMs: Long)
    fun finishTransition()
    suspend fun warmStart(target: PlayTarget.File)
}

/** Only explicit queue positions are eligible: never speculate about a recommendation. */
internal fun nextQueueIndex(queue: List<Track>, index: Int, repeat: Int, sleep: String): Int? {
    val track = queue.getOrNull(index) ?: return null
    val next = queue.getOrNull(index + 1)
    if (sleep == "song" || sleep == "episode" || sleep == "album" && next?.album != track.album) return null
    if (repeat == 2 || track.live || track.video) return null
    val position = when {
        next != null -> index + 1
        repeat == 1 -> 0
        else -> return null
    }
    val candidate = queue[position]
    return position.takeUnless { candidate.ref == track.ref || candidate.video || candidate.live }
}

/** Leave a solo section on short tracks; two transitions must never overlap. */
internal fun fadeWindowMs(state: PlaybackState, next: Track, seconds: Int): Long {
    if (!state.playing || state.buffering || state.ended || state.error != null || state.durationMs <= 0) return 0L
    val head = if (next.durationMs > 0) next.durationMs / 2 else Long.MAX_VALUE
    return minOf(seconds * 1000L, state.durationMs / 2, head)
}

package dev.mochiplay.app

import dev.mochiplay.provider.*
import kotlin.test.*

class LocalPlaybackTest {
    private val first = Track(MediaRef("local", "1"), "First", "Artist", "Album", durationMs = 60000)
    private val second = first.copy(ref = MediaRef("local", "2"), durationMs = 8000)
    private val last = first.copy(ref = MediaRef("local", "3"), album = "Other")
    private val queue = listOf(first, second, last)

    @Test
    fun onlyWarmTheActualSuccessor() {
        assertEquals(1, nextQueueIndex(queue, 0, 0, ""))
        assertEquals(0, nextQueueIndex(queue, 2, 1, ""))
        assertNull(nextQueueIndex(queue, 2, 0, ""))
        assertNull(nextQueueIndex(queue, 0, 2, ""))
        assertNull(nextQueueIndex(listOf(first, first), 0, 0, ""))
        assertNull(nextQueueIndex(listOf(first, last.copy(ref = MediaRef("local", "4", Kind.VIDEO))), 0, 0, ""))
        assertNull(nextQueueIndex(queue, 0, 0, "song"))
        assertEquals(1, nextQueueIndex(queue, 0, 0, "album"))
        assertNull(nextQueueIndex(queue, 1, 0, "album"))
        assertNull(nextQueueIndex(queue, 2, 1, "album"))
    }

    @Test
    fun shortTracksAndFrozenClocks() {
        val playing = PlaybackState(first.ref, durationMs = first.durationMs, playing = true)
        assertEquals(4000L, fadeWindowMs(playing, second, 12))
        assertEquals(1000L, fadeWindowMs(playing, second, 1))
        assertEquals(3000L, fadeWindowMs(playing.copy(durationMs = 6000), last, 12))
        assertEquals(0L, fadeWindowMs(playing.copy(buffering = true), second, 6))
        assertEquals(0L, fadeWindowMs(playing.copy(playing = false), second, 6))
        assertEquals(0L, fadeWindowMs(playing.copy(ended = true), second, 6))
    }
}

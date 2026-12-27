package dev.mochiplay.applemusic.hls.fmp4

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

data class Plan(val video: Track, val audio: Track, val bandwidth: Int = 0)

data class SegmentInfo(val index: Int, val start: Duration, val videoIndex: Int?, val audioIndex: Int?)

class SegmentPair(val video: ByteArray?, val audio: ByteArray?)

suspend fun open(client: AmHttpClient, plan: Plan, options: OpenOptions = OpenOptions()): Reader = coroutineScope {
    val audio = async { openTrack(client, plan.audio, options) }
    val video = openTrack(client, plan.video, options)
    Reader(video, audio.await())
}

/** A merged timeline has one entry for each distinct audio or video segment start. */
class Reader internal constructor(val video: TrackReader, val audio: TrackReader) {
    private val firstAudioLock = Mutex()
    private var firstAudio: ByteArray? = null
    private val timeline = buildList {
        var vi = 0
        var ai = 0
        while (vi < video.segmentCount || ai < audio.segmentCount) {
            val vt = if (vi < video.segmentCount) video.segmentStart(vi) else Duration.INFINITE
            val at = if (ai < audio.segmentCount) audio.segmentStart(ai) else Duration.INFINITE
            val v = if (vt <= at) vi++ else null
            val a = if (at <= vt) ai++ else null
            add(SegmentInfo(size, minOf(vt, at), v, a))
        }
    }

    val duration: Duration get() = video.duration
    val segmentCount: Int get() = timeline.size
    val videoMimeType: String get() = "video/mp4; codecs=\"${video.codec}\""
    val audioMimeType: String get() = "audio/mp4; codecs=\"${audio.codec}\""

    fun segmentInfo(index: Int): SegmentInfo? = timeline.getOrNull(index)

    /** Seek back far enough to include the active fragment of each track. */
    fun segmentIndexForTime(time: Duration): Int {
        val found = timeline.binarySearchBy(time) { it.start }
        val last = if (found >= 0) found else -found - 2
        var sawVideo = false
        var sawAudio = false
        for (index in last downTo 1) {
            val entry = timeline[index]
            sawVideo = sawVideo || entry.videoIndex != null
            sawAudio = sawAudio || entry.audioIndex != null
            if (sawVideo && sawAudio) return index
        }
        return 0
    }

    /** The next read of entry zero consumes the primed audio without another request. */
    suspend fun primeAudio(): ByteArray = firstAudioLock.withLock {
        val bytes = firstAudio ?: audio.read(0).also { firstAudio = it }
        bytes.copyOf()
    }

    suspend fun readSegmentPair(index: Int): SegmentPair {
        val entry = requireNotNull(segmentInfo(index)) { "HLS: invalid timeline index" }
        val v = entry.videoIndex?.let { video.read(it) }
        val a = when (val ai = entry.audioIndex) {
            null -> null
            0 -> firstAudioLock.withLock { firstAudio.also { firstAudio = null } ?: audio.read(0) }
            else -> audio.read(ai)
        }
        return SegmentPair(v, a)
    }
}

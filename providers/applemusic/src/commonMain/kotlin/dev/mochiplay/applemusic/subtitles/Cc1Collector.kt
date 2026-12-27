package dev.mochiplay.applemusic.subtitles

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/**
 * Collect out-of-order HLS segments, keeping raw packet times for later origin correction.
 * Mutations return the updated timeline, or an empty list when there is no update.
 */
class Cc1Collector {
    private val lock = Mutex()
    private val starts = mutableMapOf<Int, Duration>()
    private val durations = mutableMapOf<Int, Duration>()
    private val packets = mutableMapOf<Int, List<Cea608Packet>>()
    private var mediaOrigin: Duration? = null
    private var exactOrigin = false

    suspend fun origin(): Duration? = lock.withLock { mediaOrigin }

    suspend fun observeOrigin(segIdx: Int, segStart: Duration, fragOrigin: Duration): List<Cue> =
        observeOriginWithDuration(segIdx, segStart, Duration.ZERO, fragOrigin)

    suspend fun observeOriginWithDuration(
        segIdx: Int,
        segStart: Duration,
        segDur: Duration,
        fragOrigin: Duration,
    ): List<Cue> = lock.withLock {
        var changed = starts.put(segIdx, segStart) != segStart
        if (segDur > Duration.ZERO && durations.put(segIdx, segDur) != segDur) changed = true
        if (mediaOrigin == null || segIdx == 0 && !exactOrigin) {
            val candidate = maxOf(Duration.ZERO, fragOrigin - segStart)
            if (mediaOrigin != candidate) changed = true
            mediaOrigin = candidate
            exactOrigin = segIdx == 0
        }
        if (changed) decode() else emptyList()
    }

    suspend fun observeSegmentDuration(segIdx: Int, dur: Duration): List<Cue> = lock.withLock {
        if (dur > Duration.ZERO && durations.put(segIdx, dur) != dur) decode() else emptyList()
    }

    suspend fun add(segIdx: Int, pkts: List<Cea608Packet>): List<Cue> = lock.withLock {
        if (pkts.isEmpty()) return@withLock emptyList()
        packets[segIdx] = pkts.toList()
        decode()
    }

    private class Run(val first: Int) {
        var last = first
        val packets = mutableListOf<Cea608Packet>()
    }

    private fun decode(): List<Cue> {
        if (packets.isEmpty()) return emptyList()
        val origin = mediaOrigin ?: Duration.ZERO
        val runs = mutableListOf<Run>()
        // A known fragment with no packets still bridges two adjacent ranges.
        for (index in (starts.keys + packets.keys).sorted()) {
            if (runs.isEmpty() || runs.last().last + 1 != index) runs += Run(index)
            val run = runs.last()
            run.last = index
            for (packet in packets[index].orEmpty()) {
                run.packets += if (origin > Duration.ZERO) {
                    packet.copy(pts = maxOf(Duration.ZERO, packet.pts - origin))
                } else packet
            }
        }
        val result = mutableListOf<Cue>()
        for ((i, run) in runs.withIndex()) {
            if (run.packets.isEmpty()) continue
            val next = runs.getOrNull(i + 1)
            val bound = if (next == null) null else {
                // Never infer an average length across a gap: EXTINF may vary per segment.
                val start = starts[run.last]
                val duration = durations[run.last]
                val end = if (start != null && duration != null) start + duration else null
                listOfNotNull(end, starts[next.first], next.packets.minOfOrNull { it.pts }).minOrNull()
            }
            result += decodeCea608Bounded(run.packets, bound)
        }
        return normalizeCues(result)
    }
}

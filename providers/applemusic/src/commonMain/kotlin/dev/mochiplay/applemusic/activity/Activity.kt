package dev.mochiplay.applemusic.activity

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.time.Clock

@Serializable
enum class PlaybackEventKind {
    STARTED,
    PAUSED,
    RESUMED,
    SEEKED,
    COMPLETED,
    SKIPPED,
    ERROR,
}

@Serializable
data class ActivityEvent(
    val kind: PlaybackEventKind,
    val adamId: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val storefront: String = "",
    val accountId: String = "",
    val timestampEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
    val reason: String = "",
)

fun interface ActivitySink {
    suspend fun record(event: ActivityEvent)
}

/**
 * In-memory activity reporter & forwarder mirroring `activity/{activity,forward}.go`.
 */
class ActivityForwarder(
    private val maxBuffered: Int = 256,
    private val sinks: List<ActivitySink> = emptyList(),
) : ActivitySink {
    private val lock = Mutex()
    private val buffer = ArrayDeque<ActivityEvent>()

    override suspend fun record(event: ActivityEvent) {
        lock.withLock {
            if (buffer.size >= maxBuffered) buffer.removeFirst()
            buffer.addLast(event)
        }
        for (sink in sinks) {
            runCatching { sink.record(event) }
        }
    }

    suspend fun recent(limit: Int = 50): List<ActivityEvent> = lock.withLock {
        buffer.takeLast(limit.coerceAtLeast(0))
    }

    suspend fun clear() = lock.withLock { buffer.clear() }
}

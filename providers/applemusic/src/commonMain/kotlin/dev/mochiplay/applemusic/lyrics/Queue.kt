package dev.mochiplay.applemusic.lyrics

import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.applemusic.internal.http.RequestPriority
import dev.mochiplay.applemusic.schedule.PriorityPromoter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

typealias Lookup = suspend (songId: String, language: String) -> List<ResolvedLine>

data class Playback(
    val songId: String = "",
    val aheadId: String = "",
    val language: String = "",
    val loading: Boolean = false,
)

data class LyricsSnapshot(val songId: String = "", val lines: List<ResolvedLine>? = null, val error: Throwable? = null)

/** One foreground selection and one speculative lookup, both owned by [scope]. */
class LyricsQueue(
    private val scope: CoroutineScope,
    private val lookup: Lookup,
    private val notify: () -> Unit = {},
    private val remote: Boolean = false,
) {
    private class Request(val id: String, val language: String, val promoter: PriorityPromoter?) {
        lateinit var job: Job
        var answer = LyricsSnapshot(id)
        fun matches(id: String, language: String) = this.id == id && this.language == language
    }

    private val mutex = Mutex()
    private val workers = mutableListOf<Job>()
    private var current: Request? = null
    private var ahead: Request? = null

    /** Returns a completed prediction synchronously. Only asynchronous foreground results notify. */
    suspend fun update(playback: Playback): List<ResolvedLine>? {
        val pending = mutableListOf<Job>()
        val hit = mutex.withLock {
            workers.removeAll { it.isCompleted }
            val (id, next, language, loading) = if (scope.isActive) playback else Playback()
            var warm: List<ResolvedLine>? = null
            if (current?.matches(id, language) != true) {
                current?.job?.cancel()
                val prediction = ahead?.takeIf { it.matches(id, language) }
                current = when {
                    prediction != null -> {
                        ahead = null
                        val answer = prediction.answer.lines
                        when {
                            answer == null && !remote -> {
                                prediction.promoter?.promoteFromContext(scope.coroutineContext)
                                prediction
                            }
                            !answer.isNullOrEmpty() -> { warm = answer; prediction }
                            else -> {
                                prediction.job.cancel()
                                prepare(id, language, false, pending)
                            }
                        }
                    }
                    id.isNotEmpty() && !loading -> prepare(id, language, false, pending)
                    else -> null
                }
            }
            val aheadId = next.takeIf { id.isNotEmpty() && it != id && current != null }.orEmpty()
            if (ahead?.matches(aheadId, language) != true) {
                ahead?.job?.cancel()
                ahead = if (aheadId.isNotEmpty()) prepare(aheadId, language, true, pending) else null
            }
            warm
        }
        pending.forEach { it.start() }
        return hit
    }

    suspend fun current(): LyricsSnapshot = mutex.withLock {
        current?.answer?.takeIf { scope.isActive } ?: LyricsSnapshot()
    }

    /** Stop updates before draining. Cancelling the owner scope also retires outstanding reads. */
    suspend fun drain() {
        mutex.withLock { workers.toList() }.joinAll()
    }

    private fun prepare(id: String, language: String, speculative: Boolean, pending: MutableList<Job>): Request {
        val options = (scope.coroutineContext[RequestOptions] ?: RequestOptions()).copy(
            priority = RequestPriority.BACKGROUND, maxRetries = 0,
        )
        val promoter = if (speculative) PriorityPromoter(options) else null
        val request = Request(id, language, promoter)
        request.job = scope.launch(start = CoroutineStart.LAZY) {
            var result = if (promoter != null) withContext(options + promoter) { read(request) } else read(request)
            var canRetry = speculative
            while (true) {
                val retry = mutex.withLock {
                    if (!isActive || (current !== request && ahead !== request)) return@launch
                    if (canRetry && current === request && result.lines.isNullOrEmpty()) true else {
                        request.answer = result
                        if (current !== request) return@launch
                        false
                    }
                }
                if (!retry) break
                canRetry = false
                result = read(request)
            }
            notify()
        }
        workers += request.job
        pending += request.job
        return request
    }

    private suspend fun read(request: Request): LyricsSnapshot = try {
        LyricsSnapshot(request.id, withTimeout(15_000) { lookup(request.id, request.language).toList() })
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        LyricsSnapshot(request.id, emptyList(), e)
    }
}

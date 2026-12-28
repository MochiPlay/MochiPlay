package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.fairplay.FairPlayException
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amLogError
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

internal class AppleLosslessUnavailable(cause: Throwable? = null) :
    IllegalStateException("Requested Apple Music lossless stream unavailable", cause)

/** Only log known stage names, exception types and status codes, never request data. */
internal fun logStreamFailure(stage: String, failure: Throwable? = null) {
    val reason = generateSequence(failure) { it.cause }.take(5).joinToString("/") {
        when (it) {
            is AmHttpException -> "HTTP:${it.statusCode}"
            is FairPlayException -> {
                val status = it.serverStatus?.let { code -> ":$code" }.orEmpty()
                "FairPlay:${it.code.name}$status"
            }
            else -> it::class.simpleName ?: "unknown"
        }
    }
    amLogError("AppleMusicOpen stage=$stage cause=${reason.ifEmpty { "missing" }}")
}

internal val AudioVariant?.requiresLossless: Boolean
    get() = this?.format?.quality == Quality.LOSSLESS || this?.format?.quality == Quality.HI_RES

/** A per-song catalog response or playlist explicitly offers lossy stereo but no eligible ALAC. */
internal class AacOnlyRendition : Exception()

/** A failed lookup or a malformed playlist is not evidence that the song is AAC-only. */
internal suspend fun <T : Any> prepareOnlineHls(variant: AudioVariant?, prepare: suspend () -> T?): T? {
    val quality = variant?.format?.quality
    val spatial = variant?.format?.spatial
    val dolby = spatial == Spatial.ATMOS || spatial == Spatial.DOLBY_AUDIO
    if (!dolby && (quality == Quality.HIGH || quality == Quality.EFFICIENT)) return null

    val lossless = variant.requiresLossless
    val result = try {
        prepare()
    } catch (e: CancellationException) {
        throw e
    } catch (_: AacOnlyRendition) {
        currentCoroutineContext().ensureActive()
        return null
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (lossless) {
            logStreamFailure("prepare", e)
            throw AppleLosslessUnavailable(e)
        }
        amLogError("Apple Music HLS unavailable, trying AAC: ${e::class.simpleName}")
        return null
    }
    currentCoroutineContext().ensureActive()
    if (result == null && lossless) {
        logStreamFailure("prepare")
        throw AppleLosslessUnavailable()
    }
    return result
}

internal data class AppleStreamKey(
    val accountId: String,
    val trackId: String,
    val variantId: String?,
    val quality: Quality?,
    val spatial: Spatial?,
) {
    constructor(accountId: String, trackId: String, variant: AudioVariant?) : this(
        accountId, trackId, variant?.id, variant?.format?.quality, variant?.format?.spatial,
    )
}

internal interface AppleStreamSession {
    val prefix: String
    val entryUrl: String
    val streamFormat: AudioFormat? get() = null
    var reusable: Boolean
    suspend fun preloadHead(maxBytes: Long)
    fun clearMemory()
}

/** The LRU and in-flight preparations share one lock so a lookup cannot miss both. */
internal class AppleStreamSessions(
    private val capacity: Int,
    private val dispose: (AppleStreamSession) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = AmLock()
    private val sessions = linkedMapOf<AppleStreamKey, AppleStreamSession>()
    private val inflight = mutableMapOf<AppleStreamKey, Preparation>()
    private class Preparation(val task: Deferred<AppleStreamSession>, var waiters: Int = 0)

    suspend fun getOrPrepare(
        key: AppleStreamKey,
        forPlayback: Boolean = false,
        prepare: suspend () -> AppleStreamSession,
    ): AppleStreamSession {
        // A lower tier may be prefetched once. Keep the live URL registered, but a new
        // request for the higher tier must inspect the track's manifest again.
        fun consume(session: AppleStreamSession): AppleStreamSession {
            val actual = session.streamFormat?.quality
            if (forPlayback && (key.quality == Quality.HI_RES || key.quality == Quality.LOSSLESS) &&
                actual != null && actual != key.quality) session.reusable = false
            return session
        }
        currentCoroutineContext().ensureActive()
        val pending = amSynchronized(lock) {
            sessions[key]?.takeIf { it.reusable }?.let {
                sessions.remove(key)
                sessions[key] = it
                return consume(it)
            }
            inflight.getOrPut(key) {
                Preparation(scope.async(start = CoroutineStart.LAZY) { prepareAndPublish(key, prepare) })
            }.also { it.waiters++ }
        }
        try {
            return consume(pending.task.await())
        } finally {
            val cancel = amSynchronized(lock) {
                pending.waiters--
                if (pending.waiters == 0 && inflight[key] === pending) inflight.remove(key) else null
            }
            cancel?.task?.cancel()
        }
    }

    private suspend fun prepareAndPublish(
        key: AppleStreamKey,
        prepare: suspend () -> AppleStreamSession,
    ): AppleStreamSession {
        val owner = currentCoroutineContext().job
        try {
            val created = prepare()
            val removed = amSynchronized(lock) {
                // A cancelled preload may finish after its replacement. Only the current
                // preparation may publish its URL or evict another playing session.
                if (inflight[key]?.task !== owner) return@amSynchronized created
                inflight.remove(key)
                val old = sessions.remove(key)
                sessions[key] = created
                if (sessions.size > capacity) sessions.remove(sessions.keys.first()) else old
            }
            removed?.let(dispose)
            if (removed === created) throw CancellationException("Stream preparation released")
            return created
        } finally {
            // Remove failures before waking waiters: an immediate retry starts fresh.
            amSynchronized(lock) {
                if (inflight[key]?.task === owner) inflight.remove(key)
            }
        }
    }

    fun releaseMatching(matches: (AppleStreamKey) -> Boolean) {
        val (pending, removed) = amSynchronized(lock) {
            val tasks = inflight.keys.filter(matches).mapNotNull { inflight.remove(it)?.task }
            val entries = sessions.keys.filter(matches).mapNotNull { sessions.remove(it) }
            tasks to entries
        }
        pending.forEach { it.cancel() }
        removed.forEach(dispose)
    }

    fun close() {
        scope.cancel()
        releaseMatching { true }
    }
}

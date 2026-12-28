package dev.mochiplay.applemusic.internal.http

import kotlinx.coroutines.CancellationException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Priority & retry budget propagated through coroutine context across ampapi/cdnhttp/wrapper. */
enum class RequestPriority(val rank: Int) {
    INTERACTIVE(0),
    BACKGROUND(10),
    BATCH(20),
}

data class RequestOptions(
    val priority: RequestPriority = RequestPriority.INTERACTIVE,
    val subpriority: Int = 0,
    val maxRetries: Int? = null,
    val followRedirects: Boolean = true,
    val timeoutMs: Long = 30_000L,
    val connectTimeoutMs: Long = 15_000L,
    val sign: Boolean = true,
    val includeCookies: Boolean = true,
    val redactLogs: Boolean = true,
) : AbstractCoroutineContextElement(RequestOptions) {
    companion object Key : CoroutineContext.Key<RequestOptions>
}

suspend fun currentRequestOptions(): RequestOptions =
    coroutineContext[RequestOptions] ?: RequestOptions()

data class AmRequest(
    val method: String = "GET",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val options: RequestOptions = RequestOptions(),
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun withHeader(name: String, value: String): AmRequest {
        val next = headers.filterKeys { !it.equals(name, ignoreCase = true) }.toMutableMap()
        next[name] = value
        return copy(headers = next)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AmRequest) return false
        return method == other.method && url == other.url && headers == other.headers &&
            body.contentEquals(other.body) && options == other.options
    }

    override fun hashCode(): Int {
        var r = method.hashCode()
        r = 31 * r + url.hashCode()
        r = 31 * r + headers.hashCode()
        r = 31 * r + (body?.contentHashCode() ?: 0)
        r = 31 * r + options.hashCode()
        return r
    }
}

internal expect fun allocateResponseBuffer(size: Int): ByteArray

/** HTTP response carrying either buffered bytes or a streaming reader (caller closes stream). */
class AmResponse(
    val statusCode: Int,
    val statusMessage: String = "",
    val headers: Map<String, List<String>> = emptyMap(),
    val url: String = "",
    val body: ByteArray = ByteArray(0),
    private val closeableStream: (() -> Unit)? = null,
    val readChunk: ((buffer: ByteArray, offset: Int, length: Int) -> Int)? = null,
    internal val readChunkSuspending: (suspend (ByteArray, Int, Int) -> Int)? = null,
) {
    val isSuccessful: Boolean get() = statusCode in 200..299

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun headerValues(name: String): List<String> =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()

    fun bodyString(): String = body.decodeToString()

    fun readAllBytes(): ByteArray = readBounded(64 shl 20)

    internal fun readBounded(maxBytes: Int): ByteArray {
        val reader = readChunk ?: return checkedBody(maxBytes)
        return collectBytes(maxBytes, reader)
    }

    // Suspend on the channel in the request's own job. Only synchronous stream consumers
    // (such as a platform InputStream) need the blocking readChunk bridge.
    internal suspend fun readCancellable(maxBytes: Int = 64 shl 20): ByteArray {
        val reader = readChunkSuspending ?: return readBounded(maxBytes)
        return collectBytes(maxBytes) { bytes, offset, count -> reader(bytes, offset, count) }
    }

    private fun checkedBody(limit: Int): ByteArray = body.also { require(it.size <= limit) { "HTTP response too large" } }

    private inline fun collectBytes(maxBytes: Int, reader: (ByteArray, Int, Int) -> Int): ByteArray {
        val length = header("Content-Length")?.toLongOrNull()?.takeIf {
            it >= 0 && header("Transfer-Encoding") == null && header("Content-Encoding").let { enc ->
                enc == null || enc.equals("identity", true)
            }
        }
        if (length != null) {
            require(length <= maxBytes) { "HTTP response too large" }
            val result = allocateResponseBuffer(length.toInt())
            var offset = 0
            while (offset < result.size) {
                val n = reader(result, offset, minOf(result.size - offset, 64 * 1024))
                if (n <= 0) throw AmHttpException(0, "<URL>", "Incomplete HTTP response")
                offset += n
            }
            require(reader(ByteArray(1), 0, 1) <= 0) { "HTTP response exceeds declared length" }
            return result
        }

        // Unknown length: fill pages, not one array per socket read. Never grow a contiguous
        // buffer geometrically or read more than one byte past the caller's budget.
        val pages = ArrayList<ByteArray>()
        var used = 0
        while (used < maxBytes) {
            val page = allocateResponseBuffer(minOf(maxBytes - used, 64 * 1024))
            var offset = 0
            while (offset < page.size) {
                val n = reader(page, offset, page.size - offset)
                if (n <= 0) break
                offset += n
            }
            if (offset > 0) pages.add(page)
            used += offset
            if (offset < page.size) break
        }
        if (used == maxBytes) require(reader(ByteArray(1), 0, 1) <= 0) { "HTTP response too large" }
        if (pages.size == 1 && pages.first().size == used) return pages.first()
        val result = allocateResponseBuffer(used)
        var offset = 0
        for (page in pages) {
            val count = minOf(page.size, used - offset)
            page.copyInto(result, offset, 0, count)
            offset += count
        }
        return result
    }

    fun close() {
        closeableStream?.invoke()
    }
}

interface AmHttpClient {
    suspend fun execute(request: AmRequest): AmResponse
    suspend fun executeStream(request: AmRequest): AmResponse = execute(request)
    fun close() {}
}

class AmHttpException(
    val statusCode: Int,
    val urlRedacted: String,
    override val message: String,
    val retryAfterSeconds: Long? = null,
    val nonRetryable: Boolean = false,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

fun isCancellation(t: Throwable): Boolean = t is CancellationException

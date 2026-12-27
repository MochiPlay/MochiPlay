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

/** HTTP response carrying either buffered bytes or a streaming reader (caller closes stream). */
class AmResponse(
    val statusCode: Int,
    val statusMessage: String = "",
    val headers: Map<String, List<String>> = emptyMap(),
    val url: String = "",
    val body: ByteArray = ByteArray(0),
    private val closeableStream: (() -> Unit)? = null,
    val readChunk: ((buffer: ByteArray, offset: Int, length: Int) -> Int)? = null,
) {
    val isSuccessful: Boolean get() = statusCode in 200..299

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun headerValues(name: String): List<String> =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()

    fun bodyString(): String = body.decodeToString()

    fun readAllBytes(): ByteArray {
        val reader = readChunk ?: return body
        val out = ArrayList<ByteArray>()
        var total = 0
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = reader(buf, 0, buf.size)
            if (n <= 0) break
            out.add(buf.copyOf(n))
            total += n
        }
        val result = ByteArray(total)
        var pos = 0
        for (chunk in out) {
            chunk.copyInto(result, pos)
            pos += chunk.size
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

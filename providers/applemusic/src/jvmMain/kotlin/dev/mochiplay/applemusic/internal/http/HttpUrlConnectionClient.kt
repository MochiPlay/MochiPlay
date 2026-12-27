package dev.mochiplay.applemusic.internal.http

import dev.mochiplay.applemusic.internal.crypto.appleSslSocketFactory
import dev.mochiplay.applemusic.internal.crypto.isAppleGsaHost
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.*
import kotlin.coroutines.resumeWithException

// Serialize budget checks with allocations so concurrent large responses do not all spend
// the same headroom. Keep space for the UI and the caller's parsing work on small heaps.
private val responseMemory = Any()
internal actual fun allocateResponseBuffer(size: Int): ByteArray = synchronized(responseMemory) {
    val heap = Runtime.getRuntime()
    val remaining = heap.maxMemory() - (heap.totalMemory() - heap.freeMemory())
    val reserve = minOf(heap.maxMemory() / 8, 32L shl 20)
    if (size >= 64 * 1024 && remaining < size.toLong() + reserve) {
        throw AmHttpException(0, "<URL>", "Not enough memory to buffer HTTP response", nonRetryable = true)
    }
    ByteArray(size)
}

class HttpUrlConnectionClient(
    private val cookieJar: CookieJar? = null,
    private val redirectValidator: ((from: String, to: String) -> Unit)? = null,
    sslSocketFactory: SSLSocketFactory? = null,
    trustManager: X509TrustManager? = null,
    private val maxRedirects: Int = 10,
) : AmHttpClient {
    private val tls = sslSocketFactory ?: trustManager?.let { manager ->
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory
    }
    private val calls = mutableSetOf<Call>()
    private var closed = false

    override suspend fun execute(request: AmRequest) = send(request, false)
    override suspend fun executeStream(request: AmRequest) = send(request, true)

    override fun close() {
        val pending = synchronized(calls) { closed = true; calls.toList() }
        pending.forEach { it.close() }
    }

    private inner class Call {
        val stopped = AtomicBoolean(false)
        private val disconnect = AtomicReference<(() -> Unit)?>(null)
        var completion: DisposableHandle? = null
        fun attach(action: () -> Unit) {
            disconnect.getAndSet(action)?.invoke()
            if (stopped.get()) { detach(); throw IOException("Connection closed") }
        }
        fun detach() {
            val close = disconnect.getAndSet(null) ?: return
            try { close() } catch (_: IOException) { /* The connection is already being discarded. */ }
        }
        fun close() {
            if (!stopped.compareAndSet(false, true)) return
            synchronized(calls) { calls.remove(this) }
            completion?.dispose()
            detach()
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun send(request: AmRequest, stream: Boolean): AmResponse {
        val owner = currentCoroutineContext()[Job]
        return suspendCancellableCoroutine { continuation ->
            val call = Call()
            synchronized(calls) { check(!closed) { "HTTP client is closed" }; calls.add(call) }
            // A streaming reader may be blocked in readChunk after the initial suspension has ended.
            call.completion = owner?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) call.close()
            }
            continuation.invokeOnCancellation { call.close() }
            Dispatchers.IO.dispatch(continuation.context, Runnable {
                try {
                    val response = perform(request, call)
                    val result = if (stream) response else try {
                        val body = if (request.method.equals("HEAD", true) || response.statusCode in 100..199 ||
                            response.statusCode == 204 || response.statusCode == 304) ByteArray(0) else response.readAllBytes()
                        AmResponse(response.statusCode, response.statusMessage, response.headers, response.url, body)
                    } finally { response.close() }
                    continuation.resume(result) { _, abandoned, _ -> abandoned.close() }
                } catch (e: Throwable) {
                    call.close()
                    continuation.resumeWithException(when (e) {
                        is CancellationException, is Error, is AmHttpException -> e
                        else -> AmHttpException(0, "<URL>", "HTTP transport failed (${e.javaClass.simpleName})", nonRetryable = e !is IOException, cause = e)
                    })
                }
            })
        }
    }

    private fun perform(initial: AmRequest, call: Call): AmResponse {
        var req = initial.copy(method = initial.method.uppercase())
        require(req.method in setOf("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH"))
        require(req.body == null || req.method !in setOf("GET", "HEAD"))
        var redirects = 0
        while (true) {
            UrlValidator.host(req.url)
            val url = URL(req.url)
            require(url.userInfo == null && url.port != 0 && url.port <= 65535)
            val headers = req.headers.filterKeys { name ->
                require(name.matches(Regex("[a-zA-Z0-9!#$%&'*+.^_`|~-]+")))
                name.lowercase() !in setOf("host", "content-length", "transfer-encoding") &&
                    (req.options.includeCookies || !name.equals("Cookie", true))
            }.toMutableMap()
            require(headers.values.none { '\r' in it || '\n' in it || '\u0000' in it })
            if (req.options.includeCookies && req.header("Cookie") == null) {
                cookieJar?.header(req.url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
            }
            val wire = open(url, req.copy(headers = headers), call)
            if (req.options.includeCookies) wire.values("Set-Cookie").forEach { cookieJar?.store(req.url, it) }
            val location = wire.values("Location").firstOrNull()
            if (req.options.followRedirects && location != null && wire.code in setOf(301, 302, 303, 307, 308)) {
                call.detach()
                require(redirects++ < maxRedirects) { "Too many redirects" }
                val next = URL(url, location)
                UrlValidator.host(next.toString())
                require(url.protocol != "https" || next.protocol == "https") { "HTTPS downgrade rejected" }
                val sameOrigin = url.protocol == next.protocol && url.host.equals(next.host, true) &&
                    (if (url.port == -1) url.defaultPort else url.port) == (if (next.port == -1) next.defaultPort else next.port)
                if (!sameOrigin) {
                    if (redirectValidator == null) UrlValidator.validate(next.toString())
                    require(req.body == null || wire.code == 303 || req.method == "POST" && wire.code in 301..302)
                }
                redirectValidator?.invoke(req.url, next.toString())
                val get = wire.code == 303 && req.method != "HEAD" || wire.code in 301..302 && req.method == "POST"
                req = req.copy(url = next.toString(), method = if (get) "GET" else req.method, body = if (get) null else req.body,
                    headers = req.headers.filterKeys {
                        (sameOrigin || it.lowercase() in setOf("accept", "accept-language", "user-agent", "range")) &&
                            (!get || !it.startsWith("content-", true))
                    })
                continue
            }
            return AmResponse(wire.code, wire.reason, wire.headers, req.url,
                closeableStream = { call.close(); runCatching { wire.input.close() } },
                readChunk = { buf, offset, length ->
                    try { wire.input.read(buf, offset, length) } catch (e: IOException) {
                        call.close()
                        throw AmHttpException(0, "<URL>", "HTTP stream read failed", cause = e)
                    }
                })
        }
    }

    internal fun socketFactoryFor(url: URL): SSLSocketFactory? =
        tls ?: if (url.protocol.equals("https", true) && isAppleGsaHost(url.host)) appleSslSocketFactory() else null

    private fun open(url: URL, req: AmRequest, call: Call): WireResponse {
        val connection = url.openConnection() as HttpURLConnection
        call.attach(connection::disconnect)
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = timeout(req.options.connectTimeoutMs)
        connection.readTimeout = timeout(req.options.timeoutMs)
        val hostTls = socketFactoryFor(url)
        if (connection is HttpsURLConnection && hostTls != null) connection.sslSocketFactory = hostTls
        try {
            connection.requestMethod = req.method
        } catch (e: ProtocolException) {
            if (req.method != "PATCH") throw e
            return patch(url, req, hostTls, call::attach)
        }
        req.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        req.body?.let {
            connection.doOutput = true
            // OpenJDK's HttpURLConnection drops errorStream on HTTP 401/407 when streaming mode
            // (setFixedLengthStreamingMode) is active, hiding server error bodies.
            if (it.size > 1024 * 1024) {
                connection.setFixedLengthStreamingMode(it.size)
            }
            connection.outputStream.use { out -> out.write(it) }
        }
        val code = connection.responseCode
        if (code !in 100..599) throw IOException("Invalid HTTP status")
        val headers = connection.headerFields.entries.filter { it.key != null }.associate { it.key to it.value }
        val input = if (code >= 400) connection.errorStream else connection.inputStream
        return WireResponse(code, connection.responseMessage.orEmpty(), headers, input ?: ByteArrayInputStream(ByteArray(0)))
    }
}

internal fun timeout(ms: Long) = ms.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
internal class WireResponse(val code: Int, val reason: String, val headers: Map<String, List<String>>, val input: InputStream) {
    fun values(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value.orEmpty()
}

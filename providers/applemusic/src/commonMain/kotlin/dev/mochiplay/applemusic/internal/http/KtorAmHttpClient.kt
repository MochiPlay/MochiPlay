package dev.mochiplay.applemusic.internal.http

import dev.mochiplay.applemusic.internal.crypto.isAppleGsaHost
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.path
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Platform hook for constructing the default Ktor HTTP engine (OkHttp on JVM, WinHttp on Windows, Curl/Darwin on Linux/macOS). */
internal expect fun createPlatformKtorEngine(forAppleGsa: Boolean): HttpClientEngine

/** Optional platform override for Apple GSA hosts whose TLS chain anchors in Apple Root CA. */
internal expect suspend fun executePlatformAppleGsa(request: AmRequest, stream: Boolean): AmResponse?

/** Creates the default cross-platform [AmHttpClient] backed by Ktor. */
fun createDefaultAmHttpClient(
    cookieJar: CookieJar? = null,
    redirectValidator: ((from: String, to: String) -> Unit)? = null,
    maxRedirects: Int = 10,
): AmHttpClient = KtorAmHttpClient(
    cookieJar = cookieJar,
    redirectValidator = redirectValidator,
    maxRedirects = maxRedirects,
)

private val VALID_METHODS = setOf("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH")
private val HEADER_NAME_REGEX = Regex("""[a-zA-Z0-9!#$%&'*+.^_`|~-]+""")
private val STRIPPED_REQUEST_HEADERS = setOf("host", "content-length", "transfer-encoding")
private val CROSS_ORIGIN_KEEP_HEADERS = setOf("accept", "accept-language", "user-agent", "range")

internal fun resolveAmHttpUrl(base: String, ref: String): String =
    resolveRedirectUrl(Url(base), ref).toString()

internal fun resolveRedirectUrl(base: Url, location: String): Url {
    val trimmed = location.trim()
    return when {
        trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) ->
            Url(trimmed)
        trimmed.startsWith("//") -> Url("${base.protocol.name}:$trimmed")
        trimmed.startsWith("/") -> URLBuilder().apply {
            protocol = base.protocol
            host = base.host
            port = base.port
            val qIdx = trimmed.indexOf('?')
            val hIdx = trimmed.indexOf('#')
            val pathEnd = listOf(qIdx, hIdx).filter { it >= 0 }.minOrNull() ?: trimmed.length
            path(trimmed.substring(0, pathEnd).trimStart('/'))
            if (qIdx >= 0) {
                val queryEnd = if (hIdx > qIdx) hIdx else trimmed.length
                encodedParameters.appendAll(io.ktor.http.parseQueryString(trimmed.substring(qIdx + 1, queryEnd), decode = false))
            }
            if (hIdx >= 0) encodedFragment = trimmed.substring(hIdx + 1)
        }.build()
        else -> {
            val baseDir = base.encodedPath.let { p ->
                val slash = p.lastIndexOf('/')
                if (slash < 0) "/" else p.substring(0, slash + 1)
            }
            URLBuilder().takeFrom(base).apply {
                val combined = baseDir + trimmed
                val qIdx = combined.indexOf('?')
                val hIdx = combined.indexOf('#')
                val pathEnd = listOf(qIdx, hIdx).filter { it >= 0 }.minOrNull() ?: combined.length
                path(normalizeDotSegments(combined.substring(0, pathEnd)).trimStart('/'))
                parameters.clear()
                if (qIdx >= 0) {
                    val queryEnd = if (hIdx > qIdx) hIdx else combined.length
                    encodedParameters.appendAll(io.ktor.http.parseQueryString(combined.substring(qIdx + 1, queryEnd), decode = false))
                }
                encodedFragment = if (hIdx >= 0) combined.substring(hIdx + 1) else ""
            }.build()
        }
    }
}

private fun normalizeDotSegments(path: String): String {
    val parts = ArrayDeque<String>()
    val leadingSlash = path.startsWith("/")
    val trailingSlash = path.endsWith("/")
    for (seg in path.split('/')) {
        when (seg) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeLast()
            else -> parts.addLast(seg)
        }
    }
    val body = parts.joinToString("/")
    return buildString {
        if (leadingSlash) append('/')
        append(body)
        if (trailingSlash && body.isNotEmpty()) append('/')
    }
}

private fun effectivePort(url: Url): Int = if (url.specifiedPort != 0) url.specifiedPort else url.protocol.defaultPort

class KtorAmHttpClient(
    private val cookieJar: CookieJar? = null,
    private val redirectValidator: ((from: String, to: String) -> Unit)? = null,
    private val maxRedirects: Int = 10,
    customEngine: HttpClientEngine? = null,
) : AmHttpClient {
    private val standardClient: HttpClient by lazy {
        buildClient(customEngine ?: createPlatformKtorEngine(forAppleGsa = false))
    }
    private val gsaClient: HttpClient by lazy {
        buildClient(customEngine ?: createPlatformKtorEngine(forAppleGsa = true))
    }
    private val streamScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var closed = false

    private fun buildClient(engine: HttpClientEngine): HttpClient = HttpClient(engine) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout)
    }

    override suspend fun execute(request: AmRequest): AmResponse = send(request, stream = false)

    override suspend fun executeStream(request: AmRequest): AmResponse = send(request, stream = true)

    override fun close() {
        closed = true
        streamScope.cancel()
        runCatching { standardClient.close() }
        runCatching { gsaClient.close() }
    }

    private suspend fun send(initial: AmRequest, stream: Boolean): AmResponse {
        check(!closed) { "HTTP client is closed" }
        var req = initial.copy(method = initial.method.uppercase())
        require(req.method in VALID_METHODS) { "Unsupported HTTP method: ${req.method}" }
        try {
            require(req.body == null || req.method !in setOf("GET", "HEAD")) { "${req.method} request cannot have a body" }
        } catch (e: IllegalArgumentException) {
            throw AmHttpException(0, req.url, e.message ?: "Invalid request", nonRetryable = true, cause = e)
        }
        var redirects = 0
        while (true) {
            UrlValidator.host(req.url)
            val parsedUrl = Url(req.url)
            require(parsedUrl.user == null && parsedUrl.password == null && parsedUrl.specifiedPort in 0..65535)
            val headers = req.headers.filterKeys { name ->
                require(name.matches(HEADER_NAME_REGEX)) { "Invalid HTTP header name" }
                name.lowercase() !in STRIPPED_REQUEST_HEADERS &&
                    (req.options.includeCookies || !name.equals("Cookie", ignoreCase = true))
            }.toMutableMap()
            require(headers.values.none { '\r' in it || '\n' in it || '\u0000' in it }) { "Invalid HTTP header value" }
            if (req.options.includeCookies && req.header("Cookie") == null) {
                cookieJar?.header(req.url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
            }
            val preparedReq = req.copy(headers = headers)
            val response = try {
                performSingle(preparedReq, parsedUrl, stream = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AmHttpException) {
                throw e
            } catch (e: Throwable) {
                throw AmHttpException(0, "<URL>", "HTTP transport failed (${e::class.simpleName})", cause = e)
            }
            if (req.options.includeCookies) {
                response.headerValues("Set-Cookie").forEach { cookieJar?.store(req.url, it) }
            }
            val location = response.header("Location")
            if (req.options.followRedirects && location != null && response.statusCode in setOf(301, 302, 303, 307, 308)) {
                response.close()
                require(redirects++ < maxRedirects) { "Too many redirects" }
                val nextUrl = resolveRedirectUrl(parsedUrl, location)
                val nextStr = nextUrl.toString()
                UrlValidator.host(nextStr)
                require(parsedUrl.protocol.name != "https" || nextUrl.protocol.name == "https") { "HTTPS downgrade rejected" }
                val sameOrigin = parsedUrl.protocol.name == nextUrl.protocol.name &&
                    parsedUrl.host.equals(nextUrl.host, ignoreCase = true) &&
                    effectivePort(parsedUrl) == effectivePort(nextUrl)
                if (!sameOrigin) {
                    if (redirectValidator == null) UrlValidator.validate(nextStr)
                    require(req.body == null || response.statusCode == 303 || (req.method == "POST" && response.statusCode in 301..302))
                }
                redirectValidator?.invoke(req.url, nextStr)
                val toGet = (response.statusCode == 303 && req.method != "HEAD") ||
                    (response.statusCode in 301..302 && req.method == "POST")
                req = req.copy(
                    url = nextStr,
                    method = if (toGet) "GET" else req.method,
                    body = if (toGet) null else req.body,
                    headers = req.headers.filterKeys {
                        (sameOrigin || it.lowercase() in CROSS_ORIGIN_KEEP_HEADERS) &&
                            (!toGet || !it.startsWith("content-", ignoreCase = true))
                    },
                )
                continue
            }
            if (stream) return response
            return try {
                val body = if (req.method == "HEAD" || response.statusCode in 100..199 ||
                    response.statusCode == 204 || response.statusCode == 304
                ) {
                    ByteArray(0)
                } else {
                    response.readCancellable()
                }
                AmResponse(response.statusCode, response.statusMessage, response.headers, response.url, body)
            } finally {
                response.close()
            }
        }
    }

    private suspend fun performSingle(req: AmRequest, parsedUrl: Url, stream: Boolean): AmResponse {
        val isGsa = parsedUrl.protocol.name.equals("https", ignoreCase = true) && isAppleGsaHost(parsedUrl.host)
        if (isGsa) {
            executePlatformAppleGsa(req, stream)?.let { return it }
        }
        val client = if (isGsa) gsaClient else standardClient
        val method = HttpMethod.parse(req.method)
        val statement = client.prepareRequest(req.url) {
            this.method = method
            req.headers.forEach { (k, v) -> header(k, v) }
            req.body?.let { bytes ->
                val ct = req.header("Content-Type")?.let { runCatching { ContentType.parse(it) }.getOrNull() }
                setBody(ByteArrayContent(bytes, ct))
            }
            timeout {
                requestTimeoutMillis = req.options.timeoutMs.coerceAtLeast(1L)
                connectTimeoutMillis = req.options.connectTimeoutMs.coerceAtLeast(1L)
                socketTimeoutMillis = req.options.timeoutMs.coerceAtLeast(1L)
            }
        }
        val held = CompletableDeferred<AmResponse>()
        val done = CompletableDeferred<Unit>()
        val readLock = dev.mochiplay.applemusic.internal.platform.AmLock()
        var responseClosed = false
        val job = streamScope.launch {
            try {
                statement.execute { httpResp ->
                    val code = httpResp.status.value
                    val desc = httpResp.status.description
                    val headersMap = buildMap<String, MutableList<String>> {
                        httpResp.headers.forEach { k, vals ->
                            getOrPut(k) { mutableListOf() }.addAll(vals)
                        }
                    }
                    val ch = httpResp.bodyAsChannel()
                    val read: suspend (ByteArray, Int, Int) -> Int = { buf, off, len ->
                        val isClosed = dev.mochiplay.applemusic.internal.platform.amSynchronized(readLock) { responseClosed }
                        if (isClosed) -1 else ch.readAvailable(buf, off, len)
                    }
                    val amResp = AmResponse(
                        statusCode = code,
                        statusMessage = desc,
                        headers = headersMap,
                        url = req.url,
                        closeableStream = {
                            dev.mochiplay.applemusic.internal.platform.amSynchronized(readLock) {
                                responseClosed = true
                            }
                            done.complete(Unit)
                        },
                        readChunk = { buf, off, len -> runBlocking { read(buf, off, len) } },
                        readChunkSuspending = read,
                    )
                    held.complete(amResp)
                    done.await()
                }
            } catch (e: Throwable) {
                if (!held.isCompleted) held.completeExceptionally(e)
            }
        }
        return try {
            held.await()
        } catch (e: CancellationException) {
            done.complete(Unit)
            job.cancel()
            throw e
        }
    }
}

package dev.mochiplay.applemusic.internal.http

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Desktop HttpURLConnection rejects PATCH. Send a single, non-persistent HTTP/1.1 exchange instead. */
internal fun patch(url: URL, req: AmRequest, tls: SSLSocketFactory?, attach: (() -> Unit) -> Unit): WireResponse {
    val host = url.host.removeSurrounding("[", "]")
    val port = if (url.port < 0) url.defaultPort else url.port
    val raw = Socket()
    attach(raw::close)
    raw.soTimeout = timeout(req.options.timeoutMs)
    raw.connect(InetSocketAddress(host, port), timeout(req.options.connectTimeoutMs))
    val socket = if (url.protocol == "https") {
        val factory = tls ?: HttpsURLConnection.getDefaultSSLSocketFactory()
        val secure = factory.createSocket(raw, host, port, true) as SSLSocket
        secure.soTimeout = raw.soTimeout
        // This fallback runs on desktop JDKs. Android API 23 supports hostname verification via the default verifier.
        try {
            val params = secure.sslParameters
            params.javaClass.getMethod("setEndpointIdentificationAlgorithm", String::class.java).invoke(params, "HTTPS")
            secure.sslParameters = params
            secure.startHandshake()
        } catch (_: NoSuchMethodException) {
            secure.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, secure.session)) throw SSLHandshakeException("Hostname mismatch")
        }
        secure
    } else raw
    val target = url.toURI().toASCIIString().substringAfter("://").substringBefore('#').let {
        val p = it.indexOfAny(charArrayOf('/', '?'))
        if (p < 0) "/" else if (it[p] == '?') "/" + it.substring(p) else it.substring(p)
    }
    val header = buildString {
        append("PATCH $target HTTP/1.1\r\nHost: ${url.authority}\r\nConnection: close\r\n")
        for ((k, v) in req.headers) {
            if (k.lowercase() !in setOf("connection", "expect", "upgrade")) append("$k: $v\r\n")
        }
        append("Content-Length: ${req.body?.size ?: 0}\r\n\r\n")
    }
    val output = socket.getOutputStream()
    output.write(header.toByteArray(Charsets.ISO_8859_1))
    req.body?.let { output.write(it) }
    output.flush()
    val input = BufferedInputStream(socket.getInputStream())
    var total = 0
    while (true) {
        val status = input.httpLine().split(' ', limit = 3)
        require(status.first() in setOf("HTTP/1.0", "HTTP/1.1"))
        val code = status[1].toInt()
        require(code in 100..599 && code != 101)
        val headers = mutableMapOf<String, MutableList<String>>()
        do {
            val line = input.httpLine()
            total += line.length + 2
            require(total <= 65536)
            if (line.isEmpty()) break
            require(':' in line)
            headers.getOrPut(line.substringBefore(':').lowercase()) { mutableListOf() }.add(line.substringAfter(':').trim())
        } while (true)
        if (code < 200) continue
        val encoding = headers["transfer-encoding"]?.single()?.lowercase()
        val length = headers["content-length"]?.single()?.toLong()
        require(length == null || length >= 0)
        require(encoding == null || encoding == "chunked")
        val body = when {
            code == 204 || code == 304 -> ByteArray(0).inputStream()
            encoding != null -> FramedInput(input, null)
            length != null -> FramedInput(input, length)
            else -> input
        }
        return WireResponse(code, status.getOrNull(2).orEmpty(), headers, body)
    }
}

private fun InputStream.httpLine(): String = buildString {
    while (true) {
        val b = read()
        if (b < 0) throw EOFException()
        if (b == 13) { require(read() == 10); break }
        require(b != 10 && length < 8192)
        append(b.toChar())
    }
}

private class FramedInput(private val input: InputStream, length: Long?) : InputStream() {
    private val chunked = length == null
    private var remaining = length ?: 0
    private var first = true
    private var done = false
    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (done) return -1
        if (chunked && remaining == 0L) {
            if (!first) require(input.httpLine().isEmpty())
            first = false
            remaining = input.httpLine().substringBefore(';').trim().toLong(16)
            require(remaining >= 0)
        }
        if (remaining == 0L) { done = true; return -1 }
        val n = input.read(b, off, minOf(remaining, len.toLong()).toInt())
        if (n < 0) throw EOFException()
        remaining -= n
        return n
    }
    override fun close() = input.close()
}

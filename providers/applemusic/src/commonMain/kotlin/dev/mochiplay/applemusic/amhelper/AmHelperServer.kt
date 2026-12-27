package dev.mochiplay.applemusic.amhelper

import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.AmOutputStream
import dev.mochiplay.applemusic.internal.platform.ConcurrentMap
import dev.mochiplay.applemusic.internal.platform.use
import okio.Closeable
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

data class HelperStreamEntry(
    val id: String,
    val contentType: String = "audio/mp4",
    val totalBytes: Long = -1L,
    val openStream: (rangeStart: Long, rangeEndInclusive: Long?) -> HelperStreamBody,
)

data class HelperStreamBody(
    val input: AmInputStream,
    val contentLength: Long = -1L,
    val statusCode: Int = 200,
    val contentRange: String? = null,
    val contentType: String? = null,
)

internal interface LoopbackSocketServer : Closeable {
    val port: Int
    fun start(handler: (AmInputStream, AmOutputStream) -> Unit)
}

internal expect fun createLoopbackSocketServer(): LoopbackSocketServer

/**
 * Lightweight loopback-only HTTP proxy server.
 * Protocol handling lives in `commonMain`; platform source sets only provide the loopback TCP listener.
 */
@OptIn(ExperimentalAtomicApi::class)
class LoopbackStreamServer : Closeable {
    private val entries = ConcurrentMap<String, HelperStreamEntry>()
    private val running = AtomicBoolean(false)
    private var server: LoopbackSocketServer? = null

    val port: Int get() = server?.port ?: -1
    val isRunning: Boolean get() = running.load()

    fun start(): Int {
        if (running.compareAndSet(false, true)) {
            val s = createLoopbackSocketServer()
            server = s
            s.start(::handleConnection)
        }
        return port
    }

    fun register(entry: HelperStreamEntry): String {
        val p = start()
        entries[entry.id] = entry
        return "http://127.0.0.1:$p/stream/${entry.id}"
    }

    fun unregister(id: String) {
        entries.remove(id)
    }

    private fun readAsciiLine(input: AmInputStream): String? {
        val sb = StringBuilder()
        var any = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (any) sb.toString() else null
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 16384) return null
        }
        return sb.toString()
    }

    private fun handleConnection(input: AmInputStream, output: AmOutputStream) {
        try {
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            var rangeHeader: String? = null
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                }
            }
            if (path == "/health") {
                writeSimple(output, 200, "OK", "text/plain", "ok".encodeToByteArray())
                return
            }
            if (!path.startsWith("/stream/")) {
                writeSimple(output, 404, "Not Found", "text/plain", "not found".encodeToByteArray())
                return
            }
            val id = path.removePrefix("/stream/")
            val entry = entries[id]
            if (entry == null) {
                writeSimple(output, 404, "Not Found", "text/plain", "unknown stream".encodeToByteArray())
                return
            }
            val (start, end) = parseRange(rangeHeader, entry.totalBytes)
            val body = entry.openStream(start, end)
            body.input.use { streamIn ->
                val statusText = if (body.statusCode == 206) "Partial Content" else "OK"
                val hdr = buildString {
                    append("HTTP/1.1 ").append(body.statusCode).append(' ').append(statusText).append("\r\n")
                    append("Content-Type: ").append(body.contentType ?: entry.contentType).append("\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    if (body.contentRange != null) append("Content-Range: ").append(body.contentRange).append("\r\n")
                    if (body.contentLength >= 0L) append("Content-Length: ").append(body.contentLength).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(hdr.encodeToByteArray())
                if (method != "HEAD") {
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = streamIn.read(buf, 0, buf.size)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
                output.flush()
            }
        } catch (_: Throwable) {
            // Client disconnected or stream aborted.
        }
    }

    private fun parseRange(header: String?, total: Long): Pair<Long, Long?> {
        if (header.isNullOrBlank() || !header.startsWith("bytes=", ignoreCase = true)) return 0L to null
        val spec = header.substringAfter('=').substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return 0L to null
        val s = spec.substring(0, dash).toLongOrNull() ?: 0L
        val e = spec.substring(dash + 1).toLongOrNull() ?: if (total > 0L) total - 1L else null
        return s.coerceAtLeast(0L) to e
    }

    private fun writeSimple(out: AmOutputStream, code: Int, reason: String, contentType: String, body: ByteArray) {
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.encodeToByteArray())
        out.write(body)
        out.flush()
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            runCatching { server?.close() }
            server = null
            entries.clear()
        }
    }
}

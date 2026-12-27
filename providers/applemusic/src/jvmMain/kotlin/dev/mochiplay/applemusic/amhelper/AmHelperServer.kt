package dev.mochiplay.applemusic.amhelper

import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class HelperStreamEntry(
    val id: String,
    val contentType: String = "audio/mp4",
    val totalBytes: Long = -1L,
    val openStream: (rangeStart: Long, rangeEndInclusive: Long?) -> HelperStreamBody,
)

data class HelperStreamBody(
    val input: InputStream,
    val contentLength: Long = -1L,
    val statusCode: Int = 200,
    val contentRange: String? = null,
    val contentType: String? = null,
)

/**
 * Lightweight loopback-only HTTP proxy server (pure `java.net.ServerSocket`, safe on Android minSdk 23 + JVM 21).
 * Mirrors `amhelper/{server,inprocess,track,radio,cover}.go`.
 */
class LoopbackStreamServer : AutoCloseable {
    private val entries = ConcurrentHashMap<String, HelperStreamEntry>()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "mochiplay-amhelper").apply { isDaemon = true }
    }

    val port: Int get() = serverSocket?.localPort ?: -1
    val isRunning: Boolean get() = running.get()

    fun start(): Int {
        if (running.compareAndSet(false, true)) {
            val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            executor.execute { acceptLoop(socket) }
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

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            executor.execute { handle(client) }
        }
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30_000
            val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            var rangeHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                }
            }
            val out = BufferedOutputStream(s.getOutputStream())
            if (path == "/health") {
                writeSimple(out, 200, "OK", "text/plain", "ok".encodeToByteArray())
                return
            }
            if (!path.startsWith("/stream/")) {
                writeSimple(out, 404, "Not Found", "text/plain", "not found".encodeToByteArray())
                return
            }
            val id = path.removePrefix("/stream/")
            val entry = entries[id]
            if (entry == null) {
                writeSimple(out, 404, "Not Found", "text/plain", "unknown stream".encodeToByteArray())
                return
            }
            val (start, end) = parseRange(rangeHeader, entry.totalBytes)
            val body = entry.openStream(start, end)
            body.input.use { input ->
                val statusText = if (body.statusCode == 206) "Partial Content" else "OK"
                val hdr = buildString {
                    append("HTTP/1.1 ").append(body.statusCode).append(' ').append(statusText).append("\r\n")
                    append("Content-Type: ").append(body.contentType ?: entry.contentType).append("\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    if (body.contentRange != null) append("Content-Range: ").append(body.contentRange).append("\r\n")
                    if (body.contentLength >= 0L) append("Content-Length: ").append(body.contentLength).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(hdr.encodeToByteArray())
                if (method != "HEAD") {
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.flush()
            }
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

    private fun writeSimple(out: BufferedOutputStream, code: Int, reason: String, contentType: String, body: ByteArray) {
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.encodeToByteArray())
        out.write(body)
        out.flush()
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            runCatching { serverSocket?.close() }
            serverSocket = null
            entries.clear()
            executor.shutdownNow()
        }
    }
}

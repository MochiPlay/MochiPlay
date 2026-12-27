package dev.mochiplay.applemusic.amhelper

import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.AmOutputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal actual fun createLoopbackSocketServer(): LoopbackSocketServer = JvmLoopbackSocketServer()

private class JvmLoopbackSocketServer : LoopbackSocketServer {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "mochiplay-amhelper").apply { isDaemon = true }
    }

    override val port: Int get() = serverSocket?.localPort ?: -1

    override fun start(handler: (AmInputStream, AmOutputStream) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        executor.execute {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                executor.execute { handle(client, handler) }
            }
        }
    }

    private fun handle(socket: Socket, handler: (AmInputStream, AmOutputStream) -> Unit) {
        socket.use { s ->
            s.soTimeout = 30_000
            val input = JvmInputAdapter(s.getInputStream())
            val output = JvmOutputAdapter(BufferedOutputStream(s.getOutputStream()))
            handler(input, output)
            runCatching { output.flush() }
        }
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            runCatching { serverSocket?.close() }
            serverSocket = null
            executor.shutdownNow()
        }
    }
}

private class JvmInputAdapter(private val inner: InputStream) : AmInputStream() {
    override fun read(): Int = inner.read()
    override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
    override fun skip(n: Long): Long = inner.skip(n)
    override fun close() = inner.close()
}

private class JvmOutputAdapter(private val inner: OutputStream) : AmOutputStream() {
    override fun write(b: Int) = inner.write(b)
    override fun write(b: ByteArray, off: Int, len: Int) = inner.write(b, off, len)
    override fun flush() = inner.flush()
    override fun close() = inner.close()
}

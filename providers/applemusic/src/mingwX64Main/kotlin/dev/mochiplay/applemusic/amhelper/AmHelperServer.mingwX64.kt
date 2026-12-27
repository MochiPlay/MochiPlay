@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.mochiplay.applemusic.amhelper

import dev.mochiplay.applemusic.internal.platform.AmIOException
import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.AmOutputStream
import kotlinx.cinterop.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import platform.posix.*
import kotlin.concurrent.atomics.AtomicBoolean

internal actual fun createLoopbackSocketServer(): LoopbackSocketServer = WinSockLoopbackSocketServer()

private val wsaInitialized = AtomicBoolean(false)

private fun ensureWsa() {
    if (wsaInitialized.compareAndSet(false, true)) {
        memScoped {
            val data = alloc<WSADATA>()
            val err = WSAStartup(0x0202u, data.ptr)
            if (err != 0) {
                wsaInitialized.store(false)
                throw AmIOException("WSAStartup failed: $err")
            }
        }
    }
}

private class WinSockLoopbackSocketServer : LoopbackSocketServer {
    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listenSocket: SOCKET = INVALID_SOCKET
    override var port: Int = -1
        private set

    override fun start(handler: (AmInputStream, AmOutputStream) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        ensureWsa()
        val s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
        if (s == INVALID_SOCKET) throw AmIOException("socket() failed: ${WSAGetLastError()}")
        listenSocket = s
        memScoped {
            val addr = alloc<sockaddr_in>()
            memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
            addr.sin_family = AF_INET.toShort()
            // 127.0.0.1 in network byte order (0x0100007F little-endian)
            addr.sin_addr.S_un.S_addr = 0x0100007Fu
            addr.sin_port = 0u
            if (bind(s, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().toInt()) != 0) {
                closesocket(s)
                listenSocket = INVALID_SOCKET
                throw AmIOException("bind() failed: ${WSAGetLastError()}")
            }
            val len = alloc<IntVar>().apply { value = sizeOf<sockaddr_in>().toInt() }
            if (getsockname(s, addr.ptr.reinterpret(), len.ptr) != 0) {
                closesocket(s)
                listenSocket = INVALID_SOCKET
                throw AmIOException("getsockname() failed: ${WSAGetLastError()}")
            }
            port = ((addr.sin_port.toInt() and 0xFF) shl 8) or ((addr.sin_port.toInt() ushr 8) and 0xFF)
            if (listen(s, 32) != 0) {
                closesocket(s)
                listenSocket = INVALID_SOCKET
                throw AmIOException("listen() failed: ${WSAGetLastError()}")
            }
        }
        scope.launch {
            while (running.load()) {
                val client = accept(listenSocket, null, null)
                if (client == INVALID_SOCKET) break
                scope.launch {
                    try {
                        memScoped {
                            val timeout = alloc<UIntVar>().apply { value = 30_000u }
                            setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr.reinterpret(), sizeOf<UIntVar>().toInt())
                            setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, timeout.ptr.reinterpret(), sizeOf<UIntVar>().toInt())
                        }
                        val input = WinSockInputStream(client)
                        val output = WinSockOutputStream(client)
                        handler(input, output)
                        runCatching { output.flush() }
                    } finally {
                        closesocket(client)
                    }
                }
            }
        }
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            val s = listenSocket
            listenSocket = INVALID_SOCKET
            if (s != INVALID_SOCKET) closesocket(s)
            scope.cancel()
        }
    }
}

private class WinSockInputStream(private val sock: SOCKET) : AmInputStream() {
    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        val n = b.usePinned { pinned ->
            recv(sock, pinned.addressOf(off).reinterpret(), len, 0)
        }
        return if (n <= 0) -1 else n
    }
}

private class WinSockOutputStream(private val sock: SOCKET) : AmOutputStream() {
    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var pos = 0
        b.usePinned { pinned ->
            while (pos < len) {
                val n = send(sock, pinned.addressOf(off + pos).reinterpret(), len - pos, 0)
                if (n <= 0) throw AmIOException("send() failed: ${WSAGetLastError()}")
                pos += n
            }
        }
    }
}

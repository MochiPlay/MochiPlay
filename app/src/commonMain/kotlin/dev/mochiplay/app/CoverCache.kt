package dev.mochiplay.app

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.decodeURLPart
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

internal object CoverCache {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_DISK_FILES = 500
    private const val MAX_REDIRECTS = 5
    private val fs = FileSystem.SYSTEM
    private val client = HttpClient {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 8_000
            requestTimeoutMillis = 23_000
            socketTimeoutMillis = 15_000
        }
    }
    private val inFlight = mutableMapOf<String, Mutex>()
    private val inFlightLock = Mutex()
    private var cacheDirOverride: Path? = null

    fun setCacheDir(dir: String) {
        val path = dir.toPath()
        fs.createDirectories(path)
        cacheDirOverride = path
    }

    private fun cacheDir(): Path = requireNotNull(cacheDirOverride) { "Cover cache is not initialized" }

    suspend fun resolve(path: String, allowNetwork: Boolean): Path? {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            return fetchRemote(trimmed, allowNetwork)
        }
        val local = runCatching { localPath(trimmed) }.getOrNull() ?: return null
        val metadata = fs.metadataOrNull(local)
        return local.takeIf { metadata?.isRegularFile == true && (metadata.size ?: 0L) > 0L }
    }

    private fun localPath(value: String): Path {
        if (!value.startsWith("file:", true)) return value.toPath()
        var decoded = value.substringAfter("file:").substringBefore('#').substringBefore('?').decodeURLPart()
        if (decoded.startsWith("///")) decoded = decoded.drop(2)
        if (decoded.length >= 3 && decoded[0] == '/' && decoded[2] == ':') decoded = decoded.drop(1)
        return decoded.toPath()
    }

    private suspend fun fetchRemote(url: String, allowNetwork: Boolean): Path? {
        val dir = cacheDir()
        val key = url.encodeUtf8().sha256().hex()
        val cached = dir / "$key.img"
        if (valid(cached)) return cached
        if (!allowNetwork) return null
        val lock = inFlightLock.withLock { inFlight.getOrPut(key) { Mutex() } }
        return try {
            lock.withLock {
                if (valid(cached)) return@withLock cached
                val bytes = downloadWithRedirects(url) ?: return@withLock null
                val temp = dir / "$key.tmp"
                try {
                    fs.write(temp) { write(bytes) }
                    fs.delete(cached, mustExist = false)
                    fs.atomicMove(temp, cached)
                } finally {
                    fs.delete(temp, mustExist = false)
                }
                pruneIfNeeded(dir)
                cached.takeIf(::valid)
            }
        } finally {
            inFlightLock.withLock { if (!lock.isLocked && inFlight[key] === lock) inFlight.remove(key) }
        }
    }

    private fun valid(path: Path): Boolean = fs.metadataOrNull(path)?.let { it.isRegularFile && (it.size ?: 0L) > 0L } == true

    private suspend fun downloadWithRedirects(initialUrl: String): ByteArray? {
        var current = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            val url = runCatching { Url(current) }.getOrNull() ?: return null
            if (url.protocol.name !in setOf("http", "https")) return null
            var redirect: String? = null
            val bytes = try {
                client.prepareGet(url).execute { response ->
                    if (response.status.value in setOf(301, 302, 303, 307, 308)) {
                        val location = response.headers[HttpHeaders.Location]?.takeIf(String::isNotBlank) ?: return@execute null
                        redirect = resolveRedirect(current, location)
                        return@execute null
                    }
                    if (response.status.value !in 200..299) return@execute null
                    response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { if (it > MAX_BYTES) return@execute null }
                    val channel = response.bodyAsChannel()
                    val buffer = Buffer()
                    val chunk = ByteArray(16 * 1024)
                    while (!channel.isClosedForRead) {
                        val count = channel.readAvailable(chunk)
                        if (count < 0) break
                        if (count == 0) continue
                        if (buffer.size + count > MAX_BYTES) return@execute null
                        buffer.write(chunk, 0, count)
                    }
                    buffer.readByteArray().takeIf { it.isNotEmpty() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            redirect?.let { current = it; return@repeat }
            return bytes
        }
        return null
    }

    private fun resolveRedirect(base: String, location: String): String {
        if (location.startsWith("http://", true) || location.startsWith("https://", true)) return location
        val url = Url(base)
        val authority = buildString {
            append(url.protocol.name).append("://").append(url.host)
            if (url.port != url.protocol.defaultPort) append(':').append(url.port)
        }
        return if (location.startsWith('/')) authority + location
        else authority + url.encodedPath.substringBeforeLast('/', "") + "/" + location
    }

    private fun pruneIfNeeded(dir: Path) {
        val files = fs.list(dir).filter { it.name.endsWith(".img") }
        if (files.size <= MAX_DISK_FILES) return
        files.sortedBy { fs.metadataOrNull(it)?.lastModifiedAtMillis ?: 0L }
            .take(files.size - MAX_DISK_FILES).forEach { fs.delete(it, mustExist = false) }
    }
}

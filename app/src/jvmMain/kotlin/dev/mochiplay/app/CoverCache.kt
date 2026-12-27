package dev.mochiplay.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal object CoverCache {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_DISK_FILES = 500
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000

    private val inFlight = ConcurrentHashMap<String, Any>()
    @Volatile private var cacheDirOverride: File? = null

    fun setCacheDir(dir: File) {
        dir.mkdirs()
        cacheDirOverride = dir
    }

    private fun cacheDir(): File =
        (cacheDirOverride ?: File(System.getProperty("java.io.tmpdir"), "mochiplay-covers")).apply { mkdirs() }

    /**
     * Resolves a local file path, `file://` URI, or `http(s)://` URL to a readable local [File].
     * Remote covers are fetched with timeouts, redirect validation, size limits, and disk caching.
     */
    fun resolve(path: String, allowNetwork: Boolean): File? {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return fetchRemote(trimmed, allowNetwork)
        }
        val file = runCatching {
            if (trimmed.startsWith("file:", ignoreCase = true)) File(URI(trimmed)) else File(trimmed)
        }.getOrNull() ?: return null
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    private fun fetchRemote(url: String, allowNetwork: Boolean): File? {
        val dir = cacheDir()
        val key = sha256Hex(url)
        val cached = File(dir, "$key.img")
        if (cached.isFile && cached.length() > 0L) {
            cached.setLastModified(System.currentTimeMillis())
            return cached
        }
        if (!allowNetwork) return null
        val lock = inFlight.computeIfAbsent(key) { Any() }
        return try {
            synchronized(lock) {
                if (cached.isFile && cached.length() > 0L) return@synchronized cached
                val bytes = downloadWithRedirects(url) ?: return@synchronized null
                writeAtomically(dir, cached, bytes)
                pruneIfNeeded(dir)
                cached.takeIf { it.isFile && it.length() > 0L }
            }
        } finally {
            inFlight.remove(key, lock)
        }
    }

    private fun downloadWithRedirects(initialUrl: String): ByteArray? {
        var current = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = runCatching { URI(current) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val conn = (uri.toURL().openConnection() as? HttpURLConnection) ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.requestMethod = "GET"
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() } ?: return null
                    current = uri.resolve(location).toString()
                    return@repeat
                }
                if (code !in 200..299) return null
                val contentLength = conn.contentLengthLong
                if (contentLength > MAX_BYTES) return null
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream(contentLength.takeIf { it in 1..MAX_BYTES }?.toInt() ?: 32 * 1024)
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (out.size() + read > MAX_BYTES) return null
                        out.write(buffer, 0, read)
                    }
                    return out.toByteArray().takeIf { it.isNotEmpty() }
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun writeAtomically(dir: File, target: File, bytes: ByteArray) {
        val temp = File.createTempFile("cover-", ".tmp", dir)
        try {
            temp.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                target.writeBytes(bytes)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun pruneIfNeeded(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
        if (files.size <= MAX_DISK_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_DISK_FILES)
            .forEach { it.delete() }
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
    }
}
